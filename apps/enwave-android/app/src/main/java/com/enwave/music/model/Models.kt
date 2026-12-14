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
        subtitle = "Prioritas FLAC Lossless & 320 kbps",
        badge = "Maks"
    ),
    HIGH(
        wireValue = "high",
        label = "Tinggi",
        subtitle = "Streaming 320 kbps cepat & jernih",
        badge = "320k"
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
    val formatLabel: String = "320 kbps",
    val durationMs: Long? = null,
    val isLive: Boolean = false,
    val fileExt: String? = null,
    val category: String? = null,
    val releaseYear: Int? = null,
    val qualityScore: Int = 50
) {
    fun qualityBadgeLabel(): String {
        val fmt = formatLabel.lowercase()
        return when {
            source == TrackSource.OFFLINE && (fileExt.equals("flac", true) || fmt.contains("flac")) -> "Offline FLAC"
            source == TrackSource.OFFLINE -> "Offline HD"
            source == TrackSource.ARCHIVE_FLAC && (fileExt.equals("flac", true) || fmt.contains("flac")) -> "FLAC Lossless"
            source == TrackSource.RADIO_FLAC && fmt.contains("flac") -> "Radio FLAC"
            source == TrackSource.RADIO_FLAC -> "Radio Live"
            source == TrackSource.AUDIUS -> "320 kbps"
            else -> formatLabel.ifBlank { "320 kbps" }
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
    }

    companion object {
        fun fromJson(obj: JSONObject): TrackItem? {
            val id = obj.optString("id", "").trim()
            val streamUrl = obj.optString("streamUrl", "").trim()
            if (id.isEmpty() || streamUrl.isEmpty()) return null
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
                formatLabel = obj.optString("formatLabel", "320 kbps"),
                durationMs = if (obj.isNull("durationMs") || !obj.has("durationMs")) null else obj.optLong("durationMs").takeIf { it > 0L },
                isLive = obj.optBoolean("isLive", false),
                fileExt = obj.optString("fileExt", "").takeIf { it.isNotEmpty() && !obj.isNull("fileExt") },
                category = obj.optString("category", "").takeIf { it.isNotEmpty() && !obj.isNull("category") },
                releaseYear = if (obj.isNull("releaseYear") || !obj.has("releaseYear")) null else obj.optInt("releaseYear").takeIf { it > 0 },
                qualityScore = obj.optInt("qualityScore", 50).coerceIn(0, 100)
            )
        }
    }
}

data class TasteProfile(
    val artistScores: Map<String, Float> = emptyMap(),
    val vibeScores: Map<String, Float> = emptyMap(),
    val penalizedTrackIds: Set<String> = emptySet()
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

data class AppSettings(
    val deviceName: String = "ENWave Android",
    val preferredQuality: AudioQuality = AudioQuality.MAX,
    val desktopSyncUrl: String = "",
    val autoPlayEnabled: Boolean = true,
    val crossfadeEnabled: Boolean = false
)

data class PlaybackState(
    val currentTrack: TrackItem? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val queue: List<TrackItem> = emptyList(),
    val currentIndex: Int = -1,
    val historyStack: List<TrackItem> = emptyList(),
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val autoPlayEnabled: Boolean = true,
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
