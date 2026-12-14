package io.silencelen.andvari.server

import io.ktor.server.testing.testApplication
import io.silencelen.andvari.server.WipeOldAccountsSeam.Listed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The command's `share` lines name every shared vault of another person whose access row goes with a named account.
 * That includes a shared vault whose log lists the account under a key that is not its stored identity key: no leave
 * can be signed there, but the deletion still drops the account's grant, so the person at the host must see it listed.
 */
class WipeSharesListTest {

    /**
     * In the world of [WipeWorld], [WipeWorld.oldTwo] is a writer in [WipeWorld.keepVault] (an ordinary membership).
     * Here a new account also owns a shared vault whose log lists [WipeWorld.oldTwo] under the owner's own key, stored
     * as a server before the member key check stored such an add ([MemberKeyWorld.plantAdd]). The vault's id.
     */
    private fun plantedVault(w: WipeWorld): String {
        val clock = MutableClock(w.wipeMs)
        val svc = Services(w.config, clock, Db(w.config.dbPath), CoreTrust()).also { it.backgroundWorkers = false }
        lateinit var vaultId: String
        try {
            testApplication {
                application { andvariModule(svc) }
                val k = MemberKeyWorld(svc, clock, client)
                val owner = k.member("planted.owner@example.com")
                val two = Me(w.oldTwo.email, userId = w.oldTwo.userId)
                val v = k.sharedVault(owner)
                k.plantAdd(v, two, owner.identity.identityPubB64)
                assertEquals(owner.identity.identityPubB64, k.keyInLog(v.vaultId, two), "precondition: the log lists the account under the owner's key")
                vaultId = v.vaultId
            }
        } finally {
            svc.close()
        }
        return vaultId
    }

    /** Control: beside the planted vault, the ordinary membership is a share line, in the listing and in the run. */
    @Test
    fun anOrdinaryMembership_isAShareLine_inTheListingAndTheRun() {
        val w = WipeWorld.build()
        plantedVault(w)
        val names = listOf(w.name(w.oldTwo))

        val listing = w.wipe(names, act = false)
        assertEquals(0, listing.code, listing.toString())
        assertTrue(WipeOldAccountsSeam.lists(listing.out, Listed.SHARE, w.keepVault), "listing: the ordinary membership is a share line\n$listing")

        val r = w.wipe(names, act = true)
        assertEquals(0, r.code, r.toString())
        assertTrue(WipeOldAccountsSeam.lists(r.out, Listed.SHARE, w.keepVault), "run: the ordinary membership is a share line\n$r")
    }

    @Test
    fun aVaultListingTheAccountUnderAnotherKey_isAShareLine_inTheListingAndTheRun() {
        val w = WipeWorld.build()
        val planted = plantedVault(w)
        assertNotEquals(w.keepVault, planted)
        val names = listOf(w.name(w.oldTwo))

        val listing = w.wipe(names, act = false)
        assertEquals(0, listing.code, listing.toString())
        assertTrue(WipeOldAccountsSeam.lists(listing.out, Listed.SHARE, planted), "listing: the vault listing the account under another key is a share line\n$listing")

        val r = w.wipe(names, act = true)
        assertEquals(0, r.code, r.toString())
        assertTrue(WipeOldAccountsSeam.lists(r.out, Listed.SHARE, w.keepVault), "run: the ordinary membership is a share line\n$r")
        assertTrue(WipeOldAccountsSeam.lists(r.out, Listed.SHARE, planted), "run: the vault listing the account under another key is a share line\n$r")
        w.look { c ->
            assertEquals(0L, c.count("SELECT COUNT(*) FROM grants WHERE userId=? AND vaultId IN (?,?)", w.oldTwo.userId, w.keepVault, planted), "run: both access rows went")
        }
    }
}
