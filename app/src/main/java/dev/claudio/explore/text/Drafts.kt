package dev.claudio.explore.text

import java.io.File

/**
 * Unsaved writing, put aside when the app leaves the screen in case Android closes it. One
 * file per edited path, in the app's own storage, gone once saved or discarded (or after 30 days).
 */
class Drafts(private val dir: File) {
    /** [sha]: the saved file the writing started from. */
    class Draft(val sha: String, val text: String)

    private fun of(path: String) = File(dir, TextFile.sha(path.toByteArray()))

    fun has(path: String) = of(path).isFile

    fun read(path: String): Draft? = runCatching {
        val t = of(path).readText()
        Draft(t.substringBefore('\n'), t.substringAfter('\n'))
    }.getOrNull()

    fun write(path: String, sha: String, text: String) {
        dir.mkdirs()
        val old = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        dir.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
        val part = File(dir, "part")
        part.writeText("$sha\n$text")
        part.renameTo(of(path))
    }

    fun drop(path: String) { of(path).delete() }
}
