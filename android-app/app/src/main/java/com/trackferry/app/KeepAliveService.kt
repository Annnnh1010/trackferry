package com.trackferry.app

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

/**
 * 放歌时的前台服务，也是锁屏和通知栏上那张播放卡片。
 *
 * WebView 里的声音在没有前台服务时会被系统在几十秒内断掉；卡片上的上一首、暂停、下一首
 * 交给 [Playback]，再由它转给页面。
 */
class KeepAliveService : Service() {

    companion object {
        private const val OLD_CHANNEL = "trackferry-run"
        private const val CHANNEL = "trackferry-playing"
        private const val ID = 41
        private const val ACT = "com.trackferry.app.MEDIA"

        /** 拉起服务。系统不让后台拉起时就算了：页面照放，只是这一刻没有卡片。 */
        fun start(context: Context) {
            val intent = Intent(context, KeepAliveService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            } catch (_: RuntimeException) { }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, KeepAliveService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            // 旧版本用的是「最低」重要性，锁屏上不显示；换一个渠道，旧的删掉。
            mgr.deleteNotificationChannel(OLD_CHANNEL)
            if (mgr.getNotificationChannel(CHANNEL) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(CHANNEL, getString(R.string.keep_alive_channel), NotificationManager.IMPORTANCE_LOW)
                        .apply { setShowBadge(false); lockscreenVisibility = Notification.VISIBILITY_PUBLIC }
                )
            }
        }
        Playback.changed = { show() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(ACT)?.let { Playback.send(it) }
        show()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Playback.changed = null
        super.onDestroy()
    }

    private fun action(cmd: String, code: Int, icon: Int, label: String): Notification.Action {
        val pi = PendingIntent.getService(
            this, code, Intent(this, KeepAliveService::class.java).putExtra(ACT, cmd),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        @Suppress("DEPRECATION")
        return Notification.Action.Builder(icon, label, pi).build()
    }

    private fun show() {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, WebActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
        b.setSmallIcon(R.drawable.trackferry_icon)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        val session = Playback.session
        if (session != null && Playback.loaded) {
            b.setContentTitle(Playback.title)
                .setContentText(Playback.artist)
                .setLargeIcon(Playback.art)
                .addAction(action("previous", 1, android.R.drawable.ic_media_previous, "上一首"))
                .addAction(
                    if (Playback.playing) action("pause", 2, android.R.drawable.ic_media_pause, "暂停")
                    else action("play", 3, android.R.drawable.ic_media_play, "播放")
                )
                .addAction(action("next", 4, android.R.drawable.ic_media_next, "下一首"))
                .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
        } else {
            b.setContentTitle(getString(R.string.keep_alive_title))
        }
        val n = b.build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(ID, n)
    }
}
