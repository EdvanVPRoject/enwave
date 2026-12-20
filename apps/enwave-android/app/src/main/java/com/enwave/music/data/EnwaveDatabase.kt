package com.enwave.music.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import com.enwave.music.model.AppSettings
import com.enwave.music.model.AudioQuality
import com.enwave.music.model.BlockedTrackEntry
import com.enwave.music.model.CatalogDetail
import com.enwave.music.model.EqSettings
import com.enwave.music.model.ListeningSessionResult
import com.enwave.music.model.OfflineTrackRecord
import com.enwave.music.model.PlayHistoryEntry
import com.enwave.music.model.PlaylistDetail
import com.enwave.music.model.PlaylistSummary
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.TasteProfile
import com.enwave.music.model.TrackItem
import com.enwave.music.player.ListeningSessionTracker
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class EnwaveDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val appContext = context.applicationContext

    companion object {
        private const val DB_NAME = "enwave_native.db"
        const val DB_VERSION = 5

        val MIGRATION_3_TO_4_STATEMENTS: List<String> = listOf(
            """
            CREATE TABLE IF NOT EXISTS listening_sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                track_id TEXT NOT NULL,
                work_key TEXT,
                artist_norm TEXT,
                vibe TEXT,
                origin TEXT NOT NULL,
                active_played_ms INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL,
                end_reason TEXT NOT NULL,
                ended_at INTEGER NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS blocked_tracks (
                track_id TEXT PRIMARY KEY,
                work_key TEXT,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                blocked_at INTEGER NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS source_failures (
                track_id TEXT PRIMARY KEY,
                source TEXT NOT NULL,
                failure_count INTEGER NOT NULL DEFAULT 1,
                last_failed_at INTEGER NOT NULL,
                cooldown_until INTEGER NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS favorite_signal_state (
                track_id TEXT PRIMARY KEY,
                artist_norm TEXT,
                vibe TEXT,
                applied_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        /**
         * B6 incremental non-destructive migration v4 -> v5:
         * 1) Rebuilds playlist_items WITHOUT UNIQUE(playlist_id, track_id) so intentional duplicate
         *    entries in a playlist are preserved across edits and JSON export/import.
         * 2) Adds evidence-based indexes for Recall, play_history, playlist_items, and catalog_cache LRU.
         */
        val MIGRATION_4_TO_5_STATEMENTS: List<String> = listOf(
            """
            CREATE TABLE IF NOT EXISTS playlist_items_v5 (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                playlist_id TEXT NOT NULL,
                track_id TEXT NOT NULL,
                track_json TEXT NOT NULL,
                position INTEGER NOT NULL,
                added_at INTEGER NOT NULL
            )
            """.trimIndent(),
            """
            INSERT INTO playlist_items_v5 (playlist_id, track_id, track_json, position, added_at)
            SELECT playlist_id, track_id, track_json, position, added_at
            FROM playlist_items
            ORDER BY playlist_id ASC, position ASC, added_at ASC
            """.trimIndent(),
            "DROP TABLE IF EXISTS playlist_items",
            "ALTER TABLE playlist_items_v5 RENAME TO playlist_items",
            "CREATE INDEX IF NOT EXISTS idx_listening_sessions_ended_at ON listening_sessions(ended_at DESC)",
            "CREATE INDEX IF NOT EXISTS idx_play_history_last_played ON play_history(last_played_at DESC)",
            "CREATE INDEX IF NOT EXISTS idx_playlist_items_pl_pos ON playlist_items(playlist_id, position ASC)",
            "CREATE INDEX IF NOT EXISTS idx_catalog_cache_updated_at ON catalog_cache(updated_at ASC)"
        )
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
                added_at INTEGER NOT NULL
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
        MIGRATION_3_TO_4_STATEMENTS.forEach { db.execSQL(it) }
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_listening_sessions_ended_at ON listening_sessions(ended_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_play_history_last_played ON play_history(last_played_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_playlist_items_pl_pos ON playlist_items(playlist_id, position ASC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_catalog_cache_updated_at ON catalog_cache(updated_at ASC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 3) {
            onCreate(db)
            return
        }
        // Incremental non-destructive migration v3 -> v4: preserves all existing tables and
        // intentionally does NOT treat historical taste_signals penalties as explicit user blocks.
        if (oldVersion < 4) {
            MIGRATION_3_TO_4_STATEMENTS.forEach { db.execSQL(it) }
        }
        // Incremental non-destructive migration v4 -> v5: preserve intentional duplicate playlist entries + add indexes.
        if (oldVersion < 5) {
            db.beginTransaction()
            try {
                MIGRATION_4_TO_5_STATEMENTS.forEach { db.execSQL(it) }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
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
        val rawSec = getSetting("crossfade_sec", "").toIntOrNull()
        val legacyCrossfade = getSetting("crossfade_enabled", "false") == "true"
        val resolvedSec = (rawSec ?: if (legacyCrossfade) 3 else 0).coerceIn(0, 12)
        return AppSettings(
            deviceName = getSetting("device_name", "ENWave Android").ifBlank { "ENWave Android" },
            preferredQuality = AudioQuality.fromWire(getSetting("preferred_quality", "max")),
            desktopSyncUrl = getSetting("desktop_sync_url", ""),
            autoPlayEnabled = getSetting("auto_play_enabled", "true") != "false",
            crossfadeEnabled = resolvedSec > 0,
            crossfadeSec = resolvedSec,
            volumeNormalizationEnabled = getSetting("volume_normalization_enabled", "false") == "true",
            recommendationMode = RecommendationMode.fromWire(getSetting("recommendation_mode", "balanced")),
            nowPlayingMode = com.enwave.music.model.NowPlayingMode.fromWire(getSetting("now_playing_mode", "classic"))
        )
    }

    @Synchronized
    fun saveSettings(settings: AppSettings) {
        val clampedSec = settings.crossfadeSec.coerceIn(0, 12)
        setSetting("device_name", settings.deviceName.trim().ifBlank { "ENWave Android" })
        setSetting("preferred_quality", settings.preferredQuality.wireValue)
        setSetting("desktop_sync_url", settings.desktopSyncUrl.trim())
        setSetting("auto_play_enabled", settings.autoPlayEnabled.toString())
        setSetting("crossfade_enabled", (clampedSec > 0).toString())
        setSetting("crossfade_sec", clampedSec.toString())
        setSetting("volume_normalization_enabled", settings.volumeNormalizationEnabled.toString())
        setSetting("recommendation_mode", settings.recommendationMode.wireValue)
        setSetting("now_playing_mode", settings.nowPlayingMode.wireValue)
    }

    @Synchronized
    fun loadEqSettingsForOutput(outputKey: String?): EqSettings {
        val stableKey = outputKey?.trim()?.takeIf { it.isNotBlank() && it != "default" }
        if (stableKey != null) {
            val rawSpecific = getSetting("eq_settings_output_$stableKey", "")
            if (rawSpecific.isNotBlank()) {
                try {
                    return EqSettings.fromJson(JSONObject(rawSpecific))
                } catch (_: Throwable) {}
            }
        }
        return loadEqSettings()
    }

    @Synchronized
    fun saveEqSettingsForOutput(outputKey: String?, eq: EqSettings) {
        val stableKey = outputKey?.trim()?.takeIf { it.isNotBlank() && it != "default" }
        if (stableKey != null) {
            setSetting("eq_settings_output_$stableKey", eq.toJson().toString())
        } else {
            saveEqSettings(eq)
        }
    }

    @Synchronized
    fun loadNowPlayingMode(): com.enwave.music.model.NowPlayingMode {
        return com.enwave.music.model.NowPlayingMode.fromWire(getSetting("now_playing_mode", "classic"))
    }

    @Synchronized
    fun saveNowPlayingMode(mode: com.enwave.music.model.NowPlayingMode) {
        setSetting("now_playing_mode", mode.wireValue)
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
                    TrackItem.fromJson(JSONObject(c.getString(0)), allowEmptyStreamUrl = true)?.let { out.add(it) }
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
                    TrackItem.fromJson(JSONObject(c.getString(0)), allowEmptyStreamUrl = true)?.let { tracks.add(it) }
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
        writableDatabase.insert("playlist_items", null, cv)
        val pCv = ContentValues().apply { put("updated_at", now) }
        writableDatabase.update("playlists", pCv, "id = ?", arrayOf(playlistId))
    }

    @Synchronized
    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        // Delete only the latest matching entry so intentional duplicates can be removed one by one
        writableDatabase.execSQL(
            """
            DELETE FROM playlist_items
            WHERE id = (
                SELECT id FROM playlist_items
                WHERE playlist_id = ? AND track_id = ?
                ORDER BY position DESC, id DESC
                LIMIT 1
            )
            """.trimIndent(),
            arrayOf(playlistId, trackId)
        )
        val pCv = ContentValues().apply { put("updated_at", System.currentTimeMillis()) }
        writableDatabase.update("playlists", pCv, "id = ?", arrayOf(playlistId))
    }

    @Synchronized
    fun listAllPlaylistTracks(limit: Int = 200): List<TrackItem> {
        val out = mutableListOf<TrackItem>()
        readableDatabase.rawQuery(
            "SELECT track_json FROM playlist_items ORDER BY added_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                try {
                    TrackItem.fromJson(JSONObject(c.getString(0)), allowEmptyStreamUrl = true)?.let(out::add)
                } catch (_: Throwable) {}
            }
        }
        return out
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

    // --- Behavioral Taste Profile (Stage B1: monotonic sessions, idempotent likes, decay, separate cooldown/block) ---

    @Synchronized
    private fun upsertTasteSignal(
        entityKey: String,
        entityType: String,
        deltaScore: Double,
        isPlay: Boolean = false,
        isSkip: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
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
            put("updated_at", nowMs)
        }
        writableDatabase.insertWithOnConflict("taste_signals", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun isRecallRecordingEnabled(): Boolean =
        getSetting("recall_recording_enabled", "true") != "false"

    @Synchronized
    fun setRecallRecordingEnabled(enabled: Boolean) {
        setSetting("recall_recording_enabled", enabled.toString())
    }

    /**
     * B4: Clears ONLY listening_sessions Recall data — NEVER touches favorites, playlists, or offline_tracks.
     */
    @Synchronized
    fun clearRecallData(): Int {
        return writableDatabase.delete("listening_sessions", null, null)
    }

    @Synchronized
    fun loadRecallSummary(
        window: RecallWindow,
        nowMs: Long = System.currentTimeMillis()
    ): RecallSummary {
        val recordingEnabled = isRecallRecordingEnabled()
        val metaById = HashMap<String, Pair<String, String>>()
        for (sql in listOf(
            "SELECT track_id, track_json FROM play_history",
            "SELECT track_id, track_json FROM favorites",
            "SELECT track_id, track_json FROM offline_tracks"
        )) {
            try {
                readableDatabase.rawQuery(sql, null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0) ?: continue
                        if (!metaById.containsKey(id)) {
                            val raw = c.getString(1) ?: continue
                            try {
                                val tr = TrackItem.fromJson(JSONObject(raw))
                                if (tr != null) metaById[id] = tr.title to tr.artist
                            } catch (_: Throwable) {}
                        }
                    }
                }
            } catch (_: Throwable) {}
        }

        val oldestLegacyMs: Long? = try {
            readableDatabase.rawQuery("SELECT MIN(last_played_at) FROM play_history", null).use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0).takeIf { it > 0L } else null
            }
        } catch (_: Throwable) {
            null
        }

        val rows = ArrayList<RecallSessionRow>()
        readableDatabase.rawQuery(
            """
            SELECT id, track_id, work_key, artist_norm, vibe, active_played_ms, duration_ms, end_reason, ended_at
            FROM listening_sessions
            ORDER BY ended_at ASC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val trackId = c.getString(1).orEmpty()
                val workKey = c.getString(2).orEmpty()
                val artistNorm = c.getString(3).orEmpty()
                val vibe = c.getString(4)
                val activeMs = c.getLong(5).coerceAtLeast(0L)
                val durMs = c.getLong(6).coerceAtLeast(0L)
                val endReason = c.getString(7).orEmpty()
                val endedAt = c.getLong(8)
                val meta = metaById[trackId]
                val title = meta?.first ?: workKey.substringAfter("::", trackId)
                val artist = meta?.second ?: artistNorm.ifBlank { "Artis" }
                rows.add(
                    RecallSessionRow(
                        id = id,
                        trackId = trackId,
                        workKey = workKey,
                        title = title,
                        artist = artist,
                        artistNorm = artistNorm,
                        genreRaw = vibe,
                        activePlayedMs = activeMs,
                        durationMs = durMs,
                        endReason = endReason,
                        endedAtEpochMs = endedAt
                    )
                )
            }
        }

        return RecallEngine.aggregate(
            rawRows = rows,
            window = window,
            nowEpochMs = nowMs,
            recordingEnabled = recordingEnabled,
            oldestLegacyHistoryMs = oldestLegacyMs
        )
    }

    @Synchronized
    fun recordListeningSession(
        result: ListeningSessionResult,
        vibe: TrackVibe,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (!isRecallRecordingEnabled()) return
        val artistNorm = MetadataSanitizer.extractPrimaryArtist(result.track.artist)
        val workKey = result.track.workKey?.takeIf { it.isNotBlank() }
            ?: MetadataSanitizer.computeWorkKey(result.track.title, result.track.artist)
        val cv = ContentValues().apply {
            put("track_id", result.track.id)
            put("work_key", workKey)
            put("artist_norm", artistNorm)
            put("vibe", vibe.name)
            put("origin", result.origin.wireValue)
            put("active_played_ms", result.activePlayedMs)
            put("duration_ms", result.trackDurationMs)
            put("end_reason", result.endReason.wireValue)
            put("ended_at", nowMs)
        }
        writableDatabase.insert("listening_sessions", null, cv)

        val delta = ListeningSessionTracker.evaluateSessionDeltas(result)
        val artistKey = if (artistNorm.length >= 2) "artist:$artistNorm" else null
        val vibeKey = "vibe:${vibe.name}"

        if (delta.artistDelta != 0.0 && artistKey != null) {
            upsertTasteSignal(
                entityKey = artistKey,
                entityType = "artist",
                deltaScore = delta.artistDelta,
                isPlay = delta.isSatisfiedPlay,
                isSkip = delta.isQuickSkip,
                nowMs = nowMs
            )
        }
        if (delta.vibeDelta != 0.0) {
            upsertTasteSignal(
                entityKey = vibeKey,
                entityType = "vibe",
                deltaScore = delta.vibeDelta,
                isPlay = delta.isSatisfiedPlay,
                isSkip = delta.isQuickSkip,
                nowMs = nowMs
            )
        }
    }

    /**
     * Idempotent favorite taste update: liking repeatedly never doubles the bonus,
     * and unliking reverses the exact bonus applied earlier.
     */
    @Synchronized
    fun syncFavoriteTasteSignal(
        track: TrackItem,
        isFavorite: Boolean,
        vibe: TrackVibe,
        nowMs: Long = System.currentTimeMillis()
    ) {
        var existingArtist: String? = null
        var existingVibe: String? = null
        var hasRow = false
        readableDatabase.rawQuery(
            "SELECT artist_norm, vibe FROM favorite_signal_state WHERE track_id = ? LIMIT 1",
            arrayOf(track.id)
        ).use { c ->
            if (c.moveToFirst()) {
                hasRow = true
                existingArtist = c.getString(0)
                existingVibe = c.getString(1)
            }
        }
        val artistNorm = MetadataSanitizer.extractPrimaryArtist(track.artist)
        if (isFavorite) {
            if (hasRow) return // Idempotent: never double-apply!
            if (artistNorm.length >= 2) {
                upsertTasteSignal("artist:$artistNorm", "artist", 3.0, nowMs = nowMs)
            }
            upsertTasteSignal("vibe:${vibe.name}", "vibe", 1.2, nowMs = nowMs)
            val cv = ContentValues().apply {
                put("track_id", track.id)
                put("artist_norm", artistNorm)
                put("vibe", vibe.name)
                put("applied_at", nowMs)
            }
            writableDatabase.insertWithOnConflict("favorite_signal_state", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        } else if (hasRow) {
            existingArtist?.takeIf { it.length >= 2 }?.let { a ->
                upsertTasteSignal("artist:$a", "artist", -3.0, nowMs = nowMs)
            }
            existingVibe?.takeIf { it.isNotBlank() }?.let { v ->
                upsertTasteSignal("vibe:$v", "vibe", -1.2, nowMs = nowMs)
            }
            writableDatabase.delete("favorite_signal_state", "track_id = ?", arrayOf(track.id))
        }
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
        if (isLiked) {
            syncFavoriteTasteSignal(track, isFavorite = true, vibe = vibe)
            return
        }
        val reason = if (isExplicitSkip) {
            com.enwave.music.model.SessionEndReason.SKIPPED
        } else {
            com.enwave.music.model.SessionEndReason.COMPLETED
        }
        recordListeningSession(
            ListeningSessionResult(
                track = track,
                origin = com.enwave.music.model.QueueOrigin.COLLECTION,
                activePlayedMs = playedMs,
                trackDurationMs = totalDurationMs,
                endReason = reason,
                startedAtMonotonicMs = 0L,
                endedAtMonotonicMs = playedMs
            ),
            vibe = vibe
        )
    }

    /**
     * Technical network / stream failures use per-source cooldown and bounded retries.
     * NEVER lowers artist or vibe taste scores!
     */
    @Synchronized
    fun recordSourceFailure(
        trackId: String,
        source: String = "stream",
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (trackId.isBlank()) return
        var prevCount = 0
        readableDatabase.rawQuery(
            "SELECT failure_count FROM source_failures WHERE track_id = ? LIMIT 1",
            arrayOf(trackId)
        ).use { c ->
            if (c.moveToFirst()) prevCount = c.getInt(0)
        }
        val nextCount = (prevCount + 1).coerceAtMost(5)
        val cooldownMs = ListeningSessionTracker.cooldownMsForFailureCount(nextCount)
        val cv = ContentValues().apply {
            put("track_id", trackId)
            put("source", source)
            put("failure_count", nextCount)
            put("last_failed_at", nowMs)
            put("cooldown_until", nowMs + cooldownMs)
        }
        writableDatabase.insertWithOnConflict("source_failures", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun recordDeadTrack(trackId: String, source: String = "stream") {
        recordSourceFailure(trackId, source)
    }

    @Synchronized
    fun recordSoftFeedback(
        track: TrackItem,
        kind: com.enwave.music.model.FeedbackKind,
        vibe: TrackVibe,
        nowMs: Long = System.currentTimeMillis()
    ) {
        when (kind) {
            com.enwave.music.model.FeedbackKind.REPLACE_ROW -> return
            com.enwave.music.model.FeedbackKind.BLOCK_WORK -> {
                blockTrack(track, nowMs)
                return
            }
            com.enwave.music.model.FeedbackKind.LESS_LIKE_THIS -> {
                val wk = track.workKey?.takeIf { it.isNotBlank() }
                    ?: MetadataSanitizer.computeWorkKey(track.title, track.artist)
                if (wk.isNotEmpty()) {
                    upsertTasteSignal("soft_track:$wk", "soft_track", -3.5, false, true, nowMs)
                }
                upsertTasteSignal("vibe:${vibe.name}", "vibe", -0.8, false, true, nowMs)
            }
            com.enwave.music.model.FeedbackKind.LESS_ARTIST -> {
                val artistNorm = MetadataSanitizer.extractPrimaryArtist(track.artist)
                if (artistNorm.isNotEmpty()) {
                    upsertTasteSignal("soft_artist:$artistNorm", "soft_artist", -4.5, false, true, nowMs)
                }
            }
        }
    }

    @Synchronized
    fun loadExplorationSlotOffset(mode: RecommendationMode): Int {
        val raw = getSetting("exploration_slot_offset_${mode.wireValue}", "0").toIntOrNull() ?: 0
        return AdaptiveExplorationConfig.clampOffset(mode, raw)
    }

    @Synchronized
    fun saveExplorationSlotOffset(mode: RecommendationMode, offset: Int) {
        setSetting("exploration_slot_offset_${mode.wireValue}", AdaptiveExplorationConfig.clampOffset(mode, offset).toString())
    }

    @Synchronized
    fun blockTrack(track: TrackItem, nowMs: Long = System.currentTimeMillis()) {
        val workKey = track.workKey?.takeIf { it.isNotBlank() }
            ?: MetadataSanitizer.computeWorkKey(track.title, track.artist)
        val cv = ContentValues().apply {
            put("track_id", track.id)
            put("work_key", workKey)
            put("title", track.title)
            put("artist", track.artist)
            put("blocked_at", nowMs)
        }
        writableDatabase.insertWithOnConflict("blocked_tracks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun unblockTrack(trackId: String): Boolean {
        return writableDatabase.delete("blocked_tracks", "track_id = ?", arrayOf(trackId)) > 0
    }

    @Synchronized
    fun listBlockedTracks(): List<BlockedTrackEntry> {
        val out = mutableListOf<BlockedTrackEntry>()
        readableDatabase.rawQuery(
            "SELECT track_id, work_key, title, artist, blocked_at FROM blocked_tracks ORDER BY blocked_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    BlockedTrackEntry(
                        trackId = c.getString(0),
                        workKey = c.getString(1),
                        title = c.getString(2),
                        artist = c.getString(3),
                        blockedAt = c.getLong(4)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun saveOnboardingPreferences(artists: List<String>, genres: List<String>, dismissed: Boolean = true) {
        setSetting("onboarding_artists", JSONArray(artists).toString())
        setSetting("onboarding_genres", JSONArray(genres).toString())
        setSetting("onboarding_dismissed", dismissed.toString())
    }

    @Synchronized
    fun isOnboardingDismissed(): Boolean = getSetting("onboarding_dismissed", "false") == "true"

    // --- A2: Persisted Playback Session ---

    @Synchronized
    fun savePlaybackSession(session: com.enwave.music.player.SavedPlaybackSession) {
        setSetting("saved_playback_session_v1", session.toJsonString())
    }

    @Synchronized
    fun loadPlaybackSession(): com.enwave.music.player.SavedPlaybackSession? {
        val raw = getSetting("saved_playback_session_v1", "")
        if (raw.isBlank()) return null
        return com.enwave.music.player.SavedPlaybackSession.fromJsonString(raw)
    }

    @Synchronized
    fun clearPlaybackSession() {
        setSetting("saved_playback_session_v1", "")
    }

    private fun parseStringArraySetting(key: String): List<String> {
        val raw = getSetting(key, "")
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it, "").takeIf { s -> s.isNotBlank() } }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @Synchronized
    fun loadTasteProfile(nowMs: Long = System.currentTimeMillis()): TasteProfile {
        val artistScores = HashMap<String, Float>()
        val vibeScores = HashMap<String, Float>()
        val softPenalizedWorkKeys = HashMap<String, Float>()
        val softPenalizedArtists = HashMap<String, Float>()
        val knownHeardArtists = HashSet<String>()
        val explicitlyBlockedTrackIds = HashSet<String>()
        val explicitlyBlockedWorkKeys = HashSet<String>()
        val coolingDownTrackIds = HashSet<String>()
        val recentAutoPlayArtists = mutableListOf<String>()
        val recentAutoPlayWorkKeys = mutableListOf<String>()

        try {
            readableDatabase.rawQuery(
                "SELECT entity_key, entity_type, score, play_count, updated_at FROM taste_signals ORDER BY updated_at DESC LIMIT 500",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val key = c.getString(0)
                    val type = c.getString(1)
                    val score = c.getDouble(2)
                    val plays = c.getInt(3)
                    val updatedAt = c.getLong(4)
                    val decayed = ListeningSessionTracker.applyTimeDecay(score, updatedAt, nowMs)
                    when (type) {
                        "artist" -> {
                            val a = key.removePrefix("artist:")
                            artistScores[a] = decayed
                            if (plays > 0 || score > 0.0) knownHeardArtists.add(a)
                        }
                        "vibe" -> vibeScores[key.removePrefix("vibe:")] = decayed
                        "soft_track" -> {
                            val sp = AdaptiveExplorationConfig.applySoftPenaltyDecay(score, updatedAt, nowMs)
                            if (sp < -0.1f) softPenalizedWorkKeys[key.removePrefix("soft_track:")] = sp
                        }
                        "soft_artist" -> {
                            val sp = AdaptiveExplorationConfig.applySoftPenaltyDecay(score, updatedAt, nowMs)
                            if (sp < -0.1f) softPenalizedArtists[key.removePrefix("soft_artist:")] = sp
                        }
                        // Historical v3 track penalties are intentionally NOT promoted to explicit blocks!
                    }
                }
            }
        } catch (_: Throwable) {}

        try {
            readableDatabase.rawQuery("SELECT track_id, work_key FROM blocked_tracks", null).use { c ->
                while (c.moveToNext()) {
                    explicitlyBlockedTrackIds.add(c.getString(0))
                    c.getString(1)?.takeIf { it.isNotBlank() }?.let { explicitlyBlockedWorkKeys.add(it) }
                }
            }
        } catch (_: Throwable) {}

        try {
            readableDatabase.rawQuery(
                "SELECT track_id FROM source_failures WHERE cooldown_until > ?",
                arrayOf(nowMs.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    coolingDownTrackIds.add(c.getString(0))
                }
            }
        } catch (_: Throwable) {}

        val rawSessions = mutableListOf<SessionRecordSample>()
        try {
            readableDatabase.rawQuery(
                """
                SELECT track_id, artist_norm, vibe, work_key, origin, active_played_ms, duration_ms, end_reason, ended_at
                FROM listening_sessions
                WHERE end_reason != 'failed'
                ORDER BY ended_at DESC LIMIT 25
                """.trimIndent(),
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val tid = c.getString(0) ?: ""
                    val aNorm = c.getString(1) ?: ""
                    val vibe = c.getString(2) ?: ""
                    val wk = c.getString(3)
                    val origin = com.enwave.music.model.QueueOrigin.fromWire(c.getString(4))
                    val played = c.getLong(5)
                    val dur = c.getLong(6)
                    val reason = com.enwave.music.model.SessionEndReason.fromWire(c.getString(7))
                    val endedAt = c.getLong(8)
                    if (aNorm.isNotBlank() && played >= 20_000L) {
                        knownHeardArtists.add(aNorm)
                    }
                    if (origin == com.enwave.music.model.QueueOrigin.AUTOPLAY) {
                        if (aNorm.isNotBlank() && recentAutoPlayArtists.size < AdaptiveExplorationConfig.CROSS_BATCH_ARTIST_WINDOW) {
                            recentAutoPlayArtists.add(aNorm)
                        }
                        if (!wk.isNullOrBlank() && recentAutoPlayWorkKeys.size < AdaptiveExplorationConfig.CROSS_BATCH_WORK_WINDOW) {
                            recentAutoPlayWorkKeys.add(wk)
                        }
                    }
                    rawSessions.add(
                        SessionRecordSample(
                            trackId = tid,
                            artist = aNorm,
                            vibe = vibe,
                            workKey = wk,
                            origin = origin,
                            activePlayedMs = played,
                            durationMs = dur,
                            endReason = reason,
                            endedAtMs = endedAt
                        )
                    )
                }
            }
        } catch (_: Throwable) {}

        val activeSession = RecommendationEngine.extractActiveSessionContext(rawSessions, nowMs)
        val recMode = RecommendationMode.fromWire(getSetting("recommendation_mode", "balanced"))
        val explorationOffset = loadExplorationSlotOffset(recMode)

        var histCount = 0
        try {
            readableDatabase.rawQuery("SELECT COUNT(*) FROM play_history", null).use { c ->
                if (c.moveToFirst()) histCount = c.getInt(0)
            }
            readableDatabase.rawQuery("SELECT track_json FROM play_history ORDER BY last_played_at DESC LIMIT 60", null).use { c ->
                while (c.moveToNext()) {
                    try {
                        TrackItem.fromJson(JSONObject(c.getString(0)))?.let { tr ->
                            val a = MetadataSanitizer.extractPrimaryArtist(tr.artist)
                            if (a.length >= 2) knownHeardArtists.add(a)
                        }
                    } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}

        val onboardingArtists = parseStringArraySetting("onboarding_artists")
        val onboardingGenres = parseStringArraySetting("onboarding_genres")

        return TasteProfile(
            artistScores = artistScores,
            vibeScores = vibeScores,
            penalizedTrackIds = emptySet(),
            explicitlyBlockedTrackIds = explicitlyBlockedTrackIds,
            explicitlyBlockedWorkKeys = explicitlyBlockedWorkKeys,
            coolingDownTrackIds = coolingDownTrackIds,
            recentSessionArtists = activeSession.artists,
            recentSessionVibes = activeSession.vibes,
            recentSessionWorkKeys = activeSession.workKeys,
            recentSessionArtistWeights = activeSession.artistWeights,
            recentSessionVibeWeights = activeSession.vibeWeights,
            softPenalizedWorkKeys = softPenalizedWorkKeys,
            softPenalizedArtists = softPenalizedArtists,
            recentAutoPlayArtists = recentAutoPlayArtists.reversed(),
            recentAutoPlayWorkKeys = recentAutoPlayWorkKeys,
            explorationSlotOffset = explorationOffset,
            knownHeardArtists = knownHeardArtists,
            onboardingArtists = onboardingArtists,
            onboardingGenres = onboardingGenres,
            hasHistory = histCount > 0 || activeSession.artists.isNotEmpty() || artistScores.isNotEmpty()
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
            pruneCatalogCacheLru(maxEntries = 24)
        } catch (_: Throwable) {}
    }

    @Synchronized
    fun pruneCatalogCacheLru(maxEntries: Int = 24) {
        try {
            writableDatabase.execSQL(
                """
                DELETE FROM catalog_cache
                WHERE cache_key NOT IN (
                    SELECT cache_key FROM catalog_cache ORDER BY updated_at DESC LIMIT ?
                )
                """.trimIndent(),
                arrayOf(maxEntries.coerceAtLeast(1))
            )
        } catch (_: Throwable) {}
    }

    @Synchronized
    fun clearCatalogCache() {
        try {
            writableDatabase.delete("catalog_cache", null, null)
        } catch (_: Throwable) {}
    }

    // --- B6: Versioned JSON Library Export & Transactional Idempotent Import ---

    @Synchronized
    fun exportLibraryJson(): String {
        val playlists = listPlaylists().mapNotNull { getPlaylistDetail(it.id) }
        val favorites = listFavorites()
        val settings = loadSettings()
        return LibraryBackupCodec.encodeBackup(playlists, favorites, settings)
    }

    @Synchronized
    fun importLibraryJson(rawJson: String): Result<LibraryImportSummary> {
        val parsed = LibraryBackupCodec.parseAndValidate(rawJson).getOrElse { return Result.failure(it) }
        val db = writableDatabase
        val now = System.currentTimeMillis()
        var playlistsAdded = 0
        var playlistsMerged = 0
        var playlistEntriesAdded = 0
        var favoritesAdded = 0
        var duplicatesPreserved = 0
        var prefsApplied = false

        db.beginTransaction()
        try {
            // 1. Merge favorites without duplicating existing track_ids
            for (fav in parsed.favorites) {
                val exists = db.rawQuery(
                    "SELECT 1 FROM favorites WHERE track_id = ? LIMIT 1",
                    arrayOf(fav.id)
                ).use { it.moveToFirst() }
                if (!exists) {
                    val cv = ContentValues().apply {
                        put("track_id", fav.id)
                        put("track_json", fav.toJson().toString())
                        put("created_at", now)
                    }
                    db.insert("favorites", null, cv)
                    favoritesAdded++
                }
            }

            // 2. Merge playlists preserving intentional duplicates and guaranteeing double-import idempotency
            for (pl in parsed.playlists) {
                var targetId: String? = null
                if (pl.id.isNotBlank()) {
                    db.rawQuery("SELECT id FROM playlists WHERE id = ? LIMIT 1", arrayOf(pl.id)).use { c ->
                        if (c.moveToFirst()) targetId = c.getString(0)
                    }
                }
                if (targetId == null) {
                    db.rawQuery(
                        "SELECT id FROM playlists WHERE LOWER(TRIM(name)) = LOWER(?) LIMIT 1",
                        arrayOf(pl.name.trim())
                    ).use { c ->
                        if (c.moveToFirst()) targetId = c.getString(0)
                    }
                }

                val resolvedId = if (targetId != null) {
                    playlistsMerged++
                    targetId!!
                } else {
                    val newId = pl.id.ifBlank { "pl-" + UUID.randomUUID().toString().take(8) }
                    val cv = ContentValues().apply {
                        put("id", newId)
                        put("name", pl.name.trim())
                        put("created_at", now)
                        put("updated_at", now)
                    }
                    db.insert("playlists", null, cv)
                    playlistsAdded++
                    newId
                }

                val existingIds = mutableListOf<String>()
                var maxPos = 0
                db.rawQuery(
                    "SELECT track_id, position FROM playlist_items WHERE playlist_id = ? ORDER BY position ASC, id ASC",
                    arrayOf(resolvedId)
                ).use { c ->
                    while (c.moveToNext()) {
                        existingIds.add(c.getString(0))
                        val pos = c.getInt(1)
                        if (pos > maxPos) maxPos = pos
                    }
                }

                val (toAppend, dupsInPlaylist) = LibraryBackupCodec.computeEntriesToAppendForMerge(
                    existingTrackIds = existingIds,
                    incomingTracks = pl.tracks
                )
                duplicatesPreserved += dupsInPlaylist
                for (tr in toAppend) {
                    maxPos++
                    val cv = ContentValues().apply {
                        put("playlist_id", resolvedId)
                        put("track_id", tr.id)
                        put("track_json", tr.toJson().toString())
                        put("position", maxPos)
                        put("added_at", now)
                    }
                    db.insert("playlist_items", null, cv)
                    playlistEntriesAdded++
                }
                val pCv = ContentValues().apply { put("updated_at", now) }
                db.update("playlists", pCv, "id = ?", arrayOf(resolvedId))
            }

            // 3. Apply portable non-secret preferences inside the same transaction
            val p = parsed.preferences
            if (p.preferredQuality != null || p.recommendationMode != null || p.autoPlayEnabled != null ||
                p.crossfadeSec != null || p.volumeNormalizationEnabled != null || p.nowPlayingMode != null
            ) {
                fun putKv(k: String, v: String) {
                    val cv = ContentValues().apply {
                        put("k", k)
                        put("v", v)
                    }
                    db.insertWithOnConflict("kv_settings", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
                p.preferredQuality?.let { putKv("preferred_quality", it.wireValue) }
                p.recommendationMode?.let { putKv("recommendation_mode", it.wireValue) }
                p.autoPlayEnabled?.let { putKv("auto_play_enabled", it.toString()) }
                p.crossfadeSec?.let { sec ->
                    val c = sec.coerceIn(0, 12)
                    putKv("crossfade_sec", c.toString())
                    putKv("crossfade_enabled", (c > 0).toString())
                }
                p.volumeNormalizationEnabled?.let { putKv("volume_normalization_enabled", it.toString()) }
                p.nowPlayingMode?.let { putKv("now_playing_mode", it.wireValue) }
                prefsApplied = true
            }

            db.setTransactionSuccessful()
            return Result.success(
                LibraryImportSummary(
                    schemaVersion = parsed.schemaVersion,
                    playlistsAdded = playlistsAdded,
                    playlistsMerged = playlistsMerged,
                    playlistEntriesAdded = playlistEntriesAdded,
                    favoritesAdded = favoritesAdded,
                    duplicatesPreserved = duplicatesPreserved,
                    skippedInvalid = parsed.skippedInvalid,
                    preferencesApplied = prefsApplied
                )
            )
        } catch (t: Throwable) {
            return Result.failure(t)
        } finally {
            db.endTransaction()
        }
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
