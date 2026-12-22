// 确定的条件优先，只有无法决定时才调用文字模型。
host.onReplyCompleted(({ groups, floor, tags }) => {
    const plans = []
    groups.forEach((group, index) => {
        if (!group.enabled) return
        const checks = []
        if (group.tag) checks.push(tags.length > 0)
        if (group.interval > 0) checks.push(floor % group.interval === 0)
        const matches = group.all ? checks.every(Boolean) : checks.some(Boolean)
        if (group.all && !matches) return
        const judge = group.judge && (group.all || !matches)
        if (!judge && (!matches || !checks.length)) return
        const direct = !judge && group.tag && !group.text && tags.length >= group.count
        plans.push({index, judge, prompts: direct ? tags.slice(0, group.count) : []})
    })
    return plans
})
