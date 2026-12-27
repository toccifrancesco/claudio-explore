package dev.claudio.explore.text

/**
 * A CSV/TSV text as rows of cells that can be changed one at a time. Only the changed cell's
 * characters are replaced: the rest of the file, its quoting included, stays as it was.
 * Quoted cells may span lines. Every change goes through [buffer].
 */
class CsvTable(private val buffer: EditBuffer, private val sep: Char) {
    /** Each row as written in the file, its line break included: joined, they are the text. */
    private val rows = ArrayList<String>()

    val size get() = rows.size

    /** Cells of the longest of the first rows, at least the header's. */
    val columns: Int get() = (0 until minOf(rows.size, 300)).maxOfOrNull { ranges(rows[it]).size } ?: 0

    init { reload() }

    /** Reads the rows again, after the text changed elsewhere (undo). */
    fun reload() {
        rows.clear()
        val t = buffer.text
        var start = 0
        var quoted = false
        var blank = true // only spaces so far in this cell: a quote opens it
        for (i in t.indices) {
            val c = t[i]
            when {
                c == '"' && sep != '\t' && (quoted || blank) -> { quoted = !quoted; blank = false }
                quoted -> Unit
                c == sep -> blank = true
                c == '\n' -> { rows += t.substring(start, i + 1); start = i + 1; blank = true }
                !c.isWhitespace() -> blank = false
            }
        }
        if (start < t.length) rows += t.substring(start)
    }

    fun row(r: Int): List<String> = rows.getOrNull(r)?.let { raw -> ranges(raw).map { decode(raw.substring(it.first, it.second)) } }.orEmpty()

    fun cell(r: Int, c: Int): String = row(r).getOrElse(c) { "" }

    /** Writes [value] in a cell; a row too short gets the missing separators. */
    fun set(r: Int, c: Int, value: String) {
        val raw = rows[r]
        val cells = ranges(raw)
        if (c < cells.size) {
            val (from, to) = cells[c]
            val old = raw.substring(from, to)
            if (decode(old) != value) replace(r, from, to - from, encode(value, old.trimStart().startsWith('"')))
        } else if (value.isNotEmpty()) {
            val end = cells.last().second
            replace(r, end, 0, sep.toString().repeat(c - cells.size + 1) + encode(value, false))
        }
    }

    /** An empty row after row [r]; returns its number. */
    fun addRow(r: Int): Int {
        val empty = sep.toString().repeat((columns - 1).coerceAtLeast(0))
        if (r !in rows.indices) {
            buffer.replace(buffer.length, 0, empty + "\n")
            rows += empty + "\n"
            return rows.lastIndex
        }
        val at = offset(r) + rows[r].length
        if (rows[r].endsWith('\n')) {
            buffer.replace(at, 0, empty + "\n")
            rows.add(r + 1, empty + "\n")
        } else {
            // The last line had no line break: it gets one, the new last line doesn't.
            buffer.replace(at, 0, "\n" + empty)
            if (empty.isEmpty()) { reload(); return rows.lastIndex }
            rows[r] = rows[r] + "\n"
            rows.add(r + 1, empty)
        }
        return r + 1
    }

    fun removeRow(r: Int) {
        buffer.replace(offset(r), rows[r].length, "")
        rows.removeAt(r)
    }

    private fun offset(r: Int): Int {
        var n = 0
        for (i in 0 until r) n += rows[i].length
        return n
    }

    private fun replace(r: Int, at: Int, count: Int, with: String) {
        buffer.replace(offset(r) + at, count, with)
        rows[r] = rows[r].replaceRange(at, at + count, with)
    }

    /** Where each cell of a row starts and ends, quotes included, line break left out. */
    private fun ranges(raw: String): List<Pair<Int, Int>> {
        var end = raw.length
        if (end > 0 && raw[end - 1] == '\n') end--
        if (end > 0 && raw[end - 1] == '\r') end--
        val out = ArrayList<Pair<Int, Int>>()
        var start = 0
        var quoted = false
        var blank = true
        for (i in 0 until end) {
            val c = raw[i]
            when {
                c == '"' && sep != '\t' && (quoted || blank) -> { quoted = !quoted; blank = false }
                quoted -> Unit
                c == sep -> { out += start to i; start = i + 1; blank = true }
                !c.isWhitespace() -> blank = false
            }
        }
        out += start to end
        return out
    }

    private fun decode(raw: String): String {
        if (sep == '\t') return raw
        val t = raw.trim()
        if (!t.startsWith('"')) return raw
        val body = if (t.length > 1 && t.endsWith('"')) t.substring(1, t.length - 1) else t.substring(1)
        return body.replace("\"\"", "\"")
    }

    private fun encode(value: String, wasQuoted: Boolean): String {
        // TSV has no quotes: a tab or a line break would split the cell.
        if (sep == '\t') return value.replace(Regex("[\t\r\n]"), " ")
        val needs = wasQuoted || value.any { it == sep || it == '"' || it == '\n' || it == '\r' }
        return if (needs) "\"" + value.replace("\"", "\"\"") + "\"" else value
    }
}
