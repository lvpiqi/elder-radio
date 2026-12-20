package com.elderradio.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.elderradio.app.data.model.RadioStation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "elder_radio_prefs")

data class UserPrefs(
    val favoriteIds: List<String> = emptyList(),
    val savedFavoriteStations: List<RadioStation> = emptyList(),
    val selectedProvince: String = "",
    val selectedCity: String = "",
    val selectedDistrict: String = "",
    val autoLocateEnabled: Boolean = true,
    val lastStationId: String = "",
    val isExtraLargeFont: Boolean = false,
    val isDarkTheme: Boolean = false,
    val ttsAnnounceEnabled: Boolean = true,
    val customCatalogUrl: String = "",
    val lastCatalogUpdatedText: String = "",
    val lastAutoCheckTimeMs: Long = 0L
)

class UserPrefsStore(private val context: Context) {

    private object Keys {
        val FAVORITE_IDS = stringPreferencesKey("favorite_ids_csv")
        val FAVORITE_SNAPSHOTS = stringPreferencesKey("favorite_snapshots_json")
        val SELECTED_PROVINCE = stringPreferencesKey("selected_province")
        val SELECTED_CITY = stringPreferencesKey("selected_city")
        val SELECTED_DISTRICT = stringPreferencesKey("selected_district")
        val AUTO_LOCATE = booleanPreferencesKey("auto_locate_enabled")
        val LAST_STATION_ID = stringPreferencesKey("last_station_id")
        val EXTRA_LARGE_FONT = booleanPreferencesKey("extra_large_font")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val TTS_ANNOUNCE = booleanPreferencesKey("tts_announce_enabled")
        val CUSTOM_CATALOG_URL = stringPreferencesKey("custom_catalog_url")
        val LAST_CATALOG_UPDATED = stringPreferencesKey("last_catalog_updated_text")
        val LAST_AUTO_CHECK_MS = longPreferencesKey("last_auto_check_time_ms")
    }

    val prefsFlow: Flow<UserPrefs> = context.dataStore.data.map { p ->
        val ids = p[Keys.FAVORITE_IDS]
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

        UserPrefs(
            favoriteIds = ids,
            savedFavoriteStations = decodeSnapshots(p[Keys.FAVORITE_SNAPSHOTS]),
            selectedProvince = p[Keys.SELECTED_PROVINCE].orEmpty(),
            selectedCity = p[Keys.SELECTED_CITY].orEmpty(),
            selectedDistrict = p[Keys.SELECTED_DISTRICT].orEmpty(),
            autoLocateEnabled = p[Keys.AUTO_LOCATE] ?: true,
            lastStationId = p[Keys.LAST_STATION_ID].orEmpty(),
            isExtraLargeFont = p[Keys.EXTRA_LARGE_FONT] ?: false,
            isDarkTheme = p[Keys.DARK_THEME] ?: false,
            ttsAnnounceEnabled = p[Keys.TTS_ANNOUNCE] ?: true,
            customCatalogUrl = p[Keys.CUSTOM_CATALOG_URL].orEmpty(),
            lastCatalogUpdatedText = p[Keys.LAST_CATALOG_UPDATED].orEmpty(),
            lastAutoCheckTimeMs = p[Keys.LAST_AUTO_CHECK_MS] ?: 0L
        )
    }

    suspend fun toggleFavorite(station: RadioStation) {
        context.dataStore.edit { p ->
            val currentIds = p[Keys.FAVORITE_IDS]
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toMutableList()
                ?: mutableListOf()

            val snapshots = decodeSnapshots(p[Keys.FAVORITE_SNAPSHOTS]).toMutableList()

            if (currentIds.contains(station.id)) {
                currentIds.remove(station.id)
                snapshots.removeAll { it.id == station.id }
            } else {
                currentIds.add(0, station.id)
                snapshots.removeAll { it.id == station.id }
                snapshots.add(0, station)
            }

            p[Keys.FAVORITE_IDS] = currentIds.joinToString(",")
            p[Keys.FAVORITE_SNAPSHOTS] = encodeSnapshots(snapshots)
        }
    }

    suspend fun saveRegion(province: String, city: String, district: String = "", autoLocate: Boolean) {
        context.dataStore.edit { p ->
            p[Keys.SELECTED_PROVINCE] = province
            p[Keys.SELECTED_CITY] = city
            p[Keys.SELECTED_DISTRICT] = district
            p[Keys.AUTO_LOCATE] = autoLocate
        }
    }

    suspend fun saveLastStationId(stationId: String) {
        context.dataStore.edit { p ->
            p[Keys.LAST_STATION_ID] = stationId
        }
    }

    suspend fun setExtraLargeFont(enabled: Boolean) {
        context.dataStore.edit { it[Keys.EXTRA_LARGE_FONT] = enabled }
    }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DARK_THEME] = enabled }
    }

    suspend fun setTtsAnnounce(enabled: Boolean) {
        context.dataStore.edit { it[Keys.TTS_ANNOUNCE] = enabled }
    }

    suspend fun saveCustomCatalogUrl(url: String) {
        context.dataStore.edit { it[Keys.CUSTOM_CATALOG_URL] = url.trim() }
    }

    suspend fun saveLastUpdateMeta(updatedText: String, checkTimeMs: Long) {
        context.dataStore.edit {
            it[Keys.LAST_CATALOG_UPDATED] = updatedText
            it[Keys.LAST_AUTO_CHECK_MS] = checkTimeMs
        }
    }

    private fun encodeSnapshots(list: List<RadioStation>): String {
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

    private fun decodeSnapshots(raw: String?): List<RadioStation> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        RadioStation(
                            id = o.optString("id"),
                            name = o.optString("name"),
                            province = o.optString("province"),
                            city = o.optString("city"),
                            freq = o.optString("freq"),
                            desc = o.optString("desc"),
                            streamUrl = o.optString("streamUrl")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
