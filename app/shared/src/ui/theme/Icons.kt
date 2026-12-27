package io.github.kineks0_0.luminaweave.ui.theme

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Density
import io.github.kineks0_0.luminaweave.resources.*
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.decodeToImageVector
import org.jetbrains.compose.resources.getDrawableResourceBytes
import org.jetbrains.compose.resources.getSystemResourceEnvironment
import java.util.concurrent.ConcurrentHashMap

internal object AppIcons {
    private val labels = mutableMapOf<DrawableResource, String>()

    private fun icon(label: String, asset: DrawableResource) = asset.also { labels[it] = label }

    val Chat = icon("聊天", Res.drawable.ic_message_circle_more)
    val ChatSelected = icon("聊天选中", Res.drawable.ic_chat_selected)
    val List = icon("列表", Res.drawable.ic_list)
    val ListChecks = icon("多选", Res.drawable.ic_list_checks)
    val Book = icon("资料库", Res.drawable.ic_book_open)
    val Settings = icon("设置", Res.drawable.ic_settings)
    val Menu = icon("侧边栏", Res.drawable.ic_equal)
    val Grid = icon("网格", Res.drawable.ic_grid)
    val Backpack = icon("背包", Res.drawable.ic_backpack)
    val Search = icon("搜索", Res.drawable.ic_search)
    val Close = icon("清空", Res.drawable.ic_close)
    val ChevronLeft = icon("向左", Res.drawable.ic_chevron_left)
    val ChevronRight = icon("向右", Res.drawable.ic_chevron_right)
    val ChevronDown = icon("向下", Res.drawable.ic_chevron_down)
    val ExpandEditor = icon("展开编辑", Res.drawable.ic_expand_editor)
    val ChatOptions = icon("会话选项", Res.drawable.ic_chat_options)
    val Expand = icon("全屏", Res.drawable.ic_expand)

    val Plus = icon("添加", Res.drawable.ic_plus)
    val Minus = icon("减少", Res.drawable.ic_minus)
    val NoBackground = icon("无背景", Res.drawable.ic_circle_slash)
    val Check = icon("勾选", Res.drawable.ic_check)
    val More = icon("更多", Res.drawable.ic_ellipsis)
    val Edit = icon("编辑", Res.drawable.ic_edit)
    val Warning = icon("不支持", Res.drawable.ic_triangle_alert)
    val Lock = icon("锁定", Res.drawable.ic_lock)
    val ReadOnly = icon("只读", Res.drawable.ic_pencil_off)
    val Copy = icon("复制", Res.drawable.ic_copy)
    val Delete = icon("删除", Res.drawable.ic_trash)
    val Pin = icon("置顶", Res.drawable.ic_pin)
    val Upload = icon("导入", Res.drawable.ic_upload)
    val Export = icon("导出", Res.drawable.ic_export)
    val Camera = icon("相机", Res.drawable.ic_camera)
    val Retry = icon("重试", Res.drawable.ic_retry)

    val Send = icon("发送", Res.drawable.ic_arrow_up)
    val Stop = icon("停止生成", Res.drawable.ic_stop)
    val Rewind = icon("回到这里", Res.drawable.ic_rewind)
    val Branch = icon("分支", Res.drawable.ic_branch)
    val Document = icon("文档", Res.drawable.ic_file_text)
    val Folder = icon("文件夹", Res.drawable.ic_folder)
    val Sliders = icon("选项", Res.drawable.ic_sliders_horizontal)
    val Sparkle = icon("助手", Res.drawable.ic_sparkle)
    val User = icon("身份", Res.drawable.ic_user_round)
    val Cpu = icon("模型", Res.drawable.ic_cpu)
    val HardDrive = icon("本地模型", Res.drawable.ic_hard_drive)

    val Anthropic = icon("Anthropic", Res.drawable.brand_anthropic)
    val Claude = icon("Claude", Res.drawable.brand_claude)
    val DeepSeek = icon("DeepSeek", Res.drawable.brand_deepseek)
    val Doubao = icon("豆包", Res.drawable.brand_doubao)
    val Gemini = icon("Gemini", Res.drawable.brand_gemini)
    val Grok = icon("Grok", Res.drawable.brand_grok)
    val Jina = icon("Jina", Res.drawable.brand_jina)
    val Kimi = icon("Kimi", Res.drawable.brand_kimi)
    val MiniMax = icon("MiniMax", Res.drawable.brand_minimax)
    val Moonshot = icon("Moonshot", Res.drawable.brand_moonshot)
    val Ollama = icon("Ollama", Res.drawable.brand_ollama)
    val OpenAI = icon("OpenAI", Res.drawable.brand_openai)
    val OpenRouter = icon("OpenRouter", Res.drawable.brand_openrouter)
    val OpenUncensored = icon("OpenUncensored", Res.drawable.brand_openuncensored)
    val Qwen = icon("通义千问", Res.drawable.brand_qwen)
    val SiliconCloud = icon("硅基流动", Res.drawable.brand_siliconcloud)
    val TypeSafe = icon("TypeSafe", Res.drawable.brand_typesafe)
    val Zhipu = icon("智谱", Res.drawable.brand_zhipu)
    val LuminaWeave = icon("LuminaWeave", Res.drawable.brand_luminaweave)
    val Compose = icon("Compose", Res.drawable.compose_multiplatform)
    val colorLogos = setOf(Claude, DeepSeek, Gemini, OpenUncensored, Qwen, SiliconCloud, Zhipu, Compose, LuminaWeave)

    // 首屏图标均为固定 dp 尺寸的 XML。按使用顺序解析，界面无需等待预加载完成。
    private val vectors = ConcurrentHashMap<DrawableResource, ImageVector>()

    suspend fun preload(density: Density) {
        val environment = getSystemResourceEnvironment()
        for (icon in listOf(Chat, List, Book, Settings, Menu, Document, More, ChatOptions, Send, Branch, Search, ChevronRight,
            Upload, Plus, Grid, ChevronDown)) {
            if (!vectors.containsKey(icon)) {
                vectors[icon] = getDrawableResourceBytes(environment, icon).decodeToImageVector(density)
            }
        }
    }

    fun vector(icon: DrawableResource) = vectors[icon]

    val interfaceIcons by lazy { collect { it.startsWith("ic_") } }
    val brands by lazy { collect { it.startsWith("brand_") || it == "compose_multiplatform" } }

    private fun collect(include: (String) -> Boolean) =
        Res.allDrawableResources.filterKeys(include).map { (name, asset) ->
            (labels[asset] ?: name) to asset
        }
}
