package io.github.kineks0_0.luminaweave

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        var darkBars = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.BLACK) { darkBars }
        enableEdgeToEdge(bars, bars)
        val preferences = getSharedPreferences("onboarding", MODE_PRIVATE)
        super.onCreate(savedInstanceState)
        setContent {
            LuminaApp(
                showWelcome = !preferences.getBoolean("seen", false),
                databasePath = noBackupFilesDir.resolve("chats.db").path,
                onDarkThemeChanged = { dark ->
                    darkBars = dark
                    enableEdgeToEdge(bars, bars)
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
