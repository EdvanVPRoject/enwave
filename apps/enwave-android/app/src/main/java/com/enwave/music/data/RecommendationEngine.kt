package com.enwave.music.data

import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.RecordingKind
import com.enwave.music.model.SessionEndReason
import com.enwave.music.model.TasteProfile
import com.enwave.music.model.TrackGenre
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackRegion
import com.enwave.music.model.TrackSource
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt

enum class TrackVibe {
    INDIE_ID,
    POP_ID,
    DJ_REMIX,
    LONG_MIX,
    JAZZ_ACOUSTIC,
    LOFI_CHILL,
    ROCK_ALT,
    RNB_HIPHOP,
    POP_GLOBAL,
    ELECTRONIC
}

enum class CandidateOrigin {
    RELATED_ARTIST,
    LOCAL_LIBRARY,
    SESSION_CONTEXT,
    EXPLORATION,
    FALLBACK
}

data class RecommendationCandidate(
    val track: TrackItem,
    val sourcePool: CandidateOrigin
)

data class RankedRecommendation(
    val track: TrackItem,
    val score: Double,
    val reason: String,
    val isNewArtist: Boolean,
    val sourcePool: CandidateOrigin
)

data class RecommendationSeed(
    val trackId: String,
    val title: String,
    val artist: String,
    val category: String?,
    val durationMs: Long?
)

/**
 * Single documented & tested configuration for A5 session context and adaptive exploration.
 * Identical thresholds are mirrored in Rust (`crates/enwave-core/src/recommendations.rs`)
 * and verified against `tests/fixtures/a5_personalization_cases.json`.
 */
object AdaptiveExplorationConfig {
    const val SESSION_INACTIVITY_BOUNDARY_MS = 30L * 60L * 1000L // 30 minutes
    const val MAX_SESSION_CONTEXT_TRACKS = 10
    const val EVALUATION_WINDOW_VALID_AUTOPLAY = 10
    const val MAX_DELTA_PER_EVALUATION = 1
    const val MIN_NEW_ARTIST_SAMPLES = 2
    const val DECREASE_REJECT_RATE = 0.60
    const val INCREASE_POSITIVE_RATE = 0.70
    const val SOFT_PENALTY_HALF_LIFE_DAYS = 14.0
    const val CROSS_BATCH_ARTIST_WINDOW = 10
    const val CROSS_BATCH_WORK_WINDOW = 20

    data class ModeBounds(val minPer10: Int, val basePer10: Int, val maxPer10: Int)

    fun boundsFor(mode: RecommendationMode): ModeBounds = when (mode) {
        RecommendationMode.SIMILAR -> ModeBounds(minPer10 = 0, basePer10 = 1, maxPer10 = 2)
        RecommendationMode.BALANCED -> ModeBounds(minPer10 = 1, basePer10 = 2, maxPer10 = 3)
        RecommendationMode.EXPLORE -> ModeBounds(minPer10 = 2, basePer10 = 4, maxPer10 = 5)
    }

    data class AutoPlayOutcome(
        val isNewArtist: Boolean,
        val satisfied: Boolean,
        val rejected: Boolean,
        val failed: Boolean = false
    )

    /**
     * Evaluates up to 10 valid (non-failed) autoplay outcomes and shifts exploration offset
     * by AT MOST +/- 1 slot, strictly clamped inside the selected mode's bounds.
     */
    fun evaluateNextOffset(
        mode: RecommendationMode,
        currentOffset: Int,
        outcomes: List<AutoPlayOutcome>
    ): Int {
        val valid = outcomes.filter { !it.failed }
        if (valid.size < EVALUATION_WINDOW_VALID_AUTOPLAY) return clampOffset(mode, currentOffset)
        val window = valid.take(EVALUATION_WINDOW_VALID_AUTOPLAY)
        val newArtistItems = window.filter { it.isNewArtist }
        if (newArtistItems.size < MIN_NEW_ARTIST_SAMPLES) return clampOffset(mode, currentOffset)

        val rejectedCount = newArtistItems.count { it.rejected }
        val positiveCount = newArtistItems.count { it.satisfied && !it.rejected }
        val rejectRate = rejectedCount.toDouble() / newArtistItems.size.toDouble()
        val positiveRate = positiveCount.toDouble() / newArtistItems.size.toDouble()

        val delta = when {
            rejectedCount >= MIN_NEW_ARTIST_SAMPLES && rejectRate >= DECREASE_REJECT_RATE -> -MAX_DELTA_PER_EVALUATION
            positiveCount >= MIN_NEW_ARTIST_SAMPLES && rejectedCount == 0 && positiveRate >= INCREASE_POSITIVE_RATE -> +MAX_DELTA_PER_EVALUATION
            else -> 0
        }
        return clampOffset(mode, currentOffset + delta)
    }

    fun clampOffset(mode: RecommendationMode, offset: Int): Int {
        val b = boundsFor(mode)
        return offset.coerceIn(b.minPer10 - b.basePer10, b.maxPer10 - b.basePer10)
    }

    fun effectiveTargetPer10(mode: RecommendationMode, offset: Int): Int {
        val b = boundsFor(mode)
        return (b.basePer10 + clampOffset(mode, offset)).coerceIn(b.minPer10, b.maxPer10)
    }

    fun applySoftPenaltyDecay(penalty: Double, updatedAtMs: Long, nowMs: Long): Float {
        if (penalty == 0.0) return 0f
        val ageDays = ((nowMs - updatedAtMs).coerceAtLeast(0L)).toDouble() / 86_400_000.0
        val decay = 0.5.pow(ageDays / SOFT_PENALTY_HALF_LIFE_DAYS)
        return (penalty * decay).toFloat()
    }
}

data class SessionRecordSample(
    val trackId: String,
    val artist: String,
    val vibe: String,
    val workKey: String?,
    val origin: QueueOrigin,
    val activePlayedMs: Long,
    val durationMs: Long,
    val endReason: SessionEndReason,
    val endedAtMs: Long
)

data class ActiveSessionContext(
    val artists: List<String>,
    val vibes: List<String>,
    val workKeys: List<String>,
    val artistWeights: Map<String, Float>,
    val vibeWeights: Map<String, Float>
)

object RecommendationEngine {

    /**
     * Extracts 5–10 eligible recent session tracks bounded by a 30-minute inactivity cutoff (PRD A5).
     * Weights explicit MANUAL choices & genuinely listened tracks higher while ignoring network failures.
     */
    fun extractActiveSessionContext(
        sessionsDesc: List<SessionRecordSample>,
        nowMs: Long
    ): ActiveSessionContext {
        if (sessionsDesc.isEmpty()) {
            return ActiveSessionContext(emptyList(), emptyList(), emptyList(), emptyMap(), emptyMap())
        }
        val artists = mutableListOf<String>()
        val vibes = mutableListOf<String>()
        val workKeys = mutableListOf<String>()
        val artistWeights = HashMap<String, Float>()
        val vibeWeights = HashMap<String, Float>()

        var anchorTimeMs = nowMs
        var collected = 0
        for (s in sessionsDesc) {
            if (collected >= AdaptiveExplorationConfig.MAX_SESSION_CONTEXT_TRACKS) break
            if (s.endReason == SessionEndReason.FAILED) continue
            // 30-minute inactivity boundary relative to previous session event (or nowMs for the most recent)
            if (anchorTimeMs > 0L && s.endedAtMs > 0L &&
                (anchorTimeMs - s.endedAtMs) > AdaptiveExplorationConfig.SESSION_INACTIVITY_BOUNDARY_MS
            ) {
                break
            }
            val ratio = if (s.durationMs > 0L) s.activePlayedMs.toDouble() / s.durationMs.toDouble() else 0.0
            val genuinelyListened = s.activePlayedMs >= 20_000L ||
                (s.durationMs in 1L..19_999L && ratio >= 0.70)
            val explicitPick = s.origin == QueueOrigin.MANUAL && s.activePlayedMs >= 8_000L
            if (!genuinelyListened && !explicitPick) continue

            if (s.endedAtMs > 0L) anchorTimeMs = s.endedAtMs
            val originMult = when (s.origin) {
                QueueOrigin.MANUAL -> 1.60f
                QueueOrigin.COLLECTION -> 1.15f
                QueueOrigin.AUTOPLAY -> 0.85f
            }
            val listenMult = if (genuinelyListened && (ratio >= 0.70 || s.activePlayedMs >= 45_000L)) 1.35f else 0.85f
            val recencyMult = 0.92f.pow(collected)
            val weight = originMult * listenMult * recencyMult

            val aNorm = MetadataSanitizer.extractPrimaryArtist(s.artist)
            if (aNorm.isNotEmpty()) {
                artists.add(aNorm)
                artistWeights[aNorm] = (artistWeights[aNorm] ?: 0f) + weight
            }
            if (s.vibe.isNotBlank()) {
                val vKey = s.vibe.uppercase()
                vibes.add(vKey)
                vibeWeights[vKey] = (vibeWeights[vKey] ?: 0f) + weight
            }
            s.workKey?.takeIf { it.isNotBlank() }?.let { workKeys.add(it) }
            collected++
        }
        return ActiveSessionContext(artists, vibes, workKeys, artistWeights, vibeWeights)
    }

    private val NOISE_WORDS = setOf(
        "dj", "remix", "jedag", "jedug", "koplo", "breakbeat", "funkot",
        "slowed", "reverb", "nightcore", "karaoke", "nonstop", "megamix",
        "mashup", "bootleg", "flip"
    )

    private val ID_ARTISTS = setOf(
        "fourtwnty", "hindia", "fiersa besari", "nadhif basalamah", "tulus",
        "bernadya", "sal priadi", "pamungkas", "juicy luicy", "payung teduh",
        "sheila on 7", "dewa 19", "mahalini", "lyodra", "tiara andini",
        "rizky febian", "febi putri", "feby putri", "feast", "reality club",
        "efek rumah kaca", "barasuara", "danilla", "ardhito pramono", "kunto aji", "nadin amizah",
        "raisya", "raisa", "isyana", "noah", "peterpan", "yovie", "kahitna", "float",
        "budi doremi", "virgoun", "last child", "for revenge", "denny caknan",
        "guyon waton", "ndarboy", "happy asmara"
    )

    private val ID_WORDS = setOf(
        "hati", "cinta", "rindu", "senja", "hujan", "malam", "tentang", "aku",
        "kamu", "kita", "untuk", "bersama", "pulang", "hilang", "luka", "bahagia",
        "selamanya", "doa", "bukan", "mangu", "runtuh", "nyaman", "evaluasi",
        "lantas", "sial", "komang", "jiwa", "lagu", "indonesia", "rehat", "sementara"
    )

    private val INDIE_ID_ARTISTS = setOf(
        "fourtwnty", "hindia", "fiersa besari", "payung teduh", "nadhif basalamah",
        "sal priadi", "pamungkas", "kunto aji", "nadin amizah", "danilla", "feast", "float",
        "efek rumah kaca", "reality club", "barasuara", "febi putri", "feby putri",
        "bernadya", "juicy luicy", "tulus"
    )

    private val INDIE_ID_TITLES = setOf(
        "mangu", "runtuh", "zona nyaman", "evaluasi", "secukupnya", "rehat", "sementara", "bertaut"
    )

    private val ELECTRONIC_ARTISTS = setOf(
        "martin garrix", "calvin harris", "alan walker", "avicii", "marshmello",
        "kygo", "skrillex", "tiesto", "david guetta", "zedd", "alesso", "illenium"
    )

    private val RNB_HIPHOP_ARTISTS = setOf(
        "drake", "the weeknd", "weeknd", "sza", "kendrick lamar", "travis scott",
        "frank ocean", "j cole", "post malone", "kanye west", "tyler the creator"
    )

    fun isRemixOrCoverNoise(title: String, artist: String): Boolean {
        val kind = MetadataSanitizer.classifyRecordingKind(title, artist, durationMs = null)
        return kind == RecordingKind.REMIX || kind == RecordingKind.LONG_MIX
    }

    fun detectRegion(title: String, artist: String): TrackRegion {
        val artistCredits = MetadataSanitizer.splitArtistCredits(artist)
        // Exact credit match prevents false positives like "Noah Kahan" matching Indonesian band "NOAH"
        if (artistCredits.any { it in ID_ARTISTS }) return TrackRegion.INDONESIA

        val titleWords = MetadataSanitizer.splitWords(title)
        if (titleWords.any { it in ID_WORDS }) return TrackRegion.INDONESIA

        // Multi-word Indonesian artists in combined text if uploader wasn't split cleanly
        val artistNorm = MetadataSanitizer.normalizeText(artist)
        if (ID_ARTISTS.any { it.contains(' ') && MetadataSanitizer.hasPhrase(artistNorm, it) }) {
            return TrackRegion.INDONESIA
        }

        if (artistCredits.isNotEmpty() || titleWords.isNotEmpty()) {
            return TrackRegion.GLOBAL
        }
        return TrackRegion.UNKNOWN
    }

    fun isIndonesianTrack(title: String, artist: String): Boolean {
        return detectRegion(title, artist) == TrackRegion.INDONESIA
    }

    fun detectGenre(title: String, artist: String): TrackGenre {
        val titleNorm = MetadataSanitizer.normalizeText(title)
        val artistNorm = MetadataSanitizer.normalizeText(artist)
        val combined = "$titleNorm $artistNorm".trim()
        val words = MetadataSanitizer.splitWords(combined)
        val artistCredits = MetadataSanitizer.splitArtistCredits(artist)

        if (MetadataSanitizer.hasToken(words, "lofi", "chillhop") ||
            MetadataSanitizer.hasPhrase(combined, "lo fi") ||
            MetadataSanitizer.hasPhrase(combined, "chill beats") ||
            MetadataSanitizer.hasToken(words, "study")
        ) {
            return TrackGenre.LOFI_CHILL
        }
        if (MetadataSanitizer.hasToken(words, "jazz", "acoustic", "akustik", "bossa", "piano")) {
            return TrackGenre.JAZZ_ACOUSTIC
        }
        if (MetadataSanitizer.hasToken(words, "rock", "metal", "punk", "grunge") ||
            artistCredits.any { it == "for revenge" || it == "arctic monkeys" || it == "radiohead" }
        ) {
            return TrackGenre.ROCK_ALT
        }
        if (artistCredits.any { it in INDIE_ID_ARTISTS } ||
            INDIE_ID_TITLES.any { titleNorm == it || MetadataSanitizer.hasPhrase(titleNorm, it) } ||
            MetadataSanitizer.hasToken(words, "indie")
        ) {
            return TrackGenre.INDIE
        }
        // Whole-token matching only! Never match substring "rap" inside "Photograph"
        if (MetadataSanitizer.hasToken(words, "rap", "hiphop", "rnb", "trap") ||
            MetadataSanitizer.hasPhrase(combined, "hip hop") ||
            artistCredits.any { it in RNB_HIPHOP_ARTISTS }
        ) {
            return TrackGenre.RNB_HIPHOP
        }
        if (MetadataSanitizer.hasToken(words, "edm", "house", "techno", "synth", "synthwave", "electronic") ||
            artistCredits.any { it in ELECTRONIC_ARTISTS }
        ) {
            return TrackGenre.ELECTRONIC
        }
        if (detectRegion(title, artist) == TrackRegion.INDONESIA || MetadataSanitizer.hasToken(words, "pop")) {
            return TrackGenre.POP
        }
        return TrackGenre.UNKNOWN
    }

    fun classifyTrackVibe(
        title: String,
        artist: String,
        category: String?,
        durationMs: Long?
    ): TrackVibe {
        val kind = MetadataSanitizer.classifyRecordingKind(
            title = title,
            artist = artist,
            durationMs = durationMs,
            explicitCategory = category
        )
        if (kind == RecordingKind.LONG_MIX || kind == RecordingKind.PLAYLIST) {
            return TrackVibe.LONG_MIX
        }
        if (kind == RecordingKind.REMIX) {
            return TrackVibe.DJ_REMIX
        }

        val region = detectRegion(title, artist)
        return when (detectGenre(title, artist)) {
            TrackGenre.LOFI_CHILL -> TrackVibe.LOFI_CHILL
            TrackGenre.JAZZ_ACOUSTIC -> TrackVibe.JAZZ_ACOUSTIC
            TrackGenre.ROCK_ALT -> TrackVibe.ROCK_ALT
            TrackGenre.INDIE -> if (region == TrackRegion.INDONESIA) TrackVibe.INDIE_ID else TrackVibe.POP_GLOBAL
            TrackGenre.RNB_HIPHOP -> TrackVibe.RNB_HIPHOP
            TrackGenre.ELECTRONIC -> TrackVibe.ELECTRONIC
            TrackGenre.POP, TrackGenre.UNKNOWN -> if (region == TrackRegion.INDONESIA) TrackVibe.POP_ID else TrackVibe.POP_GLOBAL
        }
    }

    fun buildContinuityQueries(seed: RecommendationSeed, vibe: TrackVibe): List<String> {
        val (_, cleanArtist) = MetadataSanitizer.cleanTitleForLyrics(seed.title, seed.artist)
        val artistNorm = MetadataSanitizer.normalizeText(cleanArtist)
        val queries = mutableListOf<String>()

        if (cleanArtist.isNotEmpty() && artistNorm != "artis" && artistNorm != "unknown") {
            queries.add(cleanArtist)
        }

        val peers = when (vibe) {
            TrackVibe.INDIE_ID -> listOf(
                "fourtwnty", "hindia", "fiersa besari", "payung teduh", "nadhif basalamah",
                "sal priadi", "pamungkas", "tulus", "juicy luicy", "bernadya"
            )
            TrackVibe.POP_ID -> listOf(
                "tulus", "bernadya", "mahalini", "juicy luicy",
                "rizky febian", "sheila on 7", "raisa", "lyodra"
            )
            TrackVibe.DJ_REMIX -> listOf("dj tiktok viral remix", "dj full bass remix", "breakbeat remix indonesia")
            TrackVibe.LONG_MIX -> listOf("nonstop mix playlist 1 jam", "compilation mix terbaru")
            TrackVibe.JAZZ_ACOUSTIC -> listOf("acoustic jazz chill", "bossa nova guitar", "indie acoustic")
            TrackVibe.LOFI_CHILL -> listOf("lofi hip hop chill", "chillhop instrumental", "ambient study beats")
            TrackVibe.ROCK_ALT -> listOf("alternative rock indie", "pop punk rock", "indie rock band")
            TrackVibe.RNB_HIPHOP -> listOf("rnb chill soul", "modern rnb hip hop", "melodic rap rnb")
            TrackVibe.ELECTRONIC -> listOf("melodic house electronic", "chill electronic synthwave", "indie electronic")
            TrackVibe.POP_GLOBAL -> listOf("indie pop hits", "chill pop vocal", "acoustic pop")
        }

        val seedHash = seed.title.fold(0) { acc, c -> acc + c.code }
        var added = 0
        for (i in peers.indices) {
            val p = peers[(seedHash + i) % peers.size]
            if (artistNorm.isEmpty() || (!artistNorm.contains(p) && !p.contains(artistNorm))) {
                queries.add(p)
                added++
                if (added >= 3) break
            }
        }
        return queries
    }

    fun relatedArtistsFor(artistNorm: String): List<String> {
        val norm = MetadataSanitizer.extractPrimaryArtist(artistNorm)
        if (norm.isEmpty()) return emptyList()
        val indieId = listOf(
            "fourtwnty", "hindia", "fiersa besari", "payung teduh", "nadhif basalamah",
            "sal priadi", "pamungkas", "kunto aji", "danilla", "float", "nadin amizah", "reality club"
        )
        val popId = listOf(
            "tulus", "bernadya", "mahalini", "juicy luicy", "rizky febian",
            "sheila on 7", "raisa", "lyodra", "tiara andini", "fabio asher", "yura yunita"
        )
        val globalPop = listOf(
            "the weeknd", "sza", "billie eilish", "bruno mars", "coldplay", "ed sheeran", "taylor swift", "dua lipa"
        )
        return when {
            norm in indieId -> indieId.filter { it != norm }
            norm in popId -> popId.filter { it != norm }
            norm in globalPop -> globalPop.filter { it != norm }
            else -> emptyList()
        }
    }

    /**
     * Groups alternate sources/uploads of the exact same recording (preserving distinct artists
     * with the same song title!) and attaches alternate source IDs to the best playable representative.
     */
    fun groupAlternateSources(tracks: List<TrackItem>): List<TrackItem> {
        val byKey = LinkedHashMap<String, MutableList<TrackItem>>()
        for (t in tracks) {
            val key = MetadataSanitizer.computeRecordingKey(t).ifEmpty { t.id }
            byKey.getOrPut(key) { mutableListOf() }.add(t)
        }
        return byKey.values.map { group ->
            if (group.size == 1) {
                group.first()
            } else {
                val best = group.maxWith(
                    compareBy<TrackItem> { it.source != TrackSource.ITUNES_PREVIEW }
                        .thenBy { it.source == TrackSource.OFFLINE }
                        .thenBy { it.source == TrackSource.ARCHIVE_FLAC }
                        .thenBy { it.qualityScore }
                )
                val alts = group.map { it.id }.filter { it != best.id }
                best.copy(alternateSourceIds = (best.alternateSourceIds + alts).distinct())
            }
        }
    }

    fun dedupByNormalizedTitle(tracks: List<TrackItem>): List<TrackItem> {
        return groupAlternateSources(tracks)
    }

    fun explorationQueryFor(vibe: TrackVibe, seed: RecommendationSeed): String {
        val options = when (vibe) {
            TrackVibe.INDIE_ID -> listOf("kunto aji", "float", "danilla", "reality club", "barasuara")
            TrackVibe.POP_ID -> listOf("ardhito pramono", "raisa", "isyana", "kahitna", "sal priadi")
            TrackVibe.DJ_REMIX -> listOf("house remix", "electronic remix", "indonesian remix")
            TrackVibe.LONG_MIX -> listOf("chill mixtape", "nonstop lounge mix")
            TrackVibe.JAZZ_ACOUSTIC -> listOf("bossa nova acoustic", "indie folk acoustic", "neo soul jazz")
            TrackVibe.LOFI_CHILL -> listOf("chillhop beats", "ambient instrumental", "jazzhop lofi")
            TrackVibe.ROCK_ALT -> listOf("dream pop rock", "shoegaze indie", "modern alt rock")
            TrackVibe.RNB_HIPHOP -> listOf("neo soul rnb", "alternative rnb", "chill hip hop")
            TrackVibe.ELECTRONIC -> listOf("melodic downtempo", "synthpop indie", "deep house melodic")
            TrackVibe.POP_GLOBAL -> listOf("indie pop bedroom", "alt pop vocal", "singer songwriter pop")
        }
        val hash = seed.title.fold(0) { acc, c -> acc + c.code }
        return options[hash % options.size]
    }

    private fun isAdjacentVibe(a: TrackVibe, b: TrackVibe): Boolean = when (a to b) {
        TrackVibe.INDIE_ID to TrackVibe.POP_ID,
        TrackVibe.POP_ID to TrackVibe.INDIE_ID,
        TrackVibe.INDIE_ID to TrackVibe.JAZZ_ACOUSTIC,
        TrackVibe.JAZZ_ACOUSTIC to TrackVibe.INDIE_ID,
        TrackVibe.JAZZ_ACOUSTIC to TrackVibe.LOFI_CHILL,
        TrackVibe.LOFI_CHILL to TrackVibe.JAZZ_ACOUSTIC,
        TrackVibe.POP_GLOBAL to TrackVibe.RNB_HIPHOP,
        TrackVibe.RNB_HIPHOP to TrackVibe.POP_GLOBAL,
        TrackVibe.POP_GLOBAL to TrackVibe.ROCK_ALT,
        TrackVibe.ROCK_ALT to TrackVibe.POP_GLOBAL,
        TrackVibe.ELECTRONIC to TrackVibe.POP_GLOBAL,
        TrackVibe.POP_GLOBAL to TrackVibe.ELECTRONIC,
        TrackVibe.ELECTRONIC to TrackVibe.DJ_REMIX,
        TrackVibe.DJ_REMIX to TrackVibe.ELECTRONIC -> true
        else -> false
    }

    private fun vibeReasonLabel(vibe: TrackVibe): String = when (vibe) {
        TrackVibe.INDIE_ID -> "Indie Indonesia senada"
        TrackVibe.POP_ID -> "Pop Indonesia senada"
        TrackVibe.DJ_REMIX -> "Remix senada"
        TrackVibe.LONG_MIX -> "Mix panjang senada"
        TrackVibe.JAZZ_ACOUSTIC -> "Nuansa akustik & jazz"
        TrackVibe.LOFI_CHILL -> "Nuansa santai & lofi"
        TrackVibe.ROCK_ALT -> "Rock & alternatif senada"
        TrackVibe.RNB_HIPHOP -> "R&B & hip-hop senada"
        TrackVibe.ELECTRONIC -> "Elektronik senada"
        TrackVibe.POP_GLOBAL -> "Pop global senada"
    }

    fun rankRecommendationsDetailed(
        seed: RecommendationSeed,
        seedVibe: TrackVibe,
        candidates: List<RecommendationCandidate>,
        excludedIds: Set<String>,
        excludedNormTitles: Set<String>,
        excludedWorkKeys: Set<String> = emptySet(),
        limit: Int,
        tasteProfile: TasteProfile = TasteProfile.EMPTY,
        mode: RecommendationMode = RecommendationMode.BALANCED,
        hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    ): List<RankedRecommendation> {
        if (limit <= 0) return emptyList()
        val seedWorkKey = MetadataSanitizer.computeWorkKey(seed.title, seed.artist)
        val seedNormTitle = MetadataSanitizer.normalizeText(
            MetadataSanitizer.cleanTitleForLyrics(seed.title, seed.artist).first
        )
        val seedNormArtist = MetadataSanitizer.extractPrimaryArtist(seed.artist)
        val seedRegion = detectRegion(seed.title, seed.artist)
        val seedIsRemixOrMix = seedVibe == TrackVibe.DJ_REMIX || seedVibe == TrackVibe.LONG_MIX

        // 1. Uniform filtering BEFORE dedup + per-source pool cap
        val perSourceCap = limit.coerceAtLeast(6) * 2
        val sourceCounts = HashMap<CandidateOrigin, Int>()
        val originByTrackId = HashMap<String, CandidateOrigin>()
        val eligibleTracks = mutableListOf<TrackItem>()

        for (cand in candidates) {
            val t = cand.track
            if (t.id == seed.trackId ||
                t.id in excludedIds ||
                t.id in tasteProfile.penalizedTrackIds ||
                t.id in tasteProfile.explicitlyBlockedTrackIds ||
                t.id in tasteProfile.coolingDownTrackIds
            ) {
                continue
            }
            if (t.isLive ||
                t.source == TrackSource.ITUNES_PREVIEW ||
                t.source == TrackSource.YOUTUBE ||
                t.recordingKind == RecordingKind.PREVIEW ||
                t.streamUrl.startsWith("playlist:")
            ) {
                continue
            }
            if (t.qualityScore < 28) continue

            val candWorkKey = t.workKey?.takeIf { it.isNotBlank() }
                ?: MetadataSanitizer.computeWorkKey(t.title, t.artist)
            if (candWorkKey.isNotEmpty() &&
                (candWorkKey == seedWorkKey ||
                    candWorkKey in excludedWorkKeys ||
                    candWorkKey in tasteProfile.explicitlyBlockedWorkKeys)
            ) {
                continue
            }
            val (cleanCt, _) = MetadataSanitizer.cleanTitleForLyrics(t.title, t.artist)
            val candNormTitle = MetadataSanitizer.normalizeText(cleanCt)
            if (candNormTitle.isEmpty()) continue
            if (candNormTitle == seedNormTitle && MetadataSanitizer.extractPrimaryArtist(t.artist) == seedNormArtist) {
                continue
            }
            if (candNormTitle in excludedNormTitles) continue

            val curSourceCount = sourceCounts.getOrDefault(cand.sourcePool, 0)
            if (curSourceCount >= perSourceCap) continue
            sourceCounts[cand.sourcePool] = curSourceCount + 1
            originByTrackId.putIfAbsent(t.id, cand.sourcePool)
            eligibleTracks.add(t)
        }

        // 2. Group alternate sources of the same recording AFTER filtering
        val grouped = groupAlternateSources(eligibleTracks)

        val hasTasteHistory = tasteProfile.hasHistory ||
            tasteProfile.artistScores.isNotEmpty() ||
            tasteProfile.vibeScores.isNotEmpty()
        val effectiveSessionArtistWeights: Map<String, Float> =
            if (tasteProfile.recentSessionArtistWeights.isNotEmpty()) {
                tasteProfile.recentSessionArtistWeights
            } else {
                val m = HashMap<String, Float>()
                tasteProfile.recentSessionArtists.forEachIndexed { idx, a ->
                    val norm = MetadataSanitizer.extractPrimaryArtist(a)
                    if (norm.isNotEmpty()) m[norm] = (m[norm] ?: 0f) + (1.0f * 0.92f.pow(idx))
                }
                m
            }
        val effectiveSessionVibeWeights: Map<String, Float> =
            if (tasteProfile.recentSessionVibeWeights.isNotEmpty()) {
                tasteProfile.recentSessionVibeWeights
            } else {
                val m = HashMap<String, Float>()
                tasteProfile.recentSessionVibes.forEachIndexed { idx, v ->
                    val k = v.uppercase()
                    if (k.isNotEmpty()) m[k] = (m[k] ?: 0f) + (1.0f * 0.92f.pow(idx))
                }
                m
            }
        val hasSessionContext = effectiveSessionArtistWeights.isNotEmpty() || effectiveSessionVibeWeights.isNotEmpty()
        val maxSessionArtistW = effectiveSessionArtistWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val maxSessionVibeW = effectiveSessionVibeWeights.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val sessionTotalSignal = effectiveSessionArtistWeights.values.sum() + effectiveSessionVibeWeights.values.sum()
        val sessionRelatedArtists = effectiveSessionArtistWeights.keys
            .flatMap { relatedArtistsFor(it) }
            .toSet()
        val onboardingArtistsNorm = tasteProfile.onboardingArtists
            .map { MetadataSanitizer.extractPrimaryArtist(it) }
            .filter { it.isNotEmpty() }
            .toSet()

        data class ScoredCandidate(
            val track: TrackItem,
            val score: Double,
            val musicSim: Double,
            val vibe: TrackVibe,
            val isNewArtist: Boolean,
            val reason: String,
            val sourcePool: CandidateOrigin
        )

        val scored = grouped.mapNotNull { cand ->
            val sourcePool = originByTrackId[cand.id] ?: CandidateOrigin.RELATED_ARTIST
            val candVibe = classifyTrackVibe(cand.title, cand.artist, cand.category, cand.durationMs)
            val candRegion = detectRegion(cand.title, cand.artist)
            val candKind = if (cand.recordingKind != RecordingKind.UNKNOWN) {
                cand.recordingKind
            } else {
                MetadataSanitizer.classifyRecordingKind(
                    cand.title, cand.artist, cand.durationMs, explicitCategory = cand.category
                )
            }
            val candIsNoise = candKind == RecordingKind.REMIX || candKind == RecordingKind.LONG_MIX

            if (!seedIsRemixOrMix &&
                (candIsNoise || candVibe == TrackVibe.DJ_REMIX || candVibe == TrackVibe.LONG_MIX ||
                    (cand.durationMs != null && cand.durationMs >= 600_000L))
            ) {
                return@mapNotNull null
            }
            if (seedVibe == TrackVibe.DJ_REMIX && candVibe != TrackVibe.DJ_REMIX) {
                return@mapNotNull null
            }

            val candArtist = MetadataSanitizer.extractPrimaryArtist(cand.artist)
            val isNewArtist = candArtist.isNotEmpty() &&
                candArtist != seedNormArtist &&
                candArtist !in tasteProfile.knownHeardArtists &&
                candArtist !in tasteProfile.artistScores.keys &&
                candArtist !in effectiveSessionArtistWeights.keys

            // Signal 1: Music similarity (weight 0.30) — no fabricated BPM/energy
            var musicSim = when {
                candVibe == seedVibe -> 0.78
                isAdjacentVibe(seedVibe, candVibe) -> 0.56
                else -> 0.22
            }
            if (seedRegion == candRegion && seedRegion != TrackRegion.UNKNOWN) {
                musicSim += 0.12
            } else if (seedRegion != TrackRegion.UNKNOWN && candRegion != TrackRegion.UNKNOWN) {
                musicSim -= 0.14
            }
            if (!seedIsRemixOrMix && cand.durationMs != null) {
                if (cand.durationMs in 120_000L..450_000L) musicSim += 0.06
                else if (cand.durationMs < 60_000L) musicSim -= 0.35
            }
            if (candKind == RecordingKind.ORIGINAL) musicSim += 0.05
            musicSim += ((cand.credibilityScore - 50) * 0.002)
            musicSim = musicSim.coerceIn(0.0, 1.0)

            // Signal 2: Long-term taste (weight 0.25) — active uniformly when user has history OR onboarding picks
            val hasLongTermSignal = hasTasteHistory || onboardingArtistsNorm.isNotEmpty()
            val artistScore = tasteProfile.artistScores[candArtist]
            val vibeScore = tasteProfile.vibeScores[candVibe.name]
            val isOnboardingArtist = candArtist in onboardingArtistsNorm
            val tasteSig: Double? = if (hasLongTermSignal) {
                when {
                    hasTasteHistory && (artistScore != null || vibeScore != null) -> {
                        val aNorm = (((artistScore ?: 0f) + 8.0) / 16.0).coerceIn(0.0, 1.0)
                        val vNorm = (((vibeScore ?: 0f) + 6.0) / 12.0).coerceIn(0.0, 1.0)
                        val base = (0.68 * aNorm + 0.32 * vNorm).coerceIn(0.0, 1.0)
                        if (isOnboardingArtist) maxOf(base, 0.92) else base
                    }
                    isOnboardingArtist -> 0.96
                    else -> 0.45
                }
            } else null

            // Signal 3: Weighted short-term 5–10 track session context (30-min boundary)
            val sessionSig: Double? = if (hasSessionContext) {
                val aW = effectiveSessionArtistWeights[candArtist] ?: 0f
                val vW = effectiveSessionVibeWeights[candVibe.name] ?: 0f
                val isRelatedPeer = candArtist.isNotEmpty() && candArtist in sessionRelatedArtists
                when {
                    aW > 0f && vW > 0f -> (0.88 + 0.12 * (aW / maxSessionArtistW)).coerceAtMost(1.0)
                    aW > 0f -> (0.82 + 0.12 * (aW / maxSessionArtistW)).coerceAtMost(0.96)
                    vW > 0f && isRelatedPeer -> (0.84 + 0.10 * (vW / maxSessionVibeW)).coerceAtMost(0.95)
                    vW > 0f -> (0.76 + 0.12 * (vW / maxSessionVibeW)).coerceAtMost(0.90)
                    isRelatedPeer -> 0.72
                    else -> 0.18
                }
            } else null

            // Signal 4: Artist affinity (weight 0.10) — active uniformly when history or onboarding exists
            val affinitySig: Double? = if (hasLongTermSignal) {
                when {
                    artistScore != null -> (((artistScore + 6.0) / 14.0)).coerceIn(0.0, 1.0)
                    isOnboardingArtist -> 0.96
                    sourcePool == CandidateOrigin.RELATED_ARTIST || sourcePool == CandidateOrigin.LOCAL_LIBRARY -> 0.58
                    else -> 0.45
                }
            } else null

            // Signal 5: Discovery / exploration (weight 0.10, active ONLY once history exists)
            val discoverySig: Double? = if (hasTasteHistory) {
                when (mode) {
                    RecommendationMode.SIMILAR -> if (isNewArtist) 0.20 else 0.88
                    RecommendationMode.BALANCED -> if (isNewArtist) 0.65 else 0.58
                    RecommendationMode.EXPLORE -> when {
                        isNewArtist && musicSim >= 0.45 -> 0.98
                        isNewArtist -> 0.40
                        else -> 0.30
                    }
                }
            } else null

            // Signal 6: Time-of-day mood context (weight 0.05)
            val isLateNight = hourOfDay >= 22 || hourOfDay <= 5
            val timeSig = when {
                isLateNight && candVibe in setOf(TrackVibe.LOFI_CHILL, TrackVibe.JAZZ_ACOUSTIC, TrackVibe.INDIE_ID) -> 0.85
                !isLateNight && hourOfDay in 7..17 && candVibe in setOf(TrackVibe.POP_ID, TrackVibe.POP_GLOBAL, TrackVibe.ELECTRONIC) -> 0.80
                else -> 0.50
            }

            // Renormalize active weights cleanly when signals are missing;
            // coherent recent mood shift strengthens session context WITHOUT erasing long-term profile
            val dynamicSessionWeight = if (hasSessionContext && sessionTotalSignal >= 3.0f) 0.38 else 0.20
            var weightedSum = 0.30 * musicSim + 0.05 * timeSig
            var totalWeight = 0.35
            if (tasteSig != null) { weightedSum += 0.25 * tasteSig; totalWeight += 0.25 }
            if (sessionSig != null) { weightedSum += dynamicSessionWeight * sessionSig; totalWeight += dynamicSessionWeight }
            if (affinitySig != null) { weightedSum += 0.10 * affinitySig; totalWeight += 0.10 }
            if (discoverySig != null) { weightedSum += 0.10 * discoverySig; totalWeight += 0.10 }

            var finalScore = weightedSum / totalWeight
            if (cand.source == TrackSource.OFFLINE || cand.source == TrackSource.ARCHIVE_FLAC || cand.source == TrackSource.AUDIUS) {
                finalScore += 0.03
            }

            // A5 Soft decaying penalties ("Kurangi lagu seperti ini" / "Kurangi artis ini") — NEVER hard block!
            val candWk = cand.workKey?.takeIf { it.isNotBlank() }
                ?: MetadataSanitizer.computeWorkKey(cand.title, cand.artist)
            val softWorkPenalty = tasteProfile.softPenalizedWorkKeys[candWk] ?: 0f
            val softArtistPenalty = tasteProfile.softPenalizedArtists[candArtist] ?: 0f
            if (softWorkPenalty < 0f) {
                finalScore += (softWorkPenalty * 0.08).coerceAtLeast(-0.35)
            }
            if (softArtistPenalty < 0f) {
                finalScore += (softArtistPenalty * 0.07).coerceAtLeast(-0.32)
            }

            // Evidence-grounded short reason (never claims genre/tempo/affinity without evidence)
            val detectedGenre = detectGenre(cand.title, cand.artist)
            val matchedSession = hasSessionContext && (
                (effectiveSessionArtistWeights[candArtist] ?: 0f) > 0f ||
                (effectiveSessionVibeWeights[candVibe.name] ?: 0f) > 0f
            )
            val reason = when {
                matchedSession && sessionTotalSignal >= 2.0f -> "Cocok dengan sesi terakhirmu"
                hasTasteHistory && (artistScore ?: 0f) >= 2.0f -> "Artis yang sering kamu putar"
                candArtist in onboardingArtistsNorm -> "Sesuai artis pilihanmu"
                isNewArtist && hasTasteHistory -> "Artis baru untukmu"
                sourcePool == CandidateOrigin.LOCAL_LIBRARY -> "Dari pustakamu yang senada"
                matchedSession -> "Cocok dengan sesi terakhirmu"
                detectedGenre != TrackGenre.UNKNOWN -> vibeReasonLabel(candVibe)
                candArtist.isNotEmpty() && candArtist == seedNormArtist -> "Dari artis yang sama"
                else -> "Sesuai lagu sebelumnya"
            }

            ScoredCandidate(
                track = cand,
                score = finalScore,
                musicSim = musicSim,
                vibe = candVibe,
                isNewArtist = isNewArtist,
                reason = reason,
                sourcePool = sourcePool
            )
        }.sortedByDescending { it.score }

        // 3. Diversity, cross-batch sliding window (max 2/artist in 10, max 1/work in 20) & adaptive exploration quota
        val effectivePer10 = AdaptiveExplorationConfig.effectiveTargetPer10(mode, tasteProfile.explorationSlotOffset)
        val (targetNew, maxNew) = if (!hasTasteHistory) {
            0 to limit
        } else {
            val scaledTarget = ((limit * effectivePer10) / 10.0).roundToInt().coerceIn(0, limit)
            when (mode) {
                RecommendationMode.SIMILAR -> {
                    val cap = ceil((limit * effectivePer10) / 10.0).toInt().coerceAtMost(limit)
                    0 to cap
                }
                RecommendationMode.BALANCED -> {
                    val t = scaledTarget.coerceAtLeast(if (effectivePer10 > 0) 1 else 0)
                    t to (t + 1).coerceAtMost(limit)
                }
                RecommendationMode.EXPLORE -> {
                    val t = scaledTarget.coerceAtLeast(if (effectivePer10 >= 2) 2 else effectivePer10).coerceAtMost(limit)
                    t to limit
                }
            }
        }

        val chosen = mutableListOf<RankedRecommendation>()
        val usedIds = HashSet<String>()
        val seenWorks = HashSet<String>(excludedWorkKeys).apply {
            addAll(tasteProfile.recentAutoPlayWorkKeys.take(AdaptiveExplorationConfig.CROSS_BATCH_WORK_WINDOW))
        }
        val artistCounts = HashMap<String, Int>()
        val crossBatchCarry = (AdaptiveExplorationConfig.CROSS_BATCH_ARTIST_WINDOW - limit).coerceAtLeast(0)
        for (a in tasteProfile.recentAutoPlayArtists.takeLast(crossBatchCarry)) {
            val norm = MetadataSanitizer.extractPrimaryArtist(a)
            if (norm.isNotEmpty()) {
                artistCounts[norm] = (artistCounts[norm] ?: 0) + 1
            }
        }
        var newArtistCount = 0
        var lastArtist = tasteProfile.recentAutoPlayArtists.lastOrNull()
            ?.let { MetadataSanitizer.extractPrimaryArtist(it) }
            ?.takeIf { it.isNotEmpty() }
            ?: seedNormArtist

        fun tryPick(
            cand: ScoredCandidate,
            allowBackToBack: Boolean,
            maxPerArtist: Int,
            allowDistantGenre: Boolean,
            enforceNewCap: Boolean,
            requireNewOnly: Boolean
        ): Boolean {
            if (chosen.size >= limit || cand.track.id in usedIds) return false
            if (!allowDistantGenre &&
                cand.vibe != seedVibe &&
                !isAdjacentVibe(seedVibe, cand.vibe) &&
                (effectiveSessionVibeWeights[cand.vibe.name] ?: 0f) <= 0f
            ) return false
            if (requireNewOnly && (!cand.isNewArtist || cand.musicSim < 0.45)) return false
            if (enforceNewCap && cand.isNewArtist && newArtistCount >= maxNew) return false

            val wKey = cand.track.workKey?.takeIf { it.isNotBlank() }
                ?: MetadataSanitizer.computeWorkKey(cand.track.title, cand.track.artist)
            if (wKey.isNotEmpty() && wKey in seenWorks) return false

            val aKey = MetadataSanitizer.extractPrimaryArtist(cand.track.artist)
            val cnt = artistCounts.getOrDefault(aKey, 0)
            if (cnt >= maxPerArtist) return false
            if (!allowBackToBack && aKey.isNotEmpty() && aKey == lastArtist) return false

            usedIds.add(cand.track.id)
            if (wKey.isNotEmpty()) seenWorks.add(wKey)
            artistCounts[aKey] = cnt + 1
            if (cand.isNewArtist) newArtistCount++
            lastArtist = aKey
            chosen.add(
                RankedRecommendation(
                    track = cand.track,
                    score = cand.score,
                    reason = cand.reason,
                    isNewArtist = cand.isNewArtist,
                    sourcePool = cand.sourcePool
                )
            )
            return true
        }

        if (targetNew > 0) {
            val familiars = scored.filter { !it.isNewArtist }
            val newcomers = scored.filter { it.isNewArtist && it.musicSim >= 0.45 }
            var fi = 0
            var ni = 0
            val stride = (limit / targetNew.coerceAtLeast(1)).coerceAtLeast(2)
            var slot = 0
            while (chosen.size < limit && (fi < familiars.size || ni < newcomers.size) && slot < limit * 4) {
                val pickNewTurn = newArtistCount < targetNew && ((slot + 1) % stride == 0 || fi >= familiars.size)
                if (pickNewTurn) {
                    var picked = false
                    while (ni < newcomers.size) {
                        if (tryPick(newcomers[ni++], false, 2, false, true, true)) { picked = true; break }
                    }
                    if (!picked) {
                        while (fi < familiars.size) {
                            if (tryPick(familiars[fi++], false, 2, false, true, false)) break
                        }
                    }
                } else {
                    var picked = false
                    while (fi < familiars.size) {
                        if (tryPick(familiars[fi++], false, 2, false, true, false)) { picked = true; break }
                    }
                    if (!picked) {
                        while (ni < newcomers.size) {
                            if (tryPick(newcomers[ni++], false, 2, false, true, true)) break
                        }
                    }
                }
                slot++
            }
        } else {
            for (c in scored) {
                tryPick(c, false, 2, false, true, false)
                if (chosen.size >= limit) break
            }
        }

        // Pass 2: expand to adjacent/distant genre & allow back-to-back while keeping max 2/artist & new cap
        if (chosen.size < limit) {
            for (c in scored) {
                tryPick(c, true, 2, true, true, false)
                if (chosen.size >= limit) break
            }
        }

        // Pass 2b: relax new-artist cap BEFORE relaxing max 2/artist across the 10-track sliding window!
        if (chosen.size < limit) {
            for (c in scored) {
                tryPick(c, true, 2, true, false, false)
                if (chosen.size >= limit) break
            }
        }

        // Pass 3: sparse pool fallback — relax artist variety BEFORE repeating works,
        // while ALWAYS honoring explicit blocks, previews, cooldowns, live radio, and work uniqueness!
        if (chosen.size < limit) {
            for (c in scored) {
                tryPick(c, true, limit, true, false, false)
                if (chosen.size >= limit) break
            }
        }

        return chosen
    }

    fun rankRecommendations(
        seed: RecommendationSeed,
        seedVibe: TrackVibe,
        candidates: List<TrackItem>,
        excludedIds: Set<String>,
        excludedNormTitles: Set<String>,
        limit: Int,
        tasteProfile: TasteProfile = TasteProfile.EMPTY,
        hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    ): List<TrackItem> {
        val wrapped = candidates.map { RecommendationCandidate(it, CandidateOrigin.RELATED_ARTIST) }
        return rankRecommendationsDetailed(
            seed = seed,
            seedVibe = seedVibe,
            candidates = wrapped,
            excludedIds = excludedIds,
            excludedNormTitles = excludedNormTitles,
            limit = limit,
            tasteProfile = tasteProfile,
            mode = RecommendationMode.BALANCED,
            hourOfDay = hourOfDay
        ).map { it.track }
    }
}
