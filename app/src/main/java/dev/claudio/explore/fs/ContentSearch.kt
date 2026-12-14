package dev.claudio.explore.fs

import android.annotation.SuppressLint
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import dev.claudio.explore.domain.FileKind
import dev.claudio.explore.domain.Names
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile

/**
 * Looks for words inside files: plain text, PDFs (their text layer: scans need OCR, which
 * isn't done) and Word / OpenDocument text. Returns a short excerpt around the first match.
 */
object ContentSearch {
    enum class Kind(val maxBytes: Long) {
        TEXT(8L * 1024 * 1024),
        PDF(150L * 1024 * 1024),
        OFFICE(60L * 1024 * 1024),
    }

    private const val MAX_PDF_PAGES = 400
    private const val SNIPPET = 72

    /** Whether [name] is worth reading, and how. */
    fun kindOf(name: String, size: Long): Kind? {
        val ext = Names.extension(name)
        val kind = when {
            ext in FileKind.WRITABLE -> Kind.TEXT
            ext == "pdf" && pdfText -> Kind.PDF
            ext == "docx" || ext == "odt" -> Kind.OFFICE
            else -> return null
        }
        return kind.takeIf { size in 1..it.maxBytes }
    }

    /** The excerpt around the first place [needle] (lowercase) appears in [f], or null. */
    fun find(f: File, kind: Kind, needle: String, cancelled: () -> Boolean): String? = runCatching {
        when (kind) {
            Kind.TEXT -> f.inputStream().use { input -> if (binary(f)) null else scan(reader(input), needle, cancelled) }
            Kind.PDF -> pdf(f, needle, cancelled)
            Kind.OFFICE -> ZipFile(f).use { z ->
                val e = z.getEntry("word/document.xml") ?: z.getEntry("content.xml") ?: return@use null
                z.getInputStream(e).use { scan(XmlText(reader(it)), needle, cancelled) }
            }
        }
    }.getOrNull()

    private fun reader(input: InputStream): Reader = InputStreamReader(
        input,
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE),
    )

    /** A NUL in the first 4 KB: not text, whatever its name says. */
    private fun binary(f: File): Boolean = f.inputStream().use { i ->
        val b = ByteArray(4096)
        val n = i.read(b)
        (0 until n.coerceAtLeast(0)).any { b[it] == 0.toByte() }
    }

    /** Reads [r] in chunks, keeping a little overlap so a match across two chunks is found. */
    private fun scan(r: Reader, needle: String, cancelled: () -> Boolean): String? {
        val buf = CharArray(64 * 1024)
        var carry = ""
        while (true) {
            if (cancelled()) return null
            val n = r.read(buf)
            if (n < 0) return null
            val text = carry + String(buf, 0, n)
            val at = text.lowercase().indexOf(needle)
            if (at >= 0) return excerpt(text, at, needle.length)
            carry = text.takeLast(needle.length + SNIPPET)
        }
    }

    private fun excerpt(text: String, at: Int, len: Int): String {
        val from = (at - 24).coerceAtLeast(0)
        val to = (at + len + SNIPPET - 24).coerceAtMost(text.length)
        val s = text.substring(from, to).replace(Regex("\\s+"), " ").trim()
        return (if (from > 0) "…" else "") + s + if (to < text.length) "…" else ""
    }

    /** Text layers of PDFs are readable from Android 15 (SDK extension 13). */
    private val pdfText: Boolean =
        Build.VERSION.SDK_INT >= 35 && runCatching { SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 }.getOrDefault(false)

    @SuppressLint("NewApi")
    private fun pdf(f: File, needle: String, cancelled: () -> Boolean): String? {
        if (!pdfText) return null
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                for (i in 0 until minOf(r.pageCount, MAX_PDF_PAGES)) {
                    if (cancelled()) return null
                    val text = r.openPage(i).use { p -> p.textContents.joinToString(" ") { it.text.orEmpty() } }
                    val at = text.lowercase().indexOf(needle)
                    if (at >= 0) return "p.${i + 1} · " + excerpt(text, at, needle.length)
                }
            }
        }
        return null
    }

    /** The text of an XML stream: tags dropped, paragraphs as spaces, the common entities decoded. */
    private class XmlText(private val r: Reader) : Reader() {
        private var inTag = false
        private val tag = StringBuilder()

        override fun read(out: CharArray, off: Int, len: Int): Int {
            val raw = CharArray(len)
            while (true) {
                val n = r.read(raw, 0, len)
                if (n < 0) return -1
                var k = off
                for (i in 0 until n) {
                    val c = raw[i]
                    when {
                        inTag -> if (c == '>') {
                            inTag = false
                            // Paragraph and line ends become spaces, so words don't run together.
                            if (tag.startsWith("/w:p") || tag.startsWith("/text:p") || tag.startsWith("w:br") || tag.startsWith("w:tab")) out[k++] = ' '
                            tag.setLength(0)
                        } else if (tag.length < 16) tag.append(c)
                        c == '<' -> inTag = true
                        else -> out[k++] = c
                    }
                }
                if (k > off) return decode(out, off, k)
            }
        }

        /** &amp; &lt; &gt; &quot; &apos; in place; returns the count written. */
        private fun decode(out: CharArray, off: Int, end: Int): Int {
            val s = String(out, off, end - off)
            if ('&' !in s) return end - off
            val d = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
            d.toCharArray(out, off)
            return d.length
        }

        override fun close() = r.close()
    }
}
