export type CrossfadeMode = 'gapless' | 'dual_source_crossfade' | 'single_source_fade';

export interface CrossfadePlan {
  requestedSec: number;
  effectiveMs: number;
  mode: CrossfadeMode;
  label: string;
}

export type NormalizationSource = 'disabled' | 'replay_gain' | 'measured_rms' | 'no_loudness_data';

export interface NormalizationDecision {
  appliedGainDb: number;
  appliedLinearGain: number;
  headroomClamped: boolean;
  source: NormalizationSource;
  statusLabel: string;
}

export interface InspectedAudioFormat {
  codec?: string | null;
  bitrateKbps?: number | null;
  sampleRateHz?: number | null;
  bitDepth?: number | null;
  channels?: number | null;
  durationMs?: number | null;
  replaygainTrackGainDb?: number | null;
  replaygainTrackPeak?: number | null;
  measuredRmsDbfs?: number | null;
  measuredPeakLinear?: number | null;
  embeddedTempoBpm?: number | null;
}

export interface WavCrossfadeMeasurement {
  requestedSec: number;
  effectiveOverlapMs: number;
  measuredGapMs: number;
  measuredOverlapMs: number;
  fadeApplied: boolean;
  totalDurationMs: number;
  peakLinear: number;
  signalAInOverlap: boolean;
  signalBInOverlap: boolean;
  queueTransitions: number;
  recordedActiveListeningMs: number;
}

export const HEADROOM_PEAK_CEILING = 0.98;
export const TARGET_RMS_DBFS = -14.0;

export function clampCrossfadeSec(raw: number): number {
  if (!Number.isFinite(raw)) return 0;
  return Math.max(0, Math.min(12, Math.round(raw)));
}

export function planCrossfadeTransition(opts: {
  requestedSec: number;
  currentDurationMs?: number | null;
  nextDurationMs?: number | null;
  isLive: boolean;
  nextIsLive: boolean;
  sleepEndOfTrack: boolean;
  deviceHandoff: boolean;
  dualSourceSupported: boolean;
}): CrossfadePlan {
  const sec = clampCrossfadeSec(opts.requestedSec);
  if (sec === 0) {
    return {
      requestedSec: 0,
      effectiveMs: 0,
      mode: 'gapless',
      label: 'Gapless (0 dtk · tanpa fade)',
    };
  }
  if (opts.isLive || opts.nextIsLive) {
    return {
      requestedSec: sec,
      effectiveMs: 0,
      mode: 'gapless',
      label: 'Diabaikan untuk siaran radio live',
    };
  }
  if (opts.sleepEndOfTrack) {
    return {
      requestedSec: sec,
      effectiveMs: 0,
      mode: 'gapless',
      label: 'Diabaikan (timer berhenti di akhir lagu)',
    };
  }
  if (opts.deviceHandoff) {
    return {
      requestedSec: sec,
      effectiveMs: 0,
      mode: 'gapless',
      label: 'Diabaikan saat perpindahan perangkat',
    };
  }
  if (!opts.dualSourceSupported) {
    return {
      requestedSec: sec,
      effectiveMs: 0,
      mode: 'single_source_fade',
      label: 'Sumber ini tidak mendukung crossfade 2 sumber (tanpa tumpang tindih)',
    };
  }

  const curDur = opts.currentDurationMs && opts.currentDurationMs > 0 ? opts.currentDurationMs : null;
  const nextDur = opts.nextDurationMs && opts.nextDurationMs > 0 ? opts.nextDurationMs : null;
  const minDur = curDur && nextDur ? Math.min(curDur, nextDur) : curDur;
  const effectiveMs =
    minDur !== null && minDur >= 6000 ? Math.min(sec * 1000, Math.floor(minDur * 0.35)) : 0;

  if (effectiveMs <= 0) {
    return {
      requestedSec: sec,
      effectiveMs: 0,
      mode: 'gapless',
      label: 'Durasi lagu terlalu pendek atau tidak diketahui (gapless)',
    };
  }
  return {
    requestedSec: sec,
    effectiveMs,
    mode: 'dual_source_crossfade',
    label: `Crossfade 2 sumber (${(effectiveMs / 1000).toFixed(1)} dtk tumpang tindih)`,
  };
}

export function computeNormalizationGain(opts: {
  enabled: boolean;
  replayGainDb?: number | null;
  replayGainPeak?: number | null;
  measuredRmsDbfs?: number | null;
  measuredPeakLinear?: number | null;
}): NormalizationDecision {
  if (!opts.enabled) {
    return {
      appliedGainDb: 0,
      appliedLinearGain: 1,
      headroomClamped: false,
      source: 'disabled',
      statusLabel: 'Normalisasi nonaktif (gain asli 0.0 dB)',
    };
  }

  let rawGainDb: number;
  let knownPeak: number | null;
  let source: NormalizationSource;

  if (typeof opts.replayGainDb === 'number' && Number.isFinite(opts.replayGainDb)) {
    rawGainDb = Math.max(-18, Math.min(6, opts.replayGainDb));
    knownPeak =
      typeof opts.replayGainPeak === 'number' && Number.isFinite(opts.replayGainPeak) && opts.replayGainPeak > 0
        ? opts.replayGainPeak
        : null;
    source = 'replay_gain';
  } else if (typeof opts.measuredRmsDbfs === 'number' && Number.isFinite(opts.measuredRmsDbfs)) {
    rawGainDb = Math.max(-18, Math.min(6, TARGET_RMS_DBFS - opts.measuredRmsDbfs));
    knownPeak =
      typeof opts.measuredPeakLinear === 'number' && Number.isFinite(opts.measuredPeakLinear) && opts.measuredPeakLinear > 0
        ? opts.measuredPeakLinear
        : null;
    source = 'measured_rms';
  } else {
    return {
      appliedGainDb: 0,
      appliedLinearGain: 1,
      headroomClamped: false,
      source: 'no_loudness_data',
      statusLabel: 'Data loudness tidak tersedia (gain asli dipertahankan)',
    };
  }

  let linear = Math.pow(10, rawGainDb / 20);
  let clamped = false;
  if (knownPeak !== null) {
    const maxSafe = HEADROOM_PEAK_CEILING / knownPeak;
    if (linear > maxSafe) {
      linear = maxSafe;
      clamped = true;
    }
  } else if (linear > 1) {
    linear = 1;
    clamped = true;
  }

  const appliedDb = 20 * Math.log10(Math.max(1e-6, linear));
  const suffix = clamped ? ' · headroom aman' : '';
  const sign = appliedDb >= 0 ? '+' : '';
  const statusLabel =
    source === 'replay_gain'
      ? `ReplayGain ${sign}${appliedDb.toFixed(1)} dB${suffix}`
      : `Loudness terukur ${sign}${appliedDb.toFixed(1)} dB${suffix}`;

  return {
    appliedGainDb: Math.round(appliedDb * 100) / 100,
    appliedLinearGain: linear,
    headroomClamped: clamped,
    source,
    statusLabel,
  };
}

export function playbackQuality(
  info: InspectedAudioFormat | null,
  fallbackCodec?: string | null,
  fallbackRate?: number | null,
  totalBytes?: number | null,
  mediaDurationMs?: number | null,
): string | null {
  const clean = (raw?: string | null) => raw?.trim().toUpperCase() || '';
  const codec = clean(info?.codec) || clean(fallbackCodec);
  if (['FLAC', 'ALAC', 'PCM'].includes(codec)) return `${codec} Lossless`;
  const name = ['UNKNOWN', 'NULL', 'AUDIO'].includes(codec) ? '' : codec;
  const rate = info?.bitrateKbps || (codec === clean(fallbackCodec) ? fallbackRate : null);
  const estimate = totalBytes && totalBytes > 0 && mediaDurationMs && mediaDurationMs > 0
    ? Math.round(totalBytes * 8 / mediaDurationMs) : 0;
  const label = rate && Number.isFinite(rate) && rate > 0 ? `${Math.round(rate)} kbps`
    : estimate > 0 && Number.isFinite(estimate) ? `≈${estimate} kbps` : '';
  return [name, label].filter(Boolean).join(' · ') || null;
}

export function formatStreamSpecReadout(info: InspectedAudioFormat | null | undefined, fallbackCodec?: string | null, fallbackBitrate?: number | null): string | null {
  const codec = info?.codec ?? fallbackCodec ?? null;
  const bitrate = info?.bitrateKbps ?? fallbackBitrate ?? null;
  const sr = info?.sampleRateHz ?? null;
  const bits = info?.bitDepth ?? null;
  const parts: string[] = [];
  if (codec && codec.trim()) parts.push(codec.trim().toUpperCase());
  if (bitrate && bitrate > 0) parts.push(`${Math.round(bitrate)} kbps`);
  if (sr && sr > 0) {
    parts.push(sr % 1000 === 0 ? `${sr / 1000} kHz` : `${(sr / 1000).toFixed(1)} kHz`);
  }
  if (bits && bits > 0) parts.push(`${bits}-bit`);
  return parts.length > 0 ? parts.join(' · ') : null;
}

export function formatDeviceOutputReadout(outputLabel: string | null | undefined, sampleRateHz: number | null | undefined): string {
  const name = (outputLabel ?? '').trim() || 'Output Default';
  if (sampleRateHz && sampleRateHz > 0) {
    const sr = sampleRateHz % 1000 === 0 ? `${sampleRateHz / 1000} kHz` : `${(sampleRateHz / 1000).toFixed(1)} kHz`;
    return `${name} · ${sr}`;
  }
  return name;
}

export function normalizeOutputPresetKey(rawOutputId: string | null | undefined): string {
  const clean = (rawOutputId ?? '').trim().toLowerCase().replace(/[^a-z0-9_-]+/g, '_');
  return clean && clean !== 'default' ? clean : 'default';
}

export function readPcm16WavBuffer(bytes: Uint8Array): { sampleRate: number; channels: number; mono: Float32Array } | null {
  if (bytes.byteLength < 44) return null;
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const str = (off: number, len: number) =>
    String.fromCharCode(...bytes.slice(off, off + len));
  if (str(0, 4) !== 'RIFF' || str(8, 4) !== 'WAVE') return null;

  let pos = 12;
  let sampleRate = 0;
  let channels = 0;
  let bitsPerSample = 0;
  let dataStart = -1;
  let dataLen = 0;

  while (pos + 8 <= bytes.byteLength) {
    const id = str(pos, 4);
    const size = view.getUint32(pos + 4, true);
    const body = pos + 8;
    if (body + size > bytes.byteLength) break;
    if (id === 'fmt ' && size >= 16) {
      const fmtCode = view.getUint16(body, true);
      if (fmtCode !== 1) return null;
      channels = view.getUint16(body + 2, true);
      sampleRate = view.getUint32(body + 4, true);
      bitsPerSample = view.getUint16(body + 14, true);
    } else if (id === 'data') {
      dataStart = body;
      dataLen = size;
    }
    pos = body + size + (size % 2);
  }

  if (sampleRate <= 0 || channels <= 0 || bitsPerSample !== 16 || dataStart < 0) return null;
  const frameBytes = channels * 2;
  const frameCount = Math.floor(dataLen / frameBytes);
  const mono = new Float32Array(frameCount);
  for (let f = 0; f < frameCount; f += 1) {
    let sum = 0;
    for (let ch = 0; ch < channels; ch += 1) {
      sum += view.getInt16(dataStart + f * frameBytes + ch * 2, true) / 32768;
    }
    mono[f] = sum / channels;
  }
  return { sampleRate, channels, mono };
}

function goertzelAmplitude(samples: Float32Array, start: number, end: number, sr: number, targetHz: number): number {
  const n = end - start;
  if (n <= 0 || sr <= 0) return 0;
  const k = Math.floor(0.5 + (n * targetHz) / sr);
  const omega = (2 * Math.PI * k) / n;
  const coeff = 2 * Math.cos(omega);
  let q1 = 0;
  let q2 = 0;
  for (let i = start; i < end; i += 1) {
    const q0 = coeff * q1 - q2 + samples[i];
    q2 = q1;
    q1 = q0;
  }
  const power = Math.max(0, q1 * q1 + q2 * q2 - q1 * q2 * coeff);
  return (2 * Math.sqrt(power)) / n;
}

export function measureTwoWavCrossfadeBuffers(
  wavABytes: Uint8Array,
  wavBBytes: Uint8Array,
  requestedCrossfadeSec: number,
  toneAHertz: number,
  toneBHertz: number,
): WavCrossfadeMeasurement | null {
  const a = readPcm16WavBuffer(wavABytes);
  const b = readPcm16WavBuffer(wavBBytes);
  if (!a || !b || a.sampleRate !== b.sampleRate) return null;
  const sr = a.sampleRate;
  const durA = Math.floor((a.mono.length * 1000) / sr);
  const durB = Math.floor((b.mono.length * 1000) / sr);
  const plan = planCrossfadeTransition({
    requestedSec: requestedCrossfadeSec,
    currentDurationMs: durA,
    nextDurationMs: durB,
    isLive: false,
    nextIsLive: false,
    sleepEndOfTrack: false,
    deviceHandoff: false,
    dualSourceSupported: true,
  });

  const overlapSamples = Math.min(
    a.mono.length,
    b.mono.length,
    Math.round((plan.effectiveMs / 1000) * sr),
  );
  const totalSamples = a.mono.length + b.mono.length - overlapSamples;
  const bStart = a.mono.length - overlapSamples;
  const mixed = new Float32Array(totalSamples);

  for (let i = 0; i < a.mono.length; i += 1) {
    const gA = overlapSamples > 0 && i >= bStart ? 1 - (i - bStart) / overlapSamples : 1;
    mixed[i] += a.mono[i] * gA;
  }
  for (let j = 0; j < b.mono.length; j += 1) {
    const gB = overlapSamples > 0 && j < overlapSamples ? j / overlapSamples : 1;
    mixed[bStart + j] += b.mono[j] * gB;
  }

  let peakLinear = 0;
  for (let i = 0; i < mixed.length; i += 1) {
    const absVal = Math.abs(mixed[i]);
    if (absVal > peakLinear) peakLinear = absVal;
  }

  const radius = Math.min(Math.floor(sr / 10), bStart, totalSamples - bStart);
  let maxSilent = 0;
  let curSilent = 0;
  for (let i = Math.max(0, bStart - radius); i < Math.min(totalSamples, bStart + radius); i += 1) {
    if (Math.abs(mixed[i]) < 1e-4) {
      curSilent += 1;
      if (curSilent > maxSilent) maxSilent = curSilent;
    } else {
      curSilent = 0;
    }
  }
  const measuredGapMs = maxSilent >= Math.floor(sr / 100) ? Math.floor((maxSilent * 1000) / sr) : 0;

  let signalAInOverlap = false;
  let signalBInOverlap = false;
  let measuredOverlapMs = 0;
  if (overlapSamples > 0) {
    const midStart = bStart + Math.floor(overlapSamples / 4);
    const midEnd = Math.min(totalSamples, bStart + Math.floor((overlapSamples * 3) / 4));
    const ampA = goertzelAmplitude(mixed, midStart, midEnd, sr, toneAHertz);
    const ampB = goertzelAmplitude(mixed, midStart, midEnd, sr, toneBHertz);
    signalAInOverlap = ampA > 0.05;
    signalBInOverlap = ampB > 0.05;
    if (signalAInOverlap && signalBInOverlap) {
      measuredOverlapMs = Math.floor((overlapSamples * 1000) / sr);
    }
  }

  const totalDurationMs = Math.floor((totalSamples * 1000) / sr);
  return {
    requestedSec: plan.requestedSec,
    effectiveOverlapMs: plan.effectiveMs,
    measuredGapMs,
    measuredOverlapMs,
    fadeApplied: overlapSamples > 0,
    totalDurationMs,
    peakLinear,
    signalAInOverlap,
    signalBInOverlap,
    queueTransitions: 1,
    recordedActiveListeningMs: totalDurationMs,
  };
}
