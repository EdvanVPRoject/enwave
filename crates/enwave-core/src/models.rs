use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "snake_case")]
pub enum TrackSource {
    #[default]
    Audius,
    ArchiveFlac,
    RadioFlac,
    ItunesPreview,
    Youtube,
    Offline,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "snake_case")]
pub enum RecordingKind {
    Original,
    Remix,
    Cover,
    Live,
    Acoustic,
    LongMix,
    Playlist,
    Preview,
    #[default]
    Unknown,
}

impl RecordingKind {
    pub fn display_label(&self) -> &'static str {
        match self {
            Self::Original | Self::Unknown => "Original",
            Self::Remix => "Remix / DJ",
            Self::Cover | Self::Live | Self::Acoustic => "Cover / Versi",
            Self::LongMix => "Mix Panjang",
            Self::Playlist => "Playlist",
            Self::Preview => "Cuplikan 30 dtk",
        }
    }

    pub fn from_wire(raw: &str) -> Self {
        match raw.trim().to_lowercase().as_str() {
            "original" => Self::Original,
            "remix" | "remix / dj" | "dj" => Self::Remix,
            "cover" => Self::Cover,
            "live" => Self::Live,
            "acoustic" | "akustik" | "cover / versi" => Self::Acoustic,
            "long_mix" | "mix panjang" => Self::LongMix,
            "playlist" => Self::Playlist,
            "preview" | "cuplikan 30 dtk" => Self::Preview,
            _ => Self::Unknown,
        }
    }
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "snake_case")]
pub enum TrackRegion {
    Indonesia,
    Global,
    #[default]
    Unknown,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "snake_case")]
pub enum TrackGenre {
    Indie,
    Pop,
    JazzAcoustic,
    LofiChill,
    RockAlt,
    RnbHipHop,
    Electronic,
    #[default]
    Unknown,
}

/// Optional tempo/energy contract reserved for Session 2 B3 Flow ordering.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct AudioFeatureHint {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tempo_bpm: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub energy: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub source: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub algorithm_version: Option<u32>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Default)]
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
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub raw_title: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub raw_uploader: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub source_id: Option<String>,
    #[serde(default)]
    pub recording_kind: RecordingKind,
    #[serde(default)]
    pub region: TrackRegion,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub work_key: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub alternate_source_ids: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub verified_bitrate_kbps: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub verified_codec: Option<String>,
    #[serde(default)]
    pub credibility_score: Option<i32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub audio_features: Option<AudioFeatureHint>,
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

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "snake_case")]
pub enum ShuffleMode {
    #[default]
    Off,
    Standard,
    Smart,
    Flow,
}

impl ShuffleMode {
    pub fn from_wire(raw: &str) -> Self {
        match raw.trim().to_lowercase().as_str() {
            "standard" | "normal" | "on" | "true" => Self::Standard,
            "smart" => Self::Smart,
            "flow" => Self::Flow,
            _ => Self::Off,
        }
    }

    pub fn as_wire(self) -> &'static str {
        match self {
            Self::Off => "off",
            Self::Standard => "standard",
            Self::Smart => "smart",
            Self::Flow => "flow",
        }
    }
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

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "snake_case")]
pub enum QueueOrigin {
    Manual,
    #[default]
    Collection,
    Autoplay,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "snake_case")]
pub enum RecommendationMode {
    Similar,
    #[default]
    Balanced,
    Explore,
}

impl RecommendationMode {
    pub fn from_wire(raw: &str) -> Self {
        match raw.trim().to_lowercase().as_str() {
            "similar" | "senada" => Self::Similar,
            "explore" | "eksplorasi" => Self::Explore,
            _ => Self::Balanced,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct QueueEntry {
    pub queue_entry_id: String,
    pub track: TrackItem,
    #[serde(default)]
    pub origin: QueueOrigin,
    #[serde(default)]
    pub reason: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct PendingHandoff {
    pub handoff_id: String,
    pub from_device_id: Option<String>,
    pub target_device_id: String,
    pub position_ms: u64,
    pub was_playing: bool,
    pub requested_at_ms: u64,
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
    #[serde(default)]
    pub queue_entries: Vec<QueueEntry>,
    #[serde(default)]
    pub queue_generation: u64,
    pub devices: Vec<DeviceInfo>,
    pub eq: EqSettings,
    #[serde(default)]
    pub shuffle: bool,
    #[serde(default)]
    pub shuffle_mode: ShuffleMode,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub original_collection_order: Vec<String>,
    #[serde(default)]
    pub repeat_mode: RepeatMode,
    #[serde(default)]
    pub history_stack: Vec<TrackItem>,
    #[serde(default = "default_sync_session_id")]
    pub session_id: String,
    #[serde(default)]
    pub state_seq: u64,
    #[serde(default)]
    pub playback_revision: u64,
    #[serde(default)]
    pub current_origin: QueueOrigin,
    #[serde(default = "default_session_kind_wire")]
    pub session_kind: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub session_seed_label: Option<String>,
    #[serde(default)]
    pub recommendation_mode: RecommendationMode,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub pending_handoff: Option<PendingHandoff>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub handoff_status_message: Option<String>,
}

fn default_sync_session_id() -> String {
    "sess-default".to_string()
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
            queue_entries: Vec::new(),
            queue_generation: 0,
            devices: Vec::new(),
            eq: EqSettings::default(),
            shuffle: false,
            shuffle_mode: ShuffleMode::Off,
            original_collection_order: Vec::new(),
            repeat_mode: RepeatMode::Off,
            history_stack: Vec::new(),
            session_id: default_sync_session_id(),
            state_seq: 0,
            playback_revision: 0,
            current_origin: QueueOrigin::Manual,
            session_kind: default_session_kind_wire(),
            session_seed_label: None,
            recommendation_mode: RecommendationMode::Balanced,
            pending_handoff: None,
            handoff_status_message: None,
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

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "snake_case")]
pub enum SessionEndReason {
    Completed,
    Skipped,
    Replaced,
    Failed,
    #[default]
    Stopped,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum FeedbackKind {
    ReplaceRow,
    LessLikeThis,
    LessArtist,
    BlockWork,
}

impl FeedbackKind {
    pub fn from_wire(raw: &str) -> Self {
        match raw.trim().to_lowercase().as_str() {
            "replace_row" => Self::ReplaceRow,
            "less_like_this" => Self::LessLikeThis,
            "less_artist" => Self::LessArtist,
            _ => Self::BlockWork,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ListeningSessionEvent {
    pub track_id: String,
    pub work_key: Option<String>,
    pub artist: String,
    pub vibe: String,
    pub origin: QueueOrigin,
    pub active_played_ms: u64,
    pub duration_ms: u64,
    pub end_reason: SessionEndReason,
    pub ended_at_epoch_ms: i64,
}

#[derive(Debug, Clone, Default)]
pub struct TasteProfile {
    pub artist_scores: std::collections::HashMap<String, f32>,
    pub vibe_scores: std::collections::HashMap<String, f32>,
    pub explicitly_blocked_track_ids: std::collections::HashSet<String>,
    pub explicitly_blocked_work_keys: std::collections::HashSet<String>,
    pub cooling_down_track_ids: std::collections::HashSet<String>,
    pub recent_session_artists: Vec<String>,
    pub recent_session_vibes: Vec<String>,
    pub recent_session_work_keys: Vec<String>,
    pub recent_session_artist_weights: std::collections::HashMap<String, f32>,
    pub recent_session_vibe_weights: std::collections::HashMap<String, f32>,
    pub soft_penalized_work_keys: std::collections::HashMap<String, f32>,
    pub soft_penalized_artists: std::collections::HashMap<String, f32>,
    pub recent_auto_play_artists: Vec<String>,
    pub recent_auto_play_work_keys: Vec<String>,
    pub exploration_slot_offset: i32,
    pub known_heard_artists: std::collections::HashSet<String>,
    pub onboarding_artists: Vec<String>,
    pub onboarding_genres: Vec<String>,
    pub has_history: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AppSettings {
    pub youtube_api_key: String,
    pub preferred_quality: String,
    pub device_name: String,
    #[serde(default)]
    pub recommendation_mode: RecommendationMode,
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            youtube_api_key: String::new(),
            preferred_quality: "max".to_string(),
            device_name: "ENWave Desktop".to_string(),
            recommendation_mode: RecommendationMode::Balanced,
        }
    }
}

/// Persisted playback session snapshot across process restarts (PRD A2).
/// Stores stable track identity, exact queue entries with distinct queue_entry_ids,
/// media position (separate from active listening duration), repeat/shuffle/mode, and timestamp.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct SavedPlaybackSession {
    #[serde(default = "default_session_schema_version")]
    pub schema_version: u32,
    pub current_track: TrackItem,
    #[serde(default)]
    pub position_ms: u64,
    #[serde(default)]
    pub duration_ms: u64,
    #[serde(default)]
    pub queue_entries: Vec<QueueEntry>,
    #[serde(default)]
    pub repeat_mode: RepeatMode,
    #[serde(default)]
    pub shuffle: bool,
    #[serde(default = "default_shuffle_mode_wire")]
    pub shuffle_mode: String,
    #[serde(default)]
    pub recommendation_mode: RecommendationMode,
    #[serde(default = "default_true")]
    pub auto_play_enabled: bool,
    #[serde(default = "default_session_kind_wire")]
    pub session_kind: String,
    #[serde(default)]
    pub session_seed_label: Option<String>,
    #[serde(default)]
    pub completed: bool,
    #[serde(default)]
    pub updated_at_epoch_ms: u64,
}

fn default_session_schema_version() -> u32 {
    1
}

fn default_shuffle_mode_wire() -> String {
    "off".to_string()
}

fn default_session_kind_wire() -> String {
    "standard".to_string()
}

fn default_true() -> bool {
    true
}

impl SavedPlaybackSession {
    pub const COMPLETED_END_THRESHOLD_MS: u64 = 1_500;

    /// Normalizes a persisted session for cold-restart restoration:
    /// - Completed sessions (or position within 1.5s of end) advance to the next waiting entry
    ///   at 0ms or return None rather than resuming at the final millisecond.
    /// - Live streams always reset position_ms to 0 (open current live stream).
    /// - Guarantees unique queue_entry_ids across all restored entries (keeping duplicate manual tracks distinct).
    pub fn prepare_restore_paused(mut self) -> Option<Self> {
        let mut used_ids = std::collections::HashSet::new();
        for (i, entry) in self.queue_entries.iter_mut().enumerate() {
            if entry.queue_entry_id.trim().is_empty() || !used_ids.insert(entry.queue_entry_id.clone())
            {
                let mut n = i + 1;
                let mut cand = format!("qe-restored-{n}");
                while !used_ids.insert(cand.clone()) {
                    n += 1;
                    cand = format!("qe-restored-{n}");
                }
                entry.queue_entry_id = cand;
            }
        }

        let effective_dur = if self.duration_ms > 0 {
            self.duration_ms
        } else {
            self.current_track.duration_ms.unwrap_or(0)
        };
        let at_end = !self.current_track.is_live
            && (self.completed
                || (effective_dur > 5_000
                    && self.position_ms
                        >= effective_dur.saturating_sub(Self::COMPLETED_END_THRESHOLD_MS)));

        if at_end {
            if !self.queue_entries.is_empty() {
                let next = self.queue_entries.remove(0);
                self.duration_ms = next.track.duration_ms.unwrap_or(0);
                self.current_track = next.track;
                self.position_ms = 0;
                self.completed = false;
            } else {
                return None;
            }
        }

        if self.current_track.is_live {
            self.position_ms = 0;
        } else if effective_dur > Self::COMPLETED_END_THRESHOLD_MS {
            self.position_ms = self
                .position_ms
                .min(effective_dur.saturating_sub(Self::COMPLETED_END_THRESHOLD_MS));
        }
        Some(self)
    }
}
