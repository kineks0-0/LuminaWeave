package io.github.kineks0_0.luminaweave.app.state

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import kotlin.test.*

class DisplayPreferencesTest {
    @Test
    fun memoryViewDefaultsToReadingAndRestoresLastChoice() = withDatabase { path ->
        reopen(path) { state -> assertEquals(MemoryView.Reading, state.memoryView) }
        for (view in listOf(MemoryView.Archive, MemoryView.Directory, MemoryView.Reading)) {
            reopen(path) { state -> state.changeMemoryView(view) }
            reopen(path) { state -> assertEquals(view, state.memoryView) }
        }
    }

    @Test
    fun roleViewDefaultsToListAndRestoresLastChoice() = withDatabase { path ->
        reopen(path) { state ->
            assertFalse(state.roleGrid)
            state.changeRoleGrid(true)
        }
        reopen(path) { state ->
            assertTrue(state.roleGrid)
            state.changeRoleGrid(false)
        }
        reopen(path) { state -> assertFalse(state.roleGrid) }
    }

    @Test
    fun chatHeaderAndComposerPreferencesAreIndependent() = withDatabase { path ->
        reopen(path) { state ->
            assertTrue(state.showChatRole)
            assertTrue(state.showChatModel)
            assertFalse(state.compactComposer)
            assertTrue(state.showComposerOptions)
            state.changeShowChatRole(false)
            state.changeCompactComposer(true)
        }
        reopen(path) { state ->
            assertFalse(state.showChatRole)
            assertTrue(state.showChatModel)
            assertTrue(state.compactComposer)
            assertTrue(state.showComposerOptions)
            state.changeShowChatModel(false)
            state.changeShowComposerOptions(false)
            state.changeCompactComposer(false)
        }
        reopen(path) { state ->
            assertFalse(state.showChatRole)
            assertFalse(state.showChatModel)
            assertFalse(state.compactComposer)
            assertFalse(state.showComposerOptions)
        }
    }

    @Test
    fun displaySettingsApplyEvenWhenConversationRestoreFails() = withEmptyDatabase { path ->
        reopen(path) { state ->
            assertEquals(StartupState.Ready, state.startup)
            state.showNav = false
            state.changeAppearance(Appearance.Dark)
            state.changeUiScale(95)
            state.changeFollowSystemFontScale(false)
        }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("UPDATE branch SET tip=999")
        }
        val store = ChatStore(path)
        val state = AppState(false, store)
        try {
            assertEquals(StartupState.Loading, state.startup)
            state.restore()
            assertIs<StartupState.Failed>(state.startup)
            assertTrue(state.chats.isEmpty())
            assertFalse(state.showNav)
            assertEquals(Appearance.Dark, state.appearance)
            assertEquals(95, state.uiScalePercent)
            assertFalse(state.followSystemFontScale)
        } finally {
            store.closeAfter(state)
        }
    }

    @Test
    fun appearanceFollowsSystemUnlessOverridden() = withDatabase { path ->
        reopen(path) { state ->
            assertEquals(Appearance.System, state.appearance)
            assertFalse(state.appearance.isDark(false))
            assertTrue(state.appearance.isDark(true))
            state.changeAppearance(Appearance.Dark)
        }
        reopen(path) { state ->
            assertTrue(state.appearance.isDark(false))
            state.changeAppearance(Appearance.Light)
        }
        reopen(path) { state ->
            assertFalse(state.appearance.isDark(true))
            state.changeAppearance(Appearance.System)
        }
        reopen(path) { state -> assertEquals(Appearance.System, state.appearance) }
    }

    @Test
    fun scaleAndSystemFontPreferenceSurviveRestartIndependently() = withDatabase { path ->
        reopen(path) { state ->
            assertEquals(100, state.uiScalePercent)
            assertTrue(state.followSystemFontScale)
            state.changeUiScale(95)
            state.changeFollowSystemFontScale(false)
        }
        reopen(path) { state ->
            assertEquals(95, state.uiScalePercent)
            assertFalse(state.followSystemFontScale)
            state.changeFollowSystemFontScale(true)
        }
        reopen(path) { state ->
            assertEquals(95, state.uiScalePercent)
            assertTrue(state.followSystemFontScale)
        }
    }

    @Test
    fun reasoningVisibilityPersistsIndependently() = withDatabase { path ->
        reopen(path) { state ->
            assertTrue(state.collapseReasoning)
            assertFalse(state.hideCompletedReasoning)
            state.changeCollapseReasoning(false)
        }
        reopen(path) { state ->
            assertFalse(state.collapseReasoning)
            assertFalse(state.hideCompletedReasoning)
            state.changeHideCompletedReasoning(true)
        }
        reopen(path) { state ->
            assertFalse(state.collapseReasoning)
            assertTrue(state.hideCompletedReasoning)
        }
    }

    @Test
    fun streamingFollowDefaultsToHeightAndPersistsAcrossRestart() = withDatabase { path ->
        reopen(path) { state -> assertEquals(StreamingFollow.Height, state.streamingFollow) }
        for (mode in StreamingFollow.entries) {
            reopen(path) { state -> state.changeStreamingFollow(mode) }
            reopen(path) { state -> assertEquals(mode, state.streamingFollow) }
        }
    }

    @Test
    fun streamingAnimationAndSmoothStreamingPersistAcrossRestart() = withDatabase { path ->
        reopen(path) { state ->
            assertEquals(StreamingAnimation.Blur, state.streamingAnimation)
            assertTrue(state.smoothStreaming)
            state.changeStreamingAnimation(StreamingAnimation.Typewriter)
        }
        reopen(path) { state ->
            assertEquals(StreamingAnimation.Typewriter, state.streamingAnimation)
            assertTrue(state.smoothStreaming)
            state.changeStreamingAnimation(StreamingAnimation.Pulse)
        }
        reopen(path) { state ->
            assertEquals(StreamingAnimation.Pulse, state.streamingAnimation)
            assertTrue(state.smoothStreaming)
            state.changeStreamingAnimation(StreamingAnimation.None)
            state.changeSmoothStreaming(false)
        }
        reopen(path) { state ->
            assertEquals(StreamingAnimation.None, state.streamingAnimation)
            assertFalse(state.smoothStreaming)
            state.changeStreamingAnimation(StreamingAnimation.Blur)
        }
        reopen(path) { state ->
            assertEquals(StreamingAnimation.Blur, state.streamingAnimation)
            assertFalse(state.smoothStreaming)
            state.changeStreamingAnimation(StreamingAnimation.Fade)
        }
        reopen(path) { state ->
            assertEquals(StreamingAnimation.Fade, state.streamingAnimation)
            assertFalse(state.smoothStreaming)
        }
    }
}
