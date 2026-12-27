package io.github.kineks0_0.luminaweave.ui.components

import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.demoModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.ui.theme.AppIcons
import io.ktor.http.Url
import org.jetbrains.compose.resources.DrawableResource

// 仅供界面识别。服务商按地址和名称展示，代理下的模型优先使用自己的品牌。
internal val ChatService.icon get() = serviceIcon(name, url)

// 当前自定义服务使用 OpenAI Chat Completions 协议。
internal val chatCompletionsIcon get() = AppIcons.OpenAI

internal fun serviceIcon(name: String, url: String? = null): DrawableResource {
    val host = url?.let { Url(it).host.lowercase() }
    return brand(host) ?: brand(name.trim().lowercase()) ?: chatCompletionsIcon
}

private fun brand(value: String?) = when (value) {
    "api.deepseek.com", "deepseek", "深度求索" -> AppIcons.DeepSeek
    "api.openai.com", "openai", "chatgpt" -> AppIcons.OpenAI
    "api.anthropic.com", "anthropic" -> AppIcons.Anthropic
    "claude" -> AppIcons.Claude
    "generativelanguage.googleapis.com", "gemini", "google", "google gemini" -> AppIcons.Gemini
    "dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com", "qwen", "通义千问", "千问", "百炼" -> AppIcons.Qwen
    "openrouter.ai", "openrouter" -> AppIcons.OpenRouter
    "api.openuncensored.com", "openuncensored.com", "openuncensored" -> AppIcons.OpenUncensored
    "api.typesafe.ai", "typesafe", "jev" -> AppIcons.TypeSafe
    "api.jina.ai", "jina", "jina ai" -> AppIcons.Jina
    "api.siliconflow.cn", "api.siliconflow.com", "siliconflow", "硅基流动" -> AppIcons.SiliconCloud
    "api.moonshot.cn", "api.moonshot.ai", "moonshot", "月之暗面" -> AppIcons.Moonshot
    "kimi" -> AppIcons.Kimi
    "open.bigmodel.cn", "api.z.ai", "zhipu", "智谱", "智谱ai", "glm" -> AppIcons.Zhipu
    "ark.cn-beijing.volces.com", "doubao", "豆包", "火山方舟" -> AppIcons.Doubao
    "api.minimax.io", "api.minimaxi.com", "minimax" -> AppIcons.MiniMax
    "api.x.ai", "grok", "xai", "x.ai" -> AppIcons.Grok
    "ollama.com", "ollama" -> AppIcons.Ollama
    else -> null
}

internal fun modelIcon(id: String, fallback: DrawableResource = AppIcons.Cpu): DrawableResource {
    val family = id.trim().substringAfterLast('/').lowercase().substringBefore(':').substringBefore('-')
    return when (family) {
        "gpt", "o1", "o3", "o4" -> AppIcons.OpenAI
        "qwq", "qvq" -> AppIcons.Qwen
        "chatglm" -> AppIcons.Zhipu
        else -> brand(family.trimEnd { it.isDigit() || it == '.' }) ?: fallback
    }
}

internal fun LibraryData.modelIcon(id: String?): DrawableResource {
    if (id == demoModel.id) return AppIcons.HardDrive
    val model = configs[id] ?: return AppIcons.Cpu
    return modelIcon(model.modelId, services[model.serviceId]?.icon ?: AppIcons.Cpu)
}
