package io.github.kineks0_0.luminaweave.data.remote

import com.sun.net.httpserver.HttpServer
import io.github.kineks0_0.luminaweave.domain.llm.*
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlinx.coroutines.runBlocking

class ServiceBalanceTest {
    private fun withServer(responses: Map<String, Pair<Int, String>>, test: suspend (String, List<String>) -> Unit) = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = CopyOnWriteArrayList<String>()
        server.createContext("/") { call ->
            val path = call.requestURI.path
            requests += "${call.requestMethod} $path ${call.requestHeaders.getFirst("Authorization")}"
            val (status, body) = responses.getValue(path)
            if (status == 302) call.responseHeaders.add("Location", "/other")
            val bytes = body.encodeToByteArray()
            call.sendResponseHeaders(status, bytes.size.toLong())
            call.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            test("http://127.0.0.1:${server.address.port}/v1", requests)
        } finally { server.stop(0) }
    }

    @Test
    fun cacheExpiresAfterFiveMinutesAndErrorsCanRetry() = runBlocking {
        val clock = TestTimeSource()
        val state = ServiceBalance(clock)
        state.refresh {
            state.refresh(force = true) { fail("查询中重复刷新") }
            BalanceResult(key = "10")
        }
        clock += 4.minutes
        state.refresh { fail("缓存尚未过期") }
        clock += 1.minutes
        state.refresh { BalanceResult(error = "网络错误") }
        assertNull(state.result?.key)
        state.refresh { BalanceResult(key = "9") }
        assertEquals("9", state.result?.key)
    }

    @Test
    fun openRouterBalancesAreIndependent() {
        val responses = mutableMapOf(
            "/api/v1/key" to (200 to """{"data":{"limit_remaining":5}}"""),
            "/api/v1/credits" to (200 to """{"data":{"total_credits":100.1,"total_usage":0.1}}""")
        )
        withServer(responses) { url, requests ->
            val service = ChatService("id", "router", url, "test", preset = ServicePreset.OpenRouter)
            assertEquals(BalanceResult("$5.00", "$100.00"), service.queryBalance())
            assertEquals(listOf("GET /api/v1/credits Bearer test", "GET /api/v1/key Bearer test"), requests.sorted())
            responses["/api/v1/credits"] = 200 to """{"data":{"total_credits":10,"total_usage":1.123456789}}"""
            assertEquals("$8.8765", service.queryBalance().account)
            responses["/api/v1/key"] = 200 to """{"data":{"limit_remaining":0.000012}}"""
            assertEquals("$0.00001", service.queryBalance().key)
            responses["/api/v1/credits"] = 403 to "denied"
            assertEquals(BalanceResult("$0.00001", error = "无权查询账户余额"), service.queryBalance())
            responses["/api/v1/key"] = 200 to """{"data":{"limit":null,"limit_remaining":null}}"""
            assertEquals("不限额", service.queryBalance().key)
        }
    }

    @Test
    fun openUncensoredUsesRemainingKeyCreditsOnBothOfficialRoutes() {
        val preset = ServicePreset.OpenUncensored
        assertEquals("https://api.openuncensored.com/v1", preset.newService().url)
        assertNull(ServicePreset.forUrl("https://api.openuncensored.com.example.org/v1"))
        val credits = """{"data":{"remaining_usd":4.18,"balance_usd":4.2,"pending_usage_usd":0.02}}"""
        val routes = mapOf(preset.baseUrl to "/v1", "https://openuncensored.com/api/v1" to "/api/v1")
        withServer(routes.values.associate { "$it/credits" to (200 to credits) }) { url, requests ->
            for ((base, path) in routes) {
                val detected = ServicePreset.forUrl(serviceUrl("$base/images/generations"))
                assertEquals(preset, detected)
                val service = ChatService("id", "relay", url.removeSuffix("/v1") + path, "test", preset = detected)
                assertEquals(BalanceResult(key = "$4.18"), service.queryBalance())
                assertEquals("GET $path/credits Bearer test", requests.last())
            }
        }
    }

    @Test
    fun explicitRuleOverridesNewPreset() = withServer(mapOf(
        "/custom" to (200 to """{"left":123}""")
    )) { url, requests ->
        val rule = BalanceRule(false, "/custom", "left", unit = "点")
        val service = ChatService("id", "relay", url, "test", preset = ServicePreset.OpenUncensored, balanceRule = rule)
        assertEquals(BalanceResult(key = "123 点"), service.queryBalance())
        assertEquals(listOf("GET /custom Bearer test"), requests)
    }

    @Test
    fun deepSeekUsesSiteRootAndPreservesCurrencies() = withServer(mapOf(
        "/user/balance" to (200 to """{"balance_infos":[{"currency":"CNY","total_balance":"0"},{"currency":"USD","total_balance":"0.021"}]}""")
    )) { url, _ ->
        val service = ChatService("id", "DeepSeek", url, "test", preset = ServicePreset.DeepSeek)
        assertEquals(BalanceResult(account = "¥0.00 / $0.021"), service.queryBalance())
    }

    @Test
    fun newApiDistinguishesZeroAndUnlimited() {
        val responses = mutableMapOf("/api/usage/token" to (200 to """{"data":{"total_available":0,"unlimited_quota":false}}"""))
        withServer(responses) { url, _ ->
            val service = ChatService("id", "test", url, "key", balanceRule = BalanceRule(true))
            assertEquals("0", service.queryBalance().key)
            responses["/api/usage/token"] = 200 to """{"data":{"total_available":0,"unlimited_quota":true}}"""
            assertEquals("不限额", service.queryBalance().key)
        }
    }

    @Test
    fun customFieldsAndCacheAreScopedToConnection() = withServer(mapOf(
        "/balance" to (200 to """{"data":{"remaining":"500","balance":10000}}"""),
        "/redirect" to (302 to "redirect")
    )) { url, requests ->
        val rule = BalanceRule(false, "/balance", "data.remaining", "data.balance", "USD", "0.01")
        val service = ChatService("id", "test", url, "test", balanceRule = rule)
        val state = assertNotNull(service.balance)
        repeat(2) { state.refresh { service.queryBalance() } }
        assertEquals(BalanceResult("$5.00", "$100.00"), state.result)
        assertEquals(listOf("GET /balance Bearer test"), requests)
        state.refresh(force = true) { service.queryBalance() }
        assertEquals(2, requests.size)
        val changed = ChatService("id", "test", url, "updated", balanceRule = rule.copy(keyField = "missing"))
        assertNull(changed.balance?.result)
        val partial = changed.queryBalance()
        assertEquals("$100.00", partial.account)
        assertNotNull(partial.error)
        assertEquals("GET /balance Bearer updated", requests.last())
        assertNull(ChatService("id", "test", url, "", balanceRule = rule).balance)
        assertNull(ChatService("id", "test", url, "test").balance)
        assertFalse(rule.copy(path = "//example.com/path").valid)
        assertFalse(rule.copy(path = "https://example.com").valid)
        assertFalse(rule.copy(multiplier = "0").valid)
        val redirect = ChatService("id", "test", url, "test", balanceRule = rule.copy(path = "/redirect"))
        assertNotNull(redirect.queryBalance().error)
        assertEquals("GET /redirect Bearer test", requests.last())
    }
}
