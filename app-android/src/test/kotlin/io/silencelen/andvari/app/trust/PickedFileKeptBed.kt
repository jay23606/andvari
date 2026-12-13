package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The rig for the tests that an export never deletes or damages the file the person picked. No placeholder here: the
 * names the fix supplies are in [PickedFileKeptSeam].
 */

/**
 * A document store standing in for the system's document provider, shaped like the calls the app makes on the content
 * resolver and DocumentsContract ([openOutputStream], [openInputStream], [deleteDocument], [createDocument], and a size
 * query). Writes go through at once, as a provider's file does. Every open for writing and every removal is recorded,
 * and the [events] list it shares with [WatchedContent] keeps their order against the content's answers.
 *
 * Modes: "wt" and "rwt" empty the document when it is opened; "w" and "rw" write from the start without emptying it
 * (the stale tail some providers leave); "wa" appends.
 */
internal class FakeDocuments(private val events: MutableList<String>) {
    class Doc(var bytes: ByteArray, val made: Boolean) {
        var gone = false
    }

    /** A removal: what the document was at that moment. [made]: the picker or the app made it during this run. */
    class Removal(val uri: String, val wasEmpty: Boolean, val made: Boolean)

    class WriteOpen(val uri: String, val mode: String)

    private val docs = LinkedHashMap<String, Doc>()
    private var next = 0
    val removals = mutableListOf<Removal>()
    val writeOpens = mutableListOf<WriteOpen>()

    /** The bytes every document together may hold; a write past it fails with "no space left", after what fits. */
    var capacity: Long = Long.MAX_VALUE

    /** The provider refuses the truncating modes ("wt", "rwt"), as some do. */
    var refusesTruncation = false

    private var failAt: Pair<String, Long>? = null
    private var corruptNext: String? = null

    /** A document that was there before the picker opened: the person's earlier file. */
    fun existing(bytes: ByteArray): String = add(bytes.copyOf(), made = false)

    /** The empty document the picker made for a new name. */
    fun pickedNew(): String = add(ByteArray(0), made = true)

    private fun add(bytes: ByteArray, made: Boolean): String {
        next++
        val uri = "content://docs.example.com/document/$next"
        docs[uri] = Doc(bytes, made)
        return uri
    }

    /** What [uri] holds now; null once it is removed. */
    fun bytesOf(uri: String): ByteArray? = docs[uri]?.takeUnless { it.gone }?.bytes?.copyOf()

    fun writeOpensOf(uri: String): List<WriteOpen> = writeOpens.filter { it.uri == uri }

    fun removalsOf(uri: String): List<Removal> = removals.filter { it.uri == uri }

    /** Documents other than [picked] that the app made during the run and left holding bytes. */
    fun leftovers(picked: String): List<String> =
        docs.filter { (uri, d) -> uri != picked && d.made && !d.gone && d.bytes.isNotEmpty() }.keys.toList()

    fun used(): Long = docs.values.filter { !it.gone }.sumOf { it.bytes.size.toLong() }

    /** The next stream opened for writing on [uri] fails with an input/output error once [afterBytes] went through it. */
    fun failNextWriteTo(uri: String, afterBytes: Long) {
        failAt = uri to afterBytes
    }

    /** The next stream written to [uri] lands with its first byte changed (read back, it differs). */
    fun corruptNextWriteTo(uri: String) {
        corruptNext = uri
    }

    fun size(uri: String): Long? = docs[uri]?.takeUnless { it.gone }?.bytes?.size?.toLong()

    /** A new document the app makes itself, named [name], beside [near]. */
    fun createDocument(near: String, mimeType: String, name: String): String {
        require(docs[near] != null) { "no such document" }
        require(mimeType.isNotEmpty() && name.isNotEmpty())
        events += "create"
        return add(ByteArray(0), made = true)
    }

    fun openInputStream(uri: String): InputStream {
        val d = docs[uri]?.takeUnless { it.gone } ?: throw FileNotFoundException(uri)
        events += "open for reading"
        return ByteArrayInputStream(d.bytes.copyOf())
    }

    fun openOutputStream(uri: String, mode: String = "w"): OutputStream {
        val d = docs[uri]?.takeUnless { it.gone } ?: throw FileNotFoundException(uri)
        require(mode in setOf("w", "wt", "wa", "rw", "rwt")) { "mode $mode" }
        if (refusesTruncation && 't' in mode) throw UnsupportedOperationException("mode $mode")
        writeOpens += WriteOpen(uri, mode)
        events += "open for writing $mode"
        if ('t' in mode) d.bytes = ByteArray(0)
        val fail = failAt?.takeIf { it.first == uri }?.second
        if (fail != null) failAt = null
        val corrupt = corruptNext == uri
        if (corrupt) corruptNext = null
        return object : OutputStream() {
            private var pos = if (mode == "wa") d.bytes.size.toLong() else 0L
            private var written = 0L

            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) {
                check(!d.gone) { "the document is gone" }
                var n = len.toLong()
                var error: String? = null
                if (fail != null && written + n > fail) {
                    n = (fail - written).coerceAtLeast(0)
                    error = "input/output error"
                }
                val room = (capacity - used()).coerceAtLeast(0)
                val fits = (d.bytes.size - pos).coerceAtLeast(0) + room
                if (n > fits) {
                    n = fits
                    error = "no space left on device"
                }
                put(d, pos.toInt(), b, off, n.toInt())
                pos += n
                written += n
                if (error != null) throw IOException(error)
            }

            override fun close() {
                if (corrupt && d.bytes.isNotEmpty()) d.bytes[0] = (d.bytes[0] + 1).toByte()
            }
        }
    }

    fun deleteDocument(uri: String): Boolean {
        val d = docs[uri]?.takeUnless { it.gone } ?: throw FileNotFoundException(uri)
        removals += Removal(uri, d.bytes.isEmpty(), d.made)
        events += "remove"
        d.gone = true
        return true
    }

    private fun put(d: Doc, at: Int, b: ByteArray, off: Int, n: Int) {
        if (n <= 0) return
        val grown = if (at + n > d.bytes.size) d.bytes.copyOf(at + n) else d.bytes
        b.copyInto(grown, at, off, off + n)
        d.bytes = grown
    }
}

/**
 * The content as the export screen sees it, watched: each ask to make a file is put in [events] ("content asked"), then
 * its answer ("content made" with a copy of the bytes in [handed], or "content refused"). [turn] stands in for an answer
 * the fake cannot be scripted to give; [gate] holds a backup's making until the test lets it go.
 */
internal class WatchedContent(private val d: VaultContent, private val events: MutableList<String>) : VaultContent by d {
    enum class Turn {
        /** The content answers as it does. */
        AS_IS,

        /** The seal, or its check, fails: nothing is handed over (the content's own catch). */
        SEAL_FAILS,

        /** The file is made, then the vault turns out to have changed meanwhile: it is dropped and nothing is handed over. */
        CHANGED_DURING_SEAL,
    }

    var turn = Turn.AS_IS
    var gate: CompletableDeferred<Unit>? = null
    val asked = CompletableDeferred<Unit>()
    var handed: ByteArray? = null
        private set

    override fun csvFile(acknowledged: Boolean, plaintextAcknowledged: Boolean): ExportFile? {
        ask()
        if (turn == Turn.SEAL_FAILS) return seen(null)
        return seen(turned(d.csvFile(acknowledged, plaintextAcknowledged)))
    }

    override suspend fun backupFile(passphrase: String, confirm: String): ExportFile? {
        ask()
        gate?.await()
        if (turn == Turn.SEAL_FAILS) return seen(null)
        return seen(turned(d.backupFile(passphrase, confirm)))
    }

    override suspend fun backupFileChars(passphrase: CharArray, confirm: CharArray): ExportFile? {
        ask()
        try {
            gate?.await()
        } catch (e: CancellationException) {
            passphrase.fill(0.toChar())
            confirm.fill(0.toChar())
            throw e
        }
        if (turn == Turn.SEAL_FAILS) {
            passphrase.fill(0.toChar())
            confirm.fill(0.toChar())
            return seen(null)
        }
        return seen(turned(d.backupFileChars(passphrase, confirm)))
    }

    private fun ask() {
        events += "content asked"
        asked.complete(Unit)
    }

    private fun turned(f: ExportFile?): ExportFile? {
        if (turn != Turn.CHANGED_DURING_SEAL || f == null) return f
        f.bytes.fill(0)
        return null
    }

    private fun seen(f: ExportFile?): ExportFile? {
        if (f == null) {
            events += "content refused"
        } else {
            events += "content made"
            handed = f.bytes.copyOf()
        }
        return f
    }
}

/** Which file the picker hands back. */
internal enum class Picked {
    /** An earlier file the person chose to overwrite (the picker's own "replace?" answered yes). */
    EXISTING,

    /** The empty document the picker made for a new name. */
    FRESH,
    ;

    fun make(docs: FakeDocuments): String = if (this == EXISTING) docs.existing(PickedFileRig.earlier()) else docs.pickedNew()
}

/** The app over the fake API, unlocked, with the export screen open; the passphrases the tests type. */
internal object PickedFileRig {
    class Opened(val api: FakeAppApi, val model: TrustModel, val content: VaultContent) {
        val view: ExportView? get() = content.state.exporting
    }

    /** The earlier file's bytes: not a backup of this vault, just bytes the person would lose. */
    fun earlier(size: Int = 96): ByteArray = ByteArray(size) { (it * 7 + 3).toByte() }

    fun strong(): CharArray = FakeScenes.PASSWORD.toCharArray()

    /** Strong too, but not the same as [strong]. */
    fun other(): CharArray = FakeScenes.PASSWORD.reversed().toCharArray()

    fun weak(): CharArray = "abc".toCharArray()

    fun empty(): CharArray = CharArray(0)

    fun oneLogin(f: FakeVaultContent) {
        f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example.com")
    }

    /** A login whose username a spreadsheet would run as a formula. */
    fun formulaLogin(f: FakeVaultContent) {
        f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Sheet", "=cmd", "pw", "https://sheet.example.com")
    }

    /** A note only: a CSV has no login to write. */
    fun noteOnly(f: FakeVaultContent) {
        f.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plan", "text")
    }

    /** No vault at all: a backup has nothing to hold. */
    fun noVault(f: FakeVaultContent) {
        f.dropPersonalVault()
    }

    fun opened(kind: ExportKind, fill: (FakeVaultContent) -> Unit = { oneLogin(it) }): Opened {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        m.onSnapshot(api.snapshot)
        fill(assertNotNull(api.fakeContent))
        val c = assertNotNull(m.content.value)
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(kind) })
        assertNotNull(c.state.exporting, "the export screen is open")
        return Opened(api, m, c)
    }
}
