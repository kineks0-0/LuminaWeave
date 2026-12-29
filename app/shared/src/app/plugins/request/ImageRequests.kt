package io.github.kineks0_0.luminaweave.app.plugins.request

import com.dokar.quickjs.binding.function
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.plugins.PluginContext
import io.github.kineks0_0.luminaweave.app.plugins.runScript
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.plugins.IllustrationPlugin
import kotlinx.serialization.json.*

internal val ImageTags = Regex("<image>([\\s\\S]*?)</image>", RegexOption.IGNORE_CASE)

internal fun imageDescriptions(text: String) = ImageTags.findAll(text).map { it.groupValues[1].trim() }
    .filter { it.isNotEmpty() }.toList()

internal data class ReplyImages(
    val plans: List<IllustrationPlugin.Plan> = emptyList(), val requests: JsonArray = JsonArray(emptyList()),
    val decisions: Map<String, DecisionTask> = emptyMap(), val summaries: Int = 0
)

/** 插件只能提交本次事件授予的引用，脚本结束后由宿主异步执行。 */
internal suspend fun PluginPackage.replyImages(
    message: Int, text: String, floor: Int, groups: List<ArtGroup>, references: List<String>, context: PluginContext? = null
): ReplyImages {
    require(allows(ReplyEvents))
    if (native === IllustrationPlugin) {
        return ReplyImages(plans = IllustrationPlugin.plans(groups, floor, imageDescriptions(text).isNotEmpty()))
    }
    val input = buildJsonObject {
        put("messageId", message)
        put("floor", floor)
        if (allows(ReadMessage)) put("text", text)
        put("referenceIds", JsonArray(references.map(::JsonPrimitive)))
    }
    val decisions = mutableMapOf<String, DecisionTask>()
    var summaries = 0
    val raw = runScript("回复完成", """
        host.requestSummaries = ({recent}) => requestMessageSummaries(recent)
        host.decide = task => submitDecision(JSON.stringify(task))
        const requests = []
        host.generateImage = ({prompt, referenceIds = [], sourceImageId}) => {
            if (!host.hasPermission("image.generate")) throw Error("未授权生图")
            if (requests.length >= $MaxImageBatch) throw Error("每批最多生成 $MaxImageBatch 张图")
            const taskId = imageTaskId()
            requests.push({prompt, referenceIds, sourceImageId, taskId})
            return taskId
        }
        if (replyCompleted) await replyCompleted(JSON.parse(imageInput()))
        JSON.stringify(requests)
    """, context) {
        function("requestMessageSummaries") { args ->
            check(allows(GenerateSummaries)) { "未声明生成摘要权限" }
            val recent = (args.single() as Number).toInt()
            require(recent > 0)
            summaries = maxOf(summaries, recent)
            null
        }
        function("submitDecision") { args ->
            check(allows(RequestDecision)) { "未声明模型判断权限" }
            val task = Json.parseToJsonElement(args.single() as String).jsonObject
            val mode = task["mode"]?.let { DecisionMode.valueOf(it.jsonPrimitive.content) } ?: DecisionMode.auto
            val taskId = artId()
            decisions[taskId] = DecisionTask(task.getValue("state"), task.getValue("questions").jsonObject, mode)
            taskId
        }
        function("imageInput") { input.toString() }
        function("imageTaskId") { artId() }
    }
    return ReplyImages(requests = Json.parseToJsonElement(raw).jsonArray, decisions = decisions, summaries = summaries)
}

internal suspend fun PluginPackage.sendDecisionResult(message: Int, id: String, result: DecisionResult?): String? {
    require(allows(RequestDecision))
    val event = buildJsonObject {
        put("taskId", id)
        put("messageId", message)
        if (result == null) put("error", "判断失败或超时") else {
            put("source", result.source.name)
            put("answers", result.answers)
            putJsonObject("probabilities") { result.probabilities.forEach { (key, p) -> put(key, p) } }
        }
    }
    val title = runScript("判断结果", """
        const output = decisionResult && await decisionResult(JSON.parse(decisionEvent()))
        typeof output?.title === "string" ? output.title : ""
    """) { function("decisionEvent") { event.toString() } }
    return title.trim().takeIf { it.isNotEmpty() && allows(WriteExtension) }
}

internal suspend fun PluginPackage.sendImageResult(item: Illustration) {
    val event = buildJsonObject {
        put("taskId", item.taskId.substringAfterLast(':'))
        put("messageId", item.message)
        if (item.error.isEmpty()) put("imageId", item.image) else put("error", item.error)
    }
    runScript("配图结果", """
        if (imageResult) await imageResult(JSON.parse(imageEvent()))
        "ok"
    """) { function("imageEvent") { event.toString() } }
}
