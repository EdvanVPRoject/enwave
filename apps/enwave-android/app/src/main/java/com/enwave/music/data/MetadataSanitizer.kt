package com.enwave.music.data

import org.json.JSONObject

object MetadataSanitizer {

    private val JUNK_PREFIXES = listOf(
        "yt5s.com - ",
        "yt5s.io - ",
        "y2mate.com - ",
        "ssstik.io - ",
        "mp3juices - ",
        "savefrom.net - ",
        "snaptik - "
    )

    private val BITRATE_TAGS = listOf(
        "(128 kbps)", "[128 kbps]", "(128kbps)",
        "(320 kbps)", "[320 kbps]", "(320kbps)"
    )

    private val LYRIC_NOISE_WORDS = setOf(
        "official", "music", "video", "mv", "lyric", "lyrics",
        "lirik", "terjemahan", "audio", "visualizer", "hd", "4k", "remastered"
    )

    private val COMPILATION_KEYWORDS = setOf(
        "dj", "tiktok", "spotify", "hits", "viral", "mix", "megamix",
        "mashup", "nonstop", "playlist", "kumpulan", "compilation",
        "chart", "top", "terbaru", "full", "album", "remix"
    )

    fun normalizeText(input: String): String {
        val sb = StringBuilder(input.length)
        var prevSpace = true
        for (ch in input) {
            if (ch.isLetterOrDigit()) {
                sb.append(ch.lowercaseChar())
                prevSpace = false
            } else if (!prevSpace) {
                sb.append(' ')
                prevSpace = true
            }
        }
        return sb.toString().trim()
    }

    fun tokenizeQuery(query: String): List<String> {
        val norm = normalizeText(query)
        val raw = norm.split(' ').filter { it.isNotEmpty() }
        val meaningful = raw.filter { it.length >= 2 }
        return meaningful.ifEmpty { raw }
    }

    fun isYearToken(tok: String): Boolean {
        return tok.length == 4 && tok.startsWith("20") && tok.all { it.isDigit() }
    }

    fun isCompilationQuery(tokens: List<String>): Boolean {
        return tokens.any { it in COMPILATION_KEYWORDS || isYearToken(it) }
    }

    fun splitDashOnce(input: String): Pair<String, String>? {
        val seps = listOf(" – ", " — ", " - ", " -", "- ")
        for (sep in seps) {
            val idx = input.indexOf(sep)
            if (idx > 0) {
                val left = input.substring(0, idx).trim()
                val right = input.substring(idx + sep.length).trim()
                if (left.isNotEmpty() && right.isNotEmpty()) {
                    return left to right
                }
            }
        }
        return null
    }

    fun stripJunkTitlePrefixes(raw: String): String {
        var s = raw.trim()
        val lower = s.lowercase()
        for (prefix in JUNK_PREFIXES) {
            if (lower.startsWith(prefix)) {
                s = s.substring(prefix.length).trim()
                break
            }
        }
        for (tag in BITRATE_TAGS) {
            val idx = s.lowercase().indexOf(tag)
            if (idx >= 0) {
                s = (s.substring(0, idx) + s.substring(idx + tag.length)).trim()
            }
        }
        return s
    }

    private val LOW_QUALITY_RIP_MARKERS = listOf(
        "yt5s.com", "yt5s.io", "y2mate.com", "y2mate", "ssstik.io", "ssstik",
        "mp3juices", "savefrom.net", "snaptik", "x2convert", "flvto", "ytmp3",
        "128 kbps", "128kbps", "96 kbps", "96kbps", "64 kbps", "64kbps",
        "voice memo", "rekaman hp", "fancam", "live cam", "earrape", "bass boosted 1000"
    )

    fun isLowQualityRip(rawTitle: String, rawUploader: String = ""): Boolean {
        val tLow = rawTitle.lowercase()
        val uLow = rawUploader.lowercase()
        if (LOW_QUALITY_RIP_MARKERS.any { tLow.contains(it) || uLow.contains(it) }) return true
        return false
    }

    fun isJunkArtistName(artist: String): Boolean {
        val trimmed = artist.trim()
        if (trimmed.isEmpty()) return true
        val low = trimmed.lowercase()
        if (low.contains("@") ||
            low.contains(".com") ||
            low.contains(".net") ||
            low.contains(".id") ||
            low == "audius artist" ||
            low == "unknown" ||
            low == "youtube" ||
            low == "various artists"
        ) {
            return true
        }
        val digits = trimmed.count { it.isDigit() }
        val letters = trimmed.count { it.isLetter() }
        return digits >= 4 && !trimmed.contains(' ') && letters <= digits + 4
    }

    fun sanitizeTrackTitleArtist(rawTitle: String, rawArtist: String): Pair<String, String> {
        return sanitizeInner(rawTitle, rawArtist, isAudiusUploader = false)
    }

    fun sanitizeAudiusTitleArtist(rawTitle: String, rawUploader: String): Pair<String, String> {
        return sanitizeInner(rawTitle, rawUploader, isAudiusUploader = true)
    }

    private fun sanitizeInner(
        rawTitle: String,
        rawArtist: String,
        isAudiusUploader: Boolean
    ): Pair<String, String> {
        var title = stripJunkTitlePrefixes(rawTitle)
        var artist = rawArtist
            .replace(" - Topic", "")
            .replace("- Topic", "")
            .replace("VEVO", "")
            .trim()

        val split = splitDashOnce(title)
        if (split != null) {
            val (l, r) = split
            val leftIsTrackNum = l.all { it.isDigit() || it == '.' }
            if (!leftIsTrackNum && l.isNotEmpty() && r.isNotEmpty() && l.length <= 45) {
                val lowArtist = artist.lowercase()
                val normA = normalizeText(artist)
                val normL = normalizeText(l)
                val uploaderUnrelated = isAudiusUploader &&
                    normL.isNotEmpty() &&
                    !normA.contains(normL) &&
                    !normL.contains(normA)
                val shouldExtract = isJunkArtistName(artist) ||
                    uploaderUnrelated ||
                    lowArtist.contains("official") ||
                    lowArtist.contains("music") ||
                    lowArtist.contains("channel") ||
                    lowArtist.contains("records") ||
                    lowArtist.contains("entertainment") ||
                    normA == normL
                if (shouldExtract) {
                    val rLow = r.lowercase()
                    val lLow = l.lowercase()
                    if ((rLow.contains("feat.") || rLow.contains("ft.")) &&
                        !lLow.contains("feat.") &&
                        !lLow.contains("ft.")
                    ) {
                        title = l
                        artist = r.substringBefore('(').substringBefore('[').trim()
                    } else {
                        artist = l
                        title = r
                    }
                }
            }
        }

        if (isJunkArtistName(artist)) {
            artist = "Artis"
        }
        return title to artist
    }

    fun extractCoverOriginalArtist(rawTitle: String): String? {
        var startIdx: Int? = null
        for (i in rawTitle.indices) {
            val ch = rawTitle[i]
            if (ch == '(' || ch == '[') {
                startIdx = i + 1
            } else if ((ch == ')' || ch == ']') && startIdx != null) {
                val inside = rawTitle.substring(startIdx, i).trim()
                startIdx = null
                val low = inside.lowercase()
                if (low.endsWith(" cover")) {
                    val candidate = inside.substring(0, inside.length - " cover".length).trim()
                    if (candidate.length >= 2 && !candidate.lowercase().startsWith("by ")) {
                        return candidate
                    }
                }
            }
        }
        return null
    }

    fun cleanTitleForLyrics(rawTitle: String, rawArtist: String): Pair<String, String> {
        val cleanedPrefix = stripJunkTitlePrefixes(rawTitle)
        val beforePipe = cleanedPrefix.substringBefore('|').trim()
        val coverOrigArtist = extractCoverOriginalArtist(beforePipe)

        val stripped = StringBuilder(beforePipe.length)
        var parenDepth = 0
        var bracketDepth = 0
        for (ch in beforePipe) {
            when (ch) {
                '(' -> parenDepth++
                ')' -> parenDepth = (parenDepth - 1).coerceAtLeast(0)
                '[' -> bracketDepth++
                ']' -> bracketDepth = (bracketDepth - 1).coerceAtLeast(0)
                else -> if (parenDepth == 0 && bracketDepth == 0) stripped.append(ch)
            }
        }

        var workingTitle = stripped.toString().trim()
        var workingArtist = rawArtist
            .replace("- Topic", "")
            .replace("VEVO", "")
            .trim()

        val split = splitDashOnce(workingTitle)
        if (split != null) {
            val (l, r) = split
            if (l.isNotEmpty() && r.isNotEmpty() && l.length <= 45) {
                val normA = normalizeText(workingArtist)
                val normL = normalizeText(l)
                if (workingArtist.isEmpty() ||
                    isJunkArtistName(workingArtist) ||
                    normA.contains(normL) ||
                    (normL.isNotEmpty() && !normL.contains(normA)) ||
                    workingArtist.lowercase().contains("official") ||
                    workingArtist.lowercase().contains("channel") ||
                    workingArtist.lowercase().contains("music")
                ) {
                    workingArtist = l
                }
                workingTitle = r
            }
        }

        val cleanedWords = workingTitle.split(Regex("\\s+")).filter { w ->
            val low = w.trim { !it.isLetterOrDigit() }.lowercase()
            low.isNotEmpty() && low !in LYRIC_NOISE_WORDS
        }
        val finalTitle = if (cleanedWords.isEmpty()) workingTitle else cleanedWords.joinToString(" ")
        val finalArtist = coverOrigArtist ?: workingArtist
        return finalTitle.trim() to finalArtist
    }

    fun extractYear(raw: String?): Int? {
        if (raw == null || raw.length < 4) return null
        val y = raw.substring(0, 4).toIntOrNull() ?: return null
        return if (y in 2000..2100) y else null
    }

    fun classifyTrackKind(
        title: String,
        artist: String,
        durationMs: Long?,
        isPlaylist: Boolean = false
    ): String {
        if (isPlaylist) return "Playlist"
        val titleLc = normalizeText(title)
        val artistLc = normalizeText(artist)
        val words = titleLc.split(' ').filter { it.isNotEmpty() }
        val artistWords = artistLc.split(' ').filter { it.isNotEmpty() }

        if ((durationMs != null && durationMs >= 480_000L) ||
            words.any { it in setOf("mix", "mashup", "megamix", "nonstop", "compilation", "set") }
        ) {
            return "Mix Panjang"
        }

        if (words.any {
                it in setOf(
                    "remix", "dj", "jedag", "jedug", "breakbeat", "funkot",
                    "koplo", "slowed", "reverb", "nightcore", "bootleg", "edit"
                )
            } || "dj" in artistWords || titleLc.contains("speed up") || titleLc.contains("sped up")
        ) {
            return "Remix / DJ"
        }

        if (words.any { it in setOf("acoustic", "akustik", "live", "cover", "karaoke", "instrumental", "lirik") }) {
            return "Cover / Versi"
        }

        return "Original"
    }

    fun pickHealthyAudiusArtwork(artworkObj: JSONObject?): String? {
        if (artworkObj == null) return null
        val raw = listOf("480x480", "1000x1000", "150x150")
            .asSequence()
            .map { artworkObj.optString(it, "") }
            .firstOrNull { it.startsWith("http") }
            ?: return null

        val isFlaky = raw.contains("theblueprint.xyz") || raw.contains("audius-content-")
        if (isFlaky) {
            val mirrors = artworkObj.optJSONArray("mirrors")
            val pathIdx = raw.indexOf("/content/")
            if (mirrors != null && pathIdx >= 0) {
                val suffix = raw.substring(pathIdx)
                for (i in 0 until mirrors.length()) {
                    val m = mirrors.optString(i, "")
                    if (m.startsWith("http") && !m.contains("theblueprint.xyz")) {
                        return m.trimEnd('/') + suffix
                    }
                }
            }
        }
        return raw
    }

    fun shortTrackButtonLabel(raw: String, maxChars: Int = 11): String {
        var cleaned = raw.replace(Regex("\\(.*?\\)|\\[.*?\\]"), "").trim()
        val sep = when {
            cleaned.contains(" – ") -> " – "
            cleaned.contains(" - ") -> " - "
            else -> null
        }
        if (sep != null) {
            val right = cleaned.substringAfter(sep).trim()
            if (right.isNotEmpty()) cleaned = right
        }
        if (cleaned.length <= maxChars) return cleaned
        return cleaned.take(maxChars - 1).trimEnd() + "…"
    }
}
