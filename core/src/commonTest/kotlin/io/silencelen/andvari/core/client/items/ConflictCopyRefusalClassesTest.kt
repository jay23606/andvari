package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.ContentCopy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * How each refusal of a conflict copy's upload or put settles the copy on [ItemEngine], decided by the refusal's code:
 * given up once, said once and nothing of it kept; or waiting, said to wait, with whose space is out while the last
 * refusal is quota_exceeded. And the words of the given-up and waiting notices by road.
 */
class ConflictCopyRefusalClassesTest {
    private fun givenUpOnce(p: PlayedConflict, why: String) {
        val rig = p.rig
        assertTrue(ConflictCopyFilesSeam.versionsKept(rig).none { carriesLosingText(it) }, "nothing of the copy waits ($why)")
        assertTrue(ConflictCopyFilesSeam.fileBodiesKept(rig).isEmpty(), "no body of the copy is kept ($why)")
        assertFalse(ConflictCopyFilesSeam.toldCopyWaits(rig.engine, rig.shared), "not said to wait ($why)")
        val line = ConflictCopyFilesSeam.givenUpLine("Router")
        assertEquals(1, ConflictCopyFilesSeam.linesSaid(rig.engine, rig.shared).count { it == line }, "the given-up line said once ($why)")
        assertWinnerKept(p, why)
    }

    private fun refusedRow(code: String) = playConflict(ConflictShape.LOSER_ADDED_A_FILE) { rig, x ->
        rig.server.refuseRow = { m -> if (rig.isNewItemPut(m, x)) code else null }
    }

    private fun refusedUpload(status: Int, code: String) = playConflict(ConflictShape.LOSER_ADDED_A_FILE) { rig, x ->
        rig.server.refuseUpload = { itemId -> if (itemId != x) Pair(status, code) else null }
    }

    private fun refusedPush(status: Int, code: String) = playConflict(ConflictShape.LOSER_ADDED_A_FILE) { rig, x ->
        rig.server.refusePush = { ms -> if (ms.any { rig.isNewItemPut(it, x) }) Pair(status, code) else null }
    }

    @Test
    fun aCopyPutRejectedForGood_isGivenUpOnce() {
        for (code in listOf("item_too_large", "too_many_attachments", "item_attachment_quota")) {
            val p = refusedRow(code)
            p.rig.settle(3)
            givenUpOnce(p, "row $code")
        }
    }

    @Test
    fun anUploadRefusedForItsSize_isGivenUpOnce() {
        for ((status, code) in listOf(413 to "attachment_too_large", 413 to "payload_too_large", 400 to "bad_request")) {
            val p = refusedUpload(status, code)
            p.rig.settle(3)
            givenUpOnce(p, "upload $status $code")
        }
    }

    @Test
    fun aPutOfTheCopyRefusedAsABadRequest_isGivenUpOnce() {
        val p = refusedPush(400, "bad_request")
        p.rig.settle(3)
        givenUpOnce(p, "push 400 bad_request")
    }

    /**
     * A copy's own put row answered rejected gives the copy up once for every reason but quota_exceeded (it waits) and
     * unknown_attachment (its files go up once more first): one that can never pass, such as item_purged, and one this
     * build does not know alike, never left waiting.
     */
    @Test
    fun aCopyPutRejectedForAnyOtherReason_isGivenUpOnce() {
        for (code in listOf("item_purged", "a_reason_this_build_does_not_know")) {
            val p = refusedRow(code)
            p.rig.settle(3)
            givenUpOnce(p, "row $code")
        }
    }

    @Test
    fun noWriteGrant_isGivenUpAtTheNextRun_inTheFormTheVaultTakesThen() {
        val p = refusedPush(403, "no_write_grant")
        assertTrue(ConflictCopyFilesSeam.toldCopyWaits(p.rig.engine, p.rig.shared), "not given up before a pull showed the vault")
        p.rig.settle(2)
        // The vault is still granted: the first form, with the pointer to the item's history.
        givenUpOnce(p, "push 403 no_write_grant")
    }

    @Test
    fun quotaExceeded_andOtherFaults_wait_andOnlyQuotaSaysWhoseSpaceIsOut() {
        val theirs = "\n" + CopyKey.NOTICE_CONFLICT_COPY_WAITS_FULL_THEIRS.english
        for ((status, code) in listOf(413 to "quota_exceeded", 429 to "rate_limited", 503 to "unavailable", 401 to "unauthorized")) {
            val p = refusedUpload(status, code)
            p.rig.settle(2)
            val rig = p.rig
            assertTrue(ConflictCopyFilesSeam.toldCopyWaits(rig.engine, rig.shared), "said to wait (upload $status $code)")
            assertTrue(ConflictCopyFilesSeam.versionsKept(rig).any { carriesLosingText(it) }, "the losing version waits (upload $status $code)")
            val lines = ConflictCopyFilesSeam.linesSaid(rig.engine, rig.shared)
            // A co-writer's vault: the owner's space, never this account's.
            assertEquals(code == "quota_exceeded", lines.any { it.endsWith(theirs) }, "whose space is out, only for quota_exceeded (upload $status $code)")
            assertTrue(lines.none { it.endsWith(CopyKey.NOTICE_CONFLICT_COPY_WAITS_FULL_YOURS.english) }, "never YOURS in a vault this account does not own")
            if (code == "quota_exceeded") {
                rig.server.refuseUpload = { itemId -> if (itemId != p.itemId) Pair(503, "unavailable") else null }
                rig.settle(1)
                assertTrue(ConflictCopyFilesSeam.linesSaid(rig.engine, rig.shared).none { it.contains(theirs) }, "gone once it waits for another reason")
                rig.server.refuseUpload = null
                rig.settle(2)
                assertTrue(ConflictCopyFilesSeam.linesSaid(rig.engine, rig.shared).none { it.contains(theirs) }, "gone once it lands")
            }
        }
    }

    /**
     * A copy refused by an answer that can mean this account lost the vault (its put answered 403 no_write_grant, or its
     * row denied) is never given up at that answer: at the next run, after a pull, it is given up in the form the vault
     * takes then. No longer granted: the vault-gone form, with no pointer to a history the person can no longer open.
     * Still granted, as a writer or as a reader: the first form, with the pointer to the item's history. Once, either way.
     */
    @Test
    fun aGrantRefusal_isGivenUpAfterAPull_inTheFormTheVaultTakesThen() {
        val first = ConflictCopyFilesSeam.givenUpLine("Router")
        val gone = ContentCopy.notice(
            ItemNotice("", "", "", ItemNotice.CONFLICT_COPY_GIVEN_UP, reason = ItemNotice.GIVEN_UP_GONE, itemName = "Router", road = ItemNotice.ROAD_PUSH),
        ).first
        assertTrue(first != null && first != gone, "bed: two forms")
        val refusals = listOf<Pair<String, () -> PlayedConflict>>(
            "push 403 no_write_grant" to { refusedPush(403, "no_write_grant") },
            "row denied" to {
                playConflict(ConflictShape.LOSER_ADDED_A_FILE) { rig, x -> rig.r.server.denyIf = { m -> rig.isNewItemPut(m, x) } }
            },
        )
        for ((refusal, play) in refusals) {
            for (vault in listOf("no longer granted", "still granted as a reader", "still granted as a writer")) {
                val why = "$refusal, then $vault"
                val p = play()
                val rig = p.rig
                assertTrue(ConflictCopyFilesSeam.toldCopyWaits(rig.engine, rig.shared), "not given up before a pull showed the vault ($why)")
                assertTrue(rig.engine.notices().none { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP }, "nothing given up at the answer ($why)")
                when (vault) {
                    "no longer granted" -> rig.r.keys.depart(rig.shared, VaultDeparture.REMOVED)
                    "still granted as a reader" -> rig.r.keys.open.getValue(rig.shared).role = VaultAccess.ROLE_READER
                }
                rig.settle(2)
                val said = ConflictCopyFilesSeam.linesSaid(rig.engine, rig.shared)
                val (wanted, never) = if (vault == "no longer granted") gone to first else first to gone
                assertEquals(1, said.count { it == wanted }, "the form the vault takes, said once ($why): $said")
                assertTrue(said.none { it == never }, "never the other form ($why): $said")
                assertTrue(ConflictCopyFilesSeam.versionsKept(rig).none { carriesLosingText(it) }, "nothing of the copy waits ($why)")
                assertTrue(ConflictCopyFilesSeam.fileBodiesKept(rig).isEmpty(), "no body of the copy is kept ($why)")
                assertFalse(ConflictCopyFilesSeam.toldCopyWaits(rig.engine, rig.shared), "not said to wait ($why)")
            }
        }
    }

    private fun waits(yours: Boolean, reason: String?) = ItemNotice(
        "n", "v", "Family", ItemNotice.CONFLICT_COPY_WAITS, count = 1, reason = reason, itemName = "Router", road = ItemNotice.ROAD_PUSH, spaceYours = yours,
    )

    @Test
    fun theStorageFullLine_isYoursOrTheirs_andOnlyForQuotaExceeded() {
        val yours = ContentCopy.notice(waits(true, "quota_exceeded")).first
        val theirs = ContentCopy.notice(waits(false, "quota_exceeded")).first
        val plain = ContentCopy.notice(waits(true, null)).first
        assertEquals(plain + "\n" + CopyKey.NOTICE_CONFLICT_COPY_WAITS_FULL_YOURS.english, yours)
        assertEquals(plain + "\n" + CopyKey.NOTICE_CONFLICT_COPY_WAITS_FULL_THEIRS.english, theirs)
        assertFalse(plain.contains("out of space"), "no second line without quota_exceeded")
        assertFalse(yours.contains("in the web vault or the andvari apps"), "the core form names no place")
    }

    @Test
    fun theTwoGapLines_andTheHeldNewerRoadSaysNothing() {
        val flaggedGone = ItemNotice("n", "v", "Family", ItemNotice.CONFLICT_COPY_GIVEN_UP, reason = ItemNotice.GIVEN_UP_GONE, road = ItemNotice.ROAD_FLAGGED, copyId = "c")
        assertEquals(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_GONE_UNKNOWN.english, ContentCopy.notice(flaggedGone).first)
        val unopened = ItemNotice("n", "", "", ItemNotice.CONFLICT_COPY_GIVEN_UP, reason = ItemNotice.GIVEN_UP_UNREADABLE, copyId = "c")
        assertEquals(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_UNOPENED.english, ContentCopy.notice(unopened).first)
        val heldLines = mapOf(
            ItemNotice.CONFLICT_COPY_GIVEN_UP to CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_UNKNOWN.english,
            ItemNotice.CONFLICT_COPY_WAITS to CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_UNNAMED.english.replace("{0}", "Family") + " " + CopyKey.NOTICE_CONFLICT_COPY_WAITS_KEPT_ONE.english,
            ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT to CopyKey.NOTICE_CONFLICT_COPY_GONE_ONE.english
                .replace(CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX.english, CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_HELD_NEWER_UNKNOWN.english).replace("{1}", "lease.pdf"),
        )
        for (kind in listOf(ItemNotice.CONFLICT_COPY_GIVEN_UP, ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT)) {
            val held = ItemNotice("n", "v", "Family", kind, count = 1, reason = ItemNotice.GIVEN_UP_UNREADABLE, road = ItemNotice.ROAD_HELD_NEWER, copyId = "c", fileNames = listOf("lease.pdf"))
            assertEquals(heldLines.getValue(kind), ContentCopy.notice(held).first, "the held-newer road says its own line ($kind)")
        }
    }
}
