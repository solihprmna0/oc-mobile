package ai.opencode.mobilepro.service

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import ai.opencode.mobilepro.MainActivity
import ai.opencode.mobilepro.R

/**
 * Foreground service that keeps the SSE connection (held by the UI/ViewModel while
 * the app is alive) and signals "agent tasks may keep running with the screen off".
 * Started from AppRoot when a server is active and the keep-alive setting is on.
 */
class ConnectionService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "OpenCodeMobilePro::ConnectionService"
        ).apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
        startInForeground(connectedServerName(this))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground(connectedServerName(this))
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { wakeLock?.release() }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startInForeground(serverName: String) {
        val notification = buildNotification(serverName)
        runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        }.onFailure {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(serverName: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val body = if (serverName.isBlank()) {
            getString(R.string.notif_running_title)
        } else {
            getString(R.string.notif_running_body, serverName)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(getString(R.string.notif_running_title))
            .setContentText(body)
            .setContentIntent(openIntent)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "ocmp_connection"
        const val NOTIFICATION_ID = 1001
        private const val WAKE_LOCK_TIMEOUT_MS = 12L * 60L * 60L * 1000L

        fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    ctx.getString(R.string.notif_running_title),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = ctx.getString(R.string.keep_alive_hint)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }

        fun connectedServerName(ctx: Context): String = runCatching {
            val app = ctx.applicationContext
            val store = ai.opencode.mobilepro.data.store.ServerStore(app)
            val active = store.activeId() ?: return ""
            store.profiles().firstOrNull { it.id == active }?.name.orEmpty()
        }.getOrDefault("")

        fun start(ctx: Context) {
            ensureChannel(ctx)
            val intent = Intent(ctx, ConnectionService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(intent)
                } else {
                    ctx.startService(intent)
                }
            }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, ConnectionService::class.java)) }
        }
    }
}
