package com.elderradio.app.data.update

import com.elderradio.app.BuildConfig
import com.elderradio.app.data.model.AppUpdateInfo
import com.elderradio.app.data.model.RadioStation
import com.elderradio.app.data.model.RegionInfo
import com.elderradio.app.data.repo.StationRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class OnlineUpdateResult(
    val success: Boolean,
    val message: String,
    val updatedAtText: String,
    val addedOnlineCount: Int = 0,
    val remoteCatalogCount: Int = 0,
    val appUpdate: AppUpdateInfo? = null
)

/**
 * 在线更新管理器（电台清单热更新 + 实时在线电台拉取 + APP 版本检查）：
 * 1. 若配置了远程 stations_catalog.json URL（例如 GitHub/Gitee 仓库或自建静态地址），
 *    自动下载最新电台库并持久化缓存，后续新增泰安/肥城电台或修复失效源无需重装 APK。
 * 2. 同时实时拉取当前所在省/市/区县的公开在线广播目录，开箱零配置即可在线更新电台。
 * 3. 若远程配置中的 latestAppVersionCode 大于当前 APP 版本，提示下载新版 APK。
 */
class RemoteUpdateManager(private val repository: StationRepository) {

    companion object {
        private val DEFAULT_CATALOG_URLS = listOf(
            "https://cdn.jsdelivr.net/gh/lvpiqi/elder-radio@main/catalog/stations_catalog.json",
            "https://raw.githubusercontent.com/lvpiqi/elder-radio/main/catalog/stations_catalog.json"
        )
    }

    suspend fun performOnlineUpdate(
        region: RegionInfo,
        customCatalogUrl: String
    ): OnlineUpdateResult = withContext(Dispatchers.IO) {
        val nowText = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date())
        var remoteCount = 0
        var appUpdate: AppUpdateInfo? = null
        var remoteError: String? = null

        val candidateUrls = buildList {
            val custom = customCatalogUrl.trim()
            if (custom.startsWith("http://") || custom.startsWith("https://")) {
                add(custom)
            }
            addAll(DEFAULT_CATALOG_URLS)
        }

        var remoteRes: RemoteCatalogPayload? = null
        for (url in candidateUrls) {
            remoteRes = fetchRemoteCatalog(url)
            if (remoteRes != null) break
        }

        if (remoteRes != null) {
            if (remoteRes.stations.isNotEmpty()) {
                repository.saveRemoteBaseStations(remoteRes.stations)
                remoteCount = remoteRes.stations.size
            }
            if (remoteRes.appUpdate != null &&
                remoteRes.appUpdate.latestVersionCode > BuildConfig.VERSION_CODE &&
                remoteRes.appUpdate.apkDownloadUrl.startsWith("http")
            ) {
                appUpdate = remoteRes.appUpdate
            }
        } else if (customCatalogUrl.isNotBlank()) {
            remoteError = "自定义更新源暂时无法访问，已改用公开电台目录更新"
        }

        // 实时在线更新当前省/市/区县的公开广播电台（免配置开箱可用）
        val onlineRegionStations = repository.fetchOnlineLocalSupplement(region)
        val onlineCount = onlineRegionStations.size

        val success = remoteCount > 0 || onlineCount > 0 || appUpdate != null
        val message = when {
            appUpdate != null && remoteCount > 0 ->
                "电台已更新（${remoteCount}个），并发现新版本 v${appUpdate.latestVersionName}"
            remoteCount > 0 && onlineCount > 0 ->
                "在线更新成功：主清单 ${remoteCount} 台 + 本地新增 ${onlineCount} 台"
            remoteCount > 0 ->
                "在线更新成功，已同步最新 ${remoteCount} 个电台"
            onlineCount > 0 && remoteError != null ->
                "已在线刷新 ${region.displayName} 周边 ${onlineCount} 个电台"
            onlineCount > 0 ->
                "在线更新成功！已为 ${region.displayName} 同步 ${onlineCount} 个最新电台"
            else ->
                "未获取到新电台，请检查网络连接后重试"
        }

        OnlineUpdateResult(
            success = success,
            message = message,
            updatedAtText = nowText,
            addedOnlineCount = onlineCount,
            remoteCatalogCount = remoteCount,
            appUpdate = appUpdate
        )
    }

    private data class RemoteCatalogPayload(
        val stations: List<RadioStation>,
        val appUpdate: AppUpdateInfo?
    )

    private fun fetchRemoteCatalog(endpoint: String): RemoteCatalogPayload? {
        return runCatching {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                connectTimeout = 7_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "ElderRadioAndroid/${BuildConfig.VERSION_NAME}")
            }
            try {
                if (conn.responseCode !in 200..299) return null
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val root = JSONObject(body)
                val arr = root.optJSONArray("stations")
                val stations = buildList {
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val url = o.optString("streamUrl").trim()
                            val name = o.optString("name").trim()
                            if (url.startsWith("http") && name.isNotBlank()) {
                                add(
                                    RadioStation(
                                        id = o.optString("id").ifBlank { "rem_$i" },
                                        name = name,
                                        province = o.optString("province", "全国"),
                                        city = o.optString("city", "全国"),
                                        freq = o.optString("freq"),
                                        desc = o.optString("desc"),
                                        streamUrl = url
                                    )
                                )
                            }
                        }
                    }
                }

                val latestCode = root.optInt("latestAppVersionCode", 0)
                val latestName = root.optString("latestAppVersionName").trim()
                val downloadUrl = root.optString("apkDownloadUrl").trim()
                val notes = root.optString("releaseNotes").trim()
                val appUpdate = if (latestCode > 0 && downloadUrl.isNotBlank()) {
                    AppUpdateInfo(
                        latestVersionCode = latestCode,
                        latestVersionName = latestName.ifBlank { latestCode.toString() },
                        releaseNotes = notes,
                        apkDownloadUrl = downloadUrl
                    )
                } else null

                RemoteCatalogPayload(stations = stations, appUpdate = appUpdate)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}
