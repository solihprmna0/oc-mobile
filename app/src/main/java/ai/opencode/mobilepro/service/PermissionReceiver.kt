package ai.opencode.mobilepro.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ai.opencode.mobilepro.R
import ai.opencode.mobilepro.data.api.OpenCodeApi
import ai.opencode.mobilepro.data.model.PermissionRequestInfo
import ai.opencode.mobilepro.data.store.ServerStore

/**
 * Notification helper for `permission.asked` events. Posts a notification with
 * Approve / Always / Reject actions that answer the request without opening the app.
 */
object PermissionNotifications {

    const val CHANNEL_ID = "ocmp_permissions"

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                ctx.getString(R.string.permission_title),
                NotificationManager.IMPORTANCE_HIGH
            ).apply { description = ctx.getString(R.string.permission_title) }
            nm.createNotificationChannel(channel)
        }
    }

    fun notificationId(requestId: String): Int = requestId.hashCode()

    fun notify(ctx: Context, req: PermissionRequestInfo, sessionTitle: String = "") {
        ensureChannel(ctx)
        val approve = actionPendingIntent(ctx, PermissionReceiver.ACTION_APPROVE, req)
        val always = actionPendingIntent(ctx, PermissionReceiver.ACTION_ALWAYS, req)
        val reject = actionPendingIntent(ctx, PermissionReceiver.ACTION_REJECT, req)

        val label = listOf(req.permission, req.patterns.firstOrNull())
            .filter { !it.isNullOrBlank() }
            .distinct()
            .joinToString(" ")
            .ifBlank { req.permission.ifBlank { req.id } }

        val body = if (sessionTitle.isNotBlank()) {
            ctx.getString(R.string.notif_permission_body, label, sessionTitle)
        } else {
            ctx.getString(R.string.permission_body, label)
        }

        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(ctx.getString(R.string.notif_permission_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .addAction(0, ctx.getString(R.string.notif_approve), approve)
            .addAction(0, ctx.getString(R.string.notif_always), always)
            .addAction(0, ctx.getString(R.string.notif_reject), reject)
            .build()

        runCatching {
            NotificationManagerCompat.from(ctx).notify(notificationId(req.id), notification)
        }
    }

    fun cancel(ctx: Context, requestId: String) {
        runCatching {
            NotificationManagerCompat.from(ctx).cancel(notificationId(requestId))
        }
    }

    private fun actionPendingIntent(
        ctx: Context,
        action: String,
        req: PermissionRequestInfo
    ): PendingIntent {
        val intent = Intent(ctx, PermissionReceiver::class.java).apply {
            this.action = action
            putExtra(PermissionReceiver.EXTRA_SESSION_ID, req.sessionID)
            putExtra(PermissionReceiver.EXTRA_REQUEST_ID, req.id)
        }
        return PendingIntent.getBroadcast(
            ctx,
            (action + req.id).hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
}

/**
 * Handles the Approve / Always / Reject notification actions: replies to the
 * permission request via the active server profile, cancels its notification,
 * and tells the user what happened.
 */
class PermissionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val decision = when (action) {
            ACTION_APPROVE -> "once"
            ACTION_ALWAYS -> "always"
            ACTION_REJECT -> "reject"
            else -> return
        }
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
            ?: intent.getStringExtra("sessionId").orEmpty()
        val requestId = intent.getStringExtra(EXTRA_REQUEST_ID)
            ?: intent.getStringExtra("requestId").orEmpty()
        if (sessionId.isBlank() || requestId.isBlank()) return

        PermissionNotifications.cancel(context, requestId)

        val appContext = context.applicationContext
        val resultIntent = goAsync()
        scope.launch {
            try {
                val store = ServerStore(appContext)
                val activeId = store.activeId()
                val profile = store.profiles().firstOrNull { it.id == activeId }
                if (profile != null) {
                    OpenCodeApi(profile).replyPermission(sessionId, requestId, decision)
                }
                val msgRes = if (decision == "reject") {
                    R.string.permission_rejected_toast
                } else {
                    R.string.permission_approved_toast
                }
                // Toast needs a Looper — the scope runs on IO, so hop to Main.
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, msgRes, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, R.string.error_generic, Toast.LENGTH_LONG).show()
                }
            } finally {
                resultIntent.finish()
            }
        }
    }

    companion object {
        const val ACTION_APPROVE = "ai.opencode.mobilepro.APPROVE"
        const val ACTION_REJECT = "ai.opencode.mobilepro.REJECT"
        const val ACTION_ALWAYS = "ai.opencode.mobilepro.ALWAYS"
        const val EXTRA_SESSION_ID = "sessionID"
        const val EXTRA_REQUEST_ID = "requestID"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
