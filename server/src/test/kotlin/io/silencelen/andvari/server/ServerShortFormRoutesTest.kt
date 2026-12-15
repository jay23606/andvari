package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.RecoveryRequestCreated
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.server.GenesisV3ServerTestSeam as Seam
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The server's short form at every site that names an account (spec 03 §18.6; spec 01 §5.6), against the real outbox
 * and the real operator list:
 *
 * - the new-device notice at a password sign-in (`AuthRoutes`, login);
 * - a settings notice through the shared `notify` (`AuthRoutes`): here the operator's disable;
 * - the operator's delete notice (`Operator`, delete);
 * - the sign-up notice to an address that has an account (`Signup`, start);
 * - the account ID the account deletion's notice takes (`SessionViews.accountIdOf`, used by `AccountDelete`);
 * - the operator's recovery-request list (`Operator`, `GET /admin/recovery-requests`, its `accountId`).
 *
 * For an account with a version-3 genesis each one names the short form of F3 from the stored genesis: f3.json's
 * `shortForm`, the same the account's own devices show. For an account whose stored genesis is version 2 (no identity
 * step), each one gives the fixed "no ID" answer (a mail may also leave the line out), and none ever gives the old
 * `SHA-256(identityPub)` form or any 32 hex.
 *
 * Change an assertion only with a written security review.
 */
class ServerShortFormRoutesTest {
    private val post = HttpMethod.Post
    private val hex32 = Regex("^[0-9a-f]{32}$")

    /** [text] names [a]'s F3 short form as its account ID, and nowhere the old form. */
    private fun assertNamesF3(a: V3Account, expected: String, text: String, what: String) {
        assertEquals(expected, G3Flow.accountIdLine(text), "$what: the account ID is F3's short form\n$text")
        assertFalse(G3Server.oldForm(a.identityPub) in text, "$what: never the old form\n$text")
    }

    /** [text] gives the fixed no-ID answer (or no account ID line at all), and no 32 hex and no old form anywhere. */
    private fun assertNamesNoId(a: V3Account, text: String, what: String) {
        val line = G3Flow.accountIdLine(text)
        assertTrue(line == null || line == Seam.NO_ACCOUNT_ID, "$what: the no-ID answer, not '$line'\n$text")
        assertFalse(G3Server.oldForm(a.identityPub) in text, "$what: never the old form\n$text")
        assertFalse(a.clientAccountId in text, "$what: no F3 the server cannot vouch for\n$text")
    }

    private fun accounts(): Triple<V3Account, V3Account, V3Account> {
        val rows = G3Server.f3Rows()
        return Triple(V3Account("alice@example.com", rows[0].seed), V3Account("bob@example.com", rows[1].seed), V3Account("carol@example.com"))
    }

    @Test fun everyNoticeNamesF3FromTheStoredGenesis() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(TestKit.config(mode = "open"), clock)
        application { andvariModule(s) }
        val c = client
        val op = G3Flow.setup(c, s)
        val rows = G3Server.f3Rows()
        val (alice, bob, carol) = accounts()
        for (a in listOf(alice, bob, carol)) G3Flow.member(c, s, a)
        assertEquals(rows[0].shortForm, alice.clientAccountId)
        assertEquals(rows[1].shortForm, bob.clientAccountId)
        // Carol's stored genesis becomes the version-2 one she would have from a development build.
        G3Flow.storeGenesis(s, carol, carol.v2Genesis(G3Server.instanceId(s)))

        // The new-device notice of a password sign-in.
        for (a in listOf(alice, carol)) assertEquals(200, c.signIn(a.loginBody()).status.value)
        assertNamesF3(alice, rows[0].shortForm, G3Flow.mails(s, "new_device", alice.email).last(), "new_device")
        assertNamesNoId(carol, G3Flow.mails(s, "new_device", carol.email).last(), "new_device, version-2 genesis")

        // The sign-up notice to an address that already has an account.
        for (a in listOf(alice, carol)) {
            assertEquals(202, c.call(post, "/api/v1/signup/start", """{"email":"${a.email}","ageConfirmed":true}""").status.value)
        }
        assertNamesF3(alice, rows[0].shortForm, G3Flow.mails(s, "signup_existing", alice.email).last(), "signup_existing")
        assertNamesNoId(carol, G3Flow.mails(s, "signup_existing", carol.email).last(), "signup_existing, version-2 genesis")

        // The account ID the account deletion's notice takes.
        assertEquals(rows[0].shortForm, s.db.read { Seam.accountIdOfUser(it, alice.userId) }, "accountIdOf")
        assertEquals(Seam.NO_ACCOUNT_ID, s.db.read { Seam.accountIdOfUser(it, carol.userId) }, "accountIdOf, version-2 genesis")

        // The operator's disable (a notice through notify) and the operator's delete.
        for (a in listOf(bob, carol)) {
            s.limiter.clear()
            val d = c.proved(post, "/api/v1/admin/accounts/${a.userId}/disable", """{"reason":"other","currentAuthKey":"${op.authKey}"}""", op.token)
            assertEquals(200, d.status.value, d.bodyAsText())
        }
        clock.advance(Clock.MINUTE_MS)
        for (a in listOf(bob, carol)) {
            s.limiter.clear()
            val del = c.proved(post, "/api/v1/admin/accounts/${a.userId}/delete", """{"currentAuthKey":"${op.authKey}","reason":"under_minimum_age"}""", op.token)
            assertEquals(200, del.status.value, del.bodyAsText())
        }
        assertNamesF3(bob, rows[1].shortForm, G3Flow.mails(s, "account_disabled", bob.email).last(), "account_disabled")
        assertNamesF3(bob, rows[1].shortForm, G3Flow.mails(s, "account_deleted_by_operator", bob.email).last(), "account_deleted_by_operator")
        assertNamesNoId(carol, G3Flow.mails(s, "account_disabled", carol.email).last(), "account_disabled, version-2 genesis")
        assertNamesNoId(carol, G3Flow.mails(s, "account_deleted_by_operator", carol.email).last(), "account_deleted_by_operator, version-2 genesis")
    }

    /** A recovery request opened and verified for [a] (spec 03 §18.1, §18.2). */
    private suspend fun openVerified(c: HttpClient, s: Services, a: V3Account): String {
        val body = """{"email":"${a.email}","rPub":"${Bytes.toB64(TestKit.crypto.randomBytes(32))}","rKem":"${TestKit.rKem()}","pollHash":"${sha256Hex(TestKit.crypto.randomBytes(32))}","platform":"android"}"""
        val r = c.call(post, "/api/v1/recovery/requests", body)
        val reqId = WireJson.json.decodeFromString(RecoveryRequestCreated.serializer(), r.bodyAsText()).requestId
        val code = Flow.codeIn(Flow.sink(s).last { it.first == "recovery_request_code" && it.second == a.email }.third)
        assertEquals(200, c.call(post, "/api/v1/recovery/requests/$reqId/verify", """{"code":"$code"}""").status.value)
        return reqId
    }

    @Test fun theOperatorsRecoveryListNamesF3OrTheNoIdAnswer() = testApplication {
        val key = TestKit.Identity().curvePub
        val s = TestKit.services(TestKit.config(recoveryKey = key))
        application { andvariModule(s) }
        val c = client
        val op = G3Flow.setup(c, s)
        val (alice, _, carol) = accounts()
        for (a in listOf(alice, carol)) G3Flow.member(c, s, a, "operator", Flow.escrowFor(a.email, TestKit.recoveryFp(key)))
        G3Flow.storeGenesis(s, carol, carol.v2Genesis(G3Server.instanceId(s)))
        Flow.sink(s)
        val ids = listOf(alice, carol).associate { openVerified(c, s, it) to it }

        val r = c.call(HttpMethod.Get, "/api/v1/admin/recovery-requests", token = op.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        val text = r.bodyAsText()
        val listed = WireJson.json.parseToJsonElement(text).jsonArray.map { it.jsonObject }
        assertEquals(ids.keys, listed.map { it["requestId"]!!.jsonPrimitive.content }.toSet(), text)
        for (row in listed) {
            val a = ids.getValue(row["requestId"]!!.jsonPrimitive.content)
            val accountId = row["accountId"]!!.jsonPrimitive.content
            if (a === alice) {
                assertEquals(G3Server.f3Rows()[0].shortForm, accountId, "the row's accountId is F3's short form from the stored genesis")
                assertTrue(hex32.matches(accountId))
            } else {
                assertEquals(Seam.NO_ACCOUNT_ID, accountId, "a version-2 genesis: the fixed no-ID answer, never 32 hex")
            }
            assertFalse(G3Server.oldForm(a.identityPub) in text, "never the old form")
        }
    }
}
