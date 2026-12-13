package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentSource
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeContentSource
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.DecryptedItemVersion
import io.silencelen.andvari.core.client.DeletedItemView
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.items.DeletedVault
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The fake app reads what it needs of a content a lock closed from the copy itself, never from the closed content's
 * state, which is empty: a locked account's count of changes waiting in memory, and whether the next unlock carries the
 * copy on. And the stand-in's content, once closed, hands out nothing of its opening through any member, nor through
 * an answer to a read that was out when it closed.
 */
class FakeClosedContentTest {
    @Test
    fun whatWaitsInMemoryIsStillCountedWhileTheVaultIsLocked() {
        val app = FakeScenes.at(FakeScene.OPENED_OTHER_INSTANCE)
        val c = assertNotNull(app.fakeContent)
        app.script.policyCopyRemoved(notSent = 0)
        c.setOffline(true)
        assertEquals(ActionResult.Ok, await { c.saveLogin(null, LoginInput("Bank", "me", "pw", listOf("https://bank.test"), "", "", false), null) })
        assertEquals(1, app.waitingInMemory(), "it could")
        app.lock()
        assertEquals(AppPhase.LOCKED, app.snapshot.phase)
        assertEquals(1, app.waitingInMemory(), "locked, the change still waits in the copy in memory")
    }

    @Test
    fun aCopyItsServerStoppedIsNotCarriedIntoTheNextUnlock() {
        val app = FakeScenes.at(FakeScene.OPENED_OTHER_INSTANCE)
        val c = assertNotNull(app.fakeContent)
        c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        c.stopServer()
        assertTrue(c.state.serverStopped, "it could")
        app.lock()
        assertEquals(VaultUnlockResult.DONE, await { app.unlock(assertNotNull(app.snapshot.locked), PW) })
        val next = assertNotNull(app.fakeContent)
        assertFalse(next.state.items.any { it.name == "Bank" }, "the stopped copy was opened again: ${next.state.items.map { it.name }}")
    }

    // ---- every member that hands out data, once closed ----

    private val team = "00000000-0000-4000-8000-0000000000aa"
    private val strong = "correct horse Battery 9 staple"

    /**
     * Each member below held something of the opening right before the close (said first, "it could"), so that its
     * nothing afterwards is the close's and not what it held anyway.
     */
    @Test
    fun everyMemberThatHandedSomethingBeforeTheCloseHandsNothingOnceClosed() = runBlocking<Unit> {
        val crypto = createCryptoProvider()
        val queue = InMemorySaveQueue()
        val c = FakeVaultContent(crypto, queue)
        c.addSharedVault(team, "Team", VaultAccess.ROLE_OWNER, VaultStanding.VERIFIED)
        val bank = c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw-old", "https://bank.example")
        val mail = c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Mail", "me", "pw-mail", "https://mail.example")
        val card = c.seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Visa", "4111111111111111", "12", "2030")
        assertEquals(ActionResult.Ok, c.saveLogin(bank, LoginInput("Bank", "me", "pw-new", listOf("https://bank.example"), "", "", false), null))
        val file = c.seedAttachment(bank, "scan.txt", "page one".encodeToByteArray())
        // A login caught by an extension, dated ahead of the clock: listed to be checked, not saved by itself.
        assertEquals(ActionResult.Ok, c.syncQuietly(), "the key the extensions seal to is published")
        assertEquals(SaveQueued.QUEUED, ContentCapture.queue(queue, crypto, assertNotNull(ContentCapture.webSite("shop.test", "https")), "ana", "s3cret", c.nowMs + 86_400_000L))
        assertEquals(ActionResult.Ok, c.readSaveQueue())
        val caught = assertNotNull(c.state.pendingSaves.singleOrNull(), "it could: a caught login is listed").id
        assertEquals(ActionResult.Ok, c.openItemHistory(bank))
        val rev = assertNotNull(c.state.history?.versions?.firstOrNull(), "it could: the history is open").rev
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.CSV))

        // Before the close: what each member hands.
        assertEquals("pw-old", c.historyPassword(bank, rev), "it could: an earlier password")
        assertEquals(listOf("Team"), c.moveTargets(bank).map { it.name }, "it could: a vault to move into")
        assertTrue(c.canMoveOut(bank), "it could: a move out")
        assertNotNull(c.cardExpiry(card), "it could: the card's expiry")
        assertEquals("4111111111111111", c.fillCardField(card, "number"), "it could: the card's number")
        assertEquals("4111111111111111", c.fillCardFieldUnrecorded(card, "number"), "it could: the card's number, unrecorded")
        assertTrue(c.recordFillPicked(bank), "it could: a pick recorded")
        assertTrue(c.recordFillPickedAt(bank, c.nowMs), "it could: a pick recorded at a time")
        assertNotNull(c.csvFile(true, true), "it could: the CSV of the open export")
        assertNotNull(c.state.exporting, "it could: the export is still open at the close")
        assertEquals("s3cret", c.pendingSavePassword(caught), "it could: the caught login's password")
        val opened = c.readAttachment(bank, file)
        assertEquals("page one", opened.bytes?.decodeToString(), "it could: the file's bytes")
        assertNotNull(c.spaceForMoveEverything(team, null, emptyList()), "it could: the space check")
        // Offline: a move that cannot finish is kept, and a save whose file cannot go up is kept with its open editor.
        c.setOffline(true)
        assertIs<ActionResult.Failed>(c.moveOrCopyItem(mail, team, true), "it could: the move is kept to finish")
        assertEquals(1, c.movesWaiting(), "it could: the move waits")
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("a.bin", ByteArray(1) { 7 }))
        assertIs<ActionResult.Failed>(c.saveLogin(null, LoginInput("Doc", "me", "pw-doc", listOf("https://doc.example"), "", "", false), null))
        assertEquals(1, c.keptSavesWaiting(), "it could: the save with its file is kept")

        c.close()

        assertNull(c.historyPassword(bank, rev), "an earlier password of the history that was open")
        assertEquals(emptyList(), c.moveTargets(bank), "the vaults to move into")
        assertFalse(c.canMoveOut(bank), "a move out")
        assertNull(c.cardExpiry(card), "the card's expiry")
        assertNull(c.fillCardField(card, "number"), "the card's number to fill")
        assertNull(c.fillCardFieldUnrecorded(card, "number"), "the card's number, unrecorded")
        assertFalse(c.recordFillPicked(bank), "a pick recorded")
        assertFalse(c.recordFillPickedAt(bank, c.nowMs), "a pick recorded at a time")
        assertNull(c.csvFile(true, true), "the CSV of the export that was open")
        assertNull(c.keptSavesWaiting(), "the kept saves")
        assertNull(c.movesWaiting(), "the moves waiting")
        assertNull(c.pendingSavePassword(caught), "the caught login's password")
        val read = c.readAttachment(bank, file)
        assertEquals("", read.name, "a file's name")
        assertNull(read.bytes, "a file's bytes")
        assertNull(read.error, "a line about the file")
        assertNull(c.spaceForMoveEverything(team, null, emptyList()), "the space check")

        // A backup is an export of its own kind: another opening, with the backup open at its close.
        val b = FakeVaultContent(crypto)
        b.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        assertEquals(ActionResult.Ok, b.openExport(ExportKind.BACKUP))
        assertNotNull(b.backupFile(strong, strong), "it could: a backup file")
        assertNotNull(b.state.exporting, "it could: the backup is still open at the close")
        b.close()
        assertNull(b.backupFile(strong, strong), "a backup file")
    }

    // ---- an answer to a read that was out when the content closed ----

    /** The stand-in's source with one answer held until [release]: a request out when the content closes. */
    private class Held(val f: FakeContentSource) : ContentSource by f {
        private var gate: CompletableDeferred<Unit>? = null
        fun holdNext() {
            gate = CompletableDeferred()
        }
        fun release() {
            gate?.complete(Unit)
        }
        private suspend fun hold() {
            gate?.await()
            gate = null
        }
        override suspend fun itemVersions(itemId: String, vaultId: String): ItemResult<List<DecryptedItemVersion>> {
            hold()
            return f.itemVersions(itemId, vaultId)
        }
        override suspend fun deletedItems(): ItemResult<List<DeletedItemView>> {
            hold()
            return f.deletedItems()
        }
        override suspend fun deletedVaults(): ItemResult<List<DeletedVault>> {
            hold()
            return f.deletedVaults()
        }
    }

    private class Opened(val held: Held, val c: ContentController, val seen: ArrayList<ContentState>)

    /** A controller over the held source with the login Bank (an earlier version, "pw-old"), a row in the bin and a deleted shared vault. */
    private fun opened(): Opened {
        val f = FakeContentSource(createCryptoProvider())
        val doc = ItemDoc(type = "login", name = "Bank", login = LoginData(username = "me", password = "pw-new", uris = listOf("https://bank.example")))
        f.live["bank"] = VaultItem("bank", FakeVaultContent.PERSONAL_VAULT_ID, 2, f.nowMs, doc)
        f.versions["bank"] = mutableListOf(DecryptedItemVersion(1, f.nowMs, doc.copy(login = LoginData(username = "me", password = "pw-old", uris = listOf("https://bank.example")))))
        f.deleted["gone"] = DeletedItemView("gone", FakeVaultContent.PERSONAL_VAULT_ID, f.nowMs - 86_400_000L, ItemDoc(type = "login", name = "Gone", login = LoginData(username = "me", password = "pw-gone")))
        f.deletedVaultList += DeletedVault("old-team", "Old team", f.nowMs - 86_400_000L, f.nowMs + 6 * 86_400_000L, "AAAAAAAAAAAAAAAAAAAAAA==", true)
        val h = Held(f)
        val c = ContentController(h, f.crypto, f, null)
        c.publish()
        assertTrue(c.state.items.any { it.name == "Bank" }, "it could: the list")
        val seen = ArrayList<ContentState>()
        c.observe { seen += it }
        return Opened(h, c, seen)
    }

    /** What a closed content's flow, state and listeners hand after a late answer: nothing of the read. */
    private fun assertNothingOfTheRead(o: Opened, atClose: Int, what: String) {
        val c = o.c
        assertNull(c.state.history, "$what: the state's history")
        assertNull(c.state.trash, "$what: the state's bin")
        assertNull(c.state.deletedVaults, "$what: the state's deleted vaults")
        assertNull(c.states.value.history ?: c.states.value.trash ?: c.states.value.deletedVaults, "$what: the flow")
        assertEquals(emptyList(), o.seen.drop(atClose), "$what: a listener of before was handed")
        val late = ArrayList<ContentState>()
        c.observe { late += it }.close()
        assertEquals(emptyList(), late, "$what: a new listener was handed")
    }

    /** An item's history asked for before the close, answered after it: nothing of it is kept or handed. */
    @Test
    fun aHistoryReadAnsweredAfterTheCloseHandsNoEarlierPassword() = runBlocking<Unit> {
        val o = opened()
        o.held.holdNext()
        val read = async(start = CoroutineStart.UNDISPATCHED) { o.c.openItemHistory("bank") }
        assertTrue(read.isActive, "the read waits on its answer")
        val atClose = o.seen.size
        o.c.close()
        o.held.release()
        assertEquals(ActionResult.NotDone(null), read.await(), "the read's answer")
        assertNull(o.c.historyPassword("bank", 1), "an earlier password, through the closed content")
        assertNothingOfTheRead(o, atClose, "the history")
        assertEquals(ActionResult.NotDone(null), o.c.restoreItemVersion("bank", 1), "a restore of the earlier version")
    }

    /** The bin asked for before the close, answered after it: no member, flow or listener hands a row of it. */
    @Test
    fun aBinReadAnsweredAfterTheCloseHandsNoRowOfIt() = runBlocking<Unit> {
        val o = opened()
        o.held.holdNext()
        val read = async(start = CoroutineStart.UNDISPATCHED) { o.c.openTrash() }
        assertTrue(read.isActive, "the read waits on its answer")
        val atClose = o.seen.size
        o.c.close()
        o.held.release()
        assertEquals(ActionResult.NotDone(null), read.await(), "the read's answer")
        assertNothingOfTheRead(o, atClose, "the bin")
        assertEquals(ActionResult.NotDone(null), o.c.restoreFromTrash("gone"), "a restore from the bin")
        assertEquals(ActionResult.NotDone(null), o.c.purgeFromTrash("gone"), "a delete for good")
        assertNull(o.c.state.notice, "a line of the bin")
    }

    /**
     * A deletion for good the server answered as done but did not store is kept to be said at the next whole read of the
     * bin. A bin read out when the content closes and answered after it uses nothing of that record: the next opening's
     * bin still says the server did not store it.
     */
    @Test
    fun aBinReadAnsweredAfterTheCloseLeavesTheNextOpeningItsNotStoredLine() = runBlocking<Unit> {
        val o = opened()
        val f = o.held.f
        assertEquals(ActionResult.Ok, o.c.openTrash())
        f.trashActionsStoreNothing = true
        assertEquals(ActionResult.Ok, o.c.purgeFromTrash("gone"), "answered as done, stored nothing")
        o.held.holdNext()
        val read = async(start = CoroutineStart.UNDISPATCHED) { o.c.openTrash() }
        assertTrue(read.isActive, "the read waits on its answer")
        o.c.close()
        o.held.release()
        assertEquals(ActionResult.NotDone(null), read.await(), "the read's answer")
        val next = ContentController(f, f.crypto, f, null)
        next.publish()
        assertEquals(ActionResult.Ok, next.openTrash())
        assertEquals(ContentNoticeKind.NOT_DONE_ON_SERVER, next.state.noticeKind, "the next opening's line: ${next.state.notice}")
    }

    /** The deleted shared vaults asked for before the close, answered after it: nothing hands one of them. */
    @Test
    fun aDeletedVaultsReadAnsweredAfterTheCloseHandsNoneOfThem() = runBlocking<Unit> {
        val o = opened()
        o.held.holdNext()
        val read = async(start = CoroutineStart.UNDISPATCHED) { o.c.openDeletedVaults() }
        assertTrue(read.isActive, "the read waits on its answer")
        val atClose = o.seen.size
        o.c.close()
        o.held.release()
        assertEquals(ActionResult.NotDone(null), read.await(), "the read's answer")
        assertNothingOfTheRead(o, atClose, "the deleted vaults")
        assertNull(o.c.vaultName("old-team"), "a deleted vault's name")
    }
}
