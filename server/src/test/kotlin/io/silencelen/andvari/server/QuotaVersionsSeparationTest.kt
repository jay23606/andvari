package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One account's history never counts against another account. The one exception is the rule live content already
 * follows: what a writer stores in someone else's shared vault (its kept versions and its trash included) counts
 * against that vault's owner. Each account is told its own total, and the operator sees each account's total on its
 * row; no account is told another's.
 */
class QuotaVersionsSeparationTest {
    @Test
    fun anAccountsHistoryCountsOnItselfOnly_andASharedVaultsHistoryOnItsOwner() = quotaVersionsTest {
        val a = member("a@example.com")
        val b = member("b@example.com")
        val carol = member("c@example.com")

        // b's own vault: an item moved to the trash.
        val bItem = uuid()
        delete(b, b.personalVaultId, bItem, save(b, b.personalVaultId, bItem, 0, text('B', 311)))
        // a's own vault: an item with one kept version.
        val aItem = uuid()
        save(a, a.personalVaultId, aItem, save(a, a.personalVaultId, aItem, 0, text('A', 523)), text('A', 601))
        // a's shared vault: b writes an item, changes it, and moves it to the trash.
        val v = sharedVault(a, b)
        val w = uuid()
        val wRev = save(b, v, w, save(b, v, w, 0, text('W', 207)), text('W', 251))
        delete(b, v, w, wRev)

        val aTotal = 523L + 601 + 207 + 251
        assertCount(a, aTotal, "a: its own history and the history b left in a's vault")
        assertCount(b, 311, "b: its own trash only, nothing of what it wrote in a's vault")
        assertCount(carol, 0, "c: nothing of anyone else's")

        assertEquals(told(a), operatorTold(a), "the operator's row of a shows a's own total")
        assertEquals(told(b), operatorTold(b), "the operator's row of b shows b's own total")
        for (other in listOf(b, carol)) {
            assertTrue(Regex("\"used\":$aTotal\\b") !in syncText(other), "${other.email} is not told a's total")
        }
    }

    /**
     * Two accounts at their own limits: the one that fills its trash is refused, the other still writes up to its own
     * limit. One account's history never takes another's room.
     */
    @Test
    fun oneAccountsFullTrash_takesNoRoomFromAnother() = quotaVersionsTest {
        val a = member("a@example.com")
        val b = member("b@example.com")
        setAccountBytes(a, 3_000)
        setAccountBytes(b, 3_000)
        val la = limitOf(a)
        val lb = limitOf(b)

        val x = uuid()
        delete(a, a.personalVaultId, x, save(a, a.personalVaultId, x, 0, text('A', la)))
        assertCount(a, la, "a: its whole limit in the trash")
        assertQuotaRefused(put(a, a.personalVaultId, uuid(), 0, text('A', 1)), "a's next item")

        save(b, b.personalVaultId, uuid(), 0, text('B', lb))
        assertCount(b, lb, "b writes up to its own limit")
        assertCount(a, la, "and a's count did not move")
    }
}
