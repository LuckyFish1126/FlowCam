package com.flowcam.core.graphics

import com.flowcam.core.graphics.model.ColorGradingParams
import java.util.Locale

/**
 * 纯 Kotlin、无 Android 运行时依赖的带版本号调色参数序列化器。
 * 用于 DataStore 跨会话持久化与 Room 照片元数据快照，兼容 JVM 单元测试。
 */
object FilmGradingSerializer {
    const val SCHEMA_VERSION = 1

    fun encodeParams(p: ColorGradingParams): String {
        val c = p.clamped()
        val sb = StringBuilder(320)
        sb.append('{')
        sb.append("\"v\":").append(SCHEMA_VERSION)
        appendFloat(sb, "temperature", c.temperature)
        appendFloat(sb, "saturation", c.saturation)
        appendFloat(sb, "intensity", c.intensity)
        appendFloat(sb, "tint", c.tint)
        appendFloat(sb, "contrast", c.contrast)
        appendFloat(sb, "highlightCompression", c.highlightCompression)
        appendFloat(sb, "shadowLift", c.shadowLift)
        appendFloat(sb, "grain", c.grain)
        appendFloat(sb, "vignette", c.vignette)
        appendFloat(sb, "fade", c.fade)
        appendFloat(sb, "exposure", c.exposure)
        appendFloat(sb, "blacks", c.blacks)
        appendFloat(sb, "bloom", c.bloom)
        appendFloat(sb, "softFocus", c.softFocus)
        appendFloat(sb, "splitShadowR", c.splitShadowR)
        appendFloat(sb, "splitShadowG", c.splitShadowG)
        appendFloat(sb, "splitShadowB", c.splitShadowB)
        appendFloat(sb, "splitHighlightR", c.splitHighlightR)
        appendFloat(sb, "splitHighlightG", c.splitHighlightG)
        appendFloat(sb, "splitHighlightB", c.splitHighlightB)
        appendFloat(sb, "lutStrength", c.lutStrength)
        if (!c.lutId.isNullOrBlank()) {
            sb.append(",\"lutId\":\"").append(escapeJson(c.lutId)).append('"')
        }
        sb.append('}')
        return sb.toString()
    }

    fun decodeParams(json: String, fallback: ColorGradingParams = ColorGradingParams()): ColorGradingParams {
        if (json.isBlank()) return fallback
        val numbers = extractNumbers(json)
        val lutId = extractString(json, "lutId")
        return ColorGradingParams(
            temperature = numbers["temperature"] ?: fallback.temperature,
            saturation = numbers["saturation"] ?: fallback.saturation,
            intensity = numbers["intensity"] ?: fallback.intensity,
            tint = numbers["tint"] ?: fallback.tint,
            contrast = numbers["contrast"] ?: fallback.contrast,
            highlightCompression = numbers["highlightCompression"] ?: fallback.highlightCompression,
            shadowLift = numbers["shadowLift"] ?: fallback.shadowLift,
            grain = numbers["grain"] ?: fallback.grain,
            vignette = numbers["vignette"] ?: fallback.vignette,
            fade = numbers["fade"] ?: fallback.fade,
            exposure = numbers["exposure"] ?: fallback.exposure,
            blacks = numbers["blacks"] ?: fallback.blacks,
            bloom = numbers["bloom"] ?: fallback.bloom,
            softFocus = numbers["softFocus"] ?: fallback.softFocus,
            splitShadowR = numbers["splitShadowR"] ?: fallback.splitShadowR,
            splitShadowG = numbers["splitShadowG"] ?: fallback.splitShadowG,
            splitShadowB = numbers["splitShadowB"] ?: fallback.splitShadowB,
            splitHighlightR = numbers["splitHighlightR"] ?: fallback.splitHighlightR,
            splitHighlightG = numbers["splitHighlightG"] ?: fallback.splitHighlightG,
            splitHighlightB = numbers["splitHighlightB"] ?: fallback.splitHighlightB,
            lutStrength = numbers["lutStrength"] ?: fallback.lutStrength,
            lutId = lutId ?: fallback.lutId
        ).clamped()
    }

    fun encodeGradeMap(grades: Map<String, ColorGradingParams>): String {
        if (grades.isEmpty()) return "{\"schemaVersion\":$SCHEMA_VERSION,\"grades\":{}}"
        val sb = StringBuilder(grades.size * 256)
        sb.append("{\"schemaVersion\":").append(SCHEMA_VERSION).append(",\"grades\":{")
        var first = true
        for ((filterId, params) in grades) {
            if (!first) sb.append(',')
            first = false
            sb.append('"').append(escapeJson(filterId)).append("\":")
            sb.append(encodeParams(params))
        }
        sb.append("}}")
        return sb.toString()
    }

    fun decodeGradeMap(
        json: String,
        defaultsProvider: (String) -> ColorGradingParams = { ColorGradingParams() }
    ): Map<String, ColorGradingParams> {
        if (json.isBlank()) return emptyMap()
        val gradesMarker = json.indexOf("\"grades\"")
        if (gradesMarker < 0) return emptyMap()
        val startBrace = json.indexOf('{', gradesMarker)
        if (startBrace < 0) return emptyMap()

        val result = linkedMapOf<String, ColorGradingParams>()
        var i = startBrace + 1
        val n = json.length
        while (i < n) {
            while (i < n && (json[i].isWhitespace() || json[i] == ',')) i++
            if (i >= n || json[i] == '}') break
            if (json[i] != '"') break
            val keyEnd = findClosingQuote(json, i + 1)
            if (keyEnd < 0) break
            val key = unescapeJson(json.substring(i + 1, keyEnd))
            val objStart = json.indexOf('{', keyEnd + 1)
            if (objStart < 0) break
            val objEnd = findMatchingBrace(json, objStart)
            if (objEnd < 0) break
            val body = json.substring(objStart, objEnd + 1)
            result[key] = decodeParams(body, defaultsProvider(key))
            i = objEnd + 1
        }
        return result
    }

    private fun appendFloat(sb: StringBuilder, key: String, value: Float) {
        val safe = if (value.isFinite()) value else 0f
        sb.append(",\"").append(key).append("\":").append(String.format(Locale.US, "%.4f", safe))
    }

    private fun extractNumbers(json: String): Map<String, Float> {
        val map = HashMap<String, Float>(24)
        val regex = Regex("\"([A-Za-z0-9_]+)\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)")
        regex.findAll(json).forEach { match ->
            val key = match.groupValues[1]
            val value = match.groupValues[2].toFloatOrNull()
            if (value != null && value.isFinite()) {
                map[key] = value
            }
        }
        return map
    }

    private fun extractString(json: String, key: String): String? {
        val regex = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
        val match = regex.find(json) ?: return null
        return unescapeJson(match.groupValues[1])
    }

    private fun findClosingQuote(s: String, start: Int): Int {
        var i = start
        while (i < s.length) {
            if (s[i] == '\\') {
                i += 2
                continue
            }
            if (s[i] == '"') return i
            i++
        }
        return -1
    }

    private fun findMatchingBrace(s: String, openIndex: Int): Int {
        var depth = 0
        var inString = false
        var i = openIndex
        while (i < s.length) {
            val ch = s[i]
            if (inString) {
                if (ch == '\\') i++
                else if (ch == '"') inString = false
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
            i++
        }
        return -1
    }

    private fun escapeJson(raw: String): String =
        raw.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun unescapeJson(raw: String): String =
        raw.replace("\\\"", "\"").replace("\\\\", "\\")
}
