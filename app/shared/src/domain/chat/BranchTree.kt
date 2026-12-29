package io.github.kineks0_0.luminaweave.domain.chat

/** 同一节点在总览里只出现一次。选中并列选项时，沿最近访问的子分支走到末尾。 */
internal class BranchTree(private val branches: List<Branch>, private val active: Branch) {
    class Node(private val original: ChatMessage, private val index: Int, var target: Branch) {
        val id get() = original.id
        val parentId get() = original.parentId
        // 节点可跨正文更新复用，退场中的已删除节点沿用原快照。
        val message get() = target.rowAt(index, original)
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
            val path = branch.treePath
            val tip = path.lastOrNull() ?: continue
            order[branch] = index
            // 从末端找到共享前文，只按原顺序接入尚未建树的后缀。
            val start = path.indexOfLast { it.id in nodes } + 1
            for (i in start until path.size) {
                val message = path[i]
                val node = Node(message, i, branch)
                nodes[message.id] = node
                childrenOf(message.parentId).add(node)
            }
            nodes.getValue(tip.id).include(branch, 1)
        }

        // 父节点总在子节点之前加入，倒序即可把每个分支末端的引用和目标汇总到祖先。
        for (node in nodes.values.toList().asReversed()) {
            val parent = node.parentId
            if (parent != 0) nodes.getValue(parent).include(node.target, node.references)
        }
    }

    private fun childrenOf(parent: Int) = if (parent == 0) roots else nodes.getValue(parent).children
    /** 共享历史在所有分支中只遍历一次。 */
    val messages get() = nodes.values.asSequence().map { it.message }
    fun nodeOrNull(id: Int) = nodes[id]
    fun node(id: Int) = nodes.getValue(id)
    fun siblings(message: ChatMessage): List<Node> = childrenOf(message.parentId)

    sealed class Entry(val key: String, val target: Branch?)
    class Message(val node: Node, val choice: Boolean) : Entry("message:${node.id}", node.target)
    class Ending(val branch: Branch) : Entry("end:${branch.id}", branch)
    class Fold(val anchor: Int, val count: Int, val branches: Boolean) :
        Entry(if (branches) "branches:$anchor" else "messages:$anchor", null)

    class Row(val entry: Entry, val depth: Int, val guides: Set<Int>, val startsFork: Boolean)

    /** 仅总览折叠消息和候选。快捷切换始终使用原来的顺序和目标分支。 */
    fun rows(current: Int? = null, expanded: Set<String> = emptySet()): List<Row> = buildList {
        val endings = branches.groupBy { it.treePath.lastOrNull()?.id ?: 0 }
        val stack = ArrayDeque<Row>()

        fun choices(parent: Node?, depth: Int, guides: Set<Int>) {
            val children = parent?.children ?: roots
            val id = parent?.id ?: 0
            val options = mutableListOf<Entry>()
            for (child in children) options.add(Message(child, true))
            // 一条路线可能恰好停在另一条路线中间，仍要能选中它的末尾。
            for (branch in endings[id].orEmpty()) options.add(Ending(branch))
            val preferred = options.indexOfFirst { it.target == (parent?.target ?: active) }
            if (preferred > 0) options.add(0, options.removeAt(preferred))
            if (options.size > 2) {
                val fold = Fold(id, options.size - 2, true)
                if (fold.key !in expanded) options.subList(2, options.size).clear()
                options.add(2, fold)
            }
            // 连续多轮候选时，子树最多的路线沿原竖线继续，避免每轮都增加缩进。
            val trunk = options.filterIsInstance<Message>().maxByOrNull { it.node.references }
                ?.takeIf { it.node.references > 1 }
            if (trunk != null) {
                options.remove(trunk)
                options.add(trunk)
            }
            for (entry in options.asReversed()) {
                val fork = parent != null && entry !== trunk
                val lines = if (fork && entry !== options.last()) guides + depth else guides
                stack.addLast(Row(entry, if (fork) depth + 1 else depth, lines, fork))
            }
        }

        choices(null, 0, emptySet())
        while (stack.isNotEmpty()) {
            val row = stack.removeLast()
            add(row)
            var node = (row.entry as? Message)?.node ?: continue
            fun append(entry: Entry) = add(Row(entry, row.depth, row.guides, false))
            while (true) {
                val run = mutableListOf<Node>()
                while (node.children.size == 1 && node.children.first().references == node.references) {
                    node = node.children.first()
                    run.add(node)
                    if (node.id == current) break
                }
                if (run.isEmpty()) break
                val last = run.removeAt(run.lastIndex)
                if (run.size > 1) {
                    val fold = Fold(run.first().id, run.size, false)
                    append(fold)
                    if (fold.key !in expanded) run.clear()
                }
                for (middle in run) append(Message(middle, false))
                append(Message(last, false))
                if (last.id != current) break
            }
            if (node.children.isNotEmpty() || node.references > 1) choices(node, row.depth, row.guides)
        }
    }
}

/** 按消息 ID 找到两条路线的共同前缀，当前路线只取已读原文。 */
internal class BranchComparison(path: List<ChatMessage>, val target: Branch) {
    val fork: ChatMessage?
    val current: List<ChatMessage>
    val other: List<ChatMessage>

    init {
        val destination = target.messages.toList()
        var shared = 0
        while (shared < path.size && shared < destination.size && path[shared].id == destination[shared].id) shared++
        fork = path.getOrNull(shared - 1)
        current = path.drop(shared)
        other = destination.drop(shared)
    }
}
