package io.github.kineks0_0.luminaweave.data.local.exchange

import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class CharacterExportTest {
    @Test
    fun editedCardUsesOnlyTheSelectedBook() = runBlocking {
        val original = """{"spec":"chara_card_v3","data":{"name":"小夜","description":"旧简介",
            "extensions":{"custom":42,"regex_scripts":[{"id":"r","findRegex":"a","replaceString":"b"}]},
            "character_book":{"name":"原书","entries":[{"keys":["门"],"content":"旧条目"}]}}}"""
        val source = readCharacterCard(original.encodeToByteArray()).role
        val role = source.copy(title = "小夜改", bio = "新简介", openings = listOf("早安", "晚安"), defaultOpening = 1)
        val card = CharacterExport(role)
        val json = readCharacterCard(card.json())
        assertEquals("原书", json.book?.title)
        assertEquals("小夜改", json.role.title)
        assertEquals("新简介", json.role.bio)
        assertEquals(listOf("晚安", "早安"), json.role.openings)
        assertEquals(role.scripts, json.role.scripts)
        assertContains(json.role.originalJson!!, """"custom":42""")
        val png = card.png()
        assertNotNull(ImageIO.read(png.inputStream()))
        val restored = readCharacterCard(png)
        assertEquals(json.role.originalJson, restored.role.originalJson)
        val next = CharacterExport(restored.role.copy(title = "再编辑"))
        val book = importBook("""{"name":"关联书","entries":[{"key":["路"],"content":"新条目"}]}""")
        val replaced = readCharacterCard(next.png(book.cardBook()))
        assertEquals("再编辑", replaced.role.title)
        assertEquals("关联书", replaced.book?.title)
        assertEquals("新条目", replaced.book?.entries?.single()?.text)
        assertFalse(replaced.role.originalJson!!.contains("旧条目"))
        assertNull(readCharacterCard(next.png(null)).book)
        assertNull(readCharacterCard(next.json(null)).book)
    }

    @Test
    fun jpegAvatarBecomesAReadablePngCard() = runBlocking {
        val image = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(64, 80, BufferedImage.TYPE_INT_RGB), "jpeg", image)
        val role = Role("test", "渡船", avatar = LibraryImage.Bytes(image.toByteArray()))
        val png = CharacterExport(role).png()
        val picture = ImageIO.read(png.inputStream())
        assertEquals(64, picture.width)
        assertEquals(80, picture.height)
        assertEquals(role.title, readCharacterCard(png).role.title)
    }
}
