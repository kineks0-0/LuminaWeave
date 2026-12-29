package io.github.kineks0_0.luminaweave.data.local.preset

import androidx.compose.runtime.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import io.github.kineks0_0.luminaweave.data.local.database.*
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPreset
import io.github.kineks0_0.luminaweave.domain.prompt.PromptSettings

internal class PresetStore(private val writer: StorageWriter) {
    // 写入队列按提交顺序执行，连续编辑时只有最后一次落盘才能显示「已保存」。
    private var submittedPreset by mutableIntStateOf(0)
    private var savedPreset by mutableIntStateOf(0)
    val savingPreset get() = submittedPreset != savedPreset
    var presetSaveFailed by mutableStateOf(false)
        private set

    fun savePreset(preset: PromptPreset, settings: PromptSettings): Deferred<Boolean> {
        val result = CompletableDeferred<Boolean>()
        val revision = ++submittedPreset
        writer.enqueue(onFailure = {
            presetSaveFailed = true
            result.complete(false)
        }) {
            presets().savePrompt(preset.id, settings.character, settings.persona, settings.examples, settings.worldBooks, settings.historyLimit,
                preset.title, settings.chatJson(), settings.keepRecent, settings.compression.json())
            presetSaveFailed = false
            savedPreset = revision
            result.complete(true)
        }
        return result
    }
}

internal suspend fun PresetDao.readPresets(data: LibraryData) {
    for (row in presets()) data.presetIds[row.chat] = row.preset
    for (row in settings()) {
        val id = row.preset
        if (PromptPreset.builtIns.none { preset -> preset.id == id }) data.presets.add(PromptPreset(id, row.title.orEmpty()))
        data.settings[id] = lazy {
            if (row.blocks == null) {
                PromptSettings(row.character, row.persona, row.examples, row.books, row.historyLimit)
            } else {
                readPromptSettings(row.blocks, row.historyLimit, row.books, row.keepRecent, row.compression)
            }
        }
    }
}

internal fun ChatStore.assignPreset(chat: Int, preset: PromptPreset) =
    writer.enqueue { presets().putPresetUse(PresetUseRow(chat, preset.id)) }

internal suspend fun ChatStore.deletePreset(preset: PromptPreset) = writer.commit {
    presets().updatePresetUsePreset(PromptPreset.Standard.id, preset.id)
    presets().deletePromptSettingByPreset(preset.id)
}
