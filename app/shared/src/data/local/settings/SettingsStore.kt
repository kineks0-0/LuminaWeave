package io.github.kineks0_0.luminaweave.data.local.settings

import io.github.kineks0_0.luminaweave.data.local.database.*
import io.github.kineks0_0.luminaweave.domain.library.PredictionTiming
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.llm.TokenUnit
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.update.UpdatePreferences

internal suspend fun ChatDatabase.applySettings(library: LibraryData, previousVersion: Int, prefs: Map<String, Int>) {
    library.predictReply = prefs["predictReply"] != 0
    library.sendCandidate = prefs["sendCandidate"] != 0
    library.predictionTiming = PredictionTiming.entries.getOrNull(prefs["predictionTiming"] ?: -1) ?: PredictionTiming.Session
    library.predictSuffix = prefs["predictSuffix"] == 1
    library.predictionDelay = prefs["predictionDelay"] ?: 800
    library.bookBudget = prefs["bookBudget"] ?: 0
    library.allowAgentBooks = prefs["allowAgentBooks"] != 0
    library.recursionSteps = prefs["recursionSteps"] ?: 0
    library.retries = prefs["retries"] ?: 1
    library.requestTimeInMs = prefs["requestTimeInMs"] == 1
    library.tokenUnit = TokenUnit.entries[prefs["tokenUnit"] ?: 0]
    library.scanDepth = prefs["scanDepth"] ?: if (previousVersion in 1..5) migrateScanDepth(library) else library.scanDepth
}

// 旧深度只计历史。默认预设关闭世界书时，优先从开启世界书的预设迁移。
internal suspend fun ChatDatabase.migrateScanDepth(library: LibraryData): Int {
    val default = library.preset(0)
    val preset = (listOf(default) + PromptPreset.builtIns).firstOrNull { library.settingsFor(it).worldBooks } ?: default
    val depth = (presets().presetDepth(preset.id) ?: 5) + 1
    settings().insertPreference(PreferenceRow("scanDepth", depth))
    return depth
}

internal fun ChatStore.saveScanDepth(depth: Int) = preference("scanDepth", depth)

internal fun ChatStore.saveUpdates(settings: UpdatePreferences) {
    writer.enqueue {
        settings().putUpdateSettings(UpdateSettingsRow(1, settings.automatic, settings.prereleases,
            settings.checkedAt, settings.ignored))
    }
}

internal fun ChatStore.retries(count: Int) = preference("retries", count)

internal fun ChatStore.pageHeight(value: IntRange) = writer.enqueue { settings().setPageHeight(value.first, value.last) }
internal fun ChatStore.preference(name: String, value: Boolean) = preference(name, if (value) 1 else 0)
internal fun ChatStore.preference(name: String, value: Int) = writer.enqueue { settings().putPreference(PreferenceRow(name, value)) }
