package com.enwave.music.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.support.v4.media.session.MediaSessionCompat
import android.text.Layout
import android.text.Spannable
import android.text.SpannableString
import android.text.style.AlignmentSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.enwave.music.MainActivity
import com.enwave.music.R
import com.enwave.music.data.MetadataSanitizer
import com.enwave.music.model.LyricLine

/**
 * Builds the single unified Vivo OriginOS 6 (Android 16 / SDK 36) Origin Island & Notification Center card
 * as well as the clean legacy MediaStyle card for Android < 16.
 */
class OriginIslandNotificationHelper(private val context: Context) {

    companion object {
        const val CHANNEL_ID_LEGACY = "enwave_playback_channel"
        const val CHANNEL_ID_ISLAND = "enwave_live_island_v2"
        const val NOTIFICATION_ID = 42077
        const val LEGACY_DUPLICATE_ID = 42078

        // Unified 5-bar symmetrical waveform shared identically by BOTH Capsule AND Expanded card!
        private val WAVEFORM_LEVELS = arrayOf(
            intArrayOf(1, 3, 2, 3, 1),
            intArrayOf(2, 1, 3, 2, 3),
            intArrayOf(1, 3, 2, 1, 2),
            intArrayOf(3, 2, 1, 3, 2)
        )

        private val CAPSULE_EQ_FRAMES = Array(WAVEFORM_LEVELS.size) { idx ->
            WAVEFORM_LEVELS[idx].joinToString("") { lvl ->
                when (lvl) {
                    3 -> "┃"
                    2 -> "│"
                    else -> "▪"
                }
            }
        }
    }

    private var cachedTrackerPlaying: Icon? = null
    private var cachedTrackerPaused: Icon? = null
    private var cachedDefaultArt: Bitmap? = null

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val legacyChannel = NotificationChannel(
                CHANNEL_ID_LEGACY,
                "ENWave Pemutar Musik",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Kontrol pemutar musik ENWave"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(legacyChannel)

            val islandChannel = NotificationChannel(
                CHANNEL_ID_ISLAND,
                "ENWave Pemutar Aktif",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Pemutar musik & Origin Island ENWave"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(islandChannel)
            nm.cancel(LEGACY_DUPLICATE_ID)
        }
    }

    fun getOrCreateFallbackArtwork(): Bitmap {
        cachedDefaultArt?.let { return it }
        val size = 192
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0B1120")
        }
        c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)
        val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                32f, 34f, 160f, 158f,
                intArrayOf(
                    Color.parseColor("#38BDF8"),
                    Color.parseColor("#6366F1"),
                    Color.parseColor("#EC4899")
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val barW = 16f
        val gap = 12f
        val totalW = barW * 5f + gap * 4f
        val startX = (size - totalW) / 2f
        val barHeights = floatArrayOf(38f, 88f, 122f, 70f, 42f)
        val cy = size / 2f
        for (i in 0..4) {
            val x = startX + i * (barW + gap)
            val halfH = barHeights[i] / 2f
            c.drawRoundRect(RectF(x, cy - halfH, x + barW, cy + halfH), barW / 2f, barW / 2f, wavePaint)
        }
        cachedDefaultArt = bmp
        return bmp
    }

    fun createCircularArtworkBitmap(src: Bitmap, sizePx: Int, ringColor: Int): Bitmap {
        val output = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = Rect(0, 0, sizePx, sizePx)
        val rectF = RectF(2f, 2f, (sizePx - 2).toFloat(), (sizePx - 2).toFloat())
        canvas.drawARGB(0, 0, 0, 0)
        paint.color = Color.WHITE
        canvas.drawOval(rectF, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(src, null, rect, paint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            color = ringColor
        }
        canvas.drawOval(RectF(2.5f, 2.5f, sizePx - 2.5f, sizePx - 2.5f), ringPaint)
        return output
    }

    private fun createTopRightWaveformBitmap(playing: Boolean, frame: Int): Bitmap {
        val size = 84
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val levels = WAVEFORM_LEVELS[frame % WAVEFORM_LEVELS.size]
        val heights = if (!playing) {
            floatArrayOf(12f, 16f, 20f, 16f, 12f)
        } else {
            FloatArray(5) { i ->
                when (levels[i]) {
                    3 -> 54f
                    2 -> 34f
                    else -> 16f
                }
            }
        }
        val alphas = if (playing) intArrayOf(215, 240, 255, 240, 215) else intArrayOf(120, 130, 145, 130, 120)
        val barW = 7.5f
        val gap = 6.5f
        val totalW = barW * 5f + gap * 4f
        val startX = (size - totalW) / 2f
        val centerY = size / 2f

        for (i in 0..4) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (playing) {
                    Color.argb(alphas[i], 255, 255, 255)
                } else {
                    Color.argb(alphas[i], 161, 161, 170)
                }
            }
            val halfH = heights[i] / 2f
            val x = startX + i * (barW + gap)
            c.drawRoundRect(
                RectF(x, centerY - halfH, x + barW, centerY + halfH),
                barW / 2f,
                barW / 2f,
                paint
            )
        }
        return bmp
    }

    private fun createTimeStampIcon(timeText: String, isElapsed: Boolean): Icon {
        // <= 2:1 aspect ratio so Vivo OriginOS ProgressStyle never center-crops leading/trailing digits!
        val w = 96
        val h = 48
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isElapsed) Color.WHITE else Color.parseColor("#A1A1AA")
            textSize = if (timeText.length > 5) 21f else 26f
            typeface = Typeface.create("sans-serif-condensed", if (isElapsed) Typeface.BOLD else Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
        }
        val fm = paint.fontMetrics
        val baseline = h / 2f - (fm.ascent + fm.descent) / 2f
        c.drawText(timeText, w / 2f, baseline, paint)
        return Icon.createWithBitmap(bmp)
    }

    private fun getTrackerKnobIcon(playing: Boolean): Icon {
        if (playing) cachedTrackerPlaying?.let { return it }
        else cachedTrackerPaused?.let { return it }

        val s = 26
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = s / 2f
        val cy = s / 2f
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (playing) Color.argb(90, 29, 185, 84) else Color.argb(95, 245, 158, 11)
        }
        val core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
        }
        c.drawCircle(cx, cy, 11f, halo)
        c.drawCircle(cx, cy, 6.5f, core)
        val icon = Icon.createWithBitmap(bmp)
        if (playing) cachedTrackerPlaying = icon else cachedTrackerPaused = icon
        return icon
    }

    private fun formatTimeShort(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hr = totalSec / 3600L
        val min = (totalSec % 3600L) / 60L
        val sec = totalSec % 60L
        return if (hr > 0L) String.format("%d:%02d:%02d", hr, min, sec)
        else String.format("%d:%02d", min, sec)
    }

    private fun buildCenteredTitle(title: String, artist: String): CharSequence {
        val raw = if (artist.isNotBlank() && title.length <= 22) "$title · $artist" else title
        return SpannableString(raw).apply {
            setSpan(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun buildKaraokeSubtitle(
        isPlaying: Boolean,
        activeLine: LyricLine?,
        activeWordIdx: Int,
        nextLineText: String,
        artist: String,
        qualityBadge: String,
        nextTrackTitle: String
    ): CharSequence {
        if (isPlaying && activeLine != null && activeLine.words.isNotEmpty()) {
            val words = activeLine.words
            val firstLine = words.joinToString(" ") { it.text }
            val secondLine = nextLineText.replace(Regex("\\s+"), " ").trim()
            val combined = if (secondLine.isNotEmpty()) "$firstLine\n$secondLine" else firstLine
            val sb = SpannableString(combined)
            sb.setSpan(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), 0, sb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

            val clampedActive = activeWordIdx.coerceIn(0, words.lastIndex)
            var offset = 0
            for (i in words.indices) {
                val end = offset + words[i].text.length
                when {
                    i == clampedActive -> {
                        sb.setSpan(ForegroundColorSpan(Color.parseColor("#4ADE80")), offset, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(StyleSpan(Typeface.BOLD), offset, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    i < clampedActive -> {
                        sb.setSpan(ForegroundColorSpan(Color.parseColor("#E4E4E7")), offset, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    else -> {
                        sb.setSpan(ForegroundColorSpan(Color.parseColor("#9CA3AF")), offset, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                offset = end + 1
            }
            if (secondLine.isNotEmpty()) {
                val secondStart = firstLine.length + 1
                sb.setSpan(ForegroundColorSpan(Color.parseColor("#71717A")), secondStart, sb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            return sb
        }

        val fallback = when {
            !isPlaying && nextTrackTitle.isNotBlank() -> "Dijeda · Berikutnya: $nextTrackTitle"
            !isPlaying && artist.isNotBlank() -> "Dijeda · $artist"
            !isPlaying -> "Dijeda"
            nextLineText.isNotBlank() -> nextLineText
            nextTrackTitle.isNotBlank() -> "Berikutnya: $nextTrackTitle"
            artist.isNotBlank() -> "$artist · $qualityBadge"
            else -> qualityBadge
        }
        return SpannableString(fallback).apply {
            setSpan(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun openPlayerPendingIntent(): PendingIntent {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_player", true)
        }
        return PendingIntent.getActivity(
            context,
            10,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun serviceActionPendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(context, EnwavePlaybackService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    data class RenderInput(
        val title: String,
        val artist: String,
        val qualityBadge: String,
        val isPlaying: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        val waveFrame: Int,
        val activeLine: LyricLine?,
        val activeWordIdx: Int,
        val nextLineText: String,
        val prevTrackTitle: String,
        val nextTrackTitle: String,
        val circularArtPlaying: Bitmap?,
        val circularArtPaused: Bitmap?,
        val rawArtBitmap: Bitmap?
    )

    fun buildNotification(input: RenderInput, legacySession: MediaSessionCompat?): Notification {
        return if (Build.VERSION.SDK_INT >= 36) {
            buildOriginIslandNotificationSdk36(input)
        } else {
            buildLegacyMediaNotification(input, legacySession)
        }
    }

    @RequiresApi(36)
    private fun buildOriginIslandNotificationSdk36(input: RenderInput): Notification {
        val contentPi = openPlayerPendingIntent()
        val prevPi = serviceActionPendingIntent(EnwavePlaybackService.ACTION_PREV, 11)
        val playPausePi = serviceActionPendingIntent(EnwavePlaybackService.ACTION_PLAY_PAUSE, 12)
        val nextPi = serviceActionPendingIntent(EnwavePlaybackService.ACTION_NEXT, 13)

        val durSec = (input.durationMs / 1000L).toInt().coerceAtLeast(1)
        val posSec = (input.positionMs / 1000L).toInt().coerceIn(0, durSec)
        val elapsedStr = formatTimeShort(input.positionMs)
        val totalStr = if (input.durationMs > 0L) formatTimeShort(input.durationMs) else "LIVE"

        val capsuleText = if (input.isPlaying) {
            CAPSULE_EQ_FRAMES[input.waveFrame % CAPSULE_EQ_FRAMES.size]
        } else {
            "▪ ▪ ▪ ▪ ▪"
        }

        val extras = Bundle().apply {
            putBoolean("android.requestPromotedOngoing", true)
        }

        val playedLen = posSec.coerceAtLeast(1)
        val remLen = (durSec - posSec).coerceAtLeast(0)
        val progressStyle = Notification.ProgressStyle()
            .addProgressSegment(
                Notification.ProgressStyle.Segment(playedLen).apply {
                    setColor(if (input.isPlaying) Color.parseColor("#1DB954") else Color.parseColor("#F59E0B"))
                }
            )
        if (remLen > 0) {
            progressStyle.addProgressSegment(
                Notification.ProgressStyle.Segment(remLen).apply {
                    setColor(Color.parseColor("#27272A"))
                }
            )
        }
        progressStyle
            .setProgress(posSec)
            .setProgressStartIcon(createTimeStampIcon(elapsedStr, isElapsed = true))
            .setProgressEndIcon(createTimeStampIcon(totalStr, isElapsed = false))
            .setProgressTrackerIcon(getTrackerKnobIcon(input.isPlaying))
            .setStyledByProgress(false)

        val prevLabel = if (input.prevTrackTitle.isNotBlank()) {
            "‹ ${MetadataSanitizer.shortTrackButtonLabel(input.prevTrackTitle)}"
        } else {
            "‹ Prev"
        }
        val playLabel = if (input.isPlaying) "Jeda" else "Putar"
        val nextLabel = if (input.nextTrackTitle.isNotBlank()) {
            "${MetadataSanitizer.shortTrackButtonLabel(input.nextTrackTitle)} ›"
        } else {
            "Next ›"
        }

        val prevAction = Notification.Action.Builder(
            Icon.createWithResource(context, android.R.drawable.ic_media_previous),
            prevLabel,
            prevPi
        ).build()
        val playPauseAction = Notification.Action.Builder(
            Icon.createWithResource(
                context,
                if (input.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            ),
            playLabel,
            playPausePi
        ).build()
        val nextAction = Notification.Action.Builder(
            Icon.createWithResource(context, android.R.drawable.ic_media_next),
            nextLabel,
            nextPi
        ).build()

        val titleSpan = buildCenteredTitle(input.title, input.artist)
        val subtitleSpan = buildKaraokeSubtitle(
            isPlaying = input.isPlaying,
            activeLine = input.activeLine,
            activeWordIdx = input.activeWordIdx,
            nextLineText = input.nextLineText,
            artist = input.artist,
            qualityBadge = input.qualityBadge,
            nextTrackTitle = input.nextTrackTitle
        )
        val rightWaveform = createTopRightWaveformBitmap(input.isPlaying, input.waveFrame)
        val headerSubText = if (input.title.length > 22 && input.artist.isNotBlank()) {
            "${input.qualityBadge} · ${input.artist}"
        } else {
            input.qualityBadge
        }

        fun buildWith(useCircularArtIcon: Boolean): Notification {
            val b = Notification.Builder(context, CHANNEL_ID_ISLAND)
                .setContentTitle(titleSpan)
                .setContentText(subtitleSpan)
                .setSubText(headerSubText)
                .setShortCriticalText(capsuleText)
                .setContentIntent(contentPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setColorized(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setExtras(extras)
                .setStyle(progressStyle)
                .addAction(prevAction)
                .addAction(playPauseAction)
                .addAction(nextAction)

            val circ = if (input.isPlaying) input.circularArtPlaying else input.circularArtPaused
            if (useCircularArtIcon && circ != null) {
                b.setSmallIcon(Icon.createWithBitmap(circ))
                b.setLargeIcon(rightWaveform)
            } else {
                b.setSmallIcon(R.drawable.ic_enwave_notif)
                b.setLargeIcon(input.rawArtBitmap ?: rightWaveform)
            }
            return b.build()
        }

        var notif = buildWith(useCircularArtIcon = true)
        if (!notif.hasPromotableCharacteristics()) {
            notif = buildWith(useCircularArtIcon = false)
        }
        return notif
    }

    private fun buildLegacyMediaNotification(
        input: RenderInput,
        legacySession: MediaSessionCompat?
    ): Notification {
        val contentPi = openPlayerPendingIntent()
        legacySession?.setSessionActivity(contentPi)

        val prevPi = serviceActionPendingIntent(EnwavePlaybackService.ACTION_PREV, 1)
        val playPausePi = serviceActionPendingIntent(EnwavePlaybackService.ACTION_PLAY_PAUSE, 2)
        val nextPi = serviceActionPendingIntent(EnwavePlaybackService.ACTION_NEXT, 3)

        val builder = NotificationCompat.Builder(context, CHANNEL_ID_LEGACY)
            .setSmallIcon(R.drawable.ic_enwave_notif)
            .setContentTitle(input.title)
            .setContentText(
                input.activeLine?.text?.takeIf { input.isPlaying && it.isNotBlank() }
                    ?: input.artist.ifBlank { "ENWave" }
            )
            .setContentIntent(contentPi)
            .setOngoing(input.isPlaying)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setColorized(true)
            .setColor(Color.parseColor("#09090B"))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .addAction(android.R.drawable.ic_media_previous, "Prev", prevPi)
            .addAction(
                if (input.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (input.isPlaying) "Jeda" else "Putar",
                playPausePi
            )
            .addAction(android.R.drawable.ic_media_next, "Next", nextPi)

        if (legacySession != null) {
            builder.setStyle(
                MediaStyle()
                    .setMediaSession(legacySession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
        }
        (input.rawArtBitmap ?: getOrCreateFallbackArtwork()).let { builder.setLargeIcon(it) }
        return builder.build()
    }
}
