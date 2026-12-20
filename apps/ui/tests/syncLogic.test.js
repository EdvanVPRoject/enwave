import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  appendAlgorithmicRefillBatch,
  applyShuffleModeToUpcoming,
  canAppendAutoPlayForState,
  cleanLyricLineText,
  computeSimpleWorkKey,
  cycleRepeatMode,
  cycleShuffleMode,
  extractPrimaryArtistName,
  findActiveLyricIndex,
  flowOrderEntries,
  formatBytes,
  formatDuration,
  formatRelativeTime,
  getActiveWordIndex,
  getHonestAudioLabel,
  getTransitionDurationMs,
  interpolatePositionMs,
  isEffectiveAutoPlayEnabled,
  isFlowAvailableForEntries,
  isLongMixTrack,
  isRemixTrack,
  normalizeNowPlayingMode,
  parseLrcLyrics,
  planDesktopHomeSections,
  prepareRestoredDesktopSession,
  removeQueueEntryById,
  resolveLyricsDisplayState,
  resolvePlaybackUrl,
  sanitizeTrackDisplaySafe,
  sanitizeTrackForWire,
  selectForgottenFavorites,
  separatePlayableSearchTracks,
  SessionSaveThrottler,
  shouldAcceptRemoteSyncState,
  shouldCollapseRightPanelInitially,
  shouldTriggerProgressiveRefill,
  startAlgorithmicRadioSession,
  switchNowPlayingModePreservingPlayback,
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

test('A1 queue helpers separate previews, guard autoplay, and remove duplicate entries individually', () => {
  const full = {
    id: 'audius:1',
    source: 'audius',
    title: 'Evaluasi',
    artist: 'Hindia',
    album: null,
    artworkUrl: null,
    streamUrl: 'https://example.com/1.mp3',
    downloadUrl: null,
    canDownload: true,
    formatLabel: 'Streaming',
    durationMs: 210000,
    isLive: false,
    fileExt: 'mp3',
  };
  const preview = {
    ...full,
    id: 'itunes:1',
    source: 'itunes_preview',
    category: 'Cuplikan 30 dtk',
    durationMs: 30000,
  };
  const live = { ...full, id: 'radio:1', isLive: true };

  const split = separatePlayableSearchTracks([full, preview]);
  assert.equal(split.fullTracks.length, 1);
  assert.equal(split.previews.length, 1);

  assert.equal(
    canAppendAutoPlayForState({ autoPlayEnabled: true, currentTrack: full, repeatMode: 'off' }),
    true,
  );
  assert.equal(
    canAppendAutoPlayForState({ autoPlayEnabled: false, currentTrack: full, repeatMode: 'off' }),
    false,
  );
  assert.equal(
    canAppendAutoPlayForState({ autoPlayEnabled: true, currentTrack: live, repeatMode: 'off' }),
    false,
  );
  assert.equal(
    canAppendAutoPlayForState({ autoPlayEnabled: true, currentTrack: full, repeatMode: 'one' }),
    false,
  );
  assert.equal(
    canAppendAutoPlayForState({
      autoPlayEnabled: true,
      currentTrack: full,
      repeatMode: 'off',
      sleepTimerEndOfTrack: true,
    }),
    false,
  );

  const dupEntries = [
    { queueEntryId: 'q-1', track: full, origin: 'manual' },
    { queueEntryId: 'q-2', track: full, origin: 'manual' },
  ];
  const afterRemove = removeQueueEntryById(dupEntries, 'q-1');
  assert.equal(afterRemove.length, 1);
  assert.equal(afterRemove[0].queueEntryId, 'q-2');
});

test('A2 TypeScript filters distinguish remix from long mix, never double-swap title/artist, and use honest labels', () => {
  const __dirname = path.dirname(fileURLToPath(import.meta.url));
  const fixturePath = path.resolve(__dirname, '../../../tests/fixtures/a2_regression_cases.json');
  const fixture = JSON.parse(fs.readFileSync(fixturePath, 'utf8'));

  const djRemixCase = fixture.classification.find((c) => c.name === 'dj_hujan_remix_not_long_mix');
  const adeleCase = fixture.classification.find((c) => c.name === 'set_fire_to_the_rain_adele_not_compilation');

  const djTrack = {
    id: 'audius:dj1',
    source: 'audius',
    title: djRemixCase.title,
    artist: djRemixCase.artist,
    album: null,
    artworkUrl: null,
    streamUrl: 'https://example.com/dj.mp3',
    downloadUrl: null,
    canDownload: false,
    formatLabel: 'Streaming',
    durationMs: djRemixCase.durationMs,
    isLive: false,
    fileExt: 'mp3',
    category: djRemixCase.category,
  };
  assert.equal(isLongMixTrack(djTrack), false, 'DJ Hujan Remix with category Remix / DJ must NOT be treated as long mix');
  assert.equal(isRemixTrack(djTrack), true);

  const adeleTrack = {
    ...djTrack,
    id: 'audius:adele',
    title: adeleCase.title,
    artist: adeleCase.artist,
    category: adeleCase.category,
    durationMs: adeleCase.durationMs,
  };
  assert.equal(isLongMixTrack(adeleTrack), false, 'Set Fire to the Rain must NOT be treated as long mix');
  assert.equal(isRemixTrack(adeleTrack), false);

  // Frontend sanitizeTrackDisplaySafe must NEVER re-swap already-parsed title & artist
  const alreadyParsed = {
    ...djTrack,
    title: 'Evaluasi - Acoustic',
    artist: 'Hindia',
  };
  const sanitized = sanitizeTrackDisplaySafe(alreadyParsed);
  assert.equal(sanitized.title, 'Evaluasi - Acoustic');
  assert.equal(sanitized.artist, 'Hindia');

  // Honest labels: Audius without verified bitrate must NOT claim "320 kbps"
  assert.equal(getHonestAudioLabel(djTrack).includes('320'), false);
  assert.equal(getHonestAudioLabel({ ...djTrack, source: 'itunes_preview', durationMs: 30000 }), 'Cuplikan 30 dtk');
  assert.equal(getHonestAudioLabel({ ...djTrack, source: 'offline' }, true), 'Tersimpan');
});

test('A1 desktop Home planner: right panel initial collapse, full artist identity, onboarding-only Pilihanmu, cross-section dedup, and primary CTA', () => {
  assert.equal(shouldCollapseRightPanelInitially(null, false, 0), true);
  assert.equal(shouldCollapseRightPanelInitially(null, true, 0), false);
  assert.equal(shouldCollapseRightPanelInitially('false', false, 0), false);
  assert.equal(shouldCollapseRightPanelInitially('true', true, 5), true);

  assert.equal(extractPrimaryArtistName('Noah'), 'noah');
  assert.equal(extractPrimaryArtistName('Noah Kahan'), 'noah kahan');
  assert.notEqual(extractPrimaryArtistName('Noah'), extractPrimaryArtistName('Noah Kahan'));

  const mkTrack = (id, title, artist) => ({
    id,
    source: 'audius',
    title,
    artist,
    album: null,
    artworkUrl: `https://img/${id}.jpg`,
    streamUrl: `https://example.com/${id}.mp3`,
    downloadUrl: null,
    canDownload: false,
    formatLabel: 'Streaming',
    durationMs: 200000,
    isLive: false,
    fileExt: 'mp3',
  });

  // 1. Active session -> Lanjutkan with cover and progress
  const active = mkTrack('t1', 'Evaluasi', 'Hindia');
  const withSession = planDesktopHomeSections({
    activeTrack: active,
    activePositionMs: 83000,
    activeDurationMs: 200000,
    history: [],
    favorites: [],
    offlineTracks: [],
    catalogPool: [active],
    forYouCandidates: [],
    discoverCandidates: [],
    onboardingArtists: [],
    isOfflineNoCatalog: false,
  });
  assert.equal(withSession.primaryAction.buttonLabel, 'Lanjutkan');
  assert.equal(withSession.primaryAction.artworkUrl, 'https://img/t1.jpg');
  assert.ok(Math.abs((withSession.primaryAction.progressFraction ?? 0) - 0.415) < 0.01);

  // 2. Onboarding-only artist uses Pilihanmu (not "Karena kamu mendengarkan") & exact full artist match (Noah != Noah Kahan)
  const noah1 = mkTrack('n1', 'Separuh Aku', 'Noah');
  const noah2 = mkTrack('n2', 'Menghapus Jejakmu', 'Noah');
  const kahan = mkTrack('k1', 'Stick Season', 'Noah Kahan');
  const tulus = mkTrack('tu1', 'Hati-Hati di Jalan', 'Tulus');
  const onboardingPlan = planDesktopHomeSections({
    activeTrack: null,
    activePositionMs: 0,
    activeDurationMs: 0,
    history: [],
    favorites: [],
    offlineTracks: [],
    catalogPool: [kahan, noah1, noah2, tulus],
    forYouCandidates: [kahan, noah1, tulus],
    discoverCandidates: [kahan, tulus],
    onboardingArtists: ['Noah'],
    isOfflineNoCatalog: false,
  });
  assert.equal(onboardingPlan.primaryAction.buttonLabel, 'Mulai Wave');
  assert.equal(onboardingPlan.primaryAction.subtitle.toLowerCase().includes('iklan'), false);
  assert.equal(onboardingPlan.isArtistSpotlightOnboardingOnly, true);
  assert.equal(onboardingPlan.artistSpotlightTitle, 'Pilihanmu · Noah');
  assert.equal(onboardingPlan.artistSpotlightTracks.some((t) => t.artist === 'Noah Kahan'), false);
  assert.equal(onboardingPlan.artistSpotlightTracks.length, 2);

  // 3. No work repeated across personal sections
  const allWorks = [
    ...onboardingPlan.recentlyPlayed.map((h) => h.track),
    ...onboardingPlan.forYou,
    ...onboardingPlan.artistSpotlightTracks,
    ...onboardingPlan.discover,
  ].map((t) => computeSimpleWorkKey(t.title, t.artist));
  assert.equal(allWorks.length, new Set(allWorks).size);

  // 4. Offline & empty catalog with downloads directs to Buka Unduhan
  const offlinePlan = planDesktopHomeSections({
    activeTrack: null,
    activePositionMs: 0,
    activeDurationMs: 0,
    history: [],
    favorites: [],
    offlineTracks: [tulus],
    catalogPool: [],
    forYouCandidates: [],
    discoverCandidates: [],
    onboardingArtists: [],
    isOfflineNoCatalog: true,
  });
  assert.equal(offlinePlan.primaryAction.isOfflineFallback, true);
  assert.equal(offlinePlan.primaryAction.buttonLabel, 'Buka Unduhan');
});

test('A2 session persistence throttler (10s cap) and cold-restart paused restore invariants', () => {
  const throttler = new SessionSaveThrottler(10_000);
  assert.equal(throttler.shouldSave('periodic', true, 1000), true);
  throttler.markSaved(1000);
  assert.equal(throttler.shouldSave('periodic', true, 6000), false);
  assert.equal(throttler.shouldSave('periodic', true, 10999), false);
  assert.equal(throttler.shouldSave('periodic', true, 11000), true);
  assert.equal(throttler.shouldSave('periodic', false, 30000), false);
  assert.equal(throttler.shouldSave('pause', false, 2000), true);
  assert.equal(throttler.shouldSave('seek', true, 2500), true);
  assert.equal(throttler.shouldSave('queue_change', true, 2600), true);

  const mkTrack = (id, title, artist, extra = {}) => ({
    id,
    source: 'audius',
    title,
    artist,
    album: null,
    artworkUrl: null,
    streamUrl: `https://example.com/${id}.mp3`,
    downloadUrl: `https://cdn.example.com/${id}.mp3`,
    canDownload: true,
    formatLabel: 'Streaming',
    durationMs: 210_000,
    isLive: false,
    fileExt: 'mp3',
    ...extra,
  });

  const t1 = mkTrack('t1', 'Evaluasi', 'Hindia');
  const t2 = mkTrack('t2', 'Mangu', 'Fourtwnty');

  // Pause at 01:23 (83,000ms) restores PAUSED with exact position and distinct duplicate manual IDs
  const restored = prepareRestoredDesktopSession({
    schemaVersion: 1,
    currentTrack: t1,
    positionMs: 83_000,
    durationMs: 210_000,
    queueEntries: [
      { queueEntryId: 'qe-1', track: t2, origin: 'manual' },
      { queueEntryId: 'qe-2', track: t2, origin: 'manual' },
    ],
    repeatMode: 'all',
    shuffle: false,
    shuffleMode: 'off',
    recommendationMode: 'explore',
    autoPlayEnabled: true,
    sessionKind: 'standard',
    completed: false,
    updatedAtEpochMs: 1_700_000_000_000,
  });
  assert.ok(restored);
  assert.equal(restored.playImmediately, false);
  assert.equal(restored.session.positionMs, 83_000);
  assert.equal(restored.session.queueEntries.length, 2);
  assert.notEqual(
    restored.session.queueEntries[0].queueEntryId,
    restored.session.queueEntries[1].queueEntryId,
  );

  // Completed session at final millisecond does NOT resume at last ms
  const finished = prepareRestoredDesktopSession({
    schemaVersion: 1,
    currentTrack: t1,
    positionMs: 209_200,
    durationMs: 210_000,
    queueEntries: [],
    repeatMode: 'off',
    shuffle: false,
    shuffleMode: 'off',
    recommendationMode: 'balanced',
    autoPlayEnabled: true,
    sessionKind: 'standard',
    completed: false,
    updatedAtEpochMs: 1_700_000_000_000,
  });
  assert.equal(finished, null);

  // Live radio resets position to 0
  const liveRestored = prepareRestoredDesktopSession({
    schemaVersion: 1,
    currentTrack: mkTrack('radio:1', 'Prambors FM', 'Live', { isLive: true, durationMs: 0 }),
    positionMs: 42_000,
    durationMs: 0,
    queueEntries: [],
    repeatMode: 'off',
    shuffle: false,
    shuffleMode: 'off',
    recommendationMode: 'balanced',
    autoPlayEnabled: true,
    sessionKind: 'standard',
    completed: false,
    updatedAtEpochMs: 1_700_000_000_000,
  });
  assert.ok(liveRestored);
  assert.equal(liveRestored.session.positionMs, 0);
  assert.equal(liveRestored.playImmediately, false);

  // Missing offline file preserves manual queue and warns when fallback unavailable
  const missingOffline = prepareRestoredDesktopSession(
    {
      schemaVersion: 1,
      currentTrack: mkTrack('off1', 'Monokrom', 'Tulus', { source: 'offline' }),
      positionMs: 30_000,
      durationMs: 200_000,
      queueEntries: [{ queueEntryId: 'qe-m1', track: t2, origin: 'manual' }],
      repeatMode: 'off',
      shuffle: false,
      shuffleMode: 'off',
      recommendationMode: 'balanced',
      autoPlayEnabled: true,
      sessionKind: 'standard',
      completed: false,
      updatedAtEpochMs: 1_700_000_000_000,
    },
    { offlineTrackAvailable: () => false, fallbackResolver: () => null },
  );
  assert.ok(missingOffline);
  assert.equal(missingOffline.requiresFallbackOnPlay, true);
  assert.ok(missingOffline.warningMessage);
  assert.equal(missingOffline.session.queueEntries[0].queueEntryId, 'qe-m1');
});

test('A3 Smart Shuffle (deterministic RNG): 0/1/2/100 entries, single-artist album, manual pinning, and restore without resurrecting deleted', () => {
  assert.equal(cycleShuffleMode('off'), 'standard');
  assert.equal(cycleShuffleMode('standard'), 'smart');
  assert.equal(cycleShuffleMode('smart'), 'off');

  const seededRng = (seedInit) => {
    let s = seedInit >>> 0;
    return () => {
      s = (Math.imul(1664525, s) + 1013904223) >>> 0;
      return s / 0x100000000;
    };
  };

  const mkTrack = (id, title, artist, workKey = null) => ({
    id,
    source: 'audius',
    title,
    artist,
    album: null,
    artworkUrl: null,
    streamUrl: `https://example.com/${id}.mp3`,
    downloadUrl: null,
    canDownload: false,
    formatLabel: 'Streaming',
    durationMs: 200000,
    isLive: false,
    fileExt: 'mp3',
    workKey,
  });

  // 0, 1, 2 entries
  assert.equal(
    applyShuffleModeToUpcoming({ upcoming: [], mode: 'smart', originalCollectionOrder: [], activeTrack: null, rng: seededRng(1) }).length,
    0,
  );
  const oneEntry = [{ queueEntryId: 'q1', track: mkTrack('1', 'S1', 'A1'), origin: 'collection' }];
  assert.equal(
    applyShuffleModeToUpcoming({ upcoming: oneEntry, mode: 'smart', originalCollectionOrder: ['q1'], activeTrack: null, rng: seededRng(1) })[0].queueEntryId,
    'q1',
  );

  // 100 entries across 10 artists + duplicate manual + autoplay tail
  const col100 = Array.from({ length: 100 }, (_, i) => ({
    queueEntryId: `col-${i}`,
    track: mkTrack(`t${i}`, `Song ${i}`, `Artist ${Math.floor(i / 10) + 1}`),
    origin: 'collection',
  }));
  const origOrder = col100.map((e) => e.queueEntryId);
  const manual = [
    { queueEntryId: 'm-1', track: mkTrack('mdup', 'Manual', 'Tulus'), origin: 'manual' },
    { queueEntryId: 'm-2', track: mkTrack('mdup', 'Manual', 'Tulus'), origin: 'manual' },
  ];
  const auto = [{ queueEntryId: 'a-1', track: mkTrack('auto1', 'Auto', 'Nadin'), origin: 'autoplay' }];
  const active = mkTrack('act', 'Active', 'Artist 1');

  const smart = applyShuffleModeToUpcoming({
    upcoming: [...manual, ...col100, ...auto],
    mode: 'smart',
    originalCollectionOrder: origOrder,
    activeTrack: active,
    rng: seededRng(42),
  });
  assert.equal(smart.length, 103);
  assert.deepEqual(smart.slice(0, 2).map((e) => e.queueEntryId), ['m-1', 'm-2']);
  assert.equal(smart[smart.length - 1].queueEntryId, 'a-1');
  const smartCol = smart.filter((e) => e.origin === 'collection');
  assert.deepEqual(new Set(smartCol.map((e) => e.queueEntryId)), new Set(origOrder));

  let prevArtist = 'Tulus';
  let consecutiveSame = 0;
  for (const e of smartCol) {
    if (e.track.artist === prevArtist) consecutiveSame += 1;
    prevArtist = e.track.artist;
  }
  assert.equal(consecutiveSame, 0);

  // Single-artist album preserves ALL entries
  const singleArtist = Array.from({ length: 6 }, (_, i) => ({
    queueEntryId: `sa-${i}`,
    track: mkTrack(`sa${i}`, `Track ${i}`, 'Hindia'),
    origin: 'collection',
  }));
  const smartSingle = applyShuffleModeToUpcoming({
    upcoming: singleArtist,
    mode: 'smart',
    originalCollectionOrder: singleArtist.map((e) => e.queueEntryId),
    activeTrack: null,
    rng: seededRng(9),
  });
  assert.equal(smartSingle.length, 6);

  // Delete col-5 while shuffled, then switch OFF -> restores original order without resurrecting col-5
  const afterDelete = smart.filter((e) => e.queueEntryId !== 'col-5');
  const restored = applyShuffleModeToUpcoming({
    upcoming: afterDelete,
    mode: 'off',
    originalCollectionOrder: origOrder,
    activeTrack: active,
    rng: seededRng(42),
  });
  assert.deepEqual(
    restored.filter((e) => e.origin === 'collection').map((e) => e.queueEntryId),
    origOrder.filter((id) => id !== 'col-5'),
  );
});

test('A4 Wave, Radio Lagu, Radio Artis (30 transitions + late stale rejection) & 30-day Favorit lama', () => {
  const mkTrack = (id, title, artist) => ({
    id,
    source: 'audius',
    title,
    artist,
    album: null,
    artworkUrl: null,
    streamUrl: `https://example.com/${id}.mp3`,
    downloadUrl: null,
    canDownload: false,
    formatLabel: 'Streaming',
    durationMs: 200_000,
    isLive: false,
    fileExt: 'mp3',
  });

  const catalog = Array.from({ length: 60 }, (_, i) => mkTrack(`c${i + 1}`, `Song ${i + 1}`, `Artist ${(i % 10) + 1}`));

  let st = {
    sessionKind: 'standard',
    sessionSeedLabel: null,
    sessionGeneration: 0,
    globalAutoPlayEnabled: false, // Global autoplay is OFF
    sessionAutoPlayOverride: false,
    candidatesExhausted: false,
    currentTrack: catalog[0],
    manualEntries: [{ queueEntryId: 'man-1', track: mkTrack('m1', 'Keep Me', 'Tulus'), origin: 'manual' }],
    collectionEntries: [
      { queueEntryId: 'col-1', track: catalog[1], origin: 'collection' },
      { queueEntryId: 'col-2', track: catalog[2], origin: 'collection' },
    ],
    autoPlayEntries: [],
  };

  // 1. Radio Lagu on already active track does NOT restart and reports replaced collection count
  const trStart = startAlgorithmicRadioSession(st, {
    kind: 'track_radio',
    seedTrack: catalog[0],
    seedLabel: 'Radio Lagu',
    initialBatch: [{ track: catalog[5], reason: 'Radio Lagu' }],
    preserveCurrentIfSameTrack: true,
  });
  assert.equal(trStart.keptCurrentTrackWithoutRestart, true);
  assert.equal(trStart.replacedCollectionCount, 2);
  assert.equal(trStart.state.globalAutoPlayEnabled, false); // Global preference untouched!
  assert.equal(isEffectiveAutoPlayEnabled(trStart.state), true); // Session continuation active!
  assert.equal(trStart.state.manualEntries[0].track.id, 'm1');

  // 2. Wave -> Radio Lagu -> Radio Artis with Wave's late response rejected
  const wRes = startAlgorithmicRadioSession(trStart.state, { kind: 'wave', seedTrack: catalog[3] });
  const rRes = startAlgorithmicRadioSession(wRes.state, { kind: 'track_radio', seedTrack: catalog[4] });
  const aRes = startAlgorithmicRadioSession(rRes.state, { kind: 'artist_radio', seedTrack: catalog[5] });
  const staleWave = appendAlgorithmicRefillBatch(aRes.state, {
    expectedGeneration: wRes.state.sessionGeneration,
    expectedSeedTrackId: catalog[3].id,
    batch: [{ track: catalog[50], reason: 'Stale Wave' }],
  });
  assert.equal(staleWave.addedCount, 0);

  // 3. Simulate 30 transitions with concurrent duplicate refills & progressive refill check
  st = aRes.state;
  const kinds = ['wave', 'track_radio', 'artist_radio'];
  for (let step = 0; step < 30; step += 1) {
    const kind = kinds[step % 3];
    const seed = catalog[(step + 6) % catalog.length];
    const prevGen = st.sessionGeneration;
    const prevSeedId = st.currentTrack.id;
    const next = startAlgorithmicRadioSession(st, {
      kind,
      seedTrack: seed,
      preserveCurrentIfSameTrack: kind === 'track_radio',
    });
    st = next.state;
    // Reject late refill from previous step
    assert.equal(
      appendAlgorithmicRefillBatch(st, {
        expectedGeneration: prevGen,
        expectedSeedTrackId: prevSeedId,
        batch: [{ track: catalog[(step + 35) % catalog.length] }],
      }).addedCount,
      0,
    );
    assert.equal(shouldTriggerProgressiveRefill(st), true);
    const refill = [{ track: catalog[(step + 15) % catalog.length] }, { track: catalog[(step + 16) % catalog.length] }];
    const r1 = appendAlgorithmicRefillBatch(st, {
      expectedGeneration: st.sessionGeneration,
      expectedSeedTrackId: seed.id,
      batch: refill,
    });
    const r2 = appendAlgorithmicRefillBatch(r1.state, {
      expectedGeneration: r1.state.sessionGeneration,
      expectedSeedTrackId: seed.id,
      batch: refill,
    });
    assert.equal(r2.addedCount, 0, 'Concurrent duplicate refill must not add duplicates');
    st = r2.state;
    assert.equal(st.manualEntries[0].track.id, 'm1', 'Manual queue preserved on every transition');
  }

  // 4. Exhaustion halts further requests cleanly
  const exhausted = appendAlgorithmicRefillBatch(st, {
    expectedGeneration: st.sessionGeneration,
    expectedSeedTrackId: st.currentTrack.id,
    batch: [],
  });
  assert.equal(exhausted.state.candidatesExhausted, true);
  assert.equal(shouldTriggerProgressiveRefill(exhausted.state), false);

  // 5. Favorit lama (>= 30 days) excludes recent & strictly separates unverified timestamps
  const now = Date.parse('2026-12-20T00:00:00Z');
  const oldFav = mkTrack('f1', 'Old Fav', 'Hindia');
  const recentFav = mkTrack('f2', 'Recent Fav', 'Tulus');
  const unknownFav = mkTrack('f3', 'No Timestamp', 'Bernadya');
  const favRes = selectForgottenFavorites(
    [oldFav, recentFav, unknownFav],
    [
      { track: oldFav, lastPlayedAt: new Date(now - 40 * 86_400_000).toISOString() },
      { track: recentFav, lastPlayedAt: new Date(now - 3 * 86_400_000).toISOString() },
    ],
    now,
  );
  assert.deepEqual(favRes.forgotten.map((t) => t.id), ['f1']);
  assert.deepEqual(favRes.unverifiedTimestamp.map((t) => t.id), ['f3']);
});

test('B1 Now Playing mode switching (10x), lyrics states and reduced-motion timings', () => {
  assert.equal(normalizeNowPlayingMode('focus'), 'focus');
  assert.equal(normalizeNowPlayingMode('LYRICS'), 'lyrics');
  assert.equal(normalizeNowPlayingMode('unknown'), 'classic');

  let state = {
    nowPlayingMode: 'classic',
    currentTrackId: 't1',
    positionMs: 64_250,
    isPlaying: true,
    queueIds: ['q1', 'q2', 'q3'],
  };
  const modes = ['lyrics', 'focus', 'classic', 'focus', 'lyrics', 'classic', 'lyrics', 'focus', 'classic', 'lyrics'];
  for (const m of modes) {
    state = switchNowPlayingModePreservingPlayback(state, m);
    assert.equal(state.nowPlayingMode, m);
    assert.equal(state.currentTrackId, 't1');
    assert.equal(state.positionMs, 64_250);
    assert.equal(state.isPlaying, true);
    assert.deepEqual(state.queueIds, ['q1', 'q2', 'q3']);
  }

  assert.equal(resolveLyricsDisplayState({ loading: true, isLive: true, syncedCount: 0, plainLyrics: '' }), 'live_radio');
  assert.equal(resolveLyricsDisplayState({ loading: true, isLive: false, syncedCount: 0, plainLyrics: '' }), 'loading');
  assert.equal(resolveLyricsDisplayState({ loading: false, isLive: false, syncedCount: 8, plainLyrics: 'a' }), 'synced');
  assert.equal(resolveLyricsDisplayState({ loading: false, isLive: false, syncedCount: 0, plainLyrics: 'teks biasa' }), 'unsynced');
  assert.equal(resolveLyricsDisplayState({ loading: false, isLive: false, syncedCount: 0, plainLyrics: '' }), 'unavailable');

  assert.equal(getTransitionDurationMs(true), 0);
  assert.equal(getTransitionDurationMs(false), 160);
  assert.equal(getTransitionDurationMs(false, 50), 120);
  assert.equal(getTransitionDurationMs(false, 400), 220);
});

test('B3 Flow ordering (verified BPM/energy vs Smart fallback) and bounded prefetch cancellation', async () => {
  const { DesktopPrefetchBudgetController } = await import('../src/utils/prefetchBudget.ts');

  const mkEntry = (i, bpm, energy, verified = true, origin = 'collection') => ({
    queueEntryId: `qe-b3-${i}`,
    origin,
    track: {
      id: `b3-${i}`,
      source: 'audius',
      title: `Track ${i}`,
      artist: `Artist ${i % 5}`,
      album: null,
      artworkUrl: null,
      streamUrl: `https://example.com/b3-${i}.mp3`,
      downloadUrl: null,
      canDownload: false,
      formatLabel: 'Streaming',
      durationMs: 195_000,
      isLive: false,
      fileExt: 'mp3',
      audioFeatures: verified
        ? { tempoBpm: bpm, energy, source: 'local_pcm_analysis', algorithmVersion: 1 }
        : undefined,
    },
  });

  const bpms = [72, 154, 86, 136, 94, 162, 108, 122, 78, 144];
  const energies = [0.2, 0.9, 0.35, 0.78, 0.42, 0.94, 0.56, 0.68, 0.28, 0.82];
  const verified = bpms.map((b, i) => mkEntry(i, b, energies[i], true));

  assert.equal(isFlowAvailableForEntries(verified), true);
  assert.equal(cycleShuffleMode('smart', true, true), 'flow');
  assert.equal(cycleShuffleMode('smart', true, false), 'off');

  const mulberry32 = (seed) => {
    let a = seed;
    return () => {
      a |= 0;
      a = (a + 0x6d2b79f5) | 0;
      let t = Math.imul(a ^ (a >>> 15), 1 | a);
      t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
      return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
  };

  const flowRes = flowOrderEntries(verified, { rng: mulberry32(42) });
  assert.equal(flowRes.usedFlow, true);
  const randRes = applyShuffleModeToUpcoming({
    upcoming: verified,
    mode: 'standard',
    originalCollectionOrder: verified.map((e) => e.queueEntryId),
    activeTrack: null,
    rng: mulberry32(42),
  });

  const avgDelta = (list) => {
    let sum = 0;
    for (let i = 1; i < list.length; i += 1) {
      sum += Math.abs(list[i].track.audioFeatures.tempoBpm - list[i - 1].track.audioFeatures.tempoBpm);
    }
    return sum / (list.length - 1);
  };
  assert.ok(avgDelta(flowRes.entries) < avgDelta(randRes));

  // Unverified fixture falls back cleanly to Smart Shuffle
  const unverified = bpms.map((_, i) => mkEntry(i + 20, 120, 0.5, false));
  assert.equal(isFlowAvailableForEntries(unverified), false);
  const fallback = flowOrderEntries(unverified, { rng: mulberry32(99) });
  assert.equal(fallback.usedFlow, false);
  assert.ok(fallback.fallbackReason);

  // Bounded prefetch cancellation on constrained network & autoplay OFF guard
  const budget = new DesktopPrefetchBudgetController();
  const autoQ = [mkEntry(101, 100, 0.5, false, 'autoplay'), mkEntry(102, 110, 0.5, false, 'autoplay')];
  const manualPick = mkEntry(201, 100, 0.5, false, 'manual');

  const r1 = budget.reconcile({
    queueGeneration: 1,
    upcoming: autoQ,
    policy: { preferredQuality: 'max', isMeteredOrConstrained: false, isOffline: false, effectiveAutoPlayEnabled: true },
  });
  assert.equal(r1.shouldPrefetchAudio, true);
  assert.equal(r1.targetEntryId, 'qe-b3-101');
  assert.equal(budget.startedCount, 1);

  // Queue change cancels active request
  budget.reconcile({
    queueGeneration: 2,
    upcoming: [manualPick, ...autoQ],
    policy: { preferredQuality: 'max', isMeteredOrConstrained: false, isOffline: false, effectiveAutoPlayEnabled: true },
  });
  assert.equal(budget.cancelledCount, 1);

  // Constrained network cancels active & disallows audio prefetch
  const rConstrained = budget.reconcile({
    queueGeneration: 2,
    upcoming: [manualPick],
    policy: { preferredQuality: 'standard', isMeteredOrConstrained: true, isOffline: false, effectiveAutoPlayEnabled: true },
  });
  assert.equal(rConstrained.shouldPrefetchAudio, false);
  assert.equal(budget.cancelledCount, 2);

  // Auto-play OFF: blocks autoplay prefetch, allows user manual pick
  const rAutoOff = budget.reconcile({
    queueGeneration: 3,
    upcoming: autoQ,
    policy: { preferredQuality: 'max', isMeteredOrConstrained: false, isOffline: false, effectiveAutoPlayEnabled: false },
  });
  assert.equal(rAutoOff.shouldPrefetchAudio, false);
  const rManualOk = budget.reconcile({
    queueGeneration: 3,
    upcoming: [manualPick],
    policy: { preferredQuality: 'max', isMeteredOrConstrained: false, isOffline: false, effectiveAutoPlayEnabled: false },
  });
  assert.equal(rManualOk.shouldPrefetchAudio, true);
  assert.equal(rManualOk.targetEntryId, 'qe-b3-201');
});

test('B4 EnWave Recall local aggregator: empty, midnight/month split, handoff dedup, unknown genre & no div-by-zero', async () => {
  const { aggregateRecallLocal } = await import('../src/utils/recallLogic.ts');

  const tzOffsetMin = 420; // UTC+7 WIB
  const localEpoch = (y, m, d, hh, mm) => Date.UTC(y, m - 1, d, hh, mm, 0) - tzOffsetMin * 60_000;
  const now = localEpoch(2026, 12, 15, 14, 0);

  // 1) Empty data
  const empty = aggregateRecallLocal({ rows: [], window: 'month', nowEpochMs: now, tzOffsetMin });
  assert.equal(empty.totalActiveMs, 0);
  assert.equal(empty.totalValidPlays, 0);
  assert.equal(empty.monthOverMonthDeltaPct, null);
  assert.equal(empty.knownGenres.length, 0);

  // 2) Midnight + month crossing (Nov 30 23:55 -> Dec 1 00:05 = 600_000 ms) + handoff duplicate + replay + unknown genre
  const dec1_0005 = localEpoch(2026, 12, 1, 0, 5);
  const dec10_1400 = localEpoch(2026, 12, 10, 14, 0);
  const rows = [
    {
      id: 1,
      trackId: 't1',
      workKey: 'hindia::evaluasi',
      title: 'Evaluasi',
      artist: 'Hindia',
      artistNorm: 'hindia',
      genreRaw: 'INDIE_ID',
      activePlayedMs: 600_000,
      durationMs: 210_000,
      endReason: 'completed',
      endedAtEpochMs: dec1_0005,
    },
    {
      id: 2,
      trackId: 't1',
      workKey: 'hindia::evaluasi',
      title: 'Evaluasi',
      artist: 'Hindia',
      artistNorm: 'hindia',
      genreRaw: 'INDIE_ID',
      activePlayedMs: 600_000,
      durationMs: 210_000,
      endReason: 'completed',
      endedAtEpochMs: dec1_0005 + 1_200,
    },
    {
      id: 3,
      trackId: 't1',
      workKey: 'hindia::evaluasi',
      title: 'Evaluasi',
      artist: 'Hindia',
      artistNorm: 'hindia',
      genreRaw: 'INDIE_ID',
      activePlayedMs: 180_000,
      durationMs: 210_000,
      endReason: 'completed',
      endedAtEpochMs: dec10_1400,
    },
    {
      id: 4,
      trackId: 't2',
      workKey: 'ambient::short',
      title: 'Short Interlude',
      artist: 'Ambient',
      artistNorm: 'ambient',
      genreRaw: 'UNKNOWN',
      activePlayedMs: 11_000,
      durationMs: 15_000,
      endReason: 'completed',
      endedAtEpochMs: dec10_1400 + 60_000,
    },
    {
      id: 5,
      trackId: 't3',
      workKey: 'tulus::skip',
      title: 'Quick Skip',
      artist: 'Tulus',
      artistNorm: 'tulus',
      genreRaw: null,
      activePlayedMs: 12_000,
      durationMs: 200_000,
      endReason: 'skipped',
      endedAtEpochMs: dec10_1400 + 120_000,
    },
    {
      id: 6,
      trackId: 't4',
      workKey: 'err::fail',
      title: 'Failed',
      artist: 'Broken',
      artistNorm: 'broken',
      genreRaw: 'POP_ID',
      activePlayedMs: 45_000,
      durationMs: 200_000,
      endReason: 'failed',
      endedAtEpochMs: dec10_1400 + 180_000,
    },
  ];

  const summary = aggregateRecallLocal({
    rows,
    window: 'month',
    nowEpochMs: now,
    tzOffsetMin,
    oldestLegacyHistoryMs: localEpoch(2026, 10, 1, 10, 0),
  });
  assert.equal(summary.totalActiveMs, 503_000);
  assert.equal(summary.previousMonthActiveMs, 300_000);
  assert.equal(summary.monthOverMonthDeltaPct, 67.7);
  assert.equal(summary.totalValidPlays, 3);
  assert.equal(summary.totalReplays, 1);
  assert.equal(summary.hourlyActiveMs[0], 300_000);
  assert.equal(summary.knownGenres.length, 1);
  assert.equal(summary.knownGenres[0].genre, 'Indie');
  assert.equal(summary.hasLegacyAggregateOnlyHistory, true);
});

test('B5 device handoff wire sanitization strips private local paths and rejects stale stateSeq messages', () => {
  const localTrack = {
    id: 'audius:loc9',
    source: 'offline',
    title: 'Evaluasi',
    artist: 'Hindia',
    album: null,
    artworkUrl: null,
    streamUrl: 'E:\\Music\\evaluasi.flac',
    downloadUrl: 'https://cdn.example.com/evaluasi.mp3',
    canDownload: true,
    formatLabel: 'Tersimpan',
    durationMs: 210_000,
    isLive: false,
    fileExt: 'flac',
  };
  const safe = sanitizeTrackForWire(localTrack);
  assert.equal(safe.streamUrl, 'https://cdn.example.com/evaluasi.mp3');
  assert.equal(safe.source, 'audius');

  const privateOnly = sanitizeTrackForWire({ ...localTrack, downloadUrl: null, streamUrl: '/data/user/0/demo.wav' });
  assert.equal(privateOnly.streamUrl, '');

  assert.equal(
    shouldAcceptRemoteSyncState({ lastAppliedSeq: 12, incomingSeq: 13, lastUpdatedAtMs: 1000, incomingUpdatedAtMs: 1100 }),
    true,
  );
  assert.equal(
    shouldAcceptRemoteSyncState({ lastAppliedSeq: 12, incomingSeq: 9, lastUpdatedAtMs: 1000, incomingUpdatedAtMs: 9000 }),
    false,
  );
});

test('B6 library backup sanitization, schema validation, double-import duplicate idempotency, bounded LRU, and audio fallback', async () => {
  const {
    BoundedLruCache,
    buildPortableLibraryBackup,
    computePlaylistMergeAppend,
    validateLibraryBackupJson,
  } = await import('../src/utils/libraryBackup.ts');
  const {
    filterOfflineLibraryTracks,
    selectDesktopAudioFallback,
  } = await import('../src/controllers/playbackQueueController.ts');

  const secretTrack = {
    id: 'audius:b6-1',
    source: 'offline',
    title: 'Evaluasi',
    artist: 'Hindia',
    album: null,
    artworkUrl: 'file:///Users/me/cover.jpg',
    streamUrl: 'E:\\Private\\Music\\ev.flac',
    downloadUrl: 'https://cdn.example.com/ev.flac?token=TOPSECRET&expires=999',
    canDownload: true,
    formatLabel: 'FLAC',
    durationMs: 210_000,
    isLive: false,
    fileExt: 'flac',
    recordingKind: 'original',
    workKey: 'hindia::evaluasi',
  };
  const t2 = {
    ...secretTrack,
    id: 'audius:b6-2',
    source: 'audius',
    title: 'Mangu',
    artist: 'Fourtwnty',
    artworkUrl: 'https://cdn.example.com/mangu.jpg',
    streamUrl: 'https://cdn.example.com/mangu.mp3',
    downloadUrl: null,
    workKey: 'fourtwnty::mangu',
  };

  // Export strips private paths & signed query URLs while preserving intentional duplicates [t1, t2, t1]
  const backup = buildPortableLibraryBackup({
    playlists: [{ id: 'pl-1', name: 'Fokus', tracks: [secretTrack, t2, secretTrack] }],
    favorites: [secretTrack],
    preferences: { preferredQuality: 'max', crossfadeSec: 3 },
    exportedAt: '2026-12-20T09:00:00Z',
  });
  const raw = JSON.stringify(backup);
  assert.equal(raw.includes('file:///Users'), false);
  assert.equal(raw.includes('E:\\\\Private'), false);
  assert.equal(raw.includes('TOPSECRET'), false);

  // Rejects corrupt JSON & unsupported version
  assert.equal(validateLibraryBackupJson('{broken').ok, false);
  assert.equal(validateLibraryBackupJson(JSON.stringify({ schemaVersion: 99, playlists: [], favorites: [] })).ok, false);

  const valid = validateLibraryBackupJson(raw);
  assert.equal(valid.ok, true);
  assert.equal(valid.backup.playlists[0].tracks.length, 3);

  // Double-import idempotency preserving intentional duplicate [b6-1, b6-2, b6-1]
  const m1 = computePlaylistMergeAppend([], valid.backup.playlists[0].tracks);
  assert.equal(m1.toAppend.length, 3);
  assert.equal(m1.duplicatesPreserved, 1);
  const m2 = computePlaylistMergeAppend(m1.toAppend.map((t) => t.id), valid.backup.playlists[0].tracks);
  assert.equal(m2.toAppend.length, 0);

  // Bounded LRU cache evicts least-recently-used entry
  const lru = new BoundedLruCache(2);
  lru.set('a', 1);
  lru.set('b', 2);
  assert.equal(lru.get('a'), 1); // 'a' refreshed -> 'b' is LRU
  lru.set('c', 3);
  assert.equal(lru.has('b'), false);
  assert.equal(lru.has('a'), true);
  assert.equal(lru.has('c'), true);

  // Multi-source fallback rejects remix/preview, picks compatible original preserving position, caps attempts & respects offline/blocks
  const remix = { ...secretTrack, id: 'audius:rem', source: 'audius', title: 'Evaluasi (DJ Remix)', streamUrl: 'https://cdn.example.com/rem.mp3', recordingKind: 'remix' };
  const validMirror = { ...secretTrack, id: 'archive:ev', source: 'archive_flac', streamUrl: 'https://archive.org/ev.flac', downloadUrl: null, recordingKind: 'original' };
  const origOnline = { ...secretTrack, source: 'audius', streamUrl: 'https://bad.example.com/ev.mp3', downloadUrl: null };

  const dec = selectDesktopAudioFallback({
    failedTrack: origOnline,
    resumePositionMs: 42_000,
    attemptCountSoFar: 0,
    triedUrls: new Set([origOnline.streamUrl]),
    blockedTrackIds: new Set(),
    blockedWorkKeys: new Set(),
    candidates: [remix, validMirror],
    isOnline: true,
  });
  assert.equal(dec.kind, 'try_candidate');
  assert.equal(dec.track.id, 'archive:ev');
  assert.equal(dec.preservePositionMs, 42_000);

  const offDec = selectDesktopAudioFallback({
    failedTrack: origOnline,
    resumePositionMs: 42_000,
    attemptCountSoFar: 0,
    triedUrls: new Set(),
    blockedTrackIds: new Set(),
    blockedWorkKeys: new Set(),
    candidates: [validMirror],
    isOnline: false,
  });
  assert.equal(offDec.kind, 'exhausted');
  assert.equal(offDec.canRetryWhenOnline, true);

  // Offline-first local search filter finds matching local tracks cleanly
  const localHits = filterOfflineLibraryTracks('hindia eval', [secretTrack, t2]);
  assert.equal(localHits.length, 1);
  assert.equal(localHits[0].id, 'audius:b6-1');
});
