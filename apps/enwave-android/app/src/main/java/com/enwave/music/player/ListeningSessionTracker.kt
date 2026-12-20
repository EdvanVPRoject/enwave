package com.enwave.music.player

import com.enwave.music.model.ListeningSessionResult
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.SessionEndReason
import com.enwave.music.model.TrackItem
import kotlin.math.pow

/**
 * Pure monotonic active-listening duration tracker (Stage B1).
 *
 * Rules:
 * - Accumulates listening time ONLY while audio is actively playing (isPlaying && !isBuffering).
 * - Pauses, buffering stalls, and position seeks NEVER add listening duration.
 * - Produces strictly ONE ListeningSessionResult per listening session (idempotent finalize).
 * - Preserves queue origin (MANUAL, COLLECTION, AUTOPLAY) for downstream signal weighting.
 */
class ListeningSessionTracker {

    private var activeTrack: TrackItem? = null
    private var activeOrigin: QueueOrigin = QueueOrigin.COLLECTION
    private var activeDurationMs: Long = 0L
    private var startedMonotonicMs: Long = 0L
    private var accumulatedPlayMs: Long = 0L
    private var segmentStartMs: Long? = null
    private var isPlaying: Boolean = false
    private var isBuffering: Boolean = false
    private var finalized: Boolean = true

    val currentTrackId: String?
        get() = if (finalized) null else activeTrack?.id

    val hasOpenSession: Boolean
        get() = !finalized && activeTrack != null

    fun startSession(
        track: TrackItem,
        origin: QueueOrigin,
        durationMs: Long,
        nowMonotonicMs: Long,
        initiallyPlaying: Boolean = false,
        initiallyBuffering: Boolean = false
    ) {
        activeTrack = track
        activeOrigin = origin
        activeDurationMs = durationMs.coerceAtLeast(0L)
        startedMonotonicMs = nowMonotonicMs
        accumulatedPlayMs = 0L
        isPlaying = initiallyPlaying
        isBuffering = initiallyBuffering
        segmentStartMs = if (initiallyPlaying && !initiallyBuffering) nowMonotonicMs else null
        finalized = false
    }

    fun updateDuration(durationMs: Long) {
        if (!finalized && durationMs > 0L) {
            activeDurationMs = durationMs
        }
    }

    fun onPlayingChanged(playing: Boolean, nowMonotonicMs: Long) {
        if (finalized || activeTrack == null) return
        if (playing == isPlaying) return
        if (playing) {
            isPlaying = true
            if (!isBuffering && segmentStartMs == null) {
                segmentStartMs = nowMonotonicMs
            }
        } else {
            flushSegment(nowMonotonicMs)
            isPlaying = false
        }
    }

    fun onBufferingChanged(buffering: Boolean, nowMonotonicMs: Long) {
        if (finalized || activeTrack == null) return
        if (buffering == isBuffering) return
        if (buffering) {
            flushSegment(nowMonotonicMs)
            isBuffering = true
        } else {
            isBuffering = false
            if (isPlaying && segmentStartMs == null) {
                segmentStartMs = nowMonotonicMs
            }
        }
    }

    /**
     * Seeking jumps playback position without ever adding active listening time.
     */
    fun onSeek(nowMonotonicMs: Long) {
        if (finalized || activeTrack == null) return
        flushSegment(nowMonotonicMs)
        if (isPlaying && !isBuffering) {
            segmentStartMs = nowMonotonicMs
        }
    }

    fun currentActivePlayedMs(nowMonotonicMs: Long): Long {
        if (finalized || activeTrack == null) return 0L
        val openDelta = segmentStartMs?.let { (nowMonotonicMs - it).coerceAtLeast(0L) } ?: 0L
        return accumulatedPlayMs + openDelta
    }

    fun finalizeSession(
        reason: SessionEndReason,
        nowMonotonicMs: Long
    ): ListeningSessionResult? {
        if (finalized) return null
        val track = activeTrack ?: return null
        flushSegment(nowMonotonicMs)
        finalized = true
        isPlaying = false
        isBuffering = false
        return ListeningSessionResult(
            track = track,
            origin = activeOrigin,
            activePlayedMs = accumulatedPlayMs,
            trackDurationMs = activeDurationMs.takeIf { it > 0L } ?: (track.durationMs ?: 0L),
            endReason = reason,
            startedAtMonotonicMs = startedMonotonicMs,
            endedAtMonotonicMs = nowMonotonicMs
        )
    }

    private fun flushSegment(nowMonotonicMs: Long) {
        val start = segmentStartMs ?: return
        accumulatedPlayMs += (nowMonotonicMs - start).coerceAtLeast(0L)
        segmentStartMs = null
    }

    companion object {
        const val HALF_LIFE_DAYS = 30.0

        data class SignalDelta(
            val artistDelta: Double,
            val vibeDelta: Double,
            val isSatisfiedPlay: Boolean,
            val isQuickSkip: Boolean
        )

        /**
         * Translates a single finalized ListeningSessionResult into bounded taste deltas.
         * - Technical failures (FAILED) NEVER lower artist or vibe scores.
         * - Device handoff / explicit stop (STOPPED) does not inflict quick-skip penalty.
         * - Occasional quick skips apply only a light negative signal (never permanent block).
         * - Completion bonus requires real activePlayedMs >= 70% of track duration (seeking alone does NOT qualify).
         */
        fun evaluateSessionDeltas(result: ListeningSessionResult): SignalDelta {
            if (result.track.isLive) {
                return SignalDelta(0.0, 0.0, isSatisfiedPlay = false, isQuickSkip = false)
            }
            if (result.endReason == SessionEndReason.FAILED) {
                return SignalDelta(0.0, 0.0, isSatisfiedPlay = false, isQuickSkip = false)
            }
            val played = result.activePlayedMs
            val dur = result.trackDurationMs
            val ratio = if (dur > 0L) played.toDouble() / dur.toDouble() else 0.0
            val originWeight = when (result.origin) {
                QueueOrigin.MANUAL -> 1.15
                QueueOrigin.COLLECTION -> 1.0
                QueueOrigin.AUTOPLAY -> 0.90
            }

            return when {
                played >= 20_000L && dur > 0L && ratio >= 0.70 -> {
                    SignalDelta(
                        artistDelta = 2.0 * originWeight,
                        vibeDelta = 1.0,
                        isSatisfiedPlay = true,
                        isQuickSkip = false
                    )
                }
                played >= 45_000L -> {
                    SignalDelta(
                        artistDelta = 1.0 * originWeight,
                        vibeDelta = 0.5,
                        isSatisfiedPlay = true,
                        isQuickSkip = false
                    )
                }
                result.endReason == SessionEndReason.SKIPPED &&
                    played < 20_000L &&
                    (dur <= 0L || ratio < 0.25) -> {
                    SignalDelta(
                        artistDelta = -0.9 * originWeight,
                        vibeDelta = -0.4,
                        isSatisfiedPlay = false,
                        isQuickSkip = true
                    )
                }
                else -> SignalDelta(0.0, 0.0, isSatisfiedPlay = false, isQuickSkip = false)
            }
        }

        fun applyTimeDecay(score: Double, updatedAtMs: Long, nowMs: Long): Float {
            val ageDays = (nowMs - updatedAtMs).coerceAtLeast(0L).toDouble() / 86_400_000.0
            val decay = 0.5.pow(ageDays / HALF_LIFE_DAYS)
            return (score * decay).toFloat()
        }

        fun cooldownMsForFailureCount(failureCount: Int): Long = when {
            failureCount <= 1 -> 10 * 60 * 1000L
            failureCount == 2 -> 60 * 60 * 1000L
            else -> 24 * 60 * 60 * 1000L
        }
    }
}
