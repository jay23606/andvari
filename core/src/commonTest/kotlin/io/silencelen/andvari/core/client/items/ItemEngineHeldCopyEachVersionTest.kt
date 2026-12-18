package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The item engine's copies of the newer versions it held, where a flagged older row displaces a second version of an
 * item while the copy of the first one still waits, or after it landed while the item's flag stays on. The rules these
 * tests hold the engine to:
 * - every displaced version this device held is kept as a copy source of its own, keyed by that version, at rest too;
 * - no source is kept for a displaced version older by counter than a version kept already;
 * - the source of a copy that landed stays kept until the clear of the item's flag is taken, so that counter check
 *   still sees it;
 * - each version's copy is worked in the order the versions were kept, one that waits never stops another, and the
 *   item's flag is cleared only once every copy landed.
 * Each test plays a server that keeps old versions ([ItemCounterRig]) against a real engine. Every version of the item
 * names one file; where a copy is to wait, the server answers its read with a fault (a 500) until the test lifts it.
 * The edit this device makes is sealed at counter 6 and holds the password the rig gives counter 6 ([passwordAt]).
 */
class ItemEngineHeldCopyEachVersionTest {
    /** An item [x] on [rig] whose every version names [file]. */
    private class Scene(val rig: ItemCounterRig, val x: String, val file: AttachmentRef) {
        val a: CounterDevice get() = rig.a
    }

    private fun fileOnServer(rig: ItemCounterRig, name: String, size: Int = 1_500): AttachmentRef {
        val plain = ByteArray(size) { (it * 7 + name.length).toByte() }
        val key = rig.r.crypto.randomBytes(32)
        val id = rig.r.id()
        val enc = Attachments.encrypt(rig.r.crypto, key, plain.copyOf())
        rig.server.attachments[id] = enc.header + enc.ciphertext
        return AttachmentRef(id, name, plain.size.toLong(), Bytes.toB64(key))
    }

    private fun waiting(s: Scene) = s.a.engine.notices().filter { it.kind == ItemNotice.CONFLICT_COPY_WAITS }

    /** The password each live copy of the item on the server holds. */
    private fun copiesHold(s: Scene): List<String?> = s.rig.copiesOf(s.x).map { s.rig.openRow(it).login?.password }

    /** The id of the one live copy of the item that holds [password]. */
    private fun copyHolding(s: Scene, password: String): String =
        s.rig.copiesOf(s.x).single { s.rig.openRow(it).login?.password == password }.itemId

    /** The item id of every put the server was sent, in order. */
    private fun putOrder(s: Scene): List<String> = s.rig.server.pushes.flatten().filter { it.op == MutationOp.PUT }.map { it.itemId }

    /** The password every put of a copy carries as sent, whatever its answer. */
    private fun copyPutsHold(s: Scene): List<String?> =
        s.rig.server.pushes.flatten().filter { it.op == MutationOp.PUT && it.itemId != s.x }.map { s.rig.openPut(it).login?.password }

    /**
     * An item a co-writer wrote at counters 2, 3 and 5, each version naming one file, this device pulling after each; then
     * the server writes the version at 3 back as the live row, flagged, while the file's read faults: the copy of the
     * version at 5 this device held waits.
     */
    private fun firstCopyWaits(): Scene {
        val rig = ItemCounterRig()
        val file = fileOnServer(rig, "lease.pdf")
        val s = Scene(rig, rig.r.id(), file)
        for (k in listOf(2L, 3L, 5L)) {
            rig.peerWrites(s.x, itemAt(k).copy(attachments = listOf(file)), k)
            s.a.syncOk()
        }
        assertEquals(passwordAt(5), s.a.password(s.x), "rig: this device holds the version at 5")
        rig.server.refuseDownload = { id -> if (id == file.id) 500 to "server_error" else null }
        rig.replay(s.x, 3, conflict = true)
        s.a.sync()
        assertEquals(passwordAt(3), s.a.password(s.x), "rig: the flagged row at 3 is the item")
        assertTrue(rig.copiesOf(s.x).isEmpty(), "rig: no copy while the file's read faults")
        assertEquals(listOf(ItemNotice.ROAD_HELD_NEWER), waiting(s).map { it.road }, "rig: the copy of the version at 5 waits")
        return s
    }

    /**
     * This device edits the item it shows, the flagged row, once more: its put goes from the flagged row's rev, sealed at
     * 6, one above the mark, and the server takes it, its flag off.
     */
    private fun editHere(s: Scene) {
        s.a.edit(s.x) { it.copy(login = it.login?.copy(password = passwordAt(6))) }.ok()
        val row = s.rig.server.itemRows.getValue(s.x)
        assertFalse(row.conflict, "rig: the server took the edit over the flagged row")
        assertEquals(passwordAt(6), s.rig.openRow(row).login?.password, "rig: the server holds the edit")
        assertEquals(6L, s.rig.counterOf(row), "rig: the edit is sealed at 6")
        assertTrue(s.rig.copiesOf(s.x).isEmpty(), "rig: the first copy still waits")
    }

    /** The server writes the version at [k] back as the live row, flagged; this device pulls it while the file's read faults. */
    private fun servedFlagged(s: Scene, k: Long) {
        s.rig.replay(s.x, k, conflict = true)
        s.a.sync()
        assertEquals(passwordAt(k), s.a.password(s.x), "rig: the flagged row at $k is the item")
        assertTrue(s.rig.server.itemRows.getValue(s.x).conflict, "rig: the server holds it flagged")
        assertTrue(s.rig.copiesOf(s.x).isEmpty(), "rig: no copy lands while the file's read faults")
    }

    /** The file's read lifted; then two syncs, each a minute after the last, as a held copy's runs are spaced. */
    private fun liftTheRead(s: Scene) {
        s.rig.server.refuseDownload = null
        repeat(2) {
            s.rig.r.now += ConflictCopyFiles.HeldRuns.SPACING_MS
            s.a.sync()
        }
    }

    /**
     * Both versions this device held were kept and both copies landed, each put once: the version at 5 first, as it was
     * kept first, then the edit; the item's flag came off only after both.
     */
    private fun bothCopiesLandedInTheOrderKept(s: Scene, why: String) {
        val held = copiesHold(s)
        assertEquals(1, held.count { it == passwordAt(6) }, "the edit this device made while the first copy waited is kept, and a copy of it lands ($why); the copies hold $held")
        assertEquals(1, held.count { it == passwordAt(5) }, "the copy of the version at 5 lands ($why); the copies hold $held")
        assertEquals(2, held.size, "no other copy ($why); the copies hold $held")
        val puts = putOrder(s)
        val first = copyHolding(s, passwordAt(5))
        val second = copyHolding(s, passwordAt(6))
        assertEquals(1, puts.count { it == first }, "the copy of the version at 5 is put once ($why): $puts")
        assertEquals(1, puts.count { it == second }, "the copy of the edit is put once ($why): $puts")
        assertTrue(puts.indexOf(first) < puts.indexOf(second), "the copies land in the order the versions were kept, the version at 5 first ($why): $puts")
        assertFalse(s.rig.server.itemRows.getValue(s.x).conflict, "the flag comes off once both copies landed ($why)")
        assertTrue(puts.lastIndexOf(s.x) > puts.indexOf(second), "the flag's clear goes only after both copies ($why): $puts")
    }

    /**
     * PROVES: while the copy of the version at 5 waits on a file read that faults, this device edits the item, and the
     * server then serves the version at 3 flagged once more. The edit, displaced in turn, is kept as a copy source of its
     * own beside the version at 5; once the read is lifted both copies land, each put once, the version at 5 first, and the
     * item's flag comes off only after both.
     *
     * RED TODAY: the item engine keeps one copy source per item. The pull keeps the held version as a source only where
     * the item holds none (ItemEngine.kt:1474, `store.copySource(item.itemId) == null`), so the edit is replaced by the
     * served row (:1478) and kept nowhere. The copy of the version at 5 then lands and its source goes (:924-927); the
     * flag's clear finds no source and a landing of the item (:2508-2514, heldCopyLanded :1054), so the flag comes off and
     * no road copies the edit. "the edit this device made while the first copy waited is kept" fails at 0.
     *
     * GREEN WITH: every displaced held version kept as a copy source of its own, keyed by version, at rest too; each
     * version's copy worked in the order kept; the flag's clear waiting for every source of the item.
     */
    @Test
    fun anEditMadeWhileTheFirstCopyWaits_thenAnOlderFlaggedRow_keepsBothVersions_bothCopiesLandInTheOrderKept_andTheFlagComesOffAfterBoth() {
        val s = firstCopyWaits()
        editHere(s)
        servedFlagged(s, 3)
        liftTheRead(s)
        bothCopiesLandedInTheOrderKept(s, "no restart")
    }

    /**
     * PROVES: the same with a restart between the waiting copy and the flagged row, after the edit: the new engine has
     * only what the cache keeps at rest, the source of the version at 5 and its job's record. The edit, displaced after
     * the restart, is kept beside that source; both copies land in the order kept, and the flag comes off only after both.
     *
     * RED TODAY: as above. The one source at rest is the item's (VaultCache.kt:316-331, key `item.copysource.<itemId>`),
     * read back by the pull's pass (ItemEngine.kt:898), and the pull keeps no second one (:1474).
     *
     * GREEN WITH: as above, each source kept at rest under its version's key and read back after a restart.
     */
    @Test
    fun theSameWithARestartBeforeTheFlaggedRow_onlyWhatIsAtRestIsLeft_bothCopiesLandInTheOrderKept_andTheFlagComesOffAfterBoth() {
        val s = firstCopyWaits()
        editHere(s)
        s.a.restart()
        runBlocking { s.a.engine.hydrate() }
        servedFlagged(s, 3)
        liftTheRead(s)
        bothCopiesLandedInTheOrderKept(s, "a restart before the flagged row")
    }

    /**
     * PROVES: after that, the server serves an even older version, the one at 2, flagged, while both copies still wait.
     * The version it displaces, the one at 3, is older content the server served, below the versions kept by counter, so
     * no source is kept for it: no put of a copy ever carries the content at 3 or at 2, no version is copied twice, the
     * copy of the version at 5 lands, and the flag comes off only after the copies.
     *
     * RED TODAY: not red: today the pull keeps no second source at all (ItemEngine.kt:1474), so nothing older is copied.
     * It holds the narrowing in place: a source kept for every displaced version without the counter's check would copy
     * the content at 3.
     *
     * GREEN WITH: no source kept for a displaced version whose counter is below that of a version the item keeps.
     */
    @Test
    fun anEvenOlderFlaggedRowAfterThat_keepsNoSourceForTheOlderContent_andMakesNoCopyOfIt() {
        val s = firstCopyWaits()
        editHere(s)
        servedFlagged(s, 3)
        servedFlagged(s, 2)
        liftTheRead(s)
        val sent = copyPutsHold(s)
        val held = copiesHold(s)
        assertTrue(sent.none { it == passwordAt(3) || it == passwordAt(2) }, "no copy of the older content the server served is sent; the copy puts hold $sent")
        assertTrue(held.all { it == passwordAt(5) || it == passwordAt(6) }, "every copy holds a version newer than the rows served flagged; the copies hold $held")
        assertEquals(held.toSet().size, held.size, "no version is copied twice; the copies hold $held")
        assertEquals(1, held.count { it == passwordAt(5) }, "the copy of the version at 5 lands; the copies hold $held")
        assertFalse(s.rig.server.itemRows.getValue(s.x).conflict, "the flag comes off once the copies landed")
        val puts = putOrder(s)
        for (copy in s.rig.copiesOf(s.x)) assertTrue(puts.lastIndexOf(s.x) > puts.indexOf(copy.itemId), "the flag's clear goes only after each copy: $puts")
    }

    /**
     * PROVES: one displaced version whose copy waits on a file read that faults lands once the read is lifted: one copy,
     * of the version at 5, put once, and the flag comes off only after it; a later sync makes no second copy.
     *
     * RED TODAY: not red: green today, and it must stay green.
     *
     * GREEN WITH: nothing to change: sources kept per version still make one copy of one version.
     */
    @Test
    fun oneDisplacedVersionWithAWaitingCopy_landsOnce_andTheFlagComesOffAfterIt() {
        val s = firstCopyWaits()
        liftTheRead(s)
        assertEquals(listOf(passwordAt(5)), copiesHold(s), "one copy, of the version at 5")
        val puts = putOrder(s)
        val copy = copyHolding(s, passwordAt(5))
        assertEquals(1, puts.count { it == copy }, "the copy is put once: $puts")
        assertFalse(s.rig.server.itemRows.getValue(s.x).conflict, "the flag comes off once the copy landed")
        assertTrue(puts.lastIndexOf(s.x) > puts.indexOf(copy), "the flag's clear goes only after the copy: $puts")
        s.a.sync()
        assertEquals(listOf(passwordAt(5)), copiesHold(s), "a later sync makes no second copy")
    }

    /** This device holds the flagged row at counter [k] as the item's envelope. */
    private fun flaggedRowHeld(s: Scene, k: Long) {
        val row = s.a.envelope(s.x) ?: throw AssertionError("rig: this device holds the item")
        assertTrue(row.conflict && s.rig.counterOf(row) == k, "rig: this device holds the flagged row at $k")
    }

    /**
     * An item a co-writer wrote at counters 2, 3 and 5, each version naming one file, this device pulling after each. From
     * here on the server answers every put of the item itself `rejected` and takes every other put. It then writes the
     * version at 3 back as the live row, flagged: the copy of the version at 5 this device held lands, and the flag's
     * clear is sent and refused, so the item's flag stays on.
     */
    private fun copyLandsWhileTheClearIsRefused(): Scene {
        val rig = ItemCounterRig()
        val file = fileOnServer(rig, "lease.pdf")
        val s = Scene(rig, rig.r.id(), file)
        for (k in listOf(2L, 3L, 5L)) {
            rig.peerWrites(s.x, itemAt(k).copy(attachments = listOf(file)), k)
            s.a.syncOk()
        }
        assertEquals(passwordAt(5), s.a.password(s.x), "rig: this device holds the version at 5")
        rig.server.rejectIf = { m -> if (m.itemId == s.x && m.op == MutationOp.PUT) WireErrors.ITEM_ATTACHMENT_QUOTA else null }
        rig.replay(s.x, 3, conflict = true)
        s.a.sync()
        val puts = putOrder(s)
        assertEquals(listOf(passwordAt(5)), copiesHold(s), "rig: the copy of the version at 5 landed: $puts")
        assertTrue(s.x in puts, "rig: the flag's clear was sent: $puts")
        assertTrue(rig.server.itemRows.getValue(s.x).conflict, "rig: the server refused the clear, and the item's flag stays on")
        flaggedRowHeld(s, 3)
        return s
    }

    /**
     * PROVES: the copy of the version at 5 lands while the item's flag stays on, as the server refuses the flag's clear
     * for now: it answers the put of the item itself `rejected`, and takes the copy's put. The server then serves an even
     * older version, the one at 2, flagged. The version that row displaces, the one at 3, is older content the server
     * served, below the landed version by counter: no put of a copy ever carries the content at 3 or at 2, and the copy
     * of the version at 5 landed once. The landed copy's source, kept until the flag's clear is taken, is what stops a
     * copy of the older content.
     *
     * RED TODAY: a copy's source is dropped as soon as the copy lands (ItemEngine.kt:923-927), before the flag's clear is
     * sent (:2582-2583). The refused clear leaves the queue, kept on the device as a refused change (:2137-2143, rejectRow
     * :2351, keepRefused :2376-2382), and the item stays flagged with no source, so the pull that serves the version at 2
     * keeps the held version at 3 as a new source (:1474-1477, where `store.copySource(item.itemId) == null`) and the
     * pull's pass copies it (:898, :918-921). "stops any copy of the older content" fails on the content at 3.
     *
     * GREEN WITH: the source of a copy that landed kept, its landing marked said, while the item's flagged row is held
     * here, and dropped with the flag's clear; no source kept for a displaced version whose counter is below that of a
     * version the item keeps.
     */
    @Test
    fun aCopyLandsWhileItsFlagClearIsRefused_thenAnEvenOlderFlaggedRow_makesNoCopyOfTheOlderContent() {
        val s = copyLandsWhileTheClearIsRefused()
        s.rig.replay(s.x, 2, conflict = true)
        s.a.sync()
        flaggedRowHeld(s, 2)
        assertTrue(s.rig.server.itemRows.getValue(s.x).conflict, "rig: the server holds it flagged")
        s.rig.r.now += ConflictCopyFiles.HeldRuns.SPACING_MS
        s.a.sync()
        val sent = copyPutsHold(s)
        assertTrue(sent.none { it == passwordAt(3) || it == passwordAt(2) }, "the source of the copy that landed, kept until the flag's clear is taken, stops any copy of the older content the server served; the copy puts hold $sent")
        val held = copiesHold(s)
        assertEquals(1, held.count { it == passwordAt(5) }, "the copy of the version at 5 is on the server once; the copies hold $held")
        val puts = putOrder(s)
        assertEquals(1, puts.count { it == copyHolding(s, passwordAt(5)) }, "the copy of the version at 5 is put once: $puts")
    }

    /**
     * PROVES: a copy source kept at rest in the form of a build that kept one source per item, the held version under the
     * item's own key (`item.copysource.<itemId>`) and the id of its copy under the item's key too (`item.copyid.<itemId>`,
     * `rev|copyId`), still makes its copy after a restart: a new engine is hydrated over the same cache, and once the
     * file's read is lifted the copy of the version at 5 lands once, under the id that record named; the flag comes off
     * only after it; and no record is left under the item's key.
     *
     * GREEN TODAY: the item's key is where the one source and the id of its copy are kept today (VaultCache.kt:316-331,
     * :464-473); the copy lands and its source goes with it.
     *
     * GREEN WITH: the hydrate moves such a record to the key of its version's mark id, each move in one transaction, the
     * id of its copy with it; the copy keeps its id and its job, and its landing counts.
     *
     * WHAT IT PROVES: one copy, under the id kept, from a record in the old form, worked after a restart. It does not
     * prove the move to the key of the version's mark id: the build that kept one source per item passes it too (GREEN
     * TODAY above), and the record leaves the item's key either way.
     */
    @Test
    fun aSourceKeptAtRestUnderTheItemsKey_isWorkedAfterARestart_itsCopyLandsOnceUnderTheIdKept_andTheFlagComesOffAfterIt() {
        val s = firstCopyWaits()
        val cache = s.a.cache
        val sources = cache.clientStates("item.copysource.")
        val ids = cache.clientStates("item.copyid.")
        assertEquals(1, sources.size, "rig: one source is kept at rest")
        assertEquals(1, ids.size, "rig: the id of its copy is kept at rest")
        val copyId = ids.single().second.substringAfter('|')
        // The earlier form: the source and the id of its copy, each under the item's own key.
        cache.atomically {
            for ((key, _) in sources + ids) cache.setClientState(key, null)
            cache.setClientState("item.copysource.${s.x}", sources.single().second)
            cache.setClientState("item.copyid.${s.x}", ids.single().second)
        }
        s.a.restart()
        runBlocking { s.a.engine.hydrate() }
        liftTheRead(s)
        assertEquals(listOf(passwordAt(5)), copiesHold(s), "one copy, of the version at 5")
        assertEquals(copyId, copyHolding(s, passwordAt(5)), "the copy lands under the id kept for it")
        val puts = putOrder(s)
        assertEquals(1, puts.count { it == copyId }, "the copy is put once: $puts")
        assertFalse(s.rig.server.itemRows.getValue(s.x).conflict, "the flag comes off once the copy landed")
        assertTrue(puts.lastIndexOf(s.x) > puts.indexOf(copyId), "the flag's clear goes only after the copy: $puts")
        assertEquals(null, cache.clientState("item.copysource.${s.x}"), "no source is left under the item's key")
        assertEquals(null, cache.clientState("item.copyid.${s.x}"), "no copy id is left under the item's key")
    }
}
