package com.enwave.music

import com.enwave.music.model.AudioFeatureHint
import com.enwave.music.model.AudioQuality
import com.enwave.music.model.QueueEntry
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.ShuffleMode
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import com.enwave.music.player.AudioPrefetchPolicy
import com.enwave.music.player.LocalAudioFeatureAnalyzer
import com.enwave.music.player.PrefetchBudgetController
import com.enwave.music.player.QueueEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class B3FlowAndPrefetchTests {

    private fun featTrack(
        id: String,
        artist: String,
        bpm: Double? = null,
        energy: Double? = null,
        source: String? = "local_pcm_analysis"
    ) = TrackItem(
        id = id,
        source = TrackSource.AUDIUS,
        title = "Track $id",
        artist = artist,
        streamUrl = "https://example.com/$id.mp3",
        durationMs = 200_000L,
        audioFeatures = if (bpm != null && energy != null) {
            AudioFeatureHint(tempoBpm = bpm, energy = energy, source = source, algorithmVersion = 1)
        } else null
    )

    @Test
    fun flowLowersAverageBpmDeltaVsFixedSeedRandomAndFallsBackToSmartWhenUnverified() {
        val bpms = listOf(72.0, 152.0, 84.0, 138.0, 96.0, 162.0, 108.0, 124.0, 78.0, 144.0)
        val energies = listOf(0.20, 0.88, 0.34, 0.78, 0.42, 0.94, 0.56, 0.68, 0.28, 0.82)
        val verifiedTracks = bpms.indices.map { i ->
            featTrack("v$i", "Artist ${i % 5}", bpms[i], energies[i])
        }

        val engineFlow = QueueEngine(random = Random(42))
        engineFlow.playCollection(verifiedTracks, 0)
        assertTrue(engineFlow.flowAvailable)
        engineFlow.enqueueManual(featTrack("m1", "Manual Artist", 110.0, 0.5))
        engineFlow.setShuffleMode(ShuffleMode.FLOW)
        assertNull(engineFlow.flowFallbackNotice)

        val flowCollection = engineFlow.upcomingCollectionEntries
        assertEquals(verifiedTracks.size - 1, flowCollection.size)
        // Manual entry stayed pinned ahead of collection (A3 invariant preserved)
        assertEquals("m1", engineFlow.upcomingEntries.first().track.id)

        val engineRandom = QueueEngine(random = Random(42))
        engineRandom.playCollection(verifiedTracks, 0)
        engineRandom.setShuffleMode(ShuffleMode.STANDARD)
        val randomCollection = engineRandom.upcomingCollectionEntries

        fun avgBpmJump(list: List<QueueEntry>): Double =
            list.zipWithNext { a, b ->
                abs((a.track.audioFeatures?.tempoBpm ?: 0.0) - (b.track.audioFeatures?.tempoBpm ?: 0.0))
            }.average()

        assertTrue(
            "Flow avg BPM delta (${avgBpmJump(flowCollection)}) should be < Random (${avgBpmJump(randomCollection)})",
            avgBpmJump(flowCollection) < avgBpmJump(randomCollection)
        )

        // Turning shuffle OFF restores exact original collection order (A3 invariant preserved)
        engineFlow.setShuffleMode(ShuffleMode.OFF)
        assertEquals(verifiedTracks.drop(1).map { it.id }, engineFlow.upcomingCollectionEntries.map { it.track.id })

        // Fixture WITHOUT verified tempo/energy: Flow NOT available, cycling skips FLOW, forcing FLOW falls back to SMART
        val unverifiedTracks = (0..7).map { i -> featTrack("u$i", "Artist ${i % 4}") }
        val engineNoData = QueueEngine(random = Random(77))
        engineNoData.playCollection(unverifiedTracks, 0)
        assertFalse(engineNoData.flowAvailable)

        // Cycling OFF -> STANDARD -> SMART -> OFF (never offers FLOW when unsupported!)
        engineNoData.cycleShuffleMode()
        assertEquals(ShuffleMode.STANDARD, engineNoData.shuffleMode)
        engineNoData.cycleShuffleMode()
        assertEquals(ShuffleMode.SMART, engineNoData.shuffleMode)
        engineNoData.cycleShuffleMode()
        assertEquals(ShuffleMode.OFF, engineNoData.shuffleMode)

        // Explicitly requesting FLOW falls back cleanly to SMART with explanation
        val smartRef = QueueEngine(random = Random(99))
        smartRef.playCollection(unverifiedTracks, 0)
        smartRef.setShuffleMode(ShuffleMode.SMART)

        val flowFallback = QueueEngine(random = Random(99))
        flowFallback.playCollection(unverifiedTracks, 0)
        flowFallback.setShuffleMode(ShuffleMode.FLOW)
        assertNotNull(flowFallback.flowFallbackNotice)
        assertEquals(
            smartRef.upcomingCollectionEntries.map { it.track.id },
            flowFallback.upcomingCollectionEntries.map { it.track.id }
        )
    }

    @Test
    fun localAudioFeatureAnalyzerDetects120BpmWavCachesBySignatureAndRespectsBatterySaver() {
        val dir = kotlin.io.path.createTempDirectory("enwave_b3_analyzer").toFile()
        try {
            val wav = File(dir, "beat_120.wav")
            val sr = 16_000
            val frames = sr * 8
            val dataBytes = frames * 2
            val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(36 + dataBytes)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1)
                putShort(1)
                putInt(sr)
                putInt(sr * 2)
                putShort(2)
                putShort(16)
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataBytes)
            }.array()
            val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (n in 0 until frames) {
                val t = n.toDouble() / sr.toDouble()
                val env = if ((t % 0.5) < 0.08) 0.85 else 0.05
                val sample = (env * sin(2.0 * PI * 220.0 * t)).coerceIn(-1.0, 1.0)
                pcm.putShort((sample * 32767.0).roundToInt().toShort())
            }
            FileOutputStream(wav).use { it.write(hdr); it.write(pcm.array()) }

            // Battery saver active skips analysis
            assertNull(LocalAudioFeatureAnalyzer.analyzeLocalFile(wav, batterySaverActive = true))

            val cache = mutableMapOf<String, String>()
            val hint = LocalAudioFeatureAnalyzer.getOrAnalyzeCached(
                fileKey = "local:beat_120",
                file = wav,
                loadRawCache = { cache[it] },
                saveRawCache = { k, v -> cache[k] = v }
            )
            assertNotNull(hint)
            assertTrue("Expected ~120 BPM, got ${hint!!.tempoBpm}", abs(hint.tempoBpm!! - 120.0) <= 6.0)
            assertEquals("local_pcm_analysis", hint.source)
            assertEquals(1, cache.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun prefetchBudgetLimitsToOneTrackCancelsOnQueueChangeAndBlocksAutoplayWhenDisabled() {
        val controller = PrefetchBudgetController()
        val autoEntries = listOf(
            QueueEntry("qe-a1", featTrack("a1", "Hindia"), QueueOrigin.AUTOPLAY),
            QueueEntry("qe-a2", featTrack("a2", "Tulus"), QueueOrigin.AUTOPLAY),
            QueueEntry("qe-a3", featTrack("a3", "Bernadya"), QueueOrigin.AUTOPLAY)
        )
        val manualEntry = QueueEntry("qe-m1", featTrack("m1", "Fourtwnty"), QueueOrigin.MANUAL)

        // 1) Normal network + autoplay ON -> prefetches AT MOST 1 next track (never full playlist)
        val p1 = controller.reconcile(
            queueGeneration = 1L,
            upcomingEntries = autoEntries,
            policy = AudioPrefetchPolicy(quality = AudioQuality.MAX, effectiveAutoPlayEnabled = true)
        )
        assertTrue(p1.shouldPrefetchAudio)
        assertEquals("qe-a1", p1.targetEntryId)
        assertEquals(1, controller.startedAudioPrefetchCount)

        // 2) Queue changes -> cancels previous in-flight audio prefetch and counts cancellation
        val p2 = controller.reconcile(
            queueGeneration = 2L,
            upcomingEntries = listOf(manualEntry) + autoEntries,
            policy = AudioPrefetchPolicy(quality = AudioQuality.MAX, effectiveAutoPlayEnabled = true)
        )
        assertTrue(p2.shouldPrefetchAudio)
        assertEquals("qe-m1", p2.targetEntryId)
        assertEquals(1, controller.cancelledAudioPrefetchCount)

        // 3) Constrained / Data Saver network -> cancels active prefetch and allows 0 audio prefetch
        val pConstrained = controller.reconcile(
            queueGeneration = 2L,
            upcomingEntries = listOf(manualEntry),
            policy = AudioPrefetchPolicy(quality = AudioQuality.STANDARD, isMeteredOrConstrained = true)
        )
        assertFalse(pConstrained.shouldPrefetchAudio)
        assertEquals(2, controller.cancelledAudioPrefetchCount)

        // 4) Auto-Play OFF: zero prefetch for AUTOPLAY tracks, BUT still allowed when next track is MANUAL user choice
        val pAutoOffBlocked = controller.reconcile(
            queueGeneration = 3L,
            upcomingEntries = autoEntries,
            policy = AudioPrefetchPolicy(quality = AudioQuality.MAX, effectiveAutoPlayEnabled = false)
        )
        assertFalse(pAutoOffBlocked.shouldPrefetchAudio)

        val pAutoOffManualAllowed = controller.reconcile(
            queueGeneration = 3L,
            upcomingEntries = listOf(manualEntry),
            policy = AudioPrefetchPolicy(quality = AudioQuality.MAX, effectiveAutoPlayEnabled = false)
        )
        assertTrue(pAutoOffManualAllowed.shouldPrefetchAudio)
        assertEquals("qe-m1", pAutoOffManualAllowed.targetEntryId)
    }
}
