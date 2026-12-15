package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.CryptoProvider

/**
 * Where the bytes of a backup are read from (spec 07 §2.2): a file is read part by part, so no backup is ever held in
 * memory whole. [size] is fixed when the source is made. [read] hands exactly [length] bytes from [offset], or throws.
 */
interface BackupSource {
    val size: Long

    fun read(offset: Long, length: Int): ByteArray

    /** The SHA-256 of the first [upTo] bytes, read in runs: a restore's record names its file by it. */
    fun sha256(crypto: CryptoProvider, upTo: Long): ByteArray

    companion object {
        /** A source over [bytes] held in memory (the in-memory road, the vectors and the tests). */
        fun of(bytes: ByteArray): BackupSource = object : BackupSource {
            override val size: Long = bytes.size.toLong()

            override fun read(offset: Long, length: Int): ByteArray {
                if (offset < 0 || length < 0 || offset > size - length) throw IndexOutOfBoundsException("read past the end of the backup")
                return bytes.copyOfRange(offset.toInt(), offset.toInt() + length)
            }

            override fun sha256(crypto: CryptoProvider, upTo: Long): ByteArray {
                if (upTo < 0 || upTo > size) throw IndexOutOfBoundsException("hash past the end of the backup")
                return crypto.sha256(if (upTo == size) bytes else bytes.copyOfRange(0, upTo.toInt()))
            }
        }
    }
}

/**
 * A file a streaming backup writer writes once, in order, and then reads back ([source], asked after the last
 * [write]). It holds ciphertext only. [delete] removes it whatever state it is in, never throws, and may be called again.
 */
interface BackupScratch {
    fun write(bytes: ByteArray)

    fun source(): BackupSource

    fun delete()
}

/**
 * Where a streaming backup writer puts its files: the platform's, so core does no file work of its own. Each file is
 * made with a random name, created only if it did not exist, owner-only where the system has permissions, and is never
 * a file under the name the person chose: only the platform's last move or copy puts the checked file there.
 */
interface BackupPlaces {
    /** A new file for the sealed file parts, in the app's own temporary or cache folder (desktop: beside the destination). */
    fun parts(): BackupScratch

    /** A new file the whole backup is written into and read back from for the check (desktop: beside the destination). */
    fun container(): BackupScratch
}
