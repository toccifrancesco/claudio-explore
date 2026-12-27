package dev.claudio.explore

import dev.claudio.explore.text.CsvTable
import dev.claudio.explore.text.Edit
import dev.claudio.explore.text.EditBuffer
import dev.claudio.explore.text.Encoding
import dev.claudio.explore.text.TextFile
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditTest {
    private var now = 0L
    private fun buffer(t: String) = EditBuffer(t) { now }

    @Test fun `untouched text saves as the same bytes`() {
        val samples = listOf(
            "a\nb\n".toByteArray(), "a\r\nb\r\n".toByteArray(), "a\rb".toByteArray(), "a\r\nb\nc\rd".toByteArray(),
            "\uFEFFcittà 😀\r\n".toByteArray(), "".toByteArray(), byteArrayOf(0x63, 0xE0.toByte(), 0x0D, 0x0A, 0x80.toByte()),
        )
        for (b in samples) {
            val f = TextFile.of(b)!!
            assertArrayEquals(b, f.encode(f.text).bytes)
        }
        assertNull(TextFile.of("hi".toByteArray(Charsets.UTF_16)))
    }

    @Test fun `new lines follow the file, a new character can make it utf-8`() {
        val dos = TextFile.of("a\r\nb".toByteArray())!!
        assertEquals("a\nb", dos.text)
        assertEquals("a\r\nx\r\nb", String(dos.encode("a\nx\nb").bytes))
        val latin = TextFile.of(byteArrayOf(0xE0.toByte()))!!
        assertEquals(Encoding.LATIN1, latin.encoding)
        assertArrayEquals(byteArrayOf(0xE0.toByte(), 0xE8.toByte()), latin.encode("àè").bytes)
        val euro = latin.encode("à€")
        assertTrue(euro.nowUtf8)
        assertEquals("à€", String(euro.bytes))
    }

    @Test fun `typing is one undo step, a pause starts another`() {
        val b = buffer("hello")
        b.replace(5, 0, " w"); now += 100
        b.replace(7, 0, "o"); now += 5000
        b.replace(0, 1, "J")
        assertEquals("Jello wo", b.text)
        b.undo(); assertEquals("hello wo", b.text)
        b.undo(); assertEquals("hello", b.text)
        assertFalse(b.changed)
        b.redo(); b.redo(); assertEquals("Jello wo", b.text)
        assertNull(b.redo())
    }

    @Test fun `typing and deleting it again leaves nothing changed`() {
        val b = buffer("abc")
        b.replace(3, 0, "d")
        b.replace(3, 1, "")
        assertFalse(b.changed)
    }

    @Test fun `random edits undo back and redo forward`() {
        val r = Random(7)
        repeat(300) {
            val start = "some text to edit"
            val b = buffer(start)
            repeat(12) {
                now += r.nextLong(0, 2400)
                val at = r.nextInt(b.length + 1)
                val n = r.nextInt(minOf(4, b.length - at) + 1)
                b.replace(at, n, "xyz\n".take(r.nextInt(5)))
            }
            val end = b.text
            while (b.undo() != null) Unit
            assertEquals(start, b.text)
            while (b.redo() != null) Unit
            assertEquals(end, b.text)
        }
    }

    @Test fun `edits that don't touch stay apart`() {
        assertNull(Edit(0, "", "a").then(Edit(5, "", "b")))
        assertEquals(Edit(1, "bcd", "X"), Edit(2, "c", "yy").then(Edit(1, "byyd", "X")))
    }

    @Test fun `a cell changes and the rest stays as written`() {
        val b = buffer("name,note\n\"Rossi\", spaced \nx,\"two\nlines\",z")
        val t = CsvTable(b, ',')
        assertEquals(3, t.size)
        assertEquals(listOf("Rossi", " spaced "), t.row(1))
        assertEquals(listOf("x", "two\nlines", "z"), t.row(2))
        t.set(1, 0, "Bianchi")
        t.set(2, 2, "a,b \"c\"")
        t.set(0, 1, "note")
        assertEquals("name,note\n\"Bianchi\", spaced \nx,\"two\nlines\",\"a,b \"\"c\"\"\"", b.text)
        assertEquals("a,b \"c\"", t.cell(2, 2))
    }

    @Test fun `short rows grow, rows come and go, undo follows`() {
        val b = buffer("a;b;c\n1")
        val t = CsvTable(b, ';')
        t.set(1, 2, "3")
        assertEquals("a;b;c\n1;;3", b.text)
        assertEquals(2, t.addRow(1))
        assertEquals("a;b;c\n1;;3\n;;", b.text)
        t.set(2, 0, "x")
        t.removeRow(1)
        assertEquals("a;b;c\nx;;", b.text)
        while (b.undo() != null) Unit
        t.reload()
        assertEquals("a;b;c\n1", b.text)
        assertEquals(listOf("1"), t.row(1))
    }

    @Test fun `tsv cells never split`() {
        val b = buffer("a\t\"b\n")
        val t = CsvTable(b, '\t')
        assertEquals(listOf("a", "\"b"), t.row(0))
        t.set(0, 0, "x\ty\nz")
        assertEquals("x y z\t\"b\n", b.text)
    }

    @Test fun `random cell edits keep the table and the text in step`() {
        val r = Random(3)
        val values = listOf("", "a", "x,y", "say \"hi\"", "two\nlines", " pad ", "\"")
        repeat(200) {
            val b = buffer("h1,h2,h3\n1,\"2\",3\n,,\nlast")
            val t = CsvTable(b, ',')
            repeat(15) {
                now += 5000
                val row = r.nextInt(t.size)
                when (r.nextInt(6)) {
                    0 -> t.addRow(row)
                    1 -> if (t.size > 1) t.removeRow(row)
                    else -> {
                        val c = r.nextInt(3)
                        val v = values.random(r)
                        t.set(row, c, v)
                        assertEquals(v, t.cell(row, c))
                    }
                }
                val fresh = CsvTable(EditBuffer(b.text), ',')
                // A last line emptied by hand is still a row on screen, but no longer one in the file.
                val rows = (0 until t.size).map { t.row(it) }
                val kept = if (rows.size == fresh.size + 1 && rows.last() == listOf("")) rows.dropLast(1) else rows
                assertEquals((0 until fresh.size).map { fresh.row(it) }, kept)
            }
        }
    }
}
