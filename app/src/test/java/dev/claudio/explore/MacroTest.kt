package dev.claudio.explore

import dev.claudio.explore.domain.ProtectionMode
import dev.claudio.explore.domain.Volume
import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.macro.Answers
import dev.claudio.explore.macro.GAction
import dev.claudio.explore.macro.GFilters
import dev.claudio.explore.macro.GMacro
import dev.claudio.explore.macro.GPhase
import dev.claudio.explore.macro.GSort
import dev.claudio.explore.macro.GVerb
import dev.claudio.explore.macro.Glob
import dev.claudio.explore.macro.Graph
import dev.claudio.explore.macro.MPath
import dev.claudio.explore.macro.Side
import dev.claudio.explore.macro.MacroEnv
import dev.claudio.explore.macro.MacroRunner
import dev.claudio.explore.macro.MemoryRunLog
import dev.claudio.explore.macro.Parser
import dev.claudio.explore.macro.Pattern
import dev.claudio.explore.macro.Plan
import dev.claudio.explore.macro.PlanStep
import dev.claudio.explore.macro.Planner
import dev.claudio.explore.macro.RunState
import dev.claudio.explore.macro.ScriptError
import dev.claudio.explore.macro.WatchedJournal
import dev.claudio.explore.ops.Choice
import dev.claudio.explore.ops.Engine
import dev.claudio.explore.ops.Env
import dev.claudio.explore.ops.Hooks
import dev.claudio.explore.ops.MemoryJournal
import dev.claudio.explore.ops.MemoryTrashIndex
import dev.claudio.explore.ops.Point
import dev.claudio.explore.ops.Volumes
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class MacroTest {
    private lateinit var base: File
    private lateinit var internal: Volume
    private lateinit var sd: Volume
    private lateinit var journal: WatchedJournal
    private lateinit var engine: Engine
    private lateinit var env: MacroEnv
    private lateinit var log: MemoryRunLog
    private var protection = ProtectionMode.BLOCK
    private var hooks: Hooks = Hooks.None
    private var charging = false
    private val now = 1_700_000_000_000L
    private val zone: ZoneId = ZoneOffset.UTC

    @Before fun setUp() {
        base = Files.createTempDirectory("macro").toFile()
        internal = Volume("internal", VolumeKind.INTERNAL, File(base, "internal").apply { mkdirs() }.path, "internal", "f2fs")
        sd = Volume("sd1", VolumeKind.SD, File(base, "sd").apply { mkdirs() }.path, "SD", "exfat")
        journal = WatchedJournal(MemoryJournal())
        val volumes = Volumes(listOf(internal, sd))
        engine = Engine(
            Env(
                volumes = volumes,
                journal = journal,
                trashIndex = MemoryTrashIndex(),
                freeBytes = { Long.MAX_VALUE / 4 },
                protection = { protection },
                hooks = { p, path -> hooks.at(p, path) },
                clock = { now },
                busyWindowMs = 0,
            ),
        )
        env = MacroEnv(
            volumes = volumes,
            protection = { protection },
            freeBytes = { Long.MAX_VALUE / 4 },
            taken = { p -> if (p.endsWith(".jpg")) TAKEN else null },
            charging = { charging },
            clock = { now },
            zone = zone,
        )
        log = MemoryRunLog()
    }

    @After fun tearDown() { base.deleteRecursively() }

    private fun i(rel: String) = File(internal.root, rel)
    private fun s(rel: String) = File(sd.root, rel)

    private fun write(f: File, size: Int = 1000, modified: Long = now - 10 * DAY): File {
        f.parentFile.mkdirs()
        f.writeBytes(ByteArray(size) { (it % 251).toByte() })
        f.setLastModified(modified)
        return f
    }

    private fun plan(src: String, answers: Answers = Answers()): Plan = Planner(env, answers).planAll(Parser.parse(src))

    private fun run(src: String, answers: Answers = Answers(), ask: suspend (Plan) -> Answers? = { p -> Answers(confirmed = p.warnings.map { it.path }.toSet()) }, cancelAt: Int = -1) = runBlocking {
        var steps = 0
        MacroRunner(engine, journal, env, log).run(1, "test", Parser.parse(src), answers, ask, { _, p -> if (p == null) steps++ }, { cancelAt in 0..steps && steps >= cancelAt })
    }

    /** Every file under [root], relative, with its size: a snapshot to compare after put back. */
    private fun tree(root: File): Map<String, Long> =
        root.walk().filter { it.isFile && !it.path.contains(".Trash-explore") }.associate { it.relativeTo(root).path to it.length() }

    // ------------------------------------------------------------ language

    @Test fun parsesEveryStatement() {
        val s = Parser.parse(
            """
            # tidy WhatsApp
            phase "clear"
            trash "internal:WhatsApp/Media/Documents/*" where older 30d
            move "internal:WhatsApp/Media/Pictures/*" where type image and size > 100KB to "sd:WhatsApp/Pictures"
            phase rename
            rename ${'$'}prev as "{taken:DD-MM-YYYY_HH-mm-ss}_{n:3}"
            let big = "both:Download/**/*" where files and largest 3
            for f in ${'$'}big do
              if count "sd:Archive/*" > 100 and not charging then
                stop "archive full"
              elif exists "sd:Archive/x" then
                mkdir "sd:Archive/new"
              else
                copy ${'$'}f to "sd:Archive"
              fi
            done
            while count "internal:Inbox/*" > 5
              move "internal:Inbox/*" where oldest 1 to "internal:Old"
            done
            """.trimIndent(),
        )
        assertEquals(listOf("clear", "rename"), s.phases.map { it.name })
        assertEquals(2, s.phases[0].body.size)
        assertEquals(4, s.phases[1].body.size)
    }

    @Test fun refusesWhatItCannotDo() {
        fun err(src: String): ScriptError = try { Parser.parse(src); fail("parsed: $src"); throw AssertionError() } catch (e: ScriptError) { e }
        assertTrue(err("delete \"internal:a\"").message!!.contains("trash"))
        assertTrue(err("rm \"internal:a\"").message!!.contains("trash"))
        assertTrue(err("move \"internal:a/*\" to \"internal:../x\"").message!!.contains(".."))
        assertTrue(err("move \"internal:a/*\" to \"both:x\"").message!!.contains("one drive"))
        assertTrue(err("move \"/storage/a\" to \"sd:x\"").message!!.contains("internal:"))
        assertTrue(err("copy \"internal:a\" to \"sd:x/*\"").message!!.contains("folder"))
        assertTrue(err("rename \"internal:a\" as \"x/y\"").message!!.contains("/"))
        assertTrue(err("rename \"internal:a\" as \"{bogus}\"").message!!.contains("unknown token"))
        assertTrue(err("bash -c \"rm -rf\"").message!!.contains("unknown command"))
        assertTrue(err("for f in \"internal:a/*\"\n trash \$f\n").message!!.contains("done"))
        assertEquals(2, err("move \"internal:a\" to \"sd:b\"\ncopy \"internal:a\"").line)
        assertNull(Parser.check("move \"internal:a\" -> \"sd:b\""))
    }

    @Test fun patternsAndGlobs() {
        val f = Pattern.Facts("IMG_1.JPG", "Camera", 0, { 1_700_000_000_000L }, 0, 7, ZoneOffset.UTC)
        assertEquals("14-11-2023_22-13-20_007.JPG", Pattern.renamed("{taken:DD-MM-YYYY_HH-mm-ss}_{n:3}", f))
        assertEquals("2023-11-14 22:13", Pattern.date(1_700_000_000_000L, "YYYY-MM-DD HH:mm", ZoneOffset.UTC))
        assertEquals("IMG_1 (Camera).JPG", Pattern.renamed("{name} ({parent})", f))
        assertEquals("image/jpg", Pattern.expand("{type}/{ext}", f))
        assertTrue(Glob.matches("img_*.jp?g", "IMG_001.JPEG"))
        assertFalse(Glob.matches("*.jpg", "a.jpeg"))
        assertTrue(Glob.matches("*a*b*", "xxaYYb"))
    }

    // ------------------------------------------------------------ planner

    @Test fun planningTouchesNothing() {
        write(i("In/a.jpg")); write(i("In/b.png")); write(i("In/c.txt"))
        val before = tree(base)
        val p = plan("move \"internal:In/*\" where type image to \"sd:Pics\"\ntrash \"internal:In/*\"")
        assertEquals(before, tree(base))
        assertEquals(3, p.steps) // mkdir Pics, move 2, trash 1
        val move = p.phases[0].steps.filterIsInstance<PlanStep.Transfer>().single()
        assertEquals(2, move.entries.size)
        val trash = p.phases[0].steps.filterIsInstance<PlanStep.Trash>().single()
        assertEquals(listOf(i("In/c.txt").path), trash.paths) // the moved ones are already gone
    }

    @Test fun clashesWithinAMacroAreAskedUpFront() {
        write(i("A/x.jpg")); write(i("B/x.jpg")); write(s("Out/y.jpg"))
        write(i("A/y.jpg"))
        val p = plan("copy \"internal:A/*\" to \"sd:Out\"\ncopy \"internal:B/*\" to \"sd:Out\"")
        // y.jpg clashes with the card's file; B's x.jpg with the x.jpg the first line copies.
        assertEquals(2, p.clashes.size)
        assertTrue(p.clashes.any { it.clash.src == i("B/x.jpg").path && it.clash.dst == s("Out/x.jpg").path })
    }

    @Test fun phasesSeeEarlierPhases() {
        write(i("In/a.jpg"), modified = now - 2 * DAY); write(i("In/b.jpg"), modified = now - DAY)
        val p = plan("move \"internal:In/*\" to \"sd:Pics\"\nphase\nrename \$prev as \"photo_{n:2}\"")
        val renames = p.phases[1].steps.filterIsInstance<PlanStep.Rename>()
        assertEquals(listOf(s("Pics/a.jpg").path to "photo_01.jpg", s("Pics/b.jpg").path to "photo_02.jpg"), renames.map { it.path to it.newName })
    }

    @Test fun whileLoopsSeeTheirOwnEffectsAndAreCapped() {
        repeat(8) { write(i("Inbox/f$it.txt"), modified = now - (10 - it) * DAY) }
        val p = plan("while count \"internal:Inbox/*\" > 5 do\n move \"internal:Inbox/*\" where oldest 1 to \"internal:Old\"\ndone")
        val moved = p.phases[0].steps.filterIsInstance<PlanStep.Transfer>().flatMap { it.entries }.map { File(it.src).name }
        assertEquals(listOf("f0.txt", "f1.txt", "f2.txt"), moved)
        try {
            plan("while exists \"internal:Inbox/*\"\n mkdir \"internal:x\"\ndone")
            fail("endless loop not stopped")
        } catch (e: ScriptError) {
            assertTrue(e.message!!.contains("1000"))
        }
    }

    @Test fun conditionsAndStop() {
        write(i("In/a.txt"))
        charging = false
        val p = plan("if charging then\n copy \"internal:In/*\" to \"sd:B\"\nelse\n stop \"not charging\"\nfi\nmkdir \"sd:never\"")
        assertEquals("not charging", p.stopped)
        assertEquals(0, p.steps)
    }

    @Test fun protectedItemsAreBlockedOrAsked() {
        write(i("Android/data/app/x.db")); write(i("DCIM/a.jpg"))
        protection = ProtectionMode.BLOCK
        var p = plan("trash \"internal:Android/data/*\"\ntrash \"internal:DCIM\"")
        assertEquals(2, p.blocked.size)
        assertEquals(0, p.steps)
        protection = ProtectionMode.WARN
        p = plan("trash \"internal:DCIM\"")
        assertEquals(1, p.warnings.size)
    }

    // ------------------------------------------------------------ runner

    @Test fun runsThroughTheEngine() {
        write(i("WA/Docs/old.pdf"), modified = now - 60 * DAY); write(i("WA/Docs/new.pdf"), modified = now - DAY)
        write(i("WA/Pics/a.jpg")); write(i("WA/Pics/b.jpg"))
        val r = run(
            """
            trash "internal:WA/Docs/*" where older 30d
            move "internal:WA/Pics/*" to "sd:WA/Pictures"
            phase
            rename ${'$'}prev as "{taken:YYYY}_{n:2}"
            """.trimIndent(),
        )
        assertEquals(r.message, RunState.DONE, r.state)
        assertFalse(i("WA/Docs/old.pdf").exists())
        assertTrue(i("WA/Docs/new.pdf").exists())
        assertEquals(setOf("2023_01.jpg", "2023_02.jpg"), s("WA/Pictures").list()!!.toSet())
        assertEquals(1, File(internal.root, ".Trash-explore").walk().count { it.isFile && it.name.endsWith("old.pdf") })
    }

    @Test fun cancelPutsEverythingBack() {
        repeat(5) { write(i("A/f$it.txt"), size = 2000 + it) }
        write(s("B/keep.txt"))
        val before = tree(base)
        val r = run(
            """
            copy "internal:A/*" to "sd:B"
            move "internal:A/*" where name "f1*" to "sd:C"
            rename "internal:A/*" as "renamed_{n}"
            trash "sd:B/keep.txt"
            mkdir "sd:D"
            """.trimIndent(),
            cancelAt = 5,
        )
        assertEquals(RunState.ROLLED_BACK, r.state)
        assertEquals(before, tree(base))
        assertFalse(s("D").exists())
        assertFalse(s("C").exists())
    }

    @Test fun putBackDeletesTheMacrosCopiesInsteadOfTrashingThem() {
        repeat(4) { write(i("A/f$it.txt"), size = 3000 + it) }
        write(i("Gone/g.txt"))
        val before = tree(base)
        val r = run("copy \"internal:A/*\" to \"sd:B\"\nmkdir \"sd:D\"", cancelAt = 2)
        assertEquals(RunState.ROLLED_BACK, r.state)
        assertEquals(before, tree(base))
        // Nothing of the copies lands in the SD card's trash: they were only duplicates.
        assertEquals(0, File(sd.root, ".Trash-explore").walk().count { it.isFile && it.name.contains("f") && it.name.endsWith(".txt") })
        assertFalse(s("B").exists())
    }

    @Test fun exceptLeavesItemsAndFoldersOut() {
        write(i("P/a.txt")); write(i("P/notes.txt")); write(i("P/Keep/k.txt"))
        write(i("P/Code/main.kt")); write(i("P/Code/secret.txt"))
        val src = "move \"internal:P/*\" except \"internal:P/notes.txt\", \"internal:P/Keep\", \"internal:P/Code/secret.txt\" to \"sd:P\""
        val p = plan(src)
        assertTrue(p.clashes.isEmpty())
        assertEquals(RunState.DONE, run(src).state)
        assertTrue(s("P/a.txt").isFile)
        assertTrue(s("P/Code/main.kt").isFile)
        assertFalse(s("P/Code/secret.txt").exists())
        assertFalse(s("P/notes.txt").exists())
        assertFalse(s("P/Keep").exists())
        assertTrue(i("P/notes.txt").isFile)
        assertTrue(i("P/Keep/k.txt").isFile)
        assertTrue(i("P/Code/secret.txt").isFile)
        assertFalse(i("P/a.txt").exists())
        assertFalse(i("P/Code/main.kt").exists())
    }

    @Test fun exceptWorksWithTrashFlatCopiesAndConditions() {
        write(i("T/x.txt")); write(i("T/D/keep.txt")); write(i("T/D/other.txt"))
        assertEquals(RunState.DONE, run("trash \"internal:T/*\" except \"internal:T/D/keep.txt\"").state)
        assertTrue(i("T/D/keep.txt").isFile)
        assertFalse(i("T/D/other.txt").exists())
        assertFalse(i("T/x.txt").exists())

        write(i("Q/a.txt")); write(i("Q/Sub/b.txt")); write(i("Q/Skip/c.txt"))
        val flat = plan("copy \"internal:Q/**/*\" where files except \"internal:Q/Skip\" to \"sd:Flat\"")
        val copied = flat.phases.single().steps.filterIsInstance<PlanStep.Transfer>().single().entries.map { it.src.substringAfterLast('/') }.toSet()
        assertEquals(setOf("a.txt", "b.txt"), copied)
        val counted = plan("if count \"internal:Q/*\" except \"internal:Q/Skip\" = 2 then\nmkdir \"sd:Two\"\nfi")
        assertEquals(1, counted.steps)
        // A missing path leaves nothing out, and isn't an error.
        assertEquals(1, plan("trash \"internal:Q/a.txt\" except \"internal:Q/nothing\"").steps)
    }

    @Test fun anAnswerOfNoStopsAndPutsBack() {
        write(i("A/x.txt")); write(s("B/x.txt")); write(i("A/y.txt"))
        val before = tree(base)
        // The first phase runs, the second one's clash is refused: all of it goes back.
        val r = run("copy \"internal:A/y.txt\" to \"sd:B\"\nphase\ncopy \"internal:A/x.txt\" to \"sd:B\"", ask = { null })
        assertEquals(RunState.ROLLED_BACK, r.state)
        assertEquals(before, tree(base))
    }

    @Test fun clashAnswersAreUsed() {
        write(i("A/x.txt"), size = 10); write(s("B/x.txt"), size = 20)
        val key = "${i("A/x.txt").path}>${s("B/x.txt").path}"
        val asked = ArrayList<Plan>()
        val r = run("copy \"internal:A/*\" to \"sd:B\"", answers = Answers(mapOf(key to Choice.REPLACE)), ask = { asked += it; Answers() })
        assertEquals(RunState.DONE, r.state)
        assertTrue(asked.isEmpty())
        assertEquals(10, s("B/x.txt").length())
        assertEquals(listOf("x.txt"), s("B").list()!!.toList())
    }

    @Test fun unexpectedClashIsAskedDuringTheRun() {
        write(i("A/x.txt"), size = 10)
        val asked = ArrayList<Plan>()
        // Something else puts x.txt on the card after the review: the run asks again.
        write(s("B/x.txt"), size = 20)
        val r = run("copy \"internal:A/*\" to \"sd:B\"", ask = { asked += it; Answers(it.clashes.associate { c -> c.key to Choice.KEEP_BOTH }) })
        assertEquals(RunState.DONE, r.state)
        assertEquals(1, asked.size)
        assertEquals(setOf("x.txt", "x (1).txt"), s("B").list()!!.toSet())
    }

    @Test fun protectedMovesNeedTheirOwnYes() {
        protection = ProtectionMode.WARN
        write(i("DCIM/Camera/a.jpg"))
        var asked = 0
        val r = run("move \"internal:DCIM\" to \"sd:Backup\"", ask = { p -> asked++; if (p.warnings.isEmpty()) Answers() else null })
        assertEquals(1, asked)
        assertEquals(RunState.ROLLED_BACK, r.state)
        assertTrue(i("DCIM/Camera/a.jpg").exists())
    }

    @Test fun killedRunCanBePutBack() {
        repeat(4) { write(i("A/f$it.txt")) }
        val before = tree(base)
        hooks = Hooks { p, path -> if (p == Point.BEFORE_DELETE_SOURCE && path.endsWith("f2.txt")) throw SimulatedCrash() }
        try {
            run("mkdir \"sd:New\"\nmove \"internal:A/*\" to \"sd:New\"")
            fail("no crash")
        } catch (_: SimulatedCrash) {
        }
        hooks = Hooks.None
        // Next launch: the engine recovers its op, then the macro run is put back as a whole.
        journal.unfinished().forEach { engine.recover(it) }
        val unfinished = log.unfinished().single()
        MacroRunner(engine, journal, env, log).rollback(unfinished.id)
        assertEquals(before, tree(base))
        assertFalse(s("New").exists())
        assertEquals(RunState.ROLLED_BACK, log.get(unfinished.id)!!.state)
    }

    @Test fun destinationTokensSortIntoFolders() {
        write(i("In/a.jpg")); write(i("In/b.mp4")); write(i("In/c.pdf"))
        val r = run("move \"internal:In/*\" to \"sd:Sorted/{type}/{taken:YYYY}\"")
        assertEquals(RunState.DONE, r.state)
        assertTrue(s("Sorted/image/2023/a.jpg").exists())
        assertNotNull(s("Sorted/video").list()?.singleOrNull())
        assertTrue(s("Sorted/doc").isDirectory)
    }

    @Test fun graphRoundTrips() {
        val m = GMacro(
            listOf(
                GPhase("clean", listOf(
                    GAction(GVerb.MOVE, MPath(Side.INTERNAL, listOf("WhatsApp", "Media")), deep = true,
                        filters = GFilters(types = setOf("image", "video"), olderDays = 30, biggerMb = 0.5, nameHas = "IMG"),
                        to = MPath(Side.SD, listOf("WA")), sort = GSort.MONTH),
                    GAction(GVerb.TRASH, MPath(Side.BOTH, listOf("Download")), filters = GFilters(exts = listOf("apk"), filesOnly = true)),
                    GAction(GVerb.MKDIR, to = MPath(Side.SD, listOf("Backup", "2026"))),
                    GAction(GVerb.COPY, MPath(Side.SD, emptyList()), to = MPath(Side.INTERNAL, emptyList())),
                    GAction(GVerb.MOVE, MPath(Side.INTERNAL, listOf("Projects")), to = MPath(Side.SD, listOf("Projects")),
                        except = listOf(MPath(Side.INTERNAL, listOf("Projects", "notes \"draft\".txt")), MPath(Side.BOTH, listOf("Projects", "Keep")))),
                )),
                GPhase("rename", listOf(GAction(GVerb.RENAME, fromPrev = true, pattern = "{taken:DD-MM-YYYY}_{n:3}"))),
            ),
        )
        val text = Graph.toScript(m)
        assertEquals(m, Graph.fromScript(text))
        assertNull(Graph.fromScript("for f in \"sd:a/*\"\n trash \$f\ndone"))
        assertNull(Graph.fromScript("move \"sd:a/*.jpg\" to \"sd:b\""))
        // One unnamed phase writes no phase line.
        assertFalse(Graph.toScript(GMacro(listOf(GPhase("", m.phases[0].actions)))).contains("phase"))
    }

    @Test fun everyExampleInTheManualParses() {
        val md = File("src/main/assets/macros.md").readText()
        val blocks = Regex("```\\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(md).map { it.groupValues[1] }.toList()
        assertTrue(blocks.size > 10)
        var parsed = 0
        for (b in blocks) {
            if (b.contains('<')) continue // syntax outlines like "copy <files> to <folder>"
            try { Parser.parse(b) } catch (e: ScriptError) { fail("manual example fails: $e\n$b") }
            parsed++
        }
        assertTrue(parsed > 8)
    }

    companion object {
        const val DAY = 86_400_000L
        const val TAKEN = 1_700_000_000_000L
    }
}
