package io.github.kineks0_0.luminaweave.domain.chat

/** 同一节点在总览里只出现一次。选中并列选项时，沿最近访问的子分支走到末尾。 */
internal class BranchTree(branches: List<Branch>, active: Branch) {
    class Node(val message: ChatMessage, var target: Branch) {
        var references = 0
        val children = mutableListOf<Node>()
    }

    private val nodes = mutableMapOf<Int, Node>()
    private val roots = mutableListOf<Node>()

    init {
        val order = mutableMapOf<Branch, Int>()
        fun Node.include(branch: Branch, count: Int) {
            references += count
            if (target == active || target == branch) return
            // 共享节点优先回到当前分支，其次取最近访问的分支，访问时间相同时保留原顺序。
            if (branch == active || branch.visited > target.visited ||
                (branch.visited == target.visited && order.getValue(branch) < order.getValue(target))) {
                target = branch
            }
        }

        for ((index, branch) in branches.withIndex()) {
            val path = branch.messages.toList()
            val tip = path.lastOrNull() ?: continue
            order[branch] = index
            // 从末端找到共享前文，只按原顺序接入尚未建树的后缀。
            val start = path.indexOfLast { it.id in nodes } + 1
            for (i in start until path.size) {
                val message = path[i]
                val node = Node(message, branch)
                nodes[message.id] = node
                childrenOf(message.parentId).add(node)
            }
            nodes.getValue(tip.id).include(branch, 1)
        }

        // 父节点总在子节点之前加入，倒序即可把每个分支末端的引用和目标汇总到祖先。
        for (node in nodes.values.toList().asReversed()) {
            val parent = node.message.parentId
            if (parent != 0) nodes.getValue(parent).include(node.target, node.references)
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
