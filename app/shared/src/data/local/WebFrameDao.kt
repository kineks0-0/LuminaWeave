package io.github.kineks0_0.luminaweave.data.local

import androidx.room.*

@Dao
internal interface WebFrameDao {
    @Query("""SELECT chat,branch,message,revision,page,width,height,replyHeight,layout,length(picture) AS bytes FROM
        web_frame ORDER BY rowid""")
    suspend fun frameSizes(): List<FrameSizeView>

    @Query("""SELECT picture FROM web_frame WHERE chat=:chat AND branch=:branch AND message=:message AND page=:page AND
        revision=:revision AND html=:html""")
    suspend fun picture(chat: Int, branch: Int, message: Int, page: Int, revision: Int, html: String): ByteArray?

    @Query("DELETE FROM web_frame WHERE chat=:chat AND message=:message")
    suspend fun deleteWebFrameByChatAndMessage(chat: Int, message: Int)

    @Query("DELETE FROM web_frame WHERE chat=:chat")
    suspend fun deleteWebFrameByChat(chat: Int)

    @Query("DELETE FROM web_frame")
    suspend fun deleteWebFrame()

    @Query("DELETE FROM web_frame WHERE rowid IN (SELECT rowid FROM web_frame ORDER BY rowid DESC LIMIT -1 OFFSET :limit)")
    suspend fun trimFrames(limit: Int)

    @Query("""INSERT OR REPLACE INTO web_frame SELECT
        chat,:branch,id,revision,:page,:width,:height,:replyHeight,:layout,:html,:picture FROM message WHERE
        chat=:chat AND id=:message AND revision=:revision AND NOT EXISTS (SELECT 1 FROM preference WHERE
        name='webPreview' AND enabled=0)""")
    suspend fun insertWebFrame(
        branch: Int,
        page: Int,
        width: Int,
        height: Int,
        replyHeight: Int,
        layout: String,
        html: String,
        picture: ByteArray,
        chat: Int,
        message: Int,
        revision: Int
    )
}

internal class FrameSizeView(
    val chat: Int,
    val branch: Int,
    val message: Int,
    val revision: Int,
    val page: Int,
    val width: Int,
    val height: Int,
    val replyHeight: Int,
    val layout: String,
    val bytes: Int,
)
