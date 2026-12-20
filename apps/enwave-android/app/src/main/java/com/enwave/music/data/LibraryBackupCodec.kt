package com.enwave.music.data

import com.enwave.music.model.AppSettings
import com.enwave.music.model.AudioQuality
import com.enwave.music.model.NowPlayingMode
import com.enwave.music.model.PlaylistDetail
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

data class BackupPlaylistEntry(
    val id: String,
    val name: String,
    val tracks: List<TrackItem>
)

data class BackupPortablePreferences(
    val preferredQuality: AudioQuality? = null,
    val recommendationMode: RecommendationMode? = null,
    val autoPlayEnabled: Boolean? = null,
    val crossfadeSec: Int? = null,
    val volumeNormalizationEnabled: Boolean? = null,
    val nowPlayingMode: NowPlayingMode? = null
)

data class ParsedLibraryBackup(
    val schemaVersion: Int,
    val exportedAt: String,
    val playlists: List<BackupPlaylistEntry>,
    val favorites: List<TrackItem>,
    val preferences: BackupPortablePreferences,
    val skippedInvalid: Int
)

data class LibraryImportSummary(
    val schemaVersion: Int,
    val playlistsAdded: Int = 0,
    val playlistsMerged: Int = 0,
    val playlistEntriesAdded: Int = 0,
    val favoritesAdded: Int = 0,
    val duplicatesPreserved: Int = 0,
    val skippedInvalid: Int = 0,
    val preferencesApplied: Boolean = false
) {
    fun formatHumanSummary(): String =
        "Impor v$schemaVersion selesai: +$playlistsAdded playlist baru, $playlistsMerged digabung (+$playlistEntriesAdded entri), +$favoritesAdded favorit."
}

/**
 * B6 Versioned JSON Library Export & Import Codec (schemaVersion = 1).
 * Interoperable with Rust `LibraryBackupV1` and Desktop UI `libraryBackup.ts`.
 * Strips private paths, signed/temporary URLs, API keys, credentials, and device-only URLs.
 */
object LibraryBackupCodec {
    const val SCHEMA_VERSION: Int = 1

    private val SENSITIVE_QUERY_KEYS = listOf(
        "token=", "sig=", "signature=", "x-amz-", "expires=",
        "auth=", "apikey=", "api_key=", "key=", "access_token=", "secret="
    )

    fun isUnsafeOrPrivateUrl(raw: String?): Boolean {
        val trimmed = raw?.trim() ?: return false
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()
        if (lower.startsWith("file://") ||
            lower.startsWith("content://") ||
            lower.startsWith("\\\\") ||
            lower.startsWith("/storage/") ||
            lower.startsWith("/data/") ||
            lower.startsWith("/users/") ||
            lower.startsWith("/home/") ||
            lower.startsWith("/var/") ||
            lower.startsWith("/tmp/") ||
            lower.startsWith("/mnt/")
        ) {
            return true
        }
        if (trimmed.length >= 3 && trimmed[0].isLetter() && trimmed[1] == ':' && (trimmed[2] == '\\' || trimmed[2] == '/')) {
            return true
        }
        val queryIdx = lower.indexOf('?')
        if (queryIdx >= 0) {
            val query = lower.substring(queryIdx + 1)
            if (SENSITIVE_QUERY_KEYS.any { query.contains(it) }) return true
        }
        return false
    }

    fun sanitizeTrackForBackup(track: TrackItem): TrackItem {
        val safeSource = if (track.source == TrackSource.OFFLINE) {
            when {
                track.id.startsWith("archive:") -> TrackSource.ARCHIVE_FLAC
                track.id.startsWith("radio:") -> TrackSource.RADIO_FLAC
                else -> TrackSource.AUDIUS
            }
        } else {
            track.source
        }
        return track.copy(
            source = safeSource,
            streamUrl = if (isUnsafeOrPrivateUrl(track.streamUrl)) "" else track.streamUrl,
            downloadUrl = track.downloadUrl?.takeUnless { isUnsafeOrPrivateUrl(it) },
            artworkUrl = track.artworkUrl?.takeUnless { isUnsafeOrPrivateUrl(it) }
        )
    }

    fun encodeBackup(
        playlists: List<PlaylistDetail>,
        favorites: List<TrackItem>,
        settings: AppSettings,
        exportedAtIso: String = Instant.now().toString()
    ): String {
        val plArr = JSONArray()
        for (pl in playlists) {
            val trArr = JSONArray()
            pl.tracks.forEach { trArr.put(sanitizeTrackForBackup(it).toJson()) }
            plArr.put(
                JSONObject().apply {
                    put("id", pl.id)
                    put("name", pl.name)
                    put("tracks", trArr)
                }
            )
        }

        val favArr = JSONArray()
        favorites.forEach { favArr.put(sanitizeTrackForBackup(it).toJson()) }

        // Only portable non-secret preferences (NEVER desktopSyncUrl, deviceName, tokens, or API keys)
        val prefsObj = JSONObject().apply {
            put("preferredQuality", settings.preferredQuality.wireValue)
            put("recommendationMode", settings.recommendationMode.wireValue)
            put("autoPlayEnabled", settings.autoPlayEnabled)
            put("crossfadeSec", settings.crossfadeSec.coerceIn(0, 12))
            put("volumeNormalizationEnabled", settings.volumeNormalizationEnabled)
            put("nowPlayingMode", settings.nowPlayingMode.wireValue)
        }

        return JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("exportedAt", exportedAtIso)
            put("playlists", plArr)
            put("favorites", favArr)
            put("preferences", prefsObj)
        }.toString(2)
    }

    fun parseAndValidate(rawJson: String): Result<ParsedLibraryBackup> {
        val root = try {
            JSONObject(rawJson)
        } catch (t: Throwable) {
            return Result.failure(IllegalArgumentException("Format JSON rusak: ${t.message}"))
        }
        if (!root.has("schemaVersion")) {
            return Result.failure(IllegalArgumentException("Field schemaVersion tidak ditemukan"))
        }
        val version = root.optInt("schemaVersion", -1)
        if (version != SCHEMA_VERSION) {
            return Result.failure(
                IllegalArgumentException("Versi skema tidak didukung: v$version (hanya v$SCHEMA_VERSION)")
            )
        }

        var skipped = 0
        val playlists = mutableListOf<BackupPlaylistEntry>()
        if (root.has("playlists")) {
            val plArr = root.optJSONArray("playlists")
                ?: return Result.failure(IllegalArgumentException("Field playlists harus berupa array"))
            for (i in 0 until plArr.length()) {
                val pObj = plArr.optJSONObject(i)
                if (pObj == null) {
                    skipped++
                    continue
                }
                val name = pObj.optString("name", "").trim()
                if (name.isEmpty()) {
                    skipped++
                    continue
                }
                val id = pObj.optString("id", "").trim()
                val tracks = mutableListOf<TrackItem>()
                val trArr = pObj.optJSONArray("tracks")
                if (trArr != null) {
                    for (j in 0 until trArr.length()) {
                        val tObj = trArr.optJSONObject(j)
                        val parsed = tObj?.let { TrackItem.fromJson(it, allowEmptyStreamUrl = true) }
                        if (parsed == null || parsed.id.isBlank() || parsed.title.isBlank()) {
                            skipped++
                        } else {
                            tracks.add(sanitizeTrackForBackup(parsed))
                        }
                    }
                }
                playlists.add(BackupPlaylistEntry(id = id, name = name, tracks = tracks))
            }
        }

        val favorites = mutableListOf<TrackItem>()
        if (root.has("favorites")) {
            val favArr = root.optJSONArray("favorites")
                ?: return Result.failure(IllegalArgumentException("Field favorites harus berupa array"))
            for (i in 0 until favArr.length()) {
                val tObj = favArr.optJSONObject(i)
                val parsed = tObj?.let { TrackItem.fromJson(it, allowEmptyStreamUrl = true) }
                if (parsed == null || parsed.id.isBlank() || parsed.title.isBlank()) {
                    skipped++
                } else {
                    favorites.add(sanitizeTrackForBackup(parsed))
                }
            }
        }

        val prefsObj = root.optJSONObject("preferences")
        val prefs = if (prefsObj != null) {
            BackupPortablePreferences(
                preferredQuality = if (prefsObj.has("preferredQuality"))
                    AudioQuality.fromWire(prefsObj.optString("preferredQuality")) else null,
                recommendationMode = if (prefsObj.has("recommendationMode"))
                    RecommendationMode.fromWire(prefsObj.optString("recommendationMode")) else null,
                autoPlayEnabled = if (prefsObj.has("autoPlayEnabled"))
                    prefsObj.optBoolean("autoPlayEnabled") else null,
                crossfadeSec = if (prefsObj.has("crossfadeSec"))
                    prefsObj.optInt("crossfadeSec").coerceIn(0, 12) else null,
                volumeNormalizationEnabled = if (prefsObj.has("volumeNormalizationEnabled"))
                    prefsObj.optBoolean("volumeNormalizationEnabled") else null,
                nowPlayingMode = if (prefsObj.has("nowPlayingMode"))
                    NowPlayingMode.fromWire(prefsObj.optString("nowPlayingMode")) else null
            )
        } else {
            BackupPortablePreferences()
        }

        return Result.success(
            ParsedLibraryBackup(
                schemaVersion = version,
                exportedAt = root.optString("exportedAt", ""),
                playlists = playlists,
                favorites = favorites,
                preferences = prefs,
                skippedInvalid = skipped
            )
        )
    }

    /**
     * Pure multiset diff preserving intentional duplicates inside a playlist while guaranteeing
     * double-import idempotency: returns only entries whose occurrence index exceeds [existingCounts].
     */
    fun computeEntriesToAppendForMerge(
        existingTrackIds: List<String>,
        incomingTracks: List<TrackItem>
    ): Pair<List<TrackItem>, Int> {
        val existingCounts = mutableMapOf<String, Int>()
        existingTrackIds.forEach { existingCounts[it] = (existingCounts[it] ?: 0) + 1 }

        val incomingSeen = mutableMapOf<String, Int>()
        val toAppend = mutableListOf<TrackItem>()
        var duplicatesPreserved = 0
        for (tr in incomingTracks) {
            val nth = (incomingSeen[tr.id] ?: 0) + 1
            incomingSeen[tr.id] = nth
            if (nth > 1) duplicatesPreserved++
            val already = existingCounts[tr.id] ?: 0
            if (nth > already) {
                toAppend.add(tr)
            }
        }
        return toAppend to duplicatesPreserved
    }
}
