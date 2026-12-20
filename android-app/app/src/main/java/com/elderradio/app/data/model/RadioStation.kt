package com.elderradio.app.data.model

data class RadioStation(
    val id: String,
    val name: String,
    val province: String,
    val city: String,
    val freq: String,
    val desc: String,
    val streamUrl: String,
    val isOnlineSupplement: Boolean = false
)

data class RegionInfo(
    val province: String,
    val city: String,
    val district: String = "",
    val sourceLabel: String = ""
) {
    val displayName: String
        get() = when {
            city.isNotBlank() && city != "全国" && district.isNotBlank() && district != city ->
                "$city·$district"
            city.isNotBlank() && city != "全国" -> city
            province.isNotBlank() && province != "全国" -> province
            else -> "全国"
        }

    val shortLocalTitle: String
        get() = when {
            district.isNotBlank() && district != city -> "$city$district"
            city.isNotBlank() && city != "全国" -> city
            province.isNotBlank() && province != "全国" -> province
            else -> "本地"
        }
}

data class AppUpdateInfo(
    val latestVersionCode: Int,
    val latestVersionName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String
)

object ChinaRegions {
    /** 供老人一键手动切换的常见省市列表（含泰安、济南、青岛等） */
    val presetCities: List<RegionInfo> = listOf(
        RegionInfo("山东", "泰安"),
        RegionInfo("山东", "泰安", "肥城"),
        RegionInfo("山东", "济南"),
        RegionInfo("山东", "青岛"),
        RegionInfo("北京", "北京"),
        RegionInfo("上海", "上海"),
        RegionInfo("天津", "天津"),
        RegionInfo("重庆", "重庆"),
        RegionInfo("广东", "广州"),
        RegionInfo("广东", "深圳"),
        RegionInfo("四川", "成都"),
        RegionInfo("江苏", "南京"),
        RegionInfo("江苏", "苏州"),
        RegionInfo("浙江", "杭州"),
        RegionInfo("河南", "郑州"),
        RegionInfo("湖北", "武汉"),
        RegionInfo("湖南", "长沙"),
        RegionInfo("河北", "石家庄"),
        RegionInfo("福建", "福州"),
        RegionInfo("安徽", "合肥"),
        RegionInfo("辽宁", "沈阳"),
        RegionInfo("辽宁", "大连"),
        RegionInfo("陕西", "西安"),
        RegionInfo("江西", "南昌"),
        RegionInfo("山西", "太原"),
        RegionInfo("黑龙江", "哈尔滨"),
        RegionInfo("吉林", "长春"),
        RegionInfo("广西", "南宁"),
        RegionInfo("云南", "昆明"),
        RegionInfo("贵州", "贵阳"),
        RegionInfo("甘肃", "兰州"),
        RegionInfo("内蒙古", "呼和浩特"),
        RegionInfo("新疆", "乌鲁木齐"),
        RegionInfo("海南", "海口")
    )

    private val provinceStripRegex = Regex("(省|市|特别行政区|壮族自治区|回族自治区|维吾尔自治区|自治区)$")
    private val cityStripRegex = Regex("(市|地区|自治州|盟)$")
    private val districtStripRegex = Regex("(市|区|县|自治县|旗)$")

    fun normalizeProvince(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim().replace(provinceStripRegex, "").trim()
    }

    fun normalizeCity(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim().replace(cityStripRegex, "").trim()
    }

    fun normalizeDistrict(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim().replace(districtStripRegex, "").trim()
    }

    fun inferProvinceByCity(city: String): String {
        val norm = normalizeCity(city)
        presetCities.firstOrNull {
            it.city == norm || it.district == norm || it.province == norm
        }?.let { return it.province }
        return norm
    }
}
