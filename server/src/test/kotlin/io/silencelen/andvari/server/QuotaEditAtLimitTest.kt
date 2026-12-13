package io.silencelen.andvari.server

import io.silencelen.andvari.core.model.wire.MutationStatus
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * At the storage limit, where kept versions and the trash count, an edit that does not make an item's live content
 * longer (a password change, say) is never refused for the limit. To fit, the server removes that same item's oldest
 * kept versions, oldest first and only as many as it needs, and never the item's newest kept version (the content just
 * replaced) nor anything of another item. An edit that makes the item longer is refused as before.
 */
class QuotaEditAtLimitTest {
    @Test
    fun anEditThatDoesNotGrowTheItem_isTakenAtTheLimit_byRemovingOnlyThatItemsOldestVersions() = quotaVersionsTest {
        val a = member("a@example.com")
        val pv = a.personalVaultId
        setAccountBytes(a, 1000)
        val x = uuid()
        val y = uuid()
        val z = uuid()
        var xRev = save(a, pv, x, 0, text('A', 100))
        xRev = save(a, pv, x, xRev, text('B', 100))
        xRev = save(a, pv, x, xRev, text('C', 100))
        save(a, pv, y, save(a, pv, y, 0, text('Y', 100)), text('Z', 100))
        save(a, pv, z, 0, text('F', 500))
        assertCount(a, 1000, "x with two kept versions, y with one, and z: exactly the limit")
        val yVersions = keptVersionsOf(y)
        val zRow = storedRow(z)

        // A growing edit is refused, and nothing changes.
        val before = snapshot()
        assertQuotaRefused(put(a, pv, x, xRev, text('D', 101)), "an edit one character longer")
        assertUnchanged(before, "after the refused growing edit")

        // The same length: x's oldest version (A) makes room; B and the content just replaced (C) stay.
        val xBefore = keptVersionsOf(x)
        assertEquals(2, xBefore.size, "x keeps A and B")
        val replacedC = xRev
        val same = put(a, pv, x, xRev, text('D', 100))
        assertEquals(MutationStatus.APPLIED, same.status, "an edit of the same length is taken: ${same.reason}")
        xRev = same.newItemRev!!
        val afterSame = keptVersionsOf(x)
        assertEquals(listOf(xBefore[1].rev, replacedC), afterSame.map { it.rev }, "only x's oldest version (A) went")
        assertEquals(yVersions, keptVersionsOf(y), "y's version stays")
        assertEquals(zRow, storedRow(z), "z stays as it was")
        assertCount(a, 1000, "after the edit of the same length")

        // A shorter edit: the oldest version that is left (B) makes room, the content just replaced (D) stays.
        val shorter = put(a, pv, x, xRev, text('E', 50))
        assertEquals(MutationStatus.APPLIED, shorter.status, "a shorter edit is taken: ${shorter.reason}")
        val afterShorter = keptVersionsOf(x)
        assertEquals(afterSame.drop(1).map { it.rev } + xRev, afterShorter.map { it.rev }, "x lost its oldest version only")
        assertEquals(yVersions, keptVersionsOf(y), "y's version still stays")
        assertCount(a, 950, "after the shorter edit")
    }

    @Test
    fun theNewestKeptVersionStays_evenWhenNoRemovalMakesTheEditFit() = quotaVersionsTest {
        val a = member("a@example.com")
        val pv = a.personalVaultId
        val x = uuid()
        val z = uuid()
        var xRev = save(a, pv, x, 0, text('A', 100))
        save(a, pv, z, save(a, pv, z, 0, text('F', 400)), text('G', 400))
        assertCount(a, 900, "x with no version, z with one")
        // The limit is lowered far below what is stored.
        setAccountBytes(a, 500)
        val zVersions = keptVersionsOf(z)

        // x has no older version: the edit is taken, and the content it replaced is kept.
        val first = put(a, pv, x, xRev, text('B', 100))
        assertEquals(MutationStatus.APPLIED, first.status, "an edit that does not grow the item is never refused: ${first.reason}")
        val firstRev = keptVersionsOf(x).single().rev
        assertEquals(xRev, firstRev, "x keeps the content the edit replaced")
        xRev = first.newItemRev!!
        assertCount(a, 1000, "over the limit, with x's one kept version")

        // The next edit removes x's older version, never the one just replaced, and nothing of z.
        val second = put(a, pv, x, xRev, text('C', 100))
        assertEquals(MutationStatus.APPLIED, second.status, "the next edit is taken too: ${second.reason}")
        assertEquals(listOf(xRev), keptVersionsOf(x).map { it.rev }, "x keeps only the content just replaced")
        assertEquals(zVersions, keptVersionsOf(z), "z's version stays")
        assertCount(a, 1000, "the edit grew nothing")
    }
}
