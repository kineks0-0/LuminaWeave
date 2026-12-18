package io.github.kineks0_0.luminaweave

import androidx.compose.runtime.remember
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.pollSystemTheme
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.unit.dp
import java.io.File

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    // Linux 默认只在启动时读取系统外观。
    ComposeUiFlags.pollSystemTheme = true
    application {
        Window(onCloseRequest = ::exitApplication, title = "LuminaWeave",
            state = rememberWindowState(width = 440.dp, height = 850.dp)) {
            val databasePath = remember {
                val directory = File(System.getProperty("user.home"), ".luminaweave")
                directory.mkdirs()
                directory.resolve("chats.db").path
            }
            LuminaApp(databasePath = databasePath)
        }
    }
}
