package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.onboard.PasswordKeys
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.server.ServerCrypto
import io.silencelen.andvari.server.count
import io.silencelen.andvari.server.decodeParams
import io.silencelen.andvari.server.exec
import io.silencelen.andvari.server.queryOne
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `upgrade-sign-in` from the home that made the account, on an account that asks new devices to be linked: the server
 * knows this device, so the move keeps it signed in on its own row. The command says the lines of a move with a session,
 * not the lines of a move that signed every device out; a following command opens the kept session and needs no new
 * sign-in; and the account's device list shows this device's row by the same id, and no second row.
 */
class UpgradeFromKnownHomeTest {
    private val crypto = createCryptoProvider()

    private fun userIdOf(s: TestServer, email: String): String =
        s.services.db.read { c -> c.queryOne("SELECT userId FROM users WHERE email=?", email) { it.getString(1) } }!!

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

    /** The account's device list as `account devices --json` prints it on [home]. */
    private fun devices(w: CliWorld, home: File): List<JsonObject> =
        Json.parseToJsonElement(w.run(home, "account", "devices", "--json").ok()).jsonArray.map { it.jsonObject }

    /** How many sign-ins of the account the server has recorded. */
    private fun signIns(s: TestServer, userId: String): Long =
        s.services.db.read { c -> c.count("SELECT COUNT(*) FROM audit WHERE type='login' AND userId=?", userId) }

    @Test fun fromTheHomeThatMadeTheAccount_withTheLinkRuleOn_theMoveKeepsThisDeviceSignedInOnItsOwnRow() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val email = "known-link@example.org"
            val me = w.account(email)
            w.run(me, "account", "require-link", "on").ok()
            val mine = devices(w, me)
            assertEquals(1, mine.size, "the account has this one device: $mine")
            val id = mine.single().getValue("deviceId").jsonPrimitive.content
            makeLegacy(s, email)
            oldFormKit(s, email)
            s.advance(61_000)

            val r = w.run(me, "upgrade-sign-in", "--email", email, "--trust-card", w.card0)
            assertEquals(0, r.code, r.out + r.err)
            assertEquals(listOf(UPGRADE_DONE.replace("{email}", email), "", UPGRADE_NEW_KIT), r.out.trimEnd().lines(), "the lines of a move with a session: ${r.out}")
            assertFalse(UPGRADE_DONE_ALL_OUT.replace("{email}", email) in r.out || UPGRADE_NEW_KIT_ALL_OUT in r.out, "not the all-out lines: ${r.out}")
            assertTrue(verifier(s, email).startsWith("ed25519:v1:"), "the swap committed")

            // A following command opens the kept session: no new sign-in reaches the server.
            val userId = userIdOf(s, email)
            val before = signIns(s, userId)
            s.advance(61_000)
            val after = devices(w, me)
            assertEquals(before, signIns(s, userId), "the following command needed no new sign-in")
            assertEquals(listOf(id), after.map { it.getValue("deviceId").jsonPrimitive.content }, "the same device id and no second row: $after")
            assertTrue(after.single().getValue("current").jsonPrimitive.boolean, "the listed row is the one this home's session is on: $after")
        }
    }
}
