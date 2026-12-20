package com.enwave.music

import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.SessionEndReason
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import com.enwave.music.player.AudioOutputProfile
import com.enwave.music.player.AudioProcessingLogic
import com.enwave.music.player.CrossfadeMode
import com.enwave.music.player.ListeningSessionTracker
import com.enwave.music.player.NormalizationSource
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
import kotlin.math.roundToInt
import kotlin.math.sin

class B2AudioTests {
    @Test
    fun playbackQualityUsesSourceMetadataOnly() {
        assertNull(AudioProcessingLogic.playbackQuality(null, 0))
        assertNull(AudioProcessingLogic.sourceBytes(206, "bytes 0-511/*", "512"))
        val bytes = AudioProcessingLogic.sourceBytes(206, "bytes 0-511/3200000", "512")
        assertEquals("MP3 · ≈256 kbps", AudioProcessingLogic.playbackQuality("MP3", null, bytes, 100000L))
        assertEquals("FLAC Lossless", AudioProcessingLogic.playbackQuality("flac", 945))
        assertEquals("ALAC Lossless", AudioProcessingLogic.playbackQuality("ALAC", null))
        assertEquals("AAC · 192 kbps", AudioProcessingLogic.playbackQuality("aac", 192))
        assertEquals("256 kbps", AudioProcessingLogic.playbackQuality(null, 256))
        assertEquals("OPUS", AudioProcessingLogic.playbackQuality("opus", -1))
    }


    private fun writeSineWav(file: File, sampleRate: Int, durationSec: Int, freqHz: Double, amplitude: Double) {
        val totalFrames = sampleRate * durationSec
        val dataBytes = totalFrames * 2
        val riffSize = 36 + dataBytes
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(1) // Mono
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes)
        }.array()
        val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (n in 0 until totalFrames) {
            val t = n.toDouble() / sampleRate.toDouble()
            val sample = (amplitude * sin(2.0 * PI * freqHz * t)).coerceIn(-1.0, 1.0)
            pcm.putShort((sample * 32767.0).roundToInt().toShort())
        }
        FileOutputStream(file).use { out ->
            out.write(header)
            out.write(pcm.array())
        }
    }

    @Test
    fun twoLocalWavCrossfadeMeasuresZeroSecondGaplessAndThreeSecondOverlapWithoutDoubleCounting() {
        val dir = kotlin.io.path.createTempDirectory("enwave_b2_wav").toFile()
        try {
            val wavA = File(dir, "tone_a_440.wav")
            val wavB = File(dir, "tone_b_880.wav")
            writeSineWav(wavA, sampleRate = 48_000, durationSec = 10, freqHz = 440.0, amplitude = 0.5)
            writeSineWav(wavB, sampleRate = 48_000, durationSec = 10, freqHz = 880.0, amplitude = 0.5)

            // 0s -> strict gapless, 0ms gap, 0ms overlap, zero fade, 20000ms total
            val m0 = AudioProcessingLogic.measureTwoWavCrossfade(wavA, wavB, 0, 440.0, 880.0)
            assertNotNull(m0)
            assertEquals(0L, m0!!.measuredGapMs)
            assertEquals(0L, m0.measuredOverlapMs)
            assertFalse(m0.fadeApplied)
            assertEquals(20_000L, m0.totalDurationMs)
            assertEquals(1, m0.queueTransitions)
            assertEquals(20_000L, m0.recordedActiveListeningMs)

            // 3s -> genuine 3000ms overlap with BOTH 440Hz & 880Hz verified simultaneously,
            // peak headroom safe, strictly 1 queue transition, 17000ms wall listening time (no double count!)
            val m3 = AudioProcessingLogic.measureTwoWavCrossfade(wavA, wavB, 3, 440.0, 880.0)
            assertNotNull(m3)
            assertEquals(0L, m3!!.measuredGapMs)
            assertEquals(3_000L, m3.measuredOverlapMs)
            assertTrue(m3.fadeApplied)
            assertTrue(m3.signalAInOverlap && m3.signalBInOverlap)
            assertEquals(17_000L, m3.totalDurationMs)
            assertTrue(m3.peakLinear <= AudioProcessingLogic.HEADROOM_PEAK_CEILING)
            assertEquals(1, m3.queueTransitions)
            assertEquals(17_000L, m3.recordedActiveListeningMs)

            // Verify ListeningSessionTracker never double-counts 3s overlap across A -> B handoff
            val tracker = ListeningSessionTracker()
            val tA = TrackItem("a", TrackSource.OFFLINE, "Tone A", "Test", streamUrl = wavA.absolutePath, durationMs = 10_000L)
            val tB = TrackItem("b", TrackSource.OFFLINE, "Tone B", "Test", streamUrl = wavB.absolutePath, durationMs = 10_000L)
            tracker.startSession(tA, QueueOrigin.COLLECTION, 10_000L, nowMonotonicMs = 0L, initiallyPlaying = true)
            // Track A plays 0..10s (overlap with B happens 7s..10s), finalized at 10s when B promotes
            val resA = tracker.finalizeSession(SessionEndReason.COMPLETED, nowMonotonicMs = 10_000L)!!
            // Track B only starts active tracking upon promotion at 10s -> plays remaining 7s (10s..17s)
            tracker.startSession(tB, QueueOrigin.COLLECTION, 10_000L, nowMonotonicMs = 10_000L, initiallyPlaying = true)
            val resB = tracker.finalizeSession(SessionEndReason.COMPLETED, nowMonotonicMs = 17_000L)!!
            assertEquals(17_000L, resA.activePlayedMs + resB.activePlayedMs)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun crossfadePlannerGuardsLiveEndOfTrackHandoffAndDistinguishesSingleSourceFade() {
        val gapless = AudioProcessingLogic.planCrossfade(0, 180_000L, 180_000L, false, false, false, false, true)
        assertEquals(CrossfadeMode.GAPLESS, gapless.mode)
        assertEquals(0L, gapless.effectiveMs)

        val live = AudioProcessingLogic.planCrossfade(4, 180_000L, 180_000L, true, false, false, false, true)
        assertEquals(0L, live.effectiveMs)

        val eot = AudioProcessingLogic.planCrossfade(4, 180_000L, 180_000L, false, false, true, false, true)
        assertEquals(0L, eot.effectiveMs)

        val handoff = AudioProcessingLogic.planCrossfade(4, 180_000L, 180_000L, false, false, false, true, true)
        assertEquals(0L, handoff.effectiveMs)

        val dual = AudioProcessingLogic.planCrossfade(12, 240_000L, 240_000L, false, false, false, false, true)
        assertEquals(CrossfadeMode.DUAL_SOURCE_CROSSFADE, dual.mode)
        assertEquals(12_000L, dual.effectiveMs)

        val single = AudioProcessingLogic.planCrossfade(4, 180_000L, 180_000L, false, false, false, false, false)
        assertEquals(CrossfadeMode.SINGLE_SOURCE_FADE, single.mode)
        assertTrue(single.label.contains("1 sumber", ignoreCase = true))
    }

    @Test
    fun normalizationRespectsHeadroomPreservesOriginalWhenUnmeasuredAndDistinguishesStreamVsOutputFormat() {
        // Without loudness metadata -> preserve 0.0 dB / 1.0f
        val none = AudioProcessingLogic.computeNormalizationGain(true, null, null, null, null)
        assertEquals(NormalizationSource.NO_LOUDNESS_DATA, none.source)
        assertEquals(0.0, none.appliedGainDb, 0.01)
        assertEquals(1.0f, none.appliedLinearGain, 0.001f)
        assertEquals(0, none.boostMillibels)

        // With ReplayGain + high peak -> headroom clamps boost so gain * peak <= 0.98
        val clamped = AudioProcessingLogic.computeNormalizationGain(true, 5.0, 0.96, null, null)
        assertEquals(NormalizationSource.REPLAY_GAIN, clamped.source)
        assertTrue(clamped.headroomClamped)
        assertTrue(clamped.boostMillibels <= 50)

        // Format specs never fabricate missing values
        assertNull(AudioProcessingLogic.formatActualStreamSpecs(null, null, null))
        assertEquals("FLAC · 940 kbps · 44.1 kHz · 16-bit", AudioProcessingLogic.formatActualStreamSpecs("flac", 940, 44_100, 16))

        // Per-output EQ preset key falls back cleanly when no stable identity exists
        val bt = AudioOutputProfile("bt_sony_wh1000", "Bluetooth · WH-1000XM5", 48_000, hasStableIdentity = true)
        assertEquals("eq_preset_output_bt_sony_wh1000", AudioProcessingLogic.stableOutputPresetStorageKey(bt))
        assertEquals("Bluetooth · WH-1000XM5 · 48 kHz", bt.formatOutputLabel())
        val unstable = AudioOutputProfile("", "Output Umum", null, hasStableIdentity = false)
        assertEquals("eq_preset_output_default", AudioProcessingLogic.stableOutputPresetStorageKey(unstable))
    }
}
