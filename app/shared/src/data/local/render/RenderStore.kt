package io.github.kineks0_0.luminaweave.data.local.render

import androidx.room.*
import io.github.kineks0_0.luminaweave.data.local.database.StorageWriter
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.CachedHeight
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.regex.DisplayInput
import io.github.kineks0_0.luminaweave.domain.signature
import kotlinx.serialization.builtins.PairSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.*

@Entity(tableName = "render_cache", primaryKeys = ["chat", "message", "stage"])
internal class RenderRow(
    val chat: Int, val message: Int, val stage: String, val signature: String, val output: String, val bytes: Int, val markdown: Boolean?
)

@Dao
internal interface RenderDao {
    @Query("""INSERT OR REPLACE INTO render_cache SELECT chat,id,:stage,:signature,:output,length(CAST(:output AS BLOB)),:markdown FROM message
        WHERE chat=:chat AND id=:message AND revision=:revision""")
    suspend fun save(chat: Int, message: Int, revision: Int, stage: String, signature: String, output: String, markdown: Boolean?)

    @Query("""SELECT output FROM render_cache WHERE chat=:chat AND message=:message AND stage='pages'
        AND signature=:signature""")
    suspend fun pages(chat: Int, message: Int, signature: String): String?

    @Query("SELECT output FROM render_cache WHERE chat=:chat AND message=:message AND stage=:stage AND signature=:input")
    suspend fun cached(chat: Int, message: Int, stage: String, input: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: RenderRow)

    @Query("""DELETE FROM render_cache WHERE rowid IN (SELECT id FROM
        (SELECT rowid AS id, sum(bytes) OVER (ORDER BY rowid DESC) AS total,
            row_number() OVER (ORDER BY rowid DESC) AS position FROM render_cache)
        WHERE total > 8388608 OR position > 512)""")
    suspend fun trim()

    @Query("DELETE FROM render_cache WHERE chat=:chat AND (:message IS NULL OR message=:message)")
    suspend fun forget(chat: Int, message: Int? = null)

    @Query("DELETE FROM render_cache")
    suspend fun clear()

    @Query("SELECT coalesce(sum(bytes),0) FROM render_cache")
    suspend fun bytes(): Long
}

internal fun DisplayInput.signature() = signature(text, buildJsonArray {
    add("regex2")
    add(target.code)
    add(character)
    add(JsonPrimitive(user))
    rules.forEach { add(it.displayKey) }
})

internal fun PluginPackage.signature(text: String) = signature(text, buildJsonArray {
    add("pages1")
    add(manifest)
    add(script)
})

private val panelSerializer = PairSerializer(String.serializer(), String.serializer())

internal class RenderStore(private val writer: StorageWriter) {
    suspend fun pages(chat: Int, message: Int, signature: String) =
        writer.awaitResult { renders().pages(chat, message, signature) }

    suspend fun cached(chat: Int, message: Int, stage: String, input: String) =
        writer.awaitResult { renders().cached(chat, message, stage, input) }

    suspend fun panel(chat: Int, message: Int, stage: String, input: String) = writer.awaitResult {
        renders().cached(chat, message, stage, input)?.takeIf { it.isNotEmpty() }?.let {
            runCatching { Json.decodeFromString(panelSerializer, it) }.getOrNull()
        }
    }

    fun savePanel(chat: Int, message: ChatMessage, stage: String, input: String, panel: Pair<String, String>?) {
        writer.writeTransaction {
            val output = panel?.let { Json.encodeToString(panelSerializer, it) }.orEmpty()
            renders().save(chat, message.id, message.contentRevision, stage, input, output.takeIf { it.length <= 256_000 }.orEmpty(), null)
            renders().trim()
        }
    }

    fun save(chat: Int, message: ChatMessage, stage: String, signature: String, output: String) =
        save(chat, message, stage, output, null) { signature }

    // 同一版本连续修正高度时，只保存写入队列中最新的实测值。
    private val pendingHeights = java.util.concurrent.ConcurrentHashMap<Triple<Int, Int, Int>, CachedHeight>()

    fun saveHeight(chat: Int, message: ChatMessage, height: CachedHeight) {
        val key = Triple(chat, message.id, message.contentRevision)
        pendingHeights[key] = height
        writer.writeTransaction {
            if (!pendingHeights.remove(key, height)) return@writeTransaction
            val output = buildString {
                append("${height.width}x${height.pixels}")
                for ((offset, size) in height.cards) append(";$offset:${size.width}x${size.height}")
            }
            if (output.length > 256_000) return@writeTransaction
            renders().save(chat, message.id, message.contentRevision, "height", height.layout, output, null)
            renders().trim()
        }
    }

    fun saveDisplay(chat: Int, message: ChatMessage, input: DisplayInput, signature: String?, output: String, markdown: Boolean) =
        save(chat, message, "regex", output, markdown) { signature ?: input.signature() }

    private fun save(chat: Int, message: ChatMessage, stage: String, output: String, markdown: Boolean?, key: () -> String) {
        if (output.length > 256_000) return
        writer.writeTransaction {
            renders().save(chat, message.id, message.contentRevision, stage, key(), output, markdown)
            renders().trim()
        }
    }

    suspend fun clear() = writer.commit { renders().clear() }
}

internal class PluginCacheStore(
    private val writer: StorageWriter, plugin: String, private val chat: Int
) : io.github.kineks0_0.luminaweave.sdk.PluginCache {
    private val prefix = "plugin:$plugin:"

    override suspend fun read(id: String, input: String, messageId: Int?) =
        writer.awaitResult { renders().cached(chat, messageId ?: 0, prefix + id, input) }

    override suspend fun write(id: String, input: String, content: String, messageId: Int?) {
        val size = input.encodeToByteArray().size + content.encodeToByteArray().size
        if (size > 512_000) return
        writer.writeTransaction {
            renders().put(RenderRow(chat, messageId ?: 0, prefix + id, input, content, size, null))
            renders().trim()
        }
    }
}
