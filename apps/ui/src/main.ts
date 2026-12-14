import './styles.css';
import { WebAudioPlayerEngine } from './audio/playerEngine.ts';
import { SyncClient } from './services/syncClient.ts';
import { icons } from './ui/icons.ts';
import type {
  AppSettings,
  CatalogDetail,
  DownloadProgressEvent,
  LyricLine,
  OfflineTrackRecord,
  PairInfo,
  PlayHistoryEntry,
  PlaylistDetail,
  PlaylistSummary,
  SyncState,
  TrackItem,
} from './types.ts';
import {
  cycleRepeatMode,
  EQ_BAND_FREQS,
  EQ_PRESETS,
  findActiveLyricIndex,
  formatBytes,
  formatDuration,
  formatRelativeTime,
  getActiveWordIndex,
  interpolatePositionMs,
  parseLrcLyrics,
} from './utils/syncLogic.ts';

type MainView =
  | 'home'
  | 'search'
  | 'library'
  | 'recent'
  | 'downloads'
  | 'favorites'
  | 'playlist-detail'
  | 'catalog';
type LibrarySubTab = 'playlists' | 'downloads' | 'favorites' | 'recent';
type RightPanelTab = 'upnext' | 'lyrics' | 'eq';
type SearchFilter = 'all' | 'original' | 'remix' | 'mix' | 'downloadable';
type SleepTimerMode = 'off' | 'minutes' | 'end_of_track';

interface NavSnapshot {
  view: MainView;
  librarySubTab?: LibrarySubTab;
  playlistId?: string;
  catalogSlug?: string;
}

const STORAGE_CROSSFADE = 'enwave_crossfade';
const STORAGE_AUTOPLAY = 'enwave_autoplay';
const STORAGE_RECENT_SEARCHES = 'enwave_recent_searches';
const STORAGE_LYRIC_OFFSETS = 'enwave_lyric_offsets';

const AUDIO_QUALITY_OPTIONS: { id: 'max' | 'high' | 'standard'; label: string; desc: string }[] = [
  { id: 'max', label: 'Maksimal', desc: 'FLAC Lossless / Bitrate tertinggi' },
  { id: 'high', label: 'Tinggi', desc: '320 kbps cepat & jernih' },
  { id: 'standard', label: 'Hemat Data', desc: 'Stream ringan untuk jaringan seluler' },
];

function getQualityOptionLabel(q: string | undefined): string {
  const norm = q === 'high' || q === 'standard' ? q : 'max';
  const opt = AUDIO_QUALITY_OPTIONS.find((x) => x.id === norm);
  return opt ? `${opt.label} (${opt.desc})` : 'Maksimal (FLAC Lossless / Bitrate tertinggi)';
}

function loadLyricOffsets(): Record<string, number> {
  try {
    const raw = localStorage.getItem(STORAGE_LYRIC_OFFSETS);
    if (!raw) return {};
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, number>) : {};
  } catch {
    return {};
  }
}

function esc(raw: string | null | undefined): string {
  return String(raw ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

function getGreeting(): string {
  const h = new Date().getHours();
  if (h < 11) return 'Selamat Pagi';
  if (h < 15) return 'Selamat Siang';
  if (h < 19) return 'Selamat Sore';
  return 'Selamat Malam';
}

function sanitizeTrackDisplay(track: TrackItem): TrackItem {
  let title = track.title
    .trim()
    .replace(/^(?:yt5s\.com|yt5s\.io|y2mate\.com|ssstik\.io|mp3juices|savefrom\.net|snaptik)\s*-\s*/i, '')
    .replace(/\s*[\[(]\s*(?:128|192|256|320)\s*kbps\s*[\])]/gi, '')
    .trim();
  let artist = track.artist.trim();
  const isJunkArtist =
    !artist ||
    artist.includes('@') ||
    /\.(com|net|id)\b/i.test(artist) ||
    artist.toLowerCase() === 'audius artist' ||
    artist.toLowerCase() === 'unknown';

  const sep = title.includes(' – ')
    ? ' – '
    : title.includes(' — ')
      ? ' — '
      : title.includes(' - ')
        ? ' - '
        : title.includes(' -')
          ? ' -'
          : null;
  if (sep) {
    const idx = title.indexOf(sep);
    const left = title.slice(0, idx).trim();
    const right = title.slice(idx + sep.length).trim();
    const leftIsNum = /^\d+\.?$/.test(left);
    const lowLeft = left.toLowerCase();
    const lowArt = artist.toLowerCase();
    const unrelatedAudiusUploader =
      track.source === 'audius' &&
      lowLeft.length >= 2 &&
      !lowArt.includes(lowLeft) &&
      !lowLeft.includes(lowArt);
    if (!leftIsNum && left && right && left.length <= 42 && (isJunkArtist || unrelatedAudiusUploader)) {
      artist = left;
      title = right;
    }
  }
  if (title === track.title && artist === track.artist) return track;
  return { ...track, title, artist };
}

function getCategoryLabel(track: TrackItem): string {
  if (track.source === 'offline') return 'Offline HD';
  if (track.source === 'radio_flac') return 'Radio FLAC';
  if (track.source === 'archive_flac') return track.fileExt === 'mp3' ? 'Archive MP3' : 'FLAC Lossless';
  if (track.source === 'audius') return '320 kbps';
  if (track.category && track.category !== 'Original') return track.category;
  return 'Audio';
}

function isRemixOrMix(track: TrackItem): boolean {
  const cat = (track.category ?? '').toLowerCase();
  const title = track.title.toLowerCase();
  return (
    cat.includes('remix') ||
    cat.includes('dj') ||
    cat.includes('mix') ||
    cat.includes('playlist') ||
    /\b(dj|remix|jedag|jedug|slowed|reverb|speed up|sped up|nonstop|full bass|tiktok|fyp|mixtape|compilation)\b/.test(
      title,
    )
  );
}

function isLongMix(track: TrackItem): boolean {
  const cat = (track.category ?? '').toLowerCase();
  return (
    cat.includes('mix') ||
    cat.includes('playlist') ||
    (track.durationMs != null && track.durationMs >= 15 * 60 * 1000)
  );
}

function isCompilationQuery(q: string): boolean {
  return /\b(hits|2025|2026|dj|tiktok|fyp|viral|mix|playlist|nonstop|kumpulan|kompilasi|terbaru|top)\b/i.test(
    q,
  );
}

function loadRecentSearches(): string[] {
  try {
    const raw = localStorage.getItem(STORAGE_RECENT_SEARCHES);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.filter((x) => typeof x === 'string').slice(0, 8) : [];
  } catch {
    return [];
  }
}

class EnwaveApp {
  private root: HTMLElement;
  private syncClient: SyncClient;
  private player: WebAudioPlayerEngine;

  // App & Sync State
  private connected = false;
  private syncState: SyncState = {
    activeOutputDeviceId: null,
    currentTrack: null,
    isPlaying: false,
    positionMs: 0,
    updatedAtEpochMs: 0,
    volume: 0.85,
    queue: [],
    devices: [],
    eq: { presetName: 'Flat', bandsDb: [...EQ_PRESETS.Flat] },
    shuffle: false,
    repeatMode: 'off',
    historyStack: [],
  };

  // Library & Data Caches
  private offlineTracks: OfflineTrackRecord[] = [];
  private offlineIds = new Set<string>();
  private favorites: TrackItem[] = [];
  private favoriteIds = new Set<string>();
  private playlists: PlaylistSummary[] = [];
  private activePlaylistDetail: PlaylistDetail | null = null;
  private historyEntries: PlayHistoryEntry[] = [];
  private radioStations: TrackItem[] = [];
  private activeDownloads = new Map<string, DownloadProgressEvent>();
  private trackRegistry = new Map<string, TrackItem>();

  // Search State
  private searchQuery = '';
  private searchResults: TrackItem[] = [];
  private searchFilter: SearchFilter = 'all';
  private searchLoading = false;
  private searchError = '';
  private recentSearches: string[] = loadRecentSearches();

  // Catalog & Smart Auto-Play Caches
  private catalogCache = new Map<string, CatalogDetail>();
  private activeCatalogSlug = '';
  private activeCatalogDetail: CatalogDetail | null = null;
  private catalogLoading = false;
  private autoPlayQueue: TrackItem[] = [];
  private autoPlaySeedTrackId: string | null = null;

  // Navigation & UI State
  private view: MainView = 'home';
  private navHistory: NavSnapshot[] = [];
  private navDirection: 'forward' | 'back' | 'none' = 'none';
  private librarySubTab: LibrarySubTab = 'playlists';
  private rightTab: RightPanelTab = 'upnext';
  private lastAnimatedViewKey = '';
  private lastAnimatedRightTab: RightPanelTab = 'upnext';
  private mobilePlayerOpen = false;
  private wasMobilePlayerOpen = false;
  private wasMiniPlayerVisible = false;
  private wasModalType: 'none' | 'settings' | 'pair' | 'playlist-picker' | 'lyrics-fullscreen' = 'none';
  private wasSheetOpen = false;
  private mobilePlayerSection: 'lyrics' | 'upnext' | 'eq' = 'lyrics';

  // Modals & Action Sheet
  private modal: 'none' | 'settings' | 'pair' | 'playlist-picker' | 'lyrics-fullscreen' = 'none';
  private pickerTrack: TrackItem | null = null;
  private sheetTrack: TrackItem | null = null;
  private sheetContext: { removableFromPlaylist?: boolean; offlineRecord?: boolean } = {};
  private pairInfo: PairInfo | null = null;
  private settings: AppSettings = {
    youtubeApiKey: '',
    preferredQuality: 'max',
    deviceName: 'ENWave',
  };

  // Lyrics & Playback Timing
  private currentLyricsTrackId: string | null = null;
  private lyricLines: LyricLine[] = [];
  private plainLyrics = '';
  private activeLyricIdx = -1;
  private activeWordIdx = -1;
  private lyricOffsets: Record<string, number> = loadLyricOffsets();
  private lastKnownPositionMs = 0;
  private lastKnownDurationMs = 0;
  private mutedPrevVolume = 0.85;
  private liveRafId: number | null = null;
  private wasMyOutput = true;

  // Features: Crossfade, Auto-Play, Sleep Timer
  private crossfadeEnabled = localStorage.getItem(STORAGE_CROSSFADE) !== 'false';
  private autoPlayEnabled = localStorage.getItem(STORAGE_AUTOPLAY) !== 'false';
  private sleepTimerMode: SleepTimerMode = 'off';
  private sleepTimerEndEpochMs = 0;
  private toastMessage = '';
  private toastTimer: number | null = null;
  private lastSyncedTrackId: string | null = null;
  private lastSentQueueSignature = '';

  constructor(root: HTMLElement) {
    this.root = root;

    this.syncClient = new SyncClient({
      onState: (state) => this.handleStateSync(state),
      onDownloadProgress: (ev) => this.handleDownloadProgress(ev),
      onConnectionChange: (ok) => {
        this.connected = ok;
        this.render();
      },
    });

    this.player = new WebAudioPlayerEngine({
      onTimeUpdate: (posMs, durMs) => {
        this.lastKnownPositionMs = posMs;
        if (durMs && durMs > 0) this.lastKnownDurationMs = durMs;
        this.updateLiveTimeDom();
      },
      onEnded: () => void this.handleTrackEnded(),
      onError: (msg) => this.showToast(msg),
      onRemotePlayPause: (playing, posMs) => {
        this.syncClient.send({
          type: 'TOGGLE_PLAY',
          payload: { isPlaying: playing, positionMs: posMs },
        });
      },
      onRemoteNext: () => {
        if (this.syncState.queue.length === 0 && this.autoPlayEnabled && this.autoPlayQueue.length > 0) {
          const next = this.autoPlayQueue.shift()!;
          this.trackRegistry.set(next.id, next);
          void this.playTrack(next);
        } else {
          this.syncClient.send({ type: 'NEXT_TRACK' });
        }
      },
      onRemotePrev: (posMs) => this.handlePrevTrack(posMs),
      onRemoteSeek: (posMs) => this.syncClient.send({ type: 'SEEK', payload: { positionMs: posMs } }),
      onNativeAutoSwitched: (dir) => {
        if (dir === 'next') {
          if (this.syncState.queue.length === 0 && this.autoPlayEnabled && this.autoPlayQueue.length > 0) {
            const next = this.autoPlayQueue.shift()!;
            this.trackRegistry.set(next.id, next);
            void this.playTrack(next);
          } else {
            this.syncClient.send({ type: 'NEXT_TRACK' });
          }
        } else {
          this.handlePrevTrack(0);
        }
      },
      onSleepExpired: () => {
        this.sleepTimerMode = 'off';
        this.sleepTimerEndEpochMs = 0;
        this.syncClient.send({
          type: 'TOGGLE_PLAY',
          payload: { isPlaying: false, positionMs: this.player.getCurrentPositionMs() },
        });
        this.showToast('Sleep Timer selesai. Musik dihentikan.');
        this.render();
      },
      onExpandMiniVideo: () => {
        if (window.matchMedia('(max-width: 900px)').matches) {
          this.mobilePlayerOpen = true;
        } else {
          this.rightTab = 'upnext';
        }
        this.render();
      },
    });
    this.player.setCrossfadeEnabled(this.crossfadeEnabled);

    this.bindGlobalEvents();
    this.startTimers();
    this.render();
    void this.bootstrap();
  }

  private async bootstrap(): Promise<void> {
    this.syncClient.connect();
    await Promise.all([
      this.refreshSettings(),
      this.refreshDownloads(),
      this.refreshFavorites(),
      this.refreshPlaylists(),
      this.refreshHistory(),
      this.loadRadioStations(),
    ]);
    this.render();
    // Pre-warm primary viral catalog silently so tapping "Viral Indonesia" feels instant
    void this.prefetchCatalog('viral-id');
  }

  private async prefetchCatalog(slug: string): Promise<void> {
    if (this.catalogCache.has(slug)) return;
    try {
      const detail = await this.syncClient.getCatalog(slug);
      if (detail && detail.tracks.length > 0) {
        this.catalogCache.set(slug, detail);
        this.registerTracks(detail.tracks);
      }
    } catch {
      // ignore background prefetch error
    }
  }

  private pushNavSnapshot(): void {
    const snap: NavSnapshot = {
      view: this.view,
      librarySubTab: this.librarySubTab,
      playlistId: this.activePlaylistDetail?.id,
      catalogSlug: this.activeCatalogSlug || undefined,
    };
    const last = this.navHistory[this.navHistory.length - 1];
    if (
      last &&
      last.view === snap.view &&
      last.librarySubTab === snap.librarySubTab &&
      last.playlistId === snap.playlistId &&
      last.catalogSlug === snap.catalogSlug
    ) {
      return;
    }
    this.navHistory.push(snap);
    if (this.navHistory.length > 24) {
      this.navHistory.shift();
    }
  }

  private navigateTo(
    nextView: MainView,
    opts?: { librarySubTab?: LibrarySubTab; pushHistory?: boolean },
  ): void {
    const sameView =
      this.view === nextView &&
      (!opts?.librarySubTab || this.librarySubTab === opts.librarySubTab);
    if (!sameView && opts?.pushHistory !== false) {
      this.pushNavSnapshot();
    }
    this.navDirection = 'forward';
    this.view = nextView;
    if (opts?.librarySubTab) {
      this.librarySubTab = opts.librarySubTab;
    }
    if (nextView === 'recent') void this.refreshHistory().then(() => this.render());
    if (nextView === 'downloads') void this.refreshDownloads().then(() => this.render());
    if (nextView === 'favorites') void this.refreshFavorites().then(() => this.render());
    if (nextView === 'library') {
      void Promise.all([
        this.refreshPlaylists(),
        this.refreshDownloads(),
        this.refreshFavorites(),
        this.refreshHistory(),
      ]).then(() => this.render());
    }
    this.render();
  }

  private async openCatalog(slug: string, pushHistory = true): Promise<void> {
    if (pushHistory && (this.view !== 'catalog' || this.activeCatalogSlug !== slug)) {
      this.pushNavSnapshot();
    }
    this.navDirection = 'forward';
    this.view = 'catalog';
    this.activeCatalogSlug = slug;

    const cached = this.catalogCache.get(slug);
    if (cached) {
      this.activeCatalogDetail = cached;
      this.catalogLoading = false;
      this.registerTracks(cached.tracks);
      this.render();
      return;
    }

    this.activeCatalogDetail = null;
    this.catalogLoading = true;
    this.render();
    try {
      const detail = await this.syncClient.getCatalog(slug);
      if (this.activeCatalogSlug !== slug) return;
      if (detail) {
        this.catalogCache.set(slug, detail);
        this.activeCatalogDetail = detail;
        this.registerTracks(detail.tracks);
      }
    } finally {
      if (this.activeCatalogSlug === slug) {
        this.catalogLoading = false;
        this.render();
      }
    }
  }

  private handleBackNavigation(): 'CONSUMED' | 'EXIT' {
    if (this.sheetTrack) {
      this.sheetTrack = null;
      this.render();
      return 'CONSUMED';
    }
    if (this.modal !== 'none') {
      this.modal = 'none';
      this.render();
      return 'CONSUMED';
    }
    if (this.mobilePlayerOpen) {
      this.mobilePlayerOpen = false;
      this.render();
      return 'CONSUMED';
    }
    if (this.view === 'search' && (this.searchQuery.trim() !== '' || this.searchResults.length > 0)) {
      this.searchQuery = '';
      this.searchResults = [];
      this.searchFilter = 'all';
      this.searchError = '';
      this.navDirection = 'back';
      this.render();
      return 'CONSUMED';
    }
    const prev = this.navHistory.pop();
    if (prev) {
      this.navDirection = 'back';
      this.view = prev.view;
      if (prev.librarySubTab) this.librarySubTab = prev.librarySubTab;
      if (prev.view === 'catalog' && prev.catalogSlug) {
        this.activeCatalogSlug = prev.catalogSlug;
        this.activeCatalogDetail = this.catalogCache.get(prev.catalogSlug) ?? null;
      }
      this.render();
      return 'CONSUMED';
    }
    if (this.view !== 'home') {
      this.navDirection = 'back';
      this.view = 'home';
      this.render();
      return 'CONSUMED';
    }
    return 'EXIT';
  }

  private registerTracks(items: TrackItem[]): void {
    for (const item of items) {
      this.trackRegistry.set(item.id, item);
    }
  }

  private saveRecentSearch(q: string): void {
    const clean = q.trim();
    if (!clean) return;
    this.recentSearches = [
      clean,
      ...this.recentSearches.filter((x) => x.toLowerCase() !== clean.toLowerCase()),
    ].slice(0, 8);
    try {
      localStorage.setItem(STORAGE_RECENT_SEARCHES, JSON.stringify(this.recentSearches));
    } catch {
      // ignore storage quota
    }
  }

  private removeRecentSearch(q: string): void {
    this.recentSearches = this.recentSearches.filter((x) => x !== q);
    try {
      localStorage.setItem(STORAGE_RECENT_SEARCHES, JSON.stringify(this.recentSearches));
    } catch {
      // ignore
    }
    this.render();
  }

  private async refreshSettings(): Promise<void> {
    try {
      this.settings = await this.syncClient.getSettings();
      if (this.settings.deviceName) {
        this.syncClient.setDeviceName(this.settings.deviceName);
      }
    } catch {
      // ignore
    }
  }

  private async refreshDownloads(): Promise<void> {
    try {
      this.offlineTracks = await this.syncClient.listDownloads();
      this.offlineIds = new Set(this.offlineTracks.map((r) => r.track.id));
      this.registerTracks(this.offlineTracks.map((r) => r.track));
    } catch {
      // ignore
    }
  }

  private async refreshFavorites(): Promise<void> {
    try {
      this.favorites = await this.syncClient.listFavorites();
      this.favoriteIds = new Set(this.favorites.map((t) => t.id));
      this.registerTracks(this.favorites);
    } catch {
      // ignore
    }
  }

  private async refreshPlaylists(): Promise<void> {
    try {
      this.playlists = await this.syncClient.listPlaylists();
      if (this.activePlaylistDetail) {
        this.activePlaylistDetail = await this.syncClient.getPlaylistDetail(
          this.activePlaylistDetail.id,
        );
        if (this.activePlaylistDetail) {
          this.registerTracks(this.activePlaylistDetail.tracks);
        }
      }
    } catch {
      // ignore
    }
  }

  private async refreshHistory(): Promise<void> {
    try {
      const raw = await this.syncClient.listHistory(60);
      this.historyEntries = raw.map((h) => ({ ...h, track: sanitizeTrackDisplay(h.track) }));
      this.registerTracks(this.historyEntries.map((h) => h.track));
    } catch {
      // ignore
    }
  }

  private async loadRadioStations(): Promise<void> {
    try {
      this.radioStations = await this.syncClient.searchOnline('', 'radio_flac');
      this.registerTracks(this.radioStations);
    } catch {
      // ignore
    }
  }

  private handlePrevTrack(posMs: number): void {
    if (
      posMs <= 4000 &&
      (this.syncState.historyStack?.length ?? 0) === 0 &&
      this.historyEntries.length > 0
    ) {
      const curId = this.syncState.currentTrack?.id;
      const prevEntry = this.historyEntries.find((h) => h.track.id !== curId);
      if (prevEntry) {
        void this.playTrack(prevEntry.track);
        return;
      }
    }
    this.syncClient.prevTrack(posMs);
  }

  private getLyricOffsetMs(trackId: string | null | undefined): number {
    if (!trackId) return 0;
    const raw = this.lyricOffsets[trackId];
    return typeof raw === 'number' && Number.isFinite(raw) ? raw : 0;
  }

  private adjustLyricOffset(deltaMs: number | 'reset'): void {
    const tid = this.syncState.currentTrack?.id;
    if (!tid) return;
    const cur = this.getLyricOffsetMs(tid);
    const next = deltaMs === 'reset' ? 0 : Math.max(-15000, Math.min(15000, cur + deltaMs));
    if (next === 0) {
      delete this.lyricOffsets[tid];
    } else {
      this.lyricOffsets[tid] = next;
    }
    try {
      localStorage.setItem(STORAGE_LYRIC_OFFSETS, JSON.stringify(this.lyricOffsets));
    } catch {
      // ignore
    }
    try {
      window.EnwaveNative?.setNativeLyricOffset?.(next);
    } catch {
      // ignore outside Android
    }
    this.activeLyricIdx = -1;
    this.activeWordIdx = -1;
    this.updateLiveTimeDom();
    this.render();
  }

  private async setAudioQuality(quality: 'max' | 'high' | 'standard'): Promise<void> {
    const nextSettings: AppSettings = {
      ...this.settings,
      preferredQuality: quality,
    };
    try {
      const saved = await this.syncClient.saveSettings(nextSettings);
      this.settings = saved;
      this.catalogCache.clear();
      this.showToast(`Kualitas audio: ${getQualityOptionLabel(saved.preferredQuality)}`);
      this.render();
    } catch {
      this.showToast('Gagal menyimpan kualitas audio.');
    }
  }

  private handleStateSync(state: SyncState): void {
    const prevTrackId = this.lastSyncedTrackId;
    if (state.currentTrack) {
      state.currentTrack = sanitizeTrackDisplay(state.currentTrack);
    }
    state.queue = state.queue.map(sanitizeTrackDisplay);
    this.syncState = state;
    if (state.currentTrack) {
      this.trackRegistry.set(state.currentTrack.id, state.currentTrack);
    }
    this.registerTracks(state.queue);

    const isMyOutput =
      !state.activeOutputDeviceId || state.activeOutputDeviceId === this.syncClient.deviceId;
    const becameMyOutput = !this.wasMyOutput && isMyOutput;
    this.wasMyOutput = isMyOutput;
    this.player.setOutputActive(isMyOutput);
    this.player.setVolume(state.volume);
    if (state.eq?.bandsDb?.length === 10) {
      this.player.applyEq(state.eq.bandsDb);
    }

    const pos = interpolatePositionMs(state, Date.now());
    this.lastKnownPositionMs = pos;
    this.lastKnownDurationMs = state.currentTrack?.durationMs ?? 0;

    if (state.currentTrack) {
      const changed = prevTrackId !== state.currentTrack.id;
      this.lastSyncedTrackId = state.currentTrack.id;
      if (changed || becameMyOutput) {
        if (changed) {
          this.mobilePlayerSection =
            state.currentTrack.isLive || isLongMix(state.currentTrack) ? 'eq' : 'lyrics';
        }
        void this.player.loadAndPlay(
          state.currentTrack,
          this.syncClient.getServerOrigin(),
          this.offlineIds,
          pos,
          state.isPlaying,
        );
        if (changed) {
          void this.loadLyricsFor(state.currentTrack);
          void this.prefetchAutoPlayFor(state.currentTrack);
          window.setTimeout(() => {
            void this.refreshHistory().then(() => {
              this.syncOriginIslandPreview();
              this.render();
            });
          }, 450);
        }
      } else {
        this.player.setPlaying(state.isPlaying);
        if (
          Math.abs(this.player.getCurrentPositionMs() - pos) > 2500 &&
          !state.currentTrack.isLive
        ) {
          this.player.seekMs(pos);
        }
      }
    } else {
      this.lastSyncedTrackId = null;
    }

    this.syncOriginIslandPreview();
    this.ensureLiveClockLoop();
    this.render();
  }

  private syncOriginIslandPreview(): void {
    const cur = this.syncState.currentTrack;
    const histStack = this.syncState.historyStack ?? [];
    let prevTrack: TrackItem | null =
      histStack.length > 0 ? (histStack[histStack.length - 1] ?? null) : null;
    if (!prevTrack && this.historyEntries.length > 1) {
      const alt = this.historyEntries.find((h) => h.track.id !== cur?.id);
      if (alt) prevTrack = alt.track;
    }

    let nextTrack: TrackItem | null = null;
    if (this.syncState.queue.length > 0) {
      nextTrack = this.syncState.queue[0] ?? null;
    } else if (this.autoPlayEnabled && this.autoPlayQueue.length > 0) {
      nextTrack = this.autoPlayQueue[0] ?? null;
    }

    const serverOrigin = this.syncClient.getServerOrigin();
    const prevTitle = prevTrack?.title ?? '';
    const prevArtist = prevTrack?.artist ?? '';
    const prevArtwork = prevTrack?.artworkUrl ?? '';
    const prevUrl = WebAudioPlayerEngine.resolveNativeAndroidUrl(
      prevTrack,
      serverOrigin,
      this.offlineIds,
    );
    const prevDur = prevTrack?.durationMs ?? 0;

    const nextTitle = nextTrack?.title ?? '';
    const nextArtist = nextTrack?.artist ?? '';
    const nextArtwork = nextTrack?.artworkUrl ?? '';
    const nextUrl = WebAudioPlayerEngine.resolveNativeAndroidUrl(
      nextTrack,
      serverOrigin,
      this.offlineIds,
    );
    const nextDur = nextTrack?.durationMs ?? 0;

    const sig = `${prevTitle}|${prevUrl}||${nextTitle}|${nextUrl}`;
    if (sig === this.lastSentQueueSignature) {
      return;
    }
    this.lastSentQueueSignature = sig;
    try {
      if (window.EnwaveNative?.updateQueueDetails) {
        window.EnwaveNative.updateQueueDetails(
          prevTitle,
          prevArtist,
          prevArtwork,
          prevUrl,
          prevDur,
          nextTitle,
          nextArtist,
          nextArtwork,
          nextUrl,
          nextDur,
        );
      } else {
        window.EnwaveNative?.updateQueuePreview?.(prevTitle, nextTitle);
      }
    } catch {
      // ignore outside Android
    }
  }

  private async prefetchAutoPlayFor(track: TrackItem): Promise<void> {
    if (!this.autoPlayEnabled || track.isLive) return;
    if (this.autoPlaySeedTrackId === track.id && this.autoPlayQueue.length >= 2) {
      this.syncOriginIslandPreview();
      return;
    }
    this.autoPlaySeedTrackId = track.id;
    this.autoPlayQueue = this.autoPlayQueue.filter((t) => t.id !== track.id);

    const excludeIds = [
      track.id,
      ...this.syncState.queue.map((q) => q.id),
      ...this.historyEntries.slice(0, 15).map((h) => h.track.id),
    ];
    try {
      const recs = await this.syncClient.getRecommendations(track, excludeIds);
      if (this.syncState.currentTrack?.id !== track.id) return;
      if (recs.length > 0) {
        this.autoPlayQueue = recs;
        this.registerTracks(recs);
        this.syncOriginIslandPreview();
        this.render();
      }
    } catch {
      // ignore network error
    }
  }

  private handleDownloadProgress(ev: DownloadProgressEvent): void {
    if (ev.status === 'completed') {
      this.activeDownloads.delete(ev.trackId);
      this.showToast(`Selesai diunduh: ${ev.title}`);
      void this.refreshDownloads().then(() => this.render());
    } else if (ev.status === 'failed') {
      this.activeDownloads.delete(ev.trackId);
      this.showToast(`Unduhan gagal: ${ev.error ?? ev.title}`);
      this.render();
    } else {
      this.activeDownloads.set(ev.trackId, ev);
      this.render();
    }
  }

  private async handleTrackEnded(): Promise<void> {
    if (this.sleepTimerMode === 'end_of_track') {
      this.sleepTimerMode = 'off';
      this.sleepTimerEndEpochMs = 0;
      this.syncClient.send({
        type: 'TOGGLE_PLAY',
        payload: { isPlaying: false, positionMs: 0 },
      });
      this.showToast('Sleep Timer: Pemutaran dihentikan di akhir lagu.');
      this.render();
      return;
    }

    const hasQueue = this.syncState.queue.length > 0;
    const repeat = this.syncState.repeatMode ?? 'off';
    if (hasQueue || repeat !== 'off') {
      this.syncClient.send({ type: 'NEXT_TRACK' });
      return;
    }

    if (this.autoPlayEnabled && this.syncState.currentTrack) {
      const current = this.syncState.currentTrack;
      if (this.autoPlayQueue.length > 0) {
        const next = this.autoPlayQueue.shift()!;
        this.trackRegistry.set(next.id, next);
        this.showToast(`Berikutnya: ${next.title}`);
        void this.playTrack(next);
        return;
      }
      try {
        const excludeIds = [
          current.id,
          ...this.historyEntries.slice(0, 15).map((h) => h.track.id),
        ];
        const recs = await this.syncClient.getRecommendations(current, excludeIds);
        const next = recs[0];
        if (next) {
          this.autoPlayQueue = recs.slice(1);
          this.registerTracks(recs);
          this.showToast(`Berikutnya: ${next.title}`);
          void this.playTrack(next);
          return;
        }
      } catch {
        // fallback to normal stop
      }
    }

    this.syncClient.send({ type: 'NEXT_TRACK' });
  }

  private async loadLyricsFor(track: TrackItem): Promise<void> {
    if (this.currentLyricsTrackId === track.id) return;
    this.currentLyricsTrackId = track.id;
    this.lyricLines = [];
    this.plainLyrics = '';
    this.activeLyricIdx = -1;
    this.activeWordIdx = -1;
    try {
      window.EnwaveNative?.setNativeLyrics?.('[]', 0);
      window.EnwaveNative?.updateLyricTiming?.('', 0, 0);
      window.EnwaveNative?.updateLyric?.('');
    } catch {
      // ignore
    }
    try {
      const res = await this.syncClient.fetchLyrics(track);
      if (this.currentLyricsTrackId !== track.id) return;
      if (res?.syncedLyrics) {
        this.lyricLines = parseLrcLyrics(res.syncedLyrics);
        try {
          const compactLrc = JSON.stringify(
            this.lyricLines.map((l) => ({ t: l.timeMs, e: l.endMs, s: l.text })),
          );
          window.EnwaveNative?.setNativeLyrics?.(compactLrc, this.getLyricOffsetMs(track.id));
        } catch {
          // ignore outside Android
        }
      }
      this.plainLyrics = res?.plainLyrics ?? '';
      this.render();
      this.updateLiveTimeDom();
    } catch {
      // ignore
    }
  }

  private async runSearch(query: string, source = 'all'): Promise<void> {
    const clean = query.trim();
    if (this.view !== 'search') {
      this.pushNavSnapshot();
    }
    this.navDirection = 'forward';
    this.searchQuery = clean;
    this.view = 'search';
    this.searchError = '';
    if (!clean && source === 'all') {
      this.searchResults = [];
      this.render();
      return;
    }
    if (clean) this.saveRecentSearch(clean);
    this.searchLoading = true;
    this.render();
    try {
      const results = await this.syncClient.searchOnline(clean, source);
      this.searchResults = results;
      this.registerTracks(results);
    } catch (err) {
      this.searchError = err instanceof Error ? err.message : 'Pencarian gagal';
      this.searchResults = [];
    } finally {
      this.searchLoading = false;
      this.render();
    }
  }

  private async playTrack(track: TrackItem): Promise<void> {
    let chosen = track;
    // Audio-first: for normal YouTube tracks, transparently resolve direct full audio stream if available
    if (
      track.source === 'youtube' &&
      !isLongMix(track) &&
      !track.streamUrl.startsWith('playlist:')
    ) {
      try {
        const audioMatch = await Promise.race([
          this.syncClient.resolveAudioAlternative(track.title, track.artist),
          new Promise<null>((resolve) => window.setTimeout(() => resolve(null), 2600)),
        ]);
        if (audioMatch) {
          chosen = {
            ...audioMatch,
            artworkUrl: audioMatch.artworkUrl || track.artworkUrl,
          };
        }
      } catch {
        // fallback cleanly to original track
      }
    }
    this.trackRegistry.set(chosen.id, chosen);
    this.syncClient.send({
      type: 'PLAY_TRACK',
      payload: {
        track: chosen,
        deviceId: this.syncClient.deviceId,
      },
    });
  }

  private async playTrackList(tracks: TrackItem[], startIndex: number): Promise<void> {
    if (tracks.length === 0) return;
    const idx = Math.max(0, Math.min(startIndex, tracks.length - 1));
    const list = [...tracks];
    const startTrack = list[idx];
    if (
      startTrack &&
      startTrack.source === 'youtube' &&
      !isLongMix(startTrack) &&
      !startTrack.streamUrl.startsWith('playlist:')
    ) {
      try {
        const audioMatch = await Promise.race([
          this.syncClient.resolveAudioAlternative(startTrack.title, startTrack.artist),
          new Promise<null>((resolve) => window.setTimeout(() => resolve(null), 2200)),
        ]);
        if (audioMatch) {
          list[idx] = {
            ...audioMatch,
            artworkUrl: audioMatch.artworkUrl || startTrack.artworkUrl,
          };
          this.trackRegistry.set(list[idx].id, list[idx]);
        }
      } catch {
        // keep original track
      }
    }
    this.syncClient.playPlaylist(list, idx);
  }

  private async triggerDownload(track: TrackItem): Promise<void> {
    if (this.offlineIds.has(track.id)) {
      this.showToast('Lagu ini sudah tersimpan di Offline HD.');
      return;
    }
    if (!track.canDownload) {
      const cleanTitle = track.title
        .replace(/\(.*?\)|\[.*?\]/g, '')
        .replace(/\b(official|music|video|lyric|lyrics|mv|hd|4k)\b/gi, '')
        .trim();
      this.searchFilter = 'downloadable';
      this.showToast(`Mencari versi unduhan FLAC/Audius untuk "${cleanTitle}"...`);
      await this.runSearch(cleanTitle || track.title, 'downloadable');
      return;
    }
    try {
      await this.syncClient.startDownload(track);
      this.showToast(`Mengunduh: ${track.title}`);
    } catch (err) {
      this.showToast(err instanceof Error ? err.message : 'Gagal memulai unduhan');
    }
  }

  private async toggleFavorite(track: TrackItem): Promise<void> {
    const isFav = await this.syncClient.toggleFavorite(track);
    await this.refreshFavorites();
    this.showToast(isFav ? `Disukai: ${track.title}` : `Dihapus dari Disukai`);
    this.render();
  }

  private setSleepTimer(minutes: number | 'end_of_track' | 0): void {
    if (minutes === 0) {
      this.sleepTimerMode = 'off';
      this.sleepTimerEndEpochMs = 0;
      this.player.setNativeSleepTimer(0);
      this.showToast('Sleep Timer dimatikan.');
    } else if (minutes === 'end_of_track') {
      this.sleepTimerMode = 'end_of_track';
      this.sleepTimerEndEpochMs = 0;
      this.player.setNativeSleepTimer(0);
      this.showToast('Sleep Timer: Berhenti di akhir lagu ini.');
    } else {
      this.sleepTimerMode = 'minutes';
      this.sleepTimerEndEpochMs = Date.now() + minutes * 60 * 1000;
      this.player.setNativeSleepTimer(minutes);
      this.showToast(`Sleep Timer diatur: ${minutes} menit.`);
    }
    this.render();
  }

  private formatSleepRemaining(): string {
    if (this.sleepTimerMode === 'off') return '';
    if (this.sleepTimerMode === 'end_of_track') return 'Akhir lagu';
    const remMs = Math.max(0, this.sleepTimerEndEpochMs - Date.now());
    const min = Math.floor(remMs / 60000);
    const sec = Math.floor((remMs % 60000) / 1000);
    return `${min}:${sec.toString().padStart(2, '0')}`;
  }

  private showToast(msg: string): void {
    this.toastMessage = msg;
    if (this.toastTimer !== null) window.clearTimeout(this.toastTimer);
    this.toastTimer = window.setTimeout(() => {
      this.toastMessage = '';
      this.updateToastDom();
    }, 3200);
    this.updateToastDom();
  }

  private updateToastDom(): void {
    const existing = document.getElementById('enwave-toast');
    if (!this.toastMessage) {
      existing?.remove();
      return;
    }
    if (existing) {
      existing.textContent = this.toastMessage;
    } else {
      const el = document.createElement('div');
      el.id = 'enwave-toast';
      el.className = 'toast';
      el.textContent = this.toastMessage;
      document.body.appendChild(el);
    }
  }

  private ensureLiveClockLoop(): void {
    if (this.liveRafId !== null) return;
    if (!this.syncState.isPlaying || !this.syncState.currentTrack) return;
    const step = () => {
      if (!this.syncState.isPlaying || !this.syncState.currentTrack || document.visibilityState !== 'visible') {
        this.liveRafId = null;
        return;
      }
      const isMyOutput =
        !this.syncState.activeOutputDeviceId ||
        this.syncState.activeOutputDeviceId === this.syncClient.deviceId;
      this.lastKnownPositionMs = isMyOutput
        ? this.player.getCurrentPositionMs()
        : interpolatePositionMs(this.syncState, Date.now());
      this.updateLiveTimeDom();
      this.drawSpectrumFrame();
      this.liveRafId = requestAnimationFrame(step);
    };
    this.liveRafId = requestAnimationFrame(step);
  }

  private drawSpectrumFrame(): void {
    const canvases = document.querySelectorAll<HTMLCanvasElement>('.spectrum-canvas');
    if (canvases.length === 0) return;
    const data = this.player.getSpectrumData();
    canvases.forEach((canvas) => {
      const ctx = canvas.getContext('2d');
      if (!ctx) return;
      const w = canvas.width;
      const h = canvas.height;
      ctx.clearRect(0, 0, w, h);
      const barCount = 32;
      const gap = 3;
      const barW = Math.max(2, (w - gap * (barCount - 1)) / barCount);
      for (let i = 0; i < barCount; i += 1) {
        const val = data[i] ?? 0;
        const norm = val / 255;
        const barH = Math.max(2, norm * (h - 8));
        ctx.fillStyle = norm > 0.58 ? '#1db954' : norm > 0.3 ? '#a1a1aa' : '#3f3f46';
        ctx.fillRect(i * (barW + gap), h - barH, barW, barH);
      }
    });
  }

  private startTimers(): void {
    window.setInterval(() => {
      if (this.sleepTimerMode === 'minutes' && Date.now() >= this.sleepTimerEndEpochMs) {
        this.sleepTimerMode = 'off';
        this.sleepTimerEndEpochMs = 0;
        this.player.fadeOutAndPause(() => {
          this.syncClient.send({
            type: 'TOGGLE_PLAY',
            payload: { isPlaying: false, positionMs: this.player.getCurrentPositionMs() },
          });
          this.showToast('Sleep Timer selesai. Musik dihentikan.');
          this.render();
        });
      }
      const sleepPill = document.getElementById('sleep-pill-label');
      if (sleepPill && this.sleepTimerMode !== 'off') {
        sleepPill.textContent = this.formatSleepRemaining();
      }
    }, 1000);
  }

  private scrollActiveLyricIntoContainer(el: HTMLElement): void {
    const container = el.closest<HTMLElement>('.lyrics-scroll-stage');
    if (!container) return;
    const targetTop =
      el.offsetTop - container.offsetTop - container.clientHeight / 2 + el.clientHeight / 2;
    container.scrollTo({
      top: Math.max(0, targetTop),
      behavior: 'smooth',
    });
  }

  private updateLiveTimeDom(): void {
    const pos = this.lastKnownPositionMs;
    const dur = this.lastKnownDurationMs || this.syncState.currentTrack?.durationMs || 0;
    const posStr = formatDuration(pos);
    const durStr = this.syncState.currentTrack?.isLive ? 'LIVE' : formatDuration(dur || null);
    const pct = dur > 0 ? Math.max(0, Math.min(100, (pos / dur) * 100)) : 0;

    document.querySelectorAll<HTMLElement>('[data-live-pos]').forEach((el) => {
      if (el.textContent !== posStr) el.textContent = posStr;
    });
    document.querySelectorAll<HTMLElement>('[data-live-dur]').forEach((el) => {
      if (el.textContent !== durStr) el.textContent = durStr;
    });
    document.querySelectorAll<HTMLInputElement>('[data-live-seek]').forEach((input) => {
      if (document.activeElement !== input && dur > 0) {
        input.max = String(dur);
        input.value = String(Math.min(pos, dur));
        input.style.setProperty('--seek-pct', `${pct.toFixed(2)}%`);
      }
    });

    if (this.lyricLines.length > 0) {
      const lyricPos = Math.max(0, pos + this.getLyricOffsetMs(this.syncState.currentTrack?.id));
      const nextIdx = findActiveLyricIndex(this.lyricLines, lyricPos);
      const lineChanged = nextIdx !== this.activeLyricIdx;
      if (lineChanged) {
        this.activeLyricIdx = nextIdx;
        this.activeWordIdx = -1;
        const activeLine = nextIdx >= 0 ? this.lyricLines[nextIdx] : null;
        try {
          if (activeLine) {
            window.EnwaveNative?.updateLyricTiming?.(
              activeLine.text,
              activeLine.timeMs,
              activeLine.endMs,
            );
            window.EnwaveNative?.updateLyric?.(activeLine.text);
          } else {
            window.EnwaveNative?.updateLyricTiming?.('', 0, 0);
            window.EnwaveNative?.updateLyric?.('');
          }
        } catch {
          // ignore outside Android
        }
        document.querySelectorAll<HTMLElement>('[data-lyric-idx]').forEach((el) => {
          const idx = Number(el.dataset.lyricIdx);
          const dist = nextIdx >= 0 ? Math.abs(idx - nextIdx) : 99;
          const isAct = idx === nextIdx;
          el.classList.toggle('active', isAct);
          el.classList.toggle('near', !isAct && dist === 1);
          el.classList.toggle('far', !isAct && dist >= 2);
          el.classList.toggle('past', nextIdx >= 0 && idx < nextIdx);
          if (isAct) {
            this.scrollActiveLyricIntoContainer(el);
          }
        });
      }

      // Word-by-word karaoke highlight inside active lyric line (120fps smooth!)
      if (nextIdx >= 0) {
        const line = this.lyricLines[nextIdx];
        const nextWordIdx = getActiveWordIndex(line, lyricPos);
        if (lineChanged || nextWordIdx !== this.activeWordIdx) {
          this.activeWordIdx = nextWordIdx;
          document
            .querySelectorAll<HTMLElement>(`[data-lyric-idx="${nextIdx}"] .lrc-word`)
            .forEach((wordEl) => {
              const wi = Number(wordEl.dataset.wordIdx);
              wordEl.classList.toggle('word-active', wi === nextWordIdx);
              wordEl.classList.toggle('word-sung', wi < nextWordIdx);
              wordEl.classList.toggle('word-upcoming', wi > nextWordIdx);
            });
        }
      }
    }
  }

  private bindGlobalEvents(): void {
    window.__enwaveHandleBack = () => this.handleBackNavigation();

    window.addEventListener('enwave-open-player', () => {
      if (this.syncState.currentTrack) {
        this.mobilePlayerOpen = true;
        this.render();
      }
    });

    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState === 'visible') {
        this.updateLiveTimeDom();
        this.ensureLiveClockLoop();
        const sleepPill = document.getElementById('sleep-pill-label');
        if (sleepPill && this.sleepTimerMode !== 'off') {
          sleepPill.textContent = this.formatSleepRemaining();
        }
      }
    });

    window.addEventListener('keydown', (e) => {
      const tag = (e.target as HTMLElement | null)?.tagName?.toLowerCase();
      const isInput = tag === 'input' || tag === 'textarea' || tag === 'select';

      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        this.navigateTo('search');
        const inp =
          (document.getElementById('search-page-input') as HTMLInputElement | null) ||
          (document.getElementById('global-search-input') as HTMLInputElement | null);
        inp?.focus();
        inp?.select();
        return;
      }

      if (e.key === 'Escape') {
        this.handleBackNavigation();
        return;
      }

      if (isInput) return;

      if (e.key === '/') {
        e.preventDefault();
        const inp =
          (document.getElementById('global-search-input') as HTMLInputElement | null) ||
          (document.getElementById('search-page-input') as HTMLInputElement | null);
        inp?.focus();
      } else if (e.code === 'Space') {
        e.preventDefault();
        if (this.syncState.currentTrack) {
          this.syncClient.send({
            type: 'TOGGLE_PLAY',
            payload: {
              isPlaying: !this.syncState.isPlaying,
              positionMs: this.player.getCurrentPositionMs(),
            },
          });
        }
      } else if (e.key === 'ArrowRight') {
        e.preventDefault();
        const nextPos = this.lastKnownPositionMs + 5000;
        this.player.seekMs(nextPos);
        this.syncClient.send({ type: 'SEEK', payload: { positionMs: nextPos } });
      } else if (e.key === 'ArrowLeft') {
        e.preventDefault();
        const nextPos = Math.max(0, this.lastKnownPositionMs - 5000);
        this.player.seekMs(nextPos);
        this.syncClient.send({ type: 'SEEK', payload: { positionMs: nextPos } });
      } else if (e.shiftKey && e.key.toLowerCase() === 'n') {
        e.preventDefault();
        this.syncClient.send({ type: 'NEXT_TRACK' });
      } else if (e.shiftKey && e.key.toLowerCase() === 'p') {
        e.preventDefault();
        this.handlePrevTrack(this.lastKnownPositionMs);
      } else if (e.key.toLowerCase() === 'm') {
        e.preventDefault();
        if (this.syncState.volume > 0) {
          this.mutedPrevVolume = this.syncState.volume;
          this.syncClient.send({ type: 'SET_VOLUME', payload: { volume: 0 } });
        } else {
          this.syncClient.send({
            type: 'SET_VOLUME',
            payload: { volume: this.mutedPrevVolume || 0.85 },
          });
        }
      } else if (e.key.toLowerCase() === 'l') {
        e.preventDefault();
        this.modal = this.modal === 'lyrics-fullscreen' ? 'none' : 'lyrics-fullscreen';
        this.render();
      }
    });

    this.root.addEventListener('click', (e) => {
      const rawTarget = e.target as HTMLElement;

      // Dismiss modal or action sheet when tapping dark backdrop directly
      if (rawTarget.classList.contains('modal-backdrop')) {
        this.modal = 'none';
        this.render();
        return;
      }
      if (rawTarget.classList.contains('action-sheet-backdrop')) {
        this.sheetTrack = null;
        this.render();
        return;
      }

      const target = rawTarget.closest<HTMLElement>('[data-action]');
      if (!target) return;
      const action = target.dataset.action;
      const id = target.dataset.id ?? '';
      const val = target.dataset.val ?? '';

      switch (action) {
        case 'nav':
          this.navigateTo(val as MainView);
          if (val === 'search') {
            const inp = document.getElementById('search-page-input') as HTMLInputElement | null;
            if (inp && !this.searchQuery) inp.focus();
          }
          break;

        case 'go-back':
          this.handleBackNavigation();
          break;

        case 'open-catalog':
          void this.openCatalog(val);
          break;

        case 'play-catalog-all':
          if (this.activeCatalogDetail && this.activeCatalogDetail.tracks.length > 0) {
            if (val === 'shuffle') this.syncClient.setShuffle(true);
            void this.playTrackList(this.activeCatalogDetail.tracks, 0);
          }
          break;

        case 'play-catalog-at':
          if (this.activeCatalogDetail) {
            const idx = Number(val);
            void this.playTrackList(this.activeCatalogDetail.tracks, idx);
          }
          break;

        case 'play-favorites-all':
          if (this.favorites.length > 0) {
            if (val === 'shuffle') this.syncClient.setShuffle(true);
            void this.playTrackList(this.favorites, 0);
          }
          break;

        case 'play-favorites-at': {
          const idx = Number(val);
          if (this.favorites.length > idx) {
            void this.playTrackList(this.favorites, idx);
          }
          break;
        }

        case 'lib-tab':
          this.navigateTo('library', { librarySubTab: val as LibrarySubTab });
          break;

        case 'right-tab':
          this.rightTab = val as RightPanelTab;
          this.render();
          break;

        case 'mobile-fp-sec':
          this.mobilePlayerSection = val as 'lyrics' | 'upnext' | 'eq';
          this.render();
          break;

        case 'quick-search':
          this.searchFilter = (target.dataset.filter as SearchFilter) || 'all';
          void this.runSearch(val, target.dataset.source || 'all');
          break;

        case 'clear-search':
          this.searchQuery = '';
          this.searchResults = [];
          this.searchFilter = 'all';
          this.searchError = '';
          this.render();
          break;

        case 'remove-recent-search':
          this.removeRecentSearch(val);
          break;

        case 'search-filter': {
          const nextFilter = val as SearchFilter;
          this.searchFilter = nextFilter;
          if (nextFilter === 'downloadable') {
            const dlCount = this.searchResults.filter(
              (t) => t.canDownload || this.offlineIds.has(t.id),
            ).length;
            if (dlCount < 2 && this.searchQuery.trim()) {
              void this.runSearch(this.searchQuery, 'downloadable');
              return;
            }
          }
          this.render();
          break;
        }

        case 'open-track-sheet': {
          const track = this.trackRegistry.get(id);
          if (track) {
            this.sheetTrack = track;
            this.sheetContext = {
              removableFromPlaylist: target.dataset.removable === '1',
              offlineRecord: target.dataset.offline === '1',
            };
            this.render();
          }
          break;
        }

        case 'close-track-sheet':
          this.sheetTrack = null;
          this.render();
          break;

        case 'play-track': {
          this.sheetTrack = null;
          const track = this.trackRegistry.get(id);
          if (track) void this.playTrack(track);
          break;
        }

        case 'queue-track': {
          this.sheetTrack = null;
          const track = this.trackRegistry.get(id);
          if (track) {
            this.syncClient.send({ type: 'ADD_TO_QUEUE', payload: { track } });
            this.showToast(`Ditambahkan ke antrean: ${track.title}`);
            this.render();
          }
          break;
        }

        case 'remove-queue': {
          const idx = Number(val);
          if (!Number.isNaN(idx)) {
            this.syncClient.send({ type: 'REMOVE_FROM_QUEUE', payload: { index: idx } });
          }
          break;
        }

        case 'clear-queue':
          this.syncClient.clearQueue();
          this.showToast('Antrean dibersihkan.');
          break;

        case 'download-track': {
          this.sheetTrack = null;
          const track = this.trackRegistry.get(id);
          if (track) void this.triggerDownload(track);
          break;
        }

        case 'delete-download':
          this.sheetTrack = null;
          void this.syncClient.deleteDownload(id).then(async () => {
            await this.refreshDownloads();
            this.showToast('File offline dihapus.');
            this.render();
          });
          break;

        case 'toggle-fav': {
          this.sheetTrack = null;
          const track = this.trackRegistry.get(id);
          if (track) void this.toggleFavorite(track);
          break;
        }

        case 'open-playlist-picker': {
          this.sheetTrack = null;
          const track = this.trackRegistry.get(id);
          if (track) {
            this.pickerTrack = track;
            this.modal = 'playlist-picker';
            void this.refreshPlaylists().then(() => this.render());
            this.render();
          }
          break;
        }

        case 'add-to-playlist': {
          if (this.pickerTrack && id) {
            const tr = this.pickerTrack;
            void this.syncClient.addTrackToPlaylist(id, tr).then(async () => {
              await this.refreshPlaylists();
              this.modal = 'none';
              this.pickerTrack = null;
              this.showToast(`Ditambahkan ke playlist.`);
              this.render();
            });
          }
          break;
        }

        case 'open-playlist':
          void this.syncClient.getPlaylistDetail(id).then((detail) => {
            if (detail) {
              this.pushNavSnapshot();
              this.navDirection = 'forward';
              this.activePlaylistDetail = detail;
              this.registerTracks(detail.tracks);
              this.view = 'playlist-detail';
              this.render();
            }
          });
          break;

        case 'delete-playlist':
          void this.syncClient.deletePlaylist(id).then(async () => {
            if (this.activePlaylistDetail?.id === id) {
              this.activePlaylistDetail = null;
              this.view = 'library';
            }
            await this.refreshPlaylists();
            this.showToast('Playlist dihapus.');
            this.render();
          });
          break;

        case 'remove-from-playlist':
          this.sheetTrack = null;
          if (this.activePlaylistDetail && id) {
            const plId = this.activePlaylistDetail.id;
            void this.syncClient.removeTrackFromPlaylist(plId, id).then(async () => {
              await this.refreshPlaylists();
              this.showToast('Lagu dihapus dari playlist.');
              this.render();
            });
          }
          break;

        case 'play-playlist-all':
          if (this.activePlaylistDetail && this.activePlaylistDetail.tracks.length > 0) {
            if (val === 'shuffle') this.syncClient.setShuffle(true);
            void this.playTrackList(this.activePlaylistDetail.tracks, 0);
          }
          break;

        case 'play-playlist-at':
          if (this.activePlaylistDetail) {
            const idx = Number(val);
            void this.playTrackList(this.activePlaylistDetail.tracks, idx);
          }
          break;

        case 'clear-history':
          void this.syncClient.clearHistory().then(async () => {
            await this.refreshHistory();
            this.showToast('Riwayat putar dibersihkan.');
            this.render();
          });
          break;

        case 'toggle-play':
          if (this.syncState.currentTrack) {
            this.syncClient.send({
              type: 'TOGGLE_PLAY',
              payload: {
                isPlaying: !this.syncState.isPlaying,
                positionMs: this.player.getCurrentPositionMs(),
              },
            });
          }
          break;

        case 'next-track':
          if (this.syncState.queue.length === 0 && this.autoPlayEnabled && this.autoPlayQueue.length > 0) {
            const next = this.autoPlayQueue.shift()!;
            this.trackRegistry.set(next.id, next);
            void this.playTrack(next);
          } else {
            this.syncClient.send({ type: 'NEXT_TRACK' });
          }
          break;

        case 'prev-track':
          this.handlePrevTrack(this.lastKnownPositionMs);
          break;

        case 'lyric-offset':
          if (val === 'reset') {
            this.adjustLyricOffset('reset');
          } else {
            const delta = Number(val);
            if (Number.isFinite(delta)) this.adjustLyricOffset(delta);
          }
          break;

        case 'set-audio-quality':
          if (val === 'max' || val === 'high' || val === 'standard') {
            void this.setAudioQuality(val);
          }
          break;

        case 'toggle-shuffle':
          this.syncClient.setShuffle(!this.syncState.shuffle);
          break;

        case 'cycle-repeat':
          this.syncClient.setRepeat(cycleRepeatMode(this.syncState.repeatMode));
          break;

        case 'toggle-mute':
          if (this.syncState.volume > 0) {
            this.mutedPrevVolume = this.syncState.volume;
            this.syncClient.send({ type: 'SET_VOLUME', payload: { volume: 0 } });
          } else {
            this.syncClient.send({
              type: 'SET_VOLUME',
              payload: { volume: this.mutedPrevVolume || 0.85 },
            });
          }
          break;

        case 'handoff-device':
          this.syncClient.send({
            type: 'HANDOFF_DEVICE',
            payload: {
              targetDeviceId: id,
              positionMs: this.lastKnownPositionMs,
            },
          });
          this.showToast('Output audio dipindahkan.');
          break;

        case 'eq-preset': {
          const bands = EQ_PRESETS[val];
          if (bands) {
            this.syncClient.send({
              type: 'SET_EQ',
              payload: { presetName: val, bandsDb: [...bands] },
            });
          }
          break;
        }

        case 'sleep-timer':
          if (val === 'end_of_track') {
            this.setSleepTimer('end_of_track');
          } else {
            this.setSleepTimer(Number(val) || 0);
          }
          break;

        case 'toggle-crossfade':
          this.crossfadeEnabled = !this.crossfadeEnabled;
          localStorage.setItem(STORAGE_CROSSFADE, String(this.crossfadeEnabled));
          this.player.setCrossfadeEnabled(this.crossfadeEnabled);
          this.render();
          break;

        case 'toggle-autoplay':
          this.autoPlayEnabled = !this.autoPlayEnabled;
          localStorage.setItem(STORAGE_AUTOPLAY, String(this.autoPlayEnabled));
          this.render();
          break;

        case 'seek-lyric': {
          const ms = Number(val);
          if (!Number.isNaN(ms)) {
            this.player.seekMs(ms);
            this.syncClient.send({ type: 'SEEK', payload: { positionMs: ms } });
          }
          break;
        }

        case 'open-modal':
          this.modal = val as typeof this.modal;
          if (val === 'pair') {
            void this.syncClient.getPairInfo().then((info) => {
              this.pairInfo = info;
              this.render();
            });
          }
          this.render();
          break;

        case 'close-modal':
          this.modal = 'none';
          this.render();
          break;

        case 'open-mobile-player':
          if (this.syncState.currentTrack) {
            this.mobilePlayerOpen = true;
            this.render();
          }
          break;

        case 'close-mobile-player':
          this.mobilePlayerOpen = false;
          this.render();
          break;

        case 'prompt-create-playlist': {
          const name = window.prompt('Nama playlist baru:');
          if (name && name.trim()) {
            void this.syncClient.createPlaylist(name.trim()).then(async () => {
              await this.refreshPlaylists();
              this.showToast(`Playlist "${name.trim()}" dibuat.`);
              this.render();
            });
          }
          break;
        }

        default:
          break;
      }
    });

    this.root.addEventListener('submit', (e) => {
      const form = e.target as HTMLFormElement;
      if (form.id === 'global-search-form' || form.id === 'search-page-form') {
        e.preventDefault();
        const inp = form.querySelector<HTMLInputElement>('input');
        this.searchFilter = 'all';
        void this.runSearch(inp?.value ?? '', 'all');
      } else if (form.id === 'create-playlist-form') {
        e.preventDefault();
        const inp = form.querySelector<HTMLInputElement>('input[name="plName"]');
        const name = inp?.value.trim() ?? '';
        if (!name) return;
        void this.syncClient.createPlaylist(name).then(async (created) => {
          if (this.modal === 'playlist-picker' && this.pickerTrack) {
            await this.syncClient.addTrackToPlaylist(created.id, this.pickerTrack);
            this.modal = 'none';
            this.pickerTrack = null;
            this.showToast(`Dibuat & ditambahkan ke "${created.name}".`);
          } else {
            this.showToast(`Playlist "${created.name}" dibuat.`);
          }
          await this.refreshPlaylists();
          this.render();
        });
      } else if (form.id === 'settings-form') {
        e.preventDefault();
        const fd = new FormData(form);
        const ytKey = String(fd.get('youtubeApiKey') ?? '').trim();
        const devName = String(fd.get('deviceName') ?? '').trim() || 'ENWave';
        const srvUrl = String(fd.get('serverUrl') ?? '').trim();
        const prefQualRaw = String(fd.get('preferredQuality') ?? 'max').trim();
        const preferredQuality =
          prefQualRaw === 'high' || prefQualRaw === 'standard' ? prefQualRaw : 'max';
        const nextSettings: AppSettings = {
          youtubeApiKey: ytKey,
          preferredQuality,
          deviceName: devName,
        };
        if (srvUrl && srvUrl !== this.syncClient.getServerOrigin()) {
          this.syncClient.updateServerOrigin(srvUrl);
        }
        void this.syncClient.saveSettings(nextSettings).then((saved) => {
          this.settings = saved;
          this.catalogCache.clear();
          this.syncClient.setDeviceName(saved.deviceName);
          this.modal = 'none';
          this.showToast('Pengaturan disimpan.');
          this.render();
        });
      } else if (form.id === 'pair-connect-form') {
        e.preventDefault();
        const fd = new FormData(form);
        const url = String(fd.get('pairUrl') ?? '').trim();
        if (url) {
          this.syncClient.updateServerOrigin(url);
          this.modal = 'none';
          this.showToast(`Menghubungkan ke ${url}...`);
          this.render();
        }
      }
    });

    this.root.addEventListener('input', (e) => {
      const inp = e.target as HTMLInputElement;
      if (inp.dataset.liveSeek !== undefined) {
        const ms = Number(inp.value);
        this.lastKnownPositionMs = ms;
        this.player.seekMs(ms);
        this.updateLiveTimeDom();
      } else if (inp.dataset.volSlider !== undefined) {
        const v = Number(inp.value);
        this.player.setVolume(v);
        this.syncClient.send({ type: 'SET_VOLUME', payload: { volume: v } });
      } else if (inp.dataset.eqBand !== undefined) {
        const bandIdx = Number(inp.dataset.eqBand);
        const db = Number(inp.value);
        const nextBands = [
          ...(this.syncState.eq.bandsDb.length === 10
            ? this.syncState.eq.bandsDb
            : EQ_PRESETS.Flat),
        ];
        nextBands[bandIdx] = db;
        this.player.applyEq(nextBands);
        const lbl = inp.parentElement?.querySelector('.eq-val');
        if (lbl) lbl.textContent = `${db > 0 ? '+' : ''}${db.toFixed(0)}dB`;
        this.syncClient.send({
          type: 'SET_EQ',
          payload: { presetName: 'Custom', bandsDb: nextBands },
        });
      }
    });

    this.root.addEventListener('change', (e) => {
      const inp = e.target as HTMLInputElement;
      if (inp.dataset.liveSeek !== undefined) {
        const ms = Number(inp.value);
        this.syncClient.send({ type: 'SEEK', payload: { positionMs: ms } });
      }
    });
  }

  private renderArt(url: string | null | undefined, fallbackIcon = icons.music(20)): string {
    if (url) {
      const needsCrop = url.includes('i.ytimg.com') && url.includes('hqdefault');
      return `<img src="${esc(url)}" class="${needsCrop ? 'yt-crop-img' : ''}" alt="" loading="lazy" onerror="this.style.display='none';if(this.nextElementSibling)this.nextElementSibling.style.display='grid';" /><span class="art-fallback-icon" style="display:none;">${fallbackIcon}</span>`;
    }
    return `<span class="art-fallback-icon">${fallbackIcon}</span>`;
  }

  private renderEqBars(): string {
    return `<span class="eq-bars ${this.syncState.isPlaying ? '' : 'paused'}" aria-hidden="true"><span></span><span></span><span></span></span>`;
  }

  private renderTrackRow(
    track: TrackItem,
    opts?: {
      subtitleExtra?: string;
      playlistIndex?: number;
      catalogIndex?: number;
      favoritesIndex?: number;
      removableFromPlaylist?: boolean;
      offlineRecord?: OfflineTrackRecord;
    },
  ): string {
    const isPlaying = this.syncState.currentTrack?.id === track.id;
    const isFav = this.favoriteIds.has(track.id);
    const isOffline = this.offlineIds.has(track.id);
    const activeDl = this.activeDownloads.get(track.id);
    const playAction =
      opts?.catalogIndex !== undefined
        ? `data-action="play-catalog-at" data-val="${opts.catalogIndex}"`
        : opts?.favoritesIndex !== undefined
          ? `data-action="play-favorites-at" data-val="${opts.favoritesIndex}"`
          : opts?.playlistIndex !== undefined
            ? `data-action="play-playlist-at" data-val="${opts.playlistIndex}"`
            : `data-action="play-track" data-id="${esc(track.id)}"`;

    let dlBtn = '';
    if (isOffline) {
      dlBtn = `<span class="badge ok desktop-action" title="Tersimpan Offline">${icons.check(12)} Offline</span>`;
    } else if (activeDl) {
      const pct =
        activeDl.totalBytes && activeDl.totalBytes > 0
          ? `${Math.min(99, Math.round((activeDl.bytesDownloaded / activeDl.totalBytes) * 100))}%`
          : '...';
      dlBtn = `<span class="badge ok">${pct}</span>`;
    } else if (track.canDownload) {
      dlBtn = `<button class="mini-action-btn desktop-action" data-action="download-track" data-id="${esc(track.id)}" title="Unduh untuk pemutaran Offline">${icons.download(13)} Unduh</button>`;
    } else if (!track.isLive) {
      dlBtn = `<button class="mini-action-btn desktop-action" data-action="download-track" data-id="${esc(track.id)}" title="Cari versi FLAC/Audius yang bisa diunduh">${icons.download(13)} Versi HD</button>`;
    }

    const specLabel = opts?.offlineRecord
      ? [
          opts.offlineRecord.bitDepth ? `${opts.offlineRecord.bitDepth}-bit` : '',
          opts.offlineRecord.sampleRateHz
            ? `${(opts.offlineRecord.sampleRateHz / 1000).toFixed(1)}kHz`
            : '',
          formatBytes(opts.offlineRecord.fileSizeBytes),
        ]
          .filter(Boolean)
          .join(' · ')
      : getCategoryLabel(track);

    const badgeTone = isOffline
      ? 'ok'
      : track.isLive
        ? 'live'
        : track.source === 'archive_flac' || specLabel.toLowerCase().includes('flac')
          ? 'gold'
          : '';

    return `
      <div class="track-row ${isPlaying ? 'playing' : ''}">
        <div class="track-thumb" ${playAction}>
          ${this.renderArt(track.artworkUrl, icons.music(18))}
        </div>
        <div class="track-info" ${playAction}>
          <div class="track-title-line">
            ${isPlaying ? this.renderEqBars() : ''}
            <div class="track-title">${esc(track.title)}</div>
          </div>
          <div class="track-sub">
            <span>${esc(track.artist)}</span>
            <span class="badge ${badgeTone}">${esc(specLabel)}</span>
            ${opts?.subtitleExtra ? `<span>· ${esc(opts.subtitleExtra)}</span>` : ''}
          </div>
        </div>
        <div class="track-actions">
          <span class="track-dur">${track.isLive ? 'LIVE' : formatDuration(track.durationMs)}</span>
          ${dlBtn}
          <button class="icon-btn desktop-action" data-action="open-playlist-picker" data-id="${esc(track.id)}" title="Tambah ke Playlist">${icons.listPlus(16)}</button>
          <button class="icon-btn desktop-action" data-action="queue-track" data-id="${esc(track.id)}" title="Tambah ke Antrean">${icons.plus(16)}</button>
          <button class="icon-btn desktop-action ${isFav ? 'heart-active' : ''}" data-action="toggle-fav" data-id="${esc(track.id)}" title="Sukai">${icons.heart(16, isFav)}</button>
          ${
            opts?.removableFromPlaylist
              ? `<button class="icon-btn desktop-action danger" data-action="remove-from-playlist" data-id="${esc(track.id)}" title="Hapus dari Playlist">${icons.trash(15)}</button>`
              : ''
          }
          ${
            opts?.offlineRecord
              ? `<button class="icon-btn desktop-action danger" data-action="delete-download" data-id="${esc(track.id)}" title="Hapus File Offline">${icons.trash(15)}</button>`
              : ''
          }
          ${
            track.canDownload && !isOffline && !activeDl
              ? `<button class="icon-btn mobile-more-btn" data-action="download-track" data-id="${esc(track.id)}" title="Unduh">${icons.download(17)}</button>`
              : ''
          }
          <button class="icon-btn mobile-more-btn" data-action="open-track-sheet" data-id="${esc(track.id)}" data-removable="${opts?.removableFromPlaylist ? '1' : '0'}" data-offline="${opts?.offlineRecord ? '1' : '0'}" title="Opsi Lainnya">${icons.more(18)}</button>
        </div>
      </div>
    `;
  }

  private renderHomeView(): string {
    const recentTop = this.historyEntries.slice(0, 6);

    const collections = [
      {
        slug: 'viral-id',
        title: 'Viral Indonesia',
        sub: 'Lagu populer & viral di Indonesia',
        tag: 'ID',
        cover: '/covers/spotify-2026.jpg',
      },
      {
        slug: 'viral-global',
        title: 'Viral Global',
        sub: 'Hits internasional teratas',
        tag: 'GLOBAL',
        cover: '/covers/flac-jazz.jpg',
      },
      {
        slug: 'viral-social',
        title: 'Trending TikTok & YouTube',
        sub: 'Ramai di internet saat ini',
        tag: 'VIRAL',
        cover: '/covers/dj-tiktok.jpg',
      },
      {
        slug: 'indie-id',
        title: 'Indie Indonesia',
        sub: 'Fourtwnty · Hindia · Fiersa Besari',
        tag: 'INDIE',
        cover: '/covers/indie-id.jpg',
      },
    ];

    return `
      <div class="page-header">
        <div>
          <h1 class="page-title">${getGreeting()}</h1>
        </div>
      </div>

      <section class="section-block">
        <div class="quick-grid">
          <button class="quick-tile" data-action="open-catalog" data-val="viral-id">
            <div class="quick-thumb"><img src="/covers/spotify-2026.jpg" alt="" /></div>
            <span class="quick-label">Viral Indonesia</span>
          </button>
          <button class="quick-tile" data-action="open-catalog" data-val="viral-global">
            <div class="quick-thumb"><img src="/covers/flac-jazz.jpg" alt="" /></div>
            <span class="quick-label">Viral Global</span>
          </button>
          <button class="quick-tile" data-action="open-catalog" data-val="viral-social">
            <div class="quick-thumb"><img src="/covers/dj-tiktok.jpg" alt="" /></div>
            <span class="quick-label">Trending TikTok & YT</span>
          </button>
          <button class="quick-tile" data-action="nav" data-val="favorites">
            <div class="quick-thumb tone-rose">${icons.heart(19, true)}</div>
            <span class="quick-label">Lagu Disukai (${this.favorites.length})</span>
          </button>
          <button class="quick-tile" data-action="nav" data-val="downloads">
            <div class="quick-thumb tone-emerald">${icons.download(19)}</div>
            <span class="quick-label">Unduhan Offline (${this.offlineTracks.length})</span>
          </button>
          <button class="quick-tile" data-action="nav" data-val="recent">
            <div class="quick-thumb tone-amber">${icons.clock(19)}</div>
            <span class="quick-label">Terakhir Diputar (${this.historyEntries.length})</span>
          </button>
        </div>
      </section>

      <section class="section-block">
        <div class="section-head">
          <h2 class="section-title">Terakhir Diputar</h2>
          ${
            this.historyEntries.length > 0
              ? `<button class="text-link-btn" data-action="nav" data-val="recent">Lihat semua (${this.historyEntries.length})</button>`
              : ''
          }
        </div>
        ${
          recentTop.length > 0
            ? `<div class="card-grid">
                ${recentTop
                  .map(
                    (entry) => `
                  <button class="media-card" data-action="play-track" data-id="${esc(entry.track.id)}">
                    <div class="card-cover">
                      ${this.renderArt(entry.track.artworkUrl, icons.music(28))}
                      <span class="card-play-fab">${icons.play(16)}</span>
                    </div>
                    <div class="card-title">${esc(entry.track.title)}</div>
                    <div class="card-meta">${esc(entry.track.artist)} · ${esc(formatRelativeTime(entry.lastPlayedAt))}</div>
                  </button>
                `,
                  )
                  .join('')}
              </div>`
            : `<div class="empty-state">Belum ada lagu yang diputar.</div>`
        }
      </section>

      <section class="section-block">
        <div class="section-head">
          <h2 class="section-title">Tangga Lagu & Koleksi</h2>
        </div>
        <div class="card-grid">
          ${collections
            .map(
              (c) => `
            <button class="media-card" data-action="open-catalog" data-val="${esc(c.slug)}">
              <div class="card-cover">
                <img src="${c.cover}" alt="${esc(c.title)}" loading="lazy" />
                <span class="cover-pill">${c.tag}</span>
                <span class="card-play-fab">${icons.play(16)}</span>
              </div>
              <div class="card-title">${esc(c.title)}</div>
              <div class="card-meta">${esc(c.sub)}</div>
            </button>
          `,
            )
            .join('')}
        </div>
      </section>

      ${
        this.radioStations.length > 0
          ? `<section class="section-block">
              <div class="section-head">
                <h2 class="section-title">Radio Live</h2>
              </div>
              <div class="track-list">
                ${this.radioStations.slice(0, 4).map((st) => this.renderTrackRow(st)).join('')}
              </div>
            </section>`
          : ''
      }
    `;
  }

  private renderCatalogView(): string {
    const metaFallback: Record<string, { title: string; sub: string; cover: string }> = {
      'viral-id': {
        title: 'Viral Indonesia',
        sub: 'Lagu populer & viral di Indonesia saat ini',
        cover: '/covers/spotify-2026.jpg',
      },
      'viral-global': {
        title: 'Viral Global',
        sub: 'Tangga lagu internasional paling banyak diputar',
        cover: '/covers/flac-jazz.jpg',
      },
      'viral-social': {
        title: 'Trending TikTok & YouTube',
        sub: 'Lagu yang sedang ramai di TikTok & YouTube',
        cover: '/covers/dj-tiktok.jpg',
      },
      'indie-id': {
        title: 'Indie Indonesia',
        sub: 'Fourtwnty, Hindia, Fiersa Besari, Tulus & lainnya',
        cover: '/covers/indie-id.jpg',
      },
      'acoustic-chill': {
        title: 'Acoustic & Chill',
        sub: 'Akustik, jazz lembut & instrumental santai',
        cover: '/covers/flac-jazz.jpg',
      },
    };
    const fb = metaFallback[this.activeCatalogSlug] ?? {
      title: 'Katalog Lagu',
      sub: '',
      cover: '/covers/spotify-2026.jpg',
    };
    const detail = this.activeCatalogDetail;
    const title = detail?.title ?? fb.title;
    const sub = detail?.subtitle ?? fb.sub;
    const cover = detail?.coverUrl ?? fb.cover;
    const tracks = detail?.tracks ?? [];

    return `
      <div style="margin-bottom:12px;">
        <button class="secondary-btn" data-action="go-back">${icons.back(15)} Kembali</button>
      </div>

      <div class="playlist-hero">
        <div class="playlist-hero-art"><img src="${esc(cover)}" alt="" /></div>
        <div style="flex:1;min-width:200px;">
          <h1 class="page-title">${esc(title)}</h1>
          ${sub ? `<div class="page-subtitle">${esc(sub)}</div>` : ''}
          <div style="display:flex;gap:8px;flex-wrap:wrap;margin-top:12px;">
            <button class="primary-btn" data-action="play-catalog-all" data-val="order" ${tracks.length === 0 ? 'disabled' : ''}>${icons.play(15)} Putar Semua</button>
            <button class="secondary-btn" data-action="play-catalog-all" data-val="shuffle" ${tracks.length === 0 ? 'disabled' : ''}>${icons.shuffle(15)} Acak</button>
          </div>
        </div>
      </div>

      ${
        this.catalogLoading
          ? `<div class="track-list">
              ${Array.from({ length: 6 })
                .map(
                  () =>
                    `<div class="skeleton-row"><div class="skel-thumb"></div><div class="skel-lines"><div></div><div></div></div></div>`,
                )
                .join('')}
            </div>`
          : tracks.length === 0
            ? `<div class="empty-state">Daftar lagu belum dapat dimuat. Periksa koneksi internet Anda.</div>`
            : `<div class="track-list">
                ${tracks.map((t, idx) => this.renderTrackRow(t, { catalogIndex: idx })).join('')}
              </div>`
      }
    `;
  }

  private renderFavoritesSection(standalone = false): string {
    return `
      ${
        standalone
          ? `<div style="margin-bottom:12px;">
              <button class="secondary-btn" data-action="go-back">${icons.back(15)} Kembali</button>
            </div>
            <div class="page-header">
              <div>
                <h1 class="page-title">Lagu Disukai</h1>
                <div class="page-subtitle">${this.favorites.length} lagu</div>
              </div>
              ${
                this.favorites.length > 0
                  ? `<div style="display:flex;gap:8px;">
                      <button class="primary-btn" data-action="play-favorites-all" data-val="order">${icons.play(15)} Putar Semua</button>
                      <button class="secondary-btn" data-action="play-favorites-all" data-val="shuffle">${icons.shuffle(15)} Acak</button>
                    </div>`
                  : ''
              }
            </div>`
          : ''
      }
      ${
        this.favorites.length === 0
          ? `<div class="empty-state">Belum ada lagu yang disukai.</div>`
          : `<div class="track-list">
              ${this.favorites
                .map((t, idx) => this.renderTrackRow(t, { favoritesIndex: idx }))
                .join('')}
            </div>`
      }
    `;
  }

  private renderSearchView(): string {
    const filters: { id: SearchFilter; label: string }[] = [
      { id: 'all', label: 'Semua' },
      { id: 'original', label: 'Lagu Utama' },
      { id: 'remix', label: 'Remix & DJ' },
      { id: 'mix', label: 'Mix Panjang' },
      { id: 'downloadable', label: 'Bisa Diunduh' },
    ];

    const browseCatalogs = [
      { slug: 'viral-id', title: 'Viral Indonesia', sub: 'Populer di Indonesia', tag: 'ID', color: '#1db954' },
      { slug: 'viral-global', title: 'Viral Global', sub: 'Tangga lagu dunia', tag: 'GLOBAL', color: '#38bdf8' },
      { slug: 'viral-social', title: 'Trending TikTok & YT', sub: 'Ramai di media sosial', tag: 'VIRAL', color: '#f59e0b' },
      { slug: 'indie-id', title: 'Indie Indonesia', sub: 'Fourtwnty · Hindia · Tulus', tag: 'INDIE', color: '#f43f5e' },
      { slug: 'acoustic-chill', title: 'Acoustic & Chill', sub: 'Akustik, jazz & santai', tag: 'CHILL', color: '#14b8a6' },
    ];

    const filtered = this.searchResults.filter((t) => {
      if (this.searchFilter === 'original') return !isRemixOrMix(t);
      if (this.searchFilter === 'remix') return isRemixOrMix(t) && !isLongMix(t);
      if (this.searchFilter === 'mix') return isLongMix(t);
      if (this.searchFilter === 'downloadable') return t.canDownload || this.offlineIds.has(t.id);
      return true;
    });

    // Strict deduplication across all rendered sections so a track NEVER appears twice!
    const shownIds = new Set<string>();
    const topResult = filtered[0] ?? null;
    if (topResult) shownIds.add(topResult.id);

    const remaining = filtered.filter((t) => !shownIds.has(t.id));
    const compMode = isCompilationQuery(this.searchQuery);

    let topSideHeading = 'Lagu Utama';
    let topSideList: TrackItem[] = [];
    let midHeading = 'Remix, DJ & Versi Lainnya';
    let midList: TrackItem[] = [];
    let restList: TrackItem[] = [];

    if (this.searchFilter === 'all') {
      if (compMode) {
        topSideHeading = 'Mix & Kompilasi Teratas';
        topSideList = remaining.filter((t) => isLongMix(t) || isRemixOrMix(t)).slice(0, 4);
        if (topSideList.length === 0) topSideList = remaining.slice(0, 4);
        topSideList.forEach((t) => shownIds.add(t.id));

        midHeading = 'Remix, DJ & Pilihan Lainnya';
        midList = filtered.filter((t) => !shownIds.has(t.id)).slice(0, 8);
        midList.forEach((t) => shownIds.add(t.id));
        restList = filtered.filter((t) => !shownIds.has(t.id));
      } else {
        topSideHeading = 'Lagu Utama';
        topSideList = remaining.filter((t) => !isRemixOrMix(t)).slice(0, 4);
        if (topSideList.length === 0) topSideList = remaining.slice(0, 4);
        topSideList.forEach((t) => shownIds.add(t.id));

        midHeading = 'Remix, DJ & Mix Panjang';
        midList = filtered.filter((t) => !shownIds.has(t.id) && isRemixOrMix(t));
        midList.forEach((t) => shownIds.add(t.id));

        restList = filtered.filter((t) => !shownIds.has(t.id));
      }
    } else {
      topSideHeading = filters.find((f) => f.id === this.searchFilter)?.label ?? 'Hasil';
      topSideList = remaining.slice(0, 4);
      topSideList.forEach((t) => shownIds.add(t.id));
      restList = filtered.filter((t) => !shownIds.has(t.id));
    }

    return `
      <div class="page-header" style="margin-bottom:14px;">
        <div>
          <h1 class="page-title">${this.searchQuery ? `Hasil "${esc(this.searchQuery)}"` : 'Cari'}</h1>
        </div>
      </div>

      <form id="search-page-form" class="search-form" style="max-width:100%;margin-bottom:16px;">
        ${icons.search(17)}
        <input id="search-page-input" class="search-input" value="${esc(this.searchQuery)}" placeholder="Cari lagu atau artis..." autocomplete="off" />
        ${
          this.searchQuery
            ? `<button type="button" class="icon-btn" data-action="clear-search" title="Hapus pencarian" style="width:28px;height:28px;">${icons.close(15)}</button>`
            : ''
        }
        <button type="submit" class="search-submit">Cari</button>
      </form>

      ${
        !this.searchQuery && this.searchResults.length === 0 && !this.searchLoading
          ? `
            ${
              this.recentSearches.length > 0
                ? `<section class="section-block">
                    <div class="section-head"><h2 class="section-title">Pencarian Terakhir</h2></div>
                    <div class="chip-row">
                      ${this.recentSearches
                        .map(
                          (term) => `
                        <span class="recent-search-chip">
                          <button data-action="quick-search" data-val="${esc(term)}">${esc(term)}</button>
                          <button data-action="remove-recent-search" data-val="${esc(term)}" title="Hapus" style="width:20px;height:20px;display:grid;place-items:center;color:var(--text-muted);">${icons.close(12)}</button>
                        </span>
                      `,
                        )
                        .join('')}
                    </div>
                  </section>`
                : ''
            }

            <section class="section-block">
              <div class="section-head"><h2 class="section-title">Jelajahi Koleksi</h2></div>
              <div class="browse-grid">
                ${browseCatalogs
                  .map(
                    (cat) => `
                  <button class="browse-card" style="--tile-accent:${cat.color};" data-action="open-catalog" data-val="${esc(cat.slug)}">
                    <div>
                      <div class="browse-card-title">${esc(cat.title)}</div>
                      <div class="browse-card-sub">${esc(cat.sub)}</div>
                    </div>
                    <span class="browse-card-badge">${cat.tag}</span>
                  </button>
                `,
                  )
                  .join('')}
              </div>
            </section>
          `
          : `
            <div class="chip-row">
              ${filters
                .map(
                  (f) =>
                    `<button class="chip ${this.searchFilter === f.id ? 'active' : ''}" data-action="search-filter" data-val="${f.id}">${f.label}</button>`,
                )
                .join('')}
            </div>

            ${
              this.searchLoading
                ? `<div class="empty-state">Mencari lagu...</div>`
                : this.searchError
                  ? `<div class="empty-state">${esc(this.searchError)}</div>`
                  : filtered.length === 0
                    ? `<div class="empty-state">
                        Tidak ada hasil pada filter <strong>${esc(filters.find((f) => f.id === this.searchFilter)?.label ?? '')}</strong>.
                        <div style="margin-top:10px;">
                          <button class="secondary-btn" data-action="search-filter" data-val="all">Tampilkan Semua Hasil</button>
                        </div>
                      </div>`
                    : `
                      ${
                        topResult
                          ? `<div class="search-top-grid">
                              <div>
                                <div class="section-head"><h2 class="section-title">Hasil Teratas</h2></div>
                                <div class="top-result-card">
                                  <div class="top-result-art">${this.renderArt(topResult.artworkUrl, icons.music(28))}</div>
                                  <div class="top-result-title">${esc(topResult.title)}</div>
                                  <div class="card-meta">${esc(topResult.artist)} · ${esc(getCategoryLabel(topResult))} · ${formatDuration(topResult.durationMs)}</div>
                                  <div class="top-result-actions">
                                    <button class="primary-btn" data-action="play-track" data-id="${esc(topResult.id)}">${icons.play(15)} Putar</button>
                                    <button class="secondary-btn" data-action="download-track" data-id="${esc(topResult.id)}">${icons.download(14)} ${
                                      this.offlineIds.has(topResult.id)
                                        ? 'Offline'
                                        : topResult.canDownload
                                          ? 'Unduh'
                                          : 'Cari Unduhan'
                                    }</button>
                                    <button class="secondary-btn" data-action="open-playlist-picker" data-id="${esc(topResult.id)}">${icons.listPlus(14)} Playlist</button>
                                  </div>
                                </div>
                              </div>
                              <div>
                                <div class="section-head"><h2 class="section-title">${esc(topSideHeading)}</h2></div>
                                <div class="track-list">
                                  ${topSideList.map((t) => this.renderTrackRow(t)).join('')}
                                </div>
                              </div>
                            </div>`
                          : ''
                      }

                      ${
                        midList.length > 0
                          ? `<section class="section-block">
                              <div class="section-head"><h2 class="section-title">${esc(midHeading)} (${midList.length})</h2></div>
                              <div class="track-list">
                                ${midList.map((t) => this.renderTrackRow(t)).join('')}
                              </div>
                            </section>`
                          : ''
                      }

                      ${
                        restList.length > 0
                          ? `<section class="section-block">
                              <div class="section-head"><h2 class="section-title">Hasil Lainnya (${restList.length})</h2></div>
                              <div class="track-list">
                                ${restList.map((t) => this.renderTrackRow(t)).join('')}
                              </div>
                            </section>`
                          : ''
                      }
                    `
            }
          `
      }
    `;
  }

  private renderRecentSection(standalone = false): string {
    return `
      ${
        standalone
          ? `<div class="page-header">
              <div>
                <h1 class="page-title">Terakhir Diputar</h1>
              </div>
              ${
                this.historyEntries.length > 0
                  ? `<button class="secondary-btn" data-action="clear-history">${icons.trash(14)} Hapus Riwayat</button>`
                  : ''
              }
            </div>`
          : `<div class="section-head">
              <h2 class="section-title">Riwayat Putar (${this.historyEntries.length})</h2>
              ${
                this.historyEntries.length > 0
                  ? `<button class="text-link-btn" data-action="clear-history">Hapus Riwayat</button>`
                  : ''
              }
            </div>`
      }
      ${
        this.historyEntries.length === 0
          ? `<div class="empty-state">Belum ada lagu yang diputar.</div>`
          : `<div class="track-list">
              ${this.historyEntries
                .map((h) =>
                  this.renderTrackRow(h.track, {
                    subtitleExtra: `${formatRelativeTime(h.lastPlayedAt)} · ${h.playCount}×`,
                  }),
                )
                .join('')}
            </div>`
      }
    `;
  }

  private renderDownloadsSection(standalone = false): string {
    const activeList = [...this.activeDownloads.values()];
    return `
      ${
        standalone
          ? `<div class="page-header">
              <div>
                <h1 class="page-title">Unduhan Offline</h1>
                <div class="page-subtitle">${this.offlineTracks.length} lagu tersimpan</div>
              </div>
            </div>`
          : `<div class="section-head">
              <h2 class="section-title">Tersimpan Offline (${this.offlineTracks.length})</h2>
            </div>`
      }

      ${
        activeList.length > 0
          ? `<div class="section-block">
              ${activeList
                .map((ev) => {
                  const pct =
                    ev.totalBytes && ev.totalBytes > 0
                      ? Math.min(100, Math.round((ev.bytesDownloaded / ev.totalBytes) * 100))
                      : 35;
                  return `
                    <div class="dl-progress-card">
                      <div style="display:flex;justify-content:space-between;gap:8px;font-size:13px;font-weight:600;">
                        <span>Mengunduh: ${esc(ev.title)}</span>
                        <span style="font-family:var(--font-mono);color:var(--accent);">${pct}%</span>
                      </div>
                      <div class="dl-bar-track"><div class="dl-bar-fill" style="width:${pct}%"></div></div>
                    </div>
                  `;
                })
                .join('')}
            </div>`
          : ''
      }

      ${
        this.offlineTracks.length === 0
          ? `<div class="empty-state">Belum ada lagu yang diunduh.</div>`
          : `<div class="track-list">
              ${this.offlineTracks
                .map((rec) => this.renderTrackRow(rec.track, { offlineRecord: rec }))
                .join('')}
            </div>`
      }
    `;
  }

  private renderLibraryView(): string {
    return `
      <div class="page-header">
        <div>
          <h1 class="page-title">Pustaka</h1>
        </div>
        <button class="primary-btn" data-action="prompt-create-playlist">${icons.plus(15)} Buat Playlist</button>
      </div>

      <div class="chip-row">
        <button class="chip ${this.librarySubTab === 'playlists' ? 'active' : ''}" data-action="lib-tab" data-val="playlists">Playlist (${this.playlists.length})</button>
        <button class="chip ${this.librarySubTab === 'downloads' ? 'active' : ''}" data-action="lib-tab" data-val="downloads">Unduhan (${this.offlineTracks.length})</button>
        <button class="chip ${this.librarySubTab === 'favorites' ? 'active' : ''}" data-action="lib-tab" data-val="favorites">Disukai (${this.favorites.length})</button>
        <button class="chip ${this.librarySubTab === 'recent' ? 'active' : ''}" data-action="lib-tab" data-val="recent">Riwayat (${this.historyEntries.length})</button>
      </div>

      ${
        this.librarySubTab === 'playlists'
          ? `
            <form id="create-playlist-form" style="display:flex;gap:8px;margin-bottom:16px;max-width:440px;">
              <input class="text-input" name="plName" placeholder="Nama playlist baru..." style="flex:1;" />
              <button type="submit" class="primary-btn">Buat</button>
            </form>
            ${
              this.playlists.length === 0
                ? `<div class="empty-state">Belum ada playlist.</div>`
                : `<div class="card-grid">
                    ${this.playlists
                      .map(
                        (pl) => `
                      <button class="media-card" data-action="open-playlist" data-id="${esc(pl.id)}">
                        <div class="card-cover">
                          ${this.renderArt(pl.coverUrl, icons.library(28))}
                          <span class="card-play-fab">${icons.play(16)}</span>
                        </div>
                        <div class="card-title">${esc(pl.name)}</div>
                        <div class="card-meta">${pl.trackCount} lagu</div>
                      </button>
                    `,
                      )
                      .join('')}
                  </div>`
            }
          `
          : this.librarySubTab === 'downloads'
            ? this.renderDownloadsSection(false)
            : this.librarySubTab === 'favorites'
              ? this.renderFavoritesSection(false)
              : this.renderRecentSection(false)
      }
    `;
  }

  private renderPlaylistDetailView(): string {
    const pl = this.activePlaylistDetail;
    if (!pl) return this.renderLibraryView();
    const cover = pl.tracks.find((t) => t.artworkUrl)?.artworkUrl ?? null;
    return `
      <div style="margin-bottom:12px;">
        <button class="secondary-btn" data-action="go-back">${icons.back(15)} Kembali</button>
      </div>

      <div class="playlist-hero">
        <div class="playlist-hero-art">${this.renderArt(cover, icons.library(32))}</div>
        <div style="flex:1;min-width:200px;">
          <h1 class="page-title">${esc(pl.name)}</h1>
          <div class="page-subtitle">${pl.tracks.length} lagu</div>
          <div style="display:flex;gap:8px;flex-wrap:wrap;margin-top:12px;">
            <button class="primary-btn" data-action="play-playlist-all" data-val="order">${icons.play(15)} Putar Semua</button>
            <button class="secondary-btn" data-action="play-playlist-all" data-val="shuffle">${icons.shuffle(15)} Acak</button>
            <button class="secondary-btn" data-action="delete-playlist" data-id="${esc(pl.id)}" style="color:var(--danger);">${icons.trash(14)} Hapus</button>
          </div>
        </div>
      </div>

      ${
        pl.tracks.length === 0
          ? `<div class="empty-state">Playlist masih kosong.</div>`
          : `<div class="track-list">
              ${pl.tracks
                .map((t, idx) =>
                  this.renderTrackRow(t, { playlistIndex: idx, removableFromPlaylist: true }),
                )
                .join('')}
            </div>`
      }
    `;
  }

  private renderLyricsBlock(fullscreen = false): string {
    const cur = this.syncState.currentTrack;
    if (!cur) {
      return `<div class="empty-state">Belum ada lagu yang diputar.</div>`;
    }
    const offsetMs = this.getLyricOffsetMs(cur.id);
    const offsetSecStr =
      offsetMs === 0 ? 'Sinkron' : `${offsetMs > 0 ? '+' : ''}${(offsetMs / 1000).toFixed(1)}d`;
    const headerHtml = `
      <div class="lyrics-track-head">
        <div class="lyrics-track-title">${esc(cur.title)}</div>
        <div class="lyrics-track-artist">${esc(cur.artist)}</div>
        ${
          this.lyricLines.length > 0
            ? `<div class="lyric-sync-bar">
                <button class="lyric-sync-btn" data-action="lyric-offset" data-val="-500" title="Mundurkan lirik 0.5 detik">−0.5d</button>
                <button class="lyric-sync-btn ${offsetMs !== 0 ? 'adjusted' : ''}" data-action="lyric-offset" data-val="reset" title="Reset sinkronisasi">${offsetSecStr}</button>
                <button class="lyric-sync-btn" data-action="lyric-offset" data-val="500" title="Majukan lirik 0.5 detik">+0.5d</button>
              </div>`
            : ''
        }
      </div>
    `;
    if (this.lyricLines.length > 0) {
      const cls = fullscreen ? 'fs-lyric-line' : 'lyric-line';
      const linesHtml = this.lyricLines
        .map((line, idx) => {
          const dist = this.activeLyricIdx >= 0 ? Math.abs(idx - this.activeLyricIdx) : 99;
          const isAct = idx === this.activeLyricIdx;
          const depthCls = isAct ? 'active' : dist === 1 ? 'near' : 'far';
          const pastCls = this.activeLyricIdx >= 0 && idx < this.activeLyricIdx ? 'past' : '';
          const wordsHtml = line.words
            .map((w, wi) => {
              const wState = isAct
                ? wi === this.activeWordIdx
                  ? 'word-active'
                  : wi < this.activeWordIdx
                    ? 'word-sung'
                    : 'word-upcoming'
                : '';
              return `<span class="lrc-word ${wState}" data-word-idx="${wi}">${esc(w.text)}</span>`;
            })
            .join(' ');
          return `<div class="${cls} ${depthCls} ${pastCls}" data-lyric-idx="${idx}" data-action="seek-lyric" data-val="${line.timeMs}">${wordsHtml}</div>`;
        })
        .join('');
      return `${headerHtml}<div class="lyrics-scroll-stage ${fullscreen ? 'is-fullscreen' : ''}">${linesHtml}</div>`;
    }
    if (this.plainLyrics) {
      return `${headerHtml}<div class="lyrics-scroll-stage ${fullscreen ? 'is-fullscreen' : ''}"><pre class="plain-lyrics-text">${esc(this.plainLyrics)}</pre></div>`;
    }
    return `${headerHtml}<div class="empty-state" style="border:none;padding:24px 8px;">Lirik tidak tersedia.</div>`;
  }

  private renderEqAndTimerBlock(): string {
    const bands =
      this.syncState.eq.bandsDb.length === 10 ? this.syncState.eq.bandsDb : EQ_PRESETS.Flat;
    const sleepOptions: { val: string; label: string }[] = [
      { val: '0', label: 'Off' },
      { val: '15', label: '15m' },
      { val: '30', label: '30m' },
      { val: '45', label: '45m' },
      { val: '60', label: '60m' },
      { val: 'end_of_track', label: 'Akhir Lagu' },
    ];
    const activeQuality =
      this.settings.preferredQuality === 'high' || this.settings.preferredQuality === 'standard'
        ? this.settings.preferredQuality
        : 'max';
    return `
      <canvas class="spectrum-canvas" width="280" height="76"></canvas>

      <div>
        <div class="section-head" style="margin-bottom:8px;">
          <span style="font-size:12px;font-weight:700;color:var(--text-secondary);">Kualitas Audio</span>
          <span style="font-size:11px;color:var(--accent);font-weight:700;">${esc(AUDIO_QUALITY_OPTIONS.find((o) => o.id === activeQuality)?.label ?? 'Maksimal')}</span>
        </div>
        <div class="chip-row" style="margin-bottom:6px;">
          ${AUDIO_QUALITY_OPTIONS.map(
            (opt) =>
              `<button class="chip ${activeQuality === opt.id ? 'active' : ''}" data-action="set-audio-quality" data-val="${opt.id}" title="${esc(opt.desc)}" style="height:28px;font-size:11px;padding:0 10px;">${esc(opt.label)}</button>`,
          ).join('')}
        </div>
        <div style="font-size:11px;color:var(--text-muted);margin-bottom:10px;">${esc(AUDIO_QUALITY_OPTIONS.find((o) => o.id === activeQuality)?.desc ?? '')}</div>
      </div>

      <div>
        <div class="section-head" style="margin-bottom:8px;">
          <span style="font-size:12px;font-weight:700;color:var(--text-secondary);">Equalizer 10-Band</span>
          <span style="font-size:11px;color:var(--accent);font-weight:700;">${esc(this.syncState.eq.presetName)}</span>
        </div>
        <div class="chip-row" style="margin-bottom:10px;">
          ${Object.keys(EQ_PRESETS)
            .map(
              (name) =>
                `<button class="chip ${this.syncState.eq.presetName === name ? 'active' : ''}" data-action="eq-preset" data-val="${esc(name)}" style="height:26px;font-size:11px;padding:0 9px;">${esc(name)}</button>`,
            )
            .join('')}
        </div>
        <div class="eq-grid">
          ${EQ_BAND_FREQS.map((freq, idx) => {
            const db = bands[idx] ?? 0;
            const lbl = freq >= 1000 ? `${freq / 1000}k` : `${freq}`;
            return `
              <div class="eq-band">
                <span class="eq-val">${db > 0 ? '+' : ''}${db.toFixed(0)}dB</span>
                <input type="range" min="-12" max="12" step="0.5" value="${db}" data-eq-band="${idx}" />
                <label>${lbl}</label>
              </div>
            `;
          }).join('')}
        </div>
      </div>

      <div>
        <div class="section-head" style="margin-bottom:8px;">
          <span style="font-size:12px;font-weight:700;color:var(--text-secondary);">Sleep Timer</span>
          <span style="font-family:var(--font-mono);font-size:11px;color:var(--accent);">${this.formatSleepRemaining() || 'Nonaktif'}</span>
        </div>
        <div class="chip-row" style="margin-bottom:6px;">
          ${sleepOptions
            .map((opt) => {
              const isAct =
                (opt.val === '0' && this.sleepTimerMode === 'off') ||
                (opt.val === 'end_of_track' && this.sleepTimerMode === 'end_of_track');
              return `<button class="chip ${isAct ? 'active' : ''}" data-action="sleep-timer" data-val="${opt.val}" style="height:28px;font-size:11px;padding:0 10px;">${opt.label}</button>`;
            })
            .join('')}
        </div>
      </div>

      <button class="toggle-row" data-action="toggle-crossfade">
        <span>Crossfade Halus (1.2 dtk)</span>
        <span class="badge ${this.crossfadeEnabled ? 'ok' : ''}">${this.crossfadeEnabled ? 'ON' : 'OFF'}</span>
      </button>

      <button class="toggle-row" data-action="toggle-autoplay">
        <span>Auto-Play Lagu Serupa</span>
        <span class="badge ${this.autoPlayEnabled ? 'ok' : ''}">${this.autoPlayEnabled ? 'ON' : 'OFF'}</span>
      </button>
    `;
  }

  private renderAutoPlayPreviewBlock(): string {
    if (!this.autoPlayEnabled || this.autoPlayQueue.length === 0) return '';
    return `
      <div style="margin-top:12px;">
        <div class="section-head" style="margin-bottom:8px;">
          <span style="font-size:12px;font-weight:700;color:var(--text-secondary);">Berikutnya (Otomatis)</span>
        </div>
        <div class="track-list">
          ${this.autoPlayQueue
            .slice(0, 4)
            .map(
              (q) => `
            <div class="track-row" style="grid-template-columns:36px minmax(0,1fr);padding:6px;" data-action="play-track" data-id="${esc(q.id)}">
              <div class="track-thumb" style="width:36px;height:36px;">${this.renderArt(q.artworkUrl, icons.music(15))}</div>
              <div class="track-info">
                <div class="track-title" style="font-size:12.5px;">${esc(q.title)}</div>
                <div class="track-sub" style="font-size:11px;">${esc(q.artist)}</div>
              </div>
            </div>
          `,
            )
            .join('')}
        </div>
      </div>
    `;
  }

  private renderRightPanel(animatePanel: boolean): string {
    const cur = this.syncState.currentTrack;
    const isYt = cur?.source === 'youtube';
    return `
      <aside class="right-panel">
        <div class="segmented-tabs">
          <button class="seg-tab ${this.rightTab === 'upnext' ? 'active' : ''}" data-action="right-tab" data-val="upnext">Berikutnya</button>
          <button class="seg-tab ${this.rightTab === 'lyrics' ? 'active' : ''}" data-action="right-tab" data-val="lyrics">Lirik</button>
          <button class="seg-tab ${this.rightTab === 'eq' ? 'active' : ''}" data-action="right-tab" data-val="eq">EQ & Timer</button>
        </div>

        <div class="right-body ${animatePanel ? 'anim-panel' : ''}">
          ${
            this.rightTab === 'upnext'
              ? `
                <div class="now-card">
                  ${
                    cur
                      ? `
                        ${
                          isYt
                            ? `<div id="yt-slot-desktop" class="yt-slot-box"></div>`
                            : `<div class="now-art-large">${this.renderArt(cur.artworkUrl, icons.music(32))}</div>`
                        }
                        <div>
                          <div style="font-size:15px;font-weight:700;line-height:1.25;">${esc(cur.title)}</div>
                          <div class="card-meta" style="margin-top:3px;">${esc(cur.artist)}</div>
                        </div>
                        <div style="display:flex;gap:6px;flex-wrap:wrap;">
                          <button class="mini-action-btn" data-action="download-track" data-id="${esc(cur.id)}">${icons.download(13)} ${
                            this.offlineIds.has(cur.id)
                              ? 'Tersimpan'
                              : cur.canDownload
                                ? 'Unduh'
                                : 'Cari Unduhan'
                          }</button>
                          <button class="mini-action-btn" data-action="open-playlist-picker" data-id="${esc(cur.id)}">${icons.listPlus(13)} Playlist</button>
                        </div>
                      `
                      : `<div class="empty-state" style="padding:18px 10px;">Belum ada lagu yang diputar.</div>`
                  }
                </div>

                <div>
                  <div class="section-head" style="margin-bottom:8px;">
                    <span style="font-size:12px;font-weight:700;color:var(--text-secondary);">Antrean (${this.syncState.queue.length})</span>
                    ${
                      this.syncState.queue.length > 0
                        ? `<button class="text-link-btn" data-action="clear-queue">Bersihkan</button>`
                        : ''
                    }
                  </div>
                  ${
                    this.syncState.queue.length === 0
                      ? `<div class="empty-state" style="padding:14px 10px;">Antrean kosong.</div>`
                      : `<div class="track-list">
                          ${this.syncState.queue
                            .map(
                              (q, idx) => `
                            <div class="track-row" style="grid-template-columns:36px minmax(0,1fr) auto;padding:6px;">
                              <div class="track-thumb" style="width:36px;height:36px;" data-action="play-track" data-id="${esc(q.id)}">${this.renderArt(q.artworkUrl, icons.music(15))}</div>
                              <div class="track-info" data-action="play-track" data-id="${esc(q.id)}">
                                <div class="track-title" style="font-size:12.5px;">${esc(q.title)}</div>
                                <div class="track-sub" style="font-size:11px;">${esc(q.artist)}</div>
                              </div>
                              <button class="icon-btn" data-action="remove-queue" data-val="${idx}" title="Hapus dari antrean">${icons.close(14)}</button>
                            </div>
                          `,
                            )
                            .join('')}
                        </div>`
                  }
                  ${this.renderAutoPlayPreviewBlock()}
                </div>
              `
              : this.rightTab === 'lyrics'
                ? `
                  <div style="display:flex;justify-content:flex-end;">
                    <button class="mini-action-btn" data-action="open-modal" data-val="lyrics-fullscreen">${icons.expand(13)} Layar Penuh</button>
                  </div>
                  <div class="lyrics-list">${this.renderLyricsBlock(false)}</div>
                `
                : this.renderEqAndTimerBlock()
          }
        </div>
      </aside>
    `;
  }

  private renderDock(): string {
    const cur = this.syncState.currentTrack;
    const isFav = cur ? this.favoriteIds.has(cur.id) : false;
    const repeat = this.syncState.repeatMode ?? 'off';
    const dur = this.lastKnownDurationMs || cur?.durationMs || 0;
    const pos = Math.min(this.lastKnownPositionMs, dur || this.lastKnownPositionMs);
    const pct = dur > 0 ? Math.max(0, Math.min(100, (pos / dur) * 100)) : 0;

    return `
      <footer class="player-dock">
        <div class="dock-left">
          <div class="dock-art">${this.renderArt(cur?.artworkUrl, icons.music(20))}</div>
          <div class="dock-meta">
            <div class="track-title-line">
              ${cur && this.syncState.isPlaying ? this.renderEqBars() : ''}
              <div class="dock-title">${esc(cur?.title ?? 'Siap Memutar')}</div>
            </div>
            <div class="dock-artist">${cur ? esc(cur.artist) : 'Pilih lagu untuk diputar'}</div>
          </div>
          ${
            cur
              ? `
                <button class="icon-btn ${isFav ? 'heart-active' : ''}" data-action="toggle-fav" data-id="${esc(cur.id)}" title="Sukai">${icons.heart(17, isFav)}</button>
                <button class="icon-btn ${this.offlineIds.has(cur.id) ? 'active' : ''}" data-action="download-track" data-id="${esc(cur.id)}" title="${cur.canDownload ? 'Unduh Offline' : 'Cari Versi Unduhan'}">${this.offlineIds.has(cur.id) ? icons.check(17) : icons.download(17)}</button>
              `
              : ''
          }
        </div>

        <div class="dock-center">
          <div class="transport-row">
            <button class="icon-btn ${this.syncState.shuffle ? 'active' : ''}" data-action="toggle-shuffle" title="Shuffle">${icons.shuffle(16)}</button>
            <button class="icon-btn" data-action="prev-track" title="Sebelumnya (Shift+P)">${icons.prev(17)}</button>
            <button class="play-circle" data-action="toggle-play" title="Putar / Jeda (Space)">${this.syncState.isPlaying ? icons.pause(18) : icons.play(18)}</button>
            <button class="icon-btn" data-action="next-track" title="Berikutnya (Shift+N)">${icons.next(17)}</button>
            <button class="icon-btn ${repeat !== 'off' ? 'active' : ''}" data-action="cycle-repeat" title="Repeat: ${repeat}">${repeat === 'one' ? icons.repeatOne(16) : icons.repeat(16)}</button>
          </div>
          <div class="seek-row">
            <span class="time-label" data-live-pos>${formatDuration(pos)}</span>
            <input type="range" class="range-slider" style="--seek-pct:${pct.toFixed(2)}%;" min="0" max="${dur || 100}" value="${pos}" data-live-seek ${!cur || cur.isLive ? 'disabled' : ''} />
            <span class="time-label end" data-live-dur>${cur?.isLive ? 'LIVE' : formatDuration(dur || null)}</span>
          </div>
        </div>

        <div class="dock-right">
          <button class="icon-btn ${this.modal === 'lyrics-fullscreen' ? 'active' : ''}" data-action="open-modal" data-val="lyrics-fullscreen" title="Lirik Layar Penuh (L)">${icons.lyrics(17)}</button>
          <button class="icon-btn ${this.rightTab === 'eq' ? 'active' : ''}" data-action="right-tab" data-val="eq" title="EQ & Sleep Timer">${icons.sliders(17)}</button>
          <div class="volume-wrap">
            <button class="icon-btn" data-action="toggle-mute" title="Mute (M)">${this.syncState.volume <= 0.01 ? icons.volumeMute(17) : icons.volume(17)}</button>
            <input type="range" class="range-slider" min="0" max="1" step="0.02" value="${this.syncState.volume}" data-vol-slider />
          </div>
        </div>
      </footer>
    `;
  }

  private renderMobileBars(animateMini: boolean, animateFullPlayer: boolean): string {
    const cur = this.syncState.currentTrack;
    const isFav = cur ? this.favoriteIds.has(cur.id) : false;
    const repeat = this.syncState.repeatMode ?? 'off';
    const dur = this.lastKnownDurationMs || cur?.durationMs || 0;
    const pos = Math.min(this.lastKnownPositionMs, dur || this.lastKnownPositionMs);
    const pct = dur > 0 ? Math.max(0, Math.min(100, (pos / dur) * 100)) : 0;
    const otherDevice = this.syncState.devices.find((d) => d.id !== this.syncClient.deviceId);
    const isMyOutput =
      !this.syncState.activeOutputDeviceId ||
      this.syncState.activeOutputDeviceId === this.syncClient.deviceId;

    return `
      ${
        cur && !this.mobilePlayerOpen
          ? `<div class="mobile-mini-player ${animateMini ? 'anim-enter-mini' : ''}">
              <div class="dock-art" style="width:44px;height:44px;" data-action="open-mobile-player">${this.renderArt(cur.artworkUrl, icons.music(18))}</div>
              <div class="dock-meta" data-action="open-mobile-player">
                <div class="track-title-line">
                  ${this.syncState.isPlaying ? this.renderEqBars() : ''}
                  <div class="dock-title" style="font-size:13px;">${esc(cur.title)}</div>
                </div>
                <div class="dock-artist" style="font-size:11.5px;">${esc(cur.artist)}</div>
              </div>
              <button class="icon-btn ${isFav ? 'heart-active' : ''}" data-action="toggle-fav" data-id="${esc(cur.id)}">${icons.heart(18, isFav)}</button>
              <button class="icon-btn" data-action="toggle-play" style="color:var(--accent);">${this.syncState.isPlaying ? icons.pause(21) : icons.play(21)}</button>
            </div>`
          : ''
      }

      <nav class="mobile-bottom-nav">
        <button class="mobile-nav-btn ${this.view === 'home' || this.view === 'catalog' ? 'active' : ''}" data-action="nav" data-val="home">
          ${icons.home(20)}<span>Home</span>
        </button>
        <button class="mobile-nav-btn ${this.view === 'search' ? 'active' : ''}" data-action="nav" data-val="search">
          ${icons.search(20)}<span>Cari</span>
        </button>
        <button class="mobile-nav-btn ${this.view === 'library' || this.view === 'playlist-detail' || this.view === 'downloads' || this.view === 'favorites' ? 'active' : ''}" data-action="nav" data-val="library">
          ${icons.library(20)}<span>Pustaka</span>
        </button>
        <button class="mobile-nav-btn ${this.view === 'recent' ? 'active' : ''}" data-action="nav" data-val="recent">
          ${icons.clock(20)}<span>Riwayat</span>
        </button>
      </nav>

      ${
        this.mobilePlayerOpen && cur
          ? (() => {
              const isYt = cur.source === 'youtube';
              return `<div class="mobile-full-player ${animateFullPlayer ? 'anim-enter-player' : ''}">
              <div class="mobile-fp-header">
                <button class="icon-btn" data-action="close-mobile-player" title="Tutup Player">${icons.chevronDown(22)}</button>
                <span style="font-size:11.5px;font-weight:700;letter-spacing:0.08em;color:var(--text-secondary);">SEDANG DIPUTAR</span>
                <button class="icon-btn" data-action="open-modal" data-val="pair" title="Perangkat">${icons.qr(18)}</button>
              </div>

              ${
                isYt
                  ? `<div id="yt-slot-mobile" class="yt-slot-box"></div>`
                  : `<div class="mobile-fp-art">${this.renderArt(cur.artworkUrl, icons.music(42))}</div>`
              }

              <div style="display:flex;align-items:center;justify-content:space-between;gap:10px;">
                <div style="min-width:0;flex:1;">
                  <div style="font-size:19px;font-weight:800;line-height:1.25;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;">${esc(cur.title)}</div>
                  <div style="display:flex;align-items:center;gap:7px;margin-top:4px;flex-wrap:wrap;">
                    <span style="font-size:13px;color:var(--text-secondary);">${esc(cur.artist)}</span>
                    <span class="badge ${this.offlineIds.has(cur.id) ? 'ok' : cur.source === 'archive_flac' ? 'gold' : ''}" style="font-size:10px;">${esc(getCategoryLabel(cur))}</span>
                  </div>
                </div>
                <button class="icon-btn ${isFav ? 'heart-active' : ''}" data-action="toggle-fav" data-id="${esc(cur.id)}">${icons.heart(21, isFav)}</button>
                <button class="icon-btn ${this.offlineIds.has(cur.id) ? 'active' : ''}" data-action="download-track" data-id="${esc(cur.id)}">${this.offlineIds.has(cur.id) ? icons.check(20) : icons.download(20)}</button>
                <button class="icon-btn" data-action="open-playlist-picker" data-id="${esc(cur.id)}">${icons.listPlus(20)}</button>
              </div>

              <div>
                <input type="range" class="range-slider" style="width:100%;--seek-pct:${pct.toFixed(2)}%;" min="0" max="${dur || 100}" value="${pos}" data-live-seek ${cur.isLive ? 'disabled' : ''} />
                <div style="display:flex;justify-content:space-between;margin-top:6px;">
                  <span class="time-label" data-live-pos>${formatDuration(pos)}</span>
                  <span class="time-label end" data-live-dur>${cur.isLive ? 'LIVE' : formatDuration(dur || null)}</span>
                </div>
              </div>

              <div class="transport-row" style="justify-content:space-between;padding:2px 10px;">
                <button class="icon-btn ${this.syncState.shuffle ? 'active' : ''}" data-action="toggle-shuffle">${icons.shuffle(19)}</button>
                <button class="icon-btn" data-action="prev-track">${icons.prev(24)}</button>
                <button class="play-circle lg" data-action="toggle-play">${this.syncState.isPlaying ? icons.pause(24) : icons.play(24)}</button>
                <button class="icon-btn" data-action="next-track">${icons.next(24)}</button>
                <button class="icon-btn ${repeat !== 'off' ? 'active' : ''}" data-action="cycle-repeat">${repeat === 'one' ? icons.repeatOne(19) : icons.repeat(19)}</button>
              </div>

              ${
                otherDevice
                  ? `<div class="handoff-bar">
                      <div style="display:flex;align-items:center;gap:8px;min-width:0;">
                        <span class="${this.connected ? 'dot-live' : 'dot-offline'}"></span>
                        <span style="white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${isMyOutput ? 'Diputar di HP ini' : `Diputar di ${esc(otherDevice.name)}`}</span>
                      </div>
                      <button class="mini-action-btn" data-action="handoff-device" data-id="${esc(isMyOutput ? otherDevice.id : this.syncClient.deviceId)}">${isMyOutput ? `Ke ${esc(otherDevice.name)}` : 'Ke HP Ini'}</button>
                    </div>`
                  : ''
              }

              <div class="segmented-tabs" style="padding:0;border:none;">
                <button class="seg-tab ${this.mobilePlayerSection === 'lyrics' ? 'active' : ''}" data-action="mobile-fp-sec" data-val="lyrics">Lirik</button>
                <button class="seg-tab ${this.mobilePlayerSection === 'upnext' ? 'active' : ''}" data-action="mobile-fp-sec" data-val="upnext">Berikutnya</button>
                <button class="seg-tab ${this.mobilePlayerSection === 'eq' ? 'active' : ''}" data-action="mobile-fp-sec" data-val="eq">EQ & Timer</button>
              </div>

              <div style="background:var(--surface-1);border:1px solid var(--border);border-radius:var(--radius-md);padding:14px;">
                ${
                  this.mobilePlayerSection === 'upnext'
                    ? `${
                        this.syncState.queue.length === 0
                          ? `<div class="empty-state" style="padding:12px;">Antrean kosong.</div>`
                          : `<div class="track-list">${this.syncState.queue.map((q) => this.renderTrackRow(q)).join('')}</div>`
                      }${this.renderAutoPlayPreviewBlock()}`
                    : this.mobilePlayerSection === 'eq'
                      ? this.renderEqAndTimerBlock()
                      : `<div class="lyrics-list">${this.renderLyricsBlock(false)}</div>`
                }
              </div>
            </div>`;
            })()
          : ''
      }
    `;
  }

  private renderTrackActionSheet(animateSheet: boolean): string {
    const tr = this.sheetTrack;
    if (!tr) return '';
    const isFav = this.favoriteIds.has(tr.id);
    const isOffline = this.offlineIds.has(tr.id);
    return `
      <div class="action-sheet-backdrop">
        <div class="action-sheet-card ${animateSheet ? 'anim-enter-sheet' : ''}">
          <div style="display:flex;align-items:center;gap:12px;padding-bottom:12px;border-bottom:1px solid var(--border);margin-bottom:4px;">
            <div class="dock-art" style="width:46px;height:46px;">${this.renderArt(tr.artworkUrl, icons.music(18))}</div>
            <div style="min-width:0;flex:1;">
              <div class="dock-title">${esc(tr.title)}</div>
              <div class="dock-artist">${esc(tr.artist)} · ${esc(getCategoryLabel(tr))}</div>
            </div>
            <button class="icon-btn" data-action="close-track-sheet">${icons.close(18)}</button>
          </div>
          <button class="sheet-btn" data-action="play-track" data-id="${esc(tr.id)}">${icons.play(18)} Putar Sekarang</button>
          <button class="sheet-btn" data-action="download-track" data-id="${esc(tr.id)}">${icons.download(18)} ${isOffline ? 'Sudah Tersimpan Offline' : tr.canDownload ? 'Unduh Offline HD' : 'Cari Versi Unduhan FLAC/Audius'}</button>
          <button class="sheet-btn" data-action="open-playlist-picker" data-id="${esc(tr.id)}">${icons.listPlus(18)} Tambah ke Playlist</button>
          <button class="sheet-btn" data-action="queue-track" data-id="${esc(tr.id)}">${icons.plus(18)} Tambah ke Antrean</button>
          <button class="sheet-btn" data-action="toggle-fav" data-id="${esc(tr.id)}" style="${isFav ? 'color:var(--rose);' : ''}">${icons.heart(18, isFav)} ${isFav ? 'Hapus dari Disukai' : 'Sukai Lagu'}</button>
          ${
            this.sheetContext.removableFromPlaylist
              ? `<button class="sheet-btn" data-action="remove-from-playlist" data-id="${esc(tr.id)}" style="color:var(--danger);">${icons.trash(18)} Hapus dari Playlist</button>`
              : ''
          }
          ${
            this.sheetContext.offlineRecord
              ? `<button class="sheet-btn" data-action="delete-download" data-id="${esc(tr.id)}" style="color:var(--danger);">${icons.trash(18)} Hapus File Offline</button>`
              : ''
          }
        </div>
      </div>
    `;
  }

  private renderModal(animateModal: boolean): string {
    if (this.modal === 'none') return '';

    if (this.modal === 'lyrics-fullscreen') {
      return `
        <div class="fullscreen-overlay ${animateModal ? 'anim-enter-modal' : ''}">
          <div style="display:flex;align-items:center;justify-content:flex-end;">
            <button class="secondary-btn" data-action="close-modal">${icons.close(16)} Tutup</button>
          </div>
          <div class="fs-lyrics-body">${this.renderLyricsBlock(true)}</div>
          <div style="max-width:760px;width:100%;margin:0 auto;display:flex;flex-direction:column;gap:10px;">
            <canvas class="spectrum-canvas" width="760" height="58"></canvas>
            <div style="display:flex;align-items:center;justify-content:center;gap:14px;">
              <button class="icon-btn" data-action="prev-track">${icons.prev(20)}</button>
              <button class="play-circle" data-action="toggle-play">${this.syncState.isPlaying ? icons.pause(20) : icons.play(20)}</button>
              <button class="icon-btn" data-action="next-track">${icons.next(20)}</button>
            </div>
          </div>
        </div>
      `;
    }

    if (this.modal === 'playlist-picker' && this.pickerTrack) {
      return `
        <div class="modal-backdrop">
          <div class="modal-card">
            <div class="modal-head">
              <div class="modal-title">Tambah ke Playlist</div>
              <button class="icon-btn" data-action="close-modal">${icons.close(18)}</button>
            </div>
            <div style="font-size:12.5px;color:var(--text-secondary);">${esc(this.pickerTrack.title)} — ${esc(this.pickerTrack.artist)}</div>
            <form id="create-playlist-form" style="display:flex;gap:8px;">
              <input class="text-input" name="plName" placeholder="Buat playlist baru & langsung tambah..." style="flex:1;" />
              <button type="submit" class="primary-btn">Buat</button>
            </form>
            <div style="display:flex;flex-direction:column;gap:4px;max-height:240px;overflow-y:auto;">
              ${
                this.playlists.length === 0
                  ? `<div class="empty-state" style="padding:14px;">Belum ada playlist. Ketik nama di atas untuk membuat.</div>`
                  : this.playlists
                      .map(
                        (pl) => `
                      <button class="pl-item-btn" data-action="add-to-playlist" data-id="${esc(pl.id)}" style="border:1px solid var(--border);">
                        <span class="pl-item-title">${esc(pl.name)}</span>
                        <span class="pl-item-count">${pl.trackCount} lagu</span>
                      </button>
                    `,
                      )
                      .join('')
              }
            </div>
          </div>
        </div>
      `;
    }

    if (this.modal === 'pair') {
      return `
        <div class="modal-backdrop">
          <div class="modal-card">
            <div class="modal-head">
              <div class="modal-title">Sinkron Desktop ↔ HP Android</div>
              <button class="icon-btn" data-action="close-modal">${icons.close(18)}</button>
            </div>
            ${
              this.pairInfo
                ? `
                  <div class="qr-box">${this.pairInfo.qrSvg}</div>
                  <div style="text-align:center;font-family:var(--font-mono);font-size:12.5px;color:var(--text);">${esc(this.pairInfo.connectUrl)}</div>
                `
                : `<div class="empty-state" style="padding:14px;">Memuat QR pairing...</div>`
            }
            <form id="pair-connect-form" style="display:flex;flex-direction:column;gap:10px;">
              <label class="field-label">
                URL Server Sinkronisasi (contoh: http://10.123.8.136:8787 atau http://127.0.0.1:8787 via USB ADB)
                <input class="text-input" name="pairUrl" value="${esc(this.syncClient.getServerOrigin())}" />
              </label>
              <button type="submit" class="primary-btn">Hubungkan Server</button>
            </form>
          </div>
        </div>
      `;
    }

    return `
      <div class="modal-backdrop">
        <div class="modal-card">
          <div class="modal-head">
            <div class="modal-title">Pengaturan ENWave</div>
            <button class="icon-btn" data-action="close-modal">${icons.close(18)}</button>
          </div>
          <form id="settings-form" style="display:flex;flex-direction:column;gap:12px;">
            <label class="field-label">
              Nama Perangkat Ini
              <input class="text-input" name="deviceName" value="${esc(this.settings.deviceName)}" />
            </label>
            <label class="field-label">
              Kualitas Audio Default
              <select class="text-input" name="preferredQuality">
                ${AUDIO_QUALITY_OPTIONS.map((opt) => {
                  const curQ =
                    this.settings.preferredQuality === 'high' ||
                    this.settings.preferredQuality === 'standard'
                      ? this.settings.preferredQuality
                      : 'max';
                  return `<option value="${opt.id}" ${curQ === opt.id ? 'selected' : ''}>${esc(opt.label)} — ${esc(opt.desc)}</option>`;
                }).join('')}
              </select>
            </label>
            <label class="field-label">
              YouTube Data API v3 Key (Resmi)
              <input class="text-input" type="password" name="youtubeApiKey" value="${esc(this.settings.youtubeApiKey)}" placeholder="AIza..." />
            </label>
            <label class="field-label">
              Server Sinkronisasi URL
              <input class="text-input" name="serverUrl" value="${esc(this.syncClient.getServerOrigin())}" />
            </label>
            <div style="font-size:11.5px;color:var(--text-muted);line-height:1.5;">
              Shortcut Desktop: <code>Space</code> Play/Pause · <code>Ctrl+K</code> Cari · <code>←/→</code> Seek ±5s · <code>Shift+N/P</code> Next/Prev · <code>L</code> Lirik · <code>M</code> Mute.
            </div>
            <button type="submit" class="primary-btn">Simpan Pengaturan</button>
          </form>
        </div>
      </div>
    `;
  }

  private render(): void {
    const activeInputId = document.activeElement?.id;
    const scrollMain = document.getElementById('main-scroll-area')?.scrollTop ?? 0;
    const scrollPlayer = document.querySelector<HTMLElement>('.mobile-full-player')?.scrollTop ?? 0;

    const currentViewKey = `${this.view}:${this.librarySubTab}:${this.activePlaylistDetail?.id ?? ''}:${this.activeCatalogSlug}`;
    const shouldAnimateView = currentViewKey !== this.lastAnimatedViewKey;
    const viewAnimClass = shouldAnimateView
      ? this.navDirection === 'back'
        ? 'anim-view-back'
        : 'anim-view-forward'
      : '';
    this.lastAnimatedViewKey = currentViewKey;
    this.navDirection = 'none';

    const shouldAnimateRight = this.rightTab !== this.lastAnimatedRightTab;
    this.lastAnimatedRightTab = this.rightTab;

    const miniVisibleNow = Boolean(this.syncState.currentTrack && !this.mobilePlayerOpen);
    const animateMini = miniVisibleNow && !this.wasMiniPlayerVisible;
    this.wasMiniPlayerVisible = miniVisibleNow;

    const animateFullPlayer = this.mobilePlayerOpen && !this.wasMobilePlayerOpen;
    this.wasMobilePlayerOpen = this.mobilePlayerOpen;

    const animateModal = this.modal !== 'none' && this.modal !== this.wasModalType;
    this.wasModalType = this.modal;

    const sheetOpenNow = this.sheetTrack !== null;
    const animateSheet = sheetOpenNow && !this.wasSheetOpen;
    this.wasSheetOpen = sheetOpenNow;

    const mainHtml =
      this.view === 'home'
        ? this.renderHomeView()
        : this.view === 'catalog'
          ? this.renderCatalogView()
          : this.view === 'favorites'
            ? this.renderFavoritesSection(true)
            : this.view === 'search'
              ? this.renderSearchView()
              : this.view === 'recent'
                ? this.renderRecentSection(true)
                : this.view === 'downloads'
                  ? this.renderDownloadsSection(true)
                  : this.view === 'playlist-detail'
                    ? this.renderPlaylistDetailView()
                    : this.renderLibraryView();

    const tintClass =
      this.view === 'home' || this.view === 'catalog'
        ? 'tint-home'
        : this.view === 'search'
          ? 'tint-search'
          : this.view === 'recent' || this.view === 'favorites'
            ? 'tint-recent'
            : this.view === 'downloads'
              ? 'tint-downloads'
              : 'tint-library';

    const sleepLabel = this.formatSleepRemaining();

    this.root.innerHTML = `
      <div class="app-shell">
        <div class="workspace">
          <aside class="sidebar">
            <div class="brand-row">
              <div class="brand-mark">EN</div>
              <div class="brand-name">ENWave</div>
            </div>

            <nav class="nav-group">
              <button class="nav-btn ${this.view === 'home' || this.view === 'catalog' ? 'active' : ''}" data-action="nav" data-val="home">${icons.home(18)}<span>Beranda</span></button>
              <button class="nav-btn ${this.view === 'search' ? 'active' : ''}" data-action="nav" data-val="search">${icons.search(18)}<span>Cari</span></button>
              <button class="nav-btn ${this.view === 'library' ? 'active' : ''}" data-action="nav" data-val="library">${icons.library(18)}<span>Pustaka</span></button>
              <button class="nav-btn ${this.view === 'favorites' ? 'active' : ''}" data-action="nav" data-val="favorites">${icons.heart(17, this.view === 'favorites')}<span>Lagu Disukai</span><span class="nav-count">${this.favorites.length}</span></button>
              <button class="nav-btn ${this.view === 'recent' ? 'active' : ''}" data-action="nav" data-val="recent">${icons.clock(18)}<span>Terakhir Diputar</span><span class="nav-count">${this.historyEntries.length}</span></button>
              <button class="nav-btn ${this.view === 'downloads' ? 'active' : ''}" data-action="nav" data-val="downloads">${icons.download(17)}<span>Unduhan Offline</span><span class="nav-count">${this.offlineTracks.length}</span></button>
            </nav>

            <div class="sidebar-divider"></div>
            <div class="sidebar-section-head">
              <span>Playlist</span>
              <button class="icon-btn" data-action="prompt-create-playlist" title="Buat Playlist Baru">${icons.plus(15)}</button>
            </div>

            <div class="sidebar-playlists">
              ${
                this.playlists.length === 0
                  ? `<div style="padding:8px 10px;font-size:12px;color:var(--text-muted);">Belum ada playlist</div>`
                  : this.playlists
                      .map(
                        (pl) => `
                      <button class="pl-item-btn ${this.view === 'playlist-detail' && this.activePlaylistDetail?.id === pl.id ? 'active' : ''}" data-action="open-playlist" data-id="${esc(pl.id)}">
                        <span class="pl-item-title">${esc(pl.name)}</span>
                        <span class="pl-item-count">${pl.trackCount}</span>
                      </button>
                    `,
                      )
                      .join('')
              }
            </div>

            <div class="device-box">
              <div class="device-box-head">
                <span>Perangkat (${this.syncState.devices.length})</span>
                <button class="text-link-btn" data-action="open-modal" data-val="pair" style="font-size:10.5px;">Hubungkan</button>
              </div>
              ${
                this.syncState.devices.length === 0
                  ? `<div style="font-size:11.5px;color:var(--text-muted);">${this.connected ? 'Terhubung' : 'Menghubungkan...'}</div>`
                  : this.syncState.devices
                      .map((dev) => {
                        const isOut = this.syncState.activeOutputDeviceId === dev.id;
                        return `
                          <button class="device-row ${isOut ? 'active' : ''}" data-action="handoff-device" data-id="${esc(dev.id)}">
                            <span class="${isOut ? 'dot-live' : 'dot-offline'}"></span>
                            ${dev.kind === 'mobile' ? icons.phone(14) : icons.laptop(14)}
                            <span style="white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${esc(dev.name)}</span>
                            ${isOut ? '<span class="device-tag">AKTIF</span>' : ''}
                          </button>
                        `;
                      })
                      .join('')
              }
            </div>
          </aside>

          <main class="main-col">
            <header class="topbar">
              <div class="mobile-brand-inline">
                <div class="brand-mark" style="width:26px;height:26px;font-size:11.5px;">EN</div>
                <span class="brand-name" style="font-size:15.5px;">ENWave</span>
              </div>

              <form id="global-search-form" class="search-form desktop-only-search">
                ${icons.search(16)}
                <input id="global-search-input" class="search-input" value="${esc(this.searchQuery)}" placeholder="Cari lagu atau artis..." autocomplete="off" />
                <button type="submit" class="search-submit">Cari</button>
              </form>

              <div class="topbar-actions">
                ${
                  sleepLabel
                    ? `<button class="pill-btn accent" data-action="right-tab" data-val="eq">${icons.timer(14)}<span id="sleep-pill-label">${sleepLabel}</span></button>`
                    : ''
                }
                <button class="pill-btn" data-action="open-modal" data-val="pair" title="Perangkat terhubung">
                  <span class="${this.connected ? 'dot-live' : 'dot-offline'}"></span>
                  <span>${this.syncState.devices.length > 1 ? `${this.syncState.devices.length} Perangkat` : 'Perangkat'}</span>
                </button>
                <button class="icon-btn" data-action="open-modal" data-val="settings" title="Pengaturan">${icons.settings(18)}</button>
              </div>
            </header>

            <div id="main-scroll-area" class="scroll-content ${tintClass}">
              <div class="${viewAnimClass}">
                ${mainHtml}
              </div>
            </div>
          </main>

          ${this.renderRightPanel(shouldAnimateRight)}
        </div>

        ${this.renderDock()}
      </div>

      ${this.renderMobileBars(animateMini, animateFullPlayer)}
      ${this.renderTrackActionSheet(animateSheet)}
      ${this.renderModal(animateModal)}
    `;

    document.body.classList.toggle('modal-open', this.modal !== 'none' || this.sheetTrack !== null);

    const cur = this.syncState.currentTrack;
    const isMobileViewport = window.matchMedia('(max-width: 900px)').matches;
    const slotSelector =
      isMobileViewport && this.mobilePlayerOpen ? '#yt-slot-mobile' : '#yt-slot-desktop';
    this.player.syncYoutubeSlot(slotSelector, cur);

    const scroller = document.getElementById('main-scroll-area');
    if (scroller && !shouldAnimateView && scrollMain > 0) {
      scroller.scrollTop = scrollMain;
    }
    const fpScroller = document.querySelector<HTMLElement>('.mobile-full-player');
    if (fpScroller && !animateFullPlayer && scrollPlayer > 0) {
      fpScroller.scrollTop = scrollPlayer;
    }

    if (activeInputId === 'global-search-input' || activeInputId === 'search-page-input') {
      const inp = document.getElementById(activeInputId) as HTMLInputElement | null;
      if (inp) {
        inp.focus();
        inp.setSelectionRange(inp.value.length, inp.value.length);
      }
    }
  }
}

const mount = document.getElementById('app');
if (mount) {
  new EnwaveApp(mount);
}
