import type { TrackItem } from '../types.ts';

export const MAX_DESKTOP_FALLBACK_ATTEMPTS = 2;

export type DesktopFallbackDecision =
  | {
      kind: 'try_candidate';
      track: TrackItem;
      preservePositionMs: number;
      attemptNumber: number;
    }
  | {
      kind: 'exhausted';
      message: string;
      canRetryWhenOnline: boolean;
    };

function normalizeWorkPart(raw: string): string {
  return raw
    .toLowerCase()
    .replace(/\([^)]*\)/g, ' ')
    .replace(/\[[^\]]*\]/g, ' ')
    .replace(/[^a-z0-9\s]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function inferRecordingKind(track: TrackItem): string {
  if (track.recordingKind && track.recordingKind !== 'unknown') {
    return track.recordingKind;
  }
  const lower = (track.rawTitle ?? track.title).toLowerCase();
  if (/\b(remix|jedag|slowed|sped up|nightcore|dj)\b/.test(lower)) return 'remix';
  if (/\b(cover|karaoke)\b/.test(lower)) return 'cover';
  if (/\b(live|concert)\b/.test(lower)) return 'live';
  if (/\b(acoustic|akustik)\b/.test(lower)) return 'acoustic';
  if (/\b(1 hour|mix|compilation)\b/.test(lower)) return 'long_mix';
  if (track.source === 'itunes_preview') return 'preview';
  return 'original';
}

export function isFallbackVersionCompatible(original: TrackItem, candidate: TrackItem): boolean {
  const origWork =
    original.workKey?.trim().toLowerCase() ||
    `${normalizeWorkPart(original.artist)}::${normalizeWorkPart(original.title)}`;
  const candWork =
    candidate.workKey?.trim().toLowerCase() ||
    `${normalizeWorkPart(candidate.artist)}::${normalizeWorkPart(candidate.title)}`;
  if (!origWork || !candWork || origWork !== candWork) return false;

  const origKind = inferRecordingKind(original);
  const candKind = inferRecordingKind(candidate);
  if (origKind === 'original' || origKind === 'unknown') {
    return candKind === 'original' || candKind === 'unknown';
  }
  return candKind === origKind;
}

/**
 * B6 Bounded Multi-Source Fallback Controller for Desktop Playback & Queue.
 * Prevents retry loops, rejects incompatible remix/cover/preview versions for original tracks,
 * respects blocked tracks, preserves seekable position, and surfaces offline retry guidance.
 */
export function selectDesktopAudioFallback(input: {
  failedTrack: TrackItem;
  resumePositionMs: number;
  attemptCountSoFar: number;
  triedUrls: ReadonlySet<string>;
  blockedTrackIds: ReadonlySet<string>;
  blockedWorkKeys: ReadonlySet<string>;
  candidates: TrackItem[];
  isOnline: boolean;
}): DesktopFallbackDecision {
  if (!input.isOnline) {
    return {
      kind: 'exhausted',
      message: 'Sedang offline. Coba lagi setelah jaringan kembali.',
      canRetryWhenOnline: true,
    };
  }
  if (input.attemptCountSoFar >= MAX_DESKTOP_FALLBACK_ATTEMPTS) {
    return {
      kind: 'exhausted',
      message: `Sumber alternatif gagal setelah ${MAX_DESKTOP_FALLBACK_ATTEMPTS} percobaan.`,
      canRetryWhenOnline: true,
    };
  }
  const failedWork =
    input.failedTrack.workKey?.trim().toLowerCase() ||
    `${normalizeWorkPart(input.failedTrack.artist)}::${normalizeWorkPart(input.failedTrack.title)}`;
  if (
    input.blockedTrackIds.has(input.failedTrack.id) ||
    (failedWork && input.blockedWorkKeys.has(failedWork))
  ) {
    return {
      kind: 'exhausted',
      message: 'Lagu ini diblokir oleh pengguna.',
      canRetryWhenOnline: false,
    };
  }

  const safePos = input.failedTrack.isLive ? 0 : Math.max(0, input.resumePositionMs);

  // 1. Direct downloadUrl fallback if safe HTTP and untried
  const directUrl = input.failedTrack.downloadUrl?.trim() ?? '';
  if (
    (directUrl.startsWith('http://') || directUrl.startsWith('https://')) &&
    !input.triedUrls.has(directUrl) &&
    directUrl !== input.failedTrack.streamUrl
  ) {
    const nextSource =
      input.failedTrack.source === 'offline'
        ? input.failedTrack.id.startsWith('archive:')
          ? 'archive_flac'
          : 'audius'
        : input.failedTrack.source;
    return {
      kind: 'try_candidate',
      track: { ...input.failedTrack, source: nextSource, streamUrl: directUrl },
      preservePositionMs: safePos,
      attemptNumber: input.attemptCountSoFar + 1,
    };
  }

  // 2. Compatible external candidate matching recording identity & version
  for (const cand of input.candidates) {
    const url = (cand.streamUrl ?? '').trim();
    if (!url || input.triedUrls.has(url)) continue;
    if (input.blockedTrackIds.has(cand.id)) continue;
    const candWork =
      cand.workKey?.trim().toLowerCase() ||
      `${normalizeWorkPart(cand.artist)}::${normalizeWorkPart(cand.title)}`;
    if (candWork && input.blockedWorkKeys.has(candWork)) continue;
    if (cand.source === 'itunes_preview' && input.failedTrack.source !== 'itunes_preview') {
      continue;
    }
    if (!isFallbackVersionCompatible(input.failedTrack, cand)) continue;
    return {
      kind: 'try_candidate',
      track: cand,
      preservePositionMs: cand.isLive ? 0 : safePos,
      attemptNumber: input.attemptCountSoFar + 1,
    };
  }

  return {
    kind: 'exhausted',
    message: 'Sumber audio alternatif yang cocok tidak ditemukan. Coba lagi nanti.',
    canRetryWhenOnline: true,
  };
}

/**
 * Offline-first local search filter across offline downloads, favorites, history, and cached catalogs.
 */
export function filterOfflineLibraryTracks(query: string, pool: TrackItem[], limit = 24): TrackItem[] {
  const tokens = query
    .toLowerCase()
    .split(/\s+/)
    .filter((t) => t.length > 0);
  if (tokens.length === 0) return [];
  const seen = new Set<string>();
  const out: TrackItem[] = [];
  for (const tr of pool) {
    if (seen.has(tr.id)) continue;
    const hay = `${tr.title} ${tr.artist} ${tr.album ?? ''}`.toLowerCase();
    if (tokens.every((tok) => hay.includes(tok))) {
      seen.add(tr.id);
      out.push(tr);
      if (out.length >= limit) break;
    }
  }
  return out;
}
