package io.github.kineks0_0.luminaweave.data.remote

import io.github.kineks0_0.luminaweave.domain.llm.BalanceResult
import io.github.kineks0_0.luminaweave.domain.llm.BalanceRule
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.ServicePreset
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode

private val balanceClient = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false).build()

private fun BigDecimal.amount(unit: String): String {
    val currency = when (unit) {
        "USD" -> "$"
        "CNY" -> "¥"
        else -> return (stripTrailingZeros().toPlainString() + " " + unit).trimEnd()
    }
    // 极小的非零余额仍显示首个有效数字，避免误报为零。
    val decimals = if (signum() == 0) 2 else maxOf(4, scale() - precision() + 1)
    val value = setScale(decimals, RoundingMode.DOWN).stripTrailingZeros()
    return currency + value.setScale(maxOf(2, value.scale())).toPlainString()
}

private fun JsonElement.number(path: String): BigDecimal {
    val field = path.split('.').fold(this) { element, name ->
        if (element is JsonArray) element[name.toInt()] else element.jsonObject.getValue(name)
    }
    return field.jsonPrimitive.content.toBigDecimal()
}

private fun BalanceRule.parse(body: JsonObject): BalanceResult {
    val factor = multiplier.toBigDecimal()
    fun read(field: String) = (body.number(field) * factor).amount(unit)
    if (newApi) {
        val data = body.getValue("data").jsonObject
        return BalanceResult(key = if (data["unlimited_quota"]?.jsonPrimitive?.boolean == true) "不限额"
            else read("data.total_available"))
    }
    val key = keyField.takeIf { it.isNotBlank() }?.let { runCatching { read(it) }.getOrNull() }
    val account = accountField.takeIf { it.isNotBlank() }?.let { runCatching { read(it) }.getOrNull() }
    val error = when {
        key == null && keyField.isNotBlank() -> "无法读取 Key 额度"
        account == null && accountField.isNotBlank() -> "无法读取账户余额"
        else -> null
    }
    return BalanceResult(key, account, error)
}

private fun ChatService.fetchBalance(path: String, parse: (JsonObject) -> BalanceResult): BalanceResult {
    try {
        // 只替换路径，保留当前服务的协议、主机和端口。
        val endpoint = url.toHttpUrl().newBuilder().encodedPath(path).build()
        val request = Request.Builder().url(endpoint).header("Authorization", "Bearer $key").build()
        balanceClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return BalanceResult(error = when (response.code) {
                401 -> "密钥无效"
                403 -> if (preset == ServicePreset.OpenRouter && path == "/api/v1/credits") "无权查询账户余额" else "无查询权限"
                else -> "查询失败（${response.code}）"
            })
            val body = Json.parseToJsonElement(response.body.string()).jsonObject
            if (body["success"] == JsonPrimitive(false)) return BalanceResult(error = "余额查询失败")
            return parse(body)
        }
    } catch (_: IOException) {
        return BalanceResult(error = "网络错误，请重试")
    } catch (_: Exception) {
        return BalanceResult(error = "无法读取余额")
    }
}

internal suspend fun ChatService.queryBalance(): BalanceResult = withContext(Dispatchers.IO) {
    // 已配置的中转站即使后来加入预设，也继续使用用户保存的查询规则。
    when (preset.takeIf { balanceRule == null }) {
        ServicePreset.DeepSeek -> fetchBalance("/user/balance") { body ->
            val amounts = body.getValue("balance_infos").jsonArray.map {
                it.number("total_balance").amount(it.jsonObject.getValue("currency").jsonPrimitive.content)
            }
            require(amounts.isNotEmpty())
            BalanceResult(account = amounts.joinToString(" / "))
        }
        ServicePreset.OpenRouter -> {
            val credits = async {
                fetchBalance("/api/v1/credits") {
                    BalanceResult(account = (it.number("data.total_credits") - it.number("data.total_usage")).amount("USD"))
                }
            }
            val limit = fetchBalance("/api/v1/key") {
                val data = it.getValue("data").jsonObject
                BalanceResult(key = if (data["limit_remaining"] == JsonNull && data["limit"] == JsonNull) "不限额"
                    else data.number("limit_remaining").amount("USD"))
            }
            val account = credits.await()
            BalanceResult(limit.key, account.account, limit.error ?: account.error)
        }
        ServicePreset.OpenUncensored -> fetchBalance("${url.toHttpUrl().encodedPath}/credits") {
            BalanceResult(key = it.number("data.remaining_usd").amount("USD"))
        }
        ServicePreset.SiliconFlowCN, ServicePreset.SiliconFlowGlobal, null -> {
            val rule = requireNotNull(balanceRule)
            fetchBalance(if (rule.newApi) "/api/usage/token" else rule.path, rule::parse)
        }
    }
}
