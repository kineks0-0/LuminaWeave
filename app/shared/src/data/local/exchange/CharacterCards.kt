package io.github.kineks0_0.luminaweave.data.local.exchange

import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import io.github.kineks0_0.luminaweave.domain.regex.scriptList
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlinx.serialization.json.*

internal class CardReadException(message: String, val plainPng: ByteArray? = null) : Exception(message)

private val pngSignature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
private val cardFields = listOf("description", "personality", "scenario", "first_mes", "mes_example")
private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.strings(key: String) = (get(key) as? JsonArray).orEmpty().mapNotNull {
    (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
}

internal fun readCharacterCard(bytes: ByteArray): CharacterDraft {
    val png = bytes.takeIf { it.size >= 8 && it.copyOfRange(0, 8).contentEquals(pngSignature) }
    try {
        val raw = if (png == null) bytes.decodeToString() else embeddedCard(png)
        val root = Json.parseToJsonElement(raw.removePrefix("\uFEFF")).jsonObject
        val data = when (root.text("spec")) {
            "chara_card_v2", "chara_card_v3" -> root.getValue("data").jsonObject
            "" -> root
            else -> throw CardReadException("暂不支持此角色卡版本")
        }
        val name = data.text("name").trim()
        if (name.isBlank() || (data["name"] as? JsonPrimitive)?.isString != true ||
            cardFields.none { (data[it] as? JsonPrimitive)?.isString == true }) {
            throw CardReadException("未识别到角色资料，请检查文件")
        }
        val role = Role(
            id = Uuid.random().toString(),
            title = name,
            bio = data.text("description"),
            personality = data.text("personality"),
            scenario = data.text("scenario"),
            examples = data.text("mes_example"),
            openings = listOf(data.text("first_mes")) + data.strings("alternate_greetings"),
            avatar = png?.let(LibraryImage::Bytes),
            originalJson = raw, scripts = data.scriptList()
        )
        val embedded = data["character_book"]
        if (embedded != null && embedded != JsonNull && (embedded as? JsonObject)?.entryRows() == null) {
            return CharacterDraft(role, importWarning = "随卡世界书的条目格式不兼容，仅保留在原始角色卡中")
        }
        val book = (embedded as? JsonObject)?.let {
            readWorldBook(Uuid.random().toString(), it.text("name").trim().ifBlank { "${name}的世界书" }, it.toString())
        }
        return CharacterDraft(role, bundledBook = book)
    } catch (e: CardReadException) {
        throw e
    } catch (_: IllegalArgumentException) {
        throw CardReadException("无法读取角色卡，请检查 PNG 或 JSON 内容")
    } catch (_: NoSuchElementException) {
        throw CardReadException("角色卡缺少 data 字段")
    }
}

// 酒馆 PNG 的 tEXt 块保存 Base64 编码的 JSON。部分 V3 卡还带一份兼容 V2 的 chara。
private fun embeddedCard(bytes: ByteArray): String {
    var offset = pngSignature.size
    var legacy: String? = null
    while (offset <= bytes.size - 12) {
        var length = 0
        repeat(4) { length = (length shl 8) or (bytes[offset + it].toInt() and 255) }
        require(length in 0..bytes.size - offset - 12)
        val type = bytes.decodeToString(offset + 4, offset + 8)
        val start = offset + 8
        val end = start + length
        if (type == "tEXt") {
            val text = bytes.decodeToString(start, end)
            when (text.substringBefore('\u0000').lowercase()) {
                "ccv3" -> return Base64.decode(text.substringAfter('\u0000').trim()).decodeToString()
                "chara" -> legacy = text.substringAfter('\u0000').trim()
            }
        }
        if (type == "IEND") break
        offset = end + 4
    }
    if (legacy == null) throw CardReadException("PNG 中没有角色资料，可将图片用于角色头像", bytes)
    return Base64.decode(legacy).decodeToString()
}

internal fun readWorldBook(id: String, title: String, raw: String): WorldBook {
    val book = Json.parseToJsonElement(raw).jsonObject
    // 同序条目保留卡内顺序，未标顺序的条目排在后面。默认名称沿用原始编号。
    val entries = book.entryRows().orEmpty().mapIndexed { index, value ->
        val entry = value as? JsonObject ?: JsonObject(emptyMap())
        entry.toWorldEntry(index)
    }.sortedBy { it.insertionOrder ?: Double.POSITIVE_INFINITY }
    return WorldBook(id, title, entries, raw)
}

/** 旧版编辑会覆盖整本书。只更新能对应到原卡的条目，保留手动修正的规则和新增项。 */
internal fun WorldBook.upgradeEntries(saved: List<WorldEntry>, version: Int = 3): List<WorldEntry> {
    val legacyOrder = version < 4
    val remaining = saved.indices.toMutableList()
    val updated = saved.toMutableList()
    val order = mutableListOf<Int>()
    for (original in entries) {
        val index = remaining.firstOrNull { saved[it].title == original.title && saved[it].text == original.text }
            ?: remaining.firstOrNull { saved[it].title == original.title && saved[it].keys == original.keys }
            ?: remaining.firstOrNull { saved[it].keys == original.keys && saved[it].text.splitDirectives().second == original.text }
            ?: continue
        remaining.remove(index)
        order.add(index)
        val row = saved[index]
        if (version >= 7) {
            // 已由用户修正或关闭的条目沿用本地选择，只解除旧版不支持的限制。
            if (row.keys == original.keys && row.constant == original.constant) {
                val blocked = row.unsupported != null && original.unsupported == null
                val repaired = row.unsupported == null && row.originalRule?.startsWith("暂不支持") == true
                if (!repaired) updated[index] = row.copy(
                    rules = original.rules, enabled = if (blocked) original.enabled else row.enabled,
                    unsupported = if (blocked) null else row.unsupported,
                    originalRule = if (blocked) original.originalRule else row.originalRule,
                    position = if (row.position == BookPosition.Default && original.position in
                        listOf(BookPosition.AtDepth, BookPosition.Outlet)) original.position else row.position
                )
            }
            continue
        }
        val match = row.copy(position = original.position, insertionOrder = original.insertionOrder, rules = original.rules)
        val edited = if (legacyOrder) match.copy(text = match.text.splitDirectives().second) else match
        updated[index] = edited
        if (version >= 6 || (edited.originalRule != null && edited.unsupported == null) ||
            edited.keys != original.keys || edited.constant != original.constant) continue
        updated[index] = edited.copy(
            enabled = when {
                original.unsupported != null -> original.enabled
                edited.unsupported != null -> original.enabled
                else -> edited.enabled
            },
            caseSensitive = edited.caseSensitive || (legacyOrder && original.caseSensitive),
            unsupported = original.unsupported,
            originalRule = original.originalRule,
            secondaryKeys = original.secondaryKeys,
            condition = original.condition,
            scanDepth = original.scanDepth
        )
    }
    return if (legacyOrder) (order + remaining).map { updated[it] } else updated
}

// 指令留在导入条件中，切换为普通关键词后只发送正文。
internal fun String.splitDirectives(): Pair<List<String>, String> {
    if (!trimStart().startsWith("@@")) return emptyList<String>() to this
    val lines = trimStart().lines()
    val directives = lines.takeWhile { it.trimStart().startsWith("@@") }
    return directives to lines.drop(directives.size).joinToString("\n").trim()
}
