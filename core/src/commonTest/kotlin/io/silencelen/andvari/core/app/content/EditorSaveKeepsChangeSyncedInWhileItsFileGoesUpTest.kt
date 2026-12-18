package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.FakeItemServer
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.ItemTransport
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An editor's save with a new file, over a change that reaches this device while the file goes up. The editor opens on
 * a login at revision N and adds a file. Save is pressed with the item still held at N, so the save reads the item at N
 * and builds its document from it. While the file goes up, the account's other device changes the login's password and
 * a sync brings that change here: this device then holds the item at N+1. Then the upload ends and the save's put goes.
 * Neither version may be lost. Read at the server: the put, the server's answer to it, the item and its conflict copies.
 * Over the real item engine and the real content, with the stores the host keeps, on a fake server that grades a put as
 * the real server does; each answer it gives to a pushed change is recorded as it leaves it.
 */
class EditorSaveKeepsChangeSyncedInWhileItsFileGoesUpTest {
    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = InMemoryFillSnapshots()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
    }

    /** One unlock of the account: its keys, as the host opens them. */
    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "ab".repeat(16)
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    /** The fake server, each answer it gives to a pushed change recorded as it leaves it: the change, then the answer. */
    private class Answers(val inner: FakeItemServer) : ItemTransport by inner {
        val given = ArrayList<Pair<Mutation, MutationResult>>()

        override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
            val a = inner.push(mutations)
            if (a is WireResult.Ok) {
                for (m in mutations) a.value.results.firstOrNull { it.mutationId == m.mutationId }?.let { given += m to it }
            }
            return a
        }
    }

    /** One account on this device: the item engine over the fake server, and the content over it with the host's stores. */
    private inner class Bed {
        val r = ItemRig(DurableCache())
        val net = Answers(r.server)
        val engine = ItemEngine(net, r.source, r.gate, r.cache, r.userId, r.crypto, { r.now })
        val c: EngineVaultContent

        init {
            r.server.echo = true
            r.server.journal = true
            val s = Stores()
            c = EngineVaultContent(engine, r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue))
                .also { it.gate = TestOnlyOpenGate }
        }
    }

    private val bank = LoginInput("Bank", "ana", "pw-old1", listOf("https://bank.example.com"), "", "", false)

    /** Every case runs under a bound: nothing here waits on anything but the upload it holds, so a longer wait is a fault. */
    private fun bounded(block: suspend () -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    /** The login added here and taken by the server, after this device's first sync; its id. */
    private suspend fun Bed.added(): String {
        assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: this device's first sync")
        assertEquals(ActionResult.Ok, c.saveLogin(null, bank, null), "bed: the login is added")
        return c.state.items.single { it.name == "Bank" }.itemId
    }

    /** What the login's editor shows as it opens, each field read once, the password shown with it. */
    private fun shown(c: VaultContent, itemId: String): LoginInput {
        val d = assertNotNull(c.itemDetail(itemId), "bed: the login opens")
        return LoginInput(
            d.name, d.username.orEmpty(), c.revealSecret(itemId, SecretField.PASSWORD).orEmpty(), d.uris,
            c.revealSecret(itemId, SecretField.NOTES).orEmpty(), c.revealSecret(itemId, SecretField.TOTP_SECRET).orEmpty(), d.favorite,
        )
    }

    /** These values with the user name typed in the editor. */
    private fun LoginInput.withUsername(typed: String) = LoginInput(name, typed, password, uris, notes, totp, favorite)

    /** The account's other device changes the login's password: the server holds the change at a new revision. */
    private fun Bed.otherDeviceSetsPassword(itemId: String, password: String) {
        val row = assertNotNull(r.server.itemRows[itemId], "bed: the server holds the item")
        val opened = r.codec.openCounted(r.personalKey, row)
        val doc = opened.doc.copy(login = opened.doc.login?.copy(password = password))
        val up = r.codec.seal(r.personalKey, r.personal, itemId, doc, itemV = opened.itemV + 1)
        val rev = ++r.server.rev
        r.server.itemRows[itemId] = SyncItem(itemId, r.personal, rev, row.createdAt, rev, false, false, up.formatVersion, up.attachmentIds, up.blob)
    }

    /**
     * The editor's save of [input] for [itemId], with [meanwhile] run while its new file goes up: the server holds the
     * upload until [meanwhile] is done, and only then answers it. Answers what the save answered.
     */
    private suspend fun Bed.saveWhileTheFileGoesUp(itemId: String, input: LoginInput, meanwhile: suspend () -> Unit): ActionResult = coroutineScope {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        r.server.hold = { route -> if (route == "upload" && entered.complete(Unit)) release.await() }
        val save = async { c.saveLogin(itemId, input, null) }
        entered.await()
        try {
            meanwhile()
        } finally {
            release.complete(Unit)
        }
        val answer = save.await()
        r.server.hold = null
        answer
    }

    /** This device syncs until the conflict copy and the clearing put have gone round. */
    private suspend fun Bed.settle() {
        repeat(3) { assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: this device syncs") }
    }

    /** One version of the login as the server holds it: its user name, its password and the names of its files. */
    private data class Held(val itemId: String, val username: String?, val password: String?, val files: List<String>)

    private fun Bed.held(itemId: String): Held? {
        val row = r.server.itemRows[itemId]?.takeIf { !it.deleted && it.blob != null } ?: return null
        val doc = r.codec.open(r.personalKey, row)
        return Held(itemId, doc.login?.username, doc.login?.password, doc.attachments.map { it.name })
    }

    /** The conflict copies of [itemId] the server holds: rows whose id is a copy's id of the item at a revision up to the server's. */
    private fun Bed.copiesAtServer(itemId: String): List<String> {
        val ids = (1L..r.server.rev).mapTo(HashSet()) { ConflictCopy.id(r.crypto, itemId, it) }
        return r.server.itemRows.values.filter { it.itemId in ids && !it.deleted }.map { it.itemId }
    }

    /** Every version of [itemId] the server holds: the item, then each conflict copy of it. */
    private fun Bed.atServer(itemId: String): List<Held> = listOfNotNull(held(itemId)) + copiesAtServer(itemId).mapNotNull { held(it) }

    /** The save's put (the first put of [itemId] that carries the user name typed in the editor) and the server's answer to it. */
    private fun Bed.savesPut(itemId: String, typed: String): Pair<Mutation, MutationResult> = assertNotNull(
        net.given.firstOrNull { (m, _) -> m.itemId == itemId && m.op == MutationOp.PUT && r.pushedDoc(m).login?.username == typed },
        "bed: the save's put reached the server",
    )

    /**
     * PROVES, at the server: the other device's change is not lost. The put goes from N, the server answers it as a
     * conflict, the other device's version is kept as a conflict copy, and the editor's values (the user name typed here,
     * the password it read as it opened and the file added here) stand as the item.
     *
     * RED TODAY: write fixes the put's base once, before the uploads (ContentController.kt:1073), and passes none, since
     * the item had not moved when Save was pressed. It then uploads the file, waiting on the server (:1091-1100), and
     * calls the engine with that base (:1110). The engine reads the held row only then (ItemEngine.kt:3910) and puts from
     * it (:3977): from N+1, with a document read at N. The server applies the put as a plain update, and "the other
     * device's password is lost (neither the item's nor in a copy the server holds)" fails: the server holds the item
     * alone, with the password read at N.
     *
     * GREEN WITH: write reads the item's revision again once the files are up. Where it moved since the save read it, the
     * put goes from the older of the revision the editor opened on and the one the save read, with no fold of the item's
     * waiting puts.
     */
    @Test
    fun aPasswordChangedOnTheOtherDeviceAndSyncedInWhileTheFileGoesUp_isKeptAsAConflictCopy_andTheEditStandsAsTheItem() = bounded {
        val b = Bed()
        val id = b.added()
        val atOpen = b.r.server.itemRows.getValue(id).rev
        b.c.openAttachmentDraft(id)
        val shown = shown(b.c, id)
        assertEquals(ActionResult.Ok, b.c.addAttachment("note.txt", "added here".encodeToByteArray()), "bed: the file is added")
        assertEquals(atOpen, b.engine.item(id)?.rev, "bed: this device holds the item at the revision the editor opened on as Save is pressed")

        var heldOnceUp = 0L
        val answer = b.saveWhileTheFileGoesUp(id, shown.withUsername("ana.home")) {
            b.otherDeviceSetsPassword(id, "pw-new2")
            assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: this device syncs while the file goes up")
            heldOnceUp = b.r.server.itemRows.getValue(id).rev
            assertEquals(heldOnceUp, b.engine.item(id)?.rev, "bed: the sync moved the item this device holds while the file went up")
            assertEquals("pw-new2", b.c.revealSecret(id, SecretField.PASSWORD), "bed: the other device's change reached this device while the file went up")
        }
        assertEquals(ActionResult.Ok, answer, "the save is taken")
        b.settle()

        val atServer = b.atServer(id)
        assertTrue(atServer.any { it.password == "pw-new2" }, "the other device's password is lost (neither the item's nor in a copy the server holds): $atServer")
        val (put, said) = b.savesPut(id, "ana.home")
        assertEquals(atOpen, put.baseItemRev, "the put goes from the revision the editor opened on ($atOpen), not the one held once the file was up ($heldOnceUp)")
        assertEquals(MutationStatus.CONFLICT, said.status, "the server answers the put as a conflict")
        val copies = b.copiesAtServer(id).mapNotNull { b.held(it) }
        assertEquals(1, copies.size, "one conflict copy at the server: $atServer")
        assertEquals("pw-new2", copies.single().password, "the conflict copy keeps the other device's version: $atServer")
        val item = assertNotNull(b.held(id), "the server holds the item")
        assertTrue(
            item.username == "ana.home" && item.password == "pw-old1" && "note.txt" in item.files,
            "the editor's values stand as the item (the user name typed here, the password it read as it opened, the file added here): $atServer",
        )
    }

    /**
     * CONTROL, green with and without the re-read: the same save with nothing synced in while its file goes up goes as a
     * plain put from N. The server applies it, the item alone holds the edit and the file, and no copy is made.
     */
    @Test
    fun withNothingSyncedInWhileTheFileGoesUp_theSameSaveIsAPlainPut_noCopy() = bounded {
        val b = Bed()
        val id = b.added()
        val atOpen = b.r.server.itemRows.getValue(id).rev
        b.c.openAttachmentDraft(id)
        val shown = shown(b.c, id)
        assertEquals(ActionResult.Ok, b.c.addAttachment("note.txt", "added here".encodeToByteArray()), "bed: the file is added")

        val answer = b.saveWhileTheFileGoesUp(id, shown.withUsername("ana.home")) {
            assertEquals(atOpen, b.engine.item(id)?.rev, "bed: nothing moved the item this device holds while the file goes up")
        }
        assertEquals(ActionResult.Ok, answer, "the save is taken")
        b.settle()

        val atServer = b.atServer(id)
        val (put, said) = b.savesPut(id, "ana.home")
        assertEquals(atOpen, put.baseItemRev, "the put goes from the revision the editor opened on ($atOpen)")
        assertEquals(MutationStatus.APPLIED, said.status, "the server applies the put: a plain put")
        assertEquals(1, atServer.size, "the item alone, no copy: $atServer")
        assertTrue(
            atServer.single().let { it.username == "ana.home" && it.password == "pw-old1" && "note.txt" in it.files },
            "the item holds the user name and the file saved here, and the password it had: $atServer",
        )
        assertEquals(1, b.r.server.itemRows.values.count { !it.deleted }, "one item at the server")
    }
}
