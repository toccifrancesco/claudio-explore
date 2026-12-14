package dev.claudio.explore.domain

enum class SortKey(val label: String) {
    NAME("name"),
    SIZE("size"),
    CREATED("created"),
    MODIFIED("modified"),
    EXTENSION("type"),
}

/** How a folder is shown. Per folder, or global (the default for every folder). */
data class ViewOptions(
    val sort: SortKey = SortKey.NAME,
    val ascending: Boolean = true,
    val grid: Boolean = false,
    val showHidden: Boolean = false,
) {
    /** The date a row shows under its name: creation date only when sorting by it. */
    val showsCreated get() = sort == SortKey.CREATED

    fun encode(): String = "${sort.name},${if (ascending) 1 else 0},${if (grid) 1 else 0},${if (showHidden) 1 else 0}"

    companion object {
        fun decode(s: String?): ViewOptions? {
            val p = s?.split(',') ?: return null
            if (p.size != 4) return null
            val key = SortKey.entries.firstOrNull { it.name == p[0] } ?: return null
            return ViewOptions(key, p[1] == "1", p[2] == "1", p[3] == "1")
        }
    }
}

object Sorting {
    /** Natural, case-insensitive name order: "IMG_2" before "IMG_10". */
    val natural: Comparator<String> = Comparator { a, b -> compareNatural(a, b) }

    /**
     * Folders always come first. Within each group, [options] decide; ties fall back to the
     * name, then to the side (internal before SD), so the order never jumps between reloads.
     */
    fun sort(items: List<Item>, options: ViewOptions): List<Item> {
        val byName: Comparator<Item> = Comparator { a, b -> natural.compare(a.name, b.name) }
        val byKey: Comparator<Item> = when (options.sort) {
            SortKey.NAME -> byName
            SortKey.SIZE -> compareBy { it.size }
            SortKey.CREATED -> compareBy { it.created ?: it.modified }
            SortKey.MODIFIED -> compareBy { it.modified }
            SortKey.EXTENSION -> Comparator { a, b ->
                val c = a.extension.compareTo(b.extension)
                if (c != 0) c else natural.compare(a.name, b.name)
            }
        }
        val directed = if (options.ascending) byKey else byKey.reversed()
        val tieBreak: Comparator<Item> = Comparator<Item> { a, b -> natural.compare(a.name, b.name) }
            .thenBy { it.copies.first().volume.kind.ordinal }
            .thenBy { it.copies.first().path }
        // Folders have no cheap size: they keep name order when sorting by size.
        val dirOrder = if (options.sort == SortKey.SIZE) byName else directed
        val (dirs, files) = items.partition { it.isDir }
        return dirs.sortedWith(dirOrder.then(tieBreak)) + files.sortedWith(directed.then(tieBreak))
    }

    fun visible(items: List<Item>, options: ViewOptions): List<Item> =
        if (options.showHidden) items else items.filterNot { it.hidden }

    private fun compareNatural(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                val si = i
                val sj = j
                while (i < a.length && a[i].isDigit()) i++
                while (j < b.length && b[j].isDigit()) j++
                val na = a.substring(si, i).trimStart('0')
                val nb = b.substring(sj, j).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        val rest = (a.length - i) - (b.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }
}
