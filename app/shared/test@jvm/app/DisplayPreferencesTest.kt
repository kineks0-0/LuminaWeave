package io.github.kineks0_0.luminaweave.app

import kotlin.test.*

class DisplayPreferencesTest {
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
    fun streamingFollowDefaultsToSpringAndPersistsAcrossRestart() = withDatabase { path ->
        reopen(path) { state -> assertEquals(StreamingFollow.Spring, state.streamingFollow) }
        for (mode in StreamingFollow.entries) {
            reopen(path) { state -> state.changeStreamingFollow(mode) }
            reopen(path) { state -> assertEquals(mode, state.streamingFollow) }
        }
    }

    @Test
    fun streamingAnimationAndSmoothStreamingPersistAcrossRestart() = withDatabase { path ->
        reopen(path) { state ->
            assertEquals(StreamingAnimation.Fade, state.streamingAnimation)
            assertFalse(state.smoothStreaming)
            state.changeStreamingAnimation(StreamingAnimation.Typewriter)
            state.changeSmoothStreaming(true)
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
            state.changeStreamingAnimation(StreamingAnimation.Fade)
        }
        reopen(path) { state ->
            assertEquals(StreamingAnimation.Fade, state.streamingAnimation)
            assertFalse(state.smoothStreaming)
        }
    }
}
