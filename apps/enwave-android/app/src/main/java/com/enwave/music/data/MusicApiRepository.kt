package com.enwave.music.data

import com.enwave.music.model.AudioQuality
import com.enwave.music.model.CatalogDetail
import com.enwave.music.model.LyricsResult
import com.enwave.music.model.TasteProfile
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class MusicApiRepository(
    val okHttpClient: OkHttpClient = defaultHttpClient()
) {

    companion object {
        private const val USER_AGENT = "ENWave/4.0 (Android Native Audio)"
        private const val DEFAULT_AUDIUS_HOST = "https://discoveryprovider.audius.co"
        private const val CATALOG_TTL_MS = 15 * 60 * 1000L

        fun defaultHttpClient(): OkHttpClient {
            val dispatcher = Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 16
            }
            return OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

        fun parseAudiusResponse(json: JSONObject, host: String): List<TrackItem> {
            val base = host.trimEnd('/')
            val data = json.optJSONArray("data") ?: return emptyList()
            val out = mutableListOf<TrackItem>()
            for (i in 0 until data.length()) {
                val t = data.optJSONObject(i) ?: continue
                val id = t.optString("id", "").trim()
                if (id.isEmpty()) continue
                if (t.optBoolean("is_unlisted", false)) continue
                if (t.has("is_streamable") && !t.optBoolean("is_streamable", true)) continue

                val rawTitle = t.optString("title", "Tanpa Judul")
                val userObj = t.optJSONObject("user")
                val rawArtist = userObj?.optString("name", "Audius Artist") ?: "Audius Artist"

                // Hard-reject obvious low-quality rips (yt5s, y2mate, 128kbps, voice memos, etc.)
                if (MetadataSanitizer.isLowQualityRip(rawTitle, rawArtist)) continue

                val (title, artist) = MetadataSanitizer.sanitizeAudiusTitleArtist(rawTitle, rawArtist)
                val durationSecs = if (t.has("duration") && !t.isNull("duration")) t.optLong("duration", -1L) else -1L
                if (durationSecs in 0L..29L) continue
                val durationMs = durationSecs.takeIf { it > 0L }?.times(1000L)
                val artwork = MetadataSanitizer.pickHealthyAudiusArtwork(t.optJSONObject("artwork"))
                val isDownloadable = t.optBoolean("is_downloadable", false) ||
                    (t.optJSONObject("download")?.optBoolean("is_downloadable", false) == true)

                // Compute real Audio & Credibility Quality Score (0..100)
                val isVerified = userObj?.optBoolean("is_verified", false) == true
                val playCount = t.optLong("play_count", -1L)
                val favCount = t.optLong("favorite_count", 0L)
                val repostCount = t.optLong("repost_count", 0L)
                val followerCount = userObj?.optLong("follower_count", 0L) ?: 0L

                var qualityScore = 50
                if (isVerified) qualityScore += 22
                if (playCount >= 0L) {
                    qualityScore += when {
                        playCount >= 50_000L -> 18
                        playCount >= 5_000L -> 12
                        playCount >= 500L -> 6
                        playCount >= 50L -> 2
                        playCount < 10L && !isVerified -> -20
                        else -> -6
                    }
                }
                qualityScore += when {
                    favCount >= 1_000L -> 10
                    favCount >= 100L -> 6
                    favCount >= 10L -> 3
                    else -> 0
                }
                qualityScore += when {
                    repostCount >= 100L -> 5
                    repostCount >= 10L -> 2
                    else -> 0
                }
                qualityScore += when {
                    followerCount >= 10_000L -> 8
                    followerCount >= 500L -> 4
                    else -> 0
                }
                qualityScore += if (artwork != null) 6 else -12
                if (isDownloadable) qualityScore += 4
                if (durationSecs in 90L..480L) qualityScore += 5
                else if (durationSecs in 30L..59L) qualityScore -= 18
                if (MetadataSanitizer.isJunkArtistName(artist)) qualityScore -= 24
                qualityScore = qualityScore.coerceIn(0, 100)

                // Quality Gate: drop very low-quality / spam uploads automatically
                if (qualityScore < 28) continue

                val streamUrl = "$base/v1/tracks/$id/stream?app_name=ENWave"
                val downloadUrl = if (isDownloadable) "$base/v1/tracks/$id/download?app_name=ENWave" else null
                val releaseDate = t.optString("release_date", "").ifBlank { t.optString("created_at", "") }
                val releaseYear = MetadataSanitizer.extractYear(releaseDate)
                val kind = MetadataSanitizer.classifyTrackKind(title, artist, durationMs)
                val formatLabel = when {
                    kind == "Mix Panjang" -> "320 kbps · Mix"
                    isVerified -> "320 kbps · Studio"
                    isDownloadable -> "320 kbps · Unduh"
                    else -> "320 kbps"
                }
                val mood = t.optString("mood", "").takeIf { it.isNotBlank() && !t.isNull("mood") }
                out.add(
                    TrackItem(
                        id = "audius:$id",
                        source = TrackSource.AUDIUS,
                        title = title,
                        artist = artist,
                        album = mood?.let { "Audius · $it" },
                        artworkUrl = artwork,
                        streamUrl = streamUrl,
                        downloadUrl = downloadUrl,
                        canDownload = isDownloadable,
                        formatLabel = formatLabel,
                        durationMs = durationMs,
                        isLive = false,
                        fileExt = "mp3",
                        category = kind,
                        releaseYear = releaseYear,
                        qualityScore = qualityScore
                    )
                )
            }
            return out.sortedByDescending { it.qualityScore }
        }

        fun parseArchiveMetadata(
            identifier: String,
            fallbackTitle: String,
            fallbackArtist: String,
            meta: JSONObject,
            query: String
        ): List<TrackItem> {
            val files = meta.optJSONArray("files") ?: return emptyList()
            val md = meta.optJSONObject("metadata")
            val artist = md?.optString("creator", "")?.ifBlank { md.optString("artist", "") }
                ?.ifBlank { fallbackArtist } ?: fallbackArtist
            val album = md?.optString("title", "")?.ifBlank { fallbackTitle } ?: fallbackTitle
            val releaseYear = MetadataSanitizer.extractYear(md?.optString("date", "")?.takeIf { it.isNotEmpty() })
            val artworkUrl = "https://archive.org/services/img/$identifier"

            val candidates = mutableListOf<TrackItem>()
            for (i in 0 until files.length()) {
                val f = files.optJSONObject(i) ?: continue
                val name = f.optString("name", "").trim()
                if (name.isEmpty()) continue
                val lower = name.lowercase()
                val format = f.optString("format", "")
                val isFlac = lower.endsWith(".flac") || format.equals("Flac", ignoreCase = true)
                val isMp3 = lower.endsWith(".mp3") || format.equals("VBR MP3", ignoreCase = true)
                if (!isFlac && !(isMp3 && query.isNotBlank())) continue

                // Reject low-bitrate Archive MP3s (< 160 kbps)
                val bitrateKbps = f.optString("bitrate", "").toDoubleOrNull()?.toInt()
                if (!isFlac && bitrateKbps != null && bitrateKbps in 1..159) continue

                val ext = if (isFlac) "flac" else "mp3"
                val title = f.optString("title", "").trim().ifEmpty {
                    name.substringAfterLast('/')
                        .removeSuffix(".flac")
                        .removeSuffix(".FLAC")
                        .removeSuffix(".mp3")
                        .removeSuffix(".MP3")
                        .replace('_', ' ')
                }
                val encodedName = name.split('/').joinToString("/") { encode(it).replace("+", "%20") }
                val directUrl = "https://archive.org/download/$identifier/$encodedName"
                val durationMs = f.optString("length", "").toDoubleOrNull()?.let { (it * 1000.0).toLong() }
                if (durationMs != null && durationMs < 30_000L) continue
                val kind = MetadataSanitizer.classifyTrackKind(title, artist, durationMs)
                val archiveQualityScore = when {
                    isFlac -> 95
                    bitrateKbps != null && bitrateKbps >= 256 -> 84
                    else -> 70
                }

                candidates.add(
                    TrackItem(
                        id = "archive:$identifier/$name",
                        source = TrackSource.ARCHIVE_FLAC,
                        title = title,
                        artist = artist,
                        album = album,
                        artworkUrl = artworkUrl,
                        streamUrl = directUrl,
                        downloadUrl = directUrl,
                        canDownload = true,
                        formatLabel = if (isFlac) "FLAC Lossless" else if (bitrateKbps != null) "MP3 ${bitrateKbps}k" else "Archive MP3",
                        durationMs = durationMs,
                        isLive = false,
                        fileExt = ext,
                        category = kind,
                        releaseYear = releaseYear,
                        qualityScore = archiveQualityScore
                    )
                )
            }

            if (query.isBlank()) {
                return candidates.filter { it.fileExt == "flac" }.take(3)
            }

            return candidates
                .mapNotNull { t -> scoreTrackRelevance(query, t, AudioQuality.MAX)?.let { it to t } }
                .sortedByDescending { it.first }
                .take(3)
                .map { it.second }
        }

        fun parseRadioStations(arr: JSONArray): List<TrackItem> {
            val out = mutableListOf<TrackItem>()
            for (i in 0 until arr.length()) {
                val st = arr.optJSONObject(i) ?: continue
                val uuid = st.optString("stationuuid", "").trim()
                val name = st.optString("name", "").trim()
                val url = st.optString("url_resolved", "").trim().ifEmpty { st.optString("url", "").trim() }
                if (uuid.isEmpty() || name.isEmpty() || !url.startsWith("http")) continue
                val codec = st.optString("codec", "AUDIO").uppercase()
                val bitrate = st.optInt("bitrate", 0)
                val formatLabel = when {
                    codec == "FLAC" -> "Radio FLAC"
                    bitrate > 0 -> "Live $codec ${bitrate}k"
                    else -> "Live $codec"
                }
                val tags = st.optString("tags", "Radio Live").ifBlank { "Radio Live" }
                val favicon = st.optString("favicon", "").takeIf { it.startsWith("http") }
                out.add(
                    TrackItem(
                        id = "radio:$uuid",
                        source = TrackSource.RADIO_FLAC,
                        title = name,
                        artist = st.optString("country", "Radio Global").ifBlank { "Radio Global" },
                        album = tags,
                        artworkUrl = favicon,
                        streamUrl = url,
                        downloadUrl = null,
                        canDownload = false,
                        formatLabel = formatLabel,
                        durationMs = null,
                        isLive = true,
                        fileExt = null,
                        category = "Radio Live",
                        releaseYear = null
                    )
                )
            }
            return out
        }

        private fun containsPhraseWords(haystack: String, phrase: String): Boolean {
            return " $haystack ".contains(" $phrase ")
        }

        fun scoreTrackRelevance(
            query: String,
            track: TrackItem,
            quality: AudioQuality = AudioQuality.MAX
        ): Int? {
            val tokens = MetadataSanitizer.tokenizeQuery(query)
            if (tokens.isEmpty()) return 1

            val compilation = MetadataSanitizer.isCompilationQuery(tokens)
            val normQuery = MetadataSanitizer.normalizeText(query)
            val titleNorm = MetadataSanitizer.normalizeText(track.title)
            val artistNorm = MetadataSanitizer.normalizeText(track.artist)
            val albumNorm = track.album?.let { MetadataSanitizer.normalizeText(it) }.orEmpty()

            val titleWords = titleNorm.split(' ')
            val artistWords = artistNorm.split(' ')
            val albumWords = albumNorm.split(' ')

            var score = 0
            var matchedTokens = 0
            var matchedTopicTokens = 0

            if (normQuery.isNotEmpty()) {
                score += when {
                    titleNorm == normQuery -> 260
                    containsPhraseWords(titleNorm, normQuery) -> 170
                    titleNorm.contains(normQuery) -> 70
                    else -> 0
                }
                score += when {
                    artistNorm == normQuery -> 170
                    containsPhraseWords(artistNorm, normQuery) -> 110
                    else -> 0
                }
            }

            val topicTokens = tokens.filter { !MetadataSanitizer.isYearToken(it) && it != "spotify" }

            for (tok in tokens) {
                var hit = false
                if (tok in titleWords) {
                    score += 55; hit = true
                } else if (titleNorm.contains(tok)) {
                    score += 24; hit = true
                }

                if (tok in artistWords) {
                    score += 42; hit = true
                } else if (artistNorm.contains(tok)) {
                    score += 18; hit = true
                }

                if (!hit && (track.source == TrackSource.RADIO_FLAC || compilation)) {
                    if (tok in albumWords || albumNorm.contains(tok)) {
                        score += 20; hit = true
                    }
                }

                if (hit) {
                    matchedTokens++
                    if (!MetadataSanitizer.isYearToken(tok)) matchedTopicTokens++
                }
            }

            if (compilation) {
                if (topicTokens.isNotEmpty() && matchedTopicTokens == 0) return null
                if (matchedTokens == 0) return null
                score += when (track.category ?: "Original") {
                    "Playlist" -> 160
                    "Mix Panjang" -> 130
                    "Remix / DJ" -> 60
                    else -> 0
                }
                track.durationMs?.let { dur ->
                    score += when {
                        dur >= 1_200_000L -> 110
                        dur >= 480_000L -> 75
                        dur >= 240_000L -> 30
                        else -> 0
                    }
                }
                track.releaseYear?.let { ry ->
                    score += when {
                        tokens.any { it == ry.toString() } -> 150
                        ry >= 2026 -> 90
                        ry == 2025 -> 45
                        else -> 0
                    }
                }
            } else {
                val minNeeded = if (tokens.size <= 1) 1 else (tokens.size + 1) / 2
                if (matchedTokens < minNeeded) return null
                if (matchedTokens == tokens.size) score += 100

                score += when (track.category ?: "Original") {
                    "Original" -> 125
                    "Cover / Versi" -> 55
                    "Remix / DJ" -> 35
                    "Mix Panjang" -> 15
                    "Playlist" -> 20
                    else -> 0
                }

                val isFlac = track.fileExt.equals("flac", true) ||
                    track.formatLabel.lowercase().contains("flac")

                score += when (quality) {
                    AudioQuality.MAX -> when (track.source) {
                        TrackSource.OFFLINE -> 130
                        TrackSource.ARCHIVE_FLAC -> if (isFlac) 122 else 90
                        TrackSource.AUDIUS -> 98
                        TrackSource.RADIO_FLAC -> 14
                        TrackSource.YOUTUBE -> 30
                        TrackSource.ITUNES_PREVIEW -> -240
                    }
                    AudioQuality.HIGH -> when (track.source) {
                        TrackSource.OFFLINE -> 130
                        TrackSource.AUDIUS -> 115
                        TrackSource.ARCHIVE_FLAC -> 92
                        TrackSource.RADIO_FLAC -> 10
                        TrackSource.YOUTUBE -> 35
                        TrackSource.ITUNES_PREVIEW -> -240
                    }
                    AudioQuality.STANDARD -> when (track.source) {
                        TrackSource.OFFLINE -> 130
                        TrackSource.AUDIUS -> 108
                        TrackSource.ARCHIVE_FLAC -> if (isFlac) 40 else 85
                        TrackSource.RADIO_FLAC -> 8
                        TrackSource.YOUTUBE -> 45
                        TrackSource.ITUNES_PREVIEW -> -240
                    }
                }

                // Reward verified/high-quality studio tracks, penalize low-quality uploads
                score += ((track.qualityScore - 50) * 1.4).toInt()
            }
            return score
        }

        fun rankAndFilterTracks(
            query: String,
            tracks: List<TrackItem>,
            quality: AudioQuality = AudioQuality.MAX
        ): List<TrackItem> {
            val seen = HashSet<String>()
            val deduped = tracks.filter { t ->
                val key = "${MetadataSanitizer.normalizeText(t.title)}::${MetadataSanitizer.normalizeText(t.artist)}::${t.source}"
                seen.add(key)
            }
            return deduped
                .mapNotNull { t -> scoreTrackRelevance(query, t, quality)?.let { it to t } }
                .sortedWith(
                    compareByDescending<Pair<Int, TrackItem>> { it.second.source != TrackSource.ITUNES_PREVIEW }
                        .thenByDescending { it.first }
                )
                .take(35)
                .map { it.second }
        }
    }

    private val hostMutex = Mutex()
    @Volatile
    private var cachedAudiusHost: String? = null

    private data class CachedCatalog(val timestampMs: Long, val detail: CatalogDetail)
    private val catalogCache = ConcurrentHashMap<String, CachedCatalog>()
    private val similarArtistsCache = ConcurrentHashMap<String, List<String>>()

    suspend fun fetchSimilarArtists(artist: String, limit: Int = 5): List<String> {
        val clean = artist.trim()
        val norm = MetadataSanitizer.normalizeText(clean)
        if (norm.length < 2 || MetadataSanitizer.isJunkArtistName(clean)) return emptyList()
        similarArtistsCache[norm]?.let { return it.take(limit) }

        val searchBody = getString("https://api.deezer.com/search/artist?q=${encode(clean)}&limit=1")
            ?: return emptyList()
        val artistId = try {
            JSONObject(searchBody).optJSONArray("data")?.optJSONObject(0)?.optLong("id", 0L) ?: 0L
        } catch (_: Throwable) {
            0L
        }
        if (artistId <= 0L) return emptyList()

        val relBody = getString("https://api.deezer.com/artist/$artistId/related?limit=${limit.coerceIn(3, 10)}")
            ?: return emptyList()
        val names = try {
            val arr = JSONObject(relBody).optJSONArray("data")
            val out = mutableListOf<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val name = arr.optJSONObject(i)?.optString("name", "")?.trim().orEmpty()
                    if (name.isNotEmpty()) out.add(name)
                }
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
        if (names.isNotEmpty()) {
            similarArtistsCache[norm] = names
        }
        return names.take(limit)
    }

    fun clearCatalogCache() {
        catalogCache.clear()
    }

    suspend fun refreshAudiusStreamUrl(track: TrackItem): TrackItem? {
        if (track.source != TrackSource.AUDIUS) return null
        val audiusId = track.id.removePrefix("audius:").trim()
        if (audiusId.isEmpty()) return null
        cachedAudiusHost = null
        val freshHost = resolveAudiusHost().trimEnd('/')
        val freshUrl = "$freshHost/v1/tracks/$audiusId/stream?app_name=ENWave"
        return if (freshUrl != track.streamUrl) track.copy(streamUrl = freshUrl) else track
    }

    private suspend fun getString(url: String): String? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                resp.body?.string()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun resolveAudiusHost(): String {
        cachedAudiusHost?.let { return it }
        return hostMutex.withLock {
            cachedAudiusHost?.let { return it }
            val body = getString("https://api.audius.co")
            val host = if (body != null) {
                try {
                    val arr = JSONObject(body).optJSONArray("data")
                    var picked: String? = null
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val h = arr.optString(i, "").trim().trimEnd('/')
                            if (h.startsWith("https://")) {
                                picked = h
                                break
                            }
                        }
                    }
                    picked ?: DEFAULT_AUDIUS_HOST
                } catch (_: Throwable) {
                    DEFAULT_AUDIUS_HOST
                }
            } else {
                DEFAULT_AUDIUS_HOST
            }
            cachedAudiusHost = host
            host
        }
    }

    suspend fun searchAudius(query: String, limit: Int = 25): List<TrackItem> {
        val host = resolveAudiusHost()
        val url = if (query.isBlank()) {
            "$host/v1/tracks/trending?limit=$limit&app_name=ENWave"
        } else {
            "$host/v1/tracks/search?query=${encode(query)}&limit=$limit&app_name=ENWave"
        }
        val body = getString(url)
        if (body == null) {
            cachedAudiusHost = null
            if (host != DEFAULT_AUDIUS_HOST) {
                val fallbackUrl = url.replace(host, DEFAULT_AUDIUS_HOST)
                val fallbackBody = getString(fallbackUrl) ?: return emptyList()
                return try {
                    parseAudiusResponse(JSONObject(fallbackBody), DEFAULT_AUDIUS_HOST)
                } catch (_: Throwable) {
                    emptyList()
                }
            }
            return emptyList()
        }
        return try {
            parseAudiusResponse(JSONObject(body), host)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    suspend fun searchAudiusTrending(genre: String? = null, limit: Int = 16): List<TrackItem> {
        val host = resolveAudiusHost()
        val genreQ = genre?.trim()?.takeIf { it.isNotEmpty() }?.let { "&genre=${encode(it)}" }.orEmpty()
        val url = "$host/v1/tracks/trending?time=week&limit=$limit$genreQ&app_name=ENWave"
        val body = getString(url) ?: run {
            cachedAudiusHost = null
            return emptyList()
        }
        return try {
            parseAudiusResponse(JSONObject(body), host)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    suspend fun searchArchiveFlac(query: String): List<TrackItem> = coroutineScope {
        val tokens = MetadataSanitizer.tokenizeQuery(query)
        val compilation = MetadataSanitizer.isCompilationQuery(tokens)
        val searchExpr = if (tokens.isEmpty()) {
            "mediatype:(audio) AND format:(Flac) AND (jazz OR acoustic OR lofi)"
        } else {
            val clauses = tokens.joinToString(" AND ") { "(title:($it) OR creator:($it))" }
            if (compilation) "($clauses) AND mediatype:(audio)"
            else "($clauses) AND mediatype:(audio) AND format:(Flac)"
        }
        val sortParam = if (tokens.isEmpty()) "downloads+desc" else "score+desc"
        val url = "https://archive.org/advancedsearch.php?q=${encode(searchExpr)}&fl[]=identifier,title,creator&sort[]=$sortParam&rows=5&page=1&output=json"
        val body = getString(url) ?: return@coroutineScope emptyList()
        val docs = try {
            JSONObject(body).optJSONObject("response")?.optJSONArray("docs")
        } catch (_: Throwable) {
            null
        } ?: return@coroutineScope emptyList()

        val tasks = (0 until docs.length().coerceAtMost(4)).map { i ->
            val doc = docs.optJSONObject(i)
            async {
                val id = doc?.optString("identifier", "").orEmpty()
                if (id.isEmpty()) return@async emptyList<TrackItem>()
                val docTitle = doc?.optString("title", "Archive Audio").orEmpty()
                val docCreator = doc?.optString("creator", "Internet Archive").orEmpty()
                val metaBody = getString("https://archive.org/metadata/$id") ?: return@async emptyList()
                try {
                    parseArchiveMetadata(id, docTitle, docCreator, JSONObject(metaBody), query)
                } catch (_: Throwable) {
                    emptyList()
                }
            }
        }
        tasks.awaitAll().flatten().take(12)
    }

    suspend fun searchRadioFlac(query: String = ""): List<TrackItem> {
        val url = if (query.isBlank()) {
            "https://de1.api.radio-browser.info/json/stations/search?codec=FLAC&limit=8&hidebroken=true&order=votes&reverse=true"
        } else {
            "https://de1.api.radio-browser.info/json/stations/search?name=${encode(query)}&limit=8&hidebroken=true&order=votes&reverse=true"
        }
        val body = getString(url) ?: return emptyList()
        return try {
            parseRadioStations(JSONArray(body))
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private data class ChartSeed(val title: String, val artist: String, val artwork: String?)

    private suspend fun fetchItunesChartSeeds(country: String, limit: Int = 12): List<ChartSeed> {
        val url = "https://rss.applemarketingtools.com/api/v2/${country.lowercase()}/music/most-played/${limit.coerceIn(5, 20)}/songs.json"
        val body = getString(url) ?: return emptyList()
        return try {
            val results = JSONObject(body).optJSONObject("feed")?.optJSONArray("results") ?: return emptyList()
            val out = mutableListOf<ChartSeed>()
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val name = item.optString("name", "").trim()
                val artist = item.optString("artistName", "").trim()
                val art = item.optString("artworkUrl100", "").takeIf { it.startsWith("http") }
                    ?.replace("100x100bb", "500x500bb")
                if (name.isNotEmpty()) out.add(ChartSeed(name, artist, art))
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private suspend fun resolveChartSeedsToNativeTracks(
        seeds: List<ChartSeed>,
        maxTracks: Int
    ): List<TrackItem> = coroutineScope {
        val jobs = seeds.take(10).map { seed ->
            async {
                val cleanQ = "${seed.title} ${seed.artist}"
                val normT = MetadataSanitizer.normalizeText(seed.title)
                val normA = MetadataSanitizer.normalizeText(seed.artist)
                val artistFirst = normA.split(' ').firstOrNull().orEmpty()
                val hits = searchAudius(cleanQ, limit = 12)
                val matched = hits.firstOrNull { c ->
                    val ct = MetadataSanitizer.normalizeText(c.title)
                    val ca = MetadataSanitizer.normalizeText(c.artist)
                    val isNoise = RecommendationEngine.isRemixOrCoverNoise(c.title, c.artist) &&
                        !RecommendationEngine.isRemixOrCoverNoise(seed.title, seed.artist)
                    val titleOk = normT.isNotEmpty() && (ct.contains(normT) || normT.contains(ct))
                    val artistOk = artistFirst.length >= 3 && (ca.contains(artistFirst) || ct.contains(artistFirst))
                    !isNoise && titleOk && artistOk
                }
                if (matched != null && matched.artworkUrl == null && seed.artwork != null) {
                    matched.copy(artworkUrl = seed.artwork)
                } else {
                    matched
                }
            }
        }
        RecommendationEngine.dedupByNormalizedTitle(jobs.awaitAll().filterNotNull()).take(maxTracks)
    }

    suspend fun searchAll(
        query: String,
        quality: AudioQuality = AudioQuality.MAX,
        offlineTracks: List<TrackItem> = emptyList()
    ): List<TrackItem> = coroutineScope {
        val trimmed = query.trim()
        val includeArchive = quality != AudioQuality.STANDARD

        val audiusJob = async {
            val list = searchAudius(trimmed, limit = 25).toMutableList()
            if (trimmed.lowercase().contains("spotify") && list.size < 4) {
                list.addAll(searchAudius(trimmed.lowercase().replace("spotify", "viral"), limit = 15))
            }
            list
        }
        val archiveJob = async {
            if (includeArchive) searchArchiveFlac(trimmed) else emptyList()
        }
        val radioJob = async {
            if (trimmed.isBlank() || trimmed.lowercase().contains("radio")) {
                searchRadioFlac(if (trimmed.lowercase() == "radio") "" else trimmed)
            } else {
                emptyList()
            }
        }

        val merged = mutableListOf<TrackItem>()
        merged.addAll(offlineTracks)
        merged.addAll(archiveJob.await())
        merged.addAll(audiusJob.await())
        merged.addAll(radioJob.await())

        if (trimmed.isEmpty()) {
            merged.distinctBy { it.id }
        } else {
            rankAndFilterTracks(trimmed, merged, quality)
        }
    }

    suspend fun getCatalog(slug: String, quality: AudioQuality = AudioQuality.MAX): CatalogDetail {
        val key = "${slug.trim().lowercase()}:${quality.wireValue}"
        val now = System.currentTimeMillis()
        catalogCache[key]?.let { cached ->
            if (now - cached.timestampMs < CATALOG_TTL_MS && cached.detail.tracks.isNotEmpty()) {
                return cached.detail
            }
        }
        val built = buildCatalog(slug.trim().lowercase(), quality)
        if (built.tracks.isNotEmpty()) {
            catalogCache[key] = CachedCatalog(now, built)
        }
        return built
    }

    private suspend fun buildCatalog(slug: String, quality: AudioQuality): CatalogDetail = coroutineScope {
        when (slug) {
            "viral-id" -> {
                val queries = listOf(
                    "fourtwnty mangu",
                    "fourtwnty zona nyaman",
                    "fourtwnty aku tenang",
                    "hindia evaluasi",
                    "nadhif basalamah penjaga hati",
                    "fiersa besari runtuh",
                    "bernadya",
                    "juicy luicy",
                    "tulus",
                    "payung teduh akad"
                )
                val chartJob = async { fetchItunesChartSeeds("id", 10) }
                val audiusJobs = queries.map { q ->
                    async {
                        val qNorm = MetadataSanitizer.normalizeText(q)
                        val qFirst = qNorm.split(' ').firstOrNull().orEmpty()
                        searchAudius(q, limit = 12).filter { t ->
                            val hay = "${MetadataSanitizer.normalizeText(t.title)} ${MetadataSanitizer.normalizeText(t.artist)}"
                            !RecommendationEngine.isRemixOrCoverNoise(t.title, t.artist) &&
                                (t.durationMs ?: 200_000L) < 540_000L &&
                                (qFirst.length < 3 || hay.contains(qFirst))
                        }.take(2)
                    }
                }
                val chartTracks = resolveChartSeedsToNativeTracks(chartJob.await(), 8)
                val combined = chartTracks + audiusJobs.awaitAll().flatten()
                CatalogDetail(
                    slug = "viral-id",
                    title = "Viral Indonesia",
                    subtitle = "Lagu populer & viral di Indonesia saat ini",
                    localCoverResName = "cover_viral_id",
                    tracks = RecommendationEngine.dedupByNormalizedTitle(combined).take(24)
                )
            }
            "viral-global" -> {
                val seedsJob = async { fetchItunesChartSeeds("us", 10) }
                val trendingJob = async { searchAudiusTrending(null, 18) }
                val chartTracks = resolveChartSeedsToNativeTracks(seedsJob.await(), 8)
                val combined = chartTracks + trendingJob.await()
                CatalogDetail(
                    slug = "viral-global",
                    title = "Viral Global",
                    subtitle = "Tangga lagu internasional paling banyak diputar",
                    localCoverResName = "cover_viral_global",
                    tracks = RecommendationEngine.dedupByNormalizedTitle(combined).take(24)
                )
            }
            "viral-social" -> {
                val popJob = async { searchAudiusTrending("Pop", 12) }
                val elecJob = async { searchAudiusTrending("Electronic", 10) }
                val tiktokJob = async { searchAudius("viral tiktok", 12) }
                val combined = popJob.await().take(10) + tiktokJob.await().take(8) + elecJob.await().take(8)
                CatalogDetail(
                    slug = "viral-social",
                    title = "Trending TikTok & YT",
                    subtitle = "Lagu yang sedang ramai di TikTok & media sosial",
                    localCoverResName = "cover_viral_social",
                    tracks = RecommendationEngine.dedupByNormalizedTitle(combined).take(24)
                )
            }
            "indie-id" -> {
                val queries = listOf(
                    "fourtwnty", "hindia", "fiersa besari", "payung teduh",
                    "nadhif basalamah", "pamungkas", "tulus", "sal priadi"
                )
                val jobs = queries.map { q ->
                    async {
                        searchAudius(q, limit = 12).filter { t ->
                            !RecommendationEngine.isRemixOrCoverNoise(t.title, t.artist) &&
                                (t.durationMs ?: 240_000L) < 540_000L
                        }.take(3)
                    }
                }
                val combined = jobs.awaitAll().flatten()
                CatalogDetail(
                    slug = "indie-id",
                    title = "Indie Indonesia",
                    subtitle = "Fourtwnty, Hindia, Fiersa Besari, Tulus & lainnya",
                    localCoverResName = "cover_indie_id",
                    tracks = RecommendationEngine.dedupByNormalizedTitle(combined).take(24)
                )
            }
            else -> {
                val archiveJob = async {
                    if (quality == AudioQuality.STANDARD) emptyList()
                    else searchArchiveFlac("acoustic jazz")
                }
                val chillJob = async { searchAudius("lofi acoustic chill", 16) }
                val merged = if (quality == AudioQuality.MAX) {
                    archiveJob.await() + chillJob.await()
                } else {
                    chillJob.await() + archiveJob.await()
                }
                CatalogDetail(
                    slug = "acoustic-chill",
                    title = "Acoustic & Chill",
                    subtitle = "Akustik, jazz lembut & FLAC lossless santai",
                    localCoverResName = "cover_viral_global",
                    tracks = RecommendationEngine.dedupByNormalizedTitle(merged).take(20)
                )
            }
        }
    }

    suspend fun recommendNextTracks(
        seed: TrackItem,
        excludedIds: Set<String>,
        excludedNormTitles: Set<String>,
        quality: AudioQuality = AudioQuality.MAX,
        limit: Int = 6,
        tasteProfile: TasteProfile = TasteProfile.EMPTY
    ): List<TrackItem> = coroutineScope {
        val recSeed = RecommendationSeed(
            trackId = seed.id,
            title = seed.title,
            artist = seed.artist,
            category = seed.category,
            durationMs = seed.durationMs
        )
        val vibe = RecommendationEngine.classifyTrackVibe(
            seed.title, seed.artist, seed.category, seed.durationMs
        )

        // 1. Dynamic similar-artist graph (Deezer public API, no key required)
        val (_, cleanSeedArtist) = MetadataSanitizer.cleanTitleForLyrics(seed.title, seed.artist)
        val dynamicPeers = fetchSimilarArtists(cleanSeedArtist, limit = 4)

        // 2. Blend dynamic similar artists + top positive taste artists + vibe continuity queries
        val querySet = LinkedHashSet<String>()
        if (cleanSeedArtist.isNotBlank() && !MetadataSanitizer.isJunkArtistName(cleanSeedArtist)) {
            querySet.add(cleanSeedArtist)
        }
        dynamicPeers.take(3).forEach { querySet.add(it) }
        tasteProfile.artistScores.entries
            .filter { it.value >= 2.5f }
            .sortedByDescending { it.value }
            .take(1)
            .forEach { querySet.add(it.key) }
        RecommendationEngine.buildContinuityQueries(recSeed, vibe).forEach { querySet.add(it) }
        val queries = querySet.take(5)

        val jobs = queries.map { q ->
            async {
                val qNorm = MetadataSanitizer.normalizeText(q)
                val qTokens = qNorm.split(' ').filter { it.length >= 3 }
                fun matchesQuery(t: TrackItem): Boolean {
                    if (qTokens.isEmpty()) return true
                    val hay = "${MetadataSanitizer.normalizeText(t.title)} ${MetadataSanitizer.normalizeText(t.artist)}"
                    val hayWords = hay.split(' ')
                    return hay.contains(qNorm) || qTokens.all { tok -> tok in hayWords }
                }
                val results = searchAudius(q, limit = 16).filter { matchesQuery(it) }.toMutableList()
                if ((vibe == TrackVibe.JAZZ_ACOUSTIC || vibe == TrackVibe.LOFI_CHILL) &&
                    quality != AudioQuality.STANDARD &&
                    results.size < 4
                ) {
                    results.addAll(searchArchiveFlac(q))
                }
                results
            }
        }
        val pool = jobs.awaitAll().flatten()
        RecommendationEngine.rankRecommendations(
            seed = recSeed,
            seedVibe = vibe,
            candidates = pool,
            excludedIds = excludedIds,
            excludedNormTitles = excludedNormTitles,
            limit = limit,
            tasteProfile = tasteProfile
        )
    }

    suspend fun fetchLyrics(
        title: String,
        artist: String,
        durationMs: Long?
    ): LyricsResult? = coroutineScope {
        val (cleanTitle, cleanArtist) = MetadataSanitizer.cleanTitleForLyrics(title, artist)
        if (cleanTitle.isBlank()) return@coroutineScope null
        val targetDurSec = durationMs?.takeIf { it >= 20_000L }?.let { it / 1000.0 }

        val getUrl = if (targetDurSec != null) {
            "https://lrclib.net/api/get?track_name=${encode(cleanTitle)}&artist_name=${encode(cleanArtist)}&duration=${Math.round(targetDurSec)}"
        } else {
            "https://lrclib.net/api/get?track_name=${encode(cleanTitle)}&artist_name=${encode(cleanArtist)}"
        }
        val searchQ = if (cleanArtist.isBlank() || MetadataSanitizer.isJunkArtistName(cleanArtist)) {
            cleanTitle
        } else {
            "$cleanTitle $cleanArtist"
        }
        val searchUrl = "https://lrclib.net/api/search?q=${encode(searchQ)}"

        val getJob = async {
            getString(getUrl)?.let { body ->
                try { JSONObject(body) } catch (_: Throwable) { null }
            }
        }
        val searchJob = async {
            getString(searchUrl)?.let { body ->
                try {
                    val arr = JSONArray(body)
                    List(arr.length()) { i -> arr.optJSONObject(i) }.filterNotNull()
                } catch (_: Throwable) {
                    emptyList()
                }
            } ?: emptyList()
        }

        val candidates = mutableListOf<JSONObject>()
        candidates.addAll(searchJob.await())
        getJob.await()?.let { candidates.add(it) }

        if (candidates.isEmpty() && cleanArtist.isNotBlank()) {
            val fallbackUrl = "https://lrclib.net/api/search?q=${encode(cleanTitle)}"
            getString(fallbackUrl)?.let { body ->
                try {
                    val arr = JSONArray(body)
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { candidates.add(it) }
                    }
                } catch (_: Throwable) {}
            }
        }

        LyricsParser.selectBestLrclibCandidate(candidates, cleanTitle, cleanArtist, targetDurSec)
    }
}
