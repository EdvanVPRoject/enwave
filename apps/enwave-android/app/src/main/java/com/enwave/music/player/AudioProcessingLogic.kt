package com.enwave.music.player

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class CrossfadeMode(val wireValue: String) {
    GAPLESS("gapless"),
    DUAL_SOURCE_CROSSFADE("dual_source_crossfade"),
    SINGLE_SOURCE_FADE("single_source_fade")
}

data class CrossfadeTransitionPlan(
    val requestedSec: Int,
    val effectiveMs: Long,
    val mode: CrossfadeMode,
    val label: String
)

enum class NormalizationSource {
    DISABLED,
    REPLAY_GAIN,
    MEASURED_RMS,
    NO_LOUDNESS_DATA
}

data class NormalizationDecision(
    val appliedGainDb: Double,
    val appliedLinearGain: Float,
    val boostMillibels: Int,
    val headroomClamped: Boolean,
    val source: NormalizationSource,
    val statusLabel: String
)

data class LocalAudioMetadata(
    val codec: String? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val channels: Int? = null,
    val bitrateKbps: Int? = null,
    val durationMs: Long? = null,
    val replayGainTrackDb: Double? = null,
    val replayGainTrackPeak: Double? = null,
    val measuredRmsDbfs: Double? = null,
    val measuredPeakLinear: Double? = null,
    val embeddedTempoBpm: Double? = null
)

data class AudioOutputProfile(
    val routeKey: String,
    val displayLabel: String,
    val outputSampleRateHz: Int? = null,
    val hasStableIdentity: Boolean = true
) {
    fun formatOutputLabel(): String {
        val srText = outputSampleRateHz?.takeIf { it > 0 }?.let { sr ->
            if (sr % 1000 == 0) "${sr / 1000} kHz" else String.format("%.1f kHz", sr / 1000.0)
        }
        return if (srText != null) "$displayLabel · $srText" else displayLabel
    }
}

data class WavCrossfadeMeasurement(
    val requestedSec: Int,
    val effectiveOverlapMs: Long,
    val measuredGapMs: Long,
    val measuredOverlapMs: Long,
    val fadeApplied: Boolean,
    val totalDurationMs: Long,
    val peakLinear: Double,
    val signalAInOverlap: Boolean,
    val signalBInOverlap: Boolean,
    val queueTransitions: Int,
    val recordedActiveListeningMs: Long
)

/**
 * Pure, provable B2 audio processing rules shared by EnwavePlaybackService and unit tests:
 * - Crossfade 0–12s planner (0s default = true Gapless; ignores live/END_OF_TRACK/handoff)
 * - ReplayGain & measured loudness gain with strict peak headroom ceiling (0.98)
 * - Local WAV/FLAC header + Vorbis Comment tag inspector (ReplayGain, R128, BPM, format)
 * - Real 2-WAV dual-source overlap & gap measurement verifier
 * - Honest stream-format vs device-output-format formatting & native EQ frequency labels
 */
object AudioProcessingLogic {

    const val MAX_CROSSFADE_SEC = 12
    const val TARGET_RMS_DBFS = -14.0
    const val HEADROOM_PEAK_CEILING = 0.98

    fun clampCrossfadeSec(rawSec: Int): Int = rawSec.coerceIn(0, MAX_CROSSFADE_SEC)

    fun planCrossfade(
        requestedSec: Int,
        currentDurationMs: Long?,
        nextDurationMs: Long?,
        isLive: Boolean,
        nextIsLive: Boolean,
        sleepEndOfTrack: Boolean,
        deviceHandoff: Boolean,
        dualSourceSupported: Boolean
    ): CrossfadeTransitionPlan {
        val sec = clampCrossfadeSec(requestedSec)
        if (sec == 0) {
            return CrossfadeTransitionPlan(
                requestedSec = 0,
                effectiveMs = 0L,
                mode = CrossfadeMode.GAPLESS,
                label = "Gapless (0 dtk · tanpa fade)"
            )
        }
        if (isLive || nextIsLive) {
            return CrossfadeTransitionPlan(
                requestedSec = sec,
                effectiveMs = 0L,
                mode = CrossfadeMode.GAPLESS,
                label = "Diabaikan untuk siaran radio live"
            )
        }
        if (sleepEndOfTrack) {
            return CrossfadeTransitionPlan(
                requestedSec = sec,
                effectiveMs = 0L,
                mode = CrossfadeMode.GAPLESS,
                label = "Diabaikan (timer berhenti di akhir lagu)"
            )
        }
        if (deviceHandoff) {
            return CrossfadeTransitionPlan(
                requestedSec = sec,
                effectiveMs = 0L,
                mode = CrossfadeMode.GAPLESS,
                label = "Diabaikan saat perpindahan perangkat"
            )
        }

        val reqMs = sec * 1000L
        val minDur = when {
            currentDurationMs != null && currentDurationMs > 0L && nextDurationMs != null && nextDurationMs > 0L ->
                min(currentDurationMs, nextDurationMs)
            currentDurationMs != null && currentDurationMs > 0L -> currentDurationMs
            else -> null
        }

        val effectiveMs = when {
            minDur == null || minDur < 6_000L -> 0L
            else -> min(reqMs, (minDur * 0.35).toLong())
        }

        if (effectiveMs <= 0L) {
            return CrossfadeTransitionPlan(
                requestedSec = sec,
                effectiveMs = 0L,
                mode = CrossfadeMode.GAPLESS,
                label = "Durasi terlalu pendek atau belum diketahui (gapless)"
            )
        }

        return if (dualSourceSupported) {
            CrossfadeTransitionPlan(
                requestedSec = sec,
                effectiveMs = effectiveMs,
                mode = CrossfadeMode.DUAL_SOURCE_CROSSFADE,
                label = String.format("Crossfade 2 sumber (%.1f dtk tumpang tindih)", effectiveMs / 1000.0)
            )
        } else {
            CrossfadeTransitionPlan(
                requestedSec = sec,
                effectiveMs = min(effectiveMs, 2_000L),
                mode = CrossfadeMode.SINGLE_SOURCE_FADE,
                label = "Fade masuk 1 sumber (bukan tumpang tindih 2 sumber)"
            )
        }
    }

    /**
     * Computes verifiable loudness normalization gain without EVER touching OS system volume.
     * - Without ReplayGain or verified local measurement: preserves original 0.0 dB / 1.0x gain.
     * - Protects peak headroom strictly (gain * peak <= 0.98) and avoids double boosting.
     */
    fun computeNormalizationGain(
        enabled: Boolean,
        replayGainDb: Double?,
        replayGainPeak: Double?,
        measuredRmsDbfs: Double?,
        measuredPeakLinear: Double?
    ): NormalizationDecision {
        if (!enabled) {
            return NormalizationDecision(
                appliedGainDb = 0.0,
                appliedLinearGain = 1.0f,
                boostMillibels = 0,
                headroomClamped = false,
                source = NormalizationSource.DISABLED,
                statusLabel = "Normalisasi nonaktif (gain asli 0.0 dB)"
            )
        }

        val (rawGainDb, knownPeak, source) = when {
            replayGainDb != null && replayGainDb.isFinite() ->
                Triple(replayGainDb.coerceIn(-18.0, 6.0), replayGainPeak, NormalizationSource.REPLAY_GAIN)
            measuredRmsDbfs != null && measuredRmsDbfs.isFinite() ->
                Triple((TARGET_RMS_DBFS - measuredRmsDbfs).coerceIn(-18.0, 6.0), measuredPeakLinear, NormalizationSource.MEASURED_RMS)
            else -> return NormalizationDecision(
                appliedGainDb = 0.0,
                appliedLinearGain = 1.0f,
                boostMillibels = 0,
                headroomClamped = false,
                source = NormalizationSource.NO_LOUDNESS_DATA,
                statusLabel = "Data loudness tidak tersedia (gain asli dipertahankan)"
            )
        }

        var linear = 10.0.pow(rawGainDb / 20.0)
        var clamped = false
        if (knownPeak != null && knownPeak.isFinite() && knownPeak > 0.0) {
            val maxSafe = HEADROOM_PEAK_CEILING / knownPeak
            if (linear > maxSafe) {
                linear = maxSafe
                clamped = true
            }
        } else if (linear > 1.0) {
            linear = 1.0
            clamped = true
        }

        val appliedDb = 20.0 * log10(linear.coerceAtLeast(1e-6))
        val playerVolumeGain = if (linear <= 1.0) linear.toFloat().coerceIn(0.1f, 1.0f) else 1.0f
        val boostMb = if (appliedDb > 0.05) (appliedDb * 100.0).roundToInt().coerceIn(0, 600) else 0
        val suffix = if (clamped) " · headroom aman" else ""
        val label = when (source) {
            NormalizationSource.REPLAY_GAIN -> String.format("ReplayGain %+.1f dB%s", appliedDb, suffix)
            NormalizationSource.MEASURED_RMS -> String.format("Loudness terukur %+.1f dB%s", appliedDb, suffix)
            else -> "Gain asli 0.0 dB"
        }

        return NormalizationDecision(
            appliedGainDb = (appliedDb * 100.0).roundToInt() / 100.0,
            appliedLinearGain = playerVolumeGain,
            boostMillibels = boostMb,
            headroomClamped = clamped,
            source = source,
            statusLabel = label
        )
    }

    // Source format, independent of the output device, DSP and quality preference.
    fun sourceBytes(code: Int, range: String?, length: String?): Long? = when (code) {
        206 -> range?.substringAfter('/', "")?.toLongOrNull()
        200 -> length?.toLongOrNull()
        else -> null
    }?.takeIf { it > 0L }

    fun playbackQuality(codec: String?, bitrateKbps: Int?, bytes: Long? = null, durationMs: Long? = null): String? {
        val name = codec?.trim()?.uppercase()?.takeUnless { it in setOf("", "AUDIO", "UNKNOWN", "NULL") }
        val rate = bitrateKbps?.takeIf { it > 0 }?.let { "$it kbps" }
            ?: if (bytes != null && bytes > 0L && durationMs != null && durationMs > 0L) {
                ((bytes * 8.0) / durationMs).roundToInt().takeIf { it > 0 }?.let { "≈$it kbps" }
            } else null
        return when (name) {
            "FLAC", "ALAC" -> "$name Lossless"
            "PCM" -> "PCM Lossless"
            null -> rate
            else -> if (rate == null) name else "$name · $rate"
        }
    }

    fun formatActualStreamSpecs(
        codec: String?,
        bitrateKbps: Int?,
        sampleRateHz: Int?,
        bitDepth: Int? = null
    ): String? {
        val parts = mutableListOf<String>()
        codec?.trim()?.takeIf { it.isNotBlank() }?.let { parts.add(it.uppercase()) }
        bitrateKbps?.takeIf { it > 0 }?.let { parts.add("$it kbps") }
        sampleRateHz?.takeIf { it > 0 }?.let { sr ->
            val srLabel = if (sr % 1000 == 0) "${sr / 1000} kHz" else String.format("%.1f kHz", sr / 1000.0)
            parts.add(srLabel)
        }
        bitDepth?.takeIf { it > 0 }?.let { parts.add("${it}-bit") }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    fun codecFromMime(mimeType: String?): String? = when (mimeType?.lowercase()?.trim()) {
        "audio/flac" -> "FLAC"
        "audio/mpeg", "audio/mp3" -> "MP3"
        "audio/mp4a-latm", "audio/aac", "audio/mp4" -> "AAC"
        "audio/opus" -> "OPUS"
        "audio/vorbis" -> "VORBIS"
        "audio/alac" -> "ALAC"
        "audio/raw" -> "PCM"
        else -> null
    }

    fun formatFreqLabel(hz: Int): String = when {
        hz >= 1000 && hz % 1000 == 0 -> "${hz / 1000}k"
        hz >= 1000 -> String.format("%.1fk", hz / 1000.0)
        else -> "$hz"
    }

    fun stableOutputPresetStorageKey(profile: AudioOutputProfile): String {
        return if (profile.hasStableIdentity && profile.routeKey.isNotBlank()) {
            "eq_preset_output_${profile.routeKey}"
        } else {
            "eq_preset_output_default"
        }
    }

    /**
     * Inspects local WAV (PCM16 header + RMS/peak) or FLAC (STREAMINFO + VORBIS_COMMENT tags
     * including REPLAYGAIN_TRACK_GAIN, REPLAYGAIN_TRACK_PEAK, R128_TRACK_GAIN, BPM/TEMPO).
     */
    fun inspectLocalFile(file: File): LocalAudioMetadata? {
        if (!file.exists() || !file.isFile || file.length() < 12L) return null
        val ext = file.extension.lowercase()
        return when (ext) {
            "wav" -> inspectWavFile(file)
            "flac" -> inspectFlacFile(file)
            else -> null
        }
    }

    private fun inspectWavFile(file: File): LocalAudioMetadata? {
        val parsed = readPcm16WavMono(file) ?: return null
        val (sr, channels, samples) = parsed
        if (samples.isEmpty() || sr <= 0) return null
        var sumSq = 0.0
        var peak = 0.0
        for (s in samples) {
            val v = s.toDouble()
            sumSq += v * v
            val a = abs(v)
            if (a > peak) peak = a
        }
        val rms = sqrt(sumSq / samples.size.toDouble())
        val rmsDbfs = if (rms > 1e-9) 20.0 * log10(rms) else -120.0
        val durMs = (samples.size.toLong() * 1000L) / sr.toLong()
        val bitrateKbps = if (durMs >= 500L) ((file.length() * 8.0) / durMs).roundToInt().takeIf { it > 0 } else null
        return LocalAudioMetadata(
            codec = "PCM",
            sampleRateHz = sr,
            bitDepth = 16,
            channels = channels,
            bitrateKbps = bitrateKbps,
            durationMs = durMs,
            measuredRmsDbfs = rmsDbfs,
            measuredPeakLinear = peak
        )
    }

    private fun inspectFlacFile(file: File): LocalAudioMetadata? {
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val magic = ByteArray(4)
                raf.readFully(magic)
                if (String(magic, Charsets.US_ASCII) != "fLaC") return null

                var sampleRate: Int? = null
                var channels: Int? = null
                var bitDepth: Int? = null
                var durationMs: Long? = null
                var rgGainDb: Double? = null
                var rgPeak: Double? = null
                var bpm: Double? = null

                var isLast = false
                while (!isLast && raf.filePointer + 4 <= raf.length()) {
                    val hdr = ByteArray(4)
                    raf.readFully(hdr)
                    val first = hdr[0].toInt() and 0xFF
                    isLast = (first and 0x80) != 0
                    val blockType = first and 0x7F
                    val blockLen = ((hdr[1].toInt() and 0xFF) shl 16) or
                        ((hdr[2].toInt() and 0xFF) shl 8) or
                        (hdr[3].toInt() and 0xFF)

                    if (blockLen <= 0 || raf.filePointer + blockLen > raf.length()) break

                    when (blockType) {
                        0 -> { // STREAMINFO (34 bytes)
                            if (blockLen >= 18) {
                                val data = ByteArray(blockLen)
                                raf.readFully(data)
                                val b10 = data[10].toInt() and 0xFF
                                val b11 = data[11].toInt() and 0xFF
                                val b12 = data[12].toInt() and 0xFF
                                val b13 = data[13].toInt() and 0xFF
                                val sr = (b10 shl 12) or (b11 shl 4) or (b12 ushr 4)
                                val ch = ((b12 ushr 1) and 0x07) + 1
                                val bps = (((b12 and 0x01) shl 4) or (b13 ushr 4)) + 1
                                val totalSamples: Long =
                                    ((b13.toLong() and 0x0F) shl 32) or
                                        ((data[14].toLong() and 0xFF) shl 24) or
                                        ((data[15].toLong() and 0xFF) shl 16) or
                                        ((data[16].toLong() and 0xFF) shl 8) or
                                        (data[17].toLong() and 0xFF)
                                if (sr > 0) {
                                    sampleRate = sr
                                    channels = ch
                                    bitDepth = bps
                                    if (totalSamples > 0L) durationMs = (totalSamples * 1000L) / sr.toLong()
                                }
                            } else {
                                raf.skipBytes(blockLen)
                            }
                        }
                        4 -> { // VORBIS_COMMENT
                            val data = ByteArray(blockLen)
                            raf.readFully(data)
                            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                            if (bb.remaining() >= 4) {
                                val vendorLen = bb.int
                                if (vendorLen in 0..bb.remaining()) {
                                    bb.position(bb.position() + vendorLen)
                                    if (bb.remaining() >= 4) {
                                        val count = bb.int.coerceIn(0, 256)
                                        for (i in 0 until count) {
                                            if (bb.remaining() < 4) break
                                            val len = bb.int
                                            if (len < 0 || len > bb.remaining()) break
                                            val strBytes = ByteArray(len)
                                            bb.get(strBytes)
                                            val entry = String(strBytes, Charsets.UTF_8)
                                            val eq = entry.indexOf('=')
                                            if (eq > 0) {
                                                val key = entry.substring(0, eq).trim().uppercase()
                                                val value = entry.substring(eq + 1).trim()
                                                when (key) {
                                                    "REPLAYGAIN_TRACK_GAIN" -> {
                                                        rgGainDb = value.replace("dB", "", ignoreCase = true)
                                                            .trim().toDoubleOrNull()
                                                            ?.takeIf { it.isFinite() && it in -30.0..30.0 }
                                                    }
                                                    "R128_TRACK_GAIN" -> if (rgGainDb == null) {
                                                        val q78 = value.toDoubleOrNull()
                                                        if (q78 != null && q78.isFinite()) {
                                                            val db = (q78 / 256.0) + 5.0
                                                            if (db in -30.0..30.0) rgGainDb = db
                                                        }
                                                    }
                                                    "REPLAYGAIN_TRACK_PEAK" -> {
                                                        rgPeak = value.toDoubleOrNull()
                                                            ?.takeIf { it.isFinite() && it > 0.0 && it <= 4.0 }
                                                    }
                                                    "BPM", "TBPM", "TEMPO" -> {
                                                        bpm = value.replace("BPM", "", ignoreCase = true)
                                                            .trim().toDoubleOrNull()
                                                            ?.takeIf { it.isFinite() && it in 40.0..240.0 }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        else -> raf.skipBytes(blockLen)
                    }
                }

                val bitrateKbps = durationMs?.takeIf { it >= 500L }?.let { dur ->
                    ((file.length() * 8.0) / dur).roundToInt().takeIf { it > 0 }
                }
                LocalAudioMetadata(
                    codec = "FLAC",
                    sampleRateHz = sampleRate,
                    bitDepth = bitDepth,
                    channels = channels,
                    bitrateKbps = bitrateKbps,
                    durationMs = durationMs,
                    replayGainTrackDb = rgGainDb,
                    replayGainTrackPeak = rgPeak,
                    embeddedTempoBpm = bpm
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun readPcm16WavMono(file: File): Triple<Int, Int, FloatArray>? {
        return try {
            val bytes = file.readBytes()
            if (bytes.size < 44) return null
            if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
            if (String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 12
            var sampleRate = 0
            var channels = 0
            var bitsPerSample = 0
            var dataStart = -1
            var dataLen = 0
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4, Charsets.US_ASCII)
                val size = bb.getInt(pos + 4)
                val bodyStart = pos + 8
                if (size < 0 || bodyStart + size > bytes.size) break
                if (id == "fmt " && size >= 16) {
                    val audioFormat = bb.getShort(bodyStart).toInt() and 0xFFFF
                    if (audioFormat != 1) return null
                    channels = bb.getShort(bodyStart + 2).toInt() and 0xFFFF
                    sampleRate = bb.getInt(bodyStart + 4)
                    bitsPerSample = bb.getShort(bodyStart + 14).toInt() and 0xFFFF
                } else if (id == "data") {
                    dataStart = bodyStart
                    dataLen = size
                }
                pos = bodyStart + size + (size % 2)
            }
            if (sampleRate <= 0 || channels <= 0 || bitsPerSample != 16 || dataStart < 0) return null
            val frameBytes = channels * 2
            val frameCount = dataLen / frameBytes
            val mono = FloatArray(frameCount)
            for (f in 0 until frameCount) {
                var sum = 0f
                for (ch in 0 until channels) {
                    val off = dataStart + f * frameBytes + ch * 2
                    sum += bb.getShort(off).toFloat() / 32768f
                }
                mono[f] = sum / channels.toFloat()
            }
            Triple(sampleRate, channels, mono)
        } catch (_: Throwable) {
            null
        }
    }

    private fun goertzelAmplitude(samples: FloatArray, start: Int, end: Int, sr: Int, targetHz: Double): Double {
        val len = end - start
        if (len <= 0 || sr <= 0) return 0.0
        val n = len.toDouble()
        val k = floor(0.5 + (n * targetHz) / sr.toDouble())
        val omega = (2.0 * PI * k) / n
        val coeff = 2.0 * cos(omega)
        var q1 = 0.0
        var q2 = 0.0
        for (i in start until end) {
            val q0 = coeff * q1 - q2 + samples[i].toDouble()
            q2 = q1
            q1 = q0
        }
        val power = max(0.0, q1 * q1 + q2 * q2 - q1 * q2 * coeff)
        return (2.0 * sqrt(power)) / n
    }

    /**
     * Real two-local-WAV crossfade measurement (0s gapless vs 3s dual-source overlap).
     */
    fun measureTwoWavCrossfade(
        wavA: File,
        wavB: File,
        requestedCrossfadeSec: Int,
        toneAHertz: Double,
        toneBHertz: Double
    ): WavCrossfadeMeasurement? {
        val (srA, _, a) = readPcm16WavMono(wavA) ?: return null
        val (srB, _, b) = readPcm16WavMono(wavB) ?: return null
        if (srA != srB || srA <= 0) return null
        val durA = (a.size.toLong() * 1000L) / srA.toLong()
        val durB = (b.size.toLong() * 1000L) / srA.toLong()
        val plan = planCrossfade(
            requestedSec = requestedCrossfadeSec,
            currentDurationMs = durA,
            nextDurationMs = durB,
            isLive = false,
            nextIsLive = false,
            sleepEndOfTrack = false,
            deviceHandoff = false,
            dualSourceSupported = true
        )
        val overlapSamples = ((plan.effectiveMs / 1000.0) * srA).roundToInt().coerceIn(0, min(a.size, b.size))
        val totalSamples = a.size + b.size - overlapSamples
        val bStart = a.size - overlapSamples
        val mixed = FloatArray(totalSamples)
        for (i in a.indices) {
            val gA = if (overlapSamples > 0 && i >= bStart) {
                1f - ((i - bStart).toFloat() / overlapSamples.toFloat())
            } else 1f
            mixed[i] += a[i] * gA
        }
        for (j in b.indices) {
            val gB = if (overlapSamples > 0 && j < overlapSamples) {
                j.toFloat() / overlapSamples.toFloat()
            } else 1f
            mixed[bStart + j] += b[j] * gB
        }
        var peak = 0.0
        for (s in mixed) peak = max(peak, abs(s.toDouble()))

        val radius = min(srA / 10, min(bStart, totalSamples - bStart))
        var maxSilent = 0
        var curSilent = 0
        for (i in max(0, bStart - radius) until min(totalSamples, bStart + radius)) {
            if (abs(mixed[i]) < 1e-4f) {
                curSilent++
                if (curSilent > maxSilent) maxSilent = curSilent
            } else {
                curSilent = 0
            }
        }
        val gapMs = if (maxSilent >= srA / 100) (maxSilent.toLong() * 1000L) / srA.toLong() else 0L

        val (hasA, hasB, measuredOverlapMs) = if (overlapSamples > 0) {
            val midStart = bStart + overlapSamples / 4
            val midEnd = min(totalSamples, bStart + (overlapSamples * 3) / 4)
            val ampA = goertzelAmplitude(mixed, midStart, midEnd, srA, toneAHertz)
            val ampB = goertzelAmplitude(mixed, midStart, midEnd, srA, toneBHertz)
            val okA = ampA > 0.05
            val okB = ampB > 0.05
            Triple(okA, okB, if (okA && okB) (overlapSamples.toLong() * 1000L) / srA.toLong() else 0L)
        } else {
            Triple(false, false, 0L)
        }

        val totalMs = (totalSamples.toLong() * 1000L) / srA.toLong()
        return WavCrossfadeMeasurement(
            requestedSec = plan.requestedSec,
            effectiveOverlapMs = plan.effectiveMs,
            measuredGapMs = gapMs,
            measuredOverlapMs = measuredOverlapMs,
            fadeApplied = overlapSamples > 0,
            totalDurationMs = totalMs,
            peakLinear = peak,
            signalAInOverlap = hasA,
            signalBInOverlap = hasB,
            queueTransitions = 1,
            recordedActiveListeningMs = totalMs
        )
    }
}
