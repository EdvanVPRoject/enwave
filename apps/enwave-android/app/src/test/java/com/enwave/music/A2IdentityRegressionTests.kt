package com.enwave.music

import com.enwave.music.data.MetadataSanitizer
import com.enwave.music.data.MusicApiRepository
import com.enwave.music.data.RecommendationEngine
import com.enwave.music.data.RecommendationSeed
import com.enwave.music.model.AudioQuality
import com.enwave.music.model.RecordingKind
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackRegion
import com.enwave.music.model.TrackSource
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class A2IdentityRegressionTests {

    private fun loadSharedFixture(): JSONObject {
        var dir: File? = File(".").canonicalFile
        while (dir != null) {
            val candidate = File(dir, "tests/fixtures/a2_regression_cases.json")
            if (candidate.exists()) {
                return JSONObject(candidate.readText(Charsets.UTF_8))
            }
            dir = dir.parentFile
        }
        throw IllegalStateException("Shared fixture tests/fixtures/a2_regression_cases.json not found")
    }

    @Test
    fun disambiguatesBothDashOrdersUsingSharedJsonFixture() {
        val root = loadSharedFixture()
        val cases = root.getJSONArray("titleArtistDisambiguation")
        assertTrue(cases.length() >= 3)

        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val rawTitle = c.getString("rawTitle")
            val rawUploader = c.getString("rawUploader")
            val refArtist = if (c.isNull("referenceArtist")) null else c.optString("referenceArtist", "")
            val expectedTitle = c.getString("expectedTitle")
            val expectedArtist = c.getString("expectedArtist")

            val (actualTitle, actualArtist) = MetadataSanitizer.sanitizeTitleArtist(
                rawTitle = rawTitle,
                rawArtist = rawUploader,
                referenceArtist = refArtist,
                isAudiusUploader = refArtist == null
            )
            assertEquals("[$name] title mismatch", expectedTitle, actualTitle)
            assertEquals("[$name] artist mismatch", expectedArtist, actualArtist)
        }
    }

    @Test
    fun classifiesGenreRegionAndRecordingKindWithoutFalseSubstrings() {
        val root = loadSharedFixture()
        val cases = root.getJSONArray("classification")
        assertTrue(cases.length() >= 4)

        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val title = c.getString("title")
            val artist = c.getString("artist")
            val category = if (c.isNull("category")) null else c.optString("category", "")
            val durationMs = c.getLong("durationMs")

            val actualVibe = RecommendationEngine.classifyTrackVibe(title, artist, category, durationMs)
            val actualRegion = RecommendationEngine.detectRegion(title, artist)
            val actualKind = MetadataSanitizer.classifyRecordingKind(
                title = title,
                artist = artist,
                durationMs = durationMs,
                explicitCategory = category
            )

            if (c.has("expectedVibe") && !c.isNull("expectedVibe")) {
                assertEquals("[$name] expected vibe", c.getString("expectedVibe"), actualVibe.name)
            }
            if (c.has("expectedRecordingKind") && !c.isNull("expectedRecordingKind")) {
                assertEquals("[$name] expected recording kind", c.getString("expectedRecordingKind"), actualKind.name)
            }
            c.optJSONArray("forbiddenVibes")?.let { arr ->
                for (j in 0 until arr.length()) {
                    assertNotEquals("[$name] forbidden vibe ${arr.getString(j)}", arr.getString(j), actualVibe.name)
                }
            }
            c.optJSONArray("forbiddenRegions")?.let { arr ->
                for (j in 0 until arr.length()) {
                    assertNotEquals("[$name] forbidden region ${arr.getString(j)}", arr.getString(j), actualRegion.name)
                }
            }
        }
    }

    @Test
    fun filtersIneligibleCandidatesBeforeDedupRegardlessOfInputOrder() {
        val root = loadSharedFixture()
        val block = root.getJSONObject("filterBeforeDedup")
        val seedJson = block.getJSONObject("seed")
        val seed = RecommendationSeed(
            trackId = seedJson.getString("id"),
            title = seedJson.getString("title"),
            artist = seedJson.getString("artist"),
            category = seedJson.optString("category", "Original"),
            durationMs = seedJson.getLong("durationMs")
        )
        val excludedIds = mutableSetOf<String>()
        val exclArr = block.getJSONArray("excludedIds")
        for (i in 0 until exclArr.length()) excludedIds.add(exclArr.getString(i))

        val candArr = block.getJSONArray("candidates")
        val candidates = (0 until candArr.length()).map { i ->
            val o = candArr.getJSONObject(i)
            TrackItem(
                id = o.getString("id"),
                source = TrackSource.AUDIUS,
                title = o.getString("title"),
                artist = o.getString("artist"),
                streamUrl = "https://example.com/${o.getString("id")}",
                category = o.optString("category", "Original"),
                durationMs = o.getLong("durationMs"),
                qualityScore = 80
            )
        }
        val expectedId = block.getString("expectedSurvivingId")
        val seedVibe = RecommendationEngine.classifyTrackVibe(seed.title, seed.artist, seed.category, seed.durationMs)

        // Forward order
        val rankedForward = RecommendationEngine.rankRecommendations(
            seed = seed,
            seedVibe = seedVibe,
            candidates = candidates,
            excludedIds = excludedIds,
            excludedNormTitles = emptySet(),
            limit = 5
        )
        assertTrue("Forward order must keep $expectedId", rankedForward.any { it.id == expectedId })
        assertFalse(rankedForward.any { it.id in excludedIds })

        // Reversed order
        val rankedReverse = RecommendationEngine.rankRecommendations(
            seed = seed,
            seedVibe = seedVibe,
            candidates = candidates.reversed(),
            excludedIds = excludedIds,
            excludedNormTitles = emptySet(),
            limit = 5
        )
        assertTrue("Reversed order must keep $expectedId", rankedReverse.any { it.id == expectedId })
        assertFalse(rankedReverse.any { it.id in excludedIds })
    }

    @Test
    fun limitsMultipleUploadsOfSameWorkToAtMostOneInAutoPlay() {
        val root = loadSharedFixture()
        val block = root.getJSONObject("sameWorkDedup")
        val seedJson = block.getJSONObject("seed")
        val seed = RecommendationSeed(
            trackId = seedJson.getString("id"),
            title = seedJson.getString("title"),
            artist = seedJson.getString("artist"),
            category = seedJson.optString("category", "Original"),
            durationMs = seedJson.getLong("durationMs")
        )
        val candArr = block.getJSONArray("candidates")
        val candidates = (0 until candArr.length()).map { i ->
            val o = candArr.getJSONObject(i)
            val title = o.getString("title")
            val artist = o.getString("artist")
            TrackItem(
                id = o.getString("id"),
                source = TrackSource.AUDIUS,
                title = title,
                artist = artist,
                streamUrl = "https://example.com/${o.getString("id")}",
                category = o.optString("category", "Original"),
                durationMs = o.getLong("durationMs"),
                qualityScore = 80,
                workKey = MetadataSanitizer.computeWorkKey(title, artist)
            )
        }
        val workTitle = block.getString("workTitle")
        val maxAllowed = block.getInt("maxAllowedForWork")

        val seedVibe = RecommendationEngine.classifyTrackVibe(seed.title, seed.artist, seed.category, seed.durationMs)
        val ranked = RecommendationEngine.rankRecommendations(
            seed = seed,
            seedVibe = seedVibe,
            candidates = candidates,
            excludedIds = emptySet(),
            excludedNormTitles = emptySet(),
            limit = 6
        )

        val sameWorkCount = ranked.count {
            MetadataSanitizer.normalizeText(it.title).contains(workTitle)
        }
        assertTrue("Expected at most $maxAllowed version(s) of $workTitle, got $sameWorkCount", sameWorkCount <= maxAllowed)
        assertEquals(2, ranked.size) // 1 To The Bone + 1 Rehat
    }

    @Test
    fun explicitVersionSearchFindsCoverLiveRemixAndLabelsPreviews() {
        val original = TrackItem(
            id = "audius:orig",
            source = TrackSource.AUDIUS,
            title = "Evaluasi",
            artist = "Hindia",
            streamUrl = "https://example.com/orig.mp3",
            category = "Original",
            recordingKind = RecordingKind.ORIGINAL,
            durationMs = 194_000L,
            qualityScore = 85
        )
        val cover = TrackItem(
            id = "audius:cov",
            source = TrackSource.AUDIUS,
            title = "Evaluasi (Acoustic Cover)",
            artist = "Fiersa Besari",
            streamUrl = "https://example.com/cov.mp3",
            category = "Cover / Versi",
            recordingKind = RecordingKind.COVER,
            durationMs = 205_000L,
            qualityScore = 80
        )
        val live = TrackItem(
            id = "audius:live",
            source = TrackSource.AUDIUS,
            title = "Evaluasi (Live Session)",
            artist = "Hindia",
            streamUrl = "https://example.com/live.mp3",
            category = "Cover / Versi",
            recordingKind = RecordingKind.LIVE,
            durationMs = 230_000L,
            qualityScore = 80
        )
        val preview = TrackItem(
            id = "itunes:99",
            source = TrackSource.ITUNES_PREVIEW,
            title = "Evaluasi",
            artist = "Hindia",
            streamUrl = "https://example.com/preview.m4a",
            durationMs = 30_000L,
            qualityScore = 85
        )

        val coverSearch = MusicApiRepository.rankAndFilterTracks(
            "Evaluasi cover",
            listOf(original, cover, live, preview),
            AudioQuality.MAX
        )
        assertEquals("audius:cov", coverSearch.first().id)

        val liveSearch = MusicApiRepository.rankAndFilterTracks(
            "Evaluasi live",
            listOf(original, cover, live, preview),
            AudioQuality.MAX
        )
        assertEquals("audius:live", liveSearch.first().id)

        val previewResult = coverSearch.firstOrNull { it.source == TrackSource.ITUNES_PREVIEW }
        if (previewResult != null) {
            assertEquals("Cuplikan 30 dtk", previewResult.category)
            assertEquals("Cuplikan 30 dtk", previewResult.formatLabel)
            assertEquals(RecordingKind.PREVIEW, previewResult.recordingKind)
        }

        // Previews MUST NEVER enter autoplay
        val seed = RecommendationSeed("seed:x", "Mangu", "Fourtwnty", "Original", 260_000L)
        val recs = RecommendationEngine.rankRecommendations(
            seed = seed,
            seedVibe = RecommendationEngine.classifyTrackVibe(seed.title, seed.artist, seed.category, seed.durationMs),
            candidates = listOf(preview, original),
            excludedIds = emptySet(),
            excludedNormTitles = emptySet(),
            limit = 5
        )
        assertFalse(recs.any { it.source == TrackSource.ITUNES_PREVIEW })
        assertEquals(listOf("audius:orig"), recs.map { it.id })
    }

    @Test
    fun a3HonestAudioLabelsNeverClaim320KbpsFromSourceAlone() {
        val audius = TrackItem(
            id = "audius:999",
            source = TrackSource.AUDIUS,
            title = "Evaluasi",
            artist = "Hindia",
            streamUrl = "https://example.com/stream",
            qualityScore = 92
        )
        assertFalse("Audius without verified bitrate must not claim 320 kbps", audius.qualityBadgeLabel().contains("320"))
        assertEquals("Streaming · Audius", audius.qualityBadgeLabel())
        assertEquals(92, audius.credibilityScore)

        val verifiedMp3 = TrackItem(
            id = "archive:test/a.mp3",
            source = TrackSource.ARCHIVE_FLAC,
            title = "Verified Song",
            artist = "Artist",
            streamUrl = "https://archive.org/download/test/a.mp3",
            fileExt = "mp3",
            verifiedCodec = "MP3",
            verifiedBitrateKbps = 256
        )
        assertEquals("MP3 256 kbps", verifiedMp3.qualityBadgeLabel())

        val offline = TrackItem(
            id = "audius:off",
            source = TrackSource.OFFLINE,
            title = "Offline Song",
            artist = "Artist",
            streamUrl = "file:///tmp/a.mp3",
            fileExt = "mp3"
        )
        assertEquals("Tersimpan", offline.qualityBadgeLabel())
    }
}
