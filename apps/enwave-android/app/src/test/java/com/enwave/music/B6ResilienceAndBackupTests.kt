package com.enwave.music

import com.enwave.music.data.BoundedCacheManager
import com.enwave.music.data.EnwaveDatabase
import com.enwave.music.data.LibraryBackupCodec
import com.enwave.music.model.AppSettings
import com.enwave.music.model.AudioQuality
import com.enwave.music.model.NowPlayingMode
import com.enwave.music.model.PlaylistDetail
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.RecordingKind
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import com.enwave.music.player.AudioFallbackPlanner
import com.enwave.music.player.FallbackDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class B6ResilienceAndBackupTests {

    private fun sampleTrack(
        id: String,
        title: String,
        artist: String,
        source: TrackSource = TrackSource.AUDIUS,
        streamUrl: String = "https://cdn.example.com/$id.mp3",
        downloadUrl: String? = null,
        artworkUrl: String? = "https://cdn.example.com/$id.jpg",
        recordingKind: RecordingKind = RecordingKind.ORIGINAL,
        workKey: String? = null
    ) = TrackItem(
        id = id,
        source = source,
        title = title,
        artist = artist,
        artworkUrl = artworkUrl,
        streamUrl = streamUrl,
        downloadUrl = downloadUrl,
        durationMs = 210_000L,
        recordingKind = recordingKind,
        workKey = workKey
    )

    @Test
    fun boundedLruCacheEvictsOldestEntriesAndNeverTouchesProtectedExplicitDownloads() {
        val root = kotlin.io.path.createTempDirectory("enwave_b6_cache").toFile()
        try {
            val cacheDir = File(root, "temp_cache").apply { mkdirs() }
            val explicitDownloadsDir = File(root, "Download_ENWave").apply { mkdirs() }
            val downloadedSong = File(explicitDownloadsDir, "Hindia - Evaluasi.flac").apply {
                writeBytes(ByteArray(4096) { 7 })
            }

            // Budget = 2000 bytes
            val cache = BoundedCacheManager(
                cacheDir = cacheDir,
                maxBytes = 2000L,
                protectedDirs = setOf(explicitDownloadsDir)
            )
            cache.put("art_old", ByteArray(900) { 1 }, nowMs = 1_000L)
            cache.put("art_mid", ByteArray(900) { 2 }, nowMs = 2_000L)
            // Touch art_old so art_mid becomes the least-recently-used entry!
            assertNotNull(cache.get("art_old", nowMs = 3_000L))
            // Insert art_new (900 bytes -> total 2700 > 2000) -> art_mid MUST be evicted, art_old & art_new stay!
            cache.put("art_new", ByteArray(900) { 3 }, nowMs = 4_000L)

            assertTrue(cache.currentSizeBytes() <= 2000L)
            assertNull("Least recently used entry must be evicted", cache.get("art_mid"))
            assertNotNull("Recently touched entry must remain", cache.get("art_old"))
            assertNotNull("Newest entry must remain", cache.get("art_new"))

            // Explicit clear frees temporary cache while explicit downloads remain 100% untouched
            val freed = cache.clearTemporaryCache()
            assertEquals(1800L, freed)
            assertEquals(0L, cache.currentSizeBytes())
            assertTrue("Explicit download MUST NEVER be deleted by cache clear", downloadedSong.exists())
            assertEquals(4096L, downloadedSong.length())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun audioFallbackEnforcesOfflineRetryVersionCompatibilityLoopCapAndBlocks() {
        val orig = sampleTrack(
            id = "audius:ev1",
            title = "Evaluasi",
            artist = "Hindia",
            streamUrl = "https://bad-node.example.com/ev1.mp3",
            workKey = "hindia::evaluasi"
        )

        // 1. Offline -> clean retry-when-online exhaustion, no loop
        val offlineDec = AudioFallbackPlanner.selectNextFallback(
            failedTrack = orig,
            resumePositionMs = 45_000L,
            attemptCountSoFar = 0,
            triedUrls = setOf(orig.streamUrl),
            triedTrackIds = setOf(orig.id),
            blockedTrackIds = emptySet(),
            blockedWorkKeys = emptySet(),
            candidates = emptyList(),
            isOnline = false
        )
        assertTrue(offlineDec is FallbackDecision.Exhausted && offlineDec.canRetryWhenOnline)

        // 2. Rejects remix, cover, and already-tried URL; selects compatible original mirror preserving position!
        val remixCand = sampleTrack(
            id = "audius:ev_remix",
            title = "Evaluasi (DJ Jedag Jedug Remix)",
            artist = "Hindia",
            streamUrl = "https://cdn.example.com/ev_remix.mp3",
            recordingKind = RecordingKind.REMIX,
            workKey = "hindia::evaluasi"
        )
        val previewCand = sampleTrack(
            id = "itunes:ev_prev",
            title = "Evaluasi",
            artist = "Hindia",
            source = TrackSource.ITUNES_PREVIEW,
            streamUrl = "https://cdn.example.com/ev_prev.m4a",
            recordingKind = RecordingKind.PREVIEW,
            workKey = "hindia::evaluasi"
        )
        val validMirror = sampleTrack(
            id = "archive:ev_flac",
            title = "Evaluasi",
            artist = "Hindia",
            source = TrackSource.ARCHIVE_FLAC,
            streamUrl = "https://archive.org/download/ev/evaluasi.flac",
            recordingKind = RecordingKind.ORIGINAL,
            workKey = "hindia::evaluasi"
        )
        val chosen = AudioFallbackPlanner.selectNextFallback(
            failedTrack = orig,
            resumePositionMs = 67_500L,
            attemptCountSoFar = 0,
            triedUrls = setOf(orig.streamUrl),
            triedTrackIds = setOf(orig.id),
            blockedTrackIds = emptySet(),
            blockedWorkKeys = emptySet(),
            candidates = listOf(remixCand, previewCand, validMirror),
            isOnline = true
        )
        assertTrue(chosen is FallbackDecision.TryCandidate)
        chosen as FallbackDecision.TryCandidate
        assertEquals("archive:ev_flac", chosen.track.id)
        assertEquals(67_500L, chosen.preservePositionMs)
        assertEquals(1, chosen.attemptNumber)

        // 3. Respects explicit block (trackId or workKey)
        val blocked = AudioFallbackPlanner.selectNextFallback(
            failedTrack = orig,
            resumePositionMs = 10_000L,
            attemptCountSoFar = 0,
            triedUrls = setOf(orig.streamUrl),
            triedTrackIds = setOf(orig.id),
            blockedTrackIds = emptySet(),
            blockedWorkKeys = setOf("hindia::evaluasi"),
            candidates = listOf(validMirror),
            isOnline = true
        )
        assertTrue(blocked is FallbackDecision.Exhausted && !blocked.canRetryWhenOnline)

        // 4. Caps attempts at MAX_FALLBACK_ATTEMPTS (2) to prevent infinite retry loops
        val capped = AudioFallbackPlanner.selectNextFallback(
            failedTrack = orig,
            resumePositionMs = 10_000L,
            attemptCountSoFar = AudioFallbackPlanner.MAX_FALLBACK_ATTEMPTS,
            triedUrls = setOf(orig.streamUrl),
            triedTrackIds = setOf(orig.id),
            blockedTrackIds = emptySet(),
            blockedWorkKeys = emptySet(),
            candidates = listOf(validMirror),
            isOnline = true
        )
        assertTrue(capped is FallbackDecision.Exhausted)

        // 5. Missing offline file recovers via compatible direct downloadUrl preserving position
        val missingOffline = sampleTrack(
            id = "audius:off1",
            title = "Mangu",
            artist = "Fourtwnty",
            source = TrackSource.OFFLINE,
            streamUrl = "file:///storage/emulated/0/Download/ENWave/deleted.flac",
            downloadUrl = "https://cdn.example.com/mangu.flac",
            workKey = "fourtwnty::mangu"
        )
        val recovered = AudioFallbackPlanner.selectNextFallback(
            failedTrack = missingOffline,
            resumePositionMs = 31_000L,
            attemptCountSoFar = 0,
            triedUrls = setOf(missingOffline.streamUrl),
            triedTrackIds = setOf(missingOffline.id),
            blockedTrackIds = emptySet(),
            blockedWorkKeys = emptySet(),
            candidates = emptyList(),
            isOnline = true
        )
        assertTrue(recovered is FallbackDecision.TryCandidate)
        recovered as FallbackDecision.TryCandidate
        assertEquals("https://cdn.example.com/mangu.flac", recovered.track.streamUrl)
        assertEquals(TrackSource.AUDIUS, recovered.track.source)
        assertEquals(31_000L, recovered.preservePositionMs)
    }

    @Test
    fun libraryBackupCodecStripsSecretsValidatesVersionAndMergesDuplicatesIdempotently() {
        val secretTrack = sampleTrack(
            id = "audius:t1",
            title = "Evaluasi",
            artist = "Hindia",
            source = TrackSource.OFFLINE,
            streamUrl = "content://media/external/audio/123",
            downloadUrl = "https://cdn.example.com/t1.flac?token=TOPSECRET&expires=1234",
            artworkUrl = "file:///storage/emulated/0/cover.jpg"
        )
        val t2 = sampleTrack(
            id = "audius:t2",
            title = "Mangu",
            artist = "Fourtwnty",
            streamUrl = "https://cdn.example.com/t2.mp3"
        )

        val settings = AppSettings(
            deviceName = "My Secret Phone",
            preferredQuality = AudioQuality.MAX,
            desktopSyncUrl = "http://192.168.1.99:8787",
            autoPlayEnabled = false,
            crossfadeEnabled = true,
            crossfadeSec = 4,
            volumeNormalizationEnabled = true,
            recommendationMode = RecommendationMode.EXPLORE,
            nowPlayingMode = NowPlayingMode.LYRICS
        )
        val playlistWithIntentionalDup = PlaylistDetail(
            id = "pl-focus",
            name = "Fokus",
            tracks = listOf(secretTrack, t2, secretTrack), // [t1, t2, t1]
            createdAt = 1000L,
            updatedAt = 2000L
        )

        val json = LibraryBackupCodec.encodeBackup(
            playlists = listOf(playlistWithIntentionalDup),
            favorites = listOf(secretTrack),
            settings = settings,
            exportedAtIso = "2026-12-20T09:00:00Z"
        )

        // Strictly strips local paths, signed tokens, device name & LAN sync URL
        assertFalse(json.contains("content://"))
        assertFalse(json.contains("file:///storage"))
        assertFalse(json.contains("TOPSECRET"))
        assertFalse(json.contains("192.168.1.99"))
        assertFalse(json.contains("My Secret Phone"))

        // Rejects corrupt JSON & unsupported schema version
        assertTrue(LibraryBackupCodec.parseAndValidate("{broken").isFailure)
        assertTrue(LibraryBackupCodec.parseAndValidate("""{"schemaVersion":99,"playlists":[],"favorites":[]}""").isFailure)

        // Valid parse preserves intentional duplicate [t1, t2, t1] & portable preferences
        val parsed = LibraryBackupCodec.parseAndValidate(json).getOrThrow()
        assertEquals(1, parsed.schemaVersion)
        assertEquals(3, parsed.playlists[0].tracks.size)
        assertEquals(listOf("audius:t1", "audius:t2", "audius:t1"), parsed.playlists[0].tracks.map { it.id })
        assertEquals(AudioQuality.MAX, parsed.preferences.preferredQuality)
        assertEquals(4, parsed.preferences.crossfadeSec)
        assertEquals(NowPlayingMode.LYRICS, parsed.preferences.nowPlayingMode)

        // First merge into empty playlist appends all 3 entries (preserving 1 intentional duplicate)
        val (firstAppend, firstDups) = LibraryBackupCodec.computeEntriesToAppendForMerge(
            existingTrackIds = emptyList(),
            incomingTracks = parsed.playlists[0].tracks
        )
        assertEquals(3, firstAppend.size)
        assertEquals(1, firstDups)

        // Second merge of the SAME export is 100% idempotent (0 extra entries appended!)
        val afterFirstIds = firstAppend.map { it.id }
        val (secondAppend, _) = LibraryBackupCodec.computeEntriesToAppendForMerge(
            existingTrackIds = afterFirstIds,
            incomingTracks = parsed.playlists[0].tracks
        )
        assertTrue("Re-importing same backup must be idempotent", secondAppend.isEmpty())

        // Verify Android DB v4 -> v5 migration statements rebuild playlist_items without UNIQUE and add all 4 indexes
        assertEquals(5, EnwaveDatabase.DB_VERSION)
        val ddl = EnwaveDatabase.MIGRATION_4_TO_5_STATEMENTS.joinToString("\n")
        assertFalse(ddl.contains("UNIQUE(playlist_id, track_id)"))
        assertTrue(ddl.contains("idx_listening_sessions_ended_at"))
        assertTrue(ddl.contains("idx_play_history_last_played"))
        assertTrue(ddl.contains("idx_playlist_items_pl_pos"))
        assertTrue(ddl.contains("idx_catalog_cache_updated_at"))
    }
}
