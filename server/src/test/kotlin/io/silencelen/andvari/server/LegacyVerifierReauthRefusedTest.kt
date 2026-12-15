package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Every re-authenticated (†) route of spec 03, as one table, with the session that calls each. */
internal object ReauthRoutes {
    class Who(val userId: String, val device: String, val token: String)
    class Step(val name: String, val method: HttpMethod, val path: String, val body: String?, val who: Who)

    fun who(s: Services, userId: String): Who = SigninKit.mintSession(s, userId).let { (dev, token) -> Who(userId, dev, token) }

    /**
     * The 18 † rows: the operator's on [op], the account's own on [me]. [target] is an account the operator acts on,
     * [targetDevice] a device of it, [meOther] another device of [me], [policy] the policy as read.
     */
    fun steps(op: Who, me: Who, meEmail: String, meOther: String, target: String, targetDevice: String, policy: String): List<Step> {
        val requestId = SigninKit.b64(SigninKit.random(16))
        return listOf(
            Step("row 3", HttpMethod.Put, "/api/v1/instance/card", "{\"card\":\"AAAA\"}", op),
            Step("row 4", HttpMethod.Put, "/api/v1/instance/rotation", "{\"statement\":\"AAAA\"}", op),
            Step("row 74", HttpMethod.Post, "/api/v1/admin/accounts/$target/disable", "{\"reason\":\"abuse\"}", op),
            Step("row 75", HttpMethod.Post, "/api/v1/admin/accounts/$target/enable", null, op),
            Step("row 76", HttpMethod.Post, "/api/v1/admin/accounts/$target/delete", "{}", op),
            Step("row 78", HttpMethod.Post, SigninSpec.adminRevokePath(targetDevice), SigninTestSeam.ADMIN_REVOKE_BODY.ifEmpty { null }, op),
            Step("row 79", HttpMethod.Put, "/api/v1/admin/accounts/$target/quota", "{\"accountBytes\":null,\"items\":null,\"ownedSharedVaults\":null,\"openLinks\":null}", op),
            Step("row 81", HttpMethod.Put, "/api/v1/admin/policy", policy, op),
            Step("row 85", HttpMethod.Post, "/api/v1/admin/accounts/$target/escrow", null, op),
            Step("row 86", HttpMethod.Post, "/api/v1/admin/recovery-requests/$requestId/fulfil", "{\"sealed\":\"AAAA\"}", op),
            Step("row 16", HttpMethod.Post, "/api/v1/account/totp/disable", "{\"code\":\"000000\"}", me),
            Step("row 21", HttpMethod.Put, "/api/v1/account/password", ProofKit.withPubs("{\"newAuthKey\":\"AAAA\",\"newKdfSalt\":\"AAAA\",\"newKdfParams\":{},\"newWrappedUvk\":\"AAAA\"}"), me),
            Step("row 22", HttpMethod.Put, "/api/v1/account/recovery", "{\"posture\":\"private\",\"accountState\":{\"sealedState\":\"AAAA\",\"baseSeq\":0}}", me),
            Step("row 27", HttpMethod.Post, "/api/v1/account/devices/$meOther/revoke", null, me),
            Step("row 28", HttpMethod.Put, "/api/v1/account/require-link", "{\"enabled\":false}", me),
            Step("row 31", HttpMethod.Post, "/api/v1/account/delete", "{\"confirmEmail\":\"$meEmail\",\"leaves\":[]}", me),
            Step("row 34", HttpMethod.Put, "/api/v1/recovery/self-setup", "{}", me),
            Step("row 65", HttpMethod.Post, "/api/v1/device-links/${SigninKit.b64(SigninKit.random(16))}/approve", "{\"outer\":\"QUFBQUFB\",\"inner\":\"SU5ORVJJ\",\"approveMac\":\"${SigninKit.b64(SigninKit.random(32))}\"}", me),
        )
    }

    /** The one route of spec 03 that [method] and [path] name, each `{name}` of a template standing for one path segment. */
    fun routeOf(method: String, path: String): WireRoute? = WireRoute.entries.singleOrNull { r ->
        val pattern = r.path.split(Regex("\\{[^/}]+\\}")).joinToString("[^/]+") { Regex.escape(it) }
        r.method == method && Regex("^$pattern$").matches(path)
    }

    /**
     * The table of (method, path) pairs names every † route of the server once and no other route, beside
     * [alsoOnAProof]: the same set as the server's own † routes, not a part of it.
     */
    fun assertTheWholeReauthSet(table: List<Pair<String, String>>, alsoOnAProof: Set<WireRoute> = emptySet()) {
        val routes = table.map { (m, p) -> assertNotNull(routeOf(m, p), "$m $p is one route of spec 03") }
        assertEquals(routes.size, routes.toSet().size, "each route once: $routes")
        assertEquals(WireRoute.entries.filter { it.reauth }.toSet() + alsoOnAProof, routes.toSet(), "the table is the whole set of routes on a fresh proof")
    }

    /** [step] with a row-94 nonce of its own session, signed by [privateKey] over the step's purpose, subject and body. */
    suspend fun signed(c: HttpClient, s: Services, step: Step, privateKey: ByteArray): HttpResponse {
        val purpose = SigninSpec.reauthPurpose(step.method.value, step.path)
        SigninKit.fresh(s, deviceId = step.who.device)
        val nonce = ProofKit.nonceOf(c.call(HttpMethod.Post, SigninSpec.CHALLENGE, "{\"purpose\":\"$purpose\"}", step.who.token))
        val proof = AuthProof.sign(
            TestKit.crypto, privateKey, purpose, s.config.canonicalOrigin, step.who.userId, nonce, (step.body ?: "").encodeToByteArray(),
        )
        SigninKit.fresh(s, deviceId = step.who.device)
        return SigninKit.send(c, step.method, step.path, step.body, proof, step.who.token)
    }

    /** What a † request may change on [userIds]: verifier, kit, sessions, devices, and the account rows' own fields. */
    fun state(s: Services, userIds: List<String>): List<Any?> = userIds.flatMap { u ->
        listOf(
            SigninKit.snapshot(s, u),
            s.db.read { c ->
                c.queryOne("SELECT status, kdfSalt, wrappedUvk, totpSecret, requireLink FROM users WHERE userId=?", u) { r -> (1..5).map { r.getString(it) } }
            },
        )
    }
}

/**
 * A † route called with a live session of an account whose verifier is still the LEGACY one, signed with the very key
 * that account's own password gives (the key an upgrade would store), with no upgrade and no helper that moves the
 * account first: refused `403 reauth_failed` on every † row, and nothing of either account changes. A proof opens only
 * against a stored key in the signing form.
 */
class LegacyVerifierReauthRefusedTest {
    @Test
    fun everyReauthRoute_onALegacyVerifier_refusesTheProof_andChangesNothing() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val opAcct = SigninKit.seedLegacy(s, "operator@example.org", role = "operator")
        val meAcct = SigninKit.seedLegacy(s, "member@example.org")
        val target = SigninKit.seedLegacy(s, "target@example.org").userId
        val op = ReauthRoutes.who(s, opAcct.userId)
        val me = ReauthRoutes.who(s, meAcct.userId)
        val meOther = ReauthRoutes.who(s, meAcct.userId).device
        val targetDevice = ReauthRoutes.who(s, target).device
        s.db.tx { it.exec("UPDATE users SET totpSecret=? WHERE userId=?", "JBSWY3DPEHPK3PXP", meAcct.userId) }
        SigninKit.fresh(s, deviceId = op.device)
        val policy = c.call(HttpMethod.Get, "/api/v1/admin/policy", null, op.token).bodyAsText()
        assertTrue(policy.startsWith("{"), policy)
        val keyOf = mapOf(op.userId to opAcct.authKey, me.userId to meAcct.authKey)
        val ids = listOf(opAcct.userId, meAcct.userId, target)
        val steps = ReauthRoutes.steps(op, me, meAcct.email, meOther, target, targetDevice, policy)
        assertEquals(18, steps.size)
        ReauthRoutes.assertTheWholeReauthSet(steps.map { it.method.value to it.path })
        for (step in steps) {
            val before = ReauthRoutes.state(s, ids)
            val legacy = SigninKit.verifierOf(s, step.who.userId)
            assertFalse(legacy.startsWith(SigninSpec.VERIFIER_PREFIX), "${step.name}: the account is still legacy")
            val r = ReauthRoutes.signed(c, s, step, ProofKit.keysOf(keyOf.getValue(step.who.userId)).privateKey)
            val text = r.bodyAsText()
            assertEquals(403, r.status.value, "${step.name} on a legacy verifier: $text")
            assertEquals("reauth_failed", r.errorCode(), "${step.name} on a legacy verifier: $text")
            assertEquals(before, ReauthRoutes.state(s, ids), "${step.name}: nothing changes")
            assertEquals(legacy, SigninKit.verifierOf(s, step.who.userId), "${step.name}: the verifier stays legacy")
        }
    }
}
