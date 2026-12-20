package com.enwave.music.player

import com.enwave.music.data.MetadataSanitizer
import com.enwave.music.model.QueueEntry
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.RepeatMode
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local playback session snapshot persisted across cold restarts (PRD A2).
 * Stores stable track identity (id, source, sourceId, workKey, alternateSourceIds),
 * exact queue entry order & distinct queueEntryIds, media position (never active listening time),
 * mode/repeat/shuffle state, and update timestamp.
 */
data class SavedPlaybackSession(
    val schemaVersion: Int = 1,
    val currentTrackId: String,
    val currentWorkKey: String? = null,
    val currentSource: TrackSource = TrackSource.AUDIUS,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val currentIndex: Int = 0,
    val entries: List<QueueEntry> = emptyList(),
    val shuffleMode: String = "off",
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val recommendationMode: RecommendationMode = RecommendationMode.BALANCED,
    val autoPlayEnabled: Boolean = true,
    val sessionKind: String = "standard",
    val sessionSeedLabel: String? = null,
    val completed: Boolean = false,
    val updatedAtEpochMs: Long = 0L
) {
    val currentTrack: TrackItem?
        get() = entries.getOrNull(currentIndex)?.track

    fun toJsonString(): String {
        val entriesArr = JSONArray()
        for (e in entries) {
            entriesArr.put(JSONObject().apply {
                put("queueEntryId", e.queueEntryId)
                put("origin", e.origin.wireValue)
                if (e.reason != null) put("reason", e.reason)
                put("track", e.track.toJson())
            })
        }
        return JSONObject().apply {
            put("schemaVersion", schemaVersion)
            put("currentTrackId", currentTrackId)
            if (currentWorkKey != null) put("currentWorkKey", currentWorkKey)
            put("currentSource", currentSource.wireValue)
            put("positionMs", positionMs.coerceAtLeast(0L))
            put("durationMs", durationMs.coerceAtLeast(0L))
            put("currentIndex", currentIndex)
            put("entries", entriesArr)
            put("shuffleMode", shuffleMode)
            put("repeatMode", repeatMode.wireValue)
            put("recommendationMode", recommendationMode.wireValue)
            put("autoPlayEnabled", autoPlayEnabled)
            put("sessionKind", sessionKind)
            if (sessionSeedLabel != null) put("sessionSeedLabel", sessionSeedLabel)
            put("completed", completed)
            put("updatedAtEpochMs", updatedAtEpochMs)
        }.toString()
    }

    companion object {
        fun fromJsonString(raw: String): SavedPlaybackSession? {
            if (raw.isBlank()) return null
            return try {
                val obj = JSONObject(raw)
                val entriesArr = obj.optJSONArray("entries") ?: return null
                val entries = mutableListOf<QueueEntry>()
                for (i in 0 until entriesArr.length()) {
                    val eo = entriesArr.optJSONObject(i) ?: continue
                    val trackObj = eo.optJSONObject("track") ?: continue
                    val track = TrackItem.fromJson(trackObj) ?: continue
                    val qid = eo.optString("queueEntryId", "").trim().ifEmpty { "qe-restored-${i + 1}" }
                    val origin = QueueOrigin.fromWire(eo.optString("origin"))
                    val reason = eo.optString("reason", "").takeIf { it.isNotEmpty() && !eo.isNull("reason") }
                    entries.add(QueueEntry(queueEntryId = qid, track = track, origin = origin, reason = reason))
                }
                if (entries.isEmpty()) return null
                val currentIdx = obj.optInt("currentIndex", 0).coerceIn(0, entries.lastIndex)
                val active = entries[currentIdx].track
                val trackId = obj.optString("currentTrackId", active.id).ifBlank { active.id }
                val workKey = obj.optString("currentWorkKey", "").takeIf { it.isNotBlank() && !obj.isNull("currentWorkKey") }
                    ?: active.workKey
                    ?: MetadataSanitizer.computeWorkKey(active.title, active.artist).takeIf { it.isNotBlank() }

                SavedPlaybackSession(
                    schemaVersion = obj.optInt("schemaVersion", 1),
                    currentTrackId = trackId,
                    currentWorkKey = workKey,
                    currentSource = TrackSource.fromWire(obj.optString("currentSource", active.source.wireValue)),
                    positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
                    durationMs = obj.optLong("durationMs", active.durationMs ?: 0L).coerceAtLeast(0L),
                    currentIndex = currentIdx,
                    entries = entries,
                    shuffleMode = obj.optString("shuffleMode", "off").ifBlank { "off" },
                    repeatMode = RepeatMode.fromWire(obj.optString("repeatMode")),
                    recommendationMode = RecommendationMode.fromWire(obj.optString("recommendationMode")),
                    autoPlayEnabled = obj.optBoolean("autoPlayEnabled", true),
                    sessionKind = obj.optString("sessionKind", "standard").ifBlank { "standard" },
                    sessionSeedLabel = obj.optString("sessionSeedLabel", "").takeIf { it.isNotBlank() && !obj.isNull("sessionSeedLabel") },
                    completed = obj.optBoolean("completed", false),
                    updatedAtEpochMs = obj.optLong("updatedAtEpochMs", 0L)
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}

enum class SessionSaveTrigger {
    PAUSE,
    SEEK_END,
    QUEUE_CHANGE,
    TRACK_CHANGE,
    PERIODIC,
    COMPLETED,
    SHUTDOWN
}

data class RestoredSessionPlan(
    val entries: List<QueueEntry>,
    val currentIndex: Int,
    val positionMs: Long,
    val durationMs: Long,
    val repeatMode: RepeatMode,
    val recommendationMode: RecommendationMode,
    val autoPlayEnabled: Boolean,
    val shuffleMode: String,
    val sessionKind: String,
    val sessionSeedLabel: String?,
    val playImmediately: Boolean = false,
    val skipHistoryAndSessionRecord: Boolean = true,
    val warningMessage: String? = null,
    val requiresFallbackOnPlay: Boolean = false
) {
    val activeTrack: TrackItem get() = entries[currentIndex].track
}

/**
 * Pure deterministic session persistence & restore coordinator (PRD A2):
 * - Throttles periodic writes while playing to AT MOST once per 10 seconds.
 * - Immediately persists on pause, seek end, queue edits, track transitions, completion, shutdown.
 * - Always restores in PAUSED state (zero spontaneous audio on cold launch).
 * - Never resumes a completed session at the final millisecond.
 * - Opens live radio at position 0 (current live broadcast).
 * - Preserves duplicate manual entries with distinct queueEntryIds and preserves manual queue if an offline file is missing.
 */
class SessionPersistenceCoordinator(
    val periodicIntervalMs: Long = PERIODIC_SAVE_INTERVAL_MS
) {
    private var lastSavedAtMs: Long = Long.MIN_VALUE

    fun shouldPersist(trigger: SessionSaveTrigger, isPlaying: Boolean, nowMs: Long): Boolean {
        return when (trigger) {
            SessionSaveTrigger.PERIODIC -> {
                if (!isPlaying) false
                else lastSavedAtMs == Long.MIN_VALUE || (nowMs - lastSavedAtMs) >= periodicIntervalMs
            }
            SessionSaveTrigger.PAUSE,
            SessionSaveTrigger.SEEK_END,
            SessionSaveTrigger.QUEUE_CHANGE,
            SessionSaveTrigger.TRACK_CHANGE,
            SessionSaveTrigger.COMPLETED,
            SessionSaveTrigger.SHUTDOWN -> true
        }
    }

    fun recordPersisted(nowMs: Long) {
        lastSavedAtMs = nowMs
    }

    fun reset() {
        lastSavedAtMs = Long.MIN_VALUE
    }

    companion object {
        const val PERIODIC_SAVE_INTERVAL_MS = 10_000L
        const val COMPLETED_END_THRESHOLD_MS = 1_500L

        fun isSessionAtEnd(isLive: Boolean, positionMs: Long, durationMs: Long, completed: Boolean): Boolean {
            if (isLive) return false
            if (completed) return true
            return durationMs > 5_000L && positionMs >= (durationMs - COMPLETED_END_THRESHOLD_MS)
        }

        fun prepareRestore(
            saved: SavedPlaybackSession,
            offlineFileExists: (String) -> Boolean = { true },
            fallbackResolver: (TrackItem) -> TrackItem? = { null }
        ): RestoredSessionPlan? {
            if (saved.entries.isEmpty()) return null
            var idx = saved.currentIndex.coerceIn(0, saved.entries.lastIndex)
            val entries = saved.entries.toMutableList()

            // Guarantee distinct queueEntryIds across all restored entries (preserving duplicate manual tracks)
            val usedIds = HashSet<String>()
            for (i in entries.indices) {
                val e = entries[i]
                if (e.queueEntryId.isBlank() || !usedIds.add(e.queueEntryId)) {
                    var n = i + 1
                    var candidate = "qe-restored-$n"
                    while (!usedIds.add(candidate)) {
                        n++
                        candidate = "qe-restored-$n"
                    }
                    entries[i] = e.copy(queueEntryId = candidate)
                }
            }

            var active = entries[idx].track
            val effectiveDur = saved.durationMs.takeIf { it > 0L } ?: (active.durationMs ?: 0L)
            var restoredPos = saved.positionMs.coerceAtLeast(0L)

            // Completed sessions MUST NOT resume at the last millisecond
            if (isSessionAtEnd(active.isLive, restoredPos, effectiveDur, saved.completed)) {
                if (idx + 1 < entries.size) {
                    idx++
                    active = entries[idx].track
                    restoredPos = 0L
                } else {
                    return null
                }
            }

            // Live radio always resumes live broadcast at 0ms
            if (active.isLive) {
                restoredPos = 0L
            } else {
                val targetDur = (active.durationMs ?: effectiveDur).coerceAtLeast(0L)
                if (targetDur > 0L) {
                    restoredPos = restoredPos.coerceIn(0L, (targetDur - COMPLETED_END_THRESHOLD_MS).coerceAtLeast(0L))
                }
            }

            // Missing offline file handling: try equivalent source; if unavailable, explain & keep manual queue
            var warningMsg: String? = null
            var requiresFallback = false
            val isLocalOffline = active.source == TrackSource.OFFLINE ||
                active.streamUrl.startsWith("file://") ||
                active.streamUrl.startsWith("/")
            if (isLocalOffline && !offlineFileExists(active.streamUrl)) {
                val replacement = fallbackResolver(active)
                if (replacement != null && replacement.streamUrl.isNotBlank()) {
                    entries[idx] = entries[idx].copy(track = replacement)
                    active = replacement
                } else {
                    requiresFallback = true
                    warningMsg = "File offline tidak ditemukan. Antrean manual tetap dipertahankan."
                }
            }

            return RestoredSessionPlan(
                entries = entries,
                currentIndex = idx,
                positionMs = restoredPos,
                durationMs = (active.durationMs ?: effectiveDur).coerceAtLeast(0L),
                repeatMode = saved.repeatMode,
                recommendationMode = saved.recommendationMode,
                autoPlayEnabled = saved.autoPlayEnabled,
                shuffleMode = saved.shuffleMode,
                sessionKind = saved.sessionKind,
                sessionSeedLabel = saved.sessionSeedLabel,
                playImmediately = false,
                skipHistoryAndSessionRecord = true,
                warningMessage = warningMsg,
                requiresFallbackOnPlay = requiresFallback
            )
        }
    }
}
