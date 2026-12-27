package dev.claudio.explore.text

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** How a file spells its characters. */
enum class Encoding { UTF8, UTF8_BOM, LATIN1 }

/**
 * A text file read whole, to edit it. Line breaks become `\n` while editing and go back to
 * what the file used on saving; a file that mixes them keeps each one as it is. Saving a
 * text nobody changed gives back exactly the same bytes.
 */
class TextFile(
    val text: String,
    val encoding: Encoding,
    /** The file's line break, or null if it mixes them (then [text] holds them untouched). */
    val eol: String?,
    /** SHA-256 of the bytes read, to notice if the file changes on disk meanwhile. */
    val sha: String,
) {
    /** [encoded] and whether the file had to become UTF-8 to hold a new character. */
    class Bytes(val bytes: ByteArray, val nowUtf8: Boolean)

    fun encode(edited: String): Bytes {
        val t = if (eol == null || eol == "\n") edited else edited.replace("\n", eol)
        return when (encoding) {
            Encoding.UTF8 -> Bytes(t.toByteArray(), false)
            Encoding.UTF8_BOM -> Bytes(BOM + t.toByteArray(), false)
            Encoding.LATIN1 ->
                if (t.all { it.code < 256 }) Bytes(t.toByteArray(StandardCharsets.ISO_8859_1), false)
                else Bytes(t.toByteArray(), true)
        }
    }

    companion object {
        /** The editor holds the whole file in memory and lays it out: bigger ones are only shown. */
        const val MAX_SIZE = 1L shl 20
        private val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

        /** Null if it isn't plain text (it holds zero bytes: UTF-16 or binary). */
        fun read(file: File): TextFile? = of(file.readBytes())

        fun of(bytes: ByteArray): TextFile? {
            if (bytes.any { it == 0.toByte() }) return null
            val bom = bytes.size >= 3 && bytes[0] == BOM[0] && bytes[1] == BOM[1] && bytes[2] == BOM[2]
            val from = if (bom) 3 else 0
            val utf8 = runCatching {
                StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, from, bytes.size - from)).toString()
            }.getOrNull()
            val raw = utf8 ?: String(bytes, StandardCharsets.ISO_8859_1)
            val encoding = if (utf8 == null) Encoding.LATIN1 else if (bom) Encoding.UTF8_BOM else Encoding.UTF8
            var crlf = 0
            var cr = 0
            var lf = 0
            for (i in raw.indices) when (raw[i]) {
                '\r' -> if (i + 1 < raw.length && raw[i + 1] == '\n') crlf++ else cr++
                '\n' -> if (i == 0 || raw[i - 1] != '\r') lf++
            }
            val eol = when {
                crlf == 0 && cr == 0 -> "\n"
                cr == 0 && lf == 0 -> "\r\n"
                crlf == 0 && lf == 0 -> "\r"
                else -> null
            }
            val text = if (eol == null || eol == "\n") raw else raw.replace(eol, "\n")
            return TextFile(text, encoding, eol, sha(bytes))
        }

        fun sha(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
