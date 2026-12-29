package io.github.kineks0_0.luminaweave.app.art

import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.data.local.art.removeOwner
import io.github.kineks0_0.luminaweave.data.local.backup.*
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.domain.character.ArtReferences
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.plugin.ArtPluginId
import java.io.ByteArrayOutputStream
import java.util.zip.*
import kotlin.test.*

class ArtStyleTest {
    @Test
    fun presetsShareStoredPicturesAndKeepTextIndependent() = withDatabase { path ->
        val preset = StylePreset("山景", "青绿山水")
        reopen(path) { state ->
            val art = state.art
            val role = state.current.role.id
            art.rememberStyle(role, ArtUse.Background, preset.text)
            art.rememberStyle(role, ArtUse.Avatar, "水墨")
            art.rememberStyle(role, ArtUse.Avatar, "")
            art.setRules(listOf(ArtGroup(style = preset.text)))
            art.setRefs(role, ArtReferences(listOf(LibraryImage.Bytes(byteArrayOf(3)))))
            val ref = art.refs(role).pictures.single()
            val avatar = LibraryImage.Stored(role) { byteArrayOf(1, 2) }
            art.saveStyle(preset, listOf(avatar, ref))
            art.renameStyle(preset, "山水")
            assertEquals(3L, assertNotNull(state.storageUsage()).artwork.values.sum())
        }
        reopen(path) { state ->
            val art = state.art
            val role = state.current.role.id
            assertEquals("山水", art.styles.single().name)
            assertEquals("", art.lastStyle(role, ArtUse.Avatar))
            assertEquals("", art.lastStyle(role, ArtUse.Illustration))
            assertEquals("", art.lastStyle("other", ArtUse.Background))
            val pictures = art.stylePictures(preset.id)
            assertContentEquals(byteArrayOf(1, 2), pictures.first().read())
            assertSame(art.refs(role).pictures.single(), pictures.last())
            assertTrue(state.removeArtImages(setOf((pictures.first() as LibraryImage.Stored).id)))
            assertEquals(listOf(pictures.last()), art.stylePictures(preset.id))
            assertEquals(preset.text, art.styles.single().text)
            art.saveStyle(preset.copy(text = "重彩"), art.stylePictures(preset.id))
            val second = StylePreset("湖景", "浅蓝")
            art.saveStyle(second, art.stylePictures(preset.id))
            art.setRefs(role, ArtReferences())
            art.deleteStyle(preset.id)
            assertEquals(listOf(second), art.styles)
            assertEquals(preset.text, art.lastStyle(role, ArtUse.Background))
            assertEquals(preset.text, art.groups.single().style)
            assertContentEquals(byteArrayOf(3), art.stylePictures(second.id).single().read())
            assertEquals(1L, assertNotNull(state.storageUsage()).artwork.values.sum())
            art.deleteStyle(second.id)
            assertTrue(assertNotNull(state.storageUsage()).artwork.isEmpty())
        }
    }

    @Test
    fun roleAndPluginRestoreIndependentlyAndTogether() = withDatabase { path ->
        val store = ChatStore(path)
        try {
            val role = assertNotNull(store.loaded.await()).library.roles.first()
            val art = Artwork(store)
            val preset = StylePreset("海", "蓝调")
            art.rememberStyle(role.id, ArtUse.Illustration, preset.text)
            art.setRefs(role.id, ArtReferences(listOf(LibraryImage.Bytes(byteArrayOf(7)))))
            val ref = art.refs(role.id).pictures.single() as LibraryImage.Stored
            art.saveStyle(preset, listOf(ref))
            val selected = mapOf(BackupGroup.Characters to mapOf(role.id to role.title),
                BackupGroup.Plugins to mapOf(ArtPluginId to "插图"))
            suspend fun archive(selection: BackupSelection): DataBackup {
                val out = ByteArrayOutputStream()
                assertTrue(store.exportBackup(selection, out, false))
                return DataBackup { out.toByteArray().inputStream() }
            }
            val plugins = archive(selected.filterKeys { it == BackupGroup.Plugins })
            val characters = archive(selected.filterKeys { it == BackupGroup.Characters })
            val backup = archive(selected)
            art.rememberStyle(role.id, ArtUse.Illustration, "粉彩")
            art.deleteStyle(preset.id)
            assertNotNull(plugins.restore(store, plugins.options))
            art.restore()
            assertEquals("粉彩", art.lastStyle(role.id, ArtUse.Illustration))
            assertEquals(preset, art.styles.single())
            val restored = art.stylePictures(preset.id).single() as LibraryImage.Stored
            assertNotEquals(ref.id, restored.id)
            assertContentEquals(byteArrayOf(7), restored.read())
            art.renameStyle(preset, "星空")
            assertNotNull(characters.restore(store, characters.options))
            art.restore()
            assertEquals("星空", art.styles.single().name)
            assertEquals(preset.text, art.lastStyle(role.id, ArtUse.Illustration))
            assertNotNull(backup.restore(store, backup.options))
            art.restore()
            assertEquals(preset, art.styles.single())
            assertSame(art.refs(role.id).pictures.single(), art.stylePictures(preset.id).single())
            assertTrue(store.writer.commit { art().removeOwner("role", role.id) })
            art.restore()
            assertEquals("", art.lastStyle(role.id, ArtUse.Illustration))
            assertContentEquals(byteArrayOf(7), art.stylePictures(preset.id).single().read())
        } finally { store.close().join() }
    }

    @Test
    fun onlyExplicitlyEmptyLibraryClearsPresets() = withDatabase { path ->
        val store = ChatStore(path)
        try {
            assertNotNull(store.loaded.await())
            val out = ByteArrayOutputStream()
            assertTrue(store.exportBackup(mapOf(BackupGroup.Plugins to mapOf(ArtPluginId to "插图")), out, false))
            val legacy = ByteArrayOutputStream()
            ZipInputStream(out.toByteArray().inputStream()).use { input ->
                ZipOutputStream(legacy).use { output ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        output.putNextEntry(ZipEntry(entry.name))
                        if (entry.name != "art/records") input.copyTo(output)
                    }
                }
            }
            val art = Artwork(store)
            val preset = StylePreset("山", "版画")
            art.saveStyle(preset, emptyList())
            for (data in listOf(legacy, out)) {
                val backup = DataBackup { data.toByteArray().inputStream() }
                assertNotNull(backup.restore(store, backup.options))
                art.restore()
                assertEquals(if (data == legacy) listOf(preset) else emptyList(), art.styles)
            }
        } finally { store.close().join() }
    }
}
