package io.github.kineks0_0.luminaweave.app.art

import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.plugins.request.replyImages
import io.github.kineks0_0.luminaweave.data.local.art.*
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.data.local.backup.exportBackup
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.remote.*
import io.github.kineks0_0.luminaweave.domain.character.ArtReferences
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.platform.encodeServiceKey
import java.io.ByteArrayOutputStream
import kotlin.io.encoding.Base64
import kotlinx.coroutines.*
import kotlin.test.*

class ArtRegressionTest {
    private fun AppState.addImageModel() {
        val service = ChatService("art", "画图", "http://localhost", "", protocol = ServiceProtocol.Images)
        val model = ChatModel("img", service.id, "paint", 8192, 512,
            modalities = Modalities(setOf(Modality.Text, Modality.Image), setOf(Modality.Image)))
        configureModel(model.item(""), service, model)
    }

    @Test
    fun oldImageUrlKey() = withDatabase { path ->
        val old = ChatStore(path)
        val url = "https://proxy.example/v1/images"
        old.saveArt(ArtRecord("service", "service", "", payload = """{"model":"paint", "url":"$url"}"""))
        old.saveArt(ArtRecord("key", "key", url, payload = Base64.encode(encodeServiceKey(url, "test-key"))))
        old.close().join()
        reopen(path) { state ->
            val image = assertNotNull(state.library.imageModel)
            val service = state.library.services.getValue(image.serviceId)

            assertEquals("test-key", service.key)
            assertTrue(service.requiresKey)
            assertEquals(ServiceProtocol.Images, service.protocol)
            assertEquals(url, service.endpoint)
        }
    }

    @Test
    fun invalidIllustrationImport() = withDatabase { path ->
        val output = ByteArrayOutputStream()
        val src = ChatStore(path)
        try {
            val chat = checkNotNull(src.loaded.await()).chats.first()
            src.saveArt(ArtRecord("chat:${chat.id}:art:example", "chat", chat.id.toString(), payload = """{"message":3}"""))
            assertTrue(src.exportBackup(mapOf(BackupGroup.Chats to mapOf(chat.id.toString() to chat.title)), output, false))
        } finally { src.close().join() }
        val backup = DataBackup { output.toByteArray().inputStream() }
        val target = ChatStore("$path-copy")
        val count = assertNotNull(target.loaded.await()).chats.size
        try {
            assertNull(backup.restore(target, backup.options))
            assertTrue(target.loadArt().isEmpty())
        } finally { target.close().join() }
        reopen("$path-copy") { assertEquals(count, it.chats.size) }
    }

    @Test
    fun incompleteReferencesAndBrokenRulesRollBack() = withDatabase { path ->
        val store = ChatStore(path)
        try {
            val role = assertNotNull(store.loaded.await()).library.roles.first()
            val refs = ArtRecord("role:${role.id}:refs", "role", role.id, payload = "1:true")
            val groups = ArtRecord("groups", "groups", "", payload = """[{"count":1}]""")
            for ((row, selection) in listOf(
                refs to mapOf(BackupGroup.Characters to mapOf(role.id to role.title)),
                groups to mapOf(BackupGroup.Plugins to mapOf(ArtPluginId to "插图"))
            )) {
                store.saveArt(row)
                val output = ByteArrayOutputStream()
                assertTrue(store.exportBackup(selection, output, false))
                store.removeArt(row.id)
                val backup = DataBackup { output.toByteArray().inputStream() }
                assertNull(backup.restore(store, backup.options))
                assertTrue(store.loadArt().isEmpty())
            }
        } finally { store.close().join() }
    }

    @Test
    fun replaceRoleWithoutReferences() = withDatabase { path ->
        val store = ChatStore(path)
        try {
            val output = ByteArrayOutputStream()
            val role = checkNotNull(store.loaded.await()).library.roles.first()
            val choices = mapOf(BackupGroup.Characters to mapOf(role.id to role.title))
            assertTrue(store.exportBackup(choices, output, false))
            val art = Artwork(store)
            art.setRefs(role.id, ArtReferences(listOf(LibraryImage.Bytes(byteArrayOf(1)))))
            val backup = DataBackup { output.toByteArray().inputStream() }
            assertNotNull(backup.restore(store, backup.options))
            art.restore()

            assertTrue(art.refs(role.id).pictures.isEmpty())
        } finally { store.close().join() }
    }

    @Test
    fun storageCountsSharedPicturesOnceAndReindexesReferences() = withDatabase { path ->
        reopen(path) { state ->
            val chat = state.current
            val art = state.art
            val role = chat.role.id
            val images = listOf(1, 2, 3).map { LibraryImage.Bytes(ByteArray(it)) }
            art.setRefs(role, ArtReferences(images, true))
            val middle = art.refs(role).pictures[1] as LibraryImage.Stored
            art.setWall(chat, Wallpaper(middle))
            val item = art.update(Illustration(chat.id, 2, 0, "场景"), ByteArray(4))
            art.setWall(chat, Wallpaper(art.image(item.image)), true)
            assertEquals(10L, assertNotNull(state.storageUsage()).artwork.values.sum())
            assertTrue(state.removeArtImages(setOf(middle.id, item.image)))
            assertNull(art.wallpaper(chat))
            assertNull(art.wallpaper(chat, true))
            assertTrue(art.list(chat.id, 2).isEmpty())
            assertEquals(listOf(1, 3), art.refs(role).pictures.map { it.read()?.size })
        }
        reopen(path) { state ->
            val refs = state.art.refs(state.current.role.id)
            assertTrue(refs.fallback)
            assertEquals(listOf(1, 3), refs.pictures.map { it.read()?.size })
            assertEquals(4L, assertNotNull(state.storageUsage()).artwork.values.sum())
            assertNull(state.art.wallpaper(state.current))
            assertTrue(state.art.list(state.current.id, 2).isEmpty())
        }
    }

    @Test
    fun liveIllustrationsFollowTheDrawingQueue() = runBlocking {
        val state = sampleState()
        state.addImageModel()
        var live: LiveGeneration? = null
        val results = mutableListOf<Boolean>()
        var started = 0
        state.beginLiveGeneration = { generation ->
            assertNull(live)
            assertNull(generation.characters)
            assertEquals(state.current.id, generation.chatId)
            live = generation
            started++
            { completed ->
                results.add(completed)
                live = null
            }
        }
        val tasks = ImageTasks(state, this, ChatCompletions, {}, ImageClient { _, _, _ ->
            if (started == 1) awaitCancellation()
            byteArrayOf(1)
        })
        val item = Illustration(state.current.id, 2, 0, "风景")
        tasks.submit(item, emptyList(), count = 2)
        withTimeout(5000) {
            while (live == null) yield()
            assertNotNull(live).stop()
            while (tasks.busy) yield()
        }
        assertEquals(2, started)
        assertEquals(listOf(false, true), results)
        assertNull(live)
        assertTrue(state.art.list(item.chat, item.message).single().image.isNotEmpty())
    }

    @Test
    fun retryKeepsBaseAndReferencesAndRequiresMissingInputsAfterRestart() = runBlocking {
        val state = sampleState()
        state.addImageModel()
        val base = LibraryImage.Bytes(byteArrayOf(1))
        val ref = LibraryImage.Bytes(byteArrayOf(2))
        val role = state.current.role.copy(avatar = base)
        val refs = ArtReferences(listOf(ref))
        assertEquals(listOf<LibraryImage>(base, ref), refs.available(role))
        assertEquals(listOf<LibraryImage>(ref), refs.selected(role))
        val calls = mutableListOf<List<Int>>()
        val tasks = ImageTasks(state, this, ChatCompletions, {}, ImageClient { endpoint, _, images ->
            assertEquals(ImageRatio.Landscape, endpoint.ratio)
            calls.add(images.map { it.single().toInt() })
            if (calls.size == 1) error("网络错误")
            byteArrayOf(3)
        })
        val item = Illustration(1, 2, 0, "风景", ratio = ImageRatio.Landscape)
        assertFailsWith<IllegalArgumentException> { tasks.submit(item, emptyList(), count = MaxImageBatch + 1) }
        tasks.submit(item, refs.pictures, base)
        withTimeout(5000) { while (tasks.busy) yield() }
        val failed = state.art.list(1, 2).single()
        assertEquals("网络错误", failed.error)
        assertSame(base, failed.base)
        assertEquals(refs.pictures, failed.references)
        val restored = Illustration.read(failed.record())
        assertEquals(item.ratio, restored.ratio)
        assertTrue(restored.missingInputs(null, refs.pictures))
        assertTrue(restored.missingInputs(base, emptyList()))
        assertFalse(restored.missingInputs(base, refs.pictures))
        tasks.submit(failed, failed.references, failed.base)
        withTimeout(5000) { while (tasks.busy) yield() }
        assertEquals(listOf(listOf(1, 2), listOf(1, 2)), calls)
        val saved = state.art.list(1, 2).single()
        assertTrue(saved.image.isNotEmpty() && saved.inputs.isEmpty())
    }

    @Test
    fun switchingStyleOnRetryDropsOnlyTheOldSamples() = runBlocking {
        val state = sampleState()
        state.addImageModel()
        val base = LibraryImage.Bytes(byteArrayOf(1))
        val ref = LibraryImage.Bytes(byteArrayOf(2))
        val sample = LibraryImage.Bytes(byteArrayOf(3))
        val calls = mutableListOf<List<Int>>()
        val tasks = ImageTasks(state, this, ChatCompletions, {}, ImageClient { _, _, images ->
            calls.add(images.map { it.single().toInt() })
            if (calls.size == 1) error("请求失败")
            byteArrayOf(4)
        })
        tasks.submit(Illustration(1, 2, 0, "海边", style = "水彩", styleInputs = listOf(sample)), listOf(ref), base)
        withTimeout(5000) { while (tasks.busy) yield() }
        val failed = state.art.list(1, 2).single()
        assertEquals(listOf<LibraryImage>(sample), failed.styleInputs)
        assertEquals(3, Illustration.read(failed.record()).inputCount)
        tasks.submit(failed.copy(style = "油画", styleInputs = emptyList()), failed.references, failed.base)
        withTimeout(5000) { while (tasks.busy) yield() }
        assertEquals(listOf(listOf(1, 2, 3), listOf(1, 2)), calls)
        assertTrue(state.art.list(1, 2).single().image.isNotEmpty())
    }

    @Test
    fun pendingAvatarCannotReadAReplacement() = runBlocking {
        val state = sampleState()
        state.addImageModel()
        val role = state.library.roles.first()
        val reading = CompletableDeferred<Unit>()
        val changed = CompletableDeferred<Unit>()
        val portrait = LibraryImage.Stored(role.id) {
            reading.complete(Unit)
            changed.await()
            byteArrayOf(2)
        }
        state.library.saveRole(role.copy(avatar = portrait))
        val tasks = ImageTasks(state, this, ChatCompletions, {}, ImageClient { _, _, _ -> fail("不应上传替换后的头像") })
        tasks.submit(Illustration(1, 2, 0, "头像"), listOf(portrait))
        withTimeout(5000) { reading.await() }
        state.library.saveRole(role.copy(avatar = LibraryImage.Bytes(byteArrayOf(2))))
        changed.complete(Unit)
        withTimeout(5000) { while (tasks.busy) yield() }
        assertTrue(state.art.list(1, 2).single().error.contains("角色图片已更改"))
    }

    @Test
    fun pluginRetryPreservesSourceImage() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.open(state.chats.first { it.title == "东岸来信" })
                val chat = state.current
                val script = """host.onReplyCompleted(({referenceIds}) => {
                    if (referenceIds.length) host.generateImage({prompt:"海", sourceImageId:referenceIds[0]})
                })"""
                val plugin = state.plugins.installAndEnable(imagePlugin(script))
                state.plugins.setOverride(plugin, chat, true)
                state.addImageModel()
                state.art.setRefs(chat.role.id, ArtReferences(listOf(LibraryImage.Bytes(byteArrayOf(1)))))
                val tasks = ImageTasks(state, this, ChatCompletions, {}, ImageClient { _, _, _ -> error("网络错误") })
                val msg = chat.messages.last()
                tasks.completed(chat, chat.active, msg, null)
                withTimeout(5000) { while (tasks.busy) delay(10) }
                val failed = state.art.list(chat.id, msg.id).single()
                assertEquals("网络错误", failed.error)
                assertContentEquals(byteArrayOf(1), failed.base?.read())
                assertTrue(failed.references.isEmpty())
            }
        }
    }

    @Test
    fun automaticGroupsShareTheReplyLimit() = withDatabase { path ->
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                state.open(state.chats.first { it.title == "东岸来信" })
                val chat = state.current
                val plugin = state.plugins.enableBuiltIn("illustration")
                state.plugins.setOverride(plugin, chat, true)
                state.addImageModel()
                state.art.setRules(List(3) { ArtGroup("组$it", count = MaxImageBatch, tag = true) })
                val msg = chat.messages.last().copy(text = "<image>海</image>".repeat(MaxImageBatch))
                val text = ChatModel("txt", "text", "text", 8192, 512)
                state.configureModel(text.item(""), ChatService("text", "text", "http://localhost", ""), text)
                val scenes = List(MaxImageBatch) { "海边远景$it" }
                val client = object : ChatClient by ChatCompletions {
                    override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
                        retries: Int, onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?,
                        onReasoning: ((String) -> Unit)?): Int? {
                        assertEquals(msg.text, parts[parts.lastIndex - 1].text)
                        onText(kotlinx.serialization.json.Json.encodeToString(scenes))
                        return null
                    }
                }
                val tasks = ImageTasks(state, this, client, {}, ImageClient { _, prompt, _ ->
                    assertTrue(prompt in scenes)
                    byteArrayOf(1)
                })
                tasks.completed(chat, chat.active, msg, null)
                withTimeout(5000) { while (tasks.busy) delay(10) }
                assertEquals(scenes + scenes, state.art.list(chat.id, msg.id).map { it.prompt })
                assertTrue(tasks.errors.values.single().contains("每次回复最多"))
            }
        }
    }

    private fun imagePlugin(script: String) = PluginPackage("""{"id":"art","entry":"main.js","sdk":1,"version":"1","name":"海",
        "declarations":[{"name":"reply.completed","purpose":"reply"},{"name":"image.generate","purpose":"art"}]}""", script)

    @Test
    fun pluginCannotQueueAnOversizeBatch() = runBlocking {
        val script = """host.onReplyCompleted(() => {
            for (let i = 0; i <= $MaxImageBatch; i++) host.generateImage({prompt:"海"})
        })"""
        val plugin = imagePlugin(script)
        assertFails { plugin.replyImages(1, "", 1, emptyList(), emptyList()) }
        Unit
    }

    @Test
    fun changesDuringPlanning() = withDatabase { path ->
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val client = object : ChatClient by ChatCompletions {
            override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>,
                retries: Int, onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?,
                onReasoning: ((String) -> Unit)?): Int? {
                started.complete(Unit)
                resume.await()
                onText("""["scene"]""")
                return null
            }
        }
        withContext(Dispatchers.Main.immediate) {
            reopen(path, client) { state ->
                state.open(state.chats.first { it.title == "东岸来信" })
                val chat = state.current
                val plugin = state.plugins.enableBuiltIn("illustration")
                state.plugins.setOverride(plugin, chat, true)
                val text = ChatModel("txt", "text", "text", 8192, 512)
                state.configureModel(text.item(""), ChatService("text", "text", "http://localhost", ""), text)
                for (id in listOf("A", "B")) {
                    val img = text.copy(id = id, serviceId = id, modelId = id,
                        modalities = Modalities(setOf(Modality.Text, Modality.Image), setOf(Modality.Image)))
                    state.configureModel(img.item(""), ChatService(id, id, "https://$id.example/v1", ""), img)
                }
                state.art.setRefs(chat.role.id, ArtReferences(listOf(LibraryImage.Bytes(byteArrayOf(1)))))
                state.art.setRules(listOf(ArtGroup("A", interval = 1)))
                assertEquals("A", state.library.imageModel?.id)
                val tasks = ImageTasks(state, this, client, {}, ImageClient { endpoint, _, refs ->
                    calls.add(endpoint.service.id + "-" + refs.size)
                    byteArrayOf(2)
                })
                val image = assertNotNull(state.library.imageModel)
                state.selectImageModel("B")
                state.library.configs["B"] = image.copy(id = "B", serviceId = "B",
                    modalities = Modalities(output = setOf(Modality.Image)))
                tasks.completed(chat, chat.active, chat.messages.last(), null)
                withTimeout(5000) { while (tasks.busy && !started.isCompleted) delay(10) }
                assertFalse(started.isCompleted)
                assertTrue(tasks.errors.values.single().contains("不支持图片输入"))
                state.selectImageModel("A")
                tasks.completed(chat, chat.active, chat.messages.last(), null)
                withTimeout(8000) { started.await() }
                state.selectImageModel("B")
                resume.complete(Unit)
                withTimeout(8000) { while (tasks.busy) delay(10) }

                assertTrue(calls.isEmpty())
                assertTrue(tasks.errors.values.single().contains("生图配置已更改"))
            }
        }
    }
}
