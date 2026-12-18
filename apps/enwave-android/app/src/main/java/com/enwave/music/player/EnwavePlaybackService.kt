package com.enwave.music.player

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.audiofx.Equalizer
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
import com.enwave.music.model.PlaybackState
import com.enwave.music.model.RepeatMode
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
    private lateinit var notifHelper: OriginIslandNotificationHelper
    private var legacyMediaSession: MediaSessionCompat? = null
    private var hardwareEq: Equalizer? = null

    private val playlistTracks = mutableListOf<TrackItem>()
    private val historyStack = mutableListOf<TrackItem>()

    private var currentIndex: Int = -1
    private var shuffleEnabled: Boolean = false
    private var repeatMode: RepeatMode = RepeatMode.OFF
    private var autoPlayEnabled: Boolean = true
    private var isFetchingAutoPlay: Boolean = false
    private var pendingAutoPlayImmediately: Boolean = false
    private var consecutiveDeadTrackSkips: Int = 0
    private var activeTrackStartedElapsedMs: Long = 0L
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

    private var sleepTimerOption: SleepTimerOption = SleepTimerOption.OFF
    private var sleepEndElapsedMs: Long = 0L
    private var waveFrame: Int = 0
    private var lastIslandPostElapsedMs: Long = 0L
    private var lastNotifLyricIndex: Int = -2
    private var hasStartedForeground: Boolean = false
    private var retryCountForCurrentTrack: Int = 0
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
                sleepTimerOption = SleepTimerOption.OFF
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
                sleepTimerOption = SleepTimerOption.OFF
                exoPlayer.pause()
                onTrackActivated(newIdx, pushPreviousToHistory = true)
                return
            }
            onTrackActivated(newIdx, pushPreviousToHistory = true)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            Log.i(TAG, "onIsPlayingChanged isPlaying=$isPlaying idx=$currentIndex")
            mainHandler.removeCallbacks(pausedDismissRunnable)
            mainHandler.removeCallbacks(progressTicker)
            if (isPlaying) {
                retryCountForCurrentTrack = 0
                currentErrorMessage = null
                mainHandler.postDelayed(progressTicker, 250L)
            } else {
                mainHandler.postDelayed(pausedDismissRunnable, PAUSED_KEEPALIVE_MS)
            }
            updateLegacyMediaSession()
            postNotification(promoteForeground = isPlaying)
            publishSnapshot()
            app.desktopSync.sendTogglePlay(isPlaying, exoPlayer.currentPosition.coerceAtLeast(0L))
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    publishSnapshot()
                    mainHandler.removeCallbacks(progressTicker)
                    mainHandler.postDelayed(progressTicker, 350L)
                }
                Player.STATE_READY -> {
                    retryCountForCurrentTrack = 0
                    consecutiveDeadTrackSkips = 0
                    mainHandler.removeCallbacks(clearErrorRunnable)
                    currentErrorMessage = null
                    updateLegacyMediaSession()
                    postNotification(promoteForeground = exoPlayer.isPlaying)
                    publishSnapshot()
                }
                Player.STATE_ENDED -> {
                    Log.i(TAG, "STATE_ENDED idx=$currentIndex total=${playlistTracks.size} autoPlay=$autoPlayEnabled")
                    val cur = playlistTracks.getOrNull(currentIndex)
                    if (autoPlayEnabled && cur != null && !cur.isLive) {
                        // Queue exhausted before prefetch finished -> fetch & immediately play next track!
                        fetchAndAppendAutoPlay(cur, autoPlayImmediately = true)
                    } else {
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
            Log.e(TAG, "ExoPlayer error code=${error.errorCodeName} msg=${error.message}", error)
            val curIdx = currentIndex
            val cur = playlistTracks.getOrNull(curIdx)
            if (cur != null && cur.source == TrackSource.OFFLINE) {
                // Downloaded file was moved or deleted externally -> clean up stale offline record
                app.downloadManager.evictBrokenOfflineTrack(cur.id)
                val fallbackUrl = cur.downloadUrl?.takeIf { it.startsWith("http") }
                if (fallbackUrl != null && retryCountForCurrentTrack < 1) {
                    retryCountForCurrentTrack++
                    val onlineRecovered = cur.copy(
                        source = if (cur.id.startsWith("archive:")) TrackSource.ARCHIVE_FLAC else TrackSource.AUDIUS,
                        streamUrl = fallbackUrl
                    )
                    playlistTracks[curIdx] = onlineRecovered
                    exoPlayer.replaceMediaItem(curIdx, buildMediaItem(onlineRecovered))
                    exoPlayer.seekTo(curIdx, 0L)
                    exoPlayer.prepare()
                    exoPlayer.play()
                    return
                }
            }
            if (retryCountForCurrentTrack < 1 && cur != null && cur.source != TrackSource.OFFLINE) {
                retryCountForCurrentTrack++
                val resumePos = exoPlayer.currentPosition.coerceAtLeast(0L)
                serviceScope.launch {
                    val refreshed = if (cur.source == TrackSource.AUDIUS) {
                        withContext(Dispatchers.IO) { api.refreshAudiusStreamUrl(cur) }
                    } else null
                    if (curIdx in playlistTracks.indices && playlistTracks[curIdx].id == cur.id) {
                        if (refreshed != null && refreshed.streamUrl != cur.streamUrl) {
                            playlistTracks[curIdx] = refreshed
                            exoPlayer.replaceMediaItem(curIdx, buildMediaItem(refreshed))
                        }
                        try {
                            exoPlayer.seekTo(curIdx, resumePos)
                            exoPlayer.prepare()
                            exoPlayer.play()
                        } catch (_: Throwable) {}
                    }
                }
                return
            }

            // Track stream is dead -> record dead track penalty and advance up to 4 times max to prevent infinite loops
            retryCountForCurrentTrack = 0
            if (cur != null && cur.source != TrackSource.OFFLINE) {
                val deadId = cur.id
                serviceScope.launch(Dispatchers.IO) { db.recordDeadTrack(deadId) }
            }
            consecutiveDeadTrackSkips++
            if (consecutiveDeadTrackSkips > 4) {
                consecutiveDeadTrackSkips = 0
                exoPlayer.pause()
                showTransientError("Beberapa stream tidak tersedia. Coba pilih lagu lain atau cek koneksi.")
                postNotification(promoteForeground = false)
                return
            }

            showTransientError("Stream tidak tersedia, lanjut lagu berikutnya")
            if (exoPlayer.hasNextMediaItem()) {
                exoPlayer.seekToNextMediaItem()
                exoPlayer.prepare()
                exoPlayer.play()
            } else if (autoPlayEnabled && cur != null && !cur.isLive) {
                fetchAndAppendAutoPlay(cur, autoPlayImmediately = true)
            } else {
                postNotification(promoteForeground = false)
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            attachHardwareEqualizer(audioSessionId)
        }
    }

    override fun onCreate() {
        super.onCreate()
        notifHelper = OriginIslandNotificationHelper(this).apply { ensureChannels() }
        val fallback = notifHelper.getOrCreateFallbackArtwork()
        circularArtPlaying = notifHelper.createCircularArtworkBitmap(fallback, 76, Color.parseColor("#1DB954"))
        circularArtPaused = notifHelper.createCircularArtworkBitmap(fallback, 76, Color.parseColor("#F59E0B"))

        val settings = db.loadSettings()
        autoPlayEnabled = settings.autoPlayEnabled
        currentEq = db.loadEqSettings()

        // Build Media3 ExoPlayer with OkHttp redirect-safe source + generous background buffers + Network WakeLock
        val okHttpSourceFactory = OkHttpDataSource.Factory(api.okHttpClient)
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

        exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build().apply {
                addListener(playerListener)
            }

        attachHardwareEqualizer(exoPlayer.audioSessionId)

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

        // Listen for Desktop LAN Handoff
        app.desktopSync.onRemoteStateReceived = { snap ->
            val myId = db.getOrCreateDeviceId()
            if (snap.activeOutputDeviceId == myId && snap.currentTrack != null) {
                postToMain {
                    val cur = playlistTracks.getOrNull(currentIndex)
                    if (cur?.id != snap.currentTrack.id) {
                        playSingleTrack(snap.currentTrack, snap.positionMs)
                    } else if (snap.isPlaying != exoPlayer.isPlaying) {
                        setPlaying(snap.isPlaying)
                    }
                }
            } else if (snap.activeOutputDeviceId != null && snap.activeOutputDeviceId != myId) {
                postToMain {
                    if (exoPlayer.isPlaying) exoPlayer.pause()
                }
            }
        }

        controller.attachService(this)
        publishSnapshot()
        Log.i(TAG, "EnwavePlaybackService created (Pure Media3 ExoPlayer + Vivo SDK36 single-card)")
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

    // --- Core Playback Controls ---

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

    private fun buildMediaItem(track: TrackItem): MediaItem {
        val resolved = resolveTrackForPlayback(track)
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

    fun playSingleTrack(track: TrackItem, startPosMs: Long = 0L) {
        playTrackList(listOf(track), startIndex = 0, shuffle = false, startPosMs = startPosMs)
    }

    fun playTrackList(
        tracks: List<TrackItem>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
        startPosMs: Long = 0L
    ) {
        if (tracks.isEmpty()) return
        val safeStart = startIndex.coerceIn(0, tracks.lastIndex)
        val resolvedList = tracks.map { resolveTrackForPlayback(it) }

        val prevTrack = playlistTracks.getOrNull(currentIndex)
        if (prevTrack != null && prevTrack.id != resolvedList[safeStart].id) {
            pushHistory(prevTrack)
        }

        val ordered: List<TrackItem>
        val effectiveStartIndex: Int
        if (shuffle && resolvedList.size > 1) {
            shuffleEnabled = true
            val first = resolvedList[safeStart]
            val rest = resolvedList.filterIndexed { i, _ -> i != safeStart }.shuffled()
            ordered = listOf(first) + rest
            effectiveStartIndex = 0
        } else {
            if (shuffle) shuffleEnabled = true
            ordered = resolvedList
            effectiveStartIndex = safeStart
        }

        // Cancel any previous auto-play fetch so stale recommendations never hijack the new queue
        autoPlayJob?.cancel()
        isFetchingAutoPlay = false
        pendingAutoPlayImmediately = false
        consecutiveDeadTrackSkips = 0
        mainHandler.removeCallbacks(clearErrorRunnable)

        playlistTracks.clear()
        playlistTracks.addAll(ordered)
        currentIndex = effectiveStartIndex
        retryCountForCurrentTrack = 0
        currentErrorMessage = null

        val mediaItems = ordered.map { t ->
            val md = MediaMetadata.Builder()
                .setTitle(t.title)
                .setArtist(t.artist)
                .setAlbumTitle(t.album)
                .build()
            MediaItem.Builder()
                .setMediaId(t.id)
                .setUri(t.streamUrl)
                .setMediaMetadata(md)
                .build()
        }
        exoPlayer.setMediaItems(mediaItems, effectiveStartIndex, startPosMs.coerceAtLeast(0L))
        exoPlayer.volume = 1.0f
        exoPlayer.prepare()
        exoPlayer.play()

        onTrackActivated(effectiveStartIndex, pushPreviousToHistory = false)
        postNotification(promoteForeground = true)
    }

    fun enqueueTrack(track: TrackItem) {
        val resolved = resolveTrackForPlayback(track)
        if (playlistTracks.isEmpty()) {
            playSingleTrack(resolved)
            return
        }
        playlistTracks.add(resolved)
        exoPlayer.addMediaItem(buildMediaItem(resolved))
        publishSnapshot()
        postNotification(promoteForeground = false)
    }

    fun enqueueNext(track: TrackItem) {
        val resolved = resolveTrackForPlayback(track)
        if (playlistTracks.isEmpty() || currentIndex !in playlistTracks.indices) {
            playSingleTrack(resolved)
            return
        }
        val insertIdx = (currentIndex + 1).coerceAtMost(playlistTracks.size)
        playlistTracks.add(insertIdx, resolved)
        exoPlayer.addMediaItem(insertIdx, buildMediaItem(resolved))
        publishSnapshot()
        postNotification(promoteForeground = false)
    }

    fun removeQueueIndex(absoluteIndex: Int) {
        if (absoluteIndex !in playlistTracks.indices || absoluteIndex == currentIndex) return
        playlistTracks.removeAt(absoluteIndex)
        exoPlayer.removeMediaItem(absoluteIndex)
        currentIndex = exoPlayer.currentMediaItemIndex
        publishSnapshot()
        postNotification(promoteForeground = false)
    }

    fun clearUpcoming() {
        if (currentIndex !in playlistTracks.indices) return
        val from = currentIndex + 1
        if (from < playlistTracks.size) {
            playlistTracks.subList(from, playlistTracks.size).clear()
            exoPlayer.removeMediaItems(from, exoPlayer.mediaItemCount)
            publishSnapshot()
            postNotification(promoteForeground = false)
        }
    }

    fun jumpToIndex(absoluteIndex: Int) {
        if (absoluteIndex !in playlistTracks.indices) return
        exoPlayer.seekTo(absoluteIndex, 0L)
        exoPlayer.prepare()
        exoPlayer.play()
        onTrackActivated(absoluteIndex, pushPreviousToHistory = true)
    }

    fun togglePlayPause() {
        setPlaying(!exoPlayer.isPlaying)
    }

    fun setPlaying(play: Boolean) {
        if (playlistTracks.isEmpty()) return
        if (play) {
            if (exoPlayer.playbackState == Player.STATE_ENDED) {
                exoPlayer.seekTo(currentIndex.coerceIn(0, playlistTracks.lastIndex), 0L)
            }
            if (exoPlayer.playbackState == Player.STATE_IDLE) {
                exoPlayer.prepare()
            }
            exoPlayer.volume = 1.0f
            exoPlayer.play()
        } else {
            exoPlayer.pause()
        }
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        exoPlayer.seekTo(clamped)
        if (lyricLines.isNotEmpty()) {
            val (lIdx, wIdx) = LyricsParser.findActiveLyricAndWord(lyricLines, clamped, lyricOffsetMs)
            activeLyricIndex = lIdx
            activeWordIndex = wIdx
        }
        updateLegacyMediaSession()
        postNotification(promoteForeground = false)
        publishSnapshot()
        app.desktopSync.sendSeek(clamped)
    }

    fun skipToNext() {
        val cur = playlistTracks.getOrNull(currentIndex)
        if (cur != null && !cur.isLive) {
            recordBehaviorForTrack(cur, isExplicitSkip = true)
        }
        if (exoPlayer.hasNextMediaItem()) {
            exoPlayer.seekToNextMediaItem()
            exoPlayer.prepare()
            exoPlayer.play()
        } else if (repeatMode == RepeatMode.ALL && playlistTracks.isNotEmpty()) {
            exoPlayer.seekTo(0, 0L)
            exoPlayer.prepare()
            exoPlayer.play()
        } else if (autoPlayEnabled && cur != null && !cur.isLive) {
            fetchAndAppendAutoPlay(cur, autoPlayImmediately = true)
        } else if (repeatMode == RepeatMode.ONE && cur != null) {
            exoPlayer.seekTo(0L)
            exoPlayer.play()
        }
    }

    fun skipToPrevious() {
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
        val prev = historyStack.removeLastOrNull()
        if (prev != null) {
            val resolved = resolveTrackForPlayback(prev)
            playlistTracks.add(0, resolved)
            exoPlayer.addMediaItem(0, buildMediaItem(resolved))
            exoPlayer.seekTo(0, 0L)
            exoPlayer.prepare()
            exoPlayer.play()
            onTrackActivated(0, pushPreviousToHistory = false)
        } else {
            seekTo(0L)
        }
    }

    fun toggleShuffle() {
        shuffleEnabled = !shuffleEnabled
        if (shuffleEnabled && currentIndex in playlistTracks.indices && currentIndex + 1 < playlistTracks.size) {
            val upcoming = playlistTracks.subList(currentIndex + 1, playlistTracks.size).toMutableList()
            upcoming.shuffle()
            val removeStart = currentIndex + 1
            playlistTracks.subList(removeStart, playlistTracks.size).clear()
            exoPlayer.removeMediaItems(removeStart, exoPlayer.mediaItemCount)
            playlistTracks.addAll(upcoming)
            exoPlayer.addMediaItems(upcoming.map { buildMediaItem(it) })
        }
        publishSnapshot()
        postNotification(promoteForeground = false)
    }

    fun cycleRepeatMode() {
        setRepeatMode(repeatMode.next())
    }

    fun setRepeatMode(mode: RepeatMode) {
        repeatMode = mode
        exoPlayer.repeatMode = when (mode) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        }
        publishSnapshot()
    }

    fun setAutoPlayEnabled(enabled: Boolean) {
        autoPlayEnabled = enabled
        serviceScope.launch(Dispatchers.IO) {
            val s = db.loadSettings()
            db.saveSettings(s.copy(autoPlayEnabled = enabled))
        }
        if (enabled) {
            maybePrefetchAutoPlay()
        }
        publishSnapshot()
    }

    fun adjustLyricOffset(deltaMs: Long) {
        val cur = playlistTracks.getOrNull(currentIndex) ?: return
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
        val cur = playlistTracks.getOrNull(currentIndex) ?: return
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
            hardwareEq = Equalizer(0, audioSessionId).apply { enabled = true }
            applyEqBandsToHardware(currentEq.bandsDb)
        } catch (t: Throwable) {
            Log.w(TAG, "Hardware Equalizer attach skipped", t)
            hardwareEq = null
        }
    }

    fun applyEqSettings(eq: EqSettings) {
        currentEq = eq
        serviceScope.launch(Dispatchers.IO) { db.saveEqSettings(eq) }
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
        sleepTimerOption = option
        mainHandler.removeCallbacks(sleepTimerTicker)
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

    private fun pushHistory(track: TrackItem) {
        if (historyStack.lastOrNull()?.id != track.id) {
            historyStack.add(track)
            if (historyStack.size > 40) historyStack.removeAt(0)
        }
    }

    private fun recordBehaviorForTrack(track: TrackItem, isExplicitSkip: Boolean) {
        if (track.isLive || activeTrackStartedElapsedMs <= 0L) return
        val playedMs = (SystemClock.elapsedRealtime() - activeTrackStartedElapsedMs).coerceAtLeast(0L)
        val totalMs = track.durationMs ?: exoPlayer.duration.takeIf { it > 0L } ?: 0L
        val vibe = com.enwave.music.data.RecommendationEngine.classifyTrackVibe(
            track.title, track.artist, track.category, track.durationMs
        )
        serviceScope.launch(Dispatchers.IO) {
            db.recordListeningSignal(
                track = track,
                vibe = vibe,
                playedMs = playedMs,
                totalDurationMs = totalMs,
                isExplicitSkip = isExplicitSkip
            )
        }
    }

    private fun onTrackActivated(newIndex: Int, pushPreviousToHistory: Boolean) {
        if (newIndex !in playlistTracks.indices) return
        val prevTrack = playlistTracks.getOrNull(currentIndex)
        if (pushPreviousToHistory && prevTrack != null && newIndex != currentIndex) {
            recordBehaviorForTrack(prevTrack, isExplicitSkip = false)
            pushHistory(prevTrack)
        }
        currentIndex = newIndex
        val track = playlistTracks[newIndex]
        val isNewTrack = track.id != activeTrackId
        activeTrackId = track.id

        if (isNewTrack) {
            activeTrackStartedElapsedMs = SystemClock.elapsedRealtime()
            lyricLines = emptyList()
            plainLyrics = null
            activeLyricIndex = -1
            activeWordIndex = -1
            lastNotifLyricIndex = -2
            lyricOffsetMs = 0L

            // Record play history & load lyric offset on IO (never block Main Thread!)
            val tid = track.id
            serviceScope.launch(Dispatchers.IO) {
                db.recordPlayHistory(track)
                val savedOffset = db.getLyricOffsetMs(tid)
                if (savedOffset != 0L) {
                    postToMain {
                        if (activeTrackId == tid) {
                            lyricOffsetMs = savedOffset
                        }
                    }
                }
            }
            app.desktopSync.sendPlayTrack(track)

            // Fetch synced karaoke lyrics natively inside Service (works in background!)
            fetchLyricsForTrack(track)

            // Load artwork bitmap for Origin Island capsule & legacy notification
            loadArtworkForTrack(track)
        }

        // Proactively keep ExoPlayer's native playlist stocked so Auto-Next is ALWAYS gapless in background!
        maybePrefetchAutoPlay()

        updateLegacyMediaSession()
        postNotification(promoteForeground = true)
        publishSnapshot()
    }

    private fun maybePrefetchAutoPlay() {
        val cur = playlistTracks.getOrNull(currentIndex) ?: return
        if (!autoPlayEnabled || cur.isLive) return
        val remaining = playlistTracks.size - 1 - currentIndex
        if (remaining <= 2) {
            fetchAndAppendAutoPlay(cur, autoPlayImmediately = false)
        }
    }

    private fun fetchAndAppendAutoPlay(seed: TrackItem, autoPlayImmediately: Boolean) {
        if (isFetchingAutoPlay) {
            if (autoPlayImmediately) {
                pendingAutoPlayImmediately = true
            }
            return
        }
        isFetchingAutoPlay = true
        pendingAutoPlayImmediately = autoPlayImmediately
        publishSnapshot()

        autoPlayJob?.cancel()
        autoPlayJob = serviceScope.launch {
            try {
                val quality = withContext(Dispatchers.IO) { db.loadSettings().preferredQuality }
                val historyEntries = withContext(Dispatchers.IO) { db.listHistory(25) }
                val tasteProfile = withContext(Dispatchers.IO) { db.loadTasteProfile() }

                val excludedIds = HashSet<String>().apply {
                    add(seed.id)
                    playlistTracks.forEach { add(it.id) }
                    historyStack.forEach { add(it.id) }
                    historyEntries.forEach { add(it.track.id) }
                }
                val excludedTitles = HashSet<String>().apply {
                    val (ct, _) = MetadataSanitizer.cleanTitleForLyrics(seed.title, seed.artist)
                    add(MetadataSanitizer.normalizeText(ct))
                    playlistTracks.forEach {
                        add(MetadataSanitizer.normalizeText(MetadataSanitizer.cleanTitleForLyrics(it.title, it.artist).first))
                    }
                    historyEntries.take(15).forEach {
                        add(MetadataSanitizer.normalizeText(MetadataSanitizer.cleanTitleForLyrics(it.track.title, it.track.artist).first))
                    }
                }

                var recs = withContext(Dispatchers.IO) {
                    api.recommendNextTracks(
                        seed = seed,
                        excludedIds = excludedIds,
                        excludedNormTitles = excludedTitles,
                        quality = quality,
                        limit = 6,
                        tasteProfile = tasteProfile
                    )
                }

                // Fallback to Viral Indonesia / Global if strict niche query returned 0
                if (recs.isEmpty()) {
                    val fallbackSlug = if (com.enwave.music.data.RecommendationEngine.isIndonesianTrack(seed.title, seed.artist)) {
                        "viral-id"
                    } else {
                        "viral-global"
                    }
                    val cat = withContext(Dispatchers.IO) { api.getCatalog(fallbackSlug, quality) }
                    recs = cat.tracks.filter { it.id !in excludedIds && it.id !in tasteProfile.penalizedTrackIds }.take(5)
                }

                if (recs.isNotEmpty()) {
                    val startNewIdx = playlistTracks.size
                    val resolvedRecs = recs.map { resolveTrackForPlayback(it) }
                    playlistTracks.addAll(resolvedRecs)
                    exoPlayer.addMediaItems(resolvedRecs.map { buildMediaItem(it) })
                    Log.i(TAG, "Auto-Play appended ${resolvedRecs.size} native tracks into ExoPlayer playlist!")

                    if (pendingAutoPlayImmediately && startNewIdx < playlistTracks.size) {
                        exoPlayer.seekTo(startNewIdx, 0L)
                        exoPlayer.prepare()
                        exoPlayer.play()
                        onTrackActivated(startNewIdx, pushPreviousToHistory = true)
                    } else {
                        postNotification(promoteForeground = false)
                    }
                } else if (pendingAutoPlayImmediately) {
                    showTransientError("Tidak ada lagu berikutnya (cek koneksi internet)")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Auto-Play background fetch failed", t)
            } finally {
                isFetchingAutoPlay = false
                pendingAutoPlayImmediately = false
                publishSnapshot()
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
            circularArtPlaying = notifHelper.createCircularArtworkBitmap(fallback, 76, Color.parseColor("#1DB954"))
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
        val cur = playlistTracks.getOrNull(currentIndex) ?: return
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
        val cur = playlistTracks.getOrNull(currentIndex)
        val dur = exoPlayer.duration.takeIf { it > 0L } ?: cur?.durationMs ?: 0L
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val activeLine = lyricLines.getOrNull(activeLyricIndex)
        val nextLineText = when {
            activeLyricIndex >= 0 -> lyricLines.getOrNull(activeLyricIndex + 1)?.text.orEmpty()
            lyricLines.isNotEmpty() -> lyricLines.first().text
            else -> ""
        }
        val prevTitle = when {
            currentIndex > 0 -> playlistTracks.getOrNull(currentIndex - 1)?.title.orEmpty()
            else -> historyStack.lastOrNull()?.title.orEmpty()
        }
        val nextTitle = playlistTracks.getOrNull(currentIndex + 1)?.title.orEmpty()

        val input = OriginIslandNotificationHelper.RenderInput(
            title = cur?.title ?: "ENWave",
            artist = cur?.artist ?: "",
            qualityBadge = cur?.qualityBadgeLabel() ?: "320 kbps",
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
        val cur = playlistTracks.getOrNull(currentIndex)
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
            queue = playlistTracks.toList(),
            currentIndex = currentIndex,
            historyStack = historyStack.toList(),
            shuffleEnabled = shuffleEnabled,
            repeatMode = repeatMode,
            autoPlayEnabled = autoPlayEnabled,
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
        mainHandler.removeCallbacks(progressTicker)
        mainHandler.removeCallbacks(sleepTimerTicker)
        mainHandler.removeCallbacks(pausedDismissRunnable)
        mainHandler.removeCallbacks(clearErrorRunnable)
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        playlistTracks.clear()
        currentIndex = -1
        hasStartedForeground = false
        legacyMediaSession?.isActive = false
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(OriginIslandNotificationHelper.NOTIFICATION_ID)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        publishSnapshot()
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!exoPlayer.isPlaying) {
            stopPlaybackAndService()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        controller.detachService(this)
        mainHandler.removeCallbacks(progressTicker)
        mainHandler.removeCallbacks(sleepTimerTicker)
        mainHandler.removeCallbacks(pausedDismissRunnable)
        mainHandler.removeCallbacks(clearErrorRunnable)
        mainHandler.removeCallbacks(clearErrorRunnable)
        serviceScope.cancel()
        try { hardwareEq?.release() } catch (_: Throwable) {}
        hardwareEq = null
        exoPlayer.removeListener(playerListener)
        exoPlayer.release()
        legacyMediaSession?.release()
        legacyMediaSession = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
