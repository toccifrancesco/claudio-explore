package dev.claudio.explore.fs

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import dev.claudio.explore.domain.RawEntry
import dev.claudio.explore.domain.Volume
import dev.claudio.explore.domain.VolumeKind
import java.io.File
import java.util.concurrent.Executors
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

/** Finds the mounted volumes and tells the SD card from USB drives. */
class VolumeScanner(private val context: Context) {
    private data class Mount(val major: Int, val fsType: String)

    fun scan(): List<Volume> {
        val sm = context.getSystemService(StorageManager::class.java)
        val mounts = readMounts()
        val sdLabel = systemString("storage_sd_card")
        val usbLabel = systemString("storage_usb_drive")
        return sm.storageVolumes.mapNotNull { v ->
            val state = v.state
            if (state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY) return@mapNotNull null
            val dir = v.directory ?: return@mapNotNull null
            if (v.isPrimary) return@mapNotNull Volume("internal", VolumeKind.INTERNAL, dir.path, "internal", "f2fs")
            val uuid = v.uuid ?: dir.name
            val mount = mounts[uuid]
            val description = v.getDescription(context).orEmpty()
            val kind = when {
                // 179 = MMC (SD cards); 7 = loop devices (the emulator's virtual SD).
                mount != null && (mount.major == 179 || mount.major == 7) -> VolumeKind.SD
                mount != null -> VolumeKind.USB
                sdLabel != null && description == sdLabel -> VolumeKind.SD
                usbLabel != null && description == usbLabel -> VolumeKind.USB
                description.contains("SD", ignoreCase = false) -> VolumeKind.SD
                else -> VolumeKind.USB
            }
            val label = when (kind) {
                VolumeKind.SD -> "SD"
                else -> description.ifBlank { "USB" }
            }
            Volume(uuid, kind, dir.path, label, mount?.fsType ?: "unknown")
        }.sortedBy { it.kind.ordinal }
    }

    /** `/proc/self/mountinfo` lines for `/mnt/media_rw/<uuid>`: block device major and file system. */
    private fun readMounts(): Map<String, Mount> = runCatching {
        File("/proc/self/mountinfo").readLines().mapNotNull { line ->
            val parts = line.split(' ')
            val mountPoint = parts.getOrNull(4) ?: return@mapNotNull null
            if (!mountPoint.startsWith("/mnt/media_rw/")) return@mapNotNull null
            val major = parts.getOrNull(2)?.substringBefore(':')?.toIntOrNull() ?: return@mapNotNull null
            val dash = parts.indexOf("-")
            val fs = parts.getOrNull(dash + 1) ?: "unknown"
            mountPoint.substringAfterLast('/') to Mount(major, fs)
        }.toMap()
    }.getOrDefault(emptyMap())

    @SuppressLint("DiscouragedApi")
    private fun systemString(name: String): String? = runCatching {
        val id = Resources.getSystem().getIdentifier(name, "string", "android")
        if (id == 0) null else Resources.getSystem().getString(id)
    }.getOrNull()

    fun storageVolume(path: String): StorageVolume? =
        context.getSystemService(StorageManager::class.java).getStorageVolume(File(path))
}

/** Lists folders on disk. */
object Lister {
    /** The entries of [dir], or null if it can't be read. Symlinks are reported, not followed. */
    fun list(dir: File): List<RawEntry>? {
        val names = dir.list() ?: return null
        if (names.size < PARALLEL_FROM) return names.mapNotNull { name -> entry(File(dir, name)) }
        // Each stat is a round trip through FUSE; on a big folder they overlap well.
        val chunk = (names.size + STAT_THREADS - 1) / STAT_THREADS
        return names.asList().chunked(chunk)
            .map { part -> statPool.submit<List<RawEntry>> { part.mapNotNull { entry(File(dir, it)) } } }
            .flatMap { it.get() }
    }

    private const val PARALLEL_FROM = 256
    private const val STAT_THREADS = 6
    private val statPool = Executors.newFixedThreadPool(STAT_THREADS) { r -> Thread(r, "explore-stat").apply { isDaemon = true } }

    fun entry(f: File): RawEntry? {
        val attrs = runCatching {
            Files.readAttributes(f.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        }.getOrNull() ?: return null
        val link = attrs.isSymbolicLink
        val isDir = if (link) f.isDirectory else attrs.isDirectory
        val modified = attrs.lastModifiedTime().toMillis()
        // Android reports the modified time when the file system has no birth time.
        val created = attrs.creationTime().toMillis().takeIf { it > 0 && it != modified }
        return RawEntry(f.name, isDir, if (isDir) 0 else attrs.size(), modified, created, link)
    }

    /** How many entries [dir] holds (hidden ones included only if [hidden]). */
    fun count(dir: File, hidden: Boolean): Int = dir.list()?.count { hidden || !it.startsWith(".") } ?: 0
}

data class Space(val total: Long, val free: Long) {
    val used get() = total - free
}

fun spaceOf(volume: Volume): Space = runCatching {
    val s = StatFs(volume.root)
    Space(s.totalBytes, s.availableBytes)
}.getOrDefault(Space(0, 0))
