import type { QueueOrigin, TrackItem } from '../types.ts';

export type EndReason = 'completed' | 'skipped' | 'replaced' | 'stopped' | 'failed';
export interface ListeningEvent {
  trackId: string;
  artist: string;
  title: string;
  category?: string | null;
  workKey: string | null;
  origin: QueueOrigin;
  durationMs: number;
  activePlayedMs: number;
  endedAtEpochMs: number;
  vibe: string;
  endReason: EndReason;
}

// Count only progress observed on the active media clock. A seek, stall or
// background timer gap cannot add more time than the recording actually advanced.
export class ListeningTracker {
  private current: Omit<ListeningEvent, 'endedAtEpochMs' | 'endReason'> | null = null;
  private anchor: { position: number; at: number } | null = null;

  get active(): boolean {
    return this.current !== null;
  }

  start(track: TrackItem, origin: QueueOrigin, position: number, now: number): void {
    this.current = {
      trackId: track.id, artist: track.artist, title: track.title,
      category: track.category, workKey: track.workKey || null,
      origin, durationMs: track.durationMs ?? 0, activePlayedMs: 0, vibe: 'UNKNOWN',
    };
    this.anchor = { position, at: now };
  }

  progress(position: number, duration: number | null, now: number): void {
    if (!this.current || !Number.isFinite(position)) return;
    if (duration && Number.isFinite(duration)) this.current.durationMs = Math.round(duration);
    if (this.anchor) {
      const delta = position - this.anchor.position;
      const elapsed = Math.max(0, now - this.anchor.at);
      if (delta > 0 && delta <= elapsed + 500) {
        this.current.activePlayedMs += Math.min(delta, elapsed + 50);
      }
    }
    this.anchor = { position, at: now };
  }

  reanchor(position: number, now: number): void {
    this.anchor = { position, at: now };
  }

  clear(): void {
    this.current = null;
    this.anchor = null;
  }

  finish(endReason: EndReason, endedAtEpochMs: number): ListeningEvent | null {
    const session = this.current;
    this.clear();
    if (!session || session.activePlayedMs < 1) return null;
    return { ...session, activePlayedMs: Math.round(session.activePlayedMs), endReason, endedAtEpochMs };
  }
}
