package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.account.TwoStepAnswer
import io.silencelen.andvari.core.client.account.TwoStepSetup
import io.silencelen.andvari.core.client.account.WireTwoStep
import io.silencelen.andvari.core.client.onboard.PasswordKeys
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Totp
import io.silencelen.andvari.core.crypto.TotpConfig
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.server.ServerCrypto
import io.silencelen.andvari.server.decodeParams
import io.silencelen.andvari.server.exec
import io.silencelen.andvari.server.queryOne
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * `upgrade-sign-in` on an account with two-step sign-in on (spec 03 §2.2): the first step (row 95) answers
 * `totp_required`, the command asks for the code with the sign-in's prompt and sends it with the first step again, and
 * the commit (row 96) carries no code. A wrong code is said as at a sign-in, and nothing is changed.
 */
class UpgradeSignInCodeAtVerifyTest {
    private val crypto = createCryptoProvider()

    private fun verifier(s: TestServer, email: String): String =
        s.services.db.read { c -> c.queryOne("SELECT verifier FROM users WHERE email=?", email) { it.getString(1) } }!!

    /** The account of [email] back on the old sign-in form, as a pre-signing server wrote it. */
    private fun makeLegacy(s: TestServer, email: String) {
        val (salt, params) = s.services.db.read { c ->
            c.queryOne("SELECT kdfSalt,kdfParams FROM users WHERE email=?", email) { it.getString(1) to it.getString(2) }
        }!!
        val keys = PasswordKeys.derive(crypto, Steps.PASSWORD.toCharArray(), Bytes.fromB64(salt), decodeParams(params), served = false)!!
        val legacy = try { ServerCrypto.hashVerifier(keys.authKeyB64) } finally { keys.wipe() }
        s.services.db.tx { it.exec("UPDATE users SET verifier=? WHERE email=?", legacy, email) }
        assertFalse(verifier(s, email).startsWith("ed25519:"), "the account is on the old form")
    }

    /** A registered account with two-step sign-in on, put back on the old sign-in form: its two-step config. */
    private fun twoStepLegacy(s: TestServer, email: String): TotpConfig {
        val config = runBlocking {
            val d = s.device("two phone")
            Steps.registerThrough(d, s.origin, Steps.enrolLink(s, email), email, trustGate = true)
            val two = WireTwoStep(d.client(s.origin), d.reauth(d.session(s.origin)!!))
            val ready = assertIs<TwoStepSetup.Ready>(two.setup(Steps.PASSWORD.toCharArray()))
            val cfg = Totp.parseUri(ready.secret.otpauthUri)
            assertEquals(TwoStepAnswer.Ok, two.confirm(Totp.code(crypto, cfg, s.now() / 1000)))
            cfg
        }
        makeLegacy(s, email)
        return config
    }

    private fun upgrade(w: CliWorld, home: File, email: String, code: String, dial: String? = null) =
        w.run(
            home, "upgrade-sign-in", "--email", email, "--trust-card", w.card0, dial = dial,
            env = { mapOf("ANDVARI_PASSWORD" to Steps.PASSWORD, "ANDVARI_TOTP" to code)[it] },
        )

    /** The `totp` field of a request body, or null when it has none. */
    private fun totpOf(sent: ByteArray): String? =
        ((Json.parseToJsonElement(String(sent)) as JsonObject)["totp"] as? JsonPrimitive)?.takeIf { it.isString }?.content

    @Test fun theCodeIsAskedOnTotpRequired_andSentWithTheFirstStep_andTheCommitCarriesNone() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "code-at-verify@example.org"
            val config = twoStepLegacy(s, email)
            LyingProxy(s).use { p ->
                // Every request of the two steps, in order: (row, the code it carried, the status that came back).
                val seen = Collections.synchronizedList(ArrayList<Triple<Int, String?, Int>>())
                fun pass(row: Int) = { sent: ByteArray, forward: () -> Pair<Int, ByteArray> ->
                    forward().let { (status, got) -> seen += Triple(row, totpOf(sent), status); status to String(got) }
                }
                p.answer = mapOf(WireRoute.AUTH_UPGRADE_VERIFY to pass(95), WireRoute.AUTH_UPGRADE_COMMIT to pass(96))
                s.advance(61_000)
                val home = w.home(email)
                val code = Totp.code(crypto, config, s.now() / 1000)
                val r = upgrade(w, home, email, code, dial = p.address)
                assertEquals(0, r.code, r.out + r.err)
                assertTrue(r.out.trimEnd().lines().first() == UPGRADE_DONE.replace("{email}", email), r.out)
                assertEquals(
                    listOf(Triple(95, null, 401), Triple(95, code, 200), Triple(96, null, 200)), seen.toList(),
                    "row 95 without a code, then with the code; row 96 once, with none",
                )
                assertTrue(verifier(s, email).startsWith("ed25519:v1:"), "the swap committed")
            }
        }
    }

    @Test fun aWrongCode_isSaidAsAtASignIn_andNothingIsChanged() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "code-at-verify-wrong@example.org"
            val config = twoStepLegacy(s, email)
            s.advance(61_000)
            val home = w.home(email)
            val right = Totp.code(crypto, config, s.now() / 1000)
            val wrong = if (right == "000000") "111111" else "000000"
            val r = upgrade(w, home, email, wrong)
            assertEquals(1, r.code, r.out + r.err)
            for (part in WRONG_CODE_AT_SIGN_IN.split("{0}")) assertTrue(part in r.err, r.err)
            assertFalse((r.out + r.err).contains("Done:"), r.out + r.err)
            assertFalse((r.out + r.err).contains(UPGRADE_NEW_KIT), r.out + r.err)
            assertFalse(verifier(s, email).startsWith("ed25519:"), "nothing was changed")
        }
    }
}
