package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.TaskModel
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

internal suspend fun ChatClient.decideBooks(
    plan: PromptPlan, library: LibraryData, answers: MutableMap<String, Boolean> = mutableMapOf()
): Set<String> {
    val input = plan.input
    val books = ChatComponents.worldBooks
    if (plan.components.none { it.component === books } ||
        input.books.none { book -> book.entries.any { it.rules.aiCondition != null } }) return emptySet()

    // 本次已排队的问题留在本次扫描。跨扫描只复用已收到的答案。
    val questions = BookQuestions()
    questions.asked.addAll(answers.keys)
    val hits = input.scan.aiHits.toMutableSet()
    hits.addAll(answers.filterValues { it }.keys)
    val scan = input.scan.copy(aiHits = hits, questions = questions)
    val judgeInput = input.copy(scan = scan)
    withTimeoutOrNull(6000) {
        // 从已确认的结果重放本轮扫描，直到没有新的候选条目。
        for (step in 0..scan.recursion) {
            questions.batches.clear()
            books.evaluate(judgeInput)
            if (questions.batches.isEmpty()) break
            for ((messages, entries) in questions.batches) {
                val state = buildJsonObject { put("对话", messages.joinToString("\n")) }
                for (group in entries.entries.chunked(32)) {
                    val batch = buildJsonObject {
                        group.forEachIndexed { i, entry -> put("q$i", yesNo(entry.value)) }
                    }
                    val result = decide(library, scan.chat, TaskModel.Book, DecisionTask(state, batch)) ?: continue
                    group.forEachIndexed { i, entry ->
                        val hit = result.yes("q$i")
                        answers[entry.key] = hit
                        if (hit) hits.add(entry.key)
                    }
                }
            }
        }
    }
    return hits
}
