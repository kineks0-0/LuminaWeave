external object host {
    fun onMessageEdited(handler: (dynamic) -> dynamic)
}

fun main() {
    host.onMessageEdited { event ->
        event.readText().then { text: String ->
            val entry = js("({})")
            entry.title = "第${event.contentRevision}版 · " + text.trim().substringBefore('\n')
            event.saveExtension(entry)
        }
    }
}
