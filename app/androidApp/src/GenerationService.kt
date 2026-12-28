package io.github.kineks0_0.luminaweave

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import io.github.kineks0_0.luminaweave.app.LiveGeneration

class GenerationService : Service() {
    private class Update(val id: Int, val generation: LiveGeneration) {
        val started = System.currentTimeMillis()
    }

    companion object {
        private const val Channel = "generation"
        private const val NotificationId = 1
        private const val UpdateId = "generationId"
        private val main = Handler(Looper.getMainLooper())
        private var tasks = 0
        private var running: GenerationService? = null
        private var nextId = 0
        private val updates = mutableListOf<Update>()

        fun show(generation: LiveGeneration): () -> Unit {
            val update = Update(++nextId, generation)
            updates.add(update)
            running?.refresh()
            return {
                val visible = updates.lastOrNull() === update
                updates.remove(update)
                if (visible) running?.refresh()
            }
        }

        fun open(intent: Intent) {
            val id = intent.getIntExtra(UpdateId, 0)
            updates.find { it.id == id }?.generation?.open()
        }

        fun begin(context: Context): () -> Unit {
            if (tasks++ == 0) {
                val intent = Intent(context, GenerationService::class.java)
                try {
                    context.startForegroundService(intent)
                } catch (_: IllegalStateException) {
                    unavailable(context)
                } catch (_: SecurityException) {
                    unavailable(context)
                }
            }
            return { main.post { if (--tasks == 0) running?.stopSelf() } }
        }

        private fun unavailable(context: Context) {
            Toast.makeText(context, "后台生成不可用，请保持应用在前台", Toast.LENGTH_LONG).show()
        }
    }

    class Actions : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val update = updates.lastOrNull() ?: return
            if (intent.getIntExtra(UpdateId, 0) != update.id) return
            when (intent.action) {
                "stop" -> update.generation.stop()
                "dismiss" -> {
                    updates.clear()
                    running?.stopRefresh()
                }
            }
        }
    }

    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var lastCount: Int? = null
    private val tick = Runnable {
        val count = updates.lastOrNull()?.generation?.characters?.invoke()
        if (count != lastCount) refresh() else scheduleRefresh()
    }

    private fun scheduleRefresh() {
        if (lastCount != null) main.postDelayed(tick, 1000)
    }

    private fun stopRefresh() = main.removeCallbacks(tick)

    private fun refresh() {
        stopRefresh()
        notifications.notify(NotificationId, notification())
        scheduleRefresh()
    }

    private fun action(name: String, id: Int): PendingIntent {
        val intent = Intent(this, Actions::class.java).setAction(name).putExtra(UpdateId, id)
        return PendingIntent.getBroadcast(this, id, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun notification(): Notification {
        val update = updates.lastOrNull()
        val id = update?.id ?: 0
        val open = Intent(this, MainActivity::class.java).putExtra(UpdateId, id)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val builder = Notification.Builder(this, Channel)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentIntent(PendingIntent.getActivity(this, id, open, PendingIntent.FLAG_IMMUTABLE))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        val count = update?.generation?.characters?.invoke()
        lastCount = count
        if (update == null) return builder.setContentTitle("正在处理模型请求").build()

        val (phase, title) = when (count) {
            null -> "绘制中" to "正在生成插画"
            0 -> "思考中" to "正在等待模型响应"
            else -> "生成中" to "已生成 ${count} 字"
        }
        builder.setContentTitle(title).setWhen(update.started).setUsesChronometer(true)
            .setDeleteIntent(action("dismiss", id))
            .addAction(Notification.Action.Builder(null, "停止生成", action("stop", id)).build())
        if (Build.VERSION.SDK_INT >= 36 && notifications.canPostPromotedNotifications()) {
            builder.setShortCriticalText(phase)
            builder.extras.putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
        }
        return builder.build()
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        notifications.createNotificationChannel(NotificationChannel(Channel, "模型生成", NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(NotificationId, notification())
            running = this
            stopRefresh()
            scheduleRefresh()
            if (tasks == 0) stopSelf(startId)
        } catch (_: IllegalStateException) {
            unavailable(this)
            stopSelf()
        } catch (_: SecurityException) {
            unavailable(this)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        unavailable(this)
        stopSelf()
    }

    override fun onDestroy() {
        stopRefresh()
        running = null
        super.onDestroy()
    }
}
