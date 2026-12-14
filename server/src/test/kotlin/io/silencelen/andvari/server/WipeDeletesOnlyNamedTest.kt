package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * With the switch, the command deletes exactly the named old-form accounts, as an account deletion does (every row that
 * names the account goes, its own vaults are purged, its access to others' vaults goes), and NOTHING else: every other
 * account, its vaults, its items, its grants, its files and its sessions stay as they were, including the items and
 * files a deleted account wrote into another person's shared vault.
 */
class WipeDeletesOnlyNamedTest {

    @Test
    fun theSwitch_deletesExactlyTheNamedOldFormAccounts_andNothingElse() {
        val w = WipeWorld.build()
        val gone = setOf(w.oldOne.userId, w.oldTwo.userId)
        val bystanders = listOf(w.keep, w.newOne, w.cardZero, w.operator, w.oldThree, w.oldFour, w.oldFive)
        val bystanderVaults = bystanders.map { it.personalVaultId } + listOf(w.keepVault, w.threeVault, w.fourVault)
        val bystanderFiles = listOf(w.keepFile, w.oneInKeepFile, w.keepHomeFile, w.threeFile, w.fourFile, w.strayFile)
        val before = w.untouched(bystanders, bystanderVaults, bystanderFiles, gone)

        val r = w.wipe(listOf(w.name(w.oldOne), w.name(w.oldTwo)), act = true)
        assertEquals(0, r.code, r.toString())

        w.look { c ->
            for (p in listOf(w.oldOne, w.oldTwo)) {
                // The account row goes, as an account deletion removes it.
                assertEquals(0L, c.count("SELECT COUNT(*) FROM users WHERE userId=? OR email=?", p.userId, p.email), p.email)
                // No device and no session of it is live.
                for (d in p.devices) {
                    assertEquals(0L, c.count("SELECT COUNT(*) FROM devices WHERE deviceId=? AND revokedAt IS NULL", d), "device $d")
                    assertEquals(0L, c.count("SELECT COUNT(*) FROM sessions WHERE deviceId=? AND revokedAt IS NULL", d), "sessions of $d")
                }
                assertEquals(0L, c.count("SELECT COUNT(*) FROM sessions WHERE userId=? AND revokedAt IS NULL", p.userId))
                // Its access to other people's vaults goes.
                assertEquals(0L, c.count("SELECT COUNT(*) FROM grants WHERE userId=?", p.userId))
            }
            // Its recovery requests are void: none still names it (a request waiting for its code may stay as a decoy
            // that names no account, as an account deletion leaves it).
            assertEquals(0L, c.count("SELECT COUNT(*) FROM recovery_requests WHERE requestId=?", w.oneVerifiedRequest))
            assertEquals(0L, c.count("SELECT COUNT(*) FROM recovery_requests WHERE requestId=? AND userId IS NOT NULL", w.oneWaitingRequest))
            // Its own vaults are gone: purged (a tombstone row at most), no item content, no grant with a key, no history.
            for (v in listOf(w.oldOne.personalVaultId, w.oneVault, w.oldTwo.personalVaultId)) {
                assertEquals(0L, c.count("SELECT COUNT(*) FROM vaults WHERE vaultId=? AND purgedAt IS NULL", v), "vault $v")
                assertEquals(0L, c.count("SELECT COUNT(*) FROM items WHERE vaultId=? AND blob IS NOT NULL", v), "items of $v")
                assertEquals(0L, c.count("SELECT COUNT(*) FROM item_versions WHERE itemId IN (SELECT itemId FROM items WHERE vaultId=?)", v))
                assertEquals(0L, c.count("SELECT COUNT(*) FROM grants WHERE vaultId=? AND wrappedVk<>''", v), "grants of $v")
            }
        }
        // No cell of the database still holds the deleted accounts' ids.
        for (id in gone) assertEquals(emptyList(), w.cellsHolding(id), "cells holding $id")

        // Everyone else, and everything of theirs, is as it was.
        assertEquals(before, w.untouched(bystanders, bystanderVaults, bystanderFiles, gone))
        // The item the deleted account wrote into another person's shared vault, and its file, stay.
        w.look { c -> assertEquals(1L, c.count("SELECT COUNT(*) FROM attachments WHERE attachmentId=? AND vaultId=?", w.oneInKeepFile, w.keepVault)) }
        assertTrue(w.onDisk(w.oneInKeepFile))
    }

    /** Naming one account deletes that one alone: another old-form account that is not named stays whole. */
    @Test
    fun oneName_deletesThatAccountAlone() {
        val w = WipeWorld.build()
        val stay = listOf(w.oldTwo, w.keep, w.oldThree, w.oldFour, w.oldFive, w.newOne, w.cardZero, w.operator)
        val vaults = stay.map { it.personalVaultId } + listOf(w.keepVault, w.threeVault, w.fourVault)
        val files = listOf(w.keepFile, w.oneInKeepFile, w.keepHomeFile, w.threeFile, w.fourFile, w.strayFile)
        val gone = setOf(w.oldOne.userId)
        val before = w.untouched(stay, vaults, files, gone)
        val r = w.wipe(listOf(w.name(w.oldOne)), act = true)
        assertEquals(0, r.code, r.toString())
        w.look { c ->
            assertEquals(0L, c.count("SELECT COUNT(*) FROM users WHERE userId=?", w.oldOne.userId))
            assertEquals(1L, c.count("SELECT COUNT(*) FROM users WHERE userId=?", w.oldTwo.userId))
            assertEquals(1L, c.count("SELECT COUNT(*) FROM grants WHERE userId=? AND vaultId=?", w.oldTwo.userId, w.keepVault))
        }
        assertEquals(before, w.untouched(stay, vaults, files, gone))
    }
}
