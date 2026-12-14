package dev.claudio.explore.vault

import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import dev.claudio.explore.domain.Names
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class WrongPassword : Exception("wrong password")

/** One file in the vault. [name] may hold a folder path ("Trip/a.jpg") when a folder was added. */
data class VaultEntry(val id: String, val name: String, val size: Long, val modified: Long, val addedAt: Long, val from: String)

/**
 * An encrypted folder protected by a password.
 *
 * - `vault.key`: a random 256-bit data key, wrapped with AES-256-GCM under a key derived from
 *   the password (PBKDF2-HMAC-SHA256, salted). Without the password nothing can be read, and
 *   a forgotten password can't be recovered.
 * - `<id>.blob`: a file's content, encrypted with Tink's streaming AEAD (AES-256-GCM, HKDF,
 *   1 MiB segments) so it can be read at any offset without decrypting it all.
 * - `<id>.meta`: the file's name, size and dates, AES-256-GCM. Names never appear in clear.
 *
 * A file enters the vault in steps: encrypt to a part file, sync, decrypt it again and compare
 * its SHA-256 with the original's, rename into place, write its meta; only then may the caller
 * delete the original.
 */
class VaultStore(val dir: File, private val iterations: Int = 400_000, private val clock: () -> Long = System::currentTimeMillis) {
    companion object {
        private const val MAGIC = 0x45585654 // "EXVT"
        private const val VERSION = 1
        private const val SEGMENT = 1 shl 20
        private val random = SecureRandom()
    }

    private val keyFile = File(dir, "vault.key")
    @Volatile private var dataKey: ByteArray? = null

    val exists get() = keyFile.isFile
    val unlocked get() = dataKey != null

    fun create(password: CharArray) {
        if (exists) throw IOException("a vault already exists")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("can't create the vault folder")
        File(dir, ".nomedia").createNewFile()
        val key = ByteArray(32).also(random::nextBytes)
        writeKeyFile(key, password)
        dataKey = key
    }

    fun unlock(password: CharArray) {
        DataInputStream(FileInputStream(keyFile)).use { input ->
            if (input.readInt() != MAGIC || input.readInt() != VERSION) throw IOException("not a vault key file")
            val iters = input.readInt()
            val salt = ByteArray(input.readInt()).also(input::readFully)
            val nonce = ByteArray(input.readInt()).also(input::readFully)
            val wrapped = ByteArray(input.readInt()).also(input::readFully)
            val kek = derive(password, salt, iters)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(kek, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(header())
            dataKey = try {
                cipher.doFinal(wrapped)
            } catch (_: javax.crypto.AEADBadTagException) {
                throw WrongPassword()
            }
            kek.fill(0)
        }
    }

    /**
     * After a crash: drops half-written part files, and blobs whose meta never got written
     * (their originals weren't deleted). A meta without its blob is dropped too.
     */
    fun cleanup() {
        val files = dir.listFiles() ?: return
        val ids = files.map { it.name }
        files.forEach { f ->
            when {
                f.name.endsWith(".part") -> f.delete()
                f.name.endsWith(".blob") && "${f.name.removeSuffix(".blob")}.meta" !in ids -> f.delete()
                f.name.endsWith(".meta") && "${f.name.removeSuffix(".meta")}.blob" !in ids -> f.delete()
            }
        }
    }

    fun lock() {
        dataKey?.fill(0)
        dataKey = null
    }

    fun changePassword(old: CharArray, new: CharArray) {
        unlock(old)
        writeKeyFile(key(), new)
    }

    private fun writeKeyFile(key: ByteArray, password: CharArray) {
        val salt = ByteArray(16).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        val kek = derive(password, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(kek, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(header())
        val wrapped = cipher.doFinal(key)
        kek.fill(0)
        val tmp = File(dir, "vault.key.part")
        DataOutputStream(FileOutputStream(tmp)).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
            out.writeInt(iterations)
            out.writeInt(salt.size); out.write(salt)
            out.writeInt(nonce.size); out.write(nonce)
            out.writeInt(wrapped.size); out.write(wrapped)
            out.flush()
        }
        Files.move(tmp.toPath(), keyFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun header(): ByteArray = "EXVT$VERSION".toByteArray()

    private fun derive(password: CharArray, salt: ByteArray, iters: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iters, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded.also { spec.clearPassword() }
    }

    private fun key(): ByteArray = dataKey ?: throw IOException("the vault is locked")

    private fun streaming() = AesGcmHkdfStreaming(key().copyOf(), "HmacSha256", 32, SEGMENT, 0)

    // ------------------------------------------------------------ entries

    fun list(): List<VaultEntry> {
        val files = dir.listFiles { f -> f.name.endsWith(".meta") } ?: return emptyList()
        return files.mapNotNull { runCatching { readMeta(it.name.removeSuffix(".meta")) }.getOrNull() }.sortedBy { it.name.lowercase() }
    }

    /**
     * Encrypts [source] into the vault as [name] and verifies it. Returns the new entry; the
     * caller deletes the original afterwards. Nothing in the vault changes if this throws.
     */
    fun add(source: File, name: String, from: String, cancelled: () -> Boolean = { false }): VaultEntry {
        val id = newId()
        val part = File(dir, "$id.blob.part")
        val blob = File(dir, "$id.blob")
        val srcHash = MessageDigest.getInstance("SHA-256")
        try {
            FileOutputStream(part).use { fos ->
                streaming().newEncryptingStream(fos, id.toByteArray()).use { enc ->
                    FileInputStream(source).use { input ->
                        val buf = ByteArray(SEGMENT)
                        while (true) {
                            if (cancelled()) throw dev.claudio.explore.ops.Canceled()
                            val n = input.read(buf)
                            if (n < 0) break
                            enc.write(buf, 0, n)
                            srcHash.update(buf, 0, n)
                        }
                    }
                }
                // The encrypting stream closed fos's data into place; sync it.
            }
            FileOutputStream(part, true).use { it.fd.sync() }
            val check = MessageDigest.getInstance("SHA-256")
            FileInputStream(part).use { fis ->
                streaming().newDecryptingStream(fis, id.toByteArray()).use { dec ->
                    val buf = ByteArray(SEGMENT)
                    while (true) {
                        val n = dec.read(buf)
                        if (n < 0) break
                        check.update(buf, 0, n)
                    }
                }
            }
            if (!check.digest().contentEquals(srcHash.digest())) throw IOException("the encrypted copy didn't check out")
            Files.move(part.toPath(), blob.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            part.delete()
            throw e
        }
        val entry = VaultEntry(id, name, source.length(), source.lastModified(), clock(), from)
        try {
            writeMeta(entry)
        } catch (e: Exception) {
            blob.delete()
            throw e
        }
        return entry
    }

    /** Decrypts [entry] into [dstDir] (as a part file, then renamed; a taken name keeps both). */
    fun export(entry: VaultEntry, dstDir: File): File {
        if (!dstDir.isDirectory && !dstDir.mkdirs()) throw IOException("can't create ${dstDir.path}")
        val leaf = Names.sanitize(entry.name.substringAfterLast('/'))
        val part = File(dstDir, ".explore-vault-${entry.id}.part")
        try {
            FileOutputStream(part).use { out ->
                FileInputStream(File(dir, "${entry.id}.blob")).use { fis ->
                    streaming().newDecryptingStream(fis, entry.id.toByteArray()).use { it.copyTo(out, SEGMENT) }
                }
                out.fd.sync()
            }
            if (part.length() != entry.size) throw IOException("size check failed")
            part.setLastModified(entry.modified)
            val final = File(dstDir, Names.keepBoth(leaf) { n -> dstDir.list()?.any { it.equals(n, true) } == true })
            Files.move(part.toPath(), final.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return final
        } catch (e: Exception) {
            part.delete()
            throw e
        }
    }

    /** A random-access reader over a file's plaintext, for streaming it to another app. */
    fun channel(entry: VaultEntry): SeekableByteChannel =
        streaming().newSeekableDecryptingChannel(
            Files.newByteChannel(File(dir, "${entry.id}.blob").toPath()),
            entry.id.toByteArray(),
        )

    /** The whole plaintext of a small file, in memory (for previews); null if over [max]. */
    fun readSmall(entry: VaultEntry, max: Long = 40L * 1024 * 1024): ByteArray? {
        if (entry.size > max) return null
        return FileInputStream(File(dir, "${entry.id}.blob")).use { fis ->
            streaming().newDecryptingStream(fis, entry.id.toByteArray()).use { it.readBytes() }
        }
    }

    fun remove(entry: VaultEntry) {
        File(dir, "${entry.id}.meta").delete()
        File(dir, "${entry.id}.blob").delete()
    }

    fun entry(id: String): VaultEntry? = runCatching { readMeta(id) }.getOrNull()

    private fun newId(): String {
        val b = ByteArray(12).also(random::nextBytes)
        return b.joinToString("") { "%02x".format(it) }
    }

    private fun writeMeta(e: VaultEntry) {
        val plain = ByteArrayOutputStream().also { bos ->
            DataOutputStream(bos).use { out ->
                out.writeUTF(e.name)
                out.writeLong(e.size)
                out.writeLong(e.modified)
                out.writeLong(e.addedAt)
                out.writeUTF(e.from)
            }
        }.toByteArray()
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key(), "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(e.id.toByteArray())
        val sealed = cipher.doFinal(plain)
        val tmp = File(dir, "${e.id}.meta.part")
        FileOutputStream(tmp).use { it.write(nonce); it.write(sealed); it.fd.sync() }
        Files.move(tmp.toPath(), File(dir, "${e.id}.meta").toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private fun readMeta(id: String): VaultEntry {
        val bytes = File(dir, "$id.meta").readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key(), "AES"), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(id.toByteArray())
        val plain = cipher.doFinal(bytes, 12, bytes.size - 12)
        DataInputStream(plain.inputStream()).use { input ->
            return VaultEntry(id, input.readUTF(), input.readLong(), input.readLong(), input.readLong(), input.readUTF())
        }
    }
}
