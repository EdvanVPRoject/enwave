package com.enwave.music.data

import android.content.Context
import android.media.AudioManager
import android.util.Log
import com.enwave.music.EnwaveApplication
import com.enwave.music.model.PlaybackState
import com.enwave.music.model.TrackItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Bluetooth Wear OS Companion Bridge (Google Play Services Wearable Data Layer).
 * Syncs live Now Playing state, Queue, Favorites, and History from ENWave Phone -> Xiaomi Watch 2
 * over Bluetooth, and handles remote control commands from Xiaomi Watch 2 -> ENWave Phone.
 */
class WearSyncBridge(
    private val context: Context,
    private val db: EnwaveDatabase
) {
    companion object {
        private const val TAG = "ENWaveWearSync"
        const val PATH_STATE = "/enwave/state"
        const val PATH_CMD = "/enwave/cmd"
        private const val KEY_PAYLOAD = "payload"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastPushElapsedMs: Long = 0L

    @Volatile
    private var lastPushedSignature: String = ""
    private var lastPushedQuality: String? = null

    @Volatile
    private var lastKnownState: PlaybackState = PlaybackState()

    private val stateSeqCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private val commandDeduplicator = WearCommandDeduplicator()

    fun onPlaybackStateChanged(state: PlaybackState, force: Boolean = false) {
        lastKnownState = state
        val cur = state.currentTrack
        val sig = "${cur?.id}|${state.isPlaying}|${state.isBuffering}|${state.currentIndex}|${state.queue.size}"
        val now = System.currentTimeMillis()
        val trackChanged = sig != lastPushedSignature
        val shouldPush = force || trackChanged || state.playbackQuality != lastPushedQuality || (state.isPlaying && now - lastPushElapsedMs >= 3000L)
        if (!shouldPush) return

        lastPushedSignature = sig
        lastPushedQuality = state.playbackQuality
        lastPushElapsedMs = now
        pushSnapshotAsync(state, includeLibrary = force || trackChanged)
    }

    fun pushFullSyncNow() {
        lastPushElapsedMs = System.currentTimeMillis()
        pushSnapshotAsync(lastKnownState, includeLibrary = true)
    }

    private fun pushSnapshotAsync(state: PlaybackState, includeLibrary: Boolean) {
        scope.launch {
            try {
                val payload = buildStatePayload(state, includeLibrary = includeLibrary)
                val bytes = payload.toByteArray(Charsets.UTF_8)

                // 1. Persist latest snapshot via DataClient (survives watch sleep/reconnect)
                val req = PutDataMapRequest.create(PATH_STATE).apply {
                    dataMap.putString(KEY_PAYLOAD, payload)
                    dataMap.putLong("ts", System.currentTimeMillis())
                }.asPutDataRequest().setUrgent()
                Wearable.getDataClient(context).putDataItem(req)

                // 2. Push instant message to all connected Bluetooth watch nodes
                Wearable.getNodeClient(context).connectedNodes
                    .addOnSuccessListener { nodes ->
                        val msgClient = Wearable.getMessageClient(context)
                        for (node in nodes) {
                            msgClient.sendMessage(node.id, PATH_CMD.replace("/cmd", "/state"), bytes)
                        }
                    }
            } catch (t: Throwable) {
                Log.w(TAG, "Wear push skipped (Play Services / Bluetooth unavailable)", t)
            }
        }
    }

    private fun buildStatePayload(state: PlaybackState, includeLibrary: Boolean): String {
        val cur = state.currentTrack
        val favs = if (includeLibrary) db.listFavorites() else emptyList()
        val favIds = favs.map { it.id }.toSet()
        val isFav = cur != null && (cur.id in favIds || (!includeLibrary && db.isFavorite(cur.id)))

        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val maxVol = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
        val curVol = am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 8
        val volPct = ((curVol * 100f) / maxVol).toInt().coerceIn(0, 100)

        val root = JSONObject().apply {
            put("trackId", cur?.id ?: "")
            put("title", cur?.title ?: "Belum ada lagu")
            put("artist", cur?.artist ?: "Buka ENWave di HP atau pilih dari Pustaka")
            put("quality", state.playbackQuality.orEmpty())
            put("isPlaying", state.isPlaying)
            put("isBuffering", state.isBuffering)
            put("isFavorite", isFav)
            put("positionMs", state.positionMs)
            put("durationMs", state.durationMs)
            put("currentIndex", state.currentIndex)
            put("volumePercent", volPct)
            put("libraryIncluded", includeLibrary)
            put("stateSeq", stateSeqCounter.incrementAndGet())
            put("updatedAt", System.currentTimeMillis())

            val qArr = JSONArray()
            val startIdx = state.currentIndex.coerceAtLeast(0)
            state.queue.drop(startIdx).take(15).forEachIndexed { offset, t ->
                qArr.put(JSONObject().apply {
                    put("index", startIdx + offset)
                    put("id", t.id)
                    put("title", t.title)
                    put("artist", t.artist)
                })
            }
            put("queue", qArr)

            val favArr = JSONArray()
            favs.take(25).forEach { t ->
                favArr.put(JSONObject().apply {
                    put("id", t.id)
                    put("title", t.title)
                    put("artist", t.artist)
                })
            }
            put("favorites", favArr)

            val histArr = JSONArray()
            if (includeLibrary) {
                db.listHistory(20).forEach { entry ->
                    histArr.put(JSONObject().apply {
                        put("id", entry.track.id)
                        put("title", entry.track.title)
                        put("artist", entry.track.artist)
                    })
                }
            }
            put("history", histArr)
        }
        return root.toString()
    }

    fun handleWatchCommand(rawPayload: String) {
        scope.launch {
            try {
                val obj = JSONObject(rawPayload)
                val cmd = obj.optString("cmd", "")
                val cmdId = obj.optString("cmdId", "").takeIf { it.isNotBlank() }
                if (!commandDeduplicator.shouldProcess(cmd, cmdId, System.currentTimeMillis())) {
                    Log.d(TAG, "Deduplicated repeated watch command: $cmd ($cmdId)")
                    return@launch
                }
                val app = EnwaveApplication.instance
                val controller = app.playbackController
                Log.i(TAG, "Received watch command over Bluetooth: $cmd")

                when (cmd) {
                    "play_pause" -> {
                        if (lastKnownState.currentTrack != null) {
                            controller.togglePlayPause()
                        } else {
                            // Auto-resume last played, favorite, offline track, or cached viral catalog if idle
                            val firstTrack = db.listHistory(1).firstOrNull()?.track
                                ?: db.listFavorites().firstOrNull()
                                ?: db.listOfflineTracks().firstOrNull()?.track
                                ?: db.loadCachedCatalog("viral-id")?.tracks?.firstOrNull()
                            if (firstTrack != null) {
                                controller.playTrack(firstTrack)
                            }
                        }
                    }
                    "next" -> controller.next()
                    "prev" -> controller.previous()
                    "jump_queue" -> {
                        val idx = obj.optInt("index", -1)
                        if (idx >= 0) controller.jumpToQueueIndex(idx)
                    }
                    "toggle_favorite" -> {
                        val cur = lastKnownState.currentTrack
                        if (cur != null) {
                            val added = db.toggleFavorite(cur)
                            val vibe = RecommendationEngine.classifyTrackVibe(
                                cur.title, cur.artist, cur.category, cur.durationMs
                            )
                            db.syncFavoriteTasteSignal(cur, isFavorite = added, vibe = vibe)
                            pushFullSyncNow()
                        }
                    }
                    "vol_up" -> {
                        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
                        pushFullSyncNow()
                    }
                    "vol_down" -> {
                        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
                        pushFullSyncNow()
                    }
                    "play_track_id" -> {
                        val trackId = obj.optString("trackId", "").trim()
                        if (trackId.isNotEmpty()) {
                            val sourceList = resolveTrackListById(trackId)
                            if (sourceList != null) {
                                val (list, idx) = sourceList
                                controller.playQueue(list, idx, false)
                            }
                        }
                    }
                    "request_sync" -> pushFullSyncNow()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed handling watch command", t)
            }
        }
    }

    private fun resolveTrackListById(trackId: String): Pair<List<TrackItem>, Int>? {
        val favs = db.listFavorites()
        val favIdx = favs.indexOfFirst { it.id == trackId }
        if (favIdx >= 0) return favs to favIdx

        val hist = db.listHistory(30).map { it.track }
        val histIdx = hist.indexOfFirst { it.id == trackId }
        if (histIdx >= 0) return hist to histIdx

        val offline = db.listOfflineTracks().map { it.track }
        val offIdx = offline.indexOfFirst { it.id == trackId }
        if (offIdx >= 0) return offline to offIdx

        return null
    }
}
