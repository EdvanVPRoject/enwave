package com.enwave.music.data

import com.enwave.music.EnwaveApplication
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/**
 * Receives Bluetooth Wearable Data Layer messages from Xiaomi Watch 2 (Wear OS)
 * even when ENWave UI is in background or the phone screen is off.
 */
class EnwaveWearListenerService : WearableListenerService() {
    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path == WearSyncBridge.PATH_CMD) {
            val payload = String(messageEvent.data, Charsets.UTF_8)
            EnwaveApplication.instance.wearSync.handleWatchCommand(payload)
        } else {
            super.onMessageReceived(messageEvent)
        }
    }
}
