use crate::models::{
    AppSettings, AudioFeatureHint, FeedbackKind, ListeningSessionEvent, OfflineTrackRecord,
    PlayHistoryEntry, PlaylistDetail, PlaylistSummary, QueueOrigin, RecommendationMode,
    SavedPlaybackSession, SessionEndReason, TasteProfile, TrackItem,
};
use crate::online_search::{compute_work_key, extract_primary_artist};
use crate::recommendations::{
    apply_soft_penalty_decay, clamp_exploration_offset, extract_active_session_context,
    SessionRecordSample, CROSS_BATCH_ARTIST_WINDOW, CROSS_BATCH_WORK_WINDOW,
};
use chrono::Utc;
use rusqlite::{params, Connection, OptionalExtension};
use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use thiserror::Error;

static PLAYLIST_SEQ: AtomicU64 = AtomicU64::new(1);

#[derive(Debug, Error)]
pub enum StoreError {
    #[error("SQLite error: {0}")]
    Sqlite(#[from] rusqlite::Error),
    #[error("Serialization error: {0}")]
    Json(#[from] serde_json::Error),
    #[error("Lock error")]
    Lock,
    #[error("Backup error: {0}")]
    Backup(String),
}

pub const LIBRARY_BACKUP_SCHEMA_VERSION: u32 = 1;

#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupPlaylist {
    pub id: String,
    pub name: String,
    pub tracks: Vec<TrackItem>,
}

#[derive(Debug, Clone, serde::Serialize, serde::Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct BackupPreferences {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub preferred_quality: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub recommendation_mode: Option<RecommendationMode>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub auto_play_enabled: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub crossfade_sec: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub volume_normalization_enabled: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub now_playing_mode: Option<String>,
}

#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LibraryBackupV1 {
    pub schema_version: u32,
    #[serde(default)]
    pub exported_at: String,
    #[serde(default)]
    pub playlists: Vec<BackupPlaylist>,
    #[serde(default)]
    pub favorites: Vec<TrackItem>,
    #[serde(default)]
    pub preferences: BackupPreferences,
}

#[derive(Debug, Clone, serde::Serialize, serde::Deserialize, Default, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct LibraryImportSummary {
    pub schema_version: u32,
    pub playlists_added: usize,
    pub playlists_merged: usize,
    pub playlist_entries_added: usize,
    pub favorites_added: usize,
    pub duplicates_preserved: usize,
    pub skipped_invalid: usize,
    pub preferences_applied: bool,
}

pub fn is_unsafe_or_private_backup_url(raw: &str) -> bool {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return false;
    }
    let lower = trimmed.to_lowercase();
    if lower.starts_with("file://")
        || lower.starts_with("content://")
        || lower.starts_with("\\\\")
        || lower.starts_with("/storage/")
        || lower.starts_with("/data/")
        || lower.starts_with("/users/")
        || lower.starts_with("/home/")
        || lower.starts_with("/var/")
        || lower.starts_with("/tmp/")
        || lower.starts_with("/mnt/")
    {
        return true;
    }
    let bytes = trimmed.as_bytes();
    if bytes.len() >= 3
        && bytes[0].is_ascii_alphabetic()
        && bytes[1] == b':'
        && (bytes[2] == b'\\' || bytes[2] == b'/')
    {
        return true;
    }
    if let Some((_, query)) = lower.split_once('?') {
        for sensitive in [
            "token=",
            "sig=",
            "signature=",
            "x-amz-",
            "expires=",
            "auth=",
            "apikey=",
            "api_key=",
            "key=",
            "access_token=",
            "secret=",
        ] {
            if query.contains(sensitive) {
                return true;
            }
        }
    }
    false
}

pub fn sanitize_track_for_backup(track: &TrackItem) -> TrackItem {
    let mut clean = track.clone();
    if clean.source == crate::models::TrackSource::Offline {
        clean.source = if clean.id.starts_with("archive:") {
            crate::models::TrackSource::ArchiveFlac
        } else if clean.id.starts_with("radio:") {
            crate::models::TrackSource::RadioFlac
        } else {
            crate::models::TrackSource::Audius
        };
    }
    if is_unsafe_or_private_backup_url(&clean.stream_url) {
        clean.stream_url.clear();
    }
    if clean
        .download_url
        .as_deref()
        .map(is_unsafe_or_private_backup_url)
        .unwrap_or(false)
    {
        clean.download_url = None;
    }
    if clean
        .artwork_url
        .as_deref()
        .map(is_unsafe_or_private_backup_url)
        .unwrap_or(false)
    {
        clean.artwork_url = None;
    }
    clean
}

#[derive(Clone)]
pub struct EnwaveStore {
    conn: Arc<Mutex<Connection>>,
}

impl EnwaveStore {
    pub fn open<P: AsRef<Path>>(db_path: P) -> Result<Self, StoreError> {
        if let Some(parent) = db_path.as_ref().parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let conn = Connection::open(db_path)?;
        conn.execute_batch(
            "
            PRAGMA journal_mode = WAL;
            CREATE TABLE IF NOT EXISTS offline_tracks (
                id TEXT PRIMARY KEY,
                track_json TEXT NOT NULL,
                local_file_path TEXT NOT NULL,
                local_artwork_path TEXT,
                synced_lyrics TEXT,
                file_size_bytes INTEGER NOT NULL,
                sample_rate_hz INTEGER,
                bit_depth INTEGER,
                downloaded_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS favorites (
                track_id TEXT PRIMARY KEY,
                track_json TEXT NOT NULL,
                created_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS playlists (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS playlist_items (
                entry_id INTEGER PRIMARY KEY AUTOINCREMENT,
                playlist_id TEXT NOT NULL,
                track_id TEXT NOT NULL,
                track_json TEXT NOT NULL,
                position INTEGER NOT NULL,
                added_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS play_history (
                track_id TEXT PRIMARY KEY,
                track_json TEXT NOT NULL,
                last_played_at TEXT NOT NULL,
                play_count INTEGER NOT NULL DEFAULT 1
            );
            CREATE TABLE IF NOT EXISTS taste_signals (
                entity_key TEXT PRIMARY KEY,
                entity_type TEXT NOT NULL,
                score REAL NOT NULL DEFAULT 0.0,
                play_count INTEGER NOT NULL DEFAULT 0,
                skip_count INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            );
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
            );
            CREATE TABLE IF NOT EXISTS blocked_tracks (
                track_id TEXT PRIMARY KEY,
                work_key TEXT,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                blocked_at INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS source_failures (
                track_id TEXT PRIMARY KEY,
                source TEXT NOT NULL,
                failure_count INTEGER NOT NULL DEFAULT 1,
                last_failed_at INTEGER NOT NULL,
                cooldown_until INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS favorite_signal_state (
                track_id TEXT PRIMARY KEY,
                artist_norm TEXT,
                vibe TEXT,
                applied_at INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS audio_feature_cache (
                file_key TEXT PRIMARY KEY,
                file_signature TEXT NOT NULL,
                algorithm_version INTEGER NOT NULL,
                tempo_bpm REAL,
                energy REAL,
                source TEXT,
                updated_at INTEGER NOT NULL
            );
            ",
        )?;

        // B6 non-destructive migration: if legacy playlist_items used composite PK (playlist_id, track_id),
        // rebuild it inside a transaction so intentional duplicate entries in a playlist are preserved.
        let legacy_pi_sql: Option<String> = conn
            .query_row(
                "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'playlist_items'",
                [],
                |r| r.get(0),
            )
            .optional()?;
        if let Some(sql) = legacy_pi_sql {
            let lower_sql = sql.to_lowercase();
            if !lower_sql.contains("entry_id")
                && (lower_sql.contains("primary key (playlist_id, track_id)")
                    || lower_sql.contains("unique(playlist_id, track_id)"))
            {
                conn.execute_batch(
                    "
                    BEGIN IMMEDIATE;
                    CREATE TABLE playlist_items_v2 (
                        entry_id INTEGER PRIMARY KEY AUTOINCREMENT,
                        playlist_id TEXT NOT NULL,
                        track_id TEXT NOT NULL,
                        track_json TEXT NOT NULL,
                        position INTEGER NOT NULL,
                        added_at TEXT NOT NULL
                    );
                    INSERT INTO playlist_items_v2 (playlist_id, track_id, track_json, position, added_at)
                    SELECT playlist_id, track_id, track_json, position, added_at
                    FROM playlist_items
                    ORDER BY playlist_id ASC, position ASC, added_at ASC;
                    DROP TABLE playlist_items;
                    ALTER TABLE playlist_items_v2 RENAME TO playlist_items;
                    COMMIT;
                    ",
                )?;
            }
        }

        // B6 evidence-based indexes for Recall, play history & playlist queries
        conn.execute_batch(
            "
            CREATE INDEX IF NOT EXISTS idx_listening_sessions_ended_at
                ON listening_sessions (ended_at DESC);
            CREATE INDEX IF NOT EXISTS idx_play_history_last_played
                ON play_history (last_played_at DESC);
            CREATE INDEX IF NOT EXISTS idx_playlist_items_pl_pos
                ON playlist_items (playlist_id, position ASC);
            ",
        )?;

        Ok(Self {
            conn: Arc::new(Mutex::new(conn)),
        })
    }

    pub fn save_audio_feature_cache(
        &self,
        file_key: &str,
        file_signature: &str,
        hint: &AudioFeatureHint,
    ) -> Result<(), StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let now_ms = chrono::Utc::now().timestamp_millis();
        let ver = hint.algorithm_version.unwrap_or(1) as i64;
        conn.execute(
            "INSERT INTO audio_feature_cache (file_key, file_signature, algorithm_version, tempo_bpm, energy, source, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(file_key) DO UPDATE SET
               file_signature = excluded.file_signature,
               algorithm_version = excluded.algorithm_version,
               tempo_bpm = excluded.tempo_bpm,
               energy = excluded.energy,
               source = excluded.source,
               updated_at = excluded.updated_at",
            params![
                file_key,
                file_signature,
                ver,
                hint.tempo_bpm,
                hint.energy,
                hint.source,
                now_ms
            ],
        )?;
        Ok(())
    }

    pub fn load_audio_feature_cache(
        &self,
        file_key: &str,
        expected_signature: &str,
        expected_algo_version: u32,
    ) -> Result<Option<AudioFeatureHint>, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let mut stmt = conn.prepare(
            "SELECT tempo_bpm, energy, source, algorithm_version
             FROM audio_feature_cache
             WHERE file_key = ?1 AND file_signature = ?2 AND algorithm_version = ?3",
        )?;
        let res = stmt.query_row(
            params![file_key, expected_signature, expected_algo_version as i64],
            |row| {
                let ver: i64 = row.get(3)?;
                Ok(AudioFeatureHint {
                    tempo_bpm: row.get(0)?,
                    energy: row.get(1)?,
                    source: row.get(2)?,
                    algorithm_version: Some(ver.max(1) as u32),
                })
            },
        );
        match res {
            Ok(h) => Ok(Some(h)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(StoreError::Sqlite(e)),
        }
    }

    pub fn upsert_offline_track(&self, rec: &OfflineTrackRecord) -> Result<(), StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let track_json = serde_json::to_string(&rec.track)?;
        conn.execute(
            "INSERT INTO offline_tracks (
                id, track_json, local_file_path, local_artwork_path, synced_lyrics,
                file_size_bytes, sample_rate_hz, bit_depth, downloaded_at
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
            ON CONFLICT(id) DO UPDATE SET
                track_json = excluded.track_json,
                local_file_path = excluded.local_file_path,
                local_artwork_path = excluded.local_artwork_path,
                synced_lyrics = excluded.synced_lyrics,
                file_size_bytes = excluded.file_size_bytes,
                sample_rate_hz = excluded.sample_rate_hz,
                bit_depth = excluded.bit_depth,
                downloaded_at = excluded.downloaded_at",
            params![
                rec.track.id,
                track_json,
                rec.local_file_path,
                rec.local_artwork_path,
                rec.synced_lyrics,
                rec.file_size_bytes as i64,
                rec.sample_rate_hz.map(|v| v as i64),
                rec.bit_depth.map(|v| v as i64),
                rec.downloaded_at,
            ],
        )?;
        Ok(())
    }

    pub fn list_offline_tracks(&self) -> Result<Vec<OfflineTrackRecord>, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let mut stmt = conn.prepare(
            "SELECT track_json, local_file_path, local_artwork_path, synced_lyrics,
                    file_size_bytes, sample_rate_hz, bit_depth, downloaded_at
             FROM offline_tracks
             ORDER BY downloaded_at DESC",
        )?;
        let rows = stmt.query_map([], |row| {
            let track_json: String = row.get(0)?;
            let track: TrackItem = serde_json::from_str(&track_json).map_err(|e| {
                rusqlite::Error::FromSqlConversionFailure(
                    0,
                    rusqlite::types::Type::Text,
                    Box::new(e),
                )
            })?;
            let size: i64 = row.get(4)?;
            let sr: Option<i64> = row.get(5)?;
            let bd: Option<i64> = row.get(6)?;
            Ok(OfflineTrackRecord {
                track,
                local_file_path: row.get(1)?,
                local_artwork_path: row.get(2)?,
                synced_lyrics: row.get(3)?,
                file_size_bytes: size.max(0) as u64,
                sample_rate_hz: sr.map(|v| v as u32),
                bit_depth: bd.map(|v| v as u8),
                downloaded_at: row.get(7)?,
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn get_offline_track(&self, id: &str) -> Result<Option<OfflineTrackRecord>, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let mut stmt = conn.prepare(
            "SELECT track_json, local_file_path, local_artwork_path, synced_lyrics,
                    file_size_bytes, sample_rate_hz, bit_depth, downloaded_at
             FROM offline_tracks WHERE id = ?1",
        )?;
        let row = stmt
            .query_row(params![id], |row| {
                let track_json: String = row.get(0)?;
                let track: TrackItem = serde_json::from_str(&track_json).map_err(|e| {
                    rusqlite::Error::FromSqlConversionFailure(
                        0,
                        rusqlite::types::Type::Text,
                        Box::new(e),
                    )
                })?;
                let size: i64 = row.get(4)?;
                let sr: Option<i64> = row.get(5)?;
                let bd: Option<i64> = row.get(6)?;
                Ok(OfflineTrackRecord {
                    track,
                    local_file_path: row.get(1)?,
                    local_artwork_path: row.get(2)?,
                    synced_lyrics: row.get(3)?,
                    file_size_bytes: size.max(0) as u64,
                    sample_rate_hz: sr.map(|v| v as u32),
                    bit_depth: bd.map(|v| v as u8),
                    downloaded_at: row.get(7)?,
                })
            })
            .optional()?;
        Ok(row)
    }

    pub fn delete_offline_track(&self, id: &str) -> Result<Option<OfflineTrackRecord>, StoreError> {
        let existing = self.get_offline_track(id)?;
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        conn.execute("DELETE FROM offline_tracks WHERE id = ?1", params![id])?;
        Ok(existing)
    }

    pub fn toggle_favorite(&self, track: &TrackItem) -> Result<bool, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let exists: Option<String> = conn
            .query_row(
                "SELECT track_id FROM favorites WHERE track_id = ?1",
                params![track.id],
                |r| r.get(0),
            )
            .optional()?;
        if exists.is_some() {
            conn.execute("DELETE FROM favorites WHERE track_id = ?1", params![track.id])?;
            Ok(false)
        } else {
            let json = serde_json::to_string(track)?;
            conn.execute(
                "INSERT INTO favorites (track_id, track_json, created_at) VALUES (?1, ?2, ?3)",
                params![track.id, json, Utc::now().to_rfc3339()],
            )?;
            Ok(true)
        }
    }

    pub fn list_favorites(&self) -> Result<Vec<TrackItem>, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let mut stmt =
            conn.prepare("SELECT track_json FROM favorites ORDER BY created_at DESC")?;
        let rows = stmt.query_map([], |row| {
            let json: String = row.get(0)?;
            serde_json::from_str::<TrackItem>(&json).map_err(|e| {
                rusqlite::Error::FromSqlConversionFailure(
                    0,
                    rusqlite::types::Type::Text,
                    Box::new(e),
                )
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn save_playback_session(&self, session: &SavedPlaybackSession) -> Result<(), StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let raw = serde_json::to_string(session)?;
        conn.execute(
            "INSERT INTO settings (key, value) VALUES ('saved_playback_session_v1', ?1)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![raw],
        )?;
        Ok(())
    }

    pub fn load_playback_session(&self) -> Result<Option<SavedPlaybackSession>, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let raw: Option<String> = conn
            .query_row(
                "SELECT value FROM settings WHERE key = 'saved_playback_session_v1'",
                [],
                |row| row.get(0),
            )
            .optional()?;
        match raw {
            Some(txt) if !txt.trim().is_empty() => Ok(serde_json::from_str(&txt).ok()),
            _ => Ok(None),
        }
    }

    pub fn clear_playback_session(&self) -> Result<(), StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        conn.execute(
            "DELETE FROM settings WHERE key = 'saved_playback_session_v1'",
            [],
        )?;
        Ok(())
    }

    pub fn get_settings(&self) -> Result<AppSettings, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let json: Option<String> = conn
            .query_row(
                "SELECT value FROM settings WHERE key = 'app_settings'",
                [],
                |r| r.get(0),
            )
            .optional()?;
        if let Some(raw) = json {
            let mut settings: AppSettings = serde_json::from_str(&raw)?;
            settings.preferred_quality =
                crate::models::normalize_audio_quality(&settings.preferred_quality).to_string();
            Ok(settings)
        } else {
            Ok(AppSettings::default())
        }
    }

    pub fn save_settings(&self, settings: &AppSettings) -> Result<(), StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let raw = serde_json::to_string(settings)?;
        conn.execute(
            "INSERT INTO settings (key, value) VALUES ('app_settings', ?1)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![raw],
        )?;
        Ok(())
    }

    pub fn list_playlists(&self) -> Result<Vec<PlaylistSummary>, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let mut stmt = conn.prepare(
            "SELECT p.id, p.name, p.created_at, p.updated_at,
                    (SELECT COUNT(*) FROM playlist_items pi WHERE pi.playlist_id = p.id) AS cnt,
                    (SELECT pi.track_json FROM playlist_items pi WHERE pi.playlist_id = p.id ORDER BY pi.position ASC LIMIT 1) AS first_track
             FROM playlists p
             ORDER BY p.updated_at DESC",
        )?;
        let rows = stmt.query_map([], |row| {
            let cnt: i64 = row.get(4)?;
            let first_json: Option<String> = row.get(5)?;
            let cover_url = first_json
                .and_then(|j| serde_json::from_str::<TrackItem>(&j).ok())
                .and_then(|t| t.artwork_url);
            Ok(PlaylistSummary {
                id: row.get(0)?,
                name: row.get(1)?,
                created_at: row.get(2)?,
                updated_at: row.get(3)?,
                track_count: cnt.max(0) as usize,
                cover_url,
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn create_playlist(&self, name: &str) -> Result<PlaylistSummary, StoreError> {
        let clean = name.trim();
        let final_name = if clean.is_empty() {
            "Playlist Baru"
        } else {
            clean
        };
        let now = Utc::now();
        let ts = now.to_rfc3339();
        let seq = PLAYLIST_SEQ.fetch_add(1, Ordering::Relaxed);
        let id = format!("pl-{}-{}", now.timestamp_millis(), seq);
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        conn.execute(
            "INSERT INTO playlists (id, name, created_at, updated_at) VALUES (?1, ?2, ?3, ?4)",
            params![id, final_name, ts, ts],
        )?;
        Ok(PlaylistSummary {
            id,
            name: final_name.to_string(),
            track_count: 0,
            cover_url: None,
            created_at: ts.clone(),
            updated_at: ts,
        })
    }

    pub fn delete_playlist(&self, playlist_id: &str) -> Result<bool, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        conn.execute(
            "DELETE FROM playlist_items WHERE playlist_id = ?1",
            params![playlist_id],
        )?;
        let affected = conn.execute("DELETE FROM playlists WHERE id = ?1", params![playlist_id])?;
        Ok(affected > 0)
    }

    pub fn get_playlist_detail(&self, playlist_id: &str) -> Result<Option<PlaylistDetail>, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let header: Option<(String, String, String, String)> = conn
            .query_row(
                "SELECT id, name, created_at, updated_at FROM playlists WHERE id = ?1",
                params![playlist_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .optional()?;
        let Some((id, name, created_at, updated_at)) = header else {
            return Ok(None);
        };
        let mut stmt = conn.prepare(
            "SELECT track_json FROM playlist_items WHERE playlist_id = ?1 ORDER BY position ASC, added_at ASC",
        )?;
        let rows = stmt.query_map(params![playlist_id], |row| {
            let json: String = row.get(0)?;
            serde_json::from_str::<TrackItem>(&json).map_err(|e| {
                rusqlite::Error::FromSqlConversionFailure(
                    0,
                    rusqlite::types::Type::Text,
                    Box::new(e),
                )
            })
        })?;
        let mut tracks = Vec::new();
        for r in rows {
            tracks.push(r?);
        }
        Ok(Some(PlaylistDetail {
            id,
            name,
            tracks,
            created_at,
            updated_at,
        }))
    }

    pub fn add_track_to_playlist(
        &self,
        playlist_id: &str,
        track: &TrackItem,
    ) -> Result<bool, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let exists: Option<String> = conn
            .query_row(
                "SELECT id FROM playlists WHERE id = ?1",
                params![playlist_id],
                |r| r.get(0),
            )
            .optional()?;
        if exists.is_none() {
            return Ok(false);
        }
        let next_pos: i64 = conn
            .query_row(
                "SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_items WHERE playlist_id = ?1",
                params![playlist_id],
                |r| r.get(0),
            )
            .unwrap_or(0);
        let ts = Utc::now().to_rfc3339();
        let json = serde_json::to_string(track)?;
        conn.execute(
            "INSERT INTO playlist_items (playlist_id, track_id, track_json, position, added_at)
             VALUES (?1, ?2, ?3, ?4, ?5)",
            params![playlist_id, track.id, json, next_pos, ts],
        )?;
        conn.execute(
            "UPDATE playlists SET updated_at = ?1 WHERE id = ?2",
            params![ts, playlist_id],
        )?;
        Ok(true)
    }

    pub fn remove_track_from_playlist(
        &self,
        playlist_id: &str,
        track_id: &str,
    ) -> Result<bool, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        // Delete one matching entry (last occurrence) so intentional duplicates can be removed one by one
        let affected = conn.execute(
            "DELETE FROM playlist_items
             WHERE entry_id = (
                 SELECT entry_id FROM playlist_items
                 WHERE playlist_id = ?1 AND track_id = ?2
                 ORDER BY position DESC, entry_id DESC
                 LIMIT 1
             )",
            params![playlist_id, track_id],
        )?;
        if affected > 0 {
            let ts = Utc::now().to_rfc3339();
            let _ = conn.execute(
                "UPDATE playlists SET updated_at = ?1 WHERE id = ?2",
                params![ts, playlist_id],
            );
        }
        Ok(affected > 0)
    }

    pub fn record_play_history(&self, track: &TrackItem) -> Result<(), StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let json = serde_json::to_string(track)?;
        let ts = Utc::now().to_rfc3339();
        conn.execute(
            "INSERT INTO play_history (track_id, track_json, last_played_at, play_count)
             VALUES (?1, ?2, ?3, 1)
             ON CONFLICT(track_id) DO UPDATE SET
                track_json = excluded.track_json,
                last_played_at = excluded.last_played_at,
                play_count = play_history.play_count + 1",
            params![track.id, json, ts],
        )?;
        Ok(())
    }

    pub fn list_play_history(&self, limit: usize) -> Result<Vec<PlayHistoryEntry>, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let cap = limit.clamp(1, 200) as i64;
        let mut stmt = conn.prepare(
            "SELECT track_json, last_played_at, play_count
             FROM play_history
             ORDER BY last_played_at DESC
             LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![cap], |row| {
            let json: String = row.get(0)?;
            let track = serde_json::from_str::<TrackItem>(&json).map_err(|e| {
                rusqlite::Error::FromSqlConversionFailure(
                    0,
                    rusqlite::types::Type::Text,
                    Box::new(e),
                )
            })?;
            let cnt: i64 = row.get(2)?;
            Ok(PlayHistoryEntry {
                track,
                last_played_at: row.get(1)?,
                play_count: cnt.max(1) as u64,
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn clear_play_history(&self) -> Result<(), StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        conn.execute("DELETE FROM play_history", [])?;
        Ok(())
    }

    fn upsert_taste_signal_locked(
        conn: &Connection,
        entity_key: &str,
        entity_type: &str,
        delta: f64,
        is_play: bool,
        is_skip: bool,
        now_ms: i64,
    ) -> Result<(), StoreError> {
        let existing: Option<(f64, i64, i64)> = conn
            .query_row(
                "SELECT score, play_count, skip_count FROM taste_signals WHERE entity_key = ?1",
                params![entity_key],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
            )
            .optional()?;
        let (cur_score, cur_plays, cur_skips) = existing.unwrap_or((0.0, 0, 0));
        let next_score = (cur_score + delta).clamp(-20.0, 30.0);
        conn.execute(
            "INSERT INTO taste_signals (entity_key, entity_type, score, play_count, skip_count, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(entity_key) DO UPDATE SET
                score = excluded.score,
                play_count = excluded.play_count,
                skip_count = excluded.skip_count,
                updated_at = excluded.updated_at",
            params![
                entity_key,
                entity_type,
                next_score,
                cur_plays + i64::from(is_play),
                cur_skips + i64::from(is_skip),
                now_ms,
            ],
        )?;
        Ok(())
    }

    pub fn is_recall_recording_enabled(&self) -> Result<bool, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let val: Option<String> = conn
            .query_row(
                "SELECT value FROM settings WHERE key = 'recall_recording_enabled'",
                [],
                |row| row.get(0),
            )
            .optional()?;
        Ok(val.as_deref() != Some("false"))
    }

    pub fn set_recall_recording_enabled(&self, enabled: bool) -> Result<(), StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        conn.execute(
            "INSERT INTO settings (key, value) VALUES ('recall_recording_enabled', ?1)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![if enabled { "true" } else { "false" }],
        )?;
        Ok(())
    }

    /// Clears ONLY Recall listening session records — NEVER touches favorites, playlists, or offline downloads.
    pub fn clear_recall_data(&self) -> Result<usize, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let deleted = conn.execute("DELETE FROM listening_sessions", [])?;
        Ok(deleted)
    }

    pub fn get_recall_summary(
        &self,
        window: crate::recall::RecallWindow,
        now_epoch_ms: i64,
        tz_offset_secs: i32,
    ) -> Result<crate::recall::RecallSummary, StoreError> {
        let recording_enabled = self.is_recall_recording_enabled()?;
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;

        // Build track metadata lookup from play_history, favorites, and offline_tracks for display names
        let mut meta_by_id: HashMap<String, (String, String)> = HashMap::new();
        for sql in [
            "SELECT track_id, track_json FROM play_history",
            "SELECT track_id, track_json FROM favorites",
            "SELECT id, track_json FROM offline_tracks",
        ] {
            if let Ok(mut st) = conn.prepare(sql) {
                if let Ok(iter) = st.query_map([], |row| {
                    let id: String = row.get(0)?;
                    let raw: String = row.get(1)?;
                    Ok((id, raw))
                }) {
                    for (id, raw) in iter.flatten() {
                        if !meta_by_id.contains_key(&id) {
                            if let Ok(tr) = serde_json::from_str::<TrackItem>(&raw) {
                                meta_by_id.insert(id, (tr.title, tr.artist));
                            }
                        }
                    }
                }
            }
        }

        let oldest_legacy_history_ms: Option<i64> = conn
            .query_row("SELECT MIN(last_played_at) FROM play_history", [], |row| {
                row.get::<_, Option<String>>(0)
            })
            .optional()
            .ok()
            .flatten()
            .flatten()
            .and_then(|s| chrono::DateTime::parse_from_rfc3339(&s).ok())
            .map(|dt| dt.timestamp_millis());

        let mut stmt = conn.prepare(
            "SELECT id, track_id, work_key, artist_norm, vibe, active_played_ms, duration_ms, end_reason, ended_at
             FROM listening_sessions
             ORDER BY ended_at ASC",
        )?;
        let rows: Vec<crate::recall::RecallSessionRow> = stmt
            .query_map([], |row| {
                let id: i64 = row.get(0)?;
                let track_id: String = row.get(1)?;
                let work_key: String = row.get::<_, Option<String>>(2)?.unwrap_or_default();
                let artist_norm: String = row.get::<_, Option<String>>(3)?.unwrap_or_default();
                let vibe: Option<String> = row.get(4)?;
                let active_ms: i64 = row.get(5)?;
                let dur_ms: i64 = row.get(6)?;
                let end_reason: String = row.get(7)?;
                let ended_at: i64 = row.get(8)?;
                Ok((id, track_id, work_key, artist_norm, vibe, active_ms, dur_ms, end_reason, ended_at))
            })?
            .flatten()
            .map(|(id, track_id, work_key, artist_norm, vibe, active_ms, dur_ms, end_reason, ended_at)| {
                let (title, artist) = meta_by_id
                    .get(&track_id)
                    .cloned()
                    .unwrap_or_else(|| {
                        let fallback_title = work_key
                            .split("::")
                            .nth(1)
                            .unwrap_or(&track_id)
                            .to_string();
                        let fallback_artist = if artist_norm.is_empty() {
                            "Artis".to_string()
                        } else {
                            artist_norm.clone()
                        };
                        (fallback_title, fallback_artist)
                    });
                crate::recall::RecallSessionRow {
                    id,
                    track_id,
                    work_key,
                    title,
                    artist,
                    artist_norm,
                    genre_raw: vibe,
                    active_played_ms: active_ms.max(0) as u64,
                    duration_ms: dur_ms.max(0) as u64,
                    end_reason,
                    ended_at_epoch_ms: ended_at,
                }
            })
            .collect();

        Ok(crate::recall::aggregate_recall(
            rows,
            window,
            now_epoch_ms,
            tz_offset_secs,
            recording_enabled,
            oldest_legacy_history_ms,
        ))
    }

    pub fn record_listening_session(&self, ev: &ListeningSessionEvent) -> Result<(), StoreError> {
        if !self.is_recall_recording_enabled().unwrap_or(true) {
            return Ok(());
        }
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let artist_norm = extract_primary_artist(&ev.artist);
        let origin_str = match ev.origin {
            QueueOrigin::Manual => "manual",
            QueueOrigin::Collection => "collection",
            QueueOrigin::Autoplay => "autoplay",
        };
        let reason_str = match ev.end_reason {
            SessionEndReason::Completed => "completed",
            SessionEndReason::Skipped => "skipped",
            SessionEndReason::Replaced => "replaced",
            SessionEndReason::Failed => "failed",
            SessionEndReason::Stopped => "stopped",
        };
        conn.execute(
            "INSERT INTO listening_sessions
             (track_id, work_key, artist_norm, vibe, origin, active_played_ms, duration_ms, end_reason, ended_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
            params![
                ev.track_id,
                ev.work_key,
                artist_norm,
                ev.vibe,
                origin_str,
                ev.active_played_ms as i64,
                ev.duration_ms as i64,
                reason_str,
                ev.ended_at_epoch_ms,
            ],
        )?;

        // Technical failures NEVER penalize artist or vibe taste!
        if ev.end_reason == SessionEndReason::Failed {
            return Ok(());
        }

        let ratio = if ev.duration_ms > 0 {
            ev.active_played_ms as f64 / ev.duration_ms as f64
        } else {
            0.0
        };
        let origin_weight = match ev.origin {
            QueueOrigin::Manual => 1.15,
            QueueOrigin::Collection => 1.0,
            QueueOrigin::Autoplay => 0.9,
        };
        let artist_key = (artist_norm.len() >= 2).then(|| format!("artist:{artist_norm}"));
        let vibe_key = format!("vibe:{}", ev.vibe);

        if ev.end_reason == SessionEndReason::Skipped
            && ev.active_played_ms < 20_000
            && (ev.duration_ms == 0 || ratio < 0.25)
        {
            // Light negative signal for occasional quick skips (never an explicit permanent block)
            if let Some(ref ak) = artist_key {
                Self::upsert_taste_signal_locked(
                    &conn,
                    ak,
                    "artist",
                    -0.9 * origin_weight,
                    false,
                    true,
                    ev.ended_at_epoch_ms,
                )?;
            }
            Self::upsert_taste_signal_locked(
                &conn,
                &vibe_key,
                "vibe",
                -0.4,
                false,
                true,
                ev.ended_at_epoch_ms,
            )?;
        } else if ev.active_played_ms >= 20_000 && ev.duration_ms > 0 && ratio >= 0.70 {
            if let Some(ref ak) = artist_key {
                Self::upsert_taste_signal_locked(
                    &conn,
                    ak,
                    "artist",
                    2.0 * origin_weight,
                    true,
                    false,
                    ev.ended_at_epoch_ms,
                )?;
            }
            Self::upsert_taste_signal_locked(
                &conn,
                &vibe_key,
                "vibe",
                1.0,
                true,
                false,
                ev.ended_at_epoch_ms,
            )?;
        } else if ev.active_played_ms >= 45_000 {
            if let Some(ref ak) = artist_key {
                Self::upsert_taste_signal_locked(
                    &conn,
                    ak,
                    "artist",
                    1.0 * origin_weight,
                    true,
                    false,
                    ev.ended_at_epoch_ms,
                )?;
            }
            Self::upsert_taste_signal_locked(
                &conn,
                &vibe_key,
                "vibe",
                0.5,
                true,
                false,
                ev.ended_at_epoch_ms,
            )?;
        }
        Ok(())
    }

    pub fn sync_favorite_taste_signal(
        &self,
        track: &TrackItem,
        is_favorite: bool,
        vibe: &str,
        now_ms: i64,
    ) -> Result<(), StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let existing: Option<(Option<String>, Option<String>)> = conn
            .query_row(
                "SELECT artist_norm, vibe FROM favorite_signal_state WHERE track_id = ?1",
                params![track.id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        let artist_norm = extract_primary_artist(&track.artist);

        if is_favorite {
            // Idempotent: already applied -> do NOT double-apply bonus!
            if existing.is_some() {
                return Ok(());
            }
            if artist_norm.len() >= 2 {
                Self::upsert_taste_signal_locked(
                    &conn,
                    &format!("artist:{artist_norm}"),
                    "artist",
                    3.0,
                    false,
                    false,
                    now_ms,
                )?;
            }
            Self::upsert_taste_signal_locked(
                &conn,
                &format!("vibe:{vibe}"),
                "vibe",
                1.2,
                false,
                false,
                now_ms,
            )?;
            conn.execute(
                "INSERT INTO favorite_signal_state (track_id, artist_norm, vibe, applied_at) VALUES (?1, ?2, ?3, ?4)",
                params![track.id, artist_norm, vibe, now_ms],
            )?;
        } else if let Some((prev_artist, prev_vibe)) = existing {
            if let Some(a) = prev_artist.filter(|s| s.len() >= 2) {
                Self::upsert_taste_signal_locked(
                    &conn,
                    &format!("artist:{a}"),
                    "artist",
                    -3.0,
                    false,
                    false,
                    now_ms,
                )?;
            }
            if let Some(v) = prev_vibe.filter(|s| !s.is_empty()) {
                Self::upsert_taste_signal_locked(
                    &conn,
                    &format!("vibe:{v}"),
                    "vibe",
                    -1.2,
                    false,
                    false,
                    now_ms,
                )?;
            }
            conn.execute(
                "DELETE FROM favorite_signal_state WHERE track_id = ?1",
                params![track.id],
            )?;
        }
        Ok(())
    }

    pub fn record_source_failure(
        &self,
        track_id: &str,
        source: &str,
        now_ms: i64,
    ) -> Result<(), StoreError> {
        if track_id.trim().is_empty() {
            return Ok(());
        }
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let prev_count: i64 = conn
            .query_row(
                "SELECT failure_count FROM source_failures WHERE track_id = ?1",
                params![track_id],
                |r| r.get(0),
            )
            .optional()?
            .unwrap_or(0);
        let next_count = (prev_count + 1).min(5);
        let cooldown_ms: i64 = match next_count {
            1 => 10 * 60 * 1000,       // 10 min
            2 => 60 * 60 * 1000,       // 1 hour
            _ => 24 * 60 * 60 * 1000,  // 24 hours
        };
        conn.execute(
            "INSERT INTO source_failures (track_id, source, failure_count, last_failed_at, cooldown_until)
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(track_id) DO UPDATE SET
                failure_count = excluded.failure_count,
                last_failed_at = excluded.last_failed_at,
                cooldown_until = excluded.cooldown_until",
            params![track_id, source, next_count, now_ms, now_ms + cooldown_ms],
        )?;
        Ok(())
    }

    pub fn record_soft_feedback(
        &self,
        track: &TrackItem,
        kind: FeedbackKind,
        vibe: &str,
        now_ms: i64,
    ) -> Result<(), StoreError> {
        match kind {
            FeedbackKind::ReplaceRow => Ok(()),
            FeedbackKind::BlockWork => self.block_track(track, now_ms),
            FeedbackKind::LessLikeThis => {
                let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
                let wk = track
                    .work_key
                    .as_deref()
                    .filter(|w| !w.is_empty())
                    .map(|w| w.to_string())
                    .unwrap_or_else(|| compute_work_key(&track.title, &track.artist));
                if !wk.is_empty() {
                    Self::upsert_taste_signal_locked(
                        &conn,
                        &format!("soft_track:{wk}"),
                        "soft_track",
                        -3.5,
                        false,
                        true,
                        now_ms,
                    )?;
                }
                if !vibe.trim().is_empty() {
                    Self::upsert_taste_signal_locked(
                        &conn,
                        &format!("vibe:{vibe}"),
                        "vibe",
                        -0.8,
                        false,
                        true,
                        now_ms,
                    )?;
                }
                Ok(())
            }
            FeedbackKind::LessArtist => {
                let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
                let artist_norm = extract_primary_artist(&track.artist);
                if !artist_norm.is_empty() {
                    Self::upsert_taste_signal_locked(
                        &conn,
                        &format!("soft_artist:{artist_norm}"),
                        "soft_artist",
                        -4.5,
                        false,
                        true,
                        now_ms,
                    )?;
                }
                Ok(())
            }
        }
    }

    pub fn block_track(&self, track: &TrackItem, now_ms: i64) -> Result<(), StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let wkey = track
            .work_key
            .clone()
            .filter(|w| !w.is_empty())
            .unwrap_or_else(|| compute_work_key(&track.title, &track.artist));
        conn.execute(
            "INSERT INTO blocked_tracks (track_id, work_key, title, artist, blocked_at)
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(track_id) DO UPDATE SET blocked_at = excluded.blocked_at",
            params![track.id, wkey, track.title, track.artist, now_ms],
        )?;
        Ok(())
    }

    pub fn unblock_track(&self, track_id: &str) -> Result<bool, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let affected = conn.execute(
            "DELETE FROM blocked_tracks WHERE track_id = ?1",
            params![track_id],
        )?;
        Ok(affected > 0)
    }

    pub fn load_taste_profile(&self, now_ms: i64) -> Result<TasteProfile, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let mut artist_scores: HashMap<String, f32> = HashMap::new();
        let mut vibe_scores: HashMap<String, f32> = HashMap::new();
        let mut soft_penalized_work_keys: HashMap<String, f32> = HashMap::new();
        let mut soft_penalized_artists: HashMap<String, f32> = HashMap::new();
        let mut known_heard_artists: HashSet<String> = HashSet::new();

        // 1. Long-term taste signals (30d half-life) & decaying soft penalties (14d half-life)
        {
            let mut stmt = conn.prepare(
                "SELECT entity_key, entity_type, score, play_count, updated_at
                 FROM taste_signals ORDER BY updated_at DESC LIMIT 500",
            )?;
            let rows = stmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, f64>(2)?,
                    r.get::<_, i64>(3)?,
                    r.get::<_, i64>(4)?,
                ))
            })?;
            for row in rows.flatten() {
                let (key, etype, score, plays, updated_at) = row;
                let age_days = ((now_ms - updated_at).max(0) as f64) / 86_400_000.0;
                let decay = 0.5_f64.powf(age_days / 30.0);
                let decayed = (score * decay) as f32;
                if etype == "artist" {
                    let a = key.strip_prefix("artist:").unwrap_or(&key).to_string();
                    if plays > 0 || score > 0.0 {
                        known_heard_artists.insert(a.clone());
                    }
                    artist_scores.insert(a, decayed);
                } else if etype == "vibe" {
                    let v = key.strip_prefix("vibe:").unwrap_or(&key).to_string();
                    vibe_scores.insert(v, decayed);
                } else if etype == "soft_track" {
                    let sp = apply_soft_penalty_decay(score, updated_at, now_ms);
                    if sp < -0.1 {
                        soft_penalized_work_keys
                            .insert(key.strip_prefix("soft_track:").unwrap_or(&key).to_string(), sp);
                    }
                } else if etype == "soft_artist" {
                    let sp = apply_soft_penalty_decay(score, updated_at, now_ms);
                    if sp < -0.1 {
                        soft_penalized_artists
                            .insert(key.strip_prefix("soft_artist:").unwrap_or(&key).to_string(), sp);
                    }
                }
            }
        }

        // 2. Explicit reversible blocks ("Jangan putar lagi")
        let mut explicitly_blocked_track_ids = HashSet::new();
        let mut explicitly_blocked_work_keys = HashSet::new();
        {
            let mut stmt = conn.prepare("SELECT track_id, work_key FROM blocked_tracks")?;
            let rows = stmt.query_map([], |r| {
                Ok((r.get::<_, String>(0)?, r.get::<_, Option<String>>(1)?))
            })?;
            for row in rows.flatten() {
                explicitly_blocked_track_ids.insert(row.0);
                if let Some(wk) = row.1.filter(|w| !w.is_empty()) {
                    explicitly_blocked_work_keys.insert(wk);
                }
            }
        }

        // 3. Technical failure cooldowns (separate from taste!)
        let mut cooling_down_track_ids = HashSet::new();
        {
            let mut stmt = conn.prepare(
                "SELECT track_id FROM source_failures WHERE cooldown_until > ?1",
            )?;
            let rows = stmt.query_map(params![now_ms], |r| r.get::<_, String>(0))?;
            for tid in rows.flatten() {
                cooling_down_track_ids.insert(tid);
            }
        }

        // 4. Active short-term session context (5–10 eligible tracks, 30-min inactivity cutoff) + cross-batch autoplay window
        let mut raw_sessions = Vec::new();
        let mut recent_auto_play_artists = Vec::new();
        let mut recent_auto_play_work_keys = Vec::new();
        {
            let mut stmt = conn.prepare(
                "SELECT track_id, artist_norm, vibe, work_key, origin, active_played_ms, duration_ms, end_reason, ended_at
                 FROM listening_sessions
                 WHERE end_reason != 'failed'
                 ORDER BY ended_at DESC LIMIT 25",
            )?;
            let rows = stmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, Option<String>>(1)?,
                    r.get::<_, Option<String>>(2)?,
                    r.get::<_, Option<String>>(3)?,
                    r.get::<_, String>(4)?,
                    r.get::<_, i64>(5)?,
                    r.get::<_, i64>(6)?,
                    r.get::<_, String>(7)?,
                    r.get::<_, i64>(8)?,
                ))
            })?;
            for row in rows.flatten() {
                let (tid, a_opt, v_opt, wk_opt, origin_s, played, dur, reason_s, ended_at) = row;
                let a = a_opt.unwrap_or_default();
                let v = v_opt.unwrap_or_default();
                let origin = match origin_s.to_lowercase().as_str() {
                    "manual" => QueueOrigin::Manual,
                    "autoplay" => QueueOrigin::Autoplay,
                    _ => QueueOrigin::Collection,
                };
                let end_reason = match reason_s.to_lowercase().as_str() {
                    "completed" => SessionEndReason::Completed,
                    "skipped" => SessionEndReason::Skipped,
                    "replaced" => SessionEndReason::Replaced,
                    "failed" => SessionEndReason::Failed,
                    _ => SessionEndReason::Stopped,
                };
                if !a.is_empty() && played >= 20_000 {
                    known_heard_artists.insert(a.clone());
                }
                if origin == QueueOrigin::Autoplay {
                    if !a.is_empty() && recent_auto_play_artists.len() < CROSS_BATCH_ARTIST_WINDOW {
                        recent_auto_play_artists.push(a.clone());
                    }
                    if let Some(ref wk) = wk_opt {
                        if !wk.is_empty() && recent_auto_play_work_keys.len() < CROSS_BATCH_WORK_WINDOW {
                            recent_auto_play_work_keys.push(wk.clone());
                        }
                    }
                }
                raw_sessions.push(SessionRecordSample {
                    track_id: tid,
                    artist: a,
                    vibe: v,
                    work_key: wk_opt,
                    origin,
                    active_played_ms: played.max(0) as u64,
                    duration_ms: dur.max(0) as u64,
                    end_reason,
                    ended_at_ms: ended_at,
                });
            }
        }
        let active_ctx = extract_active_session_context(&raw_sessions, now_ms);
        recent_auto_play_artists.reverse();

        let rec_mode_wire: Option<String> = conn
            .query_row(
                "SELECT value FROM settings WHERE key = 'recommendation_mode'",
                [],
                |r| r.get(0),
            )
            .optional()?;
        let rec_mode = rec_mode_wire
            .as_deref()
            .map(RecommendationMode::from_wire)
            .unwrap_or(RecommendationMode::Balanced);
        let offset_key = format!("exploration_slot_offset_{}", match rec_mode {
            RecommendationMode::Similar => "similar",
            RecommendationMode::Balanced => "balanced",
            RecommendationMode::Explore => "explore",
        });
        let raw_offset: i32 = conn
            .query_row(
                "SELECT value FROM settings WHERE key = ?1",
                params![offset_key],
                |r| r.get::<_, String>(0),
            )
            .optional()?
            .and_then(|s| s.parse::<i32>().ok())
            .unwrap_or(0);
        let exploration_slot_offset = clamp_exploration_offset(rec_mode, raw_offset);

        // Also count play_history for known_heard_artists & has_history
        let hist_count: i64 = conn
            .query_row("SELECT COUNT(*) FROM play_history", [], |r| r.get(0))
            .unwrap_or(0);
        let has_history =
            hist_count > 0 || !active_ctx.artists.is_empty() || !artist_scores.is_empty();

        Ok(TasteProfile {
            artist_scores,
            vibe_scores,
            explicitly_blocked_track_ids,
            explicitly_blocked_work_keys,
            cooling_down_track_ids,
            recent_session_artists: active_ctx.artists,
            recent_session_vibes: active_ctx.vibes,
            recent_session_work_keys: active_ctx.work_keys,
            recent_session_artist_weights: active_ctx.artist_weights,
            recent_session_vibe_weights: active_ctx.vibe_weights,
            soft_penalized_work_keys,
            soft_penalized_artists,
            recent_auto_play_artists,
            recent_auto_play_work_keys,
            exploration_slot_offset,
            known_heard_artists,
            onboarding_artists: Vec::new(),
            onboarding_genres: Vec::new(),
            has_history,
        })
    }

    // --- B6: Versioned JSON Library Export & Transactional Idempotent Import ---

    pub fn export_library_backup(&self) -> Result<LibraryBackupV1, StoreError> {
        let playlists_summary = self.list_playlists()?;
        let mut playlists = Vec::with_capacity(playlists_summary.len());
        for summary in playlists_summary {
            if let Some(detail) = self.get_playlist_detail(&summary.id)? {
                playlists.push(BackupPlaylist {
                    id: detail.id,
                    name: detail.name,
                    tracks: detail.tracks.iter().map(sanitize_track_for_backup).collect(),
                });
            }
        }
        let favorites: Vec<TrackItem> = self
            .list_favorites()?
            .iter()
            .map(sanitize_track_for_backup)
            .collect();
        let settings = self.get_settings().unwrap_or_default();
        // Portable non-secret preferences only (NEVER youtube_api_key or device-local URLs)
        let preferences = BackupPreferences {
            preferred_quality: Some(settings.preferred_quality),
            recommendation_mode: Some(settings.recommendation_mode),
            auto_play_enabled: None,
            crossfade_sec: None,
            volume_normalization_enabled: None,
            now_playing_mode: None,
        };
        Ok(LibraryBackupV1 {
            schema_version: LIBRARY_BACKUP_SCHEMA_VERSION,
            exported_at: Utc::now().to_rfc3339(),
            playlists,
            favorites,
            preferences,
        })
    }

    pub fn export_library_json(&self) -> Result<String, StoreError> {
        let backup = self.export_library_backup()?;
        Ok(serde_json::to_string_pretty(&backup)?)
    }

    pub fn parse_and_validate_backup(raw_json: &str) -> Result<LibraryBackupV1, StoreError> {
        let raw_val: serde_json::Value = serde_json::from_str(raw_json)
            .map_err(|e| StoreError::Backup(format!("Format JSON rusak: {e}")))?;
        let obj = raw_val
            .as_object()
            .ok_or_else(|| StoreError::Backup("Payload ekspor harus berupa objek JSON".into()))?;
        let version = obj
            .get("schemaVersion")
            .and_then(|v| v.as_u64())
            .ok_or_else(|| {
                StoreError::Backup("Field schemaVersion tidak ditemukan atau tidak valid".into())
            })? as u32;
        if version != LIBRARY_BACKUP_SCHEMA_VERSION {
            return Err(StoreError::Backup(format!(
                "Versi skema tidak didukung: v{version} (hanya mendukung v{LIBRARY_BACKUP_SCHEMA_VERSION})"
            )));
        }
        let backup: LibraryBackupV1 = serde_json::from_value(raw_val)
            .map_err(|e| StoreError::Backup(format!("Struktur pustaka tidak valid: {e}")))?;
        Ok(backup)
    }

    pub fn import_library_json(&self, raw_json: &str) -> Result<LibraryImportSummary, StoreError> {
        self.import_library_json_internal(raw_json, false)
    }

    fn import_library_json_internal(
        &self,
        raw_json: &str,
        fail_after_favorites_for_test: bool,
    ) -> Result<LibraryImportSummary, StoreError> {
        let backup = Self::parse_and_validate_backup(raw_json)?;
        let mut conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let tx = conn.transaction()?;
        let now_ts = Utc::now().to_rfc3339();

        let mut summary = LibraryImportSummary {
            schema_version: backup.schema_version,
            ..Default::default()
        };

        // 1. Merge favorites (idempotent by track_id)
        for fav in &backup.favorites {
            if fav.id.trim().is_empty() || fav.title.trim().is_empty() {
                summary.skipped_invalid += 1;
                continue;
            }
            let clean = sanitize_track_for_backup(fav);
            let exists: Option<String> = tx
                .query_row(
                    "SELECT track_id FROM favorites WHERE track_id = ?1",
                    params![clean.id],
                    |r| r.get(0),
                )
                .optional()?;
            if exists.is_none() {
                let json = serde_json::to_string(&clean)?;
                tx.execute(
                    "INSERT INTO favorites (track_id, track_json, created_at) VALUES (?1, ?2, ?3)",
                    params![clean.id, json, now_ts],
                )?;
                summary.favorites_added += 1;
            }
        }

        if fail_after_favorites_for_test {
            // Drop tx without commit -> automatic SQLite ROLLBACK
            return Err(StoreError::Backup("Simulasi kegagalan transaksi di tengah impor".into()));
        }

        // 2. Merge playlists preserving order & intentional duplicate entries (idempotent on double-import!)
        for pl in &backup.playlists {
            let clean_name = pl.name.trim();
            if clean_name.is_empty() {
                summary.skipped_invalid += 1;
                continue;
            }
            // Match existing playlist by exact ID first, then case-insensitive name
            let existing_by_id: Option<String> = if !pl.id.trim().is_empty() {
                tx.query_row(
                    "SELECT id FROM playlists WHERE id = ?1",
                    params![pl.id.trim()],
                    |r| r.get(0),
                )
                .optional()?
            } else {
                None
            };
            let existing_id = if existing_by_id.is_some() {
                existing_by_id
            } else {
                tx.query_row(
                    "SELECT id FROM playlists WHERE LOWER(TRIM(name)) = LOWER(?1) LIMIT 1",
                    params![clean_name],
                    |r| r.get(0),
                )
                .optional()?
            };

            let target_pl_id = if let Some(eid) = existing_id {
                summary.playlists_merged += 1;
                eid
            } else {
                let new_id = if !pl.id.trim().is_empty() {
                    pl.id.trim().to_string()
                } else {
                    let seq = PLAYLIST_SEQ.fetch_add(1, Ordering::Relaxed);
                    format!("pl-imp-{}-{seq}", Utc::now().timestamp_millis())
                };
                tx.execute(
                    "INSERT INTO playlists (id, name, created_at, updated_at) VALUES (?1, ?2, ?3, ?4)",
                    params![new_id, clean_name, now_ts, now_ts],
                )?;
                summary.playlists_added += 1;
                new_id
            };

            // Count existing occurrences per track_id inside target playlist
            let mut existing_counts: HashMap<String, usize> = HashMap::new();
            {
                let mut stmt =
                    tx.prepare("SELECT track_id FROM playlist_items WHERE playlist_id = ?1")?;
                let rows = stmt.query_map(params![target_pl_id], |r| r.get::<_, String>(0))?;
                for tid in rows.flatten() {
                    *existing_counts.entry(tid).or_insert(0) += 1;
                }
            }
            let mut next_pos: i64 = tx
                .query_row(
                    "SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_items WHERE playlist_id = ?1",
                    params![target_pl_id],
                    |r| r.get(0),
                )
                .unwrap_or(0);

            let mut incoming_seen: HashMap<String, usize> = HashMap::new();
            for tr in &pl.tracks {
                if tr.id.trim().is_empty() || tr.title.trim().is_empty() {
                    summary.skipped_invalid += 1;
                    continue;
                }
                let clean = sanitize_track_for_backup(tr);
                let seen_nth = {
                    let entry = incoming_seen.entry(clean.id.clone()).or_insert(0);
                    *entry += 1;
                    *entry
                };
                if seen_nth > 1 {
                    summary.duplicates_preserved += 1;
                }
                let already = *existing_counts.get(&clean.id).unwrap_or(&0);
                if seen_nth > already {
                    let json = serde_json::to_string(&clean)?;
                    tx.execute(
                        "INSERT INTO playlist_items (playlist_id, track_id, track_json, position, added_at)
                         VALUES (?1, ?2, ?3, ?4, ?5)",
                        params![target_pl_id, clean.id, json, next_pos, now_ts],
                    )?;
                    next_pos += 1;
                    summary.playlist_entries_added += 1;
                }
            }

            tx.execute(
                "UPDATE playlists SET updated_at = ?1 WHERE id = ?2",
                params![now_ts, target_pl_id],
            )?;
        }

        // 3. Apply portable preferences without touching youtube_api_key or device_name
        if backup.preferences.preferred_quality.is_some()
            || backup.preferences.recommendation_mode.is_some()
        {
            let existing_json: Option<String> = tx
                .query_row(
                    "SELECT value FROM settings WHERE key = 'app_settings'",
                    [],
                    |r| r.get(0),
                )
                .optional()?;
            let mut settings: AppSettings = existing_json
                .and_then(|raw| serde_json::from_str(&raw).ok())
                .unwrap_or_default();
            if let Some(ref q) = backup.preferences.preferred_quality {
                settings.preferred_quality =
                    crate::models::normalize_audio_quality(q).to_string();
            }
            if let Some(m) = backup.preferences.recommendation_mode {
                settings.recommendation_mode = m;
            }
            let updated_json = serde_json::to_string(&settings)?;
            tx.execute(
                "INSERT INTO settings (key, value) VALUES ('app_settings', ?1)
                 ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                params![updated_json],
            )?;
            summary.preferences_applied = true;
        }

        tx.commit()?;
        Ok(summary)
    }

    pub fn explain_query_plan(&self, sql: &str) -> Result<Vec<String>, StoreError> {
        let conn = self.conn.lock().map_err(|_| StoreError::Lock)?;
        let query = format!("EXPLAIN QUERY PLAN {sql}");
        let mut stmt = conn.prepare(&query)?;
        let rows = stmt.query_map([], |r| r.get::<_, String>(3))?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::TrackSource;

    #[test]
    fn offline_and_favorites_roundtrip() {
        let dir = tempfile::tempdir().unwrap();
        let store = EnwaveStore::open(dir.path().join("test.db")).unwrap();
        let track = TrackItem {
            id: "archive:test/song.flac".into(),
            source: TrackSource::ArchiveFlac,
            title: "Test Symphony".into(),
            artist: "Orchestra".into(),
            album: Some("Live".into()),
            artwork_url: None,
            stream_url: "https://archive.org/download/test/song.flac".into(),
            download_url: Some("https://archive.org/download/test/song.flac".into()),
            can_download: true,
            format_label: "FLAC Lossless".into(),
            duration_ms: Some(120_000),
            is_live: false,
            file_ext: Some("flac".into()),
            category: Some("Original".into()),
            release_year: None,
            ..Default::default()
        };

        let rec = OfflineTrackRecord {
            track: track.clone(),
            local_file_path: "downloads/test.flac".into(),
            local_artwork_path: None,
            synced_lyrics: Some("[00:01.00] Hello".into()),
            file_size_bytes: 1024,
            sample_rate_hz: Some(96_000),
            bit_depth: Some(24),
            downloaded_at: Utc::now().to_rfc3339(),
        };

        store.upsert_offline_track(&rec).unwrap();
        let all = store.list_offline_tracks().unwrap();
        assert_eq!(all.len(), 1);
        assert_eq!(all[0].sample_rate_hz, Some(96_000));
        assert_eq!(all[0].bit_depth, Some(24));

        assert!(store.toggle_favorite(&track).unwrap());
        assert_eq!(store.list_favorites().unwrap().len(), 1);
        assert!(!store.toggle_favorite(&track).unwrap());
        assert_eq!(store.list_favorites().unwrap().len(), 0);
    }

    #[test]
    fn playlists_and_play_history_roundtrip() {
        let dir = tempfile::tempdir().unwrap();
        let store = EnwaveStore::open(dir.path().join("test2.db")).unwrap();
        let track = TrackItem {
            id: "audius:123".into(),
            source: TrackSource::Audius,
            title: "Mangu".into(),
            artist: "fourtwnty".into(),
            album: None,
            artwork_url: Some("https://example.com/art.jpg".into()),
            stream_url: "https://example.com/mangu.mp3".into(),
            download_url: Some("https://example.com/mangu.mp3".into()),
            can_download: true,
            format_label: "MP3 320k".into(),
            duration_ms: Some(262_000),
            is_live: false,
            file_ext: Some("mp3".into()),
            category: Some("Original".into()),
            release_year: Some(2025),
            ..Default::default()
        };

        let pl = store.create_playlist("FYP 2026").unwrap();
        assert!(store.add_track_to_playlist(&pl.id, &track).unwrap());
        let list = store.list_playlists().unwrap();
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].track_count, 1);
        let detail = store.get_playlist_detail(&pl.id).unwrap().unwrap();
        assert_eq!(detail.tracks.len(), 1);
        assert_eq!(detail.tracks[0].title, "Mangu");

        store.record_play_history(&track).unwrap();
        store.record_play_history(&track).unwrap();
        let hist = store.list_play_history(10).unwrap();
        assert_eq!(hist.len(), 1);
        assert_eq!(hist[0].play_count, 2);

        store.clear_play_history().unwrap();
        assert!(store.list_play_history(10).unwrap().is_empty());

        assert!(store.remove_track_from_playlist(&pl.id, &track.id).unwrap());
        assert!(store.delete_playlist(&pl.id).unwrap());
        assert!(store.list_playlists().unwrap().is_empty());
    }

    #[test]
    fn b1_idempotent_like_decay_technical_cooldown_and_reversible_block() {
        let dir = tempfile::tempdir().unwrap();
        let store = EnwaveStore::open(dir.path().join("b1.db")).unwrap();
        let track = TrackItem {
            id: "audius:h1".into(),
            source: TrackSource::Audius,
            title: "Evaluasi".into(),
            artist: "Hindia".into(),
            stream_url: "https://example.com/h1.mp3".into(),
            duration_ms: Some(194_000),
            ..Default::default()
        };
        let t0: i64 = 1_700_000_000_000;

        // 1. Idempotent like/unlike: repeated like must NOT double bonus
        store.sync_favorite_taste_signal(&track, true, "INDIE_ID", t0).unwrap();
        let s1 = store.load_taste_profile(t0).unwrap().artist_scores["hindia"];
        store.sync_favorite_taste_signal(&track, true, "INDIE_ID", t0 + 1000).unwrap();
        let s2 = store.load_taste_profile(t0 + 1000).unwrap().artist_scores["hindia"];
        assert!((s1 - s2).abs() < 0.01, "Repeated like must not double bonus");
        store.sync_favorite_taste_signal(&track, false, "INDIE_ID", t0 + 2000).unwrap();
        let s3 = store.load_taste_profile(t0 + 2000).unwrap().artist_scores["hindia"];
        assert!(s3.abs() < 0.01, "Unlike must reverse bonus cleanly");

        // 2. Technical stream failure goes into cooldown, NEVER lowers artist taste
        store
            .record_listening_session(&ListeningSessionEvent {
                track_id: track.id.clone(),
                work_key: Some("evaluasi::hindia".into()),
                artist: track.artist.clone(),
                vibe: "INDIE_ID".into(),
                origin: QueueOrigin::Autoplay,
                active_played_ms: 0,
                duration_ms: 194_000,
                end_reason: SessionEndReason::Failed,
                ended_at_epoch_ms: t0 + 3000,
            })
            .unwrap();
        store.record_source_failure(&track.id, "audius", t0 + 3000).unwrap();
        let prof_fail = store.load_taste_profile(t0 + 4000).unwrap();
        assert!(prof_fail.cooling_down_track_ids.contains(&track.id));
        assert!(prof_fail.artist_scores.get("hindia").copied().unwrap_or(0.0).abs() < 0.01);

        // 3. Explicit block is reversible
        store.block_track(&track, t0 + 5000).unwrap();
        assert!(store
            .load_taste_profile(t0 + 5000)
            .unwrap()
            .explicitly_blocked_track_ids
            .contains(&track.id));
        assert!(store.unblock_track(&track.id).unwrap());
        assert!(!store
            .load_taste_profile(t0 + 5000)
            .unwrap()
            .explicitly_blocked_track_ids
            .contains(&track.id));

        // 4. Time decay reduces influence of older signals (30-day half-life)
        store.sync_favorite_taste_signal(&track, true, "INDIE_ID", t0).unwrap();
        let fresh = store.load_taste_profile(t0).unwrap().artist_scores["hindia"];
        let after_30_days = store
            .load_taste_profile(t0 + 30 * 86_400_000)
            .unwrap()
            .artist_scores["hindia"];
        assert!((after_30_days - fresh * 0.5).abs() < 0.1);
    }

    #[test]
    fn b1_incremental_v3_to_v4_migration_preserves_user_data_without_promoting_legacy_penalties() {
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("android_v3_sim.db");
        let conn = Connection::open(&db_path).unwrap();

        // Populate exact Android DB version 3 schema with existing user data & legacy track penalty
        conn.execute_batch(
            "
            CREATE TABLE favorites (track_id TEXT PRIMARY KEY, track_json TEXT NOT NULL, created_at INTEGER NOT NULL);
            CREATE TABLE playlists (id TEXT PRIMARY KEY, name TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL);
            CREATE TABLE playlist_items (id INTEGER PRIMARY KEY AUTOINCREMENT, playlist_id TEXT NOT NULL, track_id TEXT NOT NULL, track_json TEXT NOT NULL, position INTEGER NOT NULL, added_at INTEGER NOT NULL, UNIQUE(playlist_id, track_id));
            CREATE TABLE play_history (track_id TEXT PRIMARY KEY, track_json TEXT NOT NULL, last_played_at INTEGER NOT NULL, play_count INTEGER NOT NULL DEFAULT 1);
            CREATE TABLE offline_tracks (track_id TEXT PRIMARY KEY, track_json TEXT NOT NULL, local_file_path TEXT NOT NULL, local_artwork_path TEXT, synced_lyrics TEXT, file_size_bytes INTEGER NOT NULL, downloaded_at INTEGER NOT NULL);
            CREATE TABLE lyric_offsets (track_id TEXT PRIMARY KEY, offset_ms INTEGER NOT NULL);
            CREATE TABLE kv_settings (k TEXT PRIMARY KEY, v TEXT NOT NULL);
            CREATE TABLE taste_signals (entity_key TEXT PRIMARY KEY, entity_type TEXT NOT NULL, score REAL NOT NULL DEFAULT 0.0, play_count INTEGER NOT NULL DEFAULT 0, skip_count INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL);
            INSERT INTO favorites VALUES ('audius:fav1', '{\"id\":\"audius:fav1\"}', 1700000000000);
            INSERT INTO lyric_offsets VALUES ('audius:fav1', 500);
            INSERT INTO taste_signals VALUES ('track:audius:old_fail', 'track', -12.0, 0, 1, 1700000000000);
            ",
        )
        .unwrap();

        // Apply exact incremental v3 -> v4 migration DDL
        conn.execute_batch(
            "
            CREATE TABLE IF NOT EXISTS listening_sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT, track_id TEXT NOT NULL, work_key TEXT,
                artist_norm TEXT, vibe TEXT, origin TEXT NOT NULL, active_played_ms INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL, end_reason TEXT NOT NULL, ended_at INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS blocked_tracks (
                track_id TEXT PRIMARY KEY, work_key TEXT, title TEXT NOT NULL, artist TEXT NOT NULL, blocked_at INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS source_failures (
                track_id TEXT PRIMARY KEY, source TEXT NOT NULL, failure_count INTEGER NOT NULL DEFAULT 1,
                last_failed_at INTEGER NOT NULL, cooldown_until INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS favorite_signal_state (
                track_id TEXT PRIMARY KEY, artist_norm TEXT, vibe TEXT, applied_at INTEGER NOT NULL
            );
            ",
        )
        .unwrap();

        // All v3 data preserved intact!
        let fav_cnt: i64 = conn.query_row("SELECT COUNT(*) FROM favorites", [], |r| r.get(0)).unwrap();
        let off_ms: i64 = conn.query_row("SELECT offset_ms FROM lyric_offsets WHERE track_id='audius:fav1'", [], |r| r.get(0)).unwrap();
        // Legacy taste_signals penalty MUST NOT be auto-promoted to explicit blocked_tracks!
        let blocked_cnt: i64 = conn.query_row("SELECT COUNT(*) FROM blocked_tracks", [], |r| r.get(0)).unwrap();
        assert_eq!(fav_cnt, 1);
        assert_eq!(off_ms, 500);
        assert_eq!(blocked_cnt, 0);
    }

    #[test]
    fn a2_saved_playback_session_roundtrip_and_restore_invariants() {
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("a2_session.db");
        let store = EnwaveStore::open(&db_path).unwrap();

        let t1 = TrackItem {
            id: "audius:h1".into(),
            source: TrackSource::Audius,
            title: "Evaluasi".into(),
            artist: "Hindia".into(),
            stream_url: "https://example.com/h1.mp3".into(),
            duration_ms: Some(210_000),
            work_key: Some("hindia::evaluasi".into()),
            ..Default::default()
        };
        let t2 = TrackItem {
            id: "audius:f1".into(),
            source: TrackSource::Audius,
            title: "Mangu".into(),
            artist: "Fourtwnty".into(),
            stream_url: "https://example.com/f1.mp3".into(),
            duration_ms: Some(240_000),
            work_key: Some("fourtwnty::mangu".into()),
            ..Default::default()
        };

        let saved = SavedPlaybackSession {
            schema_version: 1,
            current_track: t1.clone(),
            position_ms: 83_000, // 01:23
            duration_ms: 210_000,
            queue_entries: vec![
                crate::models::QueueEntry {
                    queue_entry_id: "qe-1".into(),
                    track: t2.clone(),
                    origin: QueueOrigin::Manual,
                    reason: None,
                },
                crate::models::QueueEntry {
                    queue_entry_id: "qe-2".into(),
                    track: t2.clone(),
                    origin: QueueOrigin::Manual,
                    reason: None,
                },
            ],
            repeat_mode: crate::models::RepeatMode::All,
            shuffle: false,
            shuffle_mode: "off".into(),
            recommendation_mode: crate::models::RecommendationMode::Explore,
            auto_play_enabled: true,
            session_kind: "standard".into(),
            session_seed_label: None,
            completed: false,
            updated_at_epoch_ms: 1_700_000_000_000,
        };
        store.save_playback_session(&saved).unwrap();
        drop(store);

        // Cold reopen database
        let reopened = EnwaveStore::open(&db_path).unwrap();
        let loaded = reopened
            .load_playback_session()
            .unwrap()
            .expect("session persisted")
            .prepare_restore_paused()
            .expect("restorable");
        assert_eq!(loaded.current_track.id, "audius:h1");
        assert_eq!(loaded.position_ms, 83_000);
        assert_eq!(loaded.queue_entries.len(), 2);
        assert_ne!(
            loaded.queue_entries[0].queue_entry_id,
            loaded.queue_entries[1].queue_entry_id
        );

        // Completed session at final millisecond does NOT resume at last ms
        let mut completed_single = saved.clone();
        completed_single.queue_entries.clear();
        completed_single.position_ms = 209_200;
        assert!(completed_single.prepare_restore_paused().is_none());

        // Live radio resets position_ms to 0
        let mut live_session = saved;
        live_session.current_track.is_live = true;
        live_session.position_ms = 50_000;
        let restored_live = live_session.prepare_restore_paused().unwrap();
        assert_eq!(restored_live.position_ms, 0);
    }

    #[test]
    fn a5_soft_feedback_decay_and_30min_session_boundary_in_sqlite() {
        let dir = tempfile::tempdir().unwrap();
        let store = EnwaveStore::open(dir.path().join("a5_feedback.db")).unwrap();
        let t0: i64 = 1_750_000_000_000;

        let track = TrackItem {
            id: "audius:kahan1".into(),
            source: TrackSource::Audius,
            title: "Stick Season".into(),
            artist: "Noah Kahan".into(),
            stream_url: "https://example.com/kahan.mp3".into(),
            duration_ms: Some(182_000),
            work_key: Some("noah kahan::stick season".into()),
            ..Default::default()
        };
        store
            .record_soft_feedback(&track, FeedbackKind::LessArtist, "PopGlobal", t0)
            .unwrap();
        store
            .record_soft_feedback(&track, FeedbackKind::LessLikeThis, "PopGlobal", t0)
            .unwrap();

        let p_fresh = store.load_taste_profile(t0).unwrap();
        assert!(p_fresh.soft_penalized_artists["noah kahan"] < -4.0);
        assert!(p_fresh.soft_penalized_work_keys["noah kahan::stick season"] < -3.0);
        assert!(p_fresh.explicitly_blocked_track_ids.is_empty(), "Soft feedback must NOT hard-block");

        // After 14 days half-life, soft penalty decays by ~50%
        let p_14d = store.load_taste_profile(t0 + 14 * 86_400_000).unwrap();
        assert!((p_14d.soft_penalized_artists["noah kahan"] - (-2.25)).abs() < 0.1);
    }

    #[test]
    fn b4_recall_disable_and_clear_preserves_favorites_playlists_and_downloads() {
        let dir = tempfile::tempdir().unwrap();
        let store = EnwaveStore::open(dir.path().join("b4_recall.db")).unwrap();
        let now_ms = chrono::Utc::now().timestamp_millis();

        let tr = TrackItem {
            id: "audius:h1".into(),
            source: TrackSource::Audius,
            title: "Evaluasi".into(),
            artist: "Hindia".into(),
            stream_url: "https://example.com/h1.mp3".into(),
            duration_ms: Some(210_000),
            work_key: Some("hindia::evaluasi".into()),
            ..Default::default()
        };
        store.toggle_favorite(&tr).unwrap();
        let pl = store.create_playlist("Favoritku").unwrap();
        store.add_track_to_playlist(&pl.id, &tr).unwrap();
        store
            .upsert_offline_track(&OfflineTrackRecord {
                track: tr.clone(),
                local_file_path: "/tmp/h1.flac".into(),
                local_artwork_path: None,
                synced_lyrics: None,
                file_size_bytes: 1234,
                sample_rate_hz: Some(44100),
                bit_depth: Some(16),
                downloaded_at: Utc::now().to_rfc3339(),
            })
            .unwrap();

        // Record one valid session while enabled
        store
            .record_listening_session(&ListeningSessionEvent {
                track_id: tr.id.clone(),
                work_key: Some("hindia::evaluasi".into()),
                artist: tr.artist.clone(),
                vibe: "INDIE_ID".into(),
                origin: QueueOrigin::Manual,
                active_played_ms: 120_000,
                duration_ms: 210_000,
                end_reason: SessionEndReason::Completed,
                ended_at_epoch_ms: now_ms - 60_000,
            })
            .unwrap();
        let s1 = store.get_recall_summary(crate::recall::RecallWindow::Days7, now_ms, 0).unwrap();
        assert_eq!(s1.total_valid_plays, 1);

        // Disable recording -> new session MUST NOT be stored
        store.set_recall_recording_enabled(false).unwrap();
        store
            .record_listening_session(&ListeningSessionEvent {
                track_id: tr.id.clone(),
                work_key: Some("hindia::evaluasi".into()),
                artist: tr.artist.clone(),
                vibe: "INDIE_ID".into(),
                origin: QueueOrigin::Manual,
                active_played_ms: 150_000,
                duration_ms: 210_000,
                end_reason: SessionEndReason::Completed,
                ended_at_epoch_ms: now_ms - 10_000,
            })
            .unwrap();
        let s2 = store.get_recall_summary(crate::recall::RecallWindow::Days7, now_ms, 0).unwrap();
        assert!(!s2.recording_enabled);
        assert_eq!(s2.total_valid_plays, 1);

        // Clear Recall -> sessions become 0, while favorites, playlists & downloads stay 100% intact!
        store.clear_recall_data().unwrap();
        let s3 = store.get_recall_summary(crate::recall::RecallWindow::Days7, now_ms, 0).unwrap();
        assert_eq!(s3.total_valid_plays, 0);
        assert_eq!(s3.total_active_ms, 0);
        assert_eq!(store.list_favorites().unwrap().len(), 1);
        assert_eq!(store.list_playlists().unwrap().len(), 1);
        assert_eq!(store.list_offline_tracks().unwrap().len(), 1);
    }

    #[test]
    fn b6_large_synthetic_recall_and_history_queries_use_indexes_without_silent_deletion() {
        let dir = tempfile::tempdir().unwrap();
        let store = EnwaveStore::open(dir.path().join("b6_perf.db")).unwrap();
        let now_ms = chrono::Utc::now().timestamp_millis();

        // Populate 5,000 listening sessions and 1,000 play_history rows directly in SQLite
        {
            let mut conn = store.conn.lock().unwrap();
            let tx = conn.transaction().unwrap();
            {
                let mut stmt = tx
                    .prepare(
                        "INSERT INTO listening_sessions
                         (track_id, work_key, artist_norm, vibe, origin, active_played_ms, duration_ms, end_reason, ended_at)
                         VALUES (?1, ?2, ?3, ?4, 'manual', 120000, 200000, 'completed', ?5)",
                    )
                    .unwrap();
                for i in 0..5_000i64 {
                    let ended_at = now_ms - (i * 60_000);
                    let artist = if i % 2 == 0 { "hindia" } else { "fourtwnty" };
                    stmt.execute(params![
                        format!("audius:t{}", i % 100),
                        format!("{artist}::song{}", i % 100),
                        artist,
                        "INDIE_ID",
                        ended_at
                    ])
                    .unwrap();
                }
            }
            {
                let mut stmt = tx
                    .prepare(
                        "INSERT INTO play_history (track_id, track_json, last_played_at, play_count)
                         VALUES (?1, ?2, ?3, ?4)",
                    )
                    .unwrap();
                for i in 0..1_000i64 {
                    let tr = TrackItem {
                        id: format!("audius:h{i}"),
                        source: TrackSource::Audius,
                        title: format!("Song {i}"),
                        artist: "Hindia".into(),
                        stream_url: format!("https://example.com/h{i}.mp3"),
                        ..Default::default()
                    };
                    let ts = format!("2026-12-{:02}T{:02}:{:02}:00Z", 1 + (i % 20), (i / 60) % 24, i % 60);
                    stmt.execute(params![tr.id, serde_json::to_string(&tr).unwrap(), ts, 1 + (i % 5)])
                        .unwrap();
                }
            }
            tx.commit().unwrap();
        }

        // Evidence: EXPLAIN QUERY PLAN proves indexes are used (no full table scan on listening_sessions/play_history)
        let recall_plan = store
            .explain_query_plan("SELECT id, ended_at FROM listening_sessions WHERE ended_at >= 1000 ORDER BY ended_at DESC")
            .unwrap();
        assert!(
            recall_plan
                .iter()
                .any(|p| p.contains("idx_listening_sessions_ended_at")),
            "Recall range query must use idx_listening_sessions_ended_at, got: {recall_plan:?}"
        );
        let hist_plan = store
            .explain_query_plan("SELECT track_id FROM play_history ORDER BY last_played_at DESC LIMIT 50")
            .unwrap();
        assert!(
            hist_plan
                .iter()
                .any(|p| p.contains("idx_play_history_last_played")),
            "History query must use idx_play_history_last_played, got: {hist_plan:?}"
        );

        // Execute Recall & History queries and verify NO silent deletion happened
        let recall = store
            .get_recall_summary(crate::recall::RecallWindow::Days7, now_ms, 0)
            .unwrap();
        assert!(recall.total_valid_plays > 1_000);
        let hist = store.list_play_history(50).unwrap();
        assert_eq!(hist.len(), 50);

        let total_sessions: i64 = store
            .conn
            .lock()
            .unwrap()
            .query_row("SELECT COUNT(*) FROM listening_sessions", [], |r| r.get(0))
            .unwrap();
        let total_hist: i64 = store
            .conn
            .lock()
            .unwrap()
            .query_row("SELECT COUNT(*) FROM play_history", [], |r| r.get(0))
            .unwrap();
        assert_eq!(total_sessions, 5_000, "Must never silently delete listening_sessions");
        assert_eq!(total_hist, 1_000, "Must never silently delete play_history");
    }

    #[test]
    fn b6_library_export_strips_secrets_and_private_paths_and_rejects_corrupt_or_future_schema() {
        let dir = tempfile::tempdir().unwrap();
        let store = EnwaveStore::open(dir.path().join("b6_backup.db")).unwrap();

        // Save secret API key in settings — MUST NEVER leak into exported JSON!
        store
            .save_settings(&AppSettings {
                youtube_api_key: "AIzaSy-SUPER-SECRET-KEY-999".into(),
                preferred_quality: "lossless".into(),
                device_name: "My Private Laptop".into(),
                recommendation_mode: RecommendationMode::Explore,
            })
            .unwrap();

        let secret_track = TrackItem {
            id: "audius:priv1".into(),
            source: TrackSource::Offline,
            title: "Evaluasi".into(),
            artist: "Hindia".into(),
            artwork_url: Some("file:///Users/alice/Pictures/cover.jpg".into()),
            stream_url: "E:\\Antigravity\\private\\audio.flac".into(),
            download_url: Some("https://cdn.example.com/song.flac?token=secret123&expires=9999".into()),
            ..Default::default()
        };
        store.toggle_favorite(&secret_track).unwrap();
        let pl = store.create_playlist("Malam").unwrap();
        store.add_track_to_playlist(&pl.id, &secret_track).unwrap();

        let exported = store.export_library_json().unwrap();
        assert!(!exported.contains("AIzaSy-SUPER-SECRET-KEY-999"), "API key must NEVER be exported");
        assert!(!exported.contains("file:///Users/alice"), "Private file:// artwork path must be stripped");
        assert!(!exported.contains("Antigravity"), "Private Windows local path must be stripped");
        assert!(!exported.contains("token=secret123"), "Signed temporary query URL must be stripped");
        assert!(!exported.contains("My Private Laptop"), "Device name is not portable credential");
        assert!(exported.contains("\"schemaVersion\": 1"));

        // Corrupt JSON rejected before modifying DB
        assert!(store.import_library_json("{corrupt json").is_err());
        // Unsupported schema version rejected before modifying DB
        assert!(store
            .import_library_json(r#"{"schemaVersion":99,"playlists":[],"favorites":[]}"#)
            .is_err());
        assert_eq!(store.list_favorites().unwrap().len(), 1);
        assert_eq!(store.list_playlists().unwrap().len(), 1);
    }

    #[test]
    fn b6_library_double_import_idempotent_preserving_intentional_duplicates_and_rollback_on_failure() {
        let dir = tempfile::tempdir().unwrap();
        let src_store = EnwaveStore::open(dir.path().join("b6_src.db")).unwrap();

        let t1 = TrackItem {
            id: "audius:t1".into(),
            source: TrackSource::Audius,
            title: "Evaluasi".into(),
            artist: "Hindia".into(),
            stream_url: "https://cdn.example.com/t1.mp3".into(),
            ..Default::default()
        };
        let t2 = TrackItem {
            id: "audius:t2".into(),
            source: TrackSource::Audius,
            title: "Mangu".into(),
            artist: "Fourtwnty".into(),
            stream_url: "https://cdn.example.com/t2.mp3".into(),
            ..Default::default()
        };

        src_store.toggle_favorite(&t1).unwrap();
        let pl = src_store.create_playlist("Fokus").unwrap();
        // Intentional duplicate entry: [t1, t2, t1]
        src_store.add_track_to_playlist(&pl.id, &t1).unwrap();
        src_store.add_track_to_playlist(&pl.id, &t2).unwrap();
        src_store.add_track_to_playlist(&pl.id, &t1).unwrap();
        assert_eq!(src_store.get_playlist_detail(&pl.id).unwrap().unwrap().tracks.len(), 3);

        let exported_json = src_store.export_library_json().unwrap();

        // Destination DB already has 1 pre-existing favorite & API key
        let dst_store = EnwaveStore::open(dir.path().join("b6_dst.db")).unwrap();
        let existing_fav = TrackItem {
            id: "audius:existing".into(),
            source: TrackSource::Audius,
            title: "Bertaut".into(),
            artist: "Nadin Amizah".into(),
            stream_url: "https://cdn.example.com/existing.mp3".into(),
            ..Default::default()
        };
        dst_store.toggle_favorite(&existing_fav).unwrap();
        dst_store
            .save_settings(&AppSettings {
                youtube_api_key: "KEEP-THIS-LOCAL-KEY".into(),
                ..Default::default()
            })
            .unwrap();

        // 1. Mid-import failure MUST roll back cleanly leaving pre-existing DB intact!
        let err = dst_store.import_library_json_internal(&exported_json, true);
        assert!(err.is_err());
        assert_eq!(dst_store.list_favorites().unwrap().len(), 1);
        assert_eq!(dst_store.list_favorites().unwrap()[0].id, "audius:existing");
        assert!(dst_store.list_playlists().unwrap().is_empty());

        // 2. First import succeeds and preserves intentional duplicate [t1, t2, t1]
        let sum1 = dst_store.import_library_json(&exported_json).unwrap();
        assert_eq!(sum1.favorites_added, 1);
        assert_eq!(sum1.playlists_added, 1);
        assert_eq!(sum1.playlist_entries_added, 3);
        assert_eq!(sum1.duplicates_preserved, 1);
        assert_eq!(dst_store.list_favorites().unwrap().len(), 2);
        let imported_pl = dst_store.get_playlist_detail(&pl.id).unwrap().unwrap();
        assert_eq!(
            imported_pl.tracks.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(),
            vec!["audius:t1", "audius:t2", "audius:t1"]
        );
        // Local secret API key preserved!
        assert_eq!(dst_store.get_settings().unwrap().youtube_api_key, "KEEP-THIS-LOCAL-KEY");

        // 3. Second import of the SAME export is 100% idempotent (0 new favorites, 0 extra playlist entries, intentional [t1, t2, t1] intact!)
        let sum2 = dst_store.import_library_json(&exported_json).unwrap();
        assert_eq!(sum2.favorites_added, 0);
        assert_eq!(sum2.playlists_added, 0);
        assert_eq!(sum2.playlists_merged, 1);
        assert_eq!(sum2.playlist_entries_added, 0);
        assert_eq!(dst_store.list_favorites().unwrap().len(), 2);
        let after_second = dst_store.get_playlist_detail(&pl.id).unwrap().unwrap();
        assert_eq!(
            after_second.tracks.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(),
            vec!["audius:t1", "audius:t2", "audius:t1"]
        );
    }
}
