package com.enwave.music.data

import android.content.Context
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

class OfflineDownloadManager(
    private val context: Context,
    private val db: EnwaveDatabase,
    private val api: MusicApiRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _downloads = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadProgress>> = _downloads.asStateFlow()

    private val _offlineRecords = MutableStateFlow<List<OfflineTrackRecord>>(emptyList())
    val offlineRecords: StateFlow<List<OfflineTrackRecord>> = _offlineRecords.asStateFlow()

    init {
        refreshOfflineList()
    }

    fun refreshOfflineList() {
        _offlineRecords.value = db.listOfflineTracks()
    }

    fun isDownloaded(trackId: String): Boolean = db.getOfflineTrack(trackId) != null

    fun deleteDownload(trackId: String) {
        db.deleteOfflineTrack(trackId)
        _downloads.update { it - trackId }
        refreshOfflineList()
    }

    fun startDownload(track: TrackItem) {
        val targetUrl = track.downloadUrl
            ?: if (track.source == TrackSource.ARCHIVE_FLAC) track.streamUrl else null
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

        _downloads.update {
            it + (track.id to DownloadProgress(track.id, track.title, DownloadStatus.QUEUED))
        }

        scope.launch {
            try {
                val dir = File(context.filesDir, "downloads").apply { mkdirs() }
                val safeId = track.id.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(60)
                val ext = track.fileExt?.lowercase()?.takeIf { it in listOf("flac", "mp3", "m4a", "wav", "ogg") } ?: "mp3"
                val outFile = File(dir, "$safeId.$ext")

                val req = Request.Builder()
                    .url(targetUrl)
                    .header("User-Agent", "ENWave/4.0 (Android Native Audio)")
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

                    var downloaded = 0L
                    var lastReport = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(outFile).use { output ->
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

                    // Download artwork if available
                    var localArtPath: String? = null
                    val artUrl = track.artworkUrl
                    if (!artUrl.isNullOrBlank() && artUrl.startsWith("http")) {
                        try {
                            val artFile = File(dir, "${safeId}_art.jpg")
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
                        streamUrl = outFile.toURI().toString(),
                        artworkUrl = localArtPath?.let { File(it).toURI().toString() } ?: track.artworkUrl,
                        formatLabel = if (ext == "flac") "Offline FLAC" else "Offline HD",
                        fileExt = ext
                    )

                    val record = OfflineTrackRecord(
                        track = offlineTrack,
                        localFilePath = outFile.absolutePath,
                        localArtworkPath = localArtPath,
                        syncedLyrics = lyrics,
                        fileSizeBytes = outFile.length(),
                        downloadedAt = System.currentTimeMillis()
                    )
                    db.saveOfflineTrack(record)
                    refreshOfflineList()

                    _downloads.update {
                        it + (track.id to DownloadProgress(
                            trackId = track.id,
                            title = track.title,
                            status = DownloadStatus.COMPLETED,
                            bytesDownloaded = outFile.length(),
                            totalBytes = outFile.length()
                        ))
                    }
                }
            } catch (t: Throwable) {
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
