package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.DeviceHow
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The upgrade's commit (spec 03 §2.2) hands out a session, so it keeps the rules every sign-in keeps: an account that
 * asks new devices to be linked gets the link-required answer and no session, and a wrong two-step code counts on the
 * same back-off as a wrong code at sign-in. Rows 14 and 16 tell a missing proof (`reauth_required`, the clients then ask
 * for the master password) from a wrong one (`reauth_failed`).
 */
class UpgradeCommitRulesTest {
    private val post = HttpMethod.Post
    private val twoStepKey = "JBSWY3DPEHPK3PXP"

    /** Row 95 with the right authKey, without clearing the address's back-off: the ticket. */
    private suspend fun ticket(c: HttpClient, s: Services, a: SigninKit.Acct): HttpResponse {
        s.limiter.clear()
        return c.call(post, SigninSpec.UPGRADE_VERIFY, "{\"email\":\"${a.email}\",\"authKey\":\"${a.authKey}\"}")
    }

    private suspend fun ticketOf(c: HttpClient, s: Services, a: SigninKit.Acct): String {
        val r = ticket(c, s, a)
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 95 with the right authKey: $text")
        return WireJson.json.parseToJsonElement(text).jsonObject["upgradeTicket"]!!.jsonPrimitive.content
    }

    /** Row 96 for [a] on [t] with the new sign-in key [keys], every part right; [totp] is sent when given. */
    private suspend fun commit(
        c: HttpClient, s: Services, a: SigninKit.Acct, t: String, totp: String? = null, keys: SigninKit.Keys = SigninKit.newKeys(),
    ): SigninKit.Answer {
        val origin = s.config.canonicalOrigin
        val frame = SigninKit.b64(
            SigninKit.frame(
                a.identity.sign.publicKey, a.identity.sign.privateKey, SigninSpec.UPGRADE_CODE,
                SigninKit.upgradeStatement(a.userId, origin, keys.pubB64, t, s.clock.now()),
            ),
        )
        val device = "\"device\":{\"platform\":\"linux\",\"name\":\"cli\",\"deviceSecret\":\"${SigninKit.b64(SigninKit.random(32))}\"}"
        val code = totp?.let { ",\"totp\":\"$it\"" } ?: ""
        val body = "{\"upgradeTicket\":\"$t\",\"newAuthPub\":\"${keys.pubB64}\",\"statement\":\"$frame\",$device$code}"
        val proof = SigninKit.proofOver(keys, SigninSpec.P_UPGRADE, origin, a.email, SigninKit.unb64(t), body)
        s.limiter.clear()
        return SigninKit.answer(SigninKit.send(c, post, SigninSpec.UPGRADE_COMMIT, body, proof))
    }

    /** A six-digit code that is none of the codes the window around [now] accepts. */
    private fun wrongCode(now: Long): String {
        val right = (-1..1).map { Flow.totp(twoStepKey, now + it * 30_000L) }.toSet()
        return (0..9).map { d -> "$d$d$d$d$d$d" }.first { it !in right }
    }

    @Test
    fun aLinkRequiringAccount_getsTheLinkRequiredAnswer_andNoSession() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "operator@example.org", role = "operator")
        val (_, oldToken) = SigninKit.mintSession(s, a.userId)
        s.db.tx { it.exec("UPDATE users SET requireLink=1 WHERE userId=?", a.userId) }
        val before = SigninKit.snapshot(s, a.userId)

        val r = commit(c, s, a, ticketOf(c, s, a))
        assertEquals(403, r.status, r.body)
        assertTrue("\"link_required\"" in r.body, r.body)
        assertFalse("accessToken" in r.body || "refreshToken" in r.body, "no session is handed out: ${r.body}")
        val after = SigninKit.snapshot(s, a.userId)
        assertEquals(before.devices, after.devices, "no device is made")
        assertEquals(before.sessions, after.sessions, "no session is made")
        assertEquals(0L, after.liveSessions, "the swap ends every session of the account")
        assertTrue(after.verifier.startsWith(SigninSpec.VERIFIER_PREFIX), "the key swap itself commits")
        SigninKit.fresh(s)
        assertEquals(401, c.call(HttpMethod.Get, "/api/v1/account/keys", token = oldToken).status.value, "the earlier session ended")
    }

    /** Every device row of [userId]: (deviceId, stored secret hash, revokedAt), in deviceId order. */
    private fun deviceRows(s: Services, userId: String): List<Triple<String, String?, Long?>> = s.db.read { c ->
        c.queryAll("SELECT deviceId,deviceSecretHash,revokedAt FROM devices WHERE userId=? ORDER BY deviceId", userId) {
            Triple(it.getString(1), it.getString(2), it.getLong(3).takeUnless { _ -> it.wasNull() })
        }
    }

    /**
     * With new devices to be linked, the upgrade ends every session and makes none, yet the person is never left with no
     * way in: it ends sessions only, so a device the account already knew (its row and stored secret kept) signs in with
     * the new sign-in key and gets a session, while a device it never knew is still refused.
     */
    @Test
    fun aLinkRequiringAccount_isNeverLeftWithNoWayIn_aKnownDeviceSignsInAfterTheUpgrade() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "member@example.org")
        val deviceSecret = SigninKit.b64(SigninKit.random(32))
        val (known, oldToken) = s.db.tx { tx ->
            val dev = s.sessions.createDevice(tx, a.userId, "linux", "laptop", DeviceHow.PASSWORD, deviceSecretHash(deviceSecret), "1.0.0")
            dev to s.sessions.issue(tx, a.userId, dev, "linux", passwordLogin = true).accessToken
        }
        SigninKit.mintSession(s, a.userId)
        s.db.tx { it.exec("UPDATE users SET requireLink=1 WHERE userId=?", a.userId) }
        val rowsBefore = deviceRows(s, a.userId)
        assertEquals(2, rowsBefore.size)
        assertTrue(rowsBefore.all { it.third == null }, "no device row is revoked before the upgrade")

        val keys = SigninKit.newKeys()
        val r = commit(c, s, a, ticketOf(c, s, a), keys = keys)
        assertEquals(403, r.status, r.body)
        assertTrue("\"link_required\"" in r.body, r.body)
        assertFalse("accessToken" in r.body || "refreshToken" in r.body, "no session is handed out: ${r.body}")
        assertEquals(0L, SigninKit.snapshot(s, a.userId).liveSessions, "the upgrade ends every session")
        assertEquals(rowsBefore, deviceRows(s, a.userId), "no stored device secret is cleared and no device row is revoked")
        SigninKit.fresh(s)
        assertEquals(401, c.call(HttpMethod.Get, "/api/v1/account/keys", token = oldToken).status.value, "the earlier session ended")

        // A device the account never knew is still refused: the account's rule holds after the upgrade.
        val stranger = SigninKit.login(c, s, a.email, keys, SigninKit.issue(c, s, a.email).nonce)
        assertEquals(403, stranger.status.value)
        assertTrue("\"link_required\"" in stranger.bodyAsText())

        // The known device signs in with the new sign-in key and gets a session on its own row.
        val body = SigninKit.loginBody(a.email, deviceSecret, known)
        val back = SigninKit.login(c, s, a.email, keys, SigninKit.issue(c, s, a.email).nonce, body)
        val text = back.bodyAsText()
        assertEquals(200, back.status.value, text)
        assertTrue("accessToken" in text && "refreshToken" in text, "a session is handed out: $text")
        assertEquals(1L, SigninKit.snapshot(s, a.userId).liveSessions, "one live session, on the known device")
        assertEquals(rowsBefore.map { it.first }, deviceRows(s, a.userId).map { it.first }, "no device row is made")
    }

    /**
     * The upgrade's mail says what happened to the devices: where the commit made a device and its session, the other
     * devices were signed out and the mail names the device; where new devices are to be linked and the commit made
     * neither, every device was signed out, the mail names no device and tells the person to sign in again on one of
     * their devices first. Its subject and what to do if it was not them are the same in both. Both accounts here hold an
     * old-form kit, which the commit retires, so both say the old kit no longer works.
     */
    @Test
    fun theUpgradeMail_saysEveryDeviceWasSignedOut_onlyWhenTheCommitMadeNoDevice() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val linked = SigninKit.seedLegacy(s, "linked@example.org")
        s.db.tx { it.exec("UPDATE users SET requireLink=1 WHERE userId=?", linked.userId) }
        val plain = SigninKit.seedLegacy(s, "plain@example.org")
        SigninKit.legacyKit(s, linked.userId)
        SigninKit.legacyKit(s, plain.userId)

        assertEquals(403, commit(c, s, linked, ticketOf(c, s, linked)).status)
        assertEquals(200, commit(c, s, plain, ticketOf(c, s, plain)).status)

        val mails = Flow.sink(s).filter { it.first == SIGN_IN_UPGRADED }.associate { it.second to it.third }
        val allOut = mails.getValue(linked.email).lines()
        val others = mails.getValue(plain.email).lines()
        fun messageOf(lines: List<String>) = lines.single { it.startsWith("The sign-in of your account on ") }
        val shared = " was moved to the new form with andvari-cli's upgrade-sign-in command. "
        assertTrue(
            messageOf(allOut).endsWith(
                shared + "Every device was signed out, and your old recovery kit no longer works: sign in again on one of your devices, then make a new one.",
            ),
            messageOf(allOut),
        )
        assertTrue(
            messageOf(others).endsWith(shared + "Your other devices were signed out, and your old recovery kit no longer works: make a new one now."),
            messageOf(others),
        )
        assertFalse(allOut.any { it.startsWith("Device:") }, "no device was made, so none is named: $allOut")
        assertTrue(others.any { it.startsWith("Device:") }, "the device the commit made is named: $others")
        val todo = "If this wasn't you, someone may have your master password or your recovery kit. Sign in on a device you trust, change your master password, then make a new recovery kit."
        for (lines in listOf(allOut, others)) {
            assertTrue("Your andvari sign-in was upgraded" in lines, "the same subject: $lines")
            assertTrue(todo in lines, "the same next step: $lines")
        }
    }

    /**
     * Where the commit retired no old-form kit (the account had no kit, or a kit already in the signing form), the mail
     * says nothing of a kit, in both of its forms; its subject, its device fact and what to do if it was not them stay.
     */
    @Test
    fun theUpgradeMail_leavesTheKitOut_whenTheCommitRetiredNoOldKit() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val linked = SigninKit.seedLegacy(s, "linked-nokit@example.org")
        s.db.tx { it.exec("UPDATE users SET requireLink=1 WHERE userId=?", linked.userId) }
        val plain = SigninKit.seedLegacy(s, "plain-nokit@example.org")
        val newKit = SigninKit.seedLegacy(s, "plain-newkit@example.org")
        SigninKit.signingKit(s, newKit.userId)

        assertEquals(403, commit(c, s, linked, ticketOf(c, s, linked)).status)
        assertEquals(200, commit(c, s, plain, ticketOf(c, s, plain)).status)
        assertEquals(200, commit(c, s, newKit, ticketOf(c, s, newKit)).status)

        val mails = Flow.sink(s).filter { it.first == SIGN_IN_UPGRADED }.associate { it.second to it.third }
        assertEquals(setOf(linked.email, plain.email, newKit.email), mails.keys, "one mail each")
        fun messageOf(lines: List<String>) = lines.single { it.startsWith("The sign-in of your account on ") }
        val allOut = mails.getValue(linked.email).lines()
        assertTrue(
            messageOf(allOut).endsWith(
                " was moved to the new form with andvari-cli's upgrade-sign-in command. Every device was signed out: sign in again on one of your devices.",
            ),
            messageOf(allOut),
        )
        assertFalse(allOut.any { it.startsWith("Device:") }, "no device was made, so none is named: $allOut")
        val todo = "If this wasn't you, someone may have your master password or your recovery kit. Sign in on a device you trust, change your master password, then make a new recovery kit."
        for (email in listOf(plain.email, newKit.email)) {
            val others = mails.getValue(email).lines()
            assertTrue(
                messageOf(others).endsWith(" was moved to the new form with andvari-cli's upgrade-sign-in command. Your other devices were signed out."),
                messageOf(others),
            )
            assertTrue(others.any { it.startsWith("Device:") }, "the device the commit made is named: $others")
        }
        for (lines in mails.values.map { it.lines() }) {
            assertFalse(lines.any { "no longer works" in it || "make a new one" in it }, "no kit clause: $lines")
            assertTrue("Your andvari sign-in was upgraded" in lines, "the same subject: $lines")
            assertTrue(todo in lines, "the same next step: $lines")
        }
    }

    @Test
    fun wrongTwoStepCodesAtTheCommit_countOnTheSignInBackoff_asAtSignIn() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "operator@example.org", role = "operator")
        s.db.tx { it.exec("UPDATE users SET totpSecret=? WHERE userId=?", twoStepKey, a.userId) }
        SigninKit.fresh(s, a.email)

        // Five tries, each with the right password and a wrong code: as five wrong codes at sign-in, they lock the address.
        for (i in 1..5) {
            s.limiter.clear()
            val r = SigninKit.answer(
                c.call(post, SigninSpec.UPGRADE_VERIFY, "{\"email\":\"${a.email}\",\"authKey\":\"${a.authKey}\",\"totp\":\"${wrongCode(clock.now())}\"}"),
            )
            assertEquals(401, r.status, "try $i: ${r.body}")
            assertTrue("\"invalid_credentials\"" in r.body, "try $i: ${r.body}")
            assertFalse("\"upgradeTicket\"" in r.body, "try $i: no ticket: ${r.body}")
        }
        assertTrue(s.loginBackoff.blocked(a.email), "five wrong codes lock the address as at sign-in")
        val locked = ticket(c, s, a)
        assertEquals(429, locked.status.value, "row 95 while the address is locked: ${locked.bodyAsText()}")
        assertEquals("60", locked.headers["Retry-After"], "the sign-in's fixed wait")
    }

    @Test
    fun rows14And16_aMissingProofIsReauthRequired_aWrongOneReauthFailed() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "member@example.org")
        val (dev, token) = SigninKit.mintSession(s, a.userId)
        s.db.tx { it.exec("UPDATE users SET totpSecret=? WHERE userId=?", twoStepKey, a.userId) }
        val routes = listOf("/api/v1/account/totp/setup" to "{}", "/api/v1/account/totp/disable" to "{\"code\":\"000000\"}")
        for ((path, body) in routes) {
            SigninKit.fresh(s, deviceId = dev)
            val missing = SigninKit.answer(SigninKit.send(c, post, path, body, null, token))
            assertEquals(403, missing.status, "$path without a proof: ${missing.body}")
            assertTrue("\"reauth_required\"" in missing.body, "$path without a proof: ${missing.body}")

            SigninKit.fresh(s, deviceId = dev)
            val n = c.call(post, SigninSpec.CHALLENGE, "{\"purpose\":\"${SigninSpec.reauthPurpose("POST", path)}\"}", token).bodyAsText()
            val nonce = SigninKit.unb64(WireJson.json.parseToJsonElement(n).jsonObject["nonce"]!!.jsonPrimitive.content)
            val forged = SigninKit.proofOver(SigninKit.newKeys(), SigninSpec.reauthPurpose("POST", path), s.config.canonicalOrigin, a.userId, nonce, body)
            SigninKit.fresh(s, deviceId = dev)
            val wrong = SigninKit.answer(SigninKit.send(c, post, path, body, forged, token))
            assertEquals(403, wrong.status, "$path with a forged proof: ${wrong.body}")
            assertTrue("\"reauth_failed\"" in wrong.body, "$path with a forged proof: ${wrong.body}")
        }
    }
}
