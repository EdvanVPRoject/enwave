import type { TrackItem } from '../types.ts';
import { EQ_BAND_FREQS, getHonestAudioLabel, resolvePlaybackUrl } from '../utils/syncLogic.ts';
import {
  clampCrossfadeSec,
  computeNormalizationGain,
  type InspectedAudioFormat,
  type NormalizationDecision,
  planCrossfadeTransition,
} from '../utils/audioProcessing.ts';

export interface PlayerCallbacks {
  onSeek?: (positionMs: number) => void;
  onTimeUpdate: (positionMs: number, durationMs: number | null) => void;
  onEnded: () => void;
  onError: (msg: string) => void;
  onRemotePlayPause: (isPlaying: boolean, positionMs: number) => void;
  onRemoteNext: () => void;
  onRemotePrev: (positionMs: number) => void;
  onRemoteSeek: (positionMs: number) => void;
  onNativeAutoSwitched?: (direction: 'next' | 'prev') => void;
  onSleepExpired?: () => void;
  onExpandMiniVideo?: () => void;
  getNextTrackForCrossfade?: () => { track: TrackItem; url: string } | null;
  isSleepEndOfTrackActive?: () => boolean;
  onDualSourceCrossfadeCommitted?: (nextTrack: TrackItem) => void;
}

export class WebAudioPlayerEngine {
  private decks: [HTMLAudioElement, HTMLAudioElement];
  private activeDeckIdx: 0 | 1 = 0;
  private get audio(): HTMLAudioElement {
    return this.decks[this.activeDeckIdx];
  }
  private ctx: AudioContext | null = null;
  private sourceNodes: [MediaElementAudioSourceNode | null, MediaElementAudioSourceNode | null] = [null, null];
  private deckGains: [GainNode | null, GainNode | null] = [null, null];
  private filters: BiquadFilterNode[] = [];
  private analyser: AnalyserNode | null = null;
  private compressor: DynamicsCompressorNode | null = null;
  private normalizationGainNode: GainNode | null = null;
  private gainNode: GainNode | null = null;
  private spectrumBuf: Uint8Array<ArrayBuffer> = new Uint8Array(new ArrayBuffer(64));
  private activeTrack: TrackItem | null = null;
  private isOutputActive = true;
  private isPlayingState = false;
  private targetVolume = 0.85;
  private crossfadeSec = 0;
  private crossfadeInProgress = false;
  private crossfadeTimer: number | null = null;
  private volumeNormalizationEnabled = false;
  private currentAudioFormat: InspectedAudioFormat | null = null;
  private currentNormalizationDecision: NormalizationDecision = computeNormalizationGain({
    enabled: false,
  });
  private activeOutputLabel = 'Output Default';
  private activeOutputId = 'default';
  private nativePosMs = 0;
  private nativePosAnchorPerfMs = 0;
  private callbacks: PlayerCallbacks;

  // Persistent singleton YouTube portal mounted directly on document.body (NEVER reloaded on UI re-render!)
  private ytPortal: HTMLDivElement;
  private ytIframe: HTMLIFrameElement | null = null;
  private ytCurrentRef = '';
  private ytSlotSelector = '';
  private ytPosMs = 0;
  private ytDurMs = 0;
  private ytReceivedTelemetry = false;
  private ytWallLastTickMs = 0;
  private ytLastNativePushMs = 0;
  private ytPortalRafId: number | null = null;

  constructor(callbacks: PlayerCallbacks) {
    this.callbacks = callbacks;
    const deckA = new Audio();
    const deckB = new Audio();
    deckA.crossOrigin = 'anonymous';
    deckA.preload = 'auto';
    deckB.crossOrigin = 'anonymous';
    deckB.preload = 'auto';
    this.decks = [deckA, deckB];

    const existingPortal = document.getElementById('enwave-yt-portal') as HTMLDivElement | null;
    if (existingPortal) {
      this.ytPortal = existingPortal;
    } else {
      this.ytPortal = document.createElement('div');
      this.ytPortal.id = 'enwave-yt-portal';
      this.ytPortal.className = 'yt-portal hidden';
      document.body.appendChild(this.ytPortal);
    }

    this.decks.forEach((deck, deckIdx) => {
      deck.addEventListener('seeking', () => {
        if (deckIdx === this.activeDeckIdx) this.callbacks.onSeek?.(deck.currentTime * 1000);
      });
      deck.addEventListener('timeupdate', () => {
        if (deckIdx !== this.activeDeckIdx) return;
        if (!this.isOutputActive || this.hasNativeAndroidAudio()) return;
        const posMs = Math.floor(deck.currentTime * 1000);
        const dur = Number.isFinite(deck.duration)
          ? Math.floor(deck.duration * 1000)
          : this.activeTrack?.durationMs ?? null;
        this.callbacks.onTimeUpdate(posMs, dur);
        if (dur && dur > 0) {
          this.maybeStartDualDeckCrossfade(posMs, dur);
        }
      });

      deck.addEventListener('play', () => {
        if (deckIdx !== this.activeDeckIdx) return;
        this.isPlayingState = true;
        this.syncWebMediaSessionState();
      });

      deck.addEventListener('pause', () => {
        if (deckIdx !== this.activeDeckIdx) return;
        this.isPlayingState = false;
        this.syncWebMediaSessionState();
      });

      deck.addEventListener('ended', () => {
        if (deckIdx !== this.activeDeckIdx) return;
        if (this.crossfadeInProgress) return;
        if (this.isOutputActive && !this.hasNativeAndroidAudio()) {
          this.callbacks.onEnded();
        }
      });

      deck.addEventListener('error', () => {
        if (deckIdx !== this.activeDeckIdx) {
          this.cancelActiveCrossfade();
          return;
        }
        if (
          this.isOutputActive &&
          !this.hasNativeAndroidAudio() &&
          this.activeTrack &&
          this.activeTrack.source !== 'youtube' &&
          deck.getAttribute('src')
        ) {
          this.cancelActiveCrossfade();
          this.callbacks.onError('Gagal memutar stream audio. Coba trek lain atau periksa koneksi.');
        }
      });
    });

    this.setupMediaSessionHandlers();
    this.setupNativeAndroidListeners();
    this.setupYoutubeMessageListener();
    this.startPortalAndYoutubeClockLoop();
    void this.refreshOutputDeviceInfo();
  }

  public hasNativeAndroidAudio(): boolean {
    return typeof window !== 'undefined' && typeof window.EnwaveNative?.playNativeAudio === 'function';
  }

  public static resolveNativeAndroidUrl(
    track: TrackItem | null | undefined,
    serverOrigin: string,
    offlineIds: Set<string>,
  ): string {
    if (!track || track.source === 'youtube') return '';
    const origin = serverOrigin.replace(/\/$/, '');
    if (track.source === 'offline' || offlineIds.has(track.id)) {
      return `${origin}/api/offline/file?id=${encodeURIComponent(track.id)}`;
    }
    if (track.streamUrl.startsWith('/')) {
      return `${origin}${track.streamUrl}`;
    }
    return track.streamUrl;
  }

  private setupNativeAndroidListeners(): void {
    window.addEventListener('enwave-native-media', (ev: Event) => {
      const custom = ev as CustomEvent<{ action?: string; positionMs?: number }>;
      const action = custom.detail?.action;
      const pos = this.getCurrentPositionMs();
      if (action === 'play') {
        this.callbacks.onRemotePlayPause(true, pos);
      } else if (action === 'pause') {
        this.callbacks.onRemotePlayPause(false, pos);
      } else if (action === 'next') {
        this.callbacks.onRemoteNext();
      } else if (action === 'prev') {
        this.callbacks.onRemotePrev(pos);
      } else if (action === 'auto_next' || action === 'sync_next') {
        this.callbacks.onNativeAutoSwitched?.('next');
      } else if (action === 'auto_prev' || action === 'sync_prev') {
        this.callbacks.onNativeAutoSwitched?.('prev');
      } else if (
        action === 'seek' &&
        typeof custom.detail?.positionMs === 'number' &&
        custom.detail.positionMs >= 0
      ) {
        this.callbacks.onRemoteSeek(custom.detail.positionMs);
      } else if (action === 'ended') {
        this.callbacks.onEnded();
      } else if (action === 'sleep_expired') {
        this.callbacks.onSleepExpired?.();
      } else if (action === 'error') {
        this.callbacks.onError('Gagal memutar audio. Coba trek lain atau periksa jaringan.');
      }
    });

    window.addEventListener('enwave-resume-youtube', () => {
      if (this.activeTrack?.source === 'youtube' && this.isOutputActive) {
        this.postYoutubeCommand('playVideo');
        this.callbacks.onRemotePlayPause(true, this.getCurrentPositionMs());
        window.setTimeout(() => {
          if (this.activeTrack?.source === 'youtube' && this.isPlayingState) {
            this.postYoutubeCommand('playVideo');
          }
        }, 450);
      }
    });

    window.addEventListener('enwave-native-time', (ev: Event) => {
      const custom = ev as CustomEvent<{
        positionMs?: number;
        durationMs?: number;
        isPlaying?: boolean;
      }>;
      const pos = Number(custom.detail?.positionMs ?? 0);
      const dur = Number(custom.detail?.durationMs ?? 0);
      this.nativePosMs = pos;
      this.nativePosAnchorPerfMs = performance.now();
      if (typeof custom.detail?.isPlaying === 'boolean') {
        this.isPlayingState = custom.detail.isPlaying;
      }
      this.callbacks.onTimeUpdate(pos, dur > 0 ? dur : this.activeTrack?.durationMs ?? null);
    });
  }

  private setupYoutubeMessageListener(): void {
    window.addEventListener('message', (ev: MessageEvent) => {
      if (!this.ytIframe || this.activeTrack?.source !== 'youtube') return;
      if (typeof ev.origin === 'string' && !ev.origin.includes('youtube')) return;
      if (typeof ev.data !== 'string') return;
      try {
        const msg = JSON.parse(ev.data) as {
          event?: string;
          info?: { currentTime?: number; duration?: number; playerState?: number } | number;
        };
        if (msg.event === 'infoDelivery' && msg.info && typeof msg.info === 'object') {
          if (typeof msg.info.currentTime === 'number' && Number.isFinite(msg.info.currentTime)) {
            this.ytReceivedTelemetry = true;
            this.ytPosMs = Math.max(0, Math.floor(msg.info.currentTime * 1000));
            this.ytWallLastTickMs = Date.now();
          }
          if (typeof msg.info.duration === 'number' && msg.info.duration > 0) {
            this.ytDurMs = Math.floor(msg.info.duration * 1000);
          }
          const durOut = this.ytDurMs || this.activeTrack.durationMs || null;
          this.callbacks.onTimeUpdate(this.ytPosMs, durOut);
          this.throttledNativeYoutubeSync();

          if (msg.info.playerState === 0) {
            this.callbacks.onEnded();
          } else if (msg.info.playerState === 1 && !this.isPlayingState) {
            this.isPlayingState = true;
            this.callbacks.onRemotePlayPause(true, this.ytPosMs);
          } else if (msg.info.playerState === 2 && this.isPlayingState) {
            this.isPlayingState = false;
            this.callbacks.onRemotePlayPause(false, this.ytPosMs);
          }
        } else if (msg.event === 'onStateChange' && typeof msg.info === 'number') {
          if (msg.info === 0) {
            this.callbacks.onEnded();
          } else if (msg.info === 1 && !this.isPlayingState) {
            this.isPlayingState = true;
            this.callbacks.onRemotePlayPause(true, this.ytPosMs);
          } else if (msg.info === 2 && this.isPlayingState) {
            this.isPlayingState = false;
            this.callbacks.onRemotePlayPause(false, this.ytPosMs);
          }
        }
      } catch {
        // ignore non-JSON postMessages
      }
    });
  }

  private throttledNativeYoutubeSync(): void {
    const now = Date.now();
    if (now - this.ytLastNativePushMs < 3500 || !this.activeTrack) return;
    this.ytLastNativePushMs = now;
    try {
      window.EnwaveNative?.updateMedia(
        this.activeTrack.title,
        this.activeTrack.artist,
        this.activeTrack.artworkUrl ?? '',
        this.isPlayingState,
        this.ytPosMs,
        this.ytDurMs || this.activeTrack.durationMs || 0,
        true,
      );
    } catch {
      // ignore outside Android
    }
  }

  private ensurePortalRafLoop(): void {
    if (this.ytPortalRafId !== null) return;
    const syncLoop = () => {
      if (!this.ytIframe || this.ytPortal.classList.contains('hidden')) {
        this.ytPortalRafId = null;
        return;
      }
      this.repositionYoutubePortal();
      this.ytPortalRafId = requestAnimationFrame(syncLoop);
    };
    this.ytPortalRafId = requestAnimationFrame(syncLoop);
  }

  private stopPortalRafLoop(): void {
    if (this.ytPortalRafId !== null) {
      cancelAnimationFrame(this.ytPortalRafId);
      this.ytPortalRafId = null;
    }
  }

  private startPortalAndYoutubeClockLoop(): void {
    // Wall-clock fallback + handshake keepalive so YouTube timer NEVER freezes at 0:00 in foreground!
    window.setInterval(() => {
      if (!this.isOutputActive || this.activeTrack?.source !== 'youtube' || !this.ytIframe) {
        return;
      }
      // Never fabricate background playback ticks when WebView is hidden (YouTube stops in background)
      if (document.visibilityState === 'hidden') {
        this.ytWallLastTickMs = 0;
        return;
      }
      if (!this.ytReceivedTelemetry) {
        this.sendYoutubeListeningHandshake();
      }
      if (this.isPlayingState) {
        const now = Date.now();
        if (this.ytWallLastTickMs > 0 && now - this.ytWallLastTickMs >= 900) {
          const delta = now - this.ytWallLastTickMs;
          this.ytWallLastTickMs = now;
          const dur = this.ytDurMs || this.activeTrack.durationMs || 0;
          this.ytPosMs = dur > 0 ? Math.min(dur, this.ytPosMs + delta) : this.ytPosMs + delta;
          this.callbacks.onTimeUpdate(this.ytPosMs, dur || null);
          this.throttledNativeYoutubeSync();
        } else if (this.ytWallLastTickMs === 0) {
          this.ytWallLastTickMs = now;
        }
      } else {
        this.ytWallLastTickMs = 0;
      }
    }, 1000);
  }

  private sendYoutubeListeningHandshake(): void {
    if (!this.ytIframe?.contentWindow) return;
    try {
      this.ytIframe.contentWindow.postMessage(
        JSON.stringify({ event: 'listening', id: 1, channel: 'widget' }),
        '*',
      );
      this.ytIframe.contentWindow.postMessage(
        JSON.stringify({ event: 'command', func: 'addEventListener', args: ['onStateChange'] }),
        '*',
      );
    } catch {
      // ignore
    }
  }

  private repositionYoutubePortal(): void {
    if (
      !this.ytIframe ||
      !this.activeTrack ||
      this.activeTrack.source !== 'youtube' ||
      !this.isOutputActive
    ) {
      this.ytPortal.classList.add('hidden');
      return;
    }

    this.ytPortal.classList.remove('hidden');

    const slot = this.ytSlotSelector ? document.querySelector<HTMLElement>(this.ytSlotSelector) : null;
    if (slot) {
      const rect = slot.getBoundingClientRect();
      const visible =
        rect.width >= 80 &&
        rect.height >= 60 &&
        rect.top >= 4 &&
        rect.bottom <= window.innerHeight - 4 &&
        rect.right > 0 &&
        rect.left < window.innerWidth;
      if (visible) {
        this.ytPortal.classList.remove('audio-parked');
        this.ytPortal.style.transform = `translate3d(${Math.round(rect.left)}px, ${Math.round(rect.top)}px, 0)`;
        this.ytPortal.style.width = `${Math.round(rect.width)}px`;
        this.ytPortal.style.height = `${Math.round(rect.height)}px`;
        return;
      }
    }

    // Audio-only UX: never cover browsing screens with a floating video popup!
    this.ytPortal.classList.add('audio-parked');
    this.ytPortal.style.transform = 'translate3d(-9999px, 0, 0)';
    this.ytPortal.style.width = '220px';
    this.ytPortal.style.height = '124px';
  }

  public syncYoutubeSlot(slotSelector: string, track: TrackItem | null): void {
    this.ytSlotSelector = slotSelector;

    if (!track || track.source !== 'youtube' || !this.isOutputActive) {
      this.clearYoutube();
      return;
    }

    const rawRef = track.streamUrl;
    if (!this.ytIframe || this.ytCurrentRef !== rawRef) {
      this.mountSingleYoutubeIframe(rawRef, track.durationMs ?? 0);
    }
    this.repositionYoutubePortal();
    this.ensurePortalRafLoop();
  }

  private mountSingleYoutubeIframe(rawRef: string, durationHintMs: number): void {
    this.clearYoutube();
    this.ytPosMs = 0;
    this.ytDurMs = durationHintMs;
    this.ytReceivedTelemetry = false;
    this.ytWallLastTickMs = Date.now();

    const iframe = document.createElement('iframe');
    iframe.dataset.videoId = rawRef;
    iframe.referrerPolicy = 'strict-origin-when-cross-origin';
    const originParam = window.location.origin.startsWith('http')
      ? `&origin=${encodeURIComponent(window.location.origin)}`
      : '';
    // Disable YouTube native controls/overlays so only ENWave's unified audio controls exist!
    const cleanParams = `autoplay=1&controls=0&disablekb=1&fs=0&iv_load_policy=3&modestbranding=1&enablejsapi=1&playsinline=1&rel=0${originParam}`;
    if (rawRef.startsWith('playlist:')) {
      const listId = encodeURIComponent(rawRef.slice('playlist:'.length));
      iframe.src = `https://www.youtube.com/embed/videoseries?list=${listId}&${cleanParams}`;
    } else {
      const videoId = encodeURIComponent(rawRef);
      iframe.src = `https://www.youtube.com/embed/${videoId}?${cleanParams}`;
    }
    iframe.allow = 'autoplay; encrypted-media';
    iframe.className = 'yt-embed-frame';
    iframe.addEventListener('load', () => {
      this.sendYoutubeListeningHandshake();
    });

    // Transparent non-intrusive shield prevents YouTube's built-in pause/play overlay from clashing
    const shield = document.createElement('div');
    shield.className = 'yt-audio-shield';

    this.ytPortal.innerHTML = '';
    this.ytPortal.appendChild(iframe);
    this.ytPortal.appendChild(shield);
    this.ytPortal.classList.remove('hidden');

    this.ytIframe = iframe;
    this.ytCurrentRef = rawRef;
    this.ensurePortalRafLoop();
  }

  private postYoutubeCommand(func: string, args: unknown[] = []): void {
    if (!this.ytIframe?.contentWindow) return;
    try {
      this.ytIframe.contentWindow.postMessage(
        JSON.stringify({ event: 'command', func, args }),
        '*',
      );
    } catch {
      // ignore
    }
  }

  private clearYoutube(): void {
    this.stopPortalRafLoop();
    if (this.ytIframe) {
      try {
        this.ytIframe.src = 'about:blank';
      } catch {
        // ignore
      }
      this.ytIframe = null;
    }
    this.ytCurrentRef = '';
    this.ytPosMs = 0;
    this.ytDurMs = 0;
    this.ytReceivedTelemetry = false;
    this.ytWallLastTickMs = 0;
    this.ytPortal.innerHTML = '';
    this.ytPortal.classList.add('hidden');
    this.ytPortal.classList.remove('audio-parked');
  }

  private stopHtmlAudioCompletely(): void {
    this.cancelActiveCrossfade();
    this.decks.forEach((d) => {
      d.pause();
      if (d.getAttribute('src')) {
        d.removeAttribute('src');
        d.load();
      }
    });
  }

  private ensureAudioGraph(): void {
    if (this.hasNativeAndroidAudio()) return;
    if (this.ctx) {
      if (this.ctx.state === 'suspended') {
        void this.ctx.resume();
      }
      return;
    }
    const AudioCtx =
      window.AudioContext ||
      (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    if (!AudioCtx) return;

    this.ctx = new AudioCtx();
    const srcA = this.ctx.createMediaElementSource(this.decks[0]);
    const srcB = this.ctx.createMediaElementSource(this.decks[1]);
    const gainA = this.ctx.createGain();
    const gainB = this.ctx.createGain();
    gainA.gain.value = this.activeDeckIdx === 0 ? 1 : 0;
    gainB.gain.value = this.activeDeckIdx === 1 ? 1 : 0;
    this.sourceNodes = [srcA, srcB];
    this.deckGains = [gainA, gainB];

    this.filters = EQ_BAND_FREQS.map((freq) => {
      const f = this.ctx!.createBiquadFilter();
      f.type = 'peaking';
      f.frequency.value = freq;
      f.Q.value = 1.4;
      f.gain.value = 0;
      return f;
    });
    this.analyser = this.ctx.createAnalyser();
    this.analyser.fftSize = 128;
    this.analyser.smoothingTimeConstant = 0.78;
    this.spectrumBuf = new Uint8Array(new ArrayBuffer(this.analyser.frequencyBinCount));

    // Transparent headroom safety limiter (prevents clipping without blind boost)
    this.compressor = this.ctx.createDynamicsCompressor();
    this.compressor.threshold.setValueAtTime(-0.5, this.ctx.currentTime);
    this.compressor.knee.setValueAtTime(3, this.ctx.currentTime);
    this.compressor.ratio.setValueAtTime(12, this.ctx.currentTime);
    this.compressor.attack.setValueAtTime(0.002, this.ctx.currentTime);
    this.compressor.release.setValueAtTime(0.1, this.ctx.currentTime);

    this.normalizationGainNode = this.ctx.createGain();
    this.applyNormalizationParams();

    this.gainNode = this.ctx.createGain();
    this.gainNode.gain.value = this.targetVolume;

    srcA.connect(gainA);
    srcB.connect(gainB);
    gainA.connect(this.filters[0]);
    gainB.connect(this.filters[0]);
    for (let i = 0; i < this.filters.length - 1; i += 1) {
      this.filters[i].connect(this.filters[i + 1]);
    }
    this.filters[this.filters.length - 1].connect(this.analyser);
    this.analyser.connect(this.compressor);
    this.compressor.connect(this.normalizationGainNode);
    this.normalizationGainNode.connect(this.gainNode);
    this.gainNode.connect(this.ctx.destination);
  }

  private applyNormalizationParams(): void {
    const fmt = this.currentAudioFormat;
    this.currentNormalizationDecision = computeNormalizationGain({
      enabled: this.volumeNormalizationEnabled,
      replayGainDb: fmt?.replaygainTrackGainDb,
      replayGainPeak: fmt?.replaygainTrackPeak,
      measuredRmsDbfs: fmt?.measuredRmsDbfs,
      measuredPeakLinear: fmt?.measuredPeakLinear,
    });
    if (this.ctx && this.normalizationGainNode) {
      const now = this.ctx.currentTime;
      this.normalizationGainNode.gain.cancelScheduledValues(now);
      this.normalizationGainNode.gain.setValueAtTime(
        this.currentNormalizationDecision.appliedLinearGain,
        now,
      );
    }
  }

  public setInspectedAudioFormat(fmt: InspectedAudioFormat | null): void {
    this.currentAudioFormat = fmt;
    this.applyNormalizationParams();
  }

  public getNormalizationDecision(): NormalizationDecision {
    return this.currentNormalizationDecision;
  }

  public getOutputSampleRateHz(): number | null {
    return this.ctx?.sampleRate ?? null;
  }

  public getOutputDeviceInfo(): { id: string; label: string } {
    return { id: this.activeOutputId, label: this.activeOutputLabel };
  }

  public async refreshOutputDeviceInfo(): Promise<{ id: string; label: string }> {
    try {
      if (typeof navigator !== 'undefined' && navigator.mediaDevices?.enumerateDevices) {
        const list = await navigator.mediaDevices.enumerateDevices();
        const outputs = list.filter((d) => d.kind === 'audiooutput');
        const chosen = outputs.find((d) => d.deviceId === 'default') ?? outputs[0];
        if (chosen) {
          this.activeOutputId = chosen.deviceId || 'default';
          this.activeOutputLabel = chosen.label?.trim() || 'Output Default';
        }
      }
    } catch {
      // keep default
    }
    return this.getOutputDeviceInfo();
  }

  public setCrossfadeSec(seconds: number): void {
    this.crossfadeSec = clampCrossfadeSec(seconds);
    if (this.crossfadeSec === 0) {
      this.cancelActiveCrossfade();
    }
  }

  public getCrossfadeSec(): number {
    return this.crossfadeSec;
  }

  public setCrossfadeEnabled(enabled: boolean): void {
    this.setCrossfadeSec(enabled ? (this.crossfadeSec > 0 ? this.crossfadeSec : 3) : 0);
  }

  public setVolumeNormalizationEnabled(enabled: boolean): void {
    this.volumeNormalizationEnabled = enabled;
    this.applyNormalizationParams();
  }

  public cancelActiveCrossfade(): void {
    if (this.crossfadeTimer !== null) {
      window.clearTimeout(this.crossfadeTimer);
      this.crossfadeTimer = null;
    }
    this.crossfadeInProgress = false;
    const inactiveIdx: 0 | 1 = this.activeDeckIdx === 0 ? 1 : 0;
    const inactiveDeck = this.decks[inactiveIdx];
    inactiveDeck.pause();
    if (inactiveDeck.getAttribute('src')) {
      inactiveDeck.removeAttribute('src');
      inactiveDeck.load();
    }
    if (this.ctx) {
      const now = this.ctx.currentTime;
      const activeGain = this.deckGains[this.activeDeckIdx];
      const inactiveGain = this.deckGains[inactiveIdx];
      if (activeGain) {
        activeGain.gain.cancelScheduledValues(now);
        activeGain.gain.setValueAtTime(1, now);
      }
      if (inactiveGain) {
        inactiveGain.gain.cancelScheduledValues(now);
        inactiveGain.gain.setValueAtTime(0, now);
      }
    }
  }

  private maybeStartDualDeckCrossfade(posMs: number, durMs: number): void {
    if (this.crossfadeSec <= 0 || this.crossfadeInProgress || !this.isPlayingState) return;
    if (!this.activeTrack || this.activeTrack.source === 'youtube' || this.activeTrack.isLive) return;
    if (this.callbacks.isSleepEndOfTrackActive?.()) return;
    const nextCandidate = this.callbacks.getNextTrackForCrossfade?.();
    if (!nextCandidate || nextCandidate.track.source === 'youtube' || nextCandidate.track.isLive) return;

    const plan = planCrossfadeTransition({
      requestedSec: this.crossfadeSec,
      currentDurationMs: durMs,
      nextDurationMs: nextCandidate.track.durationMs,
      isLive: Boolean(this.activeTrack.isLive),
      nextIsLive: Boolean(nextCandidate.track.isLive),
      sleepEndOfTrack: Boolean(this.callbacks.isSleepEndOfTrackActive?.()),
      deviceHandoff: !this.isOutputActive,
      dualSourceSupported: Boolean(this.ctx && this.deckGains[0] && this.deckGains[1]),
    });
    if (plan.mode !== 'dual_source_crossfade' || plan.effectiveMs <= 0) return;

    const remainingMs = durMs - posMs;
    if (remainingMs > plan.effectiveMs || remainingMs < 250) return;

    const overlapSec = Math.max(0.25, Math.min(plan.effectiveMs, remainingMs) / 1000);
    const outIdx = this.activeDeckIdx;
    const inIdx: 0 | 1 = outIdx === 0 ? 1 : 0;
    const outGain = this.deckGains[outIdx];
    const inGain = this.deckGains[inIdx];
    const inDeck = this.decks[inIdx];
    if (!this.ctx || !outGain || !inGain) return;

    this.crossfadeInProgress = true;
    inDeck.src = nextCandidate.url;
    inDeck.currentTime = 0;

    const now = this.ctx.currentTime;
    outGain.gain.cancelScheduledValues(now);
    outGain.gain.setValueAtTime(1, now);
    outGain.gain.linearRampToValueAtTime(0, now + overlapSec);

    inGain.gain.cancelScheduledValues(now);
    inGain.gain.setValueAtTime(0, now);
    inGain.gain.linearRampToValueAtTime(1, now + overlapSec);

    void inDeck.play().catch(() => {
      this.cancelActiveCrossfade();
    });

    this.crossfadeTimer = window.setTimeout(() => {
      if (!this.crossfadeInProgress) return;
      this.crossfadeTimer = null;
      this.crossfadeInProgress = false;
      const prevDeck = this.decks[outIdx];
      prevDeck.pause();
      if (prevDeck.getAttribute('src')) {
        prevDeck.removeAttribute('src');
        prevDeck.load();
      }
      this.activeDeckIdx = inIdx;
      this.activeTrack = nextCandidate.track;
      this.currentAudioFormat = null;
      this.applyNormalizationParams();
      this.updateMediaSession(nextCandidate.track);
      this.callbacks.onDualSourceCrossfadeCommitted?.(nextCandidate.track);
    }, Math.round(overlapSec * 1000));
  }

  public setNativeSleepTimer(minutes: number): void {
    try {
      window.EnwaveNative?.setNativeSleepTimer(minutes);
    } catch {
      // ignore outside Android
    }
  }

  public mediaDurationMs(): number | null {
    if (this.activeTrack?.source === 'youtube' || this.hasNativeAndroidAudio()) return null;
    return Number.isFinite(this.audio.duration) ? Math.round(this.audio.duration * 1000) : null;
  }

  public setOutputActive(active: boolean): void {
    this.isOutputActive = active;
    if (!active) {
      this.cancelActiveCrossfade();
      this.stopHtmlAudioCompletely();
      this.clearYoutube();
      try {
        window.EnwaveNative?.stopNativeAudio();
        window.EnwaveNative?.clearMedia();
      } catch {
        // ignore
      }
    }
  }

  private static qualityBadgeFor(track: TrackItem, offlineIds: Set<string>): string {
    return getHonestAudioLabel(track, offlineIds.has(track.id));
  }

  public async loadAndPlay(
    track: TrackItem,
    serverOrigin: string,
    offlineIds: Set<string>,
    startPosMs = 0,
    shouldPlay = true,
  ): Promise<void> {
    const sameTrack = this.activeTrack?.id === track.id;
    this.activeTrack = track;
    this.isPlayingState = shouldPlay;
    this.nativePosMs = startPosMs;
    this.nativePosAnchorPerfMs = 0;
    this.updateMediaSession(track);

    if (!this.isOutputActive) {
      this.stopHtmlAudioCompletely();
      this.clearYoutube();
      window.EnwaveNative?.stopNativeAudio();
      return;
    }

    const qBadge = WebAudioPlayerEngine.qualityBadgeFor(track, offlineIds);
    try {
      window.EnwaveNative?.setNativeQualityBadge?.(qBadge);
    } catch {
      // ignore outside Android
    }

    if (track.source === 'youtube') {
      this.stopHtmlAudioCompletely();
      this.ytPosMs = startPosMs;
      this.ytDurMs = track.durationMs ?? 0;
      this.ytWallLastTickMs = shouldPlay ? Date.now() : 0;
      try {
        window.EnwaveNative?.stopNativeAudio();
        window.EnwaveNative?.updateMedia(
          track.title,
          track.artist,
          track.artworkUrl ?? '',
          shouldPlay,
          startPosMs,
          track.durationMs ?? 0,
          true,
        );
      } catch {
        // ignore outside Android
      }
      return;
    }

    this.clearYoutube();
    const targetUrl = resolvePlaybackUrl(track, serverOrigin, offlineIds);

    if (this.hasNativeAndroidAudio()) {
      this.stopHtmlAudioCompletely();
      const nativeUrl =
        WebAudioPlayerEngine.resolveNativeAndroidUrl(track, serverOrigin, offlineIds) || targetUrl;
      try {
        window.EnwaveNative!.setNativeVolume(this.targetVolume);
        window.EnwaveNative!.playNativeAudio(
          nativeUrl,
          track.title,
          track.artist,
          track.artworkUrl ?? '',
          startPosMs,
          track.durationMs ?? 0,
          shouldPlay,
        );
      } catch {
        // ignore
      }
      return;
    }

    this.cancelActiveCrossfade();
    this.ensureAudioGraph();
    const isNewSource = !sameTrack || this.audio.src !== targetUrl;
    if (isNewSource) {
      this.currentAudioFormat = null;
      this.applyNormalizationParams();
      this.audio.src = targetUrl;
      this.audio.load();
    }
    if (!track.isLive && (startPosMs > 0 || !isNewSource)) {
      this.seekMs(startPosMs);
    }
    if (shouldPlay) {
      if (this.ctx && this.gainNode) {
        const now = this.ctx.currentTime;
        this.gainNode.gain.cancelScheduledValues(now);
        // Always start at full target volume (no fake 1-source fade when 0s gapless or manual track switch!)
        this.gainNode.gain.setValueAtTime(this.targetVolume, now);
      }
      try {
        await this.audio.play();
      } catch {
        // Autoplay may require first user gesture
      }
    } else {
      this.audio.pause();
    }
  }

  public setPlaying(playing: boolean): void {
    this.isPlayingState = playing;
    if (!this.isOutputActive) return;

    if (this.activeTrack?.source === 'youtube') {
      this.ytWallLastTickMs = playing ? Date.now() : 0;
      this.postYoutubeCommand(playing ? 'playVideo' : 'pauseVideo');
      try {
        window.EnwaveNative?.updateMedia(
          this.activeTrack.title,
          this.activeTrack.artist,
          this.activeTrack.artworkUrl ?? '',
          playing,
          this.getCurrentPositionMs(),
          this.ytDurMs || this.activeTrack.durationMs || 0,
          true,
        );
      } catch {
        // ignore
      }
      return;
    }

    if (this.hasNativeAndroidAudio()) {
      try {
        window.EnwaveNative?.setNativePlaying(playing);
      } catch {
        // ignore
      }
      return;
    }

    if (playing) {
      this.ensureAudioGraph();
      if (this.ctx && this.gainNode) {
        const now = this.ctx.currentTime;
        this.gainNode.gain.cancelScheduledValues(now);
        this.gainNode.gain.setValueAtTime(this.targetVolume, now);
      }
      void this.audio.play().catch(() => {});
    } else {
      this.cancelActiveCrossfade();
      this.audio.pause();
    }
  }

  public fadeOutAndPause(onDone: () => void): void {
    if (this.activeTrack?.source === 'youtube') {
      this.postYoutubeCommand('pauseVideo');
      onDone();
      return;
    }
    if (this.hasNativeAndroidAudio()) {
      window.EnwaveNative?.setNativePlaying(false);
      onDone();
      return;
    }
    if (this.ctx && this.gainNode && !this.audio.paused) {
      const now = this.ctx.currentTime;
      this.gainNode.gain.cancelScheduledValues(now);
      this.gainNode.gain.setValueAtTime(this.gainNode.gain.value, now);
      this.gainNode.gain.linearRampToValueAtTime(0.001, now + 1.5);
      window.setTimeout(() => {
        this.audio.pause();
        if (this.ctx && this.gainNode) {
          this.gainNode.gain.setValueAtTime(this.targetVolume, this.ctx.currentTime);
        }
        onDone();
      }, 1550);
    } else {
      this.audio.pause();
      onDone();
    }
  }

  public seekMs(ms: number): void {
    this.cancelActiveCrossfade();
    if (!this.isOutputActive || !this.activeTrack || this.activeTrack.isLive) return;
    const clampedMs = Math.max(0, ms);
    this.nativePosMs = clampedMs;
    if (this.activeTrack.source === 'youtube') {
      this.ytPosMs = clampedMs;
      this.ytWallLastTickMs = Date.now();
      this.postYoutubeCommand('seekTo', [clampedMs / 1000, true]);
      return;
    }
    if (this.hasNativeAndroidAudio()) {
      try {
        window.EnwaveNative?.seekNative(clampedMs);
      } catch {
        // ignore
      }
      return;
    }
    const sec = clampedMs / 1000;
    if (Number.isFinite(this.audio.duration) && this.audio.duration > 0) {
      this.audio.currentTime = Math.min(sec, this.audio.duration);
    } else {
      this.audio.currentTime = sec;
    }
  }

  public setVolume(vol: number): void {
    const clamped = Math.max(0, Math.min(1, vol));
    this.targetVolume = clamped;
    this.decks.forEach((d) => {
      d.volume = clamped;
    });
    if (this.gainNode && this.ctx) {
      this.gainNode.gain.setValueAtTime(clamped, this.ctx.currentTime);
    }
    if (this.activeTrack?.source === 'youtube') {
      this.postYoutubeCommand('setVolume', [Math.round(clamped * 100)]);
    }
    if (this.hasNativeAndroidAudio()) {
      try {
        window.EnwaveNative?.setNativeVolume(clamped);
      } catch {
        // ignore
      }
    }
  }

  public applyEq(bandsDb: number[]): void {
    if (this.hasNativeAndroidAudio()) {
      try {
        window.EnwaveNative?.setNativeEq(bandsDb.join(','));
      } catch {
        // ignore
      }
      return;
    }
    if (this.filters.length === 0) return;
    for (let i = 0; i < this.filters.length; i += 1) {
      this.filters[i].gain.value = bandsDb[i] ?? 0;
    }
  }

  public getSpectrumData(): Uint8Array {
    if (
      (this.hasNativeAndroidAudio() || this.activeTrack?.source === 'youtube') &&
      this.isPlayingState &&
      this.activeTrack
    ) {
      const t = performance.now() / 155;
      for (let i = 0; i < this.spectrumBuf.length; i += 1) {
        const wave = Math.sin(t + i * 0.45) * 0.4 + Math.cos(t * 1.35 - i * 0.25) * 0.35 + 0.45;
        this.spectrumBuf[i] = Math.max(18, Math.min(230, Math.floor(wave * 175)));
      }
      return this.spectrumBuf;
    }
    if (!this.analyser || !this.isOutputActive || this.audio.paused) {
      this.spectrumBuf.fill(0);
      return this.spectrumBuf;
    }
    this.analyser.getByteFrequencyData(this.spectrumBuf);
    return this.spectrumBuf;
  }

  public getCurrentPositionMs(): number {
    if (this.activeTrack?.source === 'youtube') {
      if (this.isPlayingState && this.ytWallLastTickMs > 0) {
        const delta = Math.max(0, Math.min(2500, Date.now() - this.ytWallLastTickMs));
        const dur = this.ytDurMs || this.activeTrack.durationMs || 0;
        const est = this.ytPosMs + delta;
        return dur > 0 ? Math.min(dur, est) : est;
      }
      return this.ytPosMs;
    }
    if (this.hasNativeAndroidAudio()) {
      if (this.isPlayingState && this.nativePosAnchorPerfMs > 0) {
        const delta = Math.max(0, Math.min(1800, performance.now() - this.nativePosAnchorPerfMs));
        const dur = this.activeTrack?.durationMs ?? 0;
        const est = this.nativePosMs + delta;
        return dur > 0 ? Math.min(dur, est) : est;
      }
      return this.nativePosMs;
    }
    return Math.floor(this.audio.currentTime * 1000);
  }

  public isPlayingNow(): boolean {
    return this.isPlayingState;
  }

  private syncWebMediaSessionState(): void {
    if ('mediaSession' in navigator) {
      try {
        navigator.mediaSession.playbackState = this.isPlayingState ? 'playing' : 'paused';
      } catch {
        // ignore
      }
    }
  }

  private updateMediaSession(track: TrackItem): void {
    if (!('mediaSession' in navigator)) return;
    navigator.mediaSession.metadata = new MediaMetadata({
      title: track.title,
      artist: track.artist,
      album: track.album ?? 'ENWave HD',
      artwork: track.artworkUrl
        ? [{ src: track.artworkUrl, sizes: '512x512', type: 'image/jpeg' }]
        : [],
    });
  }

  private setupMediaSessionHandlers(): void {
    if (!('mediaSession' in navigator)) return;
    try {
      navigator.mediaSession.setActionHandler('play', () => {
        this.callbacks.onRemotePlayPause(true, this.getCurrentPositionMs());
      });
      navigator.mediaSession.setActionHandler('pause', () => {
        this.callbacks.onRemotePlayPause(false, this.getCurrentPositionMs());
      });
      navigator.mediaSession.setActionHandler('nexttrack', () => {
        this.callbacks.onRemoteNext();
      });
      navigator.mediaSession.setActionHandler('previoustrack', () => {
        this.callbacks.onRemotePrev(this.getCurrentPositionMs());
      });
      navigator.mediaSession.setActionHandler('seekto', (details) => {
        if (typeof details.seekTime === 'number') {
          this.callbacks.onRemoteSeek(Math.floor(details.seekTime * 1000));
        }
      });
    } catch {
      // Ignore unsupported media session actions
    }
  }
}
