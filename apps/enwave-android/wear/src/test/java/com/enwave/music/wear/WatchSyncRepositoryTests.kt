package com.enwave.music.wear

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchSyncRepositoryTests {
    @Test
    fun playbackQualityUpdatesAndDoesNotCarryOverToUnknownSource() {
        val started = JSONObject(payload()).put("quality", "FLAC Lossless")
        val state = WatchSyncRepository.mergeStatePayload(WatchPlaybackState(), started.toString())
        assertEquals("FLAC Lossless", state.quality)
        val next = WatchSyncRepository.mergeStatePayload(state, payload(trackId = "t2", updatedAt = 2000L))
        assertEquals("", next.quality)
    }


    private fun payload(
        trackId: String = "t1",
        title: String = "Evaluasi",
        artist: String = "Hindia",
        isPlaying: Boolean = true,
        isFavorite: Boolean = false,
        positionMs: Long = 10_000L,
        updatedAt: Long = 1_000L,
        libraryIncluded: Boolean = true,
        queue: List<WatchTrackItem> = emptyList(),
        favorites: List<WatchTrackItem> = emptyList(),
        history: List<WatchTrackItem> = emptyList()
    ): String {
        return JSONObject().apply {
            put("trackId", trackId)
            put("title", title)
            put("artist", artist)
            put("isPlaying", isPlaying)
            put("isBuffering", false)
            put("isFavorite", isFavorite)
            put("positionMs", positionMs)
            put("durationMs", 200_000L)
            put("currentIndex", 0)
            put("volumePercent", 70)
            put("libraryIncluded", libraryIncluded)
            put("updatedAt", updatedAt)
            put("queue", JSONArray().apply {
                queue.forEach { q ->
                    put(JSONObject().apply {
                        put("index", q.queueIndex)
                        put("id", q.id)
                        put("title", q.title)
                        put("artist", q.artist)
                    })
                }
            })
            put("favorites", JSONArray().apply {
                favorites.forEach { f ->
                    put(JSONObject().apply {
                        put("id", f.id)
                        put("title", f.title)
                        put("artist", f.artist)
                    })
                }
            })
            put("history", JSONArray().apply {
                history.forEach { h ->
                    put(JSONObject().apply {
                        put("id", h.id)
                        put("title", h.title)
                        put("artist", h.artist)
                    })
                }
            })
        }.toString()
    }

    @Test
    fun deletingLastFavoriteWithFullSyncClearsWatchFavorites() {
        val initial = WatchSyncRepository.mergeStatePayload(
            WatchPlaybackState(),
            payload(
                updatedAt = 1000L,
                libraryIncluded = true,
                isFavorite = true,
                favorites = listOf(WatchTrackItem("t1", "Evaluasi", "Hindia")),
                history = listOf(WatchTrackItem("t1", "Evaluasi", "Hindia"))
            )
        )
        assertEquals(1, initial.favorites.size)

        // User removes the last favorite on phone -> full sync sends libraryIncluded=true and favorites=[]
        val afterDelete = WatchSyncRepository.mergeStatePayload(
            initial,
            payload(
                updatedAt = 2000L,
                libraryIncluded = true,
                isFavorite = false,
                favorites = emptyList(),
                history = listOf(WatchTrackItem("t1", "Evaluasi", "Hindia"))
            )
        )
        assertTrue("Intentional empty favorites must clear watch list", afterDelete.favorites.isEmpty())
        assertFalse(afterDelete.isFavorite)
        assertEquals(1, afterDelete.history.size)
    }

    @Test
    fun partialSyncWithoutLibraryPreservesExistingFavoritesAndHistory() {
        val initial = WatchSyncRepository.mergeStatePayload(
            WatchPlaybackState(),
            payload(
                updatedAt = 1000L,
                libraryIncluded = true,
                favorites = listOf(WatchTrackItem("fav1", "Mangu", "Fourtwnty")),
                history = listOf(WatchTrackItem("h1", "Evaluasi", "Hindia"))
            )
        )
        assertEquals(1, initial.favorites.size)
        assertEquals(1, initial.history.size)

        // Periodic heartbeat playback sync: libraryIncluded=false, favorites=[], history=[]
        val afterPartial = WatchSyncRepository.mergeStatePayload(
            initial,
            payload(
                updatedAt = 4000L,
                positionMs = 45_000L,
                libraryIncluded = false,
                favorites = emptyList(),
                history = emptyList()
            )
        )
        assertEquals(45_000L, afterPartial.positionMs)
        assertEquals("Partial update must preserve existing favorites", 1, afterPartial.favorites.size)
        assertEquals("fav1", afterPartial.favorites.first().id)
        assertEquals("Partial update must preserve existing history", 1, afterPartial.history.size)
    }

    @Test
    fun outOfOrderLatePacketIsIgnoredWithoutRegressingState() {
        val newer = WatchSyncRepository.mergeStatePayload(
            WatchPlaybackState(),
            payload(
                trackId = "t2",
                title = "Mangu",
                artist = "Fourtwnty",
                positionMs = 30_000L,
                updatedAt = 5000L,
                libraryIncluded = true,
                favorites = listOf(WatchTrackItem("t2", "Mangu", "Fourtwnty"))
            )
        )

        // Late packet arrives with older timestamp 3000L
        val afterLate = WatchSyncRepository.mergeStatePayload(
            newer,
            payload(
                trackId = "t1",
                title = "Evaluasi",
                artist = "Hindia",
                positionMs = 5_000L,
                updatedAt = 3000L,
                libraryIncluded = true,
                favorites = emptyList()
            )
        )
        assertEquals("t2", afterLate.trackId)
        assertEquals("Mangu", afterLate.title)
        assertEquals(30_000L, afterLate.positionMs)
        assertEquals(1, afterLate.favorites.size)
        assertEquals(5000L, afterLate.updatedAt)
    }

    @Test
    fun reconnectFullSyncUpdatesTrackQueueAndLibraryCleanly() {
        val beforeDisconnect = WatchSyncRepository.mergeStatePayload(
            WatchPlaybackState(connectedPhoneName = "Vivo I2407"),
            payload(
                trackId = "old",
                title = "Old Song",
                updatedAt = 1000L,
                libraryIncluded = true,
                queue = listOf(WatchTrackItem("old", "Old Song", "A", 0)),
                favorites = listOf(WatchTrackItem("old", "Old Song", "A"))
            )
        )

        val afterReconnect = WatchSyncRepository.mergeStatePayload(
            beforeDisconnect,
            payload(
                trackId = "new1",
                title = "Satu Bulan",
                artist = "Bernadya",
                isPlaying = false,
                positionMs = 62_000L,
                updatedAt = 9000L,
                libraryIncluded = true,
                queue = listOf(
                    WatchTrackItem("new1", "Satu Bulan", "Bernadya", 0),
                    WatchTrackItem("new2", "Rehat", "Kunto Aji", 1)
                ),
                favorites = listOf(WatchTrackItem("new1", "Satu Bulan", "Bernadya")),
                history = listOf(WatchTrackItem("old", "Old Song", "A"))
            )
        )
        assertEquals("Vivo I2407", afterReconnect.connectedPhoneName)
        assertEquals("new1", afterReconnect.trackId)
        assertFalse(afterReconnect.isPlaying)
        assertEquals(62_000L, afterReconnect.positionMs)
        assertEquals(2, afterReconnect.queue.size)
        assertEquals(1, afterReconnect.favorites.size)
        assertEquals("new1", afterReconnect.favorites.first().id)
        assertEquals(1, afterReconnect.history.size)
    }

    @Test
    fun staleStateSeqRejectedOfflineStatusTrackedAndCommandPayloadsCarryUniqueIds() {
        val fresh = JSONObject(
            payload(trackId = "t2", title = "Mangu", positionMs = 40_000L, updatedAt = 5000L, libraryIncluded = false)
        ).apply { put("stateSeq", 12L) }.toString()
        val stale = JSONObject(
            payload(trackId = "t1", title = "Old", positionMs = 10_000L, updatedAt = 9000L, libraryIncluded = false)
        ).apply { put("stateSeq", 9L) }.toString()

        val s1 = WatchSyncRepository.mergeStatePayload(WatchPlaybackState(), fresh)
        assertEquals(12L, s1.stateSeq)
        val s2 = WatchSyncRepository.mergeStatePayload(s1, stale)
        assertEquals("t2", s2.trackId)
        assertEquals(12L, s2.stateSeq)

        // Offline transition preserves clear disconnected status
        val offline = WatchSyncRepository.applyConnectionStatus(WatchPlaybackState(), null)
        assertEquals("HP tidak terhubung (Bluetooth)", offline.artist)
        val online = WatchSyncRepository.applyConnectionStatus(offline, "Vivo I2407")
        assertEquals("Vivo I2407", online.connectedPhoneName)
        assertTrue(online.artist.contains("Vivo I2407"))

        // Outgoing watch commands attach distinct cmdIds for phone-side deduplication
        val c1 = JSONObject(WatchSyncRepository.buildCommandPayload("next"))
        val c2 = JSONObject(WatchSyncRepository.buildCommandPayload("next"))
        assertEquals("next", c1.getString("cmd"))
        assertTrue(c1.getString("cmdId").isNotBlank())
        assertTrue(c1.getString("cmdId") != c2.getString("cmdId"))
    }
}
