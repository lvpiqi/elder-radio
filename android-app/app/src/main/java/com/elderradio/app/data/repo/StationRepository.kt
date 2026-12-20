package com.elderradio.app.data.repo

import android.content.Context
import com.elderradio.app.data.model.RadioStation
import com.elderradio.app.data.model.RegionInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 三源电台仓库（内置 + 远程热更新缓存 + 在线实时省市目录）：
 * 1. 优先读取已热更新的 filesDir/stations_remote_cache.json，无缓存则回退内置 assets/stations.json
 * 2. 自动叠加在线刷新缓存 filesDir/online_region_cache.json
 * 3. 支持按“区县 -> 地级市 -> 省级核心台 -> 省会及本省电台”四级智能排序
 */
class StationRepository(private val context: Context) {

    private val remoteCacheFile: File
        get() = File(context.filesDir, "stations_remote_cache.json")

    private val onlineSupplementFile: File
        get() = File(context.filesDir, "online_region_cache.json")

    private var cachedBase: List<RadioStation>? = null
    private var cachedOnline: List<RadioStation>? = null

    fun loadBaseStations(forceReload: Boolean = false): List<RadioStation> {
        if (!forceReload) {
            cachedBase?.let { return it }
        }
        val remoteText = runCatching {
            if (remoteCacheFile.exists()) remoteCacheFile.readText(Charsets.UTF_8) else null
        }.getOrNull()

        val remoteList = if (!remoteText.isNullOrBlank()) parseStationJsonArray(remoteText) else emptyList()
        val result = if (remoteList.isNotEmpty()) {
            remoteList
        } else {
            val assetText = runCatching {
                context.assets.open("stations.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrDefault("[]")
            parseStationJsonArray(assetText)
        }
        cachedBase = result
        return result
    }

    fun loadCachedOnlineSupplement(forceReload: Boolean = false): List<RadioStation> {
        if (!forceReload) {
            cachedOnline?.let { return it }
        }
        val list = runCatching {
            if (onlineSupplementFile.exists()) {
                parseStationJsonArray(onlineSupplementFile.readText(Charsets.UTF_8), isOnline = true)
            } else emptyList()
        }.getOrDefault(emptyList())
        cachedOnline = list
        return list
    }

    fun saveRemoteBaseStations(stations: List<RadioStation>) {
        if (stations.isEmpty()) return
        runCatching {
            remoteCacheFile.writeText(encodeStations(stations), Charsets.UTF_8)
            cachedBase = stations
        }
    }

    fun saveOnlineSupplement(stations: List<RadioStation>) {
        if (stations.isEmpty()) return
        runCatching {
            val merged = (stations + loadCachedOnlineSupplement()).distinctBy { it.streamUrl }.take(200)
            onlineSupplementFile.writeText(encodeStations(merged), Charsets.UTF_8)
            cachedOnline = merged
        }
    }

    /**
     * 四级本地优先排序：
     * 1. 命中当前区县（如：肥城）
     * 2. 命中当前地级市（如：泰安）
     * 3. 命中本省省级核心台（如：山东广播电视台综合广播、山东交通广播）
     * 4. 命中本省省会与其余地市台（如：济南新闻综合广播等，确保任何县市都绝不空屏）
     */
    fun filterLocalStations(
        allStations: List<RadioStation>,
        region: RegionInfo
    ): List<RadioStation> {
        val district = region.district.trim()
        val city = region.city.trim()
        val province = region.province.trim()

        val districtMatches = mutableListOf<RadioStation>()
        val cityMatches = mutableListOf<RadioStation>()
        val provinceCoreMatches = mutableListOf<RadioStation>()
        val provinceOtherMatches = mutableListOf<RadioStation>()

        val seen = mutableSetOf<String>()

        for (st in allStations) {
            if (st.province == "全国") continue
            val isSameProvince = province.isNotBlank() &&
                (st.province == province || st.name.contains(province))
            val isDistrictHit = district.isNotBlank() &&
                (st.city == district || st.name.contains(district))
            val isCityHit = city.isNotBlank() && city != "全国" &&
                (st.city == city || st.name.contains(city))

            if (!isSameProvince && !isCityHit && !isDistrictHit) continue
            if (!seen.add(st.streamUrl)) continue

            when {
                isDistrictHit -> districtMatches.add(st)
                isCityHit -> cityMatches.add(st)
                st.city == province || st.name.startsWith(province) -> provinceCoreMatches.add(st)
                else -> provinceOtherMatches.add(st)
            }
        }

        // 本省其余城市里把“新闻/交通/故事”等高频台优先排前面（如济南新闻综合广播）
        val sortedOthers = provinceOtherMatches.sortedWith(
            compareBy<RadioStation>(
                { if (it.name.contains("新闻") || it.name.contains("综合")) 0 else 1 },
                { if (it.name.contains("交通") || it.name.contains("故事") || it.name.contains("戏曲")) 0 else 1 },
                { if (it.isOnlineSupplement) 1 else 0 }
            )
        )

        return districtMatches + cityMatches + provinceCoreMatches + sortedOthers
    }

    fun filterNationalStations(allStations: List<RadioStation>): List<RadioStation> {
        return allStations.filter { it.province == "全国" }.distinctBy { it.streamUrl }
    }

    /**
     * 免服务器配置、实时在线刷新当前所在省/市/区县的公开广播电台：
     * 1. 优先从国内公开省市广播目录拉取当前省份最新频道（覆盖地级市与大量县级融媒台）
     * 2. 同时向开源 Radio Browser 按区县/地级市/省份补充查询
     */
    suspend fun fetchOnlineLocalSupplement(region: RegionInfo): List<RadioStation> =
        withContext(Dispatchers.IO) {
            val results = mutableListOf<RadioStation>()
            val seenUrls = mutableSetOf<String>()

            // 1. 国内公开省份广播目录
            val prov = region.province.trim()
            if (prov.isNotBlank() && prov != "全国") {
                val cnOnline = fetchProvinceFromPublicDirectory(prov)
                cnOnline.forEach { st ->
                    if (seenUrls.add(st.streamUrl)) results.add(st)
                }
            }

            // 2. Radio Browser 按区县 -> 地级市 -> 省份补充
            val queries = listOf(region.district, region.city, region.province)
                .map { it.trim() }
                .filter { it.isNotBlank() && it != "全国" }
                .distinct()

            val hosts = listOf(
                "https://de1.api.radio-browser.info",
                "https://nl1.api.radio-browser.info"
            )

            for (query in queries) {
                val encoded = URLEncoder.encode(query, "UTF-8")
                for (host in hosts) {
                    val fetched = queryRadioBrowser(
                        "$host/json/stations/search?name=$encoded&hidebroken=true&order=votes&reverse=true&limit=15",
                        query,
                        region
                    )
                    if (fetched.isNotEmpty()) {
                        fetched.forEach { st ->
                            if (seenUrls.add(st.streamUrl)) results.add(st)
                        }
                        break
                    }
                }
            }

            if (results.isNotEmpty()) {
                saveOnlineSupplement(results)
            }
            results
        }

    private fun fetchProvinceFromPublicDirectory(provinceName: String): List<RadioStation> {
        return runCatching {
            val regionsJson = httpGetText("https://rapi.qingting.fm/regions") ?: return emptyList()
            val regionsArr = JSONObject(regionsJson).optJSONArray("Data") ?: return emptyList()
            var regionId = -1
            for (i in 0 until regionsArr.length()) {
                val item = regionsArr.optJSONObject(i) ?: continue
                val title = item.optString("title")
                if (title == provinceName || title.contains(provinceName) || provinceName.contains(title)) {
                    regionId = item.optInt("id", -1)
                    break
                }
            }
            if (regionId <= 0) return emptyList()

            val channelsJson = httpGetText(
                "https://rapi.qingting.fm/categories/$regionId/channels?with_total=true&page=1&pagesize=80"
            ) ?: return emptyList()

            val items = JSONObject(channelsJson)
                .optJSONObject("Data")
                ?.optJSONArray("items")
                ?: return emptyList()

            buildList {
                for (i in 0 until items.length()) {
                    val o = items.optJSONObject(i) ?: continue
                    val cid = o.optInt("content_id", 0)
                    val title = o.optString("title").trim()
                    if (cid <= 0 || title.isBlank()) continue
                    val streamUrl = "https://ls-hw.qtfm.cn/live/$cid/64k.m3u8"
                    val inferredCity = inferCityFromTitle(title, provinceName)
                    add(
                        RadioStation(
                            id = "qt_$cid",
                            name = title,
                            province = provinceName,
                            city = inferredCity,
                            freq = extractFreq(title).ifBlank { "${inferredCity}广播" },
                            desc = buildFriendlyDesc(title, inferredCity),
                            streamUrl = streamUrl,
                            isOnlineSupplement = true
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun queryRadioBrowser(
        endpoint: String,
        keyword: String,
        region: RegionInfo
    ): List<RadioStation> {
        return runCatching {
            val text = httpGetText(endpoint) ?: return emptyList()
            val arr = JSONArray(text)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    if (o.optInt("lastcheckok", 1) == 0) continue
                    val name = o.optString("name").trim()
                    val url = o.optString("url_resolved").ifBlank { o.optString("url") }.trim()
                    if (name.isBlank() || !url.startsWith("http")) continue
                    if (!name.contains(keyword)) continue
                    val uuid = o.optString("stationuuid").ifBlank { url.hashCode().toString() }
                    add(
                        RadioStation(
                            id = "rb_$uuid",
                            name = name,
                            province = region.province.ifBlank { keyword },
                            city = inferCityFromTitle(name, region.city.ifBlank { keyword }),
                            freq = extractFreq(name).ifBlank { "${region.displayName}广播" },
                            desc = buildFriendlyDesc(name, region.displayName),
                            streamUrl = url,
                            isOnlineSupplement = true
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun httpGetText(endpoint: String): String? {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6_000
            readTimeout = 7_000
            setRequestProperty("User-Agent", "Mozilla/5.0 ElderRadioAndroid/1.0")
        }
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else null
        } finally {
            conn.disconnect()
        }
    }

    private fun parseStationJsonArray(jsonText: String, isOnline: Boolean = false): List<RadioStation> {
        return runCatching {
            val arr = JSONArray(jsonText)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val url = o.optString("streamUrl").trim()
                    if (url.isNotEmpty()) {
                        add(
                            RadioStation(
                                id = o.optString("id"),
                                name = o.optString("name"),
                                province = o.optString("province"),
                                city = o.optString("city"),
                                freq = o.optString("freq"),
                                desc = o.optString("desc"),
                                streamUrl = url,
                                isOnlineSupplement = isOnline
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeStations(list: List<RadioStation>): String {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(
                JSONObject().apply {
                    put("id", s.id)
                    put("name", s.name)
                    put("province", s.province)
                    put("city", s.city)
                    put("freq", s.freq)
                    put("desc", s.desc)
                    put("streamUrl", s.streamUrl)
                }
            )
        }
        return arr.toString()
    }

    private fun inferCityFromTitle(title: String, fallback: String): String {
        val knownCities = listOf(
            "泰安", "肥城", "济南", "青岛", "淄博", "枣庄", "东营", "烟台", "潍坊", "济宁",
            "威海", "日照", "临沂", "德州", "聊城", "滨州", "菏泽", "章丘", "寿光", "滕州", "邹城"
        )
        knownCities.firstOrNull { title.contains(it) }?.let { return it }
        return fallback
    }

    private fun extractFreq(title: String): String {
        val match = Regex("(FM\\s*\\d{2,3}(?:\\.\\d+)?|AM\\s*\\d{3,4})", RegexOption.IGNORE_CASE).find(title)
        return match?.value?.uppercase()?.replace("  ", " ") ?: ""
    }

    private fun buildFriendlyDesc(name: String, city: String): String = when {
        name.contains("交通") -> "实时路况 · 民生服务"
        name.contains("新闻") || name.contains("综合") || name.contains("之声") -> "本地新闻 · 权威资讯"
        name.contains("戏曲") || name.contains("评书") || name.contains("故事") -> "戏曲评书 · 经典伴听"
        name.contains("音乐") || name.contains("金曲") || name.contains("文艺") -> "怀旧金曲 · 舒缓陪伴"
        name.contains("经济") || name.contains("生活") -> "生活服务 · 实用资讯"
        else -> "${city}在线广播"
    }
}
