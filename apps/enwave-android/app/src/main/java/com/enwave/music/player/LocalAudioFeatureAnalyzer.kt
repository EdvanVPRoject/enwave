package com.enwave.music.player

import com.enwave.music.model.AudioFeatureHint
import java.io.File
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * B3: Off-UI-thread local audio feature extractor (tempo BPM + normalized RMS energy).
 * - Prefers embedded local metadata tags (BPM/TBPM/TEMPO in FLAC Vorbis comments).
 * - Falls back to deterministic PCM16 WAV onset-envelope autocorrelation ONLY for accessible local files >= 4s.
 * - NEVER guesses BPM from track titles or uninspected remote URLs.
 * - Respects battery-saver flag and cancels cleanly if file signature changes mid-analysis.
 */
object LocalAudioFeatureAnalyzer {

    const val ALGORITHM_VERSION = 1

    fun computeFileSignature(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        return "${file.length()}:${file.lastModified()}"
    }

    private fun energyFromRmsDb(rmsDb: Double): Double =
        ((rmsDb + 36.0) / 36.0).coerceIn(0.0, 1.0)

    fun analyzeLocalFile(
        file: File,
        batterySaverActive: Boolean = false,
        expectedSignature: String? = null,
        isCancelled: () -> Boolean = { false }
    ): AudioFeatureHint? {
        if (batterySaverActive || isCancelled()) return null
        val startSig = expectedSignature ?: computeFileSignature(file) ?: return null
        if (!file.exists() || !file.isFile) return null

        val meta = AudioProcessingLogic.inspectLocalFile(file)
        if (isCancelled() || computeFileSignature(file) != startSig) return null

        if (meta?.embeddedTempoBpm != null) {
            val energy = meta.measuredRmsDbfs?.let(::energyFromRmsDb) ?: 0.5
            return AudioFeatureHint(
                tempoBpm = (meta.embeddedTempoBpm * 10.0).roundToInt() / 10.0,
                energy = (energy * 1000.0).roundToInt() / 1000.0,
                source = "local_metadata",
                algorithmVersion = ALGORITHM_VERSION
            )
        }

        if (!file.extension.equals("wav", ignoreCase = true)) return null
        val (sr, _, mono) = AudioProcessingLogic.readPcm16WavMono(file) ?: return null
        if (sr <= 0 || mono.size < sr * 4) return null
        if (isCancelled() || computeFileSignature(file) != startSig) return null

        val hop = (sr / 50).coerceAtLeast(1) // 20 ms hop (50 Hz envelope)
        val frameCount = mono.size / hop
        if (frameCount < 150) return null

        val env = DoubleArray(frameCount)
        var globalSq = 0.0
        for (f in 0 until frameCount) {
            if (f % 64 == 0 && (isCancelled() || computeFileSignature(file) != startSig)) return null
            val start = f * hop
            val end = min(start + hop, mono.size)
            var sq = 0.0
            for (i in start until end) {
                val v = mono[i].toDouble()
                sq += v * v
            }
            globalSq += sq
            env[f] = sqrt(sq / (end - start).toDouble())
        }
        val globalRms = sqrt(globalSq / mono.size.toDouble())
        val rmsDb = if (globalRms > 1e-9) 20.0 * log10(globalRms) else -60.0
        val energy = energyFromRmsDb(rmsDb)

        val onset = DoubleArray(frameCount)
        var onsetEnergy = 0.0
        for (i in 1 until frameCount) {
            val d = max(0.0, env[i] - env[i - 1])
            onset[i] = d
            onsetEnergy += d * d
        }
        if (onsetEnergy < 1e-8) return null // Constant tone or silence has no rhythmic tempo

        val envRate = sr.toDouble() / hop.toDouble()
        val minLag = max(1, ((60.0 / 180.0) * envRate).roundToInt())
        val maxLag = min(frameCount / 2, ((60.0 / 60.0) * envRate).roundToInt())
        if (maxLag <= minLag) return null

        var bestLag = minLag
        var bestCorr = -1.0
        for (lag in minLag..maxLag) {
            if (isCancelled() || computeFileSignature(file) != startSig) return null
            var corr = 0.0
            for (i in lag until frameCount) {
                corr += onset[i] * onset[i - lag]
            }
            if (corr > bestCorr) {
                bestCorr = corr
                bestLag = lag
            }
        }
        if (bestCorr <= 0.0) return null
        val bpm = (60.0 * envRate) / bestLag.toDouble()
        if (bpm !in 40.0..240.0) return null

        return AudioFeatureHint(
            tempoBpm = (bpm * 10.0).roundToInt() / 10.0,
            energy = (energy * 1000.0).roundToInt() / 1000.0,
            source = "local_pcm_analysis",
            algorithmVersion = ALGORITHM_VERSION
        )
    }

    /**
     * Cache wrapper keyed by (fileKey, fileSignature, ALGORITHM_VERSION).
     */
    fun getOrAnalyzeCached(
        fileKey: String,
        file: File,
        loadRawCache: (String) -> String?,
        saveRawCache: (String, String) -> Unit,
        batterySaverActive: Boolean = false,
        isCancelled: () -> Boolean = { false }
    ): AudioFeatureHint? {
        val sig = computeFileSignature(file) ?: return null
        val cacheKey = "af_cache_${fileKey.hashCode()}"
        val cachedRaw = loadRawCache(cacheKey)
        if (!cachedRaw.isNullOrBlank()) {
            val parts = cachedRaw.split("|")
            if (parts.size == 5 &&
                parts[0] == sig &&
                parts[1].toIntOrNull() == ALGORITHM_VERSION
            ) {
                val bpm = parts[2].toDoubleOrNull()
                val energy = parts[3].toDoubleOrNull()
                val src = parts[4].takeIf { it.isNotBlank() }
                if (bpm != null && energy != null && src != null) {
                    return AudioFeatureHint(bpm, energy, src, ALGORITHM_VERSION)
                }
            }
        }
        val analyzed = analyzeLocalFile(
            file = file,
            batterySaverActive = batterySaverActive,
            expectedSignature = sig,
            isCancelled = isCancelled
        ) ?: return null
        val serialized = "$sig|$ALGORITHM_VERSION|${analyzed.tempoBpm}|${analyzed.energy}|${analyzed.source}"
        saveRawCache(cacheKey, serialized)
        return analyzed
    }
}
