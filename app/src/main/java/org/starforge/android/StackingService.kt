package org.starforge.android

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
import android.os.PowerManager

/**
 * Keeps long stacking work in a foreground process while STARFORGE is backgrounded.
 * The integration itself remains on the existing single-worker executor.
 */
class StackingService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ensureChannel(this)
            val text = intent?.getStringExtra(EXTRA_TEXT) ?: "Stacking berjalan"
            val notification = buildNotification(this, text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                // Android 15+: STARFORGE is processing photo assets, not syncing network data.
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            running = false
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            try {
                val power = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "starforge:stacking").apply {
                    setReferenceCounted(false)
                    acquire(MAX_HOLD_MS)
                }
            } catch (_: Exception) {
                // Foreground execution remains useful even if a wake lock is unavailable.
            }
        }
        running = true
        return START_NOT_STICKY
    }

    // Android 15+ gives media-processing foreground work a bounded runtime.
    // Cancel native work, then stop immediately within the platform grace period.
    override fun onTimeout(startId: Int, fgsType: Int) {
        try { NativeBridge.cancelStacking16() } catch (_: Throwable) { }
        stopSelf(startId)
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        running = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "starforge_stacking"
        private const val NOTIFICATION_ID = 4101
        private const val EXTRA_TEXT = "text"
        private const val MAX_HOLD_MS = 6L * 60L * 60L * 1000L
        private const val MIN_UPDATE_INTERVAL_MS = 900L

        @Volatile
        var running: Boolean = false
            private set

        @Volatile
        private var lastUpdateMs = 0L

        fun start(context: Context, text: String) {
            if (running) return
            running = true
            try {
                val intent = Intent(context, StackingService::class.java).putExtra(EXTRA_TEXT, text)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                running = false
            }
        }

        fun update(context: Context, text: String) {
            if (!running) return
            val now = System.currentTimeMillis()
            if (now - lastUpdateMs < MIN_UPDATE_INTERVAL_MS) return
            lastUpdateMs = now
            try {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIFICATION_ID, buildNotification(context, text))
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, StackingService::class.java))
            } catch (_: Exception) {
            }
            running = false
        }

        private fun ensureChannel(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "STARFORGE Stacking", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }

        private fun buildNotification(context: Context, text: String): Notification {
            val open = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            return Notification.Builder(context, CHANNEL_ID)
                .setContentTitle("STARFORGE")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .build()
        }
    }
}
