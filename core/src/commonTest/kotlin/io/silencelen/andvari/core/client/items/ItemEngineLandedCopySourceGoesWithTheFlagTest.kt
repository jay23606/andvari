package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.MutationOp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The item engine keeps the source of a held-newer copy that landed only while the item's flag is on here: that source
 * is what stops a copy of older content the server may serve flagged later, and it must not live on into a later flag.
 * The rules these tests hold the engine to:
 * - a write that takes the item's flag off here leaves no landed source of the item: the person's save the server
 *   applied, the clear a sync's drain sent and the server applied, and a hydrate over a row at rest that carries no flag;
 * - only landed sources go: the source of a copy that has not landed stays kept, and its copy still lands.
 * Each test plays a server that keeps old versions ([ItemCounterRig]) against a real engine, and reads the records
 * straight from the device's cache: a source under `item.copysource.<mark id>`, the id of its copy under
 * `item.copyid.<mark id>` (`<rev>|<copy id>`), and the copy's landing under `item.copyput.<copy id>`. Every password is
 * short and names its version.
 */
class ItemEngineLandedCopySourceGoesWithTheFlagTest {
    /** An item [x] on [rig], as its first device sees it. */
    private class Scene(val rig: ItemCounterRig, val x: String) {
        val a: CounterDevice get() = rig.a
        val cache: VaultCache get() = rig.a.cache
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

    /** The login a co-writer writes at counter [k]. */
    private fun doc(k: Long): ItemDoc = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = pw(k)))

    private fun fileOnServer(rig: ItemCounterRig, name: String, size: Int = 1_500): AttachmentRef {
        val plain = ByteArray(size) { (it * 7 + name.length).toByte() }
        val key = rig.r.crypto.randomBytes(32)
        val id = rig.r.id()
        val enc = Attachments.encrypt(rig.r.crypto, key, plain.copyOf())
        rig.server.attachments[id] = enc.header + enc.ciphertext
        return AttachmentRef(id, name, plain.size.toLong(), Bytes.toB64(key))
    }

    /** The person saves the item as the editor does: the shown document with the password [password]; its answer must be good. */
    private fun personSaves(s: Scene, password: String) {
        s.a.edit(s.x) { it.copy(login = it.login?.copy(password = password)) }.ok()
    }

    /** The password each live copy of the item on the server holds. */
    private fun copiesHold(s: Scene): List<String?> = s.rig.copiesOf(s.x).map { s.rig.openRow(it).login?.password }

    /** The id of the one live copy of the item that holds [password]; null when there is not exactly one. */
    private fun copyHolding(s: Scene, password: String): String? =
        s.rig.copiesOf(s.x).singleOrNull { s.rig.openRow(it).login?.password == password }?.itemId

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

    /** The item's row on this device, as stored. */
    private fun rowHere(s: Scene): String = s.a.envelope(s.x)?.let { "rev ${it.rev}, flagged ${it.conflict}" } ?: "none"

    /**
     * A co-writer wrote the item at counters 2, 3 and 5, this device pulling after each; then the server writes the
     * version at 3 back as the live row, flagged. The copy of the version at 5 this device held lands, and the flag's
     * clear that follows gets no answer: the server goes quiet from the first push after the copy's put, and stays quiet
     * until the test lifts it. The item is flagged here and there, its copy's landing is kept and its source still kept.
     */
    private fun landedWhileTheClearGetsNoAnswer(): Landed {
        val rig = ItemCounterRig()
        val s = Scene(rig, rig.r.id())
        for (k in listOf(2L, 3L, 5L)) {
            rig.peerWrites(s.x, doc(k), k)
            s.a.syncOk()
        }
        assertEquals(pw(5), s.a.password(s.x), "rig: this device holds the version at 5")
        var clearHeld = false
        rig.server.hold = { route ->
            if (route == "push" && rig.server.pushes.flatten().any { it.op == MutationOp.PUT && it.itemId != s.x }) {
                clearHeld = true
                rig.server.offline = true
            }
        }
        rig.replay(s.x, 3, conflict = true)
        s.a.sync() // its answer is not judged: the clear gets no answer
        assertTrue(clearHeld, "rig: a push after the copy's put got no answer")
        assertEquals(listOf(pw(5)), copiesHold(s), "rig: the copy of the version at 5 landed on the server")
        assertTrue(rig.server.itemRows.getValue(s.x).conflict, "rig: the flag's clear never reached the server: the item is flagged there still")
        val here = s.a.envelope(s.x)
        assertTrue(here != null && here.conflict && rig.counterOf(here) == 3L, "rig: the item is flagged here, the row at 3: ${rowHere(s)}")
        val copy = copyHolding(s, pw(5)) ?: throw AssertionError("rig: one copy holds the version at 5")
        assertTrue(s.cache.clientState(LANDING + copy) != null, "rig: the landing of that copy is kept here: ${sourcesLine(s)}")
        val key = sourceKeys(s).singleOrNull { copyIdOf(s, it) == copy }
            ?: throw AssertionError("rig: the source of that copy is still kept here: ${sourcesLine(s)}")
        return Landed(s, key)
    }

    /**
     * A co-writer wrote the item at counters 2 and 3, then at 5 naming a file, this device pulling after each. The server
     * writes the version at 3 back as the live row, flagged, while the file's read faults: the copy of the version at 5
     * waits. The person edits the item (sealed at 6, naming no file) and the server takes it; the server then writes the
     * version at 3 back flagged once more. The edit, displaced, is kept as a source of its own and its copy lands, while
     * the copy of the version at 5 still waits, so the flag's clear waits too and the item stays flagged.
     */
    private fun oneLandedOneWaiting(): TwoSources {
        val rig = ItemCounterRig()
        val file = fileOnServer(rig, "lease.pdf")
        val s = Scene(rig, rig.r.id())
        for (k in listOf(2L, 3L, 5L)) {
            rig.peerWrites(s.x, if (k == 5L) doc(k).copy(attachments = listOf(file)) else doc(k), k)
            s.a.syncOk()
        }
        assertEquals(pw(5), s.a.password(s.x), "rig: this device holds the version at 5")
        rig.server.refuseDownload = { id -> if (id == file.id) 500 to "server_error" else null }
        rig.replay(s.x, 3, conflict = true)
        s.a.sync() // its answer is not judged: the copy waits
        assertEquals(pw(3), s.a.password(s.x), "rig: the flagged row at 3 is the item")
        assertTrue(rig.copiesOf(s.x).isEmpty(), "rig: the copy of the version at 5 waits while the file's read faults")
        personSaves(s, "pw-e1")
        val edited = rig.server.itemRows.getValue(s.x)
        assertFalse(edited.conflict, "rig: the server took the edit over the flagged row")
        assertEquals("pw-e1", rig.openRow(edited).login?.password, "rig: the server holds the edit")
        assertEquals(6L, rig.counterOf(edited), "rig: the edit is sealed at 6, above the version at 5")
        rig.replay(s.x, 3, conflict = true)
        rig.r.now += PAST_BOTH_SPACINGS_MS
        s.a.sync() // its answer is not judged: the copy of the version at 5 still waits
        val here = s.a.envelope(s.x)
        assertTrue(here != null && here.conflict && rig.counterOf(here) == 3L, "rig: the item is flagged here, the row at 3: ${rowHere(s)}")
        assertTrue(rig.server.itemRows.getValue(s.x).conflict, "rig: the item is flagged on the server: its clear waits for the copy of the version at 5")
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
    private fun personsAppliedSaveTakesTheFlagOff(s: Scene) {
        personSaves(s, "pw-e2")
        val row = s.rig.server.itemRows.getValue(s.x)
        assertFalse(row.conflict, "rig: the server applied the save over the flagged row: the item's flag is off there")
        assertEquals("pw-e2", s.rig.openRow(row).login?.password, "rig: the server holds the save")
        assertEquals(false, s.a.envelope(s.x)?.conflict, "rig: the applied save took the item's flag off here: ${rowHere(s)}")
    }

    /**
     * PROVES: the item is flagged here, the copy of the version this device held has landed, and the flag's clear got no
     * answer. The person then saves the item and the server applies the save, the queued clear folded into it. Right after
     * the save, with no sync, the item carries no flag here, and no landed source of it is left.
     *
     * GREEN TODAY: the applied save writes the row unflagged in the push's transaction (`takenAtOnce`), and that same
     * transaction drops each landed source of the item, since the item's row here no longer carries the flag; no pass is
     * needed. The queued clear plays no part: it only folds into the save's put. This test stays as the fence for that
     * road. A save whose reconcile pull gets no answer (the next test), and a save sent first, which runs no reconcile
     * pull, take the same transaction, so there too the landed source goes with the flag.
     *
     * GREEN WITH: the item's landed sources dropped in the same transaction as the write that takes its flag off.
     */
    @Test
    fun thePersonsSaveAppliedOverTheFlaggedRow_takesTheFlagOffHere_andLeavesNoLandedSourceOfTheItem_beforeAnySync() {
        val landed = landedWhileTheClearGetsNoAnswer()
        val s = landed.s
        s.rig.server.hold = null
        s.rig.server.offline = false
        val putsBefore = s.rig.putsOf(s.x).size
        personSaves(s, "pw-a")
        assertEquals(1, s.rig.putsOf(s.x).size - putsBefore, "rig: the server took one put of the item, the save with the queued clear folded in")
        val row = s.rig.server.itemRows.getValue(s.x)
        assertFalse(row.conflict, "rig: the server applied the save: the item's flag is off there")
        assertEquals("pw-a", s.rig.openRow(row).login?.password, "rig: the server holds the save")
        assertEquals(false, s.a.envelope(s.x)?.conflict, "right after the applied save the item carries no flag here; its row here: ${rowHere(s)}")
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
     * RED TODAY: the applied save writes the row unflagged in the push's transaction, which does not touch the item's
     * copy sources. A landed source goes only in the pass at the end of a pull, and the save's own pull got no answer, so
     * no pass ran: the landed source outlives the flag until a later pull ends, and a pull that serves the item flagged
     * again before then keeps it through the new flag. "at the save's reconcile pull's start, no landed source of x is
     * kept" fails first, on the source of the version at 5, still kept when that pull starts; "no landed source of it
     * is left" would fail on the same source after it.
     *
     * GREEN WITH: the item's landed sources dropped in the same transaction as the write that takes its flag off.
     */
    @Test
    fun thePersonsSaveAppliedOverTheFlaggedRow_evenWhenItsReconcilePullGetsNoAnswer_takesTheFlagOffHere_andLeavesNoLandedSourceOfTheItem() {
        val landed = landedWhileTheClearGetsNoAnswer()
        val s = landed.s
        val putsBefore = s.rig.putsOf(s.x).size
        // The server takes the save's put, then goes quiet from the first request after it that is not a push.
        // At that request, the reconcile pull's start, the hook also records the landed sources of the item kept then.
        var quietFrom: String? = null
        var landedAtPullStart: List<String>? = null
        var keptAtPullStart: String? = null
        s.rig.server.hold = { route ->
            if (quietFrom == null && route != "push" && s.rig.putsOf(s.x).size > putsBefore) {
                quietFrom = route.toString()
                s.rig.server.offline = true
                landedAtPullStart = landedLeft(s, landed.sourceKey)
                keptAtPullStart = sourcesLine(s)
            }
        }
        s.rig.server.offline = false
        personSaves(s, "pw-b")
        assertTrue(quietFrom != null, "rig: after the server took the save, the save's reconcile pull got no answer")
        assertTrue(landedAtPullStart != null && quietFrom == "pull", "rig: the hook saw the save's reconcile pull start, the first call after the put: $quietFrom")
        assertEquals(1, s.rig.putsOf(s.x).size - putsBefore, "rig: the server took one put of the item, the save with the queued clear folded in")
        val row = s.rig.server.itemRows.getValue(s.x)
        assertFalse(row.conflict, "rig: the server applied the save: the item's flag is off there")
        assertEquals("pw-b", s.rig.openRow(row).login?.password, "rig: the server holds the save")
        assertTrue(landedAtPullStart?.isEmpty() == true, "at the save's reconcile pull's start, no landed source of x is kept; kept then: $keptAtPullStart")
        assertEquals(false, s.a.envelope(s.x)?.conflict, "right after the applied save the item carries no flag here; its row here: ${rowHere(s)}")
        val left = landedLeft(s, landed.sourceKey)
        assertTrue(left.isEmpty(), "right after the applied save, with no sync, no landed source of the item is left here; kept: ${sourcesLine(s)}")
    }

    /**
     * PROVES: the item is flagged here, the copy of the version this device held has landed, and the flag's clear got no
     * answer. The next sync's drain sends the queued clear and the server applies it; that sync's pull then gets no
     * answer, so no pass runs. The item carries no flag here, and no landed source of it is left.
     *
     * RED TODAY: the applied clear writes the row unflagged in the push's transaction, which does not touch the item's
     * copy sources; the drop that follows a clear runs only for the clear a pass sends, and the pass never ran. "no landed
     * source of it is left" fails on the source of the version at 5.
     *
     * GREEN WITH: the item's landed sources dropped in the same transaction as the write that takes its flag off.
     */
    @Test
    fun theClearASyncsDrainSends_appliedBeforeAPullThatGetsNoAnswer_takesTheFlagOffHere_andLeavesNoLandedSourceOfTheItem() {
        val landed = landedWhileTheClearGetsNoAnswer()
        val s = landed.s
        var pullHeld = false
        s.rig.server.offline = false
        s.rig.server.hold = { route ->
            if (route == "pull") {
                pullHeld = true
                s.rig.server.offline = true
            }
        }
        val putsBefore = s.rig.putsOf(s.x).size
        s.a.sync() // its answer is not judged: the pull gets no answer
        assertTrue(pullHeld, "rig: the sync's pull got no answer, so no pass ran")
        assertEquals(1, s.rig.putsOf(s.x).size - putsBefore, "rig: the sync's drain sent the queued clear, one put of the item")
        val row = s.rig.server.itemRows.getValue(s.x)
        assertFalse(row.conflict, "rig: the server applied the clear: the item's flag is off there")
        assertEquals(pw(3), s.rig.openRow(row).login?.password, "rig: the clear carried the flagged row's version at 3")
        assertEquals(false, s.a.envelope(s.x)?.conflict, "after the drain's applied clear the item carries no flag here; its row here: ${rowHere(s)}")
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
    fun thePersonsSaveAppliedOverTheFlaggedRow_keepsTheSourceWhoseCopyHasNotLanded_andThatCopyStillLands() {
        val two = oneLandedOneWaiting()
        val s = two.s
        personsAppliedSaveTakesTheFlagOff(s)
        assertTrue(s.cache.clientState(two.waitingKey) != null, "after the applied save the source whose copy has not landed (the version at 5) is still kept here; kept: ${sourcesLine(s)}")
        assertTrue(landedLeft(s, two.landedKey).isEmpty(), "after the applied save the source whose copy landed (the person's edit) is gone here, and no other landed source is kept; kept: ${sourcesLine(s)}")
        s.rig.server.refuseDownload = null
        repeat(2) {
            s.rig.r.now += PAST_BOTH_SPACINGS_MS
            s.a.sync()
        }
        assertEquals(1, copiesHold(s).count { it == pw(5) }, "once the file's read is lifted the copy of the version at 5 still lands, once; the copies hold ${copiesHold(s)}")
    }

    /**
     * PROVES: the cache at rest holds a landed source of the item while the item's row carries no flag, beside a source
     * whose copy has not landed: the landed copy's records are written straight into the cache, as a device that stopped
     * after the flag went and before the next pass leaves them. A new engine is hydrated over that cache. The source whose
     * copy has not landed stays kept, and the landed one is gone.
     *
     * RED TODAY: a landed source goes only in a sync's pass, and no pass follows a hydrate, so the landed source is kept
     * at least until the next sync's pass; a pull before that pass that serves the item flagged keeps it through the new
     * flag. "the landed one is gone" fails on the source of the edit.
     *
     * GREEN WITH: the hydrate leaving no landed source of an item whose row here carries no flag.
     */
    @Test
    fun aHydrateOverAnUnflaggedRowAtRest_keepsTheSourceWhoseCopyHasNotLanded_andLeavesNoLandedSourceOfTheItem() {
        val two = oneLandedOneWaiting()
        val s = two.s
        personsAppliedSaveTakesTheFlagOff(s)
        s.cache.atomically {
            for ((key, value) in two.landedRecords) s.cache.setClientState(key, value)
        }
        for ((key, value) in two.landedRecords) assertEquals(value, s.cache.clientState(key), "rig: $key is kept at rest")
        assertTrue(s.cache.clientState(two.waitingKey) != null, "rig: the source whose copy has not landed is kept at rest")
        s.a.restart()
        runBlocking { s.a.engine.hydrate() }
        assertEquals(false, s.a.envelope(s.x)?.conflict, "rig: the hydrated engine holds the item's row, which carries no flag: ${rowHere(s)}")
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
