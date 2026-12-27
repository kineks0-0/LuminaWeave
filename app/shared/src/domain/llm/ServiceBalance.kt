package io.github.kineks0_0.luminaweave.domain.llm

import androidx.compose.runtime.*
import kotlinx.serialization.json.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal data class BalanceRule(
    val newApi: Boolean,
    val path: String = "",
    val keyField: String = "",
    val accountField: String = "",
    val unit: String = "",
    val multiplier: String = "1"
) {
    val validPath get() = path.startsWith("/") && !path.startsWith("//") && path.none { it.isWhitespace() || it in "?#\\" }
    val validMultiplier get() = multiplier.toBigDecimalOrNull()?.signum() == 1
    val valid get() = validMultiplier && (newApi || validPath && (keyField.isNotBlank() || accountField.isNotBlank()))

    fun encode() = buildJsonObject {
        put("newApi", newApi)
        if (!newApi) {
            put("path", path)
            put("keyField", keyField)
            put("accountField", accountField)
        }
        put("unit", unit)
        put("multiplier", multiplier)
    }.toString()

    companion object {
        fun decode(value: String?): BalanceRule? {
            if (value == null) return null
            val obj = Json.parseToJsonElement(value).jsonObject
            fun field(name: String) = obj[name]?.jsonPrimitive?.content.orEmpty()
            return BalanceRule(field("newApi").toBoolean(), field("path"), field("keyField"),
                field("accountField"), field("unit"), field("multiplier")).also { require(it.valid) }
        }
    }
}

internal data class BalanceResult(val key: String? = null, val account: String? = null, val error: String? = null)

internal class ServiceBalance(private val clock: TimeSource = TimeSource.Monotonic) {
    var result by mutableStateOf<BalanceResult?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    private var updated: TimeMark? = null

    suspend fun refresh(force: Boolean = false, query: suspend () -> BalanceResult) {
        if (loading || !force && updated?.let { it.elapsedNow() < 5.minutes } == true) return
        loading = true
        try {
            val value = query()
            result = value
            updated = if (value.key != null || value.account != null) clock.markNow() else null
        } finally {
            loading = false
        }
    }
}
