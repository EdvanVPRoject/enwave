package com.enwave.music.model

import org.json.JSONArray
import org.json.JSONObject

enum class TrackSource(val wireValue: String) {
    AUDIUS("audius"),
    ARCHIVE_FLAC("archive_flac"),
    RADIO_FLAC("radio_flac"),
    OFFLINE("offline"),
    ITUNES_PREVIEW("itunes_preview"),
    YOUTUBE("youtube");

    companion object {
        fun fromWire(raw: String?): TrackSource = when (raw?.trim()?.lowercase()) {
            "audius" -> AUDIUS
            "archive_flac" -> ARCHIVE_FLAC
            "radio_flac" -> RADIO_FLAC
            "offline" -> OFFLINE
            "itunes_preview" -> ITUNES_PREVIEW
            "youtube" -> YOUTUBE
            else -> AUDIUS
        }
    }
}

enum class AudioQuality(
    val wireValue: String,
    val label: String,
    val subtitle: String,
    val badge: String
) {
    MAX(
        wireValue = "max",
        label = "Maksimal",
        subtitle = "Prioritas FLAC Lossless & mutu tertinggi",
        badge = "Maks"
    ),
    HIGH(
        wireValue = "high",
        label = "Tinggi",
        subtitle = "Streaming cepat & jernih",
        badge = "Tinggi"
    ),
    STANDARD(
        wireValue = "standard",
        label = "Hemat Data",
        subtitle = "Ringan di kuota, lewati file FLAC besar",
        badge = "Hemat"
    );

    companion object {
        fun fromWire(raw: String?): AudioQuality = when (raw?.trim()?.lowercase()) {
            "standard", "saver", "low", "data_saver" -> STANDARD
            "high", "320", "320kbps" -> HIGH
            else -> MAX
        }
    }
}

enum class RepeatMode(val wireValue: String) {
    OFF("off"),
    ALL("all"),
    ONE("one");

    fun next(): RepeatMode = when (this) {
        OFF -> ALL
        ALL -> ONE
        ONE -> OFF
    }

    companion object {
        fun fromWire(raw: String?): RepeatMode = when (raw?.trim()?.lowercase()) {
            "all" -> ALL
            "one" -> ONE
            else -> OFF
        }
    }
}

enum class ShuffleMode(val wireValue: String, val label: String) {
    OFF("off", "Mati"),
    STANDARD("standard", "Acak"),
    SMART("smart", "Smart"),
    FLOW("flow", "Flow");

    fun next(flowAvailable: Boolean = false): ShuffleMode = when (this) {
        OFF -> STANDARD
        STANDARD -> SMART
        SMART -> if (flowAvailable) FLOW else OFF
        FLOW -> OFF
    }

    companion object {
        fun fromWire(raw: String?): ShuffleMode = when (raw?.trim()?.lowercase()) {
            "standard", "normal", "on", "true" -> STANDARD
            "smart" -> SMART
            "flow" -> FLOW
            else -> OFF
        }
    }
}

/**
 * Optional tempo/energy contract reserved for Session 2 B3 Flow ordering.
 * Flow UI stays disabled until verified tempo & energy metadata is populated.
 */
data class AudioFeatureHint(
    val tempoBpm: Double? = null,
    val energy: Double? = null,
    val source: String? = null,
    val algorithmVersion: Int = 1
) {
    fun toJson(): JSONObject = JSONObject().apply {
        if (tempoBpm != null) put("tempoBpm", tempoBpm)
        if (energy != null) put("energy", energy)
        if (source != null) put("source", source)
        put("algorithmVersion", algorithmVersion)
    }

    companion object {
        fun fromJson(obj: JSONObject?): AudioFeatureHint? {
            if (obj == null) return null
            val tempo = if (obj.has("tempoBpm") && !obj.isNull("tempoBpm")) obj.optDouble("tempoBpm").takeIf { !it.isNaN() && it > 0.0 } else null
            val energy = if (obj.has("energy") && !obj.isNull("energy")) obj.optDouble("energy").takeIf { !it.isNaN() } else null
            val src = obj.optString("source", "").takeIf { it.isNotBlank() && !obj.isNull("source") }
            if (tempo == null && energy == null && src == null) return null
            return AudioFeatureHint(
                tempoBpm = tempo,
                energy = energy?.coerceIn(0.0, 1.0),
                source = src,
                algorithmVersion = obj.optInt("algorithmVersion", 1)
            )
        }
    }
}

enum class RecordingKind(val wireValue: String, val displayLabel: String) {
    ORIGINAL("original", "Original"),
    REMIX("remix", "Remix / DJ"),
    COVER("cover", "Cover / Versi"),
    LIVE("live", "Cover / Versi"),
    ACOUSTIC("acoustic", "Cover / Versi"),
    LONG_MIX("long_mix", "Mix Panjang"),
    PLAYLIST("playlist", "Playlist"),
    PREVIEW("preview", "Cuplikan 30 dtk"),
    UNKNOWN("unknown", "Original");

    companion object {
        fun fromWire(raw: String?): RecordingKind = when (raw?.trim()?.lowercase()) {
            "original" -> ORIGINAL
            "remix", "remix / dj", "dj" -> REMIX
            "cover" -> COVER
            "live" -> LIVE
            "acoustic", "akustik", "cover / versi" -> ACOUSTIC
            "long_mix", "mix panjang" -> LONG_MIX
            "playlist" -> PLAYLIST
            "preview", "cuplikan 30 dtk" -> PREVIEW
            else -> UNKNOWN
        }
    }
}

enum class TrackRegion(val wireValue: String) {
    INDONESIA("indonesia"),
    GLOBAL("global"),
    UNKNOWN("unknown");

    companion object {
        fun fromWire(raw: String?): TrackRegion = when (raw?.trim()?.lowercase()) {
            "indonesia", "id" -> INDONESIA
            "global" -> GLOBAL
            else -> UNKNOWN
        }
    }
}

enum class TrackGenre(val wireValue: String) {
    INDIE("indie"),
    POP("pop"),
    JAZZ_ACOUSTIC("jazz_acoustic"),
    LOFI_CHILL("lofi_chill"),
    ROCK_ALT("rock_alt"),
    RNB_HIPHOP("rnb_hiphop"),
    ELECTRONIC("electronic"),
    UNKNOWN("unknown");

    companion object {
        fun fromWire(raw: String?): TrackGenre = when (raw?.trim()?.lowercase()) {
            "indie" -> INDIE
            "pop" -> POP
            "jazz_acoustic" -> JAZZ_ACOUSTIC
            "lofi_chill" -> LOFI_CHILL
            "rock_alt" -> ROCK_ALT
            "rnb_hiphop" -> RNB_HIPHOP
            "electronic" -> ELECTRONIC
            else -> UNKNOWN
        }
    }
}

data class TrackItem(
    val id: String,
    val source: TrackSource,
    val title: String,
    val artist: String,
    val album: String? = null,
    val artworkUrl: String? = null,
    val streamUrl: String,
    val downloadUrl: String? = null,
    val canDownload: Boolean = false,
    val formatLabel: String = "Streaming",
    val durationMs: Long? = null,
    val isLive: Boolean = false,
    val fileExt: String? = null,
    val category: String? = null,
    val releaseYear: Int? = null,
    val qualityScore: Int = 50,
    val rawTitle: String? = null,
    val rawUploader: String? = null,
    val sourceId: String? = null,
    val recordingKind: RecordingKind = RecordingKind.UNKNOWN,
    val region: TrackRegion = TrackRegion.UNKNOWN,
    val workKey: String? = null,
    val alternateSourceIds: List<String> = emptyList(),
    val verifiedBitrateKbps: Int? = null,
    val verifiedCodec: String? = null,
    val audioFeatures: AudioFeatureHint? = null
) {
    val credibilityScore: Int
        get() = qualityScore

    fun qualityBadgeLabel(): String {
        val fmt = formatLabel.lowercase()
        return when {
            source == TrackSource.OFFLINE && (fileExt.equals("flac", true) || fmt.contains("flac")) -> "Tersimpan · FLAC"
            source == TrackSource.OFFLINE -> "Tersimpan"
            source == TrackSource.ITUNES_PREVIEW || recordingKind == RecordingKind.PREVIEW -> "Cuplikan 30 dtk"
            source == TrackSource.ARCHIVE_FLAC && (fileExt.equals("flac", true) || fmt.contains("flac")) -> "FLAC Lossless"
            verifiedCodec != null && verifiedBitrateKbps != null && verifiedBitrateKbps > 0 ->
                "${verifiedCodec.uppercase()} ${verifiedBitrateKbps} kbps"
            source == TrackSource.RADIO_FLAC && (verifiedCodec.equals("FLAC", true) || fmt.contains("flac")) -> "Radio FLAC"
            source == TrackSource.RADIO_FLAC -> "Radio Live"
            source == TrackSource.ARCHIVE_FLAC -> "Archive.org"
            source == TrackSource.AUDIUS -> "Streaming · Audius"
            source == TrackSource.YOUTUBE -> "Streaming · YouTube"
            else -> formatLabel.takeIf { it.isNotBlank() && !it.contains("320", ignoreCase = true) } ?: "Streaming"
        }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("source", source.wireValue)
        put("title", title)
        put("artist", artist)
        put("album", album ?: JSONObject.NULL)
        put("artworkUrl", artworkUrl ?: JSONObject.NULL)
        put("streamUrl", streamUrl)
        put("downloadUrl", downloadUrl ?: JSONObject.NULL)
        put("canDownload", canDownload)
        put("formatLabel", formatLabel)
        put("durationMs", durationMs ?: JSONObject.NULL)
        put("isLive", isLive)
        put("fileExt", fileExt ?: JSONObject.NULL)
        put("category", category ?: JSONObject.NULL)
        put("releaseYear", releaseYear ?: JSONObject.NULL)
        put("qualityScore", qualityScore)
        if (rawTitle != null) put("rawTitle", rawTitle)
        if (rawUploader != null) put("rawUploader", rawUploader)
        if (sourceId != null) put("sourceId", sourceId)
        if (recordingKind != RecordingKind.UNKNOWN) put("recordingKind", recordingKind.wireValue)
        if (region != TrackRegion.UNKNOWN) put("region", region.wireValue)
        if (workKey != null) put("workKey", workKey)
        if (alternateSourceIds.isNotEmpty()) put("alternateSourceIds", JSONArray(alternateSourceIds))
        if (verifiedBitrateKbps != null) put("verifiedBitrateKbps", verifiedBitrateKbps)
        if (verifiedCodec != null) put("verifiedCodec", verifiedCodec)
        if (audioFeatures != null) put("audioFeatures", audioFeatures.toJson())
    }

    companion object {
        fun fromJson(obj: JSONObject, allowEmptyStreamUrl: Boolean = false): TrackItem? {
            val id = obj.optString("id", "").trim()
            val streamUrl = obj.optString("streamUrl", "").trim()
            if (id.isEmpty() || (!allowEmptyStreamUrl && streamUrl.isEmpty())) return null
            val altList = mutableListOf<String>()
            obj.optJSONArray("alternateSourceIds")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i, "").takeIf { it.isNotBlank() }?.let(altList::add)
                }
            }
            return TrackItem(
                id = id,
                source = TrackSource.fromWire(obj.optString("source")),
                title = obj.optString("title", "Tanpa Judul"),
                artist = obj.optString("artist", "Artis"),
                album = obj.optString("album", "").takeIf { it.isNotEmpty() && !obj.isNull("album") },
                artworkUrl = obj.optString("artworkUrl", "").takeIf { it.isNotEmpty() && !obj.isNull("artworkUrl") },
                streamUrl = streamUrl,
                downloadUrl = obj.optString("downloadUrl", "").takeIf { it.isNotEmpty() && !obj.isNull("downloadUrl") },
                canDownload = obj.optBoolean("canDownload", false),
                formatLabel = obj.optString("formatLabel", "Streaming"),
                durationMs = if (obj.isNull("durationMs") || !obj.has("durationMs")) null else obj.optLong("durationMs").takeIf { it > 0L },
                isLive = obj.optBoolean("isLive", false),
                fileExt = obj.optString("fileExt", "").takeIf { it.isNotEmpty() && !obj.isNull("fileExt") },
                category = obj.optString("category", "").takeIf { it.isNotEmpty() && !obj.isNull("category") },
                releaseYear = if (obj.isNull("releaseYear") || !obj.has("releaseYear")) null else obj.optInt("releaseYear").takeIf { it > 0 },
                qualityScore = obj.optInt("qualityScore", 50).coerceIn(0, 100),
                rawTitle = obj.optString("rawTitle", "").takeIf { it.isNotEmpty() && !obj.isNull("rawTitle") },
                rawUploader = obj.optString("rawUploader", "").takeIf { it.isNotEmpty() && !obj.isNull("rawUploader") },
                sourceId = obj.optString("sourceId", "").takeIf { it.isNotEmpty() && !obj.isNull("sourceId") },
                recordingKind = RecordingKind.fromWire(obj.optString("recordingKind", "")),
                region = TrackRegion.fromWire(obj.optString("region", "")),
                workKey = obj.optString("workKey", "").takeIf { it.isNotEmpty() && !obj.isNull("workKey") },
                alternateSourceIds = altList,
                verifiedBitrateKbps = if (obj.isNull("verifiedBitrateKbps") || !obj.has("verifiedBitrateKbps")) null else obj.optInt("verifiedBitrateKbps").takeIf { it > 0 },
                verifiedCodec = obj.optString("verifiedCodec", "").takeIf { it.isNotEmpty() && !obj.isNull("verifiedCodec") },
                audioFeatures = AudioFeatureHint.fromJson(obj.optJSONObject("audioFeatures"))
            )
        }
    }
}

enum class SessionEndReason(val wireValue: String) {
    COMPLETED("completed"),
    SKIPPED("skipped"),
    REPLACED("replaced"),
    FAILED("failed"),
    STOPPED("stopped");

    companion object {
        fun fromWire(raw: String?): SessionEndReason = when (raw?.trim()?.lowercase()) {
            "completed" -> COMPLETED
            "skipped" -> SKIPPED
            "replaced" -> REPLACED
            "failed" -> FAILED
            else -> STOPPED
        }
    }
}

/**
 * Four distinct recommendation feedback actions (PRD A5):
 * - REPLACE_ROW ("Ganti lagu"): affects ONLY current queue row, no taste penalty.
 * - LESS_LIKE_THIS ("Kurangi lagu seperti ini"): soft decaying work/vibe penalty.
 * - LESS_ARTIST ("Kurangi artis ini"): soft decaying artist penalty (manual play stays allowed).
 * - BLOCK_WORK ("Jangan putar lagi"): explicit reversible work block.
 */
enum class FeedbackKind(val wireValue: String) {
    REPLACE_ROW("replace_row"),
    LESS_LIKE_THIS("less_like_this"),
    LESS_ARTIST("less_artist"),
    BLOCK_WORK("block_work");

    companion object {
        fun fromWire(raw: String?): FeedbackKind = when (raw?.trim()?.lowercase()) {
            "replace_row" -> REPLACE_ROW
            "less_like_this" -> LESS_LIKE_THIS
            "less_artist" -> LESS_ARTIST
            else -> BLOCK_WORK
        }
    }
}

data class ListeningSessionResult(
    val track: TrackItem,
    val origin: QueueOrigin,
    val activePlayedMs: Long,
    val trackDurationMs: Long,
    val endReason: SessionEndReason,
    val startedAtMonotonicMs: Long,
    val endedAtMonotonicMs: Long
)

data class BlockedTrackEntry(
    val trackId: String,
    val workKey: String?,
    val title: String,
    val artist: String,
    val blockedAt: Long
)

data class TasteProfile(
    val artistScores: Map<String, Float> = emptyMap(),
    val vibeScores: Map<String, Float> = emptyMap(),
    val penalizedTrackIds: Set<String> = emptySet(),
    val explicitlyBlockedTrackIds: Set<String> = emptySet(),
    val explicitlyBlockedWorkKeys: Set<String> = emptySet(),
    val coolingDownTrackIds: Set<String> = emptySet(),
    val recentSessionArtists: List<String> = emptyList(),
    val recentSessionVibes: List<String> = emptyList(),
    val recentSessionWorkKeys: List<String> = emptyList(),
    val recentSessionArtistWeights: Map<String, Float> = emptyMap(),
    val recentSessionVibeWeights: Map<String, Float> = emptyMap(),
    val softPenalizedWorkKeys: Map<String, Float> = emptyMap(),
    val softPenalizedArtists: Map<String, Float> = emptyMap(),
    val recentAutoPlayArtists: List<String> = emptyList(),
    val recentAutoPlayWorkKeys: List<String> = emptyList(),
    val explorationSlotOffset: Int = 0,
    val knownHeardArtists: Set<String> = emptySet(),
    val onboardingArtists: List<String> = emptyList(),
    val onboardingGenres: List<String> = emptyList(),
    val hasHistory: Boolean = false
) {
    companion object {
        val EMPTY = TasteProfile()
    }
}

data class LyricWord(
    val text: String,
    val startMs: Long,
    val endMs: Long
)

data class LyricLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList()
)

data class LyricsResult(
    val trackName: String,
    val artistName: String,
    val syncedLyrics: String?,
    val plainLyrics: String?
)

data class CatalogDetail(
    val slug: String,
    val title: String,
    val subtitle: String,
    val localCoverResName: String,
    val tracks: List<TrackItem>
)

data class PlaylistSummary(
    val id: String,
    val name: String,
    val trackCount: Int,
    val coverUrl: String?,
    val createdAt: Long,
    val updatedAt: Long
)

data class PlaylistDetail(
    val id: String,
    val name: String,
    val tracks: List<TrackItem>,
    val createdAt: Long,
    val updatedAt: Long
)

data class PlayHistoryEntry(
    val track: TrackItem,
    val lastPlayedAt: Long,
    val playCount: Int
)

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    FAILED
}

data class DownloadProgress(
    val trackId: String,
    val title: String,
    val status: DownloadStatus,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long? = null,
    val error: String? = null
) {
    val fraction: Float
        get() = if (totalBytes != null && totalBytes > 0L) {
            (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}

data class OfflineTrackRecord(
    val track: TrackItem,
    val localFilePath: String,
    val localArtworkPath: String?,
    val syncedLyrics: String?,
    val fileSizeBytes: Long,
    val downloadedAt: Long
)

data class EqPreset(
    val name: String,
    val bandsDb: List<Float>
)

val EQ_FREQUENCIES = listOf("32", "64", "125", "250", "500", "1K", "2K", "4K", "8K", "16K")

val EQ_PRESETS = listOf(
    EqPreset("Flat", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
    EqPreset("Audiophile", listOf(1.5f, 1f, 0.5f, 0f, 0f, 0.5f, 1.5f, 2f, 2f, 1.5f)),
    EqPreset("Bass Boost", listOf(6f, 5f, 3.5f, 1.5f, 0f, 0f, 0f, 0.5f, 1f, 1f)),
    EqPreset("EDM / DJ", listOf(5.5f, 4.5f, 2f, -1f, -1.5f, 0.5f, 2.5f, 3.5f, 4f, 3.5f)),
    EqPreset("Vocal Clarity", listOf(-1.5f, -1f, 0f, 1.5f, 3f, 3.5f, 2.5f, 1f, 0f, -0.5f)),
    EqPreset("Studio Bright", listOf(0f, 0.5f, 0.5f, 0f, 0.5f, 1.5f, 2.5f, 3.5f, 4f, 3.5f))
)

data class EqSettings(
    val presetName: String = "Flat",
    val bandsDb: List<Float> = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("presetName", presetName)
        put("bandsDb", JSONArray(bandsDb.map { it.toDouble() }))
    }

    companion object {
        fun fromJson(obj: JSONObject?): EqSettings {
            if (obj == null) return EqSettings()
            val preset = obj.optString("presetName", "Flat")
            val arr = obj.optJSONArray("bandsDb")
            val bands = if (arr != null && arr.length() == 10) {
                List(10) { i -> arr.optDouble(i, 0.0).toFloat().coerceIn(-12f, 12f) }
            } else {
                List(10) { 0f }
            }
            return EqSettings(preset, bands)
        }
    }
}

enum class DeviceKind(val wireValue: String) {
    DESKTOP("desktop"),
    MOBILE("mobile"),
    WEB("web");

    companion object {
        fun fromWire(raw: String?): DeviceKind = when (raw?.lowercase()) {
            "desktop" -> DESKTOP
            "web" -> WEB
            else -> MOBILE
        }
    }
}

data class DeviceInfo(
    val id: String,
    val name: String,
    val kind: DeviceKind,
    val lastSeenEpochMs: Long = 0L
) {
    companion object {
        fun fromJson(obj: JSONObject): DeviceInfo? {
            val id = obj.optString("id", "").trim()
            if (id.isEmpty()) return null
            return DeviceInfo(
                id = id,
                name = obj.optString("name", "Perangkat"),
                kind = DeviceKind.fromWire(obj.optString("kind")),
                lastSeenEpochMs = obj.optLong("lastSeenEpochMs", 0L)
            )
        }
    }
}

enum class SleepTimerOption(val label: String, val minutes: Int) {
    OFF("Mati", 0),
    MIN_15("15 mnt", 15),
    MIN_30("30 mnt", 30),
    MIN_45("45 mnt", 45),
    MIN_60("60 mnt", 60),
    END_OF_TRACK("Akhir Lagu", -1)
}

enum class QueueOrigin(val wireValue: String) {
    MANUAL("manual"),
    COLLECTION("collection"),
    AUTOPLAY("autoplay");

    companion object {
        fun fromWire(raw: String?): QueueOrigin = when (raw?.trim()?.lowercase()) {
            "manual" -> MANUAL
            "collection" -> COLLECTION
            "autoplay" -> AUTOPLAY
            else -> COLLECTION
        }
    }
}

/**
 * Algorithmic continuation session kind (PRD A4).
 * Strictly separate from live broadcast radio stations (TrackItem.isLive == true).
 */
enum class PlaybackSessionKind(val wireValue: String, val displayLabel: String) {
    STANDARD("standard", "Standar"),
    WAVE("wave", "Wave Personal"),
    TRACK_RADIO("track_radio", "Radio Lagu"),
    ARTIST_RADIO("artist_radio", "Radio Artis");

    companion object {
        fun fromWire(raw: String?): PlaybackSessionKind = when (raw?.trim()?.lowercase()) {
            "wave" -> WAVE
            "track_radio" -> TRACK_RADIO
            "artist_radio" -> ARTIST_RADIO
            else -> STANDARD
        }
    }
}

enum class RecommendationMode(val wireValue: String, val label: String) {
    SIMILAR("similar", "Senada"),
    BALANCED("balanced", "Seimbang"),
    EXPLORE("explore", "Eksplorasi");

    companion object {
        fun fromWire(raw: String?): RecommendationMode = when (raw?.trim()?.lowercase()) {
            "similar", "senada" -> SIMILAR
            "explore", "eksplorasi" -> EXPLORE
            else -> BALANCED
        }
    }
}

data class QueueEntry(
    val queueEntryId: String,
    val track: TrackItem,
    val origin: QueueOrigin,
    val reason: String? = null
)

enum class NowPlayingMode(val wireValue: String, val label: String) {
    CLASSIC("classic", "Klasik"),
    LYRICS("lyrics", "Lirik"),
    FOCUS("focus", "Fokus");

    companion object {
        fun fromWire(raw: String?): NowPlayingMode = when (raw?.trim()?.lowercase()) {
            "lyrics", "lirik" -> LYRICS
            "focus", "fokus" -> FOCUS
            else -> CLASSIC
        }
    }
}

data class AppSettings(
    val deviceName: String = "ENWave Android",
    val preferredQuality: AudioQuality = AudioQuality.MAX,
    val desktopSyncUrl: String = "",
    val autoPlayEnabled: Boolean = true,
    val crossfadeEnabled: Boolean = false,
    val crossfadeSec: Int = 0,
    val volumeNormalizationEnabled: Boolean = false,
    val recommendationMode: RecommendationMode = RecommendationMode.BALANCED,
    val nowPlayingMode: NowPlayingMode = NowPlayingMode.CLASSIC
)

data class PlaybackState(
    val currentTrack: TrackItem? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val queue: List<TrackItem> = emptyList(),
    val queueEntries: List<QueueEntry> = emptyList(),
    val currentIndex: Int = -1,
    val historyStack: List<TrackItem> = emptyList(),
    val shuffleEnabled: Boolean = false,
    val shuffleMode: ShuffleMode = ShuffleMode.OFF,
    val flowAvailable: Boolean = false,
    val flowFallbackNotice: String? = null,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val autoPlayEnabled: Boolean = true,
    val crossfadeEnabled: Boolean = false,
    val crossfadeSec: Int = 0,
    val crossfadeStatusLabel: String = "Gapless (0 dtk · tanpa fade)",
    val volumeNormalizationEnabled: Boolean = false,
    val normalizationStatusLabel: String = "Normalisasi nonaktif (gain asli 0.0 dB)",
    val actualStreamFormatLabel: String? = null,
    val playbackQuality: String? = null,
    val deviceOutputFormatLabel: String? = null,
    val activeOutputRouteKey: String = "default",
    val hardwareEqBandHz: List<Int> = emptyList(),
    val recommendationMode: RecommendationMode = RecommendationMode.BALANCED,
    val sessionKind: PlaybackSessionKind = PlaybackSessionKind.STANDARD,
    val sessionSeedLabel: String? = null,
    val sessionAutoPlayOverride: Boolean = false,
    val queueGeneration: Long = 0L,
    val isFetchingAutoPlay: Boolean = false,
    val eqSettings: EqSettings = EqSettings(),
    val sleepTimerOption: SleepTimerOption = SleepTimerOption.OFF,
    val sleepRemainingSec: Int = 0,
    val lyricLines: List<LyricLine> = emptyList(),
    val plainLyrics: String? = null,
    val lyricsLoading: Boolean = false,
    val lyricOffsetMs: Long = 0L,
    val activeLyricIndex: Int = -1,
    val activeWordIndex: Int = -1,
    val errorMessage: String? = null
) {
    val upcomingEntries: List<QueueEntry>
        get() = if (currentIndex in queueEntries.indices && currentIndex + 1 < queueEntries.size) {
            queueEntries.subList(currentIndex + 1, queueEntries.size)
        } else {
            emptyList()
        }

    val upcomingManualEntries: List<QueueEntry>
        get() = upcomingEntries.filter { it.origin == QueueOrigin.MANUAL }

    val upcomingCollectionEntries: List<QueueEntry>
        get() = upcomingEntries.filter { it.origin == QueueOrigin.COLLECTION }

    val upcomingAutoPlayEntries: List<QueueEntry>
        get() = upcomingEntries.filter { it.origin == QueueOrigin.AUTOPLAY }

    val upcomingTracks: List<TrackItem>
        get() = if (currentIndex in queue.indices && currentIndex + 1 < queue.size) {
            queue.subList(currentIndex + 1, queue.size)
        } else {
            emptyList()
        }

    val prevTrack: TrackItem?
        get() = when {
            currentIndex > 0 && currentIndex - 1 in queue.indices -> queue[currentIndex - 1]
            else -> historyStack.lastOrNull()
        }

    val nextTrack: TrackItem?
        get() = if (currentIndex in queue.indices && currentIndex + 1 < queue.size) {
            queue[currentIndex + 1]
        } else {
            null
        }
}
