use crate::audio_engine::inspect_audio_format;
use crate::models::{DownloadProgressEvent, DownloadStatus, OfflineTrackRecord, TrackItem};
use crate::online_search::OnlineSearchService;
use crate::storage::EnwaveStore;
use chrono::Utc;
use futures_util::StreamExt;
use reqwest::Client;
use std::path::{Path, PathBuf};
use tokio::io::AsyncWriteExt;
use tokio::sync::broadcast;

#[derive(Clone)]
pub struct DownloadManager {
    client: Client,
    store: EnwaveStore,
    search: OnlineSearchService,
    downloads_dir: PathBuf,
    tx: broadcast::Sender<DownloadProgressEvent>,
}

impl DownloadManager {
    pub fn new(
        store: EnwaveStore,
        search: OnlineSearchService,
        downloads_dir: PathBuf,
    ) -> Self {
        let _ = std::fs::create_dir_all(&downloads_dir);
        let client = Client::builder()
            .user_agent("ENWave/0.1")
            .build()
            .unwrap_or_else(|_| Client::new());
        let (tx, _) = broadcast::channel(64);
        Self {
            client,
            store,
            search,
            downloads_dir,
            tx,
        }
    }

    pub fn subscribe(&self) -> broadcast::Receiver<DownloadProgressEvent> {
        self.tx.subscribe()
    }

    pub fn downloads_dir(&self) -> &Path {
        &self.downloads_dir
    }

    pub fn sanitize_id(id: &str) -> String {
        id.chars()
            .map(|c| if c.is_ascii_alphanumeric() { c } else { '_' })
            .collect()
    }

    pub async fn download_track(&self, track: TrackItem) -> Result<OfflineTrackRecord, String> {
        if !track.can_download {
            return Err("Sumber track ini tidak mengizinkan unduhan resmi.".to_string());
        }
        let download_url = track
            .download_url
            .clone()
            .unwrap_or_else(|| track.stream_url.clone());
        if download_url.trim().is_empty() {
            return Err("URL unduhan kosong.".to_string());
        }

        let safe_name = Self::sanitize_id(&track.id);
        let ext = track.file_ext.clone().unwrap_or_else(|| "mp3".to_string());
        let target_path = self.downloads_dir.join(format!("{safe_name}.{ext}"));
        let tmp_path = self.downloads_dir.join(format!("{safe_name}.{ext}.part"));

        let _ = self.tx.send(DownloadProgressEvent {
            track_id: track.id.clone(),
            title: track.title.clone(),
            status: DownloadStatus::Queued,
            bytes_downloaded: 0,
            total_bytes: None,
            error: None,
        });

        let resp = match self.client.get(&download_url).send().await {
            Ok(r) if r.status().is_success() => r,
            Ok(r) => {
                let msg = format!("Server mengembalikan status {}", r.status());
                let _ = self.tx.send(DownloadProgressEvent {
                    track_id: track.id.clone(),
                    title: track.title.clone(),
                    status: DownloadStatus::Failed,
                    bytes_downloaded: 0,
                    total_bytes: None,
                    error: Some(msg.clone()),
                });
                return Err(msg);
            }
            Err(e) => {
                let msg = format!("Gagal terhubung untuk mengunduh: {e}");
                let _ = self.tx.send(DownloadProgressEvent {
                    track_id: track.id.clone(),
                    title: track.title.clone(),
                    status: DownloadStatus::Failed,
                    bytes_downloaded: 0,
                    total_bytes: None,
                    error: Some(msg.clone()),
                });
                return Err(msg);
            }
        };

        let total_bytes = resp.content_length();
        let mut file = tokio::fs::File::create(&tmp_path)
            .await
            .map_err(|e| format!("Gagal membuat file: {e}"))?;

        let mut stream = resp.bytes_stream();
        let mut downloaded: u64 = 0;
        let mut last_emit = std::time::Instant::now();
        while let Some(chunk_res) = stream.next().await {
            let chunk = match chunk_res {
                Ok(c) => c,
                Err(e) => {
                    let _ = tokio::fs::remove_file(&tmp_path).await;
                    let msg = format!("Stream terputus: {e}");
                    let _ = self.tx.send(DownloadProgressEvent {
                        track_id: track.id.clone(),
                        title: track.title.clone(),
                        status: DownloadStatus::Failed,
                        bytes_downloaded: downloaded,
                        total_bytes,
                        error: Some(msg.clone()),
                    });
                    return Err(msg);
                }
            };
            if let Err(e) = file.write_all(&chunk).await {
                let _ = tokio::fs::remove_file(&tmp_path).await;
                let msg = format!("Gagal menulis file: {e}");
                let _ = self.tx.send(DownloadProgressEvent {
                    track_id: track.id.clone(),
                    title: track.title.clone(),
                    status: DownloadStatus::Failed,
                    bytes_downloaded: downloaded,
                    total_bytes,
                    error: Some(msg.clone()),
                });
                return Err(msg);
            }
            downloaded += chunk.len() as u64;
            if last_emit.elapsed() >= std::time::Duration::from_millis(250) {
                last_emit = std::time::Instant::now();
                let _ = self.tx.send(DownloadProgressEvent {
                    track_id: track.id.clone(),
                    title: track.title.clone(),
                    status: DownloadStatus::Downloading,
                    bytes_downloaded: downloaded,
                    total_bytes,
                    error: None,
                });
            }
        }
        file.flush()
            .await
            .map_err(|e| format!("Gagal flush file: {e}"))?;
        drop(file);

        if downloaded == 0 {
            let _ = tokio::fs::remove_file(&tmp_path).await;
            return Err("File unduhan kosong (0 byte).".to_string());
        }

        tokio::fs::rename(&tmp_path, &target_path)
            .await
            .map_err(|e| format!("Gagal menyimpan file final: {e}"))?;

        let local_artwork_path = if let Some(art_url) = &track.artwork_url {
            self.download_artwork(art_url, &safe_name).await
        } else {
            None
        };

        let synced_lyrics = self
            .search
            .fetch_lyrics(&track.title, &track.artist, track.duration_ms)
            .await
            .and_then(|l| l.synced_lyrics.or(l.plain_lyrics));

        let audio_info = inspect_audio_format(&target_path);
        let mut offline_track = track.clone();
        if let Some(ref info) = audio_info {
            if let (Some(sr), Some(bd)) = (info.sample_rate_hz, info.bit_depth) {
                offline_track.format_label =
                    format!("{} {bd}-bit/{:.1}kHz", ext.to_uppercase(), sr as f32 / 1000.0);
            }
        }

        let record = OfflineTrackRecord {
            track: offline_track,
            local_file_path: target_path.to_string_lossy().to_string(),
            local_artwork_path,
            synced_lyrics,
            file_size_bytes: downloaded,
            sample_rate_hz: audio_info.as_ref().and_then(|i| i.sample_rate_hz),
            bit_depth: audio_info.as_ref().and_then(|i| i.bit_depth),
            downloaded_at: Utc::now().to_rfc3339(),
        };

        self.store
            .upsert_offline_track(&record)
            .map_err(|e| format!("Gagal mencatat ke database: {e}"))?;

        let _ = self.tx.send(DownloadProgressEvent {
            track_id: track.id,
            title: track.title,
            status: DownloadStatus::Completed,
            bytes_downloaded: downloaded,
            total_bytes: Some(downloaded),
            error: None,
        });

        Ok(record)
    }

    async fn download_artwork(&self, art_url: &str, safe_name: &str) -> Option<String> {
        let resp = self.client.get(art_url).send().await.ok()?;
        if !resp.status().is_success() {
            return None;
        }
        let bytes = resp.bytes().await.ok()?;
        let art_path = self.downloads_dir.join(format!("{safe_name}.jpg"));
        tokio::fs::write(&art_path, &bytes).await.ok()?;
        Some(art_path.to_string_lossy().to_string())
    }
}
