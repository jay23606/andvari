package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The operator account's one step (spec 01 section 5.7), stored and served:
 *
 * 1. The operator, whose stored genesis is version 2, sends its honest step: it is stored, and served as
 *    `identityStep` beside the genesis, by `GET /account/keys` and in the account keys of a fresh sign-in.
 * 2. The genesis is served byte for byte as it was stored, so `H(genesis)` and every existing genesis check are unchanged
 *    (the step lives in a table of its own, `identity_steps`, never in the genesis column, which keeps the genesis frame
 *    whole and readable alone). The operator card check, which reads the stored genesis's signer, still takes the
 *    operator's next card.
 * 3. The server's own account ID for the operator is the short form of the fingerprint the step names.
 * 4. The step changes no key of the account: every column of its users row but the genesis column is as it was, and the
 *    users table has exactly the columns it had (no new column).
 * 5. An account a card of the chain names as operator may take the step after a handover too: the specification says
 *    "named as operator by a card of its chain", not only the latest card.
 *
 * Change an assertion only with a written security review.
 */
class OperatorStepStoredTest {

    @Test fun theOperatorsHonestStepIsStored_andServedBesideTheUnchangedGenesis() = operatorStepTest {
        val op = operator()
        val v2 = v2Genesis(op)
        storeGenesis(op, v2)
        val rowBefore = usersRow(op)
        val step = honestStep(op, v2)

        val r = post(op, step)
        assertEquals(OperatorStepSeam.STORED, r.status.value, "the operator's honest step is stored: ${r.bodyAsText()}")
        val rowAfter = usersRow(op)
        assertEquals(rowBefore - "genesis", rowAfter - "genesis", "no column of the account but the genesis column changed")

        val keys = keys(op)
        assertEquals(step, stepIn(keys), "the account keys serve the step byte for byte")
        assertEquals(v2, genesisIn(keys), "the account keys serve the genesis byte for byte as it was stored")
        val session = signInKeys(op)
        assertEquals(step, stepIn(session), "a fresh sign-in's account keys serve the step")
        assertEquals(v2, genesisIn(session), "a fresh sign-in's account keys serve the genesis as it was stored")

        // The card check reads the stored genesis's signer: the operator's next card is taken as before.
        val card = putCard(op, 1, op)
        assertEquals(200, card.status.value, "the operator's next card after the step: ${card.bodyAsText()}")

        assertEquals(op.accountId, serverAccountId(op), "the server's account ID for the operator is the fingerprint the step names")
    }

    @Test fun theUsersTableHasExactlyTheColumnsItHadBeforeTheStep() = operatorStepTest {
        val op = operator()
        val v2 = v2Genesis(op)
        storeGenesis(op, v2)
        assertEquals(USERS_COLUMNS, usersColumns(), "the users table as it is before any step (control)")
        assertEquals(OperatorStepSeam.STORED, post(op, honestStep(op, v2)).status.value)
        assertEquals(USERS_COLUMNS, usersColumns(), "the step adds no column")
    }

    @Test fun anAccountThatAnEarlierCardNamedAsOperatorMayStillTakeItsStep() = operatorStepTest {
        val op = operator()
        val bob = member("bob@example.com")
        val v2 = v2Genesis(op)
        storeGenesis(op, v2)
        // Card 1 hands the instance over to bob; card 0 still names op.
        val handover = putCard(op, 1, bob)
        assertEquals(200, handover.status.value, handover.bodyAsText())

        val r = post(op, honestStep(op, v2))
        assertEquals(OperatorStepSeam.STORED, r.status.value, "an account named as operator by a card of the chain: ${r.bodyAsText()}")
        assertEquals(v2, genesisIn(keys(op)), "the genesis is served as it was stored")
    }

    @Test fun anAccountWithAVersion3GenesisIsServedNoStep_control() = operatorStepTest {
        operator()
        val bob = member("bob@example.com")
        assertNull(stepIn(keys(bob)), "no step is served for an account with a version-3 genesis")
        assertNull(stepIn(signInKeys(bob)), "nor in a sign-in's account keys")
    }

    private companion object {
        /** The users table's columns before this change (the database baseline, unchanged by the change). */
        val USERS_COLUMNS = listOf(
            "userId", "email", "displayName", "kdfSalt", "kdfParams", "verifier", "wrappedUvk", "identityPub", "encryptedIdentitySeed",
            "genesis", "personalVaultId", "role", "status", "disabledAt", "recovery", "requireLink", "recoveryConfirmed",
            "quotaAccountBytes", "quotaItems", "quotaOwnedSharedVaults", "quotaOpenLinks", "ageConfirmed", "createdAt", "registeredVia",
            "totpSecret", "totpPendingSecret", "totpEnrolledAt", "totpLastStep",
        )
    }
}
