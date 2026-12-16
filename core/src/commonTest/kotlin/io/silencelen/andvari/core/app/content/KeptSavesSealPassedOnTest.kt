package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Saves kept to finish (each new file's upload got no answer) of one item, and of two: a save that lands passes on the
 * seal of the row it put itself, whether it landed as the later one or with its files only, to the saves of its item
 * kept after it; a row another device put, brought in by the pull after that landing, makes those the older ones. The
 * last line of a finish names every save whose content was not kept and every save that was given up, each line once.
 */
class KeptSavesSealPassedOnTest {
    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = InMemoryFillSnapshots()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
    }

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

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://example.com"), "", "", false)

    private class Walk(val r: ItemRig, val cache: DurableCache, val s: Stores) {
        lateinit var c: EngineVaultContent
        lateinit var account: OpenedAccount
        lateinit var id: String
        var mail: String? = null
        val fileIds = ArrayList<String>()
        var basePushes = 0
    }

    /** Every case runs under a bound: nothing here waits on anything, so a wait is a fault. */
    private fun <T> bounded(block: suspend () -> T): T = runBlocking { withTimeout(60_000) { block() } }

    private fun Walk.reopen() {
        c.close()
        account = unlock(r)
        c = EngineVaultContent(r.restarted(), r.crypto, TestHost(r), ContentKeeping(account, s.moves, s.keptSaves, s.files, s.applied, s.queue))
    }

    private fun Walk.kept(itemId: String, name: String) = bounded {
        val before = c.keptSavesWaiting() ?: 0
        c.openAttachmentDraft(itemId)
        assertEquals(ActionResult.Ok, c.addAttachment("note.txt", name.encodeToByteArray()))
        fileIds += assertNotNull(c.state.attachmentDraft).added.single().id
        assertNotEquals(ActionResult.Ok, c.saveLogin(itemId, login(name), null))
        assertEquals(before + 1, c.keptSavesWaiting(), "kept to finish")
    }

    /**
     * "Bank" (and "Mail" where [withMail]) saved and synced; then, offline, each step: "W:<name>" a change of Bank that
     * waits; "K:<name>" a kept save of Bank, "M:<name>" one of Mail, each followed by the app opened again.
     */
    private fun walk(vararg made: String, withMail: Boolean = false): Walk = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        r.server.echo = true
        r.server.checkAttachmentRefs = true
        val s = Stores()
        val w = Walk(r, cache, s)
        w.account = unlock(r)
        w.c = EngineVaultContent(r.engine, r.crypto, TestHost(r), ContentKeeping(w.account, s.moves, s.keptSaves, s.files, s.applied, s.queue))
        assertEquals(ActionResult.Ok, w.c.saveLogin(null, login("Bank"), null))
        w.id = w.c.state.items.single { it.name == "Bank" }.itemId
        if (withMail) {
            assertEquals(ActionResult.Ok, w.c.saveLogin(null, login("Mail"), null))
            w.mail = w.c.state.items.single { it.name == "Mail" }.itemId
        }
        r.server.offline = true
        for (step in made) {
            val name = step.substringAfter(':')
            when (step.substringBefore(':')) {
                "W" -> {
                    assertEquals(ActionResult.Ok, w.c.saveLogin(w.id, login(name), null))
                    assertTrue(cache.pending().any { it.itemId == w.id }, "the change waits")
                }
                "K" -> { w.kept(w.id, name); w.reopen() }
                "M" -> { w.kept(assertNotNull(w.mail), name); w.reopen() }
            }
        }
        w
    }

    /** The server answers; [extra] runs at the start of each call it takes (it may turn the server off for that call). */
    private fun Walk.online(extra: suspend (String) -> Unit = {}) {
        r.server.offline = false
        basePushes = r.server.pushes.size
        r.server.hold = { route -> extra(route) }
    }

    /** Another device's change of [itemId] at the server, the first time a pull is asked after [pushes] pushes of this walk. */
    private fun Walk.otherAtPullAfter(pushes: Int, name: String, itemId: String = id): () -> Boolean {
        var done = false
        online { route ->
            if (route == "pull" && !done && r.server.pushes.size == basePushes + pushes) {
                done = true
                otherDevice(name, itemId)
            }
        }
        return { done }
    }

    private fun Walk.sync(times: Int = 2) = bounded { repeat(times) { c.syncQuietly() } }

    /** Another device's change of [itemId] at the server (a new revision), with no files. */
    private fun Walk.otherDevice(name: String, itemId: String = id) {
        val up = r.codec.seal(r.personalKey, r.personal, itemId, ItemDoc(type = "login", name = name, login = LoginData(username = "me", password = "pw-$name")), itemV = (r.server.itemRows[itemId]?.let { r.codec.openCounted(r.personalKey, it).itemV } ?: 0) + 1)
        val rev = ++r.server.rev
        r.server.itemRows[itemId] = SyncItem(itemId, r.personal, rev, 0, rev, false, false, up.formatVersion, up.attachmentIds, up.blob)
    }

    private fun Walk.uploadsAnswer(vararg answers: Pair<Int, String>?) {
        var n = 0
        r.server.offline = false
        basePushes = r.server.pushes.size
        r.server.hold = { route -> if (route == "upload") r.server.uploadRefuseWith = answers.getOrNull(n++) }
    }

    private fun Walk.fileName(f: String): String = fileIds.indexOf(f).let { if (it < 0) "?" + f.take(6) else "f$it" }

    private fun Walk.report(case: String) {
        val rows = r.server.itemRows.values.filter { !it.deleted }.map { row ->
            "${r.codec.open(r.personalKey, row).name}(rev=${row.rev},conflict=${row.conflict},files=${row.attachmentIds.map { fileName(it) }})"
        }
        println("ET4|$case|server=$rows|uploads=${r.server.uploads.map { fileName(it) }}|pending=${cache.pending().size}|kept=${c.keptSavesWaiting()}|notice=${c.state.notice}")
    }

    /** The server holds [itemId] once as [name] with exactly [files], each held and sent once; the device shows the same. */
    private fun Walk.ends(case: String, name: String, files: Set<String>, itemId: String = id) {
        report(case)
        assertFalse(r.server.itemRows.values.any { it.conflict }, "$case: no conflict copy")
        val row = assertNotNull(r.server.itemRows[itemId])
        assertEquals(name, r.codec.open(r.personalKey, row).name, "$case: the server's content")
        assertEquals(files.map { fileName(it) }.sorted(), row.attachmentIds.map { fileName(it) }.sorted(), "$case: the server's files")
        assertEquals(row.attachmentIds.size, row.attachmentIds.distinct().size, "$case: each file named once")
        for (f in files) assertTrue(r.server.attachments.containsKey(f), "$case: the server holds ${fileName(f)}")
        for (f in files) assertEquals(1, r.server.uploads.count { it == f }, "$case: ${fileName(f)} sent once")
        assertEquals(name, c.state.items.single { it.itemId == itemId }.name, "$case: the device shows it")
        c.openAttachmentDraft(itemId)
        val onDevice = assertNotNull(c.state.attachmentDraft).kept.map { fileName(it.id) }.sorted()
        c.closeAttachmentDraft()
        assertEquals(files.map { fileName(it) }.sorted(), onDevice, "$case: the device's files")
        assertTrue(cache.pending().isEmpty(), "$case: nothing waits")
        assertEquals(0, c.keptSavesWaiting(), "$case: nothing stays kept")
    }

    private fun only(name: String) = ContentCopy.filesOnly(name, false)

    private fun refused(name: String) =
        ContentCopy.keptSaveGivenUp(name, newItem = false, files = 1, why = ContentCopy.forFailure(ItemFailure.Refused("no_grant", 403), ContentCopy.During.SAVE))

    // ---- the seal a landing passes on is that of the row it put ----

    /** Kept 1 lands; the pull after it brings another device's change: kept 2 is the older one, its file only, said. */
    @Test fun thePullAfterTheFirstLandingBringsAnotherChange_theSecondIsTheOlder() {
        val w = walk("K:Bank kept 1", "K:Bank kept 2")
        val injected = w.otherAtPullAfter(1, "Bank other")
        w.sync()
        assertTrue(injected(), "the other device's change came in with the pull after the first landing")
        w.ends("pull-after-landing", "Bank other", setOf(w.fileIds[1]))
        assertEquals(only("Bank kept 2"), w.c.state.notice)
    }

    /** Kept 1, a change that waits, kept 2; the change lands first: kept 1 adds its file, kept 2 lands over it. */
    @Test fun keptWaitingKept_theChangeLandsFirst_theLastSaveWithBothFiles() {
        val w = walk("K:Bank kept 1", "W:Bank latest", "K:Bank kept 2")
        w.online()
        w.sync()
        w.ends("kwk-drain", "Bank kept 2", w.fileIds.toSet())
        assertEquals(only("Bank kept 1"), w.c.state.notice, "kept 1 is older than the change that waited: its file only, said")
    }

    /** The same, where the change's first push gets no answer, so the kept saves are finished before it lands. */
    @Test fun keptWaitingKept_theKeptSavesFirst_theLastSaveWithBothFiles() {
        val w = walk("K:Bank kept 1", "W:Bank latest", "K:Bank kept 2")
        var n = 0
        w.online { route -> w.r.server.offline = route == "push" && ++n == 1 }
        w.sync(3)
        w.ends("kwk-kept", "Bank kept 2", w.fileIds.toSet())
        assertEquals(only("Bank kept 1"), w.c.state.notice, "kept 1 is older than the change that waited: its file only, said")
    }

    /** Kept 1 lands with its file only; the pull after it brings another device's change: kept 2 is the older one too. */
    @Test fun thePullAfterAFilesOnlyLandingBringsAnotherChange_theLaterIsTheOlder() {
        val w = walk("K:Bank kept 1", "W:Bank latest", "K:Bank kept 2")
        // The change that waited is pushed by the sync's drain, kept 1 by its finish: the pull after that one.
        val injected = w.otherAtPullAfter(2, "Bank other")
        w.sync()
        assertTrue(injected(), "the other device's change came in with the pull after the files-only landing")
        w.ends("pull-after-files-only", "Bank other", setOf(w.fileIds[1]))
        assertEquals(only("Bank kept 1") + " " + only("Bank kept 2"), w.c.state.notice)
    }

    /** Another device's change is held before kept 1 lands with its file only: kept 2 is the older one, as before. */
    @Test fun anotherChangeHeldBeforeAFilesOnlyLanding_theLaterIsTheOlder() {
        val w = walk("K:Bank kept 1", "W:Bank latest", "K:Bank kept 2")
        val injected = w.otherAtPullAfter(1, "Bank other")
        w.sync()
        assertTrue(injected(), "the other device's change came in with the pull after the change that waited")
        w.ends("other-before-files-only", "Bank other", w.fileIds.toSet())
        assertEquals(only("Bank kept 1") + " " + only("Bank kept 2"), w.c.state.notice)
    }

    // ---- the store of kept saves locked at the moment the seal is passed on ----

    /**
     * The account's records lock at the pull after the landing that passes the seal on: nothing throws, the later save
     * finishes in that same finish as the older one (its file only) and [said] says so; the next unlock ends the item so.
     */
    private fun lockedAtThePullAfter(pushes: Int, vararg made: String, endsAs: String, said: String) {
        val w = walk(*made)
        var locked = false
        w.online { route ->
            if (route == "pull" && !locked && w.r.server.pushes.size == w.basePushes + pushes) {
                locked = true
                w.account.wipe()
            }
        }
        w.sync()
        w.report("locked")
        assertTrue(locked, "the account's records were locked at the pull after the landing")
        assertEquals(endsAs, w.r.codec.open(w.r.personalKey, assertNotNull(w.r.server.itemRows[w.id])).name, "the later save is the older one")
        assertEquals(said, w.c.state.notice, "the later save is the older one: said")
        w.reopen()
        w.online()
        w.sync()
        w.ends("locked-next", endsAs, w.fileIds.toSet())
    }

    @Test fun storeLockedAtTheLanding_theLaterIsTheOlder() =
        lockedAtThePullAfter(1, "K:Bank kept 1", "K:Bank kept 2", endsAs = "Bank kept 1", said = only("Bank kept 2"))

    @Test fun storeLockedAtTheFilesOnlyLanding_theLaterIsTheOlder() =
        lockedAtThePullAfter(2, "K:Bank kept 1", "W:Bank latest", "K:Bank kept 2", endsAs = "Bank latest", said = only("Bank kept 1") + " " + only("Bank kept 2"))

    // ---- the last line names every save whose content was not kept ----

    @Test fun twoItemsBothFilesOnly_bothNamed() {
        val w = walk("K:Bank kept", "M:Mail kept", withMail = true)
        w.otherDevice("Bank other")
        w.otherDevice("Mail other", assertNotNull(w.mail))
        w.online()
        w.sync()
        w.ends("two-items-bank", "Bank other", setOf(w.fileIds[0]))
        w.ends("two-items-mail", "Mail other", setOf(w.fileIds[1]), assertNotNull(w.mail))
        assertEquals(only("Bank kept") + " " + only("Mail kept"), w.c.state.notice)
    }

    @Test fun oneItemTwoFilesOnlyOfDifferentNames_bothNamed() {
        val w = walk("K:Bank kept 1", "K:Bank kept 2")
        w.otherDevice("Bank other")
        w.online()
        w.sync()
        w.ends("one-item-two-names", "Bank other", w.fileIds.toSet())
        assertEquals(only("Bank kept 1") + " " + only("Bank kept 2"), w.c.state.notice)
    }

    @Test fun oneItemTwoFilesOnlyOfTheSameName_saidOnce() {
        val w = walk("K:Bank kept", "K:Bank kept")
        w.otherDevice("Bank other")
        w.online()
        w.sync()
        w.ends("one-item-one-name", "Bank other", w.fileIds.toSet())
        assertEquals(only("Bank kept"), w.c.state.notice)
    }

    // ---- a save given up beside a save finished ----

    @Test fun givenUpThenFinished_theGivenUpLineStays() {
        val w = walk("K:Bank kept 1", "K:Bank kept 2")
        w.uploadsAnswer(403 to "no_grant")
        w.sync()
        w.r.server.hold = null
        w.ends("given-up-first", "Bank kept 2", setOf(w.fileIds[1]))
        assertEquals(refused("Bank kept 1"), w.c.state.notice, "\"done\" does not take the given-up line's place")
    }

    @Test fun finishedThenGivenUp_theGivenUpLineStays() {
        val w = walk("K:Bank kept 1", "K:Bank kept 2")
        w.uploadsAnswer(null, 403 to "no_grant")
        w.sync()
        w.r.server.hold = null
        w.report("given-up-second")
        assertEquals("Bank kept 1", w.r.codec.open(w.r.personalKey, assertNotNull(w.r.server.itemRows[w.id])).name)
        assertEquals(0, w.c.keptSavesWaiting(), "nothing stays kept")
        assertEquals(refused("Bank kept 2"), w.c.state.notice, "\"done\" does not take the given-up line's place")
    }

    @Test fun givenUpAndFilesOnly_bothNamedInTheOrderTheyEnded() {
        val w = walk("K:Bank kept 1", "M:Mail kept", withMail = true)
        w.otherDevice("Mail other", assertNotNull(w.mail))
        w.uploadsAnswer(403 to "no_grant")
        w.sync()
        w.r.server.hold = null
        w.report("given-up-and-files-only")
        assertEquals(refused("Bank kept 1") + " " + only("Mail kept"), w.c.state.notice)
    }
}
