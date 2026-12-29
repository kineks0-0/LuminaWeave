package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.DeveloperPlugins
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.countInput
import io.github.kineks0_0.luminaweave.domain.plugin.FieldRequest
import io.github.kineks0_0.luminaweave.domain.plugin.OutputMode
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.parts
import io.github.kineks0_0.luminaweave.domain.plugin.task
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.sdk.Fact
import java.io.File
import kotlin.test.assertTrue

internal fun sample(name: String): PluginPackage {
    val dir = generateSequence(File(".").absoluteFile) { it.parentFile }
        .map { it.resolve("samples/$name") }.first { it.isDirectory }
    return PluginPackage(dir.resolve("manifest.json").readText(), dir.resolve("main.js").readText())
}

internal suspend fun DeveloperPlugins.enableBuiltIn(name: String): PluginPackage {
    fun current() = installed.single { it.id == "luminaweave.$name" }
    enable(current(), true)
    return current()
}

internal suspend fun DeveloperPlugins.installAndEnable(sample: PluginPackage): PluginPackage {
    fun current() = installed.single { it.id == sample.id }
    install(sample)
    enable(current(), true)
    return current()
}

internal fun ChatModel.memoryBatchLimit(first: String, second: String, vararg memories: String): Int {
    val path = listOf(ChatMessage(1, 0, true, first), ChatMessage(2, 1, false, second))
    val facts = memories.mapIndexed { index, text -> Fact("M${index + 1}", text, index + 1, 0) }
    val request = FieldRequest(LongTermMemory, LongTermMemory.fields().single(), OutputMode.Independent, this, facts = facts)
    val limit = path.indices.maxOf { countInput(this, listOf(request.task(path, it..it)).parts()).total }
    val both = request.copy(facts = emptyList()).task(path, path.indices)
    assertTrue(countInput(this, listOf(both).parts()).total > limit, "去掉旧记忆后仍应分成两批")
    return limit
}
