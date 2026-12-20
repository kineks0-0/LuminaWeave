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
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.ui.components.pressFeedback
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.CoroutineScope

private const val ComposerLines = 5

internal fun TextLayoutResult.draftOverflows(draft: String, measurer: TextMeasurer): Boolean {
    if (lineCount <= ComposerLines) return false
    if (layoutInput.text.length == draft.length) return true
    // 预测后缀可能让最后一个词整体换行，按相同宽度单独测量正文。
    return measurer.measure(draft, layoutInput.style, maxLines = ComposerLines + 1,
        constraints = layoutInput.constraints).lineCount > ComposerLines
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MessageComposer(
    chat: Conversation,
    ready: Boolean,
    compact: Boolean,
    predictionScope: CoroutineScope,
    onOptions: (() -> Unit)?,
    focusRequest: Int = 0,
    editorNotice: @Composable () -> Unit = {},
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

    var overflow by remember(chat.active) { mutableStateOf(false) }
    var expanded by remember(chat.active) { mutableStateOf(false) }
    ComposerBar(compact, overflow, { expanded = true }) {
        if (onOptions != null) IconButton(onOptions, enabled = ready) { Glyph(AppIcons.ChatOptions, "会话选项", 25) }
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
            val measurer = rememberTextMeasurer(cacheSize = 1)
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
                onTextLayout = { overflow = it.draftOverflows(value.text, measurer) },
                maxLines = ComposerLines, cursorBrush = SolidColor(Ink)
            ) { editor ->
                Box(Modifier.fillMaxWidth()) {
                    if (chat.draft.isEmpty() && hint.isEmpty()) Text("说点什么…", Modifier.align(Alignment.CenterStart),
                        fontSize = RowTextStyle.fontSize, color = ComposerHint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    editor()
                }
            }
            if (expanded) {
                val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
                val collapse = { expanded = false }
                EditorSheet(sheet, value, {
                    field = it
                    if (chat.draft != it.text) chat.draft = it.text
                }, collapse, notice = editorNotice, header = {
                    TextButton(collapse) { Text("收起") }
                    Text("编辑草稿", style = SheetTitleStyle)
                    PrimaryButton({
                        collapse()
                        send(null)
                    }, enabled = canSend && value.text.isNotBlank()) { Text("发送") }
                })
            }
            reply
        }
        val press = remember { MutableInteractionSource() }
        Box(
            Modifier.align(if (overflow) Alignment.Bottom else Alignment.CenterVertically)
                .size(TouchTarget).pressFeedback(press).clip(CircleShape)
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

@Composable
private fun ComposerBar(
    compact: Boolean, overflow: Boolean, expand: () -> Unit, content: @Composable RowScope.() -> Unit
) {
    val shape = RoundedCornerShape(ComposerRadius)
    Box(
        Modifier.padding(horizontal = 13.dp, vertical = 8.dp).fillMaxWidth()
            .shadow(ComposerElevation, shape, ambientColor = ComposerAmbientShadow, spotColor = ComposerSpotShadow)
            .background(ComposerSurface, shape).border(ComposerBorder, ComposerOutline, shape)
            .padding(horizontal = 8.dp, vertical = if (compact) 0.dp else 6.dp)
    ) {
        if (overflow) {
            IconButton(expand, Modifier.align(Alignment.TopEnd)) {
                Glyph(AppIcons.ExpandEditor, "展开编辑", 21)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, content = content)
    }
}
