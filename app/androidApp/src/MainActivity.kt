package io.github.kineks0_0.luminaweave

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.tooling.preview.Preview

class MainActivity : ComponentActivity() {
    private val notificationChat = mutableStateOf<Int?>(null)

    override fun onStart() {
        super.onStart()
        GenerationService.appVisible = true
    }

    override fun onStop() {
        GenerationService.appVisible = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        notificationChat.value = GenerationService.chatId(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        var darkBars = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        var lightStatusIcons: Boolean? = null
        val status = SystemBarStyle.auto(Color.TRANSPARENT, Color.BLACK) { lightStatusIcons ?: darkBars }
        val navigation = SystemBarStyle.auto(Color.TRANSPARENT, Color.BLACK) { darkBars }
        enableEdgeToEdge(status, navigation)
        val preferences = getSharedPreferences("onboarding", MODE_PRIVATE)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) notificationChat.value = GenerationService.chatId(intent)
        // 列表回收聚焦的 WebView 时，由容器接收回退焦点，避免在测量中再次搜索列表。
        findViewById<ViewGroup>(android.R.id.content).apply {
            descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            isFocusableInTouchMode = true
        }
        setContent {
            LuminaApp(
                showWelcome = !preferences.getBoolean("seen", false),
                databasePath = noBackupFilesDir.resolve("chats.db").path,
                cacheDirectory = cacheDir,
                beginModelTask = {
                    val finish = GenerationService.begin(applicationContext)
                    if (Build.VERSION.SDK_INT >= 33 && !preferences.getBoolean("askedNotifications", false) &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        preferences.edit().putBoolean("askedNotifications", true).apply()
                        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                    }
                    finish
                },
                beginLiveGeneration = GenerationService::show,
                notificationChatId = notificationChat.value,
                onNotificationHandled = { notificationChat.value = null },
                onReady = { reportFullyDrawn() },
                onDarkThemeChanged = { dark ->
                    if (darkBars != dark) {
                        darkBars = dark
                        enableEdgeToEdge(status, navigation)
                    }
                },
                onStatusBarIconsChanged = { light ->
                    val previous = lightStatusIcons ?: darkBars
                    lightStatusIcons = light
                    if (previous != (light ?: darkBars)) enableEdgeToEdge(status, navigation)
                }
            ) {
                preferences.edit().putBoolean("seen", true).apply()
            }
        }
    }
}

@Preview
@Composable
fun AppAndroidPreview() {
    App()
}
