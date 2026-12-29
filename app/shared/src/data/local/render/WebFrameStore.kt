package io.github.kineks0_0.luminaweave.data.local.render

import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebFrameKey
import io.github.kineks0_0.luminaweave.domain.plugin.web.WebFrameSize

// 启动时只读尺寸，图片等进入视口再读。
internal suspend fun WebFrameDao.readSizes(): Map<WebFrameKey, WebFrameSize> {
    val frames = mutableMapOf<WebFrameKey, WebFrameSize>()
    for (row in frameSizes()) {
        val key = WebFrameKey(row.chat, row.branch, row.message, row.revision, row.page)
        frames[key] = WebFrameSize(row.width, row.height, row.layout, row.bytes)
    }
    return frames
}

internal suspend fun ChatStore.deleteFrames() = writer.commit { frames().deleteWebFrame() }

internal fun ChatStore.clearWebFrames() = writer.enqueue { frames().deleteWebFrame() }

internal suspend fun ChatStore.webFrame(key: WebFrameKey, html: String): ByteArray? = writer.awaitResult {
    frames().picture(key.chat, key.branch, key.message, key.index, key.revision, html)
}

internal fun ChatStore.trimWebFrames(limit: Int) = writer.enqueue { frames().trimFrames(limit) }

internal fun ChatStore.saveWebFrame(key: WebFrameKey, size: WebFrameSize, html: String, picture: ByteArray, limit: Int) {
    writer.writeTransaction {
        frames().insertWebFrame(key.branch, key.index, size.width, size.height, size.layout, html, picture,
            key.chat, key.message, key.revision)
        frames().trimFrames(limit)
    }
}
