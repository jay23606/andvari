package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Spec 01 §5.7.3 on a phone's recovery with the kit, and spec 03 §12's `role` in the verify's answer. A phone never opens
 * the operator account, and a kit recovery opens the account's keys before its commit, so the refusal comes at the
 * verify's answer:
 * 1. the answer's `role` names the account as operator (no card does): refused there, before the kit opens anything (the
 *    answer's kit-wrapped keys are damaged here, so an unwrap would end in the identity fault instead), and no commit is
 *    sent;
 * 2. the card this phone verified names the account as operator and the answer carries no role (a server from before the
 *    field): refused there too, before the commit;
 * 3. a member is unchanged (control);
 * 4. a server without the field, whose commit's own session names the account as operator: the after-commit check stands,
 *    with [ReplacePasswordResult.OPERATOR_NEEDS_COMPUTER] (the new password is in force; the new kit is made on a
 *    computer). It pins today's after-commit check: a control by nature.
 */
class OperatorKitVerifyRoleTest {
    private val base = createCryptoProvider()
    private val k = SweepSteps(base)

    /** [inner]'s answers; the verify's answer with [role] beside its fields, and with its kit-wrapped keys spoiled when [damaged]. */
    private class VerifyAnswer(private val inner: WireClient) : WireClient by inner {
        var role: String? = null
        var damaged = false

        override suspend fun <T> call(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
        ): WireResult<T> = inner.call(route, pathParams, query, bodyJson, authenticated) { decode(edited(route, it)) }

        override suspend fun <T> callProved(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean,
            decode: (String) -> T,
        ): WireResult<T> = inner.callProved(route, pathParams, query, bodyJson, proof, authenticated) { decode(edited(route, it)) }

        private fun edited(route: WireRoute, body: String): String {
            if (route != WireRoute.RECOVERY_SELF_VERIFY) return body
            val fields = (Json.parseToJsonElement(body) as JsonObject).toMutableMap()
            role?.let { fields["role"] = JsonPrimitive(it) }
            if (damaged) {
                for (name in listOf("recoveryWrappedUvk", "encryptedIdentitySeed")) {
                    val size = Bytes.fromB64(fields.getValue(name).jsonPrimitive.content).size
                    fields[name] = JsonPrimitive(Bytes.toB64(ByteArray(size) { 0x55 }))
                }
            }
            return JsonObject(fields).toString()
        }
    }

    private class Phone(val app: EngineAppApi, val transport: BearerTransport)

    private class World(val server: FakeInstance, val wire: VerifyAnswer, val userId: String, val qrPayload: String)

    /** Alice registers on another device, keeping her kit. */
    private suspend fun world(): World {
        val server = FakeInstance(base)
        val (userId, kit) = k.registerKeepingKit(k.otherDevice(server), "h.example", k.alice)
        return World(server, VerifyAnswer(server), userId, kit.qrPayload)
    }

    private fun phone(platform: AppPlatform, w: World): Phone {
        val transport = BearerTransport(mapOf(w.server.origin to w.wire))
        val a = EngineAppApi(
            AppEngine(platform, "phone", transport, MemoryDeviceState(), MemoryDeviceState(), base, { w.server.now }, baked = null,
                storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also {
            it.linkPollMs = Long.MAX_VALUE
            it.start()
        }
        return Phone(a, transport)
    }

    /** The kit scanned on [p], through its Trust Gate, confirmed: the answer to the verify. */
    private suspend fun confirmTheKit(p: Phone, w: World): KitRecoverResult {
        val a = p.app
        a.entry.openSignIn(k.at(a))
        a.entry.openForgot(k.at(a))
        a.entry.openKitEntry(k.at(a))
        assertEquals(KitScanResult.DONE, a.entry.submitKit(k.at(a), w.qrPayload, PayloadSource.SCANNED))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        return a.entry.confirmKitRecovery(k.at(a))
    }

    /** Refused at the verify's answer: no commit sent, no session ever made, nothing of the account kept, back where a kit is handed in. */
    private fun refusedBeforeTheCommit(what: String, p: Phone, w: World) {
        val sent = p.transport.sent
        assertTrue(sent.any { it.route == WireRoute.RECOVERY_SELF_VERIFY }, "$what: the fixture: the verify was sent")
        assertTrue(sent.none { it.route == WireRoute.RECOVERY_SELF_COMMIT }, "$what: no commit is sent: ${sent.map { it.route }}")
        assertTrue(sent.none { it.bearer != null }, "$what: no session was made, so nothing is sent with one: ${sent.map { it.route }}")
        assertNull(p.app.keeper.session, "$what: no session kept")
        assertNull(p.app.keeper.established, "$what: no key of the account kept")
        assertNull(p.app.keeper.knownIdentity(w.userId), "$what: no identity record kept")
        k.at<EntryScreen.KitEntry>(p.app)
    }

    @Test fun aRoleOnlyOperatorIsRefusedAtTheVerifyAnswer_beforeTheKitOpensAnything_andNoCommitIsSent() = runBlocking<Unit> {
        for (platform in listOf(AppPlatform.ANDROID, AppPlatform.IOS)) {
            val w = world()
            // The answer names the account as operator; no card does. Its kit-wrapped keys are spoiled: an unwrap would fail.
            w.wire.role = "operator"
            w.wire.damaged = true
            val p = phone(platform, w)
            assertEquals(KitRecoverResult.OPERATOR_NEEDS_COMPUTER, confirmTheKit(p, w), "$platform: refused at the answer, before any unwrap")
            refusedBeforeTheCommit("$platform", p, w)
            p.app.close()
        }
    }

    @Test fun anOperatorTheVerifiedCardNamesIsRefusedBeforeTheCommit_whereTheAnswerCarriesNoRole() = runBlocking<Unit> {
        for (platform in listOf(AppPlatform.ANDROID, AppPlatform.IOS)) {
            val w = world()
            val s = w.server
            // Card 1 names alice as the operator; the verify's answer carries no role, as a server's from before the field.
            s.cards += InstanceCard.sign(
                base, s.operatorSign,
                CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(base, s.cards.last()), s.origin, "Home", s.kind,
                    w.userId, Bytes.toB64(base.signKeypairFromSeed(ByteArray(32) { 9 }).publicKey), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
            )
            val p = phone(platform, w)
            assertEquals(KitRecoverResult.OPERATOR_NEEDS_COMPUTER, confirmTheKit(p, w), "$platform: refused by the card, before the commit")
            refusedBeforeTheCommit("$platform", p, w)
            p.app.close()
        }
    }

    @Test fun aMemberIsUnchanged_control() = runBlocking<Unit> {
        for (platform in listOf(AppPlatform.ANDROID, AppPlatform.IOS)) {
            val w = world()
            w.wire.role = "member"
            val p = phone(platform, w)
            assertEquals(KitRecoverResult.DONE, confirmTheKit(p, w), "$platform: a member's kit is taken")
            assertEquals(ReplacePasswordResult.DONE, p.app.entry.chooseReplacementPassword(k.at(p.app), "a brand new Master password 7"), "$platform")
            assertTrue(p.transport.sent.any { it.route == WireRoute.RECOVERY_SELF_COMMIT }, "$platform: the commit was sent")
            p.app.close()
        }
    }

    @Test fun aServerWithoutTheFieldKeepsTheAfterCommitCheck_withTheOutcomeOfThePasswordInForce() = runBlocking<Unit> {
        for (platform in listOf(AppPlatform.ANDROID, AppPlatform.IOS)) {
            val w = world()
            // Only the commit's own session names the account as operator: no role in the verify's answer, no card.
            w.server.operatorUserId = w.userId
            val p = phone(platform, w)
            assertEquals(KitRecoverResult.DONE, confirmTheKit(p, w), "$platform: nothing names the account before the commit")
            val answer = p.app.entry.chooseReplacementPassword(k.at(p.app), "a brand new Master password 7")
            assertEquals(ReplacePasswordResult.OPERATOR_NEEDS_COMPUTER, answer, "$platform: the after-commit outcome: the new password is in force")
            val sent = p.transport.sent
            val commit = sent.indexOfLast { it.route == WireRoute.RECOVERY_SELF_COMMIT }
            assertTrue(commit >= 0, "$platform: the commit was sent")
            val after = sent.drop(commit + 1)
            assertTrue(after.any { it.route == WireRoute.LOGOUT || it.route == WireRoute.END_SESSION }, "$platform: its session is ended: ${after.map { it.route }}")
            assertNull(p.app.keeper.session, "$platform: no session kept")
            assertNull(p.app.keeper.knownIdentity(w.userId), "$platform: no identity record kept")
            k.at<EntryScreen.FirstRun>(p.app)
            p.app.close()
        }
    }
}
