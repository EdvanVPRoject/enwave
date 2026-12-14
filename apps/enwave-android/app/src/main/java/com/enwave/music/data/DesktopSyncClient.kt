package com.enwave.music.data

import com.enwave.music.model.DeviceInfo
import com.enwave.music.model.DeviceKind
import com.enwave.music.model.EqSettings
import com.enwave.music.model.TrackItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

data class RemoteSyncSnapshot(
    val connected: Boolean = false,
    val activeOutputDeviceId: String? = null,
    val devices: List<DeviceInfo> = emptyList(),
    val currentTrack: TrackItem? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L
)

class DesktopSyncClient(
    private val client: OkHttpClient,
    private val deviceId: String,
    private var deviceName: String
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _syncState = MutableStateFlow(RemoteSyncSnapshot())
    val syncState: StateFlow<RemoteSyncSnapshot> = _syncState.asStateFlow()

    var onRemoteStateReceived: ((RemoteSyncSnapshot) -> Unit)? = null

    private var serverBaseUrl: String = ""
    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var isStopped: Boolean = true

    fun configure(rawUrl: String, newDeviceName: String) {
        deviceName = newDeviceName.ifBlank { "ENWave Android" }
        val normalized = normalizeWsUrl(rawUrl)
        if (normalized == serverBaseUrl && !isStopped) {
            sendRegister()
            return
        }
        disconnect()
        serverBaseUrl = normalized
        if (serverBaseUrl.isNotEmpty()) {
            isStopped = false
            openSocket()
        }
    }

    fun disconnect() {
        isStopped = true
        reconnectJob?.cancel()
        reconnectJob = null
        try { webSocket?.close(1000, "disconnect") } catch (_: Throwable) {}
        webSocket = null
        _syncState.value = RemoteSyncSnapshot(connected = false)
    }

    private fun normalizeWsUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val withScheme = when {
            trimmed.startsWith("ws://") || trimmed.startsWith("wss://") -> trimmed
            trimmed.startsWith("http://") -> "ws://" + trimmed.removePrefix("http://")
            trimmed.startsWith("https://") -> "wss://" + trimmed.removePrefix("https://")
            else -> "ws://$trimmed"
        }
        return if (withScheme.endsWith("/ws/sync")) withScheme else "$withScheme/ws/sync"
    }

    private fun openSocket() {
        if (isStopped || serverBaseUrl.isEmpty()) return
        val req = Request.Builder().url(serverBaseUrl).build()
        webSocket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                _syncState.value = _syncState.value.copy(connected = true)
                sendRegister()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val root = JSONObject(text)
                    if (root.optString("type") == "STATE_SYNC") {
                        val payload = root.optJSONObject("payload") ?: return
                        val activeId = payload.optString("activeOutputDeviceId", "")
                            .takeIf { it.isNotEmpty() && !payload.isNull("activeOutputDeviceId") }
                        val devicesArr = payload.optJSONArray("devices")
                        val devices = mutableListOf<DeviceInfo>()
                        if (devicesArr != null) {
                            for (i in 0 until devicesArr.length()) {
                                devicesArr.optJSONObject(i)?.let { DeviceInfo.fromJson(it)?.let(devices::add) }
                            }
                        }
                        val trackObj = payload.optJSONObject("currentTrack")
                        val track = if (trackObj != null && !payload.isNull("currentTrack")) {
                            TrackItem.fromJson(trackObj)
                        } else null

                        val snap = RemoteSyncSnapshot(
                            connected = true,
                            activeOutputDeviceId = activeId,
                            devices = devices,
                            currentTrack = track,
                            isPlaying = payload.optBoolean("isPlaying", false),
                            positionMs = payload.optLong("positionMs", 0L)
                        )
                        _syncState.value = snap
                        onRemoteStateReceived?.invoke(snap)
                    }
                } catch (_: Throwable) {}
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                _syncState.value = _syncState.value.copy(connected = false)
                scheduleReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                _syncState.value = _syncState.value.copy(connected = false)
                scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (isStopped || serverBaseUrl.isEmpty()) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(5000L)
            if (!isStopped) openSocket()
        }
    }

    private fun sendCommand(type: String, payload: JSONObject? = null) {
        val ws = webSocket ?: return
        val obj = JSONObject().apply {
            put("type", type)
            if (payload != null) put("payload", payload)
        }
        try { ws.send(obj.toString()) } catch (_: Throwable) {}
    }

    fun sendRegister() {
        sendCommand(
            "REGISTER_DEVICE",
            JSONObject().apply {
                put("deviceId", deviceId)
                put("name", deviceName)
                put("kind", DeviceKind.MOBILE.wireValue)
            }
        )
    }

    fun sendPlayTrack(track: TrackItem) {
        sendCommand(
            "PLAY_TRACK",
            JSONObject().apply {
                put("track", track.toJson())
                put("deviceId", deviceId)
            }
        )
    }

    fun sendTogglePlay(isPlaying: Boolean, positionMs: Long) {
        sendCommand(
            "TOGGLE_PLAY",
            JSONObject().apply {
                put("isPlaying", isPlaying)
                put("positionMs", positionMs)
            }
        )
    }

    fun sendSeek(positionMs: Long) {
        sendCommand("SEEK", JSONObject().apply { put("positionMs", positionMs) })
    }

    fun sendHandoff(targetDeviceId: String, positionMs: Long) {
        sendCommand(
            "HANDOFF_DEVICE",
            JSONObject().apply {
                put("targetDeviceId", targetDeviceId)
                put("positionMs", positionMs)
            }
        )
    }

    fun sendEq(eq: EqSettings) {
        sendCommand("SET_EQ", eq.toJson())
    }
}
