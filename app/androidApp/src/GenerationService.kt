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
        private const val CompletedTag = "completed"
        private const val UpdateId = "generationId"
        private const val ChatId = "generationChatId"
        private val main = Handler(Looper.getMainLooper())
        private var tasks = 0
        private var running: GenerationService? = null
        private var nextId = 0
        private val updates = mutableListOf<Update>()
        private var appVisible = false

        fun onAppStart(context: Context) {
            appVisible = true
            running?.apply {
                stopRefresh()
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
            val manager = context.getSystemService(NotificationManager::class.java)
            for (notice in manager.activeNotifications) {
                if (notice.tag == CompletedTag) manager.cancel(CompletedTag, notice.id)
            }
        }

        fun onAppStop() {
            appVisible = false
            if (tasks > 0) running?.showForeground()
        }

        fun show(generation: LiveGeneration): (Boolean) -> Unit {
            val update = Update(++nextId, generation)
            updates.add(update)
            running?.refresh()
            return { completed ->
                val visible = updates.lastOrNull() === update
                val tracked = updates.remove(update)
                if (visible) running?.refresh()
                if (tracked && completed && !appVisible) running?.notifyCompleted(update)
            }
        }

        fun chatId(intent: Intent) = intent.getIntExtra(ChatId, 0).takeIf { it > 0 }

        fun begin(context: Context): () -> Unit {
            if (tasks++ == 0) {
                val intent = Intent(context, GenerationService::class.java)
                try {
                    if (appVisible) context.startService(intent) else context.startForegroundService(intent)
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
        if (appVisible) return
        stopRefresh()
        notifications.notify(NotificationId, notification())
        scheduleRefresh()
    }

    private fun action(name: String, id: Int): PendingIntent {
        val intent = Intent(this, Actions::class.java).setAction(name).putExtra(UpdateId, id)
        return PendingIntent.getBroadcast(this, id, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun builder(chatId: Int): Notification.Builder {
        val open = Intent(this, MainActivity::class.java).putExtra(ChatId, chatId)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return Notification.Builder(this, Channel)
            .setSmallIcon(R.drawable.ic_generation)
            .setContentIntent(PendingIntent.getActivity(this, chatId, open, PendingIntent.FLAG_IMMUTABLE))
            .setOnlyAlertOnce(true)
    }

    private fun notifyCompleted(update: Update) {
        val chatId = update.generation.chatId
        val count = update.generation.characters?.invoke()
        val seconds = (System.currentTimeMillis() - update.started) / 1000
        val elapsed = if (seconds < 1) "用时不足 1 秒" else "用时 ${seconds} 秒"
        val notification = builder(chatId)
            .setContentTitle(if (count == null) "插画已完成" else "回复已完成")
            .setContentText(if (count == null) elapsed else "%,d 字 · %s".format(count, elapsed))
            .setAutoCancel(true)
            .build()
        // 完成通知按会话合并，独立于前台服务的生命周期。
        notifications.notify(CompletedTag, chatId, notification)
    }

    private fun notification(): Notification {
        val update = updates.lastOrNull()
        val builder = builder(update?.generation?.chatId ?: 0).setOngoing(true)
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        val count = update?.generation?.characters?.invoke()
        lastCount = count
        if (update == null) return builder.setContentTitle("正在处理模型请求").build()

        val (phase, title) = when (count) {
            null -> "绘制中" to "正在生成插画"
            0 -> "思考中" to "正在等待模型响应"
            else -> "$count 字" to "正在生成回复"
        }
        if (count != null && count > 0) builder.setContentText("已生成 %,d 字".format(count))
        builder.setContentTitle(title).setWhen(update.started).setUsesChronometer(true)
            .setDeleteIntent(action("dismiss", update.id))
            .addAction(Notification.Action.Builder(null, "停止生成", action("stop", update.id)).build())
        if (Build.VERSION.SDK_INT >= 36 && notifications.canPostPromotedNotifications()) {
            builder.setShortCriticalText(phase)
            builder.extras.putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
        }
        return builder.build()
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        notifications.createNotificationChannel(NotificationChannel(Channel, "模型生成", NotificationManager.IMPORTANCE_LOW))
        running = this
        if (!appVisible) showForeground()
        if (tasks == 0) stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun showForeground() {
        try {
            startForeground(NotificationId, notification())
            stopRefresh()
            scheduleRefresh()
        } catch (_: IllegalStateException) {
            unavailable(this)
            stopSelf()
        } catch (_: SecurityException) {
            unavailable(this)
            stopSelf()
        }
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
