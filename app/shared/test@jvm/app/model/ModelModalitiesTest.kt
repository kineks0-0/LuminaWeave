package io.github.kineks0_0.luminaweave.app.model

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.remote.ModelCatalog
import io.github.kineks0_0.luminaweave.data.remote.compactCatalog
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.llm.Modality.*
import io.github.kineks0_0.luminaweave.ui.settings.model.save
import java.io.ByteArrayOutputStream
import kotlin.test.*
import kotlinx.serialization.json.*

class ModelModalitiesTest {
    private val service = ChatService("service", "本地", "http://localhost/v1", "test", protocol = ServiceProtocol.Responses)
    private val text = ChatModel("text", service.id, "text", 8192, 512)
    private val draw = text.copy(id = "paint", modelId = "paint", modalities = Modalities(output = setOf(Image)))
    private val edit = draw.copy(id = "edit", modelId = "edit", modalities = Modalities(setOf(Text, Image), setOf(Image)))
    private val speech = text.copy(id = "speech", modelId = "speech", modalities = Modalities(output = setOf(Audio)))

    @Test
    fun dedicatedImageServicePersistsAndDoesNotReplaceChat() = withDatabase { path ->
        val images = ChatService("art", "OpenAI Images", "http://localhost/v1", "key", protocol = ServiceProtocol.Images)
        val options = ModelOptions(null, mapOf("text" to ListedModel("text")), mapOf(
            "text" to ListedModel("text"), "voice" to ListedModel("voice", output = setOf(Audio)),
            "paint" to ListedModel("paint", input = setOf(Text), output = setOf(Image)),
            "mixed" to ListedModel("mixed", output = setOf(Text, Image)), "custom" to ListedModel("custom")
        ), imagesOnly = true)
        assertEquals(listOf("paint", "mixed"), options.available.toList())
        val batch = ModelBatch(images.id)
        batch.applySelection(options.available + "custom", emptySet(), options)
        assertEquals(draw.modalities, options.details("custom", draw.modalities).modalities)
        assertEquals(draw.modalities, options.details("paint", edit.modalities).modalities)
        assertNull(batch.chatChoice)
        assertTrue(batch.rows.all { it.model.modalities.draw })
        assertFalse(batch.rows.first().model.modalities.edit)
        assertTrue(batch.rows.last().model.modalities.edit)
        reopen(path) { state ->
            state.configureModel(text.item(""), service, text)
            batch.save(state, images)
        }
        reopen(path) { state ->
            val library = state.library
            assertEquals(text, state.current.memory.chatModel)
            assertEquals(text.id, library.defaultModel)
            assertEquals("paint", library.imageModel?.modelId)
            assertEquals(ServiceProtocol.Images, library.services.getValue(images.id).protocol)
            assertEquals("http://localhost/v1/images", library.services.getValue(images.id).endpoint)
        }
    }

    @Test
    fun editOnlyModelRequiresAnImageAfterRestart() = withDatabase { path ->
        val imageService = ChatService("art", "Images", service.url, "key", protocol = ServiceProtocol.Images)
        val model = edit.copy(serviceId = imageService.id, modalities = Modalities(setOf(Image), setOf(Image)))
        reopen(path) { state ->
            state.configureModel(model.item(""), imageService, model)
            state.selectImageModel(model.id)
        }
        reopen(path) { state ->
            val saved = assertNotNull(state.library.imageModel)
            assertTrue(saved.modalities.edit)
            assertFalse(saved.modalities.draw)
            val options = ModelOptions(null, emptyMap(), emptyMap(), imagesOnly = true)
            assertEquals(saved.modalities, options.details(saved.modelId, saved.modalities).modalities)
            val error = assertFailsWith<IllegalStateException> { state.imageTasks.generate("修改", emptyList()) }
            assertContains(error.message.orEmpty(), "仅支持编辑")
        }
    }

    @Test
    fun catalogKeepsNonTextModelsAndProviderOverridesEachDirection() {
        val data = compactCatalog("""{"provider":{"api":"https://example.com/v1","models":{
            "art":{"modalities":{"input":["text","image"],"output":["image"]}},
            "voice":{"limit":{"context":0},"modalities":{"input":["audio"],"output":["text"]}},
            "multi":{"modalities":{"input":["text","audio"],"output":["text","image","audio"]}}
        }}}""".byteInputStream())
        val catalog = ModelCatalog(data).models("https://example.com")
        assertTrue(catalog.getValue("art").modalities.edit)
        assertFalse(catalog.getValue("voice").modalities.chat)
        val multi = catalog.getValue("multi").modalities
        assertTrue(multi.chat && multi.draw && !multi.edit)
        assertEquals(multi, Modalities.decode(multi.encode()))
        val source = ModelOptions(null, catalog, mapOf("art" to ListedModel("art", input = setOf(Text))))
        assertEquals(draw.modalities, source.details("art").modalities)
        assertEquals(Modalities(), source.details("unknown").modalities)
    }

    @Test
    fun returningFromModelEditorKeepsCompatibleAssignmentsAcrossRestarts() = withDatabase { path ->
        val mixed = text.copy(modalities = Modalities(output = setOf(Text, Image)))
        val other = text.copy(id = "other", modelId = "other")
        val changed = mixed.copy(maxOutput = 2048)
        reopen(path) { state ->
            state.configureModel(other.item(""), service, other)
            state.configureModel(mixed.item(""), service, mixed)
            state.selectSummaryModel(mixed.id)
            state.selectImageModel(mixed.id)
            val before = state.library.models.toMap()
            assertEquals(other.id, state.library.defaultModel)
            assertTrue(state.editModel(ModelDraft(changed, "通用")))
            assertEquals(before, state.library.models)
        }
        reopen(path) { state ->
            assertEquals("通用", state.library.name(mixed.id))
            assertEquals(changed, state.library.configs[mixed.id])
            val imageOnly = changed.copy(modalities = draw.modalities)
            val affected = state.library.affectedUses(imageOnly)
            assertTrue(SummaryModel in affected)
            assertFalse(ImageModel in affected)
            assertTrue(state.editModel(ModelDraft(imageOnly, "生图")))
        }
        reopen(path) { state ->
            assertNull(state.library.summaryModel)
            assertEquals(mixed.id, state.library.imageModel?.id)
            assertEquals(other.id, state.library.defaultModel)
        }
    }

    @Test
    fun mixedBatchAndEditsKeepOnlyCompatibleUsesAcrossRestarts() = withDatabase { path ->
        val batch = ModelBatch(service.id)
        val options = ModelOptions(null, emptyMap(), listOf(draw, text, speech).associate { model ->
            model.id to ListedModel(model.id, input = model.modalities.input, output = model.modalities.output)
        })
        batch.applySelection(listOf("paint", "text", "speech"), emptySet(), options)
        val (picture, chat, audio) = batch.rows.map { it.model }
        reopen(path) { state ->
            batch.save(state, service)
            assertEquals(chat.id, state.library.defaultModel)
            assertEquals(chat.id, state.current.memory.chatModel?.id)
            assertEquals(picture.id, state.library.imageModel?.id)
            state.selectSummaryModel(audio.id)
            assertNull(state.library.summaryModel)
            state.selectSummaryModel(chat.id)
            state.selectImageModel(chat.id)
            state.configureModel(audio.item(""), service, audio)
            assertEquals(picture.id, state.library.imageModel?.id)
            assertFailsWith<IllegalStateException> {
                state.imageTasks.generate("修改", listOf(LibraryImage.Bytes(byteArrayOf(1))))
            }
        }
        reopen(path) { state ->
            assertEquals(chat.id, state.current.memory.chatModel?.id)
            assertEquals(picture, state.library.imageModel)
            val changed = chat.copy(modalities = speech.modalities)
            state.configureModel(changed.item(""), service, changed)
            state.configureModel(picture.item(""), service, picture.copy(modalities = speech.modalities))
        }
        reopen(path) { state ->
            assertNull(state.library.defaultModel)
            assertNull(state.library.summaryModel)
            assertNull(state.library.imageModel)
            assertNull(state.current.memory.chatModel)
        }
    }

    @Test
    fun oldImageConfigurationReusesExistingChatModelAndService() = withDatabase { path ->
        reopen(path) { it.configureModel(text.item(""), service, text) }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("ALTER TABLE model_config DROP COLUMN modalities")
            db.execSQL("PRAGMA user_version=22")
            db.execSQL("""INSERT INTO art_record VALUES ('service','service','','','{"model":"text","service":"service"}')""")
        }
        repeat(2) {
            reopen(path) { state ->
                assertEquals(1, state.library.configs.size)
                val model = assertNotNull(state.library.imageModel)
                assertTrue(model.modalities.chat && model.modalities.edit)
                assertEquals(model, state.current.memory.chatModel)
                assertEquals(ServiceProtocol.Responses, state.library.services.getValue(service.id).protocol)
            }
        }
    }

    @Test
    fun generationParametersSurviveUpgradeEditAndBackup() = withDatabase { path ->
        reopen(path) { it.configureModel(text.item(""), service, text) }
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("ALTER TABLE model_config DROP COLUMN generation")
            db.execSQL("PRAGMA user_version=28")
        }
        val model = text.copy(generation = Json.parseToJsonElement(
            """{"temperature":0,"top_p":0.95,"provider":{"order":["a"],"allow_fallbacks":false}}"""
        ).jsonObject)
        reopen(path) { state ->
            assertEquals(text, state.library.configs[text.id])
            assertTrue(state.editModel(ModelDraft(model)))
        }
        val output = ByteArrayOutputStream()
        reopen(path) { state ->
            assertEquals(model, state.library.configs[text.id])
            assertTrue(state.exportData(state.backupOptions().filterKeys { it == BackupGroup.Models }, output))
        }
        val backup = DataBackup { output.toByteArray().inputStream() }
        val restored = ChatStore("$path-copy")
        try {
            val library = assertNotNull(backup.restore(restored, backup.options)).second.library
            assertEquals(model, library.configs[text.id])
        } finally { restored.close().join() }
    }

    @Test
    fun customParametersCannotShadowBuiltInOrExistingFields() {
        val existing = setOf("top_k")
        for (key in listOf("", "top_k", "temperature", "presence_penalty", "stream", "messages", "model", "tools")) {
            assertNotNull(customParameterError(key, existing), key)
        }
        assertNull(customParameterError("min_p", existing))
        assertNull(customParameterValue("plain"))
        assertNull(customParameterValue("""{"bad":oops}"""))
        assertEquals(JsonPrimitive("40"), customParameterValue("\"40\""))
        assertEquals(JsonPrimitive(40), customParameterValue("40"))
        assertEquals(JsonNull, customParameterValue("null"))
        assertNotNull(customParameterValue("""{"order":["a"],"fallback":false}"""))
    }

    @Test
    fun modelOnlyBackupRestoresImageChoiceWithoutCredentials() = withDatabase { path ->
        val output = ByteArrayOutputStream()
        reopen(path) { state ->
            for (model in listOf(text, draw, edit, speech)) state.configureModel(model.item(""), service, model)
            state.selectImageModel(edit.id)
            val options = state.backupOptions().filterKeys { it == BackupGroup.Models }
            assertTrue(state.exportData(options, output))
        }
        val backup = DataBackup { output.toByteArray().inputStream() }
        val restored = ChatStore("$path-copy")
        try {
            val library = assertNotNull(backup.restore(restored, backup.options)).second.library
            assertEquals(edit, library.imageModel)
            assertEquals(text.id, library.defaultModel)
            assertEquals(speech, library.configs[speech.id])
            assertTrue(library.services.getValue(service.id).needsKey)
        } finally { restored.close().join() }
    }
}
