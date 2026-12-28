package io.github.kineks0_0.luminaweave.ui.chat

import io.github.kineks0_0.luminaweave.ui.art.LocalChatBars
import io.github.kineks0_0.luminaweave.ui.art.LocalArtState
import io.github.kineks0_0.luminaweave.data.local.prepareTavernHistory
import io.github.kineks0_0.luminaweave.ui.plugins.FloatingTavernPanel
import io.github.kineks0_0.luminaweave.ui.plugins.LocalTavernPanel
import io.github.kineks0_0.luminaweave.ui.plugins.TavernPanelCard
import io.github.kineks0_0.luminaweave.app.TavernPanelLayout
import io.github.kineks0_0.luminaweave.ui.settings.TokenPrompt
import io.github.kineks0_0.luminaweave.ui.settings.chatLabel
import io.github.kineks0_0.luminaweave.domain.llm.Tokenizers
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.platform.FileKind
import io.github.kineks0_0.luminaweave.platform.rememberFilePicker
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import androidx.compose.foundation.*
import io.github.kineks0_0.luminaweave.sdk.ChatPlugin
import io.github.kineks0_0.luminaweave.sdk.Dialogue
import io.github.kineks0_0.luminaweave.domain.plugin.ViewAction
import io.github.kineks0_0.luminaweave.domain.plugin.pluginFields
import io.github.kineks0_0.luminaweave.ui.components.LocalLibraryImages
import io.github.kineks0_0.luminaweave.ui.components.Portrait
import io.github.kineks0_0.luminaweave.ui.plugins.GalgameVariables
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Color
import io.github.kineks0_0.luminaweave.ui.art.chatBarColors
import io.github.kineks0_0.luminaweave.ui.art.barBackdrop
import io.github.kineks0_0.luminaweave.ui.art.rememberBarSource
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.StartupState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.plugins.applyViewAction
import io.github.kineks0_0.luminaweave.app.plugins.PluginContext
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.SelectedView
import io.github.kineks0_0.luminaweave.domain.plugin.ViewSlot
import io.github.kineks0_0.luminaweave.domain.summary.ContextBudget
import io.github.kineks0_0.luminaweave.domain.summary.checkBudget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.kineks0_0.luminaweave.ui.chat.components.ChatHint
import io.github.kineks0_0.luminaweave.ui.chat.components.HintRow
import io.github.kineks0_0.luminaweave.ui.chat.components.SendAnimationHost
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageComposer
import io.github.kineks0_0.luminaweave.ui.chat.components.ParagraphText
import io.github.kineks0_0.luminaweave.ui.chat.components.Transcript
import io.github.kineks0_0.luminaweave.ui.chat.components.displayedText
import io.github.kineks0_0.luminaweave.ui.chat.components.pageReady
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.plugins.PluginContent
import io.github.kineks0_0.luminaweave.ui.plugins.WebPanelScope
import io.github.kineks0_0.luminaweave.ui.plugins.TavernWebSettings
import io.github.kineks0_0.luminaweave.ui.plugins.supportsWebPanels
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.math.abs
import kotlin.math.roundToInt

internal val LocalChatNavigationPadding = compositionLocalOf { PaddingValues(0.dp) }
internal val LocalChatVisible = compositionLocalOf { true }
internal val LocalChatSettled = compositionLocalOf { true }

@Composable
internal fun ChatScreen(state: AppState, overview: () -> Unit, openDrawer: () -> Unit) {
    val chat = state.currentOrNull
    if (chat == null) {
        val importCard = rememberFilePicker(FileKind.Character, state::importCharacter)
        Box(Modifier.fillMaxSize()) {
            IconButton(openDrawer, Modifier.padding(12.dp)) { Glyph(AppIcons.Menu, "打开会话侧边栏", 34) }
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                if (state.library.roles.isEmpty()) {
                    Text("暂无角色", style = DetailTitleStyle)
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton({ state.characterDraft = CharacterDraft() }) { Text("创建角色", color = OnInk) }
                    TextButton(importCard) { Text("导入角色") }
                } else {
                    PrimaryButton({ state.tab = Tab.Library }) { Text("选择角色开始聊天", color = OnInk) }
                }
            }
        }
        return
    }
    key(chat) {
        CompositionLocalProvider(LocalArtState provides state) {
            SendAnimationHost(state.sendAnimation) { onSent ->
                ChatBody(state, chat, overview, openDrawer, onSent)
            }
        }
    }
}

@Composable
private fun ChatBody(
    state: AppState, chat: Conversation, overview: () -> Unit, openDrawer: () -> Unit, onSent: (Int) -> Unit
) {
    DisposableEffect(chat) {
        onDispose { chat.releasePages() }
    }
    val ready = state.startup == StartupState.Ready
    val storyReady = ready && chat.storyReady
    if (storyReady && state.panel == null && chat.draft.isNotBlank()) {
        chat.memory.chatModel?.let { TokenPrompt(it) }
    }
    val focus = LocalFocusManager.current
    var focusRequest by remember(chat.active) { mutableIntStateOf(0) }
    val editInComposer: (ChatMessage) -> Unit = { if (chat.rewindToEdit(it)) focusRequest++ }
    fun panel(next: Panel) {
        focus.clearFocus()
        state.panel = next
    }
    val barColors = LocalChatBars.current ?: chatBarColors(null, null)
    // 转场状态只决定首次布局时机，后续切页不让消息子树重新订阅它。
    val settled = LocalChatSettled.current
    var showMessages by remember { mutableStateOf(settled) }
    val source = rememberBarSource()
    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            val backdrop = Modifier.barBackdrop(true, barColors, source)
            Column(backdrop.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
                ChatHeader(state, chat, ready, openDrawer, ::panel)
                if (storyReady) key(chat.id, chat.active.id) { StoryStatus(chat.storyVariables) }
            }
        },
        bottomBar = {
            val backdrop = Modifier.barBackdrop(false, barColors, source)
            Column(backdrop.padding(LocalChatNavigationPadding.current)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
                val budget = if (storyReady) rememberDraftBudget(chat) else null
                if (ready) ComposerNotices(chat, budget) { panel(Panel.Usage) }
                MessageComposer(chat, ready, state.compactComposer, state.viewModelScope,
                    onOptions = if (state.showComposerOptions) ({ panel(Panel.Options) }) else null,
                    focusRequest = focusRequest,
                    editorNotice = { if (ready) ComposerNotices(chat, budget) }) {
                    if (!state.modelReady) focus.clearFocus()
                    state.submit(onSent)
                }
                if (!state.showNav) Spacer(Modifier.height(10.dp))
            }
        }
    ) { bars ->
        if (!ready) return@Scaffold
        // 从列表进入时，首帧先布局标题和输入框，消息列表在淡入前的下一帧测量。
        if (!showMessages) {
            LaunchedEffect(Unit) { withFrameNanos { showMessages = true } }
            return@Scaffold
        }
        val top = bars.calculateTopPadding()
        val bottom = bars.calculateBottomPadding()
        val mvu = LocalTavernPanel.current?.takeIf { storyReady && it.available }
        val fixed = mvu?.takeIf { it.layout == TavernPanelLayout.Fixed }
        val pageHeight = state.pageHeight.takeIf { state.inlinePages && chat.tavernEnabled }
        val web = state.webPreferences
        val settings = TavernWebSettings(pageHeight, state.restrictTavernNetwork, state.tavern.session,
            web.dependencies, web.performance, web.preview, web.keepLatestLimit.takeIf { web.keepLatest })
        val pages = remember(chat.active, settings) { settings }
        // 让上下栏复用已合成的聊天画面，避免同一帧反复绘制 WebView。
        val composite = supportsWebPanels && pageHeight != null && pages.hasPages &&
            (barColors.topBlur > 0f || barColors.bottomBlur > 0f)
        val viewport = Modifier.fillMaxSize().then(source?.capture(offscreen = composite) ?: Modifier)
        val messages: @Composable BoxScope.(Dp) -> Unit = { panelHeight ->
            if (chat.messages.isEmpty() && (chat.inHistory || !chat.active.awaitingFirstChunk)) {
                Box(Modifier.align(BiasAlignment(0f, -.32f)).padding(bars)) {
                    ChatHint { Text("今天想聊点什么？", style = LocalTextStyle.current.merge(GreetingStyle)) }
                }
            } else key(chat.id, chat.active) {
                Box(Modifier.fillMaxSize().padding(bottom = if (fixed == null) 0.dp else bottom + panelHeight)) {
                    WebPanelScope(pages) {
                        ConversationContent(state, chat, overview, editInComposer,
                            if (fixed == null) bars else PaddingValues(top = top)) { panel(Panel.Opening) }
                    }
                }
            }
            if (mvu?.layout == TavernPanelLayout.Floating) {
                val view = state.plugins.selected(chat)
                val space = if (view?.slot == ViewSlot.Chat && view.plugin.native is ChatPlugin) 56.dp else 0.dp
                Box(Modifier.fillMaxSize().padding(bars).padding(top = space)) { FloatingTavernPanel(mvu) }
            }
        }
        if (fixed == null) Box(viewport) { messages(0.dp) }
        else BoxWithConstraints(viewport) {
            val size = fixed.size()
            val height = minOf(size.height, (maxHeight - top - bottom).coerceAtLeast(0.dp) * .45f)
            messages(height)
            TavernPanelCard(fixed, Modifier.align(Alignment.BottomCenter)
                .padding(bottom = bottom).padding(horizontal = ChatInset)
                .width(if (fixed.bare) size.width else maxWidth).height(height))
        }
    }
}

@Composable
private fun ChatHeader(
    state: AppState, chat: Conversation, ready: Boolean, openDrawer: () -> Unit, panel: (Panel) -> Unit
) {
    val focus = LocalFocusManager.current
    val pill = Modifier.shadow(ComposerElevation, CircleShape).background(ComposerSurface, CircleShape)
    Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(openDrawer, pill, enabled = ready) { Glyph(AppIcons.Menu, "打开会话侧边栏", 26, ComposerInk) }
        BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (state.showChatRole || state.showChatModel) {
                val model = state.library.name(state.library.models[chat.id]) ?: state.modelName
                val level = chat.memory.chatModel?.thinking?.chatLabel.orEmpty()
                val both = state.showChatRole && state.showChatModel
                val measure = rememberTextMeasurer()
                val density = LocalDensity.current
                fun layout(text: String, style: TextStyle) = measure.measure(text, style, maxLines = 1, softWrap = false)
                val role = if (state.showChatRole) layout(chat.role.title, FeatureTitleStyle.copy(color = ComposerInk)) else null
                val modelName = if (state.showChatModel) layout(model, SectionTextStyle.copy(color = ComposerInk.copy(alpha = .68f))) else null
                val available = (constraints.maxWidth - with(density) { if (both) 1.dp.roundToPx() else 0 }).coerceAtLeast(0)
                val sides = if (both) 4 else 2
                val minimum = with(density) { 6.dp.roundToPx() }
                val budget = (available - minimum * sides).coerceAtLeast(0)
                fun width(name: TextLayoutResult?) = name?.size?.width ?: 0
                val badge = if (modelName != null && level.isNotEmpty()) {
                    layout(level, NoteTextStyle).size.width + minimum * 3
                } else 0
                val namesWidth = width(role) + width(modelName)
                val showLevel = badge > 0 && namesWidth + badge <= budget
                // 短名称让出剩余宽度，截断后按可见文字重新分配两侧间距。
                fun fit(name: TextLayoutResult, other: TextLayoutResult?): TextLayoutResult {
                    val limit = maxOf(budget / 2, budget - width(other))
                    if (name.size.width <= limit) return name
                    val origin = name.getHorizontalPosition(0, true)
                    val edge = if (origin == 0f) limit.toFloat() else origin - limit
                    var end = name.getOffsetForPosition(Offset(edge, 0f))
                    while (end > 0 && abs(name.getHorizontalPosition(end, true) - origin) > limit) end--
                    return layout(name.layoutInput.text.text.take(end).trimEnd(), name.layoutInput.style)
                }
                val title = role?.let { fit(it, modelName) }
                val label = modelName?.let { fit(it, role) }
                val spare = (available - width(title) - width(label) - if (showLevel) badge else 0).coerceAtLeast(0)
                val padding = if (namesWidth > budget) spare
                    else minOf(spare, with(density) { 16.dp.roundToPx() } * sides)
                val inside = if (both) (padding / 2f * 0.4f / 1.4f).roundToInt() else 0
                val inner = with(density) { inside.toDp() }
                val start = with(density) { (padding / 2 - inside).toDp() }
                val end = with(density) { (padding - padding / 2 - inside).toDp() }
                Row(pill, verticalAlignment = Alignment.CenterVertically) {
                    if (title != null) {
                        Box(Modifier.heightIn(min = TouchTarget)
                            .clickable(enabled = ready, onClickLabel = "角色详情") {
                                focus.clearFocus()
                                state.show(chat.role)
                            }.padding(start = start, end = if (both) inner else end), contentAlignment = Alignment.Center) {
                            Text(title.layoutInput.text, style = title.layoutInput.style, maxLines = 1, softWrap = false)
                        }
                    }
                    if (both) VerticalDivider(Modifier.height(18.dp))
                    if (label != null) {
                        Row(Modifier.heightIn(min = TouchTarget)
                            .clickable(enabled = ready) { panel(Panel.Model) }
                            .padding(start = if (both) inner else start, end = end),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(label.layoutInput.text, style = label.layoutInput.style, maxLines = 1, softWrap = false)
                            if (showLevel) {
                                Text(level, Modifier.padding(start = 6.dp).background(Soft, CircleShape)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                    style = NoteTextStyle, color = Muted, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
        Row(pill) {
            IconButton({ panel(Panel.Preview) }, enabled = ready && chat.storyReady) {
                Box(Modifier.offset(x = 2.dp)) { Glyph(AppIcons.Document, "提示词预览", 23, ComposerInk) }
            }
            IconButton({ panel(Panel.Options) }, enabled = ready) {
                Box(Modifier.offset(x = (-2).dp).rotate(90f)) { Glyph(AppIcons.More, "会话选项", 22, ComposerInk) }
            }
        }
    }
}

@Composable
private fun StoryStatus(values: Map<String, String>) {
    if (values.isEmpty()) return
    LazyRow(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        contentPadding = PaddingValues(horizontal = ChatInset),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
    ) {
        for ((label, value) in values) item(key = label) {
            Row(Modifier.background(Soft, CircleShape).padding(horizontal = 12.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = SectionTextStyle, maxLines = 1)
                Text(value, style = SectionTextStyle, color = Ink, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ConversationContent(
    state: AppState, chat: Conversation, overview: () -> Unit,
    editInComposer: (ChatMessage) -> Unit, bars: PaddingValues, opening: () -> Unit
) {
    val view = state.plugins.selected(chat)
    if (view == null) {
        Transcript(chat, state::retry, state::regenerate, overview, state::retryCompression,
            recompress = { state.showMemory(summary = it) },
            collapseReasoning = state.collapseReasoning, hideCompletedReasoning = state.hideCompletedReasoning,
            bars = bars, editInComposer = editInComposer, chooseOpening = opening)
        return
    }
    val last = chat.messages.lastOrNull()
    val native = view.plugin.native as? ChatPlugin
    val pages = if (view.slot == ViewSlot.Chat && native != null)
        chat.messages.filter { !it.fromUser && (!it.interrupted || it === last && chat.generatingBranch == chat.active) }
    else if (view.slot == ViewSlot.Chat && !chat.busy && last != null && !last.fromUser && !last.interrupted)
        chat.messages.filter { !it.fromUser && !it.interrupted } else emptyList()
    var raw by remember(view) { mutableStateOf(false) }
    var index by remember(view, last?.id, pages.size) { mutableIntStateOf(pages.lastIndex) }
    val page = pages.getOrNull(index)
    val branch = chat.active.id
    fun depth(message: ChatMessage) = chat.messages.lastIndex - chat.messages.indexOfLast { it.id == message.id }
    fun line(message: ChatMessage, body: String = chat.displayText(message, depth(message))): Dialogue {
        val variables = chat.variablesEnabled && native?.optional?.contains("luminaweave.mvu") == true
        val fields = message.pluginFields(view.plugin.id)
        return Dialogue(message.id, chat.story?.clean(message, body) ?: body,
            fields[""], message.interrupted,
            if (variables) chat.active.tavernFrames.stat(message) else null, fields)
    }
    fun choose(message: ChatMessage, text: String) =
        state.applyViewAction(chat, branch, message, view, ViewAction.FillDraft(text))
    val portrait: @Composable (Modifier) -> Unit = { Portrait(chat.role, it) }
    if (!raw && page != null && !chat.storyReady) {
        LaunchedEffect(chat, chat.active, chat.historyPosition) { chat.prepareTavernHistory() }
        return
    }
    if (native != null && !raw && page != null) {
        Box(Modifier.fillMaxSize().padding(bars)) {
            val session = state.plugins.native.session(native, chat, chat.active, chat.messages.toList())
            val sprite = state.art.refs(chat.role.id).pictures.firstOrNull() ?: chat.role.avatar
            native.Chat(session, pages.size, { line(pages[it]) }, chat.busy, { modifier ->
                if (sprite == null) portrait(modifier.fillMaxSize())
                else AsyncImage(sprite, "图片", imageLoader = LocalLibraryImages.current, modifier = modifier,
                    contentScale = ContentScale.FillWidth, alignment = Alignment.TopCenter)
            },
                { GalgameVariables(pages[it]) }, { i, text -> choose(pages[i], text) }, overview,
                { index = it; raw = true }, { state.submit() })
        }
        return
    }
    val transcript: @Composable () -> Unit = {
        Transcript(chat, state::retry, state::regenerate, overview, state::retryCompression,
            recompress = { state.showMemory(summary = it) },
            collapseReasoning = state.collapseReasoning, hideCompletedReasoning = state.hideCompletedReasoning,
            editInComposer = editInComposer,
            replyContent = { message ->
                if (view.slot != ViewSlot.Reply || raw || message.interrupted) null
                else ({
                    if (native != null) {
                        val body = displayedText(chat.displayInput(message, depth(message)), state.renderCache)
                        native.Reply(line(message, body), portrait) { choose(message, it) }
                    } else PluginReply(state, chat, view, message) {
                        ParagraphText(message.text, Modifier.replyBubble(), LocalStyles.current.message(false))
                    }
                })
            }, chooseOpening = opening, initialMessageId = if (raw) page?.id else null)
    }
    Column(Modifier.fillMaxSize().padding(bars)) {
        if (view.slot == ViewSlot.Reply || page != null) {
            HintRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Text(view.label, Modifier.weight(1f).padding(start = 10.dp), style = SectionTextStyle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!raw && pages.size > 1) {
                    IconButton({ index-- }, enabled = index > 0) {
                        Glyph(AppIcons.ChevronLeft, "上一条回复", 18, LocalContentColor.current)
                    }
                    Text("${index + 1} / ${pages.size}", style = SectionTextStyle)
                    IconButton({ index++ }, enabled = index < pages.lastIndex) {
                        Glyph(AppIcons.ChevronRight, "下一条回复", 18, LocalContentColor.current)
                    }
                }
                TextButton({ raw = !raw }) { Text(if (raw) "返回体验" else "查看原文") }
            }
        }
        if (!raw && page != null) {
            if (pageReady(page.page)) PluginReply(state, chat, view, page, transcript)
        } else transcript()
    }
}

@Composable
private fun PluginReply(
    state: AppState, chat: Conversation, view: SelectedView, message: ChatMessage, fallback: @Composable () -> Unit
) {
    val branch = chat.active.id
    val messages = PluginContext(chat)
    PluginContent(view, mapOf("current" to chat.role), message, chat.id, messages, click = {
        state.applyViewAction(chat, branch, message, view, it)
    }, fallback = fallback)
}

@Composable
private fun rememberDraftBudget(chat: Conversation): ContextBudget? {
    val model = chat.memory.chatModel
    val summaryModel = chat.memory.model
    val draft = if (model != null && chat.draft.isNotBlank() && !chat.busy) chat.draftPlan else null
    val remaining = if (draft == null) 0 else chat.uncoveredIndices.size
    val budget by produceState<ContextBudget?>(null, draft, model, summaryModel, remaining, Tokenizers.revision) {
        value = null
        if (draft != null && model != null && summaryModel != null) {
            kotlinx.coroutines.delay(300)
            value = withContext(Dispatchers.Default) {
                draft.input.checkBudget(draft.compose().parts, model, summaryModel, remaining)
            }
        }
    }
    return budget
}

@Composable
private fun ComposerNotices(chat: Conversation, budget: ContextBudget?, usage: (() -> Unit)? = null) {
    val modifier = if (usage == null) Modifier.fillMaxWidth()
        else Modifier.fillMaxWidth().background(PageSurface).padding(horizontal = ChatInset)
    if (chat.inHistory) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Glyph(AppIcons.Branch, size = 18, tint = Muted)
            Text("发送将新建分支", Modifier.weight(1f).padding(start = 8.dp), color = Muted)
            if (usage != null) TextButton(chat::returnToOrigin) { Text("回到原处") }
        }
    }
    val excess = budget?.excess ?: 0
    val hint = when {
        chat.assisting -> "正在查找相关设定…"
        chat.judgingUI -> "正在判断是否需要界面…"
        chat.checkingBudget && chat.active.compression != null -> return
        chat.checkingBudget -> "正在计算输入用量…"
        chat.notice != null -> chat.notice.orEmpty()
        budget?.turnTooLarge == true -> "本轮输入已超出可用预算"
        (budget?.compress ?: 0) > 0 -> "发送前将压缩记忆"
        excess > 0 -> "预计超出 ${chat.library.tokenUnit.format(excess)}"
        else -> return
    }
    Row(modifier.padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(hint, Modifier.weight(1f), color = Muted)
        if (usage != null && excess > 0) TextButton(usage) { Text("查看占用") }
    }
}
