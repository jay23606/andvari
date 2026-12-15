package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The reader's framing of crafted files once the 64 MiB total is gone (spec 07 §2.2): at most 65,536 parts, each file
 * part at least its 24-byte header and one 17-byte tag, every length checked against the bytes left, and the parts
 * covering the file exactly. Only the in-memory reader ([Backup.open] over bytes) is used here, so each case runs on the
 * old reader too: a case it already refused is a CONTROL and says so.
 */
class BackupFramingTest {
    private val crypto = createCryptoProvider()

    /** Minimum-cost KDF: these cases are about the framing, not argon2id. */
    private val fast = KdfParams(ops = 1, memBytes = 8 * 1024 * 1024)

    private val pass = "framing passphrase"

    private fun u32le(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
    private fun u64le(v: Long) = ByteArray(8) { i -> ((v ushr (8 * i)) and 0xFF).toByte() }

    private fun joined(parts: List<ByteArray>): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }

    /** A real backup of [files] files of one byte each, under items that name them, made by the writer. */
    private fun made(files: Int): ByteArray {
        val keys = List(files) { crypto.randomBytes(32) }
        val refs = List(files) { i -> AttachmentRef("00000000-0000-4000-8000-" + i.toString().padStart(12, '0'),"f$i.bin", 1, Bytes.toB64(crypto.randomBytes(32))) }
        val item = BackupItem("11111111-1111-4111-8111-111111111111", "v", 1, 0, ItemDoc(type = "note", name = "n", attachments = refs))
        val payload = BackupPayload(
            exportedAt = 0,
            items = listOf(item),
            attachments = refs.mapIndexed { i, r -> BackupAttachmentEntry(i + 1, r.id, item.itemId, r.name, 1, Bytes.toB64(keys[i])) },
        )
        val out = ArrayList<ByteArray>()
        Backup.build(
            crypto, pass, "22222222-2222-4222-8222-222222222222", crypto.randomBytes(16), fast, payload,
            keys.mapIndexed { i, k -> Backup.AttachmentSection(k) { byteArrayOf(i.toByte()) } },
        ) { out.add(it.copyOf()) }
        return joined(out)
    }

    /** A container of a valid header and the raw [sections] (each framed by its own length), nothing decrypting. */
    private fun raw(sections: List<ByteArray>): ByteArray {
        val header = """{"format":"andvari-backup","v":1,"fileId":"eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee","kdfSalt":"${Bytes.toB64(ByteArray(16) { it.toByte() })}","kdfParams":{"v":1,"alg":"argon2id13","opsLimit":1,"memBytes":8388608}}""".encodeToByteArray()
        val out = ArrayList<ByteArray>()
        out.add(Backup.MAGIC.copyOf())
        out.add(u32le(header.size))
        out.add(header)
        for (s in sections) {
            out.add(u64le(s.size.toLong()))
            out.add(s)
        }
        return joined(out)
    }

    private fun refused(file: ByteArray): String = assertFailsWith<BackupException> { Backup.open(crypto, pass, file) }.code

    /** Red on the old reader: 4,999 files were more parts than it took (4,096), so the writer refused the backup. */
    @Test
    fun aBackupOfMoreFilesThanTheOldPartCountIsMadeAndEachFileReadsBack() {
        val opened = Backup.open(crypto, pass, made(4_999))
        assertEquals(4_999, opened.attachmentSectionCount)
        for (i in listOf(0, 4_095, 4_096, 4_998)) {
            assertContentEquals(byteArrayOf(i.toByte()), opened.readAttachment(opened.payload.attachments[i]))
        }
    }

    /** Red on the old reader: it framed a 40-byte part and opened the file. */
    @Test
    fun aFilePartShorterThanItsHeaderAndOneTagIsTruncated() {
        assertEquals(Backup.ERR_TRUNCATED, refused(made(1) + u64le(40) + ByteArray(40)))
    }

    /** Red on the old reader: it framed eight bytes of zeros after the last part as a part of no bytes, and opened the file. */
    @Test
    fun eightZeroBytesAfterTheLastPartAreTruncated() {
        assertEquals(Backup.ERR_TRUNCATED, refused(made(1) + ByteArray(8)))
    }

    /** The boundary, green on both readers: a part of exactly 41 bytes is framed (it fails only when that file is read). */
    @Test
    fun aFilePartOfExactlyItsHeaderAndOneTagIsFramed() {
        val opened = Backup.open(crypto, pass, made(1) + u64le(41) + ByteArray(41))
        assertEquals(2, opened.attachmentSectionCount)
    }

    /** CONTROL (the old reader refused it too, as more than 4,096 parts): 65,537 parts of the minimum length. */
    @Test
    fun control_aFileOf65537PartsIsTruncated() {
        assertEquals(Backup.ERR_TRUNCATED, refused(raw(List(65_537) { ByteArray(41) })))
    }

    /** 65,536 parts of the minimum length are framed, and the file dies only at section 0's seal. Red on the old reader. */
    @Test
    fun aFileOf65536PartsIsFramed() {
        assertEquals(Backup.ERR_WRONG_PASSPHRASE_OR_CORRUPT, refused(raw(List(65_536) { ByteArray(41) })))
    }

    /** CONTROL (the old reader refused it too): a part's length runs past the end of the file. */
    @Test
    fun control_aLengthPastTheEndIsTruncated() {
        assertEquals(Backup.ERR_TRUNCATED, refused(made(1) + u64le(100) + ByteArray(99)))
    }

    /** CONTROL (the old reader refused it too): lengths whose sum with the offset overflows a 64-bit number. */
    @Test
    fun control_anOffsetSumThatOverflowsIsTruncated() {
        for (len in listOf(Long.MAX_VALUE, Long.MAX_VALUE - 7, Long.MIN_VALUE, -1L)) {
            assertEquals(Backup.ERR_TRUNCATED, refused(made(1) + u64le(len) + ByteArray(64)), "length $len")
        }
    }

    /** CONTROL (the old reader refused it too): one to seven bytes after the last part, too few for a length. */
    @Test
    fun control_trailingBytesAreTruncated() {
        for (n in 1..7) assertEquals(Backup.ERR_TRUNCATED, refused(made(1) + ByteArray(n) { 7 }), "$n trailing bytes")
    }
}
