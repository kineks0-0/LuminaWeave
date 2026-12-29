package io.github.kineks0_0.luminaweave.ui.art

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.kineks0_0.luminaweave.app.Artwork
import io.github.kineks0_0.luminaweave.app.Wallpaper
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.library.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.appearance.ColorRow
import io.github.kineks0_0.luminaweave.ui.settings.appearance.Swatch
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal expect fun coil3.Image.wallpaperBitmap(): ImageBitmap

internal val supportsWallpaperBlur = BlurEffect(1f, 1f).isSupported()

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
    val blur = if (style.blur > 0f && supportsWallpaperBlur) Modifier.blur(24.dp * style.blur) else Modifier
    AsyncImage(image, "图片", LocalLibraryImages.current, Modifier.fillMaxSize().onSizeChanged { size = it }.then(blur),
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

internal class BarSource(val layer: GraphicsLayer, val blurred: GraphicsLayer?) {
    var origin by mutableStateOf(Offset.Zero)

    fun capture(offscreen: Boolean = false) = Modifier.onGloballyPositioned { origin = it.positionInRoot() }.drawWithContent {
        layer.compositingStrategy = if (offscreen) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        layer.record { this@drawWithContent.drawContent() }
        // 提示共用壁纸的模糊层，不采集聊天列表或内嵌网页。
        blurred?.let {
            val radius = 9.dp.toPx()
            it.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
            it.record { drawLayer(layer) }
        }
        drawLayer(layer)
    }
}

@Composable
internal fun rememberBarSource(blurredCopy: Boolean = false): BarSource? {
    if (!supportsWallpaperBlur) return null
    val layer = rememberGraphicsLayer()
    val blurred = if (blurredCopy) rememberGraphicsLayer() else null
    return remember(layer, blurred) { BarSource(layer, blurred) }
}

@Composable
internal fun Modifier.barBackdrop(
    top: Boolean, bars: ChatBarColors, source: BarSource?, preview: Boolean = false
): Modifier {
    val color = if (top) bars.top else bars.bottom
    val blur = if (top) bars.topBlur else bars.bottomBlur
    fun brush(tint: Color): Brush {
        if (!preview) return barGradient(top, tint)
        val edge = tint.copy(alpha = tint.alpha * .45f)
        val clear = tint.copy(alpha = 0f)
        return Brush.verticalGradient(if (top) listOf(edge, clear) else listOf(clear, edge))
    }
    val gradient = brush(color)
    if (source == null || blur == 0f) return background(gradient)
    val mask = brush(Color.Black.copy(alpha = blur))
    val surface = PageSurface
    val blurred = rememberGraphicsLayer()
    val masked = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { origin = it.positionInRoot() }.drawWithContent {
        val radius = 12.dp.toPx()
        blurred.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
        blurred.record {
            fun paint(input: BarSource) {
                val offset = input.origin - origin
                translate(offset.x, offset.y) { drawLayer(input.layer) }
            }
            drawRect(surface)
            bars.wallpaper?.let { paint(it) }
            paint(source)
        }
        masked.compositingStrategy = CompositingStrategy.Offscreen
        masked.record {
            drawLayer(blurred)
            drawRect(mask, blendMode = BlendMode.DstIn)
        }
        // 复用模糊层，将混合权重从 a 提高到 1 - (1 - a)²，保留透明边界。
        repeat(2) { drawLayer(masked) }
        drawRect(gradient)
        drawContent()
    }
}

internal data class ChatBarColors(
    val top: Color, val bottom: Color, val topBlur: Float, val bottomBlur: Float,
    val wallpaper: BarSource? = null, val hintStyle: HintStyle? = null
)

internal val LocalChatBars = compositionLocalOf<ChatBarColors?> { null }

@Composable
internal fun ChatBarColors.withWallpaper(wall: Wallpaper?): ChatBarColors {
    if (wall?.picture == null) return this
    val style = wall.style.hintStyle.takeUnless { it == HintStyle.Default }
    val glass = style == HintStyle.Light || style == HintStyle.Dark
    return copy(wallpaper = rememberBarSource(blurredCopy = glass), hintStyle = style)
}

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
    return ChatBarColors(tint(style?.top, samples?.first), tint(style?.bottom, samples?.second),
        style?.topBlur ?: 1f, style?.bottomBlur ?: 1f)
}

private fun Color.topEdge() = copy(alpha = .94f * alpha)

internal fun lightStatusIcons(top: Color, sample: Color?, shade: Float, surface: Color): Boolean {
    val background = if (sample == null) surface else surface.copy(alpha = shade).compositeOver(sample)
    val status = top.topEdge().compositeOver(background)
    return status.contrast(Color.White) > status.contrast(Color.Black)
}

private fun barGradient(top: Boolean, color: Color): Brush {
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
    Box(Modifier.fillMaxWidth().background(PageSurface)) {
        val source = rememberBarSource()
        val bars = chatBarColors(wall.style, samples).withWallpaper(wall)
        Box(Modifier.fillMaxWidth().heightIn(min = 156.dp).then(source?.capture() ?: Modifier)) {
            Box(Modifier.matchParentSize().then(bars.wallpaper?.capture() ?: Modifier)) {
                WallpaperLayer(wall) { samples = it }
            }
            CompositionLocalProvider(LocalChatBars provides bars, content = content)
        }
        val edge = Modifier.fillMaxWidth().height(20.dp)
        Spacer(edge.align(Alignment.TopCenter).barBackdrop(true, bars, source, preview = true))
        Spacer(edge.align(Alignment.BottomCenter).barBackdrop(false, bars, source, preview = true))
    }
}

internal class WallpaperEdit(private val art: Artwork, private val chat: Conversation) {
    private val current = art.wallpaper(chat)
    private val inherited = art.wallpaper(chat, role = true)
    private val initial = current ?: inherited ?: Wallpaper(null)
    var wall by mutableStateOf(initial)
    var chatOnly by mutableStateOf(current != null)
    var previewing by mutableStateOf(false)
    private var reset = false

    private val resetRole get() = current == null && !chatOnly && inherited != null
    val canReset get() = current != null || resetRole || wall != Wallpaper(null)

    fun reset() {
        reset = true
    }

    fun save() {
        if (reset) {
            if (current != null || resetRole) art.setWall(chat, null, role = resetRole)
        } else if (wall != initial || chatOnly != (current != null)) {
            art.setWall(chat, wall, role = !chatOnly)
        }
    }
}

@Composable
internal fun WallpaperActions(edit: WallpaperEdit, close: () -> Unit) {
    val wall = edit.wall
    fun update(value: Wallpaper) { edit.wall = value }
    var expanded by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }
        .semantics { stateDescription = if (expanded) "已展开" else "已收起" }.heightIn(min = ItemHeight),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("渐变与应用范围", Modifier.weight(1f), style = RowTextStyle)
        Text(if (edit.chatOnly) "仅当前会话" else "角色", style = NoteTextStyle)
        DisclosureArrow(expanded)
    }
    Expandable(expanded) {
        SwitchRow("仅设置当前会话背景", edit.chatOnly) { edit.chatOnly = it }
        val dark = wall.style.dark
        val mode = when (dark) { null -> 0; false -> 1; true -> 2 }
        fun theme(value: Boolean?) = update(wall.copy(style = wall.style.copy(dark = value)))
        SegmentedTabs(mode, 3f, Modifier) {
            SegmentTab("默认", dark == null) { theme(null) }
            SegmentTab("明亮", dark == false) { theme(false) }
            SegmentTab("黑暗", dark == true) { theme(true) }
        }
        if (wall.picture != null) {
            Text("提示样式", Modifier.padding(top = Spacing.Md.size, bottom = Spacing.Sm.size), style = RowTextStyle)
            val hint = wall.style.hintStyle
            fun choose(style: HintStyle) = update(wall.copy(style = wall.style.copy(hintStyle = style)))
            BoxWithConstraints {
                val labelSize = with(LocalDensity.current) { TypeScale.Label.fontSize.toDp() }
                val glass = if (maxWidth / 4 < labelSize * 5 + Spacing.Md.size) "磨砂" else "毛玻璃"
                SegmentedTabs(hint.ordinal, 4f, Modifier) {
                    SegmentTab("默认", hint == HintStyle.Default) { choose(HintStyle.Default) }
                    SegmentTab("浅色$glass", hint == HintStyle.Light) { choose(HintStyle.Light) }
                    SegmentTab("深色$glass", hint == HintStyle.Dark) { choose(HintStyle.Dark) }
                    SegmentTab("白字阴影", hint == HintStyle.Shadow) { choose(HintStyle.Shadow) }
                }
            }
        }
        GradientSettings(wall) { update(wall.copy(style = it)) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (edit.canReset) {
            OutlinedButton({
                edit.reset()
                close()
            }) { Text("重置") }
        }
        Button({ edit.previewing = true }, Modifier.weight(1f)) { Text("预览") }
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
    val surface = wallpaperColors(style).page
    WallpaperSlider("不透明度", "渐变不透明度", edge?.opacity ?: 1f) {
        val current = edge ?: EdgeGradient(surface.toArgb())
        update(changed(current.copy(opacity = it)))
    }
    if (supportsWallpaperBlur) {
        WallpaperSlider("模糊", "渐变模糊", if (top) style.topBlur else style.bottomBlur) {
            update(if (top) style.copy(topBlur = it) else style.copy(bottomBlur = it))
        }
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
}

@Composable
internal fun WallpaperSlider(label: String, description: String, value: Float, update: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.Md.size)) {
        Text(label, Modifier.widthIn(min = 64.dp), style = RowTextStyle)
        Slider(sliderState(value, 0f..1f), update, Modifier.weight(1f).semantics { contentDescription = description })
        Text("${(value * 100).roundToInt()}%", Modifier.widthIn(min = 44.dp), style = NoteTextStyle, textAlign = TextAlign.End)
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
