package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.pressFeedback
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.CoroutineScope

@Composable
internal fun MessageComposer(
    chat: Conversation,
    ready: Boolean,
    compact: Boolean,
    predictionScope: CoroutineScope,
    onOptions: (() -> Unit)?,
    focusRequest: Int = 0,
    submit: () -> Unit
) {
    val focus = LocalFocusManager.current
    var fieldFocused by remember(chat.active) { mutableStateOf(false) }
    val canSend = ready && !chat.busy
    val enabled = chat.generating || canSend
    fun send(candidate: String?) {
        if (candidate != null && !chat.busy && chat.draft.isEmpty()) chat.draft = candidate
        submit()
    }

    val shape = RoundedCornerShape(ComposerRadius)
    Row(
        Modifier.padding(horizontal = 13.dp, vertical = 8.dp).fillMaxWidth()
            .shadow(ComposerElevation, shape, ambientColor = ComposerAmbientShadow, spotColor = ComposerSpotShadow)
            .background(ComposerSurface, shape).border(ComposerBorder, ComposerOutline, shape)
            .padding(horizontal = 8.dp, vertical = if (compact) 0.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onOptions != null) IconButton(onOptions, enabled = ready) { Glyph(AppIcons.Sliders, "会话选项", 26) }
        // 分支各有自己的草稿，切换时也要重置输入法的组合文本和光标位置。
        val candidate = key(chat.active) {
            val requester = remember { FocusRequester() }
            var field by remember { mutableStateOf(TextFieldValue(chat.draft, TextRange(chat.draft.length))) }
            val value = if (field.text == chat.draft) field else TextFieldValue(chat.draft, TextRange(chat.draft.length))
            if (value !== field) SideEffect { field = value }
            var handledFocus by remember { mutableIntStateOf(focusRequest) }
            LaunchedEffect(focusRequest) {
                if (focusRequest != handledFocus) {
                    handledFocus = focusRequest
                    field = TextFieldValue(chat.draft, TextRange(chat.draft.length))
                    // 等待新草稿完成布局后再聚焦，避免输入会话读取旧文本布局越界。
                    withFrameNanos {}
                    requester.requestFocus()
                }
            }
            val prediction = rememberPrediction(chat, value, ready, fieldFocused, predictionScope)
            val hint = if (prediction.pendingSpace) prediction.suffix.removePrefix(" ") else prediction.suffix
            val reply = hint.takeIf { value.text.isEmpty() && it.isNotBlank() && chat.library.sendCandidate }
            BasicTextField(
                value = value,
                onValueChange = {
                    field = prediction.edit(field, it)
                    if (chat.draft != field.text) chat.draft = field.text
                },
                modifier = Modifier.weight(1f).focusRequester(requester).onFocusChanged { fieldFocused = it.isFocused }
                    .padding(horizontal = 8.dp, vertical = 7.dp)
                    .semantics { contentDescription = "消息输入框" }
                    .onPreviewKeyEvent {
                        if (it.key == Key.Enter && !it.isShiftPressed && it.type == KeyEventType.KeyDown && value.composition == null) {
                            if (canSend) send(reply)
                            true
                        } else false
                    },
                visualTransformation = if (hint.isEmpty()) VisualTransformation.None else predictionText(hint, ComposerHint),
                textStyle = ComposerTextStyle,
                maxLines = 5, cursorBrush = SolidColor(Ink)
            ) { editor ->
                Box(Modifier.fillMaxWidth()) {
                    if (chat.draft.isEmpty() && hint.isEmpty()) Text("说点什么…", Modifier.align(Alignment.CenterStart),
                        fontSize = RowTextStyle.fontSize, color = ComposerHint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    editor()
                }
            }
            reply
        }
        val press = remember { MutableInteractionSource() }
        Box(
            Modifier.size(TouchTarget).pressFeedback(press).clip(CircleShape)
                .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button,
                    interactionSource = press) {
                    // 列表重排前释放网页焦点，避免移除 AndroidView 时同步触发焦点搜索。
                    if (!fieldFocused) focus.clearFocus(force = true)
                    send(candidate)
                }
                .semantics {
                    contentDescription = when {
                        chat.generating -> "停止生成"
                        candidate != null -> "发送候选"
                        chat.draft.isBlank() -> "继续"
                        else -> "发送"
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val button = Modifier.size(if (compact) 38.dp else TouchTarget)
                .background(if (enabled) Ink else DisabledSendBackground, CircleShape)
            Crossfade(chat.generating, modifier = button, animationSpec = tween(FeedbackMillis)) { generating ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val tint = if (enabled) OnInk else Muted
                    if (generating) Glyph(AppIcons.Stop, tint = tint)
                    else Glyph(AppIcons.Send, size = 27, tint = tint)
                }
            }
        }
    }
}
