import type { LyricLine, LyricWord, RepeatMode, SyncState, TrackItem } from '../types.ts';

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
