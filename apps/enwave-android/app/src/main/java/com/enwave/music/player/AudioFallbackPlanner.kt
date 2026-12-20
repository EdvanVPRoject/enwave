package com.enwave.music.player

import com.enwave.music.data.MetadataSanitizer
import com.enwave.music.model.RecordingKind
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource

sealed class FallbackDecision {
    data class TryCandidate(
        val track: TrackItem,
        val preservePositionMs: Long,
        val attemptNumber: Int
    ) : FallbackDecision()

    data class Exhausted(
        val message: String,
        val canRetryWhenOnline: Boolean
    ) : FallbackDecision()
}

/**
 * B6 Bounded Multi-Source Audio Fallback Planner.
 * - Strictly caps attempts at [MAX_FALLBACK_ATTEMPTS] to avoid infinite loops.
 * - Never switches an original recording to an incompatible version (remix/cover/live/long-mix/preview).
 * - Never replays an already-tried URL or trackId.
 * - Respects explicit user blocks ([blockedTrackIds] & [blockedWorkKeys]).
 * - Preserves playback position for seekable non-live recordings.
 */
object AudioFallbackPlanner {
    const val MAX_FALLBACK_ATTEMPTS: Int = 2

    fun isVersionCompatible(original: TrackItem, candidate: TrackItem): Boolean {
        val origWork = original.workKey?.takeIf { it.isNotBlank() }
            ?: MetadataSanitizer.computeWorkKey(original.title, original.artist)
        val candWork = candidate.workKey?.takeIf { it.isNotBlank() }
            ?: MetadataSanitizer.computeWorkKey(candidate.title, candidate.artist)
        if (origWork.isBlank() || candWork.isBlank() || origWork != candWork) {
            return false
        }

        val origKind = effectiveRecordingKind(original)
        val candKind = effectiveRecordingKind(candidate)
        return when (origKind) {
            RecordingKind.ORIGINAL, RecordingKind.UNKNOWN ->
                candKind == RecordingKind.ORIGINAL || candKind == RecordingKind.UNKNOWN
            else -> candKind == origKind
        }
    }

    private fun effectiveRecordingKind(track: TrackItem): RecordingKind {
        if (track.recordingKind != RecordingKind.UNKNOWN) return track.recordingKind
        val lower = (track.rawTitle ?: track.title).lowercase()
        return when {
            lower.contains("remix") || lower.contains("jedag") || lower.contains("slowed") ||
                lower.contains("sped up") || lower.contains("nightcore") || lower.contains("dj ") ->
                RecordingKind.REMIX
            lower.contains("cover") || lower.contains("karaoke") -> RecordingKind.COVER
            lower.contains("live") || lower.contains("concert") -> RecordingKind.LIVE
            lower.contains("acoustic") || lower.contains("akustik") -> RecordingKind.ACOUSTIC
            lower.contains("1 hour") || lower.contains("mix") || lower.contains("compilation") ->
                RecordingKind.LONG_MIX
            track.source == TrackSource.ITUNES_PREVIEW -> RecordingKind.PREVIEW
            else -> RecordingKind.ORIGINAL
        }
    }

    fun selectNextFallback(
        failedTrack: TrackItem,
        resumePositionMs: Long,
        attemptCountSoFar: Int,
        triedUrls: Set<String>,
        triedTrackIds: Set<String>,
        blockedTrackIds: Set<String>,
        blockedWorkKeys: Set<String>,
        candidates: List<TrackItem>,
        isOnline: Boolean
    ): FallbackDecision {
        if (!isOnline) {
            return FallbackDecision.Exhausted(
                message = "Sedang offline. Ketuk Coba lagi setelah jaringan kembali.",
                canRetryWhenOnline = true
            )
        }
        if (attemptCountSoFar >= MAX_FALLBACK_ATTEMPTS) {
            return FallbackDecision.Exhausted(
                message = "Sumber alternatif tidak tersedia setelah $MAX_FALLBACK_ATTEMPTS percobaan. Ketuk Coba lagi nanti.",
                canRetryWhenOnline = true
            )
        }

        val failedWork = failedTrack.workKey?.takeIf { it.isNotBlank() }
            ?: MetadataSanitizer.computeWorkKey(failedTrack.title, failedTrack.artist)
        if (failedTrack.id in blockedTrackIds || (failedWork.isNotBlank() && failedWork in blockedWorkKeys)) {
            return FallbackDecision.Exhausted(
                message = "Lagu ini diblokir oleh pengguna.",
                canRetryWhenOnline = false
            )
        }

        val safeResume = if (failedTrack.isLive) 0L else resumePositionMs.coerceAtLeast(0L)

        // 1. Direct alternate downloadUrl on the same recording if not already tried
        val directUrl = failedTrack.downloadUrl?.trim()?.takeIf {
            it.startsWith("http://") || it.startsWith("https://")
        }
        if (directUrl != null && directUrl !in triedUrls && directUrl != failedTrack.streamUrl) {
            val fallbackSource = when {
                failedTrack.id.startsWith("archive:") -> TrackSource.ARCHIVE_FLAC
                failedTrack.id.startsWith("radio:") -> TrackSource.RADIO_FLAC
                failedTrack.source == TrackSource.OFFLINE -> TrackSource.AUDIUS
                else -> failedTrack.source
            }
            return FallbackDecision.TryCandidate(
                track = failedTrack.copy(source = fallbackSource, streamUrl = directUrl),
                preservePositionMs = safeResume,
                attemptNumber = attemptCountSoFar + 1
            )
        }

        // 2. Compatible external candidate matching same work & version, not tried, not blocked
        for (cand in candidates) {
            val url = cand.streamUrl.trim()
            if (url.isBlank() || url in triedUrls) continue
            if (cand.id in triedTrackIds && url == failedTrack.streamUrl) continue
            if (cand.id in blockedTrackIds) continue
            val candWork = cand.workKey?.takeIf { it.isNotBlank() }
                ?: MetadataSanitizer.computeWorkKey(cand.title, cand.artist)
            if (candWork.isNotBlank() && candWork in blockedWorkKeys) continue
            if (cand.source == TrackSource.ITUNES_PREVIEW && failedTrack.source != TrackSource.ITUNES_PREVIEW) continue
            if (!isVersionCompatible(failedTrack, cand)) continue

            return FallbackDecision.TryCandidate(
                track = cand,
                preservePositionMs = if (cand.isLive) 0L else safeResume,
                attemptNumber = attemptCountSoFar + 1
            )
        }

        return FallbackDecision.Exhausted(
            message = "Sumber audio yang cocok tidak tersedia saat ini. Ketuk Coba lagi.",
            canRetryWhenOnline = true
        )
    }
}
