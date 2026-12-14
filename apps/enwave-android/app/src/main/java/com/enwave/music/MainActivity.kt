package com.enwave.music

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.enwave.music.ui.EnwaveApp
import com.enwave.music.ui.EnwaveViewModel
import com.enwave.music.ui.theme.EnwaveTheme

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "ENWaveMain"
    }

    private val viewModel: EnwaveViewModel by viewModels()

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Granted or denied; service handles safely either way */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(Color.BLACK)
        )
        super.onCreate(savedInstanceState)
        applyHighRefreshRate(true)
        requestNotificationPermissionIfNeeded()
        handleIncomingIntent(intent)

        setContent {
            EnwaveTheme {
                EnwaveApp(
                    viewModel = viewModel,
                    onMoveToBackground = { moveTaskToBack(true) }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra("open_player", false) == true) {
            viewModel.setPlayerExpanded(true)
        }
    }

    override fun onResume() {
        super.onResume()
        applyHighRefreshRate(true)
    }

    override fun onPause() {
        super.onPause()
        applyHighRefreshRate(false)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun applyHighRefreshRate(enable: Boolean) {
        try {
            if (Build.VERSION.SDK_INT >= 35) {
                window.setFrameRateBoostOnTouchEnabled(true)
                window.setFrameRatePowerSavingsBalanced(!enable)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val attrs = window.attributes
                if (enable) {
                    val curMode = display?.mode
                    val best = display?.supportedModes
                        ?.filter {
                            curMode == null ||
                                (it.physicalWidth == curMode.physicalWidth && it.physicalHeight == curMode.physicalHeight)
                        }
                        ?.maxByOrNull { it.refreshRate }
                    if (best != null && best.refreshRate >= 90f) {
                        attrs.preferredDisplayModeId = best.modeId
                        attrs.preferredRefreshRate = best.refreshRate
                    } else {
                        attrs.preferredRefreshRate = 120f
                    }
                } else {
                    attrs.preferredDisplayModeId = 0
                    attrs.preferredRefreshRate = 0f
                }
                window.attributes = attrs
            }
        } catch (t: Throwable) {
            Log.w(TAG, "applyHighRefreshRate skipped", t)
        }
    }
}
