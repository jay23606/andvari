package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The signing sign-in, test 6: the legacy upgrade, rows 95 `/auth/upgrade/verify` and 96 `/auth/upgrade/commit` (spec 03
 * §2.2; the statement must be the stored identity's, and no fall-back to the old sign-in). An edge that holds a captured `authKey` gets a ticket and password-sealed material from
 * row 95 and no further: row 96 needs a 0x0C `auth-key-upgrade` statement by the account's IDENTITY key, checked against
 * the STORED `identityPub`, bound to the ticket's userId, the canonical origin, the body's `newAuthPub` and the ticket,
 * plus a proof by the new key. Every refusal is the uniform `401 invalid_credentials`, consumes the ticket, and writes
 * nothing (the CAS is not applied). After the swap `authKey` opens nothing, the replayed bodies fail, and the legacy kit
 * stops (a legacy kit only while BOTH the kit row and the verifier are legacy).
 */
class LegacyUpgradeTest {
    private val post = HttpMethod.Post

    private class Fx(val c: HttpClient, val s: Services, val clock: MutableClock) {
        val origin: String get() = s.config.canonicalOrigin
    }

    private suspend fun phase1(f: Fx, email: String, authKey: String): HttpResponse {
        SigninKit.fresh(f.s, email)
        return f.c.call(post, SigninSpec.UPGRADE_VERIFY, "{\"email\":\"$email\",\"authKey\":\"$authKey\"}")
    }

    private suspend fun ticket(f: Fx, a: SigninKit.Acct): String {
        val r = phase1(f, a.email, a.authKey)
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "phase 1 with the right authKey: $text")
        val o = WireJson.json.parseToJsonElement(text).jsonObject
        for (k in listOf("upgradeTicket", "userId", "wrappedUvk", "encryptedIdentitySeed", "identityPub", "kdfSalt", "kdfParams")) assertTrue(k in o, "row 95 answers $k: $text")
        assertEquals(a.userId, o["userId"]!!.jsonPrimitive.content)
        val t = o["upgradeTicket"]!!.jsonPrimitive.content
        assertEquals(32, SigninKit.unb64(t).size, "a ticket is 32 bytes")
        return t
    }

    /** One phase-2 request, as sent: replayable byte for byte. */
    private class Attempt(val body: String, val proof: String, val newKeys: SigninKit.Keys)

    /**
     * A phase-2 request for [a] on [ticket]. Every part is correct unless a test swaps it: the statement's signer, purpose
     * code and text; whether the body carries a statement; the proof's key, purpose, subject and nonce.
     */
    private fun attempt(
        f: Fx, a: SigninKit.Acct, ticket: String,
        newKeys: SigninKit.Keys = SigninKit.newKeys(),
        signer: Pair<ByteArray, ByteArray> = a.identity.sign.publicKey to a.identity.sign.privateKey,
        code: Int = SigninSpec.UPGRADE_CODE,
        statement: String = SigninKit.upgradeStatement(a.userId, f.origin, newKeys.pubB64, ticket, f.clock.now()),
        withStatement: Boolean = true,
        proofKeys: SigninKit.Keys = newKeys,
        proofPurpose: String = SigninSpec.P_UPGRADE,
        proofSubject: String = a.email,
        proofNonce: ByteArray = SigninKit.unb64(ticket),
    ): Attempt {
        val frame = SigninKit.b64(SigninKit.frame(signer.first, signer.second, code, statement))
        val device = "\"device\":{\"platform\":\"linux\",\"name\":\"cli\",\"deviceSecret\":\"${SigninKit.b64(SigninKit.random(32))}\"}"
        val body = if (withStatement) "{\"upgradeTicket\":\"$ticket\",\"newAuthPub\":\"${newKeys.pubB64}\",\"statement\":\"$frame\",$device}"
        else "{\"upgradeTicket\":\"$ticket\",\"newAuthPub\":\"${newKeys.pubB64}\",$device}"
        return Attempt(body, SigninKit.proofOver(proofKeys, proofPurpose, f.origin, proofSubject, proofNonce, body), newKeys)
    }

    private suspend fun send(f: Fx, at: Attempt): SigninKit.Answer {
        SigninKit.fresh(f.s)
        return SigninKit.answer(SigninKit.send(f.c, post, SigninSpec.UPGRADE_COMMIT, at.body, at.proof))
    }

    private fun legacyKitVerifyBody(email: String, rak: String) = "{\"email\":\"$email\",\"recoveryAuthKey\":\"$rak\"}"

    private suspend fun kitVerify(f: Fx, body: String, proof: String? = null): HttpResponse {
        SigninKit.fresh(f.s)
        return SigninKit.send(f.c, post, SigninSpec.RECOVERY_VERIFY, body, proof)
    }

    private fun count(s: Services, sql: String, vararg args: Any?): Long = s.db.read { it.count(sql, *args) }

    @Test
    fun aGoodUpgrade_swapsTheVerifier_endsOtherSessions_records_mails_andThenAuthKeyOpensNothing() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val f = Fx(client, s, clock)
        val a = SigninKit.seedLegacy(s, "operator@example.org", role = "operator")
        val rak = SigninKit.legacyKit(s, a.userId)
        val (_, oldToken) = SigninKit.mintSession(s, a.userId)
        // The refusals after the swap are compared with an unknown address's.
        val unknownPhase1 = SigninKit.answer(phase1(f, "nobody@example.org", a.authKey))
        assertEquals(401, unknownPhase1.status, unknownPhase1.body)

        val t = ticket(f, a)
        val good = attempt(f, a, t)
        val ok = send(f, good)
        assertEquals(200, ok.status, ok.body)
        assertEquals(SigninSpec.VERIFIER_PREFIX + good.newKeys.pubB64, SigninKit.verifierOf(s, a.userId), "the verifier is the signing form of newAuthPub")
        assertEquals(401, f.c.call(HttpMethod.Get, "/api/v1/account/keys", token = oldToken).status.value, "every other session ends")
        assertEquals(1L, count(s, "SELECT COUNT(*) FROM audit WHERE type='proof_upgrade' AND userId=?", a.userId), "audited proof_upgrade")
        assertEquals(1, Flow.sink(s).count { it.first == "sign_in_upgraded" && it.second == a.email }, "mailed sign_in_upgraded")
        val after = SigninKit.snapshot(s, a.userId)

        // After the swap: the same phase 1 answers as for an unknown address.
        SigninKit.assertSameRefusal(unknownPhase1, SigninKit.answer(phase1(f, a.email, a.authKey)), "phase 1 replayed after the swap")
        // The same phase 2, byte for byte: refused.
        val replay = send(f, good)
        assertEquals(401, replay.status, replay.body)
        assertTrue("\"invalid_credentials\"" in replay.body, replay.body)
        // The legacy kit stops at the swap.
        val kit = kitVerify(f, legacyKitVerifyBody(a.email, rak))
        assertEquals(401, kit.status.value, "the legacy kit after the swap: ${kit.bodyAsText()}")
        assertEquals(after, SigninKit.snapshot(s, a.userId), "nothing after the swap wrote anything")
        // And the new key signs in.
        val n = SigninKit.issue(f.c, s, a.email).nonce
        assertEquals(200, SigninKit.login(f.c, s, a.email, good.newKeys, n).status.value, "the upgraded account signs in with its new key")
    }

    @Test
    fun everyBadStatementOrProof_isTheUniform401_writesNothing_andSpendsTheTicket() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val f = Fx(client, s, clock)
        val a = SigninKit.seedLegacy(s, "operator@example.org", role = "operator")
        val b = SigninKit.seedLegacy(s, "member@example.org")
        SigninKit.mintSession(s, a.userId)
        val before = SigninKit.snapshot(s, a.userId)

        val cases = listOf<Pair<String, (String, SigninKit.Keys) -> Attempt>>(
            // The statement must be the STORED identity's.
            "statement by another identity key" to { t, k -> TestKit.Identity().let { o -> attempt(f, a, t, k, signer = o.sign.publicKey to o.sign.privateKey) } },
            "statement by another account's identity" to { t, k -> attempt(f, a, t, k, signer = b.identity.sign.publicKey to b.identity.sign.privateKey) },
            "statement by the new sign-in key" to { t, k -> attempt(f, a, t, k, signer = k.pub to k.secret) },
            // The purpose byte and literal.
            "purpose byte 0x0A (the veto)" to { t, k -> attempt(f, a, t, k, code = 0x0A) },
            "purpose byte 0x0D (reserved)" to { t, k -> attempt(f, a, t, k, code = 0x0D) },
            "purpose literal recovery-veto under 0x0C" to { t, k -> attempt(f, a, t, k, statement = SigninKit.upgradeStatement(a.userId, f.origin, k.pubB64, t, clock.now()).replace("auth-key-upgrade", "recovery-veto")) },
            "statement version 3" to { t, k -> attempt(f, a, t, k, statement = SigninKit.upgradeStatement(a.userId, f.origin, k.pubB64, t, clock.now()).replace("{\"v\":2", "{\"v\":3")) },
            // The statement's bindings.
            "statement names another userId" to { t, k -> attempt(f, a, t, k, statement = SigninKit.upgradeStatement(b.userId, f.origin, k.pubB64, t, clock.now())) },
            "statement names another origin" to { t, k -> attempt(f, a, t, k, statement = SigninKit.upgradeStatement(a.userId, "https://vault.example.org", k.pubB64, t, clock.now())) },
            "statement names the origin with a slash" to { t, k -> attempt(f, a, t, k, statement = SigninKit.upgradeStatement(a.userId, "${f.origin}/", k.pubB64, t, clock.now())) },
            "statement names another newAuthPub" to { t, k -> attempt(f, a, t, k, statement = SigninKit.upgradeStatement(a.userId, f.origin, SigninKit.newKeys().pubB64, t, clock.now())) },
            "statement names another nonce" to { t, k -> attempt(f, a, t, k, statement = SigninKit.upgradeStatement(a.userId, f.origin, k.pubB64, SigninKit.b64(SigninKit.random(32)), clock.now())) },
            // The proof must be the NEW key's, over the upgrade's purpose, the address and the ticket.
            "proof by another key than newAuthPub" to { t, k -> attempt(f, a, t, k, proofKeys = SigninKit.newKeys()) },
            "proof under the login purpose" to { t, k -> attempt(f, a, t, k, proofPurpose = SigninSpec.P_LOGIN) },
            "proof over another subject" to { t, k -> attempt(f, a, t, k, proofSubject = b.email) },
            "proof over the userId as subject" to { t, k -> attempt(f, a, t, k, proofSubject = a.userId) },
            "proof over another nonce than the ticket" to { t, k -> attempt(f, a, t, k, proofNonce = SigninKit.random(32)) },
        )

        var uniform: SigninKit.Answer? = null
        for ((name, make) in cases) {
            val t = ticket(f, a)
            val bad = send(f, make(t, SigninKit.newKeys()))
            assertEquals(401, bad.status, "$name: ${bad.body}")
            assertTrue("\"invalid_credentials\"" in bad.body, "$name: ${bad.body}")
            uniform?.let { SigninKit.assertSameRefusal(it, bad, name) } ?: run { uniform = bad }
            assertEquals(before, SigninKit.snapshot(s, a.userId), "$name: nothing written, the CAS not applied")
            // The ticket is consumed by ANY attempt: a correct commit on it now fails too.
            val late = send(f, attempt(f, a, t))
            assertEquals(401, late.status, "$name: a good commit on a ticket a failed attempt spent: ${late.body}")
            assertEquals(before, SigninKit.snapshot(s, a.userId), "$name: the spent ticket wrote nothing")
        }
        assertEquals(0L, count(s, "SELECT COUNT(*) FROM audit WHERE type='proof_upgrade'"))
    }

    @Test
    fun aValidAuthKeyWithNoStatement_isRefused_andWritesNothing() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val f = Fx(client, s, clock)
        val a = SigninKit.seedLegacy(s, "operator@example.org", role = "operator")
        val before = SigninKit.snapshot(s, a.userId)
        val r = send(f, attempt(f, a, ticket(f, a), withStatement = false))
        assertTrue(r.status == 400 || r.status == 401, "no statement must be refused: ${r.status} ${r.body}")
        assertEquals(before, SigninKit.snapshot(s, a.userId))
    }

    /** A ticket is bound to the account phase 1 passed: another account's statement and proof cannot ride it. */
    @Test
    fun aTicket_cannotBeCommittedForAnotherAccount() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val f = Fx(client, s, clock)
        val a = SigninKit.seedLegacy(s, "operator@example.org", role = "operator")
        val b = SigninKit.seedLegacy(s, "member@example.org")
        val beforeA = SigninKit.snapshot(s, a.userId)
        val beforeB = SigninKit.snapshot(s, b.userId)
        val r = send(f, attempt(f, b, ticket(f, a)))
        assertEquals(401, r.status, r.body)
        assertEquals(beforeA, SigninKit.snapshot(s, a.userId))
        assertEquals(beforeB, SigninKit.snapshot(s, b.userId))
    }

    /** The CAS: of two tickets for one account, the second commit loses once the first swapped the verifier. */
    @Test
    fun aSecondCommit_losesTheCas() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val f = Fx(client, s, clock)
        val a = SigninKit.seedLegacy(s, "operator@example.org", role = "operator")
        val t1 = ticket(f, a)
        val t2 = ticket(f, a)
        val first = attempt(f, a, t1)
        assertEquals(200, send(f, first).status)
        val second = send(f, attempt(f, a, t2))
        assertEquals(401, second.status, second.body)
        assertEquals(SigninSpec.VERIFIER_PREFIX + first.newKeys.pubB64, SigninKit.verifierOf(s, a.userId), "the first swap stands")
    }

    /** An account already in the signing form cannot be upgraded: row 95 answers as for an unknown address. */
    @Test
    fun anAccountInSigningForm_cannotBeUpgraded_andRow95AnswersAsForNobody() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val f = Fx(client, s, clock)
        val a = SigninKit.seedLegacy(s, "operator@example.org", role = "operator")
        SigninKit.toSigning(s, a, SigninKit.newKeys())
        val legacy = SigninKit.seedLegacy(s, "legacy@example.org")
        val disabled = SigninKit.seedLegacy(s, "disabled@example.org")
        s.db.tx { it.exec("UPDATE users SET status='disabled' WHERE userId=?", disabled.userId) }
        val before = SigninKit.snapshot(s, a.userId)
        val nobody = SigninKit.answer(phase1(f, "nobody@example.org", a.authKey))
        assertEquals(401, nobody.status, nobody.body)
        SigninKit.assertSameRefusal(nobody, SigninKit.answer(phase1(f, a.email, a.authKey)), "the old authKey of a signing-form account")
        SigninKit.assertSameRefusal(nobody, SigninKit.answer(phase1(f, legacy.email, SigninKit.b64(SigninKit.random(32)))), "a wrong authKey")
        SigninKit.assertSameRefusal(nobody, SigninKit.answer(phase1(f, disabled.email, disabled.authKey)), "a disabled account")
        // A made-up ticket at row 96, with a well-formed statement and proof: refused, nothing written.
        val fake = SigninKit.b64(SigninKit.random(32))
        val r = send(f, attempt(f, a, fake))
        assertEquals(401, r.status, r.body)
        assertEquals(before, SigninKit.snapshot(s, a.userId))
    }

    /** A legacy kit is accepted only while BOTH the kit row and the account's verifier are legacy. */
    @Test
    fun aLegacyKit_worksOnlyWhileTheKitRowAndTheVerifierAreBothLegacy() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val f = Fx(client, s, clock)
        // Both legacy: the old kit works (a control).
        val both = SigninKit.seedLegacy(s, "both@example.org")
        val rakBoth = SigninKit.legacyKit(s, both.userId)
        val ok = kitVerify(f, legacyKitVerifyBody(both.email, rakBoth))
        assertEquals(200, ok.status.value, "a legacy kit of a legacy account: ${ok.bodyAsText()}")
        // Account in signing form, kit row still legacy: the right recoveryAuthKey is refused.
        val signing = SigninKit.seedLegacy(s, "signing@example.org")
        val rak = SigninKit.legacyKit(s, signing.userId)
        SigninKit.toSigning(s, signing, SigninKit.newKeys())
        val beforeSigning = SigninKit.snapshot(s, signing.userId)
        val refused = kitVerify(f, legacyKitVerifyBody(signing.email, rak))
        val refusedText = refused.bodyAsText()
        assertEquals(401, refused.status.value, "no fall-back to the old sign-in: a legacy kit once the account is in signing form: $refusedText")
        assertTrue("\"invalid_credentials\"" in refusedText, refusedText)
        assertEquals(beforeSigning, SigninKit.snapshot(s, signing.userId))
        // The same refusal as an unknown address's.
        val nobody = kitVerify(f, legacyKitVerifyBody("nobody@example.org", rak))
        assertEquals(refusedText, nobody.bodyAsText(), "one shape for every kit refusal")
        // Kit row in signing form, account legacy: a recoveryAuthKey opens nothing either.
        val mixed = SigninKit.seedLegacy(s, "mixed@example.org")
        SigninKit.signingKit(s, mixed.userId)
        val beforeMixed = SigninKit.snapshot(s, mixed.userId)
        val r = kitVerify(f, legacyKitVerifyBody(mixed.email, SigninKit.b64(SigninKit.random(32))))
        assertEquals(401, r.status.value, r.bodyAsText())
        assertEquals(beforeMixed, SigninKit.snapshot(s, mixed.userId))
    }
}
