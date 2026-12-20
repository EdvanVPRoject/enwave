import type {
  LyricLine,
  LyricWord,
  QueueEntry,
  RepeatMode,
  ShuffleMode,
  SyncState,
  TrackItem,
} from '../types.ts';

export const EQ_BAND_FREQS = [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000] as const;

export const EQ_PRESETS: Record<string, number[]> = {
  Flat: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
  Audiophile: [2.5, 2, 1, 0, -0.5, 0, 1.5, 2.5, 3, 2],
  'Bass Boost': [6, 5, 3.5, 1.5, 0, 0, 0, 0.5, 1, 1],
  'EDM / DJ': [5, 4, 2, 0, -1, 1, 2.5, 3.5, 4, 3],
  'Vocal Clarity': [-1.5, -1, 0, 1.5, 3.5, 4, 3, 1.5, 0.5, 0],
  'Studio Bright': [0, 0.5, 1, 0.5, 0, 1, 2.5, 4, 4.5, 3.5],
};

export function cycleRepeatMode(mode: RepeatMode | undefined): RepeatMode {
  if (mode === 'off' || !mode) return 'all';
  if (mode === 'all') return 'one';
  return 'off';
}

export function cleanLyricLineText(raw: string): string {
  return raw
    .replace(/<\d{1,2}:\d{2}(?:\.\d{1,3})?>/g, ' ')
    .replace(/^\s*\[(?:verse|chorus|bridge|intro|outro|pre-chorus|interlude|reff|hook|instrumental)[^\]]*\]\s*/gi, '')
    .replace(/[♪♫]+/g, '')
    .replace(/\s+/g, ' ')
    .trim();
}

export function buildWeightedWords(text: string, startMs: number, endMs: number): LyricWord[] {
  const tokens = text.split(/\s+/).filter(Boolean);
  if (tokens.length === 0) return [];
  const rawSpan = Math.max(900, endMs - startMs);
  // Cap vocal duration realistically so long instrumental pauses after a short phrase don't stretch words
  const estimatedVocalMs = Math.max(1200, Math.min(rawSpan, text.length * 165 + 450));
  const effectiveSpan = Math.min(rawSpan, Math.max(estimatedVocalMs, rawSpan * 0.78));

  const weights = tokens.map((tok) => {
    const cleanLen = tok.replace(/[^a-zA-Z0-9\u00C0-\u024F]/g, '').length;
    const pauseExtra = /[,;:.!?]$/.test(tok) ? 1.8 : 0;
    return Math.max(1.5, cleanLen + 1.4 + pauseExtra);
  });
  const totalWeight = weights.reduce((a, b) => a + b, 0);

  let cursor = startMs;
  return tokens.map((tok, i) => {
    const slice = (weights[i] / totalWeight) * effectiveSpan;
    const wStart = Math.round(cursor);
    const wEnd = i === tokens.length - 1 ? Math.round(startMs + effectiveSpan) : Math.round(cursor + slice);
    cursor += slice;
    return { text: tok, startMs: wStart, endMs: Math.max(wStart + 120, wEnd) };
  });
}

export function parseLrcLyrics(lrcText: string | null | undefined): LyricLine[] {
  if (!lrcText) return [];
  const rawEntries: { timeMs: number; text: string; enhancedWords?: LyricWord[] }[] = [];
  const tagRegex = /\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?\]/g;
  const wordTagRegex = /<(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?>\s*([^<]+)/g;

  for (const rawLine of lrcText.split(/\r?\n/)) {
    const matches = [...rawLine.matchAll(tagRegex)];
    if (matches.length === 0) continue;
    const body = rawLine.replace(tagRegex, '').trim();
    const cleaned = cleanLyricLineText(body);
    if (!cleaned) continue;

    // Check optional enhanced word-level timestamps (<mm:ss.xx>word)
    const enhancedMatches = [...body.matchAll(wordTagRegex)];
    let parsedEnhanced: LyricWord[] | undefined;
    if (enhancedMatches.length >= 2) {
      const items = enhancedMatches
        .map((wm) => {
          const m = Number.parseInt(wm[1], 10);
          const s = Number.parseInt(wm[2], 10);
          const f = Number.parseInt((wm[3] ?? '0').padEnd(3, '0').slice(0, 3), 10);
          const t = cleanLyricLineText(wm[4] ?? '');
          return { startMs: m * 60_000 + s * 1_000 + f, text: t };
        })
        .filter((x) => x.text.length > 0);
      if (items.length >= 2) {
        parsedEnhanced = items.map((it, idx) => ({
          text: it.text,
          startMs: it.startMs,
          endMs: idx + 1 < items.length ? Math.max(it.startMs + 120, items[idx + 1].startMs) : it.startMs + 650,
        }));
      }
    }

    for (const m of matches) {
      const min = Number.parseInt(m[1], 10);
      const sec = Number.parseInt(m[2], 10);
      const fracRaw = m[3] ?? '0';
      const ms = Number.parseInt(fracRaw.padEnd(3, '0').slice(0, 3), 10);
      rawEntries.push({
        timeMs: min * 60_000 + sec * 1_000 + ms,
        text: cleaned,
        enhancedWords: parsedEnhanced,
      });
    }
  }

  rawEntries.sort((a, b) => a.timeMs - b.timeMs);

  return rawEntries.map((entry, idx) => {
    const nextTime = idx + 1 < rawEntries.length ? rawEntries[idx + 1].timeMs : entry.timeMs + 4200;
    const endMs = Math.max(entry.timeMs + 1100, Math.min(nextTime, entry.timeMs + 9500));
    const words = entry.enhancedWords ?? buildWeightedWords(entry.text, entry.timeMs, endMs);
    return {
      timeMs: entry.timeMs,
      endMs,
      text: entry.text,
      words,
    };
  });
}

export function findActiveLyricIndex(lines: LyricLine[], positionMs: number): number {
  if (lines.length === 0) return -1;
  let active = -1;
  for (let i = 0; i < lines.length; i += 1) {
    if (lines[i].timeMs <= positionMs + 120) {
      active = i;
    } else {
      break;
    }
  }
  return active;
}

export function getActiveWordIndex(line: LyricLine, positionMs: number): number {
  if (!line.words || line.words.length === 0) return -1;
  for (let i = 0; i < line.words.length; i += 1) {
    const w = line.words[i];
    if (positionMs < w.endMs) {
      return positionMs >= w.startMs - 80 ? i : Math.max(0, i - 1);
    }
  }
  return line.words.length - 1;
}

export function interpolatePositionMs(state: SyncState, nowEpochMs: number): number {
  if (!state.currentTrack) return 0;
  if (!state.isPlaying || state.updatedAtEpochMs <= 0) {
    return state.positionMs;
  }
  const elapsed = Math.max(0, nowEpochMs - state.updatedAtEpochMs);
  const pos = state.positionMs + elapsed;
  if (state.currentTrack.durationMs && state.currentTrack.durationMs > 0) {
    return Math.min(pos, state.currentTrack.durationMs);
  }
  return pos;
}

export function formatDuration(ms: number | null | undefined): string {
  if (ms == null || Number.isNaN(ms) || ms < 0) return '--:--';
  const totalSec = Math.floor(ms / 1000);
  const hr = Math.floor(totalSec / 3600);
  const min = Math.floor((totalSec % 3600) / 60);
  const sec = totalSec % 60;
  if (hr > 0) {
    return `${hr}:${min.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}`;
  }
  return `${min}:${sec.toString().padStart(2, '0')}`;
}

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB'];
  let idx = 0;
  let val = bytes;
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024;
    idx += 1;
  }
  return `${val.toFixed(idx === 0 ? 0 : 1)} ${units[idx]}`;
}

export function formatRelativeTime(isoString: string, nowMs = Date.now()): string {
  const ts = Date.parse(isoString);
  if (Number.isNaN(ts)) return '';
  const diffSec = Math.max(0, Math.floor((nowMs - ts) / 1000));
  if (diffSec < 60) return 'Baru saja';
  const mins = Math.floor(diffSec / 60);
  if (mins < 60) return `${mins} mnt lalu`;
  const hrs = Math.floor(mins / 60);
  if (hrs < 24) return `${hrs} jam lalu`;
  const days = Math.floor(hrs / 24);
  if (days < 30) return `${days} hari lalu`;
  return new Date(ts).toLocaleDateString('id-ID', { day: 'numeric', month: 'short' });
}

export function resolvePlaybackUrl(
  track: TrackItem,
  serverOrigin: string,
  offlineTrackIds: Set<string>,
): string {
  const origin = serverOrigin.replace(/\/$/, '');
  if (track.source === 'offline' || offlineTrackIds.has(track.id)) {
    return `${origin}/api/offline/file?id=${encodeURIComponent(track.id)}`;
  }
  if (track.source === 'youtube') {
    return track.streamUrl;
  }
  return `${origin}/api/proxy-stream?url=${encodeURIComponent(track.streamUrl)}`;
}

export function isPreviewTrack(track: TrackItem): boolean {
  return (
    track.source === 'itunes_preview' ||
    (track.category ?? '').toLowerCase().includes('cuplikan')
  );
}

export function separatePlayableSearchTracks(tracks: TrackItem[]): {
  fullTracks: TrackItem[];
  previews: TrackItem[];
} {
  const fullTracks: TrackItem[] = [];
  const previews: TrackItem[] = [];
  for (const t of tracks) {
    if (isPreviewTrack(t)) {
      previews.push(t);
    } else {
      fullTracks.push(t);
    }
  }
  return { fullTracks, previews };
}

export function canAppendAutoPlayForState(opts: {
  autoPlayEnabled: boolean;
  currentTrack: TrackItem | null;
  repeatMode?: RepeatMode;
  sleepTimerEndOfTrack?: boolean;
}): boolean {
  if (!opts.autoPlayEnabled) return false;
  if (!opts.currentTrack || opts.currentTrack.isLive) return false;
  if (opts.repeatMode === 'one') return false;
  if (opts.sleepTimerEndOfTrack) return false;
  return true;
}

export function removeQueueEntryById(
  entries: QueueEntry[],
  queueEntryId: string,
): QueueEntry[] {
  return entries.filter((e) => e.queueEntryId !== queueEntryId);
}

/**
 * Frontend display cleanup that strips obvious rip/bitrate clutter ONLY.
 * Never re-swaps title and artist a second time (backend handles disambiguation).
 */
export function sanitizeTrackDisplaySafe(track: TrackItem): TrackItem {
  const title = track.title
    .trim()
    .replace(
      /^(?:yt5s\.com|yt5s\.io|y2mate\.com|ssstik\.io|mp3juices|savefrom\.net|snaptik)\s*-\s*/i,
      '',
    )
    .replace(/\s*[\[(]\s*(?:64|96|128|160|192|256|320)\s*k(?:bps)?\s*[\])]/gi, '')
    .replace(/\s+/g, ' ')
    .trim();
  const artist = track.artist.trim();
  if (title === track.title && artist === track.artist) return track;
  return { ...track, title: title || track.title, artist };
}

export function isLongMixTrack(track: TrackItem): boolean {
  const kind = (track.recordingKind ?? '').trim().toLowerCase();
  if (kind === 'long_mix' || kind === 'playlist') return true;
  if (kind === 'remix' || kind === 'original' || kind === 'cover' || kind === 'live' || kind === 'acoustic' || kind === 'preview') {
    return false;
  }
  const cat = (track.category ?? '').trim().toLowerCase();
  if (cat === 'mix panjang' || cat === 'long mix' || cat === 'playlist') return true;
  if (cat === 'remix / dj' || cat === 'remix' || cat === 'cuplikan 30 dtk') return false;

  const normTitle = track.title.toLowerCase();
  if (/\b(?:megamix|nonstop|non-stop|compilation|mashup|mixtape|kumpulan|playlist)\b/.test(normTitle)) {
    return true;
  }
  if (/\b(?:1\s*jam|1\s*hour|full\s*album)\b/.test(normTitle)) {
    return true;
  }
  if (/\bmix\b/.test(normTitle) && (track.durationMs != null && track.durationMs >= 8 * 60 * 1000)) {
    return true;
  }
  return false;
}

export function isRemixTrack(track: TrackItem): boolean {
  if (isLongMixTrack(track)) return false;
  const kind = (track.recordingKind ?? '').trim().toLowerCase();
  if (kind === 'remix') return true;
  const cat = (track.category ?? '').trim().toLowerCase();
  if (cat === 'remix / dj' || cat === 'remix' || cat === 'dj') return true;
  const title = track.title.toLowerCase();
  const artist = track.artist.toLowerCase();
  return (
    /\b(?:dj|remix|remixed|jedag|jedug|koplo|breakbeat|funkot|slowed|reverb|speed\s*up|sped\s*up|nightcore|bootleg|full\s*bass)\b/.test(
      title,
    ) || /\bdj\b/.test(artist)
  );
}

export function getHonestAudioLabel(track: TrackItem, isOffline = false): string {
  if (isOffline || track.source === 'offline') {
    return track.fileExt?.toLowerCase() === 'flac' ? 'Tersimpan · FLAC' : 'Tersimpan';
  }
  if (isPreviewTrack(track)) return 'Cuplikan 30 dtk';
  if (track.source === 'radio_flac') {
    if (track.verifiedCodec === 'FLAC') return 'Radio FLAC';
    if (track.verifiedCodec && track.verifiedBitrateKbps) {
      return `Live ${track.verifiedCodec} ${track.verifiedBitrateKbps} kbps`;
    }
    return 'Radio Live';
  }
  if (track.source === 'archive_flac') {
    if (track.fileExt?.toLowerCase() === 'flac' || track.verifiedCodec === 'FLAC') {
      return 'FLAC Lossless';
    }
    if (track.verifiedBitrateKbps && track.verifiedBitrateKbps > 0) {
      return `MP3 ${track.verifiedBitrateKbps} kbps`;
    }
    return 'Archive.org';
  }
  if (track.verifiedCodec && track.verifiedBitrateKbps && track.verifiedBitrateKbps > 0) {
    return `${track.verifiedCodec} ${track.verifiedBitrateKbps} kbps`;
  }
  if (track.source === 'audius') return 'Streaming · Audius';
  if (track.source === 'youtube') return 'Streaming · YouTube';
  return 'Streaming';
}

// ===== A1: Desktop Home Planner & Right Panel Initial Collapse =====

export interface DesktopHomePrimaryAction {
  title: string;
  subtitle: string;
  buttonLabel: string;
  artworkUrl: string | null;
  progressFraction: number | null;
  isResumeSession: boolean;
  isOfflineFallback: boolean;
}

export interface DesktopHomePlan {
  primaryAction: DesktopHomePrimaryAction;
  recentlyPlayed: { track: TrackItem; lastPlayedAt: string }[];
  forYou: TrackItem[];
  artistSpotlightTitle: string | null;
  artistSpotlightTracks: TrackItem[];
  isArtistSpotlightOnboardingOnly: boolean;
  discover: TrackItem[];
  forgottenFavorites: TrackItem[];
  unverifiedFavoritesCount: number;
}

export const FORGOTTEN_FAVORITE_MIN_AGE_MS = 30 * 24 * 60 * 60 * 1000;

export function selectForgottenFavorites(
  favorites: TrackItem[],
  history: { track: TrackItem; lastPlayedAt: string }[],
  nowEpochMs = Date.now(),
  minAgeMs = FORGOTTEN_FAVORITE_MIN_AGE_MS,
): { forgotten: TrackItem[]; unverifiedTimestamp: TrackItem[] } {
  if (favorites.length === 0) return { forgotten: [], unverifiedTimestamp: [] };
  const lastById = new Map<string, number>();
  const lastByWork = new Map<string, number>();
  for (const h of history) {
    const parsed = Date.parse(h.lastPlayedAt);
    if (!Number.isFinite(parsed) || parsed <= 0) continue;
    const prevId = lastById.get(h.track.id);
    if (prevId === undefined || parsed > prevId) lastById.set(h.track.id, parsed);
    const wk = (h.track.workKey && h.track.workKey.trim()) || computeSimpleWorkKey(h.track.title, h.track.artist);
    if (wk) {
      const prevWk = lastByWork.get(wk);
      if (prevWk === undefined || parsed > prevWk) lastByWork.set(wk, parsed);
    }
  }
  const qualifying: { track: TrackItem; ts: number }[] = [];
  const unverifiedTimestamp: TrackItem[] = [];
  for (const fav of favorites) {
    const wk = (fav.workKey && fav.workKey.trim()) || computeSimpleWorkKey(fav.title, fav.artist);
    const ts = lastById.get(fav.id) ?? (wk ? lastByWork.get(wk) : undefined);
    if (ts === undefined || ts <= 0) {
      unverifiedTimestamp.push(fav);
    } else if (nowEpochMs - ts >= minAgeMs) {
      qualifying.push({ track: fav, ts });
    }
  }
  qualifying.sort((a, b) => a.ts - b.ts);
  return {
    forgotten: qualifying.map((x) => x.track),
    unverifiedTimestamp,
  };
}

export function shouldCollapseRightPanelInitially(
  savedPref: string | null,
  hasActiveTrack: boolean,
  queueLength: number,
): boolean {
  if (savedPref === 'true') return true;
  if (savedPref === 'false') return false;
  return !hasActiveTrack && queueLength === 0;
}

export function extractPrimaryArtistName(raw: string): string {
  const base = raw
    .toLowerCase()
    .trim()
    .replace(/\s*-\s*topic$/i, '')
    .replace(/\s+(?:official|vevo|music|records|channel)$/i, '');
  const primary = base
    .split(/\s*(?:,|&|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b|\bx\b|\bwith\b|\/)\s*/i)[0] ?? base;
  return primary.replace(/[^a-z0-9\s]/g, ' ').replace(/\s+/g, ' ').trim();
}

export function computeSimpleWorkKey(title: string, artist: string): string {
  const cleanTitle = title
    .toLowerCase()
    .replace(/\s*[\[(][^)\]]*(?:official|audio|video|lyric|lirik|mv|hd|hq|remaster|explicit|clean|version|live|acoustic|kbps)[^)\]]*[\])]/gi, ' ')
    .replace(/\s*(?:feat\.?|ft\.?|featuring)\s+.+$/i, '')
    .replace(/[^a-z0-9\s]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
  const cleanArtist = extractPrimaryArtistName(artist);
  if (!cleanTitle) return '';
  return cleanArtist ? `${cleanArtist}::${cleanTitle}` : cleanTitle;
}

export function planDesktopHomeSections(opts: {
  activeTrack: TrackItem | null;
  activePositionMs: number;
  activeDurationMs: number;
  history: { track: TrackItem; lastPlayedAt: string }[];
  favorites: TrackItem[];
  offlineTracks: TrackItem[];
  catalogPool: TrackItem[];
  forYouCandidates: TrackItem[];
  discoverCandidates: TrackItem[];
  onboardingArtists: string[];
  isOfflineNoCatalog: boolean;
  nowEpochMs?: number;
}): DesktopHomePlan {
  const {
    activeTrack,
    activePositionMs,
    activeDurationMs,
    history,
    favorites,
    offlineTracks,
    catalogPool,
    forYouCandidates,
    discoverCandidates,
    onboardingArtists,
    isOfflineNoCatalog,
  } = opts;

  let primaryAction: DesktopHomePrimaryAction;
  if (activeTrack) {
    const dur = activeDurationMs > 0 ? activeDurationMs : (activeTrack.durationMs ?? 0);
    const progress =
      !activeTrack.isLive && dur > 0
        ? Math.max(0, Math.min(1, activePositionMs / dur))
        : null;
    primaryAction = {
      title: activeTrack.title,
      subtitle: activeTrack.isLive
        ? `${activeTrack.artist} · Radio Live`
        : `${activeTrack.artist}${dur > 0 ? ` · ${formatDuration(activePositionMs)} / ${formatDuration(dur)}` : ''}`,
      buttonLabel: 'Lanjutkan',
      artworkUrl: activeTrack.artworkUrl ?? null,
      progressFraction: progress,
      isResumeSession: true,
      isOfflineFallback: false,
    };
  } else if (isOfflineNoCatalog && offlineTracks.length > 0) {
    const sample = offlineTracks[0];
    primaryAction = {
      title: 'Musik Offline',
      subtitle: `${offlineTracks.length} lagu tersimpan · ${sample.artist}`,
      buttonLabel: 'Buka Unduhan',
      artworkUrl: sample.artworkUrl ?? null,
      progressFraction: null,
      isResumeSession: false,
      isOfflineFallback: true,
    };
  } else {
    const seedArtists: string[] = [];
    const seenArt = new Set<string>();
    const addArtist = (raw: string | undefined | null) => {
      const cleaned = (raw ?? '').trim();
      const norm = extractPrimaryArtistName(cleaned);
      if (!cleaned || !norm || seenArt.has(norm)) return;
      seenArt.add(norm);
      seedArtists.push(cleaned);
    };
    history.slice(0, 3).forEach((h) => addArtist(h.track.artist));
    favorites.slice(0, 3).forEach((f) => addArtist(f.artist));
    onboardingArtists.slice(0, 3).forEach((a) => addArtist(a));
    catalogPool.slice(0, 4).forEach((c) => addArtist(c.artist));
    const sampleTrack =
      history[0]?.track ?? favorites[0] ?? catalogPool[0] ?? offlineTracks[0] ?? null;
    const context =
      seedArtists.length > 0
        ? seedArtists.slice(0, 3).join(' · ')
        : 'Pilih lagu atau mulai sesi personal';
    primaryAction = {
      title: 'Mulai Wave',
      subtitle: context,
      buttonLabel: 'Mulai Wave',
      artworkUrl: sampleTrack?.artworkUrl ?? null,
      progressFraction: null,
      isResumeSession: false,
      isOfflineFallback: false,
    };
  }

  const seenIds = new Set<string>();
  const seenWorks = new Set<string>();
  const workKeyOf = (t: TrackItem) =>
    (t.workKey && t.workKey.trim()) || computeSimpleWorkKey(t.title, t.artist);

  const claimTracks = (items: TrackItem[], maxCount: number): TrackItem[] => {
    const out: TrackItem[] = [];
    for (const t of items) {
      if (out.length >= maxCount) break;
      if (seenIds.has(t.id)) continue;
      const wk = workKeyOf(t);
      if (wk && seenWorks.has(wk)) continue;
      seenIds.add(t.id);
      if (wk) seenWorks.add(wk);
      out.push(t);
    }
    return out;
  };

  // 1. Baru diputar
  const recentlyPlayed: { track: TrackItem; lastPlayedAt: string }[] = [];
  for (const h of history) {
    if (recentlyPlayed.length >= 6) break;
    if (seenIds.has(h.track.id)) continue;
    const wk = workKeyOf(h.track);
    if (wk && seenWorks.has(wk)) continue;
    seenIds.add(h.track.id);
    if (wk) seenWorks.add(wk);
    recentlyPlayed.push(h);
  }

  // 2. Plan artist spotlight first so Dibuat untuk kamu doesn't starve it
  const heardArtistDisplay =
    history[0]?.track.artist?.trim() || favorites[0]?.artist?.trim() || '';
  const heardArtistNorm = heardArtistDisplay ? extractPrimaryArtistName(heardArtistDisplay) : '';
  const onboardingOnlyArtist =
    !heardArtistNorm && onboardingArtists.length > 0 ? onboardingArtists[0].trim() : '';
  const targetNorm = heardArtistNorm || (onboardingOnlyArtist ? extractPrimaryArtistName(onboardingOnlyArtist) : '');
  const isArtistSpotlightOnboardingOnly = !heardArtistNorm && Boolean(onboardingOnlyArtist);
  const targetDisplay = isArtistSpotlightOnboardingOnly ? onboardingOnlyArtist : heardArtistDisplay;

  const fullPool = [...catalogPool, ...forYouCandidates, ...discoverCandidates, ...favorites, ...offlineTracks];
  let artistSpotlightTracks: TrackItem[] = [];
  if (targetNorm) {
    const exactMatches = fullPool.filter(
      (t) => extractPrimaryArtistName(t.artist) === targetNorm,
    );
    artistSpotlightTracks = claimTracks(exactMatches, 6);
  }
  const artistSpotlightTitle =
    artistSpotlightTracks.length > 0 && targetDisplay
      ? isArtistSpotlightOnboardingOnly
        ? `Pilihanmu · ${targetDisplay}`
        : `Karena kamu mendengarkan ${targetDisplay}`
      : null;

  // 3. Dibuat untuk kamu
  const forYou = claimTracks(forYouCandidates, 6);

  // 4. Temukan artis baru
  const discover = claimTracks(discoverCandidates, 6);

  // 5. Favorit lama (A4: disukai & terakhir diputar >= 30 hari lalu; pisahkan tanpa timestamp valid)
  const forgottenRes = selectForgottenFavorites(favorites, history, opts.nowEpochMs ?? Date.now());
  const forgottenFavorites = claimTracks(forgottenRes.forgotten, 6);

  return {
    primaryAction,
    recentlyPlayed,
    forYou,
    artistSpotlightTitle,
    artistSpotlightTracks,
    isArtistSpotlightOnboardingOnly,
    discover,
    forgottenFavorites,
    unverifiedFavoritesCount: forgottenRes.unverifiedTimestamp.length,
  };
}

// ===== A2: Session Persistence Throttler & Restore Normalization =====

export interface SavedDesktopSession {
  schemaVersion: number;
  currentTrack: TrackItem;
  positionMs: number;
  durationMs: number;
  queueEntries: QueueEntry[];
  repeatMode: RepeatMode;
  shuffle: boolean;
  shuffleMode: ShuffleMode;
  recommendationMode: 'similar' | 'balanced' | 'explore';
  autoPlayEnabled: boolean;
  sessionKind: 'standard' | 'wave' | 'track_radio' | 'artist_radio';
  sessionSeedLabel?: string | null;
  completed: boolean;
  updatedAtEpochMs: number;
}

export type SessionSaveReason =
  | 'pause'
  | 'seek'
  | 'queue_change'
  | 'track_change'
  | 'periodic'
  | 'completed';

export class SessionSaveThrottler {
  private lastSavedAtMs: number | null = null;
  public readonly periodicIntervalMs: number;

  constructor(periodicIntervalMs = 10_000) {
    this.periodicIntervalMs = periodicIntervalMs;
  }

  public shouldSave(reason: SessionSaveReason, isPlaying: boolean, nowMs: number): boolean {
    if (reason === 'periodic') {
      if (!isPlaying) return false;
      return this.lastSavedAtMs === null || nowMs - this.lastSavedAtMs >= this.periodicIntervalMs;
    }
    return true;
  }

  public markSaved(nowMs: number): void {
    this.lastSavedAtMs = nowMs;
  }
}

export interface NormalizedRestoredDesktopSession {
  session: SavedDesktopSession;
  playImmediately: false;
  warningMessage: string | null;
  requiresFallbackOnPlay: boolean;
}

export function prepareRestoredDesktopSession(
  saved: SavedDesktopSession | null | undefined,
  opts?: {
    offlineTrackAvailable?: (track: TrackItem) => boolean;
    fallbackResolver?: (track: TrackItem) => TrackItem | null;
  },
): NormalizedRestoredDesktopSession | null {
  if (!saved || !saved.currentTrack) return null;
  const END_THRESHOLD_MS = 1500;

  // Ensure distinct queueEntryIds (preserving duplicate manual tracks!)
  const usedIds = new Set<string>();
  const queueEntries = (saved.queueEntries ?? []).map((entry, idx) => {
    let qid = entry.queueEntryId?.trim() || '';
    if (!qid || usedIds.has(qid)) {
      let n = idx + 1;
      qid = `qe-restored-${n}`;
      while (usedIds.has(qid)) {
        n += 1;
        qid = `qe-restored-${n}`;
      }
    }
    usedIds.add(qid);
    return { ...entry, queueEntryId: qid };
  });

  let currentTrack = saved.currentTrack;
  let durationMs = saved.durationMs > 0 ? saved.durationMs : (currentTrack.durationMs ?? 0);
  let positionMs = Math.max(0, saved.positionMs || 0);
  let completed = Boolean(saved.completed);

  const atEnd =
    !currentTrack.isLive &&
    (completed || (durationMs > 5000 && positionMs >= durationMs - END_THRESHOLD_MS));

  if (atEnd) {
    if (queueEntries.length > 0) {
      const next = queueEntries.shift()!;
      currentTrack = next.track;
      durationMs = currentTrack.durationMs ?? 0;
      positionMs = 0;
      completed = false;
    } else {
      return null;
    }
  }

  if (currentTrack.isLive) {
    positionMs = 0;
  } else if (durationMs > END_THRESHOLD_MS) {
    positionMs = Math.min(positionMs, durationMs - END_THRESHOLD_MS);
  }

  let warningMessage: string | null = null;
  let requiresFallbackOnPlay = false;
  const offlineCheck = opts?.offlineTrackAvailable ?? (() => true);
  if (currentTrack.source === 'offline' && !offlineCheck(currentTrack)) {
    const replacement = opts?.fallbackResolver?.(currentTrack) ?? null;
    if (replacement) {
      currentTrack = replacement;
    } else {
      requiresFallbackOnPlay = true;
      warningMessage = 'File offline tidak ditemukan. Antrean manual tetap dipertahankan.';
    }
  }

  return {
    session: {
      ...saved,
      currentTrack,
      positionMs,
      durationMs,
      queueEntries,
      completed: false,
    },
    playImmediately: false,
    warningMessage,
    requiresFallbackOnPlay,
  };
}

// ===== A3: Smart Shuffle & Original-Order Restoration =====

export function cycleShuffleMode(
  current: ShuffleMode | undefined,
  legacyShuffle?: boolean,
  flowAvailable = false,
): ShuffleMode {
  const effective: ShuffleMode =
    current ?? (legacyShuffle ? 'standard' : 'off');
  if (effective === 'off') return 'standard';
  if (effective === 'standard') return 'smart';
  if (effective === 'smart') return flowAvailable ? 'flow' : 'off';
  return 'off';
}

export function shuffleModeLabel(mode: ShuffleMode): string {
  if (mode === 'flow') return 'Flow';
  if (mode === 'smart') return 'Smart';
  if (mode === 'standard') return 'Acak';
  return 'Mati';
}

export function hasVerifiedAudioFeatures(track: TrackItem): boolean {
  const f = track.audioFeatures;
  if (!f) return false;
  const bpm = f.tempoBpm;
  const energy = f.energy;
  const src = (f.source ?? '').trim().toLowerCase();
  const srcOk = src.length > 0 && !src.includes('guess') && !src.includes('title');
  return (
    srcOk &&
    typeof bpm === 'number' &&
    Number.isFinite(bpm) &&
    bpm >= 40 &&
    bpm <= 240 &&
    typeof energy === 'number' &&
    Number.isFinite(energy) &&
    energy >= 0 &&
    energy <= 1
  );
}

export function isFlowAvailableForEntries(entries: QueueEntry[]): boolean {
  if (entries.length < 3) return false;
  const verified = entries.filter((e) => hasVerifiedAudioFeatures(e.track)).length;
  return verified >= 3 && verified / entries.length >= 0.6;
}

export function flowOrderEntries(
  entries: QueueEntry[],
  opts?: {
    anchorTrack?: TrackItem | null;
    prevArtistNorm?: string | null;
    prevWorkKey?: string | null;
    rng?: () => number;
  },
): { entries: QueueEntry[]; usedFlow: boolean; fallbackReason: string | null } {
  if (entries.length <= 1 || !isFlowAvailableForEntries(entries)) {
    return {
      entries: smartShuffleEntries(entries, opts),
      usedFlow: false,
      fallbackReason: 'Flow butuh metadata tempo & energi terverifikasi; memakai Smart Shuffle.',
    };
  }

  const verified = entries.filter((e) => hasVerifiedAudioFeatures(e.track));
  const unverified = entries.filter((e) => !hasVerifiedAudioFeatures(e.track));

  const result: QueueEntry[] = [];
  let curBpm: number;
  let curEnergy: number;
  let lastArtist = opts?.prevArtistNorm ? extractPrimaryArtistName(opts.prevArtistNorm) : '';

  if (opts?.anchorTrack && hasVerifiedAudioFeatures(opts.anchorTrack)) {
    curBpm = opts.anchorTrack.audioFeatures!.tempoBpm!;
    curEnergy = opts.anchorTrack.audioFeatures!.energy!;
  } else {
    verified.sort(
      (a, b) => (a.track.audioFeatures?.tempoBpm ?? 120) - (b.track.audioFeatures?.tempoBpm ?? 120),
    );
    const first = verified.shift()!;
    curBpm = first.track.audioFeatures!.tempoBpm!;
    curEnergy = first.track.audioFeatures!.energy!;
    lastArtist = extractPrimaryArtistName(first.track.artist);
    result.push(first);
  }

  while (verified.length > 0) {
    let bestIdx = 0;
    let bestCost = Number.POSITIVE_INFINITY;
    for (let i = 0; i < verified.length; i += 1) {
      const cand = verified[i];
      const bpm = cand.track.audioFeatures!.tempoBpm!;
      const energy = cand.track.audioFeatures!.energy!;
      const candArtist = extractPrimaryArtistName(cand.track.artist);
      const artistPenalty = lastArtist && candArtist === lastArtist ? 0.22 : 0;
      const cost = 0.65 * (Math.abs(bpm - curBpm) / 60) + 0.35 * Math.abs(energy - curEnergy) + artistPenalty;
      if (cost < bestCost) {
        bestCost = cost;
        bestIdx = i;
      }
    }
    const [chosen] = verified.splice(bestIdx, 1);
    curBpm = chosen.track.audioFeatures!.tempoBpm!;
    curEnergy = chosen.track.audioFeatures!.energy!;
    lastArtist = extractPrimaryArtistName(chosen.track.artist);
    result.push(chosen);
  }

  if (unverified.length > 0) {
    const lastTrack = result[result.length - 1]?.track;
    const tail = smartShuffleEntries(unverified, {
      prevArtistNorm: lastArtist || null,
      prevWorkKey: lastTrack ? computeSimpleWorkKey(lastTrack.title, lastTrack.artist) : null,
      rng: opts?.rng,
    });
    result.push(...tail);
  }

  return { entries: result, usedFlow: true, fallbackReason: null };
}

export function smartShuffleEntries(
  entries: QueueEntry[],
  opts?: {
    prevArtistNorm?: string | null;
    prevWorkKey?: string | null;
    rng?: () => number;
  },
): QueueEntry[] {
  if (entries.length <= 1) return [...entries];
  const rng = opts?.rng ?? Math.random;
  const remaining = [...entries];
  for (let i = remaining.length - 1; i > 0; i -= 1) {
    const j = Math.floor(rng() * (i + 1));
    [remaining[i], remaining[j]] = [remaining[j], remaining[i]];
  }

  const artistMap = new Map<string, string>();
  const workMap = new Map<string, string>();
  const artistCounts = new Map<string, number>();
  for (const e of remaining) {
    const a = extractPrimaryArtistName(e.track.artist);
    const w = (e.track.workKey && e.track.workKey.trim()) || computeSimpleWorkKey(e.track.title, e.track.artist);
    artistMap.set(e.queueEntryId, a);
    workMap.set(e.queueEntryId, w);
    artistCounts.set(a, (artistCounts.get(a) ?? 0) + 1);
  }

  const result: QueueEntry[] = [];
  let lastArtist = opts?.prevArtistNorm ? extractPrimaryArtistName(opts.prevArtistNorm) : '';
  let lastWork = opts?.prevWorkKey ?? '';

  while (remaining.length > 0) {
    let bestIdx = 0;
    let bestTier = -1;
    let bestCount = -1;

    for (let i = 0; i < remaining.length; i += 1) {
      const cand = remaining[i];
      const a = artistMap.get(cand.queueEntryId) ?? '';
      const w = workMap.get(cand.queueEntryId) ?? '';
      const diffArtist = !lastArtist || !a || a !== lastArtist;
      const diffWork = !lastWork || !w || w !== lastWork;
      const tier = diffArtist && diffWork ? 3 : diffArtist ? 2 : diffWork ? 1 : 0;
      const count = artistCounts.get(a) ?? 1;
      if (tier > bestTier || (tier === bestTier && count > bestCount)) {
        bestTier = tier;
        bestCount = count;
        bestIdx = i;
      }
    }

    const [chosen] = remaining.splice(bestIdx, 1);
    const chosenArtist = artistMap.get(chosen.queueEntryId) ?? '';
    const chosenWork = workMap.get(chosen.queueEntryId) ?? '';
    artistCounts.set(chosenArtist, Math.max(0, (artistCounts.get(chosenArtist) ?? 1) - 1));
    result.push(chosen);
    lastArtist = chosenArtist;
    lastWork = chosenWork;
  }

  return result;
}

export function applyShuffleModeToUpcoming(opts: {
  upcoming: QueueEntry[];
  mode: ShuffleMode;
  originalCollectionOrder: string[];
  activeTrack: TrackItem | null;
  rng?: () => number;
}): QueueEntry[] {
  const manual = opts.upcoming.filter((e) => e.origin === 'manual');
  const collection = opts.upcoming.filter((e) => e.origin === 'collection');
  const autoplay = opts.upcoming.filter((e) => e.origin === 'autoplay');

  let orderedCollection: QueueEntry[];
  if (opts.mode === 'off') {
    const pos = new Map<string, number>();
    opts.originalCollectionOrder.forEach((id, idx) => pos.set(id, idx));
    orderedCollection = collection
      .map((entry, idx) => ({ entry, idx }))
      .sort((a, b) => {
        const pa = pos.get(a.entry.queueEntryId) ?? Number.MAX_SAFE_INTEGER;
        const pb = pos.get(b.entry.queueEntryId) ?? Number.MAX_SAFE_INTEGER;
        return pa !== pb ? pa - pb : a.idx - b.idx;
      })
      .map((x) => x.entry);
  } else if (opts.mode === 'standard') {
    const rng = opts.rng ?? Math.random;
    orderedCollection = [...collection];
    for (let i = orderedCollection.length - 1; i > 0; i -= 1) {
      const j = Math.floor(rng() * (i + 1));
      [orderedCollection[i], orderedCollection[j]] = [orderedCollection[j], orderedCollection[i]];
    }
  } else if (opts.mode === 'flow') {
    const anchor = manual[manual.length - 1]?.track ?? opts.activeTrack;
    orderedCollection = flowOrderEntries(collection, {
      anchorTrack: anchor,
      prevArtistNorm: anchor?.artist ?? null,
      prevWorkKey: anchor
        ? (anchor.workKey && anchor.workKey.trim()) || computeSimpleWorkKey(anchor.title, anchor.artist)
        : null,
      rng: opts.rng,
    }).entries;
  } else {
    const anchor = manual[manual.length - 1]?.track ?? opts.activeTrack;
    orderedCollection = smartShuffleEntries(collection, {
      prevArtistNorm: anchor?.artist ?? null,
      prevWorkKey: anchor
        ? (anchor.workKey && anchor.workKey.trim()) || computeSimpleWorkKey(anchor.title, anchor.artist)
        : null,
      rng: opts.rng,
    });
  }

  return [...manual, ...orderedCollection, ...autoplay];
}

// ===== A4: Unified Wave, Radio Lagu, Radio Artis Session State Machine =====

export type AlgorithmicSessionKind = 'standard' | 'wave' | 'track_radio' | 'artist_radio';

export interface AlgorithmicSessionState {
  sessionKind: AlgorithmicSessionKind;
  sessionSeedLabel: string | null;
  sessionGeneration: number;
  globalAutoPlayEnabled: boolean;
  sessionAutoPlayOverride: boolean;
  candidatesExhausted: boolean;
  currentTrack: TrackItem | null;
  manualEntries: QueueEntry[];
  collectionEntries: QueueEntry[];
  autoPlayEntries: QueueEntry[];
}

export interface AlgorithmicSessionStartOutcome {
  state: AlgorithmicSessionState;
  keptCurrentTrackWithoutRestart: boolean;
  replacedCollectionCount: number;
  previousCollectionSnapshot: QueueEntry[];
}

export function isEffectiveAutoPlayEnabled(state: AlgorithmicSessionState): boolean {
  if (state.candidatesExhausted) return false;
  if (!state.currentTrack || state.currentTrack.isLive) return false;
  return state.globalAutoPlayEnabled || state.sessionAutoPlayOverride;
}

export function shouldTriggerProgressiveRefill(state: AlgorithmicSessionState): boolean {
  if (!isEffectiveAutoPlayEnabled(state)) return false;
  const remaining =
    state.manualEntries.length + state.collectionEntries.length + state.autoPlayEntries.length;
  return remaining <= 2;
}

export function startAlgorithmicRadioSession(
  prev: AlgorithmicSessionState,
  opts: {
    kind: AlgorithmicSessionKind;
    seedTrack: TrackItem;
    seedLabel?: string | null;
    initialBatch?: { track: TrackItem; reason?: string | null }[];
    preserveCurrentIfSameTrack?: boolean;
  },
): AlgorithmicSessionStartOutcome {
  const nextGen = prev.sessionGeneration + 1;
  const replacedCollectionCount = prev.collectionEntries.length;
  const previousCollectionSnapshot = [...prev.collectionEntries];
  const sameTrackActive =
    Boolean(opts.preserveCurrentIfSameTrack) &&
    prev.currentTrack !== null &&
    prev.currentTrack.id === opts.seedTrack.id;

  const seenIds = new Set<string>([opts.seedTrack.id, ...prev.manualEntries.map((e) => e.track.id)]);
  const seenWorks = new Set<string>();
  const seedWk = (opts.seedTrack.workKey && opts.seedTrack.workKey.trim()) || computeSimpleWorkKey(opts.seedTrack.title, opts.seedTrack.artist);
  if (seedWk) seenWorks.add(seedWk);
  for (const m of prev.manualEntries) {
    const wk = (m.track.workKey && m.track.workKey.trim()) || computeSimpleWorkKey(m.track.title, m.track.artist);
    if (wk) seenWorks.add(wk);
  }

  const autoPlayEntries: QueueEntry[] = [];
  let seq = 1;
  for (const item of opts.initialBatch ?? []) {
    const t = item.track;
    if (t.isLive || isPreviewTrack(t)) continue;
    if (seenIds.has(t.id)) continue;
    const wk = (t.workKey && t.workKey.trim()) || computeSimpleWorkKey(t.title, t.artist);
    if (wk && seenWorks.has(wk)) continue;
    seenIds.add(t.id);
    if (wk) seenWorks.add(wk);
    autoPlayEntries.push({
      queueEntryId: `qe-radio-${nextGen}-${seq++}`,
      track: t,
      origin: 'autoplay',
      reason: item.reason ?? opts.seedLabel ?? null,
    });
  }

  return {
    state: {
      ...prev,
      sessionKind: opts.kind,
      sessionSeedLabel: opts.seedLabel ?? null,
      sessionGeneration: nextGen,
      // Mulai Wave / Radio activates session continuation WITHOUT changing globalAutoPlayEnabled
      sessionAutoPlayOverride: opts.kind !== 'standard',
      candidatesExhausted: false,
      currentTrack: opts.seedTrack,
      manualEntries: [...prev.manualEntries],
      collectionEntries: [],
      autoPlayEntries,
    },
    keptCurrentTrackWithoutRestart: sameTrackActive,
    replacedCollectionCount,
    previousCollectionSnapshot,
  };
}

export function appendAlgorithmicRefillBatch(
  state: AlgorithmicSessionState,
  opts: {
    expectedGeneration: number;
    expectedSeedTrackId: string;
    batch: { track: TrackItem; reason?: string | null }[];
  },
): { state: AlgorithmicSessionState; addedCount: number } {
  if (
    opts.expectedGeneration !== state.sessionGeneration ||
    state.currentTrack?.id !== opts.expectedSeedTrackId ||
    !isEffectiveAutoPlayEnabled(state)
  ) {
    return { state, addedCount: 0 };
  }

  const seenIds = new Set<string>([
    state.currentTrack.id,
    ...state.manualEntries.map((e) => e.track.id),
    ...state.collectionEntries.map((e) => e.track.id),
    ...state.autoPlayEntries.map((e) => e.track.id),
  ]);
  const seenWorks = new Set<string>();
  const addWk = (t: TrackItem) => {
    const wk = (t.workKey && t.workKey.trim()) || computeSimpleWorkKey(t.title, t.artist);
    if (wk) seenWorks.add(wk);
  };
  addWk(state.currentTrack);
  state.manualEntries.forEach((e) => addWk(e.track));
  state.collectionEntries.forEach((e) => addWk(e.track));
  state.autoPlayEntries.forEach((e) => addWk(e.track));

  const nextAuto = [...state.autoPlayEntries];
  let addedCount = 0;
  for (const item of opts.batch) {
    const t = item.track;
    if (t.isLive || isPreviewTrack(t)) continue;
    if (seenIds.has(t.id)) continue;
    const wk = (t.workKey && t.workKey.trim()) || computeSimpleWorkKey(t.title, t.artist);
    if (wk && seenWorks.has(wk)) continue;
    seenIds.add(t.id);
    if (wk) seenWorks.add(wk);
    nextAuto.push({
      queueEntryId: `qe-refill-${state.sessionGeneration}-${nextAuto.length + 1}`,
      track: t,
      origin: 'autoplay',
      reason: item.reason ?? state.sessionSeedLabel ?? 'Lagu serupa',
    });
    addedCount += 1;
  }

  if (addedCount === 0 && opts.batch.length === 0) {
    return {
      state: { ...state, candidatesExhausted: true },
      addedCount: 0,
    };
  }
  return {
    state: { ...state, autoPlayEntries: nextAuto },
    addedCount,
  };
}

// =========================================================================
// B1 · Now Playing Modes (Classic / Lyrics / Focus) & Reduced-Motion Rules
// =========================================================================

export type NowPlayingMode = 'classic' | 'lyrics' | 'focus';

export type LyricsDisplayState =
  | 'loading'
  | 'live_radio'
  | 'synced'
  | 'unsynced'
  | 'unavailable';

export function normalizeNowPlayingMode(raw: string | null | undefined): NowPlayingMode {
  const v = (raw ?? '').trim().toLowerCase();
  if (v === 'lyrics' || v === 'lirik') return 'lyrics';
  if (v === 'focus' || v === 'fokus') return 'focus';
  return 'classic';
}

export function resolveLyricsDisplayState(opts: {
  loading: boolean;
  isLive: boolean;
  syncedCount: number;
  plainLyrics: string | null | undefined;
}): LyricsDisplayState {
  if (opts.isLive) return 'live_radio';
  if (opts.loading && opts.syncedCount === 0 && !(opts.plainLyrics ?? '').trim()) {
    return 'loading';
  }
  if (opts.syncedCount > 0) return 'synced';
  if ((opts.plainLyrics ?? '').trim().length > 0) return 'unsynced';
  return 'unavailable';
}

export function getTransitionDurationMs(
  prefersReducedMotion: boolean,
  requestedMs = 160,
): number {
  if (prefersReducedMotion) return 0;
  return Math.max(120, Math.min(220, Math.round(requestedMs)));
}

/**
 * Pure presentation mode transition helper verifying that switching Now Playing modes
 * preserves active track, positionMs, playing state, and queue untouched.
 */
export function switchNowPlayingModePreservingPlayback<
  T extends {
    nowPlayingMode: NowPlayingMode;
    currentTrackId: string | null;
    positionMs: number;
    isPlaying: boolean;
    queueIds: string[];
  },
>(state: T, nextMode: NowPlayingMode): T {
  return {
    ...state,
    nowPlayingMode: nextMode,
  };
}

// =========================================================================
// B5 · Device Handoff Wire Safety, Anti-Stale Sequencing & Rollback Logic
// =========================================================================

export function isPrivateLocalFilePath(rawUrl: string | null | undefined): boolean {
  const raw = (rawUrl ?? '').trim();
  if (!raw || raw.startsWith('/api/')) return false;
  if (/^(file|content):\/\//i.test(raw)) return true;
  if (raw.startsWith('/')) return true;
  if (/^[a-zA-Z]:[\\/]/.test(raw)) return true;
  return false;
}

export function sanitizeTrackForWire(track: TrackItem): TrackItem {
  if (!isPrivateLocalFilePath(track.streamUrl) && track.source !== 'offline') {
    return track;
  }
  const httpFallback =
    track.downloadUrl && /^https?:\/\//i.test(track.downloadUrl) ? track.downloadUrl : null;
  if (httpFallback) {
    return {
      ...track,
      source: track.id.startsWith('archive:') ? 'archive_flac' : 'audius',
      streamUrl: httpFallback,
    };
  }
  return {
    ...track,
    streamUrl: '',
  };
}

export function shouldAcceptRemoteSyncState(opts: {
  lastAppliedSeq: number;
  incomingSeq?: number | null;
  lastUpdatedAtMs: number;
  incomingUpdatedAtMs?: number | null;
}): boolean {
  const inSeq = opts.incomingSeq ?? 0;
  if (inSeq > 0 && opts.lastAppliedSeq > 0) {
    return inSeq >= opts.lastAppliedSeq;
  }
  const inTs = opts.incomingUpdatedAtMs ?? 0;
  if (inTs > 0 && opts.lastUpdatedAtMs > 0) {
    return inTs >= opts.lastUpdatedAtMs;
  }
  return true;
}
