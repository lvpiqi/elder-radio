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
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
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
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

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
 * 极致稳态顺畅型播放控制器（专为老年人连续听广播优化）：
 * 1. OkHttp HTTP/2 长连接池复用，彻底消除每次拉取 HLS 切片重复 TLS 握手开销
 * 2. 30~60 秒大缓冲护城河 + 28 秒直播安全偏移 + 锁死 1.0x 匀速，完全吸收上游 5~13 秒出片抖动
 * 3. 单切片失败静默重试 5 次（有大缓冲兜底，听感零中断）
 * 4. 优先纯 AAC HLS 流（比 TS 轻 32%、切片边界无缝），杜绝切到限速 10kbps MP3 线路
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
    private var okHttpClient: OkHttpClient? = null
    private var dataSourceFactory: DataSource.Factory? = null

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

        val client = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
            .build()
        okHttpClient = client

        val factory = OkHttpDataSource.Factory(client)
            .setUserAgent("Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 ElderRadio/1.0")
        dataSourceFactory = factory

        // 核心抗抖动大缓冲：64kbps 纯音频 60 秒仅占 ~480KB 内存，彻底抵御上游 5~13 秒切片抖动
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 60_000,
                /* bufferForPlaybackMs = */ 2_500,
                /* bufferForPlaybackAfterRebufferMs = */ 6_000
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()

        val exo = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(factory))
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
        val factory = dataSourceFactory ?: return

        val targetUrl = overrideUrl ?: preferSmoothStreamUrl(station.streamUrl)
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
            // 主动落后直播最边缘 28 秒并锁死 1.0 倍速，禁止播放器偷加速把缓冲吃空
            val liveConfig = MediaItem.LiveConfiguration.Builder()
                .setTargetOffsetMs(28_000L)
                .setMinOffsetMs(20_000L)
                .setMaxOffsetMs(52_000L)
                .setMinPlaybackSpeed(1.0f)
                .setMaxPlaybackSpeed(1.0f)
                .build()

            val mediaItem = MediaItem.Builder()
                .setUri(targetUrl)
                .setLiveConfiguration(liveConfig)
                .build()

            val retryPolicy = DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount = */ 5)
            val isHls = targetUrl.contains(".m3u8", ignoreCase = true)
            val mediaSource = if (isHls) {
                HlsMediaSource.Factory(factory)
                    .setLoadErrorHandlingPolicy(retryPolicy)
                    .createMediaSource(mediaItem)
            } else {
                ProgressiveMediaSource.Factory(factory)
                    .setLoadErrorHandlingPolicy(retryPolicy)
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

    /** 16 秒连接超时保护（兼容 2.5 秒安全起播缓冲，防止死转圈） */
    private fun startConnectTimeoutWatchdog() {
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(16_000L)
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

        // 在纯 AAC HLS 与标准 TS HLS 之间自动互切（不切到被限速 10kbps 的旧 MP3）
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

    /**
     * 对 ls-hw.qtfm.cn 的 64k.m3u8 优先采用 ?format=aac 纯音频流：
     * 实测单切片 57KB（比 TS 84KB 轻 32%），下载更快、音频边界更顺滑。
     */
    private fun preferSmoothStreamUrl(url: String): String {
        if (url.contains("ls-hw.qtfm.cn/live/") &&
            url.endsWith("/64k.m3u8", ignoreCase = true) &&
            !url.contains("format=")
        ) {
            return "$url?format=aac"
        }
        return url
    }

    private fun buildAlternateStreamUrl(url: String): String? {
        if (url.contains("ls-hw.qtfm.cn/live/")) {
            return if (url.contains("?format=aac", ignoreCase = true)) {
                url.replace("?format=aac", "", ignoreCase = true)
            } else if (url.endsWith("/64k.m3u8", ignoreCase = true)) {
                "$url?format=aac"
            } else null
        }
        // 如果是限速严重的旧 lhttp.qingting.fm/live/<id>/64k.mp3，自动升级为高速 HLS 线路
        val idMatch = Regex("lhttp[^/]*/live/(\\d+)").find(url) ?: return null
        val cid = idMatch.groupValues[1]
        return "https://ls-hw.qtfm.cn/live/$cid/64k.m3u8?format=aac"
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
        runCatching { okHttpClient?.connectionPool?.evictAll() }
        player = null
        okHttpClient = null
    }
}
