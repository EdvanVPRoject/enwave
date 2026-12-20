import type { QueueEntry } from '../types.ts';

export interface AudioPrefetchPolicy {
  preferredQuality: 'max' | 'high' | 'standard';
  isMeteredOrConstrained: boolean;
  isOffline: boolean;
  effectiveAutoPlayEnabled: boolean;
}

export interface AudioPrefetchPlan {
  shouldPrefetchAudio: boolean;
  targetEntryId: string | null;
  targetTrackId: string | null;
  reason: string;
}

/**
 * B3: Decouples recommendation metadata fetches from bounded next-track audio prefetching.
 * - Never loads a full playlist (max 1 next audio track at a time).
 * - Respects data-saver ('standard'), constrained/metered network, and offline status.
 * - When autoplay is OFF, NEVER prefetches autoplay audio; only prepares an explicit user-chosen MANUAL/COLLECTION next track.
 * - Cancels in-flight audio prefetch immediately on queue changes and tracks measurable cancellation counts.
 */
export class DesktopPrefetchBudgetController {
  public activeEntryId: string | null = null;
  public activeTrackId: string | null = null;
  public activeGeneration = -1;
  public startedCount = 0;
  public cancelledCount = 0;
  private activeAbort: AbortController | null = null;

  public evaluate(upcoming: QueueEntry[], policy: AudioPrefetchPolicy): AudioPrefetchPlan {
    if (policy.isOffline) {
      return {
        shouldPrefetchAudio: false,
        targetEntryId: null,
        targetTrackId: null,
        reason: 'Offline: prefetch audio dinonaktifkan',
      };
    }
    if (policy.preferredQuality === 'standard' || policy.isMeteredOrConstrained) {
      return {
        shouldPrefetchAudio: false,
        targetEntryId: null,
        targetTrackId: null,
        reason: 'Hemat data / jaringan terbatas: prioritaskan lagu aktif',
      };
    }
    const next = upcoming[0];
    if (!next) {
      return {
        shouldPrefetchAudio: false,
        targetEntryId: null,
        targetTrackId: null,
        reason: 'Tidak ada lagu berikutnya',
      };
    }
    if (next.track.isLive || next.track.source === 'youtube' || next.track.source === 'offline') {
      return {
        shouldPrefetchAudio: false,
        targetEntryId: null,
        targetTrackId: null,
        reason: 'Sumber berikutnya tidak memerlukan prefetch HTTP',
      };
    }
    if (next.origin === 'autoplay' && !policy.effectiveAutoPlayEnabled) {
      return {
        shouldPrefetchAudio: false,
        targetEntryId: null,
        targetTrackId: null,
        reason: 'Auto-play nonaktif: tidak memuat audio rekomendasi',
      };
    }
    return {
      shouldPrefetchAudio: true,
      targetEntryId: next.queueEntryId,
      targetTrackId: next.track.id,
      reason:
        next.origin === 'autoplay'
          ? 'Siapkan maksimal 1 lagu otomatis berikutnya'
          : 'Siapkan maksimal 1 lagu pilihan pengguna berikutnya',
    };
  }

  public reconcile(opts: {
    queueGeneration: number;
    upcoming: QueueEntry[];
    policy: AudioPrefetchPolicy;
    onStart?: (entry: QueueEntry, signal: AbortSignal) => void;
    onCancel?: (entryId: string) => void;
  }): AudioPrefetchPlan {
    const plan = this.evaluate(opts.upcoming, opts.policy);
    if (!plan.shouldPrefetchAudio || !plan.targetEntryId) {
      this.cancelActive(opts.onCancel);
      return plan;
    }

    if (this.activeEntryId === plan.targetEntryId && this.activeGeneration === opts.queueGeneration) {
      return plan;
    }

    this.cancelActive(opts.onCancel);
    const target = opts.upcoming.find((e) => e.queueEntryId === plan.targetEntryId);
    if (!target) return plan;

    const ac = new AbortController();
    this.activeAbort = ac;
    this.activeEntryId = target.queueEntryId;
    this.activeTrackId = target.track.id;
    this.activeGeneration = opts.queueGeneration;
    this.startedCount += 1;
    opts.onStart?.(target, ac.signal);
    return plan;
  }

  public cancelActive(onCancel?: (entryId: string) => void): boolean {
    if (!this.activeEntryId) return false;
    const prevId = this.activeEntryId;
    this.activeEntryId = null;
    this.activeTrackId = null;
    this.activeGeneration = -1;
    if (this.activeAbort) {
      try {
        this.activeAbort.abort();
      } catch {
        // ignore
      }
      this.activeAbort = null;
    }
    this.cancelledCount += 1;
    onCancel?.(prevId);
    return true;
  }

  public markCompleted(entryId: string): void {
    if (this.activeEntryId === entryId) {
      this.activeEntryId = null;
      this.activeTrackId = null;
      this.activeAbort = null;
    }
  }
}
