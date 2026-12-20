pub mod audio_engine;
pub mod downloader;
pub mod models;
pub mod online_search;
pub mod recall;
pub mod recommendations;
pub mod storage;

pub use audio_engine::{
    analyze_local_audio_features, compute_normalization_gain, inspect_audio_format,
    mix_two_wav_files_and_measure, plan_crossfade_transition, AudioFormatInfo,
    CrossfadeMeasurement, CrossfadeMode, CrossfadeTransitionPlan, NativeAudioController,
    NormalizationDecision, NormalizationSource, AUDIO_FEATURE_ALGO_VERSION,
};
pub use downloader::DownloadManager;
pub use models::*;
pub use online_search::OnlineSearchService;
pub use recall::{
    aggregate_recall, deduplicate_handoff_sessions, is_valid_recall_play, map_known_genre_label,
    RecallArtistStat, RecallGenreStat, RecallSessionRow, RecallSummary, RecallTrackReplayStat,
    RecallWindow,
};
pub use recommendations::{CatalogAndRecsService, CatalogDetail, RecommendationSeed};
pub use storage::{
    is_unsafe_or_private_backup_url, sanitize_track_for_backup, BackupPlaylist, BackupPreferences,
    EnwaveStore, LibraryBackupV1, LibraryImportSummary, LIBRARY_BACKUP_SCHEMA_VERSION,
};
