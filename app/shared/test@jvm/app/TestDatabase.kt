package io.github.kineks0_0.luminaweave.app

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.remote.ChatCompletions
import io.github.kineks0_0.luminaweave.domain.llm.ChatClient
import kotlin.io.path.createTempDirectory
import kotlin.test.assertFalse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import io.github.kineks0_0.luminaweave.domain.chat.ChatStatus

internal suspend fun AppState.sendFirstMessage() = coroutineScope {
    val chat = current
    chat.draft = "你好"
    chat.send(this)
    withTimeout(3000) { while (chat.status == ChatStatus.Draft) yield() }
    chat.stop()
}

internal suspend fun ChatStore.closeAfter(state: AppState) {
    state.viewModelScope.coroutineContext.job.cancelAndJoin()
    writer.awaitClosed()
}

internal suspend fun reopen(path: String, client: ChatClient = ChatCompletions, check: suspend (AppState) -> Unit) {
    val store = ChatStore(path)
    val state = AppState(true, store, client)
    try {
        state.restore()
        assertFalse(store.failed)
        check(state)
    } finally {
        store.closeAfter(state)
    }
    assertFalse(store.failed)
}

internal fun withDatabase(test: suspend CoroutineScope.(String) -> Unit) = withEmptyDatabase { path ->
    installSampleData(path)
    test(path)
}

internal fun withEmptyDatabase(test: suspend CoroutineScope.(String) -> Unit) = runBlocking {
    val directory = createTempDirectory().toFile()
    try {
        test(directory.resolve("chats.db").path)
    } finally {
        directory.deleteRecursively()
    }
    Unit
}
