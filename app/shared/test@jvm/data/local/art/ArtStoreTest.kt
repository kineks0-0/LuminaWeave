package io.github.kineks0_0.luminaweave.data.local.art

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.data.local.backup.exportBackup
import io.github.kineks0_0.luminaweave.data.local.conversation.deleteSelection
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.platform.encodeServiceKey
import kotlin.io.encoding.Base64
import java.io.ByteArrayOutputStream
import kotlin.test.*

class ArtStoreTest {
    private val image = byteArrayOf(3, 2, 1)
    private val service = ArtRecord("service", "service", "", payload = """{"model":"paint","url":"https://example.com/v1"}""")

    private fun ChatStore.saveArtKey(key: String) = writer.enqueue {
        val url = art().record("service").serviceUrl()
        art().put(ArtRecord("key", "key", url, payload = Base64.encode(encodeServiceKey(url, key))))
    }

    @Test
    fun upgradeKeepsSharedImagesUntilLastReferenceIsRemoved() = withDatabase { path ->
        BundledSQLiteDriver().open(path).use { db ->
            db.execSQL("DROP TABLE art_record")
            db.execSQL("DROP TABLE art_image")
            db.execSQL("PRAGMA user_version=20")
        }
        val store = ChatStore(path)
        try {
            val chat = checkNotNull(store.loaded.await()).chats.first()
            val background = ArtRecord("chat:${chat.id}:background", "chat", chat.id.toString(), "shared")
            val role = ArtRecord("role:${chat.role.id}:reference", "role", chat.role.id, "shared")
            store.saveArt(background, image)
            store.saveArt(role)
            store.saveArt(service)
            store.saveArtKey("private")
        } finally {
            store.close().join()
        }
        val reopened = ChatStore(path)
        try {
            val data = reopened.loadArt()
            val library = checkNotNull(reopened.loaded.await()).library
            val model = assertNotNull(library.imageModel)
            assertEquals("paint", model.modelId)
            assertTrue(model.modalities.edit)
            assertFalse(model.modalities.chat)
            assertEquals("private", library.services.getValue(model.serviceId).key)
            assertEquals(2, data.size)
            val chat = data.single { it.kind == "chat" }
            assertTrue(reopened.deleteSelection(listOf(chat.owner.toInt()), emptyList(), null, false))
            assertContentEquals(image, reopened.readArtImage("shared"))
            val role = data.single { it.kind == "role" }
            reopened.saveArt(role.copy(image = "new"), image)
            assertEquals(listOf(role.copy(image = "new")), reopened.loadArt())
            assertNull(reopened.readArtImage("shared"))
            assertContentEquals(image, reopened.readArtImage("new"))
            reopened.removeArt(role.id)
            assertNull(reopened.readArtImage("new"))
            assertTrue(reopened.loadArt().isEmpty())
        } finally {
            reopened.close().join()
        }
    }

    @Test
    fun replacingReferencesKeepsMovedImagesAndDeletesUnusedOnes() = withDatabase { path ->
        val store = ChatStore(path)
        try {
            val rows = listOf("a", "b", "c").mapIndexed { index, id ->
                ArtRecord("role:Lan:ref:$index", "role", "Lan", id)
            }
            store.replaceArtRefs(rows, rows.associate { it.image to image }, emptyList())
            val next = listOf(rows[0].copy(image = "d"), rows[1].copy(image = "a"))
            store.replaceArtRefs(next, mapOf("d" to byteArrayOf(4)), listOf(rows[2].id))
            assertEquals(next, store.loadArt())
            assertContentEquals(image, store.readArtImage("a"))
            assertContentEquals(byteArrayOf(4), store.readArtImage("d"))
            assertNull(store.readArtImage("b"))
            assertNull(store.readArtImage("c"))
        } finally {
            store.close().join()
        }
    }

    @Test
    fun restoreRemapsChatAndImagesAndKeepsKeysLocal() = withDatabase { path ->
        val store = ChatStore(path)
        try {
            val chat = checkNotNull(store.loaded.await()).chats.first()
            val id = chat.id.toString()
            store.saveArt(ArtRecord("chat:$id:background", "chat", id, "shared"), image)
            store.saveArt(ArtRecord("chat:$id:illustration:5", "chat", id, "shared"))
            store.saveArt(service)
            store.saveArtKey("private")
            val output = ByteArrayOutputStream()
            val selection = mapOf(BackupGroup.Chats to mapOf(id to chat.title),
                BackupGroup.Preferences to mapOf("art" to "图像生成"))
            assertTrue(store.exportBackup(selection, output, includeKeys = true))
            val backup = DataBackup { output.toByteArray().inputStream() }
            store.saveArt(service.copy(payload = """{"url":"https://other.example.com"}"""))
            store.saveArtKey("other")
            val library = assertNotNull(backup.restore(store, backup.options)).second.library
            val model = assertNotNull(library.imageModel)
            assertEquals("", library.services.getValue(model.serviceId).key)
            val data = store.loadArt()
            assertFalse(service in data)
            val imported = data.filter { it.kind == "chat" && it.owner != id }
            assertEquals(2, imported.size)
            assertTrue(imported.all { it.id.startsWith("chat:${it.owner}:") })
            val restored = imported.map { it.image }.distinct().single()
            assertNotEquals("shared", restored)
            assertContentEquals(image, store.readArtImage(restored))
        } finally {
            store.close().join()
        }
    }
}
