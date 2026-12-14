export type TrackSource =
  | 'audius'
  | 'archive_flac'
  | 'radio_flac'
  | 'itunes_preview'
  | 'youtube'
  | 'offline';

export interface TrackItem {
  id: string;
  source: TrackSource;
  title: string;
  artist: string;
  album: string | null;
  artworkUrl: string | null;
  streamUrl: string;
  downloadUrl: string | null;
  canDownload: boolean;
  formatLabel: string;
  durationMs: number | null;
  isLive: boolean;
  fileExt: string | null;
  category?: string | null;
  releaseYear?: number | null;
}

export interface OfflineTrackRecord {
  track: TrackItem;
  localFilePath: string;
  localArtworkPath: string | null;
  syncedLyrics: string | null;
  fileSizeBytes: number;
  sampleRateHz: number | null;
  bitDepth: number | null;
  downloadedAt: string;
}

export interface LyricsResult {
  trackName: string;
  artistName: string;
  syncedLyrics: string | null;
  plainLyrics: string | null;
}

export interface DownloadProgressEvent {
  trackId: string;
  title: string;
  status: 'queued' | 'downloading' | 'completed' | 'failed';
  bytesDownloaded: number;
  totalBytes: number | null;
  error: string | null;
}

export type DeviceKind = 'desktop' | 'mobile' | 'web';

export interface DeviceInfo {
  id: string;
  name: string;
  kind: DeviceKind;
  lastSeenEpochMs: number;
}

export interface EqSettings {
  presetName: string;
  bandsDb: number[];
}

export type RepeatMode = 'off' | 'all' | 'one';

export interface PlaylistSummary {
  id: string;
  name: string;
  trackCount: number;
  coverUrl: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface PlaylistDetail {
  id: string;
  name: string;
  tracks: TrackItem[];
  createdAt: string;
  updatedAt: string;
}

export interface PlayHistoryEntry {
  track: TrackItem;
  lastPlayedAt: string;
  playCount: number;
}

export interface SyncState {
  activeOutputDeviceId: string | null;
  currentTrack: TrackItem | null;
  isPlaying: boolean;
  positionMs: number;
  updatedAtEpochMs: number;
  volume: number;
  queue: TrackItem[];
  devices: DeviceInfo[];
  eq: EqSettings;
  shuffle?: boolean;
  repeatMode?: RepeatMode;
  historyStack?: TrackItem[];
}

export interface AppSettings {
  youtubeApiKey: string;
  preferredQuality: string;
  deviceName: string;
}

export interface PairInfo {
  lanIp: string;
  port: number;
  connectUrl: string;
  qrSvg: string;
}

export interface CatalogDetail {
  slug: string;
  title: string;
  subtitle: string;
  coverUrl: string | null;
  tracks: TrackItem[];
}

export interface LyricWord {
  text: string;
  startMs: number;
  endMs: number;
}

export interface LyricLine {
  timeMs: number;
  endMs: number;
  text: string;
  words: LyricWord[];
}

declare global {
  interface Window {
    __enwaveHandleBack?: () => 'CONSUMED' | 'EXIT';
    EnwaveNative?: {
      playNativeAudio: (
        url: string,
        title: string,
        artist: string,
        artworkUrl: string,
        startPosMs: number,
        durationMs: number,
        shouldPlay: boolean,
      ) => void;
      stopNativeAudio: () => void;
      setNativePlaying: (playing: boolean) => void;
      seekNative: (positionMs: number) => void;
      setNativeVolume: (volume: number) => void;
      setNativeEq: (bandsCsv: string) => void;
      setNativeSleepTimer: (minutes: number) => void;
      updateLyric: (line: string) => void;
      updateLyricTiming?: (line: string, startMs: number, endMs: number) => void;
      setNativeLyrics?: (lrcJson: string, offsetMs: number) => void;
      setNativeLyricOffset?: (offsetMs: number) => void;
      setNativeQualityBadge?: (label: string) => void;
      updateQueuePreview?: (prevTitle: string, nextTitle: string) => void;
      updateQueueDetails?: (
        prevTitle: string,
        prevArtist: string,
        prevArtwork: string,
        prevUrl: string,
        prevDurationMs: number,
        nextTitle: string,
        nextArtist: string,
        nextArtwork: string,
        nextUrl: string,
        nextDurationMs: number,
      ) => void;
      updateMedia: (
        title: string,
        artist: string,
        artworkUrl: string,
        isPlaying: boolean,
        positionMs: number,
        durationMs: number,
        isYoutube: boolean,
      ) => void;
      clearMedia: () => void;
    };
  }
}
