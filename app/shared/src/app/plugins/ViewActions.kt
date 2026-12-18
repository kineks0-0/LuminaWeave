package io.github.kineks0_0.luminaweave.app.plugins

import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.plugin.*

/** 页面可能在换分支或编辑消息后才回调。只接受仍在当前路径上的同一版回复。 */
internal fun AppState.applyViewAction(
    chat: Conversation, branch: Int, message: ChatMessage, view: SelectedView, action: ViewAction
) {
    if (action !is ViewAction.FillDraft || tab != Tab.Chat || panel != null || current !== chat) return
    val selected = plugins.selected(chat) ?: return
    if (chat.active.id != branch || chat.busy || selected.slot != view.slot || selected.plugin !== view.plugin) return
    val visible = chat.messages.find { it.id == message.id } ?: return
    if (visible.fromUser || visible.interrupted || visible.contentRevision != message.contentRevision ||
        visible.text != message.text) return
    when {
        !view.plugin.allows(FillDraft) -> chat.notice = "插件未声明填入草稿的能力。"
        chat.draft.isNotEmpty() -> chat.notice = "请先处理当前草稿。"
        else -> chat.draft = action.text
    }
}
