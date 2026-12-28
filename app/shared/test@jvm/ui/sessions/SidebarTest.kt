package io.github.kineks0_0.luminaweave.ui.sessions

import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.use
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import kotlin.test.*

class SidebarTest {
    @Test
    fun allRolesAndIndependentSearch() {
        val state = AppState(false)
        val roles = (1..7).map { Role("r$it", "角色$it") }
        roles.forEach { state.library.saveRole(it) }
        state.togglePin(roles.last())
        repeat(39) {
            val branch = Branch(1, listOf(ChatMessage(1, 0, false, "最近消息\n第${it}条")))
            state.chats.add(state.createChat(roles[1], "旧会话$it", "", listOf(branch)))
        }
        state.chats.add(state.createChat(roles[2], "命中的标题", "", state.current.branches))
        assertEquals(listOf(roles.last(), roles[1], roles[2]), state.frequentRoles.take(3))
        assertEquals(state.library.roles.toSet(), state.frequentRoles.toSet())
        state.search = "其他页面的搜索"
        ImageComposeScene(340, 710) {
            LuminaTheme(false) { Sidebar(state, rememberDrawerState(DrawerValue.Open), {}) {} }
        }.use { scene ->
            var frame = 0L
            fun settle() = repeat(24) { scene.render(frame++ * 16_666_667L).close() }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun label(text: String) = nodes().first {
                it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == text } == true ||
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text) == true
            }
            fun click(text: String) {
                assertTrue(label(text).config[SemanticsActions.OnClick].action!!())
                settle()
            }
            fun search(text: String) {
                assertTrue(nodes().single { SemanticsActions.SetText in it.config }
                    .config[SemanticsActions.SetText].action!!(AnnotatedString(text)))
                settle()
            }
            repeat(5) { scene.render(frame++ * 16_666_667L).close() }
            val roleTop = label("角色2").boundsInRoot.top
            val chatTop = label("旧会话0").boundsInRoot.top
            settle()
            assertTrue(roleTop > label("角色2").boundsInRoot.top)
            assertTrue(chatTop > label("旧会话0").boundsInRoot.top)
            label("最近消息 第0条")
            click("角色2")
            label("新建会话")
            label("最近消息 第0条")
            fun scrollTo(index: Int) {
                assertTrue(nodes().single { SemanticsActions.ScrollToIndex in it.config }
                    .config[SemanticsActions.ScrollToIndex].action!!(index))
                settle()
            }
            scrollTo(29)
            scrollTo(38)
            val offset = label("旧会话38").boundsInRoot.top
            click("搜索会话")
            search("角色3")
            label("命中的标题")
            search("旧会话38")
            label("旧会话38")
            label("最近消息 第38条")
            search("不存在")
            label("没有找到会话")
            click("取消")
            assertEquals(offset, label("旧会话38").boundsInRoot.top)
            click("全部会话")
            label("最近会话")
            assertEquals("其他页面的搜索", state.search)
        }
    }
}
