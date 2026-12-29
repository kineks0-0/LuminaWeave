package io.github.kineks0_0.luminaweave.app.chat

import androidx.compose.runtime.Composable
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.harbor
import io.github.kineks0_0.luminaweave.app.plugins.PluginContext
import io.github.kineks0_0.luminaweave.app.plugins.generateSummaries
import io.github.kineks0_0.luminaweave.app.plugins.request.replyImages
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernFrames
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.variableKey
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.withVariableCommands
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.regex.RegexScript
import io.github.kineks0_0.luminaweave.domain.summary.recent
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.sdk.*
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class MessageContextTest {
    private val card = "```openui-lang\nroot = Text(\"选地点\")\n```"
    private val caption = "候选依次为河岸、山顶、游船，尚未选择。"
    private val owner = "plugin:${CardCaptions.id}"
    private val data = """{"cards":["$caption"]}"""
    private val model = ChatModel("test", "s", "chat", 8192, 1024)
    private val service = ChatService("s", "测试", "http://localhost", "")
    private val calls = mutableListOf<List<PromptPart>>()
    private val client = object : ChatClient {
        override suspend fun models(service: ChatService) = emptyList<ListedModel>()
        override suspend fun stream(service: ChatService, model: ChatModel, parts: List<PromptPart>, retries: Int,
            onSent: () -> Unit, onText: (String) -> Unit, effort: Effort?, onReasoning: ((String) -> Unit)?): Int? {
            calls.add(parts)
            onSent()
            if (parts.first().source == "单条摘要") onText(buildJsonObject {
                for (part in parts.drop(1)) {
                    val id = part.text.substringAfter('[').substringBefore(']')
                    put(id, "进展$id")
                }
            }.toString())
            else "<lw-reply>请看\n$card\n继续。</lw-reply><lw-plugin id=\"${CardCaptions.id}\">$data</lw-plugin>"
                .chunked(2).forEach(onText)
            return null
        }
    }

    @Test fun fiveStagesUseTheUnopenedMessageAndAppliedVariableFrames() {
        val state = AppState(false)
        val update = "<UpdateVariable>_.set('x',1)</UpdateVariable>"
        val text = "{{setvar::place::东码头}}{{getvar::place}}<状态>只展示</状态>\n$card\n请选。$update"
        val message = ChatMessage(1, 0, false, text, extensions = mapOf(owner to MessageExtension(0, data))).withVariableCommands()
        val branch = Branch(1, listOf(message, ChatMessage(2, 1, true, "第二个")))
        branch.tavernFrames = TavernFrames(applied = mapOf(message.variableKey to listOf(update)))
        val chat = state.createChat(Role.Assistant, "测试", "", listOf(branch))
        state.library.globalScripts = listOf(
            RegexScript(find = "东码头", replace = "⚓", markdownOnly = true),
            RegexScript(find = "<状态>.*?</状态>", promptOnly = true))
        val session = state.plugins.native.session(LongTermMemory, chat, branch, chat.messages)
        assertEquals(text, session.message(0).text)
        assertEquals(text, session.message(0, MessageStage.Raw).text)
        assertTrue(session.message(0, MessageStage.Expanded).text.startsWith("东码头<状态>"))
        assertTrue(session.message(0, MessageStage.Display).text.startsWith("⚓<状态>"))
        val prompt = session.message(0, MessageStage.Prompt).text
        assertTrue("东码头" in prompt && card in prompt && "只展示" !in prompt && update !in prompt)
        val compact = session.message(0, MessageStage.Compact)
        assertEquals("东码头\n$caption\n请选。", compact.text)
        assertTrue(compact.extensions.isEmpty())
        assertEquals("东码头", chat.storyVariables["place"])
        assertEquals(prompt, chat.promptPlan(input = "").input.promptHistory.single())
        assertEquals(0, calls.size)
    }

    @Test fun cardsMatchTheirOwnVersionAndOnlyAuthorizedContent() {
        val text = "前文\n$card\n后文"
        val row = ChatMessage(1, 0, false, text, extensions = mapOf(owner to MessageExtension(0, data)))
        assertEquals(text.replace(card, caption), compactText(row, text))
        assertEquals(text, compactText(row.copy(contentRevision = 1), text))
        assertEquals("前文\n\n后文", compactText(row, text.replace(card, "")))
        val partial = text.replace("选地点", "其他")
        assertEquals(partial, compactText(row, partial))
        assertEquals("", compactText(row, ""))
        val extra = "```demo.map\n私有地图\n```"
        val entry = "到达\n$extra\n$card"
        assertEquals("到达\n东码头\n$card", compactText(null, entry, mapOf("demo.map" to "东码头")))
        assertEquals(entry, compactText(null, entry, mapOf("other" to "")))
        val two = row.copy(text = "$card\n$card", extensions = mapOf(owner to MessageExtension(0, """{"cards":["甲","乙"]}""")))
        assertEquals("甲\n乙", compactText(two, two.text))
        assertEquals(card, compactText(two, card))
    }

    @Test fun oldStaticCardsKeepLabelsInOrderWithoutSendingButtonActions() {
        fun card(body: String) = ChatMessage(1, 0, false, "```openui-lang\nroot = $body\n```")
        val simple = card("""Text("已归还")""")
        assertEquals("已归还", compactText(simple, simple.text))
        val choices = card("""Col([Label("去哪里？"), Button("河岸", @ToAssistant("去河岸")), Button("山顶")])""")
        assertEquals("去哪里？\n可选 · 河岸\n可选 · 山顶", compactText(choices, choices.text))
        assertEquals("[OpenUI]", compactText(choices, choices.text, placeholder = true))
        val dynamic = card("""Col([Text("选项"), Select(choice, options)])""")
        assertEquals(dynamic.text, compactText(dynamic, dynamic.text))
    }

    @Test fun normalReadsNeverStartGenerationAndTheRemainingEightShareOneCall() = runBlocking {
        val state = AppState(false, client = client)
        state.configureModel(model.item(""), service, model)
        val chat = state.harbor()
        chat.library.models[chat.id] = model.id
        state.chats.add(chat)
        val plugin = PluginPackage("""{"id":"demo.summary","name":"剧情","version":"1","entry":"main.js","sdk":1,
            "declarations":[{"name":"message.read","purpose":"查看"},{"name":"summary.generate","purpose":"补齐"},
            {"name":"reply.completed","purpose":"处理"}]}""",
            "host.onReplyCompleted(() => host.requestSummaries({recent:20}))", enabled = true, defaultEnabled = true)
        state.plugins.installed.add(plugin)
        val prefix = chat.promptPlan(input = "继续").compose().parts
        val first = PluginContext(chat, path = chat.messages.take(132))
        assertEquals(12, state.plugins.generateSummaries(plugin, first, 12).count { it.summarized })
        calls.clear()
        val view = PluginContext(chat)
        val session = state.plugins.native.session(LongTermMemory, chat, chat.active, chat.messages)
        val mixed = session.context(20)
        assertEquals(12, mixed.count { it.summarized })
        assertEquals(8, mixed.count { !it.summarized })
        assertEquals(0, calls.size)
        val request = plugin.replyImages(140, "继续", 140, emptyList(), emptyList(), view)
        assertEquals(20, request.summaries)
        val ready = state.plugins.generateSummaries(plugin, view, request.summaries)
        assertTrue(ready.all { it.summarized })
        assertEquals(9, calls.single().size)
        assertEquals(ready, state.plugins.generateSummaries(plugin, view, 20))
        assertEquals(ready, session.context(20))
        assertEquals(1, calls.size)
        assertEquals(prefix, chat.promptPlan(input = "继续").compose().parts)
        state.plugins.installed.remove(plugin)
        assertFails { state.plugins.generateSummaries(plugin, view, 30) }
        val denied = plugin.copy(manifest = plugin.manifest.replace("summary.generate", "unknown"))
        assertFails { denied.replyImages(140, "继续", 140, emptyList(), emptyList(), view) }
        assertEquals(1, calls.size)
        state.library.globalScripts = listOf(RegexScript(find = "对话 139", replace = "允许", promptOnly = true))
        assertEquals("允许", session.context(2).first().text)
        assertFalse(session.context(2).first().summarized)
    }

    private object Cards : MarkdownBlockPlugin {
        override val id = CardCaptions.id
        override val name = "OpenUI"
        override val language = "openui-lang"
        override val instruction = "使用卡片"
        @Composable override fun Render(source: String, streaming: Boolean, images: Boolean, saved: String?,
            save: (String) -> Unit, choose: (String, JsonObject?) -> Unit, fallback: @Composable () -> Unit) {}
    }

    @Test fun cardCaptionUsesTheMainEnvelopeAndNeverReplacesItsHistory() = runBlocking {
        val state = AppState(false, client = client)
        state.configureModel(model.item(""), service, model)
        val chat = Conversation(807, Role.Assistant, "试验", "", listOf(Branch(1, emptyList())), 1, null,
            client, state.library, MessageEvents(), features = { ChatFeatures(markdown = Cards, uiLevel = OpenUILevel.Always) },
            replyExtensions = state.plugins.native)
        state.chats.add(chat)
        state.library.models[chat.id] = model.id
        chat.draft = "地点"
        assertTrue(chat.preview.parts.any { CardCaptions.id in it.text })
        assertFalse(chat.promptPlan(includeUI = false).compose().parts.any { CardCaptions.id in it.text })
        chat.send(this)
        withTimeout(5000) { while (chat.busy) yield() }
        assertEquals(1, calls.size)
        val reply = chat.messages.last()
        assertTrue(card in reply.text && caption !in reply.text)
        assertEquals(data, reply.extension(owner))
        val context = chat.messageContext()
        assertTrue(caption in context.compact(1))
        assertTrue(card in context.prompt(1))
        val settings = state.library.settingsFor(chat.preset)
        state.updatePreset(chat.preset, settings.copy(blocks = settings.blocks.map {
            if (it.type == BlockType.Format) it.copy(enabled = false) else it
        }))
        assertFalse(chat.promptPlan(input = "继续").compose().parts.any { CardCaptions.id in it.text })
    }
}
