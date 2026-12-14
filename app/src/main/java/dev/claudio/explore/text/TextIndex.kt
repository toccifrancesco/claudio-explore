package dev.claudio.explore.text

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Where every line of a text file starts, so a viewer can show any line of a file of
 * hundreds of MB without loading it: a line is read from disk when it's shown, through a
 * small cache of 64 KB blocks.
 */
class TextIndex private constructor(
    file: File,
    private val starts: IntArray,
    val lines: Int,
    val size: Long,
    /** Bytes in the longest line: how wide the page can get. */
    val longest: Int,
) : AutoCloseable {
    private val raf = RandomAccessFile(file, "r")
    private val cache = object : LinkedHashMap<Long, ByteArray>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > 32
    }

    /** Line [i] (from 0) without its line break, cut at [MAX_LINE] characters. Tabs are kept. */
    @Synchronized
    fun line(i: Int): String {
        if (i !in 0 until lines) return ""
        val from = starts[i].toLong()
        val to = if (i + 1 < lines) starts[i + 1].toLong() else size
        val whole = to - from <= MAX_LINE_BYTES
        val bytes = read(from, if (whole) (to - from).toInt() else MAX_LINE_BYTES)
        var len = bytes.size
        if (whole) {
            if (len > 0 && bytes[len - 1] == LF) len--
            if (len > 0 && bytes[len - 1] == CR) len--
        }
        val text = decode(bytes, len)
        return if (!whole || text.length > MAX_LINE) text.take(MAX_LINE) + " …" else text
    }

    /** Lines from [from] that contain [query] (case ignored), at most [max], searching forwards and wrapping. */
    fun find(query: String, from: Int, max: Int = 1, cancelled: () -> Boolean = { false }): List<Int> {
        if (query.isEmpty() || lines == 0) return emptyList()
        val out = ArrayList<Int>()
        for (k in 0 until lines) {
            if (k % 2048 == 0 && cancelled()) break
            val i = (from + k) % lines
            if (line(i).contains(query, ignoreCase = true)) {
                out += i
                if (out.size >= max) break
            }
        }
        return out
    }

    private fun read(at: Long, len: Int): ByteArray {
        val out = ByteArray(len)
        var done = 0
        while (done < len) {
            val pos = at + done
            val blockAt = pos - pos % BLOCK
            val block = cache.getOrPut(blockAt) {
                val n = (size - blockAt).coerceAtMost(BLOCK.toLong()).toInt()
                ByteArray(n).also { raf.seek(blockAt); raf.readFully(it) }
            }
            val off = (pos - blockAt).toInt()
            val n = minOf(len - done, block.size - off)
            if (n <= 0) break
            System.arraycopy(block, off, out, done, n)
            done += n
        }
        return out
    }

    @Synchronized
    override fun close() = raf.close()

    companion object {
        const val MAX_LINE = 4000
        private const val MAX_LINE_BYTES = MAX_LINE * 4
        private const val BLOCK = 64 * 1024
        private const val LF = '\n'.code.toByte()
        private const val CR = '\r'.code.toByte()

        /** The viewer reads files up to 2 GB. */
        const val MAX_SIZE = Int.MAX_VALUE.toLong()

        /** Scans [file] once for its line breaks; null if [cancelled] stops it or it's over [MAX_SIZE]. */
        fun build(file: File, cancelled: () -> Boolean = { false }): TextIndex? {
            val size = file.length()
            if (size > MAX_SIZE) return null
            var starts = IntArray(1024)
            var n = 0
            var longest = 0
            fun add(at: Long) {
                if (n == starts.size) starts = starts.copyOf(n * 2)
                if (n > 0) longest = maxOf(longest, (at - starts[n - 1]).toInt())
                starts[n++] = at.toInt()
            }
            if (size > 0) add(0)
            val buf = ByteArray(256 * 1024)
            var pos = 0L
            var lastCr = false
            file.inputStream().use { input ->
                while (true) {
                    if (cancelled()) return null
                    val r = input.read(buf)
                    if (r <= 0) break
                    for (j in 0 until r) {
                        val b = buf[j]
                        val at = pos + j
                        if (lastCr && b != LF) add(at) // a lone \r ended the line before
                        lastCr = false
                        when (b) {
                            LF -> if (at + 1 < size) add(at + 1)
                            CR -> lastCr = true
                        }
                    }
                    pos += r
                }
            }
            if (lastCr && pos < size) add(pos)
            if (n > 0) longest = maxOf(longest, (size - starts[n - 1]).toInt())
            return TextIndex(file, starts, n, size, longest)
        }

        private fun decode(bytes: ByteArray, len: Int): String {
            val utf8 = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                utf8.decode(ByteBuffer.wrap(bytes, 0, len)).toString()
            } catch (_: Exception) {
                // Not UTF-8 (or a character cut at MAX_LINE): Latin-1 never fails.
                String(bytes, 0, len, StandardCharsets.ISO_8859_1)
            }.let { if (it.isNotEmpty() && it[0] == '﻿') it.substring(1) else it }
        }
    }
}
