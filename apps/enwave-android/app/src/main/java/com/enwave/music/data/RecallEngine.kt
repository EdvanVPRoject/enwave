package com.enwave.music.data

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class RecallWindow(val wireValue: String, val label: String) {
    DAYS_7("7d", "7 Hari"),
    DAYS_30("30d", "30 Hari"),
    MONTH("month", "Bulan Ini")
}

data class RecallSessionRow(
    val id: Long,
    val trackId: String,
    val workKey: String,
    val title: String,
    val artist: String,
    val artistNorm: String,
    val genreRaw: String?,
    val activePlayedMs: Long,
    val durationMs: Long,
    val endReason: String,
    val endedAtEpochMs: Long
)

data class RecallArtistStat(
    val artist: String,
    val validPlays: Int,
    val activeMs: Long
)

data class RecallTrackReplayStat(
    val workKey: String,
    val trackId: String,
    val title: String,
    val artist: String,
    val validPlays: Int,
    val replays: Int,
    val activeMs: Long
)

data class RecallGenreStat(
    val genre: String,
    val validPlays: Int,
    val activeMs: Long
)

data class RecallSummary(
    val window: RecallWindow = RecallWindow.DAYS_30,
    val recordingEnabled: Boolean = true,
    val totalActiveMs: Long = 0L,
    val totalValidPlays: Int = 0,
    val totalReplays: Int = 0,
    val topArtists: List<RecallArtistStat> = emptyList(),
    val mostReplayedTracks: List<RecallTrackReplayStat> = emptyList(),
    val knownGenres: List<RecallGenreStat> = emptyList(),
    val hourlyActiveMs: List<Long> = List(24) { 0L },
    val monthOverMonthDeltaPct: Double? = null,
    val previousMonthActiveMs: Long = 0L,
    val verifiedSinceEpochMs: Long? = null,
    val hasLegacyAggregateOnlyHistory: Boolean = false
)

/**
 * Pure, deterministic B4 EnWave Recall local aggregator:
 * - Valid play threshold: >= 20s active OR >= 70% duration for tracks < 20s (never FAILED).
 * - Replays: 2nd+ valid sessions for the same workKey within window.
 * - Splits active listening intervals accurately across local midnight and month boundaries.
 * - Deduplicates duplicate handoff echoes (<= 3s timestamp & active delta on same work).
 * - Excludes UNKNOWN genres & hides month-over-month comparison when previous month == 0 (no div-by-zero).
 */
object RecallEngine {

    fun isValidPlay(activePlayedMs: Long, durationMs: Long, endReason: String): Boolean {
        if (activePlayedMs <= 0L || endReason.equals("failed", ignoreCase = true)) return false
        return if (durationMs in 1L..19_999L) {
            val threshold = ceil(durationMs * 0.70).toLong().coerceAtLeast(1L)
            activePlayedMs >= threshold
        } else {
            activePlayedMs >= 20_000L
        }
    }

    fun mapKnownGenreLabel(raw: String?): String? {
        val v = raw?.trim()?.uppercase().orEmpty()
        if (v.isEmpty() || v == "UNKNOWN" || v == "TIDAK DIKETAHUI") return null
        return when (v) {
            "INDIE_ID", "INDIE" -> "Indie"
            "POP_ID", "POP_GLOBAL", "POP" -> "Pop"
            "ACOUSTIC_CHILL", "JAZZ_ACOUSTIC", "ACOUSTIC" -> "Akustik & Chill"
            "LOFI_CHILL", "LOFI" -> "Lo-Fi"
            "ROCK_ALT", "ROCK" -> "Rock & Alt"
            "RNB_HIPHOP", "RNB", "HIPHOP" -> "R&B & Hip-Hop"
            "UPBEAT_ELECTRONIC", "ELECTRONIC", "EDM" -> "Elektronik"
            else -> null
        }
    }

    fun deduplicateHandoffSessions(rows: List<RecallSessionRow>): List<RecallSessionRow> {
        val sorted = rows.sortedWith(compareBy<RecallSessionRow> { it.endedAtEpochMs }.thenBy { it.id })
        val out = ArrayList<RecallSessionRow>(sorted.size)
        for (row in sorted) {
            if (row.activePlayedMs <= 0L || row.endReason.equals("failed", ignoreCase = true)) continue
            val key = row.workKey.trim().lowercase().ifEmpty { row.trackId.trim().lowercase() }
            var merged = false
            for (i in out.lastIndex downTo 0) {
                val prev = out[i]
                if (abs(row.endedAtEpochMs - prev.endedAtEpochMs) > 3_000L) break
                val prevKey = prev.workKey.trim().lowercase().ifEmpty { prev.trackId.trim().lowercase() }
                if (prevKey == key && abs(row.activePlayedMs - prev.activePlayedMs) <= 3_000L) {
                    if (row.activePlayedMs > prev.activePlayedMs) {
                        out[i] = row
                    }
                    merged = true
                    break
                }
            }
            if (!merged) out.add(row)
        }
        return out
    }

    private fun startOfLocalDay(epochMs: Long, timeZone: TimeZone): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = epochMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    private fun startOfLocalMonth(epochMs: Long, timeZone: TimeZone, monthDelta: Int = 0): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = epochMs
            add(Calendar.MONTH, monthDelta)
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    private fun distributeByLocalHour(
        startMs: Long,
        endMs: Long,
        timeZone: TimeZone,
        hourlyMs: LongArray
    ) {
        if (endMs <= startMs) return
        var cur = startMs
        val cal = Calendar.getInstance(timeZone)
        while (cur < endMs) {
            cal.timeInMillis = cur
            val hour = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            cal.add(Calendar.HOUR_OF_DAY, 1)
            val nextBoundary = cal.timeInMillis
            val sliceEnd = min(endMs, nextBoundary)
            hourlyMs[hour] += (sliceEnd - cur).coerceAtLeast(0L)
            cur = if (sliceEnd > cur) sliceEnd else endMs
        }
    }

    fun aggregate(
        rawRows: List<RecallSessionRow>,
        window: RecallWindow,
        nowEpochMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        recordingEnabled: Boolean = true,
        oldestLegacyHistoryMs: Long? = null
    ): RecallSummary {
        val rows = deduplicateHandoffSessions(rawRows)
        val verifiedSinceMs = rows.minOfOrNull { (it.endedAtEpochMs - it.activePlayedMs).coerceAtLeast(0L) }
        val hasLegacyOnly = when {
            oldestLegacyHistoryMs != null && verifiedSinceMs != null -> oldestLegacyHistoryMs < verifiedSinceMs - 60_000L
            oldestLegacyHistoryMs != null && verifiedSinceMs == null -> true
            else -> false
        }

        val dayMs = 86_400_000L
        val todayStart = startOfLocalDay(nowEpochMs, timeZone)
        val (winStart, winEnd, prevMonthBounds) = when (window) {
            RecallWindow.DAYS_7 -> Triple(todayStart - 6L * dayMs, nowEpochMs, null)
            RecallWindow.DAYS_30 -> Triple(todayStart - 29L * dayMs, nowEpochMs, null)
            RecallWindow.MONTH -> {
                val curMonthStart = startOfLocalMonth(nowEpochMs, timeZone, 0)
                val prevMonthStart = startOfLocalMonth(nowEpochMs, timeZone, -1)
                Triple(curMonthStart, nowEpochMs, prevMonthStart to curMonthStart)
            }
        }

        var totalActiveMs = 0L
        var totalValidPlays = 0
        var prevMonthActiveMs = 0L
        val hourlyMs = LongArray(24)

        data class ArtistAcc(val display: String, var plays: Int = 0, var activeMs: Long = 0L)
        data class WorkAcc(val trackId: String, val title: String, val artist: String, var plays: Int = 0, var activeMs: Long = 0L)
        data class GenreAcc(var plays: Int = 0, var activeMs: Long = 0L)

        val artistMap = LinkedHashMap<String, ArtistAcc>()
        val workMap = LinkedHashMap<String, WorkAcc>()
        val genreMap = LinkedHashMap<String, GenreAcc>()

        for (row in rows) {
            val sessEnd = row.endedAtEpochMs
            val sessStart = (sessEnd - row.activePlayedMs).coerceAtLeast(0L)

            if (prevMonthBounds != null) {
                val cs = max(sessStart, prevMonthBounds.first)
                val ce = min(sessEnd, prevMonthBounds.second)
                if (ce > cs) prevMonthActiveMs += (ce - cs)
            }

            val clipStart = max(sessStart, winStart)
            val clipEnd = min(sessEnd, winEnd)
            if (clipEnd <= clipStart) continue

            val clippedMs = clipEnd - clipStart
            totalActiveMs += clippedMs
            distributeByLocalHour(clipStart, clipEnd, timeZone, hourlyMs)

            val validPlay = sessEnd in winStart..winEnd &&
                isValidPlay(row.activePlayedMs, row.durationMs, row.endReason)
            if (validPlay) totalValidPlays++

            if (row.artistNorm.isNotBlank()) {
                val acc = artistMap.getOrPut(row.artistNorm) {
                    ArtistAcc(row.artist.ifBlank { row.artistNorm })
                }
                if (validPlay) acc.plays++
                acc.activeMs += clippedMs
            }

            val wk = row.workKey.ifBlank { row.trackId }
            val wAcc = workMap.getOrPut(wk) {
                WorkAcc(row.trackId, row.title, row.artist)
            }
            if (validPlay) wAcc.plays++
            wAcc.activeMs += clippedMs

            mapKnownGenreLabel(row.genreRaw)?.let { gLabel ->
                val gAcc = genreMap.getOrPut(gLabel) { GenreAcc() }
                if (validPlay) gAcc.plays++
                gAcc.activeMs += clippedMs
            }
        }

        val topArtists = artistMap.values
            .filter { it.plays > 0 || it.activeMs > 0L }
            .sortedWith(compareByDescending<ArtistAcc> { it.activeMs }.thenByDescending { it.plays })
            .take(8)
            .map { RecallArtistStat(it.display, it.plays, it.activeMs) }

        var totalReplays = 0
        val mostReplayed = workMap.entries
            .mapNotNull { (wk, acc) ->
                val replays = (acc.plays - 1).coerceAtLeast(0)
                totalReplays += replays
                if (replays >= 1) {
                    RecallTrackReplayStat(wk, acc.trackId, acc.title, acc.artist, acc.plays, replays, acc.activeMs)
                } else null
            }
            .sortedWith(compareByDescending<RecallTrackReplayStat> { it.replays }.thenByDescending { it.activeMs })
            .take(8)

        val knownGenres = genreMap.entries
            .sortedByDescending { it.value.activeMs }
            .map { RecallGenreStat(it.key, it.value.plays, it.value.activeMs) }

        val deltaPct = if (window == RecallWindow.MONTH && prevMonthActiveMs > 0L) {
            val raw = ((totalActiveMs - prevMonthActiveMs).toDouble() / prevMonthActiveMs.toDouble()) * 100.0
            (raw * 10.0).roundToInt() / 10.0
        } else null

        return RecallSummary(
            window = window,
            recordingEnabled = recordingEnabled,
            totalActiveMs = totalActiveMs,
            totalValidPlays = totalValidPlays,
            totalReplays = totalReplays,
            topArtists = topArtists,
            mostReplayedTracks = mostReplayed,
            knownGenres = knownGenres,
            hourlyActiveMs = hourlyMs.toList(),
            monthOverMonthDeltaPct = deltaPct,
            previousMonthActiveMs = prevMonthActiveMs,
            verifiedSinceEpochMs = verifiedSinceMs,
            hasLegacyAggregateOnlyHistory = hasLegacyOnly
        )
    }

    fun formatActiveDuration(ms: Long): String {
        if (ms <= 0L) return "0 mnt"
        val totalMin = ms / 60_000L
        val hours = totalMin / 60L
        val mins = totalMin % 60L
        return when {
            hours > 0L && mins > 0L -> "${hours}j ${mins}m"
            hours > 0L -> "${hours}j"
            totalMin > 0L -> "$totalMin mnt"
            else -> "${(ms / 1000L).coerceAtLeast(1L)} dtk"
        }
    }
}
