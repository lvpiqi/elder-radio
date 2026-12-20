package com.elderradio.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.elderradio.app.MainActivity
import com.elderradio.app.R

/**
 * 轻量前台保活服务（替代易在国产机/混淆下挂死的跨进程 MediaController 绑定）：
 * - 熄屏/切回桌面持续流畅播放不被系统杀后台
 * - 通知栏显示当前电台名，点击直接回到收音机首页
 */
class RadioPlaybackService : Service() {

    companion object {
        private const val CHANNEL_ID = "elder_radio_playback_channel"
        private const val NOTIF_ID = 1001
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_PLAYING = "extra_playing"
        private const val ACTION_UPDATE = "com.elderradio.app.ACTION_UPDATE_NOTIFICATION"
        private const val ACTION_STOP = "com.elderradio.app.ACTION_STOP_SERVICE"

        fun updateNotification(context: Context, stationName: String, isPlaying: Boolean) {
            runCatching {
                val intent = Intent(context, RadioPlaybackService::class.java).apply {
                    action = ACTION_UPDATE
                    putExtra(EXTRA_TITLE, stationName)
                    putExtra(EXTRA_PLAYING, isPlaying)
                }
                if (isPlaying) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                val intent = Intent(context, RadioPlaybackService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(intent)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "大字收音机" }
        val isPlaying = intent?.getBooleanExtra(EXTRA_PLAYING, true) ?: true
        val notification = buildNotification(title, isPlaying)

        if (isPlaying) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIF_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    )
                } else {
                    startForeground(NOTIF_ID, notification)
                }
            }
        } else {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(NOTIF_ID, notification)
            stopForegroundCompat()
        }

        return START_STICKY
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_DETACH)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(false)
            }
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "收音机后台播放",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持熄屏和切后台时收音机持续流畅播放"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(stationName: String, isPlaying: Boolean): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(stationName)
            .setContentText(if (isPlaying) "正在播放 · 点击返回大字收音机" else "已暂停 · 点击继续收听")
            .setContentIntent(pi)
            .setOngoing(isPlaying)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
