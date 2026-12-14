import test from 'node:test';
import assert from 'node:assert/strict';
import {
  cleanLyricLineText,
  cycleRepeatMode,
  findActiveLyricIndex,
  formatBytes,
  formatDuration,
  formatRelativeTime,
  getActiveWordIndex,
  interpolatePositionMs,
  parseLrcLyrics,
  resolvePlaybackUrl,
} from '../src/utils/syncLogic.ts';

test('parseLrcLyrics and findActiveLyricIndex work accurately', () => {
  const lrc = '[00:05.50] Line One\n[00:12.00] Line Two\n[00:25.25] Line Three';
  const parsed = parseLrcLyrics(lrc);
  assert.equal(parsed.length, 3);
  assert.equal(parsed[0].timeMs, 5500);
  assert.equal(findActiveLyricIndex(parsed, 4000), -1);
  assert.equal(findActiveLyricIndex(parsed, 6000), 0);
  assert.equal(findActiveLyricIndex(parsed, 15000), 1);
  assert.equal(findActiveLyricIndex(parsed, 30000), 2);
});

test('interpolatePositionMs advances smoothly when playing', () => {
  const track = {
    id: 'a1',
    source: 'audius',
    title: 'Song',
    artist: 'Artist',
    album: null,
    artworkUrl: null,
    streamUrl: 'https://example.com/a.mp3',
    downloadUrl: null,
    canDownload: false,
    formatLabel: 'MP3',
    durationMs: 60000,
    isLive: false,
    fileExt: 'mp3',
  };
  const pos = interpolatePositionMs(
    {
      activeOutputDeviceId: 'd1',
      currentTrack: track,
      isPlaying: true,
      positionMs: 10000,
      updatedAtEpochMs: 100000,
      volume: 1,
      queue: [],
      devices: [],
      eq: { presetName: 'Flat', bandsDb: [] },
    },
    105000,
  );
  assert.equal(pos, 15000);
});

test('resolvePlaybackUrl prefers offline route when downloaded', () => {
  const track = {
    id: 'archive:demo/test.flac',
    source: 'archive_flac',
    title: 'Hi-Res',
    artist: 'Band',
    album: null,
    artworkUrl: null,
    streamUrl: 'https://archive.org/download/demo/test.flac',
    downloadUrl: 'https://archive.org/download/demo/test.flac',
    canDownload: true,
    formatLabel: 'FLAC',
    durationMs: null,
    isLive: false,
    fileExt: 'flac',
  };
  const offlineSet = new Set(['archive:demo/test.flac']);
  assert.equal(
    resolvePlaybackUrl(track, 'http://192.168.1.5:8787', offlineSet),
    'http://192.168.1.5:8787/api/offline/file?id=archive%3Ademo%2Ftest.flac',
  );
  assert.equal(
    resolvePlaybackUrl(track, 'http://192.168.1.5:8787', new Set()),
    'http://192.168.1.5:8787/api/proxy-stream?url=https%3A%2F%2Farchive.org%2Fdownload%2Fdemo%2Ftest.flac',
  );
  assert.equal(formatDuration(125000), '2:05');
  assert.equal(formatDuration(5206000), '1:26:46');
  assert.equal(formatBytes(1536), '1.5 KB');
});

test('cycleRepeatMode and formatRelativeTime behave cleanly', () => {
  assert.equal(cycleRepeatMode('off'), 'all');
  assert.equal(cycleRepeatMode('all'), 'one');
  assert.equal(cycleRepeatMode('one'), 'off');

  const base = Date.parse('2026-12-03T12:00:00Z');
  assert.equal(formatRelativeTime('2026-12-03T11:59:30Z', base), 'Baru saja');
  assert.equal(formatRelativeTime('2026-12-03T11:45:00Z', base), '15 mnt lalu');
  assert.equal(formatRelativeTime('2026-12-03T09:00:00Z', base), '3 jam lalu');
});

test('word-by-word karaoke timing cleans tags and highlights active word', () => {
  assert.equal(cleanLyricLineText('[Chorus] ♪ Termangu   hatiku ♪'), 'Termangu hatiku');

  const lrc = '[00:10.00] [Chorus] Termangu hatiku\n[00:13.00] Menatap langkahmu';
  const lines = parseLrcLyrics(lrc);
  assert.equal(lines.length, 2);
  assert.equal(lines[0].text, 'Termangu hatiku');
  assert.equal(lines[0].words.length, 2);
  assert.equal(lines[0].words[0].text, 'Termangu');
  assert.equal(lines[0].words[1].text, 'hatiku');

  assert.equal(getActiveWordIndex(lines[0], 10200), 0);
  assert.equal(getActiveWordIndex(lines[0], 12200), 1);
});
