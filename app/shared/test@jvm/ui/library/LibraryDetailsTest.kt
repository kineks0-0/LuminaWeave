package io.github.kineks0_0.luminaweave.ui.library

import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import coil3.PlatformContext
import io.github.kineks0_0.luminaweave.app.sampleState
import io.github.kineks0_0.luminaweave.data.local.library.libraryImageLoader
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role as CharacterRole
import io.github.kineks0_0.luminaweave.domain.library.LibraryDrafts
import io.github.kineks0_0.luminaweave.ui.components.AutoSave
import io.github.kineks0_0.luminaweave.ui.components.LocalLibraryImages
import io.github.kineks0_0.luminaweave.domain.worldbook.*
import io.github.kineks0_0.luminaweave.ui.components.DetailOverlay
import io.github.kineks0_0.luminaweave.ui.library.character.CharacterEditor
import io.github.kineks0_0.luminaweave.ui.theme.LocalCompactLayout
import io.github.kineks0_0.luminaweave.ui.theme.LuminaTheme
import kotlin.test.*
import kotlinx.coroutines.*

class LibraryDetailsTest {
    private val back = object : NavigationEventInput() {
        fun press() = dispatchOnBackCompleted()
    }
    private val owner = object : NavigationEventDispatcherOwner {
        override val navigationEventDispatcher = NavigationEventDispatcher().apply { addInput(back) }
    }
    private var time = 0L
    private fun scene(width: Int = 360, content: @Composable () -> Unit) = ImageComposeScene(width, 780) {
        val images = remember { libraryImageLoader(PlatformContext.INSTANCE) }
        DisposableEffect(images) { onDispose { images.shutdown() } }
        CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner, LocalCompactLayout provides true,
            LocalLibraryImages provides images) {
            LuminaTheme(true, content = content)
        }
    }
    private fun ImageComposeScene.settle(frames: Int = 26) = repeat(frames) {
        time += 16_666_667L
        render(time).close()
    }
    private fun ImageComposeScene.nodes() = semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = true)
    private fun ImageComposeScene.find(label: String) = nodes().lastOrNull {
        it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text.contains(label) } == true ||
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
    }
    private fun ImageComposeScene.click(label: String) {
        assertTrue(assertNotNull(find(label), label).config[SemanticsActions.OnClick].action!!())
        settle()
    }

    private fun ImageComposeScene.inputInventoryPath(path: String) {
        click("MVU 物品路径")
        val title = assertNotNull(find("编辑MVU 物品路径"))
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(title.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
        assertFalse(layouts.single().isLineEllipsized(0))
        val input = nodes().single {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("MVU 物品路径") == true
        }
        assertTrue(input.config[SemanticsActions.SetText].action!!(AnnotatedString(path)))
        settle()
    }

    @Test
    fun newRoleKeepsItsSaveFlowWhenLinkingAndClearingAnInventory() {
        val state = sampleState()
        state.characterDraft = CharacterDraft(CharacterRole("traveler", "旅人"))
        scene(320) { CharacterEditor(state, state.characterDraft!!) }.use { scene ->
            scene.settle()
            scene.click("角色设定")
            fun changePath(path: String) {
                scene.inputInventoryPath(path)
                scene.click("完成")
                assertNotNull(scene.find("新建角色"))
                assertNotNull(scene.find("保存并开始会话"))
                assertNull(scene.find("导入角色卡"))
            }
            changePath(" 主角 / 行囊 /")
            assertEquals(listOf("主角", "行囊"), state.characterDraft!!.role.inventoryPath)
            assertNotNull(scene.find("主角/行囊"))
            changePath("")
            assertTrue(state.characterDraft!!.role.inventoryPath.isEmpty())
        }
    }

    @Test
    fun editingTheCardUpdatesTheInventoryPathOfExistingChats() {
        val state = sampleState()
        val chat = state.chats.single { it.title == "东岸来信" }
        state.editCharacter(chat.role)
        scene(320) { CharacterEditor(state, state.characterDraft!!) }.use { scene ->
            scene.settle()
            scene.click("角色设定")
            for (path in listOf(listOf("主角", "行囊"), emptyList())) {
                scene.inputInventoryPath(path.joinToString("/"))
                back.press()
                scene.settle()
                assertEquals(path, state.library.role(chat.role.id).inventoryPath)
                assertEquals(path, chat.role.inventoryPath)
            }
        }
    }

    @Test
    fun characterToolbarOpensCardConversationWithoutChangingTheDraft() {
        val state = sampleState()
        val role = state.library.roles.first()
        state.library.drafts[role.id] = LibraryDrafts(name = "")
        val drafts = listOf(
            Triple("新建角色", "保存", CharacterDraft()),
            Triple("导入角色卡", "导入", CharacterDraft(CharacterRole("import", "渡船人", originalJson = "{}"))),
            Triple("编辑角色", "已存草稿", CharacterDraft(role))
        )
        for (scale in listOf(1.3f, 1.5f, 2f)) for ((title, action, draft) in drafts) {
            state.characterDraft = draft
            scene(320) {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = scale)) {
                    CharacterEditor(state, state.characterDraft!!)
                }
            }.use { scene ->
                scene.settle()
                fun exact(label: String) = scene.nodes().single {
                    it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == label ||
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
                }
                fun layout(node: SemanticsNode): TextLayoutResult {
                    val layouts = mutableListOf<TextLayoutResult>()
                    assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
                    return layouts.single()
                }
                val heading = exact(title)
                if (scale == 1.3f) assertFalse(layout(heading).isLineEllipsized(0))
                val star = exact("对话制卡").touchBoundsInRoot
                val button = exact(action)
                val label = layout(button)
                assertEquals(1, label.lineCount, "$title $scale $action")
                assertFalse(label.isLineEllipsized(0))
                assertTrue(star.width >= 48f && star.height >= 48f)
                assertTrue(exact("返回").boundsInRoot.right <= heading.boundsInRoot.left)
                assertTrue(heading.boundsInRoot.right <= star.left)
                assertTrue(star.right <= button.boundsInRoot.left)
                assertEquals(star.center.y, button.boundsInRoot.center.y, 1f)
                assertTrue(star.bottom <= exact("选择头像").boundsInRoot.top)
                if (draft.role.title.isEmpty()) assertTrue(SemanticsProperties.Disabled in button.config)
                scene.click("对话制卡")
                assertNotNull(scene.find(if (action == "已存草稿") "描述修改要求" else "输入角色设定"))
                back.press()
                scene.settle()
                assertEquals(draft, state.characterDraft)
            }
        }
    }

    @Test
    fun bookTabsStayGroupedAtStartWhenEntryActionsHide() {
        val state = sampleState()
        for (width in listOf(320, 440)) {
            scene(width) { BookPage(state, "port", {}, {}) }.use { scene ->
                scene.settle()
                fun bounds(label: String) = scene.nodes().single {
                    it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label ||
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
                }.boundsInRoot
                assertTrue(bounds("导出世界书").right <= bounds("编辑世界书").left)
                val entries = bounds("条目")
                val roles = bounds("关联角色")
                assertEquals(bounds("切换世界书").left, entries.left)
                assertEquals(48f, entries.width)
                assertEquals(entries.right, roles.left)
                assertTrue(roles.right < bounds("查找条目").left)
                assertEquals(48f, bounds("新增条目").center.x - bounds("查找条目").center.x)
                assertEquals(entries.center.y, bounds("查找条目").center.y, 1f)
                scene.click("关联角色")
                assertNull(scene.find("查找条目"))
                assertNull(scene.find("新增条目"))
                assertEquals(entries, bounds("条目"))
                assertEquals(roles, bounds("关联角色"))
                scene.click("条目")
                assertNotNull(scene.find("新增条目"))
            }
        }
    }

    @Test
    fun roleTabsShareTheFullWidth() {
        val state = sampleState()
        state.show(state.library.role("Lan"))
        for (width in listOf(320, 440)) {
            scene(width) { RolePanel(state, {}) }.use { scene ->
                scene.settle()
                val tabs = scene.nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab }
                    .map { it.boundsInRoot }.sortedBy { it.left }
                assertEquals(4, tabs.size)
                val action = scene.find("新建会话")!!.boundsInRoot
                assertEquals(action.left, tabs.first().left)
                assertEquals(action.right, tabs.last().right)
                for (tab in tabs) assertEquals(action.width / 4, tab.width, 1f)
            }
        }
    }

    @Test
    fun entryTabsShareWidthAndFollowSwipes() {
        val state = sampleState()
        val entry = WorldEntry("天气", "晴朗", constant = true)
        state.library.worldBooks["port"] = WorldBook("port", "港城设定", listOf(entry))
        scene { BookPage(state, "port", {}, {}) }.use { scene ->
            scene.settle()
            scene.click("编辑天气")
            val tabs = listOf("正文", "触发", "插入").map { scene.find(it)!!.boundsInRoot }
            assertEquals(180f, tabs[1].center.x, 1f)
            for ((left, right) in tabs.zipWithNext()) {
                assertEquals(left.right, right.left)
                assertEquals(left.width, right.width, 1f)
            }
            scene.click("触发")
            assertNotNull(scene.find("触发方式"))
            val resting = scene.find("概率与时效")!!.boundsInRoot
            assertEquals(tabs.first().left, resting.left)
            assertEquals(tabs.last().right, resting.right)
            fun touch(type: PointerEventType, x: Float) {
                time += 16_666_667L
                scene.sendPointerEvent(type, Offset(x, 440f), timeMillis = time / 1_000_000, type = PointerType.Touch)
                scene.render(time).close()
            }
            touch(PointerEventType.Press, 310f)
            for (x in 290 downTo 150 step 20) touch(PointerEventType.Move, x.toFloat())
            val outgoing = scene.find("概率与时效")!!.boundsInRoot
            val incoming = scene.find("角色设定前")!!.boundsInRoot
            assertEquals(0f, outgoing.left)
            assertEquals(360f, incoming.right)
            assertEquals(resting.left * 2, incoming.left - outgoing.right, 1f)
            for (x in 130 downTo 50 step 20) touch(PointerEventType.Move, x.toFloat())
            touch(PointerEventType.Release, 50f)
            scene.settle()
            val selected = scene.nodes().single { node ->
                node.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                    node.config.getOrNull(SemanticsProperties.Selected) == true &&
                    node.config[SemanticsProperties.Text].single().text == "插入"
            }
            assertEquals(tabs.last(), selected.boundsInRoot)
            assertEquals(resting.left, scene.find("角色设定前")!!.boundsInRoot.left)
            assertNotNull(scene.find("当前插入位置"))
        }
    }

    @Test
    fun expandedEntryShowsMarkdownThenRulesAndOnlyOneEntryStaysOpen() {
        val state = sampleState()
        val first = WorldEntry("城市交通", "# 渡口\n\n**末班船**", keys = listOf("码头"), secondaryKeys = listOf("夜晚"),
            position = BookPosition.BeforeCharacter, insertionOrder = 120.0, scanDepth = 3,
            rules = EntryRules(whole = true, delay = 2, recursionOnly = true, group = "航线", weight = 40))
        val second = WorldEntry("城市气候", "多云转晴", constant = true)
        state.library.worldBooks["port"] = WorldBook("port", "港城设定", listOf(first, second))
        scene { BookPage(state, "port", {}, {}) }.use {
            it.settle()
            val top = it.find("城市交通")!!.boundsInRoot.top
            it.click("城市交通")
            val aligned = it.find("城市交通")!!.boundsInRoot.top
            assertEquals(top, aligned)
            assertEquals(it.find("关联角色")!!.boundsInRoot.bottom, aligned, 1f)
            assertNull(it.find("# 渡口"))
            assertNull(it.find("**末班船**"))
            val body = assertNotNull(it.find("末班船")).boundsInRoot
            assertNotNull(it.find("关键词"))
            val trigger = assertNotNull(it.find("码头")).boundsInRoot
            val full = assertNotNull(it.find("全屏阅读")).boundsInRoot
            assertTrue(body.bottom <= trigger.top)
            assertTrue(full.center.y in trigger.top..trigger.bottom)
            assertTrue(full.left > trigger.right)
            for (value in listOf("至少一个出现 · 夜晚", "整词 · 最近 3 条", "角色设定前 · 顺序 120",
                "延迟 2 轮", "仅递归", "航线 · 权重 40")) assertNotNull(it.find(value), value)
            it.click("全屏阅读")
            assertNotNull(it.find("编辑条目"))
            back.press()
            it.settle()
            it.click("多云转晴")
            assertNull(it.find("顺序 120"))
            assertNotNull(it.find("全屏阅读"))
            val secondTop = it.find("城市气候")!!.boundsInRoot.top
            assertTrue(secondTop > aligned)
            it.click("城市气候")
            assertNull(it.find("全屏阅读"))
            assertEquals(secondTop, it.find("城市气候")!!.boundsInRoot.top, 1f)
        }
    }

    @Test
    fun entryHeightAnimatesInBothDirectionsAndCanReverse() {
        val state = sampleState()
        val first = WorldEntry("渡口", "从这里出发。\n\n**末班船**在九点离港。", constant = true)
        val next = WorldEntry("夜市", "入夜开市", constant = true)
        state.library.worldBooks["port"] = WorldBook("port", "港城设定", listOf(first, next))
        scene(320) { BookPage(state, "port", {}, {}) }.use { scene ->
            scene.settle()
            fun titleTop() = scene.find("渡口")!!.boundsInRoot.top
            fun rowHeight() = scene.find("夜市")!!.boundsInRoot.top - titleTop()
            fun toggle() = scene.find("渡口")!!.config[SemanticsActions.OnClick].action!!()
            val before = titleTop()
            val closed = rowHeight()
            toggle()
            scene.settle(7)
            val moving = titleTop()
            val opening = rowHeight()
            scene.settle()
            val open = rowHeight()
            assertEquals(before, moving)
            assertEquals(before, titleTop())
            assertTrue(closed < opening && opening < open)
            toggle()
            scene.settle(7)
            val closing = rowHeight()
            assertTrue(closed < closing && closing < open)
            toggle()
            scene.settle()
            assertEquals(open, rowHeight())
            scene.click("渡口")
            assertEquals(closed, rowHeight())
        }
    }

    @Test
    fun entryNearBottomOnlyHidesTheNecessaryPartOfTheCover() {
        val state = sampleState()
        val entries = List(9) { WorldEntry("地标$it", "港口", constant = true) }
        state.library.worldBooks["port"] = WorldBook("port", "港城设定", entries)
        scene { BookPage(state, "port", {}, {}) }.use {
            it.settle()
            val before = it.find("地标5")!!.boundsInRoot.top
            val tabs = it.find("关联角色")!!.boundsInRoot.top
            it.click("地标5")
            val after = it.find("地标5")!!.boundsInRoot.top
            assertTrue(after < before)
            assertTrue(after > it.find("关联角色")!!.boundsInRoot.bottom)
            assertEquals(before - after, tabs - it.find("关联角色")!!.boundsInRoot.top, 1f)
            assertEquals(780f - 12f, it.find("默认")!!.boundsInRoot.bottom, 2f)
        }
    }

    @Test
    fun filteredMarkdownEntryAlignsBelowSearch() {
        val state = sampleState()
        val content = "# 风向记录\n\n" + "海风从东面吹来。".repeat(240)
        val entries = listOf(WorldEntry("交通"), WorldEntry("天气预报", "晴", constant = true),
            WorldEntry("天气历史", content, constant = true))
        state.library.worldBooks["port"] = WorldBook("port", "港城设定", entries)
        scene { BookPage(state, "port", {}, {}) }.use {
            it.settle()
            it.click("查找条目")
            val search = it.nodes().single { node -> SemanticsActions.SetText in node.config }
            assertTrue(search.config[SemanticsActions.SetText].action!!(AnnotatedString("天气")))
            it.settle()
            fun searchBottom() = it.nodes().single { node -> SemanticsActions.SetText in node.config }.boundsInRoot.bottom
            val gap = it.find("天气预报")!!.boundsInRoot.top - searchBottom()
            val before = it.find("天气历史")!!.boundsInRoot.top
            it.click("天气历史")
            it.settle()
            val after = it.find("天气历史")!!.boundsInRoot.top
            assertTrue(after < before)
            assertEquals(gap, after - searchBottom())
            assertTrue(it.find("风向记录")!!.boundsInRoot.top > after)
        }
    }

    @Test
    fun searchExpandToggleNavigateAndReturn() {
        val state = sampleState()
        val entry = WorldEntry("世界基础设定", "# 现代都市\n开放世界", keys = listOf("地点"), secondaryKeys = listOf("港口"),
            position = BookPosition.AfterCharacter, insertionOrder = 200.0, rules = EntryRules(probability = 80.0))
        state.library.worldBooks["port"] = WorldBook("port", "港城设定", listOf(entry, entry.copy(title = "时间流逝系统",
            constant = true, keys = emptyList(), secondaryKeys = emptyList()), entry.copy(title = "历史", unsupported = "缺少关键词")))
        scene { BookPage(state, "port", {}, {}) }.use {
            it.settle()
            assertNull(it.find("顺序 200"))
            it.click("查找条目")
            assertTrue(it.nodes().single { node -> SemanticsActions.SetText in node.config }
                .config[SemanticsActions.SetText].action!!(AnnotatedString("港口")))
            it.settle()
            val match = it.find("港口")!!.config[SemanticsProperties.Text].single { text -> text.text == "港口" }
            assertTrue(match.spanStyles.any { span -> span.start == 0 && span.end == 2 })
            it.click("世界基础设定")
            assertNotNull(it.find("顺序 200"))
            assertTrue(it.nodes().first { node -> SemanticsProperties.ToggleableState in node.config }
                .config[SemanticsActions.OnClick].action!!())
            it.settle()
            assertFalse(state.library.worldBooks.getValue("port").entries.first().enabled)
            assertNotNull(it.find("顺序 200"))
            it.click("关联角色")
            it.click("阿岚")
            assertNotNull(it.find("新建会话"))
            back.press()
            it.settle()
            it.click("条目")
            assertNotNull(it.find("顺序 200"))
            assertEquals("港口", it.nodes().single { node -> SemanticsActions.SetText in node.config }
                .config[SemanticsProperties.EditableText].text)
        }
    }

    @Test
    fun addOpensBlankEditorAndKeepsUnpublishedSwitchOff() {
        val state = sampleState()
        state.library.worldBooks["port"] = WorldBook("port", "港城设定")
        scene { BookPage(state, "port", {}, {}) }.use { scene ->
            fun type(label: String, text: String) {
                assertTrue(scene.find(label)!!.config[SemanticsActions.SetText].action!!(AnnotatedString(text)))
                scene.settle()
            }
            scene.settle()
            scene.click("新增条目")
            type("条目名称", "待补充")
            back.press()
            scene.settle()
            val control = scene.find("启用待补充")!!
            assertTrue(SemanticsProperties.Disabled in control.config)
            assertEquals(androidx.compose.ui.state.ToggleableState.Off, control.config[SemanticsProperties.ToggleableState])
            assertTrue(control.boundsInRoot.height >= 48f && control.boundsInRoot.width >= 48f)
            scene.click("新增条目")
            assertEquals("", scene.find("条目名称")!!.config[SemanticsProperties.EditableText].text)
            type("条目名称", "夜市")
            type("条目正文", "天黑后开市")
            scene.click("触发")
            scene.click("常驻")
            back.press()
            scene.settle()
            assertEquals("夜市", state.library.book("port").entries.single().title)
            assertEquals("待补充", state.library.drafts("port").entries.getValue(1).entry.title)
            scene.click("编辑待补充")
            assertEquals("待补充", scene.find("条目名称")!!.config[SemanticsProperties.EditableText].text)
        }
    }

    @Test
    fun invalidEntryReturnsToDraftAndLocatesField() {
        val state = sampleState()
        val entry = WorldEntry("天气", "晴朗", keys = listOf("晴"))
        state.library.worldBooks["port"] = WorldBook("port", "港城设定", listOf(entry))
        scene { BookPage(state, "port", {}, {}) }.use {
            it.settle()
            it.click("编辑天气")
            it.click("触发")
            it.click("晴  ×")
            it.click("插入")
            it.click("请填写主关键词")
            assertNotNull(it.find("触发方式"))
            back.press()
            it.settle()
            assertNotNull(it.find("有草稿"))
            assertEquals(entry, state.library.worldBooks.getValue("port").entries.single())
            it.click("编辑天气")
            it.click("请填写主关键词")
            assertTrue(it.nodes().single { node -> node.config.getOrNull(SemanticsProperties.Focused) == true }
                .config[SemanticsActions.SetText].action!!(AnnotatedString("多云")))
            back.press()
            it.settle()
            assertEquals(listOf("多云"), state.library.worldBooks.getValue("port").entries.single().keys)
            assertTrue(state.library.drafts("port").entries.isEmpty())
        }
    }

    @Test
    fun openingBodyUsesFullWidthWithAndWithoutHeading() {
        val body = "你可以自由设定自己的年龄、外貌、家庭背景和职业。".repeat(3)
        for (prefix in listOf("# 人生 · 万象\n\n", "")) {
            val state = sampleState()
            val role = state.library.role("Lan").copy(openings = listOf(prefix + body))
            state.library.saveRole(role)
            state.show(role)
            scene(320) { RolePanel(state, {}) }.use {
                it.settle()
                val paragraph = assertNotNull(it.find(body))
                val text = paragraph.boundsInRoot
                val pencil = assertNotNull(it.find("编辑开场白")).boundsInRoot
                val chat = assertNotNull(it.find("新建会话")).boundsInRoot
                assertEquals(chat.left, text.left)
                assertEquals(chat.right, text.right)
                assertEquals(chat.right - 24f, pencil.center.x)
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(paragraph.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
                val layout = layouts.single()
                if (prefix.isEmpty()) {
                    assertTrue(pencil.center.y in text.top..text.top + layout.getLineBottom(0))
                    assertTrue(text.left + layout.getLineRight(0) <= pencil.left)
                } else {
                    val heading = assertNotNull(it.find("人生 · 万象")).boundsInRoot
                    assertTrue(pencil.center.y in heading.top..heading.bottom)
                    assertTrue(pencil.bottom <= text.top)
                }
                assertTrue(text.left + layout.getLineRight(1) > pencil.left)
                it.click("编辑开场白")
                val field = it.nodes().single { node -> SemanticsActions.SetText in node.config }
                assertEquals(prefix + body, field.config[SemanticsProperties.EditableText].text)
                back.press()
                it.settle()
                it.click("编辑角色")
                assertEquals(role.id, state.characterDraft?.role?.id)
            }
        }
    }

    @Test
    fun scrollingAndEditingPreserveTheRoleTab() {
        val state = sampleState()
        val role = state.library.role("Lan").copy(openings = listOf("早安。".repeat(600)), personality = "耐心")
        state.library.saveRole(role)
        state.show(role)
        scene(320) { RolePanel(state, {}) }.use {
            it.settle()
            val pencil = assertNotNull(it.find("编辑开场白")).boundsInRoot
            it.sendPointerEvent(PointerEventType.Scroll, Offset(160f, 430f), scrollDelta = Offset(0f, 40f))
            it.settle()
            assertTrue(it.find("开场白")!!.boundsInRoot.top < 100)
            val after = it.find("编辑开场白")?.boundsInRoot
            assertTrue(after == null || after.bottom < pencil.bottom)
            it.click("设定")
            assertNull(it.find("编辑开场白"))
            assertTrue(it.find("设定")!!.boundsInRoot.top < 100)
            it.click("编辑性格")
            assertTrue(it.nodes().single { node -> SemanticsActions.SetText in node.config }
                .config[SemanticsActions.SetText].action!!(AnnotatedString("沉着")))
            back.press()
            it.settle()
            assertEquals("沉着", state.roleDetail.personality)
            assertNotNull(it.find("编辑性格"))
            assertTrue(it.find("设定")!!.boundsInRoot.top < 100)
            it.click("正则")
            assertNotNull(it.find("新建正则"))
        }
    }

    @Test
    fun advancedNumbersRestoreAndLocateAfterSwitchingTabs() {
        val state = sampleState()
        val entry = WorldEntry("天气", "晴朗", constant = true)
        state.library.worldBooks["port"] = WorldBook("port", "港城设定", listOf(entry))
        scene(320) { BookPage(state, "port", {}, {}) }.use {
            it.settle()
            it.click("编辑天气")
            it.click("触发")
            it.click("概率与时效")
            assertTrue(it.nodes().first { node -> node.config.getOrNull(SemanticsProperties.EditableText)?.text == "100" }
                .config[SemanticsActions.SetText].action!!(AnnotatedString("")))
            it.settle()
            it.click("插入")
            back.press()
            it.settle()
            it.click("编辑天气")
            it.click("请填写 0 至 100")
            assertNotNull(it.find("触发方式"))
            assertEquals("", it.nodes().single { node -> node.config.getOrNull(SemanticsProperties.Focused) == true }
                .config[SemanticsProperties.EditableText].text)
        }
    }

    @Test
    fun invalidNamesRestoreWithoutRenamingLiveItems() {
        val state = sampleState()
        val role = state.library.role("Lan")
        state.editCharacter(role)
        scene {
            DetailOverlay(state.characterDraft) { CharacterEditor(state, it) }
        }.use {
            it.settle()
            assertTrue(it.nodes().single { node -> SemanticsActions.SetText in node.config }
                .config[SemanticsActions.SetText].action!!(AnnotatedString("")))
            back.press()
            it.settle()
            assertNull(state.characterDraft)
            assertEquals(role.title, state.library.role(role.id).title)
            state.editCharacter(state.library.role(role.id))
            it.settle()
            assertEquals("", state.characterDraft!!.role.title)
            assertTrue(it.nodes().single { node -> SemanticsActions.SetText in node.config }
                .config[SemanticsActions.SetText].action!!(AnnotatedString("岚")))
            back.press()
            it.settle()
            assertEquals("岚", state.library.role(role.id).title)
            assertNull(state.library.drafts(role.id).name)
        }
        scene { BookPage(state, "port", {}, {}) }.use {
            it.settle()
            it.click("编辑世界书")
            assertTrue(it.nodes().single { node -> SemanticsActions.SetText in node.config }
                .config[SemanticsActions.SetText].action!!(AnnotatedString("信使行会")))
            back.press()
            it.settle()
            assertEquals("港城设定", state.library.book("port").title)
            assertEquals("信使行会", state.library.drafts("port").name)
        }
    }

    @Test
    fun backWaitsForLatestWriteAndFailureCanBeRetried() = runBlocking {
        var text = ""
        var failed = true
        var closed = false
        val writes = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val saver = AutoSave(this, { text }) { value ->
            writes.add(value)
            gate.await()
            !failed
        }
        text = "甲"
        saver.flush()
        yield()
        text = "乙"
        failed = false
        saver.flush { closed = true }
        gate.complete(Unit)
        yield()
        yield()
        assertTrue(closed)
        assertEquals(listOf("甲", "乙"), writes)
        closed = false
        failed = true
        text = "丙"
        saver.flush { closed = true }
        yield()
        assertFalse(closed)
        failed = false
        saver.flush { closed = true }
        yield()
        assertTrue(closed)
        assertEquals(listOf("甲", "乙", "丙", "丙"), writes)
    }
}
