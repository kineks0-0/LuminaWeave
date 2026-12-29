package io.github.kineks0_0.luminaweave.ui.art

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role as SemanticRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.data.remote.ImageFailure
import io.github.kineks0_0.luminaweave.domain.character.*
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.library.TaskModel
import io.github.kineks0_0.luminaweave.domain.llm.ImageRatio
import io.github.kineks0_0.luminaweave.platform.cropAvatar
import io.github.kineks0_0.luminaweave.ui.chat.components.message.ReasoningLabel
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.appearance.ChatSample
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*
import org.jetbrains.compose.resources.DrawableResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalArtState = staticCompositionLocalOf<AppState?> { null }

@Composable
internal fun ImageErrorDialog(message: String, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("生图失败") },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(close) { Text("关闭") } })
}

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
private fun PictureSources(title: String, local: () -> Unit, hasRole: Boolean, role: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f), style = RowTextStyle)
        if (hasRole) AssistChip(role, { Text("角色") }, leadingIcon = { Glyph(AppIcons.User, size = IconSizes.Small) })
        AssistChip(local, { Text("本地") }, leadingIcon = { Glyph(AppIcons.Upload, size = IconSizes.Small) })
    }
}

@Composable
private fun Pictures(
    pictures: List<LibraryImage>, available: List<LibraryImage> = emptyList(),
    select: (@Composable (LibraryImage) -> Unit)? = null, change: (List<LibraryImage>) -> Unit
) {
    var failed by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    if (choosing) RolePictures(available, { choosing = false }) { change(pictures + it) }
    val add = rememberCoverPicker {
        failed = it == null
        if (it != null) change(pictures + it)
    }
    PictureSources(if (pictures.isEmpty()) "参考图" else "参考图 · ${pictures.size}", add,
        available.isNotEmpty()) { choosing = true }
    if (failed) Text("无法读取图片", color = MaterialTheme.colorScheme.error)
    if (pictures.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(pictures) { index, image ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Picture(image, Modifier.size(84.dp).clip(RoundedCornerShape(PanelRadius)), fill = true)
                select?.invoke(image)
                TextButton({ change(pictures.filterIndexed { i, _ -> i != index }) }) { Text("移除") }
            }
        }
    }
}

// 输入框先滚动，外层只接住到达边界后剩下的手势。
@Composable
private fun Modifier.promptScroll() = scrollable(rememberScrollableState { it }, Orientation.Vertical)

@Composable
internal fun StyleSetting(
    state: AppState, style: StyleChoice, initial: List<LibraryImage>, available: List<LibraryImage>,
    allowInputs: Boolean = false, group: Boolean = false, change: (StyleChoice) -> Unit
) {
    var show by remember { mutableStateOf(false) }
    val label = style.text.ifBlank { if (group) "沿用角色插图画风" else "从图片提取" }
    SettingsLink("画风描述", label) { show = true }
    if (!show) return
    val library = state.library
    val models = library.configs.values.filter(state.imageTasks::canReadStyle)
    var modelId by remember {
        val preferred = listOf(state.illustrationSettings.get("styleModel"), library.models[TaskModel.Art.slot],
            library.models[TaskModel.Fast.slot], library.models[state.currentOrNull?.id ?: 0], library.defaultModel)
        mutableStateOf(preferred.firstOrNull { id -> models.any { it.id == id } } ?: models.singleOrNull()?.id)
    }
    val model = models.find { it.id == modelId }
    var draft by remember { mutableStateOf(style.copy(samples = style.samples ?: initial)) }
    val originalSamples = remember { style.preset?.let(state.art::stylePictures).orEmpty() }
    val refs = draft.samples.orEmpty()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun close() {
        // 关闭放弃文字编辑，但已确认删除的样图不能继续用于生成。
        style.preset?.let { id ->
            val removed = originalSamples.toSet() - state.art.stylePictures(id)
            val preset = state.art.styles.find { it.id == id }
            if (removed.isNotEmpty() || preset == null) change(style.copy(
                samples = style.samples.orEmpty() - removed, selected = style.selected - removed, preset = preset?.id
            ))
        }
        show = false
    }
    ArtDetail("画风描述", ::close, generation = true) {
        if (!busy) {
            StylePresets(state.art, draft) { draft = it; error = null }
            val select: (@Composable (LibraryImage) -> Unit)? = if (!allowInputs) null else { image ->
                val selected = draft.selected
                Box(Modifier.width(IntrinsicSize.Max)) {
                    CheckRow("用于图生图", image in selected) {
                        draft = draft.copy(selected = if (it) selected + image else selected - image)
                    }
                }
            }
            Pictures(refs, available.filterNot { it in refs }, select) {
                draft = draft.copy(samples = it, selected = draft.selected.intersect(it.toSet()))
                error = null
            }
        }
        if (models.isEmpty()) {
            if (refs.isNotEmpty()) Text("提取画风需要支持图片输入的聊天模型", style = NoteTextStyle)
        } else if (!busy) {
            MenuSetting("识图模型", library.modelLabel(model?.id) ?: "请选择") {
                for (option in models) Option(library.modelLabel(option.id) ?: option.modelId, option == model) {
                    modelId = option.id
                }
            }
        }
        if (models.isNotEmpty()) OutlinedButton({
            if (model != null) {
                busy = true
                error = null
                scope.launch {
                    try {
                        val text = state.imageTasks.readStyle(model, refs)
                        draft = draft.copy(text = text)
                        state.illustrationSettings.put("styleModel", model.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.artHint()
                    } finally { busy = false }
                }
            }
        }, enabled = !busy && model != null && refs.isNotEmpty()) {
            Text(if (busy) "提取中…" else "提取画风")
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        AppTextField(draft.text, { draft = draft.copy(text = it) }, Modifier.fillMaxWidth().promptScroll(), label = { Text("画风文字") },
            readOnly = busy, minLines = 3, maxLines = 6)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ change(StyleChoice("", emptyList())); show = false }, enabled = !busy) { Text("清除画风") }
            Spacer(Modifier.width(IconGap))
            PrimaryButton({
                change(draft.copy(text = draft.text.trim(), selected = if (allowInputs) draft.selected else emptySet()))
                show = false
            }, Modifier.weight(1f), enabled = !busy) { Text("使用画风") }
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
    val chat = if (avatar) null else state.currentOrNull
    val scope = rememberCoroutineScope()
    var prompt by remember {
        mutableStateOf(original?.prompt ?: message?.text ?: if (avatar) {
            "绘制角色头像，面部清晰，居中构图。\n${role.title}\n${role.bio}".trim()
        } else "绘制适合作为对话背景的场景，无文字，突出环境和氛围。")
    }
    var direct by remember { mutableStateOf(original != null) }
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
    var ratio by remember {
        mutableStateOf(original?.ratio ?: if (message == null) ImageRatio.Auto
            else ImageRatio.read(state.illustrationSettings.get("ratio")))
    }
    var rule by remember { mutableStateOf(ArtGroup()) }
    val use = when {
        avatar -> ArtUse.Avatar
        message != null -> ArtUse.Illustration
        else -> ArtUse.Background
    }
    var choice by remember(role.id, use, original?.id) {
        val samples = retry?.styleInputs?.filter { state.art.available(it, state.library) }?.ifEmpty { null }
        mutableStateOf(StyleChoice(original?.style ?: state.art.lastStyle(role.id, use), samples, samples.orEmpty().toSet()))
    }
    var preview by remember { mutableStateOf<LibraryImage.Bytes?>(null) }
    var offset by remember { mutableFloatStateOf(.5f) }
    var progress by remember { mutableStateOf<String?>(null) }
    val busy = progress != null
    var imageError by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val choose = rememberCoverPicker { if (it != null) base = it else error = "无法读取底图" }
    fun run(block: suspend () -> Unit) {
        progress = "生成中…"
        imageError = null
        error = null
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: ImageFailure) { imageError = e.message }
            catch (e: Exception) { error = e.artHint() }
            finally { progress = null }
        }
    }
    suspend fun preparePrompt() {
        progress = "整理提示词中…"
        prompt = state.imageTasks.composeForChat(checkNotNull(chat), message, rule, prompt).first.single()
        progress = "生成中…"
        direct = true
        rule = ArtGroup()
    }
    val editor: @Composable () -> Unit = {
        val result = preview
        if (result != null) {
            Picture(result, Modifier.fillMaxWidth().then(if (avatar) Modifier.aspectRatio(1f) else Modifier.height(320.dp)),
                fill = avatar, offset = offset)
            if (avatar) {
                Text("调整裁切位置", style = NoteTextStyle)
                Slider(sliderState(offset, 0f..1f), { offset = it })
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
            val model = state.library.imageModel
            val textOnly = model?.modalities?.edit == false
            val inputBase = base.takeUnless { textOnly }
            val inputRefs = if (textOnly) emptyList() else refs
            val styleInputs = if (textOnly) emptyList() else choice.extraInputs(refs, inputBase)
            val withImages = inputBase != null || inputRefs.isNotEmpty() || styleInputs.isNotEmpty()
            ImageServiceLink(state, withImages)
            RatioSetting(ratio) { ratio = it }
            ArtPromptPicker(state, rule) { selected -> rule = selected; direct = false }
            val instruction = rule.entry(state.library)?.text
            if (instruction != null) Text(instruction, style = NoteTextStyle, maxLines = 4)
            val promptLabel = if (chat != null && direct) "绘图提示词" else "画面描述"
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(promptLabel, Modifier.weight(1f), style = SubheadingStyle)
                if (chat?.memory?.chatModel != null) {
                    TextButton({ run { preparePrompt() } }, enabled = !busy && prompt.isNotBlank()) {
                        Glyph(AppIcons.Sparkle, size = IconSizes.Small, tint = LocalContentColor.current)
                        Spacer(Modifier.width(6.dp))
                        Text("整理提示词")
                    }
                }
            }
            AppTextField(prompt, { prompt = it; direct = true },
                Modifier.fillMaxWidth().promptScroll().semantics { contentDescription = promptLabel },
                readOnly = busy, minLines = 3, maxLines = 6)
            StyleSetting(state, choice, if (textOnly) listOfNotNull(base) + refs else emptyList(), rolePictures,
                allowInputs = model?.modalities?.edit == true) { choice = it }
            if (styleInputs.isNotEmpty()) {
                Text("画风参考图 · ${styleInputs.size} 张用于图生图", style = NoteTextStyle)
            }
            if (!textOnly) {
                PictureSources("底图", choose, rolePictures.isNotEmpty()) { chooseBase = true }
                base?.let {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Picture(it, Modifier.size(64.dp).clip(RoundedCornerShape(PanelRadius)), fill = true)
                        TextButton({ base = null }) { Text("移除底图") }
                    }
                }
                HorizontalDivider(color = Soft)
                Pictures(refs, rolePictures.filter { it !== base && it !in refs }) { refs = it }
            }
            val missing = !textOnly && retry?.missingInputs(inputBase, inputRefs + styleInputs) == true
            if (missing) Text("请重新选择原任务的底图或参考图", color = MaterialTheme.colorScheme.error)
            if (message != null && original == null) CountField(count, "生成数量") { count = it }
            PrimaryButton({
                val style = choice.text
                if (original == null) state.art.rememberStyle(role.id, use, style)
                if (chat != null && message != null) run {
                    if (original == null) state.illustrationSettings.put("ratio", ratio.name)
                    val previous = if (textOnly) retry?.copy(hasBase = false, inputCount = 0) else retry
                    val item = previous?.copy(prompt = prompt, ratio = ratio, style = style, styleInputs = styleInputs)
                        ?: Illustration(chat.id, message.id, message.contentRevision, prompt, ratio = ratio, style = style,
                            styleInputs = styleInputs)
                    val group = rule.copy(count = count)
                    if (direct) state.imageTasks.submit(item, inputRefs, inputBase, count)
                    else state.imageTasks.submit(item, inputRefs, inputBase, count) {
                        state.imageTasks.composeForChat(chat, message, group, item.prompt)
                    }
                    close()
                } else run {
                    val inputs = listOfNotNull(inputBase) + inputRefs + styleInputs
                    if (!avatar && !direct) preparePrompt()
                    val input = if (avatar) listOfNotNull(instruction, prompt).joinToString("\n") else prompt
                    preview = LibraryImage.Bytes(state.imageTasks.generate(input.withArtStyle(style), inputs, ratio))
                }
            }, Modifier.fillMaxWidth().height(ActionHeight), enabled = !busy && !missing && count in 1..MaxImageBatch && prompt.isNotBlank() &&
                model != null && model.modalities.supportsImage(withImages) && rule.instruction(state.library) != null) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Ink, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(progress ?: when {
                    chat != null && !direct -> "整理并生成 $count 张"
                    else -> "生成 $count 张"
                }, color = if (busy) Ink else LocalContentColor.current)
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        imageError?.let {
            if (inSheetPages) Text(it, color = MaterialTheme.colorScheme.error)
            else ImageErrorDialog(it) { imageError = null }
        }
    }
    if (avatar || message != null) ArtDetail(title, close, generation = true) { editor() }
    else {
        PanelTitle(title, close)
        Column(Modifier.fillMaxWidth().imePadding(), verticalArrangement = Arrangement.spacedBy(4.dp)) { editor() }
    }
}

@Composable
private fun RowScope.BackgroundAction(
    label: String, icon: DrawableResource, enabled: Boolean = true, selected: Boolean = false, click: () -> Unit
) {
    Column(Modifier.weight(1f).alpha(if (enabled) 1f else Opacity.DisabledTab)
        .clip(RoundedCornerShape(Radius.Sm)).background(Quiet)
        .clickable(enabled = enabled, role = SemanticRole.Button, onClick = click).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Glyph(icon)
            if (selected) Box(Modifier.align(Alignment.TopEnd).offset(x = (-4).dp, y = (-8).dp)) {
                Glyph(AppIcons.Check, "已选中", IconSizes.Small)
            }
        }
        Text(label, style = TypeScale.Caption)
    }
}

@Composable
internal fun WallpaperPanel(
    state: AppState, edit: WallpaperEdit, generate: Boolean, setGenerate: (Boolean) -> Unit, back: () -> Unit
) {
    val art = state.art
    val chat = state.current
    val role = chat.role
    val refs = art.refs(role.id)
    val pictures = refs.available(role)
    val scope = rememberCoroutineScope()
    var choosePicture by remember { mutableStateOf(false) }
    val wall = edit.wall
    var failed by remember { mutableStateOf(false) }
    fun selectPicture(image: LibraryImage) {
        choosePicture = false
        scope.launch {
            val selected = wall.withRolePicture(role, image)
            failed = selected == null
            if (selected != null) edit.wall = selected
        }
    }
    val pick = rememberCoverPicker {
        failed = it == null
        if (it != null) edit.wall = wall.withPicture(it)
    }
    val actions = rememberSaveableStateHolder()
    if (generate) {
        ArtEditor(state, role, "生成背景", refs.selected(role), close = { setGenerate(false) }) {
            failed = false
            edit.wall = wall.withPicture(it)
        }
        return
    }
    PanelTitle("对话背景", back)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val shape = RoundedCornerShape(PanelRadius)
        Box(Modifier.fillMaxWidth().clip(shape).background(PageSurface).border(1.dp, Soft, shape)) {
            WallpaperPreview(wall) {
                Box(Modifier.heightIn(min = 156.dp).padding(16.dp), contentAlignment = Alignment.Center) {
                    Column {
                        if (wall.picture != null) {
                            ReasoningLabel("已思考 3 秒", expanded = false, streaming = false)
                            Spacer(Modifier.height(Spacing.Sm.size))
                        }
                        ChatSample()
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BackgroundAction("角色", AppIcons.User, pictures.isNotEmpty()) {
                if (pictures.size == 1) selectPicture(pictures.single()) else choosePicture = true
            }
            BackgroundAction("本地", AppIcons.Upload, click = pick)
            BackgroundAction("生成", AppIcons.Sparkle) { setGenerate(true) }
            BackgroundAction("无背景", AppIcons.NoBackground, selected = wall.picture == null) {
                edit.wall = wall.withPicture(null)
                failed = false
            }
        }
        if (wall.picture != null) {
            WallpaperSlider("遮罩", "遮罩深浅", wall.style.shade) {
                edit.wall = wall.copy(style = wall.style.copy(shade = it))
            }
            if (supportsWallpaperBlur) {
                WallpaperSlider("模糊", "背景模糊", wall.style.blur) {
                    edit.wall = wall.copy(style = wall.style.copy(blur = it))
                }
            }
        }
        if (failed) Text("无法读取图片", color = MaterialTheme.colorScheme.error)
        actions.SaveableStateProvider("wallpaper") { WallpaperActions(edit, back) }
    }
    if (choosePicture) RolePictures(pictures, { choosePicture = false }, ::selectPicture)
}
