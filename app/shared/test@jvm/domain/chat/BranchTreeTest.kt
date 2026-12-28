package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.app.AppState
import kotlin.test.*

class BranchTreeTest {
    @Test
    fun changingContentKeepsTopologyAndReadsTheLatestNode() {
        val chat = AppState(false).current
        val branch = chat.active
        val first = ChatMessage(1, 0, true, "去哪？")
        val reply = ChatMessage(2, 1, false, "码", interrupted = true)
        branch.messages.addAll(listOf(first, reply))
        chat.branches.add(Branch(2, listOf(first, ChatMessage(3, 1, false, "钟楼"))))
        val tree = chat.tree
        val node = tree.node(reply.id)
        branch.messages[1] = reply.copy(text = "码头")
        assertSame(tree, chat.tree)
        assertEquals("码头", node.message.text)
        branch.messages[1] = reply.copy(text = "东岸", interrupted = false, contentRevision = 1)
        assertSame(tree, chat.tree)
        assertEquals("东岸", tree.siblings(reply).first().message.text)
        branch.messages.removeAt(1)
        assertNotSame(tree, chat.tree)
        assertEquals(listOf(3), chat.tree.siblings(reply).map { it.id })
        branch.messages.add(ChatMessage(4, 1, false, "西岸"))
        assertEquals(listOf(4, 3), chat.tree.siblings(reply).map { it.id })
        assertEquals(2, node.message.id)
    }

    @Test
    fun sharedTipsCountEachBranchAndKeepTheActiveDraft() {
        val start = ChatMessage(1, 0, true, "去哪？")
        val reply = ChatMessage(2, 1, false, "码头")
        val full = Branch(1, listOf(start, reply), visited = 10)
        val shorter = Branch(2, listOf(start))
        val active = Branch(3, listOf(start), draft = "去钟楼")
        val tree = BranchTree(listOf(full, shorter, active, Branch(4, emptyList())), active)

        assertEquals(listOf(start, reply), tree.messages.toList())
        assertEquals(3, tree.node(start.id).references)
        assertSame(active, tree.node(start.id).target)
        assertEquals(1, tree.node(reply.id).references)
        assertSame(full, tree.node(reply.id).target)
        val rows = tree.rows(start.id)
        val fold = rows.map { it.entry }.filterIsInstance<BranchTree.Fold>().single()
        assertTrue(fold.branches)
        assertEquals(1, fold.count)
        assertTrue(rows.any { it.entry is BranchTree.Ending && it.entry.branch == active })
        val all = tree.rows(start.id, setOf(fold.key)).map { it.entry }
        assertEquals(setOf(2, 3, 4), all.filterIsInstance<BranchTree.Ending>().map { it.branch.id }.toSet())
        assertEquals(all.size, all.distinctBy { it.key }.size)
    }

    @Test
    fun equallyRecentDescendantsFollowBranchOrderAcrossSubtrees() {
        val start = ChatMessage(1, 0, true, "去哪？")
        val tower = ChatMessage(2, 1, false, "钟楼")
        val port = ChatMessage(3, 1, false, "码头")
        val next = ChatMessage(4, 3, true, "登船")
        val opening = ChatMessage(5, 0, false, "另一个开场")
        val original = Branch(1, listOf(start, port))
        val first = Branch(3, listOf(start, port, next), visited = 8)
        val second = Branch(2, listOf(start, tower), visited = 8)
        val active = Branch(4, listOf(opening))
        val tree = BranchTree(listOf(original, first, second, active), active)

        assertEquals(listOf(start, opening), tree.siblings(start).map { it.message })
        assertEquals(listOf(port, tower), tree.siblings(port).map { it.message })
        assertEquals(2, tree.node(port.id).references)
        assertSame(first, tree.node(port.id).target)
        assertSame(first, tree.node(start.id).target)
        assertSame(second, tree.node(tower.id).target)
        val choices = tree.rows().map { it.entry }.filterIsInstance<BranchTree.Message>().filter { it.choice }
        assertEquals(listOf(opening, start, tower, port, next), choices.map { it.node.message })
        assertSame(first, choices.last { it.node.message == port }.target)
        assertEquals(listOf(port, tower), tree.siblings(port).map { it.message })
    }

    @Test
    fun foldingKeepsTheForkReadingPositionAndBothEndsOfEachRoute() {
        val path = (1..13).map { ChatMessage(it, it - 1, true, "第 $it 条") }
        val short = ChatMessage(14, 4, false, "留在原地")
        val active = Branch(1, path)
        val tree = BranchTree(listOf(active, Branch(2, path.take(4) + short)), active)
        fun messages(rows: List<BranchTree.Row>) = rows.map { it.entry }
            .filterIsInstance<BranchTree.Message>().map { it.node.message.id }
        val rows = tree.rows(9)
        assertEquals(listOf(1, 4, 5, 9, 13, 14), messages(rows))
        val folds = rows.map { it.entry }.filterIsInstance<BranchTree.Fold>()
        assertEquals(listOf(2, 3, 3), folds.map { it.count })
        assertEquals(listOf(1, 4, 5, 6, 7, 8, 9, 13, 14), messages(tree.rows(9, setOf(folds[1].key))))
        assertEquals((1..14).toList(), messages(tree.rows(9, folds.map { it.key }.toSet())))
        assertEquals(messages(rows), messages(tree.rows(9)))
    }

    @Test
    fun comparisonUsesSharedIdsAndStopsAtEachPreviewedPosition() {
        val start = ChatMessage(1, 0, true, "去哪？")
        val one = ChatMessage(2, 1, false, "码头")
        val two = ChatMessage(3, 1, false, "码头")
        val target = Branch(2, listOf(start, two))
        val preview = BranchComparison(listOf(start, one), target)
        target.messages.add(ChatMessage(4, 3, true, "登船"))
        assertSame(start, preview.fork)
        assertEquals(listOf(one), preview.current)
        assertEquals(listOf(two), preview.other)
        assertTrue(BranchComparison(listOf(start), target).current.isEmpty())
        assertTrue(BranchComparison(listOf(start, one), Branch(3, listOf(start))).other.isEmpty())
        assertNull(BranchComparison(listOf(ChatMessage(5, 0, false, "晚安")), target).fork)
    }
}
