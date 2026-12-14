package dev.claudio.explore

import dev.claudio.explore.domain.FileKind
import dev.claudio.explore.domain.Format
import dev.claudio.explore.domain.Item
import dev.claudio.explore.domain.Merge
import dev.claudio.explore.domain.Names
import dev.claudio.explore.domain.Protection
import dev.claudio.explore.domain.RawEntry
import dev.claudio.explore.domain.SortKey
import dev.claudio.explore.domain.Sorting
import dev.claudio.explore.domain.ViewOptions
import dev.claudio.explore.domain.Volume
import dev.claudio.explore.domain.VolumeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainTest {
    private val internal = Volume("internal", VolumeKind.INTERNAL, "/storage/emulated/0", "internal", "f2fs")
    private val sd = Volume("6335-3234", VolumeKind.SD, "/storage/6335-3234", "sd", "exfat")

    private fun dir(name: String, m: Long = 0) = RawEntry(name, true, 0, m, null)
    private fun file(name: String, size: Long = 1, m: Long = 0) = RawEntry(name, false, size, m, null)

    @Test fun `folders merge across sides ignoring case, files don't`() {
        val items = Merge.merge(
            "",
            listOf(
                internal to listOf(dir("Download"), dir("Pictures"), file("a.txt")),
                sd to listOf(dir("download"), dir("Homework"), file("a.txt")),
            ),
        )
        val download = items.single { it.name.equals("download", true) }
        assertEquals(setOf(VolumeKind.INTERNAL, VolumeKind.SD), download.kinds)
        assertEquals("Download", download.name) // internal's spelling wins
        assertEquals(listOf("/storage/emulated/0/Download", "/storage/6335-3234/download"), download.copies.map { it.path })
        assertEquals(setOf(VolumeKind.SD), items.single { it.name == "Homework" }.kinds)
        assertEquals(2, items.count { it.name == "a.txt" })
    }

    @Test fun `merged paths include the folder`() {
        val items = Merge.merge("Download/Telegram", listOf(sd to listOf(file("x.pdf"))))
        assertEquals("/storage/6335-3234/Download/Telegram/x.pdf", items.single().copies.single().path)
    }

    @Test fun `a file and a folder with the same name stay apart`() {
        val items = Merge.merge("", listOf(internal to listOf(dir("notes")), sd to listOf(file("notes"))))
        assertEquals(2, items.size)
    }

    @Test fun `ellipsize keeps the extension`() {
        val fits = { s: String -> s.length <= 16 }
        assertEquals("short.pdf", Names.ellipsize("short.pdf", fits))
        val out = Names.ellipsize("a_very_long_document_name.pdf", fits)
        assertTrue(out, out.endsWith("….pdf"))
        assertTrue(out.length <= 16)
        assertEquals("a_very_long_…", Names.ellipsize("a_very_long_name_without", { it.length <= 13 }))
        assertEquals("….jpeg", Names.ellipsize("photo.jpeg", { it.length <= 6 }))
    }

    @Test fun `extensions`() {
        assertEquals("pdf", Names.extension("A.B.PDF"))
        assertEquals("", Names.extension(".nomedia"))
        assertEquals("", Names.extension("noext"))
        assertEquals("", Names.extension("weird.this is not ext"))
        assertEquals(FileKind.IMAGE, FileKind.of("IMG_1.HEIC"))
        assertEquals(FileKind.UNKNOWN, FileKind.of("x.zzz"))
    }

    @Test fun `keep both numbers names`() {
        val taken = setOf("a.txt", "a (1).txt", "dir")
        assertEquals("a (2).txt", Names.keepBoth("a.txt") { it in taken })
        assertEquals("dir (1)", Names.keepBoth("dir") { it in taken })
        assertEquals("b.txt", Names.keepBoth("b.txt") { it in taken })
    }

    @Test fun `name problems and sanitizing`() {
        assertNull(Names.problem("ok name.txt"))
        assertNotNull(Names.problem("a:b"))
        assertNotNull(Names.problem("dot."))
        assertNotNull(Names.problem(""))
        assertNotNull(Names.problem("x".repeat(256)))
        assertEquals("a_b_.txt", Names.sanitize("a:b?.txt"))
        val long = Names.sanitize("x".repeat(300) + ".jpg")
        assertTrue(long.endsWith(".jpg"))
        assertTrue(long.toByteArray().size <= 255)
    }

    @Test fun `sorting puts folders first and orders naturally`() {
        val items = listOf(
            Item("IMG_10.jpg", false, listOf(copy("IMG_10.jpg", 5, 3))),
            Item("IMG_2.jpg", false, listOf(copy("IMG_2.jpg", 50, 1))),
            Item("zeta", true, listOf(copy("zeta", 0, 9))),
            Item("Alpha", true, listOf(copy("Alpha", 0, 2))),
        )
        assertEquals(listOf("Alpha", "zeta", "IMG_2.jpg", "IMG_10.jpg"), Sorting.sort(items, ViewOptions()).map { it.name })
        assertEquals(
            listOf("Alpha", "zeta", "IMG_2.jpg", "IMG_10.jpg"),
            Sorting.sort(items, ViewOptions(SortKey.SIZE, ascending = false)).map { it.name },
        )
        assertEquals(
            listOf("zeta", "Alpha", "IMG_10.jpg", "IMG_2.jpg"),
            Sorting.sort(items, ViewOptions(SortKey.MODIFIED, ascending = false)).map { it.name },
        )
    }

    @Test fun `view options round trip`() {
        val v = ViewOptions(SortKey.CREATED, false, true, true)
        assertEquals(v, ViewOptions.decode(v.encode()))
        assertNull(ViewOptions.decode("junk"))
    }

    @Test fun `protection guards system folders only`() {
        fun guarded(rel: String, dir: Boolean = true) = Protection.check(VolumeKind.INTERNAL, rel, dir) != null
        assertTrue(guarded(""))
        assertTrue(guarded("Download"))
        assertTrue(guarded("download"))
        assertTrue(guarded("Android"))
        assertTrue(guarded("Android/media"))
        assertTrue(guarded("Android/media/com.whatsapp"))
        assertTrue(guarded("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"))
        assertTrue(guarded("Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt14", dir = false))
        assertTrue(guarded("Android/data/com.x/files/a", dir = false))
        assertTrue(guarded(".Trash-explore"))
        // Free: the user's own files, even inside standard and app folders.
        assertFalse(guarded("Download/movie.mp4", dir = false))
        assertFalse(guarded("Download/Telegram"))
        assertFalse(guarded("Pictures/Holidays"))
        assertFalse(guarded("Homework"))
        assertFalse(guarded("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/IMG-1.jpg", dir = false))
        assertFalse(guarded("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Sent/IMG-2.jpg", dir = false))
        // USB drives: only the root.
        assertNull(Protection.check(VolumeKind.USB, "Android", true))
        assertNotNull(Protection.check(VolumeKind.USB, "", true))
    }

    @Test fun `sizes and dates`() {
        assertEquals("999 B", Format.size(999))
        assertEquals("1.5 KB", Format.size(1500))
        assertEquals("12 MB", Format.size(12_000_000))
        assertEquals("4.3 GB", Format.size(4_300_000_000))
    }

    private fun copy(name: String, size: Long, m: Long) =
        dev.claudio.explore.domain.Copy(internal, "/storage/emulated/0/$name", size, m, null)
}
