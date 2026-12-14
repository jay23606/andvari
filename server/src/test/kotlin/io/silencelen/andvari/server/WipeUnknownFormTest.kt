package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Only an account whose stored sign-in check is plainly in the old form can be wiped. A check in no known form (empty,
 * a retired marker, other text, a later prefix) is refused like any other refused name: the whole list, nothing
 * changed, no audit row.
 */
class WipeUnknownFormTest {

    @Test
    fun aStoredCheckInNoKnownForm_isRefused_andNothingChanges() {
        for (stored in listOf("", "retired", "not a known form", "ed25519:v2:AAAA")) {
            val w = WipeWorld.build()
            w.commandIsThere()
            w.servicesAt(w.startMs) { s ->
                s.db.tx { c -> check(c.exec("UPDATE users SET verifier=? WHERE userId=?", stored, w.oldOne.userId) == 1) }
            }
            val before = w.state()
            for (act in listOf(false, true)) {
                val r = w.wipe(listOf(w.name(w.oldOne), w.name(w.oldTwo)), act)
                assertNotEquals(0, r.code, "'$stored' act=$act\n$r")
                assertTrue(w.oldOne.email in r.text, "'$stored' act=$act: the refusal names the address\n$r")
                assertEquals(before, w.state(), "'$stored' act=$act: nothing changed\n$r")
            }
            assertEquals(emptyList(), w.auditRows(WipeOldAccountsSeam.AUDIT_KIND), "'$stored': no audit row")
        }
    }

    /** The deletion row a wiped account leaves counts the vaults that went with it, as the wipe's own row does. */
    @Test
    fun theDeletionRow_countsTheVaultsTheWipePurged() {
        val w = WipeWorld.build()
        val r = w.wipe(listOf(w.name(w.oldOne)), act = true)
        assertEquals(0, r.code, r.toString())
        val counts = w.look { c ->
            c.queryAll(
                "SELECT d.meta, x.meta FROM audit x JOIN audit d ON d.userId=x.userId AND d.type='account_delete' WHERE x.type=?",
                WipeOldAccountsSeam.AUDIT_KIND,
            ) { it.getString(1) to it.getString(2) }
        }
        assertEquals(1, counts.size, counts.toString())
        val (deletion, wipe) = counts.single()
        assertEquals(wipe, deletion, "the deletion row and the wipe row count the same vaults")
        assertEquals("vaults=2", wipe, "oldOne's personal vault and the shared vault it held alone")
    }
}
