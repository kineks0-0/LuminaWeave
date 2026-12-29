package io.github.kineks0_0.luminaweave.data.local.exchange

import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.forScriptExport
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.withTavernTrees
import io.github.kineks0_0.luminaweave.domain.regex.scriptsJson
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.platform.portraitPng
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.*

internal class CharacterExport(private val role: Role, private val scopes: Map<String, JsonObject> = emptyMap()) {
    private val source = role.originalJson?.removePrefix("\uFEFF")?.takeIf { it.isNotBlank() }
        ?.let { Json.parseToJsonElement(it).jsonObject }.orEmpty()
    private val data = (source["data"] as? JsonObject) ?: source
    private val v3 = source["spec"] == JsonPrimitive("chara_card_v3")
    val originalBook = data["character_book"] as? JsonObject

    fun json(book: JsonObject? = originalBook): ByteArray {
        val fields = data.toMutableMap()
        fields["name"] = JsonPrimitive(role.title)
        fields["description"] = JsonPrimitive(role.bio)
        fields["personality"] = JsonPrimitive(role.personality)
        fields["scenario"] = JsonPrimitive(role.scenario)
        fields["mes_example"] = JsonPrimitive(role.examples)
        fields["first_mes"] = JsonPrimitive(role.opening)
        fields["alternate_greetings"] = JsonArray(role.openings.filterIndexed { i, _ ->
            i != role.defaultOpening
        }.map(::JsonPrimitive))
        if (book == null) fields.remove("character_book") else fields["character_book"] = book
        val extensions = (data["extensions"] as? JsonObject).orEmpty().toMutableMap()
        extensions.remove("regexScripts")
        extensions["regex_scripts"] = role.scripts.scriptsJson()
        fields["extensions"] = JsonObject(extensions)
        for (key in listOf("creator", "creator_notes", "character_version", "system_prompt", "post_history_instructions")) {
            fields.putIfAbsent(key, JsonPrimitive(""))
        }
        fields.putIfAbsent("tags", JsonArray(emptyList()))
        return buildJsonObject {
            put("spec", if (v3) "chara_card_v3" else "chara_card_v2")
            put("spec_version", if (v3) "3.0" else "2.0")
            val trees = role.tavernHelper.trees
            val card = JsonObject(fields)
            val exported = trees.forScriptExport(role.id, scopes)
            put("data", if (trees == exported) card else card.withTavernTrees(exported))
        }.toString().encodeToByteArray()
    }

    suspend fun png(book: JsonObject? = originalBook): ByteArray {
        // 重新编码立绘，避免原 PNG 里的旧角色卡覆盖本次选择。
        val image = role.avatar?.let { checkNotNull(it.read()) }
        val png = portraitPng(image, role.title.take(1))
        val key = if (v3) "ccv3" else "chara"
        val chunk = "tEXt$key\u0000".encodeToByteArray() + Base64.encodeToByteArray(json(book))
        val end = png.size - 12 // IEND
        val out = ByteArrayOutputStream(png.size + chunk.size + 8)
        DataOutputStream(out).use {
            it.write(png, 0, end)
            it.writeInt(chunk.size - 4)
            it.write(chunk)
            it.writeInt(CRC32().apply { update(chunk) }.value.toInt())
            it.write(png, end, 12)
        }
        return out.toByteArray()
    }
}

// 独立世界书用编号映射，角色卡的 character_book 使用条目数组。
internal fun WorldBook.cardBook(): JsonObject {
    val book = exportBook()
    val rows = book.getValue("entries").jsonObject.values.mapIndexed { index, row ->
        val entry = entries[index]
        buildJsonObject {
            row.jsonObject.forEach { (key, value) -> put(key, value) }
            put("id", index)
            put("name", entry.title)
            put("keys", JsonArray(entry.keys.map(::JsonPrimitive)))
            put("secondary_keys", JsonArray(entry.secondaryKeys.map(::JsonPrimitive)))
            put("case_sensitive", entry.caseSensitive)
            put("enabled", entry.enabled)
            put("insertion_order", entry.insertionOrder ?: index.toDouble())
            put("extensions", row.jsonObject["extensions"] ?: JsonObject(emptyMap()))
        }
    }
    return JsonObject(book + ("entries" to JsonArray(rows)))
}
