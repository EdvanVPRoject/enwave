package com.enwave.music.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import com.enwave.music.model.AppSettings
import com.enwave.music.model.AudioQuality
import com.enwave.music.model.CatalogDetail
import com.enwave.music.model.EqSettings
import com.enwave.music.model.OfflineTrackRecord
import com.enwave.music.model.PlayHistoryEntry
import com.enwave.music.model.PlaylistDetail
import com.enwave.music.model.PlaylistSummary
import com.enwave.music.model.TasteProfile
import com.enwave.music.model.TrackItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class EnwaveDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val appContext = context.applicationContext

    companion object {
        private const val DB_NAME = "enwave_native.db"
        private const val DB_VERSION = 3
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS favorites (
                track_id TEXT PRIMARY KEY,
                track_json TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS playlists (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS playlist_items (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                playlist_id TEXT NOT NULL,
                track_id TEXT NOT NULL,
                track_json TEXT NOT NULL,
                position INTEGER NOT NULL,
                added_at INTEGER NOT NULL,
                UNIQUE(playlist_id, track_id)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS play_history (
                track_id TEXT PRIMARY KEY,
                track_json TEXT NOT NULL,
                last_played_at INTEGER NOT NULL,
                play_count INTEGER NOT NULL DEFAULT 1
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS offline_tracks (
                track_id TEXT PRIMARY KEY,
                track_json TEXT NOT NULL,
                local_file_path TEXT NOT NULL,
                local_artwork_path TEXT,
                synced_lyrics TEXT,
                file_size_bytes INTEGER NOT NULL,
                downloaded_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS lyric_offsets (
                track_id TEXT PRIMARY KEY,
                offset_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS search_history (
                query TEXT PRIMARY KEY,
                searched_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS kv_settings (
                k TEXT PRIMARY KEY,
                v TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS taste_signals (
                entity_key TEXT PRIMARY KEY,
                entity_type TEXT NOT NULL,
                score REAL NOT NULL DEFAULT 0.0,
                play_count INTEGER NOT NULL DEFAULT 0,
                skip_count INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS catalog_cache (
                cache_key TEXT PRIMARY KEY,
                payload_json TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    // --- Settings ---

    @Synchronized
    fun getSetting(key: String, default: String = ""): String {
        readableDatabase.rawQuery("SELECT v FROM kv_settings WHERE k = ?", arrayOf(key)).use { c ->
            return if (c.moveToFirst()) c.getString(0) else default
        }
    }

    @Synchronized
    fun setSetting(key: String, value: String) {
        val cv = ContentValues().apply {
            put("k", key)
            put("v", value)
        }
        writableDatabase.insertWithOnConflict("kv_settings", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getOrCreateDeviceId(): String {
        val existing = getSetting("device_id")
        if (existing.isNotEmpty()) return existing
        val created = "android-" + UUID.randomUUID().toString().take(8)
        setSetting("device_id", created)
        return created
    }

    @Synchronized
    fun loadSettings(): AppSettings {
        return AppSettings(
            deviceName = getSetting("device_name", "ENWave Android").ifBlank { "ENWave Android" },
            preferredQuality = AudioQuality.fromWire(getSetting("preferred_quality", "max")),
            desktopSyncUrl = getSetting("desktop_sync_url", ""),
            autoPlayEnabled = getSetting("auto_play_enabled", "true") != "false",
            crossfadeEnabled = getSetting("crossfade_enabled", "false") == "true"
        )
    }

    @Synchronized
    fun saveSettings(settings: AppSettings) {
        setSetting("device_name", settings.deviceName.trim().ifBlank { "ENWave Android" })
        setSetting("preferred_quality", settings.preferredQuality.wireValue)
        setSetting("desktop_sync_url", settings.desktopSyncUrl.trim())
        setSetting("auto_play_enabled", settings.autoPlayEnabled.toString())
        setSetting("crossfade_enabled", settings.crossfadeEnabled.toString())
    }

    @Synchronized
    fun loadEqSettings(): EqSettings {
        val raw = getSetting("eq_settings", "")
        if (raw.isBlank()) return EqSettings()
        return try {
            EqSettings.fromJson(JSONObject(raw))
        } catch (_: Throwable) {
            EqSettings()
        }
    }

    @Synchronized
    fun saveEqSettings(eq: EqSettings) {
        setSetting("eq_settings", eq.toJson().toString())
    }

    // --- Lyric Offsets ---

    @Synchronized
    fun getLyricOffsetMs(trackId: String): Long {
        readableDatabase.rawQuery(
            "SELECT offset_ms FROM lyric_offsets WHERE track_id = ?",
            arrayOf(trackId)
        ).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    @Synchronized
    fun setLyricOffsetMs(trackId: String, offsetMs: Long) {
        val clamped = offsetMs.coerceIn(-15_000L, 15_000L)
        val cv = ContentValues().apply {
            put("track_id", trackId)
            put("offset_ms", clamped)
        }
        writableDatabase.insertWithOnConflict("lyric_offsets", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // --- Favorites ---

    @Synchronized
    fun listFavorites(): List<TrackItem> {
        val out = mutableListOf<TrackItem>()
        readableDatabase.rawQuery(
            "SELECT track_json FROM favorites ORDER BY created_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                try {
                    TrackItem.fromJson(JSONObject(c.getString(0)))?.let { out.add(it) }
                } catch (_: Throwable) {}
            }
        }
        return out
    }

    @Synchronized
    fun isFavorite(trackId: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM favorites WHERE track_id = ? LIMIT 1",
            arrayOf(trackId)
        ).use { c ->
            return c.moveToFirst()
        }
    }

    @Synchronized
    fun toggleFavorite(track: TrackItem): Boolean {
        return if (isFavorite(track.id)) {
            writableDatabase.delete("favorites", "track_id = ?", arrayOf(track.id))
            false
        } else {
            val cv = ContentValues().apply {
                put("track_id", track.id)
                put("track_json", track.toJson().toString())
                put("created_at", System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict("favorites", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            true
        }
    }

    // --- Play History ---

    @Synchronized
    fun recordPlayHistory(track: TrackItem) {
        val now = System.currentTimeMillis()
        var currentCount = 0
        readableDatabase.rawQuery(
            "SELECT play_count FROM play_history WHERE track_id = ?",
            arrayOf(track.id)
        ).use { c ->
            if (c.moveToFirst()) currentCount = c.getInt(0)
        }
        val cv = ContentValues().apply {
            put("track_id", track.id)
            put("track_json", track.toJson().toString())
            put("last_played_at", now)
            put("play_count", currentCount + 1)
        }
        writableDatabase.insertWithOnConflict("play_history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun listHistory(limit: Int = 50): List<PlayHistoryEntry> {
        val out = mutableListOf<PlayHistoryEntry>()
        readableDatabase.rawQuery(
            "SELECT track_json, last_played_at, play_count FROM play_history ORDER BY last_played_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                try {
                    val tr = TrackItem.fromJson(JSONObject(c.getString(0))) ?: continue
                    out.add(PlayHistoryEntry(tr, c.getLong(1), c.getInt(2)))
                } catch (_: Throwable) {}
            }
        }
        return out
    }

    // --- Search History ---

    @Synchronized
    fun addSearchHistory(query: String) {
        val q = query.trim()
        if (q.length < 2) return
        val cv = ContentValues().apply {
            put("query", q)
            put("searched_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("search_history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun listSearchHistory(limit: Int = 10): List<String> {
        val out = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT query FROM search_history ORDER BY searched_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    @Synchronized
    fun removeSearchHistory(query: String) {
        writableDatabase.delete("search_history", "query = ?", arrayOf(query))
    }

    // --- Playlists ---

    @Synchronized
    fun listPlaylists(): List<PlaylistSummary> {
        val out = mutableListOf<PlaylistSummary>()
        readableDatabase.rawQuery(
            """
            SELECT p.id, p.name, p.created_at, p.updated_at,
                   (SELECT COUNT(*) FROM playlist_items pi WHERE pi.playlist_id = p.id) AS cnt,
                   (SELECT track_json FROM playlist_items pi WHERE pi.playlist_id = p.id ORDER BY position ASC LIMIT 1) AS first_track
            FROM playlists p
            ORDER BY p.updated_at DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                val firstJson = c.getString(5)
                val cover = if (!firstJson.isNullOrBlank()) {
                    try {
                        TrackItem.fromJson(JSONObject(firstJson))?.artworkUrl
                    } catch (_: Throwable) {
                        null
                    }
                } else null
                out.add(
                    PlaylistSummary(
                        id = c.getString(0),
                        name = c.getString(1),
                        trackCount = c.getInt(4),
                        coverUrl = cover,
                        createdAt = c.getLong(2),
                        updatedAt = c.getLong(3)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun createPlaylist(name: String): PlaylistSummary {
        val id = "pl-" + UUID.randomUUID().toString().take(8)
        val now = System.currentTimeMillis()
        val cleanName = name.trim().ifBlank { "Playlist Baru" }
        val cv = ContentValues().apply {
            put("id", id)
            put("name", cleanName)
            put("created_at", now)
            put("updated_at", now)
        }
        writableDatabase.insert("playlists", null, cv)
        return PlaylistSummary(id, cleanName, 0, null, now, now)
    }

    @Synchronized
    fun renamePlaylist(playlistId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        val cv = ContentValues().apply {
            put("name", clean)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("playlists", cv, "id = ?", arrayOf(playlistId))
    }

    @Synchronized
    fun deletePlaylist(playlistId: String) {
        writableDatabase.delete("playlist_items", "playlist_id = ?", arrayOf(playlistId))
        writableDatabase.delete("playlists", "id = ?", arrayOf(playlistId))
    }

    @Synchronized
    fun getPlaylistDetail(playlistId: String): PlaylistDetail? {
        var name = ""
        var created = 0L
        var updated = 0L
        readableDatabase.rawQuery(
            "SELECT name, created_at, updated_at FROM playlists WHERE id = ?",
            arrayOf(playlistId)
        ).use { c ->
            if (!c.moveToFirst()) return null
            name = c.getString(0)
            created = c.getLong(1)
            updated = c.getLong(2)
        }
        val tracks = mutableListOf<TrackItem>()
        readableDatabase.rawQuery(
            "SELECT track_json FROM playlist_items WHERE playlist_id = ? ORDER BY position ASC, added_at ASC",
            arrayOf(playlistId)
        ).use { c ->
            while (c.moveToNext()) {
                try {
                    TrackItem.fromJson(JSONObject(c.getString(0)))?.let { tracks.add(it) }
                } catch (_: Throwable) {}
            }
        }
        return PlaylistDetail(playlistId, name, tracks, created, updated)
    }

    @Synchronized
    fun addTrackToPlaylist(playlistId: String, track: TrackItem) {
        var maxPos = 0
        readableDatabase.rawQuery(
            "SELECT COALESCE(MAX(position), 0) FROM playlist_items WHERE playlist_id = ?",
            arrayOf(playlistId)
        ).use { c ->
            if (c.moveToFirst()) maxPos = c.getInt(0)
        }
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("playlist_id", playlistId)
            put("track_id", track.id)
            put("track_json", track.toJson().toString())
            put("position", maxPos + 1)
            put("added_at", now)
        }
        writableDatabase.insertWithOnConflict("playlist_items", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        val pCv = ContentValues().apply { put("updated_at", now) }
        writableDatabase.update("playlists", pCv, "id = ?", arrayOf(playlistId))
    }

    @Synchronized
    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        writableDatabase.delete(
            "playlist_items",
            "playlist_id = ? AND track_id = ?",
            arrayOf(playlistId, trackId)
        )
        val pCv = ContentValues().apply { put("updated_at", System.currentTimeMillis()) }
        writableDatabase.update("playlists", pCv, "id = ?", arrayOf(playlistId))
    }

    // --- Offline Downloads ---

    @Synchronized
    fun saveOfflineTrack(record: OfflineTrackRecord) {
        val cv = ContentValues().apply {
            put("track_id", record.track.id)
            put("track_json", record.track.toJson().toString())
            put("local_file_path", record.localFilePath)
            put("local_artwork_path", record.localArtworkPath)
            put("synced_lyrics", record.syncedLyrics)
            put("file_size_bytes", record.fileSizeBytes)
            put("downloaded_at", record.downloadedAt)
        }
        writableDatabase.insertWithOnConflict("offline_tracks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun offlineMediaExists(path: String): Boolean {
        if (path.isBlank()) return false
        return if (path.startsWith("content://")) {
            try {
                appContext.contentResolver.openAssetFileDescriptor(Uri.parse(path), "r")?.use { true } ?: false
            } catch (_: Throwable) {
                false
            }
        } else {
            File(path).exists()
        }
    }

    @Synchronized
    fun listOfflineTracks(): List<OfflineTrackRecord> {
        val out = mutableListOf<OfflineTrackRecord>()
        readableDatabase.rawQuery(
            """
            SELECT track_json, local_file_path, local_artwork_path, synced_lyrics, file_size_bytes, downloaded_at
            FROM offline_tracks ORDER BY downloaded_at DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                try {
                    val tr = TrackItem.fromJson(JSONObject(c.getString(0))) ?: continue
                    val path = c.getString(1)
                    if (!offlineMediaExists(path)) continue
                    out.add(
                        OfflineTrackRecord(
                            track = tr,
                            localFilePath = path,
                            localArtworkPath = c.getString(2),
                            syncedLyrics = c.getString(3),
                            fileSizeBytes = c.getLong(4),
                            downloadedAt = c.getLong(5)
                        )
                    )
                } catch (_: Throwable) {}
            }
        }
        return out
    }

    @Synchronized
    fun getOfflineTrack(trackId: String): OfflineTrackRecord? {
        readableDatabase.rawQuery(
            """
            SELECT track_json, local_file_path, local_artwork_path, synced_lyrics, file_size_bytes, downloaded_at
            FROM offline_tracks WHERE track_id = ? LIMIT 1
            """.trimIndent(),
            arrayOf(trackId)
        ).use { c ->
            if (!c.moveToFirst()) return null
            val path = c.getString(1)
            if (!offlineMediaExists(path)) return null
            val tr = TrackItem.fromJson(JSONObject(c.getString(0))) ?: return null
            return OfflineTrackRecord(
                track = tr,
                localFilePath = path,
                localArtworkPath = c.getString(2),
                syncedLyrics = c.getString(3),
                fileSizeBytes = c.getLong(4),
                downloadedAt = c.getLong(5)
            )
        }
    }

    @Synchronized
    fun deleteOfflineTrack(trackId: String) {
        val existing = getOfflineTrack(trackId)
        writableDatabase.delete("offline_tracks", "track_id = ?", arrayOf(trackId))
        existing?.let { rec ->
            try {
                if (rec.localFilePath.startsWith("content://")) {
                    appContext.contentResolver.delete(Uri.parse(rec.localFilePath), null, null)
                } else {
                    File(rec.localFilePath).delete()
                }
            } catch (_: Throwable) {}
            rec.localArtworkPath?.let { p -> try { File(p).delete() } catch (_: Throwable) {} }
        }
    }

    // --- Behavioral Taste Profile (YouTube Music-style local learning) ---

    @Synchronized
    private fun upsertTasteSignal(
        entityKey: String,
        entityType: String,
        deltaScore: Double,
        isPlay: Boolean = false,
        isSkip: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        var currentScore = 0.0
        var plays = 0
        var skips = 0
        readableDatabase.rawQuery(
            "SELECT score, play_count, skip_count FROM taste_signals WHERE entity_key = ?",
            arrayOf(entityKey)
        ).use { c ->
            if (c.moveToFirst()) {
                currentScore = c.getDouble(0)
                plays = c.getInt(1)
                skips = c.getInt(2)
            }
        }
        val nextScore = (currentScore + deltaScore).coerceIn(-20.0, 30.0)
        val cv = ContentValues().apply {
            put("entity_key", entityKey)
            put("entity_type", entityType)
            put("score", nextScore)
            put("play_count", plays + if (isPlay) 1 else 0)
            put("skip_count", skips + if (isSkip) 1 else 0)
            put("updated_at", now)
        }
        writableDatabase.insertWithOnConflict("taste_signals", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun recordListeningSignal(
        track: TrackItem,
        vibe: TrackVibe,
        playedMs: Long,
        totalDurationMs: Long,
        isExplicitSkip: Boolean,
        isLiked: Boolean = false
    ) {
        val artistNorm = MetadataSanitizer.normalizeText(track.artist)
        val artistKey = if (artistNorm.length >= 2) "artist:$artistNorm" else null
        val vibeKey = "vibe:${vibe.name}"
        val trackKey = "track:${track.id}"

        when {
            isLiked -> {
                artistKey?.let { upsertTasteSignal(it, "artist", 3.5, isPlay = false) }
                upsertTasteSignal(vibeKey, "vibe", 1.5, isPlay = false)
                upsertTasteSignal(trackKey, "track", 4.0, isPlay = false)
            }
            isExplicitSkip && playedMs < 20_000L && (totalDurationMs <= 0L || playedMs.toDouble() / totalDurationMs < 0.25) -> {
                artistKey?.let { upsertTasteSignal(it, "artist", -2.2, isSkip = true) }
                upsertTasteSignal(vibeKey, "vibe", -0.8, isSkip = true)
                upsertTasteSignal(trackKey, "track", -5.0, isSkip = true)
            }
            playedMs >= 20_000L && (totalDurationMs > 0L && playedMs.toDouble() / totalDurationMs >= 0.70) -> {
                artistKey?.let { upsertTasteSignal(it, "artist", 2.2, isPlay = true) }
                upsertTasteSignal(vibeKey, "vibe", 1.1, isPlay = true)
                upsertTasteSignal(trackKey, "track", 1.5, isPlay = true)
            }
            playedMs >= 45_000L -> {
                artistKey?.let { upsertTasteSignal(it, "artist", 1.0, isPlay = true) }
                upsertTasteSignal(vibeKey, "vibe", 0.5, isPlay = true)
            }
        }
    }

    @Synchronized
    fun recordDeadTrack(trackId: String) {
        if (trackId.isBlank()) return
        upsertTasteSignal("track:$trackId", "track", -12.0, isSkip = true)
    }

    @Synchronized
    fun loadTasteProfile(): TasteProfile {
        val artistScores = HashMap<String, Float>()
        val vibeScores = HashMap<String, Float>()
        val penalizedTracks = HashSet<String>()
        try {
            readableDatabase.rawQuery(
                "SELECT entity_key, entity_type, score FROM taste_signals ORDER BY updated_at DESC LIMIT 300",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val key = c.getString(0)
                    val type = c.getString(1)
                    val score = c.getDouble(2).toFloat()
                    when (type) {
                        "artist" -> artistScores[key.removePrefix("artist:")] = score
                        "vibe" -> vibeScores[key.removePrefix("vibe:")] = score
                        "track" -> if (score <= -4.0f) penalizedTracks.add(key.removePrefix("track:"))
                    }
                }
            }
        } catch (_: Throwable) {}
        return TasteProfile(
            artistScores = artistScores,
            vibeScores = vibeScores,
            penalizedTrackIds = penalizedTracks
        )
    }

    // --- Home Catalog Snapshot Cache (instant startup render) ---

    @Synchronized
    fun saveCachedCatalog(slug: String, detail: CatalogDetail) {
        if (detail.tracks.isEmpty()) return
        try {
            val arr = JSONArray()
            detail.tracks.take(24).forEach { arr.put(it.toJson()) }
            val obj = JSONObject().apply {
                put("slug", detail.slug)
                put("title", detail.title)
                put("subtitle", detail.subtitle)
                put("localCoverResName", detail.localCoverResName)
                put("tracks", arr)
            }
            val cv = ContentValues().apply {
                put("cache_key", slug)
                put("payload_json", obj.toString())
                put("updated_at", System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict("catalog_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        } catch (_: Throwable) {}
    }

    @Synchronized
    fun loadCachedCatalog(slug: String): CatalogDetail? {
        try {
            readableDatabase.rawQuery(
                "SELECT payload_json FROM catalog_cache WHERE cache_key = ? LIMIT 1",
                arrayOf(slug)
            ).use { c ->
                if (!c.moveToFirst()) return null
                val obj = JSONObject(c.getString(0))
                val arr = obj.optJSONArray("tracks") ?: return null
                val tracks = mutableListOf<TrackItem>()
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { TrackItem.fromJson(it)?.let(tracks::add) }
                }
                if (tracks.isEmpty()) return null
                return CatalogDetail(
                    slug = obj.optString("slug", slug),
                    title = obj.optString("title", slug),
                    subtitle = obj.optString("subtitle", ""),
                    localCoverResName = obj.optString("localCoverResName", "cover_viral_id"),
                    tracks = tracks
                )
            }
        } catch (_: Throwable) {
            return null
        }
    }
}
