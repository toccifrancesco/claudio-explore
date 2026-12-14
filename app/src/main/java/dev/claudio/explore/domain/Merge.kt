package dev.claudio.explore.domain

/** Builds the rows of a merged folder from the listings of each volume. */
object Merge {
    /**
     * The rows of folder [rel], from each volume's listing of `<root>/<rel>`.
     *
     * Folders with the same name (ignoring case) on several volumes become one item, with
     * copies ordered internal → SD → USB. Files stay one item per copy, so a same-named file
     * on both sides shows twice. A file and a folder with the same name stay apart. Symlinks
     * are never merged (their copies keep [Copy.isSymlink] so nothing recurses into them).
     */
    fun merge(rel: String, listings: List<Pair<Volume, List<RawEntry>>>): List<Item> {
        val items = ArrayList<Item>()
        val folders = LinkedHashMap<String, MutableList<Pair<String, Copy>>>()
        for ((volume, entries) in listings) {
            for (e in entries) {
                val copy = Copy(volume, volume.abs(Rel.join(rel, e.name)), e.size, e.modified, e.created, e.isSymlink)
                if (e.isDir && !e.isSymlink) {
                    folders.getOrPut(Rel.key(e.name)) { ArrayList() } += e.name to copy
                } else {
                    items += Item(e.name, e.isDir, listOf(copy))
                }
            }
        }
        for (group in folders.values) {
            val ordered = group.sortedBy { it.second.volume.kind.ordinal }
            items += Item(ordered.first().first, true, ordered.map { it.second })
        }
        return items
    }
}
