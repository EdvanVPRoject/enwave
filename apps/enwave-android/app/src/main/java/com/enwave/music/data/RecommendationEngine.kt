package com.enwave.music.data

import com.enwave.music.model.TasteProfile
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import java.util.Calendar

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

data class RecommendationSeed(
    val trackId: String,
    val title: String,
    val artist: String,
    val category: String?,
    val durationMs: Long?
)

object RecommendationEngine {

    private val NOISE_WORDS = setOf(
        "dj", "remix", "jedag", "jedug", "koplo", "breakbeat", "funkot",
        "slowed", "reverb", "nightcore", "karaoke", "nonstop", "megamix",
        "mashup", "bootleg", "flip"
    )

    private val ID_ARTISTS = listOf(
        "fourtwnty", "hindia", "fiersa besari", "nadhif basalamah", "tulus",
        "bernadya", "sal priadi", "pamungkas", "juicy luicy", "payung teduh",
        "sheila on 7", "dewa 19", "mahalini", "lyodra", "tiara andini",
        "rizky febian", "febi putri", "feast", "reality club", "efek rumah kaca",
        "barasuara", "danilla", "ardhito pramono", "kunto aji", "raisya",
        "raisa", "isyana", "noah", "peterpan", "yovie", "kahitna",
        "budi doremi", "virgoun", "last child", "for revenge", "denny caknan",
        "guyon waton", "ndarboy", "happy asmara"
    )

    private val ID_WORDS = setOf(
        "hati", "cinta", "rindu", "senja", "hujan", "malam", "tentang", "aku",
        "kamu", "kita", "untuk", "bersama", "pulang", "hilang", "luka", "bahagia",
        "selamanya", "doa", "bukan", "mangu", "runtuh", "nyaman", "evaluasi",
        "lantas", "sial", "komang", "jiwa", "lagu", "indonesia"
    )

    private val INDIE_ID_MARKERS = listOf(
        "fourtwnty", "hindia", "fiersa besari", "payung teduh", "nadhif basalamah",
        "sal priadi", "pamungkas", "kunto aji", "danilla", "feast",
        "efek rumah kaca", "reality club", "barasuara", "febi putri", "bernadya",
        "juicy luicy", "tulus", "mangu", "runtuh", "zona nyaman", "evaluasi", "secukupnya"
    )

    fun isRemixOrCoverNoise(title: String, artist: String): Boolean {
        val text = "${MetadataSanitizer.normalizeText(title)} ${MetadataSanitizer.normalizeText(artist)}"
        val words = text.split(' ').filter { it.isNotEmpty() }
        return words.any { it in NOISE_WORDS } ||
            text.contains("sped up") ||
            text.contains("speed up") ||
            text.contains("1 jam") ||
            text.contains("1 hour") ||
            text.contains("full bass")
    }

    fun isIndonesianTrack(title: String, artist: String): Boolean {
        val combined = "${MetadataSanitizer.normalizeText(title)} ${MetadataSanitizer.normalizeText(artist)}"
        if (ID_ARTISTS.any { combined.contains(it) }) return true
        val words = combined.split(' ')
        return words.any { it in ID_WORDS }
    }

    fun classifyTrackVibe(
        title: String,
        artist: String,
        category: String?,
        durationMs: Long?
    ): TrackVibe {
        val combined = "${MetadataSanitizer.normalizeText(title)} ${MetadataSanitizer.normalizeText(artist)}"
        val catLow = category?.lowercase().orEmpty()

        if ((durationMs != null && durationMs >= 15 * 60 * 1000L) || catLow.contains("mix")) {
            return TrackVibe.LONG_MIX
        }
        if (isRemixOrCoverNoise(title, artist) || catLow.contains("remix") || catLow.contains("dj")) {
            return TrackVibe.DJ_REMIX
        }
        if (combined.contains("lofi") || combined.contains("lo fi") || combined.contains("chill beats") || combined.contains("study")) {
            return TrackVibe.LOFI_CHILL
        }
        if (combined.contains("jazz") || combined.contains("acoustic") || combined.contains("akustik") || combined.contains("bossa") || combined.contains("piano")) {
            return TrackVibe.JAZZ_ACOUSTIC
        }
        if (combined.contains("rock") || combined.contains("metal") || combined.contains("punk") || combined.contains("grunge") || combined.contains("for revenge")) {
            return TrackVibe.ROCK_ALT
        }
        if (INDIE_ID_MARKERS.any { combined.contains(it) }) {
            return TrackVibe.INDIE_ID
        }
        if (isIndonesianTrack(title, artist)) {
            return TrackVibe.POP_ID
        }
        if (combined.contains("rap") || combined.contains("hip hop") || combined.contains("hiphop") || combined.contains("rnb") || combined.contains("trap") || combined.contains("drake") || combined.contains("weeknd") || combined.contains("sza")) {
            return TrackVibe.RNB_HIPHOP
        }
        if (combined.contains("edm") || combined.contains("house") || combined.contains("techno") || combined.contains("synth") || combined.contains("electronic")) {
            return TrackVibe.ELECTRONIC
        }
        return TrackVibe.POP_GLOBAL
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

    fun dedupByNormalizedTitle(tracks: List<TrackItem>): List<TrackItem> {
        val seen = HashSet<String>()
        return tracks.filter { t ->
            val (cleanT, _) = MetadataSanitizer.cleanTitleForLyrics(t.title, t.artist)
            val key = MetadataSanitizer.normalizeText(cleanT)
            if (key.isEmpty()) true else seen.add(key)
        }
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
        val seedNormTitle = MetadataSanitizer.normalizeText(
            MetadataSanitizer.cleanTitleForLyrics(seed.title, seed.artist).first
        )
        val seedNormArtist = MetadataSanitizer.normalizeText(seed.artist)
        val seedIsId = isIndonesianTrack(seed.title, seed.artist)
        val seedIsRemixOrMix = seedVibe == TrackVibe.DJ_REMIX || seedVibe == TrackVibe.LONG_MIX

        val scored = dedupByNormalizedTitle(candidates).mapNotNull { cand ->
            if (cand.id == seed.trackId || cand.id in excludedIds || cand.id in tasteProfile.penalizedTrackIds) {
                return@mapNotNull null
            }
            if (cand.isLive || cand.source == TrackSource.ITUNES_PREVIEW || cand.source == TrackSource.YOUTUBE) {
                return@mapNotNull null
            }
            if (cand.qualityScore < 28) {
                return@mapNotNull null
            }
            val (cleanCt, _) = MetadataSanitizer.cleanTitleForLyrics(cand.title, cand.artist)
            val candNormTitle = MetadataSanitizer.normalizeText(cleanCt)
            if (candNormTitle.isEmpty() || candNormTitle == seedNormTitle || candNormTitle in excludedNormTitles) {
                return@mapNotNull null
            }

            val candVibe = classifyTrackVibe(cand.title, cand.artist, cand.category, cand.durationMs)
            val candIsId = isIndonesianTrack(cand.title, cand.artist)
            val candIsNoise = isRemixOrCoverNoise(cand.title, cand.artist)

            var score = 10

            // 1. Strict anti-jump filter
            if (!seedIsRemixOrMix) {
                if (candIsNoise || candVibe == TrackVibe.DJ_REMIX) score -= 90
                if (candVibe == TrackVibe.LONG_MIX || (cand.durationMs != null && cand.durationMs >= 600_000L)) {
                    score -= 80
                }
            } else if (seedVibe == TrackVibe.DJ_REMIX && candVibe != TrackVibe.DJ_REMIX) {
                score -= 45
            }

            // 2. Genre / Vibe cohesion
            score += when {
                candVibe == seedVibe -> 42
                (seedVibe == TrackVibe.INDIE_ID && candVibe == TrackVibe.POP_ID) ||
                    (seedVibe == TrackVibe.POP_ID && candVibe == TrackVibe.INDIE_ID) ||
                    (seedVibe == TrackVibe.JAZZ_ACOUSTIC && candVibe == TrackVibe.LOFI_CHILL) ||
                    (seedVibe == TrackVibe.LOFI_CHILL && candVibe == TrackVibe.JAZZ_ACOUSTIC) ||
                    (seedVibe == TrackVibe.POP_GLOBAL && candVibe == TrackVibe.RNB_HIPHOP) ||
                    (seedVibe == TrackVibe.RNB_HIPHOP && candVibe == TrackVibe.POP_GLOBAL) -> 18
                else -> -25
            }

            // 3. Language / regional continuity
            score += if (seedIsId == candIsId) 24 else -18

            // 4. Compatible duration band
            if (!seedIsRemixOrMix && cand.durationMs != null) {
                if (cand.durationMs in 120_000L..450_000L) score += 16
                else if (cand.durationMs < 60_000L) score -= 50
            }

            // 5. Native audio stream boost + Audio Quality Score
            score += when (cand.source) {
                TrackSource.OFFLINE -> 26
                TrackSource.ARCHIVE_FLAC -> 24
                TrackSource.AUDIUS -> 18
                else -> 0
            }
            score += ((cand.qualityScore - 50) * 0.9).toInt()

            // 6. Behavioral Taste Profile (YouTube Music-style learned affinity & skip penalty)
            val candNormArtist = MetadataSanitizer.normalizeText(cand.artist)
            val artistAffinity = tasteProfile.artistScores[candNormArtist] ?: 0f
            val vibeAffinity = tasteProfile.vibeScores[candVibe.name] ?: 0f
            score += (artistAffinity * 6f).toInt().coerceIn(-36, 36)
            score += (vibeAffinity * 4f).toInt().coerceIn(-18, 18)

            // 7. Subtle time-of-day mood context
            val isLateNight = hourOfDay >= 22 || hourOfDay <= 5
            if (isLateNight && candVibe in setOf(TrackVibe.LOFI_CHILL, TrackVibe.JAZZ_ACOUSTIC, TrackVibe.INDIE_ID)) {
                score += 6
            } else if (!isLateNight && hourOfDay in 7..17 && candVibe in setOf(TrackVibe.POP_ID, TrackVibe.POP_GLOBAL, TrackVibe.ELECTRONIC)) {
                score += 4
            }

            // 8. Artist variety
            if (seedNormArtist.isNotEmpty() && candNormArtist != seedNormArtist) {
                score += 8
            }

            if (score < 0) null else (score to cand)
        }.sortedByDescending { it.first }.toMutableList()

        // Diversity pass: max 2 per artist & avoid back-to-back identical artists
        val finalList = mutableListOf<TrackItem>()
        val artistCounts = HashMap<String, Int>()
        val deferred = mutableListOf<Pair<Int, TrackItem>>()
        var lastArtist = seedNormArtist

        for (pair in scored) {
            val track = pair.second
            val aKey = MetadataSanitizer.normalizeText(track.artist)
            val cnt = artistCounts.getOrDefault(aKey, 0)
            if (cnt >= 2) continue
            if (aKey.isNotEmpty() && aKey == lastArtist) {
                deferred.add(pair)
                continue
            }
            artistCounts[aKey] = cnt + 1
            finalList.add(track)
            lastArtist = aKey
            if (finalList.size >= limit) break
        }

        if (finalList.size < limit) {
            for ((_, track) in deferred) {
                val aKey = MetadataSanitizer.normalizeText(track.artist)
                val cnt = artistCounts.getOrDefault(aKey, 0)
                if (cnt >= 2) continue
                artistCounts[aKey] = cnt + 1
                finalList.add(track)
                if (finalList.size >= limit) break
            }
        }
        return finalList
    }
}
