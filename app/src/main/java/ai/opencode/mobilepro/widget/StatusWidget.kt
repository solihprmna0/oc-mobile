package ai.opencode.mobilepro.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.unit.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import ai.opencode.mobilepro.MainActivity
import ai.opencode.mobilepro.R
import ai.opencode.mobilepro.data.store.ServerStore
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Glance's single-`Color` `ColorProvider` factory (day==night) for our fixed dark palette.
 * Note: in Glance 1.1.1 this lives in `androidx.glance.unit`, not `.color`.
 */
private fun fixedColor(argb: Long): ColorProvider =
    ColorProvider(androidx.compose.ui.graphics.Color(argb))

private fun fixedWhite(): ColorProvider =
    ColorProvider(androidx.compose.ui.graphics.Color.White)

/**
 * Home-screen widget: active server name, session count, and a short status line.
 * Data is read directly from [ServerStore] (the same source the app uses) so the
 * widget works even when the app process is not running.
 */
class StatusWidget : GlanceAppWidget() {

    override val sizeMode: androidx.glance.appwidget.SizeMode =
        androidx.glance.appwidget.SizeMode.Single

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = withContext(Dispatchers.IO) { readSnapshot(context) }
        provideContent {
            GlanceTheme {
                StatusWidgetContent(
                    serverName = snapshot.serverName,
                    sessionCount = snapshot.sessionCount,
                    status = snapshot.status
                )
            }
        }
    }

    private data class Snapshot(
        val serverName: String,
        val sessionCount: Int,
        val status: String
    )

    private fun readSnapshot(context: Context): Snapshot = runCatching {
        val store = ServerStore(context.applicationContext)
        val activeId = store.activeId()
        val profile = store.profiles().firstOrNull { it.id == activeId }
        if (profile == null) {
            Snapshot(
                serverName = context.getString(R.string.widget_no_server),
                sessionCount = 0,
                status = context.getString(R.string.status_disconnected)
            )
        } else {
            Snapshot(
                serverName = profile.name.ifBlank { profile.url },
                sessionCount = try {
                    val prefs = context.getSharedPreferences("ocmp_widget", Context.MODE_PRIVATE)
                    prefs.getInt("session_count_${profile.id}", 0)
                } catch (e: Exception) {
                    0
                },
                status = context.getString(R.string.status_connected)
            )
        }
    }.getOrElse {
        Snapshot(
            serverName = context.getString(R.string.widget_no_server),
            sessionCount = 0,
            status = context.getString(R.string.status_disconnected)
        )
    }

    companion object {
        /** Called by the app whenever the session list changes. */
        suspend fun refresh(context: Context, sessionCount: Int = -1) {
            runCatching {
                val store = ServerStore(context.applicationContext)
                val activeId = store.activeId()
                if (sessionCount >= 0 && activeId != null) {
                    context.getSharedPreferences("ocmp_widget", Context.MODE_PRIVATE)
                        .edit()
                        .putInt("session_count_$activeId", sessionCount)
                        .apply()
                }
                val manager = GlanceAppWidgetManager(context)
                val ids = manager.getGlanceIds(StatusWidget::class.java)
                ids.forEach { StatusWidget().update(context, it) }
            }
        }

        fun refreshAsync(context: Context) {
            CoroutineScope(Dispatchers.IO).launch {
                refresh(context.applicationContext)
            }
        }
    }

    @Composable
    private fun StatusWidgetContent(serverName: String, sessionCount: Int, status: String) {
        val ctx = androidx.glance.LocalContext.current
        val openApp = actionRunCallback<OpenAppCallback>(
            actionParametersOf(OpenAppCallback.ServerNameKey to serverName)
        )
        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(fixedColor(0xFF0B0F14))
                .clickable(openApp)
                .padding(14.dp)
        ) {
            Column(modifier = GlanceModifier.fillMaxSize()) {
                Text(
                    text = ctx.getString(R.string.app_name),
                    style = TextStyle(
                        color = fixedColor(0xFF7DD3FC),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
                Spacer(modifier = GlanceModifier.height(6.dp))
                Text(
                    text = serverName,
                    style = TextStyle(
                        color = fixedWhite(),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 2
                )
                Spacer(modifier = GlanceModifier.height(4.dp))
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = GlanceModifier
                            .background(fixedColor(0xFF22C55E))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = status,
                            style = TextStyle(
                                color = fixedWhite(),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        )
                    }
                    Spacer(modifier = GlanceModifier.height(0.dp))
                    Text(
                        text = ctx.getString(R.string.widget_sessions, sessionCount),
                        style = TextStyle(
                            color = fixedColor(0xFF9CA3AF),
                            fontSize = 12.sp
                        ),
                        modifier = GlanceModifier.padding(start = 10.dp)
                    )
                }
            }
        }
    }
}

class StatusWidgetReceiver : androidx.glance.appwidget.GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StatusWidget()
}

class OpenAppCallback : ActionCallback {
    companion object {
        val ServerNameKey = ActionParameters.Key<String>("server_name")
    }

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        context.startActivity(intent)
        runCatching { StatusWidget().update(context, glanceId) }
    }
}
