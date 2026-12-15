package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * A backup read part by part ([BackupSource]) and written from parts sealed once ([Backup.sealFilePart]): no whole-file
 * bound, each part's bound checked from its length before the part is read, and the container's bytes as the old
 * writer makes them. The sources here are made lazily, so a file of hundreds of MiB costs only what is read of it.
 */
class BackupStreamTest {
    private val crypto = createCryptoProvider()
    private val fast = KdfParams(ops = 1, memBytes = 8 * 1024 * 1024)
    private val pass = "stream passphrase"
    private val fileId = "33333333-3333-4333-8333-333333333333"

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

    /** A source of [head] followed by [tail] bytes of zeros never held: every read past [head] is recorded in [readPast]. */
    private class Lazy(private val head: ByteArray, tail: Long) : BackupSource {
        override val size: Long = head.size + tail
        val readPast = ArrayList<Pair<Long, Int>>()

        override fun read(offset: Long, length: Int): ByteArray {
            if (offset < 0 || length < 0 || offset > size - length) throw IndexOutOfBoundsException()
            if (offset + length > head.size) readPast += offset to length
            return ByteArray(length) { i -> if (offset + i < head.size) head[(offset + i).toInt()] else 0 }
        }

        override fun sha256(crypto: CryptoProvider, upTo: Long): ByteArray = error("not asked here")
    }

    /** A payload of one item naming [entries] one-byte files, each with its manifest entry. */
    private fun payloadOf(entries: Int): BackupPayload {
        val refs = List(entries) { i -> AttachmentRef("00000000-0000-4000-8000-" + i.toString().padStart(12, '0'), "f$i.bin", 1, Bytes.toB64(ByteArray(32) { 1 })) }
        val item = BackupItem("11111111-1111-4111-8111-111111111111", "v", 1, 0, ItemDoc(type = "note", name = "n", attachments = refs))
        return BackupPayload(
            exportedAt = 0,
            items = listOf(item),
            attachments = refs.mapIndexed { i, r -> BackupAttachmentEntry(i + 1, r.id, item.itemId, r.name, 1, Bytes.toB64(ByteArray(32) { 2 })) },
        )
    }

    /** A real header and items part (a payload naming no file), and nothing after section 0. */
    private fun headAndItems(): ByteArray {
        val out = ArrayList<ByteArray>()
        Backup.build(crypto, pass, fileId, ByteArray(16) { 3 }, fast, payloadOf(0), parts = emptyArray()) { out.add(it.copyOf()) }
        return joined(out)
    }

    /** Red on the base: a 300 MiB file was `too_large` whatever it held. Its one part is never read to open it. */
    @Test
    fun aBackupOf300MiBReadPartByPartOpens_andItsPartIsNotReadToOpenIt() {
        val items = headAndItems()
        val partLength = 300L * 1024 * 1024
        val lazy = Lazy(items + u64le(partLength), partLength)
        val opened = Backup.open(crypto, pass, lazy)
        assertEquals(1, opened.attachmentSectionCount)
        assertEquals(emptyList(), lazy.readPast, "nothing of the part was read")
    }

    /** CONTROL (the base refused such a file too, as a whole file over 256 MiB): section 0 over 256 MiB, never read. */
    @Test
    fun control_anItemsPartOver256MiBIsTooLarge_andIsNotRead() {
        val items = headAndItems()
        val headerEnd = Backup.MAGIC.size + 4 + (items[8].toInt() and 0xFF) + ((items[9].toInt() and 0xFF) shl 8)
        val head = items.copyOfRange(0, headerEnd) + u64le(Backup.MAX_ITEMS_PART_BYTES + 1)
        val lazy = Lazy(head, Backup.MAX_ITEMS_PART_BYTES + 1)
        val e = assertFailsWith<BackupException> { Backup.open(crypto, pass, lazy) }
        assertEquals(Backup.ERR_TOO_LARGE, e.code)
        assertEquals("its items part is over 256 MiB, larger than andvari writes", e.message)
        assertEquals(emptyList(), lazy.readPast)
        // Exactly 256 MiB is within the bound: it frames (no key derived, nothing of it read).
        val atBound = Lazy(items.copyOfRange(0, headerEnd) + u64le(Backup.MAX_ITEMS_PART_BYTES), Backup.MAX_ITEMS_PART_BYTES)
        assertEquals(1, Backup.frame(atBound).sectionCount)
        assertEquals(emptyList(), atBound.readPast)
    }

    /** CONTROL (the base refused such a file too, as a whole file over 256 MiB): one file part over the bound, never read. */
    @Test
    fun control_aFilePartOverTheBoundIsTooLarge_andIsNotRead() {
        val items = headAndItems()
        val over = Backup.MAX_FILE_PART_BYTES + 1
        val lazy = Lazy(items + u64le(over), over)
        val e = assertFailsWith<BackupException> { Backup.frame(lazy) }
        assertEquals(Backup.ERR_TOO_LARGE, e.code)
        assertEquals("one attached file in it is larger than andvari writes (about 2 GiB)", e.message)
        assertEquals(emptyList(), lazy.readPast)
        // The bound itself frames.
        val at = Lazy(items + u64le(Backup.MAX_FILE_PART_BYTES), Backup.MAX_FILE_PART_BYTES)
        assertEquals(2, Backup.frame(at).sectionCount)
    }

    /** The bounds are what the format says: the longest part holds 32,759 full chunks and fits one array. */
    @Test
    fun theBoundsAreTheFormatsOwn() {
        assertEquals(Attachments.wireLength(32_759L * Attachments.CHUNK), Backup.MAX_FILE_PART_BYTES)
        assertTrue(Backup.MAX_FILE_PART_BYTES < Int.MAX_VALUE - 8)
        assertEquals(41, Backup.MIN_FILE_PART_BYTES)
        assertEquals(65_536, Backup.MAX_SECTIONS)
        assertEquals(256L * 1024 * 1024, Backup.MAX_ITEMS_PART_BYTES)
    }

    /** A source whose read fails (the file shrank, could not be read) is `truncated`, never another exception. */
    @Test
    fun aSourceThatFailsToReadIsTruncated() {
        val items = headAndItems()
        val failing = object : BackupSource {
            override val size: Long = items.size.toLong()
            override fun read(offset: Long, length: Int): ByteArray = if (offset == 0L) items.copyOfRange(0, length) else throw IllegalStateException("gone")
            override fun sha256(crypto: CryptoProvider, upTo: Long): ByteArray = error("not asked")
        }
        assertEquals(Backup.ERR_TRUNCATED, assertFailsWith<BackupException> { Backup.open(crypto, pass, failing) }.code)
    }

    /**
     * Parity: the parts writer makes the same container as the old writer, byte for byte: the same bytes up to the end of
     * section 0 (same salt, id and nonce), and each part exactly its length and the bytes [Backup.sealFilePart] made.
     */
    @Test
    fun thePartsWriterMakesTheOldWritersBytes() {
        val files = listOf(ByteArray(70_000) { (it % 251).toByte() }, ByteArray(5) { 9 })
        val keys = List(files.size) { crypto.randomBytes(32) }
        val item = BackupItem("11111111-1111-4111-8111-111111111111", "v", 1, 0, ItemDoc(type = "note", name = "n"))
        val payload = BackupPayload(
            exportedAt = 7,
            items = listOf(item),
            attachments = files.mapIndexed { i, f -> BackupAttachmentEntry(i + 1, "00000000-0000-4000-8000-00000000000$i", item.itemId, "f$i", f.size.toLong(), Bytes.toB64(keys[i])) },
        )
        val salt = ByteArray(16) { 5 }
        val nonce = ByteArray(24) { 6 }
        val old = ArrayList<ByteArray>()
        Backup.build(crypto, pass, fileId, salt, fast, payload, files.mapIndexed { i, f -> Backup.AttachmentSection(keys[i]) { f.copyOf() } }, nonce) { old.add(it.copyOf()) }
        val sealed = files.mapIndexed { i, f -> Backup.sealFilePart(crypto, keys[i], f.copyOf()) }
        val new = ArrayList<ByteArray>()
        Backup.build(crypto, pass, fileId, salt, fast, payload, parts = sealed.map { s -> Backup.SealedPart(s.size.toLong()) { emit -> val cut = minOf(100, s.size / 2); emit(s.copyOfRange(0, cut)); emit(s.copyOfRange(cut, s.size)) } }.toTypedArray(), envelopeNonce = nonce) { new.add(it.copyOf()) }
        val a = joined(old)
        val b = joined(new)
        val frame = Backup.frame(BackupSource.of(a))
        val itemsEnd = (b.size - sealed.sumOf { 8 + it.size })
        assertContentEquals(a.copyOfRange(0, itemsEnd), b.copyOfRange(0, itemsEnd), "the header and the items part")
        assertEquals(a.size, b.size)
        assertEquals(3, frame.sectionCount)
        assertContentEquals(joined(sealed.flatMap { listOf(u64le(it.size.toLong()), it) }), b.copyOfRange(itemsEnd, b.size), "each part, as sealed")
        val opened = Backup.open(crypto, pass, BackupSource.of(b))
        for ((i, f) in files.withIndex()) assertContentEquals(f, opened.readAttachment(opened.payload.attachments[i]))
    }

    /** [Backup.sealFilePart] zeroes the plaintext it is handed. */
    @Test
    fun sealingAFileZeroesItsPlaintext() {
        val plain = ByteArray(1000) { 4 }
        Backup.sealFilePart(crypto, crypto.randomBytes(32), plain)
        assertTrue(plain.all { it == 0.toByte() })
    }

    /** The parts writer never makes a file its reader refuses: a part out of the bounds, or one that is not its length. */
    @Test
    fun thePartsWriterRefusesAPartNoReaderTakes() {
        val payload = payloadOf(1)
        fun build(part: Backup.SealedPart) = Backup.build(crypto, pass, fileId, ByteArray(16), fast, payload, parts = arrayOf(part)) { }
        assertFailsWith<IllegalArgumentException> { build(Backup.SealedPart(40) { it(ByteArray(40)) }) }
        assertFailsWith<IllegalArgumentException> { build(Backup.SealedPart(Backup.MAX_FILE_PART_BYTES + 1) { }) }
        assertFailsWith<IllegalStateException> { build(Backup.SealedPart(60) { it(ByteArray(59)) }) }
        assertFailsWith<IllegalStateException> { build(Backup.SealedPart(60) { it(ByteArray(61)) }) }
        assertFailsWith<IllegalArgumentException> { Backup.build(crypto, pass, fileId, ByteArray(16), fast, payload, parts = emptyArray<Backup.SealedPart>()) { } }
    }

    /** The in-memory source's digest is the digest of its bytes, whole or up to a point (a restore's record names a file by it). */
    @Test
    fun theInMemorySourcesDigestIsTheBytesDigest() {
        val bytes = ByteArray(3_000_000) { (it * 7).toByte() }
        val s = BackupSource.of(bytes)
        assertContentEquals(crypto.sha256(bytes), s.sha256(crypto, s.size))
        assertContentEquals(crypto.sha256(bytes.copyOfRange(0, 1234)), s.sha256(crypto, 1234))
    }

    // ---- the planner with no total ----

    private fun item(id: String, vararg sizes: Long): VaultItem = VaultItem(
        itemId = id, vaultId = "v", rev = 1, updatedAt = 0,
        doc = ItemDoc(type = "note", name = id, attachments = sizes.mapIndexed { i, s -> AttachmentRef("$id-$i", "$id-$i.bin", s, "k") }),
    )

    /** Red on the base (it had no plan without a total): files summing past 64 MiB are every one planned in. */
    @Test
    fun withNoTotal_everyFileIsPlanned_aClaimOfZeroOrLessIncluded() {
        val mib = 1024L * 1024
        val items = listOf(item("a", 30 * mib, 30 * mib), item("b", 30 * mib, 0, -1))
        val plan = ExportPlanner.planAttachments(items, null, null)
        assertEquals(listOf("a-0", "a-1", "b-0", "b-1", "b-2"), plan.included.map { it.ref.id })
        assertEquals(emptyList(), plan.overCap)
        assertEquals(90 * mib, plan.totalBytes)
        // The in-memory road keeps its total, as before.
        val capped = ExportPlanner.planAttachments(items, null)
        assertEquals(listOf("a-0", "a-1"), capped.included.map { it.ref.id })
        assertEquals(listOf("b-0.bin", "b-1.bin", "b-2.bin"), capped.overCap)
    }

    /** With no total the size shown stops at the largest number, never wraps. */
    @Test
    fun withNoTotal_theSizeShownNeverWraps() {
        val plan = ExportPlanner.planAttachments(listOf(item("a", Long.MAX_VALUE - 5, 100)), null, null)
        assertEquals(Long.MAX_VALUE, plan.totalBytes)
        assertEquals(2, plan.included.size)
    }
}
