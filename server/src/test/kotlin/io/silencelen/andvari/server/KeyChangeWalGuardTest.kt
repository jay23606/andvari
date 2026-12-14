package io.silencelen.andvari.server

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The two recovery copy paths that already end in the write-ahead truncate of spec 04 §3, kept as they are: turning
 * operator recovery off deletes the copy, and a re-seal after a recovery key rotation replaces it. Read as in
 * [KeyChangeWalTest]: the old copy is found before (control), and once the request has answered, with no checkpoint of
 * the test's own, a text the same request stored is found (control) and the old copy is in neither file.
 */
class KeyChangeWalGuardTest {

    @Test fun afterTheRecoveryCopyIsDeletedNeitherFileHoldsIt() = keyChangeWalTest {
        val dee = member("dee@example.com")
        val stored = copy(dee, "the recovery copy")
        ok(putCopy(dee, stored.text), "operator recovery turned on")
        assertEquals(listOf(stored.name), found(stored), "control: before the change the files hold the copy")
        ok(goPrivate(dee), "operator recovery turned off")
        val state = KeyChangeWalText("the account state the same request stored", dee.lastState!!)
        assertEquals(listOf(state.name), found(state), "control: after the change the files hold the new account state")
        assertEquals(emptyList(), found(stored), "old texts left in the files after the copy was deleted: ${whereFound(stored)}")
    }

    @Test fun afterAReSealNeitherFileHoldsTheOldCopy() = keyChangeWalTest {
        val rae = member("rae@example.com")
        val stored = copy(rae, "the recovery copy")
        ok(putCopy(rae, stored.text), "operator recovery turned on")
        assertEquals(listOf(stored.name), found(stored), "control: before the re-seal the files hold the copy")
        val resealed = copy(rae, "the re-sealed copy")
        ok(reseal(rae, resealed.text), "the re-seal")
        assertEquals(listOf(resealed.name), found(resealed), "control: after the re-seal the files hold the re-sealed copy")
        assertEquals(emptyList(), found(stored), "old texts left in the files after the re-seal: ${whereFound(stored)}")
    }
}
