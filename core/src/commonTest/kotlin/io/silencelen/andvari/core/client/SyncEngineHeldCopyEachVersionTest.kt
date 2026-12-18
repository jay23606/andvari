package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.items.ConflictCopyFiles
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The sync engine's copies of the newer versions it held, where a flagged older row displaces a second version of an
 * item while the copy of the first one still waits, or after it landed while the item's flag stays on. The rules these
 * tests hold the engine to:
 * - every displaced version this device held is kept as a copy source of its own, keyed by that version, at rest too;
 * - no source is kept for a displaced version older by counter than a version kept already;
 * - the source of a copy that landed stays kept until the clear of the item's flag is taken, so that counter check
 *   still sees it;
 * - each version's copy is worked in the order the versions were kept, one that waits never stops another, and the
 *   item's flag is cleared only once every copy landed.
 * Over [SyncCopyRig] with its offline copy on (a SQLite file), with an engine on a clock of the test's own, as a held
 * copy's runs are spaced ([ConflictCopyFiles.HeldRuns]). The co-writer writes each version straight onto the server with
 * its counter ([writeAt]); the server writes an archived version back as the live row, flagged ([replayFlagged]). Every
 * version names one file; where a copy is to wait, the server answers its read with a fault (a 500) until the test lifts
 * it. The edit this device makes is sealed at counter 6 and holds the password of counter 6 ([passwordAt]).
 */
class SyncEngineHeldCopyEachVersionTest {
    private fun itemAt(n: Long, files: List<AttachmentRef>) =
        ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = passwordAt(n)), attachments = files)

    /** The password of the version at counter [n]. */
    private fun passwordAt(n: Long) = "password at $n"

    /** An item [x] on [rig] whose every version names [file], and this device's engine over the rig's cache. */
    private class Scene(val rig: SyncCopyRig, val x: String, val file: AttachmentRef) {
        /** The engine's clock: it moves only when a test moves it. */
        var at = rig.server.now
        var engine = SyncEngine(rig.server.api(), rig.member, rig.cache, clock = { at })
    }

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
     * The server writes the archived version of the item at counter [k] back as the live row at a new rev, flagged, the
     * live row archived first; it names the item's file, as every version does.
     */
    private fun replayFlagged(s: Scene, k: Long) {
        val rig = s.rig
        val old = rig.server.versions[s.x].orEmpty().firstOrNull { rig.coWriter.itemCounterOf(rig.v, s.x, it.formatVersion, it.blob) == k }
            ?: throw AssertionError("rig: the server keeps no version of the item at $k")
        val prev = rig.server.rows.getValue(s.x)
        rig.server.archive(prev)
        val r = ++rig.server.rev
        rig.server.rows[s.x] = WireItem(s.x, rig.v, r, prev.createdAt, rig.server.now, false, true, old.formatVersion, listOf(s.file.id), old.blob)
    }

    /** One sync whose own outcome is not judged (a copy that waits may fail one); the server says what landed. */
    private suspend fun sync(s: Scene) {
        runCatching { s.engine.sync() }
    }

    /**
     * The app after a restart: the cache file closed and opened again ([SyncCopyRig.restart]), and a new engine on the
     * test's clock over it, hydrated; only what the cache kept at rest is left. The rig's own engine is not used.
     */
    private fun restart(s: Scene) {
        s.rig.restart()
        s.engine = SyncEngine(s.rig.server.api(), s.rig.member, s.rig.cache, clock = { s.at }).also { it.hydrate() }
    }

    /** The password of the item as this device shows it. */
    private fun shown(s: Scene): String? = s.engine.item(s.x)?.doc?.login?.password

    private fun waiting(s: Scene) = s.engine.conflictCopyNotices().filter { it.kind == ItemNotice.CONFLICT_COPY_WAITS }

    private fun passwordOf(rig: SyncCopyRig, row: WireItem): String? = runCatching { rig.coWriter.decryptItem(row).login?.password }.getOrNull()

    /** The password each live copy of the item on the server holds. */
    private fun copiesHold(s: Scene): List<String?> = s.rig.others(s.x).map { passwordOf(s.rig, it) }

    /** The id of the one live copy of the item that holds [password]. */
    private fun copyHolding(s: Scene, password: String): String = s.rig.others(s.x).single { passwordOf(s.rig, it) == password }.itemId

    /** The password every put of a copy carries as sent, whatever its answer. */
    private fun copyPutsHold(s: Scene): List<String?> = s.rig.server.pushed.filter { it.m.op == "put" && it.m.itemId != s.x }.map { p ->
        val up = assertNotNull(p.m.item, "rig: a put carries a document")
        passwordOf(s.rig, WireItem(p.m.itemId, p.m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob))
    }

    /**
     * An item a co-writer wrote at counters 2, 3 and 5, each version naming one file, this device pulling after each; then
     * the server writes the version at 3 back as the live row, flagged, while the file's read faults: the copy of the
     * version at 5 this device held waits.
     */
    private suspend fun firstCopyWaits(): Scene {
        val rig = SyncCopyRig()
        val x = rig.coWriter.newItemId()
        val file = rig.file(x, "lease.pdf", rig.receiptPlain, rig.server.now)
        val s = Scene(rig, x, file)
        for (k in listOf(2L, 3L, 5L)) {
            writeAt(s, itemAt(k, listOf(file)), k)
            s.engine.sync()
        }
        assertEquals(passwordAt(5), shown(s), "rig: this device holds the version at 5")
        rig.server.faulty[file.id] = 500
        replayFlagged(s, 3)
        sync(s)
        assertEquals(passwordAt(3), shown(s), "rig: the flagged row at 3 is the item")
        assertTrue(rig.others(x).isEmpty(), "rig: no copy while the file's read faults: ${rig.server.trail}")
        assertEquals(listOf(ItemNotice.ROAD_HELD_NEWER), waiting(s).map { it.road }, "rig: the copy of the version at 5 waits")
        return s
    }

    /**
     * This device edits the item it shows, the flagged row, once more: its put goes from the flagged row's rev, sealed at
     * 6, one above the mark, and the server takes it, its flag off.
     */
    private suspend fun editHere(s: Scene) {
        val doc = assertNotNull(s.engine.item(s.x), "rig: this device shows the item").doc
        s.engine.save(s.x, doc.copy(login = doc.login?.copy(password = passwordAt(6))), s.rig.v)
        val row = s.rig.server.rows.getValue(s.x)
        assertFalse(row.conflict, "rig: the server took the edit over the flagged row: ${s.rig.server.trail}")
        assertEquals(passwordAt(6), passwordOf(s.rig, row), "rig: the server holds the edit")
        assertEquals(6L, counterOf(s.rig, row), "rig: the edit is sealed at 6")
        assertTrue(s.rig.others(s.x).isEmpty(), "rig: the first copy still waits")
    }

    /** The server writes the version at [k] back as the live row, flagged; this device pulls it while the file's read faults. */
    private suspend fun servedFlagged(s: Scene, k: Long) {
        replayFlagged(s, k)
        sync(s)
        assertEquals(passwordAt(k), shown(s), "rig: the flagged row at $k is the item")
        assertTrue(s.rig.marked(s.x), "rig: the server holds it flagged")
        assertTrue(s.rig.others(s.x).isEmpty(), "rig: no copy lands while the file's read faults: ${s.rig.server.trail}")
    }

    /** The file's read lifted; then two syncs, each a minute after the last, as a held copy's runs are spaced. */
    private suspend fun liftTheRead(s: Scene) {
        s.rig.server.lift()
        repeat(2) {
            s.at += ConflictCopyFiles.HeldRuns.SPACING_MS
            sync(s)
        }
    }

    /**
     * Both versions this device held were kept and both copies landed, each applied once: the version at 5 first, as it
     * was kept first, then the edit; the item's flag came off only after both.
     */
    private fun bothCopiesLandedInTheOrderKept(s: Scene, why: String) {
        val held = copiesHold(s)
        assertEquals(1, held.count { it == passwordAt(6) }, "the edit this device made while the first copy waited is kept, and a copy of it lands ($why); the copies hold $held")
        assertEquals(1, held.count { it == passwordAt(5) }, "the copy of the version at 5 lands ($why); the copies hold $held")
        assertEquals(2, held.size, "no other copy ($why); the copies hold $held")
        val t = s.rig.server.trail
        val first = "put:${copyHolding(s, passwordAt(5))}:applied"
        val second = "put:${copyHolding(s, passwordAt(6))}:applied"
        assertEquals(1, t.count { it == first }, "the copy of the version at 5 is applied once ($why): $t")
        assertEquals(1, t.count { it == second }, "the copy of the edit is applied once ($why): $t")
        assertTrue(t.indexOf(first) < t.indexOf(second), "the copies land in the order the versions were kept, the version at 5 first ($why): $t")
        assertFalse(s.rig.marked(s.x), "the flag comes off once both copies landed ($why)")
        assertTrue(t.lastIndexOf("unmarked:${s.x}") > t.indexOf(second), "the flag's clear goes only after both copies ($why): $t")
    }

    /**
     * PROVES: while the copy of the version at 5 waits on a file read that faults, this device edits the item, and the
     * server then serves the version at 3 flagged once more. The edit, displaced in turn, is kept as a copy source of its
     * own beside the version at 5; once the read is lifted both copies land, each applied once, the version at 5 first,
     * and the item's flag comes off only after both.
     *
     * RED TODAY: the sync engine keeps one copy source per item. The pull keeps the held version as a source only where
     * the item holds none (SyncEngine.kt:2230, `cache.itemCopySource(item.itemId) == null`), so the edit is replaced by
     * the served row (:2234) and kept nowhere. The copy of the version at 5 then lands and its source goes (:2302-2305);
     * the flag's clear finds no source and a landing of the item (:3300-3306, heldCopyLanded :2432), so the flag comes off
     * and no road copies the edit. "the edit this device made while the first copy waited is kept" fails at 0.
     *
     * GREEN WITH: every displaced held version kept as a copy source of its own, keyed by version, at rest too; each
     * version's copy worked in the order kept; the flag's clear waiting for every source of the item.
     */
    @Test
    fun anEditMadeWhileTheFirstCopyWaits_thenAnOlderFlaggedRow_keepsBothVersions_bothCopiesLandInTheOrderKept_andTheFlagComesOffAfterBoth() = runBlocking<Unit> {
        val s = firstCopyWaits()
        editHere(s)
        servedFlagged(s, 3)
        liftTheRead(s)
        bothCopiesLandedInTheOrderKept(s, "no restart")
    }

    /**
     * PROVES: the same with a restart between the waiting copy and the flagged row, after the edit: the cache file is
     * closed and opened again, and the new engine has only what it keeps at rest, the source of the version at 5 and its
     * job's record. The edit, displaced after the restart, is kept beside that source; both copies land in the order kept,
     * and the flag comes off only after both.
     *
     * RED TODAY: as above. The one source at rest is the item's (VaultCache.kt:316-331, key `item.copysource.<itemId>`),
     * read back by the pull's pass (SyncEngine.kt:2277), and the pull keeps no second one (:2230).
     *
     * GREEN WITH: as above, each source kept at rest under its version's key and read back after a restart.
     */
    @Test
    fun theSameWithARestartBeforeTheFlaggedRow_onlyWhatIsAtRestIsLeft_bothCopiesLandInTheOrderKept_andTheFlagComesOffAfterBoth() = runBlocking<Unit> {
        val s = firstCopyWaits()
        editHere(s)
        restart(s)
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
     * RED TODAY: not red: today the pull keeps no second source at all (SyncEngine.kt:2230), so nothing older is copied.
     * It holds the narrowing in place: a source kept for every displaced version without the counter's check would copy
     * the content at 3.
     *
     * GREEN WITH: no source kept for a displaced version whose counter is below that of a version the item keeps.
     */
    @Test
    fun anEvenOlderFlaggedRowAfterThat_keepsNoSourceForTheOlderContent_andMakesNoCopyOfIt() = runBlocking<Unit> {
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
        assertFalse(s.rig.marked(s.x), "the flag comes off once the copies landed")
        val t = s.rig.server.trail
        for (copy in s.rig.others(s.x)) assertTrue(t.lastIndexOf("unmarked:${s.x}") > t.indexOf("put:${copy.itemId}:applied"), "the flag's clear goes only after each copy: $t")
    }

    /**
     * PROVES: one displaced version whose copy waits on a file read that faults lands once the read is lifted: one copy,
     * of the version at 5, applied once, and the flag comes off only after it; a later sync makes no second copy.
     *
     * RED TODAY: not red: green today, and it must stay green.
     *
     * GREEN WITH: nothing to change: sources kept per version still make one copy of one version.
     */
    @Test
    fun oneDisplacedVersionWithAWaitingCopy_landsOnce_andTheFlagComesOffAfterIt() = runBlocking<Unit> {
        val s = firstCopyWaits()
        liftTheRead(s)
        assertEquals(listOf(passwordAt(5)), copiesHold(s), "one copy, of the version at 5: ${s.rig.server.trail}")
        val t = s.rig.server.trail
        val put = "put:${copyHolding(s, passwordAt(5))}:applied"
        assertEquals(1, t.count { it == put }, "the copy is applied once: $t")
        assertFalse(s.rig.marked(s.x), "the flag comes off once the copy landed")
        assertTrue(t.lastIndexOf("unmarked:${s.x}") > t.indexOf(put), "the flag's clear goes only after the copy: $t")
        sync(s)
        assertEquals(listOf(passwordAt(5)), copiesHold(s), "a later sync makes no second copy")
    }

    /** The envelope this device holds for the item, as stored. */
    private fun heldRow(s: Scene): WireItem = assertNotNull(s.engine.envelopes().firstOrNull { it.itemId == s.x }, "rig: this device holds the item")

    /**
     * An item a co-writer wrote at counters 2, 3 and 5, each version naming one file, this device pulling after each. From
     * here on the server answers every put of the item itself `rejected` and takes every other put. It then writes the
     * version at 3 back as the live row, flagged: the copy of the version at 5 this device held lands, and the flag's
     * clear is sent and refused, so the item's flag stays on.
     */
    private suspend fun copyLandsWhileTheClearIsRefused(): Scene {
        val rig = SyncCopyRig()
        val x = rig.coWriter.newItemId()
        val file = rig.file(x, "lease.pdf", rig.receiptPlain, rig.server.now)
        val s = Scene(rig, x, file)
        for (k in listOf(2L, 3L, 5L)) {
            writeAt(s, itemAt(k, listOf(file)), k)
            s.engine.sync()
        }
        assertEquals(passwordAt(5), shown(s), "rig: this device holds the version at 5")
        rig.server.refuseRow = { m -> if (m.itemId == x && m.op == "put") WireErrors.ITEM_ATTACHMENT_QUOTA else null }
        replayFlagged(s, 3)
        sync(s)
        val t = rig.server.trail
        assertEquals(listOf(passwordAt(5)), copiesHold(s), "rig: the copy of the version at 5 landed: $t")
        assertTrue("put:$x:rejected" in t, "rig: the flag's clear was sent and refused: $t")
        assertTrue(rig.marked(x), "rig: the item's flag stays on")
        val row = heldRow(s)
        assertTrue(row.conflict && counterOf(rig, row) == 3L, "rig: this device holds the flagged row at 3")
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
     * RED TODAY: a copy's source is dropped as soon as the copy lands (SyncEngine.kt:2302-2305), before the flag's clear
     * is sent (:3390-3391). The refused clear leaves the queue (:5070-5076, rejectRow :5353-5359) and the item stays
     * flagged with no source, so the pull that serves the version at 2 keeps the held version at 3 as a new source
     * (:2230-2233, where `cache.itemCopySource(item.itemId) == null`) and the pull's pass copies it (:2277, :2296-2299).
     * "stops any copy of the older content" fails on the content at 3.
     *
     * GREEN WITH: the source of a copy that landed kept, its landing marked said, while the item's flagged row is held
     * here, and dropped with the flag's clear; no source kept for a displaced version whose counter is below that of a
     * version the item keeps.
     */
    @Test
    fun aCopyLandsWhileItsFlagClearIsRefused_thenAnEvenOlderFlaggedRow_makesNoCopyOfTheOlderContent() = runBlocking<Unit> {
        val s = copyLandsWhileTheClearIsRefused()
        replayFlagged(s, 2)
        sync(s)
        val row = heldRow(s)
        assertTrue(row.conflict && counterOf(s.rig, row) == 2L, "rig: this device holds the flagged row at 2: ${s.rig.server.trail}")
        assertTrue(s.rig.marked(s.x), "rig: the server holds it flagged")
        s.at += ConflictCopyFiles.HeldRuns.SPACING_MS
        sync(s)
        val sent = copyPutsHold(s)
        assertTrue(sent.none { it == passwordAt(3) || it == passwordAt(2) }, "the source of the copy that landed, kept until the flag's clear is taken, stops any copy of the older content the server served; the copy puts hold $sent")
        val held = copiesHold(s)
        assertEquals(1, held.count { it == passwordAt(5) }, "the copy of the version at 5 is on the server once; the copies hold $held")
        val t = s.rig.server.trail
        assertEquals(1, t.count { it == "put:${copyHolding(s, passwordAt(5))}:applied" }, "the copy of the version at 5 landed once: $t")
    }

    /**
     * PROVES: a copy source kept at rest in the form of a build that kept one source per item, the held version under the
     * item's own key (`item.copysource.<itemId>`) and the id of its copy under the item's key too (`item.copyid.<itemId>`,
     * `rev|copyId`), still makes its copy after a restart: the cache file is closed and opened again, a new engine is
     * hydrated over it, and once the file's read is lifted the copy of the version at 5 lands once, under the id that
     * record named; the flag comes off only after it; and no record is left under the item's key.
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
    fun aSourceKeptAtRestUnderTheItemsKey_isWorkedAfterARestart_itsCopyLandsOnceUnderTheIdKept_andTheFlagComesOffAfterIt() = runBlocking<Unit> {
        val s = firstCopyWaits()
        val cache = s.rig.cache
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
        restart(s)
        liftTheRead(s)
        assertEquals(listOf(passwordAt(5)), copiesHold(s), "one copy, of the version at 5")
        assertEquals(copyId, copyHolding(s, passwordAt(5)), "the copy lands under the id kept for it")
        val t = s.rig.server.trail
        val put = "put:$copyId:applied"
        assertEquals(1, t.count { it == put }, "the copy is applied once: $t")
        assertFalse(s.rig.marked(s.x), "the flag comes off once the copy landed")
        assertTrue(t.lastIndexOf("unmarked:${s.x}") > t.indexOf(put), "the flag's clear goes only after the copy: $t")
        assertEquals(null, s.rig.cache.clientState("item.copysource.${s.x}"), "no source is left under the item's key")
        assertEquals(null, s.rig.cache.clientState("item.copyid.${s.x}"), "no copy id is left under the item's key")
    }
}
