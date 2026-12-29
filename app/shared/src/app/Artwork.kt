package io.github.kineks0_0.luminaweave.app

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.data.local.art.*
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.domain.character.ArtReferences
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.domain.llm.ImageRatio
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.hiddenFromPrompt
import io.github.kineks0_0.luminaweave.domain.prompt.PromptText
import io.github.kineks0_0.luminaweave.plugins.IllustrationPlugin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlin.uuid.Uuid

internal fun artId() = Uuid.random().toString()
internal fun JsonObject.string(key: String) = get(key)?.jsonPrimitive?.contentOrNull.orEmpty()
internal fun JsonObject.flag(key: String) = string(key).toBoolean()
internal const val MaxImageBatch = 8
internal const val MaxReplyImages = 16
internal const val DefaultArtPrompt = "根据剧情选取最有表现力的画面，保持角色外貌、服装和场景一致。描述人物动作、环境、光线和构图。"

internal fun String.withArtStyle(style: String) = if (style.isBlank()) this else "$this\n画风：${style.trim()}"

internal enum class ArtUse { Illustration, Avatar, Background }

internal data class StylePreset(val name: String, val text: String, val id: String = artId()) {
    fun record() = ArtRecord("style:$id", "style", id, payload = buildJsonObject {
        put("name", name)
        put("text", text)
    }.toString())
}

internal fun Conversation.illustrationTarget(): ChatMessage? {
    if (generatingBranch === active) return null
    return messages.lastOrNull { !it.fromUser && !it.interrupted && !it.hiddenFromPrompt && StoppedReply !in it.extensions }
}

internal data class ArtGroup(
    val name: String = "剧情插图", val count: Int = 1,
    override val tag: Boolean = false, override val interval: Int = 0,
    override val judge: Boolean = false, override val all: Boolean = false,
    val snapshot: Boolean = true, val preset: String = "", val text: String = "", override val enabled: Boolean = true,
    val ratio: ImageRatio = ImageRatio.Auto, val style: String = ""
) : IllustrationPlugin.Rule {
    fun entry(library: LibraryData): PromptText? = library.presets.find { it.id == preset }
        ?.let { library.settingsFor(it).texts.find { item -> item.id == text } }

    fun instruction(library: LibraryData) = if (text.isBlank()) DefaultArtPrompt else entry(library)?.text

    fun json() = buildJsonObject {
        put("name", name); put("count", count); put("tag", tag); put("interval", interval)
        put("judge", judge); put("all", all); put("snapshot", snapshot)
        put("preset", preset); put("text", text); put("enabled", enabled)
        put("ratio", ratio.name)
        if (style.isNotBlank()) put("style", style)
    }

    companion object {
        fun read(row: JsonObject) = with(row) {
            ArtGroup(string("name"), string("count").toInt(), flag("tag"), string("interval").toInt(),
                flag("judge"), flag("all"), !containsKey("snapshot") || flag("snapshot"), string("preset"), string("text"),
                flag("enabled"), ImageRatio.read(string("ratio")), string("style"))
        }
    }
}

internal data class Wallpaper(val picture: LibraryImage?, val style: WallpaperStyle = WallpaperStyle()) {
    fun withPicture(image: LibraryImage?): Wallpaper {
        val gradient = image?.let { EdgeGradient() }
        return Wallpaper(image, style.copy(top = gradient, bottom = gradient))
    }

    suspend fun withRolePicture(role: Role, image: LibraryImage): Wallpaper? {
        // 头像存于角色卡，只有参考图的 ID 能直接在 art_image 中复用。
        if (image !== role.avatar) return withPicture(image)
        return image.read()?.let { withPicture(LibraryImage.Bytes(it)) }
    }
}

internal data class Illustration(
    val chat: Int, val message: Int, val revision: Int, val prompt: String, val group: String = "",
    val id: String = "chat:$chat:art:${artId()}", val image: String = "", val error: String = "",
    val detail: String = "", val plugin: String = "",
    val inputs: List<LibraryImage> = emptyList(), val inputCount: Int = 0, val hasBase: Boolean = false,
    val ratio: ImageRatio = ImageRatio.Auto, val style: String = "",
    val styleInputs: List<LibraryImage> = emptyList(), val aspect: Float? = null,
    val taskId: String = id
) {
    val drawingPrompt get() = prompt.withArtStyle(style)
    val base get() = if (hasBase) inputs.firstOrNull() else null
    val references get() = if (hasBase) inputs.drop(1) else inputs
    fun missingInputs(base: LibraryImage?, refs: List<LibraryImage>) =
        (hasBase && base == null) || refs.size < inputCount - (if (hasBase) 1 else 0)

    val pending get() = image.isEmpty() && error.isEmpty()
    fun record() = ArtRecord(id, "chat", chat.toString(), image, buildJsonObject {
        put("message", message); put("revision", revision); put("prompt", prompt); put("group", group)
        put("inputCount", inputCount + styleInputs.size); put("hasBase", hasBase)
        put("error", error); put("detail", detail); put("plugin", plugin)
        put("ratio", ratio.name)
        aspect?.let { put("aspect", it) }
        if (style.isNotBlank()) put("style", style)
    }.toString())

    companion object {
        fun read(row: ArtRecord) = with(Json.parseToJsonElement(row.payload).jsonObject) {
            val error = string("error").ifEmpty { if (row.image.isEmpty()) "任务已中断" else "" }
            Illustration(row.owner.toInt(), string("message").toInt(), string("revision").toInt(), string("prompt"),
                string("group"), row.id, row.image, error, string("detail"), string("plugin"),
                inputCount = string("inputCount").toIntOrNull() ?: 0, hasBase = flag("hasBase"),
                ratio = ImageRatio.read(string("ratio")), style = string("style"),
                aspect = string("aspect").toFloatOrNull()?.takeIf { it > 0f })
        }
    }
}

/** 列表只持有图片引用。原图按需交给现有的 Coil 加载器。 */
internal class Artwork(private val store: ChatStore?) {
    var groups by mutableStateOf(listOf(ArtGroup(tag = true)))
        private set
    private val images = mutableMapOf<String, LibraryImage>()
    private val records = mutableStateMapOf<String, ArtRecord>()
    private val drawings = mutableStateMapOf<Pair<Int, Int>, List<Illustration>>()

    suspend fun restore() {
        val data = store?.loadArt() ?: return
        images.clear()
        records.clear()
        drawings.clear()
        groups = listOf(ArtGroup(tag = true))
        addRecords(data)
    }

    fun copyRecords(source: Int, target: Int) = records.values
        .filter { it.kind == "chat" && it.owner == source.toString() }
        .map { it.copy(id = "chat:$target:" + it.id.removePrefix("chat:$source:"), owner = target.toString()) }

    fun addRecords(data: List<ArtRecord>) {
        for (row in data) {
            records[row.id] = row
            when (row.kind) {
                "groups" -> groups = Json.parseToJsonElement(row.payload).jsonArray.map { ArtGroup.read(it.jsonObject) }
                "chat" -> if (row.id.startsWith("chat:${row.owner}:art:")) index(Illustration.read(row))
            }
        }
    }

    private fun put(record: ArtRecord, bytes: ByteArray? = null) {
        records[record.id] = record
        store?.saveArt(record, bytes)
    }

    private fun remove(id: String) {
        records.remove(id)
        store?.removeArt(id)
    }

    fun setRules(next: List<ArtGroup>) {
        groups = next
        put(ArtRecord("groups", "groups", "", payload = JsonArray(next.map { it.json() }).toString()))
    }

    fun lastStyle(role: String, use: ArtUse) = records["role:$role:style:$use"]?.payload.orEmpty()

    fun rememberStyle(role: String, use: ArtUse, text: String) {
        if (text == lastStyle(role, use)) return
        val id = "role:$role:style:$use"
        if (text.isBlank()) remove(id) else put(ArtRecord(id, "role", role, payload = text))
    }

    val styles by derivedStateOf {
        records.values.filter { it.kind == "style" && it.image.isEmpty() }.map { row ->
            val data = Json.parseToJsonElement(row.payload).jsonObject
            StylePreset(data.string("name"), data.string("text"), row.owner)
        }.sortedBy { it.name }
    }

    private fun samples(id: String) = records.values.filter { it.kind == "style" && it.owner == id && it.image.isNotEmpty() }
        .sortedBy { it.id.substringAfterLast(':').toInt() }

    fun stylePictures(id: String) = samples(id).map { image(it.image) }

    suspend fun saveStyle(preset: StylePreset, pictures: List<LibraryImage>) {
        val bytes = mutableMapOf<String, ByteArray>()
        val rows = pictures.mapIndexed { index, picture ->
            // 角色头像由角色卡持有，预设需要独立保存图片内容。
            val image = if (picture is LibraryImage.Stored && images[picture.id] === picture) picture.id else {
                val data = checkNotNull(picture.read()) { "无法读取画风参考图" }
                save(LibraryImage.Bytes(data)).also { bytes[it] = data }
            }
            ArtRecord("style:${preset.id}:ref:$index", "style", preset.id, image)
        } + preset.record()
        val removed = samples(preset.id).map { it.id } - rows.map { it.id }.toSet()
        replaceRefs(rows, bytes, removed)
    }

    fun renameStyle(preset: StylePreset, name: String) = put(preset.copy(name = name).record())

    fun deleteStyle(id: String) {
        replaceRefs(emptyList(), emptyMap(), samples(id).map { it.id } + "style:$id")
    }

    fun uses(preset: String, text: String? = null) = groups.filter {
        it.preset == preset && (text == null || it.text == text)
    }.joinToString("、") { it.name }

    fun image(id: String): LibraryImage = images.getOrPut(id) {
        LibraryImage.Stored(id) { store?.readArtImage(it) }
    }

    // 角色头像按角色 ID 读取，只有原头像引用仍有效时才能用于排队或重试。
    fun available(image: LibraryImage, library: LibraryData): Boolean =
        image !is LibraryImage.Stored || images[image.id] === image ||
            library.roles.any { it.id == image.id && it.avatar === image }

    private fun save(image: LibraryImage): String {
        if (image is LibraryImage.Stored) return image.id
        val id = artId()
        if (store == null) images[id] = image
        return id
    }

    // 分页历史只查停止标记，不为统计楼层读取所有消息正文。
    suspend fun floor(chat: Int, path: List<ChatMessage>): Int {
        val stopped = if (path.any { it.page != null }) store?.writer?.awaitResult {
            art().markedMessages(chat, StoppedReply).toSet()
        }.orEmpty() else emptySet()
        return path.count { !it.fromUser && it.parentId != 0 && !it.interrupted &&
            (if (it.page != null) it.id !in stopped else StoppedReply !in it.extensions) }
    }

    fun refs(id: String): ArtReferences {
        val count = records["role:$id:refs"] ?: return ArtReferences()
        return ArtReferences(List(count.payload.substringBefore(':').toInt()) { n ->
            image(records.getValue("role:$id:ref:$n").image)
        }, count.payload.endsWith(":true"))
    }

    fun setRefs(id: String, refs: ArtReferences) {
        val old = refs(id).pictures.size
        val bytes = mutableMapOf<String, ByteArray>()
        val rows = refs.pictures.mapIndexed { i, picture ->
            val image = save(picture)
            if (picture is LibraryImage.Bytes) bytes[image] = picture.data
            ArtRecord("role:$id:ref:$i", "role", id, image)
        } + ArtRecord("role:$id:refs", "role", id, payload = "${refs.pictures.size}:${refs.fallback}")
        val removed = (refs.pictures.size until old).map { "role:$id:ref:$it" }
        replaceRefs(rows, bytes, removed)
    }

    private fun replaceRefs(rows: List<ArtRecord>, bytes: Map<String, ByteArray>, removed: List<String>) {
        rows.forEach { records[it.id] = it }
        removed.forEach { records.remove(it) }
        store?.replaceArtRefs(rows, bytes, removed)
    }

    fun wallpaper(chat: Conversation, role: Boolean = false): Wallpaper? {
        val record = if (role) records["role:${chat.role.id}:wall"] else records["chat:${chat.id}:wall"]
        return record?.let { Wallpaper(it.image.takeIf(String::isNotEmpty)?.let(::image), WallpaperStyle.read(it.payload)) }
    }

    fun setWall(chat: Conversation, value: Wallpaper?, role: Boolean = false) {
        val kind = if (role) "role" else "chat"
        val owner = if (role) chat.role.id else chat.id.toString()
        val id = "$kind:$owner:wall"
        if (value == null) remove(id) else put(ArtRecord(id, kind, owner,
            value.picture?.let(::save).orEmpty(), value.style.payload()), (value.picture as? LibraryImage.Bytes)?.data)
        if (role) remove("chat:${chat.id}:wall")
    }

    fun list(chat: Int, message: Int) = drawings[chat to message].orEmpty()

    private fun index(item: Illustration) {
        val old = list(item.chat, item.message)
        val i = old.indexOfFirst { it.id == item.id }
        drawings[item.chat to item.message] = if (i == -1) old + item else old.toMutableList().apply { set(i, item) }
    }

    fun rememberAspect(item: Illustration, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val current = list(item.chat, item.message).firstOrNull { it.id == item.id && it.image == item.image } ?: return
        if (current.aspect == null) update(current.copy(aspect = width.toFloat() / height))
    }

    fun update(item: Illustration, bytes: ByteArray? = null): Illustration {
        val result = if (bytes == null) item else item.copy(image = save(LibraryImage.Bytes(bytes)), aspect = null)
        index(result)
        put(result.record(), bytes)
        return result
    }

    // 分支拆开后，多个插图记录共用一次生成结果。只在写结果和迁移记录时互斥。
    private val drawingLock = Mutex()

    fun pending(taskId: String) = drawings.values.flatMap { items ->
        items.filter { it.pending && it.taskId == taskId }
    }

    suspend fun finish(task: Illustration, bytes: ByteArray? = null, error: String = "") = drawingLock.withLock {
        val targets = pending(task.taskId)
        val first = targets.firstOrNull { it.id == task.id } ?: targets.firstOrNull() ?: throw CancellationException()
        val result = if (bytes == null) first.copy(error = error) else
            first.copy(inputs = emptyList(), styleInputs = emptyList(), inputCount = 0, hasBase = false)
        val saved = update(result, bytes)
        for (item in targets) if (item !== first) update(saved.copy(id = item.id, message = item.message))
        saved
    }

    suspend fun remapMessages(
        chat: Int, change: MessageDeletion, commit: suspend (List<ArtRecord>) -> Boolean
    ): Boolean = drawingLock.withLock {
        val copies = change.copies.flatMap { (old, copy) ->
            list(chat, old).map { item ->
                val id = if (old in change.orphans) item.id else "chat:$chat:art:${artId()}"
                item.copy(id = id, message = copy.id)
            }
        }
        val rows = copies.map { it.record() }
        if (!commit(rows)) return@withLock false
        for (id in change.orphans) forget(chat, id)
        for (row in rows) records[row.id] = row
        copies.forEach(::index)
        true
    }

    fun imageUses() = records.values.filter { it.image.isNotEmpty() }.groupBy { it.image }

    suspend fun removeImages(ids: Set<String>): Boolean {
        val removed = records.values.filter { it.image in ids }.toMutableSet()
        val updated = mutableListOf<ArtRecord>()
        // 参考图按连续下标读取，移除中间项后需要重排。
        for (owner in removed.filter { it.id.startsWith("role:${it.owner}:ref:") }.map { it.owner }.distinct()) {
            val prefix = "role:$owner:ref:"
            val count = records.getValue("role:$owner:refs")
            val rows = List(count.payload.substringBefore(':').toInt()) { records.getValue("$prefix$it") }
            val kept = rows.filterNot { it in removed }
            removed.addAll(rows)
            updated.addAll(kept.mapIndexed { index, row -> row.copy(id = "$prefix$index") })
            updated.add(count.copy(payload = "${kept.size}:${count.payload.substringAfter(':')}"))
        }
        if (store?.writer?.commit {
            val dao = art()
            for (row in removed) dao.remove(row.id)
            for (row in updated) dao.put(row)
            dao.clearUnusedImages()
        } == false) return false
        for (row in removed) {
            records.remove(row.id)
            if (row.id.startsWith("chat:${row.owner}:art:")) {
                val item = Illustration.read(row)
                val key = item.chat to item.message
                drawings[key] = drawings[key].orEmpty().filterNot { it.id == row.id }
            }
        }
        for (row in updated) records[row.id] = row
        for (id in ids) images.remove(id)
        return true
    }

    fun delete(item: Illustration) {
        drawings[item.chat to item.message] = list(item.chat, item.message) - item
        remove(item.id)
    }

    private fun forget(chat: Int, message: Int) {
        drawings.remove(chat to message)?.forEach { records.remove(it.id) }
    }

    fun forget(kind: String, id: String) {
        records.keys.removeAll { it.startsWith("$kind:$id:") }
        if (kind == "chat") drawings.keys.removeAll { it.first.toString() == id }
    }
}
