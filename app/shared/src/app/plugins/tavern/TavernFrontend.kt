package io.github.kineks0_0.luminaweave.app.plugins.tavern

import com.dokar.quickjs.binding.function
import io.github.kineks0_0.luminaweave.app.plugins.runScript
import io.github.kineks0_0.luminaweave.data.local.render.RenderStore
import io.github.kineks0_0.luminaweave.data.local.render.signature
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.web.TavernPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** 仅传入当前回复的显示文本。页面外的叙述由宿主按原始区间截取。 */
internal suspend fun PluginPackage.tavernPages(
    text: String, source: String, store: RenderStore? = null, chat: Int = 0, message: ChatMessage? = null,
    onDiskHit: () -> Unit = {}
): List<TavernPage> = withContext(Dispatchers.Default) {
    require(tavernPages)
    // 脚本替换的页面不读写识别缓存，仍需同一份签名校验高度和面板。
    val signature = if (message != null) signature(text) else null
    if (store != null && message != null && signature != null) {
        store.pages(chat, message.id, signature)?.let { saved ->
            runCatching { decodePages(saved, text, signature) }.getOrNull()?.let {
                onDiskHit()
                return@withContext it
            }
        }
    }
    // 同一回复内的网页通常共用整份助手脚本，只跨 QuickJS 边界和写入缓存一次。
    val result = runScript(source, """
        if (typeof pages !== "function") throw new Error("未注册酒馆网页适配回调。")
        const list = await pages(displayText())
        const helper = list[0]?.helper
        JSON.stringify(list.length > 1 && helper && list.every(page => page.helper === helper)
            ? { helper, pages: list.map(({start, end, html}) => ({start, end, html})) }
            : list)
    """) { function("displayText") { text } }
    decodePages(result, text, signature).also {
        if (store != null && message != null && signature != null) store.save(chat, message, "pages", signature, result)
    }
}

private fun decodePages(result: String, text: String, signature: String?): List<TavernPage> {
    val value = Json.parseToJsonElement(result)
    val shared = value as? JsonObject
    val helper = shared?.getValue("helper")?.jsonPrimitive?.content
    var cursor = 0
    return (shared?.getValue("pages") ?: value).jsonArray.map {
        val page = it.jsonObject
        val start = page.getValue("start").jsonPrimitive.int
        val end = page.getValue("end").jsonPrimitive.int
        val html = page.getValue("html").jsonPrimitive
        require(start >= cursor && start < end && end <= text.length && html.isString && html.content.isNotBlank()) {
            "网页片段或位置无效。"
        }
        cursor = end
        TavernPage(start until end, html.content, helper ?: page["helper"]?.jsonPrimitive?.content, sourceSignature = signature)
    }
}
