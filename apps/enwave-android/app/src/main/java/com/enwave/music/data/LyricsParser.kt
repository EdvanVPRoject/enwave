package com.enwave.music.data

import com.enwave.music.model.LyricLine
import com.enwave.music.model.LyricWord
import com.enwave.music.model.LyricsResult
import org.json.JSONObject
import kotlin.math.abs

object LyricsParser {

    private val TIME_TAG_REGEX = Regex("\\[(\\d{1,3}):(\\d{2})(?:\\.(\\d{1,3}))?]")

    fun parseLrclibSingle(json: JSONObject): LyricsResult? {
        val synced = json.optString("syncedLyrics", "").trim().takeIf { it.isNotEmpty() && !json.isNull("syncedLyrics") }
        val plain = json.optString("plainLyrics", "").trim().takeIf { it.isNotEmpty() && !json.isNull("plainLyrics") }
        if (synced == null && plain == null) return null
        return LyricsResult(
            trackName = json.optString("trackName", ""),
            artistName = json.optString("artistName", ""),
            syncedLyrics = synced,
            plainLyrics = plain
        )
    }

    fun inspectLrcTimestamps(lrc: String): Pair<Long?, Int> {
        var firstMs: Long? = null
        var nonEmptyLines = 0
        for (rawLine in lrc.lineSequence()) {
            val trimmed = rawLine.trim()
            if (!trimmed.startsWith("[")) continue
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx <= 1) continue
            val tag = trimmed.substring(1, closeIdx)
            val body = trimmed.substring(closeIdx + 1).trim()
            val colonIdx = tag.indexOf(':')
            if (colonIdx <= 0) continue
            val mm = tag.substring(0, colonIdx).toLongOrNull() ?: continue
            val rest = tag.substring(colonIdx + 1)
            val dotIdx = rest.indexOf('.')
            val ss = (if (dotIdx >= 0) rest.substring(0, dotIdx) else rest).toLongOrNull() ?: continue
            val fracRaw = if (dotIdx >= 0) rest.substring(dotIdx + 1).take(3) else "0"
            val frac = fracRaw.padEnd(3, '0').toLongOrNull() ?: 0L
            val ms = mm * 60_000L + ss * 1_000L + frac
            if (body.isNotEmpty()) {
                nonEmptyLines++
                if (firstMs == null || ms < firstMs) {
                    firstMs = ms
                }
            }
        }
        return firstMs to nonEmptyLines
    }

    fun hasMostlyCjkOrHangul(text: String): Boolean {
        var nonWs = 0
        var cjk = 0
        for (ch in text) {
            if (ch.isLetter()) {
                nonWs++
                val cp = ch.code
                if (cp in 0x3040..0x30FF || cp in 0x4E00..0x9FFF || cp in 0xAC00..0xD7AF) {
                    cjk++
                }
            }
        }
        return nonWs >= 10 && cjk * 3 >= nonWs
    }

    fun selectBestLrclibCandidate(
        candidates: List<JSONObject>,
        targetTitle: String,
        targetArtist: String,
        targetDurSec: Double?
    ): LyricsResult? {
        data class ParsedCand(
            val res: LyricsResult,
            val durSec: Double?,
            val firstMs: Long?,
            val lineCount: Int,
            val titleMatch: Boolean
        )

        val normT = MetadataSanitizer.normalizeText(targetTitle)
        val normA = MetadataSanitizer.normalizeText(targetArtist)
        val artistFirst = normA.split(' ').firstOrNull().orEmpty()

        val parsed = candidates.mapNotNull { item ->
            val res = parseLrclibSingle(item) ?: return@mapNotNull null
            val dur = if (item.has("duration") && !item.isNull("duration")) {
                item.optDouble("duration", -1.0).takeIf { it > 15.0 }
            } else {
                null
            }
            val (firstMs, count) = res.syncedLyrics?.let { inspectLrcTimestamps(it) } ?: (null to 0)
            val ct = MetadataSanitizer.normalizeText(res.trackName)
            val titleMatch = normT.isNotEmpty() && (ct == normT || ct.contains(normT) || normT.contains(ct))
            ParsedCand(res, dur, firstMs, count, titleMatch)
        }
        if (parsed.isEmpty()) return null

        // Median first-timestamp consensus across title-matching synced candidates
        // rejects +16s shifted outlier uploads automatically!
        val startSamples = parsed
            .filter { it.titleMatch && it.lineCount >= 6 && it.firstMs != null }
            .mapNotNull { it.firstMs }
            .sorted()
        val medianStartMs = if (startSamples.size >= 2) startSamples[startSamples.size / 2] else null

        val targetIsLatin = targetTitle.all { it.code < 128 || it.isWhitespace() } &&
            targetArtist.all { it.code < 128 || it.isWhitespace() }

        var bestRes: LyricsResult? = null
        var bestScore = Int.MIN_VALUE

        for (c in parsed) {
            var score = 0
            val ct = MetadataSanitizer.normalizeText(c.res.trackName)
            val ca = MetadataSanitizer.normalizeText(c.res.artistName)

            score += when {
                ct == normT -> 130
                c.titleMatch -> 75
                else -> -140
            }

            if (normA.isNotEmpty() && !MetadataSanitizer.isJunkArtistName(targetArtist)) {
                score += when {
                    ca == normA || ca.contains(normA) || normA.contains(ca) -> 95
                    artistFirst.length >= 3 && ca.contains(artistFirst) -> 65
                    else -> -55
                }
            }

            if (targetIsLatin) {
                val body = c.res.syncedLyrics ?: c.res.plainLyrics ?: ""
                if (hasMostlyCjkOrHangul(body) || hasMostlyCjkOrHangul(c.res.artistName)) {
                    score -= 260
                }
            }

            if (c.res.syncedLyrics != null) {
                score += 120
                if (c.lineCount >= 10) score += 30
                else if (c.lineCount < 4) score -= 90
            }

            if (targetDurSec != null && c.durSec != null) {
                val diff = abs(targetDurSec - c.durSec)
                score += when {
                    diff <= 2.5 -> 115
                    diff <= 6.0 -> 80
                    diff <= 12.0 -> 35
                    diff <= 20.0 -> -25
                    else -> -95
                }
            }

            if (medianStartMs != null && c.firstMs != null) {
                val delta = abs(c.firstMs - medianStartMs)
                if (delta <= 3_500L) score += 80
                else if (delta >= 7_000L) score -= 120
            }

            if (score > bestScore) {
                bestScore = score
                bestRes = c.res
            }
        }
        return bestRes
    }

    fun parseSyncedLrc(lrc: String, trackDurationMs: Long = 0L): List<LyricLine> {
        val rawEntries = mutableListOf<Pair<Long, String>>()
        for (line in lrc.lineSequence()) {
            val matches = TIME_TAG_REGEX.findAll(line).toList()
            if (matches.isEmpty()) continue
            val text = line.replace(TIME_TAG_REGEX, "").trim()
            if (text.isEmpty()) continue
            for (m in matches) {
                val mm = m.groupValues[1].toLongOrNull() ?: continue
                val ss = m.groupValues[2].toLongOrNull() ?: continue
                val fracRaw = m.groupValues[3]
                val frac = when (fracRaw.length) {
                    0 -> 0L
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fracRaw.take(3).toLongOrNull() ?: 0L
                }
                val startMs = mm * 60_000L + ss * 1_000L + frac
                rawEntries.add(startMs to text)
            }
        }
        rawEntries.sortBy { it.first }
        if (rawEntries.isEmpty()) return emptyList()

        return rawEntries.mapIndexed { idx, (startMs, text) ->
            val nextStart = rawEntries.getOrNull(idx + 1)?.first
            val rawEnd = when {
                nextStart != null && nextStart > startMs -> nextStart
                trackDurationMs > startMs + 1000L -> trackDurationMs.coerceAtMost(startMs + 6000L)
                else -> startMs + 4200L
            }
            val endMs = rawEnd.coerceAtLeast(startMs + 900L)
            val words = buildWeightedWords(text, startMs, endMs)
            LyricLine(startMs = startMs, endMs = endMs, text = text, words = words)
        }
    }

    fun buildWeightedWords(text: String, startMs: Long, endMs: Long): List<LyricWord> {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        val tokens = clean.split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()

        val rawSpan = (endMs - startMs).coerceAtLeast(1000L)
        val estVocal = (clean.length * 165L + 450L).coerceIn(1200L, rawSpan)
        val effectiveSpan = estVocal.coerceAtLeast((rawSpan * 0.78).toLong()).coerceAtMost(rawSpan)

        val weights = tokens.map { w ->
            val alnum = w.count { it.isLetterOrDigit() }
            val lastCh = w.lastOrNull()
            val punct = if (lastCh != null && lastCh in charArrayOf(',', ';', ':', '.', '!', '?')) 1.8 else 0.0
            (alnum + 1.4 + punct).coerceAtLeast(1.5)
        }
        val totalW = weights.sum().coerceAtLeast(1.0)
        var acc = 0.0
        return tokens.mapIndexed { i, word ->
            val wStart = startMs + ((acc / totalW) * effectiveSpan).toLong()
            acc += weights[i]
            val wEnd = if (i == tokens.lastIndex) {
                startMs + effectiveSpan
            } else {
                startMs + ((acc / totalW) * effectiveSpan).toLong()
            }
            LyricWord(word, wStart, wEnd.coerceAtLeast(wStart + 80L))
        }
    }

    /**
     * Returns Pair(activeLineIndex, activeWordIndex) at the given playback position + offset.
     */
    fun findActiveLyricAndWord(
        lines: List<LyricLine>,
        positionMs: Long,
        offsetMs: Long
    ): Pair<Int, Int> {
        if (lines.isEmpty()) return -1 to -1
        val effectivePos = (positionMs + offsetMs).coerceAtLeast(0L)
        var lineIdx = -1
        for (i in lines.indices) {
            if (lines[i].startMs <= effectivePos + 120L) {
                lineIdx = i
            } else {
                break
            }
        }
        if (lineIdx < 0) return -1 to -1
        val line = lines[lineIdx]
        if (line.words.isEmpty()) return lineIdx to -1

        var wordIdx = line.words.lastIndex
        for (i in line.words.indices) {
            if (effectivePos < line.words[i].endMs) {
                wordIdx = i
                break
            }
        }
        return lineIdx to wordIdx
    }
}
