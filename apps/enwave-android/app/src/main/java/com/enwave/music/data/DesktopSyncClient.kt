package com.enwave.music.data

import com.enwave.music.model.DeviceInfo
import com.enwave.music.model.DeviceKind
import com.enwave.music.model.EqSettings
import com.enwave.music.model.PlaybackState
import com.enwave.music.model.QueueEntry
import com.enwave.music.model.QueueOrigin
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

data class PendingHandoffInfo(
    val handoffId: String,
    val fromDeviceId: String?,
    val targetDeviceId: String,
    val positionMs: Long,
    val wasPlaying: Boolean
)

data class RemoteSyncSnapshot(
    val connected: Boolean = false,
    val activeOutputDeviceId: String? = null,
    val devices: List<DeviceInfo> = emptyList(),
    val currentTrack: TrackItem? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val manualQueueEntries: List<QueueEntry> = emptyList(),
    val updatedAtEpochMs: Long = 0L,
    val sessionId: String = "",
    val stateSeq: Long = 0L,
    val sessionKind: String = "standard",
    val sessionSeedLabel: String? = null,
    val recommendationMode: String = "balanced",
    val repeatMode: String = "off",
    val shuffleMode: String = "off",
    val pendingHandoff: PendingHandoffInfo? = null,
    val handoffStatusMessage: String? = null
)

class DesktopSyncClient(
    private val client: OkHttpClient,
    private val deviceId: String,
    private var deviceName: String
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _syncState = MutableStateFlow(RemoteSyncSnapshot())
    val syncState: StateFlow<RemoteSyncSnapshot> = _syncState.asStateFlow()

    @Volatile var onRemoteStateReceived: ((RemoteSyncSnapshot) -> Unit)? = null
    var onHandoffNeedsPlayer: ((String) -> Unit)? = null

    private var serverBaseUrl: String = ""
    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var isStopped: Boolean = true
    private var lastAppliedStateSeq: Long = 0L
    private var lastAppliedUpdatedAtMs: Long = 0L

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
                if (isStopped || webSocket !== this@DesktopSyncClient.webSocket) return
                lastAppliedStateSeq = 0L
                lastAppliedUpdatedAtMs = 0L
                _syncState.value = _syncState.value.copy(connected = true)
                sendRegister()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== this@DesktopSyncClient.webSocket) return
                try {
                    val root = JSONObject(text)
                    if (root.optString("type") == "STATE_SYNC") {
                        val payload = root.optJSONObject("payload") ?: return
                        val incomingSeq = payload.optLong("stateSeq", 0L)
                        val incomingUpdatedAt = payload.optLong("updatedAtEpochMs", 0L)
                        if (!DeviceHandoffLogic.shouldAcceptRemoteSync(
                                lastAppliedSeq = lastAppliedStateSeq,
                                incomingSeq = incomingSeq,
                                lastUpdatedAtMs = lastAppliedUpdatedAtMs,
                                incomingUpdatedAtMs = incomingUpdatedAt
                            )
                        ) {
                            return
                        }
                        if (incomingSeq > 0L) lastAppliedStateSeq = incomingSeq
                        if (incomingUpdatedAt > 0L) lastAppliedUpdatedAtMs = incomingUpdatedAt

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

                        val manualEntries = mutableListOf<QueueEntry>()
                        val entriesArr = payload.optJSONArray("queueEntries")
                        if (entriesArr != null) {
                            for (i in 0 until entriesArr.length()) {
                                val eo = entriesArr.optJSONObject(i) ?: continue
                                val origin = QueueOrigin.fromWire(eo.optString("origin", "manual"))
                                if (origin != QueueOrigin.MANUAL) continue
                                val trObj = eo.optJSONObject("track") ?: continue
                                val tr = TrackItem.fromJson(trObj) ?: continue
                                val eid = eo.optString("queueEntryId", "remote-$i")
                                manualEntries.add(QueueEntry(queueEntryId = eid, track = tr, origin = QueueOrigin.MANUAL))
                            }
                        } else {
                            val queueArr = payload.optJSONArray("queue")
                            if (queueArr != null) {
                                for (i in 0 until queueArr.length()) {
                                    val trObj = queueArr.optJSONObject(i) ?: continue
                                    val tr = TrackItem.fromJson(trObj) ?: continue
                                    manualEntries.add(QueueEntry(queueEntryId = "remote-$i", track = tr, origin = QueueOrigin.MANUAL))
                                }
                            }
                        }

                        val pendingObj = payload.optJSONObject("pendingHandoff")
                        val pendingHandoff = if (pendingObj != null && !payload.isNull("pendingHandoff")) {
                            PendingHandoffInfo(
                                handoffId = pendingObj.optString("handoffId", ""),
                                fromDeviceId = pendingObj.optString("fromDeviceId", "").takeIf { it.isNotBlank() && !pendingObj.isNull("fromDeviceId") },
                                targetDeviceId = pendingObj.optString("targetDeviceId", ""),
                                positionMs = pendingObj.optLong("positionMs", 0L),
                                wasPlaying = pendingObj.optBoolean("wasPlaying", false)
                            ).takeIf { it.handoffId.isNotBlank() && it.targetDeviceId.isNotBlank() }
                        } else null

                        val snap = RemoteSyncSnapshot(
                            connected = true,
                            activeOutputDeviceId = activeId,
                            devices = devices,
                            currentTrack = track,
                            isPlaying = payload.optBoolean("isPlaying", false),
                            positionMs = payload.optLong("positionMs", 0L),
                            manualQueueEntries = manualEntries,
                            updatedAtEpochMs = incomingUpdatedAt,
                            sessionId = payload.optString("sessionId", ""),
                            stateSeq = incomingSeq,
                            sessionKind = payload.optString("sessionKind", "standard"),
                            sessionSeedLabel = payload.optString("sessionSeedLabel", "").takeIf { it.isNotBlank() && !payload.isNull("sessionSeedLabel") },
                            recommendationMode = payload.optString("recommendationMode", "balanced"),
                            repeatMode = payload.optString("repeatMode", "off"),
                            shuffleMode = payload.optString("shuffleMode", "off"),
                            pendingHandoff = pendingHandoff,
                            handoffStatusMessage = payload.optString("handoffStatusMessage", "").takeIf { it.isNotBlank() && !payload.isNull("handoffStatusMessage") }
                        )
                        _syncState.value = snap
                        val handler = onRemoteStateReceived
                        if (handler != null) handler(snap)
                        else if (pendingHandoff?.targetDeviceId == deviceId) {
                            onHandoffNeedsPlayer?.invoke(pendingHandoff.handoffId)
                        }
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

    fun sendPlayTrack(track: TrackItem, kind: String, seed: String?, mode: String, origin: String) {
        val wireSafe = DeviceHandoffLogic.sanitizeTrackForWire(track)
        sendCommand(
            "PLAY_TRACK",
            JSONObject().apply {
                put("track", wireSafe.toJson())
                put("origin", origin)
                put("context", JSONObject().put("kind", kind).put("seed", seed).put("mode", mode))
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

    fun sendHandoff(targetDeviceId: String, local: PlaybackState): Boolean {
        val remote = syncState.value
        if (!remote.connected || remote.pendingHandoff != null || remote.currentTrack == null ||
            remote.activeOutputDeviceId == targetDeviceId) return false
        val sending = remote.activeOutputDeviceId == deviceId
        val elapsed = if (remote.isPlaying) (System.currentTimeMillis() - remote.updatedAtEpochMs).coerceAtLeast(0L) else 0L
        val position = if (sending) local.positionMs else remote.positionMs + elapsed
        sendCommand("PREPARE_HANDOFF", JSONObject().apply {
            put("handoffId", java.util.UUID.randomUUID().toString())
            put("targetDeviceId", targetDeviceId)
            put("positionMs", position.coerceAtLeast(0L))
            put("expectedStateSeq", remote.stateSeq)
            if (sending) {
                put("context", JSONObject().put("kind", local.sessionKind.wireValue)
                    .put("seed", local.sessionSeedLabel).put("mode", local.recommendationMode.wireValue))
                put("manualQueue", org.json.JSONArray().apply {
                    for (entry in local.upcomingManualEntries) {
                        put(JSONObject().put("origin", "manual").put("queueEntryId", entry.queueEntryId)
                            .put("track", DeviceHandoffLogic.sanitizeTrackForWire(entry.track).toJson()))
                    }
                })
            }
        })
        return true
    }

    fun resolveDesktopUrl(path: String): String {
        if (!path.startsWith("/api/")) return path
        return serverBaseUrl.removeSuffix("/ws/sync")
            .replaceFirst("wss://", "https://").replaceFirst("ws://", "http://") + path
    }

    fun sendCommitHandoff(handoffId: String, targetDeviceId: String, positionMs: Long) {
        sendCommand(
            "COMMIT_HANDOFF",
            JSONObject().apply {
                put("handoffId", handoffId)
                put("targetDeviceId", targetDeviceId)
                put("positionMs", positionMs)
            }
        )
    }

    fun sendAbortHandoff(handoffId: String, reason: String) {
        sendCommand(
            "ABORT_HANDOFF",
            JSONObject().apply {
                put("handoffId", handoffId)
                put("reason", reason)
            }
        )
    }

    fun sendEq(eq: EqSettings) {
        sendCommand("SET_EQ", eq.toJson())
    }
}
