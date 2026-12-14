package dev.claudio.explore.macro

import java.time.Instant
import java.time.ZoneId

/**
 * When a macro runs on its own. A macro can have several; any of them starts it. Nothing
 * runs in the background all the time: a check every ~15 minutes (WorkManager) looks at the
 * clock, the charger and folders, and Explore itself checks when it opens.
 */
sealed interface Trigger {
    /** One line of text: how it's stored, and the key its memory is kept under. */
    val code: String

    /** Explore opens (started, or back after 10 minutes away). */
    data object Open : Trigger {
        override val code = "open"
    }

    /** Once per charge, while the phone charges. */
    data object Charging : Trigger {
        override val code = "charging"
    }

    /** Every day at [minute] (minutes after midnight), or the first check after it. */
    data class Daily(val minute: Int) : Trigger {
        override val code get() = "daily %02d:%02d".format(minute / 60, minute % 60)
    }

    /** [folder] holds more than [over] files (directly inside it): once each time it fills up. */
    data class Fills(val folder: MPath, val over: Int) : Trigger {
        override val code get() = "files \"$folder\" > $over"
    }
}

object Triggers {
    fun encode(list: List<Trigger>): String = list.joinToString("\n") { it.code }

    /** Lines it can't read are dropped: a bad line must never stop the others. */
    fun decode(text: String): List<Trigger> = text.lines().mapNotNull { parse(it.trim()) }.distinct()

    fun parse(line: String): Trigger? = when {
        line == "open" -> Trigger.Open
        line == "charging" -> Trigger.Charging
        line.startsWith("daily ") -> {
            val hm = line.removePrefix("daily ").trim().split(':')
            val h = hm.getOrNull(0)?.toIntOrNull()
            val m = hm.getOrNull(1)?.toIntOrNull()
            if (h != null && m != null && h in 0..23 && m in 0..59) Trigger.Daily(h * 60 + m) else null
        }
        line.startsWith("files \"") -> {
            val end = line.indexOf('"', 7)
            val gt = line.indexOf('>', end + 1)
            val over = if (gt > 0) line.substring(gt + 1).trim().toIntOrNull() else null
            val path = if (end > 7) runCatching { MPath.parse(line.substring(7, end), 0) }.getOrNull() else null
            if (path != null && !path.hasGlob && over != null && over >= 0) Trigger.Fills(path, over) else null
        }
        else -> null
    }

    fun describe(t: Trigger): String = when (t) {
        Trigger.Open -> "when Explore opens"
        Trigger.Charging -> "while charging"
        is Trigger.Daily -> "every day at %02d:%02d".format(t.minute / 60, t.minute % 60)
        is Trigger.Fills -> "when ${t.folder} has more than ${t.over} ${if (t.over == 1) "file" else "files"}"
    }

    /** A few characters, for a chip. */
    fun short(t: Trigger): String = when (t) {
        Trigger.Open -> "on open"
        Trigger.Charging -> "charging"
        is Trigger.Daily -> "daily %02d:%02d".format(t.minute / 60, t.minute % 60)
        is Trigger.Fills -> "${t.folder.segments.lastOrNull() ?: t.folder.side.word} > ${t.over}"
    }

    /** One line for the macro list. */
    fun summary(list: List<Trigger>): String? = when (list.size) {
        0 -> null
        1 -> short(list[0])
        else -> short(list[0]) + " +${list.size - 1}"
    }
}

/** What the checks remember between runs, as numbers by key (0 when never set). */
interface TriggerMemory {
    fun get(key: String): Long
    fun set(key: String, value: Long)
}

class MapMemory : TriggerMemory {
    val values = HashMap<String, Long>()
    override fun get(key: String) = values[key] ?: 0L
    override fun set(key: String, value: Long) { values[key] = value }
}

/**
 * One check: is a trigger due now? [count] tells how many files a folder holds directly
 * (null if it isn't there). Nothing here touches files or the system, so it's tested on its own.
 */
class TriggerCheck(
    private val now: Long,
    private val zone: ZoneId,
    private val charging: Boolean,
    private val count: (MPath) -> Int?,
    private val memory: TriggerMemory,
) {
    /** Called once per check: a charge starts after the phone was last seen off the charger. */
    fun observe() {
        if (!charging) memory.set(UNPLUGGED, now)
    }

    /** [opened]: Explore is opening now. */
    fun due(macroId: Long, t: Trigger, opened: Boolean = false): Boolean {
        val last = memory.get(lastKey(macroId, t))
        return when (t) {
            Trigger.Open -> opened
            Trigger.Charging -> {
                val unplugged = memory.get(UNPLUGGED)
                // Never seen off the charger: run once; after that, once per charge.
                charging && (last == 0L || last < unplugged)
            }
            is Trigger.Daily -> {
                val at = todayAt(t.minute)
                now >= at && maxOf(last, memory.get(armedKey(macroId, t))) < at
            }
            is Trigger.Fills -> {
                val n = count(t.folder) ?: 0
                val full = n > t.over
                // Re-armed only once it's no longer full, so a macro that can't empty it runs once.
                if (!full) memory.set(wasKey(macroId, t), 0)
                full && memory.get(wasKey(macroId, t)) == 0L
            }
        }
    }

    /** The macro started because of [t]. */
    fun fired(macroId: Long, t: Trigger) {
        memory.set(lastKey(macroId, t), now)
        if (t is Trigger.Fills) memory.set(wasKey(macroId, t), 1)
    }

    /**
     * A run of the macro was put back: don't redo it right away. A folder that fills counts as
     * already handled until it goes back under, a charge as already used.
     */
    fun putBack(macroId: Long, t: Trigger) {
        when (t) {
            is Trigger.Fills -> memory.set(wasKey(macroId, t), 1)
            Trigger.Charging -> memory.set(lastKey(macroId, t), now)
            else -> Unit
        }
    }

    /** [t] was just added: a daily time already past today waits for tomorrow. */
    fun armed(macroId: Long, t: Trigger) = memory.set(armedKey(macroId, t), now)

    private fun todayAt(minute: Int): Long {
        val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return day.atStartOfDay(zone).plusMinutes(minute.toLong()).toInstant().toEpochMilli()
    }

    companion object {
        const val UNPLUGGED = "unplugged"
        fun lastKey(id: Long, t: Trigger) = "last:$id:${t.code}"
        fun armedKey(id: Long, t: Trigger) = "armed:$id:${t.code}"
        fun wasKey(id: Long, t: Trigger) = "was:$id:${t.code}"
    }
}
