package io.github.kineks0_0.luminaweave.data.local.exchange

import io.github.kineks0_0.luminaweave.domain.character.withInventoryPath
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPlan
import io.github.kineks0_0.luminaweave.domain.prompt.PromptRole
import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import io.github.kineks0_0.luminaweave.domain.worldbook.KeyCondition
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode
import kotlin.io.encoding.Base64
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class CharacterCardsTest {
    @Test
    fun inventoryPathRoundTripsWithTheOtherCardExtensionsAndCanBeCleared() = runBlocking {
        val source = readCharacterCard("""{"spec":"chara_card_v3","data":{"name":"旅人","description":"走南闯北",
            "extensions":{"custom":42,"luminaweave_location":["主角","位置"],
            "tavern_helper":{"scripts":[{"enabled":true,"id":"note","content":"void 0"}]}}}}""".encodeToByteArray())
        val path = listOf("主角", "行囊")
        val card = CharacterExport(source.role.withInventoryPath(path))
        for (bytes in listOf(card.json(), card.png())) {
            val restored = readCharacterCard(bytes).role
            assertEquals(path, restored.inventoryPath)
            assertEquals(listOf("主角", "位置"), restored.locationPath)
            assertEquals("note", restored.tavernScripts.single().id)
            val cleared = readCharacterCard(CharacterExport(restored.withInventoryPath(emptyList())).json()).role
            assertTrue(cleared.inventoryPath.isEmpty())
            assertContains(cleared.originalJson!!, """"custom":42""")
            assertEquals(restored.locationPath, cleared.locationPath)
        }
    }

    @Test
    fun unsupportedSwitchesSurviveEditingAndExport() {
        val book = importBook("""{"entries":[
            {"constant":true,"content":"@@is_greeting 0\n北","enabled":true},
            {"constant":true,"content":"@@is_greeting 1\n南","disable":true}
        ]}""")
        val saved = book.entries.map { it.copy(enabled = false) }
        assertEquals(book.entries, book.restoreLockedEntries(saved))
        val entries = importBook(book.exportJson()).entries
        assertEquals(listOf(true, false), entries.map { it.enabled })
        assertTrue(entries.all { it.unsupported?.contains("@@is_greeting") == true })
    }

    @Test
    fun editedDirectiveKeepsItsLockAndOriginalExtensions() {
        val book = importBook("""{"entries":[{"name":"旧名","content":"@@is_greeting 0\n@@custom 2\n旧文",
            "key":["港"],"insertion_order":9,"extensions":{"position":0,"depth":1,"role":0,"custom":42}}]}""")
        val entry = book.entries.single()
        assertFalse(entry.canChangeTrigger)
        val edited = entry.copy(title = "新名", text = "新文", position = BookPosition.AtDepth, insertionOrder = 3.0,
            rules = entry.rules.copy(depth = 7, role = PromptRole.User))
        val json = book.copy(entries = listOf(edited)).exportJson()
        assertContains(json, """"custom":42""")
        assertEquals(edited, importBook(json).entries.single())
        assertTrue(importBook("""{"entries":[{"content":"缺关键词"}]}""").entries.single().canChangeTrigger)
    }

    private val legacy = """{"name":"知夏","description":"花店店主","first_mes":"进来坐坐。"}"""
    private val v2 = """{"spec":"chara_card_v2","data":$legacy}"""
    private val v3 = """{"spec":"chara_card_v3","data":{"name":"南星","description":"观星人","extensions":{"a":[1]}}}"""

    @Test
    fun readsFlatJsonAndKeepsOriginalText() {
        val source = "\uFEFF$legacy\n"
        val role = readCharacterCard(source.encodeToByteArray()).role
        assertEquals(source, role.originalJson)
        assertEquals("知夏", role.title)
        assertEquals("进来坐坐。", role.opening)
        assertNull(role.avatar)
    }

    @Test
    fun pngPrefersV3AndUsesCharaWhenAlone() {
        val png = pngWithText("chara" to v2, "ccv3" to v3)
        val role = readCharacterCard(png).role
        assertEquals("南星", role.title)
        assertEquals(v3, role.originalJson)
        assertContentEquals(png, assertIs<LibraryImage.Bytes>(role.avatar).data)
        assertEquals("知夏", readCharacterCard(pngWithText("chara" to v2)).role.title)
    }

    @Test
    fun plainImageOffersAvatarAndInvalidJsonDoesNotCreateACard() {
        val png = pngWithText()
        val error = assertFailsWith<CardReadException> { readCharacterCard(png) }
        assertContentEquals(png, error.plainPng)
        for (invalid in listOf("[]", """{"name":"一个文件"}""", """{"spec":"chara_card_v2"}""", "{")) {
            assertFailsWith<CardReadException> { readCharacterCard(invalid.encodeToByteArray()) }
        }
    }

    @Test
    fun matchesOnlySupportedEntriesAgainstTheSelectedOpeningAndInput() {
        val card = readCharacterCard("""{
            "spec":"chara_card_v2","data":{"name":"阿岚","first_mes":"码头见","alternate_greetings":["钟楼见"],
            "mes_example":"王城","character_book":{"entries":[
                {"keys":["码头","王城"],"content":"东岸"},
                {"keys":["钟楼"],"content":"西岸"},
                {"constant":true,"content":"常驻"},
                {"keys":["钟楼"],"enabled":false,"content":"关闭"},
                {"keys":["钟楼"],"selective":true,"secondary_keys":["暗号"],"content":"组合条件"},
                {"keys":["钟楼"],"use_regex":true,"content":"正则"},
                {"keys":["钟楼"],"extensions":{"useProbability":true,"probability":0},"content":"概率"}
            ]}}}""".encodeToByteArray())
        val book = assertNotNull(card.book)
        assertTrue(book.entries.none { it.unsupported != null })
        val path = listOf(ChatMessage(1, 0, false, card.role.openings[1]))
        val parts = PromptPlan(card.role, null, path, "钟楼的暗号", listOf(book)).compose().parts
        assertEquals(listOf("示例对话：王城", "西岸", "常驻", "组合条件", "正则", "钟楼见", "钟楼的暗号"), parts.drop(1).map { it.text })
    }

    @Test
    fun unsupportedTriggersStayOutOfTheRequestAndCanBeRepaired() {
        val card = readCharacterCard("""{"name":"潮汐","description":"信使","character_book":{"entries":[
            {"keys":["港"],"content":"@@is_greeting 0\n白帆"},
            {"keys":["port"],"content":"整词","extensions":{"match_whole_words":true}},
            {"keys":["港"],"content":"延时","extensions":{"delay":10}},
            {"keys":["港"],"content":"随机","extensions":{"probability":0}},
            {"keys":["港"],"content":"概率关闭","extensions":{"useProbability":false,"probability":0}},
            {"keys":["港"],"content":"无延时","extensions":{"delay":0,"probability":100}},
            {"keys":["FOG"],"content":"鸣笛","extensions":{"case_sensitive":true}},
            {"keys":["FOG"],"content":"雾号","case_sensitive":true},
            {"keys":["/east/west"],"content":"小径","use_regex":false}
        ]}}""".encodeToByteArray())
        val book = assertNotNull(card.book)
        assertTrue(book.entries.first().enabled)
        assertNotNull(book.entries.first().unsupported)
        assertTrue(book.entries.drop(1).all { it.enabled })
        assertTrue(book.entries[1].rules.whole)
        fun hits(input: String) = PromptPlan(card.role, null, emptyList(), input, listOf(book))
            .compose().parts.filter { it.source.startsWith("世界书") }.map { it.text }
        assertEquals(listOf("概率关闭", "无延时", "小径"), hits("港 fog airport /east/west"))
        assertEquals(listOf("整词", "鸣笛", "雾号"), hits("FOG port"))
        val repaired = book.entries.first().copy(unsupported = null, enabled = true)
        assertEquals("白帆", repaired.text)
        assertContains(assertNotNull(repaired.originalRule), "@@is_greeting 0")
        assertContains(book.originalJson, "@@is_greeting 0")
    }

    @Test
    fun importsSecondaryLogicAndScanDepthSeparatelyFromInsertionDepth() {
        val entries = (0..4).joinToString(",") { logic ->
            """{"keys":["港"],"selective":true,"secondary_keys":["票","船"],"content":"规则$logic",
                "extensions":{"selectiveLogic":$logic,"scan_depth":$logic,"depth":9}}"""
        }
        val book = readWorldBook("a", "港口", """{"entries":[$entries,
            {"keys":["港"],"content":"无附加条件","selective":false,"secondary_keys":["票"],"extensions":{"depth":2}},
            {"keys":["港"],"content":"无效深度","extensions":{"scan_depth":-1}},
            {"keys":["港"],"content":"正则","selective":true,"secondary_keys":["/ticket/i"]}]}""")
        assertEquals(listOf(KeyCondition.AnyOf, KeyCondition.NotAll, KeyCondition.NoneOf, KeyCondition.AllOf),
            book.entries.take(4).map { it.condition })
        assertEquals(listOf(0, 1, 2, 3), book.entries.take(4).map { it.scanDepth })
        assertTrue(book.entries.take(4).all { it.enabled && it.secondaryKeys == listOf("票", "船") })
        assertNull(book.entries[5].scanDepth)
        assertTrue(book.entries[5].secondaryKeys.isEmpty())
        for (i in listOf(4, 6)) assertTrue(book.entries[i].enabled && book.entries[i].unsupported != null)
        assertTrue(book.entries[7].matcher { it }.containsKey("TICKET", "/ticket/i"))
    }

    @Test
    fun placementHonorsExplicitPositionsAndNeverInfersThemFromOrderOrDepth() {
        val raw = """{"entries":[
            {"constant":true,"content":"乙","position":"after_char","insertion_order":2},
            {"constant":true,"content":"甲","position":"before_char","insertion_order":1},
            {"constant":true,"content":"丙","position":"after_char","extensions":{"position":0}},
            {"constant":true,"content":"丁","position":"before_char","extensions":{"position":4,"depth":1}},
            {"constant":true,"content":"戊","extensions":{"depth":0}}
        ]}"""
        val book = readWorldBook("port", "港口", raw)
        assertEquals(raw, book.originalJson)
        assertEquals(listOf("甲", "乙", "丙", "丁", "戊"), book.entries.map { it.text })
        assertEquals(listOf(BookPosition.BeforeCharacter, BookPosition.AfterCharacter, BookPosition.BeforeCharacter,
            BookPosition.AtDepth, BookPosition.Default), book.entries.map { it.position })
        assertEquals(listOf(1.0, 2.0, null, null, null), book.entries.map { it.insertionOrder })
    }

    @Test
    fun migrationKeepsEditsAndRemovalsWhileApplyingStableBookOrder() {
        val book = readWorldBook("port", "渡口", """{"entries":[
            {"name":"乙","keys":["港"],"content":"南","insertion_order":20},
            {"name":"甲","keys":["港"],"content":"北","insertion_order":10,"extensions":{"delay":3}},
            {"name":"丙","keys":["港"],"content":"东","insertion_order":20,"use_regex":true},
            {"name":"丁","keys":["港"],"content":"西"}
        ]}""")
        assertEquals(listOf("甲", "乙", "丙", "丁"), book.entries.map { it.title })
        val (a, b, c) = book.entries
        val repaired = c.copy(enabled = true, unsupported = null)
        val manual = b.copy(title = "手写", text = "中")
        val edited = b.copy(text = "南岸", enabled = false)
        val old = a.copy(enabled = true, unsupported = null, originalRule = null)
        assertEquals(listOf(a, edited, repaired, manual), book.upgradeEntries(listOf(edited, old, repaired, manual)))
    }

    @Test
    fun incompatibleEntriesShowAWarningAndKeepTheOriginalCard() {
        val raw = """{"name":"渡船","description":"信使","character_book":{"entries":"航线"}}"""
        val draft = readCharacterCard(raw.encodeToByteArray())
        assertNull(draft.book)
        assertNotNull(draft.importWarning)
        assertEquals(raw, draft.role.originalJson)
    }

    private fun pngWithText(vararg cards: Pair<String, String>): ByteArray {
        val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB)
        val writer = ImageIO.getImageWritersByFormatName("png").next()
        val params = writer.defaultWriteParam
        val metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier(image), params)
        if (cards.isNotEmpty()) {
            val root = IIOMetadataNode(metadata.nativeMetadataFormatName)
            val text = root.appendChild(IIOMetadataNode("tEXt"))
            for ((keyword, card) in cards) {
                text.appendChild(IIOMetadataNode("tEXtEntry").apply {
                    setAttribute("keyword", keyword)
                    setAttribute("value", Base64.encode(card.encodeToByteArray()))
                })
            }
            metadata.mergeTree(root.nodeName, root)
        }
        val bytes = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(bytes).use {
            writer.output = it
            writer.write(null, IIOImage(image, null, metadata), params)
        }
        writer.dispose()
        return bytes.toByteArray()
    }
}
