package dev.claudio.explore

import dev.claudio.explore.domain.Volume
import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.ops.Engine
import dev.claudio.explore.ops.Env
import dev.claudio.explore.ops.MemoryJournal
import dev.claudio.explore.ops.MemoryTrashIndex
import dev.claudio.explore.ops.OpState
import dev.claudio.explore.ops.Volumes
import dev.claudio.explore.vault.Vault
import dev.claudio.explore.vault.VaultStore
import dev.claudio.explore.vault.WrongPassword
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VaultTest {
    private lateinit var base: File
    private lateinit var dir: File

    @Before fun setUp() {
        base = Files.createTempDirectory("vault").toFile()
        dir = File(base, ".vault")
    }

    @After fun tearDown() { base.deleteRecursively() }

    private fun store() = VaultStore(dir, iterations = 1_000)

    private fun file(name: String, size: Int, seed: Int = 1) =
        File(base, name).apply { writeBytes(Random(seed).nextBytes(size)) }

    @Test fun `add, list, export round trip across segment boundaries`() {
        val v = store().apply { create("secret".toCharArray()) }
        val src = file("photo.jpg", 3 * (1 shl 20) + 123)
        val e = v.add(src, "Trip/photo.jpg", "/storage/emulated/0/DCIM")
        assertEquals(listOf("Trip/photo.jpg"), v.list().map { it.name })
        val out = v.export(e, File(base, "out"))
        assertEquals("photo.jpg", out.name)
        assertArrayEquals(src.readBytes(), out.readBytes())
        assertEquals(src.lastModified() / 1000, out.lastModified() / 1000)
    }

    @Test fun `names and content never appear in clear`() {
        val v = store().apply { create("pw".toCharArray()) }
        val src = File(base, "diary.txt").apply { writeText("a very private sentence ".repeat(50)) }
        v.add(src, "diary.txt", base.path)
        dir.listFiles()!!.forEach { f ->
            assertFalse(f.name.contains("diary"))
            val text = String(f.readBytes(), Charsets.ISO_8859_1)
            assertFalse(text.contains("diary") || text.contains("private"))
        }
    }

    @Test fun `wrong password is refused, right one opens after lock`() {
        store().apply { create("right".toCharArray()); add(file("a.bin", 10), "a.bin", "") ; lock() }
        val v = store()
        try { v.unlock("wrong".toCharArray()); error("opened") } catch (_: WrongPassword) {}
        assertFalse(v.unlocked)
        v.unlock("right".toCharArray())
        assertEquals(1, v.list().size)
    }

    @Test fun `change password keeps the files`() {
        val v = store().apply { create("one".toCharArray()) }
        val src = file("b.bin", 5000)
        val e = v.add(src, "b.bin", "")
        v.changePassword("one".toCharArray(), "two".toCharArray())
        v.lock()
        val w = store()
        try { w.unlock("one".toCharArray()); error("old password still works") } catch (_: WrongPassword) {}
        w.unlock("two".toCharArray())
        assertArrayEquals(src.readBytes(), w.export(w.entry(e.id)!!, File(base, "o")).readBytes())
    }

    @Test fun `random access reads the right bytes`() {
        val v = store().apply { create("pw".toCharArray()) }
        val src = file("v.mp4", 2 * (1 shl 20) + 77, seed = 9)
        val e = v.add(src, "v.mp4", "")
        val bytes = src.readBytes()
        v.channel(e).use { ch ->
            assertEquals(bytes.size.toLong(), ch.size())
            val at = (1 shl 20) - 10
            ch.position(at.toLong())
            val buf = ByteBuffer.allocate(40)
            while (buf.hasRemaining() && ch.read(buf) > 0) {}
            assertArrayEquals(bytes.copyOfRange(at, at + 40), buf.array())
        }
    }

    @Test fun `export never overwrites, keeps both`() {
        val v = store().apply { create("pw".toCharArray()) }
        val e = v.add(file("n.txt", 20), "n.txt", "")
        val out = File(base, "x").apply { mkdirs() }
        File(out, "n.txt").writeText("mine")
        val got = v.export(e, out)
        assertEquals("n (1).txt", got.name)
        assertEquals("mine", File(out, "n.txt").readText())
    }

    @Test fun `cancelled add leaves nothing behind`() {
        val v = store().apply { create("pw".toCharArray()) }
        try {
            v.add(file("big.bin", 3 shl 20), "big.bin", "") { true }
            error("not cancelled")
        } catch (_: dev.claudio.explore.ops.Canceled) {}
        assertTrue(v.list().isEmpty())
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".part") || it.name.endsWith(".blob") })
    }

    // ------------------------------------------------------------ moving in and out

    private fun vaultOps(store: VaultStore): Vault {
        val internal = Volume("internal", VolumeKind.INTERNAL, File(base, "internal").apply { mkdirs() }.path, "internal", "f2fs")
        val sd = Volume("sd1", VolumeKind.SD, File(base, "sd").apply { mkdirs() }.path, "SD", "exfat")
        val env = Env(Volumes(listOf(internal, sd)), MemoryJournal(), MemoryTrashIndex(), freeBytes = { Long.MAX_VALUE }, busyWindowMs = 0)
        return Vault(store, Engine(env), env)
    }

    @Test fun `a folder goes in whole and comes back where it was`() {
        val store = VaultStore(File(base, "internal/.vault"), iterations = 1_000).apply { create("pw".toCharArray()) }
        val ops = vaultOps(store)
        val trip = File(base, "sd/DCIM/Trip").apply { mkdirs() }
        val a = File(trip, "a.jpg").apply { writeBytes(Random(3).nextBytes(5000)) }
        val b = File(trip, "day 2/b.jpg").apply { parentFile.mkdirs(); writeBytes(Random(4).nextBytes(7000)) }
        val aBytes = a.readBytes(); val bBytes = b.readBytes()
        val out = ops.add(listOf(trip.path), false)
        assertEquals(OpState.DONE, out.state)
        assertEquals(2, out.done)
        assertFalse(trip.exists())
        assertTrue(File(base, "sd/DCIM").isDirectory)
        assertEquals(listOf("Trip/a.jpg", "Trip/day 2/b.jpg"), store.list().map { it.name })
        val back = ops.takeOut(store.list().map { it.id })
        assertEquals(OpState.DONE, back.state)
        assertArrayEquals(aBytes, a.readBytes())
        assertArrayEquals(bBytes, b.readBytes())
        assertTrue(store.list().isEmpty())
    }

    @Test fun `protected folders stay out of the vault`() {
        val store = VaultStore(File(base, "internal/.vault"), iterations = 1_000).apply { create("pw".toCharArray()) }
        val ops = vaultOps(store)
        val dl = File(base, "internal/Download").apply { mkdirs() }
        File(dl, "x.pdf").writeText("x")
        val out = ops.add(listOf(dl.path), false)
        assertEquals(0, out.done)
        assertEquals(1, out.skipped.size)
        assertTrue(File(dl, "x.pdf").exists())
        // Its contents are free.
        assertEquals(1, ops.add(listOf(File(dl, "x.pdf").path), false).done)
    }

    @Test fun `cleanup drops orphans left by a crash`() {
        val v = store().apply { create("pw".toCharArray()) }
        val keep = v.add(file("k.bin", 100), "k.bin", "")
        File(dir, "abc.blob").writeText("orphan")
        File(dir, "def.meta").writeText("orphan")
        File(dir, "ghi.blob.part").writeText("half")
        v.cleanup()
        assertEquals(setOf(".nomedia", "vault.key", "${keep.id}.blob", "${keep.id}.meta"), dir.list()!!.toSet())
    }
}
