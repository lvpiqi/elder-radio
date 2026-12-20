package com.elderradio.app.ui

import android.app.Application
import android.content.Context
import android.media.AudioManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.elderradio.app.data.location.LocationResolver
import com.elderradio.app.data.model.AppUpdateInfo
import com.elderradio.app.data.model.ChinaRegions
import com.elderradio.app.data.model.RadioStation
import com.elderradio.app.data.model.RegionInfo
import com.elderradio.app.data.prefs.UserPrefs
import com.elderradio.app.data.prefs.UserPrefsStore
import com.elderradio.app.data.repo.StationRepository
import com.elderradio.app.data.update.RemoteUpdateManager
import com.elderradio.app.player.PlaybackUiState
import com.elderradio.app.player.RadioPlayerController
import com.elderradio.app.player.TtsAnnouncer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RadioHomeUiState(
    val region: RegionInfo = RegionInfo("山东", "济南", "", "默认"),
    val isLocating: Boolean = false,
    val isUpdatingOnline: Boolean = false,
    val lastUpdatedText: String = "",
    val customCatalogUrl: String = "",
    val appUpdateInfo: AppUpdateInfo? = null,
    val autoLocateEnabled: Boolean = true,
    val favoriteStations: List<RadioStation> = emptyList(),
    val favoriteIds: Set<String> = emptySet(),
    val localStations: List<RadioStation> = emptyList(),
    val nationalStations: List<RadioStation> = emptyList(),
    val playback: PlaybackUiState = PlaybackUiState(),
    val volumePercent: Int = 70,
    val isExtraLargeFont: Boolean = false,
    val isDarkTheme: Boolean = false,
    val ttsAnnounceEnabled: Boolean = true,
    val toastMessage: String? = null
)

class RadioViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val prefsStore = UserPrefsStore(appContext)
    private val locationResolver = LocationResolver(appContext)
    private val repository = StationRepository(appContext)
    private val updateManager = RemoteUpdateManager(repository)
    private val playerController = RadioPlayerController(appContext, viewModelScope)
    private val ttsAnnouncer = TtsAnnouncer(appContext)
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val _uiState = MutableStateFlow(RadioHomeUiState(volumePercent = readSystemVolumePercent()))
    val uiState: StateFlow<RadioHomeUiState> = _uiState.asStateFlow()

    private var baseStations: List<RadioStation> = emptyList()
    private var onlineLocalStations: List<RadioStation> = emptyList()
    private var latestPrefs: UserPrefs = UserPrefs()
    private var toastJob: Job? = null
    private var supplementJob: Job? = null

    init {
        baseStations = repository.loadBaseStations()
        onlineLocalStations = repository.loadCachedOnlineSupplement()
        playerController.connect()

        viewModelScope.launch {
            playerController.state.collect { playbackState ->
                _uiState.update { it.copy(playback = playbackState) }
            }
        }

        viewModelScope.launch {
            prefsStore.prefsFlow.collect { prefs ->
                latestPrefs = prefs
                applyPrefsAndRebuildLists(prefs)
            }
        }

        viewModelScope.launch {
            val initialPrefs = prefsStore.prefsFlow.first()
            if (initialPrefs.selectedCity.isNotBlank() || initialPrefs.selectedProvince.isNotBlank()) {
                val savedRegion = RegionInfo(
                    province = initialPrefs.selectedProvince,
                    city = initialPrefs.selectedCity,
                    district = initialPrefs.selectedDistrict,
                    sourceLabel = if (initialPrefs.autoLocateEnabled) "自动识别" else "已选城市"
                )
                updateRegionAndLoadLocal(savedRegion)
            } else {
                updateRegionAndLoadLocal(RegionInfo("山东", "济南", "", "默认"))
            }

            if (initialPrefs.autoLocateEnabled) {
                detectAndApplyLocation(showSuccessToast = false)
            }

            // 距上次自动在线检查超过 12 小时时，后台静默刷新一次电台库与新版本状态
            val twelveHoursMs = 12 * 60 * 60 * 1000L
            if (System.currentTimeMillis() - initialPrefs.lastAutoCheckTimeMs > twelveHoursMs) {
                checkAndUpdateOnline(silent = true)
            }
        }
    }

    fun onLocationPermissionResult(granted: Boolean) {
        if (granted && latestPrefs.autoLocateEnabled) {
            detectAndApplyLocation(showSuccessToast = true)
        }
    }

    fun detectAndApplyLocation(showSuccessToast: Boolean = true) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLocating = true) }
            val detected = locationResolver.detectCurrentRegion()
            _uiState.update { it.copy(isLocating = false) }

            if (detected != null) {
                prefsStore.saveRegion(
                    province = detected.province,
                    city = detected.city,
                    district = detected.district,
                    autoLocate = true
                )
                updateRegionAndLoadLocal(detected)
                if (showSuccessToast) {
                    showToast("已自动定位到：${detected.displayName}")
                }
            } else if (showSuccessToast) {
                showToast("暂未获取到当前位置，您可手动选择城市")
            }
        }
    }

    fun selectManualRegion(region: RegionInfo) {
        viewModelScope.launch {
            val chosen = region.copy(sourceLabel = "手动选择")
            prefsStore.saveRegion(
                province = chosen.province,
                city = chosen.city,
                district = chosen.district,
                autoLocate = false
            )
            updateRegionAndLoadLocal(chosen)
            showToast("已切换为：${chosen.displayName}本地电台")
            if (latestPrefs.ttsAnnounceEnabled) {
                ttsAnnouncer.speak("已切换到${chosen.displayName}本地电台")
            }
        }
    }

    /**
     * 在线更新电台列表 + 检查 APP 新版本（支持手动一键触发与后台静默刷新）
     */
    fun checkAndUpdateOnline(silent: Boolean = false) {
        if (_uiState.value.isUpdatingOnline) return
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingOnline = true) }
            val result = updateManager.performOnlineUpdate(
                region = _uiState.value.region,
                customCatalogUrl = latestPrefs.customCatalogUrl
            )
            baseStations = repository.loadBaseStations(forceReload = true)
            onlineLocalStations = repository.loadCachedOnlineSupplement(forceReload = true)
            rebuildStationLists()

            if (result.success) {
                prefsStore.saveLastUpdateMeta(result.updatedAtText, System.currentTimeMillis())
            }

            _uiState.update {
                it.copy(
                    isUpdatingOnline = false,
                    appUpdateInfo = result.appUpdate ?: it.appUpdateInfo
                )
            }

            if (!silent) {
                showToast(result.message)
                if (latestPrefs.ttsAnnounceEnabled && result.success) {
                    ttsAnnouncer.speak("电台列表已更新完成")
                }
            }
        }
    }

    fun saveCustomCatalogUrlAndRefresh(url: String) {
        viewModelScope.launch {
            prefsStore.saveCustomCatalogUrl(url)
            showToast(if (url.isBlank()) "已恢复默认公开更新源" else "已保存远程更新地址，正在同步…")
            checkAndUpdateOnline(silent = false)
        }
    }

    private fun updateRegionAndLoadLocal(region: RegionInfo) {
        _uiState.update { it.copy(region = region) }
        rebuildStationLists()

        // 自动后台补充当前定位省/市/区县的在线广播台
        supplementJob?.cancel()
        supplementJob = viewModelScope.launch {
            val extra = repository.fetchOnlineLocalSupplement(region)
            if (extra.isNotEmpty()) {
                onlineLocalStations = repository.loadCachedOnlineSupplement(forceReload = true)
                rebuildStationLists()
            }
        }
    }

    private fun applyPrefsAndRebuildLists(prefs: UserPrefs) {
        val currentRegion = _uiState.value.region
        val resolvedRegion = if (prefs.selectedCity.isNotBlank() || prefs.selectedProvince.isNotBlank()) {
            RegionInfo(
                province = prefs.selectedProvince.ifBlank { ChinaRegions.inferProvinceByCity(prefs.selectedCity) },
                city = prefs.selectedCity.ifBlank { prefs.selectedProvince },
                district = prefs.selectedDistrict,
                sourceLabel = if (prefs.autoLocateEnabled) currentRegion.sourceLabel.ifBlank { "自动识别" } else "已选城市"
            )
        } else {
            currentRegion
        }

        _uiState.update {
            it.copy(
                region = resolvedRegion,
                autoLocateEnabled = prefs.autoLocateEnabled,
                favoriteIds = prefs.favoriteIds.toSet(),
                isExtraLargeFont = prefs.isExtraLargeFont,
                isDarkTheme = prefs.isDarkTheme,
                ttsAnnounceEnabled = prefs.ttsAnnounceEnabled,
                customCatalogUrl = prefs.customCatalogUrl,
                lastUpdatedText = prefs.lastCatalogUpdatedText
            )
        }
        rebuildStationLists()
    }

    private fun rebuildStationLists() {
        val region = _uiState.value.region
        val mergedAll = (baseStations + onlineLocalStations).distinctBy { it.streamUrl }
        val rawLocal = repository.filterLocalStations(mergedAll, region)
        val rawNational = repository.filterNationalStations(baseStations)

        val stationById = buildMap {
            latestPrefs.savedFavoriteStations.forEach { put(it.id, it) }
            mergedAll.forEach { put(it.id, it) }
        }
        val favorites = latestPrefs.favoriteIds.mapNotNull { stationById[it] }.distinctBy { it.streamUrl }

        // 首页严格去重：已在“我的收藏”置顶展示的电台，不再重复出现在本地电台和全国精选里
        val favIdSet = favorites.map { it.id }.toSet()
        val favUrlSet = favorites.map { it.streamUrl }.toSet()
        val local = rawLocal.filter { it.id !in favIdSet && it.streamUrl !in favUrlSet }
        val localUrlSet = local.map { it.streamUrl }.toSet()
        val national = rawNational.filter {
            it.id !in favIdSet && it.streamUrl !in favUrlSet && it.streamUrl !in localUrlSet
        }

        _uiState.update { state ->
            val fallbackCurrent = state.playback.currentStation
                ?: stationById[latestPrefs.lastStationId]
                ?: favorites.firstOrNull()
                ?: local.firstOrNull()
                ?: national.firstOrNull()

            state.copy(
                favoriteStations = favorites,
                localStations = local,
                nationalStations = national,
                playback = if (state.playback.currentStation == null && fallbackCurrent != null) {
                    state.playback.copy(currentStation = fallbackCurrent)
                } else {
                    state.playback
                }
            )
        }
    }

    fun onStationClick(station: RadioStation) {
        val current = _uiState.value.playback
        if (current.currentStation?.id == station.id && (current.isPlaying || current.isBuffering)) {
            playerController.togglePlayPause(station)
            showToast("已暂停播放")
            return
        }
        playerController.playStation(station)
        viewModelScope.launch { prefsStore.saveLastStationId(station.id) }
        if (latestPrefs.ttsAnnounceEnabled) {
            ttsAnnouncer.speak("正在播放，${station.name}")
        }
    }

    fun toggleFavorite(station: RadioStation) {
        val wasFav = _uiState.value.favoriteIds.contains(station.id)
        viewModelScope.launch {
            prefsStore.toggleFavorite(station)
            showToast(if (wasFav) "已取消收藏：${station.name}" else "已收藏到首页：${station.name}")
        }
    }

    fun togglePlayPause() {
        val state = _uiState.value
        val fallback = state.playback.currentStation
            ?: state.favoriteStations.firstOrNull()
            ?: state.localStations.firstOrNull()
            ?: state.nationalStations.firstOrNull()

        val willPlay = !state.playback.isPlaying && !state.playback.isBuffering
        playerController.togglePlayPause(fallback)
        if (willPlay && fallback != null && latestPrefs.ttsAnnounceEnabled) {
            ttsAnnouncer.speak("继续播放，${fallback.name}")
        }
    }

    fun playNext() = switchAdjacent(1)

    fun playPrevious() = switchAdjacent(-1)

    private fun switchAdjacent(step: Int) {
        val s = _uiState.value
        val ordered = (s.favoriteStations + s.localStations + s.nationalStations).distinctBy { it.id }
        if (ordered.isEmpty()) return
        val curIdx = ordered.indexOfFirst { it.id == s.playback.currentStation?.id }
        val targetIdx = if (curIdx < 0) 0 else (curIdx + step + ordered.size) % ordered.size
        val target = ordered[targetIdx]
        playerController.playStation(target)
        viewModelScope.launch { prefsStore.saveLastStationId(target.id) }
        if (latestPrefs.ttsAnnounceEnabled) {
            ttsAnnouncer.speak("正在播放，${target.name}")
        }
    }

    fun setSleepTimer(minutes: Int) {
        playerController.setSleepTimer(minutes)
        showToast(if (minutes <= 0) "已关闭定时功能" else "已设置 $minutes 分钟后自动关闭")
    }

    fun adjustVolume(deltaStep: Int) {
        runCatching {
            val am = audioManager ?: return
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val stepSize = (maxVol / 10).coerceAtLeast(1)
            val target = (curVol + deltaStep * stepSize).coerceIn(0, maxVol)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            refreshSystemVolume()
        }
    }

    fun refreshSystemVolume() {
        _uiState.update { it.copy(volumePercent = readSystemVolumePercent()) }
    }

    private fun readSystemVolumePercent(): Int {
        return runCatching {
            val am = audioManager ?: return 70
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            ((curVol * 100f) / maxVol).toInt().coerceIn(0, 100)
        }.getOrDefault(70)
    }

    fun setExtraLargeFont(enabled: Boolean) {
        viewModelScope.launch { prefsStore.setExtraLargeFont(enabled) }
    }

    fun setDarkTheme(enabled: Boolean) {
        viewModelScope.launch { prefsStore.setDarkTheme(enabled) }
    }

    fun setTtsAnnounce(enabled: Boolean) {
        viewModelScope.launch { prefsStore.setTtsAnnounce(enabled) }
        if (enabled) {
            ttsAnnouncer.speak("语音播报已开启")
        }
    }

    private fun showToast(message: String) {
        toastJob?.cancel()
        _uiState.update { it.copy(toastMessage = message) }
        toastJob = viewModelScope.launch {
            delay(2_600L)
            _uiState.update { it.copy(toastMessage = null) }
        }
    }

    override fun onCleared() {
        playerController.release()
        ttsAnnouncer.shutdown()
        super.onCleared()
    }
}
