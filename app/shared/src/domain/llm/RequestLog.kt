package io.github.kineks0_0.luminaweave.domain.llm

import androidx.compose.runtime.mutableStateMapOf

internal data class RequestTrace(
    val overview: String, val request: String, val response: String, val reply: String = "",
    val uiDecision: RequestTrace? = null
)

internal class RequestLog {
    private val entries = mutableStateMapOf<Pair<Int, Int>, RequestTrace>()
    private val order = ArrayDeque<Pair<Int, Int>>()

    operator fun get(chat: Int, message: Int) = entries[chat to message]

    operator fun set(chat: Int, message: Int, trace: RequestTrace) {
        val key = chat to message
        order.remove(key)
        order.addLast(key)
        entries[key] = trace
        if (order.size > 8) entries.remove(order.removeFirst())
    }

    fun removeChat(chat: Int) {
        order.removeAll { it.first == chat }
        entries.keys.removeAll { it.first == chat }
    }
}
