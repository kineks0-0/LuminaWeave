package io.github.kineks0_0.luminaweave.domain.chat

/** 同一节点在总览里只出现一次。选中并列选项时，沿最近访问的子分支走到末尾。 */
internal class BranchTree(branches: List<Branch>, active: Branch) {
    class Node(val message: ChatMessage, var target: Branch) {
        var references = 1
        val children = mutableListOf<Node>()
    }

    private val nodes = mutableMapOf<Int, Node>()
    private val roots = mutableListOf<Node>()

    init {
        for (branch in branches) {
            for (message in branch.messages) {
                val existing = nodes[message.id]
                if (existing != null) {
                    existing.references++
                    // 总览里的共享节点优先沿当前分支回看，保留当前草稿。其他子树取最近到访的末尾。
                    if (branch == active || (existing.target != active && branch.visited > existing.target.visited)) {
                        existing.target = branch
                    }
                } else {
                    val node = Node(message, branch)
                    nodes[message.id] = node
                    childrenOf(message.parentId).add(node)
                }
            }
        }
    }

    private fun childrenOf(parent: Int) = if (parent == 0) roots else nodes.getValue(parent).children
    /** 共享历史在所有分支中只遍历一次。 */
    val messages get() = nodes.values.asSequence().map { it.message }
    fun node(id: Int) = nodes.getValue(id)
    fun siblings(message: ChatMessage): List<Node> = childrenOf(message.parentId)

    /** 每行只在实际分叉处增加缩进，长对话中的连续消息共用一条竖线。 */
    data class Row(val node: Node, val depth: Int, val guides: Set<Int>, val startsFork: Boolean)

    fun rows(): List<Row> = buildList {
        val stack = ArrayDeque<Row>()
        for (root in roots.asReversed()) stack.addLast(Row(root, 0, emptySet(), false))
        while (stack.isNotEmpty()) {
            val row = stack.removeLast()
            add(row)
            val children = row.node.children
            for (child in children.asReversed()) {
                if (children.size == 1) {
                    stack.addLast(Row(child, row.depth, row.guides, false))
                } else {
                    val guides = if (child == children.last()) row.guides else row.guides + row.depth
                    stack.addLast(Row(child, row.depth + 1, guides, true))
                }
            }
        }
    }
}
