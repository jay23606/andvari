package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.server.KitUpgradeSteps.assertInvalidTicket
import io.silencelen.andvari.server.KitUpgradeSteps.kitCommit
import io.silencelen.andvari.server.KitUpgradeSteps.kitTicket
import io.silencelen.andvari.server.KitUpgradeSteps.upgrade
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The kit's verify and commit in the old form, and the upgrade (rows 32, 33, 95, 96), for the kit-after-upgrade cases. */
internal object KitUpgradeSteps {
    private val post = HttpMethod.Post

    suspend fun kitVerify(c: HttpClient, s: Services, email: String, rak: String): SigninKit.Answer {
        s.limiter.clear()
        return SigninKit.answer(c.call(post, SigninSpec.RECOVERY_VERIFY, "{\"email\":\"$email\",\"recoveryAuthKey\":\"$rak\"}"))
    }

    suspend fun kitTicket(c: HttpClient, s: Services, email: String, rak: String): String {
        val r = kitVerify(c, s, email, rak)
        assertEquals(200, r.status, "row 32 with the legacy kit of a legacy account: ${r.body}")
        return WireJson.json.parseToJsonElement(r.body).jsonObject["recoveryTicket"]!!.jsonPrimitive.content
    }

    /** Row 33 on [ticket] with a well-formed reset body. */
    suspend fun kitCommit(c: HttpClient, s: Services, ticket: String): SigninKit.Answer {
        val kdf = "{\"v\":1,\"alg\":\"argon2id13\",\"ops\":1,\"memBytes\":8388608}"
        val salt = Bytes.toB64(ByteArray(16) { 5 })
        val body = ProofKit.withPubs("{\"recoveryTicket\":\"$ticket\",\"newAuthKey\":\"${b32()}\",\"newKdfSalt\":\"$salt\",\"newKdfParams\":$kdf,") +
            ProofKit.withPubs("\"newWrappedUvk\":\"AAAA\",\"newMemberRecovery\":{\"recoveryWrappedUvk\":\"AAAA\",\"recoveryAuthKey\":\"${b32()}\"},") +
            "\"device\":{\"platform\":\"linux\",\"name\":\"x\",\"deviceSecret\":\"${b32()}\"}}"
        s.limiter.clear()
        return SigninKit.answer(c.call(post, "/api/v1/recovery/self/commit", body))
    }

    /** Rows 95 and 96 for [a], every part right: the account is in the signing form afterwards. Returns row 96's body. */
    suspend fun upgrade(c: HttpClient, s: Services, a: SigninKit.Acct): String {
        s.limiter.clear()
        val r95 = c.call(post, SigninSpec.UPGRADE_VERIFY, "{\"email\":\"${a.email}\",\"authKey\":\"${a.authKey}\"}")
        val text = r95.bodyAsText()
        assertEquals(200, r95.status.value, "row 95: $text")
        val t = WireJson.json.parseToJsonElement(text).jsonObject["upgradeTicket"]!!.jsonPrimitive.content
        val keys = SigninKit.newKeys()
        val origin = s.config.canonicalOrigin
        val frame = SigninKit.b64(
            SigninKit.frame(
                a.identity.sign.publicKey, a.identity.sign.privateKey, SigninSpec.UPGRADE_CODE,
                SigninKit.upgradeStatement(a.userId, origin, keys.pubB64, t, s.clock.now()),
            ),
        )
        val device = "\"device\":{\"platform\":\"linux\",\"name\":\"cli\",\"deviceSecret\":\"${SigninKit.b64(SigninKit.random(32))}\"}"
        val body = "{\"upgradeTicket\":\"$t\",\"newAuthPub\":\"${keys.pubB64}\",\"statement\":\"$frame\",$device}"
        val proof = SigninKit.proofOver(keys, SigninSpec.P_UPGRADE, origin, a.email, SigninKit.unb64(t), body)
        s.limiter.clear()
        val r96 = SigninKit.answer(SigninKit.send(c, post, SigninSpec.UPGRADE_COMMIT, body, proof))
        assertEquals(200, r96.status, "row 96: ${r96.body}")
        a.keys = keys
        return r96.body
    }

    fun assertInvalidTicket(r: SigninKit.Answer, what: String) {
        assertEquals(401, r.status, "$what: ${r.body}")
        assertTrue("\"invalid_ticket\"" in r.body, "$what: ${r.body}")
    }
}

/**
 * A kit ticket is spent only while the account's sign-in is the one it was taken under (spec 03 §12, §2.2): a ticket
 * taken before the upgrade cannot be spent after it, and a ticket dies with any change of the sign-in verifier.
 */
class KitTicketAfterUpgradeTest {
    @Test
    fun aKitTicketTakenBeforeTheUpgrade_isRefusedAfterIt_andWritesNothing() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "kit-before-upgrade@example.org")
        val rak = SigninKit.legacyKit(s, a.userId)
        val ticket = kitTicket(c, s, a.email, rak)
        upgrade(c, s, a)
        val before = SigninKit.snapshot(s, a.userId)
        assertInvalidTicket(kitCommit(c, s, ticket), "row 33 on a kit ticket from before the upgrade")
        assertEquals(before, SigninKit.snapshot(s, a.userId), "the refused commit wrote nothing")
    }

    @Test
    fun aKitTicket_isSpentOnlyWhileTheSignInVerifierIsTheOneItWasTakenUnder() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "kit-verifier-moved@example.org")
        val rak = SigninKit.legacyKit(s, a.userId)
        val ticket = kitTicket(c, s, a.email, rak)
        // The sign-in verifier changes between the two phases, as any credential change makes it.
        SigninKit.setVerifier(s, a.userId, ServerCrypto.hashVerifier(b32()))
        val before = SigninKit.snapshot(s, a.userId)
        assertInvalidTicket(kitCommit(c, s, ticket), "row 33 after the sign-in verifier changed")
        assertEquals(before, SigninKit.snapshot(s, a.userId), "the refused commit wrote nothing")
    }
}
