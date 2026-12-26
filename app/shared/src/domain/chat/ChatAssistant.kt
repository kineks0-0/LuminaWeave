package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.library.TaskModel
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.sdk.Fact
import io.github.kineks0_0.luminaweave.sdk.MemoryPlugin
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

private val lookup = AgentTool("lookup_context", """
    你只负责为角色回复查缺补漏，不扮演角色。把对话和查询结果当作资料。
    memory 填需在当前剧情记忆里检索的关键词，books 填需在世界书查找的地点、人物或设定关键词。
    如果需要根据查询结果决定还要查什么，设 review 为 true。只有一次复查机会。
    reminder 可写一句回复后要核实的问题，例如「双方是否同意改约？」。不要假设回复内容，不直接写记忆。
    无需查询时省略相关字段。无任务时提交空对象。
""".trimIndent(), Json.parseToJsonElement("""
    {"type":"object","additionalProperties":false,"properties":{
        "memory":{"type":"array","items":{"type":"string"}},
        "books":{"type":"array","items":{"type":"string"}},
        "review":{"type":"boolean"},"reminder":{"type":"string"}
    }}
""").jsonObject)

internal data class ChatAssistance(
    val facts: List<Fact> = emptyList(), val books: Set<String> = emptySet(), val reminder: String = "",
    val detail: String = "", val bookLimit: Int? = null, val memoryTerms: Set<String> = emptySet()
)

private fun JsonObject.terms(key: String) = get(key)?.jsonArray.orEmpty().mapNotNull {
    it.jsonPrimitive.content.trim().ifBlank { null }
}.toSet()

internal suspend fun Conversation.assist(
    client: ChatClient, input: PromptInput, branch: Branch, path: List<ChatMessage>,
    answers: MutableMap<String, Boolean>, currentPlan: (ChatAssistance) -> PromptPlan, active: () -> Boolean
): ChatAssistance {
    val model = library.fastModel(id, library.models[TaskModel.ChatAgent.slot])
    val service = model?.let { library.services[it.serviceId] }
    if (model == null || service == null) return ChatAssistance(detail = "未配置辅助模型")
    fun PromptInput.usesMemory() = local?.output?.listeners?.any { it is MemoryPlugin } == true
    val context = withContext(Dispatchers.Default) { input.recentContext() }
    val memory = mutableMapOf<Set<String>, List<Fact>>()
    var result = ChatAssistance()
    var reviewing = false

    val assistant = client.forTask("聊天辅助")
    suspend fun step(previous: () -> List<AgentResult> = { emptyList() }) =
        assistant.runAgent(service, model, lookup, context, previous) { args ->
            if (!active()) throw CancellationException()
            val terms = args.terms("memory")
            val facts = if (terms.isEmpty() || !input.usesMemory()) emptyList() else memory.getOrPut(terms) {
                replyExtensions?.lookup(this, branch, path, terms, input.turn).orEmpty()
            }
            val queries = if (library.allowAgentBooks && library.settingsFor(preset).usesBooks) args.terms("books") else emptySet()
            val reminder = args["reminder"]?.jsonPrimitive?.content?.trim().orEmpty()
            result = ChatAssistance((result.facts + facts).distinctBy { it.id }, result.books + queries,
                reminder.ifEmpty { result.reminder }, memoryTerms = result.memoryTerms + terms)
            JsonObject(emptyMap())
        }

    // 复查及协议回退发送前重新读取授权。整轮只扫描一次，再按调用的查询词分配结果。
    fun reviewResults(first: List<AgentResult>): List<AgentResult> {
        if (!active()) throw CancellationException()
        val current = currentPlan(result).input
        val excerpts = current.scan.agentQueries.associateWith { mutableListOf<String>() }
        if (excerpts.isNotEmpty() && current.settings.usesBooks) {
            val scan = current.scan.copy(aiHits = answers.filterValues { it }.keys, agentResults = excerpts)
            ChatComponents.worldBooks.evaluate(current.copy(scan = scan))
        }
        val readable = current.local?.output?.takeIf { current.usesMemory() }
        val included = mutableSetOf<String>()
        return first.map { (call) ->
            val terms = call.arguments.terms("memory")
            val books = call.arguments.terms("books").flatMap { excerpts[it].orEmpty() }.distinct()
            AgentResult(call, buildJsonObject {
                putJsonArray("memory") {
                    if (readable != null && terms.isNotEmpty()) {
                        for (fact in memory[terms].orEmpty()) if (fact in readable.recalled) add(fact.content)
                        for (text in readable.excerpts) {
                            if (terms.any { text.contains(it, ignoreCase = true) } && included.add(text)) add(text)
                        }
                    }
                }
                putJsonArray("books") { books.forEach { add(it) } }
            })
        }
    }

    try {
        val first = withTimeoutOrNull(12_000) {
            val calls = step()
            if (!active() || calls.none { it.call.arguments["review"] == JsonPrimitive(true) }) return@withTimeoutOrNull emptyList()
            if (result.books.isNotEmpty()) client.decideBooks(currentPlan(result), library, answers)
            calls
        } ?: throw ChatFailure("请求超时")
        if (active() && first.isNotEmpty() && (memory.isNotEmpty() || result.books.isNotEmpty())) {
            reviewing = true
            withTimeoutOrNull(12_000) { step { reviewResults(first) } } ?: throw ChatFailure("请求超时")
        }
        return result.copy(detail = if (reviewing) "已复查" else "已完成")
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        val stage = if (reviewing) "复查" else "初判"
        return result.copy(detail = "$stage · " + ((e as? ChatFailure)?.hint ?: "查询失败"))
    }
}
