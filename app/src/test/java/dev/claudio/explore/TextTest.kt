package dev.claudio.explore

import dev.claudio.explore.text.Csv
import dev.claudio.explore.text.Syntax
import dev.claudio.explore.text.TextIndex
import dev.claudio.explore.text.Tok
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TextTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(bytes: ByteArray): File = tmp.newFile().also { it.writeBytes(bytes) }
    private fun index(text: String) = TextIndex.build(file(text.toByteArray()))!!
    private fun lines(ix: TextIndex) = (0 until ix.lines).map { ix.line(it) }

    @Test fun `lines split on every kind of line break`() {
        assertEquals(listOf("a", "b", "", "c"), lines(index("a\nb\r\n\rc")))
        assertEquals(listOf("one", "two"), lines(index("one\ntwo\n")))
        assertEquals(listOf("x"), lines(index("x\r")))
        assertEquals(0, index("").lines)
        assertEquals(listOf("", ""), lines(index("\n\n")))
    }

    @Test fun `utf-8, latin-1, a BOM and tabs`() {
        assertEquals(listOf("città 😀", "b\tc"), lines(index("﻿città 😀\nb\tc")))
        val latin = file(byteArrayOf('c'.code.toByte(), 0xE0.toByte(), '\n'.code.toByte(), 'z'.code.toByte()))
        assertEquals(listOf("cà", "z"), lines(TextIndex.build(latin)!!))
    }

    @Test fun `a big file reads any line, across blocks, and finds text`() {
        val text = (0 until 50_000).joinToString("\n") { "line number $it " + "x".repeat(it % 97) }
        val ix = index(text)
        assertEquals(50_000, ix.lines)
        assertEquals("line number 0 ", ix.line(0))
        assertEquals("line number 31337 " + "x".repeat(31337 % 97), ix.line(31337))
        assertEquals("line number 49999 " + "x".repeat(49999 % 97), ix.line(49999))
        assertEquals("", ix.line(50_000))
        assertEquals(listOf(42_000), ix.find("NUMBER 42000 ", 10))
        assertEquals(listOf(7), ix.find("number 7 ", 30_000)) // wraps around
        assertTrue(ix.find("nowhere", 0).isEmpty())
        assertEquals(18 + 96, ix.longest - 1)
    }

    @Test fun `a very long line is cut`() {
        val ix = index("a".repeat(20_000) + "\nb")
        assertEquals(TextIndex.MAX_LINE + 2, ix.line(0).length)
        assertEquals("b", ix.line(1))
    }

    @Test fun `csv cells, quotes and separators`() {
        assertEquals(listOf("a", "b,c", "say \"hi\"", ""), Csv.split("a,\"b,c\",\"say \"\"hi\"\"\",", ','))
        assertEquals(listOf("1", "2;3"), Csv.split("1\t2;3", '\t'))
        assertEquals(';', Csv.separator("csv", "nome;cognome;età"))
        assertEquals(',', Csv.separator("csv", "name,surname"))
        assertEquals('\t', Csv.separator("tsv", "a,b"))
    }

    @Test fun `code is colored like vim`() {
        val kt = Syntax.forExtension("kt")!!
        val line = "val x = \"hi\" // note"
        val spans = kt.spans(line)
        fun at(word: String) = spans.first { it.start == line.indexOf(word) }.kind
        assertEquals(Tok.KEYWORD, at("val"))
        assertEquals(Tok.STRING, at("\"hi\""))
        assertEquals(Tok.COMMENT, at("// note"))
        val json = Syntax.forExtension("json")!!.spans("""  "size": 12, "ok": true""")
        assertEquals(listOf(Tok.KEY, Tok.PUNCT, Tok.NUMBER, Tok.PUNCT, Tok.KEY, Tok.PUNCT, Tok.KEYWORD), json.map { it.kind })
        val log = Syntax.forExtension("log")!!.spans("2026-12-14 10:00:01.123 E/Explore: boom")
        assertTrue(log.any { it.kind == Tok.ERROR } && log.any { it.kind == Tok.NUMBER })
        val xml = Syntax.forExtension("xml")!!.spans("""<a href="x">t</a> <!-- c -->""")
        assertEquals(listOf(Tok.KEYWORD, Tok.KEY, Tok.STRING, Tok.KEYWORD, Tok.KEYWORD, Tok.KEYWORD, Tok.COMMENT), xml.map { it.kind })
        assertEquals(Tok.COMMENT, Syntax.forExtension("java")!!.spans(" * javadoc line").single().kind)
        assertEquals(null, Syntax.forExtension("txt"))
    }
}
