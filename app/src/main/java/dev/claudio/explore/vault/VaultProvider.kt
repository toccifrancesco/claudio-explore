package dev.claudio.explore.vault

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import dev.claudio.explore.ExploreApp
import dev.claudio.explore.ui.Opener
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

/**
 * Serves vault files to other apps, decrypted on the fly: the other app reads a proxy file
 * descriptor and every read decrypts just the segments it touches. No plaintext copy is ever
 * written. Works only while the vault is open; a file already opened keeps working after the
 * vault locks, until the other app closes it.
 */
class VaultProvider : ContentProvider() {
    private val io by lazy { Handler(HandlerThread("vault-io").apply { start() }.looper) }

    private fun store(): VaultStore = (context!!.applicationContext as ExploreApp).container.vaultStore

    private fun entryOf(uri: Uri): VaultEntry {
        val id = uri.pathSegments.firstOrNull() ?: throw FileNotFoundException("no id")
        val s = store()
        if (!s.unlocked) throw FileNotFoundException("the vault is locked")
        return s.entry(id) ?: throw FileNotFoundException("not in the vault")
    }

    override fun onCreate() = true

    override fun getType(uri: Uri): String? = runCatching { Opener.mime(entryOf(uri).name) }.getOrNull()

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val e = entryOf(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols, 1).apply {
            addRow(cols.map { c ->
                when (c) {
                    OpenableColumns.DISPLAY_NAME -> e.name.substringAfterLast('/')
                    OpenableColumns.SIZE -> e.size
                    else -> null
                }
            })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("vault files are read-only")
        val e = entryOf(uri)
        val channel = store().channel(e)
        val sm = context!!.getSystemService(StorageManager::class.java)
        return sm.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, Reader(channel, e.size), io)
    }

    private class Reader(private val channel: SeekableByteChannel, private val size: Long) : ProxyFileDescriptorCallback() {
        override fun onGetSize() = size

        override fun onRead(offset: Long, length: Int, data: ByteArray): Int {
            try {
                channel.position(offset)
                val buf = ByteBuffer.wrap(data, 0, length)
                while (buf.hasRemaining()) {
                    if (channel.read(buf) <= 0) break
                }
                return buf.position()
            } catch (e: Exception) {
                throw ErrnoException("read", OsConstants.EIO)
            }
        }

        override fun onRelease() {
            runCatching { channel.close() }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}
