package io.github.kineks0_0.luminaweave.ui.chat.components.composer

import android.content.res.Configuration
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal actual fun predictionKeyboardActive(): Boolean {
    val config = LocalConfiguration.current
    return WindowInsets.isImeVisible || (config.keyboard == Configuration.KEYBOARD_QWERTY &&
        config.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES)
}
