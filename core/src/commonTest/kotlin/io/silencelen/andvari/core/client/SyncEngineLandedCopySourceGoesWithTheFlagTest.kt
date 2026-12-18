package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.model.WireItem
import kotlinx.coroutines.runBlocking
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The sync engine keeps the source of a held-newer copy that landed only while the item's flag is on here: that source
 * is what stops a copy of older content the server may serve flagged later, and it must not live on into a later flag.
 * The rules these tests hold the engine to:
 * - a write that takes the item's flag off here leaves no landed source of the item: the person's save the server
 *   applied, the clear a sync's drain sent and the server applied, and a hydrate over a row at rest that carries no flag;
 * - only landed sources go: the source of a copy that has not landed stays kept, and its copy still lands.
 * Each test plays [SyncCopyRig]'s server against a real engine over the rig's SQLite cache, on a clock of the test's own,
 * as a held copy's runs are spaced. The co-writer writes each version straight onto the server with its counter
 * ([writeAt]); the server writes an archived version back as the live row, flagged ([replayFlagged]). The records are
 * read straight from the cache: a source under `item.copysource.<mark id>`, the id of its copy under
 * `item.copyid.<mark id>` (`<rev>|<copy id>`), and the copy's landing under `item.copyput.<copy id>`. Every password is
 * short and names its version.
 */
class SyncEngineLandedCopySourceGoesWithTheFlagTest {
    /** An item [x] on [rig], and this device's engine over the rig's cache, on the test's clock [at]. */
    private class Scene(val rig: SyncCopyRig, val x: String) {
        /** The engine's clock: it moves only when a test moves it. */
        var at = rig.server.now
        var engine = SyncEngine(rig.server.api(), rig.member, rig.cache, clock = { at })
        val cache: VaultCache get() = rig.cache
    }

    /** A scene whose item keeps one landed source, under [sourceKey]. */
    private class Landed(val s: Scene, val sourceKey: String)

    /**
     * A scene whose item keeps two sources: [waitingKey], whose copy has not landed, and [landedKey], whose copy landed;
     * [landedRecords] are the landed copy's records as the cache held them (its source, the id of its copy, its landing).
     */
    private class TwoSources(val s: Scene, val waitingKey: String, val landedKey: String, val landedRecords: List<Pair<String, String>>)

    /** The password of the version written at counter [k]. */
    private fun pw(k: Long): String = "pw$k"

    /** The login a co-writer writes at counter [k], naming [files]. */
    private fun doc(k: Long, files: List<AttachmentRef> = emptyList()): ItemDoc =
        ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = pw(k)), attachments = files)

    /** The counter [row]'s envelope carries. */
    private fun counterOf(rig: SyncCopyRig, row: WireItem): Long? = rig.coWriter.itemCounterOf(row.vaultId, row.itemId, row.formatVersion, row.blob)

    /** The co-writer writes [doc] as the item at counter [k] straight onto the server; the row it replaces is archived. */
    private fun writeAt(s: Scene, doc: ItemDoc, k: Long) {
        val rig = s.rig
        val prev = rig.server.rows[s.x]
        prev?.let { rig.server.archive(it) }
        val up = rig.coWriter.sealItem(SealProvenance.Chosen(rig.v), s.x, doc, k)
        val r = ++rig.server.rev
        rig.server.rows[s.x] = WireItem(s.x, rig.v, r, prev?.createdAt ?: rig.server.now, rig.server.now, false, false, up.formatVersion, up.attachmentIds, up.blob)
    }

    /**
     * The server writes the archived version of the item at counter [k], one that names no file, back as the live row at a
     * new rev, flagged, the live row archived first.
     */
    private fun replayFlagged(s: Scene, k: Long) {
        val rig = s.rig
        val old = rig.server.versions[s.x].orEmpty().firstOrNull { rig.coWriter.itemCounterOf(rig.v, s.x, it.formatVersion, it.blob) == k }
            ?: throw AssertionError("rig: the server keeps no version of the item at $k")
        val prev = rig.server.rows.getValue(s.x)
        rig.server.archive(prev)
        val r = ++rig.server.rev
        rig.server.rows[s.x] = WireItem(s.x, rig.v, r, prev.createdAt, rig.server.now, false, true, old.formatVersion, emptyList(), old.blob)
    }

    /** One sync whose own outcome is not judged; the server and the cache say what happened. */
    private suspend fun sync(s: Scene) {
        runCatching { s.engine.sync() }
    }

    /**
     * The app after a restart: the cache file closed and opened again ([SyncCopyRig.restart]), and a new engine on the
     * test's clock over it, hydrated.
     */
    private fun restart(s: Scene) {
        s.rig.restart()
        s.engine = SyncEngine(s.rig.server.api(), s.rig.member, s.rig.cache, clock = { s.at }).also { it.hydrate() }
    }

    /** The password of the item as this device shows it. */
    private fun shown(s: Scene): String? = s.engine.item(s.x)?.doc?.login?.password

    /** The person saves the item as the editor does: the shown document with the password [password]. The save's answer. */
    private suspend fun personSaves(s: Scene, password: String) = runCatching {
        val doc = s.engine.item(s.x)?.doc ?: throw AssertionError("rig: this device shows the item")
        s.engine.save(s.x, doc.copy(login = doc.login?.copy(password = password)), s.rig.v)
    }

    /** The password [row] holds, as the co-writer opens it; null when it does not open. */
    private fun passwordOf(rig: SyncCopyRig, row: WireItem): String? = runCatching { rig.coWriter.decryptItem(row).login?.password }.getOrNull()

    /** The password each live copy of the item on the server holds. */
    private fun copiesHold(s: Scene): List<String?> = s.rig.others(s.x).map { passwordOf(s.rig, it) }

    /** The id of the one live copy of the item that holds [password]; null when there is not exactly one. */
    private fun copyHolding(s: Scene, password: String): String? =
        s.rig.others(s.x).singleOrNull { passwordOf(s.rig, it) == password }?.itemId

    /** How many puts of the item itself the server has taken, applied or applied as a conflict; a row sent again does not count. */
    private fun putsTaken(s: Scene): Int = s.rig.server.pushed.count {
        !it.replayed && it.m.op == "put" && it.m.itemId == s.x && (it.status == "applied" || it.status == "conflict")
    }

    /** The server answers every call again: the quiet the staging left is lifted. */
    private fun lift(s: Scene) {
        s.rig.server.refusePush = null
        s.rig.server.offline.clear()
    }

    /**
     * From now on the server goes quiet once it has taken a put of the item: the call that carried that put is answered,
     * and no call after it is. The result tells whether a call after that put went unanswered.
     */
    private fun quietOnceAPutOfTheItemIsTaken(s: Scene): () -> Boolean {
        var from = -1
        s.rig.server.onCall = { device, entry ->
            if (from < 0 && entry == "put:${s.x}:applied") {
                from = s.rig.server.trail.size
                s.rig.server.offline += device
            }
        }
        return { from >= 0 && "offline:${SyncCopyServer.THIS_DEVICE}" in s.rig.server.trail.drop(from) }
    }

    /** The key of every copy source the device's cache keeps. */
    private fun sourceKeys(s: Scene): List<String> = s.cache.clientStates(SOURCE).map { it.first }

    /** The id of the copy that the source kept under [sourceKey] takes; null when no id is kept for it. */
    private fun copyIdOf(s: Scene, sourceKey: String): String? =
        s.cache.clientState(COPY_ID + sourceKey.removePrefix(SOURCE))?.substringAfter('|')

    /** The landing kept for the copy of the source under [sourceKey]; null when its copy has not landed. */
    private fun landingOf(s: Scene, sourceKey: String): String? = copyIdOf(s, sourceKey)?.let { s.cache.clientState(LANDING + it) }

    /** Every copy source kept, each with the id of its copy and its landing. */
    private fun sourcesLine(s: Scene): String = sourceKeys(s).joinToString { k ->
        "${k.removePrefix(SOURCE)} (copy ${copyIdOf(s, k) ?: "none"}, landing ${landingOf(s, k) ?: "none"})"
    }.ifEmpty { "none" }

    /** The kept sources that are [landedKey] or whose copy has a landing. */
    private fun landedLeft(s: Scene, landedKey: String): List<String> = sourceKeys(s).filter { it == landedKey || landingOf(s, it) != null }

    /** The item's row in this device's cache, as stored. */
    private fun rowHere(s: Scene): String =
        s.cache.envelope(s.x)?.let { "rev ${it.rev}, counter ${counterOf(s.rig, it)}, flagged ${it.conflict}" } ?: "none"

    /**
     * A co-writer wrote the item at counters 2, 3 and 5, this device syncing after each; then the server writes the
     * version at 3 back as the live row, flagged. The copy of the version at 5 this device held lands, and the flag's
     * clear that follows gets no answer: from the first push after the copy's put the server goes quiet, that push and
     * every call after it unanswered, until the test lifts it ([lift]). The item is flagged here and there, its copy's
     * landing is kept, its source still kept, and its clear still queued here.
     */
    private suspend fun landedWhileTheClearGetsNoAnswer(): Landed {
        val rig = SyncCopyRig()
        val s = Scene(rig, rig.coWriter.newItemId())
        for (k in listOf(2L, 3L, 5L)) {
            writeAt(s, doc(k), k)
            s.engine.sync()
        }
        assertEquals(pw(5), shown(s), "rig: this device holds the version at 5")
        var clearHeld = false
        rig.server.refusePush = { _ ->
            if (rig.server.pushed.any { !it.replayed && it.m.op == "put" && it.m.itemId != s.x && it.status == "applied" }) {
                clearHeld = true
                // A device listed offline gets no answer to any call; this push, already past that check, gets none either.
                rig.server.offline += SyncCopyServer.THIS_DEVICE
                throw IOException("no answer")
            }
            null
        }
        replayFlagged(s, 3)
        sync(s) // its answer is not judged: the clear gets no answer
        assertTrue(clearHeld, "rig: a push after the copy's put got no answer")
        assertEquals(listOf(pw(5)), copiesHold(s), "rig: the copy of the version at 5 landed on the server")
        assertTrue(rig.server.rows.getValue(s.x).conflict, "rig: the flag's clear never reached the server: the item is flagged there still")
        assertTrue(s.cache.pending().any { it.op == "put" && it.itemId == s.x }, "rig: the flag's clear is still queued here")
        val here = s.cache.envelope(s.x)
        assertTrue(here != null && here.conflict && counterOf(rig, here) == 3L, "rig: the item is flagged here, the row at 3: ${rowHere(s)}")
        val copy = copyHolding(s, pw(5)) ?: throw AssertionError("rig: one copy holds the version at 5")
        assertTrue(s.cache.clientState(LANDING + copy) != null, "rig: the landing of that copy is kept here: ${sourcesLine(s)}")
        val key = sourceKeys(s).singleOrNull { copyIdOf(s, it) == copy }
            ?: throw AssertionError("rig: the source of that copy is still kept here: ${sourcesLine(s)}")
        return Landed(s, key)
    }

    /**
     * A co-writer wrote the item at counters 2 and 3, then at 5 naming a file, this device syncing after each. The server
     * writes the version at 3 back as the live row, flagged, while the file's read faults: the copy of the version at 5
     * waits. The person edits the item (sealed at 6, naming no file) and the server takes it; the server then writes the
     * version at 3 back flagged once more. The edit, displaced, is kept as a source of its own and its copy lands, while
     * the copy of the version at 5 still waits, so the flag's clear waits too and the item stays flagged.
     */
    private suspend fun oneLandedOneWaiting(): TwoSources {
        val rig = SyncCopyRig()
        val x = rig.coWriter.newItemId()
        val file = rig.file(x, "lease.pdf", rig.receiptPlain, rig.server.now)
        val s = Scene(rig, x)
        for (k in listOf(2L, 3L, 5L)) {
            writeAt(s, if (k == 5L) doc(k, listOf(file)) else doc(k), k)
            s.engine.sync()
        }
        assertEquals(pw(5), shown(s), "rig: this device holds the version at 5")
        rig.server.faulty[file.id] = 500
        replayFlagged(s, 3)
        sync(s) // its answer is not judged: the copy waits
        assertEquals(pw(3), shown(s), "rig: the flagged row at 3 is the item")
        assertTrue(rig.others(x).isEmpty(), "rig: the copy of the version at 5 waits while the file's read faults: ${rig.server.trail}")
        val edit = personSaves(s, "pw-e1")
        assertEquals(SaveOutcome.APPLIED, edit.getOrNull(), "rig: the edit was answered as applied: ${edit.exceptionOrNull()}")
        val edited = rig.server.rows.getValue(x)
        assertFalse(edited.conflict, "rig: the server took the edit over the flagged row")
        assertEquals("pw-e1", passwordOf(rig, edited), "rig: the server holds the edit")
        assertEquals(6L, counterOf(rig, edited), "rig: the edit is sealed at 6, above the version at 5")
        replayFlagged(s, 3)
        s.at += PAST_BOTH_SPACINGS_MS
        sync(s) // its answer is not judged: the copy of the version at 5 still waits
        val here = s.cache.envelope(x)
        assertTrue(here != null && here.conflict && counterOf(rig, here) == 3L, "rig: the item is flagged here, the row at 3: ${rowHere(s)}")
        assertTrue(rig.server.rows.getValue(x).conflict, "rig: the item is flagged on the server: its clear waits for the copy of the version at 5")
        assertEquals(listOf("pw-e1"), copiesHold(s), "rig: the copy of the edit landed, and the copy of the version at 5 did not")
        val landedCopy = copyHolding(s, "pw-e1") ?: throw AssertionError("rig: one copy holds the edit")
        val keys = sourceKeys(s)
        assertEquals(2, keys.size, "rig: two sources are kept here: ${sourcesLine(s)}")
        val landedKey = keys.singleOrNull { copyIdOf(s, it) == landedCopy }
            ?: throw AssertionError("rig: the source of the edit's copy is kept here: ${sourcesLine(s)}")
        val waitingKey = keys.single { it != landedKey }
        val landing = landingOf(s, landedKey) ?: throw AssertionError("rig: the landing of the edit's copy is kept here: ${sourcesLine(s)}")
        assertEquals(null, landingOf(s, waitingKey), "rig: the other source's copy, of the version at 5, has not landed: ${sourcesLine(s)}")
        val idKey = COPY_ID + landedKey.removePrefix(SOURCE)
        val records = listOf(
            landedKey to (s.cache.clientState(landedKey) ?: throw AssertionError("rig: the landed source reads")),
            idKey to (s.cache.clientState(idKey) ?: throw AssertionError("rig: the id of the landed copy reads")),
            (LANDING + landedCopy) to landing,
        )
        return TwoSources(s, waitingKey, landedKey, records)
    }

    /** The person saves the flagged item once more ([personSaves]); the server applies it, and the flag comes off there and here. */
    private suspend fun personsAppliedSaveTakesTheFlagOff(s: Scene) {
        val outcome = personSaves(s, "pw-e2")
        assertEquals(SaveOutcome.APPLIED, outcome.getOrNull(), "rig: the save was answered as applied: ${outcome.exceptionOrNull()}")
        val row = s.rig.server.rows.getValue(s.x)
        assertFalse(row.conflict, "rig: the server applied the save over the flagged row: the item's flag is off there")
        assertEquals("pw-e2", passwordOf(s.rig, row), "rig: the server holds the save")
        assertEquals(false, s.cache.envelope(s.x)?.conflict, "rig: the applied save took the item's flag off here: ${rowHere(s)}")
    }

    /**
     * PROVES: the item is flagged here, the copy of the version this device held has landed, and the flag's clear got no
     * answer. The person then saves the item and the server applies the save, the queued clear folded into it. Right after
     * the save, with no sync, the item carries no flag here, and no landed source of it is left.
     *
     * GREEN TODAY: the applied save writes the row unflagged in the push's transaction (`takenAtOnce`), and that same
     * transaction drops each landed source of the item, since the item's row here no longer carries the flag; no pass is
     * needed. The queued clear plays no part: it only folds into the save's put. This test stays as the fence for that
     * road. A save whose reconcile pull gets no answer (the next test) takes the same transaction, so there too the
     * landed source goes with the flag.
     *
     * GREEN WITH: the item's landed sources dropped in the same transaction as the write that takes its flag off.
     */
    @Test
    fun thePersonsSaveAppliedOverTheFlaggedRow_takesTheFlagOffHere_andLeavesNoLandedSourceOfTheItem_beforeAnySync() = runBlocking<Unit> {
        val landed = landedWhileTheClearGetsNoAnswer()
        val s = landed.s
        lift(s)
        val putsBefore = putsTaken(s)
        val outcome = personSaves(s, "pw-a")
        assertEquals(SaveOutcome.APPLIED, outcome.getOrNull(), "rig: the save was answered as applied: ${outcome.exceptionOrNull()}")
        assertEquals(1, putsTaken(s) - putsBefore, "rig: the server took one put of the item, the save with the queued clear folded in")
        val row = s.rig.server.rows.getValue(s.x)
        assertFalse(row.conflict, "rig: the server applied the save: the item's flag is off there")
        assertEquals("pw-a", passwordOf(s.rig, row), "rig: the server holds the save")
        assertEquals(false, s.cache.envelope(s.x)?.conflict, "right after the applied save the item carries no flag here; its row here: ${rowHere(s)}")
        val left = landedLeft(s, landed.sourceKey)
        assertTrue(left.isEmpty(), "right after the applied save, with no sync, no landed source of the item is left here; kept: ${sourcesLine(s)}")
    }

    /**
     * PROVES: the item is flagged here, the copy of the version this device held has landed, and the flag's clear got no
     * answer. The person then saves the item and the server applies the save, the queued clear folded into it; the
     * save's reconcile pull gets no answer, and the save still answers as applied. When that pull starts (read in the
     * server's hook at its first call, before any answer), no landed source of the item is kept: the source goes with
     * the write that takes the flag off (`takenAtOnce`'s transaction), not with a pull's pass or its failure. Right
     * after the save, with no sync, the item carries no flag here, and no landed source of it is left.
     *
     * RED TODAY: the applied save writes the row unflagged in the push's transaction (`takenAtOnce`), which does not touch
     * the item's copy sources. A landed source goes only in the pass at the end of a pull, and the save's own pull got no
     * answer (`reconcileAfterWrite` lets that failure go and answers the save as applied), so no pass ran: the landed
     * source outlives the flag until a later pull ends, and if that pull serves the item flagged again, its pass keeps
     * the source through the new flag. "at the save's reconcile pull's start, no landed source of x is kept" fails
     * first, on the source of the version at 5, still kept when that pull starts; "no landed source of it is left"
     * would fail on the same source after it.
     *
     * GREEN WITH: the item's landed sources dropped in the same transaction as the write that takes its flag off.
     */
    @Test
    fun thePersonsSaveAppliedOverTheFlaggedRow_evenWhenItsReconcilePullGetsNoAnswer_takesTheFlagOffHere_andLeavesNoLandedSourceOfTheItem() = runBlocking<Unit> {
        val landed = landedWhileTheClearGetsNoAnswer()
        val s = landed.s
        lift(s)
        val putsBefore = putsTaken(s)
        // The server takes the save's put, then goes quiet: the save's next call, its reconcile pull, gets no answer.
        val quietAfterThePut = quietOnceAPutOfTheItemIsTaken(s)
        // At that next call, before any answer, the hook also records the landed sources of the item kept then.
        var landedAtPullStart: List<String>? = null
        var keptAtPullStart: String? = null
        val quiet = s.rig.server.onCall
        s.rig.server.onCall = { device, entry ->
            quiet?.invoke(device, entry)
            if (landedAtPullStart == null && entry == "offline:${SyncCopyServer.THIS_DEVICE}") {
                landedAtPullStart = landedLeft(s, landed.sourceKey)
                keptAtPullStart = sourcesLine(s)
            }
        }
        val outcome = personSaves(s, "pw-b")
        assertEquals(SaveOutcome.APPLIED, outcome.getOrNull(), "rig: the save was answered as applied: ${outcome.exceptionOrNull()}")
        assertTrue(quietAfterThePut(), "rig: after the server took the save, the save's reconcile pull got no answer: ${s.rig.server.trail.takeLast(4)}")
        assertTrue(landedAtPullStart != null, "rig: the hook saw the save's reconcile pull start, the first call this device made after the put: ${s.rig.server.trail.takeLast(4)}")
        assertEquals(1, putsTaken(s) - putsBefore, "rig: the server took one put of the item, the save with the queued clear folded in")
        val row = s.rig.server.rows.getValue(s.x)
        assertFalse(row.conflict, "rig: the server applied the save: the item's flag is off there")
        assertEquals("pw-b", passwordOf(s.rig, row), "rig: the server holds the save")
        assertTrue(landedAtPullStart?.isEmpty() == true, "at the save's reconcile pull's start, no landed source of x is kept; kept then: $keptAtPullStart")
        assertEquals(false, s.cache.envelope(s.x)?.conflict, "right after the applied save the item carries no flag here; its row here: ${rowHere(s)}")
        val left = landedLeft(s, landed.sourceKey)
        assertTrue(left.isEmpty(), "right after the applied save, with no sync, no landed source of the item is left here; kept: ${sourcesLine(s)}")
    }

    /**
     * PROVES: the item is flagged here, the copy of the version this device held has landed, and the flag's clear got no
     * answer. The next sync's drain sends the queued clear and the server applies it; that sync's pull then gets no
     * answer, so no pass runs. The item carries no flag here, and no landed source of it is left.
     *
     * RED TODAY: the applied clear writes the row unflagged in the push's transaction (`takenAtOnce`), which does not
     * touch the item's copy sources; the drop that follows a clear (`dropClearedSources`) runs only for the clear the pass
     * itself sends, and the pass never ran. "no landed source of it is left" fails on the source of the version at 5.
     *
     * GREEN WITH: the item's landed sources dropped in the same transaction as the write that takes its flag off.
     */
    @Test
    fun theClearASyncsDrainSends_appliedBeforeAPullThatGetsNoAnswer_takesTheFlagOffHere_andLeavesNoLandedSourceOfTheItem() = runBlocking<Unit> {
        val landed = landedWhileTheClearGetsNoAnswer()
        val s = landed.s
        lift(s)
        val putsBefore = putsTaken(s)
        // The server takes the drain's put of the item, then goes quiet: the sync's next call, its pull, gets no answer.
        val quietAfterThePut = quietOnceAPutOfTheItemIsTaken(s)
        val ran = runCatching { s.engine.sync() }
        assertTrue(ran.isFailure && quietAfterThePut(), "rig: after the server took the drain's put, the sync's pull got no answer, so no pass ran: ${ran.exceptionOrNull()}; ${s.rig.server.trail.takeLast(4)}")
        assertEquals(1, putsTaken(s) - putsBefore, "rig: the sync's drain sent the queued clear, one put of the item")
        val row = s.rig.server.rows.getValue(s.x)
        assertFalse(row.conflict, "rig: the server applied the clear: the item's flag is off there")
        assertEquals(pw(3), passwordOf(s.rig, row), "rig: the clear carried the flagged row's version at 3")
        assertEquals(false, s.cache.envelope(s.x)?.conflict, "after the drain's applied clear the item carries no flag here; its row here: ${rowHere(s)}")
        val left = landedLeft(s, landed.sourceKey)
        assertTrue(left.isEmpty(), "after the drain's applied clear, the pull failed and no pass ran, no landed source of the item is left here; kept: ${sourcesLine(s)}")
    }

    /**
     * PROVES: the item keeps two sources, one whose copy landed (the person's edit) and one whose copy waits on a file's
     * read (the version at 5 this device held), and its flag is on. The person saves the item and the server applies the
     * save, which takes the flag off. The source whose copy has not landed stays kept, and once the file's read is lifted
     * its copy still lands, once: the held version at 5 is not lost.
     *
     * GREEN TODAY, and it must stay green: a write that took the flag off and dropped every source of the item, not only
     * the landed ones, would lose the version whose copy waits.
     */
    @Test
    fun thePersonsSaveAppliedOverTheFlaggedRow_keepsTheSourceWhoseCopyHasNotLanded_andThatCopyStillLands() = runBlocking<Unit> {
        val two = oneLandedOneWaiting()
        val s = two.s
        personsAppliedSaveTakesTheFlagOff(s)
        assertTrue(s.cache.clientState(two.waitingKey) != null, "after the applied save the source whose copy has not landed (the version at 5) is still kept here; kept: ${sourcesLine(s)}")
        assertTrue(landedLeft(s, two.landedKey).isEmpty(), "after the applied save the source whose copy landed (the person's edit) is gone here, and no other landed source is kept; kept: ${sourcesLine(s)}")
        s.rig.server.lift()
        repeat(2) {
            s.at += PAST_BOTH_SPACINGS_MS
            sync(s)
        }
        assertEquals(1, copiesHold(s).count { it == pw(5) }, "once the file's read is lifted the copy of the version at 5 still lands, once; the copies hold ${copiesHold(s)}")
    }

    /**
     * PROVES: the cache at rest holds a landed source of the item while the item's row carries no flag, beside a source
     * whose copy has not landed: the landed copy's records are written straight into the cache, as a device that stopped
     * after the flag went and before the next pass leaves them. A new engine is hydrated over that cache. The source whose
     * copy has not landed stays kept, and the landed one is gone.
     *
     * RED TODAY: a landed source goes only in a pull's pass, and no pass follows a hydrate, so the landed source is kept
     * until the next pull's pass; if that pull serves the item flagged again, its pass keeps the source through the new
     * flag. "the landed one is gone" fails on the source of the edit.
     *
     * GREEN WITH: the hydrate leaving no landed source of an item whose row here carries no flag.
     */
    @Test
    fun aHydrateOverAnUnflaggedRowAtRest_keepsTheSourceWhoseCopyHasNotLanded_andLeavesNoLandedSourceOfTheItem() = runBlocking<Unit> {
        val two = oneLandedOneWaiting()
        val s = two.s
        personsAppliedSaveTakesTheFlagOff(s)
        s.cache.atomically {
            for ((key, value) in two.landedRecords) s.cache.setClientState(key, value)
        }
        for ((key, value) in two.landedRecords) assertEquals(value, s.cache.clientState(key), "rig: $key is kept at rest")
        assertTrue(s.cache.clientState(two.waitingKey) != null, "rig: the source whose copy has not landed is kept at rest")
        restart(s)
        val held = s.engine.envelopes().firstOrNull { it.itemId == s.x }
        assertTrue(held != null && !held.conflict, "rig: the hydrated engine holds the item's row, which carries no flag: ${rowHere(s)}")
        assertTrue(s.cache.clientState(two.waitingKey) != null, "after the hydrate the source whose copy has not landed (the version at 5) is still kept; kept: ${sourcesLine(s)}")
        val left = landedLeft(s, two.landedKey)
        assertTrue(left.isEmpty(), "after the hydrate no landed source of the item, whose row carries no flag, is kept; kept: ${sourcesLine(s)}")
    }

    private companion object {
        const val SOURCE = "item.copysource."
        const val COPY_ID = "item.copyid."
        const val LANDING = "item.copyput."

        /** The time between two syncs here: past both spacings of a waiting copy's runs (one minute, and five). */
        const val PAST_BOTH_SPACINGS_MS = 6 * 60_000L
    }
}
