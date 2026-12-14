use crate::models::{
    AppSettings, OfflineTrackRecord, PlayHistoryEntry, PlaylistDetail, PlaylistSummary, TrackItem,
};
use chrono::Utc;
use rusqlite::{params, Connection, OptionalExtension};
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
                playlist_id TEXT NOT NULL,
                track_id TEXT NOT NULL,
                track_json TEXT NOT NULL,
                position INTEGER NOT NULL,
                added_at TEXT NOT NULL,
                PRIMARY KEY (playlist_id, track_id)
            );
            CREATE TABLE IF NOT EXISTS play_history (
                track_id TEXT PRIMARY KEY,
                track_json TEXT NOT NULL,
                last_played_at TEXT NOT NULL,
                play_count INTEGER NOT NULL DEFAULT 1
            );
            ",
        )?;
        Ok(Self {
            conn: Arc::new(Mutex::new(conn)),
        })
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
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(playlist_id, track_id) DO UPDATE SET
                track_json = excluded.track_json,
                added_at = excluded.added_at",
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
        let affected = conn.execute(
            "DELETE FROM playlist_items WHERE playlist_id = ?1 AND track_id = ?2",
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
}
