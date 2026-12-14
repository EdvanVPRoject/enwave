package com.enwave.music.wear

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

data class WatchTrackItem(
    val id: String,
    val title: String,
    val artist: String,
    val queueIndex: Int = -1
)

data class WatchPlaybackState(
    val connectedPhoneName: String? = null,
    val trackId: String = "",
    val title: String = "ENWave",
    val artist: String = "Menghubungkan ke HP…",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isFavorite: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val currentIndex: Int = -1,
    val volumePercent: Int = 50,
    val queue: List<WatchTrackItem> = emptyList(),
    val favorites: List<WatchTrackItem> = emptyList(),
    val history: List<WatchTrackItem> = emptyList(),
    val updatedAt: Long = 0L
)

object WatchSyncRepository {
    private const val TAG = "ENWaveWatchSync"
    const val PATH_STATE = "/enwave/state"
    const val PATH_CMD = "/enwave/cmd"
    const val KEY_PAYLOAD = "payload"

    private val _state = MutableStateFlow(WatchPlaybackState())
    val state: StateFlow<WatchPlaybackState> = _state.asStateFlow()

    fun refreshConnectionAndSync(context: Context) {
        val appCtx = context.applicationContext
        // 1. Check connected Bluetooth phone node(s)
        Wearable.getNodeClient(appCtx).connectedNodes
            .addOnSuccessListener { nodes ->
                val phoneName = nodes.firstOrNull()?.displayName
                _state.update {
                    it.copy(
                        connectedPhoneName = phoneName,
                        artist = if (it.trackId.isEmpty() && phoneName != null) {
                            "Terhubung: $phoneName"
                        } else if (it.trackId.isEmpty() && phoneName == null) {
                            "HP tidak terhubung (Bluetooth)"
                        } else {
                            it.artist
                        }
                    )
                }
                if (nodes.isNotEmpty()) {
                    sendCommand(appCtx, "request_sync")
                }
            }
            .addOnFailureListener { e ->
                Log.w(TAG, "Node lookup failed", e)
            }

        // 2. Also read latest persisted DataItem in case phone pushed while watch was asleep
        Wearable.getDataClient(appCtx).dataItems
            .addOnSuccessListener { buffer ->
                try {
                    for (item in buffer) {
                        if (item.uri.path == PATH_STATE) {
                            val payload = DataMapItem.fromDataItem(item).dataMap.getString(KEY_PAYLOAD)
                            if (!payload.isNullOrBlank()) {
                                applyStatePayload(payload)
                            }
                        }
                    }
                } finally {
                    buffer.release()
                }
            }
    }

    fun applyStatePayload(rawJson: String) {
        try {
            val obj = JSONObject(rawJson)
            val queue = mutableListOf<WatchTrackItem>()
            obj.optJSONArray("queue")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    queue.add(
                        WatchTrackItem(
                            id = o.optString("id", ""),
                            title = o.optString("title", "Tanpa Judul"),
                            artist = o.optString("artist", "Artis"),
                            queueIndex = o.optInt("index", -1)
                        )
                    )
                }
            }
            val favorites = mutableListOf<WatchTrackItem>()
            obj.optJSONArray("favorites")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    favorites.add(
                        WatchTrackItem(
                            id = o.optString("id", ""),
                            title = o.optString("title", "Tanpa Judul"),
                            artist = o.optString("artist", "Artis")
                        )
                    )
                }
            }
            val history = mutableListOf<WatchTrackItem>()
            obj.optJSONArray("history")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    history.add(
                        WatchTrackItem(
                            id = o.optString("id", ""),
                            title = o.optString("title", "Tanpa Judul"),
                            artist = o.optString("artist", "Artis")
                        )
                    )
                }
            }

            _state.update { prev ->
                prev.copy(
                    trackId = obj.optString("trackId", ""),
                    title = obj.optString("title", "ENWave"),
                    artist = obj.optString("artist", ""),
                    isPlaying = obj.optBoolean("isPlaying", false),
                    isBuffering = obj.optBoolean("isBuffering", false),
                    isFavorite = obj.optBoolean("isFavorite", false),
                    positionMs = obj.optLong("positionMs", 0L),
                    durationMs = obj.optLong("durationMs", 0L),
                    currentIndex = obj.optInt("currentIndex", -1),
                    volumePercent = obj.optInt("volumePercent", prev.volumePercent),
                    queue = queue,
                    favorites = if (favorites.isNotEmpty() || prev.favorites.isEmpty()) favorites else prev.favorites,
                    history = if (history.isNotEmpty() || prev.history.isEmpty()) history else prev.history,
                    updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to parse state payload", t)
        }
    }

    fun sendCommand(context: Context, cmd: String, extras: Map<String, Any> = emptyMap()) {
        val appCtx = context.applicationContext
        val json = JSONObject().apply {
            put("cmd", cmd)
            extras.forEach { (k, v) -> put(k, v) }
        }.toString().toByteArray(Charsets.UTF_8)

        Wearable.getNodeClient(appCtx).connectedNodes
            .addOnSuccessListener { nodes ->
                val msgClient = Wearable.getMessageClient(appCtx)
                for (node in nodes) {
                    msgClient.sendMessage(node.id, PATH_CMD, json)
                }
            }
    }
}
