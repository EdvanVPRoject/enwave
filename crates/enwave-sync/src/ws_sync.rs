use enwave_core::online_search::{compute_work_key, extract_primary_artist};
use enwave_core::{
    DeviceInfo, DeviceKind, DownloadProgressEvent, EqSettings, PendingHandoff, QueueEntry,
    QueueOrigin, RecommendationMode, RepeatMode, SavedPlaybackSession, ShuffleMode, SyncState,
    TrackItem, TrackSource,
};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};
use tokio::sync::{broadcast, RwLock};

static QUEUE_ENTRY_SEQ: AtomicU64 = AtomicU64::new(1);

/// Strips private device-local filesystem paths before placing a track on cross-device sync wire.
/// Target devices resolve audio independently via recording identity (id, workKey, sourceId, downloadUrl).
pub fn sanitize_track_for_wire(mut track: TrackItem) -> TrackItem {
    let raw = track.stream_url.trim();
    let is_local_fs = raw.starts_with("file://")
        || raw.starts_with("content://")
        || raw.starts_with('/')
        || (raw.len() >= 3 && raw.as_bytes()[1] == b':' && (raw.as_bytes()[2] == b'\\' || raw.as_bytes()[2] == b'/'));
    if is_local_fs && !raw.starts_with("/api/") {
        if let Some(http_url) = track
            .download_url
            .as_deref()
            .filter(|u| u.starts_with("http://") || u.starts_with("https://"))
            .map(|u| u.to_string())
        {
            track.stream_url = http_url;
            if track.source == TrackSource::Offline {
                track.source = if track.id.starts_with("archive:") {
                    TrackSource::ArchiveFlac
                } else {
                    TrackSource::Audius
                };
            }
        } else {
            track.stream_url.clear();
        }
    }
    track
}

fn make_queue_entry(track: TrackItem, origin: QueueOrigin, reason: Option<String>) -> QueueEntry {
    let seq = QUEUE_ENTRY_SEQ.fetch_add(1, Ordering::Relaxed);
    QueueEntry {
        queue_entry_id: format!("qe-{seq}"),
        track: sanitize_track_for_wire(track),
        origin,
        reason,
    }
}

fn sync_flat_queue(state: &mut SyncState) {
    state.queue = state
        .queue_entries
        .iter()
        .map(|e| e.track.clone())
        .collect();
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionContext {
    #[serde(default)]
    pub kind: String,
    pub seed: Option<String>,
    pub mode: Option<RecommendationMode>,
}

fn set_context(state: &mut SyncState, context: SessionContext) {
    state.session_kind = match context.kind.as_str() {
        "wave" | "track_radio" | "artist_radio" => context.kind,
        _ => "standard".into(),
    };
    state.session_seed_label = if state.session_kind == "standard" { None } else { context.seed };
    if let Some(mode) = context.mode {
        state.recommendation_mode = mode;
    }
}

// Keep the media position and its time anchor together on every room update.
fn position_at(state: &SyncState, now_ms: u64) -> u64 {
    let Some(track) = &state.current_track else { return state.position_ms };
    if track.is_live { return 0; }
    if !state.is_playing || state.updated_at_epoch_ms == 0 { return state.position_ms; }
    let elapsed = now_ms.saturating_sub(state.updated_at_epoch_ms);
    let limit = track.duration_ms.filter(|d| *d > 0).unwrap_or(u64::MAX);
    state.position_ms.saturating_add(elapsed).min(limit)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", content = "payload", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ServerWsEvent {
    StateSync(SyncState),
    DownloadProgress(DownloadProgressEvent),
    StreamInfo {
        #[serde(rename = "trackId")]
        track_id: String,
        codec: Option<String>,
        #[serde(rename = "bitrateKbps")]
        bitrate_kbps: Option<u32>,
        #[serde(rename = "totalBytes")]
        total_bytes: Option<u64>,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", content = "payload", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ClientWsCommand {
    RegisterDevice {
        #[serde(rename = "deviceId")]
        device_id: String,
        name: String,
        kind: DeviceKind,
    },
    SetSessionContext(SessionContext),
    PlayTrack {
        track: TrackItem,
        #[serde(default)]
        context: SessionContext,
        #[serde(default, rename = "positionMs")]
        position_ms: u64,
        #[serde(default)]
        origin: Option<QueueOrigin>,
        #[serde(rename = "deviceId")]
        device_id: Option<String>,
    },
    TogglePlay {
        #[serde(rename = "isPlaying")]
        is_playing: bool,
        #[serde(rename = "positionMs")]
        position_ms: u64,
    },
    Seek {
        #[serde(rename = "positionMs")]
        position_ms: u64,
    },
    SetVolume {
        volume: f32,
    },
    AddToQueue {
        track: TrackItem,
    },
    PlayNext {
        track: TrackItem,
    },
    RemoveFromQueue {
        index: usize,
    },
    RemoveQueueEntry {
        #[serde(rename = "queueEntryId")]
        queue_entry_id: String,
    },
    ClearQueue,
    ClearAutoPlay,
    NextTrack,
    CrossfadeNext {
        #[serde(rename = "trackId")]
        track_id: String,
        #[serde(rename = "positionMs")]
        position_ms: u64,
    },
    PrevTrack {
        #[serde(rename = "positionMs", default)]
        position_ms: u64,
    },
    SetShuffle {
        enabled: bool,
    },
    SetShuffleMode {
        mode: ShuffleMode,
    },
    SetRepeat {
        mode: RepeatMode,
    },
    PlayPlaylist {
        tracks: Vec<TrackItem>,
        #[serde(rename = "startIndex", default)]
        start_index: usize,
        #[serde(rename = "deviceId")]
        device_id: Option<String>,
    },
    HandoffDevice {
        #[serde(rename = "targetDeviceId")]
        target_device_id: String,
        #[serde(rename = "positionMs")]
        position_ms: u64,
        #[serde(rename = "expectedStateSeq", default)]
        expected_state_seq: Option<u64>,
        #[serde(rename = "sessionKind", default)]
        session_kind: Option<String>,
        #[serde(rename = "sessionSeedLabel", default)]
        session_seed_label: Option<String>,
        #[serde(rename = "recommendationMode", default)]
        recommendation_mode: Option<RecommendationMode>,
    },
    PrepareHandoff {
        #[serde(default)]
        context: Option<SessionContext>,
        #[serde(default, rename = "manualQueue")]
        manual_queue: Option<Vec<QueueEntry>>,
        #[serde(rename = "handoffId")]
        handoff_id: String,
        #[serde(rename = "targetDeviceId")]
        target_device_id: String,
        #[serde(rename = "positionMs")]
        position_ms: u64,
        #[serde(rename = "expectedStateSeq", default)]
        expected_state_seq: Option<u64>,
    },
    CommitHandoff {
        #[serde(rename = "handoffId")]
        handoff_id: String,
        #[serde(rename = "targetDeviceId")]
        target_device_id: String,
        #[serde(rename = "positionMs")]
        position_ms: u64,
    },
    AbortHandoff {
        #[serde(rename = "handoffId")]
        handoff_id: String,
        reason: String,
    },
    SetEq {
        #[serde(rename = "presetName")]
        preset_name: String,
        #[serde(rename = "bandsDb")]
        bands_db: [f32; 10],
    },
}

pub fn now_epoch_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

#[derive(Clone)]
pub struct SyncRoom {
    state: Arc<RwLock<SyncState>>,
    tx: broadcast::Sender<ServerWsEvent>,
}

impl Default for SyncRoom {
    fn default() -> Self {
        Self::new()
    }
}

impl SyncRoom {
    pub fn new() -> Self {
        Self::new_with_restored_session(None)
    }

    pub fn new_with_restored_session(restored: Option<SavedPlaybackSession>) -> Self {
        let (tx, _) = broadcast::channel(128);
        let mut init_state = SyncState::default();
        init_state.session_id = format!("room-{}", now_epoch_ms());
        if let Some(plan) = restored.and_then(|s| s.prepare_restore_paused()) {
            init_state.current_track = Some(plan.current_track);
            init_state.is_playing = false; // A2: ALWAYS paused after cold restart
            init_state.position_ms = plan.position_ms;
            init_state.updated_at_epoch_ms = plan.updated_at_epoch_ms;
            init_state.session_kind = plan.session_kind;
            init_state.session_seed_label = plan.session_seed_label;
            init_state.recommendation_mode = plan.recommendation_mode;
            init_state.repeat_mode = plan.repeat_mode;
            let sm = ShuffleMode::from_wire(&plan.shuffle_mode);
            init_state.shuffle_mode = if sm == ShuffleMode::Off && plan.shuffle {
                ShuffleMode::Standard
            } else {
                sm
            };
            init_state.shuffle = init_state.shuffle_mode != ShuffleMode::Off;
            init_state.original_collection_order = plan
                .queue_entries
                .iter()
                .filter(|e| e.origin == QueueOrigin::Collection)
                .map(|e| e.queue_entry_id.clone())
                .collect();
            init_state.queue_entries = plan.queue_entries;
            sync_flat_queue(&mut init_state);
        }
        Self {
            state: Arc::new(RwLock::new(init_state)),
            tx,
        }
    }

    pub async fn snapshot_saved_session(
        &self,
        recommendation_mode: RecommendationMode,
        completed: bool,
    ) -> Option<SavedPlaybackSession> {
        let st = self.state.read().await;
        let cur = st.current_track.clone()?;
        let dur = cur.duration_ms.unwrap_or(0);
        let now = now_epoch_ms();
        Some(SavedPlaybackSession {
            schema_version: 1,
            current_track: cur,
            position_ms: position_at(&st, now),
            duration_ms: dur,
            queue_entries: st.queue_entries.clone(),
            repeat_mode: st.repeat_mode,
            shuffle: st.shuffle,
            shuffle_mode: st.shuffle_mode.as_wire().to_string(),
            recommendation_mode,
            auto_play_enabled: true,
            session_kind: st.session_kind.clone(),
            session_seed_label: st.session_seed_label.clone(),
            completed,
            updated_at_epoch_ms: now,
        })
    }

    pub fn subscribe(&self) -> broadcast::Receiver<ServerWsEvent> {
        self.tx.subscribe()
    }

    pub async fn report_stream_info(&self, url: &str, codec: Option<String>, bitrate_kbps: Option<u32>, total_bytes: Option<u64>) {
        let st = self.state.read().await;
        if let Some(track) = st.current_track.as_ref().filter(|t| t.stream_url == url) {
            let _ = self.tx.send(ServerWsEvent::StreamInfo {
                track_id: track.id.clone(), codec, bitrate_kbps,
                total_bytes: if track.is_live { None } else { total_bytes },
            });
        }
    }

    pub fn broadcast_download_progress(&self, ev: DownloadProgressEvent) {
        let _ = self.tx.send(ServerWsEvent::DownloadProgress(ev));
    }

    pub async fn get_state(&self) -> SyncState {
        self.state.read().await.clone()
    }

    pub async fn apply_command(&self, cmd: ClientWsCommand) -> SyncState {
        let mut st = self.state.write().await;
        apply_command_mut(&mut st, cmd, now_epoch_ms());
        let snapshot = st.clone();
        drop(st);
        let _ = self.tx.send(ServerWsEvent::StateSync(snapshot.clone()));
        snapshot
    }

    pub async fn unregister_device(&self, device_id: &str) {
        let mut st = self.state.write().await;
        let now = now_epoch_ms();
        st.position_ms = position_at(&st, now);
        st.devices.retain(|d| d.id != device_id);
        if st.pending_handoff.as_ref().is_some_and(|p| p.target_device_id == device_id) {
            st.pending_handoff = None;
            st.handoff_status_message = Some("Perangkat tujuan terputus.".into());
        }
        if st.active_output_device_id.as_deref() == Some(device_id) {
            st.is_playing = false;
            st.active_output_device_id = st.devices.first().map(|d| d.id.clone());
            st.pending_handoff = None;
        }
        st.updated_at_epoch_ms = now;
        st.state_seq = st.state_seq.saturating_add(1);
        let snapshot = st.clone();
        drop(st);
        let _ = self.tx.send(ServerWsEvent::StateSync(snapshot));
    }
}

fn push_history(state: &mut SyncState, track: TrackItem) {
    if state.history_stack.last().map(|t| t.id.as_str()) != Some(track.id.as_str()) {
        state.history_stack.push(track);
        if state.history_stack.len() > 50 {
            let excess = state.history_stack.len() - 50;
            state.history_stack.drain(0..excess);
        }
    }
}

pub fn apply_command_mut(state: &mut SyncState, cmd: ClientWsCommand, now_ms: u64) {
    let advanced = position_at(state, now_ms);
    let mut update_clock = true;
    let mut started = false;
    if matches!(&cmd, ClientWsCommand::PlayTrack { .. } | ClientWsCommand::PlayPlaylist { .. }
        | ClientWsCommand::NextTrack | ClientWsCommand::PrevTrack { .. }
        | ClientWsCommand::Seek { .. } | ClientWsCommand::TogglePlay { .. }) {
        state.pending_handoff = None;
        state.handoff_status_message = None;
        update_clock = false;
    }
    match cmd {
        ClientWsCommand::SetSessionContext(context) => set_context(state, context),
        ClientWsCommand::RegisterDevice {
            device_id,
            name,
            kind,
        } => {
            if let Some(existing) = state.devices.iter_mut().find(|d| d.id == device_id) {
                existing.name = name;
                existing.kind = kind;
                existing.last_seen_epoch_ms = now_ms;
            } else {
                state.devices.push(DeviceInfo {
                    id: device_id.clone(),
                    name,
                    kind,
                    last_seen_epoch_ms: now_ms,
                });
            }
            if state.active_output_device_id.is_none() {
                state.active_output_device_id = Some(device_id);
            }
        }
        ClientWsCommand::PlayTrack { track, device_id, context, position_ms, origin } => {
            set_context(state, context);
            state.current_origin = origin.unwrap_or(QueueOrigin::Manual);
            started = true;
            if let Some(prev) = state.current_track.take() {
                if prev.id != track.id {
                    push_history(state, prev);
                }
            }
            // A1: Keep waiting manual entries, discard old collection/autoplay context
            state
                .queue_entries
                .retain(|e| e.origin == QueueOrigin::Manual);
            sync_flat_queue(state);
            state.queue_generation = state.queue_generation.saturating_add(1);
            state.current_track = Some(sanitize_track_for_wire(track));
            state.is_playing = true;
            state.position_ms = position_ms;
            if let Some(did) = device_id {
                state.active_output_device_id = Some(did);
            }
        }
        ClientWsCommand::PlayPlaylist {
            tracks,
            start_index,
            device_id,
        } => {
            if !tracks.is_empty() {
                started = true;
                state.current_origin = QueueOrigin::Collection;
                set_context(state, SessionContext::default());
                let idx = start_index.min(tracks.len() - 1);
                if let Some(prev) = state.current_track.take() {
                    push_history(state, prev);
                }
                let preserved_manual: Vec<QueueEntry> = state
                    .queue_entries
                    .iter()
                    .filter(|e| e.origin == QueueOrigin::Manual)
                    .cloned()
                    .collect();
                let chosen = tracks[idx].clone();
                let collection_entries: Vec<QueueEntry> = tracks
                    .into_iter()
                    .enumerate()
                    .filter(|(i, _)| *i != idx)
                    .map(|(_, t)| make_queue_entry(t, QueueOrigin::Collection, None))
                    .collect();
                state.original_collection_order = collection_entries
                    .iter()
                    .map(|e| e.queue_entry_id.clone())
                    .collect();
                let anchor_track = preserved_manual.last().map(|e| &e.track).unwrap_or(&chosen);
                let ordered_collection = reorder_collection_entries(
                    collection_entries,
                    state.shuffle_mode,
                    &state.original_collection_order,
                    Some(anchor_track),
                    now_ms,
                );
                let mut entries = preserved_manual;
                entries.extend(ordered_collection);
                state.current_track = Some(chosen);
                state.queue_entries = entries;
                sync_flat_queue(state);
                state.queue_generation = state.queue_generation.saturating_add(1);
                state.is_playing = true;
                state.position_ms = 0;
                if let Some(did) = device_id {
                    state.active_output_device_id = Some(did);
                }
            }
        }
        ClientWsCommand::TogglePlay {
            is_playing,
            position_ms,
        } => {
            state.is_playing = is_playing;
            state.position_ms = position_ms;
        }
        ClientWsCommand::Seek { position_ms } => {
            state.position_ms = position_ms;
        }
        ClientWsCommand::SetVolume { volume } => {
            state.volume = volume.clamp(0.0, 1.0);
        }
        ClientWsCommand::AddToQueue { track } => {
            let mut insert_idx = 0;
            while insert_idx < state.queue_entries.len()
                && state.queue_entries[insert_idx].origin == QueueOrigin::Manual
            {
                insert_idx += 1;
            }
            state
                .queue_entries
                .insert(insert_idx, make_queue_entry(track, QueueOrigin::Manual, None));
            sync_flat_queue(state);
        }
        ClientWsCommand::PlayNext { track } => {
            state
                .queue_entries
                .insert(0, make_queue_entry(track, QueueOrigin::Manual, None));
            sync_flat_queue(state);
        }
        ClientWsCommand::RemoveFromQueue { index } => {
            if index < state.queue_entries.len() {
                state.queue_entries.remove(index);
                sync_flat_queue(state);
            }
        }
        ClientWsCommand::RemoveQueueEntry { queue_entry_id } => {
            if let Some(pos) = state
                .queue_entries
                .iter()
                .position(|e| e.queue_entry_id == queue_entry_id)
            {
                state.queue_entries.remove(pos);
                sync_flat_queue(state);
            }
        }
        ClientWsCommand::ClearQueue => {
            state.queue_entries.clear();
            sync_flat_queue(state);
            state.queue_generation = state.queue_generation.saturating_add(1);
        }
        ClientWsCommand::ClearAutoPlay => {
            state
                .queue_entries
                .retain(|e| e.origin != QueueOrigin::Autoplay);
            sync_flat_queue(state);
            state.queue_generation = state.queue_generation.saturating_add(1);
        }
        ClientWsCommand::SetShuffle { enabled } => {
            let mode = if enabled {
                ShuffleMode::Standard
            } else {
                ShuffleMode::Off
            };
            apply_shuffle_mode_mut(state, mode, now_ms);
        }
        ClientWsCommand::SetShuffleMode { mode } => {
            apply_shuffle_mode_mut(state, mode, now_ms);
        }
        ClientWsCommand::SetRepeat { mode } => {
            state.repeat_mode = mode;
        }
        ClientWsCommand::CrossfadeNext { track_id, position_ms } => {
            if state.repeat_mode == RepeatMode::One
                || !state.queue_entries.first().is_some_and(|e| e.track.id == track_id) {
                return;
            }
            apply_command_mut(state, ClientWsCommand::NextTrack, now_ms);
            state.position_ms = position_ms;
            return;
        }
        ClientWsCommand::NextTrack => {
            started = !state.queue_entries.is_empty() || state.repeat_mode != RepeatMode::Off;
            if state.repeat_mode == RepeatMode::One && state.current_track.is_some() {
                state.position_ms = 0;
                state.is_playing = true;
            } else if !state.queue_entries.is_empty() {
                let prev = state.current_track.take();
                let next_entry = state.queue_entries.remove(0);
                if let Some(p) = prev {
                    push_history(state, p.clone());
                    if state.repeat_mode == RepeatMode::All {
                        let readded = make_queue_entry(p, QueueOrigin::Collection, None);
                        state
                            .original_collection_order
                            .push(readded.queue_entry_id.clone());
                        state.queue_entries.push(readded);
                    }
                }
                sync_flat_queue(state);
                state.current_origin = next_entry.origin;
                state.current_track = Some(next_entry.track);
                state.position_ms = 0;
                state.is_playing = true;
            } else if state.repeat_mode == RepeatMode::All && state.current_track.is_some() {
                state.position_ms = 0;
                state.is_playing = true;
            } else {
                state.is_playing = false;
                state.position_ms = 0;
            }
        }
        ClientWsCommand::PrevTrack { position_ms } => {
            if position_ms > 3500 {
                state.position_ms = 0;
            } else if let Some(prev) = state.history_stack.pop() {
                started = true;
                state.current_origin = QueueOrigin::Manual;
                if let Some(curr) = state.current_track.take() {
                    state
                        .queue_entries
                        .insert(0, make_queue_entry(curr, QueueOrigin::Manual, None));
                    sync_flat_queue(state);
                }
                state.current_track = Some(prev);
                state.position_ms = 0;
                state.is_playing = true;
            } else {
                state.position_ms = 0;
            }
        }
        ClientWsCommand::HandoffDevice {
            target_device_id,
            position_ms,
            expected_state_seq,
            session_kind,
            session_seed_label,
            recommendation_mode,
        } => {
            // Reject stale/late handoff message older than current state_seq
            if let Some(exp) = expected_state_seq {
                if exp < state.state_seq {
                    return;
                }
            }
            if let Some(t) = state.current_track.take() {
                state.current_track = Some(sanitize_track_for_wire(t));
            }
            update_clock = false;
            state.active_output_device_id = Some(target_device_id);
            state.position_ms = position_ms;
            if let Some(sk) = session_kind.filter(|s| !s.trim().is_empty()) {
                state.session_kind = sk;
            }
            if session_seed_label.is_some() {
                state.session_seed_label = session_seed_label;
            }
            if let Some(rm) = recommendation_mode {
                state.recommendation_mode = rm;
            }
            state.pending_handoff = None;
            state.handoff_status_message = None;
        }
        ClientWsCommand::PrepareHandoff {
            context,
            manual_queue,
            handoff_id,
            target_device_id,
            position_ms,
            expected_state_seq,
        } => {
            if let Some(exp) = expected_state_seq {
                if exp < state.state_seq {
                    return;
                }
            }
            if let Some(t) = state.current_track.take() {
                state.current_track = Some(sanitize_track_for_wire(t));
            }
            if state.current_track.is_none() || state.pending_handoff.is_some() ||
                state.active_output_device_id.as_deref() == Some(target_device_id.as_str()) ||
                (!state.devices.is_empty() && !state.devices.iter().any(|d| d.id == target_device_id)) {
                return;
            }
            if let Some(ctx) = context { set_context(state, ctx); }
            if let Some(entries) = manual_queue {
                let mut manual: Vec<_> = entries.into_iter().filter(|e| e.origin == QueueOrigin::Manual)
                    .map(|mut entry| {
                        entry.track = sanitize_track_for_wire(entry.track);
                        entry
                    }).collect();
                manual.extend(state.queue_entries.drain(..).filter(|e| e.origin != QueueOrigin::Manual));
                state.queue_entries = manual;
                sync_flat_queue(state);
            }
            update_clock = false;
            // Prepare target BEFORE releasing origin: active_output_device_id stays on origin until CommitHandoff!
            state.position_ms = position_ms;
            state.pending_handoff = Some(PendingHandoff {
                handoff_id,
                from_device_id: state.active_output_device_id.clone(),
                target_device_id,
                position_ms,
                was_playing: state.is_playing,
                requested_at_ms: now_ms,
            });
            state.handoff_status_message = Some("Menyiapkan perangkat tujuan…".to_string());
        }
        ClientWsCommand::CommitHandoff {
            handoff_id,
            target_device_id,
            position_ms,
        } => {
            let matches = state
                .pending_handoff
                .as_ref()
                .map(|p| p.handoff_id == handoff_id && p.target_device_id == target_device_id)
                .unwrap_or(false);
            if !matches {
                return;
            }
            let was_playing = state
                .pending_handoff
                .as_ref()
                .map(|p| p.was_playing)
                .unwrap_or(state.is_playing);
            state.active_output_device_id = Some(target_device_id);
            update_clock = false;
            state.position_ms = if was_playing { advanced } else { position_ms };
            state.is_playing = was_playing;
            state.pending_handoff = None;
            state.handoff_status_message = None;
        }
        ClientWsCommand::AbortHandoff { handoff_id, reason } => {
            let Some(pending) = state.pending_handoff.as_ref() else {
                return;
            };
            if pending.handoff_id != handoff_id {
                return;
            }
            // Restore/keep origin output active so strictly ONE output remains active
            state.active_output_device_id = pending.from_device_id.clone();
            state.is_playing = pending.was_playing;
            state.pending_handoff = None;
            state.handoff_status_message = Some(format!(
                "Gagal memindahkan pemutaran: {}. Pemutaran tetap di perangkat asal.",
                reason.trim()
            ));
        }
        ClientWsCommand::SetEq {
            preset_name,
            bands_db,
        } => {
            state.eq = EqSettings {
                preset_name,
                bands_db,
            };
        }
    }
    if started {
        state.playback_revision = state.playback_revision.saturating_add(1);
    }
    if update_clock { state.position_ms = advanced; }
    state.state_seq = state.state_seq.saturating_add(1);
    state.updated_at_epoch_ms = now_ms;
}

fn lcg_shuffle<T>(items: &mut [T], seed_init: u64) {
    let mut seed = seed_init ^ 0x9e37_79b9_7f4a_7c15;
    for i in (1..items.len()).rev() {
        seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
        let j = (seed as usize) % (i + 1);
        items.swap(i, j);
    }
}

fn track_work_key(t: &TrackItem) -> String {
    t.work_key
        .as_deref()
        .filter(|s| !s.trim().is_empty())
        .map(|s| s.to_string())
        .unwrap_or_else(|| compute_work_key(&t.title, &t.artist))
}

pub fn smart_shuffle_entries(
    mut entries: Vec<QueueEntry>,
    prev_artist_norm: Option<&str>,
    prev_work_key: Option<&str>,
    seed: u64,
) -> Vec<QueueEntry> {
    if entries.len() <= 1 {
        return entries;
    }
    lcg_shuffle(&mut entries, seed);
    let mut artist_counts: HashMap<String, usize> = HashMap::new();
    let mut entry_artists: HashMap<String, String> = HashMap::new();
    let mut entry_works: HashMap<String, String> = HashMap::new();
    for e in &entries {
        let a = extract_primary_artist(&e.track.artist);
        let w = track_work_key(&e.track);
        *artist_counts.entry(a.clone()).or_insert(0) += 1;
        entry_artists.insert(e.queue_entry_id.clone(), a);
        entry_works.insert(e.queue_entry_id.clone(), w);
    }

    let mut result = Vec::with_capacity(entries.len());
    let mut last_artist = prev_artist_norm.unwrap_or("").to_string();
    let mut last_work = prev_work_key.unwrap_or("").to_string();

    while !entries.is_empty() {
        let mut best_idx = 0usize;
        let mut best_tier = 0u8;
        let mut best_count = 0usize;

        for (i, cand) in entries.iter().enumerate() {
            let a = entry_artists
                .get(&cand.queue_entry_id)
                .map(|s| s.as_str())
                .unwrap_or("");
            let w = entry_works
                .get(&cand.queue_entry_id)
                .map(|s| s.as_str())
                .unwrap_or("");
            let diff_artist = last_artist.is_empty() || a.is_empty() || a != last_artist;
            let diff_work = last_work.is_empty() || w.is_empty() || w != last_work;
            let tier = match (diff_artist, diff_work) {
                (true, true) => 4,
                (true, false) => 3,
                (false, true) => 2,
                (false, false) => 1,
            };
            let count = artist_counts.get(a).copied().unwrap_or(1);
            if tier > best_tier || (tier == best_tier && count > best_count) {
                best_tier = tier;
                best_count = count;
                best_idx = i;
            }
        }

        let chosen = entries.remove(best_idx);
        let chosen_artist = entry_artists
            .get(&chosen.queue_entry_id)
            .cloned()
            .unwrap_or_default();
        let chosen_work = entry_works
            .get(&chosen.queue_entry_id)
            .cloned()
            .unwrap_or_default();
        if let Some(c) = artist_counts.get_mut(&chosen_artist) {
            *c = c.saturating_sub(1);
        }
        last_artist = chosen_artist;
        last_work = chosen_work;
        result.push(chosen);
    }

    result
}

pub fn has_verified_audio_features(track: &TrackItem) -> bool {
    let Some(f) = track.audio_features.as_ref() else {
        return false;
    };
    let Some(bpm) = f.tempo_bpm else {
        return false;
    };
    let Some(energy) = f.energy else {
        return false;
    };
    let src_ok = f
        .source
        .as_deref()
        .map(|s| {
            let low = s.trim().to_lowercase();
            !low.is_empty() && !low.contains("guess") && !low.contains("title")
        })
        .unwrap_or(false);
    src_ok && bpm.is_finite() && (40.0..=240.0).contains(&bpm) && energy.is_finite() && (0.0..=1.0).contains(&energy)
}

pub fn is_flow_available_for(entries: &[QueueEntry]) -> bool {
    if entries.len() < 3 {
        return false;
    }
    let verified = entries.iter().filter(|e| has_verified_audio_features(&e.track)).count();
    verified >= 3 && (verified as f64 / entries.len() as f64) >= 0.60
}

pub fn flow_order_entries(
    entries: Vec<QueueEntry>,
    anchor: Option<&TrackItem>,
    prev_artist_norm: Option<&str>,
    prev_work_key: Option<&str>,
    seed: u64,
) -> (Vec<QueueEntry>, bool) {
    if entries.len() <= 1 || !is_flow_available_for(&entries) {
        return (smart_shuffle_entries(entries, prev_artist_norm, prev_work_key, seed), false);
    }

    let mut verified: Vec<QueueEntry> = Vec::new();
    let mut unverified: Vec<QueueEntry> = Vec::new();
    for e in entries {
        if has_verified_audio_features(&e.track) {
            verified.push(e);
        } else {
            unverified.push(e);
        }
    }

    let mut result: Vec<QueueEntry> = Vec::with_capacity(verified.len() + unverified.len());
    let mut cur_bpm: f64;
    let mut cur_energy: f64;
    let mut last_artist = prev_artist_norm.unwrap_or("").to_string();

    if let Some(a) = anchor.filter(|t| has_verified_audio_features(t)) {
        let f = a.audio_features.as_ref().unwrap();
        cur_bpm = f.tempo_bpm.unwrap();
        cur_energy = f.energy.unwrap();
    } else {
        // Start from the track with the lowest verified tempo for a smooth ascending journey
        verified.sort_by(|a, b| {
            let ba = a.track.audio_features.as_ref().and_then(|f| f.tempo_bpm).unwrap_or(120.0);
            let bb = b.track.audio_features.as_ref().and_then(|f| f.tempo_bpm).unwrap_or(120.0);
            ba.partial_cmp(&bb).unwrap_or(std::cmp::Ordering::Equal)
        });
        let first = verified.remove(0);
        let f = first.track.audio_features.as_ref().unwrap();
        cur_bpm = f.tempo_bpm.unwrap();
        cur_energy = f.energy.unwrap();
        last_artist = extract_primary_artist(&first.track.artist);
        result.push(first);
    }

    while !verified.is_empty() {
        let mut best_idx = 0usize;
        let mut best_cost = f64::INFINITY;
        for (idx, cand) in verified.iter().enumerate() {
            let f = cand.track.audio_features.as_ref().unwrap();
            let bpm = f.tempo_bpm.unwrap();
            let energy = f.energy.unwrap();
            let cand_artist = extract_primary_artist(&cand.track.artist);
            let artist_penalty = if !last_artist.is_empty() && cand_artist == last_artist {
                0.22
            } else {
                0.0
            };
            let cost = 0.65 * ((bpm - cur_bpm).abs() / 60.0)
                + 0.35 * (energy - cur_energy).abs()
                + artist_penalty;
            if cost < best_cost {
                best_cost = cost;
                best_idx = idx;
            }
        }
        let chosen = verified.remove(best_idx);
        let f = chosen.track.audio_features.as_ref().unwrap();
        cur_bpm = f.tempo_bpm.unwrap();
        cur_energy = f.energy.unwrap();
        last_artist = extract_primary_artist(&chosen.track.artist);
        result.push(chosen);
    }

    if !unverified.is_empty() {
        let last_wk = result.last().map(|e| track_work_key(&e.track));
        let tail = smart_shuffle_entries(
            unverified,
            if last_artist.is_empty() { None } else { Some(last_artist.as_str()) },
            last_wk.as_deref(),
            seed,
        );
        result.extend(tail);
    }

    (result, true)
}

fn reorder_collection_entries(
    mut entries: Vec<QueueEntry>,
    mode: ShuffleMode,
    original_order: &[String],
    anchor: Option<&TrackItem>,
    seed: u64,
) -> Vec<QueueEntry> {
    if entries.len() <= 1 {
        return entries;
    }
    match mode {
        ShuffleMode::Off => {
            if original_order.is_empty() {
                return entries;
            }
            let pos_map: HashMap<&str, usize> = original_order
                .iter()
                .enumerate()
                .map(|(i, id)| (id.as_str(), i))
                .collect();
            let mut indexed: Vec<(usize, QueueEntry)> = entries.into_iter().enumerate().collect();
            indexed.sort_by_key(|(orig_i, e)| {
                (
                    pos_map
                        .get(e.queue_entry_id.as_str())
                        .copied()
                        .unwrap_or(usize::MAX),
                    *orig_i,
                )
            });
            indexed.into_iter().map(|(_, e)| e).collect()
        }
        ShuffleMode::Standard => {
            lcg_shuffle(&mut entries, seed);
            entries
        }
        ShuffleMode::Smart => {
            let prev_artist = anchor.map(|t| extract_primary_artist(&t.artist));
            let prev_work = anchor.map(track_work_key);
            smart_shuffle_entries(
                entries,
                prev_artist.as_deref(),
                prev_work.as_deref(),
                seed,
            )
        }
        ShuffleMode::Flow => {
            let prev_artist = anchor.map(|t| extract_primary_artist(&t.artist));
            let prev_work = anchor.map(track_work_key);
            let (ordered, _used_flow) = flow_order_entries(
                entries,
                anchor,
                prev_artist.as_deref(),
                prev_work.as_deref(),
                seed,
            );
            ordered
        }
    }
}

fn apply_shuffle_mode_mut(state: &mut SyncState, mode: ShuffleMode, seed: u64) {
    let prev_mode = state.shuffle_mode;
    if mode == prev_mode {
        state.shuffle = mode != ShuffleMode::Off;
        return;
    }

    let mut manual = Vec::new();
    let mut collection = Vec::new();
    let mut autoplay = Vec::new();
    for e in state.queue_entries.drain(..) {
        match e.origin {
            QueueOrigin::Manual => manual.push(e),
            QueueOrigin::Collection => collection.push(e),
            QueueOrigin::Autoplay => autoplay.push(e),
        }
    }

    if prev_mode == ShuffleMode::Off && !collection.is_empty() {
        if state.original_collection_order.is_empty() {
            state.original_collection_order = collection
                .iter()
                .map(|e| e.queue_entry_id.clone())
                .collect();
        } else {
            let existing: std::collections::HashSet<&str> = state
                .original_collection_order
                .iter()
                .map(|s| s.as_str())
                .collect();
            let missing: Vec<String> = collection
                .iter()
                .filter(|e| !existing.contains(e.queue_entry_id.as_str()))
                .map(|e| e.queue_entry_id.clone())
                .collect();
            state.original_collection_order.extend(missing);
        }
    }

    state.shuffle_mode = mode;
    state.shuffle = mode != ShuffleMode::Off;

    let anchor = manual
        .last()
        .map(|e| &e.track)
        .or(state.current_track.as_ref());
    let ordered_collection = reorder_collection_entries(
        collection,
        mode,
        &state.original_collection_order,
        anchor,
        seed,
    );

    state.queue_entries.extend(manual);
    state.queue_entries.extend(ordered_collection);
    state.queue_entries.extend(autoplay);
    sync_flat_queue(state);
}

#[cfg(test)]
mod tests {
    use super::*;
    use enwave_core::TrackSource;

    fn sample_track(id: &str) -> TrackItem {
        TrackItem {
            id: id.into(),
            source: TrackSource::Audius,
            title: format!("Track {id}"),
            artist: "Tester".into(),
            album: None,
            artwork_url: None,
            stream_url: format!("https://example.com/{id}.mp3"),
            download_url: None,
            can_download: false,
            format_label: "MP3 320k".into(),
            duration_ms: Some(200_000),
            is_live: false,
            file_ext: Some("mp3".into()),
            category: Some("Original".into()),
            release_year: None,
            ..Default::default()
        }
    }

    #[test]
    fn syncs_devices_queue_and_handoff() {
        let mut state = SyncState::default();
        apply_command_mut(
            &mut state,
            ClientWsCommand::RegisterDevice {
                device_id: "pc-1".into(),
                name: "Desktop".into(),
                kind: DeviceKind::Desktop,
            },
            1000,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::RegisterDevice {
                device_id: "phone-1".into(),
                name: "Android".into(),
                kind: DeviceKind::Mobile,
            },
            1100,
        );
        assert_eq!(state.devices.len(), 2);
        assert_eq!(state.active_output_device_id.as_deref(), Some("pc-1"));

        apply_command_mut(
            &mut state,
            ClientWsCommand::PlayTrack {
                context: SessionContext::default(),
                origin: None,
                position_ms: 0,
                track: sample_track("1"),
                device_id: None,
            },
            1200,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::AddToQueue {
                track: sample_track("2"),
            },
            1300,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::HandoffDevice {
                target_device_id: "phone-1".into(),
                position_ms: 42_500,
                expected_state_seq: None,
                session_kind: None,
                session_seed_label: None,
                recommendation_mode: None,
            },
            1400,
        );

        assert_eq!(state.active_output_device_id.as_deref(), Some("phone-1"));
        assert_eq!(state.position_ms, 42_500);
        assert!(state.is_playing);

        apply_command_mut(&mut state, ClientWsCommand::NextTrack, 1500);
        assert_eq!(
            state.current_track.as_ref().map(|t| t.id.as_str()),
            Some("2")
        );
        assert!(state.queue.is_empty());

        // PrevTrack at >3.5s resets to 0; at <3.5s restores previous track from history
        apply_command_mut(
            &mut state,
            ClientWsCommand::PrevTrack { position_ms: 8000 },
            1600,
        );
        assert_eq!(
            state.current_track.as_ref().map(|t| t.id.as_str()),
            Some("2")
        );
        assert_eq!(state.position_ms, 0);

        apply_command_mut(
            &mut state,
            ClientWsCommand::PrevTrack { position_ms: 1000 },
            1700,
        );
        assert_eq!(
            state.current_track.as_ref().map(|t| t.id.as_str()),
            Some("1")
        );
        assert_eq!(state.queue.len(), 1);

        // Repeat One keeps playing same track on NextTrack
        apply_command_mut(
            &mut state,
            ClientWsCommand::SetRepeat {
                mode: RepeatMode::One,
            },
            1800,
        );
        apply_command_mut(&mut state, ClientWsCommand::NextTrack, 1900);
        assert_eq!(
            state.current_track.as_ref().map(|t| t.id.as_str()),
            Some("1")
        );
    }

    #[test]
    fn a1_manual_queue_preserved_on_single_play_and_duplicate_removal() {
        let mut state = SyncState::default();
        // Start with a collection of 3 tracks
        apply_command_mut(
            &mut state,
            ClientWsCommand::PlayPlaylist {
                tracks: vec![sample_track("c1"), sample_track("c2"), sample_track("c3")],
                start_index: 0,
                device_id: None,
            },
            1000,
        );
        // PlayNext M1, AddToQueue M2, AddToQueue M2 again (intentional duplicate)
        apply_command_mut(
            &mut state,
            ClientWsCommand::PlayNext {
                track: sample_track("m1"),
            },
            1100,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::AddToQueue {
                track: sample_track("m2"),
            },
            1200,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::AddToQueue {
                track: sample_track("m2"),
            },
            1300,
        );
        let ids: Vec<&str> = state.queue_entries.iter().map(|e| e.track.id.as_str()).collect();
        assert_eq!(ids, vec!["m1", "m2", "m2", "c2", "c3"]);

        // Remove only the first duplicate m2 by queueEntryId
        let first_m2_entry_id = state.queue_entries[1].queue_entry_id.clone();
        let second_m2_entry_id = state.queue_entries[2].queue_entry_id.clone();
        assert_ne!(first_m2_entry_id, second_m2_entry_id);
        apply_command_mut(
            &mut state,
            ClientWsCommand::RemoveQueueEntry {
                queue_entry_id: first_m2_entry_id,
            },
            1400,
        );
        let ids_after_remove: Vec<&str> =
            state.queue_entries.iter().map(|e| e.track.id.as_str()).collect();
        assert_eq!(ids_after_remove, vec!["m1", "m2", "c2", "c3"]);

        // PlayTrack single song: drops collection (c2, c3), keeps waiting manual (m1, m2), bumps generation
        let prev_gen = state.queue_generation;
        apply_command_mut(
            &mut state,
            ClientWsCommand::PlayTrack {
                context: SessionContext::default(),
                origin: None,
                position_ms: 0,
                track: sample_track("s1"),
                device_id: None,
            },
            1500,
        );
        assert!(state.queue_generation > prev_gen);
        assert_eq!(state.current_track.as_ref().map(|t| t.id.as_str()), Some("s1"));
        let ids_after_single: Vec<&str> =
            state.queue_entries.iter().map(|e| e.track.id.as_str()).collect();
        assert_eq!(ids_after_single, vec!["m1", "m2"]);
    }

    #[test]
    fn d_handoff_preserves_paused_state_position_track_and_manual_queue_across_seek_and_reconnect() {
        let mut state = SyncState::default();
        apply_command_mut(
            &mut state,
            ClientWsCommand::RegisterDevice {
                device_id: "desktop-1".into(),
                name: "Desktop".into(),
                kind: DeviceKind::Desktop,
            },
            1000,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::RegisterDevice {
                device_id: "phone-1".into(),
                name: "Vivo".into(),
                kind: DeviceKind::Mobile,
            },
            1100,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::PlayTrack {
                context: SessionContext::default(),
                origin: None,
                position_ms: 0,
                track: sample_track("eval"),
                device_id: Some("desktop-1".into()),
            },
            1200,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::AddToQueue {
                track: sample_track("mangu"),
            },
            1250,
        );
        // Pause on desktop at 48s before handing off to phone
        apply_command_mut(
            &mut state,
            ClientWsCommand::TogglePlay {
                is_playing: false,
                position_ms: 48_000,
            },
            1300,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::HandoffDevice {
                target_device_id: "phone-1".into(),
                position_ms: 48_000,
                expected_state_seq: None,
                session_kind: None,
                session_seed_label: None,
                recommendation_mode: None,
            },
            1400,
        );

        assert_eq!(state.active_output_device_id.as_deref(), Some("phone-1"));
        assert_eq!(state.current_track.as_ref().map(|t| t.id.as_str()), Some("eval"));
        assert!(!state.is_playing, "Paused state must be preserved on handoff");
        assert_eq!(state.position_ms, 48_000);
        assert_eq!(state.queue_entries.len(), 1);
        assert_eq!(state.queue_entries[0].track.id, "mangu");
        assert_eq!(state.queue_entries[0].origin, QueueOrigin::Manual);

        // Remote seek from desktop while phone owns output
        apply_command_mut(&mut state, ClientWsCommand::Seek { position_ms: 92_500 }, 1500);
        assert_eq!(state.position_ms, 92_500);
        assert_eq!(state.active_output_device_id.as_deref(), Some("phone-1"));

        // Reconnect desktop-1 must NOT hijack active output from phone-1 (single output guarantee)
        apply_command_mut(
            &mut state,
            ClientWsCommand::RegisterDevice {
                device_id: "desktop-1".into(),
                name: "Desktop".into(),
                kind: DeviceKind::Desktop,
            },
            1600,
        );
        assert_eq!(state.active_output_device_id.as_deref(), Some("phone-1"));
        assert_eq!(state.queue_entries.len(), 1);
    }

    #[test]
    fn a3_smart_shuffle_spreads_artists_preserves_manual_and_restores_original_without_resurrecting_deleted() {
        let mut state = SyncState::default();
        // 100 tracks across 10 artists
        let tracks: Vec<TrackItem> = (0..100)
            .map(|i| {
                let mut t = sample_track(&format!("c{i}"));
                t.artist = format!("Artist {}", (i / 10) + 1);
                t
            })
            .collect();
        apply_command_mut(
            &mut state,
            ClientWsCommand::PlayPlaylist {
                tracks,
                start_index: 0,
                device_id: None,
            },
            1000,
        );
        // Add duplicate manual entries
        apply_command_mut(
            &mut state,
            ClientWsCommand::AddToQueue {
                track: sample_track("mdup"),
            },
            1100,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::AddToQueue {
                track: sample_track("mdup"),
            },
            1150,
        );

        let orig_col_ids: Vec<String> = state
            .queue_entries
            .iter()
            .filter(|e| e.origin == QueueOrigin::Collection)
            .map(|e| e.queue_entry_id.clone())
            .collect();
        assert_eq!(orig_col_ids.len(), 99);

        apply_command_mut(
            &mut state,
            ClientWsCommand::SetShuffleMode {
                mode: ShuffleMode::Smart,
            },
            4242,
        );
        assert!(state.shuffle);
        assert_eq!(state.shuffle_mode, ShuffleMode::Smart);
        // Manual duplicates stay pinned at front with distinct IDs
        assert_eq!(state.queue_entries[0].origin, QueueOrigin::Manual);
        assert_eq!(state.queue_entries[1].origin, QueueOrigin::Manual);
        assert_ne!(
            state.queue_entries[0].queue_entry_id,
            state.queue_entries[1].queue_entry_id
        );

        let smart_col: Vec<&QueueEntry> = state
            .queue_entries
            .iter()
            .filter(|e| e.origin == QueueOrigin::Collection)
            .collect();
        let smart_ids: std::collections::HashSet<&str> = smart_col
            .iter()
            .map(|e| e.queue_entry_id.as_str())
            .collect();
        let orig_set: std::collections::HashSet<&str> =
            orig_col_ids.iter().map(|s| s.as_str()).collect();
        assert_eq!(smart_ids, orig_set);

        // Verify zero consecutive same artist across the 99 smart-shuffled tracks
        let mut prev_artist = state.queue_entries[1].track.artist.clone();
        let mut consecutive = 0;
        for e in &smart_col {
            if e.track.artist == prev_artist {
                consecutive += 1;
            }
            prev_artist = e.track.artist.clone();
        }
        assert_eq!(consecutive, 0);

        // Delete one collection item while shuffled, then turn shuffle OFF
        let deleted_id = orig_col_ids[5].clone();
        apply_command_mut(
            &mut state,
            ClientWsCommand::RemoveQueueEntry {
                queue_entry_id: deleted_id.clone(),
            },
            5000,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::SetShuffleMode {
                mode: ShuffleMode::Off,
            },
            5100,
        );
        let restored_ids: Vec<String> = state
            .queue_entries
            .iter()
            .filter(|e| e.origin == QueueOrigin::Collection)
            .map(|e| e.queue_entry_id.clone())
            .collect();
        let expected: Vec<String> = orig_col_ids
            .into_iter()
            .filter(|id| id != &deleted_id)
            .collect();
        assert_eq!(restored_ids, expected);
    }

    #[test]
    fn b3_flow_lowers_bpm_delta_vs_random_and_falls_back_to_smart_without_verified_features() {
        let mk_feat_entry = |idx: usize, bpm: f64, energy: f64, verified: bool| QueueEntry {
            queue_entry_id: format!("qe-flow-{idx}"),
            track: TrackItem {
                id: format!("ft-{idx}"),
                source: TrackSource::Offline,
                title: format!("Track {idx}"),
                artist: format!("Artist {}", idx % 5),
                stream_url: format!("/api/offline/file?id=ft-{idx}"),
                format_label: "Tersimpan".to_string(),
                duration_ms: Some(180_000),
                file_ext: Some("wav".to_string()),
                audio_features: if verified {
                    Some(enwave_core::AudioFeatureHint {
                        tempo_bpm: Some(bpm),
                        energy: Some(energy),
                        source: Some("local_pcm_analysis".to_string()),
                        algorithm_version: Some(1),
                    })
                } else {
                    None
                },
                ..Default::default()
            },
            origin: QueueOrigin::Collection,
            reason: None,
        };

        // 1) Complete verified tempo/energy fixture
        let bpms = [72.0, 148.0, 86.0, 134.0, 95.0, 160.0, 108.0, 122.0, 78.0, 140.0];
        let energies = [0.22, 0.85, 0.35, 0.78, 0.42, 0.92, 0.55, 0.68, 0.28, 0.81];
        let verified_entries: Vec<QueueEntry> = (0..bpms.len())
            .map(|i| mk_feat_entry(i, bpms[i], energies[i], true))
            .collect();

        assert!(is_flow_available_for(&verified_entries));
        let avg_bpm_delta = |list: &[QueueEntry]| -> f64 {
            let mut total = 0.0;
            for w in list.windows(2) {
                let a = w[0].track.audio_features.as_ref().unwrap().tempo_bpm.unwrap();
                let b = w[1].track.audio_features.as_ref().unwrap().tempo_bpm.unwrap();
                total += (a - b).abs();
            }
            total / (list.len() - 1) as f64
        };

        let mut random_copy = verified_entries.clone();
        lcg_shuffle(&mut random_copy, 42);
        let (flow_ordered, used_flow) = flow_order_entries(verified_entries.clone(), None, None, None, 42);
        assert!(used_flow);
        assert_eq!(flow_ordered.len(), verified_entries.len());
        assert!(
            avg_bpm_delta(&flow_ordered) < avg_bpm_delta(&random_copy),
            "Flow avg BPM delta ({:.2}) must be strictly lower than Random ({:.2})",
            avg_bpm_delta(&flow_ordered),
            avg_bpm_delta(&random_copy)
        );

        // 2) Fixture WITHOUT verified tempo/energy -> Flow NOT available, falls back identically to Smart Shuffle
        let unverified_entries: Vec<QueueEntry> = (0..8)
            .map(|i| mk_feat_entry(i, 120.0, 0.5, false))
            .collect();
        assert!(!is_flow_available_for(&unverified_entries));
        let (fallback, used_flow_unverified) =
            flow_order_entries(unverified_entries.clone(), None, None, None, 99);
        let smart_expected = smart_shuffle_entries(unverified_entries, None, None, 99);
        assert!(!used_flow_unverified);
        let fallback_ids: Vec<&str> = fallback.iter().map(|e| e.queue_entry_id.as_str()).collect();
        let smart_ids: Vec<&str> = smart_expected.iter().map(|e| e.queue_entry_id.as_str()).collect();
        assert_eq!(fallback_ids, smart_ids);
    }

    #[test]
    fn b5_two_phase_handoff_rollback_stale_seq_rejection_and_local_path_sanitization() {
        let mut state = SyncState::default();
        apply_command_mut(
            &mut state,
            ClientWsCommand::RegisterDevice {
                device_id: "desktop-1".into(),
                name: "Desktop".into(),
                kind: DeviceKind::Desktop,
            },
            1000,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::RegisterDevice {
                device_id: "phone-1".into(),
                name: "Android".into(),
                kind: DeviceKind::Mobile,
            },
            1100,
        );

        // Local filesystem path MUST be stripped on wire, preserving fallback HTTPS URL or identity only
        let local_track = TrackItem {
            id: "audius:loc1".into(),
            source: TrackSource::Offline,
            title: "Evaluasi".into(),
            artist: "Hindia".into(),
            stream_url: "E:\\Users\\music\\evaluasi.flac".into(),
            download_url: Some("https://cdn.example.com/evaluasi.mp3".into()),
            work_key: Some("hindia::evaluasi".into()),
            duration_ms: Some(210_000),
            ..Default::default()
        };
        apply_command_mut(
            &mut state,
            ClientWsCommand::PlayTrack {
                context: SessionContext::default(),
                origin: None,
                position_ms: 0,
                track: sanitize_track_for_wire(local_track),
                device_id: Some("desktop-1".into()),
            },
            2000,
        );
        assert_eq!(
            state.current_track.as_ref().unwrap().stream_url,
            "https://cdn.example.com/evaluasi.mp3"
        );
        // Add duplicate manual queue entries
        let dup = state.current_track.clone().unwrap();
        apply_command_mut(&mut state, ClientWsCommand::AddToQueue { track: dup.clone() }, 2100);
        apply_command_mut(&mut state, ClientWsCommand::AddToQueue { track: dup }, 2200);
        assert_eq!(state.queue_entries.len(), 2);
        assert_ne!(
            state.queue_entries[0].queue_entry_id,
            state.queue_entries[1].queue_entry_id
        );

        // 1) Two-phase prepare -> abort on target failure keeps origin (desktop-1) active!
        let seq_before = state.state_seq;
        apply_command_mut(
            &mut state,
            ClientWsCommand::PrepareHandoff {
                context: None,
                manual_queue: None,
                handoff_id: "hf-fail-1".into(),
                target_device_id: "phone-1".into(),
                position_ms: 45_000,
                expected_state_seq: Some(seq_before),
            },
            3000,
        );
        assert_eq!(state.active_output_device_id.as_deref(), Some("desktop-1"));
        assert!(state.pending_handoff.is_some());

        apply_command_mut(
            &mut state,
            ClientWsCommand::AbortHandoff {
                handoff_id: "hf-fail-1".into(),
                reason: "Audio tidak dapat dimuat".into(),
            },
            3200,
        );
        assert_eq!(state.active_output_device_id.as_deref(), Some("desktop-1"));
        assert!(state.pending_handoff.is_none());
        assert!(state.handoff_status_message.as_deref().unwrap().contains("tetap di perangkat asal"));

        // 2) Two-phase prepare -> commit while PAUSED switches single active output to phone-1 preserving paused state
        apply_command_mut(
            &mut state,
            ClientWsCommand::TogglePlay {
                is_playing: false,
                position_ms: 62_000,
            },
            3500,
        );
        let seq_paused = state.state_seq;
        apply_command_mut(
            &mut state,
            ClientWsCommand::PrepareHandoff {
                context: None,
                manual_queue: None,
                handoff_id: "hf-ok-2".into(),
                target_device_id: "phone-1".into(),
                position_ms: 62_000,
                expected_state_seq: Some(seq_paused),
            },
            3600,
        );
        apply_command_mut(
            &mut state,
            ClientWsCommand::CommitHandoff {
                handoff_id: "hf-ok-2".into(),
                target_device_id: "phone-1".into(),
                position_ms: 62_000,
            },
            3700,
        );
        assert_eq!(state.active_output_device_id.as_deref(), Some("phone-1"));
        assert!(!state.is_playing);
        assert_eq!(state.position_ms, 62_000);

        // 3) Stale delayed handoff message with old expected_state_seq MUST be rejected!
        apply_command_mut(
            &mut state,
            ClientWsCommand::HandoffDevice {
                target_device_id: "desktop-1".into(),
                position_ms: 10_000,
                expected_state_seq: Some(seq_before), // stale!
                session_kind: None,
                session_seed_label: None,
                recommendation_mode: None,
            },
            3800,
        );
        assert_eq!(state.active_output_device_id.as_deref(), Some("phone-1"));
        assert_eq!(state.position_ms, 62_000);
    }

    #[test]
    fn queue_volume_and_disconnect_preserve_elapsed_time() {
        let mut state = SyncState::default();
        state.current_track = Some(sample_track("A"));
        state.is_playing = true;
        state.updated_at_epoch_ms = 1000;
        apply_command_mut(&mut state, ClientWsCommand::AddToQueue { track: sample_track("B") }, 17000);
        assert_eq!(state.position_ms, 16000);
        apply_command_mut(&mut state, ClientWsCommand::SetVolume { volume: 0.4 }, 19000);
        assert_eq!(state.position_ms, 18000);
        apply_command_mut(&mut state, ClientWsCommand::CrossfadeNext {
            track_id: "B".into(), position_ms: 2980,
        }, 21000);
        assert_eq!(state.position_ms, 2980);
        assert_eq!(state.current_track.unwrap().id, "B");
    }

    #[tokio::test]
    async fn last_output_leaves_paused_with_its_queue_intact() {
        let room = SyncRoom::new();
        let cmd = serde_json::json!({"type":"PLAY_TRACK", "payload": {
            "track": sample_track("A"), "deviceId":"one", "positionMs": 80000,
            "context":{"kind":"wave","mode":"explore"}
        }});
        room.apply_command(serde_json::from_value(cmd).unwrap()).await;
        room.apply_command(ClientWsCommand::AddToQueue { track: sample_track("B") }).await;
        room.unregister_device("one").await;
        let snapshot = room.get_state().await;
        assert!(!snapshot.is_playing);
        assert!(snapshot.position_ms >= 80000);
        assert_eq!(snapshot.session_kind, "wave");
        assert_eq!(snapshot.queue_entries.len(), 1);
    }

    #[test]
    fn handoff_tracks_elapsed_time_and_ignores_a_commit_after_seek() {
        let mut state = SyncState::default();
        state.current_track = Some(sample_track("active"));
        state.active_output_device_id = Some("from".into());
        state.is_playing = true;
        state.updated_at_epoch_ms = 1000;
        let prepare = |id: &str| ClientWsCommand::PrepareHandoff {
            handoff_id: id.into(), target_device_id: "to".into(),
            position_ms: 10000, expected_state_seq: None,
            context: None, manual_queue: None,
        };
        let commit = |id: &str| ClientWsCommand::CommitHandoff {
            handoff_id: id.into(), target_device_id: "to".into(), position_ms: 10000,
        };
        apply_command_mut(&mut state, prepare("a"), 11000);
        apply_command_mut(&mut state, ClientWsCommand::Seek { position_ms: 54200 }, 12000);
        apply_command_mut(&mut state, commit("a"), 12100);
        assert_eq!(state.active_output_device_id.as_deref(), Some("from"));
        assert_eq!(state.position_ms, 54200);
        apply_command_mut(&mut state, prepare("b"), 13000);
        apply_command_mut(&mut state, commit("b"), 15500);
        assert_eq!(state.active_output_device_id.as_deref(), Some("to"));
        assert_eq!(state.position_ms, 12500);
        assert!(state.is_playing);
    }
}
