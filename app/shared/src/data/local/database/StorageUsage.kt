package io.github.kineks0_0.luminaweave.data.local.database

import androidx.room.useWriterConnection
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.llm.Tokenizers
import io.github.kineks0_0.luminaweave.domain.llm.TokenResource
import java.io.File

internal data class StorageUsage(
    val database: Long,
    val chats: Map<Int, Long>,
    val roles: Map<String, Long>,
    val images: Map<String, Long>,
    val artwork: Map<String, Long>,
    val frames: Long,
    val renders: Long,
    val downloads: Map<TokenResource, Long>,
    val partial: Long
) {
    val total get() = database + downloads.values.sum() + partial
}

internal suspend fun ChatStore.usage() = writer.awaitResult {
    val cached = renders().bytes()
    useWriterConnection { db ->
        val path = db.usePrepared("PRAGMA database_list") { it.step(); it.getText(2) }
        val bytes = listOf("", "-wal", "-shm", "-journal").sumOf { File(path + it).length() }
        suspend fun sizes(sql: String) = db.usePrepared(sql) { rows ->
            buildMap { while (rows.step()) put(rows.getText(0), rows.getLong(1)) }
        }
        // 内容明细只计正文和二进制数据，索引、空闲页等计入数据库文件总量。
        val chats = db.usePrepared("""SELECT chat, sum(length(CAST(body AS BLOB))) FROM (
            SELECT chat, body FROM message UNION ALL SELECT chat, draft FROM branch
            UNION ALL SELECT chat, payload FROM message_extension
            UNION ALL SELECT CAST(owner AS INTEGER), payload FROM art_record WHERE kind='chat'
            UNION ALL SELECT chat, content FROM memory_operation UNION ALL SELECT chat, details FROM memory_operation
            UNION ALL SELECT chat, value FROM native_data WHERE chat>0
            UNION ALL SELECT chat, details FROM chat_summary UNION ALL SELECT chat, body FROM chat_summary UNION ALL SELECT chat, body FROM request_part
            ) GROUP BY chat""") { rows ->
            buildMap { while (rows.step()) put(rows.getInt(0), rows.getLong(1)) }
        }
        val roles = sizes("""SELECT l.id, length(CAST(l.title AS BLOB)) +
            coalesce(length(CAST(c.bio || c.personality || c.scenario || c.examples || c.openings || c.original AS BLOB)),0)
            + coalesce((SELECT sum(length(CAST(payload AS BLOB))) FROM art_record WHERE kind='role' AND owner=l.id),0)
            FROM library l LEFT JOIN character_card c ON c.id=l.id WHERE l.kind='Character' """)
        val images = sizes("""SELECT id,length(avatar) FROM character_card WHERE length(avatar)>0
            UNION ALL SELECT id,length(avatar) FROM persona WHERE length(avatar)>0
            UNION ALL SELECT id,length(cover) FROM book_edit WHERE length(cover)>0""")
        val artwork = sizes("SELECT id,length(bytes) FROM art_image")
        val frames = db.usePrepared("SELECT coalesce(sum(length(picture)+length(CAST(html AS BLOB))),0) FROM web_frame") {
            it.step(); it.getLong(0)
        }
        StorageUsage(bytes, chats, roles, images, artwork, frames, cached, Tokenizers.downloadSizes(), Tokenizers.partialBytes())
    }
}

internal suspend fun ChatStore.reclaim() = writer.awaitResult {
    // VACUUM 不能在事务内执行。与普通写入共用队列，完成后截断 WAL。
    useWriterConnection { db ->
        db.usePrepared("VACUUM") { it.step() }
        db.usePrepared("PRAGMA wal_checkpoint(TRUNCATE)") { it.step() && it.getInt(0) == 0 }
    }
} == true

internal suspend fun ChatStore.removeImages(items: List<LibraryItem>) = writer.commit {
    val dao = library()
    for (item in items) when (item.kind) {
        Kind.Character -> dao.removeAvatar(item.id)
        Kind.Persona -> dao.removePersonaAvatar(item.id)
        Kind.Book -> dao.removeCover(item.id)
        Kind.Model -> error("模型没有图片")
    }
}
