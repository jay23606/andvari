package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.DeviceHow
import io.silencelen.andvari.core.model.wire.LoginDevice
import io.silencelen.andvari.core.model.wire.UpgradeCommitRequest
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WirePlatform
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.sql.ResultSet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The upgrade of an old sign-in keeps a known device, as a sign-in keeps one (spec 03 §2.2, row 96: "the device and its
 * session are created as at a sign-in"; the known device of spec 03 §2 and §16.8). A device is known when the device id
 * it sends names a row of this account that is not removed and still holds a secret hash, and the secret it sends
 * hashes to that hash. The session then lands on that row: no row is made, no mail calls the device new, and the
 * account's rule that new devices must be linked does not apply to it. Anything else is a new device, as before: a new
 * row, mailed as new, or, where the account asks new devices to be linked, `403 link_required` with no device and no
 * session made. A row of another account, a removed row and a row whose secret was cleared are never known.
 *
 * Every case drives the upgrade as the command-line tool does: an account in the old sign-in form whose devices were
 * made as the old version made them (a row holding its secret's hash, with a live session), row 95 with the account's
 * old key, then row 96 with the body the tool encodes from its own device object, a 0x0C statement by the account's
 * identity key and a proof by the new sign-in key over the ticket.
 */
class UpgradeKnownDeviceTest {
    private val post = HttpMethod.Post

    /** The request header of the command-line tool, the one sender of rows 95 and 96. */
    private val tool = "cli/1.0.0"

    /** The name the tool gives the computer in these cases. */
    private val toolName = "andvari-cli on test-pc"

    /** A device as it knows itself: its row's id, its own secret, and the kind and name it gives. */
    private class Device(val id: String, val secret: String, val platform: String, val name: String) {
        /** What the tool sends for this device at the upgrade: its kind, its name, a secret (its own unless another is given) and its row's id. */
        fun sent(secret: String = this.secret): LoginDevice = LoginDevice(platform, name, secret, id)
    }

    /** An account in the old sign-in form, with the computer the person upgrades from and a phone, both signed in. */
    private class Old(val acct: SigninKit.Acct, val laptop: Device, val phone: Device) {
        val userId: String get() = acct.userId
        val email: String get() = acct.email
    }

    /** A fresh device secret: 32 random bytes, unpadded base64url. */
    private fun secret(): String = SigninKit.b64(SigninKit.random(32))

    /** A device row of the account holding its secret's hash, with a live session on it: a device the old version signed in. */
    private fun device(s: Services, userId: String, platform: String, name: String, how: String): Device {
        val secret = secret()
        val id = s.db.tx { c ->
            val made = s.sessions.createDevice(c, userId, platform, name, how, deviceSecretHash(secret), "0.30.0")
            s.sessions.issue(c, userId, made, platform, passwordLogin = true)
            made
        }
        return Device(id, secret, platform, name)
    }

    /** An account made in the old sign-in form: the computer it was made on and a phone that signed in later. */
    private fun old(s: Services, email: String): Old {
        val acct = SigninKit.seedLegacy(s, email)
        val laptop = device(s, acct.userId, WirePlatform.CLI, toolName, DeviceHow.REGISTERED)
        val phone = device(s, acct.userId, WirePlatform.ANDROID, "Pixel", DeviceHow.PASSWORD)
        return Old(acct, laptop, phone)
    }

    /** The account asks new devices to be linked ("New devices must be linked", spec 03 §16.8). */
    private fun linkRuleOn(s: Services, userId: String) {
        s.db.tx { it.exec("UPDATE users SET requireLink=1 WHERE userId=?", userId) }
    }

    // ---- the upgrade, as the tool sends it -------------------------------------------------------------------------

    /** Row 95 with the account's old key: the ticket. */
    private suspend fun ticket(c: HttpClient, s: Services, a: SigninKit.Acct): String {
        SigninKit.fresh(s, a.email)
        val r = c.call(post, SigninSpec.UPGRADE_VERIFY, "{\"email\":\"${a.email}\",\"authKey\":\"${a.authKey}\"}", client = tool)
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, "row 95 with the old key: $text")
        return WireJson.json.parseToJsonElement(text).jsonObject["upgradeTicket"]!!.jsonPrimitive.content
    }

    /** Rows 95 and 96 for the account, row 96 sending the given device object; row 96's answer, whatever its status. */
    private suspend fun upgrade(c: HttpClient, s: Services, a: SigninKit.Acct, device: LoginDevice): SigninKit.Answer {
        val t = ticket(c, s, a)
        val keys = SigninKit.newKeys()
        val origin = s.config.canonicalOrigin
        val statement = SigninKit.b64(
            SigninKit.frame(
                a.identity.sign.publicKey, a.identity.sign.privateKey, SigninSpec.UPGRADE_CODE,
                SigninKit.upgradeStatement(a.userId, origin, keys.pubB64, t, s.clock.now()),
            ),
        )
        val body = WireJson.json.encodeToString(UpgradeCommitRequest.serializer(), UpgradeCommitRequest(t, keys.pubB64, statement, device))
        val proof = SigninKit.proofOver(keys, SigninSpec.P_UPGRADE, origin, a.email, SigninKit.unb64(t), body)
        SigninKit.fresh(s)
        return SigninKit.answer(c.call(post, SigninSpec.UPGRADE_COMMIT, body, client = tool) { header(SigninSpec.HEADER, proof) })
    }

    private fun fields(r: SigninKit.Answer): JsonObject? = runCatching { WireJson.json.parseToJsonElement(r.body).jsonObject }.getOrNull()

    /** The device id of the session a 200 hands out; null for every other answer. */
    private fun sessionDevice(r: SigninKit.Answer): String? =
        if (r.status != 200) null else fields(r)?.get("deviceId")?.jsonPrimitive?.content

    /** The answer as a failure message shows it: the status, and the body unless it holds a session. */
    private fun shown(r: SigninKit.Answer): String = if (r.status == 200) "200" else "${r.status} ${r.body}"

    // ---- what is stored --------------------------------------------------------------------------------------------

    private fun columns(rs: ResultSet): Map<String, Any?> = (1..rs.metaData.columnCount).associate { rs.metaData.getColumnName(it) to rs.getObject(it) }

    /** Every column of one device row, by name; null when there is no such row. */
    private fun row(s: Services, deviceId: String): Map<String, Any?>? =
        s.db.read { c -> c.queryOne("SELECT * FROM devices WHERE deviceId=?", deviceId) { columns(it) } }

    /** Every device row of the account, whole, by device id. */
    private fun rows(s: Services, userId: String): Map<String, Map<String, Any?>> =
        s.db.read { c -> c.queryAll("SELECT * FROM devices WHERE userId=? ORDER BY deviceId", userId) { columns(it) } }
            .associateBy { it["deviceId"] as String }

    /** The ids of the account's device rows that are not removed, in id order. */
    private fun liveRows(s: Services, userId: String): List<String> =
        s.db.read { c -> c.queryAll("SELECT deviceId FROM devices WHERE userId=? AND revokedAt IS NULL ORDER BY deviceId", userId) { it.getString(1) } }

    /** The device row of each live session of the account. */
    private fun liveSessionRows(s: Services, userId: String): List<String> =
        s.db.read { c -> c.queryAll("SELECT deviceId FROM sessions WHERE userId=? AND revokedAt IS NULL ORDER BY sessionId", userId) { it.getString(1) } }

    /** Every session of the account, whole, in id order. */
    private fun sessionsOf(s: Services, userId: String): List<Map<String, Any?>> =
        s.db.read { c -> c.queryAll("SELECT * FROM sessions WHERE userId=? ORDER BY sessionId", userId) { columns(it) } }

    // ---- what is mailed --------------------------------------------------------------------------------------------

    /** Every mail the test sink holds for the address: (template, text). */
    private fun mailsTo(s: Services, email: String): List<Pair<String, String>> =
        Flow.sink(s).filter { it.second == email }.map { it.first to it.third }

    /** The mails' own mark of a device the event itself added, for a device of this kind: the kind with that mark, no name. */
    private fun newMark(platform: String): String = MailDevices.words(MailDevice(platform, null, null, 0L, isNew = true))

    /** The mails' own words for one device row as a device the event itself added. */
    private fun asNew(s: Services, deviceId: String): String =
        assertNotNull(s.db.read { c -> MailDevices.of(c, deviceId, isNew = true) }, "no device row $deviceId")

    // ---- the two outcomes ------------------------------------------------------------------------------------------

    /**
     * After a 200 on the known computer: its row holds the account's one live session, the live rows are the ones that
     * were there, the row keeps its secret, and no mail calls a device new (the upgrade's own notice is sent once).
     */
    private fun assertKept(s: Services, o: Old, liveBefore: List<String>, what: String) {
        assertEquals(listOf(o.laptop.id), liveSessionRows(s, o.userId), "$what: the account's one live session is on the known row")
        val liveAfter = liveRows(s, o.userId)
        assertEquals(liveBefore.size, liveAfter.size, "$what: the account's live device rows are unchanged in number: $liveBefore, then $liveAfter")
        assertEquals(liveBefore, liveAfter, "$what: and they are the same rows")
        assertEquals(deviceSecretHash(o.laptop.secret), row(s, o.laptop.id)?.get("deviceSecretHash"), "$what: the row keeps its secret, so the device stays known")
        val mails = mailsTo(s, o.email)
        assertEquals(1, mails.count { it.first == SIGN_IN_UPGRADED }, "$what: the upgrade's notice is sent once: $mails")
        assertFalse(mails.any { it.first == "new_device" }, "$what: no new-device notice: $mails")
        val marks = rows(s, o.userId).values.map { newMark(it["platform"] as String) }.toSet() + newMark(o.laptop.platform)
        for ((template, text) in mails) {
            for (mark in marks) assertFalse(mark in text, "$what: the $template mail calls a device new ($mark): $text")
        }
    }

    /**
     * The new-device way, the link rule off: a 200 with a session on a new row of this account, which a mail names as
     * new; every row that was there (of this account, and any other named) stays exactly as it was.
     */
    private suspend fun assertNewDevice(c: HttpClient, s: Services, o: Old, sent: LoginDevice, what: String, alsoUntouched: List<String> = emptyList()) {
        val before = rows(s, o.userId)
        val others = alsoUntouched.associateWith { row(s, it) }
        val liveBefore = liveRows(s, o.userId)
        val r = upgrade(c, s, o.acct, sent)
        val made = assertNotNull(sessionDevice(r), "$what: the upgrade answers 200 with a session (answer ${shown(r)})")
        assertFalse(made in before.keys || made in alsoUntouched, "$what: the session is on a new row, not on a row that was there: $made")
        assertEquals(o.userId, row(s, made)?.get("userId"), "$what: the new row is this account's")
        assertEquals(liveBefore.size + 1, liveRows(s, o.userId).size, "$what: one new live row")
        for ((id, was) in before) assertEquals(was, row(s, id), "$what: the row $id stays exactly as it was")
        for ((id, was) in others) assertEquals(was, row(s, id), "$what: the row $id stays exactly as it was")
        val words = asNew(s, made)
        val mails = mailsTo(s, o.email)
        assertTrue(mails.any { words in it.second }, "$what: a mail names the new row as new ($words): $mails")
    }

    /**
     * The new-device way where the account asks new devices to be linked: `403 link_required`, no device and no session
     * made, every row that was there (of this account, and any other named) exactly as it was.
     */
    private suspend fun assertRefused(c: HttpClient, s: Services, o: Old, sent: LoginDevice, what: String, alsoUntouched: List<String> = emptyList()) {
        val before = SigninKit.snapshot(s, o.userId)
        val rowsBefore = rows(s, o.userId)
        val others = alsoUntouched.associateWith { row(s, it) }
        val r = upgrade(c, s, o.acct, sent)
        assertEquals(403, r.status, "$what: the new-device way where new devices must be linked (answer ${shown(r)})")
        assertEquals(WireErrors.LINK_REQUIRED, fields(r)?.get("error")?.jsonPrimitive?.content, "$what: ${r.body}")
        val after = SigninKit.snapshot(s, o.userId)
        assertEquals(before.devices, after.devices, "$what: no device is made")
        assertEquals(before.sessions, after.sessions, "$what: no session is made")
        assertEquals(rowsBefore, rows(s, o.userId), "$what: every row of the account stays exactly as it was")
        for ((id, was) in others) assertEquals(was, row(s, id), "$what: the row $id stays exactly as it was")
    }

    // ---- a known device ----------------------------------------------------------------------------------------------

    /** The computer the account was made on upgrades, sending its own row's id and its own secret. */
    @Test
    fun aKnownDevice_keepsItsOwnRow_andNoMailCallsItNew() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val o = old(s, "known@example.com")
        val liveBefore = liveRows(s, o.userId)

        val r = upgrade(client, s, o.acct, o.laptop.sent())
        assertEquals(o.laptop.id, sessionDevice(r), "the upgrade answers 200 with a session on the known device's own row (answer ${shown(r)})")
        assertKept(s, o, liveBefore, "a known device")
    }

    /** The same, on an account that asks new devices to be linked: the known computer is let in, never refused. */
    @Test
    fun aKnownDevice_whereNewDevicesMustBeLinked_isLetInOnItsOwnRow() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val o = old(s, "known-linked@example.com")
        linkRuleOn(s, o.userId)
        val liveBefore = liveRows(s, o.userId)

        val r = upgrade(client, s, o.acct, o.laptop.sent())
        assertEquals(o.laptop.id, sessionDevice(r), "the upgrade answers 200 with a session on the known device's own row, never 403 link_required (answer ${shown(r)})")
        assertKept(s, o, liveBefore, "a known device where new devices must be linked")
    }

    // ---- not a known device ------------------------------------------------------------------------------------------

    @Test
    fun anUnknownDeviceId_isANewDevice_mailedAsNew() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val o = old(s, "made-up-id@example.com")
        assertNewDevice(client, s, o, LoginDevice(WirePlatform.CLI, toolName, secret(), uuid()), "a device id no row has")
        val p = old(s, "no-id@example.com")
        assertNewDevice(client, s, p, LoginDevice(WirePlatform.CLI, toolName, secret()), "no device id")
    }

    @Test
    fun theKnownIdWithAWrongSecret_isANewDevice_mailedAsNew() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val o = old(s, "wrong-secret@example.com")
        assertNewDevice(client, s, o, o.laptop.sent(secret()), "the known row's id with a wrong secret")
    }

    @Test
    fun unknownDevices_whereNewDevicesMustBeLinked_areRefused_andNothingIsMade() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val cases = listOf<Pair<String, (Old) -> LoginDevice>>(
            "a device id no row has" to { _ -> LoginDevice(WirePlatform.CLI, toolName, secret(), uuid()) },
            "no device id" to { _ -> LoginDevice(WirePlatform.CLI, toolName, secret()) },
            "the known row's id with a wrong secret" to { o -> o.laptop.sent(secret()) },
        )
        for ((i, case) in cases.withIndex()) {
            val (what, make) = case
            val o = old(s, "linked-unknown-$i@example.com")
            linkRuleOn(s, o.userId)
            assertRefused(client, s, o, make(o), "$what, where new devices must be linked")
        }
    }

    /** A live row of another account, sent with that row's own secret: never taken over, and that row is left alone. */
    @Test
    fun anotherAccountsLiveRow_isNeverTaken_andStaysUntouched() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val other = old(s, "other@example.com")
        val otherRows = listOf(other.laptop.id, other.phone.id)
        val otherSessions = sessionsOf(s, other.userId)

        val o = old(s, "takes-other@example.com")
        assertNewDevice(client, s, o, other.laptop.sent(), "another account's live row with its own secret", alsoUntouched = otherRows)
        assertEquals(otherSessions, sessionsOf(s, other.userId), "the other account's sessions stay as they were")

        val linked = old(s, "takes-other-linked@example.com")
        linkRuleOn(s, linked.userId)
        assertRefused(client, s, linked, other.laptop.sent(), "another account's live row with its own secret, where new devices must be linked", alsoUntouched = otherRows)
        assertEquals(otherSessions, sessionsOf(s, other.userId), "the other account's sessions stay as they were, again")
    }

    /** A row the person removed (the removal every route runs: the row marked removed, its secret hash cleared). */
    private fun removed(s: Services, email: String): Old = old(s, email).also { o -> s.db.tx { c -> s.sessions.revokeDevice(c, o.laptop.id) } }

    /** A removed row that still holds its secret hash: the removal mark alone decides. */
    private fun removedHashKept(s: Services, email: String): Old = old(s, email).also { o ->
        s.db.tx { c ->
            c.exec("UPDATE sessions SET revokedAt=? WHERE deviceId=?", s.clock.now(), o.laptop.id)
            c.exec("UPDATE devices SET revokedAt=? WHERE deviceId=?", s.clock.now(), o.laptop.id)
        }
    }

    @Test
    fun aRemovedRow_isNeverBroughtBack() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val gone = removed(s, "removed@example.com")
        assertNewDevice(client, s, gone, gone.laptop.sent(), "a removed row with its old secret")
        val goneKept = removedHashKept(s, "removed-hash-kept@example.com")
        assertNewDevice(client, s, goneKept, goneKept.laptop.sent(), "a removed row that kept its secret hash, with that secret")

        val goneLinked = removed(s, "removed-linked@example.com")
        linkRuleOn(s, goneLinked.userId)
        assertRefused(client, s, goneLinked, goneLinked.laptop.sent(), "a removed row with its old secret, where new devices must be linked")
        val goneKeptLinked = removedHashKept(s, "removed-hash-kept-linked@example.com")
        linkRuleOn(s, goneKeptLinked.userId)
        assertRefused(client, s, goneKeptLinked, goneKeptLinked.laptop.sent(), "a removed row that kept its secret hash, where new devices must be linked")
    }

    /**
     * What a recovery by kit leaves behind (spec 03 §16.8): every session ended, the secret hash of every earlier row
     * cleared and the rows kept; then the device the recovery was made on, the account's one known device from then on.
     */
    private fun recovered(s: Services, email: String): Old = old(s, email).also { o ->
        s.db.tx { c ->
            s.sessions.revokeAllOf(c, o.userId)
            c.exec("UPDATE devices SET deviceSecretHash=NULL WHERE userId=?", o.userId)
        }
        device(s, o.userId, WirePlatform.ANDROID, "Pixel", DeviceHow.RECOVERED)
    }

    @Test
    fun aRowWhoseSecretWasCleared_isNeverKept() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val o = recovered(s, "cleared@example.com")
        assertNewDevice(client, s, o, o.laptop.sent(), "a row whose secret was cleared, with its old secret")

        val linked = recovered(s, "cleared-linked@example.com")
        linkRuleOn(s, linked.userId)
        assertRefused(client, s, linked, linked.laptop.sent(), "a row whose secret was cleared, with its old secret, where new devices must be linked")
    }
}
