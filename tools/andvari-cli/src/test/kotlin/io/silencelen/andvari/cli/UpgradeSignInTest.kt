package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.account.TwoStepAnswer
import io.silencelen.andvari.core.client.account.TwoStepSetup
import io.silencelen.andvari.core.client.account.WireTwoStep
import io.silencelen.andvari.core.client.onboard.PasswordKeys
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Totp
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.server.ServerCrypto
import io.silencelen.andvari.server.decodeParams
import io.silencelen.andvari.server.exec
import io.silencelen.andvari.server.queryOne
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * `upgrade-sign-in` against the real server (spec 03 §2.2): an account put back on the old sign-in form moves to the
 * signing form once, this device signed in; the old key is refused after; an account that asks new devices to be linked
 * gets the form without a session; and a refused commit changes nothing and says no new-kit line.
 */
class UpgradeSignInTest {
    private val crypto = createCryptoProvider()

    private fun verifier(s: TestServer, email: String): String =
        s.services.db.read { c -> c.queryOne("SELECT verifier FROM users WHERE email=?", email) { it.getString(1) } }!!

    /** The account of [email] back on the old sign-in form: its verifier is the old key's hash, as a pre-signing server wrote it. */
    private fun makeLegacy(s: TestServer, email: String) {
        val (salt, params) = s.services.db.read { c ->
            c.queryOne("SELECT kdfSalt,kdfParams FROM users WHERE email=?", email) { it.getString(1) to it.getString(2) }
        }!!
        val keys = PasswordKeys.derive(crypto, Steps.PASSWORD.toCharArray(), Bytes.fromB64(salt), decodeParams(params), served = false)!!
        val legacy = try { ServerCrypto.hashVerifier(keys.authKeyB64) } finally { keys.wipe() }
        s.services.db.tx { it.exec("UPDATE users SET verifier=? WHERE email=?", legacy, email) }
        assertFalse(verifier(s, email).startsWith("ed25519:"), "the account is on the old form")
    }

    private fun userIdOf(s: TestServer, email: String): String =
        s.services.db.read { c -> c.queryOne("SELECT userId FROM users WHERE email=?", email) { it.getString(1) } }!!

    /** The account's kit row in the old form, as a pre-signing server stored it: the one kit the commit retires. */
    private fun oldFormKit(s: TestServer, email: String) {
        val userId = userIdOf(s, email)
        val oldKitHash = ServerCrypto.hashVerifier(ServerCrypto.newToken())
        s.services.db.tx { c ->
            c.exec("DELETE FROM member_recovery WHERE userId=?", userId)
            c.exec(
                "INSERT INTO member_recovery(userId,recoveryWrappedUvk,recoveryVerifier,pieceId,setupDeviceId,updatedAt) VALUES(?,?,?,?,?,?)",
                userId, "AAAAAAAAAAAAAAAA", oldKitHash, ServerCrypto.newToken(), null, s.now(),
            )
        }
    }

    private fun noKit(s: TestServer, email: String) {
        val userId = userIdOf(s, email)
        s.services.db.tx { c -> c.exec("DELETE FROM member_recovery WHERE userId=?", userId) }
    }

    private fun upgrade(
        w: CliWorld, home: File, email: String, env: (String) -> String? = { if (it == "ANDVARI_PASSWORD") Steps.PASSWORD else null },
        dial: String? = null, stdin: () -> String? = { null },
    ) = w.run(home, "upgrade-sign-in", "--email", email, "--trust-card", w.card0, env = env, dial = dial, stdin = stdin)

    /** The line said when the commit was sent and no clear answer came back (none, or a server error); `{email}` is the account. */
    private val unclear = "The server didn't give a clear answer, so andvari can't tell whether {email} was moved to the new sign-in. Sign in with `andvari-cli sign-in`: if that works, the move went through, and if you had an older recovery kit, it no longer works, so make a new one. If signing in doesn't work, run this command again; that's safe either way."

    /** Every string in [json], objects and arrays walked; nothing when it is no JSON. */
    private fun stringsOf(json: String): List<String> {
        fun walk(e: JsonElement): List<String> = when (e) {
            is JsonObject -> e.values.flatMap { walk(it) }
            is JsonArray -> e.flatMap { walk(it) }
            is JsonPrimitive -> if (e.isString) listOf(e.content) else emptyList()
        }
        return runCatching { walk(Json.parseToJsonElement(json)) }.getOrDefault(emptyList())
    }

    /** How the proxy handles the commit: passed on, passed on with its answer lost on the way back, or a server error with nothing passed on. */
    private enum class Commit { PASS, ANSWER_LOST, SERVER_ERROR }

    /** Sets [p] to pass the upgrade's two steps on, keeping every string they carried both ways in [wire]; the commit as [commit] says. */
    private fun watch(p: LyingProxy, wire: MutableList<String>, commit: Commit) {
        fun keep(sent: ByteArray, got: ByteArray) {
            wire += stringsOf(String(sent))
            wire += stringsOf(String(got))
        }
        p.answer = mapOf(
            WireRoute.AUTH_UPGRADE_VERIFY to { sent, forward -> forward().let { (status, got) -> keep(sent, got); status to String(got) } },
            WireRoute.AUTH_UPGRADE_COMMIT to { sent, forward ->
                when (commit) {
                    Commit.PASS -> forward().let { (status, got) -> keep(sent, got); status to String(got) }
                    Commit.ANSWER_LOST -> forward().let { (_, got) -> keep(sent, got); throw IOException("the answer is lost on its way back") }
                    Commit.SERVER_ERROR -> { keep(sent, ByteArray(0)); 502 to "" }
                }
            },
        )
    }

    /**
     * Nothing secret the run held is in what it printed: not the master password, and no value of 16 or more characters
     * that the upgrade's two steps carried (the old sign-in key, the ticket, the signed statement, the device secret, the
     * session's tokens) nor any part of a proof header it sent. A value with a space in it is words (a refusal's message,
     * a device name), never a key or a token.
     */
    private fun assertNoSecretShown(r: CliRun, wire: List<String>, proofs: List<String>, email: String) {
        val shown = r.out + r.err
        assertFalse(Steps.PASSWORD in shown, "the master password is shown: $shown")
        val carried = (wire + proofs + proofs.flatMap { it.split('.') }).filter { it.length >= 16 && ' ' !in it && it != email }.toSet()
        assertTrue(carried.isNotEmpty(), "the proxy saw the upgrade")
        for (v in carried) assertFalse(v in shown, "a value the upgrade carried is shown: $shown")
    }

    @Test fun aCommitWithNoClearAnswer_saysTheUnclearLine_whenTheAnswerIsLost_andOnAServerError() {
        TestServer().use { s ->
            val w = CliWorld(s)
            LyingProxy(s).use { p ->
                // The commit reaches the server and goes through; its answer is lost on the way back.
                val lost = "lost@example.org"
                val lostHome = w.account(lost)
                makeLegacy(s, lost)
                oldFormKit(s, lost)
                val lostWire = Collections.synchronizedList(ArrayList<String>())
                watch(p, lostWire, Commit.ANSWER_LOST)
                s.advance(61_000)
                val r = upgrade(w, lostHome, lost, dial = p.address)
                assertEquals(1, r.code, r.out + r.err)
                assertTrue(r.err.contains(unclear.replace("{email}", lost)), r.err)
                assertFalse((r.out + r.err).contains("Done:"), r.out + r.err)
                assertFalse((r.out + r.err).contains(UPGRADE_NEW_KIT), r.out + r.err)
                assertTrue(verifier(s, lost).startsWith("ed25519:v1:"), "the commit went through behind the lost answer")
                assertNoSecretShown(r, lostWire, p.proofs.toList(), lost)

                // A server error answers the commit, which never reached the server.
                val five = "five@example.org"
                val fiveHome = w.account(five)
                makeLegacy(s, five)
                oldFormKit(s, five)
                val fiveWire = Collections.synchronizedList(ArrayList<String>())
                watch(p, fiveWire, Commit.SERVER_ERROR)
                p.proofs.clear()
                s.advance(61_000)
                val e = upgrade(w, fiveHome, five, dial = p.address)
                assertEquals(1, e.code, e.out + e.err)
                assertTrue(e.err.contains(unclear.replace("{email}", five)), e.err)
                assertFalse((e.out + e.err).contains("Done:"), e.out + e.err)
                assertFalse((e.out + e.err).contains(UPGRADE_NEW_KIT), e.out + e.err)
                assertFalse(verifier(s, five).startsWith("ed25519:"), "nothing reached the server")
                assertNoSecretShown(e, fiveWire, p.proofs.toList(), five)

                // Running the command again is safe: straight to the server, it moves the account.
                s.advance(61_000)
                val again = upgrade(w, fiveHome, five)
                assertEquals(0, again.code, again.out + again.err)
                assertEquals(listOf(UPGRADE_DONE.replace("{email}", five), "", UPGRADE_NEW_KIT), again.out.trimEnd().lines(), again.out)
            }
        }
    }

    @Test fun theBeforeLineComesBeforeThePasswordPrompt_andNoSecretIsShown_onTheOtherUpgradePaths() {
        TestServer().use { s ->
            val w = CliWorld(s)
            LyingProxy(s).use { p ->
                val password = { CliRun.lines(Steps.PASSWORD) }
                // Signed in, with the new-kit line.
                val email = "shown@example.org"
                val me = w.account(email)
                makeLegacy(s, email)
                oldFormKit(s, email)
                val wire = Collections.synchronizedList(ArrayList<String>())
                watch(p, wire, Commit.PASS)
                s.advance(61_000)
                val r = upgrade(w, me, email, env = { null }, dial = p.address, stdin = password())
                assertEquals(0, r.code, r.out + r.err)
                val before = r.err.indexOf(UPGRADE_BEFORE.replace("{email}", email))
                val asked = r.err.indexOf("Master password for")
                assertTrue(asked >= 0, "the password is asked: ${r.err}")
                assertTrue(before in 0 until asked, "the before-line comes before the password prompt: ${r.err}")
                assertEquals(listOf(UPGRADE_DONE.replace("{email}", email), "", UPGRADE_NEW_KIT), r.out.trimEnd().lines(), r.out)
                assertNoSecretShown(r, wire, p.proofs.toList(), email)

                // A second run is refused at the first step.
                s.advance(61_000)
                val again = upgrade(w, me, email, env = { null }, dial = p.address, stdin = password())
                assertEquals(1, again.code, again.out + again.err)
                assertTrue(again.err.contains(UPGRADE_REFUSED_VERIFY), again.err)
                assertNoSecretShown(again, wire, p.proofs.toList(), email)

                // New devices must be linked: the commit makes no session.
                val linked = "shown-link@example.org"
                val linkedHome = w.account(linked)
                w.run(linkedHome, "account", "require-link", "on").ok()
                makeLegacy(s, linked)
                oldFormKit(s, linked)
                val linkedWire = Collections.synchronizedList(ArrayList<String>())
                watch(p, linkedWire, Commit.PASS)
                s.advance(61_000)
                val out = upgrade(w, w.home("shown-link-other@example.org"), linked, env = { null }, dial = p.address, stdin = password())
                assertEquals(0, out.code, out.out + out.err)
                assertEquals(listOf(UPGRADE_DONE_ALL_OUT.replace("{email}", linked), "", UPGRADE_NEW_KIT_ALL_OUT), out.out.trimEnd().lines(), out.out)
                assertNoSecretShown(out, linkedWire, p.proofs.toList(), linked)
            }
        }
    }

    @Test fun aLegacyAccountMovesOnce_signedIn_andTheOldKeyIsRefusedAfter() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "leg@example.org"
            val me = w.account(email)
            makeLegacy(s, email)
            oldFormKit(s, email)
            s.advance(61_000)
            val r = upgrade(w, me, email)
            assertEquals(0, r.code, r.out + r.err)
            assertTrue(r.err.contains("This moves {email} to the new sign-in, and your other devices will be signed out. If this account has an older recovery kit, it stops working, and andvari tells you straight after so you can make a new one.".replace("{email}", email)), r.err)
            assertEquals(listOf(UPGRADE_DONE.replace("{email}", email), "", UPGRADE_NEW_KIT), r.out.trimEnd().lines(), r.out)
            assertTrue(verifier(s, email).startsWith("ed25519:v1:"), "the account is in the signing form")
            // Signed in: the kit the new-kit line names is made from this device.
            s.advance(61_000)
            assertTrue(w.run(me, "account", "kit", "--kit-out", File(w.tmp, "leg-kit-2.txt").path).ok().contains("the old kit no longer works"))
            // A second run sends the old key again: refused, nothing to do, and no new-kit line.
            s.advance(61_000)
            val again = upgrade(w, me, email)
            assertEquals(1, again.code, again.out + again.err)
            assertTrue(again.err.contains(UPGRADE_REFUSED_VERIFY), again.err)
            assertFalse((again.out + again.err).contains(UPGRADE_NEW_KIT), again.out)
            assertTrue(verifier(s, email).startsWith("ed25519:v1:"))
        }
    }

    @Test fun anAccountWithNoOldFormKit_movesWithTheDoneLineAlone_andNoNewKitLine() {
        TestServer().use { s ->
            val w = CliWorld(s)
            for ((email, dropKit) in listOf("asmade@example.org" to false, "nokit@example.org" to true)) {
                val me = w.account(email)
                makeLegacy(s, email)
                if (dropKit) noKit(s, email)
                s.advance(61_000)
                val r = upgrade(w, me, email)
                assertEquals(0, r.code, r.out + r.err)
                assertEquals(listOf(UPGRADE_DONE.replace("{email}", email)), r.out.trimEnd().lines(), r.out)
                assertFalse((r.out + r.err).contains(UPGRADE_NEW_KIT), r.out + r.err)
                assertTrue(verifier(s, email).startsWith("ed25519:v1:"), "the swap committed")
            }
        }
    }

    @Test fun aLinkedAccountWithNoOldFormKit_saysTheAllOutDoneLineAlone() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "linknokit@example.org"
            val me = w.account(email)
            w.run(me, "account", "require-link", "on").ok()
            makeLegacy(s, email)
            noKit(s, email)
            s.advance(61_000)
            val r = upgrade(w, w.home("linknokit-other@example.org"), email)
            assertEquals(0, r.code, r.out + r.err)
            assertEquals(listOf(UPGRADE_DONE_ALL_OUT.replace("{email}", email)), r.out.trimEnd().lines(), r.out)
            assertFalse((r.out + r.err).contains(UPGRADE_NEW_KIT_ALL_OUT), r.out + r.err)
        }
    }

    @Test fun anAccountThatAsksNewDevicesToBeLinked_movesWithNoSession_andSaysTheAllOutLines() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "link@example.org"
            val me = w.account(email)
            w.run(me, "account", "require-link", "on").ok()
            makeLegacy(s, email)
            oldFormKit(s, email)
            s.advance(61_000)
            val r = upgrade(w, w.home("link-other@example.org"), email)
            assertEquals(0, r.code, r.out + r.err)
            assertEquals(listOf(UPGRADE_DONE_ALL_OUT.replace("{email}", email), "", UPGRADE_NEW_KIT_ALL_OUT), r.out.trimEnd().lines(), r.out)
            assertFalse(r.out.contains(UPGRADE_NEW_KIT), r.out)
            assertTrue(verifier(s, email).startsWith("ed25519:v1:"), "the swap committed")
        }
    }

    @Test fun aRefusedCommitChangesNothing_andSaysNoNewKitLine_thenTheRightCodeMovesIt() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "two@example.org"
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
            oldFormKit(s, email)
            s.advance(61_000)
            val home = w.home(email)
            val right = Totp.code(crypto, config, s.now() / 1000)
            val wrong = if (right == "000000") "111111" else "000000"
            val refused = upgrade(w, home, email, env = { mapOf("ANDVARI_PASSWORD" to Steps.PASSWORD, "ANDVARI_TOTP" to wrong)[it] })
            assertEquals(1, refused.code, refused.out + refused.err)
            assertTrue(refused.err.contains(fill(WRONG_CODE_AT_SIGN_IN, s.origin)), refused.err)
            assertFalse((refused.out + refused.err).contains(UPGRADE_NEW_KIT), refused.out + refused.err)
            assertFalse((refused.out + refused.err).contains("Done:"), refused.out + refused.err)
            assertFalse(verifier(s, email).startsWith("ed25519:"), "nothing was changed")
            s.advance(61_000)
            val code = Totp.code(crypto, config, s.now() / 1000)
            val moved = upgrade(w, home, email, env = { mapOf("ANDVARI_PASSWORD" to Steps.PASSWORD, "ANDVARI_TOTP" to code)[it] })
            assertEquals(0, moved.code, moved.out + moved.err)
            assertEquals(listOf(UPGRADE_DONE.replace("{email}", email), "", UPGRADE_NEW_KIT), moved.out.trimEnd().lines(), moved.out)
            assertTrue(verifier(s, email).startsWith("ed25519:v1:"))
        }
    }
}
