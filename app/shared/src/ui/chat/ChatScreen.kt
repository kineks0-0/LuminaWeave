package io.github.kineks0_0.luminaweave.ui.chat

import io.github.kineks0_0.luminaweave.ui.art.ChatBackground
import io.github.kineks0_0.luminaweave.ui.art.LocalArtState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.StartupState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.plugins.applyViewAction
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.SelectedView
import io.github.kineks0_0.luminaweave.domain.plugin.ViewSlot
import io.github.kineks0_0.luminaweave.domain.summary.ContextBudget
import io.github.kineks0_0.luminaweave.domain.summary.checkBudget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.kineks0_0.luminaweave.ui.chat.components.SendAnimationHost
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageComposer
import io.github.kineks0_0.luminaweave.ui.chat.components.ParagraphText
import io.github.kineks0_0.luminaweave.ui.chat.components.Transcript
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.plugins.PluginContent
import io.github.kineks0_0.luminaweave.ui.plugins.WebPanelScope
import io.github.kineks0_0.luminaweave.ui.plugins.TavernWebSettings
import io.github.kineks0_0.luminaweave.ui.theme.*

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
    if (ready && state.panel == null && chat.draft.isNotBlank()) {
        chat.memory.chatModel?.let { TokenPrompt(it) }
    }
    val focus = LocalFocusManager.current
    var focusRequest by remember(chat.active) { mutableIntStateOf(0) }
    val editInComposer: (ChatMessage) -> Unit = { if (chat.rewindToEdit(it)) focusRequest++ }
    fun panel(next: Panel) {
        focus.clearFocus()
        state.panel = next
    }
    val surface = PageSurface
    val clear = surface.copy(alpha = 0f)
    Scaffold(
        containerColor = surface,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Column(Modifier.background(Brush.verticalGradient(
                0f to surface.copy(alpha = .94f), .68f to surface.copy(alpha = .72f), 1f to clear
            )).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
                ChatHeader(state, chat, ready, openDrawer, ::panel)
                if (ready) key(chat.id, chat.active.id) { StoryStatus(chat.storyVariables) }
            }
        },
        bottomBar = {
            Column(Modifier.background(Brush.verticalGradient(
                0f to clear, .32f to surface.copy(alpha = .78f), 1f to surface
            )).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
                val budget = if (ready) rememberDraftBudget(chat) else null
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
        val top = bars.calculateTopPadding()
        val bottom = bars.calculateBottomPadding()
        val mvu = LocalTavernPanel.current?.takeIf { it.available }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (!ready) return@BoxWithConstraints
            ChatBackground(state, chat)
            // 从列表进入时，首帧先布局标题和输入框，消息列表在淡入前的下一帧测量。
            val settled = LocalChatSettled.current
            var showMessages by remember { mutableStateOf(settled) }
            if (!showMessages) {
                LaunchedEffect(Unit) { withFrameNanos { showMessages = true } }
                return@BoxWithConstraints
            }
            val fixed = mvu?.takeIf { it.layout == TavernPanelLayout.Fixed }
            val panelHeight = if (fixed == null) 0.dp else minOf(fixed.size().height, (maxHeight - top - bottom).coerceAtLeast(0.dp) * .45f)
            if (chat.messages.isEmpty() && (chat.inHistory || !chat.active.awaitingFirstChunk)) {
                Text("今天想聊点什么？", Modifier.align(BiasAlignment(0f, -.32f)).padding(bars),
                    style = LocalTextStyle.current.merge(GreetingStyle))
            } else key(chat.id, chat.active) {
                val height = state.pageHeight.takeIf { state.inlinePages && chat.tavernEnabled }
                val session = state.tavern.session
                val web = state.webPreferences
                Box(Modifier.fillMaxSize().padding(bottom = if (fixed == null) 0.dp else bottom + panelHeight)) {
                    WebPanelScope(TavernWebSettings(height, state.restrictTavernNetwork, session,
                        web.dependencies, web.performance, web.preview, web.keepLatestLimit.takeIf { web.keepLatest })) {
                        ConversationContent(state, chat, overview, editInComposer,
                            if (fixed == null) bars else PaddingValues(top = top)) { panel(Panel.Opening) }
                    }
                }
            }
            if (fixed != null) {
                val width = if (fixed.bare) fixed.size().width else maxWidth
                TavernPanelCard(fixed, Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = bottom).padding(horizontal = ChatInset).width(width).height(panelHeight))
            } else if (mvu?.layout == TavernPanelLayout.Floating) {
                val view = state.plugins.selected(chat)
                val space = if (view?.slot == ViewSlot.Chat && view.plugin.native is ChatPlugin) 56.dp else 0.dp
                Box(Modifier.fillMaxSize().padding(bars).padding(top = space)) { FloatingTavernPanel(mvu) }
            }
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
        BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (state.showChatRole || state.showChatModel) {
                val model = state.library.name(state.library.models[chat.id]) ?: state.modelName
                val level = chat.memory.chatModel?.thinking?.chatLabel.orEmpty()
                val both = state.showChatRole && state.showChatModel
                val available = if (both) (maxWidth - 1.dp).coerceAtLeast(0.dp) else maxWidth
                val measure = rememberTextMeasurer()
                val density = LocalDensity.current
                fun width(text: String, style: TextStyle) = with(density) {
                    measure.measure(text, style, maxLines = 1).size.width.toDp()
                }
                val roleWidth = if (state.showChatRole) width(chat.role.title, FeatureTitleStyle) else 0.dp
                val modelWidth = if (state.showChatModel) width(model, SectionTextStyle) else 0.dp
                val badge = if (state.showChatModel && level.isNotEmpty()) width(level, NoteTextStyle) + 18.dp else 0.dp
                val sides = if (both) 4 else 2
                val spare = available - roleWidth - modelWidth
                val showLevel = badge > 0.dp && spare >= badge + 6.dp * sides
                val inset = ((spare - if (showLevel) badge else 0.dp) / sides).coerceIn(6.dp, 16.dp)
                // 短名称只占实际宽度，两个长名称各自保留一半空间。
                val roleLimit = if (both) maxOf(available / 2, available - modelWidth - inset * 2) else available
                Row(pill, verticalAlignment = Alignment.CenterVertically) {
                    if (state.showChatRole) {
                        Box(Modifier.widthIn(max = roleLimit).heightIn(min = TouchTarget)
                            .clickable(enabled = ready, onClickLabel = "角色详情") {
                                focus.clearFocus()
                                state.show(chat.role)
                            }.padding(horizontal = inset), contentAlignment = Alignment.Center) {
                            Text(chat.role.title, color = ComposerInk, style = FeatureTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (both) VerticalDivider(Modifier.height(18.dp))
                    if (state.showChatModel) {
                        Row(Modifier.heightIn(min = TouchTarget)
                            .clickable(enabled = ready) { panel(Panel.Model) }.padding(horizontal = inset),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(model, Modifier.weight(1f, fill = false), style = SectionTextStyle,
                                color = ComposerInk.copy(alpha = .68f), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            IconButton({ panel(Panel.Preview) }, enabled = ready) { Glyph(AppIcons.Document, "提示词预览", 23, ComposerInk) }
            IconButton({ panel(Panel.Options) }, Modifier.rotate(90f), enabled = ready) {
                Glyph(AppIcons.More, "会话选项", 22, ComposerInk)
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
    fun line(message: ChatMessage): Dialogue {
        val depth = chat.messages.lastIndex - chat.messages.indexOfLast { it.id == message.id }
        val body = chat.displayText(message, depth)
        val variables = chat.variablesEnabled && native?.optional?.contains("luminaweave.mvu") == true
        val fields = message.pluginFields(view.plugin.id)
        return Dialogue(message.id, chat.story?.clean(message, body) ?: body,
            fields[""], message.interrupted,
            if (variables) chat.active.tavernFrames.stat(message) else null, fields)
    }
    fun choose(message: ChatMessage, text: String) =
        state.applyViewAction(chat, branch, message, view, ViewAction.FillDraft(text))
    val portrait: @Composable (Modifier) -> Unit = { Portrait(chat.role, it) }
    if (native != null && !raw && page != null) {
        Box(Modifier.fillMaxSize().padding(bars)) {
            val session = state.plugins.native.session(native, chat, chat.active, chat.messages.toList())
            val sprite = state.art.refs(chat.role.id).pictures.firstOrNull() ?: chat.role.avatar
            native.Chat(session, pages.size, { line(pages[it]) }, chat.busy, { modifier ->
                if (sprite == null) portrait(modifier)
                else io.github.kineks0_0.luminaweave.ui.art.Picture(sprite, modifier)
            },
                { GalgameVariables(pages[it]) }, { i, text -> choose(pages[i], text) }, overview,
                { index = it; raw = true }, { state.submit() })
        }
        return
    }
    val transcript: @Composable () -> Unit = {
        Transcript(chat, state::retry, state::regenerate, overview, state::retryCompression,
            editInComposer = editInComposer,
            replyContent = { message ->
                if (view.slot != ViewSlot.Reply || raw || message.interrupted) null
                else ({
                    if (native != null) native.Reply(line(message), portrait) { choose(message, it) }
                    else PluginReply(state, chat, view, message) {
                        ParagraphText(message.text, Modifier.replyBubble(), LocalStyles.current.message(false))
                    }
                })
            }, chooseOpening = opening, initialMessageId = if (raw) page?.id else null)
    }
    Column(Modifier.fillMaxSize().padding(bars)) {
        if (view.slot == ViewSlot.Reply || page != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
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
        if (!raw && page != null) PluginReply(state, chat, view, page, transcript)
        else transcript()
    }
}

@Composable
private fun PluginReply(
    state: AppState, chat: Conversation, view: SelectedView, message: ChatMessage, fallback: @Composable () -> Unit
) {
    val branch = chat.active.id
    PluginContent(view, mapOf("current" to chat.role), message, chat.id, click = {
        state.applyViewAction(chat, branch, message, view, it)
    }, fallback = fallback)
}

@Composable
private fun rememberDraftBudget(chat: Conversation): ContextBudget? {
    val model = chat.memory.chatModel
    val summaryModel = chat.memory.model
    val draft = if (model != null && chat.draft.isNotBlank() && !chat.busy) chat.draftPlan else null
    val remaining = chat.messages.size - (chat.summary?.covered ?: 0)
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
