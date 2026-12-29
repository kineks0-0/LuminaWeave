package io.github.kineks0_0.luminaweave.domain.plugin.web

internal enum class WebDependency(val label: String) {
    Helper("酒馆助手注入"), JQuery("jQuery"), Lodash("Lodash"), Yaml("js-yaml"),
    Patch("JSON Patch"), Zod("Zod"), Tailwind("Tailwind CSS"), Vue("Vue 3")
}

internal data class WebPerformance(
    val warm: Int = 0,
    val keep: Int = 3,
    val running: Int = 0,
    val reuse: Boolean = false,
    val preload: Int = 0,
    val defer: Boolean = true,
    val stagger: Boolean = true,
    val animate: Boolean = true,
    val maxLoads: Int = 2,
    val throttle: Boolean = false,
    val prewarm: Boolean = true
) {
    fun withLimit(count: Int) = copy(keep = count, running = minOf(running, count), preload = minOf(preload, count))
    val label get() = WebPreset.entries.firstOrNull { it.performance == this }?.label ?: "自定义"
}

internal enum class WebPreset(val label: String, val performance: WebPerformance) {
    Saver("节能", WebPerformance(keep = 0, prewarm = false)),
    Balanced("平衡", WebPerformance()),
    Fast("高性能", WebPerformance(warm = 1, keep = 6, running = 2, reuse = true, preload = 1)),
    Extreme("极致", WebPerformance(warm = 3, keep = 12, running = 6, reuse = true, preload = 2, defer = false))
}

internal enum class WebRestore(val label: String) {
    Latest("仅最后一条消息"), Dwell("旧消息停留后恢复"), All("全部可见网页")
}

internal data class WebPreview(
    val enabled: Boolean = true,
    val automatic: Boolean = true,
    val mode: WebRestore = WebRestore.Latest,
    val seconds: Int = 2,
    val latestLimit: Int = 0,
    val capacity: Int = 128,
    val loadMissing: Boolean = true
) {
    val canPreload get() = !enabled || loadMissing

    // null 表示只响应点击。
    fun delayMillis(latest: Boolean, fromEnd: Int = 1): Long? = when {
        !automatic -> null
        mode == WebRestore.Latest && latestLimit > 0 && fromEnd > latestLimit -> null
        latest || mode == WebRestore.All -> 0L
        mode == WebRestore.Dwell -> seconds * 1000L
        else -> null
    }
}

internal data class WebPreferences(
    val dependencies: Set<WebDependency> = WebDependency.entries.toSet(),
    val performance: WebPerformance = WebPerformance(),
    val monitor: Boolean = false,
    val expanded: Boolean = false,
    val interval: Int = 1000,
    val preview: WebPreview = WebPreview(),
    val keepLatest: Boolean = true,
    val keepLatestLimit: Int = 0
) {
    fun values() = buildMap<String, Int> {
        fun flag(key: String, enabled: Boolean) = put(key, if (enabled) 1 else 0)
        for (lib in WebDependency.entries) flag("webLib${lib.name}", lib in dependencies)
        with(performance) {
            flag("webPrewarm", prewarm)
            put("webWarm", warm)
            put("webKeep", keep)
            put("webRunning", running)
            put("webPreload", preload)
            flag("webReuse", reuse)
            flag("webDefer", defer)
            flag("webStagger", stagger)
            flag("webAnimate", animate)
            put("webMaxLoads", maxLoads)
            flag("webThrottle", throttle)
        }
        flag("webKeepLatest", keepLatest)
        put("webKeepLatestLimit", keepLatestLimit)
        flag("webPreview", preview.enabled)
        flag("webAutomatic", preview.automatic)
        put("webFrameCapacity", preview.capacity)
        flag("webLoadMissing", preview.loadMissing)
        put("webRestore", preview.mode.ordinal)
        put("webDwell", preview.seconds)
        put("webLatestLimit", preview.latestLimit)
        flag("webMonitor", monitor)
        flag("webExpanded", expanded)
        put("webInterval", interval)
    }

    companion object {
        fun read(values: Map<String, Int>): WebPreferences {
            val keep = (values["webKeep"] ?: 3).coerceIn(0, 30)
            return WebPreferences(
                dependencies = WebDependency.entries.filterTo(mutableSetOf()) { values["webLib${it.name}"] != 0 },
                performance = WebPerformance(
                    warm = (values["webWarm"] ?: 0).coerceIn(0, 3),
                    keep = keep,
                    running = (values["webRunning"] ?: 0).coerceIn(0, keep),
                    preload = (values["webPreload"] ?: 0).coerceIn(0, minOf(keep, 2)),
                    reuse = values["webReuse"] == 1,
                    defer = values["webDefer"] != 0,
                    stagger = values["webStagger"] != 0,
                    animate = values["webAnimate"] != 0,
                    maxLoads = (values["webMaxLoads"] ?: 2).coerceIn(0, 4),
                    throttle = values["webThrottle"] == 1,
                    prewarm = values["webPrewarm"] == 1
                ).let { options ->
                    // 旧版没有独立开关，仅完整匹配节能预设时默认关闭。
                    if ("webPrewarm" !in values && options != WebPreset.Saver.performance) options.copy(prewarm = true)
                    else options
                },
                keepLatest = values["webKeepLatest"] != 0,
                keepLatestLimit = (values["webKeepLatestLimit"] ?: 0).coerceIn(0, 30),
                preview = WebPreview(
                    enabled = values["webPreview"] != 0,
                    automatic = values["webAutomatic"] != 0,
                    mode = WebRestore.entries.getOrNull(values["webRestore"] ?: -1) ?: WebRestore.Latest,
                    seconds = (values["webDwell"] ?: 2).coerceIn(1, 30),
                    latestLimit = (values["webLatestLimit"] ?: 0).coerceIn(0, 30),
                    capacity = (values["webFrameCapacity"] ?: 128).coerceIn(1, 512),
                    loadMissing = values["webLoadMissing"] != 0
                ),
                monitor = values["webMonitor"] == 1,
                expanded = values["webExpanded"] == 1,
                interval = values["webInterval"]?.takeIf { it in listOf(500, 1000, 2000) } ?: 1000
            )
        }
    }
}
