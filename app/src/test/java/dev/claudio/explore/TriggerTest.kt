package dev.claudio.explore

import dev.claudio.explore.macro.MPath
import dev.claudio.explore.macro.MapMemory
import dev.claudio.explore.macro.Side
import dev.claudio.explore.macro.Trigger
import dev.claudio.explore.macro.TriggerCheck
import dev.claudio.explore.macro.Triggers
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerTest {
    private val zone = ZoneId.of("Europe/Rome")
    private val memory = MapMemory()
    private val download = MPath(Side.INTERNAL, listOf("Download"))

    private fun at(day: Int, h: Int, m: Int) = LocalDateTime.of(2026, 12, day, h, m).atZone(zone).toInstant().toEpochMilli()

    private fun check(now: Long, charging: Boolean = false, files: Int = 0) =
        TriggerCheck(now, zone, charging, { files }, memory).also { it.observe() }

    @Test fun `triggers round trip through text, bad lines dropped`() {
        val list = listOf(
            Trigger.Open,
            Trigger.Charging,
            Trigger.Daily(21 * 60 + 5),
            Trigger.Fills(MPath(Side.BOTH, listOf("Down load", "è")), 20),
        )
        assertEquals(list, Triggers.decode(Triggers.encode(list)))
        assertEquals(listOf(Trigger.Open), Triggers.decode("open\nweekly\ndaily 25:00\nfiles \"sd:*\" > 3\nfiles \"nope\" > 1\nopen"))
        assertEquals("every day at 21:05", Triggers.describe(Trigger.Daily(21 * 60 + 5)))
        assertNull(Triggers.summary(emptyList()))
        assertEquals("charging +1", Triggers.summary(listOf(Trigger.Charging, Trigger.Open)))
    }

    @Test fun `daily runs once a day, at or after its time, and not on the day it was set after its time`() {
        val t = Trigger.Daily(9 * 60)
        check(at(10, 15, 0)).armed(1, t)
        assertFalse(check(at(10, 16, 0)).due(1, t)) // set at 15:00, 09:00 already gone today
        assertFalse(check(at(11, 8, 59)).due(1, t))
        val c = check(at(11, 9, 10))
        assertTrue(c.due(1, t))
        c.fired(1, t)
        assertFalse(check(at(11, 12, 0)).due(1, t))
        // A phone off all morning catches up at the next check.
        assertTrue(check(at(12, 13, 0)).due(1, t))
    }

    @Test fun `charging runs once per charge`() {
        val t = Trigger.Charging
        assertFalse(check(at(10, 8, 0), charging = false).due(1, t))
        val c = check(at(10, 9, 0), charging = true)
        assertTrue(c.due(1, t))
        c.fired(1, t)
        assertFalse(check(at(10, 9, 15), charging = true).due(1, t))
        assertFalse(check(at(10, 10, 0), charging = false).due(1, t))
        assertTrue(check(at(10, 22, 0), charging = true).due(1, t))
    }

    @Test fun `a folder filling up fires once, and again only after it went back under`() {
        val t = Trigger.Fills(download, 5)
        assertFalse(check(at(10, 8, 0), files = 5).due(1, t))
        val c = check(at(10, 8, 15), files = 6)
        assertTrue(c.due(1, t))
        c.fired(1, t)
        // The macro couldn't empty it: no second run.
        assertFalse(check(at(10, 8, 30), files = 9).due(1, t))
        assertFalse(check(at(10, 8, 45), files = 2).due(1, t))
        assertTrue(check(at(10, 9, 0), files = 7).due(1, t))
    }

    @Test fun `a due trigger that couldn't run stays due`() {
        val t = Trigger.Fills(download, 0)
        assertTrue(check(at(10, 8, 0), files = 1).due(1, t))
        // Busy: not fired. Next check still runs it.
        assertTrue(check(at(10, 8, 15), files = 1).due(1, t))
        val d = Trigger.Daily(8 * 60)
        assertTrue(check(at(10, 8, 0)).due(2, d))
        assertTrue(check(at(10, 8, 15)).due(2, d))
    }

    @Test fun `each macro keeps its own memory, open fires only on opening`() {
        val t = Trigger.Charging
        val c = check(at(10, 9, 0), charging = true)
        c.fired(1, t)
        assertTrue(c.due(2, t))
        assertFalse(c.due(1, Trigger.Open))
        assertTrue(c.due(1, Trigger.Open, opened = true))
    }

    @Test fun `a put back run doesn't fire again for the same reason`() {
        val t = Trigger.Fills(download, 1)
        val c = check(at(10, 8, 0), files = 3)
        assertTrue(c.due(1, t))
        c.fired(1, t)
        // While putting back, a check sees the folder emptied and re-arms…
        assertFalse(check(at(10, 8, 5), files = 1).due(1, t))
        // …the put back marks it handled, so the files coming back don't start it again.
        check(at(10, 8, 6), files = 3).putBack(1, t)
        assertFalse(check(at(10, 8, 15), files = 3).due(1, t))
        assertTrue(check(at(10, 9, 0), files = 0).let { it.due(1, t); check(at(10, 9, 15), files = 2).due(1, t) })
    }
}
