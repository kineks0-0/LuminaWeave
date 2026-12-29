package io.github.kineks0_0.luminaweave.ui.chat

import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.ui.chat.panels.prompt.reviewPrompt
import kotlin.test.*

class PromptReviewTest {
    private val model = ChatModel("m", "s", "test", 8192, 512)
    private val scope = RequestScope(1, "默认", "/chat", model)
    private val book = PromptPart("system", "渡口在西岸", "世界书 · 渡口", purpose = PromptPurpose.WorldBook)
    private fun history(id: Int, text: String) = PromptPart(if (id % 2 == 0) "user" else "assistant", text,
        "消息 $id", purpose = PromptPurpose.History)
    private fun turn(text: String) = PromptPart("user", text, "本轮输入", purpose = PromptPurpose.Turn)
    private fun review(parts: List<PromptPart>, last: RequestSnapshot? = null, branch: Int = 1) =
        reviewPrompt(parts, model, TokenUnit.K, last, branch, scope)

    @Test fun preservesDepthAndCountsOriginsAndHistoryTagsOnce() {
        val merged = PromptPart("system", "角色\n身份", "角色与身份", origins = mapOf(0 to "角色设定", 3 to "用户设定"))
        val parts = listOf(merged, history(1, "早"), history(2, "出发"), book, history(3, "船来了"), turn("走"))
        val data = review(parts)
        assertEquals(listOf("角色与身份", "聊天历史 · 1–2", "世界书 · 渡口", "聊天历史 · 3", "本轮输入"),
            data.order.map { it.title })
        assertEquals(listOf("角色设定", "用户设定"), data.order.first().bodies.map { it.fragment?.source })
        assertTrue(data.sources.single { it.title == "角色与身份" }.bodies.none { "Token" in it.label })
        assertEquals(3, data.sources.single { it.title == "聊天历史" }.bodies.size)
        assertEquals(countInput(model, parts).total, data.budget.total)
        assertEquals(data.budget.total, data.order.sumOf { it.tokens } + data.budget.fixed)
        assertEquals(data.budget.total, data.sources.sumOf { it.tokens })
        assertEquals(data.sources.sortedByDescending { it.tokens }, data.sources)
        assertNull(data.changes)
    }

    @Test fun sameBranchComparesAcrossPresetSwitchButDoesNotReuseCache() {
        val last = RequestSnapshot(2, 0, listOf(book, history(1, "早"), turn("上船")), scope.copy(preset = "旧预设"))
        val next = listOf(book.copy(text = "渡口在东岸"), history(1, "早"), history(2, "上船"),
            history(3, "几点？"), turn("明晚"))
        val data = review(next, last)
        assertNull(data.prefix)
        assertNull(review(next, last, branch = 2).changes)
        assertNull(review(next, last.copy(scope = null)).changes)
        val changes = assertNotNull(data.changes)
        assertEquals(listOf("世界书 · 渡口", "本轮新增对话 · 2 条"), changes.map { it.title })
        assertTrue(changes.last().conversation)
        assertEquals(listOf("几点？", "明晚"), changes.last().bodies.map { it.text })
        assertEquals(data.delta, changes.sumOf { it.tokens })
    }

    @Test fun alignmentSeparatesAmbiguousSourcesAndTracksEditsToHistory() {
        val parts = listOf(book, book.copy(text = "旧灯塔"), history(1, "早"), history(2, "见面"), turn("走"))
        val last = RequestSnapshot(4, 0, parts, scope)
        val next = listOf(book.copy(text = "新码头"), history(1, "早"), history(2, "晚点见面"), history(4, "走"))
        val changes = last.changesTo(next)
        assertEquals(listOf(PromptChange(0, null), PromptChange(1, null), PromptChange(null, 0), PromptChange(3, 2)), changes)
        assertTrue(last.changesTo(parts.map { if (it.dialogue) it else it.copy(source = "改名") }).isEmpty())
        assertEquals(listOf(PromptChange(null, 0)), last.changesTo(listOf(book.copy(text = "新书")) + parts))
    }

    @Test fun firstReplyAndDraftFoldTogetherWhenThePreviousInputMovesPastAnInjection() {
        val previous = RequestSnapshot(2, 0, listOf(book, turn("上船")), scope)
        val parts = listOf(history(2, "上船"), history(3, "开船了"), book, turn("看海"))
        val data = review(parts, previous)
        val group = assertNotNull(data.changes).single()
        assertTrue(group.conversation)
        assertEquals(listOf("开船了", "看海"), group.bodies.map { it.text })
        assertEquals(data.delta, group.tokens)
        val edited = parts.toMutableList().apply { this[0] = history(2, "下船") }
        assertEquals(PromptChange(1, 0), previous.changesTo(edited).first())
    }

    @Test fun inlineChangesKeepUnchangedWordsAndWholeCodePoints() {
        val changes = changedText("渡口在西岸。🛶今天开船", "渡口在东岸。🚢明天开船")
        assertEquals(listOf("西", "🛶今"), changes.filter { it.change == TextChange.Deleted }.map { it.text })
        assertEquals(listOf("东", "🚢明"), changes.filter { it.change == TextChange.Inserted }.map { it.text })
        assertEquals(listOf("渡口在", "岸。", "天开船"), changes.filter { it.change == TextChange.Same }.map { it.text })
        val long = "a".repeat(25000)
        val runs = changedText("甲${long}乙", "丙${long}丁")
        assertEquals(long, runs.single { it.change == TextChange.Same }.text)
    }
}
