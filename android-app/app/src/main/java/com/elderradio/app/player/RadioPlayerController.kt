package com.elderradio.app.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.elderradio.app.data.model.RadioStation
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

/**
 * 直连进程内 ExoPlayer 的高可靠播放控制器：
 * - 0 毫秒启动播放，彻底规避跨进程 MediaController 绑定卡死在“连接中…”的问题
 * - 显式实例化 HlsMediaSource / ProgressiveMediaSource，100% 免疫 R8 混淆导致的 HLS 反射失败
 * - 12 秒缓冲超时保护 + 自动主/备流切换（HLS <-> MP3），永不死转圈
 * - 配合 RadioPlaybackService 实现熄屏后台播放、来电自动暂停、断网恢复续播、睡眠定时关闭
 */
class RadioPlayerController(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _state = MutableStateFlow(PlaybackUiState(isNetworkAvailable = checkNetworkNow()))
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private var player: ExoPlayer? = null
    private var httpDataSourceFactory: DefaultHttpDataSource.Factory? = null

    private var reconnectJob: Job? = null
    private var timeoutJob: Job? = null
    private var reconnectAttempts = 0
    private var currentStreamUrlInUse: String = ""
    private var triedAlternateUrl = false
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
                    timeoutJob?.cancel()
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
            if (isPlaying) {
                timeoutJob?.cancel()
                reconnectAttempts = 0
                _state.value.currentStation?.let {
                    RadioPlaybackService.updateNotification(context, it.name, isPlaying = true)
                }
            }
            _state.update {
                it.copy(
                    isPlaying = isPlaying,
                    isBuffering = if (isPlaying) false else it.isBuffering,
                    isReconnecting = if (isPlaying) false else it.isReconnecting,
                    statusBanner = if (isPlaying) null else it.statusBanner
                )
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _state.update { it.copy(isBuffering = true) }
                }
                Player.STATE_READY -> {
                    timeoutJob?.cancel()
                    reconnectAttempts = 0
                    val playingNow = player?.isPlaying == true
                    _state.update {
                        it.copy(
                            isPlaying = playingNow,
                            isBuffering = false,
                            isReconnecting = false,
                            statusBanner = null
                        )
                    }
                }
                Player.STATE_ENDED -> {
                    timeoutJob?.cancel()
                    // 直播流意外结束时自动尝试重连
                    if (checkNetworkNow() && reconnectAttempts < 2) {
                        reconnectAttempts++
                        scheduleReconnect()
                    } else {
                        _state.update { it.copy(isPlaying = false, isBuffering = false) }
                    }
                }
                Player.STATE_IDLE -> {
                    _state.update { it.copy(isBuffering = false) }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            timeoutJob?.cancel()
            handlePlaybackFailure("信号中断")
        }
    }

    @OptIn(UnstableApi::class)
    fun connect() {
        runCatching { connectivityManager?.registerDefaultNetworkCallback(networkCallback) }

        if (player != null) return

        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(10_000)
            .setUserAgent("Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 ElderRadio/1.0")
        httpDataSourceFactory = httpFactory

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 2_000,
                /* maxBufferMs = */ 15_000,
                /* bufferForPlaybackMs = */ 800,
                /* bufferForPlaybackAfterRebufferMs = */ 1_500
            )
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()

        val exo = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(httpFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        exo.addListener(playerListener)
        player = exo
    }

    @OptIn(UnstableApi::class)
    fun playStation(station: RadioStation, isRetry: Boolean = false, overrideUrl: String? = null) {
        reconnectJob?.cancel()
        timeoutJob?.cancel()
        if (!isRetry) {
            reconnectAttempts = 0
            triedAlternateUrl = false
        }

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

        if (player == null) connect()
        val exo = player ?: return
        val httpFactory = httpDataSourceFactory ?: return

        val targetUrl = overrideUrl ?: station.streamUrl
        currentStreamUrlInUse = targetUrl

        _state.update {
            it.copy(
                currentStation = station,
                isPlaying = false,
                isBuffering = true,
                isReconnecting = isRetry,
                isNetworkAvailable = true,
                statusBanner = if (isRetry) "正在自动切换线路重连…" else null
            )
        }

        runCatching {
            val mediaItem = MediaItem.fromUri(targetUrl)
            val isHls = targetUrl.contains(".m3u8", ignoreCase = true)
            val mediaSource = if (isHls) {
                HlsMediaSource.Factory(httpFactory)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(mediaItem)
            } else {
                ProgressiveMediaSource.Factory(httpFactory)
                    .createMediaSource(mediaItem)
            }

            exo.stop()
            exo.setMediaSource(mediaSource)
            exo.prepare()
            exo.playWhenReady = true
            startConnectTimeoutWatchdog()
        }.onFailure {
            handlePlaybackFailure("线路异常")
        }
    }

    fun togglePlayPause(fallbackStation: RadioStation?) {
        val exo = player
        val current = _state.value.currentStation ?: fallbackStation
        if (exo == null) {
            if (current != null) playStation(current)
            return
        }
        if (exo.isPlaying || _state.value.isBuffering) {
            reconnectJob?.cancel()
            timeoutJob?.cancel()
            shouldResumeOnNetworkBack = false
            exo.pause()
            if (current != null) {
                RadioPlaybackService.updateNotification(context, current.name, isPlaying = false)
            }
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    isReconnecting = false,
                    statusBanner = null
                )
            }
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
            player?.pause()
            _state.value.currentStation?.let {
                RadioPlaybackService.updateNotification(context, it.name, isPlaying = false)
            }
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

    /** 12 秒连接超时保护：防止弱网或失效源永远死卡“连接中…” */
    private fun startConnectTimeoutWatchdog() {
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(12_000L)
            val s = _state.value
            if (s.isBuffering && !s.isPlaying) {
                handlePlaybackFailure("连接超时")
            }
        }
    }

    private fun handlePlaybackFailure(reason: String) {
        val station = _state.value.currentStation ?: return
        if (!checkNetworkNow()) {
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

        // 优先尝试自动切换备用协议（HLS m3u8 <-> MP3 直链）
        if (!triedAlternateUrl) {
            val alt = buildAlternateStreamUrl(currentStreamUrlInUse)
            if (alt != null && alt != currentStreamUrlInUse) {
                triedAlternateUrl = true
                playStation(station, isRetry = true, overrideUrl = alt)
                return
            }
        }

        if (reconnectAttempts < 2) {
            reconnectAttempts++
            scheduleReconnect()
        } else {
            player?.stop()
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    isReconnecting = false,
                    statusBanner = "当前电台$reason，请点“下一台”换个台听"
                )
            }
        }
    }

    /** 针对国内 qtfm / qingting 源自动推导备用线路（m3u8 <-> mp3 互备） */
    private fun buildAlternateStreamUrl(url: String): String? {
        val idMatch = Regex("/live/(\\d+)").find(url) ?: return null
        val cid = idMatch.groupValues[1]
        return if (url.contains(".m3u8", ignoreCase = true)) {
            "http://lhttp.qingting.fm/live/$cid/64k.mp3"
        } else {
            "https://ls-hw.qtfm.cn/live/$cid/64k.m3u8"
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
            delay(1_800L * reconnectAttempts)
            playStation(station, isRetry = true, overrideUrl = currentStreamUrlInUse)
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
        timeoutJob?.cancel()
        sleepJob?.cancel()
        runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
        RadioPlaybackService.stop(context)
        runCatching {
            player?.removeListener(playerListener)
            player?.release()
        }
        player = null
    }
}
