package dev.claudio.explore.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.claudio.explore.domain.FileKind
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Small previews of photos and videos: made once at [PX] px, kept in memory and in
 * `cache/thumbs` as WebP, and trimmed (oldest first) when the disk cache grows past the
 * size picked in settings.
 */
class Thumbnails(context: Context, private val limitMb: () -> Int) {
    companion object {
        const val PX = 256
    }

    private val dir = File(context.cacheDir, "thumbs").apply { mkdirs() }
    private val memory = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private val gate = Semaphore(3)
    @Volatile private var writesSinceTrim = 0

    fun cached(path: String, size: Long, modified: Long): ImageBitmap? = memory.get(key(path, size, modified))

    suspend fun load(path: String, size: Long, modified: Long, kind: FileKind): ImageBitmap? {
        val key = key(path, size, modified)
        memory.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                memory.get(key)?.let { return@withPermit it }
                val file = File(dir, "$key.webp")
                val fromDisk = if (file.exists()) BitmapFactory.decodeFile(file.path) else null
                val bmp = fromDisk ?: make(File(path), kind)?.also { save(it, file) }
                bmp?.asImageBitmap()?.also { memory.put(key, it) }
            }
        }
    }

    private suspend fun make(source: File, kind: FileKind): Bitmap? = suspendCancellableCoroutine { cont ->
        val signal = CancellationSignal()
        cont.invokeOnCancellation { signal.cancel() }
        val bmp = runCatching {
            when (kind) {
                FileKind.IMAGE -> ThumbnailUtils.createImageThumbnail(source, Size(PX, PX), signal)
                FileKind.VIDEO -> ThumbnailUtils.createVideoThumbnail(source, Size(PX, PX), signal)
                else -> null
            }
        }.getOrNull()
        cont.resumeWith(Result.success(bmp?.let(::squareCrop)))
    }

    private fun squareCrop(b: Bitmap): Bitmap {
        val side = minOf(b.width, b.height)
        val cropped = Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
        return if (side > PX) Bitmap.createScaledBitmap(cropped, PX, PX, true) else cropped
    }

    private fun save(b: Bitmap, file: File) {
        runCatching { file.outputStream().use { b.compress(Bitmap.CompressFormat.WEBP_LOSSY, 75, it) } }
        if (++writesSinceTrim >= 50) {
            writesSinceTrim = 0
            trim()
        }
    }

    fun trim() {
        val limit = limitMb().toLong() * 1_000_000
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= limit * 8 / 10) break
            total -= f.length()
            f.delete()
        }
    }

    // Vault photos: decrypted in memory only, never written to the disk cache; forgotten on lock.
    private val vaultMemory = object : LruCache<String, ImageBitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun cachedVault(id: String): ImageBitmap? = vaultMemory.get(id)

    suspend fun loadVault(id: String, read: () -> ByteArray?): ImageBitmap? {
        vaultMemory.get(id)?.let { return it }
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                val bytes = runCatching(read).getOrNull() ?: return@withPermit null
                val bmp = runCatching {
                    val source = android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
                    android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                        val s = info.size
                        val scale = PX.toFloat() / minOf(s.width, s.height).coerceAtLeast(1)
                        if (scale < 1f) decoder.setTargetSize((s.width * scale).toInt().coerceAtLeast(1), (s.height * scale).toInt().coerceAtLeast(1))
                        decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                }.getOrNull() ?: return@withPermit null
                val side = minOf(bmp.width, bmp.height)
                val square = Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side)
                square.asImageBitmap().also { vaultMemory.put(id, it) }
            }
        }
    }

    fun forgetVault() = vaultMemory.evictAll()

    fun diskBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0

    fun clear() {
        memory.evictAll()
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun key(path: String, size: Long, modified: Long): String {
        val d = MessageDigest.getInstance("SHA-1").digest("$path|$size|$modified|$PX".toByteArray())
        return d.joinToString("") { "%02x".format(it) }
    }
}
