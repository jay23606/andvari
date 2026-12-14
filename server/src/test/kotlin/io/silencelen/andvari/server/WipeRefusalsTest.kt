package io.silencelen.andvari.server

import io.silencelen.andvari.server.WipeOldAccountsSeam.Reason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The accounts the command never deletes, and a name that names no account: each is refused with a non-zero exit and
 * nothing changed, listing or acting. A list that holds one refused name among names the command would delete is
 * refused whole: nothing at all is deleted.
 */
class WipeRefusalsTest {

    /** Runs the command on [names], listing and then acting: both refused, both saying why for [refused], nothing changed. */
    private fun refusedWhole(w: WipeWorld, names: List<String>, refused: String, why: Reason) {
        val before = w.state()
        for (act in listOf(false, true)) {
            val r = w.wipe(names, act)
            assertNotEquals(0, r.code, "act=$act $names\n$r")
            assertTrue(WipeOldAccountsSeam.refuses(r.text, refused, why), "act=$act: the refusal names $refused and says why ($why)\n$r")
            assertEquals(before, w.state(), "act=$act $names: nothing changed\n$r")
        }
        assertEquals(emptyList(), w.auditRows(WipeOldAccountsSeam.AUDIT_KIND), "a refusal writes no audit row of the command's kind")
    }

    @Test
    fun theOperatorAccount_isRefused() {
        val w = WipeWorld.build()
        w.commandIsThere()
        refusedWhole(w, listOf(w.name(w.operator)), w.operator.email, Reason.OPERATOR)
    }

    /** Card 0's account is refused although it is a plain member now (the operator role was handed over by card 1). */
    @Test
    fun cardZerosAccount_isRefused_evenAsAMember() {
        val w = WipeWorld.build()
        w.commandIsThere()
        refusedWhole(w, listOf(w.name(w.cardZero)), w.cardZero.email, Reason.CARD_ZERO)
    }

    @Test
    fun anAccountAlreadyInTheNewForm_isRefused() {
        val w = WipeWorld.build()
        w.commandIsThere()
        refusedWhole(w, listOf(w.name(w.newOne)), w.newOne.email, Reason.NEW_FORM)
    }

    @Test
    fun aNameOfNoAccount_isRefused() {
        val w = WipeWorld.build()
        w.commandIsThere()
        refusedWhole(w, listOf("nobody@example.com"), "nobody@example.com", Reason.UNKNOWN)
    }

    /** Each refused name, first, last and in the middle of names the command would delete: nothing at all is deleted. */
    @Test
    fun oneRefusedNameAmongGoodOnes_refusesTheWholeList() {
        val w = WipeWorld.build()
        w.commandIsThere()
        val good = listOf(w.name(w.oldOne), w.name(w.oldTwo))
        val cases = listOf(
            Triple(w.name(w.operator), w.operator.email, Reason.OPERATOR),
            Triple(w.name(w.cardZero), w.cardZero.email, Reason.CARD_ZERO),
            Triple(w.name(w.newOne), w.newOne.email, Reason.NEW_FORM),
            Triple("nobody@example.com", "nobody@example.com", Reason.UNKNOWN),
        )
        for ((bad, shown, why) in cases) {
            refusedWhole(w, listOf(bad) + good, shown, why)
            refusedWhole(w, good + bad, shown, why)
            refusedWhole(w, listOf(good[0], bad, good[1]), shown, why)
        }
        w.look { c ->
            assertEquals(1L, c.count("SELECT COUNT(*) FROM users WHERE userId=?", w.oldOne.userId))
            assertEquals(1L, c.count("SELECT COUNT(*) FROM users WHERE userId=?", w.oldTwo.userId))
        }
    }
}
