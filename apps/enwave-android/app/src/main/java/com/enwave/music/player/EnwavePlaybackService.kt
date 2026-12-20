package com.enwave.music.player

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.ServiceCompat
import androidx.media.session.MediaButtonReceiver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.enwave.music.EnwaveApplication
import com.enwave.music.data.LyricsParser
import com.enwave.music.data.MetadataSanitizer
import com.enwave.music.model.EqSettings
import com.enwave.music.model.LyricLine
import com.enwave.music.model.PlaybackSessionKind
import com.enwave.music.model.PlaybackState
import com.enwave.music.model.QueueEntry
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.RepeatMode
import com.enwave.music.model.SessionEndReason
import com.enwave.music.model.ShuffleMode
import com.enwave.music.model.SleepTimerOption
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

/**
 * 100% Native Kotlin Foreground Playback Service powered by Media3 ExoPlayer.
 * Owns the complete multi-track Queue, History stack, Background Smart Auto-Play Engine,
 * Karaoke Lyrics Engine, Hardware 10-band Equalizer, Sleep Timer, and Vivo Origin Island.
 *
 * Works seamlessly with screen locked, in other apps, and even if MainActivity is destroyed.
 */
@OptIn(UnstableApi::class)
class EnwavePlaybackService : Service() {

    companion object {
        private const val TAG = "ENWaveExoService"
        const val ACTION_START_SERVICE = "com.enwave.music.ACTION_START_SERVICE"
        const val ACTION_PLAY_PAUSE = "com.enwave.music.ACTION_PLAY_PAUSE"
        const val ACTION_NEXT = "com.enwave.music.ACTION_NEXT"
        const val ACTION_PREV = "com.enwave.music.ACTION_PREV"
        const val ACTION_STOP = "com.enwave.music.ACTION_STOP"

        private const val PAUSED_KEEPALIVE_MS = 5 * 60 * 1000L
    }

    private val app get() = EnwaveApplication.instance
    private val db get() = app.database
    private val api get() = app.api
    private val controller get() = app.playbackController

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var exoPlayer: ExoPlayer
    private var secondaryCrossfadePlayer: ExoPlayer? = null
    private var preparingHandoffId: String? = null
    private var handoffProbe: ExoPlayer? = null
    private var lastHandoffMessage: String? = null
    private var lastRemoteQueueIds: List<String>? = null
    private lateinit var notifHelper: OriginIslandNotificationHelper
    private var legacyMediaSession: MediaSessionCompat? = null
    private var hardwareEq: Equalizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var hardwareEqBandHz: List<Int> = emptyList()
    private var audioManager: AudioManager? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var activeOutputProfile: AudioOutputProfile = AudioOutputProfile("default", "Speaker Perangkat", null, false)
    private var crossfadeSec: Int = 0
    private val crossfadeEnabled: Boolean get() = crossfadeSec > 0
    private var volumeNormalizationEnabled: Boolean = false
    private var currentNormalizationDecision: NormalizationDecision =
        AudioProcessingLogic.computeNormalizationGain(false, null, null, null, null)
    private var currentLocalMetadata: LocalAudioMetadata? = null
    private var currentActualStreamFormatLabel: String? = null
    private var playbackQuality: String? = null
    private var crossfadeRunnable: Runnable? = null
    private var activeCrossfadeTargetIndex: Int = -1
    private var isApplyingRemoteState: Boolean = false

    private val queueEngine = QueueEngine()
    private val prefetchBudget = PrefetchBudgetController()
    private var audioPrefetchJob: Job? = null
    private val persistenceCoordinator = SessionPersistenceCoordinator()
    private var restoredRequiresFallbackOnPlay: Boolean = false
    private var lastClearedUpcomingSnapshot: List<QueueEntry> = emptyList()

    private val currentIndex: Int get() = queueEngine.currentIndex
    private val shuffleEnabled: Boolean get() = queueEngine.shuffleEnabled
    private val shuffleMode: ShuffleMode get() = queueEngine.shuffleMode
    private val repeatMode: RepeatMode get() = queueEngine.repeatMode
    private val autoPlayEnabled: Boolean get() = queueEngine.autoPlayEnabled
    private val sleepTimerOption: SleepTimerOption get() = queueEngine.sleepTimerOption

    private var isFetchingAutoPlay: Boolean = false
    private var pendingAutoPlayImmediately: Boolean = false
    private var consecutiveDeadTrackSkips: Int = 0
    private val sessionTracker = ListeningSessionTracker()
    private var currentEq: EqSettings = EqSettings()

    private var lyricLines: List<LyricLine> = emptyList()
    private var plainLyrics: String? = null
    private var lyricsLoading: Boolean = false
    private var lyricOffsetMs: Long = 0L
    private var activeLyricIndex: Int = -1
    private var activeWordIndex: Int = -1
    private var lyricsJob: Job? = null
    private var autoPlayJob: Job? = null
    private var artworkJob: Job? = null

    private var currentArtUrl: String = ""
    private var rawArtBitmap: Bitmap? = null
    private var circularArtPlaying: Bitmap? = null
    private var circularArtPaused: Bitmap? = null

    private var sleepEndElapsedMs: Long = 0L
    private var waveFrame: Int = 0
    private var lastIslandPostElapsedMs: Long = 0L
    private var lastNotifLyricIndex: Int = -2
    private var hasStartedForeground: Boolean = false
    private var retryCountForCurrentTrack: Int = 0
    private val triedStreamUrlsForCurrentTrack = mutableSetOf<String>()
    private val triedTrackIdsForCurrentTrack = mutableSetOf<String>()
    private var currentErrorMessage: String? = null
    private var activeTrackId: String = ""

    private val pausedDismissRunnable = Runnable {
        if (!exoPlayer.isPlaying) {
            try {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                hasStartedForeground = false
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(OriginIslandNotificationHelper.NOTIFICATION_ID)
            } catch (_: Throwable) {}
        }
    }

    private val clearErrorRunnable = Runnable {
        if (currentErrorMessage != null) {
            currentErrorMessage = null
            publishSnapshot()
        }
    }

    private fun showTransientError(msg: String) {
        currentErrorMessage = msg
        mainHandler.removeCallbacks(clearErrorRunnable)
        mainHandler.postDelayed(clearErrorRunnable, 3500L)
        publishSnapshot()
    }

    private val sleepTimerTicker = object : Runnable {
        override fun run() {
            if (sleepTimerOption == SleepTimerOption.OFF || sleepTimerOption == SleepTimerOption.END_OF_TRACK) {
                return
            }
            val remainingMs = sleepEndElapsedMs - SystemClock.elapsedRealtime()
            if (remainingMs <= 0L) {
                queueEngine.setSleepTimerOption(SleepTimerOption.OFF)
                sleepEndElapsedMs = 0L
                fadeOutAndPause()
                publishSnapshot()
                return
            }
            publishSnapshot()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            val nowElapsed = SystemClock.elapsedRealtime()
            val playing = exoPlayer.isPlaying
            val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
            val hasLyrics = lyricLines.isNotEmpty()
            val cadenceMs = if (hasLyrics) 350L else 1000L

            if (hasLyrics) {
                val (lineIdx, wordIdx) = LyricsParser.findActiveLyricAndWord(lyricLines, pos, lyricOffsetMs)
                activeLyricIndex = lineIdx
                activeWordIndex = wordIdx
            }

            publishSnapshot()

            // A2: Periodic session persistence capped at max once per 10 seconds while playing
            if (playing) {
                persistSession(SessionSaveTrigger.PERIODIC)
                maybeStartDualSourceCrossfade(pos)
            }

            // Throttle SystemUI notification updates to avoid Main Thread Binder IPC jank
            val notifIntervalMs = if (hasLyrics && activeLyricIndex != lastNotifLyricIndex) 1200L else 2500L
            if (playing && nowElapsed - lastIslandPostElapsedMs >= notifIntervalMs) {
                lastIslandPostElapsedMs = nowElapsed
                lastNotifLyricIndex = activeLyricIndex
                waveFrame = (waveFrame + 1) % 4
                postNotification(promoteForeground = false)
            }

            if (playing || exoPlayer.playbackState == Player.STATE_BUFFERING) {
                mainHandler.postDelayed(this, cadenceMs)
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            Log.i(TAG, "onMediaItemTransition idx=${exoPlayer.currentMediaItemIndex} reason=$reason")
            val newIdx = exoPlayer.currentMediaItemIndex
            if ((reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) &&
                sleepTimerOption == SleepTimerOption.END_OF_TRACK
            ) {
                queueEngine.setSleepTimerOption(SleepTimerOption.OFF)
                exoPlayer.pause()
                onTrackActivated(newIdx, pushPreviousToHistory = true, allowAutoPlayPrefetch = false)
                return
            }
            onTrackActivated(newIdx, pushPreviousToHistory = true)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            Log.i(TAG, "onIsPlayingChanged isPlaying=$isPlaying idx=$currentIndex")
            sessionTracker.onPlayingChanged(isPlaying, SystemClock.elapsedRealtime())
            mainHandler.removeCallbacks(pausedDismissRunnable)
            mainHandler.removeCallbacks(progressTicker)
            if (isPlaying) {
                retryCountForCurrentTrack = 0
                triedStreamUrlsForCurrentTrack.clear()
                triedTrackIdsForCurrentTrack.clear()
                currentErrorMessage = null
                mainHandler.postDelayed(progressTicker, 250L)
            } else {
                // Safe B2 crossfade cancellation on pause or audio focus loss
                cancelCrossfadeRamp()
                mainHandler.postDelayed(pausedDismissRunnable, PAUSED_KEEPALIVE_MS)
                persistSession(SessionSaveTrigger.PAUSE)
            }
            updateLegacyMediaSession()
            postNotification(promoteForeground = isPlaying)
            publishSnapshot()
            if (!isApplyingRemoteState && (isPlaying || !exoPlayer.playWhenReady) &&
                app.desktopSync.syncState.value.activeOutputDeviceId == db.getOrCreateDeviceId()) {
                app.desktopSync.sendTogglePlay(isPlaying, exoPlayer.currentPosition.coerceAtLeast(0L))
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    sessionTracker.onBufferingChanged(true, SystemClock.elapsedRealtime())
                    publishSnapshot()
                    mainHandler.removeCallbacks(progressTicker)
                    mainHandler.postDelayed(progressTicker, 350L)
                }
                Player.STATE_READY -> {
                    sessionTracker.onBufferingChanged(false, SystemClock.elapsedRealtime())
                    val dur = exoPlayer.duration
                    if (dur > 0L) sessionTracker.updateDuration(dur)
                    refreshActualStreamFormatFromPlayer()
                    retryCountForCurrentTrack = 0
                    triedStreamUrlsForCurrentTrack.clear()
                    triedTrackIdsForCurrentTrack.clear()
                    consecutiveDeadTrackSkips = 0
                    mainHandler.removeCallbacks(clearErrorRunnable)
                    currentErrorMessage = null
                    updateLegacyMediaSession()
                    postNotification(promoteForeground = exoPlayer.isPlaying)
                    publishSnapshot()
                }
                Player.STATE_ENDED -> {
                    Log.i(TAG, "STATE_ENDED idx=$currentIndex total=${queueEngine.entries.size} autoPlay=$autoPlayEnabled")
                    finalizeActiveSession(SessionEndReason.COMPLETED)
                    val cur = queueEngine.currentTrack
                    if (sleepTimerOption == SleepTimerOption.END_OF_TRACK) {
                        queueEngine.setSleepTimerOption(SleepTimerOption.OFF)
                        persistSession(SessionSaveTrigger.COMPLETED, completed = true)
                        publishSnapshot()
                        postNotification(promoteForeground = false)
                    } else if (queueEngine.canAppendAutoPlay() && cur != null) {
                        fetchAndAppendAutoPlay(cur, autoPlayImmediately = true)
                    } else {
                        persistSession(SessionSaveTrigger.COMPLETED, completed = true)
                        publishSnapshot()
                        postNotification(promoteForeground = false)
                    }
                }
                Player.STATE_IDLE -> {
                    publishSnapshot()
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            cancelCrossfadeRamp()
            Log.e(TAG, "ExoPlayer error code=${error.errorCodeName} msg=${error.message}", error)
            val curIdx = currentIndex
            val cur = queueEngine.entries.getOrNull(curIdx)?.track
            if (cur == null) {
                exoPlayer.pause()
                publishSnapshot()
                return
            }

            val resumePos = if (cur.isLive) 0L else exoPlayer.currentPosition.coerceAtLeast(0L)
            if (cur.streamUrl.isNotBlank()) triedStreamUrlsForCurrentTrack.add(cur.streamUrl)
            triedTrackIdsForCurrentTrack.add(cur.id)

            if (cur.source == TrackSource.OFFLINE) {
                app.downloadManager.evictBrokenOfflineTrack(cur.id)
            }

            val online = isDeviceNetworkConnected()
            if (retryCountForCurrentTrack < AudioFallbackPlanner.MAX_FALLBACK_ATTEMPTS) {
                val attemptsSnapshot = retryCountForCurrentTrack
                val triedUrlsSnap = triedStreamUrlsForCurrentTrack.toSet()
                val triedIdsSnap = triedTrackIdsForCurrentTrack.toSet()
                retryCountForCurrentTrack++

                serviceScope.launch {
                    val taste = withContext(Dispatchers.IO) {
                        try { db.loadTasteProfile() } catch (_: Throwable) { null }
                    }
                    val blockedIds = taste?.explicitlyBlockedTrackIds ?: emptySet()
                    val blockedWorks = taste?.explicitlyBlockedWorkKeys ?: emptySet()

                    val candidates = mutableListOf<TrackItem>()
                    if (online) {
                        if (cur.source == TrackSource.AUDIUS) {
                            withContext(Dispatchers.IO) { api.refreshAudiusStreamUrl(cur) }?.let { candidates.add(it) }
                        }
                        if (candidates.isEmpty()) {
                            val altQuery = "${cur.title} ${cur.artist}".trim()
                            val found = withContext(Dispatchers.IO) {
                                try {
                                    api.searchAll(altQuery, db.loadSettings().preferredQuality)
                                } catch (_: Throwable) {
                                    emptyList()
                                }
                            }
                            candidates.addAll(found)
                        }
                    }

                    val decision = AudioFallbackPlanner.selectNextFallback(
                        failedTrack = cur,
                        resumePositionMs = resumePos,
                        attemptCountSoFar = attemptsSnapshot,
                        triedUrls = triedUrlsSnap,
                        triedTrackIds = triedIdsSnap,
                        blockedTrackIds = blockedIds,
                        blockedWorkKeys = blockedWorks,
                        candidates = candidates,
                        isOnline = online
                    )

                    postToMain {
                        if (curIdx !in queueEngine.entries.indices || queueEngine.entries[curIdx].track.id != cur.id) {
                            return@postToMain
                        }
                        when (decision) {
                            is FallbackDecision.TryCandidate -> {
                                triedStreamUrlsForCurrentTrack.add(decision.track.streamUrl)
                                triedTrackIdsForCurrentTrack.add(decision.track.id)
                                queueEngine.replaceTrackAt(curIdx, decision.track)
                                exoPlayer.replaceMediaItem(curIdx, buildMediaItemFromResolved(decision.track))
                                try {
                                    exoPlayer.seekTo(curIdx, decision.preservePositionMs)
                                    exoPlayer.prepare()
                                    exoPlayer.play()
                                } catch (_: Throwable) {}
                            }
                            is FallbackDecision.Exhausted -> {
                                if (cur.source == TrackSource.OFFLINE) {
                                    showTransientError("File offline tidak ditemukan. ${decision.message}")
                                    exoPlayer.pause()
                                    postNotification(promoteForeground = false)
                                    publishSnapshot()
                                } else {
                                    handleExhaustedTrackFailure(cur, decision.message, online)
                                }
                            }
                        }
                    }
                }
                return
            }

            handleExhaustedTrackFailure(
                cur,
                if (!online) "Sedang offline. Ketuk Coba lagi saat jaringan kembali."
                else "Stream tidak tersedia, lanjut lagu berikutnya",
                online
            )
        }

        override fun onTracksChanged(tracks: Tracks) {
            refreshActualStreamFormatFromPlayer()
            publishSnapshot()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            attachHardwareEqualizer(audioSessionId)
        }
    }

    // Capture only the size of the complete recording, never the size of a range or HLS segment.
    private val sourceSizes = object : android.util.LruCache<String, Long>(6) {}
    private val audioClient by lazy {
        api.okHttpClient.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val response = chain.proceed(request)
            val mime = response.header("Content-Type").orEmpty().lowercase()
            if (mime.startsWith("audio/") && !mime.contains("mpegurl")) {
                val bytes = AudioProcessingLogic.sourceBytes(response.code,
                    response.header("Content-Range"), response.header("Content-Length"))
                if (bytes != null) sourceSizes.put(request.url.toString(), bytes)
            }
            response
        }.build()
    }

    private fun buildConfiguredExoPlayer(handleAudioFocus: Boolean): ExoPlayer {
        val okHttpSourceFactory = OkHttpDataSource.Factory(audioClient)
            .setUserAgent("ENWave/4.0 (Android Native Audio)")
        val dataSourceFactory = DefaultDataSource.Factory(this, okHttpSourceFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 60_000,
                /* bufferForPlaybackMs = */ 1_500,
                /* bufferForPlaybackAfterRebufferMs = */ 3_000
            )
            .build()
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        return ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, handleAudioFocus)
            .setHandleAudioBecomingNoisy(handleAudioFocus)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }

    private fun detectActiveOutputProfile(): AudioOutputProfile {
        val am = audioManager ?: return AudioOutputProfile("default", "Speaker Perangkat", null, false)
        val outSr = try {
            am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
        } catch (_: Throwable) {
            null
        }
        val outputs = try {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        } catch (_: Throwable) {
            emptyList()
        }
        val bt = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }
        if (bt != null) {
            val rawName = bt.productName?.toString()?.trim().orEmpty().ifBlank { "Bluetooth" }
            val stableAddr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                bt.address?.trim().orEmpty()
            } else ""
            val keyBase = (stableAddr.ifBlank { rawName }).lowercase().replace(Regex("[^a-z0-9]+"), "_")
            return AudioOutputProfile(
                routeKey = "bt_$keyBase",
                displayLabel = "Bluetooth · $rawName",
                outputSampleRateHz = outSr,
                hasStableIdentity = keyBase.isNotBlank()
            )
        }
        val wired = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE
        }
        if (wired != null) {
            val rawName = wired.productName?.toString()?.trim().orEmpty()
            val label = if (rawName.isNotBlank()) "Headset · $rawName" else "Headset Kabel"
            val keyBase = rawName.lowercase().replace(Regex("[^a-z0-9]+"), "_").ifBlank { "wired" }
            return AudioOutputProfile(
                routeKey = "wired_$keyBase",
                displayLabel = label,
                outputSampleRateHz = outSr,
                hasStableIdentity = true
            )
        }
        return AudioOutputProfile(
            routeKey = "speaker_internal",
            displayLabel = "Speaker Perangkat",
            outputSampleRateHz = outSr,
            hasStableIdentity = true
        )
    }

    private fun onAudioOutputRouteChanged() {
        val nextProfile = detectActiveOutputProfile()
        if (nextProfile == activeOutputProfile) return
        activeOutputProfile = nextProfile
        serviceScope.launch(Dispatchers.IO) {
            val loadedEq = db.loadEqSettingsForOutput(nextProfile.routeKey)
            postToMain {
                currentEq = loadedEq
                applyEqBandsToHardware(loadedEq.bandsDb)
                publishSnapshot()
            }
        }
    }

    private fun refreshActualStreamFormatFromPlayer() {
        val track = queueEngine.currentTrack ?: return
        if (exoPlayer.currentMediaItem?.mediaId != track.id || activeTrackId != track.id) return
        val fmt = exoPlayer.audioFormat
        val local = currentLocalMetadata
        val measuredCodec = local?.codec ?: AudioProcessingLogic.codecFromMime(fmt?.sampleMimeType)
        val codec = measuredCodec ?: track.verifiedCodec
        val bitrateKbps = local?.bitrateKbps?.takeIf { it > 0 }
            ?: fmt?.averageBitrate?.takeIf { it >= 1000 }?.div(1000)
            ?: track.verifiedBitrateKbps?.takeIf { measuredCodec == null || measuredCodec.equals(track.verifiedCodec, true) }
        val size = if (track.isLive) null else sourceSizes.get(track.streamUrl)
        playbackQuality = AudioProcessingLogic.playbackQuality(codec, bitrateKbps, size, exoPlayer.duration)
        val sampleRateHz = local?.sampleRateHz ?: fmt?.sampleRate?.takeIf { it > 0 }
        val bitDepth = local?.bitDepth
        currentActualStreamFormatLabel = AudioProcessingLogic.formatActualStreamSpecs(
            codec = codec,
            bitrateKbps = bitrateKbps,
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth
        )
    }

    private fun refreshNormalizationForCurrentTrack() {
        val meta = currentLocalMetadata
        val decision = AudioProcessingLogic.computeNormalizationGain(
            enabled = volumeNormalizationEnabled,
            replayGainDb = meta?.replayGainTrackDb,
            replayGainPeak = meta?.replayGainTrackPeak,
            measuredRmsDbfs = meta?.measuredRmsDbfs,
            measuredPeakLinear = meta?.measuredPeakLinear
        )
        currentNormalizationDecision = decision
        if (secondaryCrossfadePlayer == null) {
            exoPlayer.volume = decision.appliedLinearGain
        }
        try {
            loudnessEnhancer?.setTargetGain(decision.boostMillibels)
            loudnessEnhancer?.enabled = decision.boostMillibels > 0
        } catch (_: Throwable) {}
    }

    override fun onCreate() {
        super.onCreate()
        notifHelper = OriginIslandNotificationHelper(this).apply { ensureChannels() }
        val fallback = notifHelper.getOrCreateFallbackArtwork()
        circularArtPlaying = notifHelper.createCircularArtworkBitmap(fallback, 76, Color.parseColor("#FFFFFF"))
        circularArtPaused = notifHelper.createCircularArtworkBitmap(fallback, 76, Color.parseColor("#F59E0B"))

        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        activeOutputProfile = detectActiveOutputProfile()
        audioDeviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                postToMain { onAudioOutputRouteChanged() }
            }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                postToMain { onAudioOutputRouteChanged() }
            }
        }
        try {
            audioManager?.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
        } catch (_: Throwable) {}

        val settings = db.loadSettings()
        queueEngine.setAutoPlayEnabled(settings.autoPlayEnabled)
        queueEngine.setRecommendationMode(settings.recommendationMode)
        crossfadeSec = settings.crossfadeSec
        volumeNormalizationEnabled = settings.volumeNormalizationEnabled
        currentEq = db.loadEqSettingsForOutput(activeOutputProfile.routeKey)

        exoPlayer = buildConfiguredExoPlayer(handleAudioFocus = true).apply {
            addListener(playerListener)
        }

        attachHardwareEqualizer(exoPlayer.audioSessionId)
        refreshNormalizationForCurrentTrack()

        // Legacy MediaSessionCompat ONLY active on Android < 16 (SDK < 36)
        // On Android 16 (SDK 36 / Vivo OriginOS 6), an active MediaSession creates a duplicate
        // Media Carousel card in Notification Center above our Promoted Ongoing Origin Island card!
        legacyMediaSession = MediaSessionCompat(this, "ENWaveNativeSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = setPlaying(true)
                override fun onPause() = setPlaying(false)
                override fun onSkipToNext() = skipToNext()
                override fun onSkipToPrevious() = skipToPrevious()
                override fun onSeekTo(pos: Long) = seekTo(pos)
                override fun onStop() = stopPlaybackAndService()
            })
            isActive = Build.VERSION.SDK_INT < 36
        }

        // Listen for Desktop LAN Handoff (preserves recording identity, position, pause state, manual queue & modes)
        app.desktopSync.onRemoteStateReceived = onRemote@{ snap ->
            val myId = db.getOrCreateDeviceId()
            val pending = snap.pendingHandoff
            postToMain {
                if (pending == null || pending.targetDeviceId != myId) clearHandoffProbe()
                else if (preparingHandoffId != pending.handoffId) {
                    prepareHandoff(pending.handoffId, pending.positionMs, snap.currentTrack, myId)
                }
                if (lastHandoffMessage != snap.handoffStatusMessage) {
                    lastHandoffMessage = snap.handoffStatusMessage
                    snap.handoffStatusMessage?.let { showTransientError(it) }
                }
            }
            if (pending != null) return@onRemote
            if (snap.activeOutputDeviceId == myId && snap.currentTrack != null) {
                postToMain {
                    isApplyingRemoteState = true
                    try {
                        val resolvedTrack = resolveRemoteTrack(snap.currentTrack)
                        val remoteIds = snap.manualQueueEntries.map { it.queueEntryId }
                        val syncQueue = lastRemoteQueueIds != remoteIds || queueEngine.currentTrack?.id != resolvedTrack.id
                        lastRemoteQueueIds = remoteIds
                        val resolvedManual = if (syncQueue) snap.manualQueueEntries.map {
                            it.copy(track = resolveRemoteTrack(it.track))
                        } else queueEngine.upcomingEntries.filter { it.origin == QueueOrigin.MANUAL }
                        queueEngine.setRepeatMode(RepeatMode.fromWire(snap.repeatMode))
                        queueEngine.setRecommendationMode(RecommendationMode.fromWire(snap.recommendationMode))
                        val targetShuffle = ShuffleMode.fromWire(snap.shuffleMode)
                        if (targetShuffle != ShuffleMode.FLOW || queueEngine.flowAvailable) {
                            queueEngine.setShuffleMode(targetShuffle)
                        }
                        val trackChanged = syncQueue && queueEngine.applyRemoteHandoff(
                            resolvedTrack, resolvedManual, PlaybackSessionKind.fromWire(snap.sessionKind), snap.sessionSeedLabel
                        )
                        if (trackChanged || exoPlayer.currentMediaItem?.mediaId != resolvedTrack.id) {
                            commitFullQueueToExoPlayer(snap.positionMs, playImmediately = snap.isPlaying)
                        } else {
                            if (syncQueue) {
                                val upcoming = queueEngine.upcomingEntries
                                val removeStart = currentIndex + 1
                                if (removeStart < exoPlayer.mediaItemCount) {
                                    exoPlayer.removeMediaItems(removeStart, exoPlayer.mediaItemCount)
                                }
                                if (upcoming.isNotEmpty()) {
                                    exoPlayer.addMediaItems(upcoming.map { buildMediaItemFromResolved(it.track) })
                                }
                            }
                            if (!resolvedTrack.isLive &&
                                kotlin.math.abs(exoPlayer.currentPosition - snap.positionMs) > 1800L
                            ) {
                                exoPlayer.seekTo(snap.positionMs.coerceAtLeast(0L))
                            }
                            if (snap.isPlaying != exoPlayer.playWhenReady) {
                                if (snap.isPlaying) exoPlayer.play() else exoPlayer.pause()
                            }
                            publishSnapshot()
                        }
                    } finally {
                        isApplyingRemoteState = false
                    }
                }
            } else if (snap.activeOutputDeviceId != null && snap.activeOutputDeviceId != myId) {
                postToMain {
                    isApplyingRemoteState = true
                    try {
                        lastRemoteQueueIds = null
                        finalizeActiveSession(SessionEndReason.STOPPED)
                        cancelAutoPlayFetch()
                        cancelCrossfadeRamp()
                        queueEngine.bumpGeneration()
                        if (exoPlayer.playWhenReady) exoPlayer.pause()
                    } finally {
                        isApplyingRemoteState = false
                    }
                }
            }
        }

        restoreSavedSessionInPausedState()
        controller.attachService(this)
        publishSnapshot()
        Log.i(TAG, "EnwavePlaybackService created (Pure Media3 ExoPlayer + Vivo SDK36 single-card)")
    }

    private fun checkOfflineStreamExists(streamUrl: String): Boolean {
        return try {
            when {
                streamUrl.startsWith("file://") -> {
                    val path = Uri.parse(streamUrl).path ?: return false
                    File(path).exists()
                }
                streamUrl.startsWith("/") -> File(streamUrl).exists()
                streamUrl.startsWith("content://") -> {
                    contentResolver.openFileDescriptor(Uri.parse(streamUrl), "r")?.use { true } ?: false
                }
                else -> true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun resolveFallbackForMissingOffline(track: TrackItem): TrackItem? {
        val fallbackUrl = track.downloadUrl?.takeIf { it.startsWith("http") } ?: return null
        val fallbackSource = when {
            track.id.startsWith("archive:") -> TrackSource.ARCHIVE_FLAC
            track.id.startsWith("radio:") -> TrackSource.RADIO_FLAC
            else -> TrackSource.AUDIUS
        }
        return track.copy(source = fallbackSource, streamUrl = fallbackUrl)
    }

    private fun restoreSavedSessionInPausedState() {
        val saved = try { db.loadPlaybackSession() } catch (_: Throwable) { null } ?: return
        val plan = SessionPersistenceCoordinator.prepareRestore(
            saved = saved,
            offlineFileExists = ::checkOfflineStreamExists,
            fallbackResolver = ::resolveFallbackForMissingOffline
        ) ?: return

        queueEngine.restoreSession(plan)
        exoPlayer.repeatMode = when (plan.repeatMode) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        }
        val mediaItems = plan.entries.map { buildMediaItemFromResolved(it.track) }
        exoPlayer.setMediaItems(mediaItems, plan.currentIndex, plan.positionMs.coerceAtLeast(0L))
        exoPlayer.playWhenReady = false
        exoPlayer.prepare()
        exoPlayer.pause()

        val active = plan.activeTrack
        activeTrackId = active.id
        playbackQuality = AudioProcessingLogic.playbackQuality(active.verifiedCodec, active.verifiedBitrateKbps)
        refreshActualStreamFormatFromPlayer()
        restoredRequiresFallbackOnPlay = plan.requiresFallbackOnPlay
        if (plan.warningMessage != null) {
            currentErrorMessage = plan.warningMessage
        }
        // Start tracker in paused state WITHOUT recording duplicate play_history or listening_session
        sessionTracker.startSession(
            track = active,
            origin = plan.entries[plan.currentIndex].origin,
            durationMs = plan.durationMs,
            nowMonotonicMs = SystemClock.elapsedRealtime(),
            initiallyPlaying = false,
            initiallyBuffering = false
        )
        fetchLyricsForTrack(active)
        loadArtworkForTrack(active)
    }

    private fun buildCurrentSavedSession(completed: Boolean = false): SavedPlaybackSession? {
        val entries = queueEngine.entries
        val cur = queueEngine.currentTrack ?: return null
        if (entries.isEmpty() || currentIndex !in entries.indices) return null
        val dur = exoPlayer.duration.takeIf { it > 0L } ?: cur.durationMs ?: 0L
        val pos = if (cur.isLive) 0L else exoPlayer.currentPosition.coerceAtLeast(0L)
        val wk = cur.workKey?.takeIf { it.isNotBlank() }
            ?: MetadataSanitizer.computeWorkKey(cur.title, cur.artist).takeIf { it.isNotBlank() }
        return SavedPlaybackSession(
            currentTrackId = cur.id,
            currentWorkKey = wk,
            currentSource = cur.source,
            positionMs = pos,
            durationMs = dur,
            currentIndex = currentIndex,
            entries = entries,
            shuffleMode = shuffleMode.wireValue,
            repeatMode = repeatMode,
            recommendationMode = queueEngine.recommendationMode,
            autoPlayEnabled = autoPlayEnabled,
            sessionKind = queueEngine.sessionKind.wireValue,
            sessionSeedLabel = queueEngine.sessionSeedLabel,
            completed = completed,
            updatedAtEpochMs = System.currentTimeMillis()
        )
    }

    private fun persistSession(
        trigger: SessionSaveTrigger,
        completed: Boolean = false,
        synchronous: Boolean = false
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!persistenceCoordinator.shouldPersist(trigger, exoPlayer.isPlaying, nowElapsed)) {
            return
        }
        val snapshot = buildCurrentSavedSession(completed = completed) ?: return
        persistenceCoordinator.recordPersisted(nowElapsed)
        if (synchronous) {
            try { db.savePlaybackSession(snapshot) } catch (_: Throwable) {}
        } else {
            serviceScope.launch(Dispatchers.IO) {
                try { db.savePlaybackSession(snapshot) } catch (_: Throwable) {}
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON) {
            legacyMediaSession?.let { MediaButtonReceiver.handleIntent(it, intent) }
            return START_STICKY
        }

        when (intent?.action) {
            ACTION_START_SERVICE -> {
                // Ensure foreground contract is fulfilled promptly if started via startForegroundService
                if (!hasStartedForeground) {
                    postNotification(promoteForeground = true)
                }
            }
            ACTION_PLAY_PAUSE -> togglePlayPause()
            ACTION_NEXT -> skipToNext()
            ACTION_PREV -> skipToPrevious()
            ACTION_STOP -> stopPlaybackAndService()
        }
        return START_STICKY
    }

    internal fun postToMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block()
        else mainHandler.post(block)
    }

    private fun isDeviceNetworkConnected(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Throwable) {
            true
        }
    }

    private fun handleExhaustedTrackFailure(cur: TrackItem, message: String, isOnline: Boolean) {
        retryCountForCurrentTrack = 0
        triedStreamUrlsForCurrentTrack.clear()
        triedTrackIdsForCurrentTrack.clear()
        finalizeActiveSession(SessionEndReason.FAILED)
        if (cur.source != TrackSource.OFFLINE && isOnline) {
            val deadId = cur.id
            val src = cur.source.wireValue
            serviceScope.launch(Dispatchers.IO) { db.recordSourceFailure(deadId, src) }
        }
        if (!isOnline) {
            exoPlayer.pause()
            showTransientError(message)
            postNotification(promoteForeground = false)
            publishSnapshot()
            return
        }
        consecutiveDeadTrackSkips++
        if (consecutiveDeadTrackSkips > 4) {
            consecutiveDeadTrackSkips = 0
            exoPlayer.pause()
            showTransientError("Beberapa stream tidak tersedia. Coba pilih lagu lain atau cek koneksi.")
            postNotification(promoteForeground = false)
            publishSnapshot()
            return
        }
        showTransientError(message)
        if (exoPlayer.hasNextMediaItem()) {
            exoPlayer.seekToNextMediaItem()
            exoPlayer.prepare()
            exoPlayer.play()
        } else if (queueEngine.canAppendAutoPlay()) {
            fetchAndAppendAutoPlay(cur, autoPlayImmediately = true)
        } else {
            exoPlayer.pause()
            postNotification(promoteForeground = false)
            publishSnapshot()
        }
    }

    fun retryCurrentTrack() {
        val idx = currentIndex
        val cur = queueEngine.entries.getOrNull(idx)?.track ?: return
        val resumePos = if (cur.isLive) 0L else exoPlayer.currentPosition.coerceAtLeast(0L)
        retryCountForCurrentTrack = 0
        triedStreamUrlsForCurrentTrack.clear()
        triedTrackIdsForCurrentTrack.clear()
        currentErrorMessage = null
        val resolved = resolveTrackForPlayback(cur)
        queueEngine.replaceTrackAt(idx, resolved)
        exoPlayer.replaceMediaItem(idx, buildMediaItemFromResolved(resolved))
        exoPlayer.seekTo(idx, resumePos)
        exoPlayer.prepare()
        exoPlayer.play()
        publishSnapshot()
    }

    // --- Core Playback Controls ---

    private fun resolveRemoteTrack(track: TrackItem): TrackItem {
        val local = resolveTrackForPlayback(track)
        if (local.streamUrl.startsWith("file:") || local.streamUrl.startsWith("content:")) return local
        val url = local.streamUrl.ifBlank { local.downloadUrl.orEmpty() }
        return local.copy(streamUrl = app.desktopSync.resolveDesktopUrl(url))
    }

    private fun clearHandoffProbe() {
        preparingHandoffId = null
        handoffProbe?.release()
        handoffProbe = null
    }

    private fun prepareHandoff(id: String, position: Long, track: TrackItem?, myId: String) {
        clearHandoffProbe()
        preparingHandoffId = id
        fun finish(ready: Boolean) {
            if (preparingHandoffId != id || app.desktopSync.syncState.value.pendingHandoff?.handoffId != id) return
            handoffProbe?.release()
            handoffProbe = null
            if (ready) app.desktopSync.sendCommitHandoff(id, myId, position)
            else app.desktopSync.sendAbortHandoff(id, "Audio belum dapat dibuka di ponsel")
        }
        if (track == null) return finish(false)
        try {
            val target = resolveRemoteTrack(track)
            if (target.streamUrl.isBlank()) return finish(false)
            val probe = buildConfiguredExoPlayer(handleAudioFocus = false)
            handoffProbe = probe
            probe.playWhenReady = false
            probe.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY && handoffProbe === probe) finish(true)
                }
                override fun onPlayerError(error: PlaybackException) {
                    if (handoffProbe === probe) finish(false)
                }
            })
            probe.setMediaItem(buildMediaItemFromResolved(target), if (target.isLive) C.TIME_UNSET else position)
            probe.prepare()
            mainHandler.postDelayed({ if (handoffProbe === probe) finish(false) }, 10000L)
        } catch (_: Exception) {
            finish(false)
        }
    }

    private fun resolveTrackForPlayback(track: TrackItem): TrackItem {
        val offline = app.downloadManager.getCachedOfflineTrack(track.id)
        if (offline != null) {
            val resolvedUri = if (offline.localFilePath.startsWith("content://")) {
                offline.localFilePath
            } else {
                Uri.fromFile(File(offline.localFilePath)).toString()
            }
            return offline.track.copy(
                streamUrl = resolvedUri,
                source = TrackSource.OFFLINE
            )
        }
        return track
    }

    private fun buildMediaItemFromResolved(resolved: TrackItem): MediaItem {
        val md = MediaMetadata.Builder()
            .setTitle(resolved.title)
            .setArtist(resolved.artist)
            .setAlbumTitle(resolved.album)
            .build()
        return MediaItem.Builder()
            .setMediaId(resolved.id)
            .setUri(resolved.streamUrl)
            .setMediaMetadata(md)
            .build()
    }

    private fun buildMediaItem(track: TrackItem): MediaItem {
        return buildMediaItemFromResolved(resolveTrackForPlayback(track))
    }

    private fun cancelAutoPlayFetch() {
        autoPlayJob?.cancel()
        autoPlayJob = null
        isFetchingAutoPlay = false
        pendingAutoPlayImmediately = false
        prefetchBudget.cancelActive {
            audioPrefetchJob?.cancel()
            audioPrefetchJob = null
        }
    }

    /**
     * B3: Bounded next-track audio warmup separated from recommendation metadata fetches.
     * Prepares at most 1 next track only when network/quality policy permits and cancels immediately on queue change.
     */
    private fun reconcileNextAudioPrefetch() {
        val quality = try { db.loadSettings().preferredQuality } catch (_: Throwable) { com.enwave.music.model.AudioQuality.MAX }
        val policy = AudioPrefetchPolicy(
            quality = quality,
            isMeteredOrConstrained = false,
            isOffline = false,
            effectiveAutoPlayEnabled = queueEngine.effectiveAutoPlayEnabled
        )
        prefetchBudget.reconcile(
            queueGeneration = queueEngine.generation,
            upcomingEntries = queueEngine.upcomingEntries,
            policy = policy,
            onCancelCurrent = {
                audioPrefetchJob?.cancel()
                audioPrefetchJob = null
            },
            onStartPrefetch = { target ->
                val url = target.track.streamUrl
                if (url.startsWith("http")) {
                    val entryId = target.queueEntryId
                    audioPrefetchJob = serviceScope.launch(Dispatchers.IO) {
                        try {
                            val req = Request.Builder()
                                .url(url)
                                .header("Range", "bytes=0-65535")
                                .build()
                            api.okHttpClient.newCall(req).execute().use { /* warm connection & header only */ }
                            postToMain { prefetchBudget.markActiveCompleted(entryId) }
                        } catch (_: Throwable) {}
                    }
                }
            }
        )
    }

    private fun cancelCrossfadeRamp() {
        crossfadeRunnable?.let { mainHandler.removeCallbacks(it) }
        crossfadeRunnable = null
        activeCrossfadeTargetIndex = -1
        secondaryCrossfadePlayer?.let { sec ->
            try {
                sec.stop()
                sec.release()
            } catch (_: Throwable) {}
        }
        secondaryCrossfadePlayer = null
        if (::exoPlayer.isInitialized) {
            exoPlayer.volume = currentNormalizationDecision.appliedLinearGain
        }
    }

    private fun currentCrossfadePlan(): CrossfadeTransitionPlan {
        val cur = queueEngine.currentTrack
        val next = queueEngine.entries.getOrNull(currentIndex + 1)?.track
        val curDur = exoPlayer.duration.takeIf { it > 0L } ?: cur?.durationMs
        return AudioProcessingLogic.planCrossfade(
            requestedSec = crossfadeSec,
            currentDurationMs = curDur,
            nextDurationMs = next?.durationMs,
            isLive = cur?.isLive == true,
            nextIsLive = next?.isLive == true,
            sleepEndOfTrack = sleepTimerOption == SleepTimerOption.END_OF_TRACK,
            deviceHandoff = isApplyingRemoteState,
            dualSourceSupported = true
        )
    }

    /**
     * B2: True dual-ExoPlayer crossfade overlap (1..12s).
     * Starts secondary ExoPlayer (no competing audio focus) at remainingMs <= effectiveMs,
     * ramps outgoing down & incoming up simultaneously, then seamlessly promotes incoming
     * player to primary with strictly ONE queue transition and ZERO double-counted listening time.
     */
    private fun maybeStartDualSourceCrossfade(positionMs: Long) {
        if (crossfadeSec <= 0 || secondaryCrossfadePlayer != null) return
        if (!exoPlayer.isPlaying || isApplyingRemoteState) return
        if (repeatMode == RepeatMode.ONE) return
        val nextIdx = currentIndex + 1
        if (nextIdx !in queueEngine.entries.indices) return
        val curDur = exoPlayer.duration.takeIf { it > 0L } ?: return
        val plan = currentCrossfadePlan()
        if (plan.mode != CrossfadeMode.DUAL_SOURCE_CROSSFADE || plan.effectiveMs <= 0L) return

        val remainingMs = curDur - positionMs
        if (remainingMs > plan.effectiveMs || remainingMs < 250L) return

        val overlapMs = remainingMs.coerceAtMost(plan.effectiveMs).coerceAtLeast(250L)
        val remainingEntries = queueEngine.entries.subList(nextIdx, queueEngine.entries.size)
        if (remainingEntries.isEmpty()) return

        val incoming = try {
            buildConfiguredExoPlayer(handleAudioFocus = false).apply {
                setMediaItems(remainingEntries.map { buildMediaItemFromResolved(it.track) }, 0, 0L)
                volume = 0f
                repeatMode = exoPlayer.repeatMode
                prepare()
                play()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Dual-ExoPlayer crossfade init failed; falling back to gapless", t)
            return
        }

        secondaryCrossfadePlayer = incoming
        activeCrossfadeTargetIndex = nextIdx
        val outgoingGain = currentNormalizationDecision.appliedLinearGain
        val startElapsed = SystemClock.elapsedRealtime()

        val runnable = object : Runnable {
            override fun run() {
                val sec = secondaryCrossfadePlayer ?: return
                if (!exoPlayer.isPlaying || isApplyingRemoteState || sleepTimerOption == SleepTimerOption.END_OF_TRACK) {
                    cancelCrossfadeRamp()
                    return
                }
                val elapsed = SystemClock.elapsedRealtime() - startElapsed
                val frac = (elapsed.toFloat() / overlapMs.toFloat()).coerceIn(0f, 1f)
                exoPlayer.volume = ((1f - frac) * outgoingGain).coerceIn(0f, 1f)
                sec.volume = frac.coerceIn(0f, 1f)
                if (frac < 1f) {
                    mainHandler.postDelayed(this, 50L)
                } else {
                    promoteCrossfadePlayer(sec, nextIdx)
                }
            }
        }
        crossfadeRunnable = runnable
        mainHandler.post(runnable)
    }

    private fun promoteCrossfadePlayer(incoming: ExoPlayer, targetIdx: Int) {
        crossfadeRunnable?.let { mainHandler.removeCallbacks(it) }
        crossfadeRunnable = null
        secondaryCrossfadePlayer = null
        activeCrossfadeTargetIndex = -1

        val outgoing = exoPlayer
        outgoing.removeListener(playerListener)
        try {
            outgoing.stop()
            outgoing.release()
        } catch (_: Throwable) {}

        // Rebuild full prefix media items? Keep upcoming exact items starting at targetIdx, and mirror index cleanly
        exoPlayer = incoming
        exoPlayer.addListener(playerListener)
        attachHardwareEqualizer(exoPlayer.audioSessionId)

        // Commit strictly ONE transition in QueueEngine & ListeningSessionTracker (no overlap double-count!)
        onTrackActivated(targetIdx, pushPreviousToHistory = true)
        refreshActualStreamFormatFromPlayer()
        refreshNormalizationForCurrentTrack()
        publishSnapshot()
    }

    private fun commitFullQueueToExoPlayer(startPosMs: Long, playImmediately: Boolean = true) {
        finalizeActiveSession(SessionEndReason.REPLACED)
        cancelAutoPlayFetch()
        cancelCrossfadeRamp()
        consecutiveDeadTrackSkips = 0
        retryCountForCurrentTrack = 0
        triedStreamUrlsForCurrentTrack.clear()
        triedTrackIdsForCurrentTrack.clear()
        currentErrorMessage = null
        mainHandler.removeCallbacks(clearErrorRunnable)

        val entries = queueEngine.entries
        val startIdx = queueEngine.currentIndex.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
        val mediaItems = entries.map { buildMediaItemFromResolved(it.track) }
        exoPlayer.setMediaItems(mediaItems, startIdx, startPosMs.coerceAtLeast(0L))
        exoPlayer.volume = currentNormalizationDecision.appliedLinearGain
        exoPlayer.prepare()
        if (playImmediately) {
            exoPlayer.play()
        } else {
            exoPlayer.pause()
        }

        onTrackActivated(startIdx, pushPreviousToHistory = false)
        postNotification(promoteForeground = playImmediately)
    }

    fun playSingleTrack(track: TrackItem, startPosMs: Long = 0L) {
        val resolved = resolveTrackForPlayback(track)
        queueEngine.playSingleFromSearch(resolved)
        commitFullQueueToExoPlayer(startPosMs)
    }

    fun playSearchResults(tracks: List<TrackItem>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        val resolvedList = tracks.map { resolveTrackForPlayback(it) }
        if (queueEngine.playSearchResults(resolvedList, startIndex, shuffle).isEmpty()) return
        commitFullQueueToExoPlayer(0L)
    }

    fun playTrackList(
        tracks: List<TrackItem>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
        startPosMs: Long = 0L
    ) {
        if (tracks.isEmpty()) return
        val resolvedList = tracks.map { resolveTrackForPlayback(it) }
        if (queueEngine.playCollection(resolvedList, startIndex, shuffle).isEmpty()) return
        commitFullQueueToExoPlayer(startPosMs)
    }

    /**
     * Unified A4 algorithmic session starter for Mulai Wave, Radio Lagu, and Radio Artis.
     * - Preserves waiting MANUAL entries.
     * - For Radio Lagu on the currently active track: continues WITHOUT restarting from 0ms.
     * - Saves previousUpcomingSnapshot and invokes onCollectionReplaced if COLLECTION items were replaced
     *   so UI can explain and offer "Urungkan".
     * - For Wave: activates session-only continuation without altering global autoPlayEnabled setting.
     */
    fun startAlgorithmicSession(
        kind: PlaybackSessionKind,
        seedTrack: TrackItem,
        seedLabel: String? = null,
        seedArtistName: String? = null,
        initialTracks: List<TrackItem> = emptyList(),
        preserveCurrentIfSameTrack: Boolean = false,
        onCollectionReplaced: ((Int) -> Unit)? = null
    ) {
        if (seedTrack.isLive) {
            showTransientError("Radio rekomendasi hanya untuk rekaman musik, bukan siaran langsung.")
            return
        }
        val resolvedSeed = resolveTrackForPlayback(seedTrack)
        val initialPairs = initialTracks
            .filter { it.id != resolvedSeed.id && !it.isLive && it.source != TrackSource.ITUNES_PREVIEW }
            .take(5)
            .map { resolveTrackForPlayback(it) to (seedLabel ?: kind.displayLabel) }

        cancelAutoPlayFetch()
        val res = queueEngine.startAlgorithmicSession(
            kind = kind,
            seedTrack = resolvedSeed,
            seedLabel = seedLabel,
            seedArtistName = seedArtistName,
            initialBatch = initialPairs,
            preserveCurrentIfSameTrack = preserveCurrentIfSameTrack
        )
        if (res.replacedCollectionCount > 0) {
            lastClearedUpcomingSnapshot = res.previousUpcomingSnapshot
            onCollectionReplaced?.invoke(res.replacedCollectionCount)
        }

        if (res.keptCurrentTrackWithoutRestart) {
            // Radio Lagu on currently playing track: keep active media item & playback position intact!
            val removeStart = currentIndex + 1
            if (removeStart < exoPlayer.mediaItemCount) {
                exoPlayer.removeMediaItems(removeStart, exoPlayer.mediaItemCount)
            }
            val upcoming = queueEngine.upcomingEntries
            if (upcoming.isNotEmpty()) {
                exoPlayer.addMediaItems(upcoming.map { buildMediaItemFromResolved(it.track) })
            }
            persistSession(SessionSaveTrigger.QUEUE_CHANGE)
            publishSnapshot()
            postNotification(promoteForeground = false)
            maybePrefetchAutoPlay()
        } else {
            commitFullQueueToExoPlayer(0L, playImmediately = true)
        }
    }

    fun enqueueTrack(track: TrackItem, onEnqueued: ((String?) -> Unit)? = null) {
        val resolved = resolveTrackForPlayback(track)
        val insertIdx = queueEngine.enqueueManual(resolved)
        if (insertIdx == null) {
            playSingleTrack(resolved)
            onEnqueued?.invoke(null)
            return
        }
        val entryId = queueEngine.entries.getOrNull(insertIdx)?.queueEntryId
        exoPlayer.addMediaItem(insertIdx, buildMediaItemFromResolved(resolved))
        persistSession(SessionSaveTrigger.QUEUE_CHANGE)
        publishSnapshot()
        postNotification(promoteForeground = false)
        onEnqueued?.invoke(entryId)
    }

    fun enqueueNext(track: TrackItem) {
        val resolved = resolveTrackForPlayback(track)
        val insertIdx = queueEngine.enqueueNext(resolved)
        if (insertIdx == null) {
            playSingleTrack(resolved)
            return
        }
        exoPlayer.addMediaItem(insertIdx, buildMediaItemFromResolved(resolved))
        persistSession(SessionSaveTrigger.QUEUE_CHANGE)
        publishSnapshot()
        postNotification(promoteForeground = false)
    }

    fun removeQueueIndex(absoluteIndex: Int) {
        if (!queueEngine.removeAt(absoluteIndex)) return
        if (absoluteIndex in 0 until exoPlayer.mediaItemCount) {
            exoPlayer.removeMediaItem(absoluteIndex)
        }
        persistSession(SessionSaveTrigger.QUEUE_CHANGE)
        publishSnapshot()
        postNotification(promoteForeground = false)
    }

    fun removeQueueEntry(queueEntryId: String) {
        val removedIdx = queueEngine.removeEntryById(queueEntryId) ?: return
        if (removedIdx in 0 until exoPlayer.mediaItemCount) {
            exoPlayer.removeMediaItem(removedIdx)
        }
        persistSession(SessionSaveTrigger.QUEUE_CHANGE)
        publishSnapshot()
        postNotification(promoteForeground = false)
    }

    fun clearUpcoming() {
        if (currentIndex !in queueEngine.entries.indices) return
        val snapshot = queueEngine.upcomingEntries
        val from = currentIndex + 1
        val removed = queueEngine.clearUpcoming()
        if (removed > 0) {
            lastClearedUpcomingSnapshot = snapshot
            cancelAutoPlayFetch()
            if (from < exoPlayer.mediaItemCount) {
                exoPlayer.removeMediaItems(from, exoPlayer.mediaItemCount)
            }
            persistSession(SessionSaveTrigger.QUEUE_CHANGE)
            publishSnapshot()
            postNotification(promoteForeground = false)
        }
    }

    fun restoreLastClearedUpcoming() {
        val prev = lastClearedUpcomingSnapshot
        if (prev.isEmpty() || currentIndex !in queueEngine.entries.indices) return
        lastClearedUpcomingSnapshot = emptyList()
        val from = currentIndex + 1
        queueEngine.restoreUpcoming(prev)
        if (from < exoPlayer.mediaItemCount) {
            exoPlayer.removeMediaItems(from, exoPlayer.mediaItemCount)
        }
        exoPlayer.addMediaItems(prev.map { buildMediaItem(it.track) })
        persistSession(SessionSaveTrigger.QUEUE_CHANGE)
        publishSnapshot()
        postNotification(promoteForeground = false)
    }

    fun jumpToIndex(absoluteIndex: Int) {
        if (absoluteIndex !in queueEngine.entries.indices) return
        finalizeActiveSession(SessionEndReason.REPLACED)
        exoPlayer.seekTo(absoluteIndex, 0L)
        exoPlayer.prepare()
        exoPlayer.play()
        onTrackActivated(absoluteIndex, pushPreviousToHistory = true)
    }

    fun togglePlayPause() {
        setPlaying(!exoPlayer.isPlaying)
    }

    fun setPlaying(play: Boolean) {
        if (queueEngine.entries.isEmpty()) return
        if (play) {
            if (restoredRequiresFallbackOnPlay) {
                val cur = queueEngine.currentTrack
                val fallback = cur?.let { resolveFallbackForMissingOffline(it) }
                if (fallback != null && currentIndex in queueEngine.entries.indices) {
                    restoredRequiresFallbackOnPlay = false
                    val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                    queueEngine.replaceTrackAt(currentIndex, fallback)
                    exoPlayer.replaceMediaItem(currentIndex, buildMediaItemFromResolved(fallback))
                    exoPlayer.seekTo(currentIndex, pos)
                } else {
                    showTransientError("File offline tidak ditemukan. Antrean manual tetap dipertahankan.")
                    return
                }
            }
            if (exoPlayer.playbackState == Player.STATE_ENDED) {
                exoPlayer.seekTo(currentIndex.coerceIn(0, queueEngine.entries.lastIndex), 0L)
            }
            if (exoPlayer.playbackState == Player.STATE_IDLE) {
                exoPlayer.prepare()
            }
            exoPlayer.volume = 1.0f
            exoPlayer.play()
        } else {
            exoPlayer.pause()
            persistSession(SessionSaveTrigger.PAUSE)
        }
    }

    fun seekTo(positionMs: Long) {
        cancelCrossfadeRamp()
        val clamped = positionMs.coerceAtLeast(0L)
        sessionTracker.onSeek(SystemClock.elapsedRealtime())
        exoPlayer.seekTo(clamped)
        if (lyricLines.isNotEmpty()) {
            val (lIdx, wIdx) = LyricsParser.findActiveLyricAndWord(lyricLines, clamped, lyricOffsetMs)
            activeLyricIndex = lIdx
            activeWordIndex = wIdx
        }
        persistSession(SessionSaveTrigger.SEEK_END)
        updateLegacyMediaSession()
        postNotification(promoteForeground = false)
        publishSnapshot()
        app.desktopSync.sendSeek(clamped)
    }

    fun skipToNext() {
        cancelCrossfadeRamp()
        val cur = queueEngine.currentTrack
        if (cur != null && !cur.isLive) {
            finalizeActiveSession(SessionEndReason.SKIPPED)
        }
        if (exoPlayer.hasNextMediaItem()) {
            exoPlayer.seekToNextMediaItem()
            exoPlayer.prepare()
            exoPlayer.play()
        } else if (repeatMode == RepeatMode.ALL && queueEngine.entries.isNotEmpty()) {
            exoPlayer.seekTo(0, 0L)
            exoPlayer.prepare()
            exoPlayer.play()
        } else if (queueEngine.canAppendAutoPlay() && cur != null) {
            fetchAndAppendAutoPlay(cur, autoPlayImmediately = true)
        } else if (repeatMode == RepeatMode.ONE && cur != null) {
            exoPlayer.seekTo(0L)
            exoPlayer.play()
        }
    }

    fun skipToPrevious() {
        cancelCrossfadeRamp()
        if (exoPlayer.currentPosition > 3500L) {
            seekTo(0L)
            return
        }
        if (exoPlayer.hasPreviousMediaItem()) {
            exoPlayer.seekToPreviousMediaItem()
            exoPlayer.prepare()
            exoPlayer.play()
            return
        }
        val prev = queueEngine.popHistory()
        if (prev != null) {
            val resolved = resolveTrackForPlayback(prev)
            queueEngine.prependFromHistory(resolved)
            exoPlayer.addMediaItem(0, buildMediaItemFromResolved(resolved))
            exoPlayer.seekTo(0, 0L)
            exoPlayer.prepare()
            exoPlayer.play()
            onTrackActivated(0, pushPreviousToHistory = false)
        } else {
            seekTo(0L)
        }
    }

    fun toggleShuffle() {
        setShuffleMode(shuffleMode.next(flowAvailable = queueEngine.flowAvailable))
    }

    fun setShuffleMode(mode: ShuffleMode) {
        val updatedUpcoming = queueEngine.setShuffleMode(mode)
        if (currentIndex in queueEngine.entries.indices) {
            val removeStart = currentIndex + 1
            if (removeStart < exoPlayer.mediaItemCount) {
                exoPlayer.removeMediaItems(removeStart, exoPlayer.mediaItemCount)
            }
            if (updatedUpcoming.isNotEmpty()) {
                exoPlayer.addMediaItems(updatedUpcoming.map { buildMediaItem(it.track) })
            }
        }
        persistSession(SessionSaveTrigger.QUEUE_CHANGE)
        publishSnapshot()
        postNotification(promoteForeground = false)
    }

    fun cycleRepeatMode() {
        setRepeatMode(repeatMode.next())
    }

    fun setRepeatMode(mode: RepeatMode) {
        queueEngine.setRepeatMode(mode)
        exoPlayer.repeatMode = when (mode) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        }
        if (mode == RepeatMode.ONE) {
            cancelAutoPlayFetch()
        } else {
            maybePrefetchAutoPlay()
        }
        persistSession(SessionSaveTrigger.QUEUE_CHANGE)
        publishSnapshot()
    }

    fun setAutoPlayEnabled(enabled: Boolean) {
        if (!enabled) {
            cancelAutoPlayFetch()
        }
        val removedDescending = queueEngine.setAutoPlayEnabled(enabled)
        for (idx in removedDescending) {
            if (idx in 0 until exoPlayer.mediaItemCount) {
                exoPlayer.removeMediaItem(idx)
            }
        }
        serviceScope.launch(Dispatchers.IO) {
            val s = db.loadSettings()
            db.saveSettings(s.copy(autoPlayEnabled = enabled))
        }
        if (enabled) {
            maybePrefetchAutoPlay()
        }
        persistSession(SessionSaveTrigger.QUEUE_CHANGE)
        postNotification(promoteForeground = false)
        publishSnapshot()
    }

    fun setRecommendationMode(mode: RecommendationMode) {
        val (changed, removedDescending) = queueEngine.setRecommendationMode(mode)
        if (!changed) return
        cancelAutoPlayFetch()
        for (idx in removedDescending) {
            if (idx in 0 until exoPlayer.mediaItemCount) {
                exoPlayer.removeMediaItem(idx)
            }
        }
        serviceScope.launch(Dispatchers.IO) {
            val s = db.loadSettings()
            db.saveSettings(s.copy(recommendationMode = mode))
        }
        if (queueEngine.canAppendAutoPlay()) {
            maybePrefetchAutoPlay()
        }
        persistSession(SessionSaveTrigger.QUEUE_CHANGE)
        postNotification(promoteForeground = false)
        publishSnapshot()
    }

    fun replaceAutoPlayEntry(queueEntryId: String) {
        val cur = queueEngine.currentTrack ?: return
        val targetEntry = queueEngine.entries.firstOrNull { it.queueEntryId == queueEntryId } ?: return
        val expectedGen = queueEngine.generation
        val expectedSeedId = cur.id
        serviceScope.launch {
            try {
                val quality = withContext(Dispatchers.IO) { db.loadSettings().preferredQuality }
                val historyEntries = withContext(Dispatchers.IO) { db.listHistory(25) }
                val tasteProfile = withContext(Dispatchers.IO) { db.loadTasteProfile() }
                val excludedIds = HashSet<String>().apply {
                    add(cur.id)
                    add(targetEntry.track.id)
                    queueEngine.entries.forEach { add(it.track.id) }
                    queueEngine.historyStack.forEach { add(it.id) }
                    historyEntries.forEach { add(it.track.id) }
                }
                val excludedTitles = HashSet<String>().apply {
                    queueEngine.entries.forEach {
                        add(MetadataSanitizer.normalizeText(MetadataSanitizer.cleanTitleForLyrics(it.track.title, it.track.artist).first))
                    }
                }
                val localLibrary = withContext(Dispatchers.IO) {
                    (db.listFavorites() + db.listOfflineTracks().map { it.track }).distinctBy { it.id }
                }
                val excludedWorkKeys = HashSet<String>().apply {
                    add(MetadataSanitizer.computeWorkKey(cur.title, cur.artist))
                    add(MetadataSanitizer.computeWorkKey(targetEntry.track.title, targetEntry.track.artist))
                    queueEngine.entries.forEach {
                        add(MetadataSanitizer.computeWorkKey(it.track.title, it.track.artist))
                    }
                    historyEntries.take(20).forEach {
                        add(MetadataSanitizer.computeWorkKey(it.track.title, it.track.artist))
                    }
                }
                val recs = withContext(Dispatchers.IO) {
                    api.recommendNextTracksDetailed(
                        seed = cur,
                        excludedIds = excludedIds,
                        excludedNormTitles = excludedTitles,
                        excludedWorkKeys = excludedWorkKeys,
                        localLibrary = localLibrary,
                        quality = quality,
                        limit = 3,
                        tasteProfile = tasteProfile,
                        mode = queueEngine.recommendationMode
                    )
                }
                if (expectedGen != queueEngine.generation || queueEngine.currentTrack?.id != expectedSeedId) return@launch
                val picked = recs.firstOrNull() ?: return@launch
                val replacement = resolveTrackForPlayback(picked.track)
                val idx = queueEngine.replaceAutoPlayEntry(queueEntryId, replacement, reason = picked.reason) ?: return@launch
                if (idx in 0 until exoPlayer.mediaItemCount) {
                    exoPlayer.replaceMediaItem(idx, buildMediaItemFromResolved(replacement))
                }
                publishSnapshot()
                postNotification(promoteForeground = false)
            } catch (_: Throwable) {}
        }
    }

    fun adjustLyricOffset(deltaMs: Long) {
        val cur = queueEngine.currentTrack ?: return
        lyricOffsetMs = (lyricOffsetMs + deltaMs).coerceIn(-15_000L, 15_000L)
        val tid = cur.id
        val offset = lyricOffsetMs
        serviceScope.launch(Dispatchers.IO) { db.setLyricOffsetMs(tid, offset) }
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val (lIdx, wIdx) = LyricsParser.findActiveLyricAndWord(lyricLines, pos, lyricOffsetMs)
        activeLyricIndex = lIdx
        activeWordIndex = wIdx
        postNotification(promoteForeground = false)
        publishSnapshot()
    }

    fun resetLyricOffset() {
        val cur = queueEngine.currentTrack ?: return
        lyricOffsetMs = 0L
        val tid = cur.id
        serviceScope.launch(Dispatchers.IO) { db.setLyricOffsetMs(tid, 0L) }
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val (lIdx, wIdx) = LyricsParser.findActiveLyricAndWord(lyricLines, pos, lyricOffsetMs)
        activeLyricIndex = lIdx
        activeWordIndex = wIdx
        postNotification(promoteForeground = false)
        publishSnapshot()
    }

    // --- Equalizer & Sleep Timer ---

    private fun attachHardwareEqualizer(audioSessionId: Int) {
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId == 0) return
        try {
            hardwareEq?.release()
            val eq = Equalizer(0, audioSessionId).apply { enabled = true }
            hardwareEq = eq
            val bands = eq.numberOfBands.toInt().coerceAtLeast(0)
            hardwareEqBandHz = (0 until bands).map { b -> (eq.getCenterFreq(b.toShort()) / 1000).coerceAtLeast(1) }
            applyEqBandsToHardware(currentEq.bandsDb)
        } catch (t: Throwable) {
            Log.w(TAG, "Hardware Equalizer attach skipped", t)
            hardwareEq = null
            hardwareEqBandHz = emptyList()
        }
        try {
            loudnessEnhancer?.release()
            loudnessEnhancer = LoudnessEnhancer(audioSessionId).apply {
                setTargetGain(currentNormalizationDecision.boostMillibels)
                enabled = currentNormalizationDecision.boostMillibels > 0
            }
        } catch (t: Throwable) {
            Log.w(TAG, "LoudnessEnhancer attach skipped", t)
            loudnessEnhancer = null
        }
    }

    fun setCrossfadeSec(seconds: Int) {
        crossfadeSec = AudioProcessingLogic.clampCrossfadeSec(seconds)
        if (crossfadeSec == 0) {
            cancelCrossfadeRamp()
        }
        serviceScope.launch(Dispatchers.IO) {
            val s = db.loadSettings()
            db.saveSettings(s.copy(crossfadeEnabled = crossfadeSec > 0, crossfadeSec = crossfadeSec))
        }
        publishSnapshot()
    }

    fun setCrossfadeEnabled(enabled: Boolean) {
        setCrossfadeSec(if (enabled) (if (crossfadeSec > 0) crossfadeSec else 3) else 0)
    }

    fun setVolumeNormalizationEnabled(enabled: Boolean) {
        volumeNormalizationEnabled = enabled
        refreshNormalizationForCurrentTrack()
        serviceScope.launch(Dispatchers.IO) {
            val s = db.loadSettings()
            db.saveSettings(s.copy(volumeNormalizationEnabled = enabled))
        }
        publishSnapshot()
    }

    fun applyEqSettings(eq: EqSettings) {
        currentEq = eq
        val routeKey = activeOutputProfile.routeKey
        serviceScope.launch(Dispatchers.IO) {
            db.saveEqSettingsForOutput(routeKey, eq)
            if (!activeOutputProfile.hasStableIdentity) {
                db.saveEqSettings(eq)
            }
        }
        applyEqBandsToHardware(eq.bandsDb)
        app.desktopSync.sendEq(eq)
        publishSnapshot()
    }

    private fun applyEqBandsToHardware(bandsDb: List<Float>) {
        val eq = hardwareEq ?: return
        if (bandsDb.isEmpty()) return
        try {
            val numBands = eq.numberOfBands.toInt()
            val range = eq.bandLevelRange
            val minMb = range[0].toInt()
            val maxMb = range[1].toInt()
            for (b in 0 until numBands) {
                val srcIdx = ((b.toFloat() / numBands.coerceAtLeast(1)) * bandsDb.size)
                    .toInt()
                    .coerceIn(0, bandsDb.lastIndex)
                val mb = (bandsDb[srcIdx] * 100f).toInt().coerceIn(minMb, maxMb)
                eq.setBandLevel(b.toShort(), mb.toShort())
            }
        } catch (_: Throwable) {}
    }

    fun setSleepTimer(option: SleepTimerOption) {
        queueEngine.setSleepTimerOption(option)
        mainHandler.removeCallbacks(sleepTimerTicker)
        if (option == SleepTimerOption.END_OF_TRACK) {
            cancelAutoPlayFetch()
        }
        if (option.minutes > 0) {
            sleepEndElapsedMs = SystemClock.elapsedRealtime() + option.minutes * 60_000L
            mainHandler.postDelayed(sleepTimerTicker, 1000L)
        } else {
            sleepEndElapsedMs = 0L
        }
        publishSnapshot()
    }

    private fun fadeOutAndPause() {
        val steps = 10
        var step = 0
        val fadeRunnable = object : Runnable {
            override fun run() {
                step++
                val vol = ((steps - step).toFloat() / steps.toFloat()).coerceIn(0f, 1f)
                exoPlayer.volume = vol
                if (step < steps) {
                    mainHandler.postDelayed(this, 160L)
                } else {
                    exoPlayer.pause()
                    exoPlayer.volume = 1.0f
                }
            }
        }
        mainHandler.post(fadeRunnable)
    }

    // --- Track Activation, Auto-Play Engine, Lyrics & Artwork ---

    private fun finalizeActiveSession(reason: SessionEndReason) {
        val result = sessionTracker.finalizeSession(reason, SystemClock.elapsedRealtime()) ?: return
        if (result.track.isLive) return
        val vibe = com.enwave.music.data.RecommendationEngine.classifyTrackVibe(
            result.track.title, result.track.artist, result.track.category, result.track.durationMs
        )
        serviceScope.launch(Dispatchers.IO) {
            db.recordListeningSession(result, vibe)
        }
    }

    private fun onTrackActivated(
        newIndex: Int,
        pushPreviousToHistory: Boolean,
        allowAutoPlayPrefetch: Boolean = true
    ) {
        if (newIndex !in queueEngine.entries.indices) return
        val prevTrack = queueEngine.currentTrack
        if (pushPreviousToHistory && prevTrack != null && newIndex != currentIndex) {
            finalizeActiveSession(SessionEndReason.COMPLETED)
        }
        queueEngine.setCurrentIndex(newIndex, pushPreviousToHistory = pushPreviousToHistory)
        val entry = queueEngine.entries.getOrNull(newIndex) ?: return
        val track = entry.track
        val isNewTrack = track.id != activeTrackId
        activeTrackId = track.id

        if (isNewTrack) {
            currentLocalMetadata = null
            playbackQuality = AudioProcessingLogic.playbackQuality(track.verifiedCodec, track.verifiedBitrateKbps)
            currentActualStreamFormatLabel = AudioProcessingLogic.formatActualStreamSpecs(
                codec = track.verifiedCodec,
                bitrateKbps = track.verifiedBitrateKbps,
                sampleRateHz = null
            )
            refreshNormalizationForCurrentTrack()

            val durMs = track.durationMs ?: exoPlayer.duration.takeIf { it > 0L } ?: 0L
            sessionTracker.startSession(
                track = track,
                origin = entry.origin,
                durationMs = durMs,
                nowMonotonicMs = SystemClock.elapsedRealtime(),
                initiallyPlaying = exoPlayer.isPlaying,
                initiallyBuffering = exoPlayer.playbackState == Player.STATE_BUFFERING
            )
            lyricLines = emptyList()
            plainLyrics = null
            activeLyricIndex = -1
            activeWordIndex = -1
            lastNotifLyricIndex = -2
            lyricOffsetMs = 0L

            // Record play history, inspect local WAV/FLAC metadata (ReplayGain/format) & load lyric offset on IO
            val tid = track.id
            val localPath = if (track.source == TrackSource.OFFLINE) {
                app.downloadManager.getCachedOfflineTrack(tid)?.localFilePath
            } else null
            serviceScope.launch(Dispatchers.IO) {
                db.recordPlayHistory(track)
                val inspected = localPath?.takeIf { !it.startsWith("content://") }?.let { path ->
                    AudioProcessingLogic.inspectLocalFile(File(path))
                }
                val savedOffset = db.getLyricOffsetMs(tid)
                postToMain {
                    if (activeTrackId == tid) {
                        if (savedOffset != 0L) lyricOffsetMs = savedOffset
                        if (inspected != null) {
                            currentLocalMetadata = inspected
                            refreshActualStreamFormatFromPlayer()
                            refreshNormalizationForCurrentTrack()
                            publishSnapshot()
                        }
                    }
                }
            }
            if (!isApplyingRemoteState) {
                app.desktopSync.sendPlayTrack(track, queueEngine.sessionKind.wireValue,
                    queueEngine.sessionSeedLabel, queueEngine.recommendationMode.wireValue, entry.origin.wireValue)
            }

            // Fetch synced karaoke lyrics natively inside Service (works in background!)
            fetchLyricsForTrack(track)

            // Load artwork bitmap for Origin Island capsule & legacy notification
            loadArtworkForTrack(track)
        }

        if (allowAutoPlayPrefetch) {
            maybePrefetchAutoPlay()
            reconcileNextAudioPrefetch()
        }

        updateLegacyMediaSession()
        persistSession(SessionSaveTrigger.TRACK_CHANGE)
        postNotification(promoteForeground = true)
        publishSnapshot()
    }

    private fun maybePrefetchAutoPlay() {
        val cur = queueEngine.currentTrack ?: return
        if (queueEngine.shouldPrefetchAutoPlay()) {
            fetchAndAppendAutoPlay(cur, autoPlayImmediately = false)
        }
    }

    private fun fetchAndAppendAutoPlay(seed: TrackItem, autoPlayImmediately: Boolean) {
        if (!queueEngine.canAppendAutoPlay()) return
        if (isFetchingAutoPlay) {
            if (autoPlayImmediately) {
                pendingAutoPlayImmediately = true
            }
            return
        }
        isFetchingAutoPlay = true
        pendingAutoPlayImmediately = autoPlayImmediately
        val expectedGeneration = queueEngine.generation
        val expectedSeedId = seed.id
        publishSnapshot()

        autoPlayJob?.cancel()
        autoPlayJob = serviceScope.launch {
            try {
                val quality = withContext(Dispatchers.IO) { db.loadSettings().preferredQuality }
                val historyEntries = withContext(Dispatchers.IO) { db.listHistory(25) }
                val tasteProfile = withContext(Dispatchers.IO) { db.loadTasteProfile() }

                val excludedIds = HashSet<String>().apply {
                    add(seed.id)
                    queueEngine.entries.forEach { add(it.track.id) }
                    queueEngine.historyStack.forEach { add(it.id) }
                    historyEntries.forEach { add(it.track.id) }
                }
                val excludedTitles = HashSet<String>().apply {
                    val (ct, _) = MetadataSanitizer.cleanTitleForLyrics(seed.title, seed.artist)
                    add(MetadataSanitizer.normalizeText(ct))
                    queueEngine.entries.forEach {
                        add(MetadataSanitizer.normalizeText(MetadataSanitizer.cleanTitleForLyrics(it.track.title, it.track.artist).first))
                    }
                    historyEntries.take(15).forEach {
                        add(MetadataSanitizer.normalizeText(MetadataSanitizer.cleanTitleForLyrics(it.track.title, it.track.artist).first))
                    }
                }

                val localLibrary = withContext(Dispatchers.IO) {
                    (db.listFavorites() + db.listOfflineTracks().map { it.track }).distinctBy { it.id }
                }
                val excludedWorkKeys = HashSet<String>().apply {
                    add(MetadataSanitizer.computeWorkKey(seed.title, seed.artist))
                    queueEngine.entries.forEach {
                        add(MetadataSanitizer.computeWorkKey(it.track.title, it.track.artist))
                    }
                    historyEntries.take(20).forEach {
                        add(MetadataSanitizer.computeWorkKey(it.track.title, it.track.artist))
                    }
                }

                val recs = withContext(Dispatchers.IO) {
                    val primary = api.recommendNextTracksDetailed(
                        seed = seed,
                        excludedIds = excludedIds,
                        excludedNormTitles = excludedTitles,
                        excludedWorkKeys = excludedWorkKeys,
                        localLibrary = localLibrary,
                        quality = quality,
                        limit = 6,
                        tasteProfile = tasteProfile,
                        mode = queueEngine.recommendationMode
                    )
                    if (primary.isNotEmpty()) {
                        primary
                    } else {
                        // A4 Offline / empty online fallback: pick playable local offline tracks
                        val offlinePool = db.listOfflineTracks().map { it.track }.filter { tr ->
                            !tr.isLive &&
                                tr.id !in excludedIds &&
                                tr.id !in tasteProfile.explicitlyBlockedTrackIds &&
                                MetadataSanitizer.computeWorkKey(tr.title, tr.artist) !in excludedWorkKeys &&
                                MetadataSanitizer.computeWorkKey(tr.title, tr.artist) !in tasteProfile.explicitlyBlockedWorkKeys
                        }
                        offlinePool.take(6).map {
                            com.enwave.music.data.RankedRecommendation(
                                track = it,
                                score = 1.0,
                                reason = "Dari koleksi offline",
                                isNewArtist = false,
                                sourcePool = com.enwave.music.data.CandidateOrigin.LOCAL_LIBRARY
                            )
                        }
                    }
                }

                // Reject stale response if queue generation or active track changed while awaiting network
                if (expectedGeneration != queueEngine.generation || queueEngine.currentTrack?.id != expectedSeedId) {
                    Log.i(TAG, "Discarded stale Auto-Play response (gen=$expectedGeneration vs ${queueEngine.generation})")
                    return@launch
                }

                val startNewIdx = queueEngine.entries.size
                val resolvedRecs = recs.map { resolveTrackForPlayback(it.track) to it.reason }
                val addedEntries = queueEngine.appendAutoPlay(expectedGeneration, expectedSeedId, resolvedRecs)

                if (addedEntries.isNotEmpty()) {
                    exoPlayer.addMediaItems(addedEntries.map { buildMediaItemFromResolved(it.track) })
                    Log.i(TAG, "Auto-Play appended ${addedEntries.size} native tracks into ExoPlayer playlist!")

                    if (pendingAutoPlayImmediately && startNewIdx < queueEngine.entries.size) {
                        exoPlayer.seekTo(startNewIdx, 0L)
                        exoPlayer.prepare()
                        exoPlayer.play()
                        onTrackActivated(startNewIdx, pushPreviousToHistory = true)
                    } else {
                        postNotification(promoteForeground = false)
                    }
                } else {
                    // A4 Exhaustion guard: mark exhausted so we never enter an infinite request loop
                    queueEngine.markCandidatesExhausted()
                    if (pendingAutoPlayImmediately || queueEngine.sessionKind != PlaybackSessionKind.STANDARD) {
                        showTransientError("Tidak ada kandidat lanjutan yang tersedia saat ini.")
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Auto-Play background fetch failed", t)
            } finally {
                if (expectedGeneration == queueEngine.generation) {
                    isFetchingAutoPlay = false
                    pendingAutoPlayImmediately = false
                    publishSnapshot()
                }
            }
        }
    }

    private fun fetchLyricsForTrack(track: TrackItem) {
        lyricsJob?.cancel()
        if (track.isLive) {
            lyricsLoading = false
            return
        }
        lyricsLoading = true
        publishSnapshot()

        val targetTrackId = track.id
        lyricsJob = serviceScope.launch {
            try {
                // 1. Check cached offline lyrics first
                val offlineLyrics = withContext(Dispatchers.IO) {
                    db.getOfflineTrack(targetTrackId)?.syncedLyrics
                }
                if (!offlineLyrics.isNullOrBlank()) {
                    if (activeTrackId != targetTrackId) return@launch
                    lyricLines = LyricsParser.parseSyncedLrc(offlineLyrics, track.durationMs ?: 0L)
                    plainLyrics = null
                    lyricsLoading = false
                    updateActiveLyricImmediate()
                    return@launch
                }

                // 2. Fetch via LRCLIB consensus engine
                val res = withContext(Dispatchers.IO) {
                    api.fetchLyrics(track.title, track.artist, track.durationMs ?: exoPlayer.duration.takeIf { it > 0L })
                }
                if (activeTrackId != targetTrackId) return@launch

                if (res != null && !res.syncedLyrics.isNullOrBlank()) {
                    lyricLines = LyricsParser.parseSyncedLrc(
                        res.syncedLyrics,
                        track.durationMs ?: exoPlayer.duration.takeIf { it > 0L } ?: 0L
                    )
                    plainLyrics = res.plainLyrics
                } else {
                    lyricLines = emptyList()
                    plainLyrics = res?.plainLyrics
                }
            } catch (_: Throwable) {
                if (activeTrackId != targetTrackId) return@launch
                lyricLines = emptyList()
                plainLyrics = null
            } finally {
                if (activeTrackId == targetTrackId) {
                    lyricsLoading = false
                    updateActiveLyricImmediate()
                }
            }
        }
    }

    private fun updateActiveLyricImmediate() {
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val (lIdx, wIdx) = LyricsParser.findActiveLyricAndWord(lyricLines, pos, lyricOffsetMs)
        activeLyricIndex = lIdx
        activeWordIndex = wIdx
        publishSnapshot()
        postNotification(promoteForeground = false)
    }

    private fun loadArtworkForTrack(track: TrackItem) {
        val url = track.artworkUrl.orEmpty().trim()
        if (url == currentArtUrl && rawArtBitmap != null) return
        currentArtUrl = url
        artworkJob?.cancel()

        val fallback = notifHelper.getOrCreateFallbackArtwork()
        if (url.isEmpty()) {
            rawArtBitmap = fallback
            circularArtPlaying = notifHelper.createCircularArtworkBitmap(fallback, 76, Color.parseColor("#FFFFFF"))
            circularArtPaused = notifHelper.createCircularArtworkBitmap(fallback, 76, Color.parseColor("#F59E0B"))
            postNotification(promoteForeground = false)
            return
        }

        artworkJob = serviceScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                try {
                    if (url.startsWith("file://")) {
                        val f = File(Uri.parse(url).path ?: return@withContext null)
                        BitmapFactory.decodeFile(f.absolutePath)
                    } else if (url.startsWith("http")) {
                        val req = Request.Builder().url(url).header("User-Agent", "ENWave/4.0").build()
                        api.okHttpClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) return@withContext null
                            val bytes = resp.body?.bytes() ?: return@withContext null
                            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                            var sample = 1
                            while (opts.outWidth / sample > 512 || opts.outHeight / sample > 512) sample *= 2
                            val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decOpts)
                        }
                    } else null
                } catch (_: Throwable) {
                    null
                }
            }
            if (currentArtUrl != url) return@launch
            val finalBmp = bmp ?: fallback
            rawArtBitmap = finalBmp
            circularArtPlaying = notifHelper.createCircularArtworkBitmap(finalBmp, 76, Color.parseColor("#1DB954"))
            circularArtPaused = notifHelper.createCircularArtworkBitmap(finalBmp, 76, Color.parseColor("#F59E0B"))
            updateLegacyMediaSession()
            postNotification(promoteForeground = false)
        }
    }

    // --- Notifications & Legacy MediaSession ---

    private fun updateLegacyMediaSession() {
        val session = legacyMediaSession ?: return
        if (Build.VERSION.SDK_INT >= 36) {
            if (session.isActive) session.isActive = false
            return
        }
        val cur = queueEngine.currentTrack ?: return
        val dur = exoPlayer.duration.takeIf { it > 0L } ?: cur.durationMs ?: 0L
        val meta = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, cur.title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, cur.artist)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, dur)
            .apply { rawArtBitmap?.let { putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) } }
            .build()
        session.setMetadata(meta)

        val pbState = if (exoPlayer.isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        val stateCompat = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                    PlaybackStateCompat.ACTION_PAUSE or
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or
                    PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                    PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackStateCompat.ACTION_SEEK_TO or
                    PlaybackStateCompat.ACTION_STOP
            )
            .setState(pbState, exoPlayer.currentPosition.coerceAtLeast(0L), if (exoPlayer.isPlaying) 1f else 0f)
            .build()
        session.setPlaybackState(stateCompat)
    }

    private fun postNotification(promoteForeground: Boolean) {
        val cur = queueEngine.currentTrack
        val dur = exoPlayer.duration.takeIf { it > 0L } ?: cur?.durationMs ?: 0L
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val activeLine = lyricLines.getOrNull(activeLyricIndex)
        val nextLineText = when {
            activeLyricIndex >= 0 -> lyricLines.getOrNull(activeLyricIndex + 1)?.text.orEmpty()
            lyricLines.isNotEmpty() -> lyricLines.first().text
            else -> ""
        }
        val prevTitle = when {
            currentIndex > 0 -> queueEngine.entries.getOrNull(currentIndex - 1)?.track?.title.orEmpty()
            else -> queueEngine.historyStack.lastOrNull()?.title.orEmpty()
        }
        val nextTitle = queueEngine.entries.getOrNull(currentIndex + 1)?.track?.title.orEmpty()

        val input = OriginIslandNotificationHelper.RenderInput(
            title = cur?.title ?: "ENWave",
            artist = cur?.artist ?: "",
            qualityBadge = playbackQuality ?: cur?.qualityBadgeLabel() ?: "Streaming",
            isPlaying = exoPlayer.isPlaying,
            positionMs = pos,
            durationMs = dur,
            waveFrame = waveFrame,
            activeLine = activeLine,
            activeWordIdx = activeWordIndex,
            nextLineText = nextLineText,
            prevTrackTitle = prevTitle,
            nextTrackTitle = nextTitle,
            circularArtPlaying = circularArtPlaying,
            circularArtPaused = circularArtPaused,
            rawArtBitmap = rawArtBitmap
        )

        val notif = notifHelper.buildNotification(input, legacyMediaSession)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(OriginIslandNotificationHelper.LEGACY_DUPLICATE_ID)

        if (promoteForeground || !hasStartedForeground) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceCompat.startForeground(
                        this,
                        OriginIslandNotificationHelper.NOTIFICATION_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    )
                } else {
                    startForeground(OriginIslandNotificationHelper.NOTIFICATION_ID, notif)
                }
                hasStartedForeground = true
            } catch (t: Throwable) {
                Log.w(TAG, "startForeground fallback to notify", t)
                nm.notify(OriginIslandNotificationHelper.NOTIFICATION_ID, notif)
            }
        } else {
            nm.notify(OriginIslandNotificationHelper.NOTIFICATION_ID, notif)
        }
    }

    private fun publishSnapshot() {
        val cur = queueEngine.currentTrack
        val dur = exoPlayer.duration.takeIf { it > 0L } ?: cur?.durationMs ?: 0L
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val sleepRemSec = if (sleepEndElapsedMs > 0L) {
            ((sleepEndElapsedMs - SystemClock.elapsedRealtime()) / 1000L).toInt().coerceAtLeast(0)
        } else 0

        val snap = PlaybackState(
            currentTrack = cur,
            isPlaying = exoPlayer.isPlaying,
            isBuffering = exoPlayer.playbackState == Player.STATE_BUFFERING,
            positionMs = pos,
            durationMs = dur,
            queue = queueEngine.tracks,
            queueEntries = queueEngine.entries,
            currentIndex = currentIndex,
            historyStack = queueEngine.historyStack,
            shuffleEnabled = shuffleEnabled,
            shuffleMode = shuffleMode,
            flowAvailable = queueEngine.flowAvailable,
            flowFallbackNotice = queueEngine.flowFallbackNotice,
            repeatMode = repeatMode,
            autoPlayEnabled = autoPlayEnabled,
            crossfadeEnabled = crossfadeEnabled,
            crossfadeSec = crossfadeSec,
            crossfadeStatusLabel = currentCrossfadePlan().label,
            volumeNormalizationEnabled = volumeNormalizationEnabled,
            normalizationStatusLabel = currentNormalizationDecision.statusLabel,
            actualStreamFormatLabel = currentActualStreamFormatLabel,
            playbackQuality = playbackQuality.takeIf { cur?.id == activeTrackId },
            deviceOutputFormatLabel = activeOutputProfile.formatOutputLabel(),
            activeOutputRouteKey = activeOutputProfile.routeKey,
            hardwareEqBandHz = hardwareEqBandHz,
            recommendationMode = queueEngine.recommendationMode,
            sessionKind = queueEngine.sessionKind,
            sessionSeedLabel = queueEngine.sessionSeedLabel,
            sessionAutoPlayOverride = queueEngine.sessionAutoPlayOverride,
            queueGeneration = queueEngine.generation,
            isFetchingAutoPlay = isFetchingAutoPlay,
            eqSettings = currentEq,
            sleepTimerOption = sleepTimerOption,
            sleepRemainingSec = sleepRemSec,
            lyricLines = lyricLines,
            plainLyrics = plainLyrics,
            lyricsLoading = lyricsLoading,
            lyricOffsetMs = lyricOffsetMs,
            activeLyricIndex = activeLyricIndex,
            activeWordIndex = activeWordIndex,
            errorMessage = currentErrorMessage
        )
        controller.publishState(snap)
        app.wearSync.onPlaybackStateChanged(snap)
    }

    private fun stopPlaybackAndService() {
        finalizeActiveSession(SessionEndReason.STOPPED)
        mainHandler.removeCallbacks(progressTicker)
        mainHandler.removeCallbacks(sleepTimerTicker)
        mainHandler.removeCallbacks(pausedDismissRunnable)
        mainHandler.removeCallbacks(clearErrorRunnable)
        cancelAutoPlayFetch()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        queueEngine.clearAll()
        hasStartedForeground = false
        legacyMediaSession?.isActive = false
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(OriginIslandNotificationHelper.NOTIFICATION_ID)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        publishSnapshot()
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistSession(SessionSaveTrigger.SHUTDOWN, synchronous = true)
        if (!exoPlayer.isPlaying) {
            stopPlaybackAndService()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        app.desktopSync.onRemoteStateReceived = null
        clearHandoffProbe()
        persistSession(SessionSaveTrigger.SHUTDOWN, synchronous = true)
        controller.detachService(this)
        mainHandler.removeCallbacks(progressTicker)
        mainHandler.removeCallbacks(sleepTimerTicker)
        mainHandler.removeCallbacks(pausedDismissRunnable)
        mainHandler.removeCallbacks(clearErrorRunnable)
        mainHandler.removeCallbacks(clearErrorRunnable)
        serviceScope.cancel()
        cancelCrossfadeRamp()
        try { audioDeviceCallback?.let { audioManager?.unregisterAudioDeviceCallback(it) } } catch (_: Throwable) {}
        audioDeviceCallback = null
        try { hardwareEq?.release() } catch (_: Throwable) {}
        hardwareEq = null
        try { loudnessEnhancer?.release() } catch (_: Throwable) {}
        loudnessEnhancer = null
        exoPlayer.removeListener(playerListener)
        exoPlayer.release()
        legacyMediaSession?.release()
        legacyMediaSession = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
