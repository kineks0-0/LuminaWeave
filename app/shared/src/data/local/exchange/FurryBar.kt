package io.github.kineks0_0.luminaweave.data.local.exchange

internal class FurryBarMessage(val sender: String, val body: String, val sentAt: String)

private val separator = Regex("(?m)^={28}[ \\t]*$")
private val timestamp = Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""")

internal fun readFurryBar(text: String): List<FurryBarMessage>? {
    val messages = mutableListOf<FurryBarMessage>()
    for (block in text.replace("\r\n", "\n").splitToSequence(separator)) {
        if (block.isBlank()) continue
        val fields = block.trim('\n').split('\n', limit = 3)
        if (fields.size != 3 || !timestamp.matches(fields[0]) || fields[2].isBlank()) return null
        val sender = fields[1].trim()
        if (!sender.startsWith('[') || !sender.endsWith(']') || sender.length < 3) return null
        val label = sender.substring(1, sender.lastIndex)
        if (label.isBlank()) return null
        messages.add(FurryBarMessage(label, fields[2], fields[0]))
    }
    return messages.ifEmpty { null }
}
