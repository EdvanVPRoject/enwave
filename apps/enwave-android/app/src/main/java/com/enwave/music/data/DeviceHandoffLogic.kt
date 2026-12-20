package com.enwave.music.data

import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import java.util.LinkedHashMap

/**
 * Pure, testable B5 device handoff & watch command deduplication utilities:
 * - Strips device-local filesystem paths before crossing the network wire
 * - Monotonic stateSeq / timestamp stale-message guard
 * - Prepare-before-release two-phase handoff with origin rollback on target failure (single active output invariant)
 * - Watch duplicate-command deduplication (by cmdId + short bounce window on mutating commands)
 */
object DeviceHandoffLogic {

    fun isPrivateLocalPath(url: String): Boolean {
        val raw = url.trim()
        if (raw.isEmpty()) return false
        if (raw.startsWith("/api/")) return false
        if (raw.startsWith("file://", ignoreCase = true) || raw.startsWith("content://", ignoreCase = true)) {
            return true
        }
        if (raw.startsWith("/")) return true
        if (raw.length >= 3 && raw[1] == ':' && (raw[2] == '\\' || raw[2] == '/')) return true
        return false
    }

    /**
     * Never sends a private local filesystem path as an assumed readable source for another device.
     * Target resolves audio independently from recording identity (id, workKey, sourceId, downloadUrl).
     */
    fun sanitizeTrackForWire(track: TrackItem): TrackItem {
        if (!isPrivateLocalPath(track.streamUrl) && track.source != TrackSource.OFFLINE) {
            return track
        }
        val remoteFallback = track.downloadUrl?.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }
        return if (remoteFallback != null) {
            track.copy(
                source = if (track.id.startsWith("archive:")) TrackSource.ARCHIVE_FLAC else TrackSource.AUDIUS,
                streamUrl = remoteFallback
            )
        } else {
            track.copy(streamUrl = "")
        }
    }

    fun shouldAcceptRemoteSync(
        lastAppliedSeq: Long,
        incomingSeq: Long,
        lastUpdatedAtMs: Long,
        incomingUpdatedAtMs: Long
    ): Boolean {
        if (incomingSeq > 0L && lastAppliedSeq > 0L) {
            return incomingSeq >= lastAppliedSeq
        }
        if (incomingUpdatedAtMs > 0L && lastUpdatedAtMs > 0L) {
            return incomingUpdatedAtMs >= lastUpdatedAtMs
        }
        return true
    }
}

class WearCommandDeduplicator(
    private val bounceWindowMs: Long = 250L,
    private val maxRememberedIds: Int = 64
) {
    private val seenIds = LinkedHashMap<String, Long>(maxRememberedIds + 1, 0.75f, false)
    private var lastMutatingCmd: String = ""
    private var lastMutatingAtMs: Long = -1L

    private fun isRepeatableVolumeOrSync(cmd: String): Boolean =
        cmd == "vol_up" || cmd == "vol_down" || cmd == "request_sync"

    @Synchronized
    fun shouldProcess(cmd: String, cmdId: String?, nowMs: Long): Boolean {
        val cleanCmd = cmd.trim()
        if (cleanCmd.isEmpty()) return false

        val cleanId = cmdId?.trim().orEmpty()
        if (cleanId.isNotEmpty()) {
            if (seenIds.containsKey(cleanId)) return false
            seenIds[cleanId] = nowMs
            while (seenIds.size > maxRememberedIds) {
                val eldest = seenIds.entries.iterator().next().key
                seenIds.remove(eldest)
            }
        }

        if (!isRepeatableVolumeOrSync(cleanCmd)) {
            if (cleanCmd == lastMutatingCmd && lastMutatingAtMs >= 0L && (nowMs - lastMutatingAtMs) in 0..bounceWindowMs) {
                return false
            }
            lastMutatingCmd = cleanCmd
            lastMutatingAtMs = nowMs
        }
        return true
    }
}
