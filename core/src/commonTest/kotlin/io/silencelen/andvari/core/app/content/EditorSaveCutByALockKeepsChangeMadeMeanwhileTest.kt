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
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The lock's road of an editor's save with a new file. An editor opens on a login at one revision and reads what it
 * shows; the account's other device changes the login's password, and the change reaches this device by a sync; the
 * editor then adds a file and saves its values (the password it read as it opened among them) with the user name
 * changed. A lock lands while the file goes up, before the item's put: the save is kept ([KeptSave]) and the next unlock
 * finishes it. Neither version may be lost: the other device's password, and the user name and the file saved here,
 * are each the item's or in a conflict copy this device lists. With no change meanwhile the same road ends as a plain
 * save: the item alone holds the edit, no copy. Over the real item engine, with the copy and the stores the host keeps
 * across the lock.
 */
class EditorSaveCutByALockKeepsChangeMadeMeanwhileTest {
    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = InMemoryFillSnapshots()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
    }

    /** One unlock of the same account: the same keys, a new object. */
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
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    /** One account on this device: its copy, and the stores the host keeps across a lock. */
    private inner class Bed {
        val r = ItemRig(DurableCache())
        val s = Stores()
        var account = unlock(r)
        var c: EngineVaultContent

        init {
            r.server.echo = true
            r.server.journal = true
            c = content(r.engine)
        }

        fun content(engine: ItemEngine): EngineVaultContent =
            EngineVaultContent(engine, r.crypto, TestHost(r), ContentKeeping(account, s.moves, s.keptSaves, s.files, s.applied, s.queue))
                .also { it.gate = TestOnlyOpenGate }

        /** The lock as the app interface runs it: the content closes, then the item engine, then the account's keys are wiped. */
        fun lock() {
            c.close()
            r.engine.close()
            account.wipe()
        }

        /** The next unlock: the account's keys again, and the engine started anew over the same copy and stores. */
        fun unlockAgain() {
            account = unlock(r)
            c = content(r.restarted())
        }
    }

    private val bank = LoginInput("Bank", "ana", "Old-pass-1", listOf("https://bank.example.com"), "", "", false)

    /** Every case runs under a bound: nothing here waits on anything but the lock it lands, so a longer wait is a fault. */
    private fun bounded(block: suspend () -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    /** The login added here and taken by the server; its id. */
    private suspend fun Bed.added(): String {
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
     * The editor's save of [input] for [itemId], with a lock landing while its new file goes up, before the item's put.
     * Answers what the save answered.
     */
    private suspend fun Bed.saveCutByALock(itemId: String, input: LoginInput): ActionResult = coroutineScope {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        r.server.hold = { route -> if (route == "upload" && entered.complete(Unit)) release.await() }
        val save = async { runCatching { c.saveLogin(itemId, input, null) } }
        entered.await()
        lock()
        release.complete(Unit)
        val answer = save.await()
        r.server.hold = null
        assertTrue(answer.isSuccess, "bed: the save cut short by the lock does not throw: ${answer.exceptionOrNull()}")
        answer.getOrThrow()
    }

    /** This device syncs until the finish, a conflict copy and a clearing put have gone round. */
    private suspend fun Bed.settle() {
        repeat(3) { c.syncQuietly() }
    }

    /** One version of the login as this device shows it: its user name, its password and the names of its files. */
    private data class Version(val itemId: String, val username: String?, val password: String?, val files: List<String>)

    private fun version(c: VaultContent, itemId: String): Version? {
        val d = c.itemDetail(itemId) ?: return null
        return Version(itemId, d.username, c.revealSecret(itemId, SecretField.PASSWORD), d.attachments.map { it.name })
    }

    /** The conflict copies of [itemId] this device lists: rows whose id is a copy's id of the item at a revision up to the server's. */
    private fun Bed.copies(itemId: String): List<String> {
        val ids = (1L..r.server.rev).mapTo(HashSet()) { ConflictCopy.id(r.crypto, itemId, it) }
        return c.state.items.map { it.itemId }.filter { it in ids }
    }

    /** Every version of [itemId] the person can see on this device: the item, then each conflict copy of it. */
    private fun Bed.seen(itemId: String): List<Version> = listOfNotNull(version(c, itemId)) + copies(itemId).mapNotNull { version(c, it) }

    @Test
    fun aPasswordChangedOnTheOtherDeviceWhileTheEditorWasOpen_isKeptBesideTheEdit_whenALockCutsTheSaveShort() = bounded {
        val b = Bed()
        val id = b.added()
        val atOpen = b.r.server.itemRows.getValue(id).rev
        b.c.openAttachmentDraft(id)
        val shown = shown(b.c, id)

        b.otherDeviceSetsPassword(id, "New-pass-2")
        b.c.syncQuietly()
        assertEquals("New-pass-2", b.c.revealSecret(id, SecretField.PASSWORD), "bed: the other device's change reached this device before the save")
        assertTrue(b.r.server.itemRows.getValue(id).rev > atOpen, "bed: the item moved since the editor opened")
        assertEquals("Old-pass-1", shown.password, "bed: the editor holds what it read as it opened")

        assertEquals(ActionResult.Ok, b.c.addAttachment("note.txt", "added here".encodeToByteArray()), "bed: the file is added")
        assertNotEquals(ActionResult.Ok, b.saveCutByALock(id, shown.withUsername("ana.home")), "bed: the lock cut the save short")
        assertNotNull(b.s.keptSaves.bytes, "bed: the save is kept for the next unlock")

        b.unlockAgain()
        b.settle()

        val seen = b.seen(id)
        assertTrue(seen.any { it.password == "New-pass-2" }, "the other device's password is lost (neither the item's nor in a copy it lists): $seen")
        assertTrue(seen.any { it.username == "ana.home" && "note.txt" in it.files }, "the user name and the file saved here are lost (neither the item's nor in a copy it lists): $seen")
        assertTrue(b.copies(id).size <= 1, "one copy at most: $seen")
        assertEquals(0, b.c.keptSavesWaiting(), "the kept save is finished")
    }

    @Test
    fun withNoChangeMeanwhile_theSameRoadEndsAsAPlainSave_noCopy() = bounded {
        val b = Bed()
        val id = b.added()
        b.c.openAttachmentDraft(id)
        val shown = shown(b.c, id)

        assertEquals(ActionResult.Ok, b.c.addAttachment("note.txt", "added here".encodeToByteArray()), "bed: the file is added")
        assertNotEquals(ActionResult.Ok, b.saveCutByALock(id, shown.withUsername("ana.home")), "bed: the lock cut the save short")
        assertNotNull(b.s.keptSaves.bytes, "bed: the save is kept for the next unlock")

        b.unlockAgain()
        b.settle()

        val seen = b.seen(id)
        assertEquals(1, seen.size, "the item alone, no copy: $seen")
        assertTrue(
            seen.single().let { it.username == "ana.home" && it.password == "Old-pass-1" && "note.txt" in it.files },
            "the item holds the user name and the file saved here, and the password it had: $seen",
        )
        assertEquals(1, b.r.server.itemRows.values.count { !it.deleted }, "one item at the server")
        assertEquals(0, b.c.keptSavesWaiting(), "the kept save is finished")
    }
}
