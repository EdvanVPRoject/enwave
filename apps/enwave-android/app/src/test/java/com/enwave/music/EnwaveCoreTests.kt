package com.enwave.music

import com.enwave.music.data.LyricsParser
import com.enwave.music.data.MetadataSanitizer
import com.enwave.music.data.MusicApiRepository
import com.enwave.music.data.RecommendationEngine
import com.enwave.music.data.RecommendationSeed
import com.enwave.music.data.TrackVibe
import com.enwave.music.model.AudioQuality
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnwaveCoreTests {

    @Test
    fun sanitizesAudiusUploadersEmailsAndJunkPrefixes() {
        val (t1, a1) = MetadataSanitizer.sanitizeTrackTitleArtist(
            "Fourtwnty - Aku Bukan Binatang",
            "quq03954@uooos.com"
        )
        assertEquals("Aku Bukan Binatang", t1)
        assertEquals("Fourtwnty", a1)

        val (t2, a2) = MetadataSanitizer.sanitizeAudiusTitleArtist(
            "Fiersa Besari – iris (THE GOO GOO DOLLS cover)",
            "lanmun"
        )
        assertEquals("Fiersa Besari", a2)
        assertTrue(t2.lowercase().startsWith("iris"))

        val (t3, a3) = MetadataSanitizer.sanitizeAudiusTitleArtist(
            "yt5s.com - hindia -evakuasi (128 kbps)",
            "Khaeripo"
        )
        assertEquals("hindia", a3)
        assertEquals("evakuasi", t3)

        val (t4, a4) = MetadataSanitizer.sanitizeAudiusTitleArtist(
            "Runtuh - Feby Putri feat. Fiersa Besari (Official Audio)",
            "Raka"
        )
        assertEquals("Runtuh", t4)
        assertEquals("Feby Putri feat. Fiersa Besari", a4)
    }

    @Test
    fun extractsCoverOriginalArtistForLyricsAndRewritesFlakyAudiusMirror() {
        val (cleanTitle, cleanArtist) = MetadataSanitizer.cleanTitleForLyrics(
            "iris (THE GOO GOO DOLLS cover)",
            "Fiersa Besari"
        )
        assertEquals("iris", cleanTitle)
        assertEquals("THE GOO GOO DOLLS", cleanArtist)

        val artJson = JSONObject().apply {
            put("480x480", "https://audius-creator-10.theblueprint.xyz/content/QmTestHash/480x480.jpg")
            put("mirrors", JSONArray(listOf("https://audius-04.staked.cloud", "https://audius-creator-16.theblueprint.xyz")))
        }
        val fixedUrl = MetadataSanitizer.pickHealthyAudiusArtwork(artJson)
        assertEquals("https://audius-04.staked.cloud/content/QmTestHash/480x480.jpg", fixedUrl)
    }

    @Test
    fun lrclibConsensusRejects16sShiftedOutlierAndCjkMismatch() {
        val outlierLrc = "[00:32.16] Pagi ke pagi\n[00:40.16] Seperti orang\n[00:47.94] Rasa bosan\n[00:55.00] Keluarlah\n[01:02.00] Sembilu\n[01:10.00] Biarlah"
        val accurateLrc = "[00:16.34] Pagi ke pagi\n[00:24.11] Seperti orang\n[00:31.96] Rasa bosan\n[00:40.29] Keluarlah\n[00:48.00] Sembilu\n[00:56.00] Biarlah"

        val cands = listOf(
            JSONObject().apply {
                put("trackName", "Zona Nyaman")
                put("artistName", "Fourtwnty")
                put("duration", 260.0)
                put("syncedLyrics", outlierLrc)
            },
            JSONObject().apply {
                put("trackName", "Zona Nyaman")
                put("artistName", "Fourtwnty")
                put("duration", 260.0)
                put("syncedLyrics", accurateLrc)
            },
            JSONObject().apply {
                put("trackName", "Zona Nyaman")
                put("artistName", "Fourtwnty")
                put("duration", 255.0)
                put("syncedLyrics", accurateLrc)
            }
        )

        val picked = LyricsParser.selectBestLrclibCandidate(cands, "Zona Nyaman", "Fourtwnty", 260.0)
        assertNotNull(picked)
        assertTrue(picked!!.syncedLyrics!!.startsWith("[00:16.34]"))

        // CJK Guard for ASCII "Iris"
        val irisCands = listOf(
            JSONObject().apply {
                put("trackName", "Iris")
                put("artistName", "Eir Aoi")
                put("duration", 260.0)
                put("syncedLyrics", "[00:10.00] 君がくれた言葉をずっと抱きしめて\n[00:16.00] 涙がこぼれないように空を見上げた\n[00:22.00] 夢の続きを今ここで歌うよ\n[00:28.00] 明日へ向かう風に乗って")
            },
            JSONObject().apply {
                put("trackName", "Iris")
                put("artistName", "The Goo Goo Dolls")
                put("duration", 289.0)
                put("syncedLyrics", "[00:15.00] And I'd give up forever to touch you\n[00:21.00] Cause I know that you feel me somehow\n[00:27.00] You're the closest to heaven that I'll ever be\n[00:33.00] And I don't want to go home right now")
            }
        )
        val irisPicked = LyricsParser.selectBestLrclibCandidate(irisCands, "Iris", "The Goo Goo Dolls", 267.0)
        assertNotNull(irisPicked)
        assertEquals("The Goo Goo Dolls", irisPicked!!.artistName)
    }

    @Test
    fun parsesWordLevelKaraokeLyricsAndAppliesOffset() {
        val lrc = "[00:10.00] Termangu hatiku\n[00:14.00] Melihat dirimu"
        val lines = LyricsParser.parseSyncedLrc(lrc, 200_000L)
        assertEquals(2, lines.size)
        assertEquals(2, lines[0].words.size)
        assertEquals("Termangu", lines[0].words[0].text)

        val (lineIdx0, wordIdx0) = LyricsParser.findActiveLyricAndWord(lines, 10_200L, 0L)
        assertEquals(0, lineIdx0)
        assertEquals(0, wordIdx0)

        // +500ms offset shifts 13_600ms into second line [00:14.00]
        val (lineIdxShifted, _) = LyricsParser.findActiveLyricAndWord(lines, 13_600L, 500L)
        assertEquals(1, lineIdxShifted)
    }

    @Test
    fun indieIdAutoPlayNeverJumpsToDjRemixOrHistory() {
        fun sample(id: String, title: String, artist: String, durMs: Long) = TrackItem(
            id = id,
            source = TrackSource.AUDIUS,
            title = title,
            artist = artist,
            streamUrl = "https://example.com/$id",
            durationMs = durMs
        )

        val seed = RecommendationSeed("audius:mangu", "Mangu", "fourtwnty", "Original", 262_000L)
        val vibe = RecommendationEngine.classifyTrackVibe(seed.title, seed.artist, seed.category, seed.durationMs)
        assertEquals(TrackVibe.INDIE_ID, vibe)

        val candidates = listOf(
            sample("c1", "DJ Mangu Jedag Jedug Full Bass", "DJ Remix", 240_000L),
            sample("c2", "Playlist Indo 1 Jam Nonstop", "Channel", 3_600_000L),
            sample("c3", "Evaluasi", "Hindia", 194_000L),
            sample("c4", "Runtuh", "Fiersa Besari", 223_000L),
            sample("c5", "Zona Nyaman", "Fourtwnty", 260_000L)
        )

        val ranked = RecommendationEngine.rankRecommendations(
            seed = seed,
            seedVibe = vibe,
            candidates = candidates,
            excludedIds = setOf("c4"),
            excludedNormTitles = emptySet(),
            limit = 5
        )
        assertEquals(2, ranked.size)
        assertTrue(ranked.all { it.id == "c3" || it.id == "c5" })
        assertFalse(ranked.any { it.id == "c1" || it.id == "c2" || it.id == "c4" })
    }

    @Test
    fun qualityRankingPrefersMaxFlacDefaultAndHighAudius() {
        assertEquals(AudioQuality.MAX, AudioQuality.fromWire(""))
        assertEquals(AudioQuality.MAX, AudioQuality.fromWire("max"))
        assertEquals(AudioQuality.HIGH, AudioQuality.fromWire("high"))
        assertEquals(AudioQuality.STANDARD, AudioQuality.fromWire("standard"))

        val flac = TrackItem(
            id = "archive:1",
            source = TrackSource.ARCHIVE_FLAC,
            title = "Autumn Leaves",
            artist = "Jazz Quartet",
            streamUrl = "https://archive.org/download/1/a.flac",
            formatLabel = "FLAC Lossless",
            durationMs = 240_000L,
            fileExt = "flac",
            category = "Original"
        )
        val audius = TrackItem(
            id = "audius:1",
            source = TrackSource.AUDIUS,
            title = "Autumn Leaves",
            artist = "Jazz Quartet",
            streamUrl = "https://audius/1",
            formatLabel = "320 kbps",
            durationMs = 240_000L,
            fileExt = "mp3",
            category = "Original"
        )
        val preview = TrackItem(
            id = "itunes:1",
            source = TrackSource.ITUNES_PREVIEW,
            title = "Autumn Leaves",
            artist = "Jazz Quartet",
            streamUrl = "https://itunes/1",
            formatLabel = "Preview 30s",
            durationMs = 30_000L,
            fileExt = "m4a",
            category = "Original"
        )

        val rankedMax = MusicApiRepository.rankAndFilterTracks("Autumn Leaves", listOf(preview, audius, flac), AudioQuality.MAX)
        assertEquals("archive:1", rankedMax[0].id)
        assertEquals("audius:1", rankedMax[1].id)
        assertEquals("itunes:1", rankedMax[2].id)

        val rankedHigh = MusicApiRepository.rankAndFilterTracks("Autumn Leaves", listOf(preview, flac, audius), AudioQuality.HIGH)
        assertEquals("audius:1", rankedHigh[0].id)
        assertEquals("archive:1", rankedHigh[1].id)
    }
}
