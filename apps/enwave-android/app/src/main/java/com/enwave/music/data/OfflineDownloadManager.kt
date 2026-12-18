package com.enwave.music.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.enwave.music.model.DownloadProgress
import com.enwave.music.model.DownloadStatus
import com.enwave.music.model.OfflineTrackRecord
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

class OfflineDownloadManager(
    private val context: Context,
    private val db: EnwaveDatabase,
    private val api: MusicApiRepository
) {
    companion object {
        const val PUBLIC_SUBDIR = "ENWave"

        fun isTrackDownloadable(track: TrackItem): Boolean {
            if (track.isLive) return false
            if (track.source == TrackSource.RADIO_FLAC || track.source == TrackSource.YOUTUBE) return false
            val url = resolveDownloadUrl(track)
            return !url.isNullOrBlank()
        }

        fun resolveDownloadUrl(track: TrackItem): String? {
            if (track.isLive) return null
            val explicit = track.downloadUrl?.trim()?.takeIf { it.startsWith("http") }
            if (explicit != null) return explicit
            return when (track.source) {
                TrackSource.ARCHIVE_FLAC, TrackSource.AUDIUS ->
                    track.streamUrl.trim().takeIf { it.startsWith("http") }
                else -> null
            }
        }

        fun buildSafeFileName(track: TrackItem, ext: String): String {
            val cleanArtist = track.artist.trim()
                .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
            val cleanTitle = track.title.trim()
                .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
            val base = when {
                cleanArtist.isNotEmpty() && cleanTitle.isNotEmpty() && !MetadataSanitizer.isJunkArtistName(cleanArtist) ->
                    "$cleanArtist - $cleanTitle"
                cleanTitle.isNotEmpty() -> cleanTitle
                else -> track.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            }.take(90).trim().trimEnd('.')
            val safeBase = base.ifBlank { "enwave_track" }
            return "$safeBase.$ext"
        }

        fun mimeTypeForExt(ext: String): String = when (ext.lowercase()) {
            "flac" -> "audio/flac"
            "m4a" -> "audio/mp4"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            else -> "audio/mpeg"
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _downloads = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadProgress>> = _downloads.asStateFlow()

    private val _offlineRecords = MutableStateFlow<List<OfflineTrackRecord>>(emptyList())
    val offlineRecords: StateFlow<List<OfflineTrackRecord>> = _offlineRecords.asStateFlow()

    private val offlineCache = ConcurrentHashMap<String, OfflineTrackRecord>()

    init {
        scope.launch { refreshOfflineList() }
    }

    fun refreshOfflineList() {
        val list = db.listOfflineTracks()
        offlineCache.clear()
        list.forEach { offlineCache[it.track.id] = it }
        _offlineRecords.value = list
    }

    fun getCachedOfflineTrack(trackId: String): OfflineTrackRecord? {
        val rec = offlineCache[trackId] ?: return null
        // Fast check for file paths; content:// URIs are validated lazily or on MediaStore error
        if (!rec.localFilePath.startsWith("content://") && !File(rec.localFilePath).exists()) {
            offlineCache.remove(trackId)
            scope.launch { db.deleteOfflineTrack(trackId); refreshOfflineList() }
            return null
        }
        return rec
    }

    fun evictBrokenOfflineTrack(trackId: String) {
        offlineCache.remove(trackId)
        scope.launch {
            db.deleteOfflineTrack(trackId)
            refreshOfflineList()
        }
    }

    fun isDownloaded(trackId: String): Boolean = getCachedOfflineTrack(trackId) != null || db.getOfflineTrack(trackId) != null

    fun deleteDownload(trackId: String) {
        offlineCache.remove(trackId)
        scope.launch {
            db.deleteOfflineTrack(trackId)
            refreshOfflineList()
        }
        _downloads.update { it - trackId }
    }

    private data class DownloadTarget(
        val outputStream: OutputStream,
        val mediaUri: Uri?,
        val file: File?,
        val storedPath: String,
        val streamUriString: String
    )

    private fun openDownloadTarget(fileName: String, ext: String): DownloadTarget {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeTypeForExt(ext))
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$PUBLIC_SUBDIR")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Gagal membuat file di Download/$PUBLIC_SUBDIR")
            val os = resolver.openOutputStream(uri)
                ?: run {
                    try { resolver.delete(uri, null, null) } catch (_: Throwable) {}
                    throw IllegalStateException("Gagal membuka stream tulis di Download/$PUBLIC_SUBDIR")
                }
            return DownloadTarget(
                outputStream = os,
                mediaUri = uri,
                file = null,
                storedPath = uri.toString(),
                streamUriString = uri.toString()
            )
        } else {
            @Suppress("DEPRECATION")
            val publicDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                PUBLIC_SUBDIR
            )
            val dir = if (publicDir.exists() || publicDir.mkdirs()) {
                publicDir
            } else {
                File(context.filesDir, "downloads").apply { mkdirs() }
            }
            val outFile = File(dir, fileName)
            return DownloadTarget(
                outputStream = FileOutputStream(outFile),
                mediaUri = null,
                file = outFile,
                storedPath = outFile.absolutePath,
                streamUriString = outFile.toURI().toString()
            )
        }
    }

    fun startDownload(track: TrackItem) {
        val targetUrl = resolveDownloadUrl(track)
        if (targetUrl.isNullOrBlank()) {
            _downloads.update {
                it + (track.id to DownloadProgress(
                    trackId = track.id,
                    title = track.title,
                    status = DownloadStatus.FAILED,
                    error = "Lagu ini hanya tersedia untuk streaming"
                ))
            }
            return
        }

        if (_downloads.value[track.id]?.status == DownloadStatus.DOWNLOADING) return
        if (db.getOfflineTrack(track.id) != null) {
            refreshOfflineList()
            _downloads.update {
                it + (track.id to DownloadProgress(
                    trackId = track.id,
                    title = track.title,
                    status = DownloadStatus.COMPLETED
                ))
            }
            return
        }

        _downloads.update {
            it + (track.id to DownloadProgress(track.id, track.title, DownloadStatus.QUEUED))
        }

        scope.launch {
            var target: DownloadTarget? = null
            try {
                val safeId = track.id.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(60)
                val ext = track.fileExt?.lowercase()?.takeIf { it in listOf("flac", "mp3", "m4a", "wav", "ogg") } ?: "mp3"
                val fileName = buildSafeFileName(track, ext)

                val req = Request.Builder()
                    .url(targetUrl)
                    .header("User-Agent", "ENWave/4.2 (Android Native Audio)")
                    .build()

                api.okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw IllegalStateException("Respons kosong")
                    val totalBytes = body.contentLength().takeIf { it > 0L }

                    _downloads.update {
                        it + (track.id to DownloadProgress(
                            trackId = track.id,
                            title = track.title,
                            status = DownloadStatus.DOWNLOADING,
                            bytesDownloaded = 0L,
                            totalBytes = totalBytes
                        ))
                    }

                    target = openDownloadTarget(fileName, ext)
                    val activeTarget = target!!

                    var downloaded = 0L
                    var lastReport = 0L
                    body.byteStream().use { input ->
                        activeTarget.outputStream.use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read == -1) break
                                output.write(buf, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastReport >= 180L) {
                                    lastReport = now
                                    _downloads.update {
                                        it + (track.id to DownloadProgress(
                                            trackId = track.id,
                                            title = track.title,
                                            status = DownloadStatus.DOWNLOADING,
                                            bytesDownloaded = downloaded,
                                            totalBytes = totalBytes
                                        ))
                                    }
                                }
                            }
                            output.flush()
                        }
                    }

                    // Finalize MediaStore entry so it immediately appears in Download/ENWave/
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && activeTarget.mediaUri != null) {
                        val doneValues = ContentValues().apply {
                            put(MediaStore.Downloads.IS_PENDING, 0)
                        }
                        context.contentResolver.update(activeTarget.mediaUri, doneValues, null, null)
                    }

                    // Cache artwork privately so Download/ENWave/ stays clean with audio files only
                    var localArtPath: String? = null
                    val artUrl = track.artworkUrl
                    if (!artUrl.isNullOrBlank() && artUrl.startsWith("http")) {
                        try {
                            val artDir = File(context.filesDir, "artwork_cache").apply { mkdirs() }
                            val artFile = File(artDir, "${safeId}_art.jpg")
                            val artReq = Request.Builder().url(artUrl).build()
                            api.okHttpClient.newCall(artReq).execute().use { artResp ->
                                if (artResp.isSuccessful) {
                                    artResp.body?.bytes()?.let { bytes ->
                                        artFile.writeBytes(bytes)
                                        localArtPath = artFile.absolutePath
                                    }
                                }
                            }
                        } catch (_: Throwable) {}
                    }

                    // Cache synced lyrics for offline playback
                    val lyrics = try {
                        api.fetchLyrics(track.title, track.artist, track.durationMs)?.syncedLyrics
                    } catch (_: Throwable) {
                        null
                    }

                    val offlineTrack = track.copy(
                        source = TrackSource.OFFLINE,
                        streamUrl = activeTarget.streamUriString,
                        artworkUrl = localArtPath?.let { File(it).toURI().toString() } ?: track.artworkUrl,
                        formatLabel = if (ext == "flac") "Offline FLAC" else "Offline HD",
                        fileExt = ext
                    )

                    val record = OfflineTrackRecord(
                        track = offlineTrack,
                        localFilePath = activeTarget.storedPath,
                        localArtworkPath = localArtPath,
                        syncedLyrics = lyrics,
                        fileSizeBytes = downloaded,
                        downloadedAt = System.currentTimeMillis()
                    )
                    db.saveOfflineTrack(record)
                    refreshOfflineList()

                    _downloads.update {
                        it + (track.id to DownloadProgress(
                            trackId = track.id,
                            title = track.title,
                            status = DownloadStatus.COMPLETED,
                            bytesDownloaded = downloaded,
                            totalBytes = downloaded
                        ))
                    }
                }
            } catch (t: Throwable) {
                // Clean up incomplete file/MediaStore entry
                target?.let { active ->
                    if (active.mediaUri != null) {
                        try { context.contentResolver.delete(active.mediaUri, null, null) } catch (_: Throwable) {}
                    }
                    active.file?.let { f ->
                        try { if (f.exists()) f.delete() } catch (_: Throwable) {}
                    }
                }
                _downloads.update {
                    it + (track.id to DownloadProgress(
                        trackId = track.id,
                        title = track.title,
                        status = DownloadStatus.FAILED,
                        error = t.message ?: "Gagal mengunduh"
                    ))
                }
            }
        }
    }
}
