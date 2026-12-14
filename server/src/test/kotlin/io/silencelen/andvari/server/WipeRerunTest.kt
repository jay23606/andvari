package io.silencelen.andvari.server

import io.silencelen.andvari.server.WipeOldAccountsSeam.Reason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The same names again after the deletion went through: the command either refuses them as names of no account
 * (non-zero) or says there is nothing to delete (exit 0); either way it changes nothing, writes no audit row, and
 * removes none of the files the first run left to the sweep.
 */
class WipeRerunTest {

    @Test
    fun theSameNamesAgain_refuseOrSayNothingToDo_andChangeNothing() {
        val w = WipeWorld.build()
        val names = listOf(w.name(w.oldOne), w.name(w.oldTwo))
        val first = w.wipe(names, act = true)
        assertEquals(0, first.code, first.toString())
        val after = w.state()
        val from = w.lastAuditId()
        for (act in listOf(true, false)) {
            val again = w.wipe(names, act)
            val refused = again.code != 0 && names.all { WipeOldAccountsSeam.refuses(again.text, it, Reason.UNKNOWN) }
            val nothing = again.code == 0 && WipeOldAccountsSeam.saysNothingToDo(again.out)
            assertTrue(refused || nothing, "act=$act: the names of deleted accounts are refused, or nothing is to do\n$again")
            assertEquals(after, w.state(), "act=$act: nothing changed\n$again")
        }
        assertEquals(emptyList(), w.auditRowsAfter(from))
        assertTrue(w.onDisk(w.oneHomeFile) && w.onDisk(w.oneOwnFile), "the files the first run left to the sweep are still there")
    }

    /** One name deleted before, one name still there: the second is deleted as if alone, or the list is refused whole. */
    @Test
    fun aDeletedNameBesideALiveOne_neverDeletesTheLiveOneUnlisted() {
        val w = WipeWorld.build()
        assertEquals(0, w.wipe(listOf(w.name(w.oldOne)), act = true).code)
        val listing = w.wipe(listOf(w.name(w.oldOne), w.name(w.oldTwo)), act = false)
        val acting = w.wipe(listOf(w.name(w.oldOne), w.name(w.oldTwo)), act = true)
        val stillThere = w.look { c -> c.count("SELECT COUNT(*) FROM users WHERE userId=?", w.oldTwo.userId) }
        if (acting.code == 0) {
            assertTrue(WipeOldAccountsSeam.lists(listing.out, WipeOldAccountsSeam.Listed.ACCOUNT, w.oldTwo.email), "what goes was listed first\n$listing")
            assertEquals(0L, stillThere)
        } else {
            assertEquals(1L, stillThere, "a refused list deletes nothing\n$acting")
        }
    }
}
