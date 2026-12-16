package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.content.ContentCopy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a conflict copy's notice says, chosen by the copy's road: a push answer's words only on the push road, a flagged
 * row's only on the flagged road, and none of either for the held-newer road (never made by this build) or a road not
 * known. The waiting line's closing by where the copy waits: kept at rest, or in memory only. Each expected line is
 * written out in full.
 */
class ConflictCopyNoticeWordsTest {
    private val vault = "00000000-0000-4000-8000-0000000000aa"

    private fun notice(kind: String, road: String?, count: Int? = null, itemName: String? = null, reason: String? = null, fileNames: List<String>? = null, unopenable: List<String>? = null, memoryOnly: Boolean = false, sourceName: String? = null) =
        ItemNotice("n1", vault, "Family", kind, count, reason, itemName, fileNames, unopenable, road, "c1", memoryOnly, sourceName)

    private fun said(n: ItemNotice): String {
        val (line, warn) = ContentCopy.notice(n)
        assertFalse(warn, "never a warning: $line")
        return line
    }

    private val push = ItemNotice.ROAD_PUSH
    private val flagged = ItemNotice.ROAD_FLAGGED

    // ---- waiting ----

    @Test
    fun theWaitingLine_onThePushRoad_keptAtRest_andInMemoryOnly() {
        val w = ItemNotice.CONFLICT_COPY_WAITS
        assertEquals("“Router” in “Family” was also changed elsewhere. Your change is saved, and andvari is saving the other change as a copy. The server hasn't taken the copy yet: it's kept on this device, and andvari keeps trying to send it. Stay signed in on this device until it's sent.", said(notice(w, push, 1, "Router")))
        assertEquals("An item in “Family” was also changed elsewhere. Your change is saved, and andvari is saving the other change as a copy. The server hasn't taken the copy yet: it's kept on this device, and andvari keeps trying to send it. Stay signed in on this device until it's sent.", said(notice(w, push, 1)))
        assertEquals("3 items in “Family” were also changed elsewhere. Your changes are saved, and andvari is saving the other changes as copies. The server hasn't taken them yet: they're kept on this device, and andvari keeps trying to send them. Stay signed in on this device until they're sent.", said(notice(w, push, 3)))
        assertEquals("“Router” in “Family” was also changed elsewhere. Your change is saved, and andvari is saving the other change as a copy. The server hasn't taken the copy yet: andvari is holding it on this device, and keeps trying to send it. Keep andvari open, unlocked and signed in until it's sent.", said(notice(w, push, 1, "Router", memoryOnly = true)))
        assertEquals("An item in “Family” was also changed elsewhere. Your change is saved, and andvari is saving the other change as a copy. The server hasn't taken the copy yet: andvari is holding it on this device, and keeps trying to send it. Keep andvari open, unlocked and signed in until it's sent.", said(notice(w, push, 1, memoryOnly = true)))
        assertEquals("2 items in “Family” were also changed elsewhere. Your changes are saved, and andvari is saving the other changes as copies. The server hasn't taken them yet: andvari is holding them on this device, and keeps trying to send them. Keep andvari open, unlocked and signed in until they're sent.", said(notice(w, push, 2, memoryOnly = true)))
    }

    @Test
    fun theWaitingLine_onTheFlaggedRoad_keptAtRest_andInMemoryOnly() {
        val w = ItemNotice.CONFLICT_COPY_WAITS
        assertEquals("“Router” in “Family” was changed in two places, so andvari is saving a copy of it. The server hasn't taken the copy yet: it's kept on this device, and andvari keeps trying to send it. Stay signed in on this device until it's sent.", said(notice(w, flagged, 1, "Router")))
        assertEquals("An item in “Family” was changed in two places, so andvari is saving a copy of it. The server hasn't taken the copy yet: it's kept on this device, and andvari keeps trying to send it. Stay signed in on this device until it's sent.", said(notice(w, flagged, 1)))
        assertEquals("2 items in “Family” were changed in two places, so andvari is saving copies of them. The server hasn't taken them yet: they're kept on this device, and andvari keeps trying to send them. Stay signed in on this device until they're sent.", said(notice(w, flagged, 2)))
        assertEquals("“Router” in “Family” was changed in two places, so andvari is saving a copy of it. The server hasn't taken the copy yet: andvari is holding it on this device, and keeps trying to send it. Keep andvari open, unlocked and signed in until it's sent.", said(notice(w, flagged, 1, "Router", memoryOnly = true)))
        assertEquals("2 items in “Family” were changed in two places, so andvari is saving copies of them. The server hasn't taken them yet: andvari is holding them on this device, and keeps trying to send them. Keep andvari open, unlocked and signed in until they're sent.", said(notice(w, flagged, 2, memoryOnly = true)))
    }

    // ---- files left out ----

    @Test
    fun theLeftOutLine_onThePushRoad_byReasonCountAndNames() {
        val k = ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT
        assertEquals("The copy of the change made elsewhere to “Router” is saved, but its attached file “lease.pdf” was left out: the server no longer holds it for you.", said(notice(k, push, 1, fileNames = listOf("lease.pdf"), sourceName = "Router")))
        assertEquals("The copy of the change made elsewhere to “Router” is saved, but 1 attached file was left out: the server no longer holds it for you.", said(notice(k, push, 1, fileNames = listOf(""), sourceName = "Router")))
        assertEquals("The copy of the change made elsewhere to “Router” is saved, but 3 attached files were left out because the server no longer holds them for you: “a”, “b” and “c”.", said(notice(k, push, 3, fileNames = listOf("a", "b", "c"), sourceName = "Router")))
        assertEquals("The copy of the change made elsewhere to “Router” is saved, but 2 attached files were left out: the server no longer holds them for you.", said(notice(k, push, 2, fileNames = listOf("a", ""), sourceName = "Router")))
        assertEquals("The copy of the change made elsewhere to “Router” is saved, but its attached file “lease.pdf” was left out: andvari couldn't open it.", said(notice(k, push, 1, fileNames = emptyList(), unopenable = listOf("lease.pdf"), sourceName = "Router")))
        assertEquals("The copy of the change made elsewhere to “Router” is saved, but 2 attached files were left out because andvari couldn't open them: “a” and “b”.", said(notice(k, push, 2, unopenable = listOf("a", "b"), sourceName = "Router")))
        assertEquals("The copy of the change made elsewhere to “Router” is saved, but 2 attached files were left out: andvari couldn't open them.", said(notice(k, push, 2, unopenable = listOf("a", " "), sourceName = "Router")))
        assertEquals("The copy of the change made elsewhere to “Router” is saved, but 3 attached files were left out. The server no longer holds “a” for you, and andvari couldn't open “b” and “c”.", said(notice(k, push, 3, fileNames = listOf("a"), unopenable = listOf("b", "c"), sourceName = "Router")))
        assertEquals("The copy of the change made elsewhere to “Router” is saved, but 2 attached files were left out: the server no longer holds some for you, and andvari couldn't open the rest.", said(notice(k, push, 2, fileNames = listOf(""), unopenable = listOf("b"), sourceName = "Router")))
        // ITEM NAME UNKNOWN.
        assertEquals("A copy of a change made elsewhere is saved, but its attached file “lease.pdf” was left out: the server no longer holds it for you.", said(notice(k, push, 1, fileNames = listOf("lease.pdf"))))
        assertEquals("A copy of a change made elsewhere is saved, but 2 attached files were left out. The server no longer holds “a” for you, and andvari couldn't open “b”.", said(notice(k, push, 2, fileNames = listOf("a"), unopenable = listOf("b"))))
        assertEquals("A copy of a change made elsewhere is saved, but 2 attached files were left out: the server no longer holds some for you, and andvari couldn't open the rest.", said(notice(k, push, 2, fileNames = listOf(""), unopenable = listOf("b"))))
    }

    @Test
    fun theLeftOutLine_onTheFlaggedRoad_namesTheCopyAndvariMade() {
        val k = ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT
        assertEquals("The copy andvari made of “Router” is saved, but its attached file “lease.pdf” was left out: the server no longer holds it for you.", said(notice(k, flagged, 1, fileNames = listOf("lease.pdf"), sourceName = "Router")))
        assertEquals("The copy andvari made of “Router” is saved, but 1 attached file was left out: andvari couldn't open it.", said(notice(k, flagged, 1, unopenable = listOf(""), sourceName = "Router")))
        assertEquals("The copy andvari made of “Router” is saved, but 2 attached files were left out. The server no longer holds “a” for you, and andvari couldn't open “b”.", said(notice(k, flagged, 2, fileNames = listOf("a"), unopenable = listOf("b"), sourceName = "Router")))
        assertEquals("A copy andvari made of an item is saved, but 2 attached files were left out because andvari couldn't open them: “a” and “b”.", said(notice(k, flagged, 2, unopenable = listOf("a", "b"))))
    }

    // ---- given up ----

    @Test
    fun theGivenUpLine_onThePushRoad() {
        val k = ItemNotice.CONFLICT_COPY_GIVEN_UP
        for (why in listOf(ItemNotice.GIVEN_UP_READER, ItemNotice.GIVEN_UP_UNREADABLE)) {
            assertEquals("andvari couldn't save the copy of the change made elsewhere to “Router”. That change is still in the item's history in the web vault and the andvari apps.", said(notice(k, push, itemName = "Router", reason = why)), why)
            assertEquals("andvari couldn't save a copy of a change made elsewhere. That change is still in its item's history in the web vault and the andvari apps.", said(notice(k, push, reason = why)), why)
            assertEquals("andvari couldn't save the copies of 2 changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps.", said(notice(k, push, 2, reason = why)), why)
        }
        val gone = ItemNotice.GIVEN_UP_GONE
        assertEquals("andvari couldn't save the copy of the change made elsewhere to “Router”: you no longer have access to the vault it was in.", said(notice(k, push, itemName = "Router", reason = gone)))
        assertEquals("andvari couldn't save a copy of a change made elsewhere: you no longer have access to the vault it was in.", said(notice(k, push, reason = gone)))
        assertEquals("andvari couldn't save the copies of 2 changes made elsewhere: you no longer have access to the vault they were in.", said(notice(k, push, 2, reason = gone)))
    }

    @Test
    fun theGivenUpLine_onTheFlaggedRoad() {
        val k = ItemNotice.CONFLICT_COPY_GIVEN_UP
        for (why in listOf(ItemNotice.GIVEN_UP_READER, ItemNotice.GIVEN_UP_UNREADABLE)) {
            assertEquals("andvari couldn't save a copy of “Router”. Nothing is lost: the copy would only have repeated a version of “Router” you can still see in the web vault and the andvari apps.", said(notice(k, flagged, itemName = "Router", reason = why)), why)
            assertEquals("andvari couldn't save a copy of an item. Nothing is lost: the copy would only have repeated a version of that item you can still see in the web vault and the andvari apps.", said(notice(k, flagged, reason = why)), why)
            assertEquals("andvari couldn't save copies of 2 items. Nothing is lost: each copy would only have repeated a version of its item you can still see in the web vault and the andvari apps.", said(notice(k, flagged, 2, reason = why)), why)
        }
        val gone = ItemNotice.GIVEN_UP_GONE
        assertEquals("andvari couldn't save a copy of “Router”: you no longer have access to the vault it was in.", said(notice(k, flagged, itemName = "Router", reason = gone)))
        assertEquals("andvari couldn't save copies of 2 items: you no longer have access to the vault they were in.", said(notice(k, flagged, 2, reason = gone)))
        // A gone vault's copy of a flagged row whose item this device cannot name: the gone form for an unknown item.
        assertEquals("andvari couldn't save a copy of an item: you no longer have access to the vault it was in.", ContentCopy.conflictCopy(notice(k, flagged, reason = gone)))
    }

    // ---- the held-newer road, and no road ----

    @Test
    fun theHeldNewerRoad_andAnUnknownRoad_takeNoneOfTheCopysWords() {
        val kinds = listOf(ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, ItemNotice.CONFLICT_COPY_GIVEN_UP)
        for (road in listOf(ItemNotice.ROAD_HELD_NEWER, null)) for (kind in kinds) {
            val n = notice(kind, road, 1, "Router", ItemNotice.GIVEN_UP_READER, listOf("a"), sourceName = "Router")
            assertNull(ContentCopy.conflictCopy(n), "$kind on $road")
            val line = ContentCopy.notice(n).first
            for (pushOrFlagged in listOf(push, flagged)) {
                assertFalse(line == ContentCopy.notice(n.copy(road = pushOrFlagged)).first, "$kind on $road never says the $pushOrFlagged road's words")
            }
        }
    }

    // ---- the engine picks the road, and where the copy waits ----

    private fun leaseFaults(rig: ConflictFilesRig, x: String) {
        val lease = rig.open(rig.r.server.itemRows.getValue(x)).attachments.single { it.name == FILE_LEASE.name }
        rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
    }

    private fun waitsLine(rig: ConflictFilesRig): String = said(rig.engine.notices().single { it.kind == ItemNotice.CONFLICT_COPY_WAITS })

    @Test
    fun aPushAnswersCopy_keptAtRest_saysThePushRoadsKeptLine() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> leaseFaults(rig, x) }
        val line = waitsLine(p.rig)
        assertTrue(line.startsWith("“${BASE_DOC.name}” in “") && line.contains("” was also changed elsewhere. Your change is saved"), line)
        assertTrue(line.endsWith("The server hasn't taken the copy yet: it's kept on this device, and andvari keeps trying to send it. Stay signed in on this device until it's sent."), line)
    }

    @Test
    fun aPushAnswersCopy_inMemoryOnly_saysTheMemoryOnlyLine() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE, ConflictFilesRig(durable = false)) { rig, x -> leaseFaults(rig, x) }
        val line = waitsLine(p.rig)
        assertTrue(line.contains("” was also changed elsewhere. Your change is saved"), line)
        assertTrue(line.endsWith("The server hasn't taken the copy yet: andvari is holding it on this device, and keeps trying to send it. Keep andvari open, unlocked and signed in until it's sent."), line)
    }

    @Test
    fun aFlaggedRowsCopy_saysNothing_andThePushRoadsCopyKeepsItsOwnLine() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> leaseFaults(rig, x) }
        val rig = p.rig
        val x = rig.r.id()
        val lease = rig.peerFile(x, FILE_LEASE)
        rig.peerWrites(x, BASE_DOC.copy(attachments = listOf(lease)))
        rig.peerWrites(x, LOSING_DOC.copy(attachments = listOf(lease)), conflict = true)
        rig.r.server.refuseDownload = { _ -> 500 to "internal" }
        rig.settle(1)
        assertTrue(rig.engine.notices().none { it.kind == ItemNotice.CONFLICT_COPY_WAITS && it.road == ItemNotice.ROAD_FLAGGED }, "a flagged row's copy says nothing")
        val line = waitsLine(rig)
        assertTrue(line.contains("” was also changed elsewhere. Your change is saved"), line)
    }
}
