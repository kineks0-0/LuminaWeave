package io.github.kineks0_0.luminaweave.app.plugins.render

import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSession
import io.github.kineks0_0.luminaweave.data.local.plugin.readTavernFrontend
import io.github.kineks0_0.luminaweave.data.local.render.signature
import io.github.kineks0_0.luminaweave.domain.plugin.web.*
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.*

class WebFramesTest {
    @Test
    fun scriptFrameReleasesOnlyPagesInTheSameSession() = runBlocking {
        val state = AppState(false)
        val session = TavernSession(state)
        fun waitForFrame(owner: TavernSession) = async(start = CoroutineStart.UNDISPATCHED) {
            owner.awaitScriptFrame()
        }
        val first = waitForFrame(session)
        val second = waitForFrame(session)
        assertFalse(first.isCompleted)
        assertFalse(second.isCompleted)
        session.allowInlinePages()
        yield()
        assertTrue(first.isCompleted)
        assertTrue(second.isCompleted)
        assertTrue(waitForFrame(session).isCompleted)

        val other = TavernSession(state)
        val timeout = waitForFrame(other)
        assertFalse(timeout.isCompleted)
        timeout.await()
        assertTrue(waitForFrame(other).isCompleted)
    }

    @Test
    fun restoreOnlyStartsWhenAllowed() {
        val web = WebPreview(mode = WebRestore.Dwell, seconds = 4)
        assertEquals(0L, web.delayMillis(true))
        assertEquals(4000L, web.delayMillis(false))
        assertNull(web.copy(mode = WebRestore.Latest).delayMillis(false))
        assertEquals(0L, web.copy(mode = WebRestore.All).delayMillis(false))
        assertNull(web.copy(automatic = false).delayMillis(true))
        assertNull(web.copy(automatic = false).delayMillis(false))
        assertEquals(web, WebPreferences.read(WebPreferences(preview = web).values()).preview)
        assertTrue(WebPreferences.read(emptyMap()).preview.enabled)
        assertFalse(WebPreferences.read(mapOf("webPreview" to 0)).preview.enabled)
    }

    @Test
    fun latestLimitCountsFromTheEndOfOneReply() {
        val latest = WebPreview(enabled = true, mode = WebRestore.Latest, latestLimit = 2)
        assertEquals(0L, latest.delayMillis(true, 1))
        assertEquals(0L, latest.delayMillis(true, 2))
        assertNull(latest.delayMillis(true, 3))
        assertNull(latest.delayMillis(false, 1))
        assertEquals(0L, latest.copy(latestLimit = 0).delayMillis(true, 31))
        assertEquals(0L, latest.copy(mode = WebRestore.Dwell).delayMillis(true, 3))
        assertEquals(0L, latest.copy(mode = WebRestore.All).delayMillis(false, 3))
        assertEquals(latest, WebPreferences.read(WebPreferences(preview = latest).values()).preview)
        assertEquals(0, WebPreferences.read(emptyMap()).preview.latestLimit)
    }

    private val frame = WebFrameKey(3, 1, 2, 0, 0)
    private val html = "<div>旧消息</div>"
    private val bytes = byteArrayOf(7, 8, 9)

    @Test
    fun returningDuringReleaseWaitsForThePicture() = withDatabase { path ->
        reopen(path) { state ->
            state.changeWebPreferences(WebPreferences(preview = WebPreview(enabled = true)))
            val frames = state.tavern.frames
            val ready = CompletableDeferred<Unit>()
            val size = WebFrameSize(320, 220, "layout")
            frames.save(frame, size, html, prepare = { ready.await() }) { bytes }
            assertEquals(size, frames.sizes[frame])
            val picture = async(start = CoroutineStart.UNDISPATCHED) { frames.read(frame, html) }
            assertFalse(picture.isCompleted)
            ready.complete(Unit)
            assertContentEquals(bytes, picture.await())
        }
    }

    @Test
    fun cancellingAnUnfinishedSnapshotKeepsOnlyStoredSizes() = withDatabase { path ->
        reopen(path) { state ->
            val frames = state.tavern.frames
            val size = WebFrameSize(320, 220, "layout")
            suspend fun cancelCapture() {
                val job = frames.save(frame, size.copy(height = 360), html, prepare = { awaitCancellation() }) { bytes }
                assertNotNull(job).cancelAndJoin()
            }
            cancelCapture()
            assertFalse(frame in frames.sizes)
            assertEquals(0 to 0L, frames.usage.value)

            frames.save(frame, size, html) { bytes }
            assertContentEquals(bytes, frames.read(frame, html))
            cancelCapture()
            assertEquals(size.copy(bytes = bytes.size), frames.sizes[frame])
            assertEquals(1 to 3L, frames.usage.value)
        }
    }

    @Test
    fun releaseUpdatesTheFirstSnapshot() = withDatabase { path ->
        reopen(path) { state ->
            val frames = state.tavern.frames
            val initial = WebFrameSize(320, 220, "layout")
            frames.save(frame, initial, html) { bytes }
            assertContentEquals(bytes, frames.read(frame, html))

            val updated = initial.copy(height = 360)
            val picture = byteArrayOf(1, 2, 3, 4)
            frames.save(frame, updated, html) { picture }
            assertContentEquals(picture, frames.read(frame, html))
            assertEquals(updated.copy(bytes = picture.size), frames.sizes[frame])
            assertEquals(1 to 4L, frames.usage.value)
        }
    }

    @Test
    fun restoreSizeBeforeDecodingAndDiscardOnEdit() = withDatabase { path ->
        val layout = TavernPageSizes.Layout(readTavernFrontend(), 64..460, 1f, 1f)
        val size = WebFrameSize(320, 220, layout.profile)
        reopen(path) { state ->
            assertTrue(state.webPreferences.preview.enabled)
            state.tavern.frames.save(frame, size, html) { bytes }
            assertContentEquals(bytes, state.tavern.frames.read(frame, html))
        }
        reopen(path) { state ->
            val frames = state.tavern.frames
            assertEquals(size.copy(bytes = bytes.size), frames.sizes[frame])
            assertContentEquals(bytes, frames.read(frame, html))
            assertNull(frames.read(frame.copy(branch = 2), html))
            assertNull(frames.read(frame.copy(index = 1), html))
            assertNull(frames.read(frame, "已变更"))
            val chat = state.chats.single { it.id == 3 }
            state.open(chat)
            assertTrue(chat.editMessage(chat.messages.last(), "修改正文"))
            assertFalse(frame in frames.sizes)
            assertNull(frames.read(frame, html))
        }
    }

    @Test
    fun mixedReplyRestoresMeasuredHeightsWithoutPictures() = withDatabase { path ->
        val layout = TavernPageSizes.Layout(readTavernFrontend(), 64..460, 1f, 1f)
        val text = "$html 正文 $html"
        val signature = layout.frontend.signature(text)
        reopen(path) { state ->
            state.changeWebPreferences(WebPreferences(preview = WebPreview(enabled = false)))
            val chat = state.chats.single { it.id == frame.chat }
            state.open(chat)
            assertTrue(chat.editMessage(chat.messages.last(), text))
            val reply = state.tavern.pageSizes.reply(chat.id, chat.active.id, chat.messages.last(), text, layout, signature = signature)
            reply.record(0, IntSize(320, 140))
            reply.record(1, IntSize(320, 270))
            reply.record(null, IntSize(320, 500))
        }
        reopen(path) { state ->
            assertFalse(state.webPreferences.preview.enabled)
            assertTrue(state.tavern.frames.sizes.isEmpty())
            val chat = state.chats.single { it.id == frame.chat }
            state.open(chat)
            val message = chat.messages.last()
            val sizes = state.tavern.pageSizes
            val branch = chat.active.id
            val pending = sizes.reply(chat.id, branch, message, text, layout, recognized = false)
            assertEquals(500, pending.placeholder(null, 320))
            assertNull(pending.height(null, 320))
            assertNull(pending.placeholder(null, 480))
            assertNull(pending.placeholder(0, 320))
            val reply = sizes.reply(chat.id, branch, message, text, layout, signature = signature)
            assertEquals(140, reply.height(0, 320))
            assertEquals(270, reply.height(1, 320))
            assertNull(reply.height(0, 480))
            assertNull(sizes.reply(chat.id, branch + 1, message, text, layout, signature = signature).height(0, 320))
            assertNull(sizes.reply(chat.id, branch, message, text + "!", layout, signature = layout.frontend.signature(text + "!")).height(0, 320))
            assertNull(sizes.reply(chat.id, branch, message, text, layout.copy(fontScale = 2f), signature = signature).height(0, 320))
            val scripted = layout.copy(scriptPanel = "active")
            assertNotEquals(layout.profile, scripted.profile)
            assertNull(sizes.reply(chat.id, branch, message, text, scripted, signature = signature).height(0, 320))
            assertTrue(state.renderStore!!.clear())
        }
        reopen(path) { state ->
            val chat = state.chats.single { it.id == frame.chat }
            state.open(chat)
            assertNull(chat.messages.last().cachedHeight)
        }
    }

    @Test
    fun scriptPanelRestoresOnlyTheMatchingPageAndScript() = withDatabase { path ->
        val layout = TavernPageSizes.Layout(readTavernFrontend(), 64..460, 1f, 1f, scriptPanel = "script-a")
        val updated = "<details open>新内容</details>" to "details { color: green }"
        reopen(path) { state ->
            val chat = state.chats.single { it.id == frame.chat }
            state.open(chat)
            val reply = state.tavern.pageSizes.reply(chat.id, chat.active.id, chat.messages.last(), html, layout,
                signature = layout.frontend.signature(html))
            reply.savePanel(0, updated)
            reply.savePanel(1, "另一页" to "")
        }
        reopen(path) { state ->
            val chat = state.chats.single { it.id == frame.chat }
            state.open(chat)
            val message = chat.messages.last()
            fun reply(branch: Int = chat.active.id, text: String = html, script: String? = layout.scriptPanel) =
                state.tavern.pageSizes.reply(chat.id, branch, message, text, layout.copy(scriptPanel = script),
                    signature = layout.frontend.signature(text))
            assertEquals(updated, reply().panel(0))
            assertEquals("另一页" to "", reply().panel(1))
            assertNull(reply().panel(2))
            assertNull(reply(branch = chat.active.id + 1).panel(0))
            assertNull(reply(text = html + "变化").panel(0))
            assertNull(reply(script = "script-b").panel(0))
            assertNull(reply(script = null).panel(0))
            reply().savePanel(0, null)
            assertNull(reply().panel(0))
            assertEquals("另一页" to "", reply().panel(1))
            assertTrue(state.renderStore!!.clear())
            assertNull(reply().panel(1))
        }
    }

    @Test
    fun editingCancelsQueuedCaptureAndInvalidatesOnlyTheEditedChat() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.chats.single { it.id == frame.chat }
            state.open(chat)
            val frames = state.tavern.frames
            val edits = mutableListOf<Pair<Int, Int>>()
            val stop = TavernSession(state, chat).observeEdits { id, revision -> edits += id to revision }
            val message = chat.messages.last()
            state.events.edited(chat.id + 1, message, message)
            assertTrue(edits.isEmpty())
            val waiting = CompletableDeferred<Unit>()
            val job = assertNotNull(frames.save(frame, WebFrameSize(320, 220, "layout"), html,
                prepare = { waiting.await() }) { bytes })
            assertTrue(chat.editMessage(message, "更新网页"))
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(listOf(message.id to message.contentRevision + 1), edits)
            assertNull(frames.read(frame, html))
            assertEquals(0 to 0L, frames.usage.value)
            stop()
            state.events.edited(chat.id, message, message)
            assertEquals(1, edits.size)
        }
    }

    @Test
    fun reducingCapacityEvictsOldPicturesAndRestoresByteCount() = withDatabase { path ->
        reopen(path) { state ->
            val frames = state.tavern.frames
            repeat(3) { index ->
                val key = frame.copy(index = index)
                frames.save(key, WebFrameSize(320, 200, "layout"), html) { bytes }
                assertContentEquals(bytes, frames.read(key, html))
            }
            assertEquals(3 to 9L, frames.usage.value)
            state.changeWebPreferences(WebPreferences(preview = WebPreview(capacity = 2)))
            assertEquals(2 to 6L, frames.usage.value)
            assertNull(frames.read(frame, html))
        }
        reopen(path) { state ->
            val frames = state.tavern.frames
            assertEquals(2, state.webPreferences.preview.capacity)
            assertEquals(2 to 6L, frames.usage.value)
            frames.save(frame, WebFrameSize(320, 220, "layout"), html) { bytes }
            assertContentEquals(bytes, frames.read(frame, html))
            assertNull(frames.read(frame.copy(index = 1), html))
            assertEquals(2 to 6L, frames.usage.value)
        }
    }

    @Test
    fun failedClearKeepsStoredFrameAndCancelsPendingCapture() = withDatabase { path ->
        val size = WebFrameSize(320, 220, "layout")
        reopen(path) { state ->
            val frames = state.tavern.frames
            frames.save(frame, size, html) { bytes }
            assertContentEquals(bytes, frames.read(frame, html))
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("""CREATE TRIGGER keep_frame BEFORE DELETE ON web_frame
                BEGIN SELECT RAISE(ABORT, 'keep frame'); END""")
        }
        reopen(path) { state ->
            val frames = state.tavern.frames
            val pending = assertNotNull(frames.save(frame.copy(index = 1), size, html,
                prepare = { kotlinx.coroutines.awaitCancellation() }) { bytes })
            assertFalse(state.clearFrames())
            assertTrue(pending.isCancelled)
            assertEquals(setOf(frame), frames.sizes.keys)
            assertEquals(1 to 3L, frames.usage.value)
            assertContentEquals(bytes, frames.read(frame, html))
        }
        BundledSQLiteDriver().open(path).use { it.execSQL("DROP TRIGGER keep_frame") }
        reopen(path) { state ->
            assertTrue(state.clearFrames())
            assertEquals(0 to 0L, state.tavern.frames.usage.value)
            assertNull(state.tavern.frames.read(frame, html))
        }
    }

    @Test
    fun disablingOrDeletingClearsPictures() = withDatabase { path ->
        reopen(path) { state ->
            val frames = state.tavern.frames
            val enabled = WebPreferences(preview = WebPreview(enabled = true))
            repeat(2) { round ->
                state.changeWebPreferences(enabled)
                frames.save(frame, WebFrameSize(360, 300, "layout"), html) { bytes }
                assertContentEquals(bytes, frames.read(frame, html))
                if (round == 0) state.changeWebPreferences(WebPreferences(preview = WebPreview(enabled = false)))
                else assertTrue(state.deleteChat(state.chats.single { it.id == frame.chat }))
                assertNull(frames.read(frame, html))
                assertTrue(frames.sizes.isEmpty())
            }
        }
    }
}
