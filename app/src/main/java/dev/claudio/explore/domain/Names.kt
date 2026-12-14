package dev.claudio.explore.domain

/** File-name rules shared by the UI and the operation engine. */
object Names {
    /** Characters FAT, exFAT and Android's shared storage refuse in a name. */
    private const val FORBIDDEN = "\\/:*?\"<>|"

    /** Longest name (in UTF-8 bytes) the file systems accept. */
    const val MAX_NAME_BYTES = 255

    /**
     * The extension without the dot, lowercase, or "" if there is none. A leading dot
     * (".nomedia") is a hidden name, not an extension; very long tails aren't extensions.
     */
    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return ""
        val ext = name.substring(dot + 1)
        return if (ext.length <= 8 && ext.none { it == ' ' }) ext.lowercase() else ""
    }

    /** The name without its extension. */
    fun stem(name: String): String {
        val ext = extension(name)
        return if (ext.isEmpty()) name else name.substring(0, name.length - ext.length - 1)
    }

    /** Why [name] can't be used on Android storage, or null if it's fine. */
    fun problem(name: String): String? = when {
        name.isBlank() -> "empty name"
        name == "." || name == ".." -> "reserved name"
        name.any { it in FORBIDDEN || it.code < 32 } -> "contains ${name.filter { it in FORBIDDEN || it.code < 32 }.toSet().joinToString(" ") { if (it.code < 32) "control char" else it.toString() }}"
        name.endsWith(" ") || name.endsWith(".") -> "ends with a space or a dot"
        name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES -> "longer than $MAX_NAME_BYTES bytes"
        else -> null
    }

    /** A valid version of [name]: forbidden characters become '_' and the name is cut to fit. */
    fun sanitize(name: String): String {
        var s = name.map { if (it in FORBIDDEN || it.code < 32) '_' else it }.joinToString("").trimEnd(' ', '.')
        if (s.isBlank() || s == "." || s == "..") s = "_"
        while (s.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) {
            val ext = extension(s)
            val stem = stem(s)
            s = if (ext.isNotEmpty() && stem.length > 1) stem.dropLast(1) + "." + ext else s.dropLast(1)
        }
        return s
    }

    /**
     * The first free "name (n).ext" for [name], where [taken] tells whether a name is in use
     * (callers compare case-insensitively).
     */
    fun keepBoth(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val ext = extension(name)
        val stem = stem(name)
        var n = 1
        while (true) {
            val candidate = if (ext.isEmpty()) "$name ($n)" else "$stem ($n).$ext"
            if (!taken(candidate)) return candidate
            n++
        }
    }

    /**
     * Shortens [name] for display as "start….ext", never cutting the extension. [fits]
     * says whether a candidate fits the available width. Returns [name] if it already fits.
     */
    fun ellipsize(name: String, fits: (String) -> Boolean): String {
        if (fits(name)) return name
        val ext = extension(name)
        val tail = if (ext.isEmpty()) "…" else "….$ext"
        val head = if (ext.isEmpty()) name else stem(name)
        // Binary search on how many leading characters fit before the tail.
        var lo = 0
        var hi = head.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (fits(head.take(mid) + tail)) lo = mid else hi = mid - 1
        }
        return head.take(lo) + tail
    }
}
