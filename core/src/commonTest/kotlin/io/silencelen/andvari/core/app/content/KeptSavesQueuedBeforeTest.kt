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
 * Saves kept to finish (each new file's upload got no answer) of one item whose changes wait in the durable queue when
 * they are finished: the person's own earlier kept save, waiting, does not make a later one the older, so the later
 * save's content stands with the files of all of them. A row made by anything else (an edit that waits, another device's
 * change) still makes it the older one. A save whose change goes to the queue with its files only is named.
 */
class KeptSavesQueuedBeforeTest {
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
     * "Bank" saved and synced; then, offline, each step: "W:<name>" a change of Bank that waits; "K:<name>" a kept save
     * of Bank, followed by the app opened again.
     */
    private fun walk(vararg made: String): Walk = bounded {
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
        r.server.offline = true
        for (step in made) {
            val name = step.substringAfter(':')
            when (step.substringBefore(':')) {
                "W" -> {
                    assertEquals(ActionResult.Ok, w.c.saveLogin(w.id, login(name), null))
                    assertTrue(cache.pending().any { it.itemId == w.id }, "the change waits")
                }
                "K" -> { w.kept(w.id, name); w.reopen() }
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

    /** The server answers, but the first [n] pushes get no answer. */
    private fun Walk.firstPushesUnanswered(n: Int) {
        var pushes = 0
        online { route -> r.server.offline = route == "push" && ++pushes <= n }
    }

    private fun Walk.sync(times: Int = 2) = bounded { repeat(times) { c.syncQuietly() } }

    /** Another device's change of [id] at the server (a new revision), with no files. */
    private fun Walk.otherDevice(name: String) {
        val up = r.codec.seal(r.personalKey, r.personal, id, ItemDoc(type = "login", name = name, login = LoginData(username = "me", password = "pw-$name")), itemV = (r.server.itemRows[id]?.let { r.codec.openCounted(r.personalKey, it).itemV } ?: 0) + 1)
        val rev = ++r.server.rev
        r.server.itemRows[id] = SyncItem(id, r.personal, rev, 0, rev, false, false, up.formatVersion, up.attachmentIds, up.blob)
    }

    private fun Walk.fileName(f: String): String = fileIds.indexOf(f).let { if (it < 0) "?" + f.take(6) else "f$it" }

    private fun Walk.report(case: String) {
        val rows = r.server.itemRows.values.filter { !it.deleted }.map { row ->
            "${r.codec.open(r.personalKey, row).name}(rev=${row.rev},conflict=${row.conflict},files=${row.attachmentIds.map { fileName(it) }})"
        }
        println("ET5|$case|server=$rows|uploads=${r.server.uploads.map { fileName(it) }}|pending=${cache.pending().size}|kept=${c.keptSavesWaiting()}|notice=${c.state.notice}")
    }

    /** The server holds Bank once as [name] with exactly [files], each held and sent once; the device shows the same. */
    private fun Walk.ends(case: String, name: String, files: Set<String>, resent: Set<String> = emptySet()) {
        report(case)
        assertFalse(r.server.itemRows.values.any { it.conflict }, "$case: no conflict copy")
        val row = assertNotNull(r.server.itemRows[id])
        assertEquals(name, r.codec.open(r.personalKey, row).name, "$case: the server's content")
        assertEquals(files.map { fileName(it) }.sorted(), row.attachmentIds.map { fileName(it) }.sorted(), "$case: the server's files")
        assertEquals(row.attachmentIds.size, row.attachmentIds.distinct().size, "$case: each file named once")
        for (f in files) assertTrue(r.server.attachments.containsKey(f), "$case: the server holds ${fileName(f)}")
        for (f in files) assertEquals(if (f in resent) 2 else 1, r.server.uploads.count { it == f }, "$case: ${fileName(f)} sent once (twice where resent)")
        assertEquals(name, c.state.items.single { it.itemId == id }.name, "$case: the device shows it")
        c.openAttachmentDraft(id)
        val onDevice = assertNotNull(c.state.attachmentDraft).kept.map { fileName(it.id) }.sorted()
        c.closeAttachmentDraft()
        assertEquals(files.map { fileName(it) }.sorted(), onDevice, "$case: the device's files")
        assertTrue(cache.pending().isEmpty(), "$case: nothing waits")
        assertEquals(0, c.keptSavesWaiting(), "$case: nothing stays kept")
    }

    private fun only(name: String) = ContentCopy.filesOnly(name, false)

    private fun refused(name: String) =
        ContentCopy.keptSaveGivenUp(name, newItem = false, files = 1, why = ContentCopy.forFailure(ItemFailure.Refused("no_grant", 403), ContentCopy.During.SAVE))

    /** Every line said since [from] (the notices, in order), for a case that asks what was said along the way. */
    private val said = ArrayList<String>()

    private fun Walk.watch() {
        said.clear()
        var last: String? = null
        // The notice is read after each call the server takes: what each step of a finish said stays seen.
        val inner = r.server.hold
        r.server.hold = { route ->
            inner?.invoke(route)
            c.state.notice?.let { if (it != last) { last = it; said += it } }
        }
    }

    private fun Walk.noLoss(case: String, vararg names: String) {
        val notice = c.state.notice.orEmpty()
        for (n in names) {
            assertFalse(notice.contains(only(n)), "$case: $n is not named as lost: $notice")
            assertFalse(said.any { it.contains(only(n)) || it.contains(ContentCopy.filesOnly(n, true)) }, "$case: $n never named as lost: $said")
        }
    }

    // ---- the person's own earlier kept save, waiting, does not make the later one the older ----

    /** Neither kept change gets an answer at the finish; both land at the next sync. */
    @Test fun bothChangesWait_theLaterSaveWithBothFiles() {
        val w = walk("K:Bank kept 1", "K:Bank kept 2")
        w.firstPushesUnanswered(2)
        w.watch()
        w.sync(3)
        w.ends("both-wait", "Bank kept 2", w.fileIds.toSet())
        w.noLoss("both-wait", "Bank kept 1", "Bank kept 2")
    }

    /** Only kept 1's change waits; kept 2's is answered. */
    @Test fun theFirstChangeWaits_theLaterSaveWithBothFiles() {
        val w = walk("K:Bank kept 1", "K:Bank kept 2")
        w.firstPushesUnanswered(1)
        w.watch()
        w.sync(3)
        w.ends("first-waits", "Bank kept 2", w.fileIds.toSet())
        w.noLoss("first-waits", "Bank kept 1", "Bank kept 2")
    }

    @Test fun threeKeptNoneAnswered_theLastSaveWithAllFiles() {
        val w = walk("K:Bank kept 1", "K:Bank kept 2", "K:Bank kept 3")
        w.firstPushesUnanswered(3)
        w.watch()
        w.sync(3)
        w.ends("three-none", "Bank kept 3", w.fileIds.toSet())
        w.noLoss("three-none", "Bank kept 1", "Bank kept 2", "Bank kept 3")
    }

    @Test fun threeKeptTheThirdAnswered_theLastSaveWithAllFiles() {
        val w = walk("K:Bank kept 1", "K:Bank kept 2", "K:Bank kept 3")
        w.firstPushesUnanswered(2)
        w.watch()
        w.sync(3)
        w.ends("three-third", "Bank kept 3", w.fileIds.toSet())
        w.noLoss("three-third", "Bank kept 1", "Bank kept 2", "Bank kept 3")
    }

    // ---- a lock and a new start between the hand-over of kept 1's change and the finish of kept 2 ----

    /**
     * Kept 1's change gets no answer and goes to the queue; the account locks as kept 2's file goes up, so kept 2 is
     * finished after the next unlock. [rowWaitsAgain]: kept 1's row gets no answer at that sync either (else it lands
     * before kept 2 is finished). [between] runs while the app is closed; [answers], where given, sets how the server
     * answers after the new start.
     */
    private fun lockedBetween(case: String, rowWaitsAgain: Boolean, between: Walk.() -> Unit = {}, answers: (Walk.() -> Unit)? = null): Walk {
        val w = walk("K:Bank kept 1", "K:Bank kept 2")
        var pushes = 0
        var uploads = 0
        var locked = false
        w.online { route ->
            w.r.server.offline = route == "push" && ++pushes <= 1
            if (route == "upload" && ++uploads == 2 && !locked) {
                // Kept 2's file gets no answer and the app is closed in that wait: kept 2 is finished after the new start.
                locked = true
                w.r.server.offline = true
                w.c.close()
            }
        }
        w.watch()
        w.sync(1)
        w.report("$case-locked")
        assertTrue(locked, "$case: the account locked as kept 2's file went up")
        assertTrue(w.cache.pending().any { it.itemId == w.id }, "$case: kept 1's change waits")
        w.between()
        w.reopen()
        if (answers != null) w.answers() else if (rowWaitsAgain) w.firstPushesUnanswered(1) else w.online()
        w.watch()
        w.sync(3)
        return w
    }

    // After a new start the files of a change that waits in the queue go up again before it is sent (the server may have
    // removed uploads no item named): kept 1's file is sent twice there, by design.

    @Test fun lockedBetween_theRowStillWaits_theLaterSaveWithBothFiles() {
        val w = lockedBetween("locked-waits", rowWaitsAgain = true)
        w.ends("locked-waits", "Bank kept 2", w.fileIds.toSet(), resent = setOf(w.fileIds[0]))
        w.noLoss("locked-waits", "Bank kept 1", "Bank kept 2")
    }

    @Test fun lockedBetween_theRowLandsFirst_theLaterSaveWithBothFiles() {
        val w = lockedBetween("locked-lands", rowWaitsAgain = false)
        w.ends("locked-lands", "Bank kept 2", w.fileIds.toSet(), resent = setOf(w.fileIds[0]))
        w.noLoss("locked-lands", "Bank kept 1", "Bank kept 2")
    }

    // ---- what still makes a save the older one ----

    /**
     * Another device's change reaches the server while kept 1's row waits: kept 1's row meets it as any waiting change
     * does (it lands, and the other device's change is kept beside it as a copy); kept 2 is the older one, its file only,
     * named.
     */
    @Test fun anotherDeviceWhileTheRowWaits_kept2IsTheOlderAndNamed() {
        val w = lockedBetween("other-while-waiting", rowWaitsAgain = false, between = { otherDevice("Bank other") })
        w.report("other-while-waiting")
        val names = w.r.server.itemRows.values.filter { !it.deleted }.map { w.r.codec.open(w.r.personalKey, it).name }
        assertTrue(names.any { it.startsWith("Bank other") }, "the other device's change is held: $names")
        assertEquals("Bank kept 1", w.r.codec.open(w.r.personalKey, assertNotNull(w.r.server.itemRows[w.id])).name)
        assertTrue((said + w.c.state.notice.orEmpty()).any { it.contains(only("Bank kept 2")) }, "kept 2 is named with its file only: $said")
    }

    /**
     * An edit of the person waits between the two kept saves; the kept saves' changes get no answer: as the same order
     * with answers. (The edit's own push is answered: a drain without an answer ends the sync, and no finish runs then.)
     */
    @Test fun anEditWaitsBetween_nothingAnswered_asWithAnswers() {
        val w = walk("K:Bank kept 1", "W:Bank latest", "K:Bank kept 2")
        var pushes = 0
        w.online { route -> w.r.server.offline = route == "push" && ++pushes in 2..3 }
        w.watch()
        w.sync(3)
        w.ends("kwk-none", "Bank kept 2", w.fileIds.toSet())
        assertTrue(said.any { it.contains(only("Bank kept 1")) }, "kept 1 is older than the edit that waited: its file only, said: $said")
        w.noLoss("kwk-none", "Bank kept 2")
    }

    // ---- a change handed to the queue with its files only is named ----

    /** One kept save, another device changed its item, its change gets no answer: named in that finish's last line, once. */
    @Test fun filesOnlyIntoTheQueue_named() {
        val w = walk("K:Bank kept")
        w.otherDevice("Bank other")
        w.firstPushesUnanswered(1)
        w.watch()
        w.sync(1)
        w.report("files-only-queued")
        val notice = w.c.state.notice.orEmpty()
        assertTrue(notice.contains(only("Bank kept")), "named in the finish's last line: $notice")
        assertEquals(notice.indexOf(only("Bank kept")), notice.lastIndexOf(only("Bank kept")), "once: $notice")
        w.sync(2)
        w.ends("files-only-landed", "Bank other", w.fileIds.toSet())
    }

    // ---- kept 1's waiting row refused when it is sent ----

    @Test fun theWaitingRowRefused_theLaterSaveStandsAndKept1IsNamed() {
        val w = lockedBetween("row-refused", rowWaitsAgain = false, answers = {
            var pushes = 0
            online { route ->
                if (route == "push") {
                    if (++pushes == 1) r.server.rejectItems[id] = "no_grant" else r.server.rejectItems.remove(id)
                }
            }
        })
        w.report("row-refused")
        println("ET5|row-refused|said=$said")
        assertEquals("Bank kept 2", w.r.codec.open(w.r.personalKey, assertNotNull(w.r.server.itemRows[w.id])).name, "kept 2's content stands")
        assertTrue(said.any { it.contains("Bank kept 1") }, "kept 1 is named: $said")
    }
}
