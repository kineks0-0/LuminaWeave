package io.github.kineks0_0.luminaweave.app

import com.dokar.quickjs.QuickJs
import io.github.kineks0_0.luminaweave.app.plugins.TavernWorker
import io.github.kineks0_0.luminaweave.app.plugins.zodWebLibrary
import io.github.kineks0_0.luminaweave.data.local.readCharacterCard
import io.github.kineks0_0.luminaweave.data.local.readTavernFrontend
import io.github.kineks0_0.luminaweave.domain.plugin.TavernScript
import io.github.kineks0_0.luminaweave.domain.plugin.readTavernHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.File
import kotlin.test.*

class TavernRealCardTest {
    private val cardsDir get() = File(requireNotNull(System.getenv("MVU_CARDS_DIR")))

    private fun loadCard(name: String) = readCharacterCard(cardsDir.resolve(name).readBytes())

    private fun buildSnapshot(
        name: String,
        user: String = "旅人",
        openingIndex: Int = 0,
        extraMessages: List<JsonObject> = emptyList(),
        includeInitvars: Boolean = true
    ): Pair<List<TavernScript>, String> {
        val draft = loadCard(name)
        val role = draft.role
        val helper = readTavernHelper(role.originalJson)
        val scripts = helper.scripts.filter { it.enabled && !it.browser }
        val initEntries = draft.bundledBook?.entries.orEmpty()
            .filter { it.title.contains("[initvar]", ignoreCase = true) }
        val snapshot = buildJsonObject {
            put("chatId", "real:$name:$openingIndex")
            put("user", user)
            put("character", role.title)
            put("swipe", openingIndex)
            putJsonArray("swipes") { role.openings.forEach { add(it) } }
            putJsonObject("variables") {}
            putJsonArray("initvarBooks") { if (includeInitvars && initEntries.isNotEmpty()) add(draft.bundledBook!!.title) }
            putJsonArray("initvars") { if (includeInitvars) initEntries.forEach { add(it.text) } }
            putJsonArray("messages") {
                addJsonObject {
                    put("id", 1)
                    put("name", role.title)
                    put("user", false)
                    put("text", role.openings[openingIndex])
                    putJsonObject("data") {}
                }
                extraMessages.forEach { add(it) }
            }
        }.toString()
        return scripts to snapshot
    }

    private fun probeScript(id: String, expr: String) = TavernScript(
        id = id,
        name = id,
        code = """
            ${'$'}(() => {
                addEventListener('DOMContentLoaded', () => {
                    insertOrAssignVariables({ probe: ($expr) });
                });
            });
        """.trimIndent(),
        enabled = true
    )

    @Test
    fun zodWebLibraryExposesGlobalZAndZodInQuickJs() = runBlocking {
        val js = QuickJs.create(Dispatchers.Default)
        try {
            js.memoryLimit = 64L * 1024 * 1024
            js.evaluationTimeoutMillis = 4000
            val result = js.evaluate<String>(
                """
                globalThis.window = globalThis;
                $zodWebLibrary
                const obj = z.object({ hp: z.coerce.number().prefault('42') });
                const parsed = obj.parse({});
                JSON.stringify([
                    z === Zod,
                    obj instanceof z.z.ZodObject,
                    obj instanceof z.ZodObject,
                    Boolean(z.locales && z.locales.zhCN),
                    parsed.hp
                ]);
                """.trimIndent(),
                filename = "zod-web.js"
            )
            assertEquals("[true,true,true,true,42]", result)
        } finally {
            js.close()
        }
    }

    @Test
    fun legacyTavernHelperScriptsAndMvuHooksWorkWithoutExternalCards() = runBlocking {
        val legacyJson = """
            {
              "data": {
                "extensions": {
                  "tavern_helper": null,
                  "TavernHelper_characterScriptVariables": {"flag": "ok"},
                  "TavernHelper_scripts": [
                    {"type": "script", "value": {"id": "s1", "name": "核心", "enabled": true, "content": "insertOrAssignVariables({a:1})"}},
                    {"type": "folder", "enabled": true, "value": [
                      {"type": "script", "value": {"id": "s2", "name": "子脚本", "enabled": false, "content": "insertOrAssignVariables({b:2})"}}
                    ]}
                  ]
                }
              }
            }
        """.trimIndent()
        val helper = readTavernHelper(legacyJson)
        assertEquals(listOf("s1", "s2"), helper.scripts.map { it.id })
        assertTrue(helper.scripts[0].enabled)
        assertFalse(helper.scripts[1].enabled)
        assertEquals("ok", helper.variables?.get("flag")?.jsonPrimitive?.content)

        val hookScript = TavernScript(
            id = "hooks",
            name = "hooks",
            code = """
                let lastDate = '';
                let rolled = false;
                let beforeSeen = '';
                eventOn('mag_variable_initialized', (vars, swipe) => {
                    vars.init_swipe = swipe;
                });
                eventOn('mag_variable_update_started', vars => {
                    lastDate = vars.stat_data.日期[0];
                    rolled = false;
                });
                eventOn('mag_command_parsed', (_vars, commands, content) => {
                    _.remove(commands, cmd => cmd.type === 'set' && String(cmd.args[0]).includes('blocked'));
                    const m = /<JsonPatch>([\s\S]*?)<\/JsonPatch>/i.exec(content);
                    if (m) {
                        for (const op of JSON.parse(m[1])) {
                            if (op.op === 'replace') {
                                commands.push({type: 'set', full_match: m[0], args: [JSON.stringify(op.path), JSON.stringify(op.value)], reason: 'custom'});
                            }
                        }
                    }
                });
                eventOn('mag_variable_updated', (_stat, path, oldVal, newVal) => {
                    if (path === '["时间"]' && Number(newVal.split(':')[0]) < Number(oldVal.split(':')[0])) {
                        rolled = true;
                    }
                });
                eventOn('mag_variable_update_ended', vars => {
                    if (rolled && vars.stat_data.日期[0] === lastDate) {
                        vars.stat_data.日期[0] = '3月16日';
                        vars.display_data.日期 = lastDate + '->3月16日(推进)';
                    }
                });
                eventOn('mag_before_message_update', ctx => {
                    beforeSeen = ctx.variables.stat_data.心情[0];
                });
                addEventListener('DOMContentLoaded', () => {
                    const rows = getChatMessages('all');
                    insertOrAssignVariables({
                        initSwipe: rows[0].data.init_swipe,
                        deltaTime: rows[1].data.delta_data && rows[1].data.delta_data.时间,
                        displayDate: rows[1].data.display_data && rows[1].data.display_data.日期,
                        beforeSeen
                    });
                });
            """.trimIndent(),
            enabled = true
        )
        val snapshot = buildJsonObject {
            put("chatId", "self:1")
            put("user", "旅人")
            put("character", "理")
            put("swipe", 2)
            putJsonObject("variables") {}
            putJsonArray("initvars") {
                add("""{"日期":["03月15日","d"],"时间":["09:00","t"],"<user>":{"身份":["旧","d"]},"心情":["平静","m"],"blocked":"keep"}""")
            }
            putJsonArray("messages") {
                addJsonObject {
                    put("id", 1)
                    put("name", "理")
                    put("user", false)
                    put(
                        "text",
                        """
                        <UpdateVariable>
                        <initvar>{"日期":["03月15日","d"],"时间":["09:00","t"],"<user>":{"身份":["居民","d"]},"心情":["平静","m"],"信仰":[100,"b"],"blocked":"keep"}</initvar>
                        _.set('<user>.身份', '居民', '牧师');
                        _.set('blocked', 'keep', 'bad');
                        _.set('missing.path', '', 'skip');
                        <JsonPatch>[{"op":"replace","path":"心情","value":"给 <user> 写信"}]</JsonPatch>
                        </UpdateVariable>
                        """.trimIndent()
                    )
                    putJsonObject("data") {}
                }
                addJsonObject {
                    put("id", 2)
                    put("name", "理")
                    put("user", false)
                    put("text", """<UpdateVariable><Json_patch>[{"op":"replace","path":"/时间","value":"01:00"}]</Json_patch></UpdateVariable>""")
                    putJsonObject("data") {}
                }
            }
        }.toString()

        val worker = TavernWorker("self_mvu")
        try {
            worker.start(readTavernFrontend(), listOf(hookScript), snapshot)
            val frames = worker.frames()
            val init = frames.getValue("initial").jsonObject
            assertEquals(100, init.getValue("信仰").jsonArray[0].jsonPrimitive.int)
            val stat0 = frames.getValue("0").jsonObject
            assertEquals("牧师", stat0.getValue("旅人").jsonObject.getValue("身份").jsonArray[0].jsonPrimitive.content)
            assertEquals("keep", stat0.getValue("blocked").jsonPrimitive.content)
            assertEquals("给 旅人 写信", stat0.getValue("心情").jsonArray[0].jsonPrimitive.content)
            val stat1 = frames.getValue("1").jsonObject
            val display = frames.getValue("details").jsonObject.getValue("1").jsonObject.getValue("display_data")
            assertEquals("03月15日->3月16日(推进)", display.jsonObject.getValue("日期").jsonPrimitive.content)
            assertEquals("01:00", stat1.getValue("时间").jsonArray[0].jsonPrimitive.content)
            assertEquals("3月16日", stat1.getValue("日期").jsonArray[0].jsonPrimitive.content)
            val chat = worker.drain().firstNotNullOf { it["chat"] }.jsonObject
            assertEquals(2, chat.getValue("initSwipe").jsonPrimitive.int)
            assertEquals("09:00->01:00", chat.getValue("deltaTime").jsonPrimitive.content)
            assertEquals("03月15日->3月16日(推进)", chat.getValue("displayDate").jsonPrimitive.content)
            assertEquals("给 旅人 写信", chat.getValue("beforeSeen").jsonPrimitive.content)
        } finally {
            worker.close()
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MVU_CARDS_DIR", matches = ".+")
    fun realCardInitvarVariantLoadsLegacyScriptsOverridesInitvarAndAppliesJsonPatch() = runBlocking {
        val (scripts, snapAlt1) = buildSnapshot("青空 理_initvar_variant.png", user = "旅人", openingIndex = 2)
        assertTrue(scripts.any { it.name == "日替" }, "should load legacy TavernHelper_scripts")
        val worker1 = TavernWorker("initvar_alt1")
        try {
            worker1.start(readTavernFrontend(), scripts, snapAlt1)
            val frames = worker1.frames()
            val stat = (frames["0"] ?: frames.getValue("initial")).jsonObject
            assertEquals("新来到镇上的居民", stat.getValue("旅人").jsonObject.getValue("身份").jsonArray[0].jsonPrimitive.content)
            assertEquals(100, stat.getValue("理").jsonObject.getValue("信仰").jsonArray[0].jsonPrimitive.int)
            assertEquals("03月15日", stat.getValue("日期").jsonArray[0].jsonPrimitive.content)
        } finally {
            worker1.close()
        }

        val (_, snapAlt2) = buildSnapshot("青空 理_initvar_variant.png", user = "旅人", openingIndex = 3)
        val worker2 = TavernWorker("initvar_alt2")
        try {
            worker2.start(readTavernFrontend(), scripts, snapAlt2)
            val stat = worker2.frames().getValue("0").jsonObject
            assertEquals(1, stat.getValue("理").jsonObject.getValue("情绪状态").jsonObject.getValue("dominance").jsonArray[0].jsonPrimitive.int)
            assertEquals(
                "要鼓起勇气啊理，这次一定要跟 旅人 告白！",
                stat.getValue("理").jsonObject.getValue("当前所想").jsonArray[0].jsonPrimitive.content
            )
        } finally {
            worker2.close()
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MVU_CARDS_DIR", matches = ".+")
    fun realCardDefaultAdvancesDateSkipsMissingPathAndExposesDeltaDisplay() = runBlocking {
        val midnight = buildJsonObject {
            put("id", 2)
            put("name", "青空 理")
            put("user", false)
            put("text", "<UpdateVariable>_.set('时间', '09:00', '01:00');</UpdateVariable>")
            putJsonObject("data") {}
        }
        val (scripts, snapRoll) = buildSnapshot("青空 理.png", user = "旅人", openingIndex = 2, extraMessages = listOf(midnight))
        val probe = probeScript(
            "probe",
            """
            (() => {
                const rows = getChatMessages('all');
                const d0 = rows[0].data;
                const d1 = rows[1].data;
                return {
                    delta0: d0.delta_data || null,
                    display0Date: d0.display_data && d0.display_data.日期 || null,
                    delta1Time: d1.delta_data && d1.delta_data.时间 || null,
                    display1Date: d1.display_data && d1.display_data.日期 || null,
                    stat1Date: d1.stat_data && d1.stat_data.日期 && d1.stat_data.日期[0] || null
                };
            })()
            """.trimIndent()
        )
        val worker = TavernWorker("default_roll")
        try {
            worker.start(readTavernFrontend(), scripts + probe, snapRoll)
            val frames = worker.frames()
            val stat1 = frames.getValue("1").jsonObject
            assertEquals("01:00", stat1.getValue("时间").jsonArray[0].jsonPrimitive.content)
            assertEquals("3月16日", stat1.getValue("日期").jsonArray[0].jsonPrimitive.content)
            val chat = worker.drain().firstNotNullOf { it["chat"] }.jsonObject
            val probeData = chat.getValue("probe").jsonObject
            val details = frames.getValue("details").jsonObject.getValue("1").jsonObject
            assertEquals(probeData["display1Date"], details.getValue("display_data").jsonObject["日期"])
            assertNotNull(probeData["delta0"]?.takeUnless { it is JsonNull })
            assertEquals("09:00->01:00", probeData["delta1Time"]?.jsonPrimitive?.contentOrNull)
            assertEquals("03月15日->3月16日(日期推进)", probeData["display1Date"]?.jsonPrimitive?.contentOrNull)
            assertEquals("3月16日", probeData["stat1Date"]?.jsonPrimitive?.contentOrNull)
        } finally {
            worker.close()
        }

        val (_, snapAlt1) = buildSnapshot("青空 理.png", user = "旅人", openingIndex = 2)
        val worker1 = TavernWorker("default_alt1")
        try {
            worker1.start(readTavernFrontend(), scripts, snapAlt1)
            val stat0 = worker1.frames().getValue("0").jsonObject
            assertEquals("新来到镇上的居民", stat0.getValue("user").jsonObject.getValue("身份").jsonArray[0].jsonPrimitive.content)
        } finally {
            worker1.close()
        }

        val (_, snapAlt2) = buildSnapshot("青空 理.png", user = "旅人", openingIndex = 3)
        val worker2 = TavernWorker("default_alt2")
        try {
            worker2.start(readTavernFrontend(), scripts, snapAlt2)
            val thought = worker2.frames().getValue("0").jsonObject
                .getValue("理").jsonObject.getValue("当前所想").jsonArray[0].jsonPrimitive.content
            assertEquals("要鼓起勇气啊理，这次一定要跟 旅人 告白！", thought)
        } finally {
            worker2.close()
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MVU_CARDS_DIR", matches = ".+")
    fun realCardCmdParsedHandlesAllHooksAndDotJsonPatch() = runBlocking {
        val (scripts, snapAlt0) = buildSnapshot("青空 理_cmd_parsed_update2.png", user = "旅人", openingIndex = 1)
        val probe = probeScript("probe", "getChatMessages(0)[0].data.test_data")
        val worker0 = TavernWorker("cmd_alt0")
        try {
            worker0.start(readTavernFrontend(), scripts + probe, snapAlt0)
            val frames = worker0.frames()
            val stat0 = frames.getValue("0").jsonObject
            assertEquals("新来的牧师", stat0.getValue("旅人").jsonObject.getValue("身份").jsonArray[0].jsonPrimitive.content)
            assertNotEquals(
                "破坏变量测试",
                stat0.getValue("地点").jsonObject.getValue("教堂").jsonObject.getValue("desc1").jsonPrimitive.content
            )
            val chat = worker0.drain().firstNotNullOf { it["chat"] }.jsonObject
            assertEquals(1, chat.getValue("probe").jsonPrimitive.int)
        } finally {
            worker0.close()
        }

        val (_, snapAlt2) = buildSnapshot("青空 理_cmd_parsed_update2.png", user = "旅人", openingIndex = 3)
        val beforeHook = TavernScript(
            id = "before_probe",
            name = "before_probe",
            code = """
                let seen = '';
                eventOn('mag_before_message_update', ctx => { seen = ctx.message_content; });
                addEventListener('DOMContentLoaded', () => {
                    insertOrAssignVariables({ seen });
                });
            """.trimIndent(),
            enabled = true
        )
        val worker2 = TavernWorker("cmd_alt2")
        try {
            worker2.start(readTavernFrontend(), scripts + beforeHook, snapAlt2)
            val stat0 = worker2.frames().getValue("0").jsonObject
            assertEquals(1, stat0.getValue("理").jsonObject.getValue("情绪状态").jsonObject.getValue("dominance").jsonArray[0].jsonPrimitive.int)
            assertEquals(
                "要鼓起勇气啊理，这次一定要跟 旅人 告白！",
                stat0.getValue("理").jsonObject.getValue("当前所想").jsonArray[0].jsonPrimitive.content
            )
            val chat = worker2.drain().firstNotNullOf { it["chat"] }.jsonObject
            assertContains(chat.getValue("seen").jsonPrimitive.content, "理现在心里想着:要鼓起勇气啊理，这次一定要跟 旅人 告白！")
        } finally {
            worker2.close()
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MVU_CARDS_DIR", matches = ".+")
    fun realCardMvuUpdateAndPlotRunEndToEnd() = runBlocking {
        val (mvuScripts, mvuSnap) = buildSnapshot("青空 理_mvu_update.png", user = "旅人", openingIndex = 3)
        val mvuWorker = TavernWorker("mvu_update")
        try {
            mvuWorker.start(readTavernFrontend(), mvuScripts, mvuSnap)
            val stat = mvuWorker.frames().getValue("0").jsonObject
            assertEquals(60, stat.getValue("理").jsonObject.getValue("好感度").jsonArray[0].jsonPrimitive.int)
            assertEquals(
                "要鼓起勇气啊理，这次一定要跟 旅人 告白！",
                stat.getValue("理").jsonObject.getValue("当前所想").jsonArray[0].jsonPrimitive.content
            )
        } finally {
            mvuWorker.close()
        }

        val (plotScripts, plotSnap) = buildSnapshot("青空 理_plot.png", user = "旅人", openingIndex = 1)
        val plotWorker = TavernWorker("plot")
        try {
            plotWorker.start(readTavernFrontend(), plotScripts, plotSnap)
            val stat = plotWorker.frames().getValue("0").jsonObject
            assertEquals("新来的牧师", stat.getValue("旅人").jsonObject.getValue("身份").jsonArray[0].jsonPrimitive.content)
            assertNotEquals(
                "破坏变量测试",
                stat.getValue("地点").jsonObject.getValue("教堂").jsonObject.getValue("desc1").jsonPrimitive.content
            )
        } finally {
            plotWorker.close()
        }
    }
}
