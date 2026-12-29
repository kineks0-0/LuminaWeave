package io.github.kineks0_0.luminaweave.app.plugins.render

import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.domain.plugin.web.*
import kotlin.test.*

class WebPreferencesTest {
    @Test
    fun legacySettingsDisablePrewarmOnlyForSaver() {
        for (mode in WebPreset.entries) {
            val old = WebPreferences(performance = mode.performance).values() - "webPrewarm"
            assertEquals(mode != WebPreset.Saver, WebPreferences.read(old).performance.prewarm)
        }
        val custom = WebPerformance(keep = 0, animate = false)
        assertEquals(custom, WebPreferences.read(WebPreferences(performance = custom).values() - "webPrewarm").performance)
    }

    @Test
    fun prewarmSurvivesRestartWhenOtherSettingsMatchSaver() = withDatabase { path ->
        val custom = WebPerformance(keep = 0)
        val disabled = WebPreset.Fast.performance.copy(prewarm = false)
        reopen(path) { it.changeWebPreferences(WebPreferences(performance = custom)) }
        reopen(path) {
            assertEquals(custom, it.webPreferences.performance)
            it.changeWebPreferences(WebPreferences(performance = disabled))
        }
        reopen(path) { assertEquals(disabled, it.webPreferences.performance) }
    }

    @Test
    fun defaultsKeepAndRestoreLatestMessage() {
        val web = WebPreferences.read(emptyMap())
        assertEquals(WebDependency.entries.toSet(), web.dependencies)
        assertEquals(WebPreset.Balanced.performance, web.performance)
        assertFalse(web.monitor)
        assertEquals(WebPreferences(), web)
        assertTrue(web.keepLatest)
        assertEquals(WebRestore.Latest, web.preview.mode)
        assertNull(web.preview.delayMillis(false))
        assertEquals(0L, web.preview.delayMillis(true))
        assertEquals(0, web.keepLatestLimit)
        assertEquals(3, web.performance.keep)
    }

    @Test
    fun manualLoadingBlocksPreloadAndKeepsIndependentLimits() {
        val preview = WebPreview(loadMissing = false, capacity = 64)
        assertFalse(preview.canPreload)
        assertTrue(preview.copy(enabled = false).canPreload)
        assertTrue(WebPreview().canPreload)
        for (limit in 0..4) {
            val web = WebPreferences(preview = preview,
                performance = WebPerformance(maxLoads = limit, preload = 1, throttle = true))
            assertEquals(web, WebPreferences.read(web.values()))
        }
    }

    @Test
    fun presetsAndIndependentSwitchesRoundTrip() {
        for (mode in WebPreset.entries) for (lib in WebDependency.entries) {
            val web = WebPreferences(performance = mode.performance, dependencies = WebDependency.entries.toSet() - lib)
            assertEquals(mode.label, web.performance.label)
            assertEquals(web, WebPreferences.read(web.values()))
        }
    }

    @Test
    fun loweringTheLimitAlsoBoundsRunningAndPreloadedPages() {
        val custom = WebPreset.Extreme.performance.withLimit(1)
        assertEquals("自定义", custom.label)
        assertEquals(1, custom.running)
        assertEquals(1, custom.preload)
        assertEquals(0, custom.withLimit(0).running)
        assertEquals(0, custom.withLimit(0).preload)
        assertEquals(30, WebPreferences.read(mapOf("webKeep" to 31)).performance.keep)
    }

    @Test
    fun webSettingsRemainIndependentOfDeveloperModeAndChatAccess() = withDatabase { path ->
        val preferences = WebPreferences(setOf(WebDependency.JQuery, WebDependency.Tailwind),
            WebPreset.Fast.performance.copy(keep = 12, stagger = false, animate = false), true, true, 500, keepLatest = false, keepLatestLimit = 2,
            preview = WebPreview(enabled = false, mode = WebRestore.Dwell, latestLimit = 4))
        reopen(path) { state ->
            state.changeDeveloperMode(true)
            state.changeWebPreferences(preferences)
            state.changeDeveloperMode(false)
        }
        reopen(path) { state ->
            assertEquals(preferences, state.webPreferences)
            assertFalse(state.developerMode)
            assertTrue(state.plugins.tavernHelper)
            state.changeWebPreferences(WebPreferences())
        }
        reopen(path) { state -> assertEquals(WebPreferences(), state.webPreferences) }
    }
}
