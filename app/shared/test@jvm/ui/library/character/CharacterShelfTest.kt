package io.github.kineks0_0.luminaweave.ui.library.character

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.data.local.exchange.readCharacterCard
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.ui.library.Library
import io.github.kineks0_0.luminaweave.ui.sessions.SessionList
import kotlin.test.*

class CharacterShelfTest {
    @Test
    fun sameNameOffersSeparateCopyOrExplicitBookSelection() {
        val library = AppState(showWelcome = false).library
        fun card(book: String) = readCharacterCard("""{"name":"渡船","first_mes":"起航",
            "character_book":{"name":"$book","entries":[]}}""".encodeToByteArray())
        val old = card("旧书")
        val extra = card("预选书")
        library.saveRole(extra.role.copy(title = "其他角色"), extra.bookIds, extra.book)
        val fresh = card("新书").copy(linkedBooks = extra.bookIds)
        library.saveRole(old.role, old.bookIds, old.book)
        fun choose(vararg actions: String): CharacterDraft {
            var result: CharacterDraft? = null
            ImageComposeScene(400, 800) { DuplicateNames(library, fresh, false, {}, { result = it }) }.use { scene ->
                for (label in actions) {
                    scene.frames(28)
                    val node = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                        .single { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true }
                    assertTrue(node.config[SemanticsActions.OnClick].action!!())
                }
            }
            return assertNotNull(result)
        }
        val copy = choose("重复导入", "另存")
        assertEquals("渡船（2）", copy.role.title)
        assertEquals(fresh.role.id, copy.role.id)
        val update = choose("覆盖更新", "确认覆盖")
        assertEquals(old.role.id, update.role.id)
        assertEquals(fresh.bookIds, update.bookIds)
        assertEquals(old.bookIds, choose("覆盖更新", "随卡世界书 · 新书", "预选书", "旧书", "确认覆盖").bookIds)
    }

    private var time = 0L

    private fun ImageComposeScene.frames(count: Int = 1) = repeat(count) {
        time += 16_666_667L
        render(time).close()
    }

    private fun ImageComposeScene.nodes() = semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)

    private fun ImageComposeScene.row(title: String) = nodes().single {
        it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == title } == true
    }.boundsInRoot

    @Test
    fun roleWithLongBioHasSameBoundsAsSessionRow() {
        val state = AppState(showWelcome = false)
        val title = Role.Assistant.title
        state.chats.add(state.createChat(Role.Assistant, title, "刚刚", state.current.branches))
        val session = ImageComposeScene(400, 700) { SessionList(state, rememberLazyListState()) }.use {
            it.frames()
            it.row(title)
        }
        ImageComposeScene(400, 700) { Library(state) }.use {
            it.frames()
            val role = it.row(title)
            assertEquals(session.left, role.left)
            assertEquals(session.size, role.size)
        }
    }

    @Test
    fun firstRolePageFillsTheViewportAfterTheHeader() {
        val state = AppState(showWelcome = false)
        state.library.roles.addAll(List(12) { Role("extra$it", "测试角色$it") })
        val first = state.library.roles.first().title
        val fifth = state.library.roles[4].title
        val open = mutableStateOf(false)
        ImageComposeScene(440, 900) {
            LaunchedEffect(Unit) { withFrameNanos { open.value = true } }
            if (open.value) Library(state)
        }.use { scene ->
            fun has(label: String) = scene.nodes().any {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
            }
            scene.frames()
            assertTrue(has("角色"))
            assertFalse(has(first))
            scene.frames()
            assertTrue(has(first))
            assertFalse(has(fifth))
            scene.frames()
            assertTrue(has(fifth))
        }
    }

    @Test
    fun returningFromAnotherTabKeepsTheVisibleRoleRows() {
        val state = AppState(showWelcome = false)
        state.library.roles.addAll(List(24) { Role("extra$it", "测试角色$it") })
        val title = state.library.roles[10].title
        ImageComposeScene(440, 650) { Library(state) }.use { scene ->
            scene.frames(2)
            val list = scene.nodes().single { SemanticsProperties.VerticalScrollAxisRange in it.config }
            assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!(10))
            scene.frames(4)
            val initial = scene.row(title)
            fun select(label: String) {
                val tab = scene.nodes().single {
                    it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label
                }
                assertTrue(tab.config[SemanticsActions.OnClick].action!!())
                scene.frames(20)
            }
            select("我的插件")
            assertTrue(scene.nodes().none { it.id == list.id && !it.boundsInRoot.isEmpty })
            select("世界书")
            select("角色")
            assertTrue(scene.nodes().any { it.id == list.id })
            assertEquals(initial, scene.row(title))
        }
    }

    @Test
    fun layoutSwitchKeepsScrolledRoleVisibleAcrossQuickReversals() {
        val state = AppState(showWelcome = false)
        state.library.roles.addAll(List(24) { Role("extra$it", "测试角色$it") })
        val title = state.library.roles[10].title
        ImageComposeScene(440, 650) { Library(state) }.use { scene ->
            scene.frames(2)
            val list = scene.nodes().single { SemanticsProperties.VerticalScrollAxisRange in it.config }
            assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!(10))
            scene.frames(4)
            val initial = scene.row(title)
            fun toggle() {
                val button = scene.nodes().single {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { label -> label.startsWith("切换到") } == true
                }
                assertTrue(button.config[SemanticsActions.OnClick].action!!())
            }
            toggle()
            scene.frames(20)
            assertTrue(scene.row(title).width < initial.width)
            repeat(3) {
                toggle()
                scene.frames(4)
            }
            scene.frames(20)
            assertFalse(state.roleGrid)
            assertEquals(initial, scene.row(title))
        }
    }
}
