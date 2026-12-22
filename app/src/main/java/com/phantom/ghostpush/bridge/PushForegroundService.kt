package com.phantom.ghostpush.bridge

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.phantom.ghostpush.MainActivity
import com.phantom.ghostpush.R

class PushForegroundService : Service() {

    companion object {
        private const val CHANNEL_PROGRESS = "ghostpush_sync"
        private const val CHANNEL_ALERT = "ghostpush_alert"
        private const val NOTIF_ID_FG = 1001
        private const val NOTIF_ID_ALERT = 1002
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_TEXT = "text"

        fun startOrUpdate(context: Context, title: String, text: String) {
            val intent = Intent(context, PushForegroundService::class.java)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_TEXT, text)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                // Ignore if background restriction prevents foreground start
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, PushForegroundService::class.java))
            } catch (_: Exception) {}
        }

        fun showAlert(context: Context, title: String, text: String) {
            try {
                ensureChannels(context)
                val openIntent = Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                val pi = PendingIntent.getActivity(
                    context, 1, openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notif = NotificationCompat.Builder(context, CHANNEL_ALERT)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(pi)
                    .build()
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID_ALERT, notif)
            } catch (_: Exception) {}
        }

        private fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL_PROGRESS) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_PROGRESS,
                            "กำลังส่งข้อมูล AppSheet",
                            NotificationManager.IMPORTANCE_LOW
                        )
                    )
                }
                if (nm.getNotificationChannel(CHANNEL_ALERT) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_ALERT,
                            "แจ้งเตือนผลการส่งข้อมูล",
                            NotificationManager.IMPORTANCE_HIGH
                        )
                    )
                }
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GhostPush:ApiSyncWakeLock").apply {
                setReferenceCounted(false)
                // Safety cap: 10 minutes max per active queue burst; released immediately in onDestroy()
                acquire(10 * 60 * 1000L)
            }
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        wakeLock = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        acquireWakeLock()
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Ghost Push"
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "กำลังส่งข้อมูลเข้า AppSheet..."
        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .build()
        startForeground(NOTIF_ID_FG, notif)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
