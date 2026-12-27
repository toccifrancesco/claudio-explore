package dev.claudio.explore

import dev.claudio.explore.domain.ProtectionMode
import dev.claudio.explore.domain.Volume
import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.ops.Canceled
import dev.claudio.explore.ops.Choice
import dev.claudio.explore.ops.Engine
import dev.claudio.explore.ops.Entry
import dev.claudio.explore.ops.Env
import dev.claudio.explore.ops.Hooks
import dev.claudio.explore.ops.MemoryJournal
import dev.claudio.explore.ops.MemoryTrashIndex
import dev.claudio.explore.ops.Mode
import dev.claudio.explore.ops.OpState
import dev.claudio.explore.ops.Point
import dev.claudio.explore.ops.SafeDelete
import dev.claudio.explore.ops.StepKind
import dev.claudio.explore.ops.Trash
import dev.claudio.explore.ops.Volumes
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Simulates the process being killed: nothing catches it, no cleanup runs. */
class SimulatedCrash : Error("killed")

class EngineTest {
    private lateinit var base: File
    private lateinit var internal: Volume
    private lateinit var sd: Volume
    private lateinit var journal: MemoryJournal
    private lateinit var index: MemoryTrashIndex
    private var protection = ProtectionMode.BLOCK
    private var free = Long.MAX_VALUE
    private var now = 1_000_000_000_000L
    private var hooks: Hooks = Hooks.None
    private var parallel = 1
    private lateinit var engine: Engine
    private lateinit var env: Env

    @Before fun setUp() {
        base = Files.createTempDirectory("explore").toFile()
        val i = File(base, "internal").apply { mkdirs() }
        val s = File(base, "sd").apply { mkdirs() }
        internal = Volume("internal", VolumeKind.INTERNAL, i.path, "internal", "f2fs")
        sd = Volume("sd1", VolumeKind.SD, s.path, "SD", "exfat")
        journal = MemoryJournal()
        index = MemoryTrashIndex()
        rebuild()
    }

    private fun rebuild() {
        env = Env(
            volumes = Volumes(listOf(internal, sd)),
            journal = journal,
            trashIndex = index,
            freeBytes = { free },
            protection = { protection },
            verifyCopies = { true },
            hooks = { p, path -> hooks.at(p, path) },
            clock = { now },
            busyWindowMs = 0,
            parallelCopies = parallel,
        )
        engine = Engine(env)
    }

    @After fun tearDown() { base.deleteRecursively() }

    private fun i(rel: String) = File(internal.root, rel)
    private fun s(rel: String) = File(sd.root, rel)

    private fun write(f: File, size: Int = 3000, seed: Int = 1): File {
        f.parentFile.mkdirs()
        f.writeBytes(ByteArray(size) { ((it * 31 + seed) % 251).toByte() })
        f.setLastModified(1_600_000_000_000L)
        return f
    }

    private fun move(vararg entries: Entry, choices: Map<String, Choice> = emptyMap()) =
        engine.run(engine.preflight(Mode.MOVE, entries.toList()), choices)

    private fun copy(vararg entries: Entry, choices: Map<String, Choice> = emptyMap()) =
        engine.run(engine.preflight(Mode.COPY, entries.toList()), choices)

    private fun leftoverParts() = base.walkTopDown().filter { it.name.endsWith(".part") }.toList()

    // ------------------------------------------------------------ basic moves and copies

    @Test fun `move within a volume is a rename`() {
        val a = write(i("Download/a.bin"))
        val out = move(Entry(a.path, i("Documents").path))
        assertEquals(OpState.DONE, out.state)
        assertFalse(a.exists())
        assertTrue(i("Documents/a.bin").exists())
        assertEquals(listOf(StepKind.MKDIR, StepKind.MOVED), journal.steps(out.opId).map { it.kind })
    }

    @Test fun `move across volumes copies, verifies, keeps the date, then deletes`() {
        val a = write(i("Download/a.bin"), size = 3_000_000)
        val bytes = a.readBytes()
        val out = move(Entry(a.path, s("Download").path))
        assertEquals(OpState.DONE, out.state)
        assertFalse(a.exists())
        val b = s("Download/a.bin")
        assertArrayEquals(bytes, b.readBytes())
        assertEquals(1_600_000_000_000L, b.lastModified())
        assertTrue(leftoverParts().isEmpty())
    }

    @Test fun `move a folder tree across volumes`() {
        write(i("Pictures/Trip/one.jpg"))
        write(i("Pictures/Trip/day2/two.jpg"), seed = 2)
        val out = move(Entry(i("Pictures/Trip").path, s("Pictures").path))
        assertEquals(OpState.DONE, out.state)
        assertFalse(i("Pictures/Trip").exists())
        assertTrue(s("Pictures/Trip/one.jpg").exists())
        assertTrue(s("Pictures/Trip/day2/two.jpg").exists())
    }

    @Test fun `copy leaves the source`() {
        val a = write(i("Download/a.bin"))
        copy(Entry(a.path, s("Download").path))
        assertTrue(a.exists())
        assertTrue(s("Download/a.bin").exists())
    }

    @Test fun `copy into its own folder makes a numbered duplicate`() {
        val a = write(i("Download/a.bin"))
        val out = copy(Entry(a.path, i("Download").path))
        assertEquals(OpState.DONE, out.state)
        assertTrue(i("Download/a (1).bin").exists())
    }

    @Test fun `moving into the same folder does nothing`() {
        val a = write(i("Download/a.bin"))
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(a.path, i("Download").path)))
        assertEquals(listOf(a.path), pre.alreadyThere)
        assertFalse(pre.canRun)
    }

    @Test fun `switch side recreates the same path on the other side`() {
        val a = write(i("Documents/School/2026/notes.pdf"))
        val out = move(Entry(a.path, s("Documents/School/2026").path))
        assertEquals(OpState.DONE, out.state)
        assertTrue(s("Documents/School/2026/notes.pdf").exists())
    }

    // ------------------------------------------------------------ clashes

    @Test fun `a clash is reported and keeps both by default`() {
        val a = write(i("Download/a.txt"), seed = 1)
        write(s("Download/A.TXT"), seed = 2)
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(a.path, s("Download").path)))
        assertEquals(1, pre.clashes.size)
        engine.run(pre)
        assertTrue(s("Download/a (1).txt").exists())
        assertTrue(s("Download/A.TXT").exists())
    }

    @Test fun `skip leaves both untouched`() {
        val a = write(i("Download/a.txt"), seed = 1)
        val old = write(s("Download/a.txt"), seed = 2).readBytes()
        val out = move(Entry(a.path, s("Download").path), choices = mapOf(a.path to Choice.SKIP))
        assertTrue(a.exists())
        assertArrayEquals(old, s("Download/a.txt").readBytes())
        assertEquals(1, out.skipped.size)
    }

    @Test fun `replace trashes the old file first, and it can be restored`() {
        val a = write(i("Download/a.txt"), seed = 1)
        val newBytes = a.readBytes()
        val oldBytes = write(s("Download/a.txt"), seed = 2).readBytes()
        val out = move(Entry(a.path, s("Download").path), choices = mapOf(a.path to Choice.REPLACE))
        assertEquals(OpState.DONE, out.state)
        assertArrayEquals(newBytes, s("Download/a.txt").readBytes())
        val record = index.all().single()
        assertArrayEquals(oldBytes, File(record.trashPath).readBytes())
        assertTrue(record.trashPath.startsWith(sd.root)) // trashed on its own volume
    }

    @Test fun `folders merge, nested clashes are listed`() {
        write(i("Music/Album/1.mp3"), seed = 1)
        write(i("Music/Album/2.mp3"), seed = 2)
        write(s("Music/Album/2.mp3"), seed = 3)
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(i("Music/Album").path, s("Music").path)))
        assertEquals(2, pre.clashes.size)
        assertTrue(pre.clashes.any { it.nested && it.src.endsWith("2.mp3") })
        engine.run(pre)
        assertTrue(s("Music/Album/1.mp3").exists())
        assertTrue(s("Music/Album/2 (1).mp3").exists())
        assertFalse(i("Music/Album").exists())
    }

    @Test fun `two same-named files from both sides into one folder clash`() {
        val a = write(i("Download/x.pdf"), seed = 1)
        val b = write(s("Download/x.pdf"), seed = 2)
        write(i("Documents/keep.txt"))
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(a.path, i("Documents").path), Entry(b.path, i("Documents").path)))
        assertEquals(1, pre.clashes.size)
        engine.run(pre)
        assertTrue(i("Documents/x.pdf").exists())
        assertTrue(i("Documents/x (1).pdf").exists())
    }

    @Test fun `a big folder merges into an existing one, keeping both on every case clash`() {
        for (n in 0 until 300) write(i("WA/Images/img_$n.jpg"), size = 100, seed = n)
        for (n in 0 until 300 step 3) write(s("WA/Images/IMG_$n.JPG"), size = 50, seed = 999)
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(i("WA/Images").path, s("WA").path)))
        assertEquals(1 + 100, pre.clashes.size) // the folder itself, then every third file
        val out = engine.run(pre)
        assertEquals(OpState.DONE, out.state)
        assertEquals(300, out.done)
        val names = s("WA/Images").list()!!.toSet()
        assertEquals(400, names.size)
        assertTrue("img_3 (1).jpg" in names && "IMG_3.JPG" in names && "img_4.jpg" in names)
        assertFalse(i("WA/Images").exists())
    }

    @Test fun `a file another app adds mid-move is never overwritten`() {
        write(i("Pics/a.bin"), seed = 1)
        val b = write(i("Pics/b.bin"), seed = 2).readBytes()
        var planted = false
        hooks = Hooks { p, path ->
            if (p == Point.COPY_CHUNK && path.endsWith("a.bin") && !planted) {
                planted = true
                write(s("Pics/b.bin"), size = 10, seed = 7)
            }
        }
        val out = move(Entry(i("Pics").path, s("").path))
        assertEquals(OpState.DONE, out.state)
        assertEquals(10L, s("Pics/b.bin").length())
        assertArrayEquals(b, s("Pics/b (1).bin").readBytes())
    }

    private fun seedMany(n: Int): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        for (k in 0 until n) out["img_$k.jpg"] = write(i("WA/Images/img_$k.jpg"), size = 500 + k, seed = k).readBytes()
        return out
    }

    @Test fun `parallel copies - a big folder merges, every byte arrives once`() {
        parallel = 4; rebuild()
        val files = seedMany(300)
        for (k in 0 until 300 step 3) write(s("WA/Images/IMG_$k.JPG"), size = 50, seed = 999)
        val out = engine.run(engine.preflight(Mode.MOVE, listOf(Entry(i("WA/Images").path, s("WA").path))))
        assertEquals(OpState.DONE, out.state)
        assertEquals(300, out.done)
        for ((name, bytes) in files) {
            val k = name.removePrefix("img_").removeSuffix(".jpg").toInt()
            val there = if (k % 3 == 0) s("WA/Images/img_$k (1).jpg") else s("WA/Images/$name")
            assertArrayEquals(name, bytes, there.readBytes())
        }
        assertEquals(400, s("WA/Images").list()!!.size)
        assertFalse(i("WA/Images").exists())
        assertTrue(leftoverParts().isEmpty())
        assertEquals(300, journal.steps(out.opId).count { it.kind == StepKind.MOVED })
    }

    @Test fun `parallel copies - killed mid-batch, nothing lost, recovery cleans every part, resume finishes`() {
        parallel = 4; rebuild()
        val files = seedMany(120)
        val chunks = java.util.concurrent.atomic.AtomicInteger()
        hooks = Hooks { p, _ -> if (p == Point.COPY_CHUNK && chunks.incrementAndGet() == 50) throw SimulatedCrash() }
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(i("WA/Images").path, s("WA").path)))
        try { engine.run(pre); fail() } catch (_: SimulatedCrash) {}
        // Every file is still somewhere, whole.
        for ((name, bytes) in files) {
            val src = i("WA/Images/$name")
            val dst = s("WA/Images/$name")
            assertTrue(name, src.exists() || dst.exists())
            if (dst.exists()) assertArrayEquals(bytes, dst.readBytes())
            if (src.exists()) assertArrayEquals(bytes, src.readBytes())
        }
        assertFalse(leftoverParts().isEmpty())

        hooks = Hooks.None
        val op = journal.unfinished().single()
        engine.recover(op)
        assertTrue(leftoverParts().isEmpty())
        val out = engine.resume(journal.op(op.id)!!)
        assertEquals(OpState.DONE, out.state)
        for ((name, bytes) in files) assertArrayEquals(bytes, s("WA/Images/$name").readBytes())
        assertEquals(120, s("WA/Images").list()!!.size) // no " (1)" duplicates
        assertFalse(i("WA/Images").exists())
    }

    @Test fun `parallel copies - cancel mid-batch leaves each file in exactly one place`() {
        parallel = 4; rebuild()
        val files = seedMany(120)
        val chunks = java.util.concurrent.atomic.AtomicInteger()
        hooks = Hooks { p, _ -> if (p == Point.COPY_CHUNK) chunks.incrementAndGet() }
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(i("WA/Images").path, s("WA").path)))
        val out = engine.run(pre, cancelled = { chunks.get() >= 40 })
        assertEquals(OpState.CANCELED, out.state)
        for ((name, bytes) in files) {
            val src = i("WA/Images/$name")
            val dst = s("WA/Images/$name")
            assertTrue(name, src.exists() xor dst.exists())
            assertArrayEquals(bytes, (if (src.exists()) src else dst).readBytes())
        }
        assertTrue(leftoverParts().isEmpty())
    }

    @Test fun `bar blocks - every used kind shows, totals hold`() {
        val gb = 1_000_000_000L
        // Internal on the phone: a few GB of media, 65 GB the index can't see, 244 GB disk.
        val parts = listOf(2_100_000_000L, 1_800_000_000L, 190_000_000L, 2 * gb, 478_000_000L, 0L, 0L, 65 * gb)
        val split = dev.claudio.explore.domain.Blocks.split(parts, 244 * gb, 48)
        assertEquals(listOf(1, 1, 1, 1, 1, 0, 0), split.take(7))
        assertEquals(Math.round(parts.sum().toDouble() / (244 * gb) * 48).toInt(), split.sum())
        assertTrue(split.last() > 5)
        assertEquals(listOf(0, 0), dev.claudio.explore.domain.Blocks.split(listOf(0L, 0L), 100, 48))
        assertEquals(listOf(48), dev.claudio.explore.domain.Blocks.split(listOf(100L), 100, 48))
    }

    // ------------------------------------------------------------ checks before running

    @Test fun `a folder can't go inside itself`() {
        write(i("Homework/a.txt"))
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(i("Homework").path, i("Homework/sub").path)))
        assertEquals(1, pre.blocked.size)
        assertFalse(pre.canRun)
    }

    @Test fun `protected folders are blocked, their media files are free`() {
        write(i("Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db"))
        val media = write(i("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/IMG-1.jpg"))
        val pre = engine.preflight(
            Mode.MOVE,
            listOf(
                Entry(i("Download").path, s("").path),
                Entry(i("Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db").path, s("x").path),
                Entry(media.path, s("WhatsApp Archive").path),
            ),
        )
        assertEquals(2, pre.blocked.size)
        engine.run(pre)
        assertTrue(s("WhatsApp Archive/IMG-1.jpg").exists())
        assertTrue(i("Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db").exists())
    }

    @Test fun `warn mode asks instead of blocking`() {
        protection = ProtectionMode.WARN
        write(i("Download/a.txt"))
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(i("Download").path, s("").path)))
        assertEquals(1, pre.warnings.size)
        assertTrue(pre.blocked.isEmpty())
    }

    @Test fun `copying protected things is fine`() {
        write(i("Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db"))
        val pre = engine.preflight(Mode.COPY, listOf(Entry(i("Android/media/com.whatsapp/WhatsApp/Databases").path, s("Backup").path)))
        assertTrue(pre.blocked.isEmpty())
    }

    @Test fun `not enough space stops everything before it starts`() {
        val a = write(i("Download/a.bin"), size = 1000)
        free = 1000
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(a.path, s("Download").path)))
        assertEquals(1, pre.noSpace.size)
        assertFalse(pre.canRun)
    }

    @Test fun `files over 4 GB are skipped for FAT32`() {
        val usb = Volume("usb1", VolumeKind.USB, File(base, "usb").apply { mkdirs() }.path, "USB", "vfat")
        env = Env(Volumes(listOf(internal, sd, usb)), journal, index, { free }, { protection }, { true }, Hooks.None, { now }, 0)
        engine = Engine(env)
        val big = i("Movies/big.mkv").apply { parentFile.mkdirs() }
        RandomAccessFile(big, "rw").use { it.setLength(0x1_0000_0000L) } // sparse
        val pre = engine.preflight(Mode.COPY, listOf(Entry(big.path, usb.root)))
        assertEquals(1, pre.skips.size)
    }

    // ------------------------------------------------------------ crashes, cancel, recovery

    @Test fun `killed mid-copy - source intact, part cleaned, resume finishes`() {
        val a = write(i("Download/a.bin"), size = 3_000_000)
        val bytes = a.readBytes()
        var chunks = 0
        hooks = Hooks { p, _ -> if (p == Point.COPY_CHUNK && ++chunks == 2) throw SimulatedCrash() }
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(a.path, s("Download").path)))
        try { engine.run(pre); fail() } catch (_: SimulatedCrash) {}
        assertTrue(a.exists())
        assertEquals(1, leftoverParts().size)

        hooks = Hooks.None
        val op = journal.unfinished().single()
        engine.recover(op)
        assertTrue(leftoverParts().isEmpty())
        val out = engine.resume(journal.op(op.id)!!)
        assertEquals(OpState.DONE, out.state)
        assertFalse(a.exists())
        assertArrayEquals(bytes, s("Download/a.bin").readBytes())
        assertFalse(s("Download/a (1).bin").exists())
    }

    @Test fun `killed after the copy, before deleting the source - recovery finishes the move`() {
        val a = write(i("Download/a.bin"))
        hooks = Hooks { p, _ -> if (p == Point.BEFORE_DELETE_SOURCE) throw SimulatedCrash() }
        try { move(Entry(a.path, s("Download").path)); fail() } catch (_: SimulatedCrash) {}
        assertTrue(a.exists())
        assertTrue(s("Download/a.bin").exists())
        hooks = Hooks.None
        engine.recover(journal.unfinished().single())
        assertFalse(a.exists())
        assertTrue(s("Download/a.bin").exists())
    }

    @Test fun `killed after verifying, before renaming the part - rollback leaves only the source`() {
        val a = write(i("Download/a.bin"))
        hooks = Hooks { p, _ -> if (p == Point.BEFORE_RENAME_PART) throw SimulatedCrash() }
        try { move(Entry(a.path, s("Download").path)); fail() } catch (_: SimulatedCrash) {}
        hooks = Hooks.None
        val op = journal.unfinished().single()
        engine.recover(op)
        engine.undo(journal.op(op.id)!!)
        assertTrue(a.exists())
        assertFalse(s("Download/a.bin").exists())
        assertTrue(leftoverParts().isEmpty())
    }

    @Test fun `killed in the middle of a folder - resume moves the rest, no duplicates`() {
        for (n in 1..6) write(i("Pictures/Trip/$n.jpg"), seed = n)
        var renamed = 0
        hooks = Hooks { p, _ -> if (p == Point.BEFORE_DELETE_SOURCE && ++renamed == 3) throw SimulatedCrash() }
        try { move(Entry(i("Pictures/Trip").path, s("Pictures").path)); fail() } catch (_: SimulatedCrash) {}
        hooks = Hooks.None
        val op = journal.unfinished().single()
        engine.recover(op)
        val out = engine.resume(journal.op(op.id)!!)
        assertEquals(OpState.DONE, out.state)
        assertFalse(i("Pictures/Trip").exists())
        assertEquals((1..6).map { "$it.jpg" }.toSet(), s("Pictures/Trip").list()!!.toSet())
    }

    @Test fun `cancel mid-copy removes the part and keeps the source`() {
        val a = write(i("Download/a.bin"), size = 3_000_000)
        var chunks = 0
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(a.path, s("Download").path)))
        val out = engine.run(pre, cancelled = { ++chunks > 2 })
        assertEquals(OpState.CANCELED, out.state)
        assertTrue(a.exists())
        assertTrue(leftoverParts().isEmpty())
    }

    @Test fun `a failing rename is reported and the rest goes on`() {
        val a = write(i("Download/a.txt"))
        val b = write(i("Download/b.txt"))
        hooks = Hooks { p, path -> if (p == Point.BEFORE_RENAME && path == a.path) throw java.io.IOException("boom") }
        val out = move(Entry(a.path, i("Documents").path), Entry(b.path, i("Documents").path))
        assertEquals(OpState.FAILED, out.state)
        assertTrue(a.exists())
        assertTrue(i("Documents/b.txt").exists())
    }

    // ------------------------------------------------------------ undo, trash

    @Test fun `undo puts a cross-volume folder move back`() {
        write(i("Pictures/Trip/one.jpg"))
        write(i("Pictures/Trip/day2/two.jpg"), seed = 2)
        val out = move(Entry(i("Pictures/Trip").path, s("Pictures").path))
        val undo = engine.undo(journal.op(out.opId)!!)
        assertEquals(OpState.DONE, undo.state)
        assertTrue(i("Pictures/Trip/one.jpg").exists())
        assertTrue(i("Pictures/Trip/day2/two.jpg").exists())
        assertFalse(s("Pictures/Trip").exists())
        assertEquals(OpState.ROLLED_BACK, journal.op(out.opId)!!.state)
    }

    @Test fun `undo of a copy trashes the copies`() {
        val a = write(i("Download/a.bin"))
        val out = copy(Entry(a.path, s("Download").path))
        engine.undo(journal.op(out.opId)!!)
        assertTrue(a.exists())
        assertFalse(s("Download/a.bin").exists())
        assertEquals(1, index.all().size)
    }

    @Test fun `trash, restore and undo`() {
        val a = write(i("Download/a.txt"))
        val out = engine.trash(listOf(a.path))
        assertEquals(1, out.done)
        assertFalse(a.exists())
        val rec = index.all().single()
        assertTrue(File(rec.trashPath).exists())
        assertTrue(File(internal.root, ".Trash-explore/.nomedia").exists())
        engine.undo(journal.op(out.opId)!!)
        assertTrue(a.exists())
        assertTrue(index.all().isEmpty())
    }

    @Test fun `restoring onto a taken name keeps both`() {
        val a = write(i("Download/a.txt"), seed = 1)
        engine.trash(listOf(a.path))
        write(i("Download/a.txt"), seed = 2)
        engine.restore(listOf(index.all().single().id))
        assertTrue(i("Download/a.txt").exists())
        assertTrue(i("Download/a (1).txt").exists())
    }

    @Test fun `protected folders can't be trashed`() {
        i("Download").mkdirs()
        val out = engine.trash(listOf(i("Download").path))
        assertEquals(0, out.done)
        assertTrue(i("Download").exists())
    }

    @Test fun `trash is purged after 30 days`() {
        write(i("Download/a.txt"))
        engine.trash(listOf(i("Download/a.txt").path))
        val trash = Trash(env)
        assertEquals(0, trash.purge(now + 29 * Trash.DAY_MS))
        assertEquals(1, trash.purge(now + 30 * Trash.DAY_MS))
        assertTrue(index.all().isEmpty())
        assertEquals(listOf(".nomedia"), i(".Trash-explore").list()!!.toList())
    }

    @Test fun `safe delete refuses anything outside the trash`() {
        val a = write(i("Download/a.txt"))
        try {
            SafeDelete.insideTrash(i("Download"), env)
            fail()
        } catch (_: IllegalArgumentException) {}
        assertTrue(a.exists())
    }

    // ------------------------------------------------------------ rename, new folder

    @Test fun `rename, including a case-only change`() {
        val a = write(i("Download/a.txt"))
        assertEquals(OpState.DONE, engine.rename(a.path, "b.txt").state)
        assertTrue(i("Download/b.txt").exists())
        assertEquals(OpState.DONE, engine.rename(i("Download/b.txt").path, "B.txt").state)
        assertEquals(listOf("B.txt"), i("Download").list()!!.toList())
    }

    @Test fun `rename refuses taken and invalid names`() {
        val a = write(i("Download/a.txt"))
        write(i("Download/b.txt"))
        assertEquals(OpState.FAILED, engine.rename(a.path, "B.TXT").state)
        assertEquals(OpState.FAILED, engine.rename(a.path, "a:b.txt").state)
        assertTrue(a.exists())
    }

    @Test fun `new folder and its undo`() {
        i("Documents").mkdirs()
        val out = engine.newFolder(i("Documents").path, "Taxes")
        assertTrue(i("Documents/Taxes").isDirectory)
        assertEquals(OpState.FAILED, engine.newFolder(i("Documents").path, "taxes").state)
        engine.undo(journal.op(out.opId)!!)
        assertFalse(i("Documents/Taxes").exists())
        assertNotNull(journal.op(out.opId))
    }

    @Test fun `new file, its undo deletes it while empty and trashes it once written`() {
        i("Documents").mkdirs()
        val out = engine.newFile(i("Documents").path, "todo.md")
        assertTrue(i("Documents/todo.md").isFile)
        assertEquals(OpState.FAILED, engine.newFile(i("Documents").path, "TODO.md").state)
        engine.undo(journal.op(out.opId)!!)
        assertFalse(i("Documents/todo.md").exists())
        assertTrue(index.all().isEmpty())

        val again = engine.newFile(i("Documents").path, "todo.md")
        i("Documents/todo.md").writeText("milk")
        engine.undo(journal.op(again.opId)!!)
        assertFalse(i("Documents/todo.md").exists())
        assertEquals(1, index.all().size)
    }

    @Test fun `files being written are skipped`() {
        write(i("Download/movie.mp4.crdownload"))
        val pre = engine.preflight(Mode.MOVE, listOf(Entry(i("Download/movie.mp4.crdownload").path, s("Download").path)))
        assertEquals(1, pre.skips.size)
    }

    // ------------------------------------------------------------ zip

    @Test fun `zip then unzip round trip, undo trashes the zip`() {
        write(i("Documents/Trip/a.txt"), seed = 1)
        write(i("Documents/Trip/sub/b.txt"), seed = 2)
        val zipped = engine.zip(listOf(i("Documents/Trip").path), i("Documents").path, "Trip.zip")
        assertEquals(OpState.DONE, zipped.state)
        assertTrue(i("Documents/Trip.zip").isFile)
        assertTrue(leftoverParts().isEmpty())
        val out = engine.unzip(i("Documents/Trip.zip").path)
        assertEquals(OpState.DONE, out.state)
        assertArrayEquals(i("Documents/Trip/sub/b.txt").readBytes(), i("Documents/Trip (1)/Trip/sub/b.txt").readBytes())
        engine.undo(journal.op(zipped.opId)!!)
        assertFalse(i("Documents/Trip.zip").exists())
    }

    @Test fun `unzip skips entries that escape the folder`() {
        val z = i("Download/evil.zip").apply { parentFile.mkdirs() }
        java.util.zip.ZipOutputStream(z.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("../../escaped.txt")); zos.write(1); zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("fine.txt")); zos.write(2); zos.closeEntry()
        }
        val out = engine.unzip(z.path)
        assertEquals(1, out.skipped.size)
        assertTrue(i("Download/evil/fine.txt").exists())
        assertFalse(File(base, "escaped.txt").exists())
        assertFalse(i("escaped.txt").exists())
    }

    @Test fun `cancel exception type is not an IOException`() {
        assertFalse(java.io.IOException::class.java.isAssignableFrom(Canceled::class.java))
    }

    @Test fun `saving keeps the old version in the trash, and undo brings it back`() {
        val f = write(i("Documents/notes.txt"), 100)
        val old = f.readBytes()
        val out = engine.save(f.path, "new".toByteArray())
        assertEquals(OpState.DONE, out.state)
        assertEquals("new", f.readText())
        assertEquals(now, f.lastModified())
        assertArrayEquals(old, File(index.all().single().trashPath).readBytes())
        assertEquals(listOf("notes.txt"), f.parentFile.list()!!.toList())
        engine.undo(journal.op(out.opId)!!)
        assertArrayEquals(old, f.readBytes())
        assertEquals(1_600_000_000_000L, f.lastModified())
        assertEquals(listOf("notes.txt"), f.parentFile.list()!!.toList())
    }

    @Test fun `a save killed midway leaves the old file whole`() {
        val f = write(i("Documents/notes.txt"), 100)
        val old = f.readBytes()
        hooks = Hooks { p, _ -> if (p == Point.BEFORE_RENAME_PART) throw SimulatedCrash() }
        try { engine.save(f.path, "new".toByteArray()); fail() } catch (_: SimulatedCrash) {}
        hooks = Hooks.None
        journal.unfinished().forEach { engine.recover(it) }
        assertArrayEquals(old, f.readBytes())
        assertEquals(listOf("notes.txt"), f.parentFile.list()!!.toList())
        assertTrue(journal.unfinished().isEmpty())
    }

    @Test fun `a save that can't happen changes nothing`() {
        val f = write(i("Documents/notes.txt"), 100)
        val old = f.readBytes()
        free = 1000
        assertEquals(OpState.FAILED, engine.save(f.path, "new".toByteArray()).state)
        assertArrayEquals(old, f.readBytes())
        assertTrue(index.all().isEmpty())
    }
}
