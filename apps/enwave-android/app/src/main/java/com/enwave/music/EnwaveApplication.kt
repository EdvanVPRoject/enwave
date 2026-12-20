package com.enwave.music

import android.app.Application
import com.enwave.music.data.DesktopSyncClient
import com.enwave.music.data.EnwaveDatabase
import com.enwave.music.data.MusicApiRepository
import com.enwave.music.data.OfflineDownloadManager
import com.enwave.music.data.WearSyncBridge
import com.enwave.music.player.PlaybackController

class EnwaveApplication : Application() {

    lateinit var database: EnwaveDatabase
        private set
    lateinit var api: MusicApiRepository
        private set
    lateinit var downloadManager: OfflineDownloadManager
        private set
    lateinit var desktopSync: DesktopSyncClient
        private set
    lateinit var playbackController: PlaybackController
        private set
    lateinit var wearSync: WearSyncBridge
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        database = EnwaveDatabase(this)
        api = MusicApiRepository()
        downloadManager = OfflineDownloadManager(this, database, api)

        val deviceId = database.getOrCreateDeviceId()
        val settings = database.loadSettings()
        desktopSync = DesktopSyncClient(api.okHttpClient, deviceId, settings.deviceName)
        playbackController = PlaybackController(this)
        wearSync = WearSyncBridge(this, database)
        desktopSync.onHandoffNeedsPlayer = { id -> playbackController.prepareIncomingHandoff(id) }
        if (settings.desktopSyncUrl.isNotBlank()) {
            desktopSync.configure(settings.desktopSyncUrl, settings.deviceName)
        }
    }

    companion object {
        lateinit var instance: EnwaveApplication
            private set
    }
}
