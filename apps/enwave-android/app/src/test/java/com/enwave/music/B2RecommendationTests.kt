package com.enwave.music

import com.enwave.music.data.CandidateOrigin
import com.enwave.music.data.MetadataSanitizer
import com.enwave.music.data.RecommendationCandidate
import com.enwave.music.data.RecommendationEngine
import com.enwave.music.data.RecommendationSeed
import com.enwave.music.data.TrackVibe
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.TasteProfile
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class B2RecommendationTests {

    private fun cand(id: String, title: String, artist: String, pool: CandidateOrigin, durMs: Long = 220_000L) =
        RecommendationCandidate(
            track = TrackItem(
                id = id,
                source = TrackSource.AUDIUS,
                title = title,
                artist = artist,
                streamUrl = "https://example.com/$id.mp3",
                durationMs = durMs,
                category = "Original",
                qualityScore = 80
            ),
            sourcePool = pool
        )

    private fun richPool(): List<RecommendationCandidate> = listOf(
        cand("f1", "Mangu", "Fourtwnty", CandidateOrigin.RELATED_ARTIST),
        cand("f2", "Zona Nyaman", "Fourtwnty", CandidateOrigin.RELATED_ARTIST),
        cand("f3", "Aku Tenang", "Fourtwnty", CandidateOrigin.RELATED_ARTIST),
        cand("f4", "Hati-Hati di Jalan", "Tulus", CandidateOrigin.LOCAL_LIBRARY),
        cand("f5", "Monokrom", "Tulus", CandidateOrigin.LOCAL_LIBRARY),
        cand("f6", "Satu Bulan", "Bernadya", CandidateOrigin.SESSION_CONTEXT),
        cand("f7", "Kata Mereka Ini Berlebihan", "Bernadya", CandidateOrigin.SESSION_CONTEXT),
        cand("f8", "Runtuh", "Fiersa Besari", CandidateOrigin.RELATED_ARTIST),
        cand("f9", "Celengan Rindu", "Fiersa Besari", CandidateOrigin.RELATED_ARTIST),
        cand("f10", "Secukupnya", "Hindia", CandidateOrigin.LOCAL_LIBRARY),
        cand("n1", "Rehat", "Kunto Aji", CandidateOrigin.EXPLORATION),
        cand("n2", "Sementara", "Float", CandidateOrigin.EXPLORATION),
        cand("n3", "Berdistraksi", "Danilla", CandidateOrigin.EXPLORATION),
        cand("n4", "Gala Bunga Matahari", "Sal Priadi", CandidateOrigin.EXPLORATION),
        cand("n5", "Alexandra", "Reality Club", CandidateOrigin.EXPLORATION),
        cand("n6", "Bahas Bahasa", "Barasuara", CandidateOrigin.EXPLORATION),
        cand("blocked_1", "Rumah ke Rumah", "Hindia", CandidateOrigin.RELATED_ARTIST),
        cand("cooldown_1", "Cincin", "Hindia", CandidateOrigin.RELATED_ARTIST)
    )

    @Test
    fun modesControlExplorationRespectArtistAndWorkLimitsAndBlocklist() {
        val seed = RecommendationSeed("seed:eval", "Evaluasi", "Hindia", "Original", 194_000L)
        val heard = setOf("hindia", "fourtwnty", "tulus", "bernadya", "fiersa besari")
        val taste = TasteProfile(
            artistScores = heard.associateWith { 3.5f },
            vibeScores = mapOf(TrackVibe.INDIE_ID.name to 2.5f),
            explicitlyBlockedTrackIds = setOf("blocked_1"),
            coolingDownTrackIds = setOf("cooldown_1"),
            recentSessionVibes = listOf(TrackVibe.INDIE_ID.name),
            knownHeardArtists = heard,
            hasHistory = true
        )

        val sim = RecommendationEngine.rankRecommendationsDetailed(
            seed = seed, seedVibe = TrackVibe.INDIE_ID, candidates = richPool(),
            excludedIds = emptySet(), excludedNormTitles = emptySet(),
            limit = 10, tasteProfile = taste, mode = RecommendationMode.SIMILAR, hourOfDay = 22
        )
        val bal = RecommendationEngine.rankRecommendationsDetailed(
            seed = seed, seedVibe = TrackVibe.INDIE_ID, candidates = richPool(),
            excludedIds = emptySet(), excludedNormTitles = emptySet(),
            limit = 10, tasteProfile = taste, mode = RecommendationMode.BALANCED, hourOfDay = 22
        )
        val exp = RecommendationEngine.rankRecommendationsDetailed(
            seed = seed, seedVibe = TrackVibe.INDIE_ID, candidates = richPool(),
            excludedIds = emptySet(), excludedNormTitles = emptySet(),
            limit = 10, tasteProfile = taste, mode = RecommendationMode.EXPLORE, hourOfDay = 22
        )

        val simNew = sim.count { it.isNewArtist }
        val balNew = bal.count { it.isNewArtist }
        val expNew = exp.count { it.isNewArtist }

        assertTrue("Senada must have <= 1 new artist in 10, got $simNew", simNew <= 1)
        assertTrue("Seimbang should have 1..3 new artists in 10, got $balNew", balNew in 1..3)
        assertTrue("Eksplorasi should surface >= 4 new artists in 10, got $expNew", expNew >= 4)
        assertTrue(simNew <= balNew && balNew <= expNew)

        for (list in listOf(sim, bal, exp)) {
            assertEquals(10, list.size)
            assertFalse("Explicitly blocked track must never appear", list.any { it.track.id == "blocked_1" })
            assertFalse("Cooling-down track must never appear", list.any { it.track.id == "cooldown_1" })
            val artistCounts = list.groupingBy { MetadataSanitizer.extractPrimaryArtist(it.track.artist) }.eachCount()
            assertTrue("Max 2 per artist in 10 violated: $artistCounts", artistCounts.values.all { it <= 2 })
            val works = list.map { MetadataSanitizer.computeWorkKey(it.track.title, it.track.artist) }
            assertEquals("Every work must be unique", works.size, works.toSet().size)
            assertTrue(list.all { it.reason.isNotBlank() })
        }
    }

    @Test
    fun newUserOnboardingAndHonestReasonWithoutHistory() {
        val seed = RecommendationSeed("seed:eval", "Evaluasi", "Hindia", "Original", 194_000L)
        val newUserTaste = TasteProfile(
            onboardingArtists = listOf("Kunto Aji"),
            hasHistory = false
        )
        val recs = RecommendationEngine.rankRecommendationsDetailed(
            seed = seed, seedVibe = TrackVibe.INDIE_ID, candidates = richPool(),
            excludedIds = emptySet(), excludedNormTitles = emptySet(),
            limit = 6, tasteProfile = newUserTaste, mode = RecommendationMode.BALANCED, hourOfDay = 14
        )
        assertTrue("New user must never be shown 'Artis yang sering kamu putar'", recs.none { it.reason == "Artis yang sering kamu putar" })
        val kunto = recs.firstOrNull { it.track.id == "n1" }
        assertTrue("Onboarding artist should appear with matching reason", kunto != null && kunto.reason == "Sesuai artis pilihanmu")
    }

    @Test
    fun sparsePoolRelaxesArtistCapGracefullyButNeverRelaxesExplicitBlock() {
        val seed = RecommendationSeed("seed:eval", "Evaluasi", "Hindia", "Original", 194_000L)
        val sparse = listOf(
            cand("a1", "Lagu Satu", "Tulus", CandidateOrigin.FALLBACK),
            cand("a2", "Lagu Dua", "Tulus", CandidateOrigin.FALLBACK),
            cand("a3", "Lagu Tiga", "Tulus", CandidateOrigin.FALLBACK),
            cand("blk", "Lagu Blokir", "Tulus", CandidateOrigin.FALLBACK)
        )
        val taste = TasteProfile(explicitlyBlockedTrackIds = setOf("blk"))
        val recs = RecommendationEngine.rankRecommendationsDetailed(
            seed = seed, seedVibe = TrackVibe.INDIE_ID, candidates = sparse,
            excludedIds = emptySet(), excludedNormTitles = emptySet(),
            limit = 5, tasteProfile = taste, mode = RecommendationMode.BALANCED
        )
        // Must relax artist cap to return a1, a2, a3, end gracefully at 3, and STILL never include blk
        assertEquals(3, recs.size)
        assertFalse(recs.any { it.track.id == "blk" })
    }
}
