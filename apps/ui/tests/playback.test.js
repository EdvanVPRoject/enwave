import test from 'node:test';
import assert from 'node:assert/strict';
import { ListeningTracker } from '../src/utils/listening.ts';
import { playbackQuality } from '../src/utils/audioProcessing.ts';

test('source quality prefers measured format, not an advertised rate or output sample rate', () => {
  assert.equal(playbackQuality({codec:'flac', bitrateKbps:750}), 'FLAC Lossless');
  assert.equal(playbackQuality({codec:'ALAC'}), 'ALAC Lossless');
  assert.equal(playbackQuality({codec:'MP3', bitrateKbps:192}, 'FLAC', 960), 'MP3 · 192 kbps');
  assert.equal(playbackQuality({codec:'OPUS'}, 'AAC', 320), 'OPUS');
  assert.equal(playbackQuality({sampleRateHz:48000}, null, null), null);
  assert.equal(playbackQuality(null, null, 128), '128 kbps');
  assert.equal(playbackQuality({codec:'MP3'}, null, null, 3200000, 100000), 'MP3 · ≈256 kbps');
  assert.equal(playbackQuality(null, null, null, 3200000, null), null);
});

test('active time excludes pauses, seeks and stalls and is reported once', () => {
  const timer = new ListeningTracker();
  timer.start({id:'a', title:'A', artist:'Artist'}, 'manual', 0, 0);
  timer.progress(12000, 125000, 12000);
  timer.progress(12000, 125000, 22000);
  timer.progress(80000, 125000, 22200);
  timer.reanchor(80000, 35000);
  timer.progress(89000, 125000, 44000);
  const event = timer.finish('skipped', 1700000000000);
  assert.equal(event.activePlayedMs, 21000);
  assert.equal(event.durationMs, 125000);
  assert.equal(event.origin, 'manual');
  assert.equal(event.endReason, 'skipped');
  assert.equal(timer.finish('stopped', 1700000001000), null);
});

test('restoring silently or clearing statistics leaves no new session behind', () => {
  const timer = new ListeningTracker();
  const track = {id:'a', title:'A', artist:'Artist', durationMs:220000};
  timer.start(track, 'autoplay', 80000, 0);
  assert.equal(timer.finish('stopped', 10000), null);
  timer.start(track, 'collection', 80000, 0);
  timer.progress(109000, null, 29000);
  timer.clear();
  assert.equal(timer.finish('completed', 39000), null);
});
