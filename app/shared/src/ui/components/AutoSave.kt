package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.ui.theme.Muted
import io.github.kineks0_0.luminaweave.ui.theme.NoteTextStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// 输入只取消待执行的计时器，已开始的事务串行完成。返回前重新读取最新值。
internal class AutoSave<T>(
    private val scope: CoroutineScope, private val read: () -> T, private val write: suspend (T) -> Boolean
) {
    private val lock = Mutex()
    private var stored by mutableStateOf(read())
    private var written by mutableStateOf(false)
    var failed by mutableStateOf(false)
        private set
    private var closing = false

    fun flush(close: (() -> Unit)? = null) {
        scope.launch {
            lock.withLock {
                if (closing) return@launch
                failed = false
                while (stored != read()) {
                    val value = read()
                    if (!write(value)) {
                        failed = true
                        return@launch
                    }
                    stored = value
                    written = true
                    if (close == null) break
                }
                close?.invoke()
            }
        }
    }

    fun delete(remove: suspend () -> Boolean, close: () -> Unit, onFailure: () -> Unit) {
        scope.launch {
            lock.withLock {
                if (closing) return@launch
                if (remove()) {
                    closing = true
                    close()
                } else onFailure()
            }
        }
    }

    @Composable
    fun Status(draft: Boolean = false) {
        if (failed) {
            TextButton({ flush() }) { Text("保存失败，重试", color = MaterialTheme.colorScheme.error, style = NoteTextStyle) }
        } else if (stored == read() && (written || draft)) {
            Text(if (draft) "已存草稿" else "已保存", style = NoteTextStyle, color = Muted)
        }
    }
}

@Composable
internal fun <T> rememberAutoSave(read: () -> T, write: suspend (T) -> Boolean): AutoSave<T> {
    val scope = rememberCoroutineScope()
    val latestRead by rememberUpdatedState(read)
    val latestWrite by rememberUpdatedState(write)
    val saver = remember { AutoSave(scope, { latestRead() }, { latestWrite(it) }) }
    LaunchedEffect(read()) {
        delay(450)
        saver.flush()
    }
    return saver
}
