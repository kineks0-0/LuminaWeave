package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.platform.FileKind
import io.github.kineks0_0.luminaweave.platform.rememberFilePicker
import io.github.kineks0_0.luminaweave.ui.art.wallpaperBitmap
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.math.roundToInt
import kotlinx.coroutines.*

@Composable
internal expect fun AvatarCropDialog(dismiss: () -> Unit, content: @Composable (fullscreen: Boolean) -> Unit)

internal expect fun ImageBitmap.avatarPng(crop: IntRect, original: ByteArray? = null): ByteArray

internal fun IntRect.inOriginal(preview: IntSize, width: Int, height: Int): IntRect =
    avatarBounds(width, height, minOf(preview.width, preview.height).toFloat() / this.width,
        Offset((left + right) * .5f * width / preview.width, (top + bottom) * .5f * height / preview.height))

private class AvatarSelection(val image: LibraryImage.Bytes, val bitmap: ImageBitmap, val sampled: Boolean)

@Composable
internal fun rememberAvatarPicker(onImage: (LibraryImage?) -> Unit): () -> Unit {
    val images = LocalLibraryImages.current
    val context = LocalPlatformContext.current
    val scope = rememberCoroutineScope()
    val callback by rememberUpdatedState(onImage)
    var reading by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<AvatarSelection?>(null) }
    val selection = pending
    if (reading || selection != null) {
        var saving by remember { mutableStateOf(false) }
        val dismiss = { if (!reading && !saving) pending = null }
        AvatarCropDialog(dismiss) { fullscreen ->
            val dialogScope = rememberCoroutineScope()
            if (selection == null) {
                val area = if (fullscreen) Modifier.fillMaxSize().background(PageSurface) else Modifier
                Box(area, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else AvatarCrop(selection.bitmap, dismiss, fullscreen, saving) { crop ->
                if (crop == null) {
                    callback(selection.image)
                    pending = null
                } else if (!saving) {
                    saving = true
                    dialogScope.launch {
                        val result = withContext(Dispatchers.Default) {
                            val source = if (selection.sampled) selection.image.data else null
                            runCatching { LibraryImage.Bytes(selection.bitmap.avatarPng(crop, source)) }.getOrNull()
                        }
                        callback(result)
                        pending = null
                    }
                }
            }
        }
    }
    return rememberFilePicker(FileKind.Avatar, onReading = { reading = true }) { bytes ->
        scope.launch {
            try {
                val image = bytes?.let(LibraryImage::Bytes)
                val result = image?.let { images.execute(ImageRequest.Builder(context).data(it).size(2048).build()) }
                if (image != null && result is SuccessResult) {
                    val bitmap = withContext(Dispatchers.Default) { result.image.wallpaperBitmap() }
                    pending = AvatarSelection(image, bitmap, result.isSampled)
                } else callback(null)
            } finally {
                reading = false
            }
        }
    }
}

internal fun avatarBounds(width: Int, height: Int, zoom: Float, center: Offset): IntRect {
    val side = (minOf(width, height) / zoom).roundToInt().coerceAtLeast(1)
    val left = (center.x - side / 2f).roundToInt().coerceIn(0, width - side)
    val top = (center.y - side / 2f).roundToInt().coerceIn(0, height - side)
    return IntRect(left, top, left + side, top + side)
}

internal fun cropCenter(
    image: IntSize, center: Offset, oldZoom: Float, zoom: Float,
    anchor: Offset = Offset.Zero, pan: Offset = Offset.Zero
): Offset {
    // 手势中心和位移按裁剪框边长归一化，保持两指之间的图像位置不变。
    val side = minOf(image.width, image.height).toFloat()
    val next = center + anchor * (side / oldZoom) - (anchor + pan) * (side / zoom)
    val half = side / zoom / 2
    return Offset(next.x.coerceIn(half, image.width - half), next.y.coerceIn(half, image.height - half))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AvatarCrop(
    bitmap: ImageBitmap, dismiss: () -> Unit, fullscreen: Boolean = false, saving: Boolean = false,
    apply: (IntRect?) -> Unit
) {
    val image = IntSize(bitmap.width, bitmap.height)
    val middle = Offset(image.width / 2f, image.height / 2f)
    var center by remember(bitmap) { mutableStateOf(middle) }
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    val scope = rememberCoroutineScope()
    var transition by remember(bitmap) { mutableStateOf<Job?>(null) }
    var targetZoom by remember(bitmap) { mutableFloatStateOf(1f) }
    val crop = avatarBounds(image.width, image.height, zoom, center)
    fun adjust(scale: Float, anchor: Offset = Offset.Zero, pan: Offset = Offset.Zero) {
        transition?.cancel()
        val next = scale.coerceIn(1f, 3f)
        targetZoom = next
        center = cropCenter(image, center, zoom, next, anchor, pan)
        zoom = next
    }
    fun animateZoom(target: Float, anchor: Offset = Offset.Zero) {
        transition?.cancel()
        targetZoom = target
        val start = zoom
        val from = center
        val to = if (target == 1f) middle else cropCenter(image, from, start, target, anchor)
        transition = scope.launch {
            animate(0f, 1f, animationSpec = tween(TransitionMillis, easing = MotionEasing)) { progress, _ ->
                zoom = start + (target - start) * progress
                // 在屏幕坐标下插值，缩放过程中双击位置下的像素保持不动。
                center = from + (to - from) * (progress * target / zoom)
            }
            zoom = target
            center = to
        }
    }
    val frame = if (fullscreen) .92f else .86f
    fun IntSize.anchor(point: Offset): Offset {
        val edge = minOf(width, height) * frame
        return (point - Offset(width / 2f, height / 2f)) / edge
    }
    var adjusting by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val moves = remember {
        mapOf(Key.DirectionLeft to ("左移" to Offset(-1f, 0f)), Key.DirectionRight to ("右移" to Offset(1f, 0f)),
            Key.DirectionUp to ("上移" to Offset(0f, -1f)), Key.DirectionDown to ("下移" to Offset(0f, 1f)))
    }
    val picture: @Composable () -> Unit = {
        val area = if (fullscreen) Modifier.fillMaxSize() else Modifier.aspectRatio(1f)
        val focusColor = MaterialTheme.colorScheme.primary
        Canvas(area.clip(RoundedCornerShape(16.dp)).background(Color(0xff181818))
            .semantics {
                contentDescription = "头像取景区域"
                if (!saving) customActions = moves.values.map { (label, delta) ->
                    CustomAccessibilityAction(label) { adjust(zoom, pan = delta * .05f); true }
                }
            }
            .onKeyEvent {
                val direction = moves[it.key]?.second ?: return@onKeyEvent false
                if (it.type != KeyEventType.KeyDown || saving) return@onKeyEvent false
                adjust(zoom, pan = direction * .01f)
                true
            }
            .onFocusChanged { focused = it.isFocused }
            .focusable(!saving)
            .pointerInput(saving) {
                if (!saving) try {
                    awaitPointerEventScope {
                        while (true) adjusting = awaitPointerEvent().changes.any { it.pressed }
                    }
                } finally {
                    adjusting = false
                }
            }
            .pointerInput(bitmap, saving, frame) {
                if (!saving) detectTapGestures(onDoubleTap = { point ->
                    val next = when {
                        targetZoom < 2f -> 2f
                        targetZoom < 3f -> 3f
                        else -> 1f
                    }
                    animateZoom(next, size.anchor(point))
                })
            }
            .pointerInput(bitmap, saving, frame) {
                if (!saving) detectTransformGestures { centroid, pan, factor, _ ->
                    val edge = minOf(size.width, size.height) * frame
                    adjust(zoom * factor, size.anchor(centroid), pan / edge)
                }
            }) {
            val side = size.minDimension * frame
            val left = (size.width - side) / 2
            val top = (size.height - side) / 2
            val scale = side / crop.width
            val origin = IntOffset((left - crop.left * scale).roundToInt(), (top - crop.top * scale).roundToInt())
            val scaled = IntSize((bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt())
            drawImage(bitmap, dstOffset = origin, dstSize = scaled)
            clipRect(left, top, left + side, top + side, ClipOp.Difference) {
                drawRect(Color.Black.copy(alpha = .5f), origin.toOffset(), scaled.toSize())
            }
            drawRect(Color.Black.copy(alpha = .4f), Offset(left, top), Size(side, side), style = Stroke(3.dp.toPx()))
            drawRect(if (focused) focusColor else Color.White, Offset(left, top), Size(side, side),
                style = Stroke(if (focused) 3.dp.toPx() else 1.dp.toPx()))
            val corner = 16.dp.toPx()
            for (x in listOf(left, left + side)) for (y in listOf(top, top + side)) {
                val start = Offset(x, y)
                drawLine(Color.White, start, Offset(x + if (x == left) corner else -corner, y), 3.dp.toPx())
                drawLine(Color.White, start, Offset(x, y + if (y == top) corner else -corner), 3.dp.toPx())
            }
            if (adjusting || focused) for (i in 1..2) {
                val p = side * i / 3
                val line = Color.White.copy(alpha = .45f)
                drawLine(line, Offset(left + p, top), Offset(left + p, top + side))
                drawLine(line, Offset(left, top + p), Offset(left + side, top + p))
            }
        }
    }
    val controls: @Composable () -> Unit = {
        val percent = "${(zoom * 100).roundToInt()}%"
        Row(Modifier.padding(vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Canvas(Modifier.size(56.dp).clip(CircleShape)) {
                drawImage(bitmap, srcOffset = crop.topLeft, srcSize = crop.size, dstSize = size.toIntSize())
            }
            Slider(zoom, { adjusting = true; adjust(it) }, enabled = !saving, valueRange = 1f..3f,
                onValueChangeFinished = { adjusting = false },
                modifier = Modifier.weight(1f).heightIn(min = TouchTarget).semantics {
                    contentDescription = "缩放"
                    stateDescription = percent
                },
                thumb = { Spacer(Modifier.size(20.dp).background(Ink, CircleShape)) },
                track = {
                    Box(Modifier.fillMaxWidth().height(5.dp).background(Ink.copy(alpha = .19f), CircleShape)) {
                        Spacer(Modifier.fillMaxWidth((zoom - 1f) / 2).fillMaxHeight().background(Ink, CircleShape))
                    }
                })
            Text(percent)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val button = Modifier.weight(1f).heightIn(min = TouchTarget)
            val padding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
            PrimaryButton({ apply(null) }, button, enabled = !saving, contentPadding = padding, background = Soft) {
                Text("使用原图")
            }
            PrimaryButton({ transition?.cancel(); apply(crop) }, button, enabled = !saving, contentPadding = padding, background = Ink) {
                if (saving) CircularProgressIndicator(Modifier.size(18.dp).semantics { contentDescription = "正在裁剪" }, color = Ink, strokeWidth = 2.dp)
                else Text("完成")
            }
        }
    }
    Surface(if (fullscreen) Modifier.fillMaxSize() else Modifier.padding(12.dp).widthIn(max = 420.dp).fillMaxWidth(),
        shape = if (fullscreen) RectangleShape else RoundedCornerShape(24.dp), color = PageSurface) {
        val insets = if (fullscreen) Modifier.safeDrawingPadding() else Modifier
        Column(insets.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                TextButton(dismiss, enabled = !saving, colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text("取消") }
                Text("裁剪头像", style = SheetTitleStyle)
                TextButton({ animateZoom(1f) }, enabled = !saving && (zoom != 1f || center != middle),
                    colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text("重置") }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = fullscreen)) {
                if (fullscreen && maxWidth >= 500.dp && maxWidth > maxHeight) {
                    Row(Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { picture() }
                        Column(Modifier.fillMaxWidth(.46f)) { controls() }
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.weight(1f, fill = fullscreen).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            picture()
                        }
                        controls()
                    }
                }
            }
        }
    }
}
