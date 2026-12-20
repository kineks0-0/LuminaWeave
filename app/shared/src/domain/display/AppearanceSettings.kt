package io.github.kineks0_0.luminaweave.domain.display

internal enum class Paint(val label: String) {
    Page("页面背景"), Panel("面板背景"), Button("主按钮"), Selection("选中态"),
    Send("发送按钮"), SendIcon("发送图标"),
    Mine("我的气泡"), Reply("回复气泡"), MyText("我的文字"), ReplyText("回复文字")
}

internal enum class Follow(val label: String) {
    Separate("各自设置"), User("我的消息跟随 AI"), Assistant("AI 跟随我的消息")
}

internal data class Typesetting(
    val size: Int = 18, val heightPercent: Int = 0, val spacingQuarters: Int = 0, val paragraph: Int = 0
)

internal data class Bubble(
    val enabled: Boolean, val width: Int, val radius: Int = 25, val horizontal: Int = 17,
    val vertical: Int = 11, val opacity: Int = 100
) {
    companion object {
        // 0 保留原来用户消息在宽屏上的宽度上限。
        fun default(user: Boolean) = Bubble(user, if (user) 0 else 90)
    }
}

internal const val StylePrefix = "style."

// 颜色存为不透明 ARGB，0 表示自动。气泡透明度单独保存。
internal data class AppearanceSettings(
    val seed: Int = 0, val light: Map<Paint, Int> = emptyMap(), val dark: Map<Paint, Int> = emptyMap(),
    val mine: Bubble = Bubble.default(true), val reply: Bubble = Bubble.default(false),
    val myType: Typesetting = Typesetting(), val replyType: Typesetting = Typesetting(),
    val follow: Follow = Follow.Separate, val gap: Int = 27, val wrapWeb: Boolean = false
) {
    fun overrides(night: Boolean) = if (night) dark else light
    fun bubble(user: Boolean) = if (user) mine else reply
    fun follows(user: Boolean) = follow == if (user) Follow.User else Follow.Assistant
    fun type(user: Boolean) = if (user != follows(user)) myType else replyType

    fun preferences() = buildMap {
        fun side(key: String, bubble: Bubble, type: Typesetting) {
            put(key + "enabled", if (bubble.enabled) 1 else 0)
            put(key + "width", bubble.width)
            put(key + "radius", bubble.radius)
            put(key + "horizontal", bubble.horizontal)
            put(key + "vertical", bubble.vertical)
            put(key + "opacity", bubble.opacity)
            put(key + "size", type.size)
            put(key + "height", type.heightPercent)
            put(key + "spacing", type.spacingQuarters)
            put(key + "paragraph", type.paragraph)
        }
        side("style.user.", mine, myType)
        side("style.reply.", reply, replyType)
        put("style.seed", seed)
        put("style.follow", follow.ordinal)
        put("style.gap", gap)
        put("style.wrapWeb", if (wrapWeb) 1 else 0)
        for (role in Paint.entries) {
            put("style.light.$role", light[role] ?: 0)
            put("style.dark.$role", dark[role] ?: 0)
        }
    }

    companion object {
        fun read(prefs: Map<String, Int>): AppearanceSettings {
            fun colors(prefix: String) = Paint.entries.mapNotNull { role ->
                prefs[prefix + role]?.takeIf { it != 0 }?.let { role to it }
            }.toMap()
            fun bubble(key: String, user: Boolean): Bubble {
                val base = Bubble.default(user)
                return Bubble(prefs[key + "enabled"]?.let { it == 1 } ?: base.enabled,
                    prefs[key + "width"]?.takeIf { it in 60..100 } ?: base.width,
                    (prefs[key + "radius"] ?: 25).coerceIn(0, 32),
                    (prefs[key + "horizontal"] ?: 17).coerceIn(0, 24),
                    (prefs[key + "vertical"] ?: 11).coerceIn(0, 24),
                    (prefs[key + "opacity"] ?: 100).coerceIn(0, 100))
            }
            fun type(key: String) = Typesetting(
                (prefs[key + "size"] ?: 18).coerceIn(12, 32),
                prefs[key + "height"]?.takeIf { it in 120..220 } ?: 0,
                (prefs[key + "spacing"] ?: 0).coerceIn(0, 16),
                (prefs[key + "paragraph"] ?: 0).coerceIn(0, 32))
            return AppearanceSettings(
                prefs["style.seed"] ?: 0, colors("style.light."), colors("style.dark."),
                bubble("style.user.", true), bubble("style.reply.", false),
                type("style.user."), type("style.reply."),
                Follow.entries.getOrNull(prefs["style.follow"] ?: 0) ?: Follow.Separate,
                (prefs["style.gap"] ?: 27).coerceIn(0, 48), prefs["style.wrapWeb"] == 1)
        }
    }
}
