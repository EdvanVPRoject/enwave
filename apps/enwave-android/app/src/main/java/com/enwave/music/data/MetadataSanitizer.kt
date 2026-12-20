package com.enwave.music.data

import com.enwave.music.model.RecordingKind
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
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

    private val BITRATE_TAG_REGEX = Regex("""\s*[\[(]\s*(?:64|96|128|160|192|256|320)\s*k(?:bps)?\s*[\])]""", RegexOption.IGNORE_CASE)

    private val KNOWN_ARTISTS = setOf(
        "fourtwnty", "hindia", "fiersa besari", "nadhif basalamah", "tulus",
        "bernadya", "sal priadi", "pamungkas", "juicy luicy", "payung teduh",
        "sheila on 7", "dewa 19", "mahalini", "lyodra", "tiara andini",
        "rizky febian", "febi putri", "feby putri", "feast", "reality club",
        "efek rumah kaca", "barasuara", "danilla", "ardhito pramono", "kunto aji",
        "raisa", "isyana", "noah", "peterpan", "yovie", "kahitna", "float",
        "budi doremi", "virgoun", "last child", "for revenge", "denny caknan",
        "guyon waton", "ndarboy", "happy asmara", "ed sheeran", "adele",
        "noah kahan", "taylor swift", "billie eilish", "coldplay", "bruno mars",
        "the weeknd", "drake", "sza", "kendrick lamar", "lana del rey",
        "arctic monkeys", "radiohead", "john mayer", "keshi", "niki", "rich brian"
    )

    private val VERSION_SUFFIX_WORDS = setOf(
        "acoustic", "akustik", "live", "cover", "remix", "slowed", "reverb",
        "sped", "speed", "remastered", "radio", "edit", "karaoke", "instrumental",
        "unplugged", "stripped", "demo", "version", "versi", "official", "audio", "video"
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

    fun splitWords(input: String): List<String> =
        normalizeText(input).split(' ').filter { it.isNotEmpty() }

    fun hasToken(words: List<String>, vararg targets: String): Boolean {
        if (words.isEmpty()) return false
        return targets.any { target -> words.any { it == target } }
    }

    fun hasPhrase(normalizedText: String, phrase: String): Boolean {
        if (normalizedText.isEmpty() || phrase.isEmpty()) return false
        return " $normalizedText ".contains(" $phrase ")
    }

    fun splitArtistCredits(artist: String): List<String> {
        val cleaned = artist
            .replace(" - Topic", "", ignoreCase = true)
            .replace("- Topic", "", ignoreCase = true)
            .replace("VEVO", "", ignoreCase = true)
            .trim()
        if (cleaned.isEmpty()) return emptyList()
        return cleaned
            .split(Regex("""(?i)\s*(?:feat\.?|ft\.?|&|,|;|/|\s+x\s+|\s+with\s+)\s*"""))
            .map { normalizeText(it) }
            .filter { it.isNotEmpty() }
    }

    fun extractPrimaryArtist(artist: String): String {
        return splitArtistCredits(artist).firstOrNull() ?: normalizeText(artist)
    }

    fun isKnownArtist(candidate: String): Boolean {
        val credits = splitArtistCredits(candidate)
        if (credits.isEmpty()) return false
        return credits.any { it in KNOWN_ARTISTS }
    }

    fun isGenericUploaderChannel(artist: String): Boolean {
        val low = artist.trim().lowercase()
        val words = splitWords(low)
        return hasToken(words, "official", "channel", "records", "entertainment", "tv", "uploader", "reupload") ||
            (hasToken(words, "music") && words.size <= 3)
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
        s = BITRATE_TAG_REGEX.replace(s, " ").replace(Regex("\\s+"), " ").trim()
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
        return sanitizeTitleArtist(rawTitle, rawArtist, referenceArtist = null, isAudiusUploader = false)
    }

    fun sanitizeAudiusTitleArtist(rawTitle: String, rawUploader: String): Pair<String, String> {
        return sanitizeTitleArtist(rawTitle, rawUploader, referenceArtist = null, isAudiusUploader = true)
    }

    /**
     * Evaluates both "Artist - Title" and "Title - Artist" orders using trusted reference metadata,
     * known artist catalog evidence, collaboration markers, and uploader trustworthiness.
     * When evidence is weak, preserves the original title and artist untouched.
     */
    fun sanitizeTitleArtist(
        rawTitle: String,
        rawArtist: String,
        referenceArtist: String? = null,
        isAudiusUploader: Boolean = false
    ): Pair<String, String> {
        var title = stripJunkTitlePrefixes(rawTitle)
        var artist = rawArtist
            .replace(" - Topic", "")
            .replace("- Topic", "")
            .replace("VEVO", "")
            .trim()
        val cleanRef = referenceArtist
            ?.replace(" - Topic", "")
            ?.replace("- Topic", "")
            ?.replace("VEVO", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !isJunkArtistName(it) }

        val split = splitDashOnce(title)
        if (split != null) {
            val (l, r) = split
            val leftIsTrackNum = l.all { it.isDigit() || it == '.' }
            if (!leftIsTrackNum && l.isNotEmpty() && r.isNotEmpty() && l.length <= 45) {
                val normL = normalizeText(l)
                val normR = normalizeText(r.substringBefore('(').substringBefore('[').trim())
                val normA = normalizeText(artist)
                val normRef = cleanRef?.let { normalizeText(it) }
                val primaryL = extractPrimaryArtist(l)
                val primaryR = extractPrimaryArtist(r.substringBefore('(').substringBefore('[').trim())
                val rLow = r.lowercase()
                val lLow = l.lowercase()
                val rHasFeat = rLow.contains("feat.") || rLow.contains("ft.")
                val lHasFeat = lLow.contains("feat.") || lLow.contains("ft.")

                // Score Hypothesis A (artist = left, title = right) vs Hypothesis B (title = left, artist = right)
                var scoreArtistLeft = 0
                var scoreArtistRight = 0

                if (normRef != null) {
                    val primaryRef = extractPrimaryArtist(cleanRef)
                    if (normL == normRef || primaryL == primaryRef) scoreArtistLeft += 100
                    if (normR == normRef || primaryR == primaryRef) scoreArtistRight += 100
                }
                if (!isJunkArtistName(artist) && !isGenericUploaderChannel(artist)) {
                    val primaryA = extractPrimaryArtist(artist)
                    if (normL == normA || primaryL == primaryA) scoreArtistLeft += 70
                    if (normR == normA || primaryR == primaryA) scoreArtistRight += 70
                }
                if (rHasFeat && !lHasFeat) scoreArtistRight += 55
                if (lHasFeat && !rHasFeat) scoreArtistLeft += 55

                val leftKnown = isKnownArtist(l)
                val rightKnown = isKnownArtist(r.substringBefore('(').substringBefore('[').trim())
                if (leftKnown && !rightKnown) scoreArtistLeft += 45
                if (rightKnown && !leftKnown) scoreArtistRight += 45

                val rLooksLikeVersionTag = splitWords(r).let { rw ->
                    rw.isNotEmpty() && rw.size <= 3 && rw.all { it in VERSION_SUFFIX_WORDS }
                }
                if (rLooksLikeVersionTag) {
                    // e.g. "To The Bone - Acoustic" -> NOT an artist separator!
                    scoreArtistLeft = -100
                    scoreArtistRight = -100
                }

                val uploaderUnrelated = isAudiusUploader &&
                    normL.isNotEmpty() &&
                    !normA.contains(normL) &&
                    !normL.contains(normA)
                val canExtractFallback = isJunkArtistName(artist) ||
                    isGenericUploaderChannel(artist) ||
                    uploaderUnrelated

                when {
                    scoreArtistRight > scoreArtistLeft && scoreArtistRight >= 40 -> {
                        title = l.trim()
                        artist = cleanRef?.takeIf { normR == normRef || primaryR == extractPrimaryArtist(cleanRef) }
                            ?: r.substringBefore('(').substringBefore('[').trim()
                    }
                    scoreArtistLeft > scoreArtistRight && scoreArtistLeft >= 40 -> {
                        artist = cleanRef?.takeIf { normL == normRef || primaryL == extractPrimaryArtist(cleanRef) }
                            ?: l.trim()
                        title = r.trim()
                    }
                    canExtractFallback && !rLooksLikeVersionTag -> {
                        if (rHasFeat && !lHasFeat) {
                            title = l.trim()
                            artist = r.substringBefore('(').substringBefore('[').trim()
                        } else {
                            artist = l.trim()
                            title = r.trim()
                        }
                    }
                    // Weak evidence and non-junk artist -> preserve original title/artist untouched!
                }
            }
        }

        if (isJunkArtistName(artist)) {
            artist = cleanRef ?: "Artis"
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

    /**
     * Explicit recording-kind classification separated from genre and region.
     * Never infers a compilation from a single generic word like "set" or from duration alone.
     */
    fun classifyRecordingKind(
        title: String,
        artist: String,
        durationMs: Long?,
        isPlaylist: Boolean = false,
        isPreview: Boolean = false,
        explicitCategory: String? = null
    ): RecordingKind {
        if (isPlaylist) return RecordingKind.PLAYLIST
        if (isPreview) return RecordingKind.PREVIEW

        val explicitNorm = normalizeText(explicitCategory.orEmpty())
        when (explicitNorm) {
            "playlist" -> return RecordingKind.PLAYLIST
            "cuplikan 30 dtk", "preview" -> return RecordingKind.PREVIEW
            "mix panjang", "long mix" -> return RecordingKind.LONG_MIX
        }

        val titleLc = normalizeText(title)
        val artistLc = normalizeText(artist)
        val words = titleLc.split(' ').filter { it.isNotEmpty() }
        val artistWords = artistLc.split(' ').filter { it.isNotEmpty() }

        val hasExplicitCompilationWord = hasToken(
            words,
            "megamix", "nonstop", "compilation", "mashup", "kumpulan", "playlist", "mixtape"
        ) || hasPhrase(titleLc, "1 jam") ||
            hasPhrase(titleLc, "1 hour") ||
            hasPhrase(titleLc, "non stop") ||
            hasPhrase(titleLc, "full album") ||
            (hasPhrase(titleLc, "dj set") && (durationMs == null || durationMs >= 480_000L)) ||
            (hasPhrase(titleLc, "live set") && (durationMs == null || durationMs >= 480_000L))

        val hasLongMixTokenWithDuration = hasToken(words, "mix") &&
            (
                (durationMs != null && durationMs >= 480_000L) ||
                    hasToken(words, "full", "hits", "viral", "terbaru", "2025", "2026")
                )

        if (hasExplicitCompilationWord || hasLongMixTokenWithDuration) {
            return RecordingKind.LONG_MIX
        }

        if (explicitNorm == "remix dj" || explicitNorm == "remix" || explicitNorm == "dj") {
            return RecordingKind.REMIX
        }

        if (hasToken(
                words,
                "remix", "remixed", "dj", "jedag", "jedug", "breakbeat", "funkot",
                "koplo", "slowed", "reverb", "nightcore", "bootleg", "flip"
            ) || hasToken(artistWords, "dj") ||
            hasPhrase(titleLc, "speed up") ||
            hasPhrase(titleLc, "sped up") ||
            hasPhrase(titleLc, "full bass")
        ) {
            return RecordingKind.REMIX
        }

        if (hasToken(words, "cover", "karaoke")) {
            return RecordingKind.COVER
        }
        if (hasToken(words, "live", "unplugged")) {
            return RecordingKind.LIVE
        }
        if (hasToken(words, "acoustic", "akustik", "instrumental")) {
            return RecordingKind.ACOUSTIC
        }

        if (titleLc.isEmpty() && artistLc.isEmpty()) return RecordingKind.UNKNOWN
        return RecordingKind.ORIGINAL
    }

    fun classifyTrackKind(
        title: String,
        artist: String,
        durationMs: Long?,
        isPlaylist: Boolean = false,
        isPreview: Boolean = false,
        explicitCategory: String? = null
    ): String {
        return classifyRecordingKind(
            title = title,
            artist = artist,
            durationMs = durationMs,
            isPlaylist = isPlaylist,
            isPreview = isPreview,
            explicitCategory = explicitCategory
        ).displayLabel
    }

    /**
     * Canonical work key linking alternate uploads, covers, acoustic versions, and bitrate tags
     * of the same underlying song/composition.
     */
    fun computeWorkKey(title: String, artist: String): String {
        val stripped = stripJunkTitlePrefixes(title).substringBefore('|').trim()
        val coverOriginalArtist = extractCoverOriginalArtist(stripped)

        // Remove parenthetical & bracketed tags (bitrate, official audio, acoustic, remix, live)
        val noBrackets = StringBuilder(stripped.length)
        var pDepth = 0
        var bDepth = 0
        for (ch in stripped) {
            when (ch) {
                '(' -> pDepth++
                ')' -> pDepth = (pDepth - 1).coerceAtLeast(0)
                '[' -> bDepth++
                ']' -> bDepth = (bDepth - 1).coerceAtLeast(0)
                else -> if (pDepth == 0 && bDepth == 0) noBrackets.append(ch)
            }
        }
        var core = noBrackets.toString().trim()
        // Strip trailing "- Acoustic", "- Live", "- Remix", "- Radio Edit" suffixes
        val dash = splitDashOnce(core)
        if (dash != null) {
            val (l, r) = dash
            val rWords = splitWords(r)
            if (rWords.isNotEmpty() && rWords.all { it in VERSION_SUFFIX_WORDS }) {
                core = l.trim()
            }
        }
        val coreWords = splitWords(core).filter { it !in LYRIC_NOISE_WORDS }
        val normTitle = (if (coreWords.isEmpty()) splitWords(core) else coreWords).joinToString(" ")
        val primaryArtist = extractPrimaryArtist(coverOriginalArtist ?: artist)
        return when {
            normTitle.isEmpty() -> ""
            primaryArtist.isEmpty() || primaryArtist == "artis" || primaryArtist == "unknown" -> normTitle
            else -> "$normTitle::$primaryArtist"
        }
    }

    /**
     * Recording identity key combining cleaned title, primary artist, recording kind, and duration band.
     * Keeps two distinct songs with the same title by different artists completely separate!
     */
    fun computeRecordingKey(track: TrackItem): String {
        val (cleanTitle, _) = cleanTitleForLyrics(track.title, track.artist)
        val normTitle = normalizeText(cleanTitle).ifEmpty { normalizeText(track.title) }
        val primaryArtist = extractPrimaryArtist(track.artist)
        val kind = if (track.recordingKind != RecordingKind.UNKNOWN) {
            track.recordingKind
        } else {
            classifyRecordingKind(
                title = track.title,
                artist = track.artist,
                durationMs = track.durationMs,
                isPlaylist = track.streamUrl.startsWith("playlist:"),
                isPreview = track.source == TrackSource.ITUNES_PREVIEW,
                explicitCategory = track.category
            )
        }
        val durationBucket = ((track.durationMs ?: 0L) / 10_000L)
        return "$normTitle::$primaryArtist::${kind.wireValue}::$durationBucket"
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
