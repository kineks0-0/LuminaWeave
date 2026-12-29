package io.github.kineks0_0.luminaweave.ui.settings.appearance

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.StreamingAnimation
import io.github.kineks0_0.luminaweave.app.StreamingFollow
import io.github.kineks0_0.luminaweave.ui.chat.components.FollowBottomEffect
import io.github.kineks0_0.luminaweave.ui.chat.components.animateStreamHeight
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalSmoothStreaming
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalStreamingAnimation
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalStreamingFollow
import io.github.kineks0_0.luminaweave.ui.chat.components.ReasoningSection
import io.github.kineks0_0.luminaweave.ui.chat.components.StreamingReplyText
import io.github.kineks0_0.luminaweave.ui.chat.components.LocalParagraphGap
import io.github.kineks0_0.luminaweave.ui.chat.components.ParagraphText
import io.github.kineks0_0.luminaweave.ui.chat.components.WaitingIndicator
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.delay

private enum class PreviewPhase { Waiting, Thinking, Replying, Done }

private data class PreviewChunk(val text: String, val delayMs: Long)

private val previewThoughts = listOf(
    "先确认上文时间线与角色语气。",
    "保留关键线索，控制句式节奏与留白。"
)

// 不等长、不等间隔的突发分片，方便直观对比「平滑输出」开关差异。
private val previewChunks = listOf(
    PreviewChunk("夜风穿过长廊，钟楼的指针停在七点整。", 460L),
    PreviewChunk("她合上", 110L),
    PreviewChunk("手里的笔记本，抬头看向窗外渐亮的街灯：", 520L),
    PreviewChunk("「走吧，", 90L),
    PreviewChunk("末班车还有十分钟。」", 380L),
    PreviewChunk("\n两人跑下台阶。\n雨刚停，石板路上都是灯影。", 320L),
    PreviewChunk("\n远处传来一声短笛。\n「等等！」", 260L),
    PreviewChunk("\n司机从后视镜里看见了他们。\n车门又缓缓打开了。", 460L)
)

@Composable
internal fun StreamingPreviewPage(state: AppState, close: () -> Unit) {
    val style = state.streamingAnimation
    val smooth = state.smoothStreaming
    val follow = state.streamingFollow
    val collapse = state.collapseReasoning
    val hideCompleted = state.hideCompletedReasoning
    var slow by remember { mutableStateOf(false) }
    var replay by remember { mutableIntStateOf(0) }
    var phase by remember { mutableStateOf(PreviewPhase.Waiting) }
    var thought by remember { mutableStateOf("") }
    var thoughtExpanded by remember { mutableStateOf(!collapse) }
    var reply by remember { mutableStateOf("") }
    val scale = if (slow) 3 else 1

    LaunchedEffect(style, smooth, follow, collapse, hideCompleted, slow, replay) {
        phase = PreviewPhase.Waiting
        thought = ""
        thoughtExpanded = !collapse
        reply = ""
        delay(650L * scale)

        phase = PreviewPhase.Thinking
        val thoughtPrefix = StringBuilder()
        for ((index, line) in previewThoughts.withIndex()) {
            if (index > 0) thoughtPrefix.append("\n")
            for (i in 1..line.length step 3) {
                thought = thoughtPrefix.toString() + line.take(i.coerceAtMost(line.length))
                delay(28L * scale)
            }
            thoughtPrefix.append(line)
            thought = thoughtPrefix.toString()
            delay(220L * scale)
        }
        delay(260L * scale)

        phase = PreviewPhase.Replying
        thoughtExpanded = false
        val full = StringBuilder()
        for (chunk in previewChunks) {
            full.append(chunk.text)
            reply = full.toString()
            delay(chunk.delayMs * scale)
        }
        delay((if (smooth) 600L else 420L) * scale)
        phase = PreviewPhase.Done
    }

    DetailPage("流式输出", close) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = GroupSpacing)) {
            Text("流式动画", Modifier.padding(top = RowPadding), style = SectionTextStyle)
            AnimationChoices(StreamingAnimation.entries, style, { it.label }, state::changeStreamingAnimation)

            SwitchRow("平滑输出", smooth, state::changeSmoothStreaming)
            MenuSetting("贴底跟随", follow.label) {
                for (mode in StreamingFollow.entries) {
                    Option(mode.label, mode == follow) { state.changeStreamingFollow(mode) }
                }
            }

            SwitchRow("思考时默认折叠", collapse, state::changeCollapseReasoning)
            SwitchRow("输出完成后隐藏思考", hideCompleted, state::changeHideCompletedReasoning)

            PreviewControls(slow, { slow = it }, { replay++ })
            CompositionLocalProvider(
                LocalStreamingAnimation provides style,
                LocalSmoothStreaming provides smooth,
                LocalStreamingFollow provides follow,
                LocalParagraphGap provides ChatStyles.type(false).paragraph,
                LocalMotionScale provides scale
            ) {
                PreviewTranscript(phase == PreviewPhase.Done) { viewport ->
                    when (phase) {
                        PreviewPhase.Waiting -> WaitingIndicator(Modifier.padding(horizontal = 4.dp))
                        PreviewPhase.Thinking -> ReasoningSection(
                            text = thought,
                            expanded = thoughtExpanded,
                            onToggle = { thoughtExpanded = !thoughtExpanded },
                            seconds = null
                        )
                        PreviewPhase.Replying -> {
                            ReasoningSection(
                                text = thought,
                                expanded = thoughtExpanded,
                                onToggle = { thoughtExpanded = !thoughtExpanded },
                                seconds = 1L
                            )
                            key(style, smooth, replay) {
                                StreamingReplyText(
                                    text = reply,
                                    messageId = replay,
                                    modifier = Modifier.replyBubble(viewport)
                                )
                            }
                        }
                        PreviewPhase.Done -> {
                            if (!hideCompleted) ReasoningSection(
                                text = thought,
                                expanded = thoughtExpanded,
                                onToggle = { thoughtExpanded = !thoughtExpanded },
                                seconds = 1L
                            )
                            ParagraphText(
                                reply,
                                Modifier.replyBubble(viewport),
                                style = LocalStyles.current.message(false)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewTranscript(done: Boolean, content: @Composable ColumnScope.(MessageViewport) -> Unit) {
    val scroll = rememberLazyListState()
    val dragging by scroll.interactionSource.collectIsDraggedAsState()
    FollowBottomEffect(scroll, bottomIndex = 1, receiving = !done, enabled = { !done || !dragging && !scroll.canScrollForward }) {
        if (done) LaunchedEffect(scroll) { scroll.requestScrollToItem(1) }
        LazyColumn(
            Modifier.fillMaxWidth().height(240.dp)
                .background(PageSurface, RoundedCornerShape(PanelRadius)).padding(Spacing.Lg.size),
            state = scroll,
            userScrollEnabled = done
        ) {
            item {
                val viewport = remember { MessageViewport() }
                Column(Modifier.fillMaxWidth().messageViewport(animateStreamHeight(), viewport),
                    verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) { content(viewport) }
            }
            item { Spacer(Modifier) }
        }
    }
}

@Composable
internal fun <T> AnimationChoices(items: List<T>, style: T, label: (T) -> String, choose: (T) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(top = Spacing.Sm.size),
        horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size),
        verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size)
    ) {
        val choice = if (LocalStyles.current.selected) SelectionColor else Ink
        for (item in items) {
            val selected = item == style
            Surface(
                onClick = { choose(item) },
                shape = RoundedCornerShape(PreviewRadius),
                color = if (selected) choice else Soft
            ) {
                Text(
                    label(item),
                    Modifier.padding(horizontal = Spacing.Md.size, vertical = Spacing.Sm.size),
                    color = if (selected) choice.foreground() else Soft.foreground(),
                    style = TypeScale.Label
                )
            }
        }
    }
}

@Composable
internal fun PreviewControls(slow: Boolean, onSpeed: (Boolean) -> Unit, replay: () -> Unit) {
    HorizontalDivider(Modifier.padding(vertical = RowPadding))
    Text("动效预览", style = SectionTextStyle)
    Row(
        Modifier.padding(top = Spacing.Sm.size),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(IconGap)
    ) {
        SegmentedTabs(if (slow) 1 else 0, 2f, Modifier.weight(1f)) {
            SegmentTab("原速", !slow) { onSpeed(false) }
            SegmentTab("0.33×", slow) { onSpeed(true) }
        }
        PrimaryButton(replay, Modifier.height(TouchTarget), contentPadding = PaddingValues(horizontal = RowPadding)) {
            Glyph(AppIcons.Retry, size = IconSizes.Compact, tint = OnInk)
            Spacer(Modifier.width(Spacing.Xs.size))
            Text("重播", style = TypeScale.Label)
        }
    }

    Spacer(Modifier.height(RowPadding))
}
