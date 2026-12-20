package com.enwave.music

import com.enwave.music.data.AdaptiveExplorationConfig
import com.enwave.music.data.CandidateOrigin
import com.enwave.music.data.MetadataSanitizer
import com.enwave.music.data.RecommendationCandidate
import com.enwave.music.data.RecommendationEngine
import com.enwave.music.data.RecommendationSeed
import com.enwave.music.data.SessionRecordSample
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.SessionEndReason
import com.enwave.music.model.TasteProfile
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class A5PersonalizationTests {

    private fun loadFixture(): JSONObject {
        var dir: File? = File(".").canonicalFile
        while (dir != null) {
            val f = File(dir, "tests/fixtures/a5_personalization_cases.json")
            if (f.exists()) return JSONObject(f.readText(Charsets.UTF_8))
            dir = dir.parentFile
        }
        throw IllegalStateException("Shared fixture tests/fixtures/a5_personalization_cases.json not found")
    }

    private fun parseSeed(obj: JSONObject) = RecommendationSeed(
        trackId = obj.getString("id"),
        title = obj.getString("title"),
        artist = obj.getString("artist"),
        category = obj.optString("category", "Original"),
        durationMs = obj.optLong("durationMs", 210_000L)
    )

    private fun parseCandidates(arr: JSONArray): List<RecommendationCandidate> {
        val out = mutableListOf<RecommendationCandidate>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val tr = TrackItem(
                id = o.getString("id"),
                source = TrackSource.fromWire(o.optString("source", "audius")),
                title = o.getString("title"),
                artist = o.getString("artist"),
                streamUrl = "https://example.com/${o.getString("id")}.mp3",
                durationMs = o.optLong("durationMs", 210_000L),
                isLive = o.optBoolean("isLive", false),
                category = o.optString("category", "Original"),
                qualityScore = o.optInt("qualityScore", 80),
                workKey = MetadataSanitizer.computeWorkKey(o.getString("title"), o.getString("artist"))
            )
            out.add(RecommendationCandidate(tr, CandidateOrigin.RELATED_ARTIST))
        }
        return out
    }

    @Test
    fun a5_sharedFixtureEmptyProfileAndEvidenceGroundedReasons() {
        val sc = loadFixture().getJSONObject("scenarios").getJSONObject("empty_profile")
        val seed = parseSeed(sc.getJSONObject("seed"))
        val seedVibe = RecommendationEngine.classifyTrackVibe(seed.title, seed.artist, seed.category, seed.durationMs)
        val cands = parseCandidates(sc.getJSONArray("candidates"))

        val ranked = RecommendationEngine.rankRecommendationsDetailed(
            seed = seed,
            seedVibe = seedVibe,
            candidates = cands,
            excludedIds = emptySet(),
            excludedNormTitles = emptySet(),
            limit = 3,
            tasteProfile = TasteProfile.EMPTY,
            mode = RecommendationMode.BALANCED,
            hourOfDay = 14
        )
        assertEquals(3, ranked.size)
        // Cold-start user MUST NOT see fabricated artist-affinity or BPM/tempo reasons!
        for (r in ranked) {
            val lower = r.reason.lowercase()
            assertFalse("Must not claim frequent listening on empty profile: ${r.reason}", lower.contains("sering kamu putar"))
            assertFalse("Must not fabricate tempo/BPM: ${r.reason}", lower.contains("bpm") || lower.contains("tempo"))
        }
        // Unknown-genre candidate ("Untitled Signal 99" by "Obscure Studio") must NOT claim a fabricated genre
        val obscure = ranked.first { it.track.id == "c3" }
        assertEquals("Sesuai lagu sebelumnya", obscure.reason)
    }

    @Test
    fun a5_sharedFixtureMoodShiftEdmToIndieWith30MinBoundaryPreservesLongTermProfile() {
        val sc = loadFixture().getJSONObject("scenarios").getJSONObject("mood_shift_edm_to_indie")
        val nowMs = sc.getLong("nowMs")
        val sessionsArr = sc.getJSONArray("sessionsDesc")
        val samples = (0 until sessionsArr.length()).map { i ->
            val s = sessionsArr.getJSONObject(i)
            SessionRecordSample(
                trackId = s.getString("trackId"),
                artist = s.getString("artist"),
                vibe = s.getString("vibe"),
                workKey = null,
                origin = QueueOrigin.fromWire(s.getString("origin")),
                activePlayedMs = s.getLong("activePlayedMs"),
                durationMs = s.getLong("durationMs"),
                endReason = SessionEndReason.fromWire(s.getString("endReason")),
                endedAtMs = s.getLong("endedAtMs")
            )
        }

        // Extract active session window with 30-min inactivity cutoff: excludes s_old (EDM > 30 min prior!)
        val activeSession = RecommendationEngine.extractActiveSessionContext(samples, nowMs)
        assertEquals(3, activeSession.artists.size)
        assertFalse("Session older than 30 min cutoff must be excluded", activeSession.artists.contains("martin garrix"))
        assertTrue(activeSession.artists.containsAll(listOf("nadin amizah", "kunto aji", "hindia")))

        // Long-term EDM profile stays completely intact
        val longTermArtists = mapOf("martin garrix" to 8.0f, "calvin harris" to 7.5f, "alan walker" to 6.5f)
        val longTermVibes = mapOf("ELECTRONIC" to 6.0f)
        val profile = TasteProfile(
            artistScores = longTermArtists,
            vibeScores = longTermVibes,
            recentSessionArtists = activeSession.artists,
            recentSessionVibes = activeSession.vibes,
            recentSessionArtistWeights = activeSession.artistWeights,
            recentSessionVibeWeights = activeSession.vibeWeights,
            knownHeardArtists = (longTermArtists.keys + activeSession.artists).toSet(),
            hasHistory = true
        )

        val seed = parseSeed(sc.getJSONObject("seed"))
        val seedVibe = RecommendationEngine.classifyTrackVibe(seed.title, seed.artist, seed.category, seed.durationMs)
        val cands = parseCandidates(sc.getJSONArray("candidates"))
        val ranked = RecommendationEngine.rankRecommendationsDetailed(
            seed = seed,
            seedVibe = seedVibe,
            candidates = cands,
            excludedIds = emptySet(),
            excludedNormTitles = emptySet(),
            limit = 5,
            tasteProfile = profile,
            mode = RecommendationMode.BALANCED,
            hourOfDay = 20
        )

        // Top 3 MUST be Indie ID tracks (recent mood shift!) while EDM long-term scores remain untouched in profile!
        val top3Ids = ranked.take(3).map { it.track.id }
        assertTrue("Indie session tracks must outrank EDM during mood shift: $top3Ids", top3Ids.all { it.startsWith("indie") })
        assertEquals(8.0f, profile.artistScores["martin garrix"]!!, 0.001f)
    }

    @Test
    fun a5_sharedFixtureCrossBatchRepetitionAndSparseCatalogAndLookalikeArtistsAndBlockReversal() {
        val scenarios = loadFixture().getJSONObject("scenarios")

        // 1. Cross-batch repetition (max 2/artist across 10, max 1/work across 20)
        val cb = scenarios.getJSONObject("cross_batch_repetition")
        val cbSeed = parseSeed(cb.getJSONObject("seed"))
        val cbVibe = RecommendationEngine.classifyTrackVibe(cbSeed.title, cbSeed.artist, cbSeed.category, cbSeed.durationMs)
        val cbCands = parseCandidates(cb.getJSONArray("candidates"))
        val batch1 = RecommendationEngine.rankRecommendationsDetailed(
            seed = cbSeed, seedVibe = cbVibe, candidates = cbCands,
            excludedIds = emptySet(), excludedNormTitles = emptySet(),
            limit = 5, tasteProfile = TasteProfile.EMPTY, mode = RecommendationMode.BALANCED, hourOfDay = 15
        )
        val batch1Artists = batch1.map { MetadataSanitizer.extractPrimaryArtist(it.track.artist) }
        val batch1Works = batch1.map { it.track.workKey!! }
        val batch2 = RecommendationEngine.rankRecommendationsDetailed(
            seed = cbSeed, seedVibe = cbVibe, candidates = cbCands,
            excludedIds = emptySet(), excludedNormTitles = emptySet(),
            limit = 5,
            tasteProfile = TasteProfile(
                recentAutoPlayArtists = batch1Artists,
                recentAutoPlayWorkKeys = batch1Works,
                hasHistory = true
            ),
            mode = RecommendationMode.BALANCED, hourOfDay = 15
        )
        val combined = batch1 + batch2
        assertEquals(10, combined.size)
        val works = combined.map { it.track.workKey!! }
        assertEquals("Max 1 per work across batches (window 20)", works.size, works.toSet().size)
        val perArtist = combined.groupingBy { MetadataSanitizer.extractPrimaryArtist(it.track.artist) }.eachCount()
        assertTrue("Max 2 per artist across 10 tracks: $perArtist", perArtist.values.all { it <= 2 })

        // 2. Sparse catalog: relaxes artist cap BEFORE repeating works; NEVER relaxes blocks/preview/cooldown/live
        val sp = scenarios.getJSONObject("sparse_catalog")
        val spSeed = parseSeed(sp.getJSONObject("seed"))
        val spVibe = RecommendationEngine.classifyTrackVibe(spSeed.title, spSeed.artist, spSeed.category, spSeed.durationMs)
        val spCands = parseCandidates(sp.getJSONArray("candidates"))
        val spProfile = TasteProfile(
            explicitlyBlockedTrackIds = setOf(sp.getString("blockedTrackId")),
            coolingDownTrackIds = setOf(sp.getString("coolingDownTrackId")),
            hasHistory = true
        )
        val sparseRes = RecommendationEngine.rankRecommendationsDetailed(
            seed = spSeed, seedVibe = spVibe, candidates = spCands,
            excludedIds = emptySet(), excludedNormTitles = emptySet(),
            limit = 6, tasteProfile = spProfile, mode = RecommendationMode.BALANCED, hourOfDay = 14
        )
        assertEquals(listOf("sp1", "sp2", "sp3", "sp4").toSet(), sparseRes.map { it.track.id }.toSet())

        // Block reversal immediately makes sp_blocked eligible again!
        val unblockedRes = RecommendationEngine.rankRecommendationsDetailed(
            seed = spSeed, seedVibe = spVibe, candidates = spCands,
            excludedIds = emptySet(), excludedNormTitles = emptySet(),
            limit = 6,
            tasteProfile = spProfile.copy(explicitlyBlockedTrackIds = emptySet()),
            mode = RecommendationMode.BALANCED, hourOfDay = 14
        )
        assertTrue("Unblocked track must become eligible again", unblockedRes.any { it.track.id == "sp_blocked" })

        // 3. Lookalike artist names ("Noah" vs "Noah Kahan"): soft penalty on Noah Kahan NEVER affects Noah
        val la = scenarios.getJSONObject("lookalike_artist_names")
        val laSeed = parseSeed(la.getJSONObject("seed"))
        val laVibe = RecommendationEngine.classifyTrackVibe(laSeed.title, laSeed.artist, laSeed.category, laSeed.durationMs)
        val laCands = parseCandidates(la.getJSONArray("candidates"))
        val laProfile = TasteProfile(
            artistScores = mapOf("noah" to 4.0f),
            softPenalizedArtists = mapOf("noah kahan" to -4.5f),
            knownHeardArtists = setOf("noah"),
            hasHistory = true
        )
        val laRes = RecommendationEngine.rankRecommendationsDetailed(
            seed = laSeed, seedVibe = laVibe, candidates = laCands,
            excludedIds = emptySet(), excludedNormTitles = emptySet(),
            limit = 2, tasteProfile = laProfile, mode = RecommendationMode.BALANCED, hourOfDay = 14
        )
        assertEquals(2, laRes.size)
        assertEquals("Noah must outrank soft-penalized Noah Kahan", "noah_id", laRes.first().track.id)
        // Soft penalty lowers rank WITHOUT hard-blocking Noah Kahan!
        assertTrue(laRes.any { it.track.id == "noah_kahan" })
    }

    @Test
    fun a5_sharedFixtureAdaptiveExplorationBoundsAndSoftPenaltyDecay() {
        val fb = loadFixture().getJSONObject("scenarios").getJSONObject("feedback_and_adaptive")
        fun parseOutcomes(arr: JSONArray) = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            AdaptiveExplorationConfig.AutoPlayOutcome(
                isNewArtist = o.getBoolean("isNewArtist"),
                satisfied = o.getBoolean("satisfied"),
                rejected = o.getBoolean("rejected"),
                failed = o.getBoolean("failed")
            )
        }

        val rejects = parseOutcomes(fb.getJSONArray("repeatedRejectsWindow"))
        val positives = parseOutcomes(fb.getJSONArray("positiveNewArtistsWindow"))
        val failures = parseOutcomes(fb.getJSONArray("networkFailuresWindow"))

        // Initial targets per 10: Senada=1, Seimbang=2, Eksplorasi=4
        assertEquals(1, AdaptiveExplorationConfig.effectiveTargetPer10(RecommendationMode.SIMILAR, 0))
        assertEquals(2, AdaptiveExplorationConfig.effectiveTargetPer10(RecommendationMode.BALANCED, 0))
        assertEquals(4, AdaptiveExplorationConfig.effectiveTargetPer10(RecommendationMode.EXPLORE, 0))

        // Repeated rejects of new artists -> decreases by AT MOST 1 slot per 10-track evaluation
        val dec = AdaptiveExplorationConfig.evaluateNextOffset(RecommendationMode.BALANCED, 0, rejects)
        assertEquals(-1, dec)
        assertEquals(1, AdaptiveExplorationConfig.effectiveTargetPer10(RecommendationMode.BALANCED, dec))
        // Clamped at mode minimum (Seimbang min = 1 -> offset -1)
        assertEquals(-1, AdaptiveExplorationConfig.evaluateNextOffset(RecommendationMode.BALANCED, -1, rejects))

        // Frequent completions/likes of new artists -> increases by AT MOST 1 slot per evaluation
        val inc = AdaptiveExplorationConfig.evaluateNextOffset(RecommendationMode.BALANCED, 0, positives)
        assertEquals(+1, inc)
        assertEquals(3, AdaptiveExplorationConfig.effectiveTargetPer10(RecommendationMode.BALANCED, inc))

        // Network failures NEVER count as skips or shift exploration!
        assertEquals(0, AdaptiveExplorationConfig.evaluateNextOffset(RecommendationMode.BALANCED, 0, failures))

        // Soft penalty decays over time (14-day half-life)
        val t0 = 1_750_000_000_000L
        val fresh = AdaptiveExplorationConfig.applySoftPenaltyDecay(-4.5, t0, t0)
        val after14d = AdaptiveExplorationConfig.applySoftPenaltyDecay(-4.5, t0, t0 + 14L * 86_400_000L)
        assertEquals(-4.5f, fresh, 0.01f)
        assertEquals(-2.25f, after14d, 0.05f)
    }
}
