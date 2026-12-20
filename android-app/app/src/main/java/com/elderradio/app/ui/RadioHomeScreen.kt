package com.elderradio.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.elderradio.app.BuildConfig
import com.elderradio.app.data.model.AppUpdateInfo
import com.elderradio.app.data.model.ChinaRegions
import com.elderradio.app.data.model.RadioStation
import com.elderradio.app.data.model.RegionInfo
import com.elderradio.app.ui.theme.LocalElderPalette
import com.elderradio.app.ui.theme.scaledSp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RadioHomeScreen(
    state: RadioHomeUiState,
    onStationClick: (RadioStation) -> Unit,
    onToggleFavorite: (RadioStation) -> Unit,
    onTogglePlayPause: () -> Unit,
    onPlayPrevious: () -> Unit,
    onPlayNext: () -> Unit,
    onAdjustVolume: (Int) -> Unit,
    onAutoLocate: () -> Unit,
    onSelectRegion: (RegionInfo) -> Unit,
    onSelectSleepTimer: (Int) -> Unit,
    onToggleExtraLargeFont: (Boolean) -> Unit,
    onToggleDarkTheme: (Boolean) -> Unit,
    onToggleTts: (Boolean) -> Unit,
    onOnlineUpdateClick: () -> Unit,
    onSaveCustomCatalogUrl: (String) -> Unit,
    onOpenApkDownload: (String) -> Unit
) {
    val palette = LocalElderPalette.current
    var showCitySheet by remember { mutableStateOf(false) }
    var showTimerSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 1. 顶部精简高对比栏：当前城市 + 定时 + 设置
            TopBar(
                cityLabel = if (state.isLocating) "定位中…" else state.region.displayName,
                sleepMinutes = state.playback.sleepRemainingMinutes,
                hasAppUpdate = state.appUpdateInfo != null,
                onCityClick = { showCitySheet = true },
                onTimerClick = { showTimerSheet = true },
                onSettingsClick = { showSettingsSheet = true }
            )

            // 2. 新版本 APP 下载横幅（仅发现新版时出现）
            state.appUpdateInfo?.let { update ->
                AppUpdateBanner(
                    info = update,
                    onClick = { onOpenApkDownload(update.apkDownloadUrl) }
                )
            }

            // 3. 弱网/断网/重连醒目提示条
            state.playback.statusBanner?.let { banner ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.bannerBg)
                        .border(1.dp, palette.bannerBorder)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = banner,
                        color = palette.bannerText,
                        fontSize = scaledSp(16f),
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                }
            }

            // 4. 首页主体列表：收藏置顶（有收藏才展开，不占空位） -> 本地电台（自动去重） -> 央广全国精选
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                // 区块一：我的收藏（仅在有收藏时置顶展示，避免空框浪费首屏空间）
                if (state.favoriteStations.isNotEmpty()) {
                    item(key = "header_fav") {
                        SectionHeader(
                            title = "★ 我的收藏",
                            badge = "${state.favoriteStations.size} 台置顶"
                        )
                    }

                    items(
                        items = state.favoriteStations,
                        key = { "fav_${it.id}_${it.streamUrl.hashCode()}" }
                    ) { station ->
                        StationBigCard(
                            station = station,
                            isCurrent = state.playback.currentStation?.id == station.id,
                            isPlaying = state.playback.isPlaying,
                            isBuffering = state.playback.isBuffering,
                            isFavorite = true,
                            onClick = { onStationClick(station) },
                            onFavoriteClick = { onToggleFavorite(station) }
                        )
                    }
                }

                // 区块二：本地电台（已自动过滤掉上方收藏里已置顶的台，彻底不重复）
                item(key = "header_local") {
                    if (state.favoriteStations.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "本地电台 · ${state.region.displayName}",
                            color = palette.text,
                            fontSize = scaledSp(19f),
                            fontWeight = FontWeight.Black,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .clickable(enabled = !state.isUpdatingOnline, onClick = onOnlineUpdateClick),
                            shape = RoundedCornerShape(99.dp),
                            color = palette.accentSoft,
                            border = BorderStroke(1.5.dp, palette.accent)
                        ) {
                            Text(
                                text = if (state.isUpdatingOnline) "更新中…" else "在线更新",
                                color = palette.accent,
                                fontSize = scaledSp(14f),
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp)
                            )
                        }
                    }
                    if (state.favoriteStations.isEmpty()) {
                        Text(
                            text = "点右侧“☆ 收藏”，常听的台会自动置顶到首页最上方",
                            color = palette.subText,
                            fontSize = scaledSp(13.5f),
                            modifier = Modifier.padding(start = 4.dp, top = 3.dp)
                        )
                    }
                }

                if (state.localStations.isEmpty()) {
                    item(key = "empty_local") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.surface)
                                .border(1.5.dp, palette.border, RoundedCornerShape(14.dp))
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (state.favoriteStations.isNotEmpty()) {
                                    "当前本地常用电台已全部置顶在上方「我的收藏」"
                                } else {
                                    "暂未找到“${state.region.displayName}”专属台，可点右上“在线更新”或收听下方央广电台"
                                },
                                color = palette.subText,
                                fontSize = scaledSp(15.5f),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    items(
                        items = state.localStations,
                        key = { "local_${it.id}_${it.streamUrl.hashCode()}" }
                    ) { station ->
                        StationBigCard(
                            station = station,
                            isCurrent = state.playback.currentStation?.id == station.id,
                            isPlaying = state.playback.isPlaying,
                            isBuffering = state.playback.isBuffering,
                            isFavorite = false,
                            onClick = { onStationClick(station) },
                            onFavoriteClick = { onToggleFavorite(station) }
                        )
                    }
                }

                // 区块三：央广 · 全国常听（同样自动过滤已收藏的台，绝不重复）
                if (state.nationalStations.isNotEmpty()) {
                    item(key = "header_national") {
                        Spacer(modifier = Modifier.height(6.dp))
                        SectionHeader(
                            title = "央广 · 全国常听",
                            badge = "经典精选"
                        )
                    }

                    items(
                        items = state.nationalStations,
                        key = { "nat_${it.id}_${it.streamUrl.hashCode()}" }
                    ) { station ->
                        StationBigCard(
                            station = station,
                            isCurrent = state.playback.currentStation?.id == station.id,
                            isPlaying = state.playback.isPlaying,
                            isBuffering = state.playback.isBuffering,
                            isFavorite = false,
                            onClick = { onStationClick(station) },
                            onFavoriteClick = { onToggleFavorite(station) }
                        )
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }

            // 5. 底部常驻超大播放器（精炼高度，给上方列表留出更多视野）
            BottomPlayerDock(
                stationName = state.playback.currentStation?.name ?: "点击上方电台开始收听",
                isPlaying = state.playback.isPlaying,
                isBuffering = state.playback.isBuffering,
                sleepRemainingMinutes = state.playback.sleepRemainingMinutes,
                volumePercent = state.volumePercent,
                onPrevious = onPlayPrevious,
                onTogglePlayPause = onTogglePlayPause,
                onNext = onPlayNext,
                onVolumeDown = { onAdjustVolume(-1) },
                onVolumeUp = { onAdjustVolume(1) }
            )
        }

        // 醒目大字 Toast 反馈
        state.toastMessage?.let { msg ->
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 66.dp, start = 20.dp, end = 20.dp),
                shape = RoundedCornerShape(14.dp),
                color = Color(0xEE18181B),
                shadowElevation = 8.dp
            ) {
                Text(
                    text = msg,
                    color = Color.White,
                    fontSize = scaledSp(17f),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    textAlign = TextAlign.Center
                )
            }
        }
    }

    // 底部弹窗 1：切换城市 / 自动定位
    if (showCitySheet) {
        ModalBottomSheet(
            onDismissRequest = { showCitySheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = palette.surface
        ) {
            CityPickerSheetContent(
                currentDisplay = state.region.displayName,
                onAutoLocate = {
                    showCitySheet = false
                    onAutoLocate()
                },
                onSelectRegion = { region ->
                    showCitySheet = false
                    onSelectRegion(region)
                },
                onClose = { showCitySheet = false }
            )
        }
    }

    // 底部弹窗 2：睡眠定时关闭
    if (showTimerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTimerSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = palette.surface
        ) {
            SleepTimerSheetContent(
                selectedMinutes = state.playback.sleepRemainingMinutes,
                onSelectMinutes = { mins ->
                    showTimerSheet = false
                    onSelectSleepTimer(mins)
                },
                onClose = { showTimerSheet = false }
            )
        }
    }

    // 底部弹窗 3：大字 / 配色 / 语音播报 / 在线更新
    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = palette.surface
        ) {
            DisplayAndUpdateSheetContent(
                extraLargeFont = state.isExtraLargeFont,
                darkTheme = state.isDarkTheme,
                ttsEnabled = state.ttsAnnounceEnabled,
                isUpdatingOnline = state.isUpdatingOnline,
                lastUpdatedText = state.lastUpdatedText,
                customCatalogUrl = state.customCatalogUrl,
                appUpdateInfo = state.appUpdateInfo,
                onExtraLargeFontChange = onToggleExtraLargeFont,
                onDarkThemeChange = onToggleDarkTheme,
                onTtsChange = onToggleTts,
                onOnlineUpdate = onOnlineUpdateClick,
                onSaveCustomCatalogUrl = onSaveCustomCatalogUrl,
                onDownloadAppUpdate = onOpenApkDownload,
                onClose = { showSettingsSheet = false }
            )
        }
    }
}

@Composable
private fun AppUpdateBanner(info: AppUpdateInfo, onClick: () -> Unit) {
    val palette = LocalElderPalette.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        color = palette.accent
    ) {
        Text(
            text = "发现新版本 v${info.latestVersionName}，点这里下载更新",
            color = Color.White,
            fontSize = scaledSp(16.5f),
            fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun TopBar(
    cityLabel: String,
    sleepMinutes: Int,
    hasAppUpdate: Boolean,
    onCityClick: () -> Unit,
    onTimerClick: () -> Unit,
    onSettingsClick: () -> Unit
) {
    val palette = LocalElderPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.surface)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onCityClick),
                shape = RoundedCornerShape(12.dp),
                color = palette.bg,
                border = BorderStroke(1.5.dp, palette.border)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = cityLabel,
                        color = palette.text,
                        fontSize = scaledSp(19f),
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(palette.accentSoft)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "换城",
                            color = palette.accent,
                            fontSize = scaledSp(14f),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            val timerActive = sleepMinutes > 0
            Surface(
                modifier = Modifier
                    .height(46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onTimerClick),
                shape = RoundedCornerShape(12.dp),
                color = if (timerActive) palette.accentSoft else palette.bg,
                border = BorderStroke(1.5.dp, if (timerActive) palette.accent else palette.border)
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 13.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (timerActive) "${sleepMinutes}分关" else "定时",
                        color = if (timerActive) palette.accent else palette.text,
                        fontSize = scaledSp(16f),
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .height(46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onSettingsClick),
                shape = RoundedCornerShape(12.dp),
                color = if (hasAppUpdate) palette.accentSoft else palette.bg,
                border = BorderStroke(1.5.dp, if (hasAppUpdate) palette.accent else palette.border)
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 13.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (hasAppUpdate) "新版" else "设置",
                        color = if (hasAppUpdate) palette.accent else palette.text,
                        fontSize = scaledSp(16f),
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
        HorizontalDivider(thickness = 1.5.dp, color = palette.border)
    }
}

@Composable
private fun SectionHeader(title: String, badge: String) {
    val palette = LocalElderPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            color = palette.text,
            fontSize = scaledSp(19f),
            fontWeight = FontWeight.Black,
            maxLines = 1
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(99.dp))
                .background(palette.btnBg)
                .padding(horizontal = 10.dp, vertical = 3.dp)
        ) {
            Text(
                text = badge,
                color = palette.subText,
                fontSize = scaledSp(13.5f),
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/**
 * 精炼紧凑型适老大卡片：
 * - 电台名 20sp 粗体 + 合理右栏宽度，8~9 字台名整行完整显示不掉孤字
 * - 选中播放与未选中高度统一，切台时页面不跳动、一屏可多看 1~2 个台
 */
@Composable
private fun StationBigCard(
    station: RadioStation,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isBuffering: Boolean,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onFavoriteClick: () -> Unit
) {
    val palette = LocalElderPalette.current
    val shape = RoundedCornerShape(16.dp)
    val borderColor = if (isCurrent) palette.accent else palette.border
    val borderWidth = if (isCurrent) 2.5.dp else 1.5.dp
    val bgColor = if (isCurrent) palette.surfaceActive else palette.surface

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
        shape = shape,
        color = bgColor,
        border = BorderStroke(borderWidth, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = station.name,
                    color = palette.text,
                    fontSize = scaledSp(20f),
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    if (isCurrent) {
                        val badgeText = when {
                            isBuffering -> "连接中…"
                            isPlaying -> "● 播放中"
                            else -> "已暂停"
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(palette.accent)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = badgeText,
                                color = Color.White,
                                fontSize = scaledSp(13f),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else if (station.freq.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(palette.btnBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = station.freq,
                                color = palette.text,
                                fontSize = scaledSp(13.5f),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Text(
                        text = station.desc,
                        color = palette.subText,
                        fontSize = scaledSp(14.5f),
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // 右侧大号收藏按钮：宽 72dp 高 52dp，大拇指好按又不挤压左侧台名
            Surface(
                modifier = Modifier
                    .width(72.dp)
                    .height(52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onFavoriteClick),
                shape = RoundedCornerShape(12.dp),
                color = if (isFavorite) palette.starBg else palette.bg,
                border = BorderStroke(1.5.dp, if (isFavorite) palette.starBorder else palette.border)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = if (isFavorite) "★" else "☆",
                        color = if (isFavorite) palette.starText else palette.text,
                        fontSize = scaledSp(17f),
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (isFavorite) "已收藏" else "收藏",
                        color = if (isFavorite) palette.starText else palette.text,
                        fontSize = scaledSp(13.5f),
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomPlayerDock(
    stationName: String,
    isPlaying: Boolean,
    isBuffering: Boolean,
    sleepRemainingMinutes: Int,
    volumePercent: Int,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onVolumeDown: () -> Unit,
    onVolumeUp: () -> Unit
) {
    val palette = LocalElderPalette.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = palette.surface,
        shadowElevation = 10.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            HorizontalDivider(thickness = 2.dp, color = palette.border)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stationName,
                        color = palette.text,
                        fontSize = scaledSp(19.5f),
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    val statusLabel = when {
                        isBuffering -> "连接中…"
                        isPlaying && sleepRemainingMinutes > 0 -> "${sleepRemainingMinutes}分后关"
                        isPlaying -> "正在播放"
                        else -> "已暂停"
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isPlaying || isBuffering) palette.accentSoft else palette.btnBg)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = statusLabel,
                            color = if (isPlaying || isBuffering) palette.accent else palette.subText,
                            fontSize = scaledSp(14f),
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    OutlinedButton(
                        onClick = onPrevious,
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = palette.btnBg,
                            contentColor = palette.btnText
                        ),
                        border = BorderStroke(1.5.dp, palette.border),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Text(
                            text = "上一台",
                            fontSize = scaledSp(18f),
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    Button(
                        onClick = onTogglePlayPause,
                        modifier = Modifier
                            .weight(1.3f)
                            .height(54.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accent,
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Text(
                            text = if (isPlaying || isBuffering) "暂停" else "播放",
                            fontSize = scaledSp(20f),
                            fontWeight = FontWeight.Black,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    OutlinedButton(
                        onClick = onNext,
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = palette.btnBg,
                            contentColor = palette.btnText
                        ),
                        border = BorderStroke(1.5.dp, palette.border),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Text(
                            text = "下一台",
                            fontSize = scaledSp(18f),
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onVolumeDown,
                        modifier = Modifier
                            .widthIn(min = 78.dp)
                            .height(42.dp),
                        shape = RoundedCornerShape(11.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = palette.bg,
                            contentColor = palette.text
                        ),
                        border = BorderStroke(1.5.dp, palette.border),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Text(
                            text = "音量 -",
                            fontSize = scaledSp(15.5f),
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(palette.btnBg)
                            .border(1.dp, palette.border, RoundedCornerShape(99.dp))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction = (volumePercent / 100f).coerceIn(0f, 1f))
                                .height(12.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .background(palette.accent)
                        )
                    }

                    Text(
                        text = "$volumePercent%",
                        color = palette.subText,
                        fontSize = scaledSp(14.5f),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.widthIn(min = 42.dp),
                        textAlign = TextAlign.End
                    )

                    OutlinedButton(
                        onClick = onVolumeUp,
                        modifier = Modifier
                            .widthIn(min = 78.dp)
                            .height(42.dp),
                        shape = RoundedCornerShape(11.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = palette.bg,
                            contentColor = palette.text
                        ),
                        border = BorderStroke(1.5.dp, palette.border),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Text(
                            text = "音量 +",
                            fontSize = scaledSp(15.5f),
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CityPickerSheetContent(
    currentDisplay: String,
    onAutoLocate: () -> Unit,
    onSelectRegion: (RegionInfo) -> Unit,
    onClose: () -> Unit
) {
    val palette = LocalElderPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Text(
            text = "选择收听地区",
            color = palette.text,
            fontSize = scaledSp(21f),
            fontWeight = FontWeight.Black,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )

        OutlinedButton(
            onClick = onAutoLocate,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = palette.accentSoft,
                contentColor = palette.accent
            ),
            border = BorderStroke(2.dp, palette.accent)
        ) {
            Text(
                text = "自动识别当前所在地区",
                fontSize = scaledSp(18f),
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                softWrap = false
            )
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 350.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            items(
                ChinaRegions.presetCities,
                key = { "${it.province}_${it.city}_${it.district}" }
            ) { region ->
                val label = region.displayName
                val selected = label == currentDisplay
                OutlinedButton(
                    onClick = { onSelectRegion(region) },
                    modifier = Modifier.height(52.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (selected) palette.accentSoft else palette.bg,
                        contentColor = if (selected) palette.accent else palette.text
                    ),
                    border = BorderStroke(
                        width = if (selected) 2.5.dp else 1.5.dp,
                        color = if (selected) palette.accent else palette.border
                    )
                ) {
                    Text(
                        text = label,
                        fontSize = scaledSp(18f),
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        OutlinedButton(
            onClick = onClose,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = palette.btnBg,
                contentColor = palette.btnText
            ),
            border = BorderStroke(1.5.dp, palette.border)
        ) {
            Text(
                text = "关闭返回",
                fontSize = scaledSp(18f),
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                softWrap = false
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun SleepTimerSheetContent(
    selectedMinutes: Int,
    onSelectMinutes: (Int) -> Unit,
    onClose: () -> Unit
) {
    val palette = LocalElderPalette.current
    val options = listOf(0 to "不关闭", 15 to "15 分钟后", 30 to "30 分钟后", 60 to "60 分钟后")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "设置定时自动关闭",
            color = palette.text,
            fontSize = scaledSp(21f),
            fontWeight = FontWeight.Black,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier
                .fillMaxWidth()
                .height(126.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(options, key = { it.first }) { (mins, label) ->
                val selected = (mins == 0 && selectedMinutes == 0) || (mins > 0 && selectedMinutes == mins)
                OutlinedButton(
                    onClick = { onSelectMinutes(mins) },
                    modifier = Modifier.height(54.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (selected) palette.accentSoft else palette.bg,
                        contentColor = if (selected) palette.accent else palette.text
                    ),
                    border = BorderStroke(
                        width = if (selected) 2.5.dp else 1.5.dp,
                        color = if (selected) palette.accent else palette.border
                    )
                ) {
                    Text(
                        text = label,
                        fontSize = scaledSp(18f),
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        OutlinedButton(
            onClick = onClose,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = palette.btnBg,
                contentColor = palette.btnText
            ),
            border = BorderStroke(1.5.dp, palette.border)
        ) {
            Text(
                text = "关闭返回",
                fontSize = scaledSp(18f),
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                softWrap = false
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun DisplayAndUpdateSheetContent(
    extraLargeFont: Boolean,
    darkTheme: Boolean,
    ttsEnabled: Boolean,
    isUpdatingOnline: Boolean,
    lastUpdatedText: String,
    customCatalogUrl: String,
    appUpdateInfo: AppUpdateInfo?,
    onExtraLargeFontChange: (Boolean) -> Unit,
    onDarkThemeChange: (Boolean) -> Unit,
    onTtsChange: (Boolean) -> Unit,
    onOnlineUpdate: () -> Unit,
    onSaveCustomCatalogUrl: (String) -> Unit,
    onDownloadAppUpdate: (String) -> Unit,
    onClose: () -> Unit
) {
    val palette = LocalElderPalette.current
    var showAdvancedUrl by remember { mutableStateOf(false) }
    var urlInput by remember(customCatalogUrl) { mutableStateOf(customCatalogUrl) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "设置与在线更新",
            color = palette.text,
            fontSize = scaledSp(21f),
            fontWeight = FontWeight.Black,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )

        Button(
            onClick = onOnlineUpdate,
            enabled = !isUpdatingOnline,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = palette.accent,
                contentColor = Color.White
            )
        ) {
            Text(
                text = if (isUpdatingOnline) "正在联网更新电台…" else "立即在线更新电台",
                fontSize = scaledSp(18.5f),
                fontWeight = FontWeight.Black,
                maxLines = 1,
                softWrap = false
            )
        }

        val versionMeta = buildString {
            append("当前版本：v${BuildConfig.VERSION_NAME}")
            if (lastUpdatedText.isNotBlank()) {
                append(" · 上次更新：$lastUpdatedText")
            }
        }
        Text(
            text = versionMeta,
            color = palette.subText,
            fontSize = scaledSp(14f),
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )

        if (appUpdateInfo != null) {
            OutlinedButton(
                onClick = { onDownloadAppUpdate(appUpdateInfo.apkDownloadUrl) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = palette.accentSoft,
                    contentColor = palette.accent
                ),
                border = BorderStroke(2.dp, palette.accent)
            ) {
                Text(
                    text = "下载新版本 v${appUpdateInfo.latestVersionName}",
                    fontSize = scaledSp(18f),
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        HorizontalDivider(color = palette.border)

        TwoChoiceRow(
            title = "字体大小",
            leftLabel = "标准大字",
            rightLabel = "超大关怀",
            rightSelected = extraLargeFont,
            onLeft = { onExtraLargeFontChange(false) },
            onRight = { onExtraLargeFontChange(true) }
        )

        TwoChoiceRow(
            title = "画面颜色",
            leftLabel = "护眼暖白",
            rightLabel = "夜间深黑",
            rightSelected = darkTheme,
            onLeft = { onDarkThemeChange(false) },
            onRight = { onDarkThemeChange(true) }
        )

        TwoChoiceRow(
            title = "换台语音播报台名",
            leftLabel = "关闭播报",
            rightLabel = "开启播报",
            rightSelected = ttsEnabled,
            onLeft = { onTtsChange(false) },
            onRight = { onTtsChange(true) }
        )

        OutlinedButton(
            onClick = { showAdvancedUrl = !showAdvancedUrl },
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = palette.bg,
                contentColor = palette.subText
            ),
            border = BorderStroke(1.5.dp, palette.border)
        ) {
            Text(
                text = if (showAdvancedUrl) "收起远程更新源配置" else "子女维护：自定义电台更新源（可选）",
                fontSize = scaledSp(14.5f),
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        }

        if (showAdvancedUrl) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "填入 GitHub/Gitee/自建的 stations_catalog.json 链接，以后加新电台或修失效源免重装 APP：",
                    color = palette.subText,
                    fontSize = scaledSp(14f)
                )
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("https://.../catalog/stations_catalog.json") }
                )
                Button(
                    onClick = { onSaveCustomCatalogUrl(urlInput) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = Color.White
                    )
                ) {
                    Text(
                        text = "保存并立即同步",
                        fontSize = scaledSp(17f),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        OutlinedButton(
            onClick = onClose,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = palette.btnBg,
                contentColor = palette.btnText
            ),
            border = BorderStroke(1.5.dp, palette.border)
        ) {
            Text(
                text = "完成返回",
                fontSize = scaledSp(18f),
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                softWrap = false
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun TwoChoiceRow(
    title: String,
    leftLabel: String,
    rightLabel: String,
    rightSelected: Boolean,
    onLeft: () -> Unit,
    onRight: () -> Unit
) {
    val palette = LocalElderPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(
            text = title,
            color = palette.text,
            fontSize = scaledSp(17f),
            fontWeight = FontWeight.Bold
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onLeft,
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (!rightSelected) palette.accentSoft else palette.bg,
                    contentColor = if (!rightSelected) palette.accent else palette.text
                ),
                border = BorderStroke(
                    width = if (!rightSelected) 2.5.dp else 1.5.dp,
                    color = if (!rightSelected) palette.accent else palette.border
                )
            ) {
                Text(
                    text = leftLabel,
                    fontSize = scaledSp(17f),
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
            OutlinedButton(
                onClick = onRight,
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (rightSelected) palette.accentSoft else palette.bg,
                    contentColor = if (rightSelected) palette.accent else palette.text
                ),
                border = BorderStroke(
                    width = if (rightSelected) 2.5.dp else 1.5.dp,
                    color = if (rightSelected) palette.accent else palette.border
                )
            ) {
                Text(
                    text = rightLabel,
                    fontSize = scaledSp(17f),
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}
