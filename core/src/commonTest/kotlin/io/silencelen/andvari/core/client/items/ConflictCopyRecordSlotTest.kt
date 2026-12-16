package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.crypto.Bytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Each account's kept bodies of a conflict copy live under its own key (`item.ccbody.<copyId>.<newId>@<owner>`). A record
 * in THIS account's own slot whose sealed header names another owner (only damage or a swap puts it there) is never read,
 * moved or removed; the one thing that may replace it is this account's own write of the same record, which then opens
 * as this account's. Nothing under another owner's key is ever touched: another account's body for the same copy and
 * file survives this account making its own, and each opens for its own owner only.
 *
 * Every case plays [ConflictShape.WINNER_REMOVED_A_FILE] with the lease failing to download: the copy waits with the
 * passport's body kept, and each later run makes that body again from its source when none of this account's opens.
 */
class ConflictCopyRecordSlotTest {
    private val other = "another-account"

    private fun waiting(): ConflictFilesRig = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
        val lease = rig.open(rig.r.server.itemRows.getValue(x)).attachments.single { it.name == FILE_LEASE.name }
        rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
    }.rig

    private fun bodies(rig: ConflictFilesRig) = rig.r.cache.clientStates(ItemStore.CC_BODY_PREFIX)

    private fun givenUp(rig: ConflictFilesRig) = rig.engine.notices().filter { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP }

    /** Where a kept body says it belongs: its copy id and file id, from its stored name. */
    private class Slot(name: String) {
        val key = name.removePrefix(ItemStore.CC_BODY_PREFIX).substringBefore('@')
        val copyId = key.substringBefore('.')
        val newId = key.substringAfter('.')
        fun nameFor(owner: String) = "${ItemStore.CC_BODY_PREFIX}$key@$owner"
    }

    private fun tag(owner: String, s: Slot) = "${ItemEngine.BODY_KIND}|$owner|${s.copyId}|${s.newId}|".encodeToByteArray()

    private fun startsWith(plain: ByteArray, head: ByteArray) = plain.size >= head.size && plain.copyOfRange(0, head.size).contentEquals(head)

    /** The other account's keys: its own local seal, which this account's records never open under. */
    private fun otherKeys() = FakeKeys(null).also { it.localUserId = other }

    /** This account's kept body at [name] opened, its header made to name [owner], and sealed again under this account. */
    private fun withHeaderOwner(rig: ConflictFilesRig, text: String, s: Slot, owner: String): String {
        val plain = rig.r.keys.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, Bytes.fromB64(text))!!
        val mine = tag(rig.r.keys.localUserId, s)
        assertTrue(startsWith(plain, mine), "bed: the body's header is its whole record key")
        val again = tag(owner, s) + plain.copyOfRange(mine.size, plain.size)
        return Bytes.toB64(rig.r.keys.sealLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, again))
    }

    /** Records under the other account's key for the same copy (its job and its body for the same file). */
    private fun plantTheirs(rig: ConflictFilesRig, s: Slot): List<Pair<String, String?>> {
        val theirBody = Bytes.toB64(otherKeys().sealLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, tag(other, s) + ByteArray(64) { 3 }))
        rig.r.cache.setClientState(s.nameFor(other), theirBody)
        rig.r.cache.setClientState("${ItemStore.CC_JOB_PREFIX}${s.copyId}@$other", Bytes.toB64(ByteArray(80) { 5 }))
        return theirs(rig, s)
    }

    private fun theirs(rig: ConflictFilesRig, s: Slot): List<Pair<String, String?>> =
        listOf(s.nameFor(other), "${ItemStore.CC_JOB_PREFIX}${s.copyId}@$other").map { it to rig.r.cache.clientState(it) }

    /**
     * PROVES: a body in this account's own slot whose sealed header names another owner is replaced by this account's
     * own write of that same record when the copy's next run makes the body again, and the record then opens as this
     * account's (its header naming this account, that copy and that file); nothing under the other owner's key changes;
     * the copy is never given up for it and still waits (the lease still fails).
     */
    @Test
    fun aForeignHeaderRecordInThisAccountsSlot_isReplacedByThisAccountsOwnWrite_whichThenOpens() {
        val rig = waiting()
        val me = rig.r.keys.localUserId
        val (name, text) = bodies(rig).first()
        val s = Slot(name)
        assertEquals(s.nameFor(me), name, "bed: the body is in this account's own slot")
        val foreign = withHeaderOwner(rig, text, s, other)
        rig.r.cache.setClientState(name, foreign)
        val theirsBefore = plantTheirs(rig, s)
        rig.restart()
        rig.settle(1)

        val now = assertNotNull(rig.r.cache.clientState(name), "this account's slot holds a record")
        assertNotEquals(foreign, now, "the foreign-header record was replaced by this account's own write")
        val plain = assertNotNull(rig.r.keys.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, Bytes.fromB64(now)), "it opens under this account's seal")
        assertTrue(startsWith(plain, tag(me, s)), "it opens as this account's body for that copy and file")
        assertEquals(theirsBefore, theirs(rig, s), "nothing under the other owner's key changed")
        assertTrue(givenUp(rig).isEmpty(), "never given up for it: ${givenUp(rig)}")
        assertEquals(1, rig.engine.waitingConflictCopies().size, "the copy still waits")
    }

    /**
     * PROVES: while no write of this account's own replaces it, a foreign-header record in this account's slot stays as
     * it is: not removed, not moved, byte for byte, with nothing under the other owner's key changed (every source
     * refused, so the run makes no body).
     */
    @Test
    fun aForeignHeaderRecordInThisAccountsSlot_isNeverRemovedOrMovedOtherwise() {
        val rig = waiting()
        val (name, text) = bodies(rig).first()
        val s = Slot(name)
        val foreign = withHeaderOwner(rig, text, s, other)
        rig.r.cache.setClientState(name, foreign)
        val theirsBefore = plantTheirs(rig, s)
        val before = bodies(rig)
        rig.restart()
        rig.r.server.refuseDownload = { _ -> 500 to "internal" }
        rig.settle(1)

        assertEquals(foreign, rig.r.cache.clientState(name), "the record stays in its slot, byte for byte")
        assertEquals(before, bodies(rig), "no body is removed, moved or added")
        assertEquals(theirsBefore, theirs(rig, s), "nothing under the other owner's key changed")
        assertTrue(givenUp(rig).isEmpty(), "never given up for it: ${givenUp(rig)}")
    }

    /**
     * PROVES: account B's body for a copy and file survives account A (this engine's account) making its own body for
     * the same copy and file: B's record is unchanged, byte for byte, beside A's new one; A's opens for A only, and B's
     * for B only.
     */
    @Test
    fun anotherAccountsBodyForTheSameCopyAndFile_survivesThisAccountMakingIt_andEachOpensForItsOwnOwnerOnly() {
        val rig = waiting()
        val me = rig.r.keys.localUserId
        val (name, text) = bodies(rig).first()
        val s = Slot(name)
        val b = otherKeys()
        // B's body for the same copy and file: the same upload-ready bytes, sealed under B's seal with B's header.
        val mine = rig.r.keys.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, Bytes.fromB64(text))!!
        val theirPlain = tag(other, s) + mine.copyOfRange(tag(me, s).size, mine.size)
        val theirs = Bytes.toB64(b.sealLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, theirPlain))
        rig.r.cache.setClientState(s.nameFor(other), theirs)
        // A has not made its body yet: its next run makes it.
        rig.r.cache.setClientState(name, null)
        rig.restart()
        rig.settle(1)

        val made = assertNotNull(rig.r.cache.clientState(s.nameFor(me)), "A made its body for that copy and file")
        assertEquals(theirs, rig.r.cache.clientState(s.nameFor(other)), "B's body survives, byte for byte")
        val aOpened = assertNotNull(rig.r.keys.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, Bytes.fromB64(made)), "A's body opens for A")
        assertTrue(startsWith(aOpened, tag(me, s)), "as A's body for that copy and file")
        assertNull(b.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, Bytes.fromB64(made)), "A's body does not open for B")
        assertContentEquals(theirPlain, b.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, Bytes.fromB64(theirs)), "B's body opens for B, as B made it")
        assertNull(rig.r.keys.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, Bytes.fromB64(theirs)), "B's body does not open for A")
        assertEquals(1, rig.engine.waitingConflictCopies().size, "A's copy still waits")
    }
}
