use serde::{Deserialize, Serialize};
use std::fs::File;
use std::path::Path;
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct AudioFormatInfo {
    pub sample_rate_hz: Option<u32>,
    pub bit_depth: Option<u8>,
    pub channels: Option<usize>,
    pub duration_ms: Option<u64>,
}

/// Inspect audio container/codec parameters purely using Symphonia (works on Windows & Android).
pub fn inspect_audio_format<P: AsRef<Path>>(path: P) -> Option<AudioFormatInfo> {
    let p = path.as_ref();
    let file = File::open(p).ok()?;
    let mss = MediaSourceStream::new(Box::new(file), Default::default());

    let mut hint = Hint::new();
    if let Some(ext) = p.extension().and_then(|s| s.to_str()) {
        hint.with_extension(ext);
    }

    let probed = symphonia::default::get_probe()
        .format(&hint, mss, &Default::default(), &MetadataOptions::default())
        .ok()?;
    let track = probed.format.default_track()?;
    let params = &track.codec_params;

    let sample_rate_hz = params.sample_rate;
    let bit_depth = params.bits_per_sample.map(|b| b as u8);
    let channels = params.channels.map(|c| c.count());
    let duration_ms = match (params.n_frames, params.sample_rate) {
        (Some(frames), Some(sr)) if sr > 0 => Some((frames * 1000) / sr as u64),
        _ => None,
    };

    Some(AudioFormatInfo {
        sample_rate_hz,
        bit_depth,
        channels,
        duration_ms,
    })
}

/// Native desktop audio playback controller using `rodio` + `symphonia`.
/// On Android, playback is handled by WebView/Android Media layer reading from the local sync endpoint.
#[cfg(not(target_os = "android"))]
mod desktop_audio {
    use rodio::{Decoder, OutputStream, OutputStreamHandle, Sink};
    use std::fs::File;
    use std::io::BufReader;
    use std::sync::{mpsc, Mutex};
    use std::time::Duration;

    enum AudioCmd {
        PlayFile(String),
        Pause,
        Resume,
        Stop,
        SeekMs(u64),
        SetVolume(f32),
    }

    pub struct NativeAudioController {
        tx: Mutex<mpsc::Sender<AudioCmd>>,
    }

    impl NativeAudioController {
        pub fn new() -> Self {
            let (tx, rx) = mpsc::channel::<AudioCmd>();
            std::thread::spawn(move || {
                // Keep output stream alive on dedicated audio thread
                let Ok((_stream, handle)): Result<(OutputStream, OutputStreamHandle), _> =
                    OutputStream::try_default()
                else {
                    while rx.recv().is_ok() {}
                    return;
                };

                let mut sink_opt: Option<Sink> = Sink::try_new(&handle).ok();
                let mut current_vol: f32 = 0.85;

                while let Ok(cmd) = rx.recv() {
                    match cmd {
                        AudioCmd::PlayFile(path) => {
                            if let Some(old) = sink_opt.take() {
                                old.stop();
                            }
                            if let Ok(sink) = Sink::try_new(&handle) {
                                sink.set_volume(current_vol);
                                if let Ok(file) = File::open(&path) {
                                    if let Ok(dec) = Decoder::new(BufReader::new(file)) {
                                        sink.append(dec);
                                    }
                                }
                                sink_opt = Some(sink);
                            }
                        }
                        AudioCmd::Pause => {
                            if let Some(ref sink) = sink_opt {
                                sink.pause();
                            }
                        }
                        AudioCmd::Resume => {
                            if let Some(ref sink) = sink_opt {
                                sink.play();
                            }
                        }
                        AudioCmd::Stop => {
                            if let Some(ref sink) = sink_opt {
                                sink.stop();
                            }
                        }
                        AudioCmd::SeekMs(ms) => {
                            if let Some(ref sink) = sink_opt {
                                let _ = sink.try_seek(Duration::from_millis(ms));
                            }
                        }
                        AudioCmd::SetVolume(vol) => {
                            current_vol = vol.clamp(0.0, 1.0);
                            if let Some(ref sink) = sink_opt {
                                sink.set_volume(current_vol);
                            }
                        }
                    }
                }
            });

            Self { tx: Mutex::new(tx) }
        }

        pub fn play_file(&self, path: &str) {
            if let Ok(tx) = self.tx.lock() {
                let _ = tx.send(AudioCmd::PlayFile(path.to_string()));
            }
        }

        pub fn pause(&self) {
            if let Ok(tx) = self.tx.lock() {
                let _ = tx.send(AudioCmd::Pause);
            }
        }

        pub fn resume(&self) {
            if let Ok(tx) = self.tx.lock() {
                let _ = tx.send(AudioCmd::Resume);
            }
        }

        pub fn stop(&self) {
            if let Ok(tx) = self.tx.lock() {
                let _ = tx.send(AudioCmd::Stop);
            }
        }

        pub fn seek_ms(&self, ms: u64) {
            if let Ok(tx) = self.tx.lock() {
                let _ = tx.send(AudioCmd::SeekMs(ms));
            }
        }

        pub fn set_volume(&self, vol: f32) {
            if let Ok(tx) = self.tx.lock() {
                let _ = tx.send(AudioCmd::SetVolume(vol));
            }
        }
    }

    impl Default for NativeAudioController {
        fn default() -> Self {
            Self::new()
        }
    }
}

#[cfg(target_os = "android")]
mod desktop_audio {
    #[derive(Default)]
    pub struct NativeAudioController;

    impl NativeAudioController {
        pub fn new() -> Self {
            Self
        }
        pub fn play_file(&self, _path: &str) {}
        pub fn pause(&self) {}
        pub fn resume(&self) {}
        pub fn stop(&self) {}
        pub fn seek_ms(&self, _ms: u64) {}
        pub fn set_volume(&self, _vol: f32) {}
    }
}

pub use desktop_audio::NativeAudioController;

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    #[test]
    fn inspects_minimal_wav_header() {
        let dir = tempfile::tempdir().unwrap();
        let wav_path = dir.path().join("tone.wav");
        let mut f = File::create(&wav_path).unwrap();
        // Minimal 16-bit 48kHz stereo PCM WAV with 480 frames (10 ms)
        let data_bytes: u32 = 480 * 4;
        let riff_size: u32 = 36 + data_bytes;
        f.write_all(b"RIFF").unwrap();
        f.write_all(&riff_size.to_le_bytes()).unwrap();
        f.write_all(b"WAVE").unwrap();
        f.write_all(b"fmt ").unwrap();
        f.write_all(&16u32.to_le_bytes()).unwrap();
        f.write_all(&1u16.to_le_bytes()).unwrap();
        f.write_all(&2u16.to_le_bytes()).unwrap();
        f.write_all(&48000u32.to_le_bytes()).unwrap();
        f.write_all(&(48000u32 * 4).to_le_bytes()).unwrap();
        f.write_all(&4u16.to_le_bytes()).unwrap();
        f.write_all(&16u16.to_le_bytes()).unwrap();
        f.write_all(b"data").unwrap();
        f.write_all(&data_bytes.to_le_bytes()).unwrap();
        f.write_all(&vec![0u8; data_bytes as usize]).unwrap();
        f.flush().unwrap();

        let info = inspect_audio_format(&wav_path).expect("should parse wav");
        assert_eq!(info.sample_rate_hz, Some(48000));
        assert_eq!(info.bit_depth, Some(16));
        assert_eq!(info.channels, Some(2));
        assert_eq!(info.duration_ms, Some(10));
    }
}
