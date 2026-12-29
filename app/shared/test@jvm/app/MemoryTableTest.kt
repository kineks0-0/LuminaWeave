package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.plugins.PluginContext
import io.github.kineks0_0.luminaweave.app.plugins.runScript
import io.github.kineks0_0.luminaweave.app.plugins.memory.MemoryLog
import io.github.kineks0_0.luminaweave.app.plugins.memory.inventory
import io.github.kineks0_0.luminaweave.app.plugins.memory.memorySchemas
import io.github.kineks0_0.luminaweave.data.local.backup.BackupGroup
import io.github.kineks0_0.luminaweave.data.local.backup.DataBackup
import io.github.kineks0_0.luminaweave.data.local.conversation.insert
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.exchange.CharacterExport
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.data.local.plugin.MemoryRow
import io.github.kineks0_0.luminaweave.domain.character.withInventoryPath
import io.github.kineks0_0.luminaweave.domain.character.withLocationPath
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernFrames
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.variableKey
import io.github.kineks0_0.luminaweave.domain.prompt.BlockType
import io.github.kineks0_0.luminaweave.domain.prompt.PromptBlock
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.sdk.*
import java.io.ByteArrayOutputStream
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class MemoryTableTest {
    private val first = listOf(
        Change(null, null, "我/背包/钥匙", "item", mapOf("name" to "钥匙", "description" to "银制", "owner" to "我")),
        Change(null, null, "我/背包/钥匙", "item", mapOf("name" to "钥匙", "description" to "铜制", "owner" to "我")),
        Change(null, null, "场所/东码头", "place", mapOf("name" to "东码头", "traits" to "栈桥尽头有灯塔"))
    )
    private val handover = """{"operations":[
        {"op":"update","id":"M1","path":"阿遥/物品/钥匙","fields":{"owner":"阿遥"}},
        {"op":"add","table":"event","fields":{"place":"M3","people":"阿遥","summary":"交还银钥匙"}}
    ]}"""
    private fun changes(text: String, existing: List<Fact>) = LongTermMemory.changes(
        Json.parseToJsonElement(text).jsonObject, existing.mapTo(mutableSetOf()) { it.id })

    private suspend fun AppState.memoryChat(): Conversation {
        val chat = harbor()
        chats.add(chat)
        plugins.installed.add(LongTermMemory.asPackage().copy(enabled = true))
        plugins.native.select(chat.id, LongTermMemory.id)
        return chat
    }

    @Test fun transferPreservesIdentityAndTheOtherBranchAndNeverBackfillsEvents() = runBlocking {
        val state = AppState(false)
        val chat = state.memoryChat()
        val host = state.plugins.native
        val log = host.log(chat)
        val (a, b) = chat.branches
        log.append(a.messages.take(20), first)
        val previous = log.at(a.messages)
        val changes = changes(handover, previous)
        assertEquals(2, changes.size)
        assertTrue(log.append(a.messages.take(110), changes, evidence = MemorySource(108..109), expected = previous))
        val now = log.position(chat)
        val old = log.position(chat, a, 109)
        assertEquals(2, old.directory("我/背包/钥匙").size)
        assertEquals("M1", now.directory("阿遥").single().fact.id)
        assertEquals("铜制", now.directory("我").single().fact.fields["description"])
        assertEquals(2, host.inventory(chat, b)!!.items.size)
        assertEquals(1, host.inventory(chat, a)!!.items.size)
        assertNull(host.inventory(chat, a)!!.items.single().quantity)
        assertEquals(2, host.inventory(chat, a, 109)!!.items.size)
        val table = now.table("event", mapOf("place" to "M3"))!!
        assertEquals("交还银钥匙", table.rows.single().fact.fields["summary"])
        assertEquals(109..110, table.rows.single().source)
        assertTrue(log.position(chat, b).table("event")!!.rows.isEmpty())
        assertEquals("阿遥", host.session(LongTermMemory, chat, a, a.messages).table("item")!!.rows.first().fact.fields["owner"])
        assertEquals(4, log.at(a.messages).size)
        assertTrue(changes("""{"operations":[]}""", previous).isEmpty())
        assertTrue(changes("""{"operations":[{"op":"update","id":"M8","fields":{"owner":"别人"}}]}""", previous).isEmpty())
    }

    private fun potion(name: String, hp: Int) = changes("""{"operations":[{
        "op":"add","path":"我/背包/$name","table":"item","fields":{"name":"$name","heal":$hp,"owner":"我","quantity":2},
        "columns":[{"id":"heal","label":"使用后恢复","type":"number","unit":"HP"}]
    }]}""", emptyList()).single()

    @Test fun stableColumnsSparseChangesAndPluginPermissions() = runBlocking {
        val state = AppState(false)
        val chat = state.memoryChat()
        val host = state.plugins.native
        val log = host.log(chat)
        log.append(chat.messages.take(20), listOf(potion("小回复药", 20), potion("大回复药", 50), first.first()),
            evidence = MemorySource(18..19))
        val table = log.position(chat).table("item")!!
        val column = table.columns.single { it.label == "使用后恢复" }
        assertEquals(memorySchemas.getValue("item").columns + column, table.columns)
        assertEquals(listOf("20", "50", null), table.rows.map { it.fact.fields[column.id] })
        assertEquals("HP", column.unit)
        assertEquals("number", column.type)
        assertEquals(table, host.session(LongTermMemory, chat, chat.active, chat.messages).table("item"))
        val context = PluginContext(chat)
        val plugin = PluginPackage("""{"id":"app.test","name":"记忆","sdk":1,"entry":"main.js","version":"1",
            "declarations":[{"name":"memory.read","purpose":"查表"}]}""", "host.onActivate(() => {})")
        val read = """JSON.stringify(host.readMemoryTable({table:'item'}))"""
        val shared = Json.parseToJsonElement(plugin.runScript("读表", read, context)).jsonObject
        val extension = shared.getValue("columns").jsonArray.single { it.jsonObject["id"] == JsonPrimitive(column.id) }.jsonObject
        assertEquals(JsonPrimitive(column.label), extension["label"])
        assertEquals(JsonPrimitive(column.type), extension["type"])
        assertEquals(JsonPrimitive(column.unit), extension["unit"])
        assertEquals(listOf(JsonPrimitive(20), JsonPrimitive(50), null), shared.getValue("rows").jsonArray.map {
            it.jsonObject.getValue("fields").jsonObject[column.id]
        })
        val old = log.position(chat, chat.active, 19)
        assertTrue(old.table("item")!!.columns.none { it == column })
        val collision = listOf(MemoryColumn("hp", "使用后恢复", "number", "MP"), MemoryColumn("key", "名称", "number"))
        log.append(chat.messages.take(30), listOf(Change("M1", null, fields = mapOf(
            "quantity" to null, "key" to "10", "hp" to "9", column.id to "25"), columns = collision)))
        val entry = log.position(chat).table("item")!!.rows.first().fact
        assertEquals("小回复药", entry.fields["name"])
        assertEquals("我", entry.fields["owner"])
        assertEquals("25", entry.fields[column.id])
        assertNull(entry.fields["quantity"])
        assertEquals(table.columns, log.position(chat).table("item")!!.columns)
        assertTrue("25HP" in chat.promptPlan(input = "我有回复药吗？").compose().parts.single { it.purpose == io.github.kineks0_0.luminaweave.domain.prompt.PromptPurpose.Recall }.text)
        val request = """JSON.stringify(host.readMemoryTable({table:'item', where:{name:'小回复药'}}))"""
        val result = Json.parseToJsonElement(plugin.runScript("读表", request, context)).jsonObject
        val row = result.getValue("rows").jsonArray.single().jsonObject
        assertEquals(25.0, row.getValue("fields").jsonObject.getValue(column.id).jsonPrimitive.double)
        assertFails { plugin.copy(manifest = plugin.manifest.replace("memory.read", "message.read")).runScript("读表", request, context) }
        val field = LongTermMemory.fields(host.session(LongTermMemory, chat, chat.active, chat.messages), "").single()
        assertContains(field.instruction, column.id)
    }

    @Test fun mappedVariablesReplaceOnlyTheCorrespondingMemoryInstructions() = runBlocking {
        val state = AppState(false)
        val chat = state.memoryChat()
        val host = state.plugins.native
        host.log(chat).append(chat.messages.take(20), listOf(potion("小回复药", 20)))
        fun rules(): String {
            val plan = host.plan(chat, chat.active, chat.messages, "小回复药", chat.preset.id)
            return plan.fields.instructions(false)
        }
        val plain = rules()
        assertContains(plain, "item(name,owner,status,quantity,description)")
        assertContains(plain, "实际转手同步更新持有人（我或人名）和状态")
        assertContains(plain, "description 只记特征和用途")
        assertContains(plain, "复述不重复扣减")
        assertContains(plain, "我/当前位置，content 与实际所在场所 name 完全一致")
        assertContains(plain, "换地点另记")
        chat.role = chat.role.withInventoryPath(listOf("主角", "行囊"))
        val items = rules()
        assertContains(items, "item(name,description)")
        assertFalse("quantity" in items || "扣减" in items || "行囊" in items || "owner" in items)
        assertContains(items, "我/当前位置")
        chat.role = chat.role.withLocationPath(listOf("所在区域"))
        val both = rules()
        assertContains(both, "place(name,area,traits)")
        assertContains(both, "当前位置由变量管理")
        assertFalse("我/当前位置" in both || "所在区域" in both || "quantity" in both)
    }

    @Test fun updatesAndEventsShareTheSamePlaceWithinOneReply() = runBlocking {
        val state = AppState(false)
        val chat = state.memoryChat()
        val log = state.plugins.native.log(chat)
        log.append(chat.messages.take(20), first)
        val visible = log.at(chat.messages)
        val actions = changes("""{"operations":[
            {"op":"update","id":"M3","fields":{"traits":"灯塔修复"}},
            {"op":"update","id":"M3","fields":{"area":"东港"}},
            {"op":"add","table":"event","fields":{"place":"M3","summary":"灯塔重新点亮"}}
        ]}""", visible)
        log.append(chat.messages.take(63), actions, expected = visible)
        val position = log.position(chat)
        val place = position.table("place")!!.rows.single().fact
        assertEquals("灯塔修复", place.fields["traits"])
        assertEquals("东港", place.fields["area"])
        assertEquals("灯塔重新点亮", position.eventsAt(place.id).single().fact.fields["summary"])
    }

    @Test fun eventsResolveUniquePlaceNamesBeforeAndAfterTheirCreation() = runBlocking {
        val state = AppState(false)
        val chat = state.memoryChat()
        val log = state.plugins.native.log(chat)
        val visit = """{"operations":[
            {"op":"add","table":"event","fields":{"place":"东码头","summary":"初次见面"}},
            {"op":"add","table":"place","fields":{"name":"东码头","traits":"栈桥"}},
            {"op":"add","path":"我/当前位置","content":"东码头"}
        ]}"""
        log.append(chat.messages.take(40), changes(visit, emptyList()), expected = emptyList())
        val position = log.position(chat)
        val place = position.table("place")!!.rows.single().fact
        assertEquals("栈桥", place.fields["traits"])
        assertEquals("初次见面", position.eventsAt(place.id).single().fact.fields["summary"])
        val again = Change(null, null, table = "event", fields = mapOf("place" to "东码头", "summary" to "重逢"))
        log.append(chat.messages.take(60), listOf(again), expected = log.at(chat.messages))
        assertEquals(listOf("初次见面", "重逢"), log.position(chat).eventsAt(place.id).map { it.fact.fields["summary"] })

        val sameName = Change(null, null, "场所", "place", mapOf("name" to "钟楼"))
        val event = Change(null, null, "事件", "event", mapOf("summary" to "听见钟声", "place" to "钟楼"))
        log.append(chat.messages.take(80), listOf(sameName, sameName, event), expected = emptyList())
        val saved = log.position(chat).table("event")!!.rows.last().fact
        assertEquals("听见钟声", saved.fields["summary"])
        assertNull(saved.fields["place"])

        val tower = log.at(chat.messages).first { it.fields["name"] == "钟楼" }
        val explicit = event.copy(fields = mapOf("summary" to "登顶", "place" to tower.id))
        log.append(chat.messages.take(90), listOf(event, explicit), expected = listOf(tower))
        assertEquals(listOf("登顶"), log.position(chat).eventsAt(tower.id).map { it.fact.fields["summary"] })
    }

    @Test fun ambiguousMoveUnlinksTheOldPlaceWhileEditingOnlyTheSummaryKeepsIt() = runBlocking {
        val chat = AppState(false).memoryChat()
        val log = MemoryLog(chat.id, null)
        val tower = Change(null, null, table = "place", fields = mapOf("name" to "钟楼"))
        val visit = Change(null, null, table = "event", fields = mapOf("place" to "东码头", "summary" to "见面"))
        log.append(chat.messages.take(20), listOf(first.last(), tower, tower, visit))
        val original = log.position(chat).table("event")!!.rows.single().fact
        val dock = original.fields.getValue("place")
        val edit = Change(original.id, null, fields = mapOf("summary" to "相约见面"))
        log.append(chat.messages.take(30), listOf(edit))
        val move = edit.copy(fields = mapOf("place" to "钟楼", "summary" to "在钟楼见面"))
        log.append(chat.messages.take(40), listOf(move), expected = log.at(chat.messages))

        assertEquals("相约见面", log.position(chat, at = 30).eventsAt(dock).single().fact.fields["summary"])
        assertTrue(log.position(chat).eventsAt(dock).isEmpty())
        val moved = log.position(chat).table("event")!!.rows.single().fact
        assertEquals(original.id, moved.id)
        assertEquals("在钟楼见面", moved.fields["summary"])
        assertNull(moved.fields["place"])
    }

    @Test fun missingPlaceRequiresAnExplicitMatchingLocationInTheSameBatch() = runBlocking {
        val chat = AppState(false).memoryChat()
        val log = MemoryLog(chat.id, null)
        log.append(chat.messages.take(20), listOf(Change(null, "钟楼", "我/当前位置")))
        val visible = log.at(chat.messages)
        val actions = changes("""{"operations":[
            {"op":"add","table":"event","fields":{"place":"东码头","summary":"交还钥匙"}},
            {"op":"add","table":"event","fields":{"place":"东码头","summary":"互道再见"}},
            {"op":"add","table":"event","fields":{"place":"钟楼","summary":"从前的约定"}},
            {"op":"update","id":"M1","content":"东码头"}
        ]}""", visible)
        log.append(chat.messages.take(40), actions, evidence = MemorySource(38..39), expected = visible)
        val position = log.position(chat)
        val row = position.table("place")!!.rows.single()
        assertEquals(mapOf("name" to "东码头"), row.fact.fields)
        assertEquals(39..40, row.source)
        assertEquals(listOf("交还钥匙", "互道再见"), position.eventsAt(row.fact.id).map { it.fact.fields["summary"] })
        assertTrue(log.position(chat, at = 39).table("place")!!.rows.isEmpty())

        val unlinked = changes("""{"operations":[
            {"op":"add","path":"我/当前位置","content":"东码头"},
            {"op":"add","table":"event","fields":{"place":"东码头","summary":"回来"}}
        ]}""", emptyList())
        log.append(chat.messages.take(60), unlinked, expected = emptyList())
        assertEquals(1, log.position(chat).table("place")!!.rows.size)
        assertNull(log.position(chat).table("event")!!.rows.last().fact.fields["place"])
    }

    @Test fun misplacedEventFieldsDoNotTurnAPlaceUpdateIntoAnEvent() = runBlocking {
        val chat = AppState(false).memoryChat()
        val log = MemoryLog(chat.id, null)
        log.append(chat.messages.take(20), first)
        val visible = log.at(chat.messages)
        val actions = changes("""{"operations":[
            {"op":"update","id":"M3","fields":{"place":"新港","summary":"交还钥匙"}},
            {"op":"add","path":"我/当前位置","content":"新港"}
        ]}""", visible)
        log.append(chat.messages.take(40), actions, expected = visible)
        assertEquals("东码头", log.position(chat).table("place")!!.rows.single().fact.fields["name"])
        assertTrue(log.position(chat).table("event")!!.rows.isEmpty())
    }

    @Test fun restoredTextQuantityLeavesOtherMemoriesReadable() = runBlocking {
        val state = AppState(false)
        val chat = state.memoryChat()
        val host = state.plugins.native
        val data = """{"table":"item","fields":{"name":"药草","owner":"我","quantity":"若干"}}"""
        host.addSavedData(emptyList(), listOf(
            MemoryRow(chat.id, 1, 20, 0, "M1", "", 0, data),
            MemoryRow(chat.id, 2, 40, 0, "M2", "明天到东码头", 0)
        ))
        val log = host.log(chat)
        assertEquals("明天到东码头", log.at(chat.messages).last().content)
        val item = assertNotNull(host.inventory(chat)).items.single()
        assertEquals("药草", item.name)
        assertNull(item.quantity)
        assertEquals("若干", log.position(chat).table("item")!!.rows.single().fact.fields["quantity"])
    }

    @Test fun inventoryOnlyOpensAfterPossessionOnThePathInView() = runBlocking {
        val state = AppState(false)
        val chat = state.memoryChat()
        val host = state.plugins.native
        val log = host.log(chat)
        val (a, b) = chat.branches
        log.append(a.messages.take(20), listOf(
            Change(null, "想买银钥匙", "我/背包/钥匙"),
            Change(null, null, table = "item", fields = mapOf("name" to "银钥匙", "owner" to "商人")),
            Change(null, null, table = "item", fields = mapOf("name" to "怀表", "owner" to "我", "quantity" to "0")),
            Change(null, null, table = "item", fields = mapOf("name" to "绷带", "owner" to "玩家", "status" to "已消耗"))
        ))
        assertNull(host.inventory(chat))
        log.append(a.messages.take(105), listOf(Change("M2", null, fields = mapOf("owner" to "玩家", "quantity" to "1"))))
        log.append(a.messages.take(110), listOf(Change("M2", null, fields = mapOf("owner" to "阿遥"))))
        assertTrue(host.inventory(chat)!!.items.isEmpty())
        assertEquals("阿遥", log.position(chat).table("item")!!.rows.first().fact.fields["owner"])
        assertNull(host.inventory(chat, b))
        assertNull(host.inventory(chat, a, 104))
        val key = host.inventory(chat, a, 109)!!.items.single()
        assertEquals("银钥匙", key.name)
        assertEquals("1", key.quantity)
        assertTrue(host.inventory(chat)!!.items.isEmpty())
        log.append(a.messages, listOf(Change("M3", null, fields = mapOf("quantity" to "2"))))
        assertEquals("怀表", host.inventory(chat)!!.items.single().name)
        val settings = chat.library.settingsFor(chat.preset)
        state.updatePreset(chat.preset, settings.copy(blocks = settings.blocks + PromptBlock(BlockType.Format, false)))
        assertTrue(host.inventory(chat)!!.paused)
        state.updatePreset(chat.preset, settings)
        assertFalse(host.inventory(chat)!!.paused)
        host.storage(LongTermMemory.id).put("mode:${chat.preset.id}", OutputMode.Off.name)
        assertTrue(host.inventory(chat)!!.paused)
        assertEquals("2", host.inventory(chat)!!.items.single().quantity)
        host.select(chat.id, "off")
        assertNull(host.inventory(chat))
    }

    @Test fun mappedListUsesOnlyUnambiguousDescriptionsAndNeverRestoresMemoryCounts() = runBlocking {
        val state = AppState(false)
        val chat = state.memoryChat()
        val host = state.plugins.native
        host.log(chat).append(chat.messages.take(20), first + potion("回复药", 20))
        chat.role = chat.role.withInventoryPath(listOf("行囊"))
        val data = Json.parseToJsonElement("""{"行囊":["钥匙",{"名称":"回复药","数量":1},
            {"name":"怀表","quantity":3,"description":"黄铜表盖"},{"名称":"过期药","数量":0}]}""").jsonObject
        chat.active.tavernFrames = TavernFrames(stats = mapOf(chat.messages.last().variableKey to data))
        val items = host.inventory(chat)!!.items
        assertEquals(listOf("钥匙", "回复药", "怀表"), items.map { it.name })
        assertEquals(listOf(null, "1", "3"), items.map { it.quantity })
        assertEquals(listOf("", "使用后恢复 20HP", "黄铜表盖"), items.map { it.description })
        assertTrue(host.inventory(chat, at = 20)!!.items.isEmpty())
        host.select(chat.id, "off")
        val bag = host.inventory(chat)!!
        assertFalse(bag.paused)
        assertEquals(items.map { it.name }, bag.items.map { it.name })
        assertEquals("", bag.items[1].description)
    }

    @Test fun explicitInventoryMappingSurvivesCardRoundTripAndAnEmptyListWins() = runBlocking {
        val state = AppState(false)
        val chat = state.memoryChat()
        val host = state.plugins.native
        host.log(chat).append(chat.messages.take(20), first)
        val mapped = chat.role.withInventoryPath(listOf("主角", "行囊"))
        chat.role = readCharacterCard(CharacterExport(mapped).json()).role
        assertEquals(listOf("主角", "行囊"), chat.role.inventoryPath)
        fun frame(data: String) = Json.parseToJsonElement("""{"主角":{"行囊":$data},"商店":{"货架":{"药品":8}}}""").jsonObject
        chat.active.tavernFrames = TavernFrames(stats = mapOf(
            chat.messages[19].variableKey to frame("""{"怀表":1}"""),
            chat.messages.last().variableKey to frame("{}")))
        assertTrue(host.inventory(chat)!!.mapped)
        assertTrue(host.inventory(chat)!!.items.isEmpty())
        assertEquals("怀表", host.inventory(chat, at = 20)!!.items.single().name)
        val log = host.log(chat)
        val visible = log.available(chat.messageContext())
        assertTrue(visible.none { "持有者" in it.content })
        assertTrue(log.position(chat).table("item")!!.rows.none { "owner" in it.fact.fields })
        assertTrue(chat.promptPlan(input = "钥匙还在吗？").compose().parts.none { "持有者 我" in it.text })
        log.append(chat.messages, listOf(Change("M1", null, fields = mapOf("owner" to "阿遥",
            "quantity" to "5", "description" to "新刻字"))), expected = visible, mapped = true)
        val updated = log.position(chat).table("item")!!.rows.first().fact.fields
        assertEquals("新刻字", updated["description"])
        assertNull(updated["quantity"])
        chat.role = chat.role.withInventoryPath(emptyList())
        assertEquals(2, host.inventory(chat)!!.items.size)
        assertEquals("我", log.position(chat).table("item")!!.rows.first().fact.fields["owner"])
    }

    @Test fun extensionFieldsAndPathReplayAfterSingleChatRestore() = withEmptyDatabase { path ->
        val out = ByteArrayOutputStream()
        val store = ChatStore(path)
        val app = AppState(false, store)
        try {
            app.restore()
            val chat = app.harbor()
            store.insert(listOf(chat))
            val log = app.plugins.native.log(chat)
            log.append(chat.messages.take(20), first + potion("药品", 50))
            log.append(chat.messages.take(110), changes(handover, log.at(chat.messages)))
            val selection = mapOf(BackupGroup.Chats to mapOf(chat.id.toString() to chat.title))
            assertTrue(app.exportData(selection, out, singleChat = true))
        } finally {
            store.closeAfter(app)
        }
        val backup = DataBackup { out.toByteArray().inputStream() }
        reopen("$path.copy") { assertTrue(it.importData(backup, backup.options, singleChat = true)) }
        for (file in listOf(path, "$path.copy")) reopen(file) { state ->
            val chat = state.chats.single { it.title == "东码头" }
            assertTrue(state.loadHistory(chat))
            val log = state.plugins.native.log(chat)
            val table = log.position(chat).table("item")!!
            val hp = table.columns.single { it.unit == "HP" }
            assertEquals("50", table.rows.last().fact.fields[hp.id])
            assertEquals(1, log.position(chat).directory("阿遥").size)
            assertEquals(2, log.position(chat, chat.branches.last()).directory("我/背包/钥匙").size)
        }
    }
}
