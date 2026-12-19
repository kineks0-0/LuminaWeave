package io.github.kineks0_0.luminaweave.ui.library

import io.github.kineks0_0.luminaweave.app.Lan
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.sampleState
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.ui.components.LocalLibraryImages
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class BookCoverTest {
    @Test
    fun bookUsesOnlyItsFirstLinkedRoleWhenCoverIsMissing() = runBlocking {
        val state = sampleState()
        state.bookSearch = "港城"
        val book = state.library.book(state.matchingBooks.single().item)
        val avatar = LibraryImage.Bytes(ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", this)
        }.toByteArray())
        assertNotNull(state.images.load(avatar))

        fun render(vararg roles: Role, cover: LibraryImage? = null, expectInitial: Boolean = false): ByteArray {
            state.library.books.clear()
            for (role in roles) state.library.books.add(role to book.id)
            state.library.worldBooks[book.id] = book.copy(cover = cover)
            return ImageComposeScene(360, 240) {
                CompositionLocalProvider(LocalLibraryImages provides state.images) {
                    Column { BookShelf(state.matchingBooks, "", {}, {}) {} }
                }
            }.use { scene ->
                scene.render(0L).use { image ->
                    val nodes = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
                    val initial = nodes.any { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "港" }
                    assertEquals(expectInitial, initial)
                    image.encodeToData()!!.use { it.bytes }
                }
            }
        }
        render(expectInitial = true)
        render(Role("blank", "无图"), Role.Lan.copy(avatar = avatar), expectInitial = true)
        val custom = render(Role.Lan, cover = avatar)
        assertContentEquals(custom, render(Role.Lan.copy(avatar = avatar)))
        assertFalse(custom.contentEquals(render(Role.Lan, expectInitial = true)))
    }
}
