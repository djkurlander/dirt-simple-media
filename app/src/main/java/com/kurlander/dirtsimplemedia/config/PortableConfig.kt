package com.kurlander.dirtsimplemedia.config

import com.kurlander.dirtsimplemedia.policy.FolderMode
import com.kurlander.dirtsimplemedia.policy.FolderSortOrder
import com.kurlander.dirtsimplemedia.policy.OrientationPreference
import com.kurlander.dirtsimplemedia.policy.PictureCaptionMode
import com.kurlander.dirtsimplemedia.policy.ResumeTimeoutOption
import com.kurlander.dirtsimplemedia.policy.SpeakMode

data class FolderTileConfig(
    val folder: String,
    val label: String? = null,
    val mode: FolderMode? = null,
    val sort: FolderSortOrder = FolderSortOrder.DEFAULT,
    val captions: PictureCaptionMode? = null,
    val speak: SpeakMode = SpeakMode.DEFAULT,
    val colorHex: String? = null,
    val hidden: Boolean = false
)

data class PortableConfig(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val orientation: OrientationPreference = OrientationPreference.AUTO,
    val maxVolumePercent: Int = 100,
    val basicImmersiveBars: Boolean = false,
    val resumeVideos: Boolean = true,
    val resumeTimeoutHours: Int = ResumeTimeoutOption.DEFAULT.hours,
    val pictureCaptionMode: PictureCaptionMode = PictureCaptionMode.DEFAULT,
    val folders: List<FolderTileConfig> = emptyList(),
    val hasFoldersField: Boolean = false
) {
    companion object {
        const val MIN_SCHEMA_VERSION = 1
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

sealed class ConfigParseResult {
    data class Valid(val config: PortableConfig) : ConfigParseResult()
    data class Invalid(val reason: String) : ConfigParseResult()
}

/**
 * Strict parser and serializer for portable non-secret config.json on microSD.
 * Supports schemaVersion 1 (global preferences only) and schemaVersion 2 (adds optional
 * "folders" array for dynamic Home tiles, sorting, captions, colors, and choice-board mode).
 * Treats card input as untrusted: caps size at 16 KiB, validates all field ranges, rejects
 * unknown keys, and explicitly rejects secret or security-policy fields anywhere in the file.
 */
object PortableConfigCodec {
    const val MAX_CONFIG_BYTES = 16 * 1024
    const val MAX_FOLDERS = 24
    const val MAX_LABEL_LENGTH = 40

    private val allowedTopKeys = setOf(
        "schemaVersion",
        "orientation",
        "maxVolumePercent",
        "basicImmersiveBars",
        "resumeVideos",
        "resumeTimeoutHours",
        "pictureCaptionMode",
        "folders"
    )

    private val allowedFolderKeys = setOf(
        "folder",
        "label",
        "mode",
        "sort",
        "captions",
        "speak",
        "color",
        "hidden"
    )

    private val hexColorRegex = Regex("^#[0-9A-Fa-f]{6}$")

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
        if (config.folders.isEmpty()) {
            appendLine("  \"pictureCaptionMode\": \"${config.pictureCaptionMode.name.lowercase()}\"")
        } else {
            appendLine("  \"pictureCaptionMode\": \"${config.pictureCaptionMode.name.lowercase()}\",")
            appendLine("  \"folders\": [")
            config.folders.forEachIndexed { idx, f ->
                appendLine("    {")
                val entries = mutableListOf<String>()
                entries.add("\"folder\": \"${escapeJson(f.folder)}\"")
                f.label?.takeIf { it.isNotEmpty() && it != f.folder }?.let {
                    entries.add("\"label\": \"${escapeJson(it)}\"")
                }
                f.mode?.let { entries.add("\"mode\": \"${it.name.lowercase()}\"") }
                entries.add("\"sort\": \"${f.sort.name.lowercase()}\"")
                f.captions?.let { entries.add("\"captions\": \"${it.name.lowercase()}\"") }
                if (f.speak != SpeakMode.NONE) {
                    entries.add("\"speak\": \"${f.speak.name.lowercase()}\"")
                }
                f.colorHex?.let { entries.add("\"color\": \"${escapeJson(it)}\"") }
                if (f.hidden) entries.add("\"hidden\": true")
                entries.forEachIndexed { eIdx, line ->
                    val comma = if (eIdx < entries.lastIndex) "," else ""
                    appendLine("      $line$comma")
                }
                val trailingComma = if (idx < config.folders.lastIndex) "," else ""
                appendLine("    }$trailingComma")
            }
            appendLine("  ]")
        }
        append("}\n")
    }

    fun foldersToJson(folders: List<FolderTileConfig>): String =
        toJson(PortableConfig(schemaVersion = PortableConfig.CURRENT_SCHEMA_VERSION, folders = folders))

    fun parse(rawJson: String): ConfigParseResult {
        if (rawJson.toByteArray(Charsets.UTF_8).size > MAX_CONFIG_BYTES) {
            return ConfigParseResult.Invalid("Configuration file exceeds 16 KiB safety limit.")
        }
        val map = try {
            StrictJsonParser(rawJson).parseTopObject()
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
            if (key !in allowedTopKeys) {
                return ConfigParseResult.Invalid("Unsupported configuration key '$key'.")
            }
        }

        val versionRaw = map["schemaVersion"]
            ?: return ConfigParseResult.Invalid("Missing required integer 'schemaVersion'.")
        val version = (versionRaw as? Long)?.toInt()
            ?: return ConfigParseResult.Invalid("'schemaVersion' must be an integer.")
        if (version !in PortableConfig.MIN_SCHEMA_VERSION..PortableConfig.CURRENT_SCHEMA_VERSION) {
            return ConfigParseResult.Invalid(
                "Unsupported schemaVersion $version (allowed: ${PortableConfig.MIN_SCHEMA_VERSION}..${PortableConfig.CURRENT_SCHEMA_VERSION})."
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
            is String -> parseCaptionMode(raw)
                ?: return ConfigParseResult.Invalid(
                    "Invalid pictureCaptionMode '$raw' (allowed: none, title, date)."
                )
            else -> return ConfigParseResult.Invalid("'pictureCaptionMode' must be a string.")
        }

        val hasFoldersField = map.containsKey("folders")
        val folders = if (hasFoldersField) {
            if (version < 2) {
                return ConfigParseResult.Invalid("'folders' requires schemaVersion 2.")
            }
            val rawList = map["folders"] as? List<*>
                ?: return ConfigParseResult.Invalid("'folders' must be a JSON array.")
            if (rawList.size > MAX_FOLDERS) {
                return ConfigParseResult.Invalid("'folders' cannot contain more than $MAX_FOLDERS entries.")
            }
            val parsedFolders = mutableListOf<FolderTileConfig>()
            val seenFolders = mutableSetOf<String>()
            for ((idx, item) in rawList.withIndex()) {
                @Suppress("UNCHECKED_CAST")
                val obj = item as? Map<String, Any>
                    ?: return ConfigParseResult.Invalid("folders[$idx] must be a JSON object.")
                val folderCfg = parseFolderConfig(obj, idx)
                    ?: return ConfigParseResult.Invalid("Invalid entry at folders[$idx].")
                val key = folderCfg.first
                if (key != null) return ConfigParseResult.Invalid(key)
                val cfg = folderCfg.second!!
                val normKey = cfg.folder.lowercase()
                if (!seenFolders.add(normKey)) {
                    return ConfigParseResult.Invalid("Duplicate folder entry '${cfg.folder}'.")
                }
                parsedFolders.add(cfg)
            }
            parsedFolders
        } else {
            emptyList()
        }

        return ConfigParseResult.Valid(
            PortableConfig(
                schemaVersion = version,
                orientation = orientation,
                maxVolumePercent = maxVolume,
                basicImmersiveBars = basicImmersive,
                resumeVideos = resumeVideos,
                resumeTimeoutHours = resumeTimeoutHours,
                pictureCaptionMode = pictureCaptionMode,
                folders = folders,
                hasFoldersField = hasFoldersField
            )
        )
    }

    private fun parseFolderConfig(
        obj: Map<String, Any>,
        idx: Int
    ): Pair<String?, FolderTileConfig?> {
        for (key in obj.keys) {
            val lower = key.lowercase()
            if (forbiddenKeyFragments.any { lower.contains(it) }) {
                return "Rejected forbidden security or secret field 'folders[$idx].$key'." to null
            }
            if (key !in allowedFolderKeys) {
                return "Unsupported key 'folders[$idx].$key'." to null
            }
        }

        val folder = (obj["folder"] as? String)?.trim()
            ?: return "Missing string 'folders[$idx].folder'." to null
        if (!isSafeTopLevelFolderName(folder)) {
            return "Invalid folder name '$folder' at folders[$idx]." to null
        }

        val label = when (val raw = obj["label"]) {
            null -> null
            is String -> {
                val trimmed = raw.trim()
                if (trimmed.isEmpty() || trimmed.length > MAX_LABEL_LENGTH) {
                    return "'folders[$idx].label' must be 1..$MAX_LABEL_LENGTH characters." to null
                }
                trimmed
            }
            else -> return "'folders[$idx].label' must be a string." to null
        }

        val mode = when (val raw = obj["mode"]) {
            null -> null
            is String -> when (raw.lowercase()) {
                "video" -> FolderMode.VIDEO
                "gallery" -> FolderMode.GALLERY
                "choice" -> FolderMode.CHOICE
                else -> return "Invalid mode '$raw' at folders[$idx] (allowed: video, gallery, choice)." to null
            }
            else -> return "'folders[$idx].mode' must be a string." to null
        }

        val sort = when (val raw = obj["sort"]) {
            null -> FolderSortOrder.DEFAULT
            is String -> when (raw.lowercase()) {
                "name" -> FolderSortOrder.NAME
                "newest" -> FolderSortOrder.NEWEST
                "oldest" -> FolderSortOrder.OLDEST
                else -> return "Invalid sort '$raw' at folders[$idx] (allowed: name, newest, oldest)." to null
            }
            else -> return "'folders[$idx].sort' must be a string." to null
        }

        val captions = when (val raw = obj["captions"]) {
            null -> null
            is String -> parseCaptionMode(raw)
                ?: return "Invalid captions '$raw' at folders[$idx] (allowed: none, title, date)." to null
            else -> return "'folders[$idx].captions' must be a string." to null
        }

        val speak = when (val raw = obj["speak"]) {
            null -> SpeakMode.DEFAULT
            is Boolean -> if (raw) SpeakMode.ITEMS else SpeakMode.NONE
            is String -> when (raw.lowercase()) {
                "none", "off" -> SpeakMode.NONE
                "items", "choices" -> SpeakMode.ITEMS
                "all" -> SpeakMode.ALL
                else -> return "Invalid speak '$raw' at folders[$idx] (allowed: none, items, all)." to null
            }
            else -> return "'folders[$idx].speak' must be a string (none, items, all) or boolean." to null
        }

        val colorHex = when (val raw = obj["color"]) {
            null -> null
            is String -> {
                val trimmed = raw.trim()
                if (!hexColorRegex.matches(trimmed)) {
                    return "Invalid color '$raw' at folders[$idx] (expected #RRGGBB)." to null
                }
                trimmed.uppercase()
            }
            else -> return "'folders[$idx].color' must be a string." to null
        }

        val hidden = when (val raw = obj["hidden"]) {
            null -> false
            is Boolean -> raw
            else -> return "'folders[$idx].hidden' must be a boolean." to null
        }

        return null to FolderTileConfig(
            folder = folder,
            label = label,
            mode = mode,
            sort = sort,
            captions = captions,
            speak = speak,
            colorHex = colorHex,
            hidden = hidden
        )
    }

    private fun parseCaptionMode(raw: String): PictureCaptionMode? = when (raw.lowercase()) {
        "none" -> PictureCaptionMode.NONE
        "title" -> PictureCaptionMode.TITLE
        "date" -> PictureCaptionMode.DATE
        else -> null
    }

    fun isSafeTopLevelFolderName(name: String): Boolean {
        if (name.isEmpty() || name.length > 64) return false
        if (name.startsWith('.') || name.contains('/') || name.contains('\\') || name.contains("..")) return false
        return true
    }

    private fun escapeJson(value: String): String = buildString(value.length) {
        for (c in value) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
    }

    /**
     * Minimal strict JSON parser supporting top-level object with primitives and arrays of flat objects
     * (max nesting depth 2) with zero Android dependencies.
     */
    private class StrictJsonParser(private val src: String) {
        private var pos = 0

        fun parseTopObject(): Map<String, Any> {
            skipWhitespace()
            val obj = parseObject(allowNestedArray = true)
            skipWhitespace()
            if (pos != src.length) throw IllegalArgumentException("Unexpected trailing characters at offset $pos")
            return obj
        }

        private fun parseObject(allowNestedArray: Boolean): Map<String, Any> {
            expect('{')
            skipWhitespace()
            val out = LinkedHashMap<String, Any>()
            if (peek() == '}') {
                pos++
                return out
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                if (out.containsKey(key)) throw IllegalArgumentException("Duplicate key '$key'")
                skipWhitespace()
                expect(':')
                skipWhitespace()
                val value = if (allowNestedArray && peek() == '[') {
                    parseObjectArray()
                } else {
                    parsePrimitive()
                }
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
            return out
        }

        private fun parseObjectArray(): List<Map<String, Any>> {
            expect('[')
            skipWhitespace()
            val list = mutableListOf<Map<String, Any>>()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                skipWhitespace()
                list.add(parseObject(allowNestedArray = false))
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        break
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at offset $pos")
                }
            }
            return list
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
