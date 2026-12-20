# 保持 Media3、ViewModel 构造函数与前台服务安全混淆
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
-keep class com.elderradio.app.ui.RadioViewModel { <init>(android.app.Application); }
-keep class com.elderradio.app.player.RadioPlaybackService { *; }

