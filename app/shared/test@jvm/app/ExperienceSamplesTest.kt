package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.samples.ExperienceSamples
import io.github.kineks0_0.luminaweave.app.samples.novelReply
import io.github.kineks0_0.luminaweave.domain.chat.MessageEdited
import io.github.kineks0_0.luminaweave.domain.chat.MessageExtension
import kotlin.test.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking

class ExperienceSamplesTest {
    @Test
    fun homeAndConversationSwitchesKeepTheSameHistoryAndDraft() {
        val samples = ExperienceSamples()
        val (lan, nan) = samples.chats
        val message = lan.messages.single()
        val reply = assertNotNull(message.novelReply())
        assertEquals(listOf("走上前", "转身离开"), reply.choices)
        lan.draft = reply.choices.first()
        val novel = lan.buildPrompt()
        val other = nan.buildPrompt()
        assertTrue(novel.any { it.source == "视觉小说 · 场景" })
        assertTrue(novel.any { it.source == "视觉小说 · 回复格式" })
        assertTrue(other.none { it.source.startsWith("视觉小说") })
        samples.shelf = true
        assertSame(lan, samples.chats.first { it.id == lan.id })
        assertEquals(novel, lan.buildPrompt())
        samples.setNovel(lan, false)
        assertTrue(lan.buildPrompt().none { it.source.startsWith("视觉小说") })
        assertEquals(other, nan.buildPrompt())
        assertSame(lan.preset, nan.preset)
        samples.shelf = false
        samples.setNovel(lan, true)
        assertSame(message, lan.messages.single())
        assertEquals("走上前", lan.draft)
        assertEquals(novel, lan.buildPrompt())
        assertNull(lan.lastRequest)
    }

    @Test
    fun eachSubscriberReceivesOneEventForTheSharedNodeUntilDisabled() = runBlocking {
        val samples = ExperienceSamples()
        val (lan, nan) = samples.chats
        val first = lan.messages.single()
        assertTrue(lan.editMessage(first, first.text))
        assertEquals(0, samples.novelEdits)
        assertEquals(0, samples.timelineEdits)
        assertTrue(lan.editMessage(first, "阿岚转身。"))
        assertEquals(1, samples.novelEdits)
        assertEquals(1, samples.timelineEdits)
        assertEquals(MessageEdited(lan.id, first.id, 1, true), samples.lastNovelEdit)
        assertEquals(MessageEdited(lan.id, first.id, 1, false), samples.lastTimelineEdit)
        samples.enableTimeline(false)
        assertTrue(lan.editMessage(lan.messages.single(), "阿岚离开。"))
        assertFalse(lan.saveExtension(first.id, "visual_novel", MessageExtension(1, first.extension("visual_novel")!!)))
        assertEquals(2, samples.novelEdits)
        assertEquals(1, samples.timelineEdits)
        assertEquals(2, lan.branches.size)
        for (branch in lan.branches) {
            val updated = branch.messages.first()
            assertEquals("阿岚离开。", updated.text)
            assertNull(updated.novelReply())
        }
        assertTrue(lan.buildPrompt().any { it.text == "阿岚离开。" })
        samples.enableTimeline(true)
        assertTrue(nan.editMessage(nan.messages.single(), "星星出现了。"))
        assertEquals(2, samples.novelEdits)
        assertEquals(2, samples.timelineEdits)
        samples.setNovel(lan, false)
        assertTrue(lan.editMessage(lan.messages.single(), "阿岚回来了。"))
        assertEquals(2, samples.novelEdits)
        assertEquals(3, samples.timelineEdits)
    }

    @Test
    fun missingAndUnrecognizedExtensionsLeaveOnlyTheBody() {
        val (lan, nan) = ExperienceSamples().chats
        assertNull(nan.messages.single().novelReply())
        val message = lan.messages.single()
        val valid = message.extension("visual_novel")!!
        for (payload in listOf("{", "[]", "{}", valid.replace("\"走上前\"", "42"), valid.replace("line", "unknown"))) {
            val unknown = message.copy(extensions = mapOf("visual_novel" to MessageExtension(0, payload)))
            assertNull(unknown.novelReply())
        }
    }

    @Test
    fun reopeningWithoutTheExperiencePreservesTheReplyUntilEdited() = withDatabase { path ->
        val sample = ExperienceSamples().chats.first().messages.single()
        reopen(path) { state ->
            val chat = state.chats.first { it.title == "东岸来信" }
            state.open(chat)
            val reply = chat.messages.last()
            assertTrue(chat.editMessage(reply, sample.text))
            val revision = chat.messages.last().contentRevision
            assertTrue(chat.saveExtension(reply.id, "visual_novel", MessageExtension(revision, sample.extension("visual_novel")!!)))
        }
        reopen(path) { state ->
            val chat = state.current
            assertNull(chat.localPrompt)
            val reply = chat.messages.single { !it.fromUser }
            assertEquals(sample.text, reply.text)
            chat.draft = "那封信呢？"
            coroutineScope { chat.send(this) }
        }
        reopen(path) { state ->
            val chat = state.current
            val reply = chat.messages.single { it.text == sample.text }
            assertEquals(4, chat.messages.size)
            assertEquals("那封信呢？", chat.messages[2].text)
            assertFalse(chat.messages.last().interrupted)
            assertEquals(sample.novelReply(), reply.novelReply())
            assertTrue(chat.editMessage(reply, "阿岚转身。"))
        }
        reopen(path) { state ->
            val reply = state.current.messages[1]
            assertEquals("阿岚转身。", reply.text)
            assertNull(reply.novelReply())
            assertNull(state.current.messages.last().novelReply())
        }
    }
}
