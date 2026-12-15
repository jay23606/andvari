package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.CryptoProvider
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * A backup read from a file part by part ([BackupSource]): desktop, Android and both command-line tools. [size] is the
 * file's length when this was made; each [read] opens the file, reads exactly what was asked, and closes it, so nothing
 * is held open between reads. A file that changed meanwhile fails the seal of the part read (spec 07 §2.6), and a file
 * that became shorter fails the read. With [followLinks] false a link is never followed (the writers' own files).
 */
class FileBackupSource(val file: File, private val followLinks: Boolean = true) : BackupSource {
    override val size: Long = Files.size(file.toPath())

    private fun open(): SeekableByteChannel =
        if (followLinks) Files.newByteChannel(file.toPath(), StandardOpenOption.READ)
        else Files.newByteChannel(file.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)

    override fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset > size - length) throw IndexOutOfBoundsException("read past the end of the backup")
        val out = ByteArray(length)
        open().use { ch ->
            ch.position(offset)
            val buf = ByteBuffer.wrap(out)
            while (buf.hasRemaining()) if (ch.read(buf) < 0) throw IOException("the backup ended early")
        }
        return out
    }

    override fun sha256(crypto: CryptoProvider, upTo: Long): ByteArray {
        if (upTo < 0 || upTo > size) throw IndexOutOfBoundsException("hash past the end of the backup")
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteBuffer.allocate(RUN)
        open().use { ch ->
            var left = upTo
            while (left > 0) {
                buf.clear()
                if (left < RUN) buf.limit(left.toInt())
                val n = ch.read(buf)
                if (n < 0) throw IOException("the backup ended early")
                buf.flip()
                md.update(buf)
                left -= n
            }
        }
        return md.digest()
    }

    private companion object {
        const val RUN = 1024 * 1024
    }
}

/**
 * A writer's own file ([BackupScratch]): made by [create] under a random name, only if no file of that name was there
 * (no link followed), owner-only where the file system has POSIX permissions, and written through the one channel
 * opened then. It holds ciphertext only. [delete] closes and removes it, never throws, and may be called again.
 */
class FileBackupScratch private constructor(val file: File, private var channel: SeekableByteChannel?) : BackupScratch {
    override fun write(bytes: ByteArray) {
        val ch = channel ?: throw IOException("the file is closed for writing")
        val buf = ByteBuffer.wrap(bytes)
        while (buf.hasRemaining()) ch.write(buf)
    }

    override fun source(): BackupSource {
        channel?.let {
            channel = null
            it.close()
        }
        return FileBackupSource(file, followLinks = false)
    }

    override fun delete() {
        runCatching { channel?.close() }
        channel = null
        runCatching { Files.deleteIfExists(file.toPath()) }
    }

    companion object {
        /** What every file [create] makes ends with, so [sweep] takes only these. */
        const val SUFFIX = ".part"

        private val random = SecureRandom()

        /**
         * A new file in [dir] named [prefix], 32 random hex digits and [SUFFIX]: created only if it did not exist, never
         * through a link, owner-only (rw-------) where the file system has POSIX permissions.
         */
        fun create(dir: File, prefix: String): FileBackupScratch {
            val name = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            val path: Path = dir.toPath().resolve(prefix + name + SUFFIX)
            val options: Set<OpenOption> = setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
            val attrs: Array<FileAttribute<*>> =
                if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
                else emptyArray()
            val ch = Files.newByteChannel(path, options, *attrs)
            return FileBackupScratch(path.toFile(), ch)
        }

        /**
         * Remove what an earlier run left in [dir] (a run that ended without its own clean-up: the app was killed): the
         * regular files named exactly as [create] names them with [prefix] ([prefix], 32 hex digits, [SUFFIX]), never
         * through a link. The number removed.
         */
        fun sweep(dir: File, prefix: String): Int {
            val shape = Regex(Regex.escape(prefix) + "[0-9a-f]{32}" + Regex.escape(SUFFIX))
            val found = dir.listFiles { f -> shape.matches(f.name) }.orEmpty()
            var removed = 0
            for (f in found) {
                val p = f.toPath()
                if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) continue
                if (runCatching { Files.deleteIfExists(p) }.getOrDefault(false)) removed++
            }
            return removed
        }
    }
}
