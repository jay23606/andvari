package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * One audit row of the command's own kind for each account it deleted, carrying nothing secret: no address (the audit
 * never holds one), no sign-in check, no key, and not the deleted account's id (no column keeps that id after an
 * account deletion; the deletion's rows name it by a new pseudonym). None on a listing or a refusal.
 */
class WipeAuditTest {

    @Test
    fun oneRowPerDeletedAccount_ofItsOwnKind_withNothingSecret() {
        val w = WipeWorld.build()
        assertTrue(WipeOldAccountsSeam.AUDIT_KIND in AuditKinds.ALL, "the kind is one the server lists: ${WipeOldAccountsSeam.AUDIT_KIND}")
        val secrets = w.look { c ->
            listOf(w.oldOne, w.oldTwo).flatMap { p ->
                listOf(p.email, p.email.uppercase(), p.userId, p.authKey) +
                    listOfNotNull(c.queryOne("SELECT verifier FROM users WHERE userId=?", p.userId) { it.getString(1) })
            }
        }
        val from = w.lastAuditId()
        val r = w.wipe(listOf(w.name(w.oldOne), w.name(w.oldTwo)), act = true)
        assertEquals(0, r.code, r.toString())
        val rows = w.auditRows(WipeOldAccountsSeam.AUDIT_KIND, from)
        assertEquals(2, rows.size, "one row per deleted account: $rows")
        for (row in rows) for (s in secrets) assertFalse(s in row, "the row holds no address, id, key or check: $row")
        // No row the command wrote, of any kind, holds an address.
        for (row in w.auditRowsAfter(from)) for (p in listOf(w.oldOne, w.oldTwo)) assertFalse(p.email in row.lowercase(), row)
    }

    @Test
    fun noRow_onAListing_orARefusal() {
        val w = WipeWorld.build()
        val from = w.lastAuditId()
        assertEquals(0, w.wipe(listOf(w.name(w.oldOne), w.name(w.oldTwo)), act = false).code)
        assertNotEquals(0, w.wipe(listOf(w.name(w.oldOne), w.name(w.operator)), act = true).code)
        assertNotEquals(0, w.wipe(listOf(w.name(w.newOne)), act = true).code)
        assertNotEquals(0, w.wipe(listOf(w.name(w.oldThree)), act = true).code)
        assertEquals(emptyList(), w.auditRows(WipeOldAccountsSeam.AUDIT_KIND, from))
        assertEquals(emptyList(), w.auditRowsAfter(from), "nothing at all is audited without a deletion")
        // The command is there: the same names acting do write rows (so the empty lists above are the command's own).
        assertEquals(0, w.wipe(listOf(w.name(w.oldTwo)), act = true).code)
        assertEquals(1, w.auditRows(WipeOldAccountsSeam.AUDIT_KIND, from).size)
    }
}
