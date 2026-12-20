# 大字收音机（老年人专用安卓广播 APP）

一款专为老年人设计的极简、大字、高对比度安卓原生收音机 APP：打开即首页、收藏置顶显示、自动识别所在城市优先展示本地电台、一点即播、最稳最轻。

## 目录结构

- `prototype/index.html`：交互式手机原型图（单文件无外链，直接用浏览器打开即可点击预览）。
- `android-app/`：原生 Android 工程（Kotlin + Jetpack Compose + Media3 ExoPlayer）。
- `catalog/stations_catalog.json`：标准远程在线热更新清单（可托管在 GitHub/Gitee，随时增删电台或推送新版本 APK，老人免重装即可同步）。
- `.github/workflows/build-apk.yml`：GitHub Actions 云端一键编译 APK 工作流（本地无需安装 Android Studio）。

## 核心特性

1. **首页收藏置顶**：每张电台卡片右侧配有超大带文字按钮（`☆ 收藏` / `★ 已收藏`），收藏后立即置顶显示在首页最上方，重启不丢失。
2. **省市区三级自动定位 · 本地电台优先**：
   - 优先通过安卓原生 `LocationManager` 粗略定位识别当前所在的**省 / 市 / 区县**（如 `山东 · 泰安 · 肥城`），不依赖 Google Play 服务，适配国内所有安卓机。
   - 若定位权限被拒绝或无信号，自动静默降级为 IP 城市定位，零打扰。
   - 内置 **227 个已实测连通的全国 28 省市 + 山东全套（含济南新闻综合、山东综合/交通/经济/文艺及多地市）+ 央广精选直播流**。
   - 本地电台按 **区县 → 地级市 → 省级核心台 → 本省主流台** 自动排序，保证任何县市打开都不空屏。
3. **支持在线热更新（电台列表 + APP 版本）**：
   - **开箱免配置在线更新**：首页本地栏和“设置”里点击 **【🔄 在线更新】**，自动实时从公开广播目录拉取当前省市区最新可用电台并缓存到本地（同时每 12 小时联网自动静默刷新一次）。
   - **自定义远程清单热更新**：修改本仓库 `catalog/stations_catalog.json`（比如新增某个县级融媒电台、替换失效链接、或填写新版 `latestAppVersionCode` + `apkDownloadUrl`），在 APP 的“设置 → 子女维护”填入该 JSON 的直链即可随时热更新电台和推送新版 APK。
3. **适老化极简操作**：
   - 单页闭环，无登录、无广告、无多级复杂页面，点击卡片直接播放。
   - 底部常驻超大控台：`⏮ 上一台`、`⏸ 暂停 / ▶ 播放`、`下一台 ⏭` 及屏幕内 `音量- / 音量+`。
   - 支持 **标准大字 / 超大关怀** 两档字号、**护眼暖白 / 夜间深黑** 配色、**换台语音播报台名**、**睡眠定时关闭**（15/30/60 分钟）。
4. **后台稳定播放**：
   - 基于 AndroidX Media3 (`ExoPlayer` + `MediaSessionService`)，支持熄屏后台播放、锁屏/通知栏控制、来电自动暂停、蓝牙/耳机断开暂停。
   - 断网温和提示，信号波动自动重连，网络恢复后自动续播。

## 如何打包成 APK 安装到手机

### 方式一：云端免费自动打包（推荐，电脑无需安装 Android Studio）
1. 将本目录推送到你自己的 GitHub 仓库（公开或私有均可）。
2. 打开仓库顶部的 **Actions** 页面 → 选择 **Build ElderRadio APK** → 点击 **Run workflow**（或推送代码后自动触发）。
3. 等待约 2~3 分钟构建完成，在页面底部的 **Artifacts** 中下载 `ElderRadio-Release-APK`，传到老人安卓手机直接安装即可。

### 方式二：本机用 Android Studio 编译
1. 安装 [Android Studio](https://developer.android.com/studio)（内置 JDK 17 与 Android SDK）。
2. 选择 **Open** 打开 `android-app` 目录，等待 Gradle 自动同步。
3. 顶部菜单点击 **Build → Build Bundle(s) / APK(s) → Build APK(s)**，生成的 APK 位于 `android-app/app/build/outputs/apk/`。
