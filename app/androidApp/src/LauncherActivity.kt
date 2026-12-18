package io.github.kineks0_0.luminaweave

import android.app.Activity
import android.content.Intent
import android.os.Bundle

// 让任务归属主界面，避免切换图标时系统关闭旧启动入口所在的任务。
class LauncherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        })
        finish()
    }
}
