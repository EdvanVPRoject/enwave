export type RecallWindow = 'days7' | 'days30' | 'month';

export interface RecallSessionRow {
  id: number;
  trackId: string;
  workKey: string;
  title: string;
  artist: string;
  artistNorm: string;
  genreRaw?: string | null;
  activePlayedMs: number;
  durationMs: number;
  endReason: string;
  endedAtEpochMs: number;
}

export interface RecallArtistStat {
  artist: string;
  validPlays: number;
  activeMs: number;
}

export interface RecallTrackReplayStat {
  workKey: string;
  trackId: string;
  title: string;
  artist: string;
  validPlays: number;
  replays: number;
  activeMs: number;
}

export interface RecallGenreStat {
  genre: string;
  validPlays: number;
  activeMs: number;
}

export interface RecallSummary {
  window: RecallWindow;
  recordingEnabled: boolean;
  totalActiveMs: number;
  totalValidPlays: number;
  totalReplays: number;
  topArtists: RecallArtistStat[];
  mostReplayedTracks: RecallTrackReplayStat[];
  knownGenres: RecallGenreStat[];
  hourlyActiveMs: number[];
  monthOverMonthDeltaPct: number | null;
  previousMonthActiveMs: number;
  verifiedSinceEpochMs: number | null;
  hasLegacyAggregateOnlyHistory: boolean;
}

export function isValidRecallPlay(activePlayedMs: number, durationMs: number, endReason: string): boolean {
  if (activePlayedMs <= 0 || endReason.toLowerCase() === 'failed') return false;
  if (durationMs > 0 && durationMs < 20_000) {
    return activePlayedMs >= Math.max(1, Math.ceil(durationMs * 0.7));
  }
  return activePlayedMs >= 20_000;
}

export function mapKnownGenreLabel(raw?: string | null): string | null {
  const v = (raw ?? '').trim().toUpperCase();
  if (!v || v === 'UNKNOWN' || v === 'TIDAK DIKETAHUI') return null;
  switch (v) {
    case 'INDIE_ID':
    case 'INDIE':
      return 'Indie';
    case 'POP_ID':
    case 'POP_GLOBAL':
    case 'POP':
      return 'Pop';
    case 'ACOUSTIC_CHILL':
    case 'JAZZ_ACOUSTIC':
    case 'ACOUSTIC':
      return 'Akustik & Chill';
    case 'LOFI_CHILL':
    case 'LOFI':
      return 'Lo-Fi';
    case 'ROCK_ALT':
    case 'ROCK':
      return 'Rock & Alt';
    case 'RNB_HIPHOP':
    case 'RNB':
    case 'HIPHOP':
      return 'R&B & Hip-Hop';
    case 'UPBEAT_ELECTRONIC':
    case 'ELECTRONIC':
    case 'EDM':
      return 'Elektronik';
    default:
      return null;
  }
}

export function deduplicateHandoffSessions(rows: RecallSessionRow[]): RecallSessionRow[] {
  const sorted = [...rows].sort((a, b) => a.endedAtEpochMs - b.endedAtEpochMs || a.id - b.id);
  const out: RecallSessionRow[] = [];
  for (const row of sorted) {
    if (row.activePlayedMs <= 0 || row.endReason.toLowerCase() === 'failed') continue;
    const key = (row.workKey || row.trackId).trim().toLowerCase();
    let merged = false;
    for (let i = out.length - 1; i >= 0; i -= 1) {
      const prev = out[i];
      if (Math.abs(row.endedAtEpochMs - prev.endedAtEpochMs) > 3000) break;
      const prevKey = (prev.workKey || prev.trackId).trim().toLowerCase();
      if (prevKey === key && Math.abs(row.activePlayedMs - prev.activePlayedMs) <= 3000) {
        if (row.activePlayedMs > prev.activePlayedMs) out[i] = row;
        merged = true;
        break;
      }
    }
    if (!merged) out.push(row);
  }
  return out;
}

function distributeByLocalHour(
  startMs: number,
  endMs: number,
  tzOffsetMin: number,
  hourlyMs: number[],
): void {
  if (endMs <= startMs) return;
  const offsetMs = tzOffsetMin * 60_000;
  const hourMs = 3_600_000;
  let cur = startMs;
  while (cur < endMs) {
    const localMs = cur + offsetMs;
    const hourIdx = Math.floor(localMs / hourMs);
    const nextBoundaryUtc = (hourIdx + 1) * hourMs - offsetMs;
    const sliceEnd = Math.min(endMs, nextBoundaryUtc);
    const bucket = ((hourIdx % 24) + 24) % 24;
    hourlyMs[bucket] += Math.max(0, sliceEnd - cur);
    cur = sliceEnd > cur ? sliceEnd : endMs;
  }
}

function localDayStartUtc(epochMs: number, tzOffsetMin: number): number {
  const offsetMs = tzOffsetMin * 60_000;
  const d = new Date(epochMs + offsetMs);
  return Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate()) - offsetMs;
}

function localMonthStartUtc(epochMs: number, tzOffsetMin: number, monthDelta = 0): number {
  const offsetMs = tzOffsetMin * 60_000;
  const d = new Date(epochMs + offsetMs);
  return Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + monthDelta, 1) - offsetMs;
}

export function aggregateRecallLocal(opts: {
  rows: RecallSessionRow[];
  window: RecallWindow;
  nowEpochMs: number;
  tzOffsetMin?: number; // East of UTC in minutes (e.g., +420 for WIB UTC+7)
  recordingEnabled?: boolean;
  oldestLegacyHistoryMs?: number | null;
}): RecallSummary {
  const tzOffsetMin = opts.tzOffsetMin ?? -new Date().getTimezoneOffset();
  const rows = deduplicateHandoffSessions(opts.rows);
  const verifiedSinceEpochMs =
    rows.length > 0
      ? Math.min(...rows.map((r) => Math.max(0, r.endedAtEpochMs - r.activePlayedMs)))
      : null;

  const hasLegacyAggregateOnlyHistory =
    opts.oldestLegacyHistoryMs != null &&
    (verifiedSinceEpochMs == null || opts.oldestLegacyHistoryMs < verifiedSinceEpochMs - 60_000);

  const dayMs = 86_400_000;
  const todayStart = localDayStartUtc(opts.nowEpochMs, tzOffsetMin);
  let winStart: number;
  const winEnd = opts.nowEpochMs;
  let prevMonthBounds: [number, number] | null = null;

  if (opts.window === 'days7') {
    winStart = todayStart - 6 * dayMs;
  } else if (opts.window === 'days30') {
    winStart = todayStart - 29 * dayMs;
  } else {
    winStart = localMonthStartUtc(opts.nowEpochMs, tzOffsetMin, 0);
    prevMonthBounds = [localMonthStartUtc(opts.nowEpochMs, tzOffsetMin, -1), winStart];
  }

  let totalActiveMs = 0;
  let totalValidPlays = 0;
  let previousMonthActiveMs = 0;
  const hourlyActiveMs = Array.from({ length: 24 }, () => 0);

  const artistMap = new Map<string, RecallArtistStat>();
  const workMap = new Map<string, RecallTrackReplayStat>();
  const genreMap = new Map<string, RecallGenreStat>();

  for (const row of rows) {
    const sessEnd = row.endedAtEpochMs;
    const sessStart = Math.max(0, sessEnd - row.activePlayedMs);

    if (prevMonthBounds) {
      const cs = Math.max(sessStart, prevMonthBounds[0]);
      const ce = Math.min(sessEnd, prevMonthBounds[1]);
      if (ce > cs) previousMonthActiveMs += ce - cs;
    }

    const clipStart = Math.max(sessStart, winStart);
    const clipEnd = Math.min(sessEnd, winEnd);
    if (clipEnd <= clipStart) continue;

    const clippedMs = clipEnd - clipStart;
    totalActiveMs += clippedMs;
    distributeByLocalHour(clipStart, clipEnd, tzOffsetMin, hourlyActiveMs);

    const validPlay =
      sessEnd >= winStart &&
      sessEnd <= winEnd &&
      isValidRecallPlay(row.activePlayedMs, row.durationMs, row.endReason);
    if (validPlay) totalValidPlays += 1;

    if (row.artistNorm.trim()) {
      const a = artistMap.get(row.artistNorm) ?? {
        artist: row.artist || row.artistNorm,
        validPlays: 0,
        activeMs: 0,
      };
      if (validPlay) a.validPlays += 1;
      a.activeMs += clippedMs;
      artistMap.set(row.artistNorm, a);
    }

    const wk = row.workKey || row.trackId;
    const w = workMap.get(wk) ?? {
      workKey: wk,
      trackId: row.trackId,
      title: row.title,
      artist: row.artist,
      validPlays: 0,
      replays: 0,
      activeMs: 0,
    };
    if (validPlay) w.validPlays += 1;
    w.activeMs += clippedMs;
    workMap.set(wk, w);

    const gLabel = mapKnownGenreLabel(row.genreRaw);
    if (gLabel) {
      const g = genreMap.get(gLabel) ?? { genre: gLabel, validPlays: 0, activeMs: 0 };
      if (validPlay) g.validPlays += 1;
      g.activeMs += clippedMs;
      genreMap.set(gLabel, g);
    }
  }

  const topArtists = [...artistMap.values()]
    .filter((a) => a.validPlays > 0 || a.activeMs > 0)
    .sort((a, b) => b.activeMs - a.activeMs || b.validPlays - a.validPlays)
    .slice(0, 8);

  let totalReplays = 0;
  const mostReplayedTracks: RecallTrackReplayStat[] = [];
  for (const w of workMap.values()) {
    const replays = Math.max(0, w.validPlays - 1);
    totalReplays += replays;
    if (replays >= 1) {
      mostReplayedTracks.push({ ...w, replays });
    }
  }
  mostReplayedTracks.sort((a, b) => b.replays - a.replays || b.activeMs - a.activeMs);

  const knownGenres = [...genreMap.values()].sort((a, b) => b.activeMs - a.activeMs);

  const monthOverMonthDeltaPct =
    opts.window === 'month' && previousMonthActiveMs > 0
      ? Math.round(((totalActiveMs - previousMonthActiveMs) / previousMonthActiveMs) * 1000) / 10
      : null;

  return {
    window: opts.window,
    recordingEnabled: opts.recordingEnabled ?? true,
    totalActiveMs,
    totalValidPlays,
    totalReplays,
    topArtists,
    mostReplayedTracks: mostReplayedTracks.slice(0, 8),
    knownGenres,
    hourlyActiveMs,
    monthOverMonthDeltaPct,
    previousMonthActiveMs,
    verifiedSinceEpochMs,
    hasLegacyAggregateOnlyHistory,
  };
}

export function formatRecallActiveDuration(ms: number): string {
  if (ms <= 0) return '0 mnt';
  const totalMin = Math.floor(ms / 60_000);
  const hours = Math.floor(totalMin / 60);
  const mins = totalMin % 60;
  if (hours > 0 && mins > 0) return `${hours}j ${mins}m`;
  if (hours > 0) return `${hours}j`;
  if (totalMin > 0) return `${totalMin} mnt`;
  return `${Math.max(1, Math.floor(ms / 1000))} dtk`;
}
