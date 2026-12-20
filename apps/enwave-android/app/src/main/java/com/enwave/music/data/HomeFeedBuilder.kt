package com.enwave.music.data

import com.enwave.music.model.PlayHistoryEntry
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.TasteProfile
import com.enwave.music.model.TrackItem

data class HomePrimaryAction(
    val title: String,
    val subtitle: String,
    val buttonLabel: String,
    val artworkUrl: String? = null,
    val progressFraction: Float? = null,
    val isResumeSession: Boolean = false,
    val isOfflineFallback: Boolean = false
)

data class HomePersonalFeed(
    val primaryAction: HomePrimaryAction,
    val recentlyPlayed: List<TrackItem>,
    val forYouTracks: List<TrackItem>,
    val artistSpotlightTitle: String?,
    val artistSpotlightTracks: List<TrackItem>,
    val isArtistSpotlightOnboardingOnly: Boolean,
    val discoverTracks: List<TrackItem>,
    val forgottenFavorites: List<TrackItem> = emptyList(),
    val unverifiedFavoritesCount: Int = 0
)

data class ForgottenFavoritesResult(
    val forgotten: List<TrackItem>,
    val unverifiedTimestamp: List<TrackItem>
)

/**
 * Pure, deterministic planner for A1 Home screen:
 * - Single primary music CTA (Lanjutkan with cover/title/progress if session exists; Mulai Wave
 *   with concrete musical context otherwise; offline downloads fallback when offline and empty).
 * - Deduplicates musical works (workKey) across personal sections.
 * - Matches full primary artist identity (never partial substring like "Noah" matching "Noah Kahan").
 * - Labels onboarding-only artists as "Pilihanmu" rather than claiming the user already listened.
 */
object HomeFeedBuilder {

    const val FORGOTTEN_FAVORITE_MIN_AGE_MS = 30L * 24L * 60L * 60L * 1000L

    /**
     * A4 "Favorit lama": picks favorited tracks whose verified last_played_at is >= 30 days ago.
     * Strictly separates favorites without a verified last-played timestamp (never claims they are old!).
     */
    fun selectForgottenFavorites(
        favorites: List<TrackItem>,
        history: List<PlayHistoryEntry>,
        nowEpochMs: Long = System.currentTimeMillis(),
        minAgeMs: Long = FORGOTTEN_FAVORITE_MIN_AGE_MS
    ): ForgottenFavoritesResult {
        if (favorites.isEmpty()) return ForgottenFavoritesResult(emptyList(), emptyList())
        val lastPlayedById = HashMap<String, Long>()
        val lastPlayedByWork = HashMap<String, Long>()
        for (h in history) {
            if (h.lastPlayedAt <= 0L) continue
            val prevId = lastPlayedById[h.track.id]
            if (prevId == null || h.lastPlayedAt > prevId) {
                lastPlayedById[h.track.id] = h.lastPlayedAt
            }
            val wk = h.track.workKey?.takeIf { it.isNotBlank() }
                ?: MetadataSanitizer.computeWorkKey(h.track.title, h.track.artist)
            if (wk.isNotEmpty()) {
                val prevWk = lastPlayedByWork[wk]
                if (prevWk == null || h.lastPlayedAt > prevWk) {
                    lastPlayedByWork[wk] = h.lastPlayedAt
                }
            }
        }

        val qualifying = mutableListOf<Pair<TrackItem, Long>>()
        val unverified = mutableListOf<TrackItem>()
        for (fav in favorites) {
            val wk = fav.workKey?.takeIf { it.isNotBlank() }
                ?: MetadataSanitizer.computeWorkKey(fav.title, fav.artist)
            val ts = lastPlayedById[fav.id] ?: wk.takeIf { it.isNotEmpty() }?.let { lastPlayedByWork[it] }
            if (ts == null || ts <= 0L) {
                unverified.add(fav)
            } else if ((nowEpochMs - ts) >= minAgeMs) {
                qualifying.add(fav to ts)
            }
        }
        val sorted = qualifying.sortedBy { it.second }.map { it.first }
        return ForgottenFavoritesResult(forgotten = sorted, unverifiedTimestamp = unverified)
    }

    fun build(
        activeTrack: TrackItem?,
        activePositionMs: Long,
        activeDurationMs: Long,
        history: List<PlayHistoryEntry>,
        favorites: List<TrackItem>,
        offlineTracks: List<TrackItem>,
        catalogPool: List<TrackItem>,
        tasteProfile: TasteProfile,
        isOfflineNoCatalog: Boolean,
        hourOfDay: Int = 14,
        nowEpochMs: Long = System.currentTimeMillis()
    ): HomePersonalFeed {
        val primaryAction = buildPrimaryAction(
            activeTrack = activeTrack,
            activePositionMs = activePositionMs,
            activeDurationMs = activeDurationMs,
            history = history,
            favorites = favorites,
            offlineTracks = offlineTracks,
            catalogPool = catalogPool,
            tasteProfile = tasteProfile,
            isOfflineNoCatalog = isOfflineNoCatalog
        )

        val seenWorkKeys = HashSet<String>()
        val seenIds = HashSet<String>()

        fun trackWorkKey(t: TrackItem): String =
            t.workKey?.takeIf { it.isNotBlank() } ?: MetadataSanitizer.computeWorkKey(t.title, t.artist)

        fun claimUnique(items: List<TrackItem>, maxCount: Int): List<TrackItem> {
            val out = mutableListOf<TrackItem>()
            for (t in items) {
                if (out.size >= maxCount) break
                if (t.id in tasteProfile.explicitlyBlockedTrackIds) continue
                val wk = trackWorkKey(t)
                if (wk.isNotEmpty() && wk in tasteProfile.explicitlyBlockedWorkKeys) continue
                if (t.id in seenIds) continue
                if (wk.isNotEmpty() && wk in seenWorkKeys) continue
                seenIds.add(t.id)
                if (wk.isNotEmpty()) seenWorkKeys.add(wk)
                out.add(t)
            }
            return out
        }

        // 1. Baru diputar
        val recentlyPlayed = claimUnique(history.map { it.track }, 10)

        val localPool = (offlineTracks + favorites + history.map { it.track }).distinctBy { it.id }
        val allCombined = (localPool + catalogPool).distinctBy { it.id }

        if (allCombined.isEmpty()) {
            return HomePersonalFeed(
                primaryAction = primaryAction,
                recentlyPlayed = recentlyPlayed,
                forYouTracks = emptyList(),
                artistSpotlightTitle = null,
                artistSpotlightTracks = emptyList(),
                isArtistSpotlightOnboardingOnly = false,
                discoverTracks = emptyList()
            )
        }

        val seedTrack = activeTrack
            ?: history.firstOrNull()?.track
            ?: favorites.firstOrNull()
            ?: catalogPool.firstOrNull()
            ?: allCombined.first()

        val seed = RecommendationSeed(
            trackId = seedTrack.id,
            title = seedTrack.title,
            artist = seedTrack.artist,
            category = seedTrack.category,
            durationMs = seedTrack.durationMs
        )
        val seedVibe = RecommendationEngine.classifyTrackVibe(
            seed.title, seed.artist, seed.category, seed.durationMs
        )
        val candidates = buildList {
            localPool.forEach { add(RecommendationCandidate(it, CandidateOrigin.LOCAL_LIBRARY)) }
            catalogPool.forEach { add(RecommendationCandidate(it, CandidateOrigin.EXPLORATION)) }
        }

        // 2. Plan artist spotlight FIRST so Dibuat untuk kamu does not starve Pilihanmu / Karena kamu mendengarkan,
        // while keeping display order: Baru diputar -> Dibuat untuk kamu -> Spotlight -> Temukan artis baru.
        val heardArtistNorm = tasteProfile.artistScores.entries
            .filter { it.value >= 1.0f }
            .maxByOrNull { it.value }?.key
            ?: history.firstOrNull()?.track?.artist?.let { MetadataSanitizer.extractPrimaryArtist(it) }?.takeIf { it.isNotEmpty() }
            ?: favorites.firstOrNull()?.artist?.let { MetadataSanitizer.extractPrimaryArtist(it) }?.takeIf { it.isNotEmpty() }

        val onboardingOnlyArtist = if (heardArtistNorm == null) {
            tasteProfile.onboardingArtists.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        } else null

        val targetNorm = heardArtistNorm ?: onboardingOnlyArtist?.let { MetadataSanitizer.extractPrimaryArtist(it) }
        val isOnboardingOnly = heardArtistNorm == null && onboardingOnlyArtist != null

        val targetDisplayName = when {
            isOnboardingOnly -> onboardingOnlyArtist
            targetNorm != null -> {
                history.firstOrNull { MetadataSanitizer.extractPrimaryArtist(it.track.artist) == targetNorm }?.track?.artist
                    ?: favorites.firstOrNull { MetadataSanitizer.extractPrimaryArtist(it.artist) == targetNorm }?.artist
                    ?: targetNorm.split(" ").joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } }
            }
            else -> null
        }

        val spotlightTracks = if (!targetNorm.isNullOrBlank()) {
            val relatedSet = RecommendationEngine.relatedArtistsFor(targetNorm).toSet()
            val directMatches = allCombined.filter { tr ->
                MetadataSanitizer.extractPrimaryArtist(tr.artist) == targetNorm
            }
            val relatedMatches = allCombined.filter { tr ->
                val primary = MetadataSanitizer.extractPrimaryArtist(tr.artist)
                primary != targetNorm && primary in relatedSet
            }
            val maxSpotlight = if (allCombined.size <= 10) {
                maxOf(directMatches.size, 2).coerceAtMost(4)
            } else {
                6
            }
            claimUnique(directMatches + relatedMatches, maxSpotlight)
        } else emptyList()

        val spotlightTitle = if (spotlightTracks.isNotEmpty() && !targetDisplayName.isNullOrBlank()) {
            if (isOnboardingOnly) "Pilihanmu · $targetDisplayName"
            else "Karena kamu mendengarkan $targetDisplayName"
        } else null

        // 3. Dibuat untuk kamu (deduplicated against Baru diputar and Spotlight works)
        val forYouRanked = RecommendationEngine.rankRecommendationsDetailed(
            seed = seed,
            seedVibe = seedVibe,
            candidates = candidates,
            excludedIds = seenIds.toSet(),
            excludedNormTitles = emptySet(),
            excludedWorkKeys = seenWorkKeys.toSet(),
            limit = 10,
            tasteProfile = tasteProfile,
            mode = RecommendationMode.BALANCED,
            hourOfDay = hourOfDay
        ).map { it.track }
        val forYou = claimUnique(forYouRanked, 8)

        // 4. Temukan artis baru (deduplicated against all above personal sections)
        val discoverRanked = RecommendationEngine.rankRecommendationsDetailed(
            seed = seed,
            seedVibe = seedVibe,
            candidates = candidates,
            excludedIds = seenIds.toSet(),
            excludedNormTitles = emptySet(),
            excludedWorkKeys = seenWorkKeys.toSet(),
            limit = 10,
            tasteProfile = tasteProfile,
            mode = RecommendationMode.EXPLORE,
            hourOfDay = hourOfDay
        ).filter { !tasteProfile.hasHistory || it.isNewArtist }.map { it.track }
        val discover = claimUnique(discoverRanked, 8)

        // 5. Favorit lama (verified last_played_at >= 30 days ago; separate favorites without verified timestamp)
        val forgottenRes = selectForgottenFavorites(favorites, history, nowEpochMs)
        val forgottenFavorites = claimUnique(forgottenRes.forgotten, 8)

        return HomePersonalFeed(
            primaryAction = primaryAction,
            recentlyPlayed = recentlyPlayed,
            forYouTracks = forYou,
            artistSpotlightTitle = spotlightTitle,
            artistSpotlightTracks = spotlightTracks,
            isArtistSpotlightOnboardingOnly = isOnboardingOnly,
            discoverTracks = discover,
            forgottenFavorites = forgottenFavorites,
            unverifiedFavoritesCount = forgottenRes.unverifiedTimestamp.size
        )
    }

    private fun buildPrimaryAction(
        activeTrack: TrackItem?,
        activePositionMs: Long,
        activeDurationMs: Long,
        history: List<PlayHistoryEntry>,
        favorites: List<TrackItem>,
        offlineTracks: List<TrackItem>,
        catalogPool: List<TrackItem>,
        tasteProfile: TasteProfile,
        isOfflineNoCatalog: Boolean
    ): HomePrimaryAction {
        if (activeTrack != null) {
            val dur = activeDurationMs.takeIf { it > 0L } ?: activeTrack.durationMs ?: 0L
            val fraction = if (!activeTrack.isLive && dur > 0L) {
                (activePositionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            } else null
            return HomePrimaryAction(
                title = activeTrack.title,
                subtitle = activeTrack.artist,
                buttonLabel = "Lanjutkan",
                artworkUrl = activeTrack.artworkUrl,
                progressFraction = fraction,
                isResumeSession = true
            )
        }

        if (isOfflineNoCatalog && offlineTracks.isNotEmpty()) {
            return HomePrimaryAction(
                title = "Unduhan offline",
                subtitle = "${offlineTracks.size} lagu siap diputar tanpa jaringan",
                buttonLabel = "Buka Unduhan",
                artworkUrl = offlineTracks.firstOrNull()?.artworkUrl,
                isOfflineFallback = true
            )
        }

        val concreteArtists = buildList {
            history.take(3).forEach { add(it.track.artist) }
            favorites.take(2).forEach { add(it.artist) }
            tasteProfile.onboardingArtists.take(3).forEach { add(it) }
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(3)

        val contextSubtitle = when {
            concreteArtists.isNotEmpty() && (history.isNotEmpty() || favorites.isNotEmpty()) ->
                "Berdasarkan ${concreteArtists.joinToString(", ")}"
            tasteProfile.onboardingArtists.isNotEmpty() ->
                "Pilihanmu: ${tasteProfile.onboardingArtists.take(3).joinToString(", ")}"
            catalogPool.isNotEmpty() -> {
                val sampleArtists = catalogPool.map { it.artist.trim() }.filter { it.isNotEmpty() }.distinct().take(3)
                if (sampleArtists.isNotEmpty()) "Mulai dari ${sampleArtists.joinToString(", ")}"
                else "${catalogPool.size} lagu siap diputar"
            }
            offlineTracks.isNotEmpty() -> "${offlineTracks.size} lagu offline siap diputar"
            else -> "Pilih lagu atau buka pencarian"
        }

        val leadArt = history.firstOrNull()?.track?.artworkUrl
            ?: favorites.firstOrNull()?.artworkUrl
            ?: catalogPool.firstOrNull()?.artworkUrl
            ?: offlineTracks.firstOrNull()?.artworkUrl

        return HomePrimaryAction(
            title = "Mulai Wave",
            subtitle = contextSubtitle,
            buttonLabel = "Mulai Wave",
            artworkUrl = leadArt,
            isResumeSession = false
        )
    }
}
