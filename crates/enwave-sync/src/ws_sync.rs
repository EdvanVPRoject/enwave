use enwave_core::{
    DeviceInfo, DeviceKind, DownloadProgressEvent, EqSettings, RepeatMode, SyncState, TrackItem,
};
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};
use tokio::sync::{broadcast, RwLock};

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", content = "payload", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ServerWsEvent {
    StateSync(SyncState),
    DownloadProgress(DownloadProgressEvent),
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
    PlayTrack {
        track: TrackItem,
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
    RemoveFromQueue {
        index: usize,
    },
    ClearQueue,
    NextTrack,
    PrevTrack {
        #[serde(rename = "positionMs", default)]
        position_ms: u64,
    },
    SetShuffle {
        enabled: bool,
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
        let (tx, _) = broadcast::channel(128);
        Self {
            state: Arc::new(RwLock::new(SyncState::default())),
            tx,
        }
    }

    pub fn subscribe(&self) -> broadcast::Receiver<ServerWsEvent> {
        self.tx.subscribe()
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
        st.devices.retain(|d| d.id != device_id);
        if st.active_output_device_id.as_deref() == Some(device_id) {
            st.active_output_device_id = st.devices.first().map(|d| d.id.clone());
        }
        st.updated_at_epoch_ms = now_epoch_ms();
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
    match cmd {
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
        ClientWsCommand::PlayTrack { track, device_id } => {
            if let Some(prev) = state.current_track.take() {
                if prev.id != track.id {
                    push_history(state, prev);
                }
            }
            state.current_track = Some(track);
            state.is_playing = true;
            state.position_ms = 0;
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
                let idx = start_index.min(tracks.len() - 1);
                if let Some(prev) = state.current_track.take() {
                    push_history(state, prev);
                }
                let chosen = tracks[idx].clone();
                let mut rest: Vec<TrackItem> = tracks
                    .into_iter()
                    .enumerate()
                    .filter(|(i, _)| *i != idx)
                    .map(|(_, t)| t)
                    .collect();
                if state.shuffle && rest.len() > 1 {
                    let mut seed = now_ms ^ 0x9e37_79b9_7f4a_7c15;
                    for i in (1..rest.len()).rev() {
                        seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
                        let j = (seed as usize) % (i + 1);
                        rest.swap(i, j);
                    }
                }
                state.current_track = Some(chosen);
                state.queue = rest;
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
            state.queue.push(track);
        }
        ClientWsCommand::RemoveFromQueue { index } => {
            if index < state.queue.len() {
                state.queue.remove(index);
            }
        }
        ClientWsCommand::ClearQueue => {
            state.queue.clear();
        }
        ClientWsCommand::SetShuffle { enabled } => {
            state.shuffle = enabled;
        }
        ClientWsCommand::SetRepeat { mode } => {
            state.repeat_mode = mode;
        }
        ClientWsCommand::NextTrack => {
            if state.repeat_mode == RepeatMode::One && state.current_track.is_some() {
                state.position_ms = 0;
                state.is_playing = true;
            } else if !state.queue.is_empty() {
                let prev = state.current_track.take();
                let next_idx = if state.shuffle && state.queue.len() > 1 {
                    (now_ms as usize) % state.queue.len()
                } else {
                    0
                };
                let next = state.queue.remove(next_idx);
                if let Some(p) = prev {
                    push_history(state, p.clone());
                    if state.repeat_mode == RepeatMode::All {
                        state.queue.push(p);
                    }
                }
                state.current_track = Some(next);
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
                if let Some(curr) = state.current_track.take() {
                    state.queue.insert(0, curr);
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
        } => {
            state.active_output_device_id = Some(target_device_id);
            state.position_ms = position_ms;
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
    state.updated_at_epoch_ms = now_ms;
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
}
