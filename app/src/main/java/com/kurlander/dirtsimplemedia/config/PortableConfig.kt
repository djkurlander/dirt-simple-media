package com.kurlander.dirtsimplemedia.config

import com.kurlander.dirtsimplemedia.policy.OrientationPreference
import com.kurlander.dirtsimplemedia.policy.PictureCaptionMode
import com.kurlander.dirtsimplemedia.policy.ResumeTimeoutOption

data class PortableConfig(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val orientation: OrientationPreference = OrientationPreference.AUTO,
    val maxVolumePercent: Int = 100,
    val basicImmersiveBars: Boolean = false,
    val resumeVideos: Boolean = true,
    val resumeTimeoutHours: Int = ResumeTimeoutOption.DEFAULT.hours,
    val pictureCaptionMode: PictureCaptionMode = PictureCaptionMode.DEFAULT
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

sealed class ConfigParseResult {
    data class Valid(val config: PortableConfig) : ConfigParseResult()
    data class Invalid(val reason: String) : ConfigParseResult()
}

/**
 * Strict parser and serializer for portable non-secret Settings/config.json on microSD.
 * Treats card input as untrusted: caps size, validates schemaVersion and value ranges,
 * rejects unknown keys, and explicitly rejects secret or security-policy fields.
 */
object PortableConfigCodec {
    const val MAX_CONFIG_BYTES = 16 * 1024

    private val allowedKeys = setOf(
        "schemaVersion",
        "orientation",
        "maxVolumePercent",
        "basicImmersiveBars",
        "resumeVideos",
        "resumeTimeoutHours",
        "pictureCaptionMode"
    )

    private val forbiddenKeyFragments = listOf(
        "pin", "password", "passphrase", "wifi", "ssid", "secret", "token", "key",
        "lockdown", "locktask", "deviceowner", "admin", "debug", "url", "apk",
        "command", "shell", "recovery", "account", "google", "credential"
    )

    fun toJson(config: PortableConfig): String = buildString {
        appendLine("{")
        appendLine("  \"schemaVersion\": ${config.schemaVersion},")
        appendLine("  \"orientation\": \"${config.orientation.name.lowercase()}\",")
        appendLine("  \"maxVolumePercent\": ${config.maxVolumePercent.coerceIn(10, 100)},")
        appendLine("  \"basicImmersiveBars\": ${config.basicImmersiveBars},")
        appendLine("  \"resumeVideos\": ${config.resumeVideos},")
        appendLine("  \"resumeTimeoutHours\": ${config.resumeTimeoutHours},")
        appendLine("  \"pictureCaptionMode\": \"${config.pictureCaptionMode.name.lowercase()}\"")
        append("}\n")
    }

    fun parse(rawJson: String): ConfigParseResult {
        if (rawJson.toByteArray(Charsets.UTF_8).size > MAX_CONFIG_BYTES) {
            return ConfigParseResult.Invalid("Configuration file exceeds 16 KiB safety limit.")
        }
        val map = try {
            SimpleFlatJsonParser(rawJson).parseObject()
        } catch (e: IllegalArgumentException) {
            return ConfigParseResult.Invalid("Invalid JSON syntax: ${e.message}")
        }

        for (key in map.keys) {
            val lower = key.lowercase()
            if (forbiddenKeyFragments.any { lower.contains(it) }) {
                return ConfigParseResult.Invalid(
                    "Rejected forbidden security or secret field '$key'. Security policy and credentials cannot come from SD config."
                )
            }
            if (key !in allowedKeys) {
                return ConfigParseResult.Invalid("Unsupported configuration key '$key'.")
            }
        }

        val versionRaw = map["schemaVersion"]
            ?: return ConfigParseResult.Invalid("Missing required integer 'schemaVersion'.")
        val version = (versionRaw as? Long)?.toInt()
            ?: return ConfigParseResult.Invalid("'schemaVersion' must be an integer.")
        if (version != PortableConfig.CURRENT_SCHEMA_VERSION) {
            return ConfigParseResult.Invalid(
                "Unsupported schemaVersion $version (expected ${PortableConfig.CURRENT_SCHEMA_VERSION})."
            )
        }

        val orientation = when (val raw = map["orientation"]) {
            null -> OrientationPreference.AUTO
            is String -> when (raw.lowercase()) {
                "auto" -> OrientationPreference.AUTO
                "landscape" -> OrientationPreference.LANDSCAPE
                "portrait" -> OrientationPreference.PORTRAIT
                else -> return ConfigParseResult.Invalid(
                    "Invalid orientation '$raw' (allowed: auto, landscape, portrait)."
                )
            }
            else -> return ConfigParseResult.Invalid("'orientation' must be a string.")
        }

        val maxVolume = when (val raw = map["maxVolumePercent"]) {
            null -> 100
            is Long -> {
                if (raw !in 10L..100L) {
                    return ConfigParseResult.Invalid("'maxVolumePercent' must be between 10 and 100.")
                }
                raw.toInt()
            }
            else -> return ConfigParseResult.Invalid("'maxVolumePercent' must be an integer.")
        }

        val basicImmersive = when (val raw = map["basicImmersiveBars"]) {
            null -> false
            is Boolean -> raw
            else -> return ConfigParseResult.Invalid("'basicImmersiveBars' must be a boolean.")
        }

        val resumeVideosRaw = when (val raw = map["resumeVideos"]) {
            null -> null
            is Boolean -> raw
            else -> return ConfigParseResult.Invalid("'resumeVideos' must be a boolean.")
        }

        val resumeTimeoutHours = when (val raw = map["resumeTimeoutHours"]) {
            null -> when (resumeVideosRaw) {
                false -> ResumeTimeoutOption.OFF.hours
                else -> ResumeTimeoutOption.DEFAULT.hours
            }
            is Long -> {
                val opt = ResumeTimeoutOption.fromHours(raw.toInt())
                    ?: return ConfigParseResult.Invalid(
                        "Invalid 'resumeTimeoutHours' value $raw (allowed: -1, 0, 4, 12, 24, 48)."
                    )
                opt.hours
            }
            else -> return ConfigParseResult.Invalid("'resumeTimeoutHours' must be an integer.")
        }

        val resumeVideos = resumeVideosRaw ?: (resumeTimeoutHours != ResumeTimeoutOption.OFF.hours)

        val pictureCaptionMode = when (val raw = map["pictureCaptionMode"]) {
            null -> PictureCaptionMode.DEFAULT
            is String -> when (raw.lowercase()) {
                "none" -> PictureCaptionMode.NONE
                "title" -> PictureCaptionMode.TITLE
                "date" -> PictureCaptionMode.DATE
                else -> return ConfigParseResult.Invalid(
                    "Invalid pictureCaptionMode '$raw' (allowed: none, title, date)."
                )
            }
            else -> return ConfigParseResult.Invalid("'pictureCaptionMode' must be a string.")
        }

        return ConfigParseResult.Valid(
            PortableConfig(
                schemaVersion = version,
                orientation = orientation,
                maxVolumePercent = maxVolume,
                basicImmersiveBars = basicImmersive,
                resumeVideos = resumeVideos,
                resumeTimeoutHours = resumeTimeoutHours,
                pictureCaptionMode = pictureCaptionMode
            )
        )
    }

    /** Minimal strict flat JSON object parser (strings, integers, booleans) with zero Android stubs. */
    private class SimpleFlatJsonParser(private val src: String) {
        private var pos = 0

        fun parseObject(): Map<String, Any> {
            skipWhitespace()
            expect('{')
            skipWhitespace()
            val out = LinkedHashMap<String, Any>()
            if (peek() == '}') {
                pos++
                skipWhitespace()
                if (pos != src.length) throw IllegalArgumentException("Unexpected trailing characters")
                return out
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                if (out.containsKey(key)) throw IllegalArgumentException("Duplicate key '$key'")
                skipWhitespace()
                expect(':')
                skipWhitespace()
                val value = parsePrimitive()
                out[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        break
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at offset $pos")
                }
            }
            skipWhitespace()
            if (pos != src.length) throw IllegalArgumentException("Unexpected trailing characters at offset $pos")
            return out
        }

        private fun parsePrimitive(): Any = when (peek()) {
            '"' -> parseString()
            't' -> {
                expectLiteral("true")
                true
            }
            'f' -> {
                expectLiteral("false")
                false
            }
            '-', in '0'..'9' -> parseInteger()
            else -> throw IllegalArgumentException("Unsupported or invalid value at offset $pos")
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Unterminated escape sequence")
                        val esc = src[pos++]
                        when (esc) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            else -> throw IllegalArgumentException("Unsupported escape '\\$esc'")
                        }
                    }
                    c < ' ' -> throw IllegalArgumentException("Unescaped control character in string")
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseInteger(): Long {
            val start = pos
            if (peek() == '-') pos++
            if (pos >= src.length || src[pos] !in '0'..'9') {
                throw IllegalArgumentException("Invalid number at offset $start")
            }
            while (pos < src.length && src[pos] in '0'..'9') pos++
            if (pos < src.length && (src[pos] == '.' || src[pos] == 'e' || src[pos] == 'E')) {
                throw IllegalArgumentException("Floating-point values are not supported")
            }
            return src.substring(start, pos).toLongOrNull()
                ?: throw IllegalArgumentException("Integer overflow at offset $start")
        }

        private fun expectLiteral(literal: String) {
            if (!src.startsWith(literal, pos)) {
                throw IllegalArgumentException("Expected '$literal' at offset $pos")
            }
            pos += literal.length
        }

        private fun expect(ch: Char) {
            if (pos >= src.length || src[pos] != ch) {
                throw IllegalArgumentException("Expected '$ch' at offset $pos")
            }
            pos++
        }

        private fun peek(): Char = if (pos < src.length) src[pos] else '\u0000'

        private fun skipWhitespace() {
            while (pos < src.length && src[pos] in " \t\r\n") pos++
        }
    }
}
