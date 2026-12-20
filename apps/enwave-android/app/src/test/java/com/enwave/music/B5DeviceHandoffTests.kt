package com.enwave.music

import com.enwave.music.data.DeviceHandoffLogic
import com.enwave.music.data.WearCommandDeduplicator
import com.enwave.music.model.QueueEntry
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import com.enwave.music.player.QueueEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class B5DeviceHandoffTests {

    @Test
    fun localFilesystemPathsAreSanitizedOnWireAndTargetResolvesIdentity() {
        val localWithRemote = TrackItem(
            id = "audius:loc1",
            source = TrackSource.OFFLINE,
            title = "Evaluasi",
            artist = "Hindia",
            streamUrl = "file:///storage/emulated/0/Download/ENWave/evaluasi.flac",
            downloadUrl = "https://cdn.example.com/evaluasi.mp3",
            workKey = "hindia::evaluasi"
        )
        val wire1 = DeviceHandoffLogic.sanitizeTrackForWire(localWithRemote)
        assertEquals("https://cdn.example.com/evaluasi.mp3", wire1.streamUrl)
        assertEquals(TrackSource.AUDIUS, wire1.source)
        assertEquals("hindia::evaluasi", wire1.workKey)

        val localOnly = TrackItem(
            id = "local:private",
            source = TrackSource.OFFLINE,
            title = "Private Demo",
            artist = "User",
            streamUrl = "E:\\Music\\demo.wav",
            downloadUrl = null
        )
        val wire2 = DeviceHandoffLogic.sanitizeTrackForWire(localOnly)
        assertEquals("", wire2.streamUrl)
        assertTrue(DeviceHandoffLogic.isPrivateLocalPath("E:\\Music\\demo.wav"))
        assertTrue(DeviceHandoffLogic.isPrivateLocalPath("content://media/external/audio/12"))
        assertFalse(DeviceHandoffLogic.isPrivateLocalPath("https://cdn.example.com/a.mp3"))
    }

    @Test
    fun staleRemoteSyncSeqRejectedAndDuplicateManualEntriesPreservedAcrossHandoff() {
        assertTrue(DeviceHandoffLogic.shouldAcceptRemoteSync(lastAppliedSeq = 10L, incomingSeq = 11L, lastUpdatedAtMs = 1000L, incomingUpdatedAtMs = 1100L))
        assertFalse(DeviceHandoffLogic.shouldAcceptRemoteSync(lastAppliedSeq = 10L, incomingSeq = 8L, lastUpdatedAtMs = 1000L, incomingUpdatedAtMs = 5000L))
        assertFalse(DeviceHandoffLogic.shouldAcceptRemoteSync(lastAppliedSeq = 0L, incomingSeq = 0L, lastUpdatedAtMs = 5000L, incomingUpdatedAtMs = 3000L))

        val engine = QueueEngine()
        val t1 = TrackItem("t1", TrackSource.AUDIUS, "Evaluasi", "Hindia", streamUrl = "https://ex/1.mp3")
        val t2 = TrackItem("t2", TrackSource.AUDIUS, "Mangu", "Fourtwnty", streamUrl = "https://ex/2.mp3")
        val dupManual = listOf(
            QueueEntry("qe-m-1", t2, QueueOrigin.MANUAL),
            QueueEntry("qe-m-2", t2, QueueOrigin.MANUAL)
        )
        // First handoff loads track & preserves duplicate manual queue IDs
        val changed1 = engine.applyRemoteHandoff(t1, dupManual)
        assertTrue(changed1)
        assertEquals(2, engine.upcomingEntries.size)
        assertNotEquals(engine.upcomingEntries[0].queueEntryId, engine.upcomingEntries[1].queueEntryId)

        // Same-track handoff seek does NOT report track change (prevents audio restart!)
        val changed2 = engine.applyRemoteHandoff(t1, dupManual,
            com.enwave.music.model.PlaybackSessionKind.WAVE, "Wave Personal")
        assertTrue(engine.effectiveAutoPlayEnabled)
        assertTrue(engine.sessionAutoPlayOverride)
        engine.setAutoPlayEnabled(false)
        assertFalse(engine.sessionAutoPlayOverride)
        assertEquals("standard", engine.sessionKind.wireValue)
        assertFalse(changed2)
        assertEquals("t1", engine.currentTrack?.id)
    }

    @Test
    fun wearCommandDeduplicatorBlocksRepeatedCmdIdAndRapidBounceWhileAllowingVolumeSteps() {
        val dedup = WearCommandDeduplicator(bounceWindowMs = 250L)
        // Same cmdId retransmitted over Bluetooth -> processed strictly once
        assertTrue(dedup.shouldProcess("next", "wcmd-1", nowMs = 1000L))
        assertFalse(dedup.shouldProcess("next", "wcmd-1", nowMs = 1050L))
        // Different cmdId within 250ms bounce window on mutating command -> deduplicated
        assertFalse(dedup.shouldProcess("next", "wcmd-2", nowMs = 1200L))
        // After bounce window -> allowed
        assertTrue(dedup.shouldProcess("next", "wcmd-3", nowMs = 1350L))
        // Rapid volume clicks with distinct cmdIds -> allowed immediately!
        assertTrue(dedup.shouldProcess("vol_up", "wcmd-4", nowMs = 1360L))
        assertTrue(dedup.shouldProcess("vol_up", "wcmd-5", nowMs = 1410L))
        assertFalse(dedup.shouldProcess("vol_up", "wcmd-5", nowMs = 1420L)) // exact duplicate cmdId still blocked
    }
}
