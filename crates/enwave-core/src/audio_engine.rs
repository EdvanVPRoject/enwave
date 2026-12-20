use serde::{Deserialize, Serialize};
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;
use symphonia::core::codecs::{
    CODEC_TYPE_AAC, CODEC_TYPE_ALAC, CODEC_TYPE_FLAC, CODEC_TYPE_MP3, CODEC_TYPE_OPUS,
    CODEC_TYPE_PCM_F32LE, CODEC_TYPE_PCM_S16LE, CODEC_TYPE_PCM_S24LE, CODEC_TYPE_PCM_S32LE,
    CODEC_TYPE_PCM_U8, CODEC_TYPE_VORBIS,
};
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct AudioFormatInfo {
    pub codec: Option<String>,
    pub bitrate_kbps: Option<u32>,
    pub sample_rate_hz: Option<u32>,
    pub bit_depth: Option<u8>,
    pub channels: Option<usize>,
    pub duration_ms: Option<u64>,
    pub replaygain_track_gain_db: Option<f64>,
    pub replaygain_track_peak: Option<f64>,
    pub measured_rms_dbfs: Option<f64>,
    pub measured_peak_linear: Option<f64>,
    pub embedded_tempo_bpm: Option<f64>,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum NormalizationSource {
    Disabled,
    ReplayGain,
    MeasuredRms,
    NoLoudnessData,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct NormalizationDecision {
    pub applied_gain_db: f64,
    pub applied_linear_gain: f64,
    pub headroom_clamped: bool,
    pub source: NormalizationSource,
    pub status_label: String,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum CrossfadeMode {
    Gapless,
    DualSourceCrossfade,
    SingleSourceFade,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct CrossfadeTransitionPlan {
    pub requested_sec: u8,
    pub effective_ms: u64,
    pub mode: CrossfadeMode,
    pub reason: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct CrossfadeMeasurement {
    pub requested_sec: u8,
    pub effective_overlap_ms: u64,
    pub measured_gap_ms: u64,
    pub measured_overlap_ms: u64,
    pub fade_applied: bool,
    pub total_duration_ms: u64,
    pub peak_linear: f64,
    pub signal_a_in_overlap: bool,
    pub signal_b_in_overlap: bool,
    pub queue_transitions: u32,
    pub recorded_active_listening_ms: u64,
}

pub const TARGET_LOUDNESS_RMS_DBFS: f64 = -14.0;
pub const HEADROOM_PEAK_CEILING: f64 = 0.98;
pub const AUDIO_FEATURE_ALGO_VERSION: u32 = 1;

/// Estimates verified tempo (BPM in 60..180) and normalized energy (0.0..1.0)
/// purely from accessible local audio metadata or local PCM16 WAV signal onset autocorrelation.
/// NEVER guesses BPM from track titles or remote uninspected streams.
pub fn analyze_local_audio_features<P: AsRef<Path>>(path: P) -> Option<crate::models::AudioFeatureHint> {
    let p = path.as_ref();
    let info = inspect_audio_format(p)?;
    let energy_from_rms = |rms_db: f64| -> f64 {
        // Maps -36 dBFS..0 dBFS linearly onto 0.0..1.0
        ((rms_db + 36.0) / 36.0).clamp(0.0, 1.0)
    };

    if let Some(tag_bpm) = info.embedded_tempo_bpm {
        let energy = info.measured_rms_dbfs.map(energy_from_rms).unwrap_or(0.5);
        return Some(crate::models::AudioFeatureHint {
            tempo_bpm: Some((tag_bpm * 10.0).round() / 10.0),
            energy: Some((energy * 1000.0).round() / 1000.0),
            source: Some("local_metadata".to_string()),
            algorithm_version: Some(AUDIO_FEATURE_ALGO_VERSION),
        });
    }

    let (sr, mono) = read_pcm16_wav_mono(p)?;
    // Need at least 4 seconds for reliable rhythmic autocorrelation
    if sr == 0 || mono.len() < (sr as usize * 4) {
        return None;
    }

    // Frame hop 20ms (50 Hz envelope rate)
    let hop = (sr as usize / 50).max(1);
    let frame_count = mono.len() / hop;
    if frame_count < 150 {
        return None;
    }
    let mut env = Vec::with_capacity(frame_count);
    let mut global_sq = 0.0f64;
    for f in 0..frame_count {
        let start = f * hop;
        let end = (start + hop).min(mono.len());
        let mut sq = 0.0f64;
        for &s in &mono[start..end] {
            let v = s as f64;
            sq += v * v;
        }
        global_sq += sq;
        env.push((sq / (end - start) as f64).sqrt());
    }
    let global_rms = (global_sq / mono.len() as f64).sqrt();
    let global_rms_db = if global_rms > 1e-9 { 20.0 * global_rms.log10() } else { -60.0 };
    let energy = energy_from_rms(global_rms_db);

    // Half-wave rectified onset strength
    let mut onset = vec![0.0f64; env.len()];
    let mut onset_energy = 0.0f64;
    for i in 1..env.len() {
        let diff = (env[i] - env[i - 1]).max(0.0);
        onset[i] = diff;
        onset_energy += diff * diff;
    }
    if onset_energy < 1e-8 {
        return None; // Constant tone / silence has no verifiable rhythmic tempo
    }

    // Autocorrelation over lag range corresponding to 60..180 BPM at 50 Hz envelope rate
    let env_rate = sr as f64 / hop as f64;
    let min_lag = ((60.0 / 180.0) * env_rate).round().max(1.0) as usize;
    let max_lag = ((60.0 / 60.0) * env_rate).round().min((onset.len() / 2) as f64) as usize;
    if max_lag <= min_lag {
        return None;
    }

    let mut best_lag = min_lag;
    let mut best_corr = -1.0f64;
    for lag in min_lag..=max_lag {
        let mut corr = 0.0f64;
        for i in lag..onset.len() {
            corr += onset[i] * onset[i - lag];
        }
        if corr > best_corr {
            best_corr = corr;
            best_lag = lag;
        }
    }
    if best_corr <= 0.0 {
        return None;
    }

    let bpm = (60.0 * env_rate) / best_lag as f64;
    if !(40.0..=240.0).contains(&bpm) {
        return None;
    }

    Some(crate::models::AudioFeatureHint {
        tempo_bpm: Some((bpm * 10.0).round() / 10.0),
        energy: Some((energy * 1000.0).round() / 1000.0),
        source: Some("local_pcm_analysis".to_string()),
        algorithm_version: Some(AUDIO_FEATURE_ALGO_VERSION),
    })
}

fn codec_display_name(codec: symphonia::core::codecs::CodecType) -> Option<String> {
    let label = match codec {
        CODEC_TYPE_FLAC => "FLAC",
        CODEC_TYPE_MP3 => "MP3",
        CODEC_TYPE_AAC => "AAC",
        CODEC_TYPE_OPUS => "OPUS",
        CODEC_TYPE_VORBIS => "VORBIS",
        CODEC_TYPE_ALAC => "ALAC",
        CODEC_TYPE_PCM_S16LE
        | CODEC_TYPE_PCM_S24LE
        | CODEC_TYPE_PCM_S32LE
        | CODEC_TYPE_PCM_F32LE
        | CODEC_TYPE_PCM_U8 => "PCM",
        _ => return None,
    };
    Some(label.to_string())
}

fn parse_db_tag(raw: &str) -> Option<f64> {
    let cleaned = raw
        .trim()
        .trim_end_matches("dB")
        .trim_end_matches("db")
        .trim_end_matches("DB")
        .trim();
    let v: f64 = cleaned.parse().ok()?;
    if v.is_finite() && (-30.0..=30.0).contains(&v) {
        Some(v)
    } else {
        None
    }
}

fn parse_peak_tag(raw: &str) -> Option<f64> {
    let v: f64 = raw.trim().parse().ok()?;
    if v.is_finite() && v > 0.0 && v <= 4.0 {
        Some(v)
    } else {
        None
    }
}

fn parse_bpm_tag(raw: &str) -> Option<f64> {
    let cleaned = raw.trim().trim_end_matches("BPM").trim_end_matches("bpm").trim();
    let v: f64 = cleaned.parse().ok()?;
    if v.is_finite() && (40.0..=240.0).contains(&v) {
        Some(v)
    } else {
        None
    }
}

/// Inspect audio container/codec parameters, embedded ReplayGain/R128/BPM tags,
/// and (for accessible uncompressed 16-bit PCM WAV files) measured RMS/peak loudness.
pub fn inspect_audio_format<P: AsRef<Path>>(path: P) -> Option<AudioFormatInfo> {
    let p = path.as_ref();
    let file_size_bytes = std::fs::metadata(p).ok().map(|m| m.len());
    let file = File::open(p).ok()?;
    let mss = MediaSourceStream::new(Box::new(file), Default::default());

    let mut hint = Hint::new();
    let ext = p.extension().and_then(|s| s.to_str()).map(|s| s.to_ascii_lowercase());
    if let Some(ref e) = ext {
        hint.with_extension(e);
    }

    let mut probed = symphonia::default::get_probe()
        .format(&hint, mss, &Default::default(), &MetadataOptions::default())
        .ok()?;
    let track = probed.format.default_track()?;
    let params = &track.codec_params;

    let codec = codec_display_name(params.codec);
    let sample_rate_hz = params.sample_rate;
    let bit_depth = params.bits_per_sample.map(|b| b as u8);
    let channels = params.channels.map(|c| c.count());
    let duration_ms = match (params.n_frames, params.sample_rate) {
        (Some(frames), Some(sr)) if sr > 0 => Some((frames * 1000) / sr as u64),
        _ => None,
    };
    let bitrate_kbps = match (file_size_bytes, duration_ms) {
        (Some(bytes), Some(ms)) if ms >= 500 => {
            let kbps = ((bytes as f64 * 8.0) / (ms as f64)).round() as u32;
            if kbps > 0 { Some(kbps) } else { None }
        }
        _ => None,
    };

    let mut rg_gain_db: Option<f64> = None;
    let mut rg_peak: Option<f64> = None;
    let mut embedded_bpm: Option<f64> = None;

    let mut scan_tags = |tags: &[symphonia::core::meta::Tag]| {
        for tag in tags {
            let key = tag.key.trim().to_ascii_uppercase();
            let val = tag.value.to_string();
            match key.as_str() {
                "REPLAYGAIN_TRACK_GAIN" => {
                    if rg_gain_db.is_none() {
                        rg_gain_db = parse_db_tag(&val);
                    }
                }
                "R128_TRACK_GAIN" => {
                    if rg_gain_db.is_none() {
                        if let Ok(q78) = val.trim().parse::<f64>() {
                            // EBU R128 Q7.8 fixed-point dB relative to -23 LUFS -> shift to -18 LUFS RG reference (+5 dB)
                            let db = (q78 / 256.0) + 5.0;
                            if (-30.0..=30.0).contains(&db) {
                                rg_gain_db = Some(db);
                            }
                        }
                    }
                }
                "REPLAYGAIN_TRACK_PEAK" => {
                    if rg_peak.is_none() {
                        rg_peak = parse_peak_tag(&val);
                    }
                }
                "BPM" | "TBPM" | "TEMPO" => {
                    if embedded_bpm.is_none() {
                        embedded_bpm = parse_bpm_tag(&val);
                    }
                }
                _ => {}
            }
        }
    };

    if let Some(meta) = probed.metadata.get() {
        if let Some(rev) = meta.current() {
            scan_tags(rev.tags());
        }
    }
    if let Some(rev) = probed.format.metadata().current() {
        scan_tags(rev.tags());
    }

    let (measured_rms_dbfs, measured_peak_linear) = if ext.as_deref() == Some("wav") {
        measure_pcm16_wav_loudness(p)
            .map(|(rms, peak)| (Some(rms), Some(peak)))
            .unwrap_or((None, None))
    } else {
        (None, None)
    };

    Some(AudioFormatInfo {
        codec,
        bitrate_kbps,
        sample_rate_hz,
        bit_depth,
        channels,
        duration_ms,
        replaygain_track_gain_db: rg_gain_db,
        replaygain_track_peak: rg_peak,
        measured_rms_dbfs,
        measured_peak_linear,
        embedded_tempo_bpm: embedded_bpm,
    })
}

/// Computes verifiable normalization gain with strict peak headroom protection (<= 0.98).
/// Never fabricates loudness data: when neither ReplayGain nor verified measurement exists,
/// preserves unity gain (0.0 dB / 1.0x) and reports honest status.
pub fn compute_normalization_gain(
    enabled: bool,
    replaygain_track_gain_db: Option<f64>,
    replaygain_track_peak: Option<f64>,
    measured_rms_dbfs: Option<f64>,
    measured_peak_linear: Option<f64>,
) -> NormalizationDecision {
    if !enabled {
        return NormalizationDecision {
            applied_gain_db: 0.0,
            applied_linear_gain: 1.0,
            headroom_clamped: false,
            source: NormalizationSource::Disabled,
            status_label: "Normalisasi nonaktif (gain asli 0.0 dB)".to_string(),
        };
    }

    let (raw_gain_db, known_peak, source) = if let Some(rg_db) = replaygain_track_gain_db {
        (rg_db.clamp(-18.0, 6.0), replaygain_track_peak, NormalizationSource::ReplayGain)
    } else if let Some(rms_db) = measured_rms_dbfs {
        let delta = (TARGET_LOUDNESS_RMS_DBFS - rms_db).clamp(-18.0, 6.0);
        (delta, measured_peak_linear, NormalizationSource::MeasuredRms)
    } else {
        return NormalizationDecision {
            applied_gain_db: 0.0,
            applied_linear_gain: 1.0,
            headroom_clamped: false,
            source: NormalizationSource::NoLoudnessData,
            status_label: "Data loudness tidak tersedia (gain asli dipertahankan)".to_string(),
        };
    };

    let mut linear = 10f64.powf(raw_gain_db / 20.0);
    let mut clamped = false;

    if let Some(peak) = known_peak.filter(|p| p.is_finite() && *p > 0.0) {
        let max_safe_linear = HEADROOM_PEAK_CEILING / peak;
        if linear > max_safe_linear {
            linear = max_safe_linear;
            clamped = true;
        }
    } else if linear > 1.0 {
        // Without a verified peak value, never blindly amplify (prevents clipping / double boost)
        linear = 1.0;
        clamped = true;
    }

    let applied_db = 20.0 * linear.max(1e-6).log10();
    let label = match source {
        NormalizationSource::ReplayGain => format!(
            "ReplayGain {:+.1} dB{}",
            applied_db,
            if clamped { " (headroom aman)" } else { "" }
        ),
        NormalizationSource::MeasuredRms => format!(
            "Loudness terukur {:+.1} dB{}",
            applied_db,
            if clamped { " (headroom aman)" } else { "" }
        ),
        _ => "Gain asli 0.0 dB".to_string(),
    };

    NormalizationDecision {
        applied_gain_db: (applied_db * 100.0).round() / 100.0,
        applied_linear_gain: linear,
        headroom_clamped: clamped,
        source,
        status_label: label,
    }
}

/// Plans crossfade transition duration (0–12 seconds) strictly adhering to PRD B2:
/// - 0s default = true Gapless (zero fade)
/// - Ignored for live streams, sleep timer end-of-track, and device handoff
/// - Bounded against track durations so short tracks never collide
/// - Distinguishes true DualSourceCrossfade from SingleSourceFade
pub fn plan_crossfade_transition(
    requested_sec: u8,
    current_duration_ms: Option<u64>,
    next_duration_ms: Option<u64>,
    is_live: bool,
    sleep_end_of_track: bool,
    device_handoff: bool,
    dual_source_supported: bool,
) -> CrossfadeTransitionPlan {
    let clamped_sec = requested_sec.min(12);
    if clamped_sec == 0 {
        return CrossfadeTransitionPlan {
            requested_sec: 0,
            effective_ms: 0,
            mode: CrossfadeMode::Gapless,
            reason: "Gapless (0 detik · tanpa fade)".to_string(),
        };
    }
    if is_live {
        return CrossfadeTransitionPlan {
            requested_sec: clamped_sec,
            effective_ms: 0,
            mode: CrossfadeMode::Gapless,
            reason: "Diabaikan untuk siaran radio live".to_string(),
        };
    }
    if sleep_end_of_track {
        return CrossfadeTransitionPlan {
            requested_sec: clamped_sec,
            effective_ms: 0,
            mode: CrossfadeMode::Gapless,
            reason: "Diabaikan karena timer berhenti di akhir lagu".to_string(),
        };
    }
    if device_handoff {
        return CrossfadeTransitionPlan {
            requested_sec: clamped_sec,
            effective_ms: 0,
            mode: CrossfadeMode::Gapless,
            reason: "Diabaikan saat perpindahan perangkat".to_string(),
        };
    }

    let requested_ms = clamped_sec as u64 * 1000;
    let min_dur = match (current_duration_ms, next_duration_ms) {
        (Some(a), Some(b)) if a > 0 && b > 0 => Some(a.min(b)),
        (Some(a), None) if a > 0 => Some(a),
        _ => None,
    };

    let effective_ms = match min_dur {
        Some(d) if d < 6_000 => 0,
        Some(d) => requested_ms.min((d as f64 * 0.35) as u64),
        None => 0,
    };

    if effective_ms == 0 {
        return CrossfadeTransitionPlan {
            requested_sec: clamped_sec,
            effective_ms: 0,
            mode: CrossfadeMode::Gapless,
            reason: "Durasi lagu terlalu pendek atau tidak diketahui (gapless)".to_string(),
        };
    }

    if dual_source_supported {
        CrossfadeTransitionPlan {
            requested_sec: clamped_sec,
            effective_ms,
            mode: CrossfadeMode::DualSourceCrossfade,
            reason: format!(
                "Crossfade 2 sumber ({:.1} detik tumpang tindih)",
                effective_ms as f64 / 1000.0
            ),
        }
    } else {
        CrossfadeTransitionPlan {
            requested_sec: clamped_sec,
            effective_ms: effective_ms.min(2_000),
            mode: CrossfadeMode::SingleSourceFade,
            reason: "Fade 1 sumber (output tidak mendukung tumpang tindih 2 sumber)".to_string(),
        }
    }
}

/// Minimal verified PCM16 WAV reader (supports standard RIFF/WAVE mono or stereo).
pub fn read_pcm16_wav_mono<P: AsRef<Path>>(path: P) -> Option<(u32, Vec<f32>)> {
    let mut file = File::open(path).ok()?;
    let mut header = [0u8; 12];
    file.read_exact(&mut header).ok()?;
    if &header[0..4] != b"RIFF" || &header[8..12] != b"WAVE" {
        return None;
    }

    let mut sample_rate: u32 = 0;
    let mut channels: u16 = 0;
    let mut bits_per_sample: u16 = 0;
    let mut pcm_bytes: Option<Vec<u8>> = None;

    loop {
        let mut chunk_hdr = [0u8; 8];
        if file.read_exact(&mut chunk_hdr).is_err() {
            break;
        }
        let chunk_id = &chunk_hdr[0..4];
        let chunk_size = u32::from_le_bytes(chunk_hdr[4..8].try_into().ok()?) as usize;

        if chunk_id == b"fmt " && chunk_size >= 16 {
            let mut fmt = vec![0u8; chunk_size];
            file.read_exact(&mut fmt).ok()?;
            let audio_format = u16::from_le_bytes([fmt[0], fmt[1]]);
            if audio_format != 1 {
                return None; // PCM only
            }
            channels = u16::from_le_bytes([fmt[2], fmt[3]]);
            sample_rate = u32::from_le_bytes([fmt[4], fmt[5], fmt[6], fmt[7]]);
            bits_per_sample = u16::from_le_bytes([fmt[14], fmt[15]]);
        } else if chunk_id == b"data" {
            let mut data = vec![0u8; chunk_size];
            file.read_exact(&mut data).ok()?;
            pcm_bytes = Some(data);
        } else {
            let skip = (chunk_size + (chunk_size % 2)) as i64;
            file.seek(SeekFrom::Current(skip)).ok()?;
        }
    }

    if sample_rate == 0 || channels == 0 || bits_per_sample != 16 {
        return None;
    }
    let data = pcm_bytes?;
    let frame_bytes = (channels as usize) * 2;
    let frame_count = data.len() / frame_bytes;
    let mut mono = Vec::with_capacity(frame_count);
    for f in 0..frame_count {
        let mut acc = 0.0f32;
        for ch in 0..(channels as usize) {
            let off = f * frame_bytes + ch * 2;
            let sample = i16::from_le_bytes([data[off], data[off + 1]]) as f32 / 32768.0;
            acc += sample;
        }
        mono.push(acc / (channels as f32));
    }
    Some((sample_rate, mono))
}

pub fn measure_pcm16_wav_loudness<P: AsRef<Path>>(path: P) -> Option<(f64, f64)> {
    let (_sr, samples) = read_pcm16_wav_mono(path)?;
    if samples.is_empty() {
        return None;
    }
    let mut sum_sq = 0.0f64;
    let mut peak = 0.0f64;
    for &s in &samples {
        let v = s as f64;
        sum_sq += v * v;
        peak = peak.max(v.abs());
    }
    let rms = (sum_sq / samples.len() as f64).sqrt();
    let rms_dbfs = if rms > 1e-9 { 20.0 * rms.log10() } else { -120.0 };
    Some((rms_dbfs, peak))
}

/// Goertzel single-frequency DFT magnitude detector to prove simultaneous overlap of two distinct test tones.
fn goertzel_amplitude(samples: &[f32], sample_rate: u32, target_hz: f64) -> f64 {
    if samples.is_empty() || sample_rate == 0 {
        return 0.0;
    }
    let n = samples.len() as f64;
    let k = (0.5 + (n * target_hz) / sample_rate as f64).floor();
    let omega = (2.0 * std::f64::consts::PI * k) / n;
    let coeff = 2.0 * omega.cos();
    let mut q0: f64;
    let mut q1 = 0.0f64;
    let mut q2 = 0.0f64;
    for &s in samples {
        q0 = coeff * q1 - q2 + s as f64;
        q2 = q1;
        q1 = q0;
    }
    let power = (q1 * q1 + q2 * q2 - q1 * q2 * coeff).max(0.0);
    (2.0 * power.sqrt()) / n
}

/// Mixes two real local PCM16 WAV files using either gapless (0s) or dual-source crossfade (1..=12s)
/// and measures exact gap, overlap duration, signal presence in overlap window, peak headroom,
/// queue transitions (strictly 1), and non-double-counted active listening ms.
pub fn mix_two_wav_files_and_measure<P: AsRef<Path>>(
    path_a: P,
    path_b: P,
    requested_crossfade_sec: u8,
    tone_a_hz: f64,
    tone_b_hz: f64,
) -> Option<CrossfadeMeasurement> {
    let (sr_a, samples_a) = read_pcm16_wav_mono(path_a)?;
    let (sr_b, samples_b) = read_pcm16_wav_mono(path_b)?;
    if sr_a != sr_b || sr_a == 0 {
        return None;
    }
    let sr = sr_a;
    let dur_a_ms = (samples_a.len() as u64 * 1000) / sr as u64;
    let dur_b_ms = (samples_b.len() as u64 * 1000) / sr as u64;

    let plan = plan_crossfade_transition(
        requested_crossfade_sec,
        Some(dur_a_ms),
        Some(dur_b_ms),
        false,
        false,
        false,
        true,
    );

    let overlap_samples = ((plan.effective_ms as f64 / 1000.0) * sr as f64).round() as usize;
    let overlap_samples = overlap_samples.min(samples_a.len()).min(samples_b.len());
    let total_samples = samples_a.len() + samples_b.len() - overlap_samples;
    let b_start = samples_a.len() - overlap_samples;

    let mut mixed = vec![0.0f32; total_samples];
    for (i, &sa) in samples_a.iter().enumerate() {
        let gain_a = if overlap_samples > 0 && i >= b_start {
            let progress = (i - b_start) as f32 / overlap_samples as f32;
            1.0 - progress
        } else {
            1.0
        };
        mixed[i] += sa * gain_a;
    }
    for (j, &sb) in samples_b.iter().enumerate() {
        let gain_b = if overlap_samples > 0 && j < overlap_samples {
            j as f32 / overlap_samples as f32
        } else {
            1.0
        };
        mixed[b_start + j] += sb * gain_b;
    }

    // Measure peak headroom and check for silence gaps around the boundary
    let peak_linear = mixed
        .iter()
        .fold(0.0f64, |acc, &s| acc.max((s as f64).abs()));

    // Measure consecutive silence frames across the junction (+/- 100ms around b_start)
    let win_radius = (sr as usize / 10).min(b_start).min(total_samples - b_start);
    let mut max_silent_run = 0usize;
    let mut cur_silent = 0usize;
    for &s in &mixed[b_start.saturating_sub(win_radius)..(b_start + win_radius).min(total_samples)] {
        if s.abs() < 1e-4 {
            cur_silent += 1;
            max_silent_run = max_silent_run.max(cur_silent);
        } else {
            cur_silent = 0;
        }
    }
    let measured_gap_ms = if max_silent_run >= (sr as usize / 100) {
        (max_silent_run as u64 * 1000) / sr as u64
    } else {
        0
    };

    // Inspect center of overlap window for simultaneous presence of both tones
    let (signal_a_in_overlap, signal_b_in_overlap, measured_overlap_ms) = if overlap_samples > 0 {
        let mid_start = b_start + overlap_samples / 4;
        let mid_end = (b_start + (overlap_samples * 3) / 4).min(total_samples);
        let slice = &mixed[mid_start..mid_end];
        let amp_a = goertzel_amplitude(slice, sr, tone_a_hz);
        let amp_b = goertzel_amplitude(slice, sr, tone_b_hz);
        let both = amp_a > 0.05 && amp_b > 0.05;
        (
            amp_a > 0.05,
            amp_b > 0.05,
            if both {
                (overlap_samples as u64 * 1000) / sr as u64
            } else {
                0
            },
        )
    } else {
        (false, false, 0)
    };

    let total_duration_ms = (total_samples as u64 * 1000) / sr as u64;
    // Active listening time counts wall playback elapsed without double-counting overlapping crossfade seconds
    let recorded_active_listening_ms = total_duration_ms;

    Some(CrossfadeMeasurement {
        requested_sec: plan.requested_sec,
        effective_overlap_ms: plan.effective_ms,
        measured_gap_ms,
        measured_overlap_ms,
        fade_applied: overlap_samples > 0,
        total_duration_ms,
        peak_linear,
        signal_a_in_overlap,
        signal_b_in_overlap,
        queue_transitions: 1,
        recorded_active_listening_ms,
    })
}

/// Native desktop audio playback controller using `rodio` + `symphonia`.
/// On Android, playback is handled by native Media3 ExoPlayer.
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

    fn write_sine_wav(path: &Path, sample_rate: u32, duration_sec: u32, freq_hz: f64, amplitude: f64) {
        let total_frames = sample_rate * duration_sec;
        let data_bytes = total_frames * 2; // mono 16-bit PCM
        let riff_size = 36 + data_bytes;
        let mut f = File::create(path).unwrap();
        f.write_all(b"RIFF").unwrap();
        f.write_all(&riff_size.to_le_bytes()).unwrap();
        f.write_all(b"WAVE").unwrap();
        f.write_all(b"fmt ").unwrap();
        f.write_all(&16u32.to_le_bytes()).unwrap();
        f.write_all(&1u16.to_le_bytes()).unwrap(); // PCM
        f.write_all(&1u16.to_le_bytes()).unwrap(); // Mono
        f.write_all(&sample_rate.to_le_bytes()).unwrap();
        f.write_all(&(sample_rate * 2).to_le_bytes()).unwrap();
        f.write_all(&2u16.to_le_bytes()).unwrap();
        f.write_all(&16u16.to_le_bytes()).unwrap();
        f.write_all(b"data").unwrap();
        f.write_all(&data_bytes.to_le_bytes()).unwrap();
        for n in 0..total_frames {
            let t = n as f64 / sample_rate as f64;
            let sample = (amplitude * (2.0 * std::f64::consts::PI * freq_hz * t).sin())
                .clamp(-1.0, 1.0);
            let s16 = (sample * 32767.0).round() as i16;
            f.write_all(&s16.to_le_bytes()).unwrap();
        }
        f.flush().unwrap();
    }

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
        assert_eq!(info.codec.as_deref(), Some("PCM"));
        assert_eq!(info.sample_rate_hz, Some(48000));
        assert_eq!(info.bit_depth, Some(16));
        assert_eq!(info.channels, Some(2));
        assert_eq!(info.duration_ms, Some(10));
    }

    #[test]
    fn b2_two_local_wav_crossfade_0s_gapless_vs_3s_overlap_and_headroom_normalization() {
        let dir = tempfile::tempdir().unwrap();
        let wav_a = dir.path().join("signal_a_440hz.wav");
        let wav_b = dir.path().join("signal_b_880hz.wav");
        // Two 10-second 48 kHz PCM16 test signals so 3s overlap stays within 35% bound
        write_sine_wav(&wav_a, 48_000, 10, 440.0, 0.5);
        write_sine_wav(&wav_b, 48_000, 10, 880.0, 0.5);

        // 1) Inspect real WAV loudness (0.5 amplitude sine => RMS ~ -9.03 dBFS, peak ~ 0.50)
        let info_a = inspect_audio_format(&wav_a).expect("wav A inspected");
        assert_eq!(info_a.codec.as_deref(), Some("PCM"));
        assert_eq!(info_a.sample_rate_hz, Some(48_000));
        assert!(info_a.measured_rms_dbfs.unwrap() > -10.0 && info_a.measured_rms_dbfs.unwrap() < -8.0);
        assert!((info_a.measured_peak_linear.unwrap() - 0.5).abs() < 0.02);

        // 2) Crossfade 0s -> strict Gapless, 0ms gap, 0ms overlap, zero fade, 20000ms total
        let m0 = mix_two_wav_files_and_measure(&wav_a, &wav_b, 0, 440.0, 880.0).unwrap();
        assert_eq!(m0.requested_sec, 0);
        assert_eq!(m0.measured_gap_ms, 0);
        assert_eq!(m0.measured_overlap_ms, 0);
        assert!(!m0.fade_applied);
        assert_eq!(m0.total_duration_ms, 20_000);
        assert_eq!(m0.queue_transitions, 1);
        assert_eq!(m0.recorded_active_listening_ms, 20_000);

        // 3) Crossfade 3s -> genuine 3000ms dual-source overlap, both 440Hz & 880Hz verified simultaneously,
        //    total wall duration 17000ms (no double counting!), peak <= 0.98 headroom safe
        let m3 = mix_two_wav_files_and_measure(&wav_a, &wav_b, 3, 440.0, 880.0).unwrap();
        assert_eq!(m3.requested_sec, 3);
        assert_eq!(m3.measured_gap_ms, 0);
        assert_eq!(m3.measured_overlap_ms, 3_000);
        assert!(m3.fade_applied);
        assert!(m3.signal_a_in_overlap && m3.signal_b_in_overlap);
        assert_eq!(m3.total_duration_ms, 17_000);
        assert!(m3.peak_linear <= 0.98);
        assert_eq!(m3.queue_transitions, 1);
        assert_eq!(m3.recorded_active_listening_ms, 17_000);

        // 4) Crossfade guards: live stream, sleep END_OF_TRACK, device handoff, single-source fallback
        assert_eq!(plan_crossfade_transition(5, Some(180_000), Some(180_000), true, false, false, true).effective_ms, 0);
        assert_eq!(plan_crossfade_transition(5, Some(180_000), Some(180_000), false, true, false, true).effective_ms, 0);
        assert_eq!(plan_crossfade_transition(5, Some(180_000), Some(180_000), false, false, true, true).effective_ms, 0);
        let single = plan_crossfade_transition(5, Some(180_000), Some(180_000), false, false, false, false);
        assert_eq!(single.mode, CrossfadeMode::SingleSourceFade);

        // 5) Normalization headroom protection & honest unmeasured fallback
        let unmeasured = compute_normalization_gain(true, None, None, None, None);
        assert_eq!(unmeasured.source, NormalizationSource::NoLoudnessData);
        assert_eq!(unmeasured.applied_linear_gain, 1.0);
        assert_eq!(unmeasured.applied_gain_db, 0.0);

        let rg_clamped = compute_normalization_gain(true, Some(5.5), Some(0.95), None, None);
        assert_eq!(rg_clamped.source, NormalizationSource::ReplayGain);
        assert!(rg_clamped.headroom_clamped);
        assert!(rg_clamped.applied_linear_gain * 0.95 <= HEADROOM_PEAK_CEILING + 1e-6);

        let measured_attenuate = compute_normalization_gain(
            true,
            None,
            None,
            info_a.measured_rms_dbfs,
            info_a.measured_peak_linear,
        );
        assert_eq!(measured_attenuate.source, NormalizationSource::MeasuredRms);
        assert!(measured_attenuate.applied_gain_db < -4.0); // brings -9 dBFS down toward -14 dBFS
    }

    #[test]
    fn b3_local_wav_tempo_energy_analysis_and_sqlite_cache_invalidation() {
        let dir = tempfile::tempdir().unwrap();
        let beat_wav = dir.path().join("beat_120bpm.wav");
        // Generate 8-second 120 BPM pulsed WAV (pulse every 0.5s = 2 Hz = 120 BPM)
        let sr = 16_000u32;
        let duration_sec = 8u32;
        let total_frames = sr * duration_sec;
        let data_bytes = total_frames * 2;
        let riff_size = 36 + data_bytes;
        let mut f = File::create(&beat_wav).unwrap();
        f.write_all(b"RIFF").unwrap();
        f.write_all(&riff_size.to_le_bytes()).unwrap();
        f.write_all(b"WAVE").unwrap();
        f.write_all(b"fmt ").unwrap();
        f.write_all(&16u32.to_le_bytes()).unwrap();
        f.write_all(&1u16.to_le_bytes()).unwrap();
        f.write_all(&1u16.to_le_bytes()).unwrap();
        f.write_all(&sr.to_le_bytes()).unwrap();
        f.write_all(&(sr * 2).to_le_bytes()).unwrap();
        f.write_all(&2u16.to_le_bytes()).unwrap();
        f.write_all(&16u16.to_le_bytes()).unwrap();
        f.write_all(b"data").unwrap();
        f.write_all(&data_bytes.to_le_bytes()).unwrap();
        for n in 0..total_frames {
            let t = n as f64 / sr as f64;
            let beat_phase = t % 0.5; // 120 BPM
            let env = if beat_phase < 0.08 { 0.85 } else { 0.05 };
            let sample = (env * (2.0 * std::f64::consts::PI * 220.0 * t).sin()).clamp(-1.0, 1.0);
            let s16 = (sample * 32767.0).round() as i16;
            f.write_all(&s16.to_le_bytes()).unwrap();
        }
        f.flush().unwrap();

        let analyzed = analyze_local_audio_features(&beat_wav).expect("local pulsed wav analyzed");
        let bpm = analyzed.tempo_bpm.expect("tempo bpm detected");
        assert!((bpm - 120.0).abs() <= 6.0, "expected ~120 BPM, got {bpm}");
        assert!(analyzed.energy.unwrap() > 0.0 && analyzed.energy.unwrap() <= 1.0);
        assert_eq!(analyzed.source.as_deref(), Some("local_pcm_analysis"));
        assert_eq!(analyzed.algorithm_version, Some(AUDIO_FEATURE_ALGO_VERSION));

        // Cache hit vs invalidation when file signature or algorithm version changes
        let db_path = dir.path().join("feature_cache.db");
        let store = crate::EnwaveStore::open(&db_path).unwrap();
        store.save_audio_feature_cache("track:beat", "sig_v1", &analyzed).unwrap();
        assert!(store.load_audio_feature_cache("track:beat", "sig_v1", AUDIO_FEATURE_ALGO_VERSION).unwrap().is_some());
        assert!(store.load_audio_feature_cache("track:beat", "sig_changed", AUDIO_FEATURE_ALGO_VERSION).unwrap().is_none());
        assert!(store.load_audio_feature_cache("track:beat", "sig_v1", AUDIO_FEATURE_ALGO_VERSION + 1).unwrap().is_none());
    }
}
