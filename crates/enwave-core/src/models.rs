use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum TrackSource {
    Audius,
    ArchiveFlac,
    RadioFlac,
    ItunesPreview,
    Youtube,
    Offline,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct TrackItem {
    pub id: String,
    pub source: TrackSource,
    pub title: String,
    pub artist: String,
    pub album: Option<String>,
    pub artwork_url: Option<String>,
    pub stream_url: String,
    pub download_url: Option<String>,
    pub can_download: bool,
    pub format_label: String,
    pub duration_ms: Option<u64>,
    pub is_live: bool,
    pub file_ext: Option<String>,
    #[serde(default)]
    pub category: Option<String>,
    #[serde(default)]
    pub release_year: Option<u16>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct LyricsResult {
    pub track_name: String,
    pub artist_name: String,
    pub synced_lyrics: Option<String>,
    pub plain_lyrics: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum DownloadStatus {
    Queued,
    Downloading,
    Completed,
    Failed,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OfflineTrackRecord {
    pub track: TrackItem,
    pub local_file_path: String,
    pub local_artwork_path: Option<String>,
    pub synced_lyrics: Option<String>,
    pub file_size_bytes: u64,
    pub sample_rate_hz: Option<u32>,
    pub bit_depth: Option<u8>,
    pub downloaded_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadProgressEvent {
    pub track_id: String,
    pub title: String,
    pub status: DownloadStatus,
    pub bytes_downloaded: u64,
    pub total_bytes: Option<u64>,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum DeviceKind {
    Desktop,
    Mobile,
    Web,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceInfo {
    pub id: String,
    pub name: String,
    pub kind: DeviceKind,
    pub last_seen_epoch_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EqSettings {
    pub preset_name: String,
    pub bands_db: [f32; 10],
}

impl Default for EqSettings {
    fn default() -> Self {
        Self {
            preset_name: "Flat".to_string(),
            bands_db: [0.0; 10],
        }
    }
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "snake_case")]
pub enum RepeatMode {
    #[default]
    Off,
    All,
    One,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlaylistSummary {
    pub id: String,
    pub name: String,
    pub track_count: usize,
    pub cover_url: Option<String>,
    pub created_at: String,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlaylistDetail {
    pub id: String,
    pub name: String,
    pub tracks: Vec<TrackItem>,
    pub created_at: String,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlayHistoryEntry {
    pub track: TrackItem,
    pub last_played_at: String,
    pub play_count: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncState {
    pub active_output_device_id: Option<String>,
    pub current_track: Option<TrackItem>,
    pub is_playing: bool,
    pub position_ms: u64,
    pub updated_at_epoch_ms: u64,
    pub volume: f32,
    pub queue: Vec<TrackItem>,
    pub devices: Vec<DeviceInfo>,
    pub eq: EqSettings,
    #[serde(default)]
    pub shuffle: bool,
    #[serde(default)]
    pub repeat_mode: RepeatMode,
    #[serde(default)]
    pub history_stack: Vec<TrackItem>,
}

impl Default for SyncState {
    fn default() -> Self {
        Self {
            active_output_device_id: None,
            current_track: None,
            is_playing: false,
            position_ms: 0,
            updated_at_epoch_ms: 0,
            volume: 0.85,
            queue: Vec::new(),
            devices: Vec::new(),
            eq: EqSettings::default(),
            shuffle: false,
            repeat_mode: RepeatMode::Off,
            history_stack: Vec::new(),
        }
    }
}

pub fn normalize_audio_quality(raw: &str) -> &'static str {
    match raw.trim().to_lowercase().as_str() {
        "standard" | "saver" | "low" | "data_saver" => "standard",
        "high" | "320" | "320kbps" => "high",
        _ => "max",
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AppSettings {
    pub youtube_api_key: String,
    pub preferred_quality: String,
    pub device_name: String,
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            youtube_api_key: String::new(),
            preferred_quality: "max".to_string(),
            device_name: "ENWave Desktop".to_string(),
        }
    }
}
