import type { TrackItem } from '../types.ts';

export const LIBRARY_BACKUP_SCHEMA_VERSION = 1;

export interface BackupPlaylistEntry {
  id: string;
  name: string;
  tracks: TrackItem[];
}

export interface BackupPortablePreferences {
  preferredQuality?: string;
  recommendationMode?: string;
  autoPlayEnabled?: boolean;
  crossfadeSec?: number;
  volumeNormalizationEnabled?: boolean;
  nowPlayingMode?: string;
}

export interface LibraryBackupV1 {
  schemaVersion: number;
  exportedAt: string;
  playlists: BackupPlaylistEntry[];
  favorites: TrackItem[];
  preferences: BackupPortablePreferences;
}

export interface LibraryImportSummary {
  schemaVersion: number;
  playlistsAdded: number;
  playlistsMerged: number;
  playlistEntriesAdded: number;
  favoritesAdded: number;
  duplicatesPreserved: number;
  skippedInvalid: number;
  preferencesApplied: boolean;
}

const SENSITIVE_QUERY_MARKERS = [
  'token=',
  'sig=',
  'signature=',
  'x-amz-',
  'expires=',
  'auth=',
  'apikey=',
  'api_key=',
  'key=',
  'access_token=',
  'secret=',
];

export function isUnsafeOrPrivateBackupUrl(raw: string | null | undefined): boolean {
  const trimmed = (raw ?? '').trim();
  if (!trimmed) return false;
  const lower = trimmed.toLowerCase();
  if (
    lower.startsWith('file://') ||
    lower.startsWith('content://') ||
    lower.startsWith('\\\\') ||
    lower.startsWith('/storage/') ||
    lower.startsWith('/data/') ||
    lower.startsWith('/users/') ||
    lower.startsWith('/home/') ||
    lower.startsWith('/var/') ||
    lower.startsWith('/tmp/') ||
    lower.startsWith('/mnt/')
  ) {
    return true;
  }
  if (/^[a-zA-Z]:[\\/]/.test(trimmed)) return true;
  const qIdx = lower.indexOf('?');
  if (qIdx >= 0) {
    const query = lower.slice(qIdx + 1);
    if (SENSITIVE_QUERY_MARKERS.some((m) => query.includes(m))) return true;
  }
  return false;
}

export function sanitizeTrackForBackup(track: TrackItem): TrackItem {
  const safeSource =
    track.source === 'offline'
      ? track.id.startsWith('archive:')
        ? 'archive_flac'
        : track.id.startsWith('radio:')
          ? 'radio_flac'
          : 'audius'
      : track.source;
  return {
    ...track,
    source: safeSource,
    streamUrl: isUnsafeOrPrivateBackupUrl(track.streamUrl) ? '' : track.streamUrl,
    downloadUrl: isUnsafeOrPrivateBackupUrl(track.downloadUrl) ? null : track.downloadUrl ?? null,
    artworkUrl: isUnsafeOrPrivateBackupUrl(track.artworkUrl) ? null : track.artworkUrl ?? null,
  };
}

export function buildPortableLibraryBackup(input: {
  playlists: BackupPlaylistEntry[];
  favorites: TrackItem[];
  preferences?: BackupPortablePreferences;
  exportedAt?: string;
}): LibraryBackupV1 {
  return {
    schemaVersion: LIBRARY_BACKUP_SCHEMA_VERSION,
    exportedAt: input.exportedAt ?? new Date().toISOString(),
    playlists: input.playlists.map((pl) => ({
      id: pl.id,
      name: pl.name,
      tracks: pl.tracks.map(sanitizeTrackForBackup),
    })),
    favorites: input.favorites.map(sanitizeTrackForBackup),
    preferences: {
      ...(input.preferences?.preferredQuality
        ? { preferredQuality: input.preferences.preferredQuality }
        : {}),
      ...(input.preferences?.recommendationMode
        ? { recommendationMode: input.preferences.recommendationMode }
        : {}),
      ...(typeof input.preferences?.autoPlayEnabled === 'boolean'
        ? { autoPlayEnabled: input.preferences.autoPlayEnabled }
        : {}),
      ...(typeof input.preferences?.crossfadeSec === 'number'
        ? { crossfadeSec: Math.max(0, Math.min(12, Math.round(input.preferences.crossfadeSec))) }
        : {}),
      ...(typeof input.preferences?.volumeNormalizationEnabled === 'boolean'
        ? { volumeNormalizationEnabled: input.preferences.volumeNormalizationEnabled }
        : {}),
      ...(input.preferences?.nowPlayingMode
        ? { nowPlayingMode: input.preferences.nowPlayingMode }
        : {}),
    },
  };
}

export function validateLibraryBackupJson(
  rawJson: string,
): { ok: true; backup: LibraryBackupV1; skippedInvalid: number } | { ok: false; error: string } {
  let parsed: unknown;
  try {
    parsed = JSON.parse(rawJson);
  } catch (err) {
    return {
      ok: false,
      error: `Format JSON rusak: ${err instanceof Error ? err.message : String(err)}`,
    };
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    return { ok: false, error: 'Payload ekspor harus berupa objek JSON.' };
  }
  const obj = parsed as Record<string, unknown>;
  const ver = typeof obj.schemaVersion === 'number' ? obj.schemaVersion : -1;
  if (ver !== LIBRARY_BACKUP_SCHEMA_VERSION) {
    return {
      ok: false,
      error: `Versi skema tidak didukung: v${ver} (hanya mendukung v${LIBRARY_BACKUP_SCHEMA_VERSION}).`,
    };
  }
  if (obj.playlists !== undefined && !Array.isArray(obj.playlists)) {
    return { ok: false, error: 'Field playlists harus berupa array.' };
  }
  if (obj.favorites !== undefined && !Array.isArray(obj.favorites)) {
    return { ok: false, error: 'Field favorites harus berupa array.' };
  }

  let skippedInvalid = 0;
  const playlists: BackupPlaylistEntry[] = [];
  for (const rawPl of (obj.playlists as unknown[]) ?? []) {
    if (!rawPl || typeof rawPl !== 'object') {
      skippedInvalid++;
      continue;
    }
    const p = rawPl as Record<string, unknown>;
    const name = typeof p.name === 'string' ? p.name.trim() : '';
    if (!name) {
      skippedInvalid++;
      continue;
    }
    const id = typeof p.id === 'string' ? p.id.trim() : '';
    const tracks: TrackItem[] = [];
    for (const rawTr of Array.isArray(p.tracks) ? p.tracks : []) {
      const tr = rawTr as Partial<TrackItem> | null;
      if (!tr || typeof tr.id !== 'string' || !tr.id.trim() || typeof tr.title !== 'string' || !tr.title.trim()) {
        skippedInvalid++;
        continue;
      }
      tracks.push(sanitizeTrackForBackup(tr as TrackItem));
    }
    playlists.push({ id, name, tracks });
  }

  const favorites: TrackItem[] = [];
  for (const rawFav of (obj.favorites as unknown[]) ?? []) {
    const tr = rawFav as Partial<TrackItem> | null;
    if (!tr || typeof tr.id !== 'string' || !tr.id.trim() || typeof tr.title !== 'string' || !tr.title.trim()) {
      skippedInvalid++;
      continue;
    }
    favorites.push(sanitizeTrackForBackup(tr as TrackItem));
  }

  const rawPrefs =
    obj.preferences && typeof obj.preferences === 'object' && !Array.isArray(obj.preferences)
      ? (obj.preferences as BackupPortablePreferences)
      : {};

  return {
    ok: true,
    skippedInvalid,
    backup: {
      schemaVersion: ver,
      exportedAt: typeof obj.exportedAt === 'string' ? obj.exportedAt : '',
      playlists,
      favorites,
      preferences: rawPrefs,
    },
  };
}

/**
 * Pure multiset merge diff preserving intentional duplicates inside a playlist while
 * ensuring importing the same backup twice adds zero duplicate rows.
 */
export function computePlaylistMergeAppend(
  existingTrackIds: string[],
  incomingTracks: TrackItem[],
): { toAppend: TrackItem[]; duplicatesPreserved: number } {
  const existingCounts = new Map<string, number>();
  for (const id of existingTrackIds) {
    existingCounts.set(id, (existingCounts.get(id) ?? 0) + 1);
  }
  const incomingSeen = new Map<string, number>();
  const toAppend: TrackItem[] = [];
  let duplicatesPreserved = 0;

  for (const tr of incomingTracks) {
    const nth = (incomingSeen.get(tr.id) ?? 0) + 1;
    incomingSeen.set(tr.id, nth);
    if (nth > 1) duplicatesPreserved++;
    const already = existingCounts.get(tr.id) ?? 0;
    if (nth > already) {
      toAppend.push(tr);
    }
  }
  return { toAppend, duplicatesPreserved };
}

/**
 * Bounded LRU Map for temporary in-memory/catalog cache (never touches explicit offline downloads).
 */
export class BoundedLruCache<V> {
  private readonly store = new Map<string, V>();
  private readonly maxEntries: number;

  constructor(maxEntries = 24) {
    this.maxEntries = Math.max(1, maxEntries);
  }

  public get(key: string): V | undefined {
    const val = this.store.get(key);
    if (val === undefined) return undefined;
    // Refresh LRU recency
    this.store.delete(key);
    this.store.set(key, val);
    return val;
  }

  public set(key: string, value: V): void {
    if (this.store.has(key)) this.store.delete(key);
    this.store.set(key, value);
    while (this.store.size > this.maxEntries) {
      const oldestKey = this.store.keys().next().value;
      if (oldestKey === undefined) break;
      this.store.delete(oldestKey);
    }
  }

  public has(key: string): boolean {
    return this.store.has(key);
  }

  public get size(): number {
    return this.store.size;
  }

  public clear(): void {
    this.store.clear();
  }

  public values(): IterableIterator<V> {
    return this.store.values();
  }
}
