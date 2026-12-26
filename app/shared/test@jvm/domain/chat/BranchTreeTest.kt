package io.github.kineks0_0.luminaweave.domain.chat

import kotlin.test.*

class BranchTreeTest {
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
    }
}
