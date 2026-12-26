package io.github.kineks0_0.luminaweave.domain.library

import kotlinx.serialization.json.*

internal data class EdgeGradient(val color: Int? = null, val opacity: Float = 1f)

internal enum class HintStyle { Light, Dark, Shadow }

internal data class WallpaperStyle(
    val shade: Float = .45f,
    val top: EdgeGradient? = null,
    val bottom: EdgeGradient? = null,
    val topBlur: Float = 1f,
    val bottomBlur: Float = 1f,
    val dark: Boolean? = null,
    val hintStyle: HintStyle = HintStyle.Dark
) {
    fun payload(): String {
        if (this == WallpaperStyle(shade)) return shade.toString()
        return buildJsonObject {
            put("shade", shade)
            if (hintStyle != HintStyle.Dark) put("hintStyle", hintStyle.name)
            dark?.let { put("dark", it) }
            put("topBlur", topBlur)
            put("bottomBlur", bottomBlur)
            fun edge(name: String, gradient: EdgeGradient?) {
                if (gradient != null) putJsonObject(name) {
                    put("opacity", gradient.opacity)
                    gradient.color?.let { put("color", it) }
                }
            }
            edge("top", top)
            edge("bottom", bottom)
        }.toString()
    }

    companion object {
        fun read(payload: String): WallpaperStyle {
            fun level(value: Float) = value.also { require(it in 0f..1f) }
            payload.toFloatOrNull()?.let { return WallpaperStyle(level(it)) }
            val row = Json.parseToJsonElement(payload).jsonObject
            fun edge(name: String) = row[name]?.jsonObject?.let {
                EdgeGradient(it["color"]?.jsonPrimitive?.int, level(it.getValue("opacity").jsonPrimitive.float))
            }
            fun blur(name: String) = level(row[name]?.jsonPrimitive?.float ?: 1f)
            return WallpaperStyle(level(row.getValue("shade").jsonPrimitive.float), edge("top"), edge("bottom"),
                blur("topBlur"), blur("bottomBlur"), row["dark"]?.jsonPrimitive?.boolean,
                row["hintStyle"]?.jsonPrimitive?.content?.let(HintStyle::valueOf) ?: HintStyle.Dark)
        }
    }
}
