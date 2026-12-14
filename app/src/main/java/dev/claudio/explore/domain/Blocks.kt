package dev.claudio.explore.domain

/** How a segmented bar shares its blocks. */
object Blocks {
    /**
     * Splits a bar of [blocks] blocks among [parts] (bytes, in order) out of [total]. The used
     * share is rounded once; every non-empty part gets at least one block, so a small kind
     * never vanishes (nor does a block go to whichever kind happens to cross a boundary);
     * the parts that are furthest over their exact share give blocks back first.
     */
    fun split(parts: List<Long>, total: Long, blocks: Int): List<Int> {
        val used = parts.sumOf { it.coerceAtLeast(0) }
        if (total <= 0 || used <= 0 || blocks <= 0) return parts.map { 0 }
        val nonEmpty = parts.count { it > 0 }
        val usedBlocks = Math.round(used.toDouble() / total * blocks).toInt()
            .coerceAtLeast(nonEmpty).coerceAtMost(blocks)
        val ideal = parts.map { if (it > 0) it.toDouble() / used * usedBlocks else 0.0 }
        val out = ideal.mapIndexed { i, x -> if (parts[i] > 0) maxOf(1, x.toInt()) else 0 }.toMutableList()
        var sum = out.sum()
        while (sum < usedBlocks) {
            val i = out.indices.filter { parts[it] > 0 }.maxBy { ideal[it] - out[it] }
            out[i]++; sum++
        }
        while (sum > usedBlocks) {
            val i = out.indices.filter { out[it] > 1 }.minByOrNull { ideal[it] - out[it] } ?: break
            out[i]--; sum--
        }
        return out
    }
}
