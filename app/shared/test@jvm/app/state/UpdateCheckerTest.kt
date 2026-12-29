package io.github.kineks0_0.luminaweave.app.state

import io.github.kineks0_0.luminaweave.app.UpdateChecker
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withEmptyDatabase
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.remote.selectRelease
import io.github.kineks0_0.luminaweave.domain.update.*
import kotlinx.coroutines.*
import kotlin.test.*
import kotlin.time.Duration.Companion.days

class UpdateCheckerTest {
    private val next = Release("v0.2.0", "更新说明", "2026-12-19")

    @Test
    fun releaseNotesNormalizeGitHubLineEndings() {
        val json = """{"tag_name":"v0.2.4","body":"## 新增\r\n\r\n- 第一项\r\n- 第二项"}"""
        assertEquals("## 新增\n\n- 第一项\n- 第二项", selectRelease(json, false)?.notes)
    }

    @Test
    fun latestAndPreviewChannelsCompareVersionsInsteadOfDates() {
        val stable = """{"tag_name":"v0.10.0","body":"说明","published_at":"2026-12-19T01:00:00Z"}"""
        val list = """[$stable, {"tag_name":"v0.9.0"}, {"tag_name":"v1.0.0-beta.10","prerelease":true},
            {"tag_name":"v1.0.0-beta.2"}, {"tag_name":"v2.0.0","draft":true}, {"tag_name":"nightly"}]"""
        assertEquals(Release("v0.10.0", "说明", next.date), selectRelease(stable, false))
        assertEquals("v0.10.0", selectRelease(list, false)?.tag)
        assertEquals("v1.0.0-beta.10", selectRelease(list, true)?.tag)
        assertNull(selectRelease("[]", true))
        assertNull(selectRelease("""{"tag_name":"v0.2.0","prerelease":true}""", false))
        assertTrue(Version.parse("v1.0.0")!! > Version.parse("1.0.0-rc.1")!!)
        assertEquals(0, Version.parse("v1.0.0+build")!!.compareTo(Version.parse("1.0.0")!!))
        assertEquals("https://github.com/kineks0-0/LuminaWeave/releases/tag/v0.2.0", next.url)
    }

    @Test
    fun automaticChecksRespectIntervalAndIgnoredTagButManualChecksStillWork() = runBlocking {
        val day = 1.days.inWholeMilliseconds
        var calls = 0
        var release = next
        val updates = UpdateChecker(null) { calls++; release }
        updates.check("0.1.0", false, day)
        assertEquals(next, updates.prompt)
        updates.dismiss(ignore = true)
        updates.check("0.1.0", false, 2 * day - 1)
        assertEquals(1, calls)
        updates.check("0.1.0", false, 2 * day)
        assertEquals(2, calls)
        assertNull(updates.prompt)
        updates.automatic(false)
        updates.check("0.1.0", false, 3 * day)
        assertEquals(2, calls)
        updates.check("0.1.0", true, 3 * day)
        assertEquals(next, updates.prompt)
        updates.dismiss()
        updates.automatic(true)
        release = next.copy(tag = "v0.3.0")
        updates.check("0.1.0", false, 4 * day)
        assertEquals(release, updates.prompt)
    }

    @Test
    fun handlesEmptyCurrentAndUnavailableReleases() = runBlocking {
        val updates = UpdateChecker(null) { null }
        updates.check("0.1.0", true)
        assertEquals("暂无发布版本", updates.status)
        val current = UpdateChecker(null) { next }
        current.check("0.2.0", true)
        assertEquals("已是最新版本", current.status)
        assertNull(current.prompt)
        val offline = UpdateChecker(null) { throw java.io.IOException() }
        offline.check("0.1.0", false)
        assertEquals("", offline.status)
        offline.check("0.1.0", true)
        assertContains(offline.status, "失败")
        assertFalse(offline.checking)
    }

    @Test
    fun ignoresStaleChannelAndCoalescesConcurrentRequests() = runBlocking {
        var calls = 0
        val pending = CompletableDeferred<Release>()
        val updates = UpdateChecker(null) { calls++; pending.await() }
        val job = launch(start = CoroutineStart.UNDISPATCHED) { updates.check("0.1.0", true) }
        updates.check("0.1.0", true)
        assertEquals(1, calls)
        updates.prereleases(true)
        pending.complete(next)
        job.join()
        assertNull(updates.prompt)
        assertEquals(0L, updates.preferences.checkedAt)
    }

    @Test
    fun storesPreferencesAcrossRestarts() = withEmptyDatabase { path ->
        val store = ChatStore(path)
        try {
            assertEquals(UpdatePreferences(), store.loaded.await()!!.updates)
            val updates = UpdateChecker(store) { preview -> assertTrue(preview); next }
            updates.automatic(false)
            updates.prereleases(true)
            updates.check("0.1.0", true, 1234567890123L)
            updates.dismiss(ignore = true)
        } finally {
            store.close().join()
        }
        reopen(path) {
            assertEquals(UpdatePreferences(false, true, 1234567890123L, next.tag), it.updates.preferences)
        }
    }
}
