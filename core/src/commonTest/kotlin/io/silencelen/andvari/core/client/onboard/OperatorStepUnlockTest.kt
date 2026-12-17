package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.client.onboard.OperatorStepClientSeam as Seam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The identity step at every unlock (spec 01 section 5.7), through the one open every unlock funnels into and the command
 * line's password open:
 *
 * 1. An account that a card of the pinned chain names as operator, with a version-2 genesis and its honest step, opens.
 *    Its account ID is the short form of the fingerprint the step names (f3.json's, made by other engines), and the open
 *    reports the step's hash for the device to keep.
 * 2. A version-2 genesis of an account no card names as operator is the identity fault (`bad_statement`, as today),
 *    with a good step or without one.
 * 3. Each check of the step, in the specification's order, is the identity fault with its own verdict: the parse
 *    verdicts; the signer is the account's own Ed25519 key and the card's `operatorSignKey` (`signer_not_pinned_key`);
 *    the signature (`bad_signature`); `genesisHash`, `userId`, `identityKey` and `kemKey` are the account's own
 *    (`identity_mismatch`). A broken version-2 genesis is refused by the genesis check first.
 * 4. A device that kept the hash of a first step refuses any other step for that account, and takes the same one again.
 * 5. Every fault leaves nothing of the account's secrets un-wiped, the ML-KEM dk included.
 *
 * Controls: an honest version-3 genesis opens as today with the chain naming it, and no step hash is reported; after the
 * broken rows, the honest step opens (each refusal was the input's).
 *
 * Not pinned here (README, doubts): whether the account's own device may open a version-2 genesis with no step at all,
 * and what it must do before anything uses its ML-KEM key.
 *
 * Change an assertion only with a written security review.
 */
class OperatorStepUnlockTest {
    private val base = createCryptoProvider()
    private val rows = StepRig.seedRows()
    private val alice = StepRig.keys(base, rows[0].identitySeed)
    private val bob = StepRig.keys(base, rows[1].identitySeed)
    private val namesAlice = listOf(ChainOperator(StepRig.USER, alice.signPub))

    private val aliceV2: ByteArray = StepRig.frame(base, alice.signing, StepRig.v2Genesis(StepRig.USER, alice).render(), StepRig.GENESIS_PURPOSE)
    private fun aliceStep(issuedAt: Long = StepRig.ISSUED) = StepRig.step(base, StepRig.USER, alice, aliceV2, issuedAt)
    private fun signedStep(st: StepStatement, by: StepKeys = alice): ByteArray =
        StepRig.frame(base, by.signing, st.render(), StepRig.STEP_PURPOSE)

    private fun servedWith(genesis: ByteArray, step: ByteArray?, seed: ByteArray = alice.seed): StepServed {
        val s = StepRig.served(base, seed, genesis)
        return StepServed(Seam.withStep(s.keys, step?.let { Bytes.toB64(it) }), s.uvk())
    }

    /** Opens [served] through a spy, checks the identity fault [reason], and that nothing is left. */
    private fun assertFault(served: StepServed, reason: String?, what: String, operators: List<ChainOperator> = namesAlice, kept: String? = null) {
        val spy = StepSpy(base)
        val uvk = served.uvk()
        val result = Seam.open(spy, StepRig.USER, uvk, served.keys, StepRig.INSTANCE, operators, kept)
        val fault = assertIs<AccountOpenResult.IdentityFault>(result, "$what: the identity fault, returned, not thrown")
        if (reason != null) assertEquals(reason, fault.reason, what)
        assertTrue(StepRig.allZero(uvk), "$what: the UVK the open was handed is wiped")
        assertEquals(emptyList(), spy.notWiped(), "$what: every array that held a secret of the account is zero")
    }

    @Test fun anOperatorsVersion2GenesisWithItsHonestStepOpens_andItsAccountIdIsTheStepsFingerprint() {
        for ((row, k) in rows.zip(listOf(alice, bob))) {
            val genesis = StepRig.frame(base, k.signing, StepRig.v2Genesis(StepRig.USER, k).render(), StepRig.GENESIS_PURPOSE)
            val step = signedStep(StepRig.step(base, StepRig.USER, k, genesis), k)
            val served = servedWith(genesis, step, k.seed)
            val spy = StepSpy(base)
            val opened = Seam.open(spy, StepRig.USER, served.uvk(), served.keys, StepRig.INSTANCE, listOf(ChainOperator(StepRig.USER, k.signPub)), null)
            val account = assertIs<AccountOpenResult.Opened>(opened, "${row.name}: the operator's version-2 genesis with its step opens").account
            try {
                assertEquals(row.shortForm, account.accountId(base), "${row.name}: the account ID is f3.json's, the fingerprint the step names")
                assertEquals(StepRig.hashOf(base, step), Seam.acceptedStepHash(account), "${row.name}: the hash of the step, for the device to keep")
            } finally {
                account.wipe()
            }
            // The seeds the open derived from, the ML-KEM seed and the dk: zero once the account is wiped.
            val held = setOf("X25519 seed", "Ed25519 seed", "ML-KEM seed", "ML-KEM dk")
            assertEquals(emptyList(), spy.seen.filter { it.what in held && !StepRig.allZero(it.array) }.map { it.what }, "${row.name}: after the wipe")
        }
    }

    @Test fun aVersion2GenesisOfAnAccountNoCardNamesAsOperatorIsTheIdentityFault_withAStepOrWithout() {
        val step = signedStep(aliceStep())
        val namesAnother = listOf(ChainOperator(StepRig.OTHER_USER, bob.signPub))
        assertFault(servedWith(aliceV2, step), "bad_statement", "a good step, no card names the account", operators = emptyList())
        assertFault(servedWith(aliceV2, step), "bad_statement", "a good step, the card names another account", operators = namesAnother)
        assertFault(servedWith(aliceV2, null), "bad_statement", "no step, no card names the account", operators = emptyList())
        assertFault(servedWith(aliceV2, null), "bad_statement", "no step, the card names another account", operators = namesAnother)
    }

    @Test fun eachBrokenStepIsTheIdentityFault_withTheVerdictOfItsCheck_andTheHonestStepOpensAfter() {
        val good = aliceStep()
        val bobV2 = StepRig.frame(base, bob.signing, StepRig.v2Genesis(StepRig.OTHER_USER, bob).render(), StepRig.GENESIS_PURPOSE)
        fun r(verdict: String) = Seam.stepReason(verdict)
        val brokenRows: List<Triple<String, ByteArray, String?>> = listOf(
            Triple("a version-2 step statement", signedStep(good.with("v", "2")), r("bad_statement")),
            Triple("a filled post-quantum place", signedStep(good.with("pqSig", StepRig.q("ed25519"))), r("needs_newer_andvari")),
            Triple("kemKey after pqSig", signedStep(good.moved("kemKey", after = "pqSig")), r("non_canonical")),
            Triple("signed by another account's key", signedStep(good, by = bob), r("signer_not_pinned_key")),
            Triple("a signature that does not verify", StepRig.flipSignature(signedStep(good)), r("bad_signature")),
            Triple("a genesisHash of zeros", signedStep(good.with("genesisHash", StepRig.q("0".repeat(64)))), r("identity_mismatch")),
            Triple("the genesisHash of another genesis", signedStep(good.with("genesisHash", StepRig.q(StepRig.hashOf(base, bobV2)))), r("identity_mismatch")),
            Triple("another account's userId", signedStep(good.with("userId", StepRig.q(StepRig.OTHER_USER))), r("identity_mismatch")),
            Triple("another account's identityKey", signedStep(good.with("identityKey", StepRig.q(bob.identityB64))), r("identity_mismatch")),
            Triple("another account's kemKey", signedStep(good.with("kemKey", StepRig.q(bob.kemKey))), r("identity_mismatch")),
            Triple("signer and genesisHash both wrong: the signer first", signedStep(good.with("genesisHash", StepRig.q("0".repeat(64))), by = bob), r("signer_not_pinned_key")),
            // A frame of another purpose, and bytes that are no frame: the identity fault, with the parse's verdict.
            Triple("the step's fields under the genesis purpose", StepRig.frame(base, alice.signing, good.render(), StepRig.GENESIS_PURPOSE), null),
            Triple("sixteen random bytes", base.randomBytes(16), null),
        )
        for ((what, step, reason) in brokenRows) assertFault(servedWith(aliceV2, step), reason, what)

        // The card names alice under bob's key: the step signed by alice's own key is not signed by the card's key.
        assertFault(servedWith(aliceV2, signedStep(good)), r("signer_not_pinned_key"), "the card's operatorSignKey is another key",
            operators = listOf(ChainOperator(StepRig.USER, bob.signPub)))

        // A version-2 genesis signed by another key is refused by the genesis check, before the step is read.
        val bobSignedGenesis = StepRig.frame(base, bob.signing, StepRig.v2Genesis(StepRig.USER, alice).render(), StepRig.GENESIS_PURPOSE)
        assertFault(servedWith(bobSignedGenesis, signedStep(StepRig.step(base, StepRig.USER, alice, bobSignedGenesis))), "signer_not_pinned_key",
            "a version-2 genesis signed by another key")

        // Control: the honest step opens.
        val served = servedWith(aliceV2, signedStep(good))
        assertIs<AccountOpenResult.Opened>(Seam.open(base, StepRig.USER, served.uvk(), served.keys, StepRig.INSTANCE, namesAlice, null)).account.wipe()
    }

    @Test fun aDeviceThatKeptAFirstStepRefusesAnyOther_andTakesTheSameOneAgain() {
        val first = signedStep(aliceStep())
        val kept = StepRig.hashOf(base, first)
        val later = signedStep(aliceStep(issuedAt = StepRig.ISSUED + 1))
        assertFault(servedWith(aliceV2, later), null, "a good step that is not the kept one", kept = kept)
        val served = servedWith(aliceV2, first)
        val account = assertIs<AccountOpenResult.Opened>(
            Seam.open(base, StepRig.USER, served.uvk(), served.keys, StepRig.INSTANCE, namesAlice, kept), "the kept step opens again",
        ).account
        try {
            assertEquals(kept, Seam.acceptedStepHash(account))
        } finally {
            account.wipe()
        }
    }

    @Test fun anHonestVersion3GenesisOpensAsToday_withTheChainNamingIt_andReportsNoStep() {
        val v3 = StepRig.frame(base, alice.signing, StepRig.v3Genesis(StepRig.USER, alice).render(), StepRig.GENESIS_PURPOSE)
        val served = servedWith(v3, null)
        val account = assertIs<AccountOpenResult.Opened>(Seam.open(base, StepRig.USER, served.uvk(), served.keys, StepRig.INSTANCE, namesAlice, null)).account
        try {
            assertEquals(rows[0].shortForm, account.accountId(base))
            assertNull(Seam.acceptedStepHash(account), "no step is taken for a version-3 genesis")
        } finally {
            account.wipe()
        }
    }

    @Test fun theCommandLinesPasswordOpenTakesTheOperatorsStep_andRefusesItForAnyoneElse() {
        val password = "pw " + Bytes.toHexLower(base.randomBytes(8))
        val s = StepRig.served(base, alice.seed, aliceV2, password)
        val keys = Seam.withStep(s.keys, Bytes.toB64(signedStep(aliceStep())))
        val opened = Seam.openWithPassword(base, StepRig.USER, password.toCharArray(), keys, StepRig.INSTANCE, namesAlice, null)
        assertIs<PasswordOpen.Opened>(opened, "the command line opens the operator's account with its step").account.wipe()
        val spy = StepSpy(base)
        val refused = Seam.openWithPassword(spy, StepRig.USER, password.toCharArray(), keys, StepRig.INSTANCE, emptyList(), null)
        assertEquals("bad_statement", assertIs<PasswordOpen.IdentityFault>(refused, "no card names the account").reason)
        assertEquals(emptyList(), spy.notWiped(), "nothing is left after the password open's fault")
    }
}
