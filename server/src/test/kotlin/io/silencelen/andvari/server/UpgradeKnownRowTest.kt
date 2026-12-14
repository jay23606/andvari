package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.DeviceHow
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The upgrade's commit lands on a known device's row as a sign-in does. On a row made as `web` the row's kind decides:
 * the session is a web session whatever the header and the body say. On a row made as an app's, the app's header decides
 * the session's kind, and a body that says `web` does not override it.
 * The row is signed in again (seen now, no longer marked signed out, the declared version kept), the upgrade's mail
 * names it with the words for a device that was there before, and an old-form kit the same commit retired is still said
 * in the answer and in the mail.
 */
class UpgradeKnownRowTest {
    private val post = HttpMethod.Post

    /** Row 95 with the right authKey: the ticket. */
    private suspend fun ticketOf(c: HttpClient, s: Services, a: SigninKit.Acct): String {
        s.limiter.clear()
        val r = c.call(post, SigninSpec.UPGRADE_VERIFY, "{\"email\":\"${a.email}\",\"authKey\":\"${a.authKey}\"}")
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 95 with the right authKey: $text")
        return WireJson.json.parseToJsonElement(text).jsonObject["upgradeTicket"]!!.jsonPrimitive.content
    }

    /** Row 96 for [a], every part right, with [device] as the body's device object; the answer must be 200. */
    private suspend fun upgrade(c: HttpClient, s: Services, a: SigninKit.Acct, device: String): SessionResponse {
        val t = ticketOf(c, s, a)
        val keys = SigninKit.newKeys()
        val origin = s.config.canonicalOrigin
        val statement = SigninKit.upgradeStatement(a.userId, origin, keys.pubB64, t, s.clock.now())
        val frame = SigninKit.b64(SigninKit.frame(a.identity.sign.publicKey, a.identity.sign.privateKey, SigninSpec.UPGRADE_CODE, statement))
        val body = "{\"upgradeTicket\":\"$t\",\"newAuthPub\":\"${keys.pubB64}\",\"statement\":\"$frame\",\"device\":$device}"
        val proof = SigninKit.proofOver(keys, SigninSpec.P_UPGRADE, origin, a.email, SigninKit.unb64(t), body)
        s.limiter.clear()
        val r = SigninKit.answer(SigninKit.send(c, post, SigninSpec.UPGRADE_COMMIT, body, proof))
        assertEquals(200, r.status, r.body)
        return WireJson.json.decodeFromString(SessionResponse.serializer(), r.body)
    }

    /** A device row of [userId] made as [platform] that keeps the hash of [secret], with a live session on it. */
    private fun knownRow(s: Services, userId: String, platform: String, secret: String): String = s.db.tx { c ->
        val dev = s.sessions.createDevice(c, userId, platform, "my device", DeviceHow.PASSWORD, deviceSecretHash(secret), "1.0.0")
        s.sessions.issue(c, userId, dev, platform, passwordLogin = true)
        dev
    }

    private fun device(platform: String, secret: String, deviceId: String) =
        "{\"platform\":\"$platform\",\"name\":\"cli\",\"deviceSecret\":\"$secret\",\"deviceId\":\"$deviceId\"}"

    private fun kindOf(s: Services, accessToken: String): String? =
        s.db.read { c -> c.queryOne("SELECT clientPlatform FROM sessions WHERE accessHash=?", ServerCrypto.hashToken(accessToken)) { it.getString(1) } }

    private fun rowsOf(s: Services, userId: String): Long = s.db.read { it.count("SELECT COUNT(*) FROM devices WHERE userId=?", userId) }

    @Test
    fun onABrowsersKnownRow_theSessionIsAWebOne_whateverTheHeaderAndTheBodySay() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val a = SigninKit.seedLegacy(s, "member@example.org")
        val secret = SigninKit.b64(SigninKit.random(32))
        val row = knownRow(s, a.userId, "web", secret)

        // The test client's header says linux, and so does the body.
        val session = upgrade(client, s, a, device("linux", secret, row))
        assertEquals(row, session.deviceId, "the session lands on the known row")
        assertEquals(1L, rowsOf(s, a.userId), "no device row is made")
        assertEquals("web", kindOf(s, session.accessToken), "a session on a browser's row is a web session")
    }

    @Test
    fun onAnAppsKnownRow_theAppsHeaderDecidesTheSession_notABodyThatSaysWeb() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val a = SigninKit.seedLegacy(s, "member@example.org")
        val secret = SigninKit.b64(SigninKit.random(32))
        val row = knownRow(s, a.userId, "linux", secret)

        // The test client sends an app's header (linux); the body says web.
        val session = upgrade(client, s, a, device("web", secret, row))
        assertEquals(row, session.deviceId, "the session lands on the known row")
        assertEquals(1L, rowsOf(s, a.userId), "no device row is made")
        assertEquals("linux", kindOf(s, session.accessToken), "on an app's row the app's header decides the session's kind, not a body that says web")
    }

    @Test
    fun onAKnownRow_theRowIsSignedInAgain_andTheMailNamesItAsADeviceThatWasThere() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val a = SigninKit.seedLegacy(s, "member@example.org")
        SigninKit.legacyKit(s, a.userId)
        val secret = SigninKit.b64(SigninKit.random(32))
        val row = knownRow(s, a.userId, "linux", secret)
        // The device signed out since, on an older version: its session ended and the row marked, the row and its secret kept.
        s.db.tx { c ->
            c.exec("UPDATE sessions SET revokedAt=? WHERE deviceId=?", clock.now(), row)
            c.exec("UPDATE devices SET signedOutAt=?, clientVersion=? WHERE deviceId=?", clock.now(), "0.30.0", row)
        }
        clock.advance(60_000)

        val session = upgrade(client, s, a, device("linux", secret, row))
        assertEquals(row, session.deviceId, "the session lands on the known row")
        assertEquals(true, session.kitRetired, "the answer still says the old kit was retired")
        val (seen, signedOut, version) = s.db.read { c ->
            c.queryOne("SELECT lastSeenAt,signedOutAt,clientVersion FROM devices WHERE deviceId=?", row) { Triple(it.getLong(1), it.getObject(2), it.getString(3)) }
        }!!
        assertEquals(clock.now(), seen, "the row is seen at the upgrade's time")
        assertNull(signedOut, "the row is no longer marked signed out")
        assertEquals("1.0.0", version, "the row keeps the version the request declared")

        val words = s.db.read { c -> MailDevices.of(c, row, isNew = false) }!!
        val mail = Flow.sink(s).single { it.first == SIGN_IN_UPGRADED && it.second == a.email }.third.lines()
        assertEquals(listOf("Device: $words"), mail.filter { it.startsWith("Device:") }, "the mail names the row as a device that was there before: $mail")
        assertTrue(
            mail.any { it.endsWith("Your other devices were signed out, and your old recovery kit no longer works: make a new one now.") },
            "the mail's message for a commit that kept a session and retired the old kit: $mail",
        )
    }
}
