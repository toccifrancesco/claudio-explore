package dev.claudio.explore.text

/** One CSV or TSV line split into cells; quotes as in RFC 4180 ("" is a quote inside one). */
object Csv {
    fun split(line: String, sep: Char): List<String> {
        if (sep == '\t') return line.split('\t')
        val out = ArrayList<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { cell.append('"'); i++ }
                c == '"' && (quoted || cell.isBlank()) -> { quoted = !quoted; if (quoted) cell.clear() }
                !quoted && c == sep -> { out += cell.toString(); cell.clear() }
                else -> cell.append(c)
            }
            i++
        }
        out += cell.toString()
        return out
    }

    /** `;` when the first line has more of them than commas (European spreadsheets). */
    fun separator(ext: String, first: String): Char = when {
        ext == "tsv" -> '\t'
        first.count { it == ';' } > first.count { it == ',' } -> ';'
        else -> ','
    }
}

/** What a piece of code is, for its color. */
enum class Tok { KEYWORD, STRING, COMMENT, NUMBER, TYPE, PUNCT, KEY, ERROR, WARN }

/** [start] until [end] (exclusive) of a line is a [kind]. */
data class Span(val start: Int, val end: Int, val kind: Tok)

/**
 * Colors code one line at a time, like vim does with a simple syntax file: keywords,
 * strings, comments, numbers. Each line is colored on its own, so a block comment spanning
 * lines shows as one where it opens and on lines that start with `*` (the usual style).
 * Good enough to read; it isn't a parser.
 */
class Syntax private constructor(
    private val keywords: Set<String>,
    private val lineComments: List<String>,
    private val block: Pair<String, String>?,
    private val quotes: String,
    private val markup: Boolean = false,
    private val keyValue: Boolean = false,
    private val log: Boolean = false,
) {
    fun spans(line: String): List<Span> {
        if (log) return logSpans(line)
        if (markup) return markupSpans(line)
        val out = ArrayList<Span>()
        var i = 0
        val n = line.length
        if (keyValue) {
            val t = line.trimStart()
            val lead = n - t.length
            if (t.startsWith("[") && t.trimEnd().endsWith("]")) return listOf(Span(lead, n, Tok.TYPE))
            val sep = t.indexOfFirst { it == '=' || it == ':' }
            if (sep > 0 && lineComments.none { t.startsWith(it) } && !t.startsWith("-") && !t.startsWith("\"")) {
                out += Span(lead, lead + sep, Tok.KEY)
                i = lead + sep
            }
        }
        if (block != null) {
            val t = line.trimStart()
            if (t == "*" || t.startsWith("* ") || t.startsWith("*/") || t.startsWith("**")) {
                val close = line.indexOf(block.second)
                val end = if (close < 0) n else close + block.second.length
                out += Span(n - t.length, end, Tok.COMMENT)
                i = end
            }
        }
        while (i < n) {
            val c = line[i]
            val lc = lineComments.firstOrNull { line.startsWith(it, i) }
            when {
                lc != null && (lc != "#" || i == 0 || !line[i - 1].isLetterOrDigit()) -> { out += Span(i, n, Tok.COMMENT); return out }
                block != null && line.startsWith(block.first, i) -> {
                    val close = line.indexOf(block.second, i + block.first.length)
                    val end = if (close < 0) n else close + block.second.length
                    out += Span(i, end, Tok.COMMENT)
                    i = end
                }
                c in quotes -> {
                    var j = i + 1
                    while (j < n && line[j] != c) { if (line[j] == '\\') j++; j++ }
                    val end = minOf(n, j + 1)
                    // "key": value, in JSON and object literals.
                    var k = end
                    while (k < n && line[k] == ' ') k++
                    out += Span(i, end, if (k < n && line[k] == ':') Tok.KEY else Tok.STRING)
                    i = end
                }
                c.isDigit() && (i == 0 || !line[i - 1].isLetterOrDigit() && line[i - 1] != '_') -> {
                    var j = i + 1
                    while (j < n && (line[j].isLetterOrDigit() || line[j] == '.' || line[j] == '_')) j++
                    out += Span(i, j, Tok.NUMBER)
                    i = j
                }
                c.isLetter() || c == '_' || c == '@' || c == '$' -> {
                    var j = i + 1
                    while (j < n && (line[j].isLetterOrDigit() || line[j] == '_')) j++
                    val word = line.substring(i, j)
                    when {
                        word in keywords -> out += Span(i, j, Tok.KEYWORD)
                        c == '@' -> out += Span(i, j, Tok.TYPE)
                        word[0].isUpperCase() && word.length > 1 && word.any { it.isLowerCase() } -> out += Span(i, j, Tok.TYPE)
                    }
                    i = j
                }
                c in "{}[]()<>;,.:=+-*/%&|!?" -> { out += Span(i, i + 1, Tok.PUNCT); i++ }
                else -> i++
            }
        }
        return out
    }

    /** Tags, attribute names and values, comments. */
    private fun markupSpans(line: String): List<Span> {
        val out = ArrayList<Span>()
        var i = 0
        val n = line.length
        var inTag = false
        while (i < n) {
            val c = line[i]
            when {
                line.startsWith("<!--", i) -> {
                    val close = line.indexOf("-->", i + 4)
                    val end = if (close < 0) n else close + 3
                    out += Span(i, end, Tok.COMMENT)
                    i = end
                }
                c == '<' -> {
                    var j = i + 1
                    while (j < n && (line[j].isLetterOrDigit() || line[j] in "/!?:-_")) j++
                    out += Span(i, j, Tok.KEYWORD)
                    inTag = true
                    i = j
                }
                inTag && (c == '>' || line.startsWith("/>", i)) -> {
                    val end = if (c == '>') i + 1 else i + 2
                    out += Span(i, end, Tok.KEYWORD)
                    inTag = false
                    i = end
                }
                inTag && (c == '"' || c == '\'') -> {
                    val close = line.indexOf(c, i + 1)
                    val end = if (close < 0) n else close + 1
                    out += Span(i, end, Tok.STRING)
                    i = end
                }
                inTag && (c.isLetter() || c == '-' || c == ':') -> {
                    var j = i + 1
                    while (j < n && (line[j].isLetterOrDigit() || line[j] in "-_:")) j++
                    out += Span(i, j, Tok.KEY)
                    i = j
                }
                c == '&' -> {
                    val semi = line.indexOf(';', i)
                    val end = if (semi in i + 1..i + 10) semi + 1 else i + 1
                    out += Span(i, end, Tok.NUMBER)
                    i = end
                }
                else -> i++
            }
        }
        return out
    }

    /** Log levels, timestamps, quoted text. */
    private fun logSpans(line: String): List<Span> {
        val out = ArrayList<Span>()
        LEVEL.find(line)?.let { m ->
            val kind = when (m.value.uppercase().trim()) {
                "E", "ERROR", "FATAL", "F", "SEVERE", "CRITICAL", "EXCEPTION" -> Tok.ERROR
                "W", "WARN", "WARNING" -> Tok.WARN
                else -> Tok.COMMENT
            }
            out += Span(m.range.first, m.range.last + 1, kind)
        }
        TIME.find(line)?.let { out += Span(it.range.first, it.range.last + 1, Tok.NUMBER) }
        if (line.trimStart().startsWith("at ") || line.contains("Exception") || line.contains("Caused by")) {
            if (out.none { it.kind == Tok.ERROR }) out += Span(0, line.length, Tok.ERROR)
        }
        return out.sortedBy { it.start }.fold(ArrayList()) { acc, s -> if (acc.isEmpty() || s.start >= acc.last().end) acc += s; acc }
    }

    companion object {
        private val LEVEL = Regex("""(?<![A-Za-z])(ERROR|FATAL|SEVERE|CRITICAL|WARNING|WARN|INFO|DEBUG|TRACE|VERBOSE|[EWIDVF](?=[ /]))(?![A-Za-z])""")
        private val TIME = Regex("""\d{2,4}[-/.]\d{2}[-/.]\d{2,4}[ T]\d{2}:\d{2}(:\d{2}([.,]\d+)?)?|\d{2}:\d{2}:\d{2}([.,]\d+)?""")

        private val C_LIKE = setOf(
            "if", "else", "for", "while", "do", "return", "break", "continue", "switch", "case", "default", "try", "catch",
            "finally", "throw", "throws", "new", "class", "interface", "enum", "struct", "public", "private", "protected",
            "static", "final", "const", "void", "int", "long", "short", "char", "float", "double", "bool", "boolean",
            "true", "false", "null", "this", "super", "import", "package", "extends", "implements", "abstract",
            "typedef", "sizeof", "unsigned", "signed", "auto", "volatile", "inline", "virtual", "namespace", "using",
            "template", "typename", "include", "define", "ifdef", "ifndef", "endif", "nullptr", "goto", "extern",
        )
        private val KOTLIN = C_LIKE + setOf(
            "fun", "val", "var", "object", "when", "is", "in", "as", "data", "sealed", "override", "open", "internal",
            "companion", "init", "lateinit", "suspend", "inline", "reified", "operator", "infix", "by", "get", "set",
            "it", "typealias", "out", "vararg", "noinline", "crossinline", "tailrec", "value", "constructor", "where",
        )
        private val JS = C_LIKE + setOf(
            "function", "let", "var", "const", "of", "in", "instanceof", "typeof", "undefined", "async", "await",
            "yield", "export", "from", "as", "type", "interface", "readonly", "declare", "module", "any", "string",
            "number", "never", "unknown",
        )
        private val PYTHON = setOf(
            "def", "class", "if", "elif", "else", "for", "while", "return", "import", "from", "as", "with", "try",
            "except", "finally", "raise", "pass", "break", "continue", "lambda", "yield", "global", "nonlocal",
            "in", "is", "not", "and", "or", "None", "True", "False", "async", "await", "self", "del", "assert",
        )
        private val RUST = C_LIKE + setOf(
            "fn", "let", "mut", "impl", "trait", "pub", "crate", "mod", "use", "match", "loop", "ref", "move", "self",
            "Self", "where", "dyn", "unsafe", "async", "await", "as", "in", "Some", "None", "Ok", "Err",
        )
        private val GO = C_LIKE + setOf(
            "func", "package", "var", "type", "range", "map", "chan", "go", "defer", "select", "fallthrough", "nil",
            "iota", "string", "error", "any",
        )
        private val SHELL = setOf(
            "if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done", "case", "esac", "in", "function",
            "return", "local", "export", "echo", "exit", "set", "unset", "readonly", "shift", "source", "true", "false",
        )
        private val SQL = setOf(
            "select", "from", "where", "and", "or", "not", "insert", "into", "values", "update", "set", "delete",
            "create", "table", "drop", "alter", "index", "join", "left", "right", "inner", "outer", "on", "group", "by",
            "order", "having", "limit", "as", "null", "is", "in", "primary", "key", "foreign", "references", "distinct",
            "union", "all", "case", "when", "then", "else", "end", "default", "integer", "text", "varchar", "begin",
            "commit", "view", "exists", "asc", "desc", "count", "with",
        ).let { k -> k + k.map { it.uppercase() } }
        private val JSON = setOf("true", "false", "null")
        private val CSS = setOf("important", "inherit", "initial", "none", "auto", "media", "import", "keyframes", "from", "to")

        /** The colors for a file extension, or null for plain text. */
        fun forExtension(ext: String): Syntax? = when (ext) {
            "kt", "kts", "gradle" -> Syntax(KOTLIN, listOf("//"), "/*" to "*/", "\"'")
            "java", "c", "cpp", "h", "hpp", "cs", "swift" -> Syntax(C_LIKE, listOf("//"), "/*" to "*/", "\"'")
            "js", "ts", "jsx", "tsx", "mjs" -> Syntax(JS, listOf("//"), "/*" to "*/", "\"'`")
            "py" -> Syntax(PYTHON, listOf("#"), null, "\"'")
            "rs" -> Syntax(RUST, listOf("//"), "/*" to "*/", "\"")
            "go" -> Syntax(GO, listOf("//"), "/*" to "*/", "\"'`")
            "sh", "bash", "zsh" -> Syntax(SHELL, listOf("#"), null, "\"'")
            "sql" -> Syntax(SQL, listOf("--"), "/*" to "*/", "'\"")
            "json" -> Syntax(JSON, emptyList(), null, "\"", keyValue = false)
            "css" -> Syntax(CSS, emptyList(), "/*" to "*/", "\"'")
            "yaml", "yml" -> Syntax(JSON, listOf("#"), null, "\"'", keyValue = true)
            "toml", "ini", "cfg", "conf", "properties" -> Syntax(JSON, listOf("#", ";"), null, "\"'", keyValue = true)
            "xml", "html", "htm", "svg" -> Syntax(emptySet(), emptyList(), null, "", markup = true)
            "log" -> Syntax(emptySet(), emptyList(), null, "", log = true)
            else -> null
        }
    }
}
