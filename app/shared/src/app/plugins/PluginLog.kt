package io.github.kineks0_0.luminaweave.app.plugins

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class PluginLogEntry(val time: String, val source: String, val level: String, val text: String) {
    override fun toString() = "$time [$level] $source  $text"
}

/** QuickJS、WebView 和界面线程共用，关闭开发者模式时连同缓存网页的记录一起清空。 */
internal object PluginLog {
    private val clock by lazy { SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT) }
    private val buffer = MutableStateFlow<List<PluginLogEntry>>(emptyList())
    val entries = buffer.asStateFlow()
    private var enabled = false

    @Synchronized fun enable(value: Boolean) {
        enabled = value
        if (!enabled) clear()
    }

    @Synchronized fun clear() {
        buffer.value = emptyList()
    }

    @Synchronized fun write(source: String, text: String, level: String = "INFO") {
        if (!enabled) return
        val entry = PluginLogEntry(clock.format(Date()), source, level, text.take(2000))
        buffer.value = listOf(entry) + buffer.value.take(299)
    }
}
