package com.elderradio.app.player

import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.elderradio.app.data.model.RadioStation
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlaybackUiState(
    val currentStation: RadioStation? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isReconnecting: Boolean = false,
    val isNetworkAvailable: Boolean = true,
    val statusBanner: String? = null,
    val sleepRemainingMinutes: Int = 0
)

class RadioPlayerController(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _state = MutableStateFlow(PlaybackUiState(isNetworkAvailable = checkNetworkNow()))
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingStation: RadioStation? = null

    private var reconnectJob: Job? = null
    private var reconnectAttempts = 0
    private var shouldResumeOnNetworkBack = false

    private var sleepJob: Job? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope.launch(Dispatchers.Main) {
                _state.update { it.copy(isNetworkAvailable = true, statusBanner = null) }
                if (shouldResumeOnNetworkBack) {
                    shouldResumeOnNetworkBack = false
                    _state.value.currentStation?.let { playStation(it, isRetry = true) }
                }
            }
        }

        override fun onLost(network: Network) {
            scope.launch(Dispatchers.Main) {
                val online = checkNetworkNow()
                if (!online) {
                    if (_state.value.isPlaying || _state.value.isBuffering) {
                        shouldResumeOnNetworkBack = true
                    }
                    _state.update {
                        it.copy(
                            isNetworkAvailable = false,
                            isBuffering = false,
                            isReconnecting = false,
                            statusBanner = "当前没有连接网络，请打开 Wi-Fi 或移动数据"
                        )
                    }
                }
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update {
                it.copy(
                    isPlaying = isPlaying,
                    isReconnecting = if (isPlaying) false else it.isReconnecting,
                    statusBanner = if (isPlaying) null else it.statusBanner
                )
            }
            if (isPlaying) {
                reconnectAttempts = 0
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _state.update { it.copy(isBuffering = true) }
                }
                Player.STATE_READY -> {
                    reconnectAttempts = 0
                    _state.update { it.copy(isBuffering = false, isReconnecting = false, statusBanner = null) }
                }
                Player.STATE_ENDED, Player.STATE_IDLE -> {
                    _state.update { it.copy(isBuffering = false) }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val online = checkNetworkNow()
            if (!online) {
                shouldResumeOnNetworkBack = true
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        isReconnecting = false,
                        isNetworkAvailable = false,
                        statusBanner = "当前没有连接网络，请打开 Wi-Fi 或移动数据"
                    )
                }
                return
            }

            if (reconnectAttempts < 3) {
                reconnectAttempts++
                scheduleReconnect()
            } else {
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        isReconnecting = false,
                        statusBanner = "该电台暂时无法连接，请点“下一台”试试其他台"
                    )
                }
            }
        }
    }

    fun connect() {
        runCatching { connectivityManager?.registerDefaultNetworkCallback(networkCallback) }

        runCatching {
            val token = SessionToken(context, ComponentName(context, RadioPlaybackService::class.java))
            val future = MediaController.Builder(context, token).buildAsync()
            controllerFuture = future
            future.addListener({
                val mc = runCatching { future.get() }.getOrNull() ?: return@addListener
                controller = mc
                mc.addListener(playerListener)
                _state.update {
                    it.copy(
                        isPlaying = mc.isPlaying,
                        isBuffering = mc.playbackState == Player.STATE_BUFFERING
                    )
                }
                pendingStation?.let {
                    pendingStation = null
                    playStation(it)
                }
            }, ContextCompat.getMainExecutor(context))
        }
    }

    fun playStation(station: RadioStation, isRetry: Boolean = false) {
        reconnectJob?.cancel()
        if (!isRetry) reconnectAttempts = 0

        if (!checkNetworkNow()) {
            shouldResumeOnNetworkBack = true
            _state.update {
                it.copy(
                    currentStation = station,
                    isPlaying = false,
                    isBuffering = false,
                    isNetworkAvailable = false,
                    statusBanner = "当前没有连接网络，请打开 Wi-Fi 或移动数据"
                )
            }
            return
        }

        _state.update {
            it.copy(
                currentStation = station,
                isBuffering = true,
                isReconnecting = isRetry,
                isNetworkAvailable = true,
                statusBanner = if (isRetry) "信号波动，正在为您自动重新连接…" else null
            )
        }

        val mc = controller
        if (mc == null) {
            pendingStation = station
            return
        }

        val mediaItem = MediaItem.Builder()
            .setMediaId(station.id)
            .setUri(station.streamUrl)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(station.name)
                    .setArtist("${station.freq} · ${station.desc}")
                    .build()
            )
            .build()

        mc.setMediaItem(mediaItem)
        mc.prepare()
        mc.play()
    }

    fun togglePlayPause(fallbackStation: RadioStation?) {
        val mc = controller
        val current = _state.value.currentStation ?: fallbackStation
        if (mc == null) {
            if (current != null) playStation(current)
            return
        }
        if (mc.isPlaying || _state.value.isBuffering) {
            reconnectJob?.cancel()
            shouldResumeOnNetworkBack = false
            mc.pause()
            _state.update { it.copy(isPlaying = false, isBuffering = false, isReconnecting = false) }
        } else if (current != null) {
            playStation(current)
        }
    }

    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        if (minutes <= 0) {
            _state.update { it.copy(sleepRemainingMinutes = 0) }
            return
        }
        _state.update { it.copy(sleepRemainingMinutes = minutes) }
        sleepJob = scope.launch {
            var remaining = minutes
            while (remaining > 0) {
                delay(60_000L)
                remaining--
                _state.update { it.copy(sleepRemainingMinutes = remaining) }
            }
            controller?.pause()
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    sleepRemainingMinutes = 0,
                    statusBanner = "定时时间已到，已自动停止播放"
                )
            }
        }
    }

    private fun scheduleReconnect() {
        val station = _state.value.currentStation ?: return
        reconnectJob?.cancel()
        _state.update {
            it.copy(
                isReconnecting = true,
                isBuffering = true,
                statusBanner = "信号波动，正在第 $reconnectAttempts 次自动重连…"
            )
        }
        reconnectJob = scope.launch {
            delay(2_000L * reconnectAttempts)
            playStation(station, isRetry = true)
        }
    }

    private fun checkNetworkNow(): Boolean {
        return runCatching {
            val cm = connectivityManager ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }

    fun release() {
        reconnectJob?.cancel()
        sleepJob?.cancel()
        runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
        runCatching { controller?.removeListener(playerListener) }
        runCatching { controllerFuture?.let { MediaController.releaseFuture(it) } }
        controller = null
        controllerFuture = null
    }
}
