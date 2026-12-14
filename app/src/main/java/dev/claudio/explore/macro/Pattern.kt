package dev.claudio.explore.macro

import dev.claudio.explore.domain.FileKind
import dev.claudio.explore.domain.Names
import java.time.Instant
import java.time.ZoneId

/**
 * `{tokens}` in rename patterns and destination folders:
 *
 * - `{name}` the name without its extension, `{ext}` the extension, `{parent}` the folder it's in;
 * - `{type}` image, video, audio, doc, archive, apk or other;
 * - `{taken}` the date the photo/video was taken (EXIF), else the modified date;
 * - `{modified}` the modified date, `{today}` the day the macro runs;
 * - `{n}` a counter from 1 (`{n:3}` pads it to 001), renames only.
 *
 * Dates take a format after a colon: `{taken:YYYY-MM-DD_HH-mm-ss}`. YYYY year, YY short year,
 * MM month, DD day, HH hour, mm minutes, ss seconds; anything else is copied as is.
 * The default format is YYYY-MM-DD.
 */
object Pattern {
    private val tokenRe = Regex("""\{([a-zA-Z]+)(?::([^{}]*))?\}""")
    private val DATE_TOKENS = setOf("taken", "modified", "today")
    private val PLAIN_TOKENS = setOf("name", "ext", "parent", "type")

    /** What one file brings to a pattern. */
    class Facts(
        val name: String,
        val parent: String,
        val modified: Long,
        val taken: () -> Long?,
        val today: Long,
        val n: Int,
        val zone: ZoneId = ZoneId.systemDefault(),
    )

    fun check(pattern: String, line: Int) {
        checkTokens(pattern, line, allowCounter = true)
        val bare = tokenRe.replace(pattern, "x")
        if (bare.contains('/')) throw ScriptError(line, "a new name can't hold /: it renames in place (use move to change folder)")
        if (bare.any { it in "\\:*?\"<>|" }) throw ScriptError(line, "a name can't hold \\ : * ? \" < > |")
        if (pattern.isBlank()) throw ScriptError(line, "the new name is empty")
    }

    fun checkPath(p: MPath, line: Int) {
        p.segments.forEach { checkTokens(it, line, allowCounter = false) }
    }

    private fun checkTokens(text: String, line: Int, allowCounter: Boolean) {
        var depth = 0
        for (c in text) {
            if (c == '{') depth++
            if (c == '}') depth--
            if (depth !in 0..1) throw ScriptError(line, "braces { } don't match in \"$text\"")
        }
        if (depth != 0) throw ScriptError(line, "braces { } don't match in \"$text\"")
        for (m in tokenRe.findAll(text)) {
            val t = m.groupValues[1].lowercase()
            val arg = m.groups[2]?.value
            when {
                t == "n" -> {
                    if (!allowCounter) throw ScriptError(line, "{n} only works in rename patterns")
                    if (arg != null && arg.toIntOrNull()?.takeIf { it in 1..9 } == null) throw ScriptError(line, "{n:…} takes a width from 1 to 9, like {n:3}")
                }
                t in DATE_TOKENS -> Unit
                t in PLAIN_TOKENS -> if (arg != null) throw ScriptError(line, "{$t} takes no format")
                else -> throw ScriptError(line, "unknown token {$t}: use name, ext, parent, type, taken, modified, today or n")
            }
        }
        if (tokenRe.replace(text, "").contains('{')) throw ScriptError(line, "a { … } isn't a token in \"$text\"")
    }

    /** Fills the tokens of [pattern] for one file. */
    fun expand(pattern: String, f: Facts): String = tokenRe.replace(pattern) { m ->
        val arg = m.groups[2]?.value
        when (m.groupValues[1].lowercase()) {
            "name" -> Names.stem(f.name)
            "ext" -> Names.extension(f.name)
            "parent" -> f.parent
            "type" -> typeOf(f.name)
            "n" -> f.n.toString().padStart(arg?.toIntOrNull() ?: 1, '0')
            "taken" -> date(f.taken() ?: f.modified, arg, f.zone)
            "modified" -> date(f.modified, arg, f.zone)
            "today" -> date(f.today, arg, f.zone)
            else -> m.value
        }
    }

    /** The new name for a rename: the extension always stays. */
    fun renamed(pattern: String, f: Facts): String {
        val ext = Names.extension(f.name)
        val stem = expand(pattern, f).trim()
        return if (ext.isEmpty()) stem else "$stem.${f.name.substring(f.name.length - ext.length)}"
    }

    fun typeOf(name: String): String = when (FileKind.of(name)) {
        FileKind.IMAGE -> "image"
        FileKind.VIDEO -> "video"
        FileKind.AUDIO -> "audio"
        FileKind.PDF, FileKind.DOC, FileKind.SHEET, FileKind.SLIDES, FileKind.TEXT, FileKind.CODE, FileKind.EBOOK -> "doc"
        FileKind.ARCHIVE -> "archive"
        FileKind.APK -> "apk"
        else -> "other"
    }

    fun date(ms: Long, format: String?, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        val fmt = format ?: "YYYY-MM-DD"
        val sb = StringBuilder()
        var i = 0
        fun at(s: String) = fmt.startsWith(s, i)
        while (i < fmt.length) {
            when {
                at("YYYY") -> { sb.append("%04d".format(t.year)); i += 4 }
                at("YY") -> { sb.append("%02d".format(t.year % 100)); i += 2 }
                at("MM") -> { sb.append("%02d".format(t.monthValue)); i += 2 }
                at("DD") -> { sb.append("%02d".format(t.dayOfMonth)); i += 2 }
                at("HH") -> { sb.append("%02d".format(t.hour)); i += 2 }
                at("mm") -> { sb.append("%02d".format(t.minute)); i += 2 }
                at("ss") -> { sb.append("%02d".format(t.second)); i += 2 }
                else -> { sb.append(fmt[i]); i++ }
            }
        }
        return sb.toString()
    }
}
