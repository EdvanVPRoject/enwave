package com.enwave.music.wear

import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

class WatchWearListenerService : WearableListenerService() {

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path == WatchSyncRepository.PATH_STATE) {
            val payload = String(messageEvent.data, Charsets.UTF_8)
            WatchSyncRepository.applyStatePayload(payload)
        } else {
            super.onMessageReceived(messageEvent)
        }
    }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        try {
            for (event in dataEvents) {
                if (event.type == DataEvent.TYPE_CHANGED &&
                    event.dataItem.uri.path == WatchSyncRepository.PATH_STATE
                ) {
                    val payload = DataMapItem.fromDataItem(event.dataItem)
                        .dataMap
                        .getString(WatchSyncRepository.KEY_PAYLOAD)
                    if (!payload.isNullOrBlank()) {
                        WatchSyncRepository.applyStatePayload(payload)
                    }
                }
            }
        } finally {
            dataEvents.release()
        }
    }
}
