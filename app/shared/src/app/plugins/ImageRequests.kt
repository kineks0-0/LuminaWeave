package io.github.kineks0_0.luminaweave.app.plugins

import com.dokar.quickjs.binding.function
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import kotlinx.serialization.json.*

internal val ImageTags = Regex("<image>([\\s\\S]*?)</image>", RegexOption.IGNORE_CASE)

internal fun imageDescriptions(text: String) = ImageTags.findAll(text).map { it.groupValues[1].trim() }
    .filter { it.isNotEmpty() }.toList()

internal data class ReplyImages(val plans: JsonArray, val requests: JsonArray)

/** 插件只能提交本次事件授予的引用，脚本结束后由宿主异步执行。 */
internal suspend fun PluginPackage.replyImages(
    message: Int, text: String, floor: Int, groups: List<ArtGroup>, references: List<String>
): ReplyImages {
    require(allows(ReplyEvents))
    val input = buildJsonObject {
        put("messageId", message)
        put("floor", floor)
        if (allows(ReadMessage)) put("text", text)
        if (id == ArtPluginId) {
            put("groups", JsonArray(groups.map { it.json() }))
            put("tags", JsonArray(imageDescriptions(text).map(::JsonPrimitive)))
        }
        put("referenceIds", JsonArray(references.map(::JsonPrimitive)))
    }
    val raw = runScript("回复配图", """
        const requests = []
        host.generateImage = ({prompt, referenceIds = [], sourceImageId}) => {
            if (!host.hasPermission("image.generate")) throw Error("未授权生图")
            if (requests.length >= $MaxImageBatch) throw Error("每批最多生成 $MaxImageBatch 张图")
            const taskId = imageTaskId()
            requests.push({prompt, referenceIds, sourceImageId, taskId})
            return taskId
        }
        const plans = replyCompleted && await replyCompleted(JSON.parse(imageInput()))
        JSON.stringify({plans: Array.isArray(plans) ? plans : [], requests})
    """) {
        function("imageInput") { input.toString() }
        function("imageTaskId") { artId() }
    }
    val result = Json.parseToJsonElement(raw).jsonObject
    return ReplyImages(result.getValue("plans").jsonArray, result.getValue("requests").jsonArray)
}

internal suspend fun PluginPackage.sendImageResult(item: Illustration) {
    val event = buildJsonObject {
        put("taskId", item.id.substringAfterLast(':'))
        put("messageId", item.message)
        if (item.error.isEmpty()) put("imageId", item.image) else put("error", item.error)
    }
    runScript("配图结果", """
        if (imageResult) await imageResult(JSON.parse(imageEvent()))
        "ok"
    """) { function("imageEvent") { event.toString() } }
}
