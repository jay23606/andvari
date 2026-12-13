package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * On Windows the assisted-recovery request (its request key and poll secret, which together pick up the operator's
 * answer and open the account's vault key) lives under LOCALAPPDATA, beside the kit kept for a day, and never in the
 * part of the profile a roaming setup copies to a server. The record is still wrapped by the key store, and still held
 * in memory only where there is none.
 */
class LocalRequestPlaceTest {
    @Test
    fun onWindowsTheRequestIsWrittenUnderTheLocalApplicationDataAndARestartReadsIt() {
        LocalRequestBed().use { b ->
            val r = KeptRequest(1)
            b.store(b.start()).set(r.key, r.record())
            val copy = b.assertOneCopyUnder(r, File(b.localAppData, "andvari"), "after the request was made")
            val raw = copy.readText()
            assertTrue(SessionWrap.isWrapped(raw), "still wrapped by the key store")
            assertTrue(r.secrets.none { it in raw }, "nothing of it as text on disk")
            b.assertRoamingHoldsNoRequest(r, at = "after the request was made")
            assertEquals(r.record(), b.store(b.start()).get(r.key), "a restart reads it")
            b.assertRoamingHoldsNoRequest(r, at = "after a restart")
        }
    }

    @Test
    fun withoutTheVariableTheRequestGoesToTheProfilesLocalFolderNeverItsRoamingPart() {
        LocalRequestBed().use { b ->
            val r = KeptRequest(2)
            val env = mapOf("APPDATA" to File(File(b.userHome, "AppData"), "Roaming").path)
            b.store(b.start(env = env)).set(r.key, r.record())
            b.assertOneCopyUnder(r, File(b.profileLocal, "andvari"), "LOCALAPPDATA not set")
            b.assertRoamingHoldsNoRequest(r, at = "LOCALAPPDATA not set")
            assertEquals(r.record(), b.store(b.start(env = env)).get(r.key))
        }
    }

    @Test
    fun nothingInTheRoamingPartHoldsTheRequestAtAnyStepOfItsLife() {
        LocalRequestBed().use { b ->
            val first = KeptRequest(3)
            val second = KeptRequest(4, origin = "https://other.example")
            val local = File(b.localAppData, "andvari")
            val hold = first.createdAt + 7 * 86_400_000L

            // Made: the request is sent and kept.
            b.store(b.start()).set(first.key, first.record())
            b.assertOneCopyUnder(first, local, "made")
            b.assertRoamingHoldsNoRequest(first, at = "made")

            // Polled: the emailed code checked, the hold's end kept; days later, after restarts.
            b.store(b.start()).set(first.key, first.record(hold))
            b.assertOneCopyUnder(first, local, "polled")
            b.assertRoamingHoldsNoRequest(first, at = "polled")
            val later = b.start()
            assertEquals(first.record(hold), b.store(later).get(first.key), "the hold's end survives a restart")
            b.assertRoamingHoldsNoRequest(first, at = "read after a restart")

            // Answered: the new password committed, the request removed.
            b.store(later).set(first.key, null)
            assertEquals(emptyList(), b.liveCopies(first).map(b::where), "answered: no copy left anywhere")
            b.assertRoamingHoldsNoRequest(first, at = "answered")

            // A second request, at another server, made and then cancelled by the person.
            val again = b.start()
            b.store(again).set(second.key, second.record())
            b.assertOneCopyUnder(second, local, "the second request made")
            b.assertRoamingHoldsNoRequest(first, second, at = "the second request made")
            b.store(again).set(second.key, null)
            assertEquals(emptyList(), b.liveCopies(second).map(b::where), "cancelled: no copy left anywhere")
            b.assertRoamingHoldsNoRequest(first, second, at = "cancelled")
            assertNull(b.store(b.start()).get(second.key))
            b.assertRoamingHoldsNoRequest(first, second, at = "the last start")
        }
    }

    @Test
    fun withNoKeyStoreTheRequestIsHeldInMemoryOnlyAsBefore() {
        LocalRequestBed(keyStore = NoKeyStore).use { b ->
            val r = KeptRequest(5)
            val home = b.start()
            b.store(home).set(r.key, r.record())
            assertEquals(r.record(), b.store(home).get(r.key), "held for the run")
            assertTrue(home.requestFile.heldInMemoryOnly)
            assertEquals(emptyList(), b.files(b.base).filter { f -> r.secrets.any { it in f.readText() } }.map(b::where), "never written unwrapped")
            assertFalse(b.store(b.start()).get(r.key) != null, "it does not outlive the run")
        }
    }
}
