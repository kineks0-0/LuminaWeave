package io.github.kineks0_0.luminaweave.ui.chat

import io.github.kineks0_0.luminaweave.ui.settings.TokenPrompt
import io.github.kineks0_0.luminaweave.domain.llm.Tokenizers
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.platform.FileKind
import io.github.kineks0_0.luminaweave.platform.rememberFilePicker
import io.github.kineks0_0.luminaweave.ui.components.PrimaryButton
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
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
import io.github.kineks0_0.luminaweave.ui.chat.components.MessageComposer
import io.github.kineks0_0.luminaweave.ui.chat.components.Transcript
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.modelIcon
import io.github.kineks0_0.luminaweave.ui.plugins.PluginContent
import io.github.kineks0_0.luminaweave.ui.plugins.WebPanelScope
import io.github.kineks0_0.luminaweave.ui.plugins.TavernWebSettings
import io.github.kineks0_0.luminaweave.ui.settings.chatLabel
import io.github.kineks0_0.luminaweave.ui.theme.*

internal val LocalChatEntering = compositionLocalOf { false }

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
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(66.dp).padding(horizontal = 12.dp)) {
            IconButton(openDrawer, Modifier.align(Alignment.CenterStart), enabled = ready) {
                Glyph(AppIcons.Menu, "打开会话侧边栏", 34)
            }
            Row(
                Modifier.align(Alignment.Center).padding(horizontal = TouchTarget)
                    .clip(CircleShape).clickable(enabled = ready, onClickLabel = "角色详情") {
                    focus.clearFocus()
                    state.show(chat.role)
                }.padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(chat.role.title, Modifier.weight(1f, fill = false),
                    style = LocalTextStyle.current.merge(FeatureTitleStyle), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(6.dp))
                Glyph(AppIcons.ChevronDown, size = 19)
            }
            IconButton({ panel(Panel.Preview) }, Modifier.align(Alignment.CenterEnd), enabled = ready) {
                Glyph(AppIcons.Document, "提示词预览", 25)
            }
        }
        Row(
            Modifier.align(Alignment.CenterHorizontally).clip(CircleShape)
                .clickable(enabled = ready) { panel(Panel.Model) }.padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (state.modelReady) {
                Glyph(state.library.modelIcon(state.library.models[chat.id]), size = 18, tint = Color.Unspecified)
                Spacer(Modifier.width(6.dp))
            }
            Text(state.modelName, Modifier.weight(1f, fill = false), style = SectionTextStyle,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val level = chat.memory.chatModel?.thinking?.chatLabel.orEmpty()
            if (level.isNotEmpty()) Text(level, Modifier.padding(horizontal = 6.dp), style = SectionTextStyle)
            if (!state.modelReady || level.isNotEmpty()) Glyph(AppIcons.ChevronRight, size = 16, tint = Muted)
        }
        if (ready) key(chat.id, chat.active.id) { StoryStatus(chat.storyVariables) }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (!ready) return@Box
            // 从列表进入时，首帧先布局标题和输入框，消息列表在淡入前的下一帧测量。
            val entering = LocalChatEntering.current
            var showMessages by remember { mutableStateOf(!entering) }
            if (!showMessages) {
                LaunchedEffect(Unit) { withFrameNanos { showMessages = true } }
                return@Box
            }
            if (chat.messages.isEmpty() && (chat.inHistory || !chat.active.awaitingFirstChunk)) {
                Text("今天想聊点什么？", Modifier.align(BiasAlignment(0f, -.32f)),
                    style = LocalTextStyle.current.merge(GreetingStyle))
            } else key(chat.id, chat.active) {
                val height = state.pageHeight.takeIf { state.inlinePages && chat.tavernEnabled }
                val session = state.tavern.session
                val web = state.webPreferences
                WebPanelScope(TavernWebSettings(height, state.restrictTavernNetwork, session,
                    web.dependencies, web.performance, web.preview, web.keepLatestLimit.takeIf { web.keepLatest })) {
                    ConversationContent(state, chat, overview, editInComposer) { panel(Panel.Opening) }
                }
            }
        }
        if (ready && chat.inHistory) {
            Row(Modifier.padding(horizontal = ChatInset).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Glyph(AppIcons.Branch, size = 18, tint = Muted)
                Text("发送将新建分支", Modifier.weight(1f).padding(start = 8.dp), color = Muted)
                TextButton(chat::returnToOrigin) { Text("回到原处") }
            }
        }
        if (ready) BudgetHint(chat) { panel(Panel.Usage) }
        MessageComposer(chat, ready, onOptions = { panel(Panel.Options) }, focusRequest = focusRequest) {
            if (!state.modelReady) focus.clearFocus()
            state.submit()
        }
        if (!state.showNav) Spacer(Modifier.height(10.dp))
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
    editInComposer: (ChatMessage) -> Unit, opening: () -> Unit
) {
    val view = state.plugins.selected(chat)
    if (view == null) {
        Transcript(chat, state::retry, state::regenerate, overview, state::retryCompression,
            editInComposer = editInComposer, chooseOpening = opening)
        return
    }
    val last = chat.messages.lastOrNull()
    val pages = if (view.slot == ViewSlot.Chat && !chat.busy && last != null && !last.fromUser && !last.interrupted)
        chat.messages.filter { !it.fromUser && !it.interrupted } else emptyList()
    var raw by remember(view) { mutableStateOf(false) }
    var index by remember(view, last?.id, pages.size) { mutableIntStateOf(pages.lastIndex) }
    val page = pages.getOrNull(index)
    val transcript: @Composable () -> Unit = {
        Transcript(chat, state::retry, state::regenerate, overview, state::retryCompression,
            editInComposer = editInComposer,
            replyContent = { message ->
                if (view.slot != ViewSlot.Reply || raw || message.interrupted) null
                else ({
                    PluginReply(state, chat, view, message) { Text(message.text, style = ReplyMessageStyle) }
                })
            }, chooseOpening = opening, initialMessageId = if (raw) page?.id else null)
    }
    Column(Modifier.fillMaxSize()) {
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
private fun BudgetHint(chat: Conversation, usage: () -> Unit) {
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
    Row(Modifier.fillMaxWidth().padding(horizontal = ChatInset, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(hint, Modifier.weight(1f), color = Muted)
        if (excess > 0) TextButton(usage) { Text("查看占用") }
    }
}
