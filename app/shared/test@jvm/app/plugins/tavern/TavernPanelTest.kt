package io.github.kineks0_0.luminaweave.app.plugins.tavern

import io.github.kineks0_0.luminaweave.app.TavernPanelLayout
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernFrames
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.variableKey
import io.github.kineks0_0.luminaweave.ui.plugins.panel.latestReply
import kotlinx.serialization.json.*
import kotlin.test.*

class TavernPanelTest {
    @Test
    fun layoutDefaultsToHiddenAndSurvivesRestart() = withDatabase { path ->
        reopen(path) {
            assertEquals(TavernPanelLayout.Hidden, it.tavernPanelLayout)
            it.changeTavernPanelLayout(TavernPanelLayout.Floating)
        }
        reopen(path) {
            assertEquals(TavernPanelLayout.Floating, it.tavernPanelLayout)
            it.changeTavernPanelLayout(TavernPanelLayout.Fixed)
        }
        reopen(path) {
            assertEquals(TavernPanelLayout.Fixed, it.tavernPanelLayout)
            it.changeTavernPanelLayout(TavernPanelLayout.Message)
        }
        reopen(path) {
            assertEquals(TavernPanelLayout.Message, it.tavernPanelLayout)
            it.changeTavernPanelLayout(TavernPanelLayout.Hidden)
        }
        reopen(path) { assertEquals(TavernPanelLayout.Hidden, it.tavernPanelLayout) }
    }

    @Test
    fun onlyFinishedRepliesMoveThePanelAndSnapshotsMatchRevisions() {
        val first = ChatMessage(1, 0, false, "启程")
        val user = ChatMessage(2, 1, true, "出发")
        val partial = ChatMessage(3, 2, false, "上山", interrupted = true)
        val path = listOf(first, user)
        assertNull(latestReply(listOf(user)))
        assertEquals(first, latestReply(path + partial))
        val complete = partial.copy(interrupted = false)
        assertEquals(complete, latestReply(path + complete))
        val initial = buildJsonObject { put("体力", 30) }
        val frames = TavernFrames(stats = mapOf(first.variableKey to initial))
        assertEquals(initial, frames.stat(first))
        assertNull(frames.stat(first.copy(contentRevision = 1)))
    }
}
