package io.github.kineks0_0.luminaweave.data.local.art

import androidx.room.*
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.platform.decodeServiceKey
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.*

@Entity(tableName = "art_record", primaryKeys = ["id"])
internal data class ArtRecord(
    val id: String, val kind: String, val owner: String,
    val image: String = "", val payload: String = ""
)

@Entity(tableName = "art_image", primaryKeys = ["id"])
internal class ArtImageRow(val id: String, val bytes: ByteArray)

@Dao
internal interface ArtDao {
    @Query("SELECT message FROM message_extension WHERE chat=:chat AND owner=:owner")
    suspend fun markedMessages(chat: Int, owner: String): List<Int>

    @Query("SELECT * FROM art_record WHERE kind <> 'key' ORDER BY rowid")
    suspend fun records(): List<ArtRecord>

    @Query("SELECT * FROM art_record WHERE id=:id")
    suspend fun record(id: String): ArtRecord?

    @Query("SELECT bytes FROM art_image WHERE id=:id")
    suspend fun image(id: String): ByteArray?

    @Upsert
    suspend fun put(row: ArtRecord)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putImage(row: ArtImageRow)

    @Query("DELETE FROM art_record WHERE id=:id")
    suspend fun remove(id: String)

    @Query("DELETE FROM art_record WHERE kind=:kind AND owner=:owner")
    suspend fun deleteRecords(kind: String, owner: String): Int

    @Query("""DELETE FROM art_record WHERE kind='chat' AND owner=:owner AND id LIKE 'chat:' || :owner || ':art:%'
        AND json_extract(payload, '$.message') IN (:messages)""")
    suspend fun removeReplyArt(owner: String, messages: List<Int>): Int

    @Query("DELETE FROM art_image WHERE id NOT IN (SELECT image FROM art_record)")
    suspend fun clearUnusedImages()
}

internal suspend fun ArtDao.removeOwner(kind: String, owner: String) {
    if (deleteRecords(kind, owner) > 0) clearUnusedImages()
}

internal fun ArtRecord?.serviceUrl() = this?.let {
    Json.parseToJsonElement(payload).jsonObject["url"]?.jsonPrimitive?.contentOrNull
}.orEmpty()

internal suspend fun ArtDao.legacyKey(url: String): String {
    val key = record("key")?.takeIf { it.owner == url } ?: return ""
    return decodeServiceKey(url, Base64.decode(key.payload))
}

internal suspend fun ChatStore.loadArt() = writer.awaitResult { art().records() }.orEmpty()

internal fun ChatStore.saveArt(record: ArtRecord, bytes: ByteArray? = null) = writer.writeTransaction {
    if (bytes != null) art().putImage(ArtImageRow(record.image, bytes))
    val previous = art().record(record.id)
    art().put(record)
    if (previous != null && previous.image.isNotEmpty() && previous.image != record.image) art().clearUnusedImages()
}

internal fun ChatStore.replaceArtRefs(
    rows: List<ArtRecord>, images: Map<String, ByteArray>, removed: List<String>
) = writer.writeTransaction {
    val dao = art()
    for ((id, bytes) in images) dao.putImage(ArtImageRow(id, bytes))
    for (row in rows) dao.put(row)
    for (id in removed) dao.remove(id)
    // 调整顺序时，原图可能移到另一条记录，等全部引用更新后再清理。
    dao.clearUnusedImages()
}

internal fun ChatStore.removeArt(id: String) = writer.writeTransaction {
    art().remove(id)
    art().clearUnusedImages()
}

internal suspend fun ChatStore.readArtImage(id: String): ByteArray? = writer.awaitResult { art().image(id) }
