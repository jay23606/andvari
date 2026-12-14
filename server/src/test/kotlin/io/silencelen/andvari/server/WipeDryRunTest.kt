package io.silencelen.andvari.server

import io.silencelen.andvari.server.WipeOldAccountsSeam.Listed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Without the switch that makes it act, the command only lists: nothing in the database, the attached-file folder or
 * the mail folder changes, it exits 0, and it lists for each named account exactly the account, its devices, the vaults
 * it owns, the shared vaults of others it is a member of, and the attached files of its own vaults. Nothing of another
 * person is listed as going.
 */
class WipeDryRunTest {

    @Test
    fun theListingIsTheDefault_changesNothing_andListsExactlyWhatGoes() {
        val w = WipeWorld.build()
        val before = w.state()
        val r = w.wipe(listOf(w.name(w.oldOne), w.name(w.oldTwo)), act = false)
        assertEquals(0, r.code, r.toString())
        assertEquals(before, w.state(), "a listing changes nothing\n$r")
        assertEquals(emptyList(), w.auditRows(WipeOldAccountsSeam.AUDIT_KIND), "a listing writes no audit row")

        // What goes, kind by kind.
        val goes = mapOf(
            Listed.ACCOUNT to setOf(w.oldOne.email, w.oldTwo.email),
            Listed.DEVICE to (w.oldOne.devices + w.oldTwo.devices).toSet(),
            Listed.VAULT to setOf(w.oldOne.personalVaultId, w.oneVault, w.oldTwo.personalVaultId),
            Listed.SHARE to setOf(w.keepVault),
            Listed.FILE to setOf(w.oneHomeFile, w.oneOwnFile),
        )
        // Every account, device, vault and file of the world: each is listed of a kind exactly when it goes as that kind.
        val universe = mapOf(
            Listed.ACCOUNT to w.everyone.map { it.email },
            Listed.DEVICE to w.everyDevice,
            Listed.VAULT to w.everyVault,
            Listed.SHARE to w.everyVault,
            Listed.FILE to w.everyFile,
        )
        val wrong = ArrayList<String>()
        for ((kind, ids) in universe) for (id in ids) {
            val expected = id in goes.getValue(kind)
            if (WipeOldAccountsSeam.lists(r.out, kind, id) != expected) wrong += "${kind.name} $id: listed=${!expected}, expected=$expected"
        }
        assertEquals(emptyList(), wrong, "the listing\n${r.out}")

        // Another person's vault is never listed as a vault that goes, and no device of a person not named is printed.
        assertFalse(WipeOldAccountsSeam.lists(r.out, Listed.VAULT, w.keepVault))
        assertFalse(WipeOldAccountsSeam.lists(r.out, Listed.FILE, w.oneInKeepFile), "a file the account put in another person's vault stays")
        for (p in listOf(w.keep, w.newOne, w.cardZero, w.operator, w.oldThree, w.oldFour, w.oldFive)) {
            assertFalse(WipeOldAccountsSeam.lists(r.out, Listed.ACCOUNT, p.email), "${p.email} is not named, and is not listed")
            for (d in p.devices) assertFalse(d in r.text, "a device of ${p.email} is not printed")
        }
    }

    /** The same names twice in a row: the two listings are the same, and still nothing changed. */
    @Test
    fun aListingRepeated_isTheSame_andStillChangesNothing() {
        val w = WipeWorld.build()
        val before = w.state()
        val first = w.wipe(listOf(w.name(w.oldOne)), act = false)
        val second = w.wipe(listOf(w.name(w.oldOne)), act = false)
        assertEquals(0, first.code, first.toString())
        assertEquals(first.out, second.out)
        assertEquals(before, w.state())
        assertTrue(WipeOldAccountsSeam.lists(first.out, Listed.ACCOUNT, w.oldOne.email), first.toString())
    }

    /**
     * Control: an existing host command that only reads (`andvari admin accounts`) changes nothing by this comparison,
     * so a difference the tests above find is the new command's own.
     */
    @Test
    fun control_aReadingAdminCommand_changesNothingByThisComparison() {
        val w = WipeWorld.build()
        val before = w.state()
        val r = w.tool(listOf("admin", "accounts", "--env-file", w.server.env.path))
        assertEquals(0, r.code, r.toString())
        assertTrue(w.oldOne.email in r.out, r.toString())
        assertEquals(before, w.state())
    }
}
