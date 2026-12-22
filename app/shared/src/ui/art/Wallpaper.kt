package io.github.kineks0_0.luminaweave.ui.art

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.Wallpaper
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.ColorRow
import io.github.kineks0_0.luminaweave.ui.settings.Swatch
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal expect fun coil3.Image.wallpaperBitmap(): ImageBitmap

internal fun ImageBitmap.edgeColor(view: IntSize, top: Boolean): Color {
    val scale = maxOf(view.width.toFloat() / width, view.height.toFloat() / height)
    val w = (view.width / scale).roundToInt().coerceIn(1, width)
    val h = (view.height / scale).roundToInt().coerceIn(1, height)
    val inset = (height - h) / 2 + h / 25
    val row = toPixelMap((width - w) / 2, if (top) inset else height - 1 - inset, w, 1)
    var red = 0f
    var green = 0f
    var blue = 0f
    for (x in 0 until w) {
        val pixel = row[x, 0]
        red += pixel.red
        green += pixel.green
        blue += pixel.blue
    }
    return Color(red / w, green / w, blue / w)
}

@Composable
internal fun WallpaperLayer(wall: Wallpaper, sampled: (Pair<Color, Color>) -> Unit) {
    val image = wall.picture ?: return
    val style = wall.style
    val sampleEdges = style.top != null || (style.bottom != null && style.bottom.color == null)
    var size by remember { mutableStateOf(IntSize.Zero) }
    var source by remember(image) { mutableStateOf<coil3.Image?>(null) }
    AsyncImage(image, "图片", LocalLibraryImages.current, Modifier.fillMaxSize().onSizeChanged { size = it },
        contentScale = ContentScale.Crop, onSuccess = { source = it.result.image })
    Box(Modifier.fillMaxSize().background(PageSurface.copy(alpha = style.shade)))
    val loaded = source ?: return
    if (sampleEdges && size.width > 0 && size.height > 0) {
        LaunchedEffect(loaded, size) {
            sampled(withContext(Dispatchers.Default) {
                val bitmap = loaded.wallpaperBitmap()
                bitmap.edgeColor(size, true) to bitmap.edgeColor(size, false)
            })
        }
    }
}

internal data class ChatBarColors(val top: Color, val bottom: Color)

internal val LocalChatBars = compositionLocalOf<ChatBarColors?> { null }

@Composable
internal fun wallpaperColors(style: WallpaperStyle?): StyleColors {
    val app = LocalStyles.current
    val dark = style?.dark ?: return app
    return remember(app, dark) { StyleColors(app.settings, dark) }
}

@Composable
internal fun chatBarColors(
    style: WallpaperStyle?, samples: Pair<Color, Color>?, surface: Color = PageSurface
): ChatBarColors {
    fun tint(edge: EdgeGradient?, sample: Color?): Color {
        if (edge == null) return surface
        return (edge.color?.let { Color(it) } ?: sample ?: surface).copy(alpha = edge.opacity)
    }
    return ChatBarColors(tint(style?.top, samples?.first), tint(style?.bottom, samples?.second))
}

private fun Color.topEdge() = copy(alpha = .94f * alpha)

internal fun lightStatusIcons(top: Color, sample: Color?, shade: Float, surface: Color): Boolean {
    val background = if (sample == null) surface else surface.copy(alpha = shade).compositeOver(sample)
    val status = top.topEdge().compositeOver(background)
    return status.contrast(Color.White) > status.contrast(Color.Black)
}

internal fun barGradient(top: Boolean, color: Color): Brush {
    val clear = color.copy(alpha = 0f)
    return if (top) Brush.verticalGradient(
        0f to color.topEdge(), .68f to color.copy(alpha = .72f * color.alpha), 1f to clear
    ) else Brush.verticalGradient(
        0f to clear, .32f to color.copy(alpha = .78f * color.alpha), 1f to color
    )
}

@Composable
internal fun WallpaperPreview(wall: Wallpaper, content: @Composable () -> Unit = {}) = LuminaTheme(wallpaperColors(wall.style)) {
    var samples by remember(wall.picture) { mutableStateOf<Pair<Color, Color>?>(null) }
    Box(Modifier.fillMaxWidth().heightIn(min = 156.dp).background(PageSurface)) {
        Box(Modifier.matchParentSize()) { WallpaperLayer(wall) { samples = it } }
        content()
        val bars = chatBarColors(wall.style, samples)
        val edge = Modifier.fillMaxWidth().height(20.dp)
        Spacer(edge.align(Alignment.TopCenter).background(Brush.verticalGradient(
            0f to bars.top.copy(alpha = bars.top.alpha * .45f), 1f to bars.top.copy(alpha = 0f)
        )))
        Spacer(edge.align(Alignment.BottomCenter).background(Brush.verticalGradient(
            0f to bars.bottom.copy(alpha = 0f), 1f to bars.bottom.copy(alpha = bars.bottom.alpha * .45f)
        )))
    }
}

@Composable
internal fun WallpaperActions(state: AppState, wall: Wallpaper, update: (Wallpaper) -> Unit, close: () -> Unit) {
    val chat = state.current
    val art = state.art
    var expanded by remember { mutableStateOf(false) }
    var chatOnly by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }
        .semantics { stateDescription = if (expanded) "已展开" else "已收起" }.heightIn(min = ItemHeight),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("渐变与应用范围", Modifier.weight(1f), style = RowTextStyle)
        Text(if (chatOnly) "仅当前会话" else "角色", style = NoteTextStyle)
        DisclosureArrow(expanded)
    }
    Expandable(expanded) {
        SwitchRow("仅设置当前会话背景", chatOnly) { chatOnly = it }
        val dark = wall.style.dark
        val mode = when (dark) { null -> 0; false -> 1; true -> 2 }
        fun theme(value: Boolean?) = update(wall.copy(style = wall.style.copy(dark = value)))
        SegmentedTabs(mode, 3f, Modifier) {
            SegmentTab("默认", dark == null) { theme(null) }
            SegmentTab("明亮", dark == false) { theme(false) }
            SegmentTab("黑暗", dark == true) { theme(true) }
        }
        GradientSettings(wall) { update(wall.copy(style = it)) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val current = art.wallpaper(chat)
        val resetRole = current == null && !chatOnly && art.wallpaper(chat, true) != null
        if (current != null || resetRole || wall != Wallpaper(null)) {
            OutlinedButton({
                if (current != null || resetRole) art.setWall(chat, null, role = resetRole)
                close()
            }) { Text("重置") }
        }
        Button({ art.setWall(chat, wall, role = !chatOnly); close() }, Modifier.weight(1f)) { Text("应用") }
    }
}

@Composable
private fun GradientSettings(wall: Wallpaper, update: (WallpaperStyle) -> Unit) {
    var expanded by remember { mutableStateOf<Boolean?>(null) }
    val style = wall.style
    for (top in listOf(true, false)) {
        val edge = if (top) style.top else style.bottom
        val open = expanded == top
        Row(Modifier.fillMaxWidth().clickable { expanded = if (open) null else top }
            .semantics { stateDescription = if (open) "已展开" else "已收起" }.heightIn(min = ItemHeight),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (top) "顶栏渐变" else "输入框渐变", Modifier.weight(1f), style = RowTextStyle)
            if (edge == null) Text("默认", style = NoteTextStyle)
            else {
                if (edge.color == null) Text("自动", style = NoteTextStyle) else Swatch(Color(edge.color))
                Text("${(edge.opacity * 100).roundToInt()}%", style = NoteTextStyle)
            }
            DisclosureArrow(open)
        }
        Expandable(open) {
            GradientEditor(wall, top, edge, update)
        }
    }
}

@Composable
private fun GradientEditor(wall: Wallpaper, top: Boolean, edge: EdgeGradient?, update: (WallpaperStyle) -> Unit) {
    val style = wall.style
    fun changed(value: EdgeGradient?) = if (top) style.copy(top = value) else style.copy(bottom = value)
    fun color(rgb: Int?) = update(changed((edge ?: EdgeGradient()).copy(color = rgb)))
    val mode = when {
        edge == null -> 0
        edge.color == null -> 1
        else -> 2
    }
    SegmentedTabs(mode, 3f, Modifier) {
        SegmentTab("默认", mode == 0) { update(changed(null)) }
        SegmentTab("自动", mode == 1, enabled = wall.picture != null) { color(null) }
        SegmentTab("手动", mode == 2) { color(edge?.color ?: Color.Black.toArgb()) }
    }
    val rgb = edge?.color
    if (rgb != null) {
        var picking by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton({ color(Color.Black.toArgb()) }) { Text("黑色") }
            TextButton({ color(Color.White.toArgb()) }) { Text("白色") }
            TextButton({ picking = true }, enabled = wall.picture != null) { Text("图片取色") }
        }
        if (picking) PickWallpaperColor(requireNotNull(wall.picture), { picking = false }) {
            color(it)
            picking = false
        }
        ColorRow("自定义颜色", rgb, Color(rgb), {
            if (it == 0 && wall.picture == null) update(changed(null)) else color(it.takeUnless { it == 0 })
        }) {
            WallpaperPreview(wall.copy(style = changed(edge.copy(color = it))))
        }
    }
    if (edge != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("不透明度", style = RowTextStyle)
        Slider(edge.opacity, { update(changed(edge.copy(opacity = it))) },
            Modifier.weight(1f).semantics { contentDescription = "渐变不透明度" })
        Text("${(edge.opacity * 100).roundToInt()}%", Modifier.widthIn(min = 44.dp), style = NoteTextStyle)
    }
}

@Composable
private fun PickWallpaperColor(image: LibraryImage, close: () -> Unit, pick: (Int) -> Unit) {
    var source by remember(image) { mutableStateOf<coil3.Image?>(null) }
    val bitmap by produceState<ImageBitmap?>(null, source) {
        value = withContext(Dispatchers.Default) { source?.wallpaperBitmap() }
    }
    AlertDialog(onDismissRequest = close, title = { Text("点按图片取色") },
        confirmButton = { TextButton(close) { Text("取消") } },
        text = {
            AsyncImage(image, "图片取色", LocalLibraryImages.current, Modifier.fillMaxWidth().pointerInput(bitmap) {
                val pixels = bitmap ?: return@pointerInput
                detectTapGestures { point ->
                    val scale = minOf(size.width.toFloat() / pixels.width, size.height.toFloat() / pixels.height)
                    val x = (point.x - size.width / 2f) / scale + pixels.width / 2f
                    val y = (point.y - size.height / 2f) / scale + pixels.height / 2f
                    if (x >= 0 && x < pixels.width && y >= 0 && y < pixels.height) {
                        pick(pixels.toPixelMap(x.toInt(), y.toInt(), 1, 1)[0, 0].copy(alpha = 1f).toArgb())
                    }
                }
            }, contentScale = ContentScale.Fit, onSuccess = { source = it.result.image })
        })
}
