package io.github.kineks0_0.luminaweave.ui.art

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.app.plugins.imageDescriptions
import io.github.kineks0_0.luminaweave.domain.character.*
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.platform.cropAvatar
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalArtState = staticCompositionLocalOf<AppState?> { null }

@Composable
internal fun Picture(image: LibraryImage, modifier: Modifier, fill: Boolean = false, offset: Float = .5f) {
    AsyncImage(image, "图片", imageLoader = LocalLibraryImages.current, modifier = modifier,
        contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
        alignment = BiasAlignment(offset * 2 - 1, offset * 2 - 1))
}

@Composable
private fun RolePictures(pictures: List<LibraryImage>, close: () -> Unit, choose: (LibraryImage) -> Unit) {
    ArtSheet("角色图片", close) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(pictures) { index, image ->
                Picture(image, Modifier.size(112.dp).clip(RoundedCornerShape(PanelRadius))
                    .clickable(onClickLabel = "使用角色图片 ${index + 1}") { choose(image); close() }, fill = true)
            }
        }
    }
}

@Composable
private fun Pictures(pictures: List<LibraryImage>, available: List<LibraryImage> = emptyList(), change: (List<LibraryImage>) -> Unit) {
    var failed by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    if (choosing) RolePictures(available, { choosing = false }) { change(pictures + it) }
    val add = rememberCoverPicker {
        failed = it == null
        if (it != null) change(pictures + it)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("参考图 · ${pictures.size}", Modifier.weight(1f), style = SubheadingStyle)
        if (available.isNotEmpty()) TextButton({ choosing = true }) { Text("角色图片") }
        TextButton(add) { Text("本地图片") }
    }
    if (failed) Text("无法读取图片", color = MaterialTheme.colorScheme.error)
    if (pictures.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(pictures) { index, image ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Picture(image, Modifier.size(84.dp).clip(RoundedCornerShape(PanelRadius)), fill = true)
                TextButton({ change(pictures.filterIndexed { i, _ -> i != index }) }) { Text("移除") }
            }
        }
    }
}

@Composable
internal fun CharacterArt(state: AppState, draft: CharacterDraft) {
    val role = draft.role
    val refs = draft.artReferences ?: state.art.refs(role.id)
    var edit by remember { mutableStateOf(false) }
    var generate by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        TextButton({ edit = true }) { Text("角色参考图 · ${refs.pictures.size}") }
        TextButton({ generate = true }) { Text("生成头像") }
    }
    if (edit) ArtSheet("角色参考图", { edit = false }) {
        Pictures(refs.pictures) { state.characterDraft = draft.copy(artReferences = refs.copy(pictures = it)) }
        SwitchRow("无参考图时使用头像", refs.fallback) {
            state.characterDraft = draft.copy(artReferences = refs.copy(fallback = it))
        }
    }
    if (generate) ArtEditor(state, role, "生成头像", refs.selected(role), avatar = true,
        close = { generate = false }) { state.characterDraft = draft.copy(role = role.copy(avatar = it)) }
}

@Composable
internal fun ArtEditor(
    state: AppState, role: Role, title: String, initialRefs: List<LibraryImage>,
    message: ChatMessage? = null, original: Illustration? = null, avatar: Boolean = false,
    close: () -> Unit, apply: (LibraryImage) -> Unit = {}
) {
    val chat = remember(message) { if (message == null) null else state.currentOrNull }
    val scope = rememberCoroutineScope()
    var prompt by remember {
        mutableStateOf(original?.prompt ?: buildString {
            when {
                message != null -> appendLine("为下列情节绘制插图。")
                avatar -> appendLine("绘制角色头像，面部清晰，居中构图。")
                else -> appendLine("绘制适合作为对话背景的场景，无文字，突出环境和氛围。")
            }
            appendLine(role.title)
            appendLine(role.bio)
            if (!avatar) appendLine(role.scenario)
            if (message != null) append(imageDescriptions(message.text).joinToString("\n").ifEmpty { message.text })
        }.trim())
    }
    val retry = original?.takeIf { it.error.isNotBlank() }
    val rolePictures = (state.characterDraft?.takeIf { it.role.id == role.id && avatar }?.artReferences
        ?: state.art.refs(role.id)).available(role)
    var refs by remember {
        mutableStateOf(retry?.references?.filter { state.art.available(it, state.library) } ?: initialRefs)
    }
    var base by remember { mutableStateOf(retry?.base?.takeIf { state.art.available(it, state.library) }) }
    var chooseBase by remember { mutableStateOf(false) }
    if (chooseBase) RolePictures(rolePictures, { chooseBase = false }) {
        base = it
        refs = refs - it
    }
    var count by remember { mutableIntStateOf(1) }
    var rule by remember { mutableStateOf(ArtGroup()) }
    var preview by remember { mutableStateOf<LibraryImage.Bytes?>(null) }
    var offset by remember { mutableFloatStateOf(.5f) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val choose = rememberCoverPicker { if (it != null) base = it else error = "无法读取底图" }
    fun run(block: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.artHint() }
            finally { busy = false }
        }
    }
    ArtSheet(title, close) {
        val result = preview
        if (result != null) {
            Picture(result, Modifier.fillMaxWidth().then(if (avatar) Modifier.aspectRatio(1f) else Modifier.height(320.dp)),
                fill = avatar, offset = offset)
            if (avatar) {
                Text("调整裁切位置", style = NoteTextStyle)
                Slider(offset, { offset = it })
            }
            Row {
                TextButton({ preview = null }) { Text("返回修改") }
                Spacer(Modifier.weight(1f))
                Button({ run {
                    val image = if (avatar) withContext(Dispatchers.Default) {
                        LibraryImage.Bytes(cropAvatar(result.data, offset))
                    } else result
                    apply(image)
                    close()
                } }, enabled = !busy) { Text(if (avatar) "使用头像" else "使用图片") }
            }
        } else {
            val withImages = base != null || refs.isNotEmpty()
            val model = state.library.imageModel
            ImageServiceLink(state, withImages)
            ArtPromptPicker(state, rule) { selected -> rule = selected }
            val instruction = rule.entry(state.library)?.text
            if (instruction != null) Text(instruction, style = NoteTextStyle, maxLines = 4)
            AppTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("画面描述") }, minLines = 3, maxLines = 7)
            if (chat != null && message != null && chat.memory.chatModel != null) {
                TextButton({ run {
                    val model = requireNotNull(chat.memory.chatModel)
                    val service = checkNotNull(state.library.services[model.serviceId]) { "请配置聊天服务" }
                    prompt = state.imageTasks.compose(rule, false, instruction ?: DefaultArtPrompt, prompt, role,
                        model, service, null).first.single()
                    rule = ArtGroup()
                } }, enabled = !busy) { Text("用聊天模型整理提示词") }
            }
            FlowRow {
                TextButton(choose) { Text(if (base == null) "选择图生图底图" else "更换底图") }
                if (rolePictures.isNotEmpty()) TextButton({ chooseBase = true }) { Text("用角色图片作底图") }
                base?.let { Picture(it, Modifier.size(60.dp)); TextButton({ base = null }) { Text("移除") } }
            }
            Pictures(refs, rolePictures.filter { it !== base && it !in refs }) { refs = it }
            val missing = retry?.missingInputs(base, refs) == true
            if (missing) Text("请重新选择原任务的底图或参考图", color = MaterialTheme.colorScheme.error)
            if (message != null && original == null) CountField(count, "生成数量") { count = it }
            Button({
                val input = listOfNotNull(instruction, prompt).joinToString("\n")
                if (chat != null && message != null) {
                    val item = retry?.copy(prompt = input) ?: Illustration(chat.id, message.id, message.contentRevision, input)
                    state.imageTasks.submit(item, refs, base, count)
                    close()
                } else run { preview = LibraryImage.Bytes(state.imageTasks.generate(input, listOfNotNull(base) + refs)) }
            }, Modifier.fillMaxWidth(), enabled = !busy && !missing && count in 1..MaxImageBatch && prompt.isNotBlank() &&
                model != null && model.modalities.supportsImage(withImages) && rule.instruction(state.library) != null) {
                Text(if (busy) "生成中…" else "生成 $count 张")
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun ChatBackground(state: AppState, chat: Conversation) {
    val wall = state.art.wallpaper(chat) ?: state.art.wallpaper(chat, true) ?: return
    val image = wall.picture ?: return
    Picture(image, Modifier.fillMaxSize(), fill = true)
    Box(Modifier.fillMaxSize().background(PageSurface.copy(alpha = wall.shade)))
}

@Composable
internal fun WallpaperSettings(state: AppState) {
    var edit by remember { mutableStateOf(false) }
    val art = state.art
    val chat = state.current
    val current = art.wallpaper(chat)
    val inherited = art.wallpaper(chat, true)
    SettingsLink("对话背景", when {
        current != null -> if (current.picture == null) "纯色" else "本次会话"
        inherited?.picture != null -> "跟随角色"
        else -> "默认"
    }) { edit = true }
    if (!edit) return
    val role = chat.role
    val refs = art.refs(role.id)
    val pictures = refs.available(role)
    val scope = rememberCoroutineScope()
    var choosePicture by remember { mutableStateOf(false) }
    var wall by remember { mutableStateOf(current ?: inherited ?: Wallpaper(null)) }
    var generate by remember { mutableStateOf(false) }
    var roleDefault by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun selectPicture(image: LibraryImage) {
        choosePicture = false
        scope.launch {
            val selected = wall.withRolePicture(role, image)
            failed = selected == null
            if (selected != null) wall = selected
        }
    }
    val pick = rememberCoverPicker {
        failed = it == null
        if (it != null) wall = wall.copy(picture = it)
    }
    ArtSheet("对话背景", { edit = false }) {
        wall.picture?.let {
            Box(Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(PanelRadius))) {
                Picture(it, Modifier.matchParentSize(), fill = true)
                Box(Modifier.matchParentSize().background(PageSurface.copy(alpha = wall.shade)))
            }
            Text("遮罩深浅", style = NoteTextStyle)
            Slider(wall.shade, { value -> wall = wall.copy(shade = value) })
        }
        FlowRow {
            TextButton({
                if (pictures.size == 1) selectPicture(pictures.single()) else choosePicture = true
            }, enabled = pictures.isNotEmpty()) { Text("角色图片") }
            TextButton(pick) { Text("本地图片") }
            TextButton({ generate = true }) { Text("生成背景") }
            TextButton({ wall = Wallpaper(null) }) { Text("纯色") }
        }
        if (failed) Text("无法读取图片", color = MaterialTheme.colorScheme.error)
        SwitchRow("设为角色默认背景", roleDefault) { roleDefault = it }
        Row {
            if (current != null) TextButton({ art.setWall(chat, null); edit = false }) { Text("恢复角色默认") }
            Spacer(Modifier.weight(1f))
            Button({ art.setWall(chat, wall, roleDefault); edit = false }) { Text("应用") }
        }
    }
    if (choosePicture) RolePictures(pictures, { choosePicture = false }, ::selectPicture)
    if (generate) ArtEditor(state, role, "生成背景", refs.selected(role),
        close = { generate = false }) { wall = wall.copy(picture = it) }
}
