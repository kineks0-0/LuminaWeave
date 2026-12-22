package io.github.kineks0_0.luminaweave.sdk

import kotlinx.serialization.json.JsonObject

data class Fact(val id: String, val content: String, val message: Int, val time: Long)
data class Change(val id: String?, val content: String?)

interface MemoryPlugin : OutputPlugin {
    fun recall(session: PluginSession, facts: List<Fact>, query: String): List<Fact>
    fun changes(data: JsonObject, visible: Set<String>): List<Change>
    val decision: OutputField
}

interface PluginStorage {
    val cache: PluginCache?
    fun get(key: String): String?
    fun put(key: String, value: String)
}
