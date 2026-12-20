package io.github.kineks0_0.luminaweave

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast

class GenerationService : Service() {
    companion object {
        private const val Channel = "generation"
        private val main = Handler(Looper.getMainLooper())
        private var tasks = 0
        private var running: GenerationService? = null

        fun begin(context: Context): () -> Unit {
            if (tasks++ == 0) {
                val intent = Intent(context, GenerationService::class.java)
                try {
                    if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
                    else context.startService(intent)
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

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(Channel, "模型生成", NotificationManager.IMPORTANCE_LOW)
            )
            Notification.Builder(this, Channel)
        } else Notification.Builder(this)
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        val notification = builder.setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("正在处理模型请求").setContentIntent(pending).setOngoing(true).build()
        try {
            startForeground(1, notification)
            running = this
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
        running = null
        super.onDestroy()
    }
}
