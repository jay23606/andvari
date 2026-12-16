package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.savedOutcomeLine
import io.silencelen.andvari.core.client.HouseholdCopy
import io.silencelen.andvari.core.client.SaveOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The words of a copy of the newer version this device held (the held-newer road), each picked by its road and case and
 * never a push answer's or a flagged row's: the waiting line (one named, one unnamed, several; kept at rest or in memory
 * only), the files-left-out line's part that names the item (named or not), and the given-up line (reader-only or
 * unreadable, or the vault gone; named or not; one per copy). Then the save's answers while a put over an item changed in
 * two places waits: the server's refusal to show the earlier versions, a seal again the vault refused, and the sync
 * engine's rate limit and fault. Each expected line is the approved key's own text with its slots filled.
 */
class HeldNewerConflictCopyAndKeptSaveWordsTest {
    private val vault = "00000000-0000-4000-8000-0000000000aa"
    private val held = ItemNotice.ROAD_HELD_NEWER

    private fun notice(kind: String, count: Int? = null, itemName: String? = null, reason: String? = null, fileNames: List<String>? = null, memoryOnly: Boolean = false, sourceName: String? = null) =
        ItemNotice("n1", vault, "Family", kind, count, reason, itemName, fileNames, null, held, "c1", memoryOnly, sourceName)

    private fun said(n: ItemNotice): String {
        val line = assertNotNull(ContentCopy.conflictCopy(n), "the held-newer road has words of its own: ${n.kind}")
        val (shown, warn) = ContentCopy.notice(n)
        assertEquals(line, shown)
        assertFalse(warn, "never a warning: $line")
        // Never another road's words for the same notice.
        for (other in listOf(ItemNotice.ROAD_PUSH, ItemNotice.ROAD_FLAGGED)) {
            assertFalse(line == ContentCopy.conflictCopy(n.copy(road = other)), "${n.kind} never says the $other road's words")
        }
        return line
    }

    private fun filled(key: CopyKey, vararg values: String): String {
        var t = key.english
        values.forEachIndexed { i, v -> t = t.replace("{$i}", v) }
        return t
    }

    @Test
    fun theWaitingLine_opensByCount_andClosesByWhereTheHeldVersionWaits() {
        val w = ItemNotice.CONFLICT_COPY_WAITS
        val keptOne = CopyKey.NOTICE_CONFLICT_COPY_WAITS_KEPT_ONE.english
        val keptMany = CopyKey.NOTICE_CONFLICT_COPY_WAITS_KEPT_MANY.english
        val memoryOne = CopyKey.NOTICE_CONFLICT_COPY_WAITS_MEMORY_ONE.english
        val memoryMany = CopyKey.NOTICE_CONFLICT_COPY_WAITS_MEMORY_MANY.english
        assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_ONE, "Router", "Family") + " " + keptOne, said(notice(w, 1, "Router")))
        assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_UNNAMED, "Family") + " " + keptOne, said(notice(w, 1)))
        assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_MANY, "3", "Family") + " " + keptMany, said(notice(w, 3)))
        assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_ONE, "Router", "Family") + " " + memoryOne, said(notice(w, 1, "Router", memoryOnly = true)))
        assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_UNNAMED, "Family") + " " + memoryOne, said(notice(w, 1, memoryOnly = true)))
        assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_MANY, "2", "Family") + " " + memoryMany, said(notice(w, 2, memoryOnly = true)))
    }

    @Test
    fun theLeftOutLine_takesTheHeldNewerPart_namedOrNot_withTheTailsAsTheyAre() {
        val k = ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT
        val push = CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX.english
        val named = CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_HELD_NEWER.english
        val unknown = CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_HELD_NEWER_UNKNOWN.english
        val tail = CopyKey.NOTICE_CONFLICT_COPY_GONE_ONE.english
        assertEquals(tail.replace(push, named).replace("{0}", "Router").replace("{1}", "lease.pdf"), said(notice(k, 1, fileNames = listOf("lease.pdf"), sourceName = "Router")))
        assertEquals(tail.replace(push, unknown).replace("{1}", "lease.pdf"), said(notice(k, 1, fileNames = listOf("lease.pdf"))))
        val many = CopyKey.NOTICE_CONFLICT_COPY_GONE_MANY_UNNAMED.english
        assertEquals(many.replace(push, named).replace("{0}", "Router").replace("{1}", "2"), said(notice(k, 2, fileNames = listOf("a", ""), sourceName = "Router")))
    }

    @Test
    fun theGivenUpLine_byReasonAndWhetherTheItemIsNamed_oneForm_whateverTheCount() {
        val k = ItemNotice.CONFLICT_COPY_GIVEN_UP
        for (why in listOf(ItemNotice.GIVEN_UP_READER, ItemNotice.GIVEN_UP_UNREADABLE)) {
            assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER, "Router"), said(notice(k, itemName = "Router", reason = why)), why)
            assertEquals(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_UNKNOWN.english, said(notice(k, reason = why)), why)
            assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER, "Router"), said(notice(k, 2, itemName = "Router", reason = why)), "$why: no several form")
        }
        val gone = ItemNotice.GIVEN_UP_GONE
        assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_GONE, "Router"), said(notice(k, itemName = "Router", reason = gone)))
        assertEquals(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_GONE_UNKNOWN.english, said(notice(k, reason = gone)))
    }

    @Test
    fun aHeldNewerRecordThatNoLongerOpens_takesTheUnreadableForm_itsItemNotKnown() {
        // As the engines raise it: no vault, no item, the road from what is kept in the clear beside the record.
        val n = ItemNotice("n2", "", "", ItemNotice.CONFLICT_COPY_GIVEN_UP, reason = ItemNotice.GIVEN_UP_UNREADABLE, road = held, copyId = "c2")
        assertEquals(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_UNKNOWN.english, said(n))
    }

    @Test
    fun everyHeldNewerLine_isNeverThePushRoadsLine_norTheFlaggedRoadsLine() {
        // Every case of the three kinds: by count, the item named or not, where the copy waits, which files were left out
        // and why, and why the copy was given up; then the record that no longer opens.
        val cases = buildList {
            for (count in listOf(1, 2, 3)) for (name in listOf("Router", null)) for (memoryOnly in listOf(false, true)) {
                add(notice(ItemNotice.CONFLICT_COPY_WAITS, count, name, memoryOnly = memoryOnly))
            }
            for (files in listOf(listOf("lease.pdf"), listOf("a", "b"), listOf("a", ""))) for (source in listOf("Router", null)) {
                val n = notice(ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, files.size, fileNames = files, sourceName = source)
                add(n)
                add(n.copy(fileNames = null, unopenableNames = files))
                add(n.copy(unopenableNames = listOf("scan.png")))
            }
            for (why in listOf(ItemNotice.GIVEN_UP_READER, ItemNotice.GIVEN_UP_UNREADABLE, ItemNotice.GIVEN_UP_GONE)) {
                for (count in listOf(1, 2)) for (name in listOf("Router", null)) add(notice(ItemNotice.CONFLICT_COPY_GIVEN_UP, count, name, why))
            }
            add(ItemNotice("n2", "", "", ItemNotice.CONFLICT_COPY_GIVEN_UP, reason = ItemNotice.GIVEN_UP_UNREADABLE, road = held, copyId = "c2"))
        }
        val otherRoads = listOf(ItemNotice.ROAD_PUSH, ItemNotice.ROAD_FLAGGED)
        val theirLines = cases.flatMap { n -> otherRoads.map { ContentCopy.notice(n.copy(road = it)).first } }.toSet()
        for (n in cases) {
            val line = said(n)
            for (other in otherRoads) {
                assertFalse(line == ContentCopy.notice(n.copy(road = other)).first, "${n.kind} on the held-newer road never shows the $other road's line for the same notice")
            }
            assertFalse(line in theirLines, "${n.kind}: a held-newer line is never a line of the push or the flagged road: $line")
        }
    }

    @Test
    fun theSavesAnswer_whileAPutOverAnItemChangedInTwoPlacesWaits_byWhyItWaits() {
        assertEquals(CopyKey.SAVE_KEPT_VERSIONS_REFUSED.english, ContentCopy.kept(Written.KEPT_VERSIONS_REFUSED))
        assertEquals(CopyKey.SAVE_KEPT_RESEAL_REFUSED.english, ContentCopy.kept(Written.KEPT_RESEAL_REFUSED))
        assertFalse(ContentCopy.kept(Written.KEPT_RESEAL_REFUSED) == ContentCopy.kept(Written.KEPT_VERSIONS_REFUSED), "a seal again refused never says the server refused")
        // The sync engine's waiting saves: the existing lines, word for word; no answer keeps the queued line.
        assertEquals(CopyKey.SAVE_KEPT_TOO_MANY.english, savedOutcomeLine(SaveOutcome.KEPT_TOO_MANY_REQUESTS))
        assertEquals(CopyKey.SAVE_KEPT_SERVER_FAULT.english, savedOutcomeLine(SaveOutcome.KEPT_SERVER_FAULT))
        // A refused read of the earlier versions: the item engine's line, word for word, never the offline one.
        assertEquals(CopyKey.SAVE_KEPT_VERSIONS_REFUSED.english, HouseholdCopy.SAVE_KEPT_VERSIONS_REFUSED)
        assertEquals(CopyKey.SAVE_KEPT_VERSIONS_REFUSED.english, savedOutcomeLine(SaveOutcome.KEPT_VERSIONS_REFUSED))
        assertFalse(savedOutcomeLine(SaveOutcome.KEPT_VERSIONS_REFUSED) == HouseholdCopy.SAVE_OFFLINE)
        assertEquals(HouseholdCopy.SAVE_OFFLINE, savedOutcomeLine(SaveOutcome.QUEUED))
        assertNull(savedOutcomeLine(SaveOutcome.APPLIED))
    }
}
