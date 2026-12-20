import type {
  AppSettings,
  CatalogDetail,
  DeviceKind,
  DownloadProgressEvent,
  LyricsResult,
  OfflineTrackRecord,
  PairInfo,
  PlayHistoryEntry,
  PlaylistDetail,
  PlaylistSummary,
  RecommendationMode,
  RepeatMode,
  SyncState,
  TrackItem,
} from '../types.ts';

export interface RankedRecommendationItem {
  track: TrackItem;
  score: number;
  reason: string;
  isNewArtist: boolean;
}

const STORAGE_DEVICE_ID = 'enwave_device_id';
const STORAGE_SYNC_URL = 'enwave_sync_server_url';

function isTauriRuntime(): boolean {
  return typeof window !== 'undefined' && '__TAURI_INTERNALS__' in window;
}

export function detectDeviceKind(): DeviceKind {
  const ua = navigator.userAgent.toLowerCase();
  if (/android|iphone|ipad|ipod/.test(ua)) return 'mobile';
  if (isTauriRuntime()) return 'desktop';
  return 'web';
}

export function getOrCreateDeviceId(): string {
  const existing = localStorage.getItem(STORAGE_DEVICE_ID);
  if (existing) return existing;
  const generated = `${detectDeviceKind()}-${Math.random().toString(36).slice(2, 9)}`;
  localStorage.setItem(STORAGE_DEVICE_ID, generated);
  return generated;
}

export function getConfiguredSyncUrl(): string {
  const saved = localStorage.getItem(STORAGE_SYNC_URL)?.trim();
  if (saved) return saved.replace(/\/$/, '');
  if (isTauriRuntime()) {
    return detectDeviceKind() === 'mobile' ? 'http://127.0.0.1:18787' : 'http://127.0.0.1:8787';
  }
  return window.location.origin;
}

export function setConfiguredSyncUrl(url: string): void {
  const trimmed = url.trim().replace(/\/$/, '');
  if (!trimmed) {
    localStorage.removeItem(STORAGE_SYNC_URL);
  } else {
    localStorage.setItem(STORAGE_SYNC_URL, trimmed);
  }
}

export interface StreamInfo {
  trackId: string;
  codec?: string | null;
  bitrateKbps?: number | null;
  totalBytes?: number | null;
}

export type SyncListener = {
  onStreamInfo?: (info: StreamInfo) => void;
  onState: (state: SyncState) => void;
  onDownloadProgress: (ev: DownloadProgressEvent) => void;
  onConnectionChange: (connected: boolean) => void;
};

export class SyncClient {
  public readonly deviceId: string;
  public readonly deviceKind: DeviceKind;
  private deviceName: string;
  private serverOrigin: string;
  private ws: WebSocket | null = null;
  private reconnectTimer: number | null = null;
  private lastAppliedStateSeq = 0;
  private lastAppliedUpdatedAtMs = 0;
  private listener: SyncListener;

  constructor(listener: SyncListener) {
    this.listener = listener;
    this.deviceId = getOrCreateDeviceId();
    this.deviceKind = detectDeviceKind();
    this.deviceName =
      this.deviceKind === 'mobile'
        ? 'HP Android (ENWave)'
        : this.deviceKind === 'desktop'
          ? 'Desktop Windows'
          : 'Web Browser';
    this.serverOrigin = getConfiguredSyncUrl();
  }

  public getServerOrigin(): string {
    return this.serverOrigin;
  }

  public setDeviceName(name: string): void {
    if (name.trim()) {
      this.deviceName = name.trim();
    }
  }

  public updateServerOrigin(url: string): void {
    setConfiguredSyncUrl(url);
    this.serverOrigin = getConfiguredSyncUrl();
    this.connect();
  }

  public connect(): void {
    if (this.reconnectTimer !== null) {
      window.clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    if (this.ws) {
      this.ws.close();
      this.ws = null;
    }

    const wsBase = this.serverOrigin.replace(/^http:/i, 'ws:').replace(/^https:/i, 'wss:');
    const wsUrl = `${wsBase}/ws/sync`;

    try {
      const sock = new WebSocket(wsUrl);
      this.ws = sock;

      sock.onopen = () => {
        if (this.ws !== sock) return;
        this.lastAppliedStateSeq = 0;
        this.lastAppliedUpdatedAtMs = 0;
        this.listener.onConnectionChange(true);
        this.send({
          type: 'REGISTER_DEVICE',
          payload: {
            deviceId: this.deviceId,
            name: this.deviceName,
            kind: this.deviceKind,
          },
        });
      };

      sock.onmessage = (event) => {
        if (this.ws !== sock) return;
        try {
          const msg = JSON.parse(String(event.data));
          if (msg.type === 'STATE_SYNC') {
            const incoming = msg.payload as SyncState;
            const inSeq = incoming.stateSeq ?? 0;
            const inTs = incoming.updatedAtEpochMs ?? 0;
            if (inSeq > 0 && this.lastAppliedStateSeq > 0 && inSeq < this.lastAppliedStateSeq) {
              return;
            }
            if (inSeq === 0 && inTs > 0 && this.lastAppliedUpdatedAtMs > 0 && inTs < this.lastAppliedUpdatedAtMs) {
              return;
            }
            if (inSeq > 0) this.lastAppliedStateSeq = inSeq;
            if (inTs > 0) this.lastAppliedUpdatedAtMs = inTs;
            this.listener.onState(incoming);
          } else if (msg.type === 'STREAM_INFO') {
            this.listener.onStreamInfo?.(msg.payload as StreamInfo);
          } else if (msg.type === 'DOWNLOAD_PROGRESS') {
            this.listener.onDownloadProgress(msg.payload as DownloadProgressEvent);
          }
        } catch {
          // ignore malformed messages
        }
      };

      sock.onclose = () => {
        if (this.ws !== sock) return;
        this.listener.onConnectionChange(false);
        this.scheduleReconnect();
      };

      sock.onerror = () => {
        this.listener.onConnectionChange(false);
      };
    } catch {
      this.listener.onConnectionChange(false);
      this.scheduleReconnect();
    }
  }

  private scheduleReconnect(): void {
    if (this.reconnectTimer !== null) return;
    this.reconnectTimer = window.setTimeout(() => {
      this.reconnectTimer = null;
      this.connect();
    }, 3000);
  }

  public send(cmd: { type: string; payload?: unknown }): void {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify(cmd));
    }
  }

  public playPlaylist(tracks: TrackItem[], startIndex = 0): void {
    this.send({
      type: 'PLAY_PLAYLIST',
      payload: {
        tracks,
        startIndex,
        deviceId: this.deviceId,
      },
    });
  }

  public prevTrack(positionMs: number): void {
    this.send({ type: 'PREV_TRACK', payload: { positionMs } });
  }

  public setShuffle(enabled: boolean): void {
    this.send({ type: 'SET_SHUFFLE', payload: { enabled } });
  }

  public setShuffleMode(mode: 'off' | 'standard' | 'smart' | 'flow'): void {
    this.send({ type: 'SET_SHUFFLE_MODE', payload: { mode } });
  }

  public setRepeat(mode: RepeatMode): void {
    this.send({ type: 'SET_REPEAT', payload: { mode } });
  }

  public clearQueue(): void {
    this.send({ type: 'CLEAR_QUEUE' });
  }

  public async searchOnline(
    query: string,
    source = 'all',
    signal?: AbortSignal,
  ): Promise<TrackItem[]> {
    const url = `${this.serverOrigin}/api/search?q=${encodeURIComponent(query)}&source=${encodeURIComponent(source)}`;
    const res = await fetch(url, { signal });
    if (!res.ok) throw new Error('Gagal melakukan pencarian');
    return (await res.json()) as TrackItem[];
  }

  public async getCatalog(slug: string): Promise<CatalogDetail | null> {
    const url = `${this.serverOrigin}/api/catalog/${encodeURIComponent(slug)}`;
    const res = await fetch(url);
    if (!res.ok) return null;
    return (await res.json()) as CatalogDetail;
  }

  public async getRecommendations(
    track: TrackItem,
    excludeIds: string[] = [],
    mode: RecommendationMode = 'balanced',
  ): Promise<TrackItem[]> {
    const detailed = await this.getRecommendationsDetailed(track, excludeIds, mode);
    return detailed.map((item) => item.track);
  }

  public async getRecommendationsDetailed(
    track: TrackItem,
    excludeIds: string[] = [],
    mode: RecommendationMode = 'balanced',
    sessionKind: 'standard' | 'wave' | 'track_radio' | 'artist_radio' = 'standard',
    seedArtist?: string,
  ): Promise<RankedRecommendationItem[]> {
    const params = new URLSearchParams({
      track_id: track.id,
      title: track.title,
      artist: track.artist,
      mode,
      session_kind: sessionKind,
      detailed: '1',
    });
    if (seedArtist) params.set('seed_artist', seedArtist);
    if (track.category) params.set('category', track.category);
    if (track.durationMs && track.durationMs > 0) params.set('duration_ms', String(track.durationMs));
    if (excludeIds.length > 0) params.set('exclude_ids', excludeIds.slice(0, 20).join(','));
    const res = await fetch(`${this.serverOrigin}/api/recommendations?${params.toString()}`);
    if (!res.ok) return [];
    const data = (await res.json()) as Array<RankedRecommendationItem | TrackItem>;
    return data.map((entry) => {
      if ('track' in entry && entry.track) {
        return {
          track: entry.track,
          score: typeof entry.score === 'number' ? entry.score : 0.7,
          reason: entry.reason || 'Lagu serupa',
          isNewArtist: Boolean(entry.isNewArtist),
        };
      }
      return {
        track: entry as TrackItem,
        score: 0.7,
        reason: 'Lagu serupa',
        isNewArtist: false,
      };
    });
  }

  public async blockTrack(track: TrackItem): Promise<void> {
    await fetch(`${this.serverOrigin}/api/signals/block`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ trackId: track.id, title: track.title, artist: track.artist, blocked: true }),
    });
  }

  public async unblockTrack(trackId: string): Promise<void> {
    await fetch(`${this.serverOrigin}/api/signals/block`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ trackId, blocked: false }),
    });
  }

  public async submitSoftFeedback(
    track: TrackItem,
    kind: 'less_like_this' | 'less_artist',
  ): Promise<void> {
    await fetch(`${this.serverOrigin}/api/signals/feedback`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        trackId: track.id,
        title: track.title,
        artist: track.artist,
        kind,
      }),
    });
  }

  public async resolveAudioAlternative(title: string, artist: string): Promise<TrackItem | null> {
    const url = `${this.serverOrigin}/api/resolve-audio?title=${encodeURIComponent(title)}&artist=${encodeURIComponent(artist)}`;
    const res = await fetch(url);
    if (!res.ok) return null;
    const data = (await res.json()) as { found: boolean; track: TrackItem | null };
    return data.found && data.track ? data.track : null;
  }

  public async fetchRecallSummary(range: '7d' | '30d' | 'month'): Promise<import('../utils/recallLogic.ts').RecallSummary | null> {
    const tzOffsetMin = -new Date().getTimezoneOffset();
    const res = await fetch(
      `${this.serverOrigin}/api/recall?range=${encodeURIComponent(range)}&tz_offset_min=${tzOffsetMin}`,
    );
    if (!res.ok) return null;
    return (await res.json()) as import('../utils/recallLogic.ts').RecallSummary;
  }

  public async setRecallRecordingEnabled(recordingEnabled: boolean): Promise<boolean> {
    const res = await fetch(`${this.serverOrigin}/api/recall/settings`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ recordingEnabled }),
    });
    return res.ok;
  }

  public async clearRecallData(): Promise<boolean> {
    const res = await fetch(`${this.serverOrigin}/api/recall`, { method: 'DELETE' });
    return res.ok;
  }

  public async exportLibraryBackup(): Promise<import('../utils/libraryBackup.ts').LibraryBackupV1 | null> {
    const res = await fetch(`${this.serverOrigin}/api/library/export`);
    if (!res.ok) return null;
    return (await res.json()) as import('../utils/libraryBackup.ts').LibraryBackupV1;
  }

  public async importLibraryBackup(
    rawJson: string,
  ): Promise<
    | { ok: true; summary: import('../utils/libraryBackup.ts').LibraryImportSummary }
    | { ok: false; error: string }
  > {
    const res = await fetch(`${this.serverOrigin}/api/library/import`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: rawJson,
    });
    if (!res.ok) {
      const errBody = (await res.json().catch(() => null)) as { error?: string } | null;
      return { ok: false, error: errBody?.error ?? `Gagal impor (HTTP ${res.status})` };
    }
    const summary =
      (await res.json()) as import('../utils/libraryBackup.ts').LibraryImportSummary;
    return { ok: true, summary };
  }

  public async fetchLyrics(track: TrackItem): Promise<LyricsResult | null> {
    const durParam =
      track.durationMs && track.durationMs > 0 ? `&durationMs=${Math.round(track.durationMs)}` : '';
    const url = `${this.serverOrigin}/api/lyrics?title=${encodeURIComponent(track.title)}&artist=${encodeURIComponent(track.artist)}&track_id=${encodeURIComponent(track.id)}${durParam}`;
    const res = await fetch(url);
    if (!res.ok) return null;
    return (await res.json()) as LyricsResult;
  }

  public async listDownloads(): Promise<OfflineTrackRecord[]> {
    const res = await fetch(`${this.serverOrigin}/api/downloads`);
    if (!res.ok) return [];
    return (await res.json()) as OfflineTrackRecord[];
  }

  public async startDownload(track: TrackItem): Promise<void> {
    const res = await fetch(`${this.serverOrigin}/api/downloads`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(track),
    });
    if (!res.ok) {
      const body = await res.json().catch(() => ({ error: 'Download ditolak' }));
      throw new Error(body.error ?? 'Gagal memulai unduhan');
    }
  }

  public async deleteDownload(trackId: string): Promise<void> {
    await fetch(`${this.serverOrigin}/api/downloads?id=${encodeURIComponent(trackId)}`, {
      method: 'DELETE',
    });
  }

  public async listFavorites(): Promise<TrackItem[]> {
    const res = await fetch(`${this.serverOrigin}/api/favorites`);
    if (!res.ok) return [];
    return (await res.json()) as TrackItem[];
  }

  public async toggleFavorite(track: TrackItem): Promise<boolean> {
    const res = await fetch(`${this.serverOrigin}/api/favorites/toggle`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(track),
    });
    if (!res.ok) return false;
    const data = (await res.json()) as { isFavorite: boolean };
    return data.isFavorite;
  }

  public async listPlaylists(): Promise<PlaylistSummary[]> {
    const res = await fetch(`${this.serverOrigin}/api/playlists`);
    if (!res.ok) return [];
    return (await res.json()) as PlaylistSummary[];
  }

  public async createPlaylist(name: string): Promise<PlaylistSummary> {
    const res = await fetch(`${this.serverOrigin}/api/playlists`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name }),
    });
    if (!res.ok) throw new Error('Gagal membuat playlist');
    return (await res.json()) as PlaylistSummary;
  }

  public async deletePlaylist(id: string): Promise<void> {
    await fetch(`${this.serverOrigin}/api/playlists/${encodeURIComponent(id)}`, {
      method: 'DELETE',
    });
  }

  public async getPlaylistDetail(id: string): Promise<PlaylistDetail | null> {
    const res = await fetch(`${this.serverOrigin}/api/playlists/${encodeURIComponent(id)}`);
    if (!res.ok) return null;
    return (await res.json()) as PlaylistDetail;
  }

  public async addTrackToPlaylist(playlistId: string, track: TrackItem): Promise<void> {
    const res = await fetch(
      `${this.serverOrigin}/api/playlists/${encodeURIComponent(playlistId)}/tracks`,
      {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(track),
      },
    );
    if (!res.ok) throw new Error('Gagal menambahkan lagu ke playlist');
  }

  public async removeTrackFromPlaylist(playlistId: string, trackId: string): Promise<void> {
    await fetch(
      `${this.serverOrigin}/api/playlists/${encodeURIComponent(playlistId)}/tracks?track_id=${encodeURIComponent(trackId)}`,
      { method: 'DELETE' },
    );
  }

  public async listHistory(limit = 50): Promise<PlayHistoryEntry[]> {
    const res = await fetch(`${this.serverOrigin}/api/history?limit=${limit}`);
    if (!res.ok) return [];
    return (await res.json()) as PlayHistoryEntry[];
  }

  public async clearHistory(): Promise<void> {
    await fetch(`${this.serverOrigin}/api/history`, { method: 'DELETE' });
  }

  public async getSettings(): Promise<AppSettings> {
    const res = await fetch(`${this.serverOrigin}/api/settings`);
    if (!res.ok) {
      return { youtubeApiKey: '', preferredQuality: 'lossless', deviceName: this.deviceName };
    }
    return (await res.json()) as AppSettings;
  }

  public async saveSettings(settings: AppSettings): Promise<AppSettings> {
    const res = await fetch(`${this.serverOrigin}/api/settings`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(settings),
    });
    return (await res.json()) as AppSettings;
  }

  public async recordListeningSession(event: import('../utils/listening.ts').ListeningEvent): Promise<void> {
    const response = await fetch(`${this.serverOrigin}/api/signals/session`, {
      method: 'POST', keepalive: true,
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(event),
    });
    if (!response.ok) throw new Error('Sesi dengar gagal disimpan');
  }

  public async savePlaybackSession(session: unknown): Promise<void> {
    try {
      await fetch(`${this.serverOrigin}/api/session`, {
        keepalive: true,
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(session),
      });
    } catch {
      // keep localStorage snapshot intact when offline
    }
  }

  public async loadPlaybackSession(): Promise<unknown | null> {
    try {
      const res = await fetch(`${this.serverOrigin}/api/session`);
      if (!res.ok) return null;
      return (await res.json()) as unknown | null;
    } catch {
      return null;
    }
  }

  public async getPairInfo(): Promise<PairInfo | null> {
    const res = await fetch(`${this.serverOrigin}/api/pair-info`);
    if (!res.ok) return null;
    return (await res.json()) as PairInfo;
  }
}
