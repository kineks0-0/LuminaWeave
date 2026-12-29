package io.github.kineks0_0.luminaweave.ui.settings.model

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.use
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import coil3.PlatformContext
import com.sun.net.httpserver.HttpServer
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.data.local.library.libraryImageLoader
import io.github.kineks0_0.luminaweave.data.remote.ChatCompletions
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.display.AppearanceSettings
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.platform.portraitPng
import io.github.kineks0_0.luminaweave.ui.components.LocalLibraryImages
import io.github.kineks0_0.luminaweave.ui.settings.developer.ModelRequestsPage
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class ModelEditingTest {
    private var time = 0L
    private fun ImageComposeScene.settle() = repeat(24) {
        Snapshot.sendApplyNotifications()
        render(time++ * 16_666_667L).close()
    }
    private fun ImageComposeScene.nodes() = semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
    private fun ImageComposeScene.find(label: String) = nodes().lastOrNull {
        it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true ||
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
    }
    private fun ImageComposeScene.click(label: String) {
        assertTrue(assertNotNull(find(label), label).config[SemanticsActions.OnClick].action!!())
        settle()
    }
    private fun ImageComposeScene.replace(previous: String, text: String) {
        assertTrue(nodes().last { it.config.getOrNull(SemanticsProperties.EditableText)?.text == previous }
            .config[SemanticsActions.SetText].action!!(AnnotatedString(text)))
        settle()
    }

    @Test
    fun addServiceKeepsEditedSelectionThroughPartialRefreshUntilFinish() = runBlocking {
        var models = listOf(ListedModel("chat-a"), ListedModel("chat-b", 16000),
            ListedModel("paint", output = setOf(Modality.Image)))
        val state = AppState(false, client = object : ChatClient by ChatCompletions {
            override suspend fun models(service: ChatService) = models
        })
        val service = ChatService("router", "OpenRouter", ServicePreset.OpenRouter.baseUrl, "fixture")
        state.loadCatalog()
        ImageComposeScene(320, 720) {
            LuminaTheme(true, AppearanceSettings(seed = 0xff456abc.toInt())) {
                ServiceForm(state, service, mode = ServiceMode.NewService) {}
            }
        }.use { scene ->
            scene.settle()
            scene.click("获取模型列表")
            scene.click("chat-a")
            scene.click("chat-b")
            scene.click("paint")
            scene.click("编辑Chat A")
            scene.replace("Chat A", "写作")
            scene.click("完成")
            models = listOf(ListedModel("chat-a"), ListedModel("chat-b", 32000))
            scene.click("刷新模型列表")
            assertNotNull(scene.find("未获取到生图模型"))
            assertNotNull(scene.find("写作"))
            assertNotNull(scene.find("本次未返回"))
            assertTrue(state.library.services.isEmpty())
            scene.click("完成添加（3）")
            val saved = state.library.configs.values.associateBy { it.modelId }
            assertEquals(setOf("chat-a", "chat-b", "paint"), saved.keys)
            assertEquals("写作", state.library.name(saved.getValue("chat-a").id))
            assertEquals(32000, saved.getValue("chat-b").capacity)
            assertTrue(saved.getValue("paint").modalities.supportsImage())
        }
    }

    @Test
    fun builtInModelsAreLabeledAndManualIdsAreDeduplicated() = runBlocking {
        val state = AppState(false)
        val preset = DecisionProvider.TypeSafe
        val service = ChatService("judge", preset.name, preset.url, "fixture", protocol = preset.protocol)
        state.loadCatalog()
        ImageComposeScene(320, 720) { LuminaTheme(false) { ServiceForm(state, service) {} } }.use { scene ->
            scene.settle()
            scene.click("获取模型列表")
            assertNotNull(scene.find("内置模型"))
            assertNull(scene.find("刷新模型列表"))
            assertTrue(SemanticsProperties.Disabled in assertNotNull(scene.find("完成添加（0）")).config)
            scene.click(preset.ids.first())
            scene.click("手动添加")
            scene.replace("", "${preset.ids.first()}\ncustom\ncustom")
            scene.click("添加（1）")
            scene.click("完成添加（2）")
            assertEquals(setOf(preset.ids.first(), "custom"), state.library.configs.values.map { it.modelId }.toSet())
        }
    }

    @Test
    fun pickerShowsLocalModelsOnlyOnRequestAndCanRetry() = runBlocking {
        var calls = 0
        val state = AppState(false, client = object : ChatClient by ChatCompletions {
            override suspend fun models(service: ChatService) = when (++calls) {
                1 -> throw ChatFailure("连接失败")
                2 -> emptyList()
                else -> listOf(ListedModel("remote"))
            }
        })
        val service = ChatService("deep", "DeepSeek", ServicePreset.DeepSeek.baseUrl, "fixture")
        state.loadCatalog()
        ImageComposeScene(360, 780) { LuminaTheme(false) { ServiceForm(state, service) {} } }.use { scene ->
            scene.settle()
            assertNull(scene.find("仅保存连接"))
            scene.click("获取模型列表")
            assertNotNull(scene.find("连接失败"))
            assertNull(scene.find("deepseek-flash"))
            scene.click("从本地模型库选择")
            assertNotNull(scene.find("deepseek-flash"))
            scene.click("重新获取")
            assertNull(scene.find("deepseek-flash"))
            assertNotNull(scene.find("没有可用模型"))
            scene.click("从本地模型库选择")
            scene.click("deepseek-flash")
            scene.click("重新获取")
            assertNotNull(scene.find("本次未返回"))
            scene.click("deepseek-flash")
            scene.click("remote")
            scene.click("返回")
            assertTrue(state.library.services.isEmpty())
            scene.click("获取模型列表")
            scene.click("完成添加（1）")
            assertEquals("remote", state.library.configs.values.single().modelId)
        }
    }

    @Test
    fun openUncensoredIsListedWithItsOfficialEndpoint() = runBlocking {
        val state = AppState(false)
        state.loadCatalog()
        state.openServices()
        ImageComposeScene(360, 900) { LuminaTheme(false) { ModelServicesPage(state) } }.use { scene ->
            scene.settle()
            scene.click("OpenUncensored")
            assertTrue(scene.nodes().any {
                it.config.getOrNull(SemanticsProperties.EditableText)?.text == "https://api.openuncensored.com/v1"
            })
            assertNull(scene.find("切换余额查询"))
        }
    }

    @Test
    fun existingOpenUncensoredRuleSurvivesEditUntilReset() {
        val state = AppState(false)
        val rule = BalanceRule(false, "/custom", "left")
        val service = ChatService("relay", "Relay", ServicePreset.OpenUncensored.baseUrl, "test", balanceRule = rule)
        ImageComposeScene(360, 980) {
            LuminaTheme(false) { ServiceForm(state, service, mode = ServiceMode.Connection) {} }
        }.use { scene ->
            scene.settle()
            scene.replace("Relay", "Updated")
            scene.click("保存")
            assertEquals(rule, state.library.services.getValue(service.id).balanceRule)
            scene.click("余额查询")
            scene.click("内置查询")
            scene.click("保存")
            assertNull(state.library.services.getValue(service.id).balanceRule)
        }
    }

    @Test
    fun balancesRefreshOncePerServiceAcrossSearchAndReentry() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { call ->
            val path = call.requestURI.path
            requests += path
            val body = if (path == "/balance") """{"left":5,"total":100}""" else """{"data":{"total_available":42}}"""
            call.sendResponseHeaders(200, body.length.toLong())
            call.responseBody.use { it.write(body.encodeToByteArray()) }
        }
        server.start()
        try {
            val state = AppState(false)
            val url = "http://127.0.0.1:${server.address.port}/v1"
            val rule = BalanceRule(false, "/balance", "left", "total", "USD")
            val first = ChatService("a", "自定义中转站", url, "first", balanceRule = rule)
            val second = ChatService("b", "New API", url, "second", balanceRule = BalanceRule(true))
            for (id in listOf("one", "two")) {
                val model = ChatModel(id, first.id, id, 8192, 512)
                state.configureModel(model.item(""), first, model)
            }
            state.updateService(second)
            state.updateService(ChatService("c", "未配置", url, "third"))
            state.openServices(first.id)
            for (dark in listOf(false, true)) {
                ImageComposeScene(320, 780) {
                    LuminaTheme(dark, AppearanceSettings(seed = 0xff456abc.toInt())) { ModelServicesPage(state) }
                }.use { scene ->
                    val savedBalance = "Key 剩余 $5.00 · 账户余额 $100.00"
                    suspend fun awaitBalance(count: Int, vararg labels: String) = withTimeout(5000) {
                        do {
                            delay(10)
                            scene.settle()
                        } while (requests.size < count || labels.any { scene.find(it) == null })
                    }
                    awaitBalance(2, savedBalance, "Key 剩余 42")
                    assertNull(scene.find("刷新未配置余额"))
                    scene.replace("", "New API")
                    scene.replace("New API", "")
                    scene.click("编辑自定义中转站连接")
                    assertNotNull(scene.find(savedBalance))
                    assertEquals(listOf("/api/usage/token", "/balance"), requests.sorted())
                    if (dark) {
                        scene.click("刷新自定义中转站余额")
                        awaitBalance(3, savedBalance)
                        scene.replace("left", "remaining")
                        assertNotNull(scene.find("查询余额"))
                        assertEquals(3, requests.size)
                        assertEquals("/balance", requests.last())
                        scene.click("查询余额")
                        awaitBalance(4, "账户余额 $100.00 · 无法读取 Key 额度")
                        assertEquals(4, requests.size)
                        assertEquals("$5.00", first.balance!!.result?.key)
                        scene.click("保存")
                        assertEquals("remaining", state.library.services.getValue(first.id).balanceRule?.keyField)
                        assertNull(scene.find(savedBalance))
                    }
                }
            }
        } finally { server.stop(0) }
    }

    @Test
    fun displayNameFollowsIdUntilEditedAndClearingRestoresAutomaticNaming() = runBlocking {
        val state = AppState(false)
        val service = ChatService("service", "本地", "https://example.com/v1", "")
        val model = ChatModel("model", service.id, "demo-small", 8192, 512)
        state.configureModel(model.item(""), service, model)
        state.loadCatalog()
        state.openServices(service.id)
        ImageComposeScene(320, 720) { LuminaTheme(false) { ModelServicesPage(state) } }.use { scene ->
            scene.settle()
            scene.click("Demo Small")
            scene.replace("demo-small", "gemini-2.5-flash")
            scene.replace("Gemini 2.5 Flash", "常用-A")
            scene.replace("gemini-2.5-flash", "demo-large")
            scene.click("返回")
            assertEquals("常用-A", state.library.name(model.id))
            scene.click("常用-A")
            scene.replace("常用-A", "")
            scene.click("返回")
            assertEquals("Demo Large", state.library.name(model.id))
            assertEquals("demo-large", state.library.configs.getValue(model.id).modelId)
        }
    }

    @Test
    fun cancellingImageModelPickerRetainsSavedCapabilities() = runBlocking {
        val state = AppState(false, client = object : ChatClient by ChatCompletions {
            override suspend fun models(service: ChatService) =
                listOf(ListedModel("paint", input = setOf(Modality.Text), output = setOf(Modality.Image)))
        })
        val service = ChatService("art", "画图", "https://example.com/v1", "", protocol = ServiceProtocol.Images)
        val model = ChatModel("m", service.id, "paint", 8192, 512,
            modalities = Modalities(setOf(Modality.Text, Modality.Image), setOf(Modality.Image)))
        state.configureModel(model.item(""), service, model)
        state.loadCatalog()
        state.openServices(service.id)
        ImageComposeScene(360, 720) { LuminaTheme(false) { ModelServicesPage(state) } }.use { scene ->
            scene.settle()
            scene.click("Paint")
            scene.click("获取模型")
            assertNotNull(scene.find("文本 → 图片"))
            scene.click("取消")
            scene.click("返回")
            assertEquals(model, state.library.configs[model.id])
        }
    }

    @Test
    fun generationSettingsSaveOnReturnAndRespectProtocol() = runBlocking {
        for (protocol in ServiceProtocol.chatProtocols) {
            val state = AppState(false)
            val service = ChatService("service", "本地", "https://example.com/v1", "", protocol = protocol)
            val model = ChatModel("model", service.id, "demo", 8192, 512)
            state.configureModel(model.item("日常"), service, model)
            state.loadCatalog()
            state.openServices(service.id)
            val dark = protocol == ServiceProtocol.Responses
            ImageComposeScene(320, 720) {
                LuminaTheme(dark, AppearanceSettings(seed = 0xff456abc.toInt())) { ModelServicesPage(state) }
            }.use { scene ->
                fun open() {
                    scene.click("日常")
                    scene.click("高级设置")
                    scene.click("生成参数")
                }
                scene.settle()
                open()
                assertEquals(protocol == ServiceProtocol.ChatCompletions, scene.find("频率惩罚") != null)
                assertTrue(scene.nodes().last { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "温度" } == true
                }.config[SemanticsActions.OnClick].action!!())
                scene.settle()
                scene.replace("", "0.83")
                scene.click("确定")
                scene.click("添加参数")
                scene.replace("", "40")
                scene.replace("", "temperature")
                assertNotNull(scene.find("与内置参数重名"))
                scene.replace("temperature", "top_k")
                scene.click("确定")
                scene.click("返回")
                scene.click("返回")
                val saved = state.library.configs.getValue(model.id).generation
                assertEquals("0.83", saved["temperature"].toString())
                assertEquals("40", saved["top_k"].toString())
                open()
                scene.click("恢复默认")
                scene.click("返回")
                scene.click("返回")
                assertTrue(state.library.configs.getValue(model.id).generation.isEmpty())
            }
        }
    }

    @Test
    fun backSavesValidChangesAndAsksOnlyAboutLostAssignments() = runBlocking {
        val state = AppState(false)
        val service = ChatService("service", "本地", "https://example.com/v1", "")
        val model = ChatModel("model", service.id, "Flash", 8192, 512)
        state.configureModel(model.item("日常"), service, model)
        state.selectSummaryModel(model.id)
        state.loadCatalog()
        state.openServices(service.id)
        val back = object : NavigationEventInput() {
            fun press() = dispatchOnBackCompleted()
        }
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().apply { addInput(back) }
        }
        ImageComposeScene(320, 720) {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                LuminaTheme(false) { ModelServicesPage(state) }
            }
        }.use { scene ->
            scene.settle()
            scene.click("日常")
            assertNull(scene.find("保存"))
            assertNull(scene.find("输出"))
            assertNotNull(scene.find("上下文 8.192K · 输出 512 Token"))
            scene.replace("日常", "改名")
            scene.click("高级设置")
            fun top(title: String) = assertNotNull(scene.find(title), title).positionInRoot.y
            assertTrue(top("上下文与输出") < top("模型能力"))
            assertTrue(top("模型能力") < top("推理与思考"))
            assertNull(scene.find("上下文 8.192K · 输出 512 Token"))
            val output = assertNotNull(scene.find("输出"))
            val chip = assertNotNull(scene.find("判别"))
            val center = output.positionInRoot.y + output.size.height / 2
            assertTrue(center in chip.positionInRoot.y..(chip.positionInRoot.y + chip.size.height))
            scene.replace("512", "9000")
            scene.click("高级设置")
            assertNotNull(scene.find("最大输出须大于 0 且小于上下文容量"))
            scene.click("返回")
            scene.click("继续编辑")
            scene.replace("9000", "1024")
            scene.click("返回")
            assertEquals("改名", state.library.name(model.id))
            assertEquals(1024, state.library.configs.getValue(model.id).maxOutput)
            scene.click("改名")
            assertNull(scene.find("输出"))
            assertNotNull(scene.find("上下文 8.192K · 输出 1.024K"))
            scene.click("高级设置")
            scene.click("判别")
            assertNotNull(scene.find("模型能力"))
            assertNull(scene.find("上下文与输出"))
            assertNull(scene.find("推理与思考"))
            back.press()
            scene.settle()
            scene.click("取消")
            assertEquals(model.id, state.library.summaryModel)
            back.press()
            scene.settle()
            scene.click("确认更改")
            assertNull(state.library.summaryModel)
            assertTrue(state.library.configs.getValue(model.id).modalities.decisions)
        }
    }

    @Test
    fun imageDetailsOpenLocalPreviewsAndKeepOverviewAfterEviction() = runBlocking {
        val directory = createTempDirectory().toFile()
        val images = libraryImageLoader(PlatformContext.INSTANCE)
        try {
            val log = RequestLog(directory)
            val entry = assertNotNull(log.start("图片编辑", "示例", "Art"))
            log.finish(entry, RequestTrace("""{"status":200}""", "底图", "结果"), null, 123,
                listOf(portraitPng(null, "雨")), portraitPng(null, "雪"))
            ImageComposeScene(360, 720) {
                CompositionLocalProvider(LocalLibraryImages provides images) {
                    LuminaTheme(false, AppearanceSettings(seed = 0xff236b58.toInt())) { ModelRequestsPage(log, true) {} }
                }
            }.use { scene ->
                suspend fun await(label: String) = withTimeout(5000) {
                    while (scene.find(label) == null) {
                        delay(10)
                        scene.settle()
                    }
                }
                scene.settle()
                scene.click("图片编辑")
                await("结果")
                for ((tab, body) in listOf("原始请求" to "底图", "原始响应" to "结果")) {
                    scene.click(tab)
                    await(body)
                    assertTrue(scene.nodes().last { it.config.getOrNull(SemanticsActions.OnClick)?.label == "预览图片 1" }
                        .config[SemanticsActions.OnClick].action!!())
                    scene.settle()
                    assertNotNull(scene.find("图片预览"))
                    scene.click("关闭")
                }
                directory.deleteRecursively()
                scene.click("概览")
                assertNotNull(scene.find("200"))
                scene.click("原始请求")
                await("原始数据已清除")
            }
        } finally {
            images.shutdown()
            directory.deleteRecursively()
        }
    }

    @Test
    fun requestPageUpdatesInPlaceAndShowsBothBodies() = runBlocking {
        val log = RequestLog()
        val entry = assertNotNull(log.start("输入预测", "示例", "Flash"))
        ImageComposeScene(360, 740) { LuminaTheme(true) { ModelRequestsPage(log, true) {} } }.use { scene ->
            scene.settle()
            scene.click("输入预测")
            assertNotNull(scene.find("进行中"))
            log.finish(entry, RequestTrace("{}", "请求原文", "响应原文", "最终内容"), null, 123)
            scene.settle()
            assertNotNull(scene.find("最终内容"))
            scene.click("原始请求")
            assertNotNull(scene.find("请求原文"))
            scene.click("输出正文")
            assertNotNull(scene.find("最终内容"))
            scene.click("原始响应")
            assertNotNull(scene.find("响应原文"))
            scene.click("返回")
            scene.replace("", "未匹配")
            assertTrue(scene.find("没有匹配的请求") != null)
        }
    }
}
