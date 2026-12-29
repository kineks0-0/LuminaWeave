package io.github.kineks0_0.luminaweave.ui.settings.appearance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.SendAnimation
import io.github.kineks0_0.luminaweave.ui.chat.components.SendAnimationHost
import io.github.kineks0_0.luminaweave.ui.chat.components.optionsOrigin
import io.github.kineks0_0.luminaweave.ui.chat.components.sendButtonOrigin
import io.github.kineks0_0.luminaweave.ui.chat.components.sendBarOrigin
import io.github.kineks0_0.luminaweave.ui.chat.components.sendTextOrigin
import io.github.kineks0_0.luminaweave.ui.chat.components.userBubble
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.delay

@Composable
internal fun SendPreviewPage(state: AppState, close: () -> Unit) {
    val style = state.sendAnimation
    var slow by remember { mutableStateOf(false) }
    var replay by remember { mutableIntStateOf(0) }
    DetailPage("发送动画", close) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = GroupSpacing)) {
            AnimationChoices(SendAnimation.entries, style, { it.label }) {
                if (style != it) state.changeSendAnimation(it)
                replay++
            }
            PreviewControls(slow, { slow = it }, { replay++ })
            CompositionLocalProvider(LocalMotionScale provides if (slow) 3 else 1) {
                key(style, slow, replay) {
                    SendAnimationHost(style) { send ->
                        val sample = "一起去看晚霞吧。"
                        var sent by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) {
                            delay(400)
                            sent = true
                            send(1)
                        }
                        Column(Modifier.fillMaxWidth().background(PageSurface, RoundedCornerShape(PanelRadius)).padding(12.dp)) {
                            Text("雨停了，要出去走走吗？", Modifier.replyBubble(), style = LocalStyles.current.message(false))
                            Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.CenterEnd) {
                                if (sent) Text(sample, Modifier.userBubble(1), style = LocalStyles.current.message(true))
                            }
                            Row(Modifier.fillMaxWidth().sendBarOrigin().background(ComposerSurface, RoundedCornerShape(ComposerRadius))
                                .padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                if (state.showComposerOptions) {
                                    Box(Modifier.size(38.dp).optionsOrigin(), contentAlignment = Alignment.Center) {
                                        Glyph(AppIcons.ChatOptions, size = 25, tint = ComposerInk)
                                    }
                                }
                                Text(if (sent) "说点什么…" else sample, Modifier.weight(1f).padding(horizontal = 8.dp).sendTextOrigin(),
                                    style = ComposerTextStyle, color = if (sent) ComposerHint else ComposerInk)
                                Box(Modifier.size(38.dp).sendButtonOrigin().background(if (sent) DisabledSendBackground else SendColor, CircleShape),
                                    contentAlignment = Alignment.Center) {
                                    Glyph(AppIcons.Send, size = 27, tint = if (sent) Muted else OnSend)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
