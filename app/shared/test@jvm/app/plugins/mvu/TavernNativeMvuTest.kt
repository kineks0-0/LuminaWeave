package io.github.kineks0_0.luminaweave.app.plugins.mvu

import androidx.compose.runtime.derivedStateOf
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.reopen
import io.github.kineks0_0.luminaweave.app.withDatabase
import io.github.kineks0_0.luminaweave.app.plugins.memory.batchKey
import io.github.kineks0_0.luminaweave.app.plugins.memory.inventory
import io.github.kineks0_0.luminaweave.app.plugins.memory.markChecked
import io.github.kineks0_0.luminaweave.data.local.exchange.CharacterExport
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.character.withInventoryPath
import io.github.kineks0_0.luminaweave.plugins.LongTermMemory
import io.github.kineks0_0.luminaweave.plugins.MvuPlugin
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.*

class TavernNativeMvuTest {
    private suspend fun AppState.enableMvu() {
        plugins.enableTavern(false)
        val plugin = plugins.installed.single { it.id == MvuPlugin.id }
        plugins.enable(plugin, true)
        plugins.setOverride(plugin, current, true)
    }

    private suspend fun AppState.assertPower(expected: Int) {
        tavern.refresh()
        assertNull(tavern.error)
        assertEquals(JsonPrimitive(expected), current.active.tavernFrames.stat(current.messages.last())?.get("power"))
    }

    @Test
    fun memoryProgressKeepsTheScriptSessionUntilTheFrontendChanges() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"向导","description":"路线","first_mes":"启程"}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card, true))
                state.enableMvu()
                state.plugins.enableTavern(true)
                val chat = state.current
                val session = assertNotNull(state.tavern.session)
                val features = derivedStateOf { state.plugins.features(chat) }
                val initial = features.value
                val storage = state.plugins.native.storage(LongTermMemory.id, chat.id)
                storage.markChecked(chat.messages, chat.messages.indices)
                storage.put(batchKey(chat.preset.id, chat.messages.last()), "0")
                assertSame(initial, features.value)
                assertSame(session, state.tavern.session)
                state.plugins.enableTavern(false)
                assertFalse(features.value.tavern)
                assertNotSame(session, assertNotNull(state.tavern.session))
            }
        }
    }

    @Test
    fun openingOverridesOnlyThePrimaryBookAndKeepsGlobalVariables() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"向导","description":"路线","first_mes":"<initvar>power: 20</initvar><think><initvar>power: 99</initvar></think>",
            "character_book":{"name":"路线","entries":[{"comment":"[initvar]","enabled":false,"content":"power: 10\nother: 1"}]},
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"log","content":"void 0"}]}}}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
                val book = WorldBook("global", "全局", listOf(
                    WorldEntry("[InitVar]", "power: 5\nbag: [a,b]", enabled = false),
                    WorldEntry("[InitVar]", "bag: [c]", enabled = false)
                ))
                state.library.worldBooks[book.id] = book
                state.library.globalBooks.add(book.id)
                state.enableMvu()
                for (enabled in listOf(false, true)) {
                    state.plugins.enableTavern(enabled)
                    state.assertPower(20)
                    val stat = state.current.active.tavernFrames.initial!!
                    assertEquals("""["c"]""", stat["bag"].toString())
                    assertNull(stat["other"])
                }
            }
        }
    }

    @Test
    fun inventoryFollowsTheSelectedOpeningAndVariableChangesAfterCardImport() = withDatabase { path ->
        val source = readCharacterCard("""{"name":"旅人","first_mes":"出发","extensions":{"luminaweave_location":["所在区域"]},
            "alternate_greetings":["轻装<initvar>主角: {行囊: {绷带: 2}}</initvar>","空手<initvar>主角: {行囊: {}}</initvar>"],
            "character_book":{"name":"行装","entries":[{"comment":"[initvar]","enabled":false,
            "content":"主角: {行囊: {怀表: 1, 绷带: 2, 钥匙: 0}}\n商店: {货架: {金冠: 4}}"}]}}""".encodeToByteArray())
        val card = readCharacterCard(CharacterExport(source.role.withInventoryPath(listOf("主角", "行囊"))).json())
        suspend fun AppState.items(): Map<String, String?> {
            tavern.refresh()
            assertNull(tavern.error)
            assertFalse(current.tavernEnabled)
            return assertNotNull(plugins.native.inventory(current)).items.associate { it.name to it.quantity }
        }
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card, true))
                state.enableMvu()
                val chat = state.current
                chat.rename("行程")
                val origin = chat.active
                val start = mapOf("怀表" to "1", "绷带" to "2")
                assertEquals(start, state.items())
                chat.selectOpening(chat.openings[1])
                assertEquals(mapOf("绷带" to "2"), state.items())
                chat.selectOpening(chat.openings[2])
                assertTrue(state.items().isEmpty())
                chat.select(origin)
                assertEquals(start, state.items())
                assertTrue(chat.editMessage(chat.messages.first(),
                    "换得钥匙<UpdateVariable>_.add('主角.行囊.怀表', -1);_.add('主角.行囊.钥匙', 1);</UpdateVariable>"))
                assertEquals(mapOf("绷带" to "2", "钥匙" to "1"), state.items())
            }
            reopen(path) { state ->
                assertEquals(listOf("主角", "行囊"), state.current.role.inventoryPath)
                assertEquals(listOf("所在区域"), state.current.role.locationPath)
                assertEquals(mapOf("绷带" to "2", "钥匙" to "1"), state.items())
            }
        }
    }

    @Test
    fun nativeOnlyFollowsRevisionsOpeningsAndRestartWithoutAWebBridge() = withDatabase { path ->
        val card = readCharacterCard("""{"name":"向导","description":"剩余 {{get_message_variable::stat_data.power}}",
            "first_mes":"启程<UpdateVariable>_.add('power', -2);</UpdateVariable>",
            "alternate_greetings":["休息<initvar>power: 20</initvar>"],
            "character_book":{"name":"路线","entries":[{"comment":"[initvar]","enabled":false,"content":"power: 10"}]}}
        """.encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card, true))
                state.enableMvu()
                val chat = state.current
                chat.rename("山路")
                val session = assertNotNull(state.tavern.session)
                assertFalse(session.needsWorker())
                assertFalse(session.active())
                assertNull(session.snapshot)
                assertFalse(session.apply(chat.messages.first(), """{"draft":"不应写入"}"""))
                state.assertPower(8)
                assertTrue(chat.buildPrompt(input = "继续").any { "剩余 8" in it.text })
                assertFalse(chat.buildPrompt(input = "继续").any { "<UpdateVariable>" in it.text })
                val origin = chat.active
                chat.selectOpening(chat.openings.last())
                state.assertPower(20)
                chat.select(origin)
                state.assertPower(8)
                assertTrue(chat.editMessage(chat.messages.first(), "上山<UpdateVariable>_.add('power', -3);</UpdateVariable>"))
                state.assertPower(7)
            }
            reopen(path) { state ->
                assertFalse(state.current.tavernEnabled)
                state.assertPower(7)
            }
        }
    }

    @Test
    fun scriptAndNativeParsersNeverBothApplyTheSameBlock() = withDatabase { path ->
        val script = """initializeGlobal('Mvu', {...Mvu, async parseMessage(text, data) {
            if (text.includes('skip')) throw Error('skip')
            data.stat_data.power += 3
            return data
        }})"""
        val body = "<UpdateVariable>_.add('power', 1);</UpdateVariable>"
        val card = readCharacterCard("""{"name":"港口","description":"航海","first_mes":"出发$body",
            "character_book":{"name":"海图","entries":[{"comment":"[initvar]","enabled":false,"content":"power: 5"}]},
            "extensions":{"tavern_helper":{"scripts":[{"enabled":true,"id":"custom","content":${JsonPrimitive(script)}}]}}}""".encodeToByteArray())
        withContext(Dispatchers.Main.immediate) {
            reopen(path) { state ->
                assertTrue(state.saveCharacter(card.copy(allowCardScripts = true), true))
                state.enableMvu()
                state.assertPower(6)
                state.plugins.enableTavern(true)
                assertTrue(state.tavern.session!!.needsWorker())
                repeat(2) { state.assertPower(8) }
                val chat = state.current
                assertTrue(chat.editMessage(chat.messages.first(), "skip$body"))
                state.assertPower(5)
                assertTrue(chat.active.tavernFrames.applied.isEmpty())
                state.plugins.setScriptEnabled(chat, chat.role.tavernScripts.single(), false)
                assertFalse(state.tavern.session!!.needsWorker())
                state.assertPower(6)
                assertContains(state.tavern.session!!.snapshot!!.json, """"stat_data":{"power":6}""")
            }
        }
    }
}
