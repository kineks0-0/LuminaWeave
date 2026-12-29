package io.github.kineks0_0.luminaweave.ui.chat.components

import io.github.kineks0_0.luminaweave.ui.art.LocalChatBars
import io.github.kineks0_0.luminaweave.ui.art.ReplyArt
import io.github.kineks0_0.luminaweave.ui.components.LocalRenderCache
import io.github.kineks0_0.luminaweave.ui.components.LocalBlockScrolls
import io.github.kineks0_0.luminaweave.ui.plugins.LocalTavernWeb
import io.github.kineks0_0.luminaweave.ui.components.RenderCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListDefaults
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.StreamingFollow
import io.github.kineks0_0.luminaweave.app.TavernPanelLayout
import io.github.kineks0_0.luminaweave.ui.plugins.LocalTavernPanel
import io.github.kineks0_0.luminaweave.ui.plugins.MessageTavernPanel
import io.github.kineks0_0.luminaweave.ui.plugins.latestReply
import io.github.kineks0_0.luminaweave.domain.chat.DiagnosticsOwner
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.chat.reasoning
import io.github.kineks0_0.luminaweave.domain.summary.MemorySummary
import io.github.kineks0_0.luminaweave.ui.chat.SummarySources
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.LocalMotionScale
import io.github.kineks0_0.luminaweave.ui.components.LocalHeightFrame
import io.github.kineks0_0.luminaweave.ui.components.MessageViewport
import io.github.kineks0_0.luminaweave.ui.components.messageViewport
import io.github.kineks0_0.luminaweave.ui.components.motionTween
import io.github.kineks0_0.luminaweave.ui.theme.*
import io.github.kineks0_0.luminaweave.domain.regex.DisplayInput
import io.github.kineks0_0.luminaweave.domain.chat.MessagePage
import io.github.kineks0_0.luminaweave.domain.chat.HistoryPageSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.launch
import kotlin.random.Random

private val JumpThreshold = 48.dp

internal class ReplyReplay(val message: ChatMessage, private val source: String) {
    val playback = ReplyPlayback()
    var text by mutableStateOf("")
        private set

    suspend fun play() {
        var end = 0
        while (end < source.length) {
            end = (end + Random.nextInt(1, 8)).coerceAtMost(source.length)
            if (end < source.length && source[end - 1].isHighSurrogate()) end++
            text = source.take(end)
            delay(Random.nextLong(35, 145))
        }
        delay(TransitionMillis.toLong())
    }
}

@Composable
internal fun pageReady(page: MessagePage?): Boolean {
    if (page == null || page.loaded) return true
    var ready by remember(page) { mutableStateOf(false) }
    LaunchedEffect(page) {
        page.preload()
        ready = true
    }
    return ready
}

@Composable
internal fun displayedText(input: DisplayInput, cache: RenderCache): String {
    if (input.rules.isEmpty()) return input.text
    val current by rememberUpdatedState(input)
    val initial = remember(cache) { cache.regex.prepared(input).orEmpty() }
    val text by produceState(initial, cache) {
        snapshotFlow { current }.collect { value = cache.render(it) }
    }
    return text
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Transcript(
    chat: Conversation, retry: () -> Unit, regenerate: (ChatMessage) -> Unit, overview: () -> Unit,
    retryCompression: (Boolean) -> Unit,
    editInComposer: (ChatMessage) -> Unit = { chat.rewindToEdit(it) },
    replyContent: (ChatMessage) -> (@Composable () -> Unit)? = { null },
    initialMessageId: Int? = null,
    chooseOpening: (() -> Unit)? = null,
    bars: PaddingValues = PaddingValues(),
    collapseReasoning: Boolean = true,
    hideCompletedReasoning: Boolean = false,
    recompress: ((MemorySummary) -> Unit)? = null
) {
    var editing by remember { mutableStateOf<ChatMessage?>(null) }
    var inline by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<Int?>(null) }
    val cache = LocalRenderCache.current ?: remember { RenderCache() }
    val web = LocalTavernWeb.current
    val session = web.session
    val display = session?.takeIf { it.chat === chat }?.display
        ?: remember(chat, chat.active, cache) { MessageDisplay(chat, cache) }
    val requestLog = chat.requestLog()
    val tree = if (chat.branches.size > 1) chat.tree else null
    val inHistory = chat.inHistory
    // 重组前可能先测量列表，消息快照要与等待占位保持一致。
    val branch = chat.active
    val path = chat.transcriptPath
    var first by remember(chat, chat.active, chat.historyPosition, initialMessageId) {
        val target = initialMessageId?.let { id -> path.indexOfFirst { it.id == id } } ?: -1
        mutableIntStateOf(if (target >= 0) target else (path.size - HistoryPageSize).coerceAtLeast(0))
    }
    val offset = first.coerceAtMost(path.size)
    val messages = path.subList(offset, path.size)
    val storyReady = chat.storyReady
    if (!storyReady) LaunchedEffect(display, chat.active, chat.historyPosition) {
        display.prepareStory()
    }
    val receiving = chat.generatingBranch == chat.active && !inHistory
    var replay by remember(branch, chat.historyPosition, requestLog, receiving, editing) {
        mutableStateOf<ReplyReplay?>(null)
    }
    replay?.let { current ->
        LaunchedEffect(current) {
            current.play()
            replay = null
        }
    }
    val awaiting = chat.active.awaitingFirstChunk && !inHistory
    val bottomIndex = messages.size + if (awaiting) 1 else 0
    // 等待区与首段正文占据同一个列表位置，交接时沿用思考区的可见高度。
    val pendingViewport = remember(branch, path.size + if (awaiting) 1 else 0) { MessageViewport() }
    val animateStream = animateStreamHeight()
    // 相邻回复刚离屏时保留排版，折返不必重新组合整条消息。
    val window = remember { if (web.height != null) LazyLayoutCacheWindow(aheadFraction = .25f, behindFraction = .5f) else null }
    val scroll = rememberLazyListState(initialFirstVisibleItemIndex = bottomIndex)
    val dragging by scroll.interactionSource.collectIsDraggedAsState()
    val firstMount = remember(scroll) { Mutex() }
    val flinging = remember(scroll) { derivedStateOf { scroll.isScrollInProgress && !dragging } }
    if (offset > 0) LaunchedEffect(chat, chat.active, chat.historyPosition, offset) {
        snapshotFlow { scroll.layoutInfo.visibleItemsInfo.firstOrNull()?.index }.first { it != null && it <= 5 }
        val start = (offset - HistoryPageSize).coerceAtLeast(0)
        path.subList(start, offset).mapNotNull { it.page }.distinct().forEach { it.preload() }
        first = start
    }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val top = bars.calculateTopPadding()
    val bottom = bars.calculateBottomPadding()
    val topPx = with(density) { top.roundToPx() }
    val covered = with(density) { (top + bottom).roundToPx() }
    val availableHeight = remember(scroll, covered) { derivedStateOf { scroll.layoutInfo.viewportSize.height - covered } }
    val bottomSnapPx = with(density) { 16.dp.roundToPx() }
    val jumpThresholdPx = with(density) { JumpThreshold.roundToPx() }
    val headerHeightPx = with(density) { TouchTarget.roundToPx() }

    val history = key(display, chat.active, chat.historyPosition) {
        if (storyReady) display.history.collectAsState(null) else remember { mutableStateOf(null) }
    }
    val summaries by remember(history) {
        derivedStateOf { history.value?.selected.orEmpty().groupBy { it.at } }
    }
    val compression = chat.active.compression
    var source by remember(chat, chat.active, chat.historyPosition) { mutableStateOf<MemorySummary?>(null) }
    source?.let { record ->
        history.value?.let { snapshot ->
            SummarySources(snapshot, record, recompress = recompress.takeUnless { inHistory }) { source = null }
        }
    }

    var autoFollow by remember(chat.active) { mutableStateOf(initialMessageId == null) }
    val waiting = awaiting && receiving
    var pendingReasoningExpanded by remember(chat.active, waiting, collapseReasoning) { mutableStateOf(!collapseReasoning) }
    val expandedReasonings = remember(chat.active) { mutableStateMapOf<Int, Boolean>() }
    val togglePendingReasoning = { pendingReasoningExpanded = !pendingReasoningExpanded }

    var rootTop by remember { mutableFloatStateOf(0f) }
    var pendingTopInRoot by remember { mutableFloatStateOf(0f) }
    var pendingBottomInRoot by remember { mutableFloatStateOf(0f) }
    var pendingVisible by remember { mutableStateOf(false) }

    val panel = LocalTavernPanel.current?.takeIf { it.layout == TavernPanelLayout.Message && it.available }
    val latest = if (panel != null) latestReply(path) else null
    val tailMessage = messages.lastOrNull()
    // 同一轮的提问和回复共用定位条件，首段到达时保留用户的阅读位置。
    val turnId = if (tailMessage?.fromUser == true) tailMessage.id else tailMessage?.parentId ?: 0
    LaunchedEffect(chat.active, initialMessageId, turnId) {
        expanded = null
        editing = null
        autoFollow = initialMessageId == null
        val target = initialMessageId?.let { id -> messages.indexOfFirst { it.id == id } }
        if (target != null && target >= 0) scroll.requestScrollToItem(target)
        else if (scroll.canScrollForward) scroll.requestScrollToItem(bottomIndex)
    }

    // 末行离屏后保留已上屏的版本与进度。历史消息仍由各自的列表项持有。
    val liveReply = remember(chat.active, tailMessage?.id, receiving) { ReplyPlayback() }

    // 内容向下增长，回看时由列表保留首个可见项和偏移量。
    val nestedScroll = remember(scroll, bottomSnapPx, display) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0f && scroll.canScrollBackward) autoFollow = false
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y < 0f && display.pending.isEmpty()) {
                    autoFollow = scroll.bottomGap() <= bottomSnapPx
                }
                return Offset.Zero
            }
        }
    }

    // 键盘改变可用高度时，优先保留正在编辑的消息和操作按钮。
    val editor = editing?.takeIf { inline }
    if (editor != null) {
        LaunchedEffect(editor.id, availableHeight.value) {
            val layout = scroll.layoutInfo
            val row = layout.visibleItemsInfo.firstOrNull { it.key == editor.id }
            if (row == null || row.offset < 0 || row.offset + row.size > layout.viewportEndOffset - layout.afterContentPadding) {
                val index = messages.indexOfFirst { it.id == editor.id }
                if (index >= 0) scroll.requestScrollToItem(index)
            }
        }
    }

    val edit: (ChatMessage, Int?) -> Unit = { message, shortHeight ->
        expanded = null
        inline = shortHeight != null && shortHeight * 3 < availableHeight.value
        editing = message
    }
    if (!inline) editing?.let { message -> MessageEditor(chat, message, false) { editing = null } }

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { if (it.isAttached) rootTop = it.positionInRoot().y }
            .nestedScroll(nestedScroll)
    ) {
        // 流式思考展开且内容顶部滚出视口上方时，显示吸顶折叠头。
        val showStickyHeader by remember(awaiting, receiving, pendingReasoningExpanded, headerHeightPx, topPx) {
            derivedStateOf {
                if (!awaiting || !receiving || !pendingReasoningExpanded || !pendingVisible) return@derivedStateOf false
                val top = pendingTopInRoot - rootTop
                val bottom = pendingBottomInRoot - rootTop
                top < topPx && bottom > topPx + headerHeightPx * 0.5f
            }
        }
        val rows: LazyListScope.() -> Unit = {
            itemsIndexed(messages, key = { _, message -> message.id }) { index, row ->
                val depth = messages.lastIndex - index
                val streaming = depth == 0 && receiving && !awaiting && !row.fromUser
                val message = if (streaming) branch.rowAt(offset + index, row) else row
                if (!pageReady(message.page)) {
                    Spacer(Modifier.fillMaxWidth().height(TouchTarget))
                    return@itemsIndexed
                }
                val options = tree?.siblings(message).orEmpty()
                val hasSiblings = options.size > 1
                val openingPicker = chooseOpening != null && message.parentId == 0 && chat.openings.size > 1 &&
                    (tree == null || options.count { it.target.opening == chat.active.opening } == 1)
                val divider = !openingPicker && hasSiblings && message.fromUser && message.id != options.first().id
                val expand: () -> Unit = {
                    if (hasSiblings) expanded = if (expanded == message.id) null else message.id
                    else overview()
                }
                val gap = if (index < bottomIndex - 1) ChatStyles.gap.dp else 0.dp
                Column(Modifier.fillMaxWidth().padding(bottom = gap)) {
                    if (divider) NewBranchDivider(expand)
                    if (divider && expanded == message.id) BranchChoices(chat, message, options, overview) { expanded = null }
                    if (inline && editing?.id == message.id) {
                        MessageEditor(chat, message, true) { editing = null }
                    } else {
                        val playback = replay?.takeIf { it.message == message }
                        val showStream = streaming || playback != null
                        val content = if (message.fromUser || showStream) null else replyContent(message)
                        val viewport = remember(message.id) {
                            MessageViewport(ready = showStream || content != null,
                                previous = if (streaming) pendingViewport else null)
                        }
                        val body = if (message.fromUser) Modifier else Modifier.messageViewport(!showStream || animateStream, viewport)
                        Column(body.fillMaxWidth()) {
                            val reasoning = if (hideCompletedReasoning && !streaming) null else
                                remember(message.extensions, message.contentRevision) { message.reasoning() }
                            if (reasoning != null) {
                                val thought = displayedText(chat.reasoningInput(reasoning.text, depth), cache)
                                if (thought.isNotBlank()) {
                                    val isExpanded = expandedReasonings[message.id] ?: false
                                    ReasoningSection(
                                        text = thought,
                                        expanded = isExpanded,
                                        onToggle = { expandedReasonings[message.id] = !isExpanded },
                                        cache = cache, seconds = reasoning.seconds
                                    )
                                }
                            }
                            val blocks = chat.markdownPlugin?.takeUnless { message.fromUser }?.let { plugin ->
                                remember(chat, chat.active, message, plugin, flinging) {
                                    MessageBlocks(chat, chat.active, message, plugin, flinging, firstMount)
                                }
                            }
                            val scrolls = if (message.fromUser || content != null) null else remember(display, message.id, message.contentRevision) {
                                mutableMapOf<Pair<Int, Int>, ScrollState>()
                            }
                            CompositionLocalProvider(
                                LocalBlockScrolls provides scrolls,
                                LocalParagraphGap provides ChatStyles.type(message.fromUser).paragraph,
                                LocalMessageBlocks provides blocks
                            ) {
                                MessageItem(chat, message, depth, showStream, scroll, edit, regenerate, editInComposer,
                                    expand, content, display, liveReply, playback, viewport)
                            }
                        }
                        if (!message.fromUser && !streaming) ReplyArt(chat, message)
                        if (storyReady && panel != null && !message.fromUser && !message.interrupted && !streaming) {
                            MessageTavernPanel(panel, message, message.id == latest?.id)
                        }
                        if (!message.fromUser && !streaming && requestLog != null) {
                            val trace = requestLog[chat.id, message.id]
                            val overview = message.extension(DiagnosticsOwner) ?: trace?.overview?.takeIf { message.contentRevision == 0 }
                            if (overview != null) {
                                val replaying = if (receiving || message.interrupted || message.text.isBlank()) null else playback != null
                                RequestDetails(overview, trace, chat.library.requestTimeInMs, availableHeight, replaying) {
                                    if (playback != null) replay = null else {
                                        autoFollow = depth == 0 && !awaiting
                                        // 长回复缩回首行时，清掉列表保留的旧偏移。
                                        if (scroll.firstVisibleItemIndex == index) scroll.requestScrollToItem(index)
                                        replay = ReplyReplay(message, chat.displayInput(message, depth).text)
                                    }
                                }
                            }
                        }
                    }
                    if (message.interrupted && !streaming) {
                        HintRow {
                            Text("生成中断", color = Muted)
                            TextButton({ regenerate(message) }, enabled = storyReady && !chat.busy) { Text("重新生成") }
                        }
                    }
                    if (openingPicker) {
                        TextButton(chooseOpening) {
                            val opening = chat.active.opening
                            val label = chat.openingLabel(opening)
                            ChatHint {
                                Text(if (opening in chat.role.openingIds) "$label / ${chat.role.openings.size}" else "$label · 切换开场白")
                            }
                        }
                    } else if (hasSiblings && !divider) {
                        BranchPicker(chat, options, message, expand)
                        if (expanded == message.id) BranchChoices(chat, message, options, overview) { expanded = null }
                    }
                    val at = offset + index + 1
                    val records = summaries[at].orEmpty()
                    for (record in records) MemoryEntry(record, availableHeight, records.size > 1) { source = record }
                    if (compression?.at == at) CompressionStatus(chat, compression, retryCompression)
                }
            }
            if (awaiting) item(key = "pending_reply") {
                if (receiving) {
                    Column(Modifier.fillMaxWidth().messageViewport(animateStream, pendingViewport)) {
                        val thought = displayedText(chat.reasoningInput(chat.pendingReasoning, 0), cache)
                        if (thought.isNotBlank()) {
                            DisposableEffect(Unit) {
                                onDispose { pendingVisible = false }
                            }
                            ReasoningSection(
                                text = thought,
                                cache = cache, expanded = pendingReasoningExpanded,
                                headerPinned = showStickyHeader,
                                onToggle = togglePendingReasoning,
                                seconds = null,
                                started = chat.reasoningStart,
                                onPositioned = { coords ->
                                    if (coords.isAttached) {
                                        val top = coords.positionInRoot().y
                                        pendingTopInRoot = top
                                        pendingBottomInRoot = top + coords.size.height
                                        pendingVisible = true
                                    }
                                }
                            )
                        } else {
                            // 等待区与首行正文等高，首个分片到达时列表无需回退。
                            val reply = ChatStyles.reply
                            val padding = if (reply.enabled) reply.vertical.dp else 0.dp
                            val line = with(density) { LocalStyles.current.message(false).lineHeight.toDp() }
                            Box(Modifier.padding(vertical = padding).heightIn(min = line), contentAlignment = Alignment.CenterStart) {
                                ChatHint { WaitingIndicator(Modifier.padding(horizontal = 4.dp)) }
                            }
                        }
                    }
                } else HintRow {
                    Text(chat.active.error ?: "未收到回复", color = Muted, modifier = Modifier.weight(1f, fill = false))
                    TextButton(retry, enabled = storyReady && !chat.generating) { Text("重试") }
                }
                if (!receiving) requestLog?.get(chat.id, -chat.active.id)?.let {
                    RequestDetails(it.overview, it, chat.library.requestTimeInMs, availableHeight)
                }
            }
            // 独立的末尾定位点，长于一屏的消息也能直接滚到最后一行。
            item(key = "transcript_end") { Spacer(Modifier) }
        }

        // 折叠态的思考标题直接就位，避免跟随滚动打断展开手势。
        val streamingBody = receiving && (!awaiting || pendingReasoningExpanded)
        FollowBottomEffect(scroll, bottomIndex, streamingBody || replay != null, { autoFollow && editor == null && !dragging }) {
            LazyColumn(
                Modifier.fillMaxSize(), state = scroll, cacheWindow = window ?: LazyListDefaults.cacheWindow(scroll),
                contentPadding = PaddingValues(TranscriptInset, top + 22.dp, TranscriptInset, bottom + 22.dp),
                content = rows
            )
        }

        if (storyReady && !receiving) PreloadTavernPages(chat, scroll, display, messages)

        if (showStickyHeader) {
            val surface = PageSurface
            Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(
                0f to surface.copy(alpha = .64f), .72f to surface.copy(alpha = .56f),
                1f to surface.copy(alpha = 0f)
            )).padding(start = 14.dp, top = top, bottom = 12.dp)) {
                ReasoningHeader(
                    label = "正在思考…",
                    started = chat.reasoningStart,
                    expanded = true,
                    streaming = true,
                    floating = true,
                    onToggle = togglePendingReasoning,
                    modifier = if (LocalChatBars.current?.hintStyle != null) Modifier else
                        Modifier.shadow(ComposerElevation, CircleShape).background(LocalStyles.current.reasoningSurface, CircleShape)
                )
            }
        }

        val showJump = remember(scroll, jumpThresholdPx, chat.active) {
            derivedStateOf { !autoFollow && scroll.bottomGap() > jumpThresholdPx }
        }
        val returnMotion = motionTween<Float>(TransitionMillis)
        JumpToBottomButton(
            visible = showJump,
            onClick = {
                scope.launch {
                    // 末条消息仍在视口内时，直接使用实测距离，避免按超长消息的整项高度估算。
                    val gap = scroll.bottomGap()
                    if (gap == Int.MAX_VALUE) scroll.animateScrollToItem(bottomIndex)
                    else scroll.animateScrollBy(gap.toFloat(), returnMotion)
                    autoFollow = true
                }
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottom + Spacing.Lg.size)
        )
    }
}

private fun LazyListState.bottomGap(): Int {
    if (!canScrollForward) return 0
    val info = layoutInfo
    val last = info.visibleItemsInfo.lastOrNull { it.index == info.totalItemsCount - 2 } ?: return Int.MAX_VALUE
    return last.offset + last.size + info.afterContentPadding - info.viewportEndOffset
}

@Composable
internal fun FollowBottomEffect(
    scroll: LazyListState, bottomIndex: Int, receiving: Boolean,
    enabled: () -> Boolean = { true }, content: @Composable () -> Unit
) {
    // 高度动画在测量前固定末尾定位点，列表用本帧高度排版，不再滞后一帧追赶。
    val pin by rememberUpdatedState {
        if (enabled() && !scroll.isScrollInProgress && !scroll.canScrollForward) {
            scroll.requestScrollToItem(bottomIndex)
        }
    }
    val onHeightFrame = remember(scroll) { { pin() } }
    CompositionLocalProvider(LocalHeightFrame provides onHeightFrame, content = content)
    if (!enabled()) return
    val mode = LocalStreamingFollow.current
    val motionScale = LocalMotionScale.current
    val shortDistance = with(LocalDensity.current) { JumpThreshold.roundToPx() }
    val animateScroll by rememberUpdatedState(receiving && !animateStreamHeight())
    LaunchedEffect(scroll, mode, motionScale, shortDistance) {
        snapshotFlow {
            if (!scroll.isScrollInProgress && scroll.canScrollForward) scroll.layoutInfo else null
        }.collect { info ->
            if (info == null) return@collect
            val gap = scroll.bottomGap()
            val scale = motionScale * (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f)
            if (animateScroll && mode != StreamingFollow.Height && scale > 0 && gap in 1..info.viewportSize.height) {
                launch { scroll.followBottom(mode, scale, shortDistance) }
            } else {
                scroll.requestScrollToItem(info.totalItemsCount - 1)
            }
        }
    }
}

// 慢帧最多推进 32 毫秒，避免一次走完整段动画。
private suspend fun LazyListState.followBottom(mode: StreamingFollow, scale: Float, shortDistance: Int) = scroll {
    val spring = if (mode == StreamingFollow.Spring) {
        val stiffness = if (bottomGap() <= shortDistance) Spring.StiffnessMedium else Spring.StiffnessMediumLow * 2
        FloatSpringSpec(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = stiffness)
    } else null
    var previous = withFrameNanos { it }
    var remaining = 0
    var velocity = 0f
    while (canScrollForward) {
        val now = withFrameNanos { it }
        val gap = bottomGap()
        if (gap !in 1..layoutInfo.viewportSize.height) break
        val elapsed = ((now - previous).coerceAtMost(32_000_000L) / scale).toLong()
        previous = now
        val distance = gap.toFloat()
        val step = if (spring == null) {
            if (gap > remaining) {
                val duration = if (gap <= shortDistance) FeedbackMillis else TransitionMillis
                velocity = distance * 1000f / duration
            }
            velocity * elapsed / 1_000_000_000f
        } else {
            val delta = spring.getValueFromNanos(elapsed, 0f, distance, velocity)
            velocity = spring.getVelocityFromNanos(elapsed, 0f, distance, velocity)
            delta
        }
        if (scrollBy(step.coerceIn(1f, distance)) == 0f) break
        if (spring == null) remaining = bottomGap()
    }
}

@Composable
private fun JumpToBottomButton(
    visible: State<Boolean>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible.value,
        modifier = modifier,
        enter = fadeIn(motionTween(FeedbackMillis)) + scaleIn(motionTween(FeedbackMillis), initialScale = 0.88f),
        exit = fadeOut(motionTween(FeedbackMillis)) + scaleOut(motionTween(FeedbackMillis), targetScale = 0.88f)
    ) {
        Surface(
            onClick = onClick,
            modifier = Modifier
                .size(40.dp)
                .shadow(ComposerElevation, CircleShape, ambientColor = ComposerAmbientShadow, spotColor = ComposerSpotShadow)
                .border(ComposerBorder, ComposerOutline, CircleShape),
            shape = CircleShape,
            color = PanelSurface
        ) {
            Box(contentAlignment = Alignment.Center) {
                Glyph(AppIcons.ChevronDown, "回到底部", IconSizes.Medium, PanelSurface.foreground())
            }
        }
    }
}
