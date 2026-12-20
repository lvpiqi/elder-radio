package com.elderradio.app.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import com.elderradio.app.data.model.ChinaRegions
import com.elderradio.app.data.model.RegionInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.util.Locale
import kotlin.coroutines.resume

/**
 * 三层自动定位服务（专为国内安卓机设计，不依赖 Google Play 服务）：
 * 1. 系统粗略定位 (LocationManager + Geocoder)，识别具体地级市最精准
 * 2. IP 静默城市定位（太平洋 IP 中文接口 + 国际接口备用），用户拒绝权限或无定位信号时自动无缝兜底
 */
class LocationResolver(private val context: Context) {

    fun hasCoarseLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun detectCurrentRegion(): RegionInfo? = withContext(Dispatchers.IO) {
        // 1. 优先尝试手机系统粗略定位（基站/Wi-Fi，省电且 4G/5G 下比 IP 准得多）
        if (hasCoarseLocationPermission()) {
            val sysRegion = resolveFromSystemLocation()
            if (sysRegion != null && (sysRegion.city.isNotBlank() || sysRegion.province.isNotBlank())) {
                return@withContext sysRegion
            }
        }

        // 2. 自动降级为 IP 静默定位（免权限弹窗、零打扰）
        resolveFromPconlineIp()?.let { return@withContext it }
        resolveFromIpApiFallback()?.let { return@withContext it }

        null
    }

    @SuppressLint("MissingPermission")
    private suspend fun resolveFromSystemLocation(): RegionInfo? {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val location = getBestLastKnownLocation(lm) ?: requestFreshCoarseLocation(lm) ?: return null
        return reverseGeocode(location.latitude, location.longitude)
    }

    @SuppressLint("MissingPermission")
    private fun getBestLastKnownLocation(lm: LocationManager): Location? {
        val providers = listOf(
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
            LocationManager.GPS_PROVIDER
        )
        var best: Location? = null
        for (provider in providers) {
            val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            // 2 小时内的缓存位置可直接秒用，避免老人等待
            val ageMs = System.currentTimeMillis() - loc.time
            if (ageMs < 2 * 60 * 60 * 1000L) {
                if (best == null || loc.time > best.time) {
                    best = loc
                }
            }
        }
        return best
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestFreshCoarseLocation(lm: LocationManager): Location? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val provider = when {
            runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) ->
                LocationManager.NETWORK_PROVIDER
            runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) ->
                LocationManager.GPS_PROVIDER
            else -> return null
        }

        return withTimeoutOrNull(4500L) {
            suspendCancellableCoroutine { cont ->
                val signal = CancellationSignal()
                cont.invokeOnCancellation { signal.cancel() }
                runCatching {
                    lm.getCurrentLocation(
                        provider,
                        signal,
                        context.mainExecutor
                    ) { loc ->
                        if (cont.isActive) cont.resume(loc)
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private suspend fun reverseGeocode(lat: Double, lon: Double): RegionInfo? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.CHINA)

        val addresses: List<Address> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            withTimeoutOrNull(4000L) {
                suspendCancellableCoroutine { cont ->
                    runCatching {
                        geocoder.getFromLocation(lat, lon, 1) { list ->
                            if (cont.isActive) cont.resume(list)
                        }
                    }.onFailure {
                        if (cont.isActive) cont.resume(emptyList())
                    }
                }
            }.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            runCatching { geocoder.getFromLocation(lat, lon, 1).orEmpty() }.getOrDefault(emptyList())
        }

        val addr = addresses.firstOrNull() ?: return null
        val prov = ChinaRegions.normalizeProvince(addr.adminArea)
        val city = ChinaRegions.normalizeCity(addr.locality ?: addr.subAdminArea ?: prov)
        val district = ChinaRegions.normalizeDistrict(addr.subLocality)
        if (prov.isBlank() && city.isBlank()) return null

        return RegionInfo(
            province = prov.ifBlank { ChinaRegions.inferProvinceByCity(city) },
            city = city.ifBlank { prov },
            district = if (district == city || district == prov) "" else district,
            sourceLabel = "手机定位"
        )
    }

    /** 太平洋网络国内 IP 归属地接口（国内直连稳定、直接返回中文省市） */
    private fun resolveFromPconlineIp(): RegionInfo? {
        return runCatching {
            val conn = (URL("https://whois.pconline.com.cn/ipJson.jsp?json=true").openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "Mozilla/5.0 ElderRadio/1.0")
            }
            conn.useAndRead(Charset.forName("GBK"))?.let { body ->
                val json = JSONObject(body.trim())
                val prov = ChinaRegions.normalizeProvince(json.optString("pro"))
                val city = ChinaRegions.normalizeCity(json.optString("city"))
                if (prov.isNotBlank() || city.isNotBlank()) {
                    RegionInfo(
                        province = prov.ifBlank { ChinaRegions.inferProvinceByCity(city) },
                        city = city.ifBlank { prov },
                        sourceLabel = "网络自动识别"
                    )
                } else null
            }
        }.getOrNull()
    }

    /** 国际备用 IP 接口（返回中文省市） */
    private fun resolveFromIpApiFallback(): RegionInfo? {
        return runCatching {
            val conn = (URL("http://ip-api.com/json/?lang=zh-CN&fields=status,regionName,city").openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "ElderRadio/1.0")
            }
            conn.useAndRead(Charsets.UTF_8)?.let { body ->
                val json = JSONObject(body.trim())
                if (json.optString("status") != "success") return@let null
                val prov = ChinaRegions.normalizeProvince(json.optString("regionName"))
                val city = ChinaRegions.normalizeCity(json.optString("city"))
                if (prov.isNotBlank() || city.isNotBlank()) {
                    RegionInfo(
                        province = prov.ifBlank { ChinaRegions.inferProvinceByCity(city) },
                        city = city.ifBlank { prov },
                        sourceLabel = "网络自动识别"
                    )
                } else null
            }
        }.getOrNull()
    }

    private fun HttpURLConnection.useAndRead(charset: Charset): String? {
        return try {
            if (responseCode in 200..299) {
                inputStream.bufferedReader(charset).use { it.readText() }
            } else null
        } finally {
            disconnect()
        }
    }
}
