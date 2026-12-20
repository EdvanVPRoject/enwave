package com.enwave.music.player

import com.enwave.music.model.AudioQuality
import com.enwave.music.model.QueueEntry
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.TrackSource

data class AudioPrefetchPolicy(
    val quality: AudioQuality = AudioQuality.MAX,
    val isMeteredOrConstrained: Boolean = false,
    val isOffline: Boolean = false,
    val effectiveAutoPlayEnabled: Boolean = true
)

data class AudioPrefetchPlan(
    val shouldPrefetchAudio: Boolean,
    val targetEntryId: String? = null,
    val targetTrackId: String? = null,
    val reason: String
)

/**
 * B3: Strictly separates recommendation metadata loading from bounded audio prefetching.
 * - Active track always takes priority.
 * - Prepares at most ONE next audio track (NEVER an entire playlist).
 * - Disables audio prefetch on data-saver (AudioQuality.STANDARD), constrained metered networks, or offline.
 * - Never prefetches AUTOPLAY tracks when autoplay is OFF; allows user-chosen MANUAL/COLLECTION next track only.
 * - Cancels in-flight audio prefetch immediately on queue changes and tracks measurable cancellation counts.
 */
class PrefetchBudgetController {

    companion object {
        const val MAX_CONCURRENT_AUDIO_PREFETCH = 1
    }

    var activePrefetchEntryId: String? = null
        private set
    var activePrefetchTrackId: String? = null
        private set
    var activePrefetchGeneration: Long = -1L
        private set

    var startedAudioPrefetchCount: Int = 0
        private set
    var cancelledAudioPrefetchCount: Int = 0
        private set

    fun evaluateNextAudioPrefetch(
        upcomingEntries: List<QueueEntry>,
        policy: AudioPrefetchPolicy
    ): AudioPrefetchPlan {
        if (policy.isOffline) {
            return AudioPrefetchPlan(false, reason = "Offline: prefetch audio dinonaktifkan")
        }
        if (policy.quality == AudioQuality.STANDARD || policy.isMeteredOrConstrained) {
            return AudioPrefetchPlan(false, reason = "Hemat data / jaringan terbatas: hanya lagu aktif yang dimuat")
        }
        val next = upcomingEntries.firstOrNull()
            ?: return AudioPrefetchPlan(false, reason = "Tidak ada lagu berikutnya")
        if (next.track.isLive) {
            return AudioPrefetchPlan(false, reason = "Siaran live tidak di-prefetch")
        }
        if (next.track.source == TrackSource.OFFLINE) {
            return AudioPrefetchPlan(false, reason = "Lagu berikutnya sudah tersimpan lokal")
        }
        if (next.origin == QueueOrigin.AUTOPLAY && !policy.effectiveAutoPlayEnabled) {
            return AudioPrefetchPlan(false, reason = "Auto-play nonaktif: tidak memuat audio rekomendasi")
        }
        return AudioPrefetchPlan(
            shouldPrefetchAudio = true,
            targetEntryId = next.queueEntryId,
            targetTrackId = next.track.id,
            reason = if (next.origin == QueueOrigin.AUTOPLAY) {
                "Siapkan maksimal 1 lagu otomatis berikutnya"
            } else {
                "Siapkan maksimal 1 lagu pilihan pengguna berikutnya"
            }
        )
    }

    /**
     * Synchronizes in-flight audio prefetch against current queue generation and policy.
     * Cancels any stale/disallowed request and starts at most 1 new bounded audio prefetch.
     */
    fun reconcile(
        queueGeneration: Long,
        upcomingEntries: List<QueueEntry>,
        policy: AudioPrefetchPolicy,
        onCancelCurrent: (() -> Unit)? = null,
        onStartPrefetch: ((QueueEntry) -> Unit)? = null
    ): AudioPrefetchPlan {
        val plan = evaluateNextAudioPrefetch(upcomingEntries, policy)
        if (!plan.shouldPrefetchAudio || plan.targetEntryId == null) {
            if (activePrefetchEntryId != null) {
                cancelActive(onCancelCurrent)
            }
            return plan
        }

        if (activePrefetchEntryId == plan.targetEntryId && activePrefetchGeneration == queueGeneration) {
            return plan
        }

        if (activePrefetchEntryId != null) {
            cancelActive(onCancelCurrent)
        }

        val target = upcomingEntries.firstOrNull { it.queueEntryId == plan.targetEntryId } ?: return plan
        activePrefetchEntryId = target.queueEntryId
        activePrefetchTrackId = target.track.id
        activePrefetchGeneration = queueGeneration
        startedAudioPrefetchCount++
        onStartPrefetch?.invoke(target)
        return plan
    }

    fun cancelActive(onCancelCurrent: (() -> Unit)? = null): Boolean {
        if (activePrefetchEntryId == null) return false
        activePrefetchEntryId = null
        activePrefetchTrackId = null
        activePrefetchGeneration = -1L
        cancelledAudioPrefetchCount++
        onCancelCurrent?.invoke()
        return true
    }

    fun markActiveCompleted(entryId: String) {
        if (activePrefetchEntryId == entryId) {
            activePrefetchEntryId = null
            activePrefetchTrackId = null
        }
    }
}
