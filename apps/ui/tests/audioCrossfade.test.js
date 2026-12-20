import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {
  computeNormalizationGain,
  formatDeviceOutputReadout,
  formatStreamSpecReadout,
  HEADROOM_PEAK_CEILING,
  measureTwoWavCrossfadeBuffers,
  normalizeOutputPresetKey,
  planCrossfadeTransition,
} from '../src/utils/audioProcessing.ts';

function buildSineWav(sampleRate, durationSec, freqHz, amplitude) {
  const totalFrames = sampleRate * durationSec;
  const dataBytes = totalFrames * 2;
  const buf = new ArrayBuffer(44 + dataBytes);
  const view = new DataView(buf);
  const writeStr = (off, s) => {
    for (let i = 0; i < s.length; i += 1) view.setUint8(off + i, s.charCodeAt(i));
  };
  writeStr(0, 'RIFF');
  view.setUint32(4, 36 + dataBytes, true);
  writeStr(8, 'WAVE');
  writeStr(12, 'fmt ');
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true); // PCM
  view.setUint16(22, 1, true); // mono
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, sampleRate * 2, true);
  view.setUint16(32, 2, true);
  view.setUint16(34, 16, true);
  writeStr(36, 'data');
  view.setUint32(40, dataBytes, true);
  for (let n = 0; n < totalFrames; n += 1) {
    const t = n / sampleRate;
    const sample = Math.max(-1, Math.min(1, amplitude * Math.sin(2 * Math.PI * freqHz * t)));
    view.setInt16(44 + n * 2, Math.round(sample * 32767), true);
  }
  return new Uint8Array(buf);
}

test('B2 two local WAV files: 0s gapless has 0ms gap/overlap/fade; 3s produces verified 3000ms dual-source overlap', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'enwave-b2-wav-'));
  try {
    const wavAPath = path.join(dir, 'signal_a_440hz.wav');
    const wavBPath = path.join(dir, 'signal_b_880hz.wav');
    fs.writeFileSync(wavAPath, buildSineWav(48_000, 10, 440, 0.5));
    fs.writeFileSync(wavBPath, buildSineWav(48_000, 10, 880, 0.5));

    const bytesA = new Uint8Array(fs.readFileSync(wavAPath));
    const bytesB = new Uint8Array(fs.readFileSync(wavBPath));

    // 0s -> Gapless
    const m0 = measureTwoWavCrossfadeBuffers(bytesA, bytesB, 0, 440, 880);
    assert.ok(m0);
    assert.equal(m0.requestedSec, 0);
    assert.equal(m0.measuredGapMs, 0);
    assert.equal(m0.measuredOverlapMs, 0);
    assert.equal(m0.fadeApplied, false);
    assert.equal(m0.totalDurationMs, 20_000);
    assert.equal(m0.queueTransitions, 1);
    assert.equal(m0.recordedActiveListeningMs, 20_000);

    // 3s -> Genuine 3000ms overlap with both 440Hz and 880Hz simultaneously active, headroom safe, no double-count
    const m3 = measureTwoWavCrossfadeBuffers(bytesA, bytesB, 3, 440, 880);
    assert.ok(m3);
    assert.equal(m3.requestedSec, 3);
    assert.equal(m3.measuredGapMs, 0);
    assert.equal(m3.measuredOverlapMs, 3_000);
    assert.equal(m3.fadeApplied, true);
    assert.equal(m3.signalAInOverlap, true);
    assert.equal(m3.signalBInOverlap, true);
    assert.equal(m3.totalDurationMs, 17_000);
    assert.ok(m3.peakLinear <= HEADROOM_PEAK_CEILING);
    assert.equal(m3.queueTransitions, 1);
    assert.equal(m3.recordedActiveListeningMs, 17_000);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('B2 crossfade guards, ReplayGain headroom safety, honest stream vs device format, and per-output EQ keys', () => {
  // Guards
  assert.equal(
    planCrossfadeTransition({
      requestedSec: 5,
      currentDurationMs: 200_000,
      nextDurationMs: 200_000,
      isLive: true,
      nextIsLive: false,
      sleepEndOfTrack: false,
      deviceHandoff: false,
      dualSourceSupported: true,
    }).effectiveMs,
    0,
  );
  assert.equal(
    planCrossfadeTransition({
      requestedSec: 5,
      currentDurationMs: 200_000,
      nextDurationMs: 200_000,
      isLive: false,
      nextIsLive: false,
      sleepEndOfTrack: true,
      deviceHandoff: false,
      dualSourceSupported: true,
    }).effectiveMs,
    0,
  );
  assert.equal(
    planCrossfadeTransition({
      requestedSec: 5,
      currentDurationMs: 200_000,
      nextDurationMs: 200_000,
      isLive: false,
      nextIsLive: false,
      sleepEndOfTrack: false,
      deviceHandoff: true,
      dualSourceSupported: true,
    }).effectiveMs,
    0,
  );
  assert.equal(
    planCrossfadeTransition({
      requestedSec: 5,
      currentDurationMs: 200_000,
      nextDurationMs: 200_000,
      isLive: false,
      nextIsLive: false,
      sleepEndOfTrack: false,
      deviceHandoff: false,
      dualSourceSupported: false,
    }).mode,
    'single_source_fade',
  );

  // Normalization without data preserves original 0 dB / 1.0 linear
  const noData = computeNormalizationGain({ enabled: true });
  assert.equal(noData.source, 'no_loudness_data');
  assert.equal(noData.appliedLinearGain, 1);
  assert.equal(noData.appliedGainDb, 0);

  // ReplayGain positive boost is clamped by peak headroom ceiling (0.98)
  const rgClamped = computeNormalizationGain({
    enabled: true,
    replayGainDb: 5.0,
    replayGainPeak: 0.95,
  });
  assert.equal(rgClamped.source, 'replay_gain');
  assert.equal(rgClamped.headroomClamped, true);
  assert.ok(rgClamped.appliedLinearGain * 0.95 <= HEADROOM_PEAK_CEILING + 1e-6);

  // Stream vs Device output format separation
  assert.equal(formatStreamSpecReadout(null, null, null), null);
  assert.equal(
    formatStreamSpecReadout({ codec: 'flac', bitrateKbps: 912, sampleRateHz: 44100, bitDepth: 16 }),
    'FLAC · 912 kbps · 44.1 kHz · 16-bit',
  );
  assert.equal(formatDeviceOutputReadout('Speaker Windows', 48000), 'Speaker Windows · 48 kHz');

  // Output EQ key normalization
  assert.equal(normalizeOutputPresetKey('Bluetooth WH-1000XM5'), 'bluetooth_wh-1000xm5');
  assert.equal(normalizeOutputPresetKey(''), 'default');
});
