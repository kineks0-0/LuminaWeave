package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.TaskModel
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.prompt.*
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

internal suspend fun ChatClient.decideBooks(plan: PromptPlan, library: LibraryData): Set<String> {
    val input = plan.input
    val books = ChatComponents.worldBooks
    if (plan.components.none { it.component === books } ||
        input.books.none { book -> book.entries.any { it.rules.aiCondition != null } }) return emptySet()

    val hits = mutableSetOf<String>()
    val questions = BookQuestions()
    val scan = input.scan.copy(aiHits = hits, questions = questions)
    withTimeoutOrNull(6000) {
        // 从已确认的结果重放本轮扫描，直到没有新的候选条目。
        for (step in 0..scan.recursion) {
            questions.batches.clear()
            books.evaluate(input.copy(scan = scan))
            if (questions.batches.isEmpty()) break
            for ((messages, entries) in questions.batches) {
                val state = buildJsonObject { put("对话", messages.joinToString("\n")) }
                for (group in entries.entries.chunked(32)) {
                    val questions = buildJsonObject {
                        group.forEachIndexed { i, entry -> put("q$i", yesNo(entry.value)) }
                    }
                    val result = decide(library, scan.chat, TaskModel.Book, DecisionTask(state, questions)) ?: continue
                    group.forEachIndexed { i, entry -> if (result.yes("q$i")) hits.add(entry.key) }
                }
            }
        }
    }
    return hits
}
