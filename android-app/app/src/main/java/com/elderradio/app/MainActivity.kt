package com.elderradio.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import com.elderradio.app.ui.RadioHomeScreen
import com.elderradio.app.ui.RadioViewModel
import com.elderradio.app.ui.theme.ElderRadioTheme

class MainActivity : ComponentActivity() {

    private val viewModel: RadioViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val locGranted = grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        viewModel.onLocationPermissionResult(locGranted)
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            viewModel.refreshSystemVolume()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_MUSIC

        requestFriendlyPermissionsOnce()

        setContent {
            val uiState by viewModel.uiState.collectAsState()
            ElderRadioTheme(
                darkTheme = uiState.isDarkTheme,
                extraLargeFont = uiState.isExtraLargeFont
            ) {
                RadioHomeScreen(
                    state = uiState,
                    onStationClick = viewModel::onStationClick,
                    onToggleFavorite = viewModel::toggleFavorite,
                    onTogglePlayPause = viewModel::togglePlayPause,
                    onPlayPrevious = viewModel::playPrevious,
                    onPlayNext = viewModel::playNext,
                    onAdjustVolume = viewModel::adjustVolume,
                    onAutoLocate = { viewModel.detectAndApplyLocation(showSuccessToast = true) },
                    onSelectRegion = viewModel::selectManualRegion,
                    onSelectSleepTimer = viewModel::setSleepTimer,
                    onToggleExtraLargeFont = viewModel::setExtraLargeFont,
                    onToggleDarkTheme = viewModel::setDarkTheme,
                    onToggleTts = viewModel::setTtsAnnounce,
                    onOnlineUpdateClick = { viewModel.checkAndUpdateOnline(silent = false) },
                    onSaveCustomCatalogUrl = viewModel::saveCustomCatalogUrlAndRefresh,
                    onOpenApkDownload = ::openDownloadUrl
                )
            }
        }
    }

    private fun openDownloadUrl(url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.refreshSystemVolume()
        runCatching {
            val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
            ContextCompat.registerReceiver(
                this,
                volumeReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
        }
    }

    override fun onStop() {
        super.onStop()
        runCatching { unregisterReceiver(volumeReceiver) }
    }

    private fun requestFriendlyPermissionsOnce() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }
}
