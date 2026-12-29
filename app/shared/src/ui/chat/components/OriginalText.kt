package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage

@Composable
internal fun originalText(message: ChatMessage): String {
    if (message.page?.loaded != false) return message.text
    val text by produceState("", message) {
        message.page.preload()
        value = message.text
    }
    return text
}
