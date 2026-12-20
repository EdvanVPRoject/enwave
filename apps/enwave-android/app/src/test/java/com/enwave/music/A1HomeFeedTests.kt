package com.enwave.music

import com.enwave.music.data.HomeFeedBuilder
import com.enwave.music.data.MetadataSanitizer
import com.enwave.music.model.PlayHistoryEntry
import com.enwave.music.model.TasteProfile
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class A1HomeFeedTests {

    private fun track(id: String, title: String, artist: String, durMs: Long = 210_000L) = TrackItem(
        id = id,
        source = TrackSource.AUDIUS,
        title = title,
        artist = artist,
        streamUrl = "https://example.com/$id.mp3",
        durationMs = durMs,
        category = "Original",
        qualityScore = 82
    )

    @Test
    fun a1_primaryCtaShowsLanjutkanWithProgressWhenSessionExistsAndMulaiWaveWithoutPromoWhenNot() {
        val active = track("t1", "Evaluasi", "Hindia", 200_000L).copy(artworkUrl = "https://img/eval.jpg")
        val withSession = HomeFeedBuilder.build(
            activeTrack = active,
            activePositionMs = 83_000L,
            activeDurationMs = 200_000L,
            history = emptyList(),
            favorites = emptyList(),
            offlineTracks = emptyList(),
            catalogPool = listOf(active),
            tasteProfile = TasteProfile.EMPTY,
            isOfflineNoCatalog = false
        )
        assertTrue(withSession.primaryAction.isResumeSession)
        assertEquals("Lanjutkan", withSession.primaryAction.buttonLabel)
        assertEquals("Evaluasi", withSession.primaryAction.title)
        assertEquals("https://img/eval.jpg", withSession.primaryAction.artworkUrl)
        assertNotNull(withSession.primaryAction.progressFraction)
        assertEquals(0.415f, withSession.primaryAction.progressFraction!!, 0.01f)

        // No saved session -> Mulai Wave with concrete artist context, zero promo wording
        val withoutSession = HomeFeedBuilder.build(
            activeTrack = null,
            activePositionMs = 0L,
            activeDurationMs = 0L,
            history = emptyList(),
            favorites = emptyList(),
            offlineTracks = emptyList(),
            catalogPool = listOf(track("v1", "Mangu", "Fourtwnty"), track("v2", "Satu Bulan", "Bernadya")),
            tasteProfile = TasteProfile.EMPTY,
            isOfflineNoCatalog = false
        )
        assertFalse(withoutSession.primaryAction.isResumeSession)
        assertEquals("Mulai Wave", withoutSession.primaryAction.buttonLabel)
        assertTrue(withoutSession.primaryAction.subtitle.contains("Fourtwnty"))
        assertFalse(withoutSession.primaryAction.subtitle.lowercase().contains("iklan"))
    }

    @Test
    fun a1_onboardingOnlyArtistUsesPilihanmuNeverClaimsListenedAndFullArtistIdentityDoesNotMatchSubstring() {
        val catalog = listOf(
            track("k1", "Stick Season", "Noah Kahan"),
            track("n1", "Separuh Aku", "Noah"),
            track("n2", "Menghapus Jejakmu", "Noah"),
            track("t1", "Hati-Hati di Jalan", "Tulus")
        )
        val feed = HomeFeedBuilder.build(
            activeTrack = null,
            activePositionMs = 0L,
            activeDurationMs = 0L,
            history = emptyList(),
            favorites = emptyList(),
            offlineTracks = emptyList(),
            catalogPool = catalog,
            tasteProfile = TasteProfile(onboardingArtists = listOf("Noah"), hasHistory = false),
            isOfflineNoCatalog = false
        )
        assertTrue(feed.isArtistSpotlightOnboardingOnly)
        assertEquals("Pilihanmu · Noah", feed.artistSpotlightTitle)
        assertFalse("Onboarding-only must not claim user listened", feed.artistSpotlightTitle!!.contains("mendengarkan"))
        assertTrue("Noah spotlight must NOT include Noah Kahan", feed.artistSpotlightTracks.none { it.artist == "Noah Kahan" })
    }

    @Test
    fun a1_personalSectionsDoNotRepeatSameWorkAcrossSectionsAndOfflineDirectsToDownloads() {
        val catalog = listOf(
            track("h1", "Evaluasi", "Hindia"),
            track("h1_alt", "Evaluasi (Official Audio)", "Hindia"),
            track("h2", "Secukupnya", "Hindia"),
            track("f1", "Mangu", "Fourtwnty"),
            track("f2", "Zona Nyaman", "Fourtwnty"),
            track("t1", "Hati-Hati di Jalan", "Tulus"),
            track("b1", "Satu Bulan", "Bernadya"),
            track("k1", "Rehat", "Kunto Aji"),
            track("fl1", "Sementara", "Float")
        )
        val feed = HomeFeedBuilder.build(
            activeTrack = null,
            activePositionMs = 0L,
            activeDurationMs = 0L,
            history = listOf(PlayHistoryEntry(catalog[0], 1000L, 2)),
            favorites = listOf(catalog[2]),
            offlineTracks = emptyList(),
            catalogPool = catalog,
            tasteProfile = TasteProfile(
                artistScores = mapOf("hindia" to 4f, "fourtwnty" to 3f),
                knownHeardArtists = setOf("hindia", "fourtwnty"),
                hasHistory = true
            ),
            isOfflineNoCatalog = false
        )
        val allPersonalWorkKeys = (feed.recentlyPlayed + feed.forYouTracks + feed.artistSpotlightTracks + feed.discoverTracks)
            .map { MetadataSanitizer.computeWorkKey(it.title, it.artist) }
        assertEquals("No work may repeat across personal Home sections", allPersonalWorkKeys.size, allPersonalWorkKeys.toSet().size)

        // Offline empty catalog with downloads directs primary CTA to offline downloads
        val offlineFeed = HomeFeedBuilder.build(
            activeTrack = null,
            activePositionMs = 0L,
            activeDurationMs = 0L,
            history = emptyList(),
            favorites = emptyList(),
            offlineTracks = listOf(track("off1", "Rehat", "Kunto Aji").copy(source = TrackSource.OFFLINE)),
            catalogPool = emptyList(),
            tasteProfile = TasteProfile.EMPTY,
            isOfflineNoCatalog = true
        )
        assertTrue(offlineFeed.primaryAction.isOfflineFallback)
        assertEquals("Buka Unduhan", offlineFeed.primaryAction.buttonLabel)
        assertNull(offlineFeed.artistSpotlightTitle)
    }
}
