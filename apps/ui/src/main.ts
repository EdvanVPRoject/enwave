import './styles.css';
import { ListeningTracker, type EndReason } from './utils/listening.ts';
import type { StreamInfo } from './services/syncClient.ts';
import { WebAudioPlayerEngine } from './audio/playerEngine.ts';
import {
  playbackQuality,
  clampCrossfadeSec,
  formatDeviceOutputReadout,
  formatStreamSpecReadout,
  type InspectedAudioFormat,
  normalizeOutputPresetKey,
  planCrossfadeTransition,
} from './utils/audioProcessing.ts';
import type { RecallSummary, RecallWindow } from './utils/recallLogic.ts';
import { renderRecallViewHtml } from './views/recallView.ts';
import { renderHomeViewHtml } from './views/homeView.ts';
import {
  BoundedLruCache,
  validateLibraryBackupJson,
} from './utils/libraryBackup.ts';
import { filterOfflineLibraryTracks } from './controllers/playbackQueueController.ts';
import { SyncClient, type RankedRecommendationItem } from './services/syncClient.ts';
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
  RecommendationMode,
  SyncState,
  TrackItem,
} from './types.ts';
import {
  canAppendAutoPlayForState,
  cycleRepeatMode,
  cycleShuffleMode,
  EQ_BAND_FREQS,
  EQ_PRESETS,
  findActiveLyricIndex,
  formatBytes,
  formatDuration,
  formatRelativeTime,
  getActiveWordIndex,
  getHonestAudioLabel,
  getTransitionDurationMs,
  interpolatePositionMs,
  isFlowAvailableForEntries,
  isLongMixTrack,
  isPreviewTrack,
  isRemixTrack,
  normalizeNowPlayingMode,
  parseLrcLyrics,
  prepareRestoredDesktopSession,
  resolvePlaybackUrl,
  resolveLyricsDisplayState,
  sanitizeTrackDisplaySafe,
  separatePlayableSearchTracks,
  SessionSaveThrottler,
  shouldCollapseRightPanelInitially,
  shuffleModeLabel,
  type AlgorithmicSessionKind,
  type NowPlayingMode,
  type SavedDesktopSession,
  type SessionSaveReason,
} from './utils/syncLogic.ts';

type MainView =
  | 'home'
  | 'search'
  | 'library'
  | 'recent'
  | 'downloads'
  | 'favorites'
  | 'playlist-detail'
  | 'catalog'
  | 'recall';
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
const STORAGE_CROSSFADE_SEC = 'enwave_crossfade_sec';
const STORAGE_EQ_BY_OUTPUT = 'enwave_eq_by_output_v1';
const STORAGE_NORMALIZE = 'enwave_volume_normalize';
const STORAGE_AUTOPLAY = 'enwave_autoplay';
const STORAGE_REC_MODE = 'enwave_rec_mode';
const STORAGE_RIGHT_COLLAPSED = 'enwave_right_collapsed';
const STORAGE_ONBOARDING_DISMISSED = 'enwave_onboarding_dismissed';
const STORAGE_ONBOARDING_ARTISTS = 'enwave_onboarding_artists';
const STORAGE_RECENT_SEARCHES = 'enwave_recent_searches';
const STORAGE_LYRIC_OFFSETS = 'enwave_lyric_offsets';
const STORAGE_SAVED_SESSION = 'enwave_saved_session_v1';
const STORAGE_NOW_PLAYING_MODE = 'enwave_now_playing_mode';

function loadSavedRecommendationMode(): RecommendationMode {
  const v = localStorage.getItem(STORAGE_REC_MODE);
  if (v === 'similar' || v === 'balanced' || v === 'explore') return v;
  return 'balanced';
}

function loadOnboardingArtists(): string[] {
  try {
    const raw = localStorage.getItem(STORAGE_ONBOARDING_ARTISTS);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.filter((x): x is string => typeof x === 'string') : [];
  } catch {
    return [];
  }
}

const AUDIO_QUALITY_OPTIONS: { id: 'max' | 'high' | 'standard'; label: string; desc: string }[] = [
  { id: 'max', label: 'Maksimal', desc: 'Prioritas FLAC Lossless & mutu tertinggi' },
  { id: 'high', label: 'Tinggi', desc: 'Streaming cepat & jernih' },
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
  return sanitizeTrackDisplaySafe(track);
}

function getCategoryLabel(track: TrackItem, isOffline = false): string {
  return getHonestAudioLabel(track, isOffline);
}

function isRemixOrMix(track: TrackItem): boolean {
  return isRemixTrack(track) || isLongMixTrack(track);
}

function isLongMix(track: TrackItem): boolean {
  return isLongMixTrack(track);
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

  // Search State (Progressive: instant local hits + abortable network fetch)
  private searchQuery = '';
  private searchResults: TrackItem[] = [];
  private searchFilter: SearchFilter = 'all';
  private searchLoading = false;
  private searchError = '';
  private searchGeneration = 0;
  private searchAbortController: AbortController | null = null;
  private recentSearches: string[] = loadRecentSearches();

  // Catalog & Smart Auto-Play Caches (B6 bounded LRU temporary cache, never touches offline downloads)
  private catalogCache = new BoundedLruCache<CatalogDetail>(24);
  private activeCatalogSlug = '';
  private activeCatalogDetail: CatalogDetail | null = null;
  private catalogLoading = false;
  private autoPlayQueue: TrackItem[] = [];
  private autoPlayReasons = new Map<string, string>();
  private autoPlaySeedTrackId: string | null = null;
  private autoPlayGeneration = 0;
  private recommendationMode: RecommendationMode = loadSavedRecommendationMode();
  private rightPanelCollapsed = shouldCollapseRightPanelInitially(
    localStorage.getItem(STORAGE_RIGHT_COLLAPSED),
    false,
    0,
  );
  private onboardingDismissed = localStorage.getItem(STORAGE_ONBOARDING_DISMISSED) === 'true';
  private onboardingExpanded = false;
  private onboardingArtists: string[] = loadOnboardingArtists();
  private onboardingDraft = new Set<string>(this.onboardingArtists);
  private homeForYouCandidates: TrackItem[] = [];
  private homeDiscoverCandidates: TrackItem[] = [];
  private lastClearedManualTracks: TrackItem[] = [];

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
  private wasModalType: 'none' | 'settings' | 'pair' | 'playlist-picker' | 'lyrics-fullscreen' | 'focus-player' = 'none';
  private wasSheetOpen = false;
  private mobilePlayerSection: 'lyrics' | 'upnext' | 'eq' = 'lyrics';
  private nowPlayingMode: NowPlayingMode = normalizeNowPlayingMode(
    localStorage.getItem(STORAGE_NOW_PLAYING_MODE),
  );

  // Modals & Action Sheet
  private modal: 'none' | 'settings' | 'pair' | 'playlist-picker' | 'lyrics-fullscreen' | 'focus-player' = 'none';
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
  private lyricsLoading = false;
  private lyricsManualScroll = false;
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

  // Features: Crossfade (0–12s, default 0s = gapless), Volume Normalization, Auto-Play, Sleep Timer
  private crossfadeSec = (() => {
    const raw = localStorage.getItem(STORAGE_CROSSFADE_SEC);
    if (raw !== null) return clampCrossfadeSec(Number(raw));
    return localStorage.getItem(STORAGE_CROSSFADE) === 'true' ? 3 : 0;
  })();
  private volumeNormalizationEnabled = localStorage.getItem(STORAGE_NORMALIZE) === 'true';
  private readonly listening = new ListeningTracker();
  private nextEndReason: EndReason = 'replaced';
  private committedDeckId: string | null = null;
  private streamInfo: StreamInfo | null = null;
  private mediaDurationMs: number | null = null;
  private handoffProbe: { id: string; cancel: () => void } | null = null;
  private inspectedTrackFormat: InspectedAudioFormat | null = null;
  private inspectedTrackId: string | null = null;
  private recallWindow: RecallWindow = 'days30';
  private recallSummary: RecallSummary | null = null;
  private recallLoading = false;
  private autoPlayEnabled = localStorage.getItem(STORAGE_AUTOPLAY) !== 'false';
  private sessionAutoPlayOverride = false;
  private activeSessionKind: AlgorithmicSessionKind = 'standard';
  private activeSessionSeedArtist = '';
  private candidatesExhausted = false;
  private sleepTimerMode: SleepTimerMode = 'off';
  private sleepTimerEndEpochMs = 0;
  private toastMessage = '';
  private toastAction: { label: string; handler: () => void } | null = null;
  private toastTimer: number | null = null;
  private lastSyncedTrackId: string | null = null;
  private lastSentQueueSignature = '';
  private sessionThrottler = new SessionSaveThrottler(10_000);
  private restoredSessionWarning: string | null = null;

  constructor(root: HTMLElement) {
    this.root = root;

    this.syncClient = new SyncClient({
      onState: (state) => this.handleStateSync(state),
      onStreamInfo: (info) => {
        if (info.trackId !== this.syncState.currentTrack?.id || !this.wasMyOutput || this.offlineIds.has(info.trackId)) return;
        this.streamInfo = info;
        this.render();
      },
      onDownloadProgress: (ev) => this.handleDownloadProgress(ev),
      onConnectionChange: (ok) => {
        this.connected = ok;
        this.render();
      },
    });

    this.player = new WebAudioPlayerEngine({
      onSeek: (position) => this.listening.reanchor(position, performance.now()),
      onTimeUpdate: (posMs, durMs) => {
        if (!this.wasMyOutput || !this.syncState.currentTrack) return;
        const mediaDuration = this.player.mediaDurationMs();
        if (mediaDuration && !this.mediaDurationMs) {
          this.mediaDurationMs = mediaDuration;
          if (this.streamInfo?.totalBytes) this.render();
        }
        if (this.syncState.isPlaying) this.listening.progress(posMs, durMs, performance.now());
        this.lastKnownPositionMs = posMs;
        if (durMs && durMs > 0) this.lastKnownDurationMs = durMs;
        this.updateLiveTimeDom();
        if (this.syncState.isPlaying) {
          this.persistSessionLocally('periodic');
        }
      },
      onEnded: () => void this.handleTrackEnded(),
      onError: (msg) => {
        this.finishListening('failed');
        this.showToast(msg);
      },
      onRemotePlayPause: (playing, posMs) => {
        this.syncClient.send({
          type: 'TOGGLE_PLAY',
          payload: { isPlaying: playing, positionMs: posMs },
        });
      },
      onRemoteNext: () => this.advanceTrack('skipped'),
      onRemotePrev: (posMs) => this.handlePrevTrack(posMs),
      onRemoteSeek: (posMs) => this.syncClient.send({ type: 'SEEK', payload: { positionMs: posMs } }),
      onNativeAutoSwitched: (dir) => {
        if (dir === 'next') this.advanceTrack('completed');
        else this.handlePrevTrack(0);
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
      getNextTrackForCrossfade: () => {
        if (this.syncState.repeatMode === 'one' || this.syncState.pendingHandoff) return null;
        const nextTrack =
          this.syncState.queue[0] ??
          (this.effectiveAutoPlay ? this.autoPlayQueue[0] : null) ??
          null;
        if (!nextTrack || nextTrack.source === 'youtube' || nextTrack.isLive) return null;
        const origin = this.syncClient.getServerOrigin().replace(/\/$/, '');
        const url = resolvePlaybackUrl(nextTrack, origin, this.offlineIds);
        return { track: nextTrack, url };
      },
      isSleepEndOfTrackActive: () => this.sleepTimerMode === 'end_of_track',
      onDualSourceCrossfadeCommitted: (nextTrack) => {
        // Strictly ONE queue transition without restarting the already-playing crossfaded deck
        this.finishListening('completed');
        this.committedDeckId = nextTrack.id;
        const positionMs = this.player.getCurrentPositionMs();
        if (this.syncState.queue[0]?.id === nextTrack.id) {
          this.syncClient.send({ type: 'CROSSFADE_NEXT', payload: { trackId: nextTrack.id, positionMs } });
        } else if (this.autoPlayQueue[0]?.id === nextTrack.id) {
          const track = this.autoPlayQueue.shift()!;
          this.syncClient.send({ type: 'PLAY_TRACK', payload: { track, positionMs, origin: 'autoplay', context: this.sessionContext() } });
        }
        this.render();
      },
    });
    this.player.setCrossfadeSec(this.crossfadeSec);
    this.player.setVolumeNormalizationEnabled(this.volumeNormalizationEnabled);

    this.bindGlobalEvents();
    this.startTimers();
    this.render();
    void this.bootstrap();
  }

  private async bootstrap(): Promise<void> {
    await this.refreshDownloads();
    this.hydrateLocalSavedSessionPaused();
    this.syncClient.connect();
    await Promise.all([
      this.refreshSettings(),
      this.refreshFavorites(),
      this.refreshPlaylists(),
      this.refreshHistory(),
      this.loadRadioStations(),
    ]);
    this.render();
    // Pre-warm primary catalogs independently & compute personalized home sections
    void Promise.all([
      this.prefetchCatalog('viral-id'),
      this.prefetchCatalog('indie-id'),
    ]).then(() => {
      void this.refreshPersonalizedHome();
    });
  }

  private hydrateLocalSavedSessionPaused(): void {
    if (this.syncState.currentTrack) return;
    try {
      const raw = localStorage.getItem(STORAGE_SAVED_SESSION);
      if (!raw) return;
      const parsed = JSON.parse(raw) as SavedDesktopSession;
      const normalized = prepareRestoredDesktopSession(parsed, {
        offlineTrackAvailable: (tr) => tr.source !== 'offline' || this.offlineIds.has(tr.id),
      });
      if (!normalized) return;
      const s = normalized.session;
      this.syncState = {
        ...this.syncState,
        currentTrack: sanitizeTrackDisplay(s.currentTrack),
        isPlaying: false, // A2: Always paused after reload/restart
        positionMs: s.positionMs,
        updatedAtEpochMs: s.updatedAtEpochMs,
        repeatMode: s.repeatMode,
        shuffle: s.shuffle,
        queueEntries: s.queueEntries,
        queue: s.queueEntries.map((e) => e.track),
      };
      this.lastKnownPositionMs = s.positionMs;
      this.lastKnownDurationMs = s.durationMs || s.currentTrack.durationMs || 0;
      // The UI is hydrated, but the actual media must still load on first sync.
      this.lastSyncedTrackId = null;
      this.trackRegistry.set(s.currentTrack.id, s.currentTrack);
      this.registerTracks(this.syncState.queue);
      if (normalized.warningMessage) {
        this.restoredSessionWarning = normalized.warningMessage;
      }
    } catch {
      // ignore corrupt local session snapshot
    }
  }

  private persistSessionLocally(reason: SessionSaveReason, completed = false): void {
    const cur = this.syncState.currentTrack;
    if (!cur || !this.wasMyOutput) return;
    const nowMs = Date.now();
    if (!this.sessionThrottler.shouldSave(reason, this.syncState.isPlaying, nowMs)) return;
    this.sessionThrottler.markSaved(nowMs);
    const dur = this.lastKnownDurationMs || cur.durationMs || 0;
    const pos = cur.isLive ? 0 : Math.max(0, Math.round(this.lastKnownPositionMs));
    const entries =
      this.syncState.queueEntries && this.syncState.queueEntries.length > 0
        ? this.syncState.queueEntries
        : this.syncState.queue.map((t, i) => ({
            queueEntryId: `qe-local-${i + 1}`,
            track: t,
            origin: 'manual' as const,
          }));
    const snap: SavedDesktopSession = {
      schemaVersion: 1,
      currentTrack: cur,
      positionMs: pos,
      durationMs: dur,
      queueEntries: entries,
      repeatMode: this.syncState.repeatMode ?? 'off',
      shuffle: Boolean(this.syncState.shuffle),
      shuffleMode: this.syncState.shuffleMode ?? (this.syncState.shuffle ? 'standard' : 'off'),
      recommendationMode: this.recommendationMode,
      autoPlayEnabled: this.autoPlayEnabled,
      sessionKind: this.activeSessionKind,
      sessionSeedLabel: this.activeSessionSeedArtist || null,
      completed,
      updatedAtEpochMs: nowMs,
    };
    try {
      localStorage.setItem(STORAGE_SAVED_SESSION, JSON.stringify(snap));
    } catch {
      // ignore storage quota errors
    }
    if (reason !== 'periodic' || this.connected) {
      void this.syncClient.savePlaybackSession(snap);
    }
  }

  private async refreshPersonalizedHome(): Promise<void> {
    const seed =
      this.syncState.currentTrack ||
      this.historyEntries[0]?.track ||
      this.favorites[0] ||
      this.catalogCache.get('viral-id')?.tracks[0] ||
      this.catalogCache.get('indie-id')?.tracks[0] ||
      null;
    if (!seed) return;
    try {
      const [forYouRes, discoverRes] = await Promise.all([
        this.syncClient.getRecommendationsDetailed(seed, [], 'balanced'),
        this.syncClient.getRecommendationsDetailed(seed, [], 'explore'),
      ]);
      const forYou = forYouRes.map((r) => r.track);
      const discover = discoverRes.map((r) => r.track);
      if (forYou.length > 0) {
        this.homeForYouCandidates = forYou;
        this.registerTracks(forYou);
      }
      if (discover.length > 0) {
        this.homeDiscoverCandidates = discover;
        this.registerTracks(discover);
      }
      if (this.view === 'home') this.render();
    } catch {
      // keep existing sections silently
    }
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
      if (this.modal === 'focus-player' || this.modal === 'lyrics-fullscreen') {
        this.nowPlayingMode = 'classic';
        localStorage.setItem(STORAGE_NOW_PLAYING_MODE, 'classic');
      }
      this.modal = 'none';
      this.render();
      return 'CONSUMED';
    }
    if (this.mobilePlayerOpen) {
      if (this.nowPlayingMode === 'focus') {
        this.nowPlayingMode = 'classic';
        localStorage.setItem(STORAGE_NOW_PLAYING_MODE, 'classic');
        this.render();
        return 'CONSUMED';
      }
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

  private togglePlayback(): void {
    if (!this.syncState.currentTrack) return;
    const position = this.wasMyOutput && this.syncState.isPlaying
      ? this.player.getCurrentPositionMs() : this.lastKnownPositionMs;
    this.syncClient.send({
      type: 'TOGGLE_PLAY',
      payload: { isPlaying: !this.syncState.isPlaying, positionMs: Math.max(0, Math.round(position)) },
    });
  }

  private advanceTrack(reason: 'completed' | 'skipped'): void {
    if (reason === 'completed') this.finishListening(reason);
    else this.nextEndReason = reason;
    const next = this.wasMyOutput && !this.syncState.queue.length && this.effectiveAutoPlay
      ? this.autoPlayQueue.shift() : undefined;
    if (next) void this.playTrack(next, 'autoplay');
    else this.syncClient.send({ type: 'NEXT_TRACK' });
  }

  private handlePrevTrack(posMs: number): void {
    if (posMs <= 3500) this.nextEndReason = 'skipped';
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

  private get effectiveAutoPlay(): boolean {
    return this.autoPlayEnabled || this.sessionAutoPlayOverride;
  }

  private sessionContext() {
    return { kind: this.activeSessionKind, seed: this.activeSessionSeedArtist || null, mode: this.recommendationMode };
  }

  private resetRadio(): void {
    this.activeSessionKind = 'standard';
    this.activeSessionSeedArtist = '';
    this.sessionAutoPlayOverride = false;
    this.invalidateAutoPlay(true);
  }

  private resetListening(enabled: boolean): void {
    this.listening.clear();
    const t = this.syncState.currentTrack;
    if (enabled && t && this.wasMyOutput) {
      this.listening.start(t, this.syncState.currentOrigin ?? 'manual', this.lastKnownPositionMs, performance.now());
    }
  }

  private finishListening(reason: EndReason): void {
    this.nextEndReason = 'replaced';
    const event = this.listening.finish(reason, Date.now());
    if (!event || this.recallSummary?.recordingEnabled === false) return;
    void this.syncClient.recordListeningSession(event).then(() => {
      if (this.view === 'recall') void this.refreshRecall(this.recallWindow);
    }).catch(() => this.showToast('Sesi dengar belum tersimpan.'));
  }

  private prepareHandoff(state: SyncState): void {
    const pending = state.pendingHandoff;
    if (pending?.handoffId === this.handoffProbe?.id) return;
    this.handoffProbe?.cancel();
    this.handoffProbe = null;
    if (!pending || pending.targetDeviceId !== this.syncClient.deviceId) return;
    const track = state.currentTrack;
    const handoffId = pending.handoffId;
    const probe = new Audio();
    const cancel = () => {
      probe.oncanplay = probe.onerror = null;
      probe.removeAttribute('src');
      probe.load();
    };
    this.handoffProbe = { id: handoffId, cancel };
    const finish = (ok: boolean) => {
      if (this.syncState.pendingHandoff?.handoffId !== handoffId) return;
      cancel();
      this.syncClient.send(ok ? {
        type: 'COMMIT_HANDOFF',
        payload: { handoffId, targetDeviceId: this.syncClient.deviceId, positionMs: pending.positionMs },
      } : {
        type: 'ABORT_HANDOFF', payload: { handoffId, reason: 'Sumber audio tidak tersedia di tujuan' },
      });
    };
    if (!track || track.source === 'youtube') return finish(false);
    probe.preload = 'auto';
    probe.oncanplay = () => finish(true);
    probe.onerror = () => finish(false);
    probe.src = resolvePlaybackUrl(track, this.syncClient.getServerOrigin(), this.offlineIds);
    probe.load();
    if (!track.isLive) probe.currentTime = pending.positionMs / 1000;
  }

  private handleStateSync(state: SyncState): void {
    const previous = this.syncState;
    const freshPlayback = previous.playbackRevision !== undefined &&
      state.playbackRevision !== previous.playbackRevision;
    const committed = this.committedDeckId != null && this.committedDeckId === state.currentTrack?.id;
    this.committedDeckId = null;
    const prevTrackId = this.lastSyncedTrackId;
    if (state.currentTrack) {
      state.currentTrack = sanitizeTrackDisplay(state.currentTrack);
    }
    state.queue = state.queue.map(sanitizeTrackDisplay);
    if (state.queueEntries) {
      state.queueEntries = state.queueEntries.map((entry) => ({
        ...entry,
        track: sanitizeTrackDisplay(entry.track),
      }));
    }
    this.syncState = state;
    this.prepareHandoff(state);
    if (state.handoffStatusMessage && state.handoffStatusMessage !== previous.handoffStatusMessage) {
      this.showToast(state.handoffStatusMessage);
    } else if (previous.pendingHandoff && !state.pendingHandoff &&
      state.activeOutputDeviceId === previous.pendingHandoff.targetDeviceId) {
      this.showToast('Pemutaran berhasil dipindahkan.');
    }
    if (state.currentTrack) {
      this.trackRegistry.set(state.currentTrack.id, state.currentTrack);
    }
    this.registerTracks(state.queue);

    const isMyOutput =
      !state.activeOutputDeviceId || state.activeOutputDeviceId === this.syncClient.deviceId;
    const becameMyOutput = !this.wasMyOutput && isMyOutput;
    const lostMyOutput = this.wasMyOutput && !isMyOutput;
    const changed = prevTrackId !== (state.currentTrack?.id ?? null) || freshPlayback;
    if (changed || lostMyOutput || (!state.isPlaying && state.positionMs === 0 && previous.isPlaying)) {
      this.finishListening(lostMyOutput ? 'stopped' : this.nextEndReason);
    }
    this.wasMyOutput = isMyOutput;
    if (state.sessionKind && (changed || becameMyOutput || previous.sessionKind !== state.sessionKind)) {
      const kind = state.sessionKind;
      this.activeSessionKind = kind === 'artist_radio' || kind === 'track_radio' || kind === 'wave' ? kind : 'standard';
      this.activeSessionSeedArtist = state.sessionSeedLabel || '';
      this.sessionAutoPlayOverride = this.activeSessionKind !== 'standard';
      if (state.recommendationMode && (becameMyOutput || this.sessionAutoPlayOverride)) {
        this.recommendationMode = state.recommendationMode;
      }
    }
    if (lostMyOutput) {
      this.invalidateAutoPlay(true);
    }
    this.player.setOutputActive(isMyOutput);
    this.player.setVolume(state.volume);
    if (state.eq?.bandsDb?.length === 10) {
      this.player.applyEq(state.eq.bandsDb);
    }

    const pos = interpolatePositionMs(state, Date.now());
    this.lastKnownPositionMs = pos;
    this.lastKnownDurationMs = state.currentTrack?.durationMs ?? 0;

    if (state.currentTrack) {
      this.lastSyncedTrackId = state.currentTrack.id;
      if (changed || becameMyOutput) {
        this.mediaDurationMs = null;
        this.streamInfo = null;
        this.inspectedTrackId = null;
        if (isMyOutput) {
          this.listening.start(state.currentTrack, state.currentOrigin ?? 'manual', pos, performance.now());
        }
        if (changed) {
          this.mobilePlayerSection =
            state.currentTrack.isLive || isLongMix(state.currentTrack) ? 'eq' : 'lyrics';
        }
        if (!committed) {
          void this.player.loadAndPlay(
            state.currentTrack, this.syncClient.getServerOrigin(), this.offlineIds, pos, state.isPlaying,
          );
        }
        if (isMyOutput) void this.inspectOfflineTrackMetadataIfAvailable(state.currentTrack);
        this.invalidateAutoPlay(true);
        void this.loadLyricsFor(state.currentTrack);
        if (isMyOutput) void this.prefetchAutoPlayFor(state.currentTrack);
        window.setTimeout(() => {
          void this.refreshHistory().then(() => {
            this.syncOriginIslandPreview();
            this.render();
          });
        }, 450);
      } else {
        if (previous.isPlaying !== state.isPlaying) {
          if (state.isPlaying && isMyOutput && !this.listening.active) {
            this.listening.start(state.currentTrack, state.currentOrigin ?? 'manual', pos, performance.now());
          } else {
            this.listening.reanchor(pos, performance.now());
          }
          this.player.setPlaying(state.isPlaying);
        }
        if (
          isMyOutput && Math.abs(this.player.getCurrentPositionMs() - pos) > 1800 &&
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
    if (state.currentTrack) {
      if (!state.isPlaying) {
        this.persistSessionLocally('pause');
      } else if (changed) {
        this.persistSessionLocally('track_change');
      } else if (state.queueEntries?.map(e => e.queueEntryId).join() !== previous.queueEntries?.map(e => e.queueEntryId).join()) {
        this.persistSessionLocally('queue_change');
      }
    }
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
    } else if (this.effectiveAutoPlay && this.autoPlayQueue.length > 0) {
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

  private canAppendAutoPlay(track: TrackItem | null | undefined): boolean {
    if (this.candidatesExhausted) return false;
    return canAppendAutoPlayForState({
      autoPlayEnabled: this.effectiveAutoPlay,
      currentTrack: track ?? null,
      repeatMode: this.syncState.repeatMode ?? 'off',
      sleepTimerEndOfTrack: this.sleepTimerMode === 'end_of_track',
    });
  }

  private invalidateAutoPlay(clearQueue = true): void {
    this.autoPlayGeneration += 1;
    this.candidatesExhausted = false;
    if (clearQueue) {
      this.autoPlayQueue = [];
      this.autoPlayReasons.clear();
      this.autoPlaySeedTrackId = null;
    }
  }

  private async prefetchAutoPlayFor(track: TrackItem, force = false): Promise<void> {
    if (!this.canAppendAutoPlay(track)) return;
    if (!force && this.autoPlaySeedTrackId === track.id && this.autoPlayQueue.length > 2) {
      this.syncOriginIslandPreview();
      return;
    }
    this.autoPlaySeedTrackId = track.id;
    this.autoPlayQueue = force ? [] : this.autoPlayQueue.filter((t) => t.id !== track.id);
    const expectedGen = this.autoPlayGeneration;
    const expectedSyncGen = this.syncState.queueGeneration ?? 0;

    const excludeIds = [
      track.id,
      ...this.syncState.queue.map((q) => q.id),
      ...this.autoPlayQueue.map((q) => q.id),
      ...this.historyEntries.slice(0, 15).map((h) => h.track.id),
    ];
    try {
      const detailed: RankedRecommendationItem[] = await this.syncClient.getRecommendationsDetailed(
        track,
        excludeIds,
        this.recommendationMode,
        this.activeSessionKind,
        this.activeSessionSeedArtist || undefined,
      );
      if (
        expectedGen !== this.autoPlayGeneration ||
        (this.syncState.queueGeneration ?? 0) !== expectedSyncGen ||
        this.syncState.currentTrack?.id !== track.id ||
        !this.canAppendAutoPlay(track)
      ) {
        return;
      }
      const existingIds = new Set<string>([
        track.id,
        ...this.syncState.queue.map((q) => q.id),
        ...this.autoPlayQueue.map((q) => q.id),
      ]);
      const playableItems = detailed.filter(
        (r) => !r.track.isLive && !isPreviewTrack(r.track) && !existingIds.has(r.track.id),
      );
      if (playableItems.length > 0) {
        const nextTracks = playableItems.map((r) => r.track);
        this.autoPlayQueue = force ? nextTracks : [...this.autoPlayQueue, ...nextTracks];
        playableItems.forEach((r) => this.autoPlayReasons.set(r.track.id, r.reason || 'Lagu serupa'));
        this.registerTracks(nextTracks);
        this.syncOriginIslandPreview();
        this.render();
      } else {
        // Offline local fallback before declaring exhaustion
        const offlineFallback = this.offlineTracks
          .map((o) => o.track)
          .filter((t) => !t.isLive && !existingIds.has(t.id))
          .slice(0, 5);
        if (offlineFallback.length > 0) {
          this.autoPlayQueue = force ? offlineFallback : [...this.autoPlayQueue, ...offlineFallback];
          offlineFallback.forEach((t) => this.autoPlayReasons.set(t.id, 'Dari koleksi offline'));
          this.registerTracks(offlineFallback);
          this.render();
        } else {
          this.candidatesExhausted = true;
          if (this.activeSessionKind !== 'standard') {
            this.showToast('Tidak ada kandidat lanjutan yang tersedia saat ini.');
          }
        }
      }
    } catch {
      const existingIds = new Set<string>([
        track.id,
        ...this.syncState.queue.map((q) => q.id),
        ...this.autoPlayQueue.map((q) => q.id),
      ]);
      const offlineFallback = this.offlineTracks
        .map((o) => o.track)
        .filter((t) => !t.isLive && !existingIds.has(t.id))
        .slice(0, 5);
      if (offlineFallback.length > 0) {
        this.autoPlayQueue = force ? offlineFallback : [...this.autoPlayQueue, ...offlineFallback];
        offlineFallback.forEach((t) => this.autoPlayReasons.set(t.id, 'Dari koleksi offline'));
        this.registerTracks(offlineFallback);
        this.render();
      }
    }
  }

  private async startAlgorithmicRadio(
    kind: AlgorithmicSessionKind,
    seed: TrackItem,
    seedArtist = '',
  ): Promise<void> {
    if (seed.isLive) {
      this.showToast('Radio rekomendasi hanya tersedia untuk rekaman musik, bukan radio live.');
      return;
    }
    const existingEntries = this.syncState.queueEntries ?? [];
    const replacedCollection = existingEntries.filter((e) => e.origin === 'collection');
    const sameTrackActive =
      kind === 'track_radio' && this.syncState.currentTrack?.id === seed.id;

    this.activeSessionKind = kind;
    this.activeSessionSeedArtist = seedArtist || seed.artist;
    // A4: Mulai Wave / Radio enables continuation for THIS session only without altering global autoPlayEnabled!
    this.sessionAutoPlayOverride = true;
    this.candidatesExhausted = false;
    this.invalidateAutoPlay(true);

    if (replacedCollection.length > 0) {
      const removedIds = replacedCollection.map((e) => e.queueEntryId);
      const snapshotTracks = replacedCollection.map((e) => e.track);
      removedIds.forEach((qid) => {
        this.syncClient.send({ type: 'REMOVE_QUEUE_ENTRY', payload: { queueEntryId: qid } });
      });
      const label =
        kind === 'wave'
          ? 'Wave dimulai'
          : kind === 'artist_radio'
            ? `Radio Artis ${seedArtist || seed.artist}`
            : 'Radio Lagu dimulai';
      this.showToast(`${label} · ${replacedCollection.length} lagu koleksi diganti`, {
        label: 'Urungkan',
        handler: () => {
          snapshotTracks.forEach((tr) => {
            this.syncClient.send({ type: 'ADD_TO_QUEUE', payload: { track: tr } });
          });
        },
      });
    } else if (sameTrackActive) {
      this.showToast(`Radio Lagu dilanjutkan dari ${seed.title}`);
    }

    if (!sameTrackActive) {
      await this.playTrack(seed, 'seed');
    } else {
      this.syncClient.send({ type: 'SET_SESSION_CONTEXT', payload: this.sessionContext() });
    }
    await this.prefetchAutoPlayFor(seed, true);
    this.render();
  }

  private async replaceAutoPlayRow(trackId: string): Promise<void> {
    const idx = this.autoPlayQueue.findIndex((t) => t.id === trackId);
    const seed = this.syncState.currentTrack;
    if (idx < 0 || !seed) return;
    const excludeIds = [
      seed.id,
      trackId,
      ...this.syncState.queue.map((q) => q.id),
      ...this.autoPlayQueue.map((q) => q.id),
    ];
    try {
      const detailed = await this.syncClient.getRecommendationsDetailed(
        seed,
        excludeIds,
        this.recommendationMode,
      );
      const replacement = detailed.find(
        (r) =>
          !r.track.isLive &&
          !isPreviewTrack(r.track) &&
          r.track.id !== trackId &&
          !this.autoPlayQueue.some((q) => q.id === r.track.id),
      );
      if (replacement) {
        this.autoPlayQueue[idx] = replacement.track;
        this.autoPlayReasons.set(replacement.track.id, replacement.reason || 'Lagu serupa');
        this.registerTracks([replacement.track]);
        this.syncOriginIslandPreview();
        this.showToast(`Diganti dengan ${replacement.track.title}`);
        this.render();
      } else {
        this.autoPlayQueue.splice(idx, 1);
        this.render();
      }
    } catch {
      this.showToast('Belum ada pengganti yang cocok.');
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
    this.finishListening('completed');
    if (this.sleepTimerMode === 'end_of_track') {
      this.sleepTimerMode = 'off';
      this.sleepTimerEndEpochMs = 0;
      this.persistSessionLocally('completed', true);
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

    if (this.canAppendAutoPlay(this.syncState.currentTrack)) {
      const current = this.syncState.currentTrack!;
      const expectedGen = this.autoPlayGeneration;
      if (this.autoPlayQueue.length > 0) {
        const next = this.autoPlayQueue.shift()!;
        this.trackRegistry.set(next.id, next);
        this.showToast(`Berikutnya: ${next.title}`);
        void this.playTrack(next, 'autoplay');
        return;
      }
      try {
        const excludeIds = [
          current.id,
          ...this.historyEntries.slice(0, 15).map((h) => h.track.id),
        ];
        const results = await this.syncClient.getRecommendationsDetailed(current, excludeIds,
          this.recommendationMode, this.activeSessionKind, this.activeSessionSeedArtist || undefined);
        const recs = results.map(item => item.track);
        if (
          expectedGen !== this.autoPlayGeneration ||
          this.syncState.currentTrack?.id !== current.id ||
          !this.canAppendAutoPlay(current)
        ) {
          return;
        }
        const playable = recs.filter((r) => !r.isLive && !isPreviewTrack(r));
        const next = playable[0];
        if (next) {
          this.autoPlayQueue = playable.slice(1);
          this.registerTracks(playable);
          this.showToast(`Berikutnya: ${next.title}`);
          void this.playTrack(next, 'autoplay');
          return;
        }
      } catch {
        // fallback to normal stop
      }
    }
    this.persistSessionLocally('completed', true);

    this.syncClient.send({ type: 'NEXT_TRACK' });
  }

  private async loadLyricsFor(track: TrackItem): Promise<void> {
    if (this.currentLyricsTrackId === track.id) return;
    this.currentLyricsTrackId = track.id;
    this.lyricsLoading = !track.isLive;
    this.lyricsManualScroll = false;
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
    if (track.isLive) {
      this.render();
      return;
    }
    try {
      const res = await this.syncClient.fetchLyrics(track);
      if (this.currentLyricsTrackId !== track.id) return;
      this.lyricsLoading = false;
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
      if (this.currentLyricsTrackId === track.id) {
        this.lyricsLoading = false;
        this.render();
      }
    }
  }

  private findLocalSearchMatches(query: string): TrackItem[] {
    const pool: TrackItem[] = [
      ...this.offlineTracks.map((r) => r.track),
      ...this.favorites,
      ...this.historyEntries.map((h) => h.track),
      ...(this.activePlaylistDetail?.tracks ?? []),
      ...[...this.catalogCache.values()].flatMap((c) => c.tracks),
    ];
    return filterOfflineLibraryTracks(query, pool, 12);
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
    this.searchGeneration += 1;
    const myGen = this.searchGeneration;
    this.searchAbortController?.abort();
    this.searchAbortController = null;

    if (!clean && source === 'all') {
      this.searchResults = [];
      this.searchLoading = false;
      this.render();
      return;
    }
    if (clean) this.saveRecentSearch(clean);

    // Stage D progressive search: show instant local matches immediately
    const localMatches = clean && source === 'all' ? this.findLocalSearchMatches(clean) : [];
    this.searchResults = localMatches;
    this.registerTracks(localMatches);
    this.searchLoading = true;
    this.render();

    const controller = new AbortController();
    this.searchAbortController = controller;
    try {
      const remoteResults = await this.syncClient.searchOnline(clean, source, controller.signal);
      if (myGen !== this.searchGeneration) return;
      // Append remote results BELOW local hits so already-visible rows do not jump
      const seen = new Set<string>();
      const merged: TrackItem[] = [];
      for (const loc of localMatches) {
        if (!seen.has(loc.id)) {
          seen.add(loc.id);
          merged.push(loc);
        }
      }
      for (const rem of remoteResults) {
        if (!seen.has(rem.id)) {
          seen.add(rem.id);
          merged.push(rem);
        }
      }
      this.searchResults = merged;
      this.registerTracks(merged);
    } catch (err) {
      if (myGen !== this.searchGeneration) return;
      if ((err as { name?: string })?.name === 'AbortError') return;
      this.searchError =
        err instanceof Error
          ? `${err.message}. Periksa koneksi internet lalu coba lagi.`
          : 'Koneksi pencarian gagal.';
    } finally {
      if (myGen === this.searchGeneration) {
        this.searchLoading = false;
        this.render();
      }
    }
  }

  private async playTrack(track: TrackItem, origin: 'manual' | 'autoplay' | 'seed' = 'manual'): Promise<void> {
    if (origin === 'manual') this.resetRadio();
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
        context: this.sessionContext(),
        origin: origin === 'autoplay' ? 'autoplay' : 'manual',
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
    this.resetRadio();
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

  private showToast(msg: string, action?: { label: string; handler: () => void }): void {
    this.toastMessage = msg;
    this.toastAction = action ?? null;
    if (this.toastTimer !== null) window.clearTimeout(this.toastTimer);
    this.toastTimer = window.setTimeout(
      () => {
        this.toastMessage = '';
        this.toastAction = null;
        this.updateToastDom();
      },
      action ? 4800 : 3200,
    );
    this.updateToastDom();
  }

  private updateToastDom(): void {
    const existing = document.getElementById('enwave-toast');
    if (!this.toastMessage) {
      existing?.remove();
      return;
    }
    const el = existing ?? document.createElement('div');
    el.id = 'enwave-toast';
    el.className = 'toast';
    el.innerHTML = '';
    const span = document.createElement('span');
    span.textContent = this.toastMessage;
    el.appendChild(span);
    if (this.toastAction) {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'toast-action-btn';
      btn.textContent = this.toastAction.label;
      const fn = this.toastAction.handler;
      btn.onclick = () => {
        fn();
        this.toastMessage = '';
        this.toastAction = null;
        this.updateToastDom();
      };
      el.appendChild(btn);
    }
    if (!existing) {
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
        ctx.fillStyle = norm > 0.58 ? '#ffffff' : norm > 0.3 ? '#a1a1aa' : '#3f3f46';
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

  private setNowPlayingMode(nextMode: NowPlayingMode, openOverlayOnDesktop = true): void {
    this.nowPlayingMode = nextMode;
    localStorage.setItem(STORAGE_NOW_PLAYING_MODE, nextMode);
    if (!this.mobilePlayerOpen && openOverlayOnDesktop) {
      if (nextMode === 'lyrics') {
        this.modal = 'lyrics-fullscreen';
      } else if (nextMode === 'focus') {
        this.modal = 'focus-player';
      } else if (this.modal === 'lyrics-fullscreen' || this.modal === 'focus-player') {
        this.modal = 'none';
      }
    }
    this.render();
    this.updateLiveTimeDom();
  }

  private prefersReducedMotion(): boolean {
    return typeof window !== 'undefined' &&
      typeof window.matchMedia === 'function' &&
      window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  }

  private scrollActiveLyricIntoContainer(el: HTMLElement, force = false): void {
    if (this.lyricsManualScroll && !force) return;
    const container = el.closest<HTMLElement>('.lyrics-scroll-stage');
    if (!container) return;
    const targetTop =
      el.offsetTop - container.offsetTop - container.clientHeight / 2 + el.clientHeight / 2;
    const dur = getTransitionDurationMs(this.prefersReducedMotion());
    container.scrollTo({
      top: Math.max(0, targetTop),
      behavior: dur === 0 ? 'auto' : 'smooth',
    });
  }

  private updateLiveTimeDom(): void {
    const pos = this.lastKnownPositionMs;
    const dur = this.lastKnownDurationMs || this.syncState.currentTrack?.durationMs || 0;
    const posStr = formatDuration(pos);
    const durStr = this.syncState.currentTrack?.isLive ? 'LIVE' : formatDuration(dur || null);
    const pct = dur > 0 ? Math.max(0, Math.min(100, (pos / dur) * 100)) : 0;

    const hero = document.querySelector<HTMLElement>('[data-home-time]');
    if (hero && this.syncState.currentTrack && !this.syncState.currentTrack.isLive) {
      const text = `${this.syncState.currentTrack.artist} · ${posStr} / ${durStr}`;
      if (hero.textContent !== text) hero.textContent = hero.title = text;
      const progress = document.querySelector<HTMLElement>('.hero-progress-fill');
      if (progress) progress.style.width = `${pct.toFixed(2)}%`;
    }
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

    window.addEventListener('pagehide', () => {
      if (!this.wasMyOutput || !this.syncState.currentTrack) return;
      this.finishListening('stopped');
      this.persistSessionLocally('pause');
      if (this.syncState.isPlaying) this.syncClient.send({
        type: 'TOGGLE_PLAY', payload: { isPlaying: false, positionMs: Math.round(this.lastKnownPositionMs) },
      });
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
        this.togglePlayback();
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
        this.advanceTrack('skipped');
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
        this.setNowPlayingMode(this.modal === 'lyrics-fullscreen' ? 'classic' : 'lyrics', true);
      } else if (e.key.toLowerCase() === 'f') {
        e.preventDefault();
        if (this.syncState.currentTrack) {
          this.setNowPlayingMode(this.modal === 'focus-player' ? 'classic' : 'focus', true);
        }
      }
    });

    const markLyricsManualScroll = (e: Event) => {
      const target = e.target as HTMLElement | null;
      if (target?.closest('.lyrics-scroll-stage') && this.lyricLines.length > 0 && !this.lyricsManualScroll) {
        this.lyricsManualScroll = true;
        document.querySelectorAll<HTMLElement>('.lyrics-return-btn').forEach((btn) => {
          btn.style.display = 'inline-flex';
        });
      }
    };
    this.root.addEventListener('wheel', markLyricsManualScroll, { passive: true });
    this.root.addEventListener('touchmove', markLyricsManualScroll, { passive: true });

    this.root.addEventListener('keydown', (e) => {
      if (e.key !== 'Enter' && e.key !== ' ') return;
      const el = e.target as HTMLElement | null;
      if (el && el.getAttribute('role') === 'button' && el.dataset.action) {
        e.preventDefault();
        el.click();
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
          if (val === 'recall') {
            void this.refreshRecall(this.recallWindow);
          }
          if (val === 'search') {
            const mobileInp = document.getElementById('search-page-input') as HTMLInputElement | null;
            const deskInp = document.getElementById('global-search-input') as HTMLInputElement | null;
            const visibleInp =
              mobileInp && mobileInp.offsetParent !== null ? mobileInp : deskInp;
            if (visibleInp && !this.searchQuery) visibleInp.focus();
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
          if (this.rightPanelCollapsed) {
            this.rightPanelCollapsed = false;
            localStorage.setItem(STORAGE_RIGHT_COLLAPSED, 'false');
          }
          this.render();
          break;

        case 'toggle-right-panel':
          this.rightPanelCollapsed = !this.rightPanelCollapsed;
          localStorage.setItem(STORAGE_RIGHT_COLLAPSED, String(this.rightPanelCollapsed));
          this.render();
          break;

        case 'play-home-primary': {
          const cur = this.syncState.currentTrack;
          if (cur) {
            if (this.restoredSessionWarning) {
              this.showToast(this.restoredSessionWarning);
              this.restoredSessionWarning = null;
            }
            this.togglePlayback();
            break;
          }
          const catalogPool = [
            ...(this.catalogCache.get('viral-id')?.tracks ?? []),
            ...(this.catalogCache.get('indie-id')?.tracks ?? []),
          ];
          if (!this.connected && catalogPool.length === 0 && this.offlineTracks.length > 0) {
            this.navigateTo('downloads');
            break;
          }
          const resume = this.historyEntries[0]?.track;
          const waveSeed =
            resume ||
            this.favorites[0] ||
            this.homeForYouCandidates[0] ||
            catalogPool[0] ||
            this.offlineTracks[0]?.track ||
            null;
          if (waveSeed) {
            void this.startAlgorithmicRadio('wave', waveSeed);
          } else {
            void this.openCatalog('viral-id');
          }
          break;
        }

        case 'start-track-radio': {
          this.sheetTrack = null;
          const tr = this.trackRegistry.get(id);
          if (tr) void this.startAlgorithmicRadio('track_radio', tr);
          break;
        }

        case 'start-artist-radio': {
          this.sheetTrack = null;
          const tr = this.trackRegistry.get(id);
          if (tr) void this.startAlgorithmicRadio('artist_radio', tr, tr.artist);
          break;
        }

        case 'toggle-onboarding-panel':
          this.onboardingExpanded = !this.onboardingExpanded;
          if (this.onboardingExpanded) {
            this.onboardingDraft = new Set(this.onboardingArtists);
          }
          this.render();
          break;

        case 'toggle-onboarding-artist':
          if (val) {
            if (this.onboardingDraft.has(val)) this.onboardingDraft.delete(val);
            else this.onboardingDraft.add(val);
            this.render();
          }
          break;

        case 'save-onboarding':
          this.onboardingArtists = [...this.onboardingDraft];
          this.onboardingDismissed = true;
          this.onboardingExpanded = false;
          localStorage.setItem(STORAGE_ONBOARDING_ARTISTS, JSON.stringify(this.onboardingArtists));
          localStorage.setItem(STORAGE_ONBOARDING_DISMISSED, 'true');
          this.showToast('Preferensi personalisasi tersimpan.');
          void this.refreshPersonalizedHome();
          this.render();
          break;

        case 'skip-onboarding':
          this.onboardingDismissed = true;
          this.onboardingExpanded = false;
          localStorage.setItem(STORAGE_ONBOARDING_DISMISSED, 'true');
          this.render();
          break;

        case 'set-rec-mode':
          if (val === 'similar' || val === 'balanced' || val === 'explore') {
            this.recommendationMode = val;
            localStorage.setItem(STORAGE_REC_MODE, val);
            this.invalidateAutoPlay(true);
            if (this.syncState.currentTrack && this.effectiveAutoPlay && this.wasMyOutput) {
              this.syncClient.send({ type: 'SET_SESSION_CONTEXT', payload: this.sessionContext() });
              void this.prefetchAutoPlayFor(this.syncState.currentTrack, true);
            }
            this.render();
          }
          break;

        case 'replace-autoplay-row':
          if (id) {
            void this.replaceAutoPlayRow(id);
          }
          break;

        case 'less-like-this': {
          this.sheetTrack = null;
          const tr = this.trackRegistry.get(id);
          if (tr) {
            void this.syncClient.submitSoftFeedback(tr, 'less_like_this');
            this.showToast(`Akan mengurangi lagu serupa ${tr.title}`);
            this.render();
          }
          break;
        }

        case 'less-artist': {
          this.sheetTrack = null;
          const tr = this.trackRegistry.get(id);
          if (tr) {
            void this.syncClient.submitSoftFeedback(tr, 'less_artist');
            this.showToast(`Akan mengurangi rekomendasi ${tr.artist}`);
            this.render();
          }
          break;
        }

        case 'block-track': {
          this.sheetTrack = null;
          const tr = this.trackRegistry.get(id);
          if (tr) {
            void this.syncClient.blockTrack(tr);
            this.autoPlayQueue = this.autoPlayQueue.filter((q) => q.id !== tr.id);
            if (this.syncState.currentTrack?.id === tr.id) {
              this.syncClient.send({ type: 'NEXT_TRACK' });
            }
            this.showToast(`Jangan putar lagi: ${tr.title}`, {
              label: 'Urungkan',
              handler: () => {
                void this.syncClient.unblockTrack(tr.id);
              },
            });
            this.render();
          }
          break;
        }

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

        case 'play-next-track': {
          this.sheetTrack = null;
          const track = this.trackRegistry.get(id);
          if (track) {
            this.syncClient.send({ type: 'PLAY_NEXT', payload: { track } });
            this.showToast(`Akan diputar berikutnya: ${track.title}`);
            this.render();
          }
          break;
        }

        case 'play-search-all': {
          const filtered = this.getFilteredSearchResults();
          const { fullTracks } = separatePlayableSearchTracks(filtered);
          const toPlay = fullTracks.length > 0 ? fullTracks : filtered;
          if (toPlay.length > 0) {
            void this.playTrackList(toPlay, 0);
          }
          break;
        }

        case 'remove-queue': {
          const entryId = target.dataset.entryId || '';
          if (entryId) {
            this.syncClient.send({ type: 'REMOVE_QUEUE_ENTRY', payload: { queueEntryId: entryId } });
          } else {
            const idx = Number(val);
            if (!Number.isNaN(idx)) {
              this.syncClient.send({ type: 'REMOVE_FROM_QUEUE', payload: { index: idx } });
            }
          }
          break;
        }

        case 'clear-queue': {
          const snapshot = [...this.syncState.queue];
          this.lastClearedManualTracks = snapshot;
          this.syncClient.clearQueue();
          this.showToast(
            'Antrean dibersihkan.',
            snapshot.length > 0
              ? {
                  label: 'Urungkan',
                  handler: () => {
                    this.lastClearedManualTracks.forEach((tr) => {
                      this.syncClient.send({ type: 'ADD_TO_QUEUE', payload: { track: tr } });
                    });
                    this.lastClearedManualTracks = [];
                  },
                }
              : undefined,
          );
          break;
        }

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
          this.togglePlayback();
          break;

        case 'next-track':
          this.advanceTrack('skipped');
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

        case 'toggle-shuffle': {
          const colEntries = (this.syncState.queueEntries ?? []).filter((e) => e.origin === 'collection');
          const flowOk = isFlowAvailableForEntries(colEntries);
          const nextMode = cycleShuffleMode(this.syncState.shuffleMode, this.syncState.shuffle, flowOk);
          this.syncClient.setShuffleMode(nextMode);
          this.showToast(`Acak: ${shuffleModeLabel(nextMode)}`);
          break;
        }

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
          if (this.syncState.pendingHandoff || this.syncState.activeOutputDeviceId === id) break;
          if (!this.syncState.currentTrack || !this.connected) {
            this.showToast('Pilih lagu dan hubungkan perangkat terlebih dahulu.');
            break;
          }
          this.syncClient.send({
            type: 'PREPARE_HANDOFF',
            payload: {
              targetDeviceId: id,
              handoffId: `${this.syncClient.deviceId}-${Date.now()}`,
              expectedStateSeq: this.syncState.stateSeq,
              context: this.wasMyOutput ? this.sessionContext() : undefined,
              positionMs: Math.round(this.lastKnownPositionMs),
            },
          });
          break;

        case 'eq-preset': {
          const bands = EQ_PRESETS[val];
          if (bands) {
            this.saveEqPresetForActiveOutput(val, [...bands]);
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

        case 'set-crossfade-sec': {
          this.crossfadeSec = clampCrossfadeSec(Number(val));
          localStorage.setItem(STORAGE_CROSSFADE_SEC, String(this.crossfadeSec));
          localStorage.setItem(STORAGE_CROSSFADE, String(this.crossfadeSec > 0));
          this.player.setCrossfadeSec(this.crossfadeSec);
          this.render();
          break;
        }

        case 'toggle-crossfade':
          this.crossfadeSec = this.crossfadeSec > 0 ? 0 : 3;
          localStorage.setItem(STORAGE_CROSSFADE_SEC, String(this.crossfadeSec));
          localStorage.setItem(STORAGE_CROSSFADE, String(this.crossfadeSec > 0));
          this.player.setCrossfadeSec(this.crossfadeSec);
          this.render();
          break;

        case 'toggle-normalize':
          this.volumeNormalizationEnabled = !this.volumeNormalizationEnabled;
          localStorage.setItem(STORAGE_NORMALIZE, String(this.volumeNormalizationEnabled));
          this.player.setVolumeNormalizationEnabled(this.volumeNormalizationEnabled);
          this.render();
          break;

        case 'toggle-autoplay':
          this.autoPlayEnabled = !this.effectiveAutoPlay;
          if (!this.autoPlayEnabled && this.sessionAutoPlayOverride) {
            this.resetRadio();
            this.syncClient.send({ type: 'SET_SESSION_CONTEXT', payload: this.sessionContext() });
          }
          localStorage.setItem(STORAGE_AUTOPLAY, String(this.autoPlayEnabled));
          if (!this.autoPlayEnabled) {
            this.invalidateAutoPlay(true);
            this.syncClient.send({ type: 'CLEAR_AUTO_PLAY' });
            this.syncOriginIslandPreview();
          } else if (this.syncState.currentTrack) {
            void this.prefetchAutoPlayFor(this.syncState.currentTrack);
          }
          this.render();
          break;

        case 'recall-range': {
          const nextWin: RecallWindow =
            val === '7d' ? 'days7' : val === 'month' ? 'month' : 'days30';
          this.recallWindow = nextWin;
          void this.refreshRecall(nextWin);
          break;
        }

        case 'toggle-recall-recording': {
          const nextVal = !(this.recallSummary?.recordingEnabled ?? true);
          void this.syncClient.setRecallRecordingEnabled(nextVal).then(() => {
            this.resetListening(nextVal);
            this.showToast(
              nextVal ? 'Pencatatan Recall diaktifkan.' : 'Pencatatan Recall dijeda.',
            );
            void this.refreshRecall(this.recallWindow);
          });
          break;
        }

        case 'clear-recall-data': {
          const ok = window.confirm(
            'Hapus semua data sesi Recall lokal? Favorit, playlist, dan unduhan offline TIDAK akan dihapus.',
          );
          if (ok) {
            void this.syncClient.clearRecallData().then(() => {
              this.resetListening(this.recallSummary?.recordingEnabled !== false);
              this.showToast('Data Recall dihapus. Favorit, playlist & unduhan tetap aman.');
              void this.refreshRecall(this.recallWindow);
            });
          }
          break;
        }

        case 'seek-lyric': {
          this.lyricsManualScroll = false;
          const ms = Number(val);
          if (!Number.isNaN(ms)) {
            this.player.seekMs(ms);
            this.syncClient.send({ type: 'SEEK', payload: { positionMs: ms } });
          }
          break;
        }

        case 'return-active-lyric': {
          this.lyricsManualScroll = false;
          document.querySelectorAll<HTMLElement>('.lyrics-return-btn').forEach((btn) => {
            btn.style.display = 'none';
          });
          document.querySelectorAll<HTMLElement>('[data-lyric-idx].active').forEach((el) => {
            this.scrollActiveLyricIntoContainer(el, true);
          });
          break;
        }

        case 'set-now-playing-mode': {
          const nextMode = normalizeNowPlayingMode(val);
          this.setNowPlayingMode(nextMode, !this.mobilePlayerOpen);
          break;
        }

        case 'open-modal':
          if (val === 'lyrics-fullscreen') {
            this.setNowPlayingMode('lyrics', true);
            break;
          }
          if (val === 'focus-player') {
            if (this.syncState.currentTrack) {
              this.setNowPlayingMode('focus', true);
            }
            break;
          }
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
          if (this.modal === 'focus-player' || this.modal === 'lyrics-fullscreen') {
            this.nowPlayingMode = 'classic';
            localStorage.setItem(STORAGE_NOW_PLAYING_MODE, 'classic');
          }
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

        case 'clear-temp-cache': {
          this.catalogCache.clear();
          this.searchResults = [];
          this.showToast('Cache sementara dibersihkan. Unduhan offline tetap aman.');
          this.render();
          break;
        }

        case 'export-library-json': {
          void this.syncClient.exportLibraryBackup().then((backup) => {
            if (!backup) {
              this.showToast('Gagal mengekspor pustaka. Pastikan server lokal berjalan.');
              return;
            }
            const raw = JSON.stringify(backup, null, 2);
            const blob = new Blob([raw], { type: 'application/json' });
            const url = URL.createObjectURL(blob);
            const a = document.createElement('a');
            a.href = url;
            a.download = `enwave-library-backup-v${backup.schemaVersion}.json`;
            a.click();
            setTimeout(() => URL.revokeObjectURL(url), 1000);
            this.showToast(
              `Ekspor JSON v${backup.schemaVersion}: ${backup.playlists.length} playlist, ${backup.favorites.length} favorit.`,
            );
          });
          break;
        }

        case 'import-library-json': {
          const raw = window.prompt('Tempel isi JSON cadangan pustaka ENWave v1:');
          if (!raw || !raw.trim()) break;
          const check = validateLibraryBackupJson(raw);
          if (!check.ok) {
            this.showToast(`Impor dibatalkan: ${check.error}`);
            break;
          }
          void this.syncClient.importLibraryBackup(raw).then(async (res) => {
            if (!res.ok) {
              this.showToast(`Impor gagal: ${res.error}`);
              return;
            }
            await Promise.all([this.refreshPlaylists(), this.refreshFavorites()]);
            const s = res.summary;
            this.showToast(
              `Impor v${s.schemaVersion} selesai: +${s.playlistsAdded} playlist, ${s.playlistsMerged} digabung (+${s.playlistEntriesAdded} entri), +${s.favoritesAdded} favorit.`,
            );
            this.render();
          });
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
        inp.style.setProperty('--seek-pct', `${Math.round(v * 100)}%`);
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
    return `<span class="art-fallback-icon">${icons.enwaveLogo(32)}</span>`;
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
      : getCategoryLabel(track, isOffline);

    const badgeTone = isOffline
      ? 'ok'
      : track.isLive
        ? 'live'
        : track.source === 'archive_flac' || specLabel.toLowerCase().includes('flac')
          ? 'gold'
          : '';

    return `
      <div class="track-row ${isPlaying ? 'playing' : ''}">
        <div class="track-thumb" ${playAction} role="button" tabindex="0" aria-label="Putar ${esc(track.title)}">
          ${this.renderArt(track.artworkUrl, icons.music(18))}
        </div>
        <div class="track-info" ${playAction} role="button" tabindex="0">
          <div class="track-title-line">
            ${isPlaying ? this.renderEqBars() : ''}
            <div class="track-title" title="${esc(track.title)}">${esc(track.title)}</div>
          </div>
          <div class="track-sub">
            <span title="${esc(track.artist)}">${esc(track.artist)}</span>
            <span class="badge ${badgeTone}">${esc(specLabel)}</span>
            ${opts?.subtitleExtra ? `<span>· ${esc(opts.subtitleExtra)}</span>` : ''}
          </div>
        </div>
        <div class="track-actions">
          <span class="track-dur">${track.isLive ? 'LIVE' : formatDuration(track.durationMs)}</span>
          ${dlBtn}
          <button class="icon-btn ${isFav ? 'heart-active' : ''}" data-action="toggle-fav" data-id="${esc(track.id)}" title="Sukai" aria-label="Sukai">${icons.heart(16, isFav)}</button>
          <button class="icon-btn more-menu-btn" data-action="open-track-sheet" data-id="${esc(track.id)}" data-removable="${opts?.removableFromPlaylist ? '1' : '0'}" data-offline="${opts?.offlineRecord ? '1' : '0'}" title="Opsi Lainnya (Antrean, Playlist, Unduh)" aria-label="Opsi lainnya">${icons.more(18)}</button>
        </div>
      </div>
    `;
  }

  private renderHomeView(): string {
    const catalogPool = [
      ...(this.catalogCache.get('viral-id')?.tracks ?? []),
      ...(this.catalogCache.get('indie-id')?.tracks ?? []),
    ];
    return renderHomeViewHtml({
      greeting: getGreeting(),
      activeTrack: this.syncState.currentTrack,
      activePositionMs: this.lastKnownPositionMs,
      isPlaying: this.syncState.isPlaying,
      activeDurationMs:
        this.lastKnownDurationMs || this.syncState.currentTrack?.durationMs || 0,
      history: this.historyEntries,
      favorites: this.favorites,
      offlineTracks: this.offlineTracks.map((o) => o.track),
      catalogPool,
      forYouCandidates: this.homeForYouCandidates,
      discoverCandidates: this.homeDiscoverCandidates,
      onboardingArtists: this.onboardingArtists,
      onboardingDraft: this.onboardingDraft,
      onboardingDismissed: this.onboardingDismissed,
      onboardingExpanded: this.onboardingExpanded,
      connected: this.connected,
      radioStations: this.radioStations,
      renderArt: (url, fallback) => this.renderArt(url, fallback),
      renderTrackRow: (st) => this.renderTrackRow(st),
    });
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

  private getFilteredSearchResults(): TrackItem[] {
    return this.searchResults.filter((t) => {
      if (this.searchFilter === 'original') return !isRemixOrMix(t);
      if (this.searchFilter === 'remix') return isRemixOrMix(t) && !isLongMix(t);
      if (this.searchFilter === 'mix') return isLongMix(t);
      if (this.searchFilter === 'downloadable') return t.canDownload || this.offlineIds.has(t.id);
      return true;
    });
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
      { slug: 'viral-id', title: 'Viral Indonesia', sub: 'Populer di Indonesia', tag: 'ID', color: '#e4e4e7' },
      { slug: 'viral-global', title: 'Viral Global', sub: 'Tangga lagu dunia', tag: 'GLOBAL', color: '#38bdf8' },
      { slug: 'viral-social', title: 'Trending TikTok & YT', sub: 'Ramai di media sosial', tag: 'VIRAL', color: '#f59e0b' },
      { slug: 'indie-id', title: 'Indie Indonesia', sub: 'Fourtwnty · Hindia · Tulus', tag: 'INDIE', color: '#f43f5e' },
      { slug: 'acoustic-chill', title: 'Acoustic & Chill', sub: 'Akustik, jazz & santai', tag: 'CHILL', color: '#14b8a6' },
    ];

    const filtered = this.getFilteredSearchResults();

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

      <form id="search-page-form" class="search-form mobile-only-search" style="max-width:100%;margin-bottom:16px;">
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
            <div style="display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap;margin-bottom:10px;">
              <div class="chip-row" style="margin-bottom:0;">
                ${filters
                  .map(
                    (f) =>
                      `<button class="chip ${this.searchFilter === f.id ? 'active' : ''}" data-action="search-filter" data-val="${f.id}">${f.label}</button>`,
                  )
                  .join('')}
              </div>
              ${
                filtered.length > 1
                  ? `<button class="secondary-btn" data-action="play-search-all">${icons.play(14)} Putar semua hasil</button>`
                  : ''
              }
            </div>

            ${
              this.searchLoading && filtered.length === 0
                ? `<div class="empty-state">Mencari lagu...</div>`
                : this.searchError && filtered.length === 0
                  ? `<div class="empty-state">
                      ${esc(this.searchError)}
                      <div style="margin-top:10px;">
                        <button class="secondary-btn" data-action="quick-search" data-val="${esc(this.searchQuery)}">Coba Lagi</button>
                      </div>
                    </div>`
                  : filtered.length === 0 && this.searchResults.length > 0 && this.searchFilter !== 'all'
                    ? `<div class="empty-state">
                        Tidak ada hasil pada filter <strong>${esc(filters.find((f) => f.id === this.searchFilter)?.label ?? '')}</strong>.
                        <div style="margin-top:10px;">
                          <button class="secondary-btn" data-action="search-filter" data-val="all">Tampilkan Semua Hasil (${this.searchResults.length})</button>
                        </div>
                      </div>`
                    : filtered.length === 0
                      ? `<div class="empty-state">Tidak ada lagu yang cocok untuk "${esc(this.searchQuery)}".</div>`
                      : `
                      ${
                        this.searchLoading
                          ? `<div style="font-size:12px;color:var(--text-secondary);margin-bottom:10px;">Menampilkan hasil lokal · memuat hasil jaringan…</div>`
                          : ''
                      }
                      ${
                        topResult
                          ? `<div class="search-top-grid">
                              <div>
                                <div class="section-head"><h2 class="section-title">Hasil Teratas</h2></div>
                                <div class="top-result-card">
                                  <div class="top-result-art">${this.renderArt(topResult.artworkUrl, icons.music(28))}</div>
                                  <div class="top-result-body">
                                    <div class="top-result-title">${esc(topResult.title)}</div>
                                    <div class="card-meta">${esc(topResult.artist)} · ${esc(getCategoryLabel(topResult, this.offlineIds.has(topResult.id)))} · ${formatDuration(topResult.durationMs)}</div>
                                    <div class="top-result-actions">
                                      <button class="primary-btn" data-action="play-track" data-id="${esc(topResult.id)}">${icons.play(15)} Putar</button>
                                      <button class="secondary-btn" data-action="play-next-track" data-id="${esc(topResult.id)}">${icons.next(14)} Putar Berikutnya</button>
                                      <button class="icon-btn" data-action="open-track-sheet" data-id="${esc(topResult.id)}" title="Opsi Lainnya">${icons.more(18)}</button>
                                    </div>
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
    const lyricState = resolveLyricsDisplayState({
      loading: this.lyricsLoading,
      isLive: Boolean(cur.isLive),
      syncedCount: this.lyricLines.length,
      plainLyrics: this.plainLyrics,
    });
    const offsetMs = this.getLyricOffsetMs(cur.id);
    const offsetSecStr =
      offsetMs === 0 ? 'Sinkron' : `${offsetMs > 0 ? '+' : ''}${(offsetMs / 1000).toFixed(1)}d`;
    const headerHtml = `
      <div class="lyrics-track-head">
        <div class="lyrics-track-title">${esc(cur.title)}</div>
        <div class="lyrics-track-artist">${this.artistAndQuality(cur)}</div>
        ${
          lyricState === 'synced'
            ? `<div class="lyric-sync-bar">
                <button class="lyric-sync-btn" data-action="lyric-offset" data-val="-500" title="Mundurkan lirik 0.5 detik">−0.5d</button>
                <button class="lyric-sync-btn ${offsetMs !== 0 ? 'adjusted' : ''}" data-action="lyric-offset" data-val="reset" title="Reset sinkronisasi">${offsetSecStr}</button>
                <button class="lyric-sync-btn" data-action="lyric-offset" data-val="500" title="Majukan lirik 0.5 detik">+0.5d</button>
              </div>`
            : lyricState === 'unsynced'
              ? `<div class="lyrics-unsynced-badge">Lirik tidak sinkron · Gulir manual</div>`
              : ''
        }
      </div>
    `;
    if (lyricState === 'live_radio') {
      return `${headerHtml}<div class="empty-state" style="border:none;padding:24px 8px;">Lirik tidak tersedia untuk siaran radio langsung.</div>`;
    }
    if (lyricState === 'loading') {
      return `${headerHtml}<div class="empty-state" style="border:none;padding:24px 8px;">Memuat lirik…</div>`;
    }
    if (lyricState === 'synced') {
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
      return `
        ${headerHtml}
        <div class="lyrics-scroll-stage ${fullscreen ? 'is-fullscreen' : ''}">${linesHtml}</div>
        <div class="lyrics-return-wrap">
          <button class="lyrics-return-btn" data-action="return-active-lyric" style="display:${this.lyricsManualScroll ? 'inline-flex' : 'none'};">Kembali ke baris aktif</button>
        </div>
      `;
    }
    if (lyricState === 'unsynced') {
      return `${headerHtml}<div class="lyrics-scroll-stage ${fullscreen ? 'is-fullscreen' : ''}"><pre class="plain-lyrics-text">${esc(this.plainLyrics)}</pre></div>`;
    }
    return `${headerHtml}<div class="empty-state" style="border:none;padding:24px 8px;">Lirik belum tersedia untuk lagu ini.</div>`;
  }

  private saveEqPresetForActiveOutput(presetName: string, bandsDb: number[]): void {
    try {
      const out = this.player.getOutputDeviceInfo();
      const key = normalizeOutputPresetKey(out.id);
      const raw = localStorage.getItem(STORAGE_EQ_BY_OUTPUT);
      const map = raw ? (JSON.parse(raw) as Record<string, { presetName: string; bandsDb: number[] }>) : {};
      map[key] = { presetName, bandsDb };
      localStorage.setItem(STORAGE_EQ_BY_OUTPUT, JSON.stringify(map));
    } catch {
      // ignore storage errors
    }
  }

  private qualityLabel(track: TrackItem): string {
    const inspected = this.wasMyOutput && this.inspectedTrackId === track.id ? this.inspectedTrackFormat : null;
    const stream = this.wasMyOutput && this.streamInfo?.trackId === track.id ? this.streamInfo : null;
    const quality = playbackQuality(inspected ?? stream, track.verifiedCodec, track.verifiedBitrateKbps,
      stream?.totalBytes, this.mediaDurationMs);
    return quality || (track.isLive ? 'Radio live' : isPreviewTrack(track) ? 'Cuplikan' :
      this.offlineIds.has(track.id) ? 'Offline' : 'Streaming');
  }

  private artistAndQuality(track: TrackItem): string {
    const quality = this.qualityLabel(track);
    const description = quality.includes('≈') ? 'Perkiraan bitrate rata-rata file' : 'Kualitas sumber audio';
    return `<span class="playing-meta"><span class="playing-artist">${esc(track.artist)}</span>
      <span class="playing-quality" title="${description}">${esc(quality)}</span></span>`;
  }

  private async inspectOfflineTrackMetadataIfAvailable(track: TrackItem): Promise<void> {
    if (this.inspectedTrackId === track.id) return;
    this.inspectedTrackId = track.id;
    this.inspectedTrackFormat = null;
    this.player.setInspectedAudioFormat(null);
    if (!this.offlineIds.has(track.id) && track.source !== 'offline') return;
    try {
      const origin = this.syncClient.getServerOrigin().replace(/\/$/, '');
      const res = await fetch(`${origin}/api/audio/inspect?id=${encodeURIComponent(track.id)}`);
      if (!res.ok || this.inspectedTrackId !== track.id) return;
      const fmt = (await res.json()) as InspectedAudioFormat;
      if (this.inspectedTrackId !== track.id || this.syncState.currentTrack?.id !== track.id || !this.wasMyOutput) return;
      this.inspectedTrackFormat = fmt;
      this.player.setInspectedAudioFormat(fmt);
      this.render();
    } catch {
      // keep null (honest unmeasured fallback)
    }
  }

  private async refreshRecall(window: RecallWindow): Promise<void> {
    this.recallLoading = true;
    this.render();
    const wire = window === 'days7' ? '7d' : window === 'month' ? 'month' : '30d';
    try {
      const summary = await this.syncClient.fetchRecallSummary(wire);
      if (this.recallWindow === window) {
        this.recallSummary = summary;
      }
    } catch {
      // keep previous summary
    } finally {
      this.recallLoading = false;
      this.render();
    }
  }

  private renderRecallView(): string {
    return renderRecallViewHtml(this.recallSummary, this.recallWindow, this.recallLoading);
  }

  private renderEqAndTimerBlock(): string {
    const bands =
      this.syncState.eq.bandsDb.length === 10 ? this.syncState.eq.bandsDb : EQ_PRESETS.Flat;
    const cur = this.syncState.currentTrack;
    if (cur && this.wasMyOutput && cur.id !== this.inspectedTrackId) {
      void this.inspectOfflineTrackMetadataIfAvailable(cur);
    }
    const streamSpec = formatStreamSpecReadout(
      this.inspectedTrackFormat ?? this.streamInfo,
      cur?.verifiedCodec,
      cur?.verifiedBitrateKbps,
    );
    const outInfo = this.player.getOutputDeviceInfo();
    const outputSpec = formatDeviceOutputReadout(outInfo.label, this.player.getOutputSampleRateHz());
    const normDecision = this.player.getNormalizationDecision();
    const cfPlan = planCrossfadeTransition({
      requestedSec: this.crossfadeSec,
      currentDurationMs: this.lastKnownDurationMs || cur?.durationMs,
      nextDurationMs: this.syncState.queue[0]?.durationMs ?? this.autoPlayQueue[0]?.durationMs,
      isLive: Boolean(cur?.isLive),
      nextIsLive: Boolean(this.syncState.queue[0]?.isLive),
      sleepEndOfTrack: this.sleepTimerMode === 'end_of_track',
      deviceHandoff: false,
      dualSourceSupported: cur?.source !== 'youtube',
    });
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
      <div class="now-card" style="gap:4px;">
        <div style="font-size:12px;font-weight:700;color:var(--text);">Info Audio Aktual</div>
        <div style="font-size:11px;color:var(--text-secondary);">Format file/stream: ${esc(streamSpec ?? 'Belum tersedia dari sumber')}</div>
        <div style="font-size:11px;color:var(--text-secondary);">Keluaran perangkat: ${esc(outputSpec)}</div>
      </div>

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
        <div class="section-head" style="margin-bottom:4px;">
          <span style="font-size:12px;font-weight:700;color:var(--text-secondary);">Equalizer 10-Band</span>
          <span style="font-size:11px;color:var(--accent);font-weight:700;">${esc(this.syncState.eq.presetName)}</span>
        </div>
        <div style="font-size:10.5px;color:var(--text-muted);margin-bottom:8px;">Preset tersimpan untuk: ${esc(outInfo.label)}</div>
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

      <button class="toggle-row" data-action="toggle-normalize">
        <span style="text-align:left;">Normalisasi Volume<br /><span style="font-size:10.5px;color:var(--text-muted);">${esc(normDecision.statusLabel)}</span></span>
        <span class="badge ${this.volumeNormalizationEnabled ? 'ok' : ''}">${this.volumeNormalizationEnabled ? 'ON' : 'OFF'}</span>
      </button>

      <div>
        <div class="section-head" style="margin-bottom:6px;">
          <span style="font-size:12px;font-weight:700;color:var(--text-secondary);">Crossfade (0–12 dtk)</span>
          <span style="font-family:var(--font-mono);font-size:11px;color:var(--accent);">${this.crossfadeSec === 0 ? '0d · Gapless' : `${this.crossfadeSec}d`}</span>
        </div>
        <div style="font-size:10.5px;color:var(--text-muted);margin-bottom:6px;">${esc(cfPlan.label)}</div>
        <div class="chip-row" style="margin-bottom:6px;">
          ${[0, 2, 3, 5, 8, 12]
            .map(
              (sec) =>
                `<button class="chip ${this.crossfadeSec === sec ? 'active' : ''}" data-action="set-crossfade-sec" data-val="${sec}" style="height:26px;font-size:11px;padding:0 9px;">${sec === 0 ? '0d · Gapless' : `${sec}d`}</button>`,
            )
            .join('')}
        </div>
      </div>

      <button class="toggle-row" data-action="toggle-autoplay">
        <span>Auto-Play Lagu Serupa</span>
        <span class="badge ${this.effectiveAutoPlay ? 'ok' : ''}">${this.effectiveAutoPlay ? 'ON' : 'OFF'}</span>
      </button>
    `;
  }

  private renderAutoPlayPreviewBlock(): string {
    const lastManual = this.syncState.queue[this.syncState.queue.length - 1] ?? null;
    const modes: { id: RecommendationMode; label: string }[] = [
      { id: 'similar', label: 'Senada' },
      { id: 'balanced', label: 'Seimbang' },
      { id: 'explore', label: 'Eksplorasi' },
    ];
    const stopExplanation = lastManual
      ? 'Berhenti setelah antrean selesai.'
      : 'Pemutaran berhenti setelah lagu ini selesai';

    return `
      <div class="autoplay-box">
        <div style="display:flex;align-items:center;justify-content:space-between;gap:8px;">
          <div style="min-width:0;">
            <div style="font-size:12.5px;font-weight:700;color:var(--text);">Putar otomatis</div>
            <div style="font-size:11px;color:var(--text-secondary);margin-top:2px;">
              ${this.effectiveAutoPlay ? 'Aktif · Lagu senada ditambahkan otomatis' : stopExplanation}
            </div>
          </div>
          <button class="chip ${this.effectiveAutoPlay ? 'active' : ''}" data-action="toggle-autoplay" style="height:26px;font-size:11px;padding:0 10px;">
            ${this.effectiveAutoPlay ? 'Aktif' : 'Nonaktif'}
          </button>
        </div>
        ${
          this.effectiveAutoPlay
            ? `<div class="rec-mode-row">
                ${modes
                  .map(
                    (m) =>
                      `<button class="rec-mode-btn ${this.recommendationMode === m.id ? 'active' : ''}" data-action="set-rec-mode" data-val="${m.id}">${m.label}</button>`,
                  )
                  .join('')}
              </div>`
            : ''
        }
        ${
          this.effectiveAutoPlay && this.autoPlayQueue.length > 0
            ? `<div class="track-list">
                ${this.autoPlayQueue
                  .slice(0, 5)
                  .map((q) => {
                    const reason = this.autoPlayReasons.get(q.id) || 'Lagu serupa';
                    return `
                      <div class="track-row" style="grid-template-columns:36px minmax(0,1fr) auto;padding:6px;">
                        <div class="track-thumb" style="width:36px;height:36px;" data-action="play-track" data-id="${esc(q.id)}" role="button" tabindex="0">${this.renderArt(q.artworkUrl, icons.music(15))}</div>
                        <div class="track-info" data-action="play-track" data-id="${esc(q.id)}" role="button" tabindex="0">
                          <div class="track-title" style="font-size:12.5px;">${esc(q.title)} · ${esc(q.artist)}</div>
                          <div class="queue-reason">${esc(reason)}</div>
                        </div>
                        <button class="replace-btn" data-action="replace-autoplay-row" data-id="${esc(q.id)}" title="Ganti rekomendasi ini saja">${icons.refresh(12)} Ganti</button>
                      </div>
                    `;
                  })
                  .join('')}
              </div>`
            : ''
        }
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
                          <div class="card-meta" style="margin-top:3px;">${this.artistAndQuality(cur)}</div>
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
                    <span style="font-size:12px;font-weight:700;color:var(--text-secondary);">Pilihanmu (${this.syncState.queue.length})</span>
                    ${
                      this.syncState.queue.length > 0
                        ? `<button class="text-link-btn" data-action="clear-queue">Kosongkan</button>`
                        : ''
                    }
                  </div>
                  ${
                    this.syncState.queue.length === 0
                      ? `<div class="empty-state" style="padding:14px 10px;">Antrean kosong.</div>`
                      : `<div class="track-list">
                          ${(this.syncState.queueEntries && this.syncState.queueEntries.length === this.syncState.queue.length
                            ? this.syncState.queueEntries.map((entry, idx) => ({
                                track: entry.track,
                                entryId: entry.queueEntryId,
                                origin: entry.origin,
                                idx,
                              }))
                            : this.syncState.queue.map((q, idx) => ({
                                track: q,
                                entryId: '',
                                origin: 'manual' as const,
                                idx,
                              }))
                          )
                            .map(
                              ({ track: q, entryId, origin, idx }) => `
                            <div class="track-row" style="grid-template-columns:36px minmax(0,1fr) auto;padding:6px;">
                              <div class="track-thumb" style="width:36px;height:36px;" data-action="play-track" data-id="${esc(q.id)}">${this.renderArt(q.artworkUrl, icons.music(15))}</div>
                              <div class="track-info" data-action="play-track" data-id="${esc(q.id)}">
                                <div class="track-title" style="font-size:12.5px;">${esc(q.title)}</div>
                                <div class="track-sub" style="font-size:11px;">${esc(q.artist)}${origin === 'manual' ? ' · Pilihanmu' : ''}</div>
                              </div>
                              <button class="icon-btn" data-action="remove-queue" data-val="${idx}" ${entryId ? `data-entry-id="${esc(entryId)}"` : ''} title="Hapus dari antrean">${icons.close(14)}</button>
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
            <div class="dock-artist">${cur ? this.artistAndQuality(cur) : 'Pilih lagu untuk diputar'}</div>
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
            <button class="icon-btn ${(this.syncState.shuffleMode ?? (this.syncState.shuffle ? 'standard' : 'off')) !== 'off' ? 'active' : ''}" data-action="toggle-shuffle" title="Acak: ${shuffleModeLabel(this.syncState.shuffleMode ?? (this.syncState.shuffle ? 'standard' : 'off'))}" aria-label="Acak: ${shuffleModeLabel(this.syncState.shuffleMode ?? (this.syncState.shuffle ? 'standard' : 'off'))}">${icons.shuffle(16)}${(this.syncState.shuffleMode ?? 'off') === 'smart' ? '<span style="font-size:9px;font-weight:800;margin-left:2px;">S</span>' : ''}</button>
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
          <button class="icon-btn ${this.modal === 'lyrics-fullscreen' ? 'active' : ''}" data-action="open-modal" data-val="lyrics-fullscreen" title="Mode Lirik (L)" aria-label="Mode Lirik">${icons.lyrics(17)}</button>
          <button class="icon-btn ${this.modal === 'focus-player' ? 'active' : ''}" data-action="open-modal" data-val="focus-player" title="Mode Fokus (F)" aria-label="Mode Fokus">${icons.expand(17)}</button>
          <button class="icon-btn ${this.rightTab === 'eq' && !this.rightPanelCollapsed ? 'active' : ''}" data-action="right-tab" data-val="eq" title="EQ & Sleep Timer" aria-label="EQ dan Timer">${icons.sliders(17)}</button>
          <button class="icon-btn ${!this.rightPanelCollapsed ? 'active' : ''}" data-action="toggle-right-panel" title="${this.rightPanelCollapsed ? 'Buka Panel Antrean & Lirik' : 'Lipat Panel Kanan'}" aria-label="Lipat atau buka panel kanan">${icons.panelRight(17)}</button>
          <div class="volume-wrap">
            <button class="icon-btn" data-action="toggle-mute" title="Mute (M)" aria-label="Mute">${this.syncState.volume <= 0.01 ? icons.volumeMute(17) : icons.volume(17)}</button>
            <input type="range" class="range-slider" style="--seek-pct:${Math.round(this.syncState.volume * 100)}%;" min="0" max="1" step="0.02" value="${this.syncState.volume}" data-vol-slider aria-label="Volume" />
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
                <div class="dock-artist" style="font-size:11.5px;">${this.artistAndQuality(cur)}</div>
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
                    <span class="badge ${this.offlineIds.has(cur.id) ? 'ok' : cur.source === 'archive_flac' ? 'gold' : ''}" style="font-size:10px;">${esc(this.qualityLabel(cur))}</span>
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
          <button class="sheet-btn" data-action="play-next-track" data-id="${esc(tr.id)}">${icons.next(18)} Putar Berikutnya</button>
          <button class="sheet-btn" data-action="queue-track" data-id="${esc(tr.id)}">${icons.plus(18)} Tambah ke Antrean</button>
          ${
            !tr.isLive
              ? `<button class="sheet-btn" data-action="start-track-radio" data-id="${esc(tr.id)}">${icons.radio(18)} Radio Lagu</button>
                 <button class="sheet-btn" data-action="start-artist-radio" data-id="${esc(tr.id)}">${icons.disc(18)} Radio Artis · ${esc(tr.artist)}</button>`
              : ''
          }
          <button class="sheet-btn" data-action="download-track" data-id="${esc(tr.id)}">${icons.download(18)} ${isOffline ? 'Sudah Tersimpan Offline' : tr.canDownload ? 'Unduh Offline HD' : 'Cari Versi Unduhan FLAC/Audius'}</button>
          <button class="sheet-btn" data-action="open-playlist-picker" data-id="${esc(tr.id)}">${icons.listPlus(18)} Tambah ke Playlist</button>
          <button class="sheet-btn" data-action="toggle-fav" data-id="${esc(tr.id)}" style="${isFav ? 'color:var(--rose);' : ''}">${icons.heart(18, isFav)} ${isFav ? 'Hapus dari Disukai' : 'Sukai Lagu'}</button>
          ${
            !tr.isLive
              ? `<button class="sheet-btn" data-action="less-like-this" data-id="${esc(tr.id)}">${icons.refresh(17)} Kurangi lagu seperti ini</button>
                 <button class="sheet-btn" data-action="less-artist" data-id="${esc(tr.id)}">${icons.ban(17)} Kurangi artis ini</button>`
              : ''
          }
          <button class="sheet-btn" data-action="block-track" data-id="${esc(tr.id)}" style="color:var(--rose);">${icons.ban(18)} Jangan putar lagi</button>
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
      const cur = this.syncState.currentTrack;
      const dur = this.lastKnownDurationMs || cur?.durationMs || 0;
      const pos = Math.min(this.lastKnownPositionMs, dur || this.lastKnownPositionMs);
      const pct = dur > 0 ? Math.max(0, Math.min(100, (pos / dur) * 100)) : 0;
      return `
        <div class="fullscreen-overlay ${animateModal ? 'anim-enter-modal' : ''}">
          <div class="overlay-top-bar">
            <div class="mode-switcher-pill" role="tablist" aria-label="Mode Pemutar">
              <button class="mode-pill-btn" data-action="set-now-playing-mode" data-val="classic">Klasik</button>
              <button class="mode-pill-btn active" data-action="set-now-playing-mode" data-val="lyrics">Lirik</button>
              <button class="mode-pill-btn" data-action="set-now-playing-mode" data-val="focus">Fokus</button>
            </div>
            <button class="secondary-btn" data-action="close-modal">${icons.close(16)} Tutup (Esc)</button>
          </div>
          <div class="fs-lyrics-body">${this.renderLyricsBlock(true)}</div>
          <div style="max-width:760px;width:100%;margin:0 auto;display:flex;flex-direction:column;gap:10px;">
            <div class="seek-row">
              <span class="time-label" data-live-pos>${formatDuration(pos)}</span>
              <input type="range" class="range-slider" style="--seek-pct:${pct.toFixed(2)}%;" min="0" max="${dur || 100}" value="${pos}" data-live-seek ${!cur || cur.isLive ? 'disabled' : ''} />
              <span class="time-label end" data-live-dur>${cur?.isLive ? 'LIVE' : formatDuration(dur || null)}</span>
            </div>
            <div style="display:flex;align-items:center;justify-content:center;gap:14px;">
              <button class="icon-btn" data-action="prev-track" aria-label="Sebelumnya">${icons.prev(20)}</button>
              <button class="play-circle" data-action="toggle-play" aria-label="${this.syncState.isPlaying ? 'Jeda' : 'Putar'}">${this.syncState.isPlaying ? icons.pause(20) : icons.play(20)}</button>
              <button class="icon-btn" data-action="next-track" aria-label="Berikutnya">${icons.next(20)}</button>
            </div>
          </div>
        </div>
      `;
    }

    if (this.modal === 'focus-player') {
      const cur = this.syncState.currentTrack;
      const isFav = cur ? this.favoriteIds.has(cur.id) : false;
      const dur = this.lastKnownDurationMs || cur?.durationMs || 0;
      const pos = Math.min(this.lastKnownPositionMs, dur || this.lastKnownPositionMs);
      const pct = dur > 0 ? Math.max(0, Math.min(100, (pos / dur) * 100)) : 0;
      return `
        <div class="fullscreen-overlay focus-overlay ${animateModal ? 'anim-enter-modal' : ''}">
          <div class="overlay-top-bar">
            <button class="secondary-btn" data-action="set-now-playing-mode" data-val="classic">${icons.close(16)} Keluar Fokus (Esc)</button>
            <div class="mode-switcher-pill" role="tablist" aria-label="Mode Pemutar">
              <button class="mode-pill-btn" data-action="set-now-playing-mode" data-val="classic">Klasik</button>
              <button class="mode-pill-btn" data-action="set-now-playing-mode" data-val="lyrics">Lirik</button>
              <button class="mode-pill-btn active" data-action="set-now-playing-mode" data-val="focus">Fokus</button>
            </div>
          </div>
          <div class="focus-stage">
            <div class="focus-art">${this.renderArt(cur?.artworkUrl, icons.music(52))}</div>
            <div class="focus-meta">
              <div class="focus-title">${esc(cur?.title ?? 'Belum ada lagu')}</div>
              <div class="focus-artist">${cur ? this.artistAndQuality(cur) : ''}</div>
            </div>
            <div class="focus-controls">
              <div class="seek-row">
                <span class="time-label" data-live-pos>${formatDuration(pos)}</span>
                <input type="range" class="range-slider" style="--seek-pct:${pct.toFixed(2)}%;" min="0" max="${dur || 100}" value="${pos}" data-live-seek ${!cur || cur.isLive ? 'disabled' : ''} />
                <span class="time-label end" data-live-dur>${cur?.isLive ? 'LIVE' : formatDuration(dur || null)}</span>
              </div>
              <div style="display:flex;align-items:center;justify-content:center;gap:18px;margin-top:8px;">
                ${cur ? `<button class="icon-btn ${isFav ? 'heart-active' : ''}" data-action="toggle-fav" data-id="${esc(cur.id)}" aria-label="Sukai">${icons.heart(20, isFav)}</button>` : ''}
                <button class="icon-btn" data-action="prev-track" aria-label="Sebelumnya">${icons.prev(22)}</button>
                <button class="play-circle lg" data-action="toggle-play" aria-label="${this.syncState.isPlaying ? 'Jeda' : 'Putar'}">${this.syncState.isPlaying ? icons.pause(24) : icons.play(24)}</button>
                <button class="icon-btn" data-action="next-track" aria-label="Berikutnya">${icons.next(22)}</button>
                <button class="icon-btn" data-action="set-now-playing-mode" data-val="lyrics" aria-label="Buka Lirik">${icons.lyrics(19)}</button>
              </div>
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
              Shortcut Desktop: <code>Space</code> Play/Pause · <code>Ctrl+K</code> Cari · <code>←/→</code> Seek ±5s · <code>Shift+N/P</code> Next/Prev · <code>L</code> Lirik · <code>F</code> Fokus · <code>M</code> Mute.
            </div>
            <div style="border-top:1px solid var(--border);padding-top:10px;display:flex;flex-direction:column;gap:8px;">
              <div style="font-size:12px;font-weight:700;color:var(--text-primary);">Pustaka &amp; Cache Sementara</div>
              <div style="display:flex;gap:8px;flex-wrap:wrap;">
                <button type="button" class="secondary-btn" data-action="export-library-json">Ekspor JSON v1</button>
                <button type="button" class="secondary-btn" data-action="import-library-json">Impor JSON v1</button>
                <button type="button" class="secondary-btn" data-action="clear-temp-cache">Bersihkan Cache (${this.catalogCache.size})</button>
              </div>
              <div style="font-size:11px;color:var(--text-muted);">
                Ekspor tidak menyertakan API key, token, atau path lokal. Bersihkan cache tidak menghapus unduhan offline.
              </div>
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
                  : this.view === 'recall'
                    ? this.renderRecallView()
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
        <div class="workspace ${this.rightPanelCollapsed ? 'right-collapsed' : ''}">
          <aside class="sidebar">
            <div class="brand-row">
              <div class="brand-mark">${icons.enwaveLogo(30)}</div>
              <div class="brand-name">ENWave</div>
            </div>

            <nav class="nav-group">
              <button class="nav-btn ${this.view === 'home' || this.view === 'catalog' ? 'active' : ''}" data-action="nav" data-val="home">${icons.home(18)}<span>Beranda</span></button>
              <button class="nav-btn ${this.view === 'search' ? 'active' : ''}" data-action="nav" data-val="search">${icons.search(18)}<span>Cari</span></button>
              <button class="nav-btn ${this.view === 'library' ? 'active' : ''}" data-action="nav" data-val="library">${icons.library(18)}<span>Pustaka</span></button>
              <button class="nav-btn ${this.view === 'favorites' ? 'active' : ''}" data-action="nav" data-val="favorites">${icons.heart(17, this.view === 'favorites')}<span>Lagu Disukai</span>${this.favorites.length > 0 ? `<span class="nav-count">${this.favorites.length}</span>` : ''}</button>
              <button class="nav-btn ${this.view === 'recent' ? 'active' : ''}" data-action="nav" data-val="recent">${icons.clock(18)}<span>Terakhir Diputar</span>${this.historyEntries.length > 0 ? `<span class="nav-count">${this.historyEntries.length}</span>` : ''}</button>
              <button class="nav-btn ${this.view === 'downloads' ? 'active' : ''}" data-action="nav" data-val="downloads">${icons.download(17)}<span>Unduhan Offline</span>${this.offlineTracks.length > 0 ? `<span class="nav-count">${this.offlineTracks.length}</span>` : ''}</button>
              <button class="nav-btn ${this.view === 'recall' ? 'active' : ''}" data-action="nav" data-val="recall">${icons.sliders(17)}<span>Recall</span></button>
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
                <div class="brand-mark" style="width:26px;height:26px;">${icons.enwaveLogo(26)}</div>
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
                <button class="icon-btn ${!this.rightPanelCollapsed ? 'active' : ''}" data-action="toggle-right-panel" title="${this.rightPanelCollapsed ? 'Buka Panel Kanan' : 'Lipat Panel Kanan'}" aria-label="Panel Kanan">${icons.panelRight(18)}</button>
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
