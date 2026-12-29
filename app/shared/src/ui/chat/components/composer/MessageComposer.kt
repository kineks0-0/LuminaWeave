package io.github.kineks0_0.luminaweave.ui.chat.components.composer

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.input.then
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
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
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.ui.components.pressFeedback
import io.github.kineks0_0.luminaweave.ui.components.rememberInputState
import io.github.kineks0_0.luminaweave.ui.render.animation.optionsOrigin
import io.github.kineks0_0.luminaweave.ui.render.animation.sendBarOrigin
import io.github.kineks0_0.luminaweave.ui.render.animation.sendButtonOrigin
import io.github.kineks0_0.luminaweave.ui.render.animation.sendTextOrigin
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.*

internal const val ComposerLines = 5

private val attachmentJson = Json { prettyPrint = true }

@Composable
private fun DraftAttachment(chat: Conversation, data: String) {
    var expanded by remember(chat.active, data) { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = ChatInset)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = TouchTarget).clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IconGap)) {
                Text("附加数据", style = RowTextStyle, color = ComposerInk)
                Box(Modifier.rotate(if (expanded) 180f else 0f)) {
                    Glyph(AppIcons.ChevronDown, if (expanded) "收起" else "展开", IconSizes.Small, ComposerInk)
                }
            }
            IconButton(chat::removeDraftData) {
                Glyph(AppIcons.Close, "移除附加数据", IconSizes.Medium, ComposerInk)
            }
        }
        if (expanded) {
            val text = remember(data) {
                runCatching { attachmentJson.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(data)) }
                    .getOrDefault(data)
            }
            Text(text, Modifier.heightIn(max = ItemHeight * 3).verticalScroll(rememberScrollState()),
                style = NoteTextStyle, color = ComposerInk)
        }
    }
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
    val canSend = ready && chat.storyReady && !chat.busy
    val enabled = chat.canStop || canSend
    fun send(candidate: String?) {
        if (candidate != null && !chat.busy && chat.draft.isEmpty()) chat.draft = candidate
        submit()
    }

    var draftLines by remember(chat.active) { mutableIntStateOf(1) }
    val overflow = draftLines > ComposerLines
    var expanded by remember(chat.active) { mutableStateOf(false) }
    if (ready) chat.active.draftData?.let { DraftAttachment(chat, it) }
    ComposerBar(compact, onOptions != null, overflow, { expanded = true }) {
        if (onOptions != null) IconButton(onOptions, Modifier.align(Alignment.Bottom).optionsOrigin(), enabled = ready) {
            Glyph(AppIcons.ChatOptions, "会话选项", if (compact) 25 else 27, ComposerInk)
        }
        // 分支各有自己的草稿，切换时也要重置输入法的组合文本和光标位置。
        val candidate = key(chat.active) {
            val requester = remember { FocusRequester() }
            val input = rememberInputState(chat.draft, TextRange(chat.draft.length)) { chat.draft = it }
            val field = input.state
            var handledFocus by remember { mutableIntStateOf(focusRequest) }
            LaunchedEffect(focusRequest) {
                if (focusRequest != handledFocus) {
                    handledFocus = focusRequest
                    field.setTextAndPlaceCursorAtEnd(chat.draft)
                    // 等待新草稿完成布局后再聚焦，避免输入会话读取旧文本布局越界。
                    withFrameNanos {}
                    requester.requestFocus()
                }
            }
            var draftHeight by remember { mutableIntStateOf(0) }
            val value = TextFieldValue(field.text.toString(), field.selection, field.composition)
            val prediction = rememberPrediction(chat, value, ready && chat.storyReady, fieldFocused, predictionScope)
            val hint = if (prediction.pendingSpace) prediction.suffix.removePrefix(" ") else prediction.suffix
            val showFullHint = fieldFocused && hint.isNotEmpty() && predictionKeyboardActive()
            val reply = hint.takeIf { value.text.isEmpty() && it.isNotBlank() && chat.library.sendCandidate }
            PredictionLayout(value.text, hint, showFullHint, draftHeight, draftLines,
                Modifier.weight(1f)
                    .padding(start = composerTextStart(compact, onOptions != null), end = 8.dp, top = 7.dp, bottom = 7.dp)
                    .sendTextOrigin()) {
                BasicTextField(
                    state = field,
                    inputTransformation = prediction.transform(field).then(input),
                    modifier = Modifier.fillMaxWidth().focusRequester(requester).onFocusChanged { fieldFocused = it.isFocused }
                        .semantics { contentDescription = "消息输入框" }
                        .onPreviewKeyEvent {
                            if (it.key == Key.Enter && !it.isShiftPressed && it.type == KeyEventType.KeyDown && field.composition == null) {
                                if (canSend) send(reply)
                                true
                            } else false
                        },
                    textStyle = ComposerTextStyle,
                    onTextLayout = { layout ->
                        layout()?.let {
                            draftHeight = it.size.height
                            draftLines = it.lineCount
                        }
                    },
                    lineLimits = if (hint.isEmpty()) TextFieldLineLimits.MultiLine(maxHeightInLines = ComposerLines)
                        else TextFieldLineLimits.Default,
                    cursorBrush = SolidColor(ComposerInk)
                )
            }
            if (expanded) {
                val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
                val collapse = { expanded = false }
                EditorSheet(sheet, field, collapse, inputTransformation = input, notice = editorNotice, header = {
                    TextButton(collapse) { Text("收起") }
                    Text("编辑草稿", style = SheetTitleStyle)
                    PrimaryButton({
                        collapse()
                        send(null)
                    }, background = SendColor, enabled = canSend && value.text.isNotBlank()) { Text("发送") }
                })
            }
            reply
        }
        val press = remember { MutableInteractionSource() }
        Box(
            Modifier.align(Alignment.Bottom)
                .size(TouchTarget).pressFeedback(press).clip(CircleShape)
                .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button,
                    interactionSource = press) {
                    // 列表重排前释放网页焦点，避免移除 AndroidView 时同步触发焦点搜索。
                    if (!fieldFocused) focus.clearFocus(force = true)
                    send(candidate)
                }
                .semantics {
                    contentDescription = when {
                        chat.canStop -> "停止生成"
                        candidate != null -> "发送候选"
                        chat.draft.isBlank() -> "继续"
                        else -> "发送"
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val button = Modifier.size(if (compact) CompactSendSize else TouchTarget)
                .sendButtonOrigin()
                .background(if (enabled) SendColor else DisabledSendBackground, CircleShape)
            Crossfade(chat.canStop, modifier = button, animationSpec = tween(FeedbackMillis)) { generating ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val tint = if (enabled) OnSend else DisabledSendBackground.foreground().copy(alpha = .55f)
                    if (generating) Glyph(AppIcons.Stop, tint = tint)
                    else Glyph(AppIcons.Send, size = 27, tint = tint)
                }
            }
        }
    }
}

@Composable
private fun ComposerBar(
    compact: Boolean, showOptions: Boolean, overflow: Boolean, expand: () -> Unit, content: @Composable RowScope.() -> Unit
) {
    val shape = RoundedCornerShape(if (compact) TouchTarget / 2 else ComposerRadius)
    Box(
        Modifier.padding(horizontal = 13.dp, vertical = 8.dp).fillMaxWidth()
            .sendBarOrigin()
            .shadow(ComposerElevation, shape, ambientColor = ComposerAmbientShadow, spotColor = ComposerSpotShadow)
            .background(ComposerSurface, shape).border(ComposerBorder, ComposerOutline, shape)
            .padding(composerPadding(compact, showOptions))
    ) {
        if (overflow) {
            IconButton(expand, Modifier.align(Alignment.TopEnd)) {
                Glyph(AppIcons.ExpandEditor, "展开编辑", 21)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, content = content)
    }
}
