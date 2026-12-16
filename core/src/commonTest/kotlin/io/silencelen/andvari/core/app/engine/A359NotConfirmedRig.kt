package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.RecoveryKeys
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountRecoveryPut
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.InstanceKind
import kotlinx.coroutines.Dispatchers
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * The server in front of [inner] that the second device talks to: it logs every request (route and body) before
 * anything else, may answer a route itself ([answer]), and may first hand that request on so it lands at the server
 * while the device gets no answer ([landFirst]). [onSend] runs as each request leaves, so a test can read the screen at
 * that moment.
 */
internal class A359Front(private val inner: FakeInstance) : WireClient by inner {
    val log = ArrayList<Pair<WireRoute, String?>>()
    var answer: (WireRoute) -> (WireResult<Nothing>?) = { null }
    var landFirst = false
    var onSend: (WireRoute) -> Unit = {}

    override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
        sent(route, pathParams, query, bodyJson, null, authenticated, decode)

    override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
        sent(route, pathParams, query, bodyJson, proof, authenticated, decode)

    private suspend fun <T> sent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
        log += route to bodyJson
        onSend(route)
        val mine = answer(route)
        if (mine != null) {
            if (landFirst) inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            return mine
        }
        return inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
    }
}

/**
 * One server and its devices. Device A signs up (the sign-up writes a readable `private` record); the test then makes
 * the account state the server holds carry no record, or one this build cannot read ([serveRecovery], sealed with A's
 * own key, as another build or a failed sign-up write would leave it), and says what escrow the server holds
 * ([escrowHeld]). Device B then signs in with the password through [front], holding no copy of its own and no mirror:
 * what B shows comes from the account state alone.
 */
internal class A359Rig(kind: InstanceKind = InstanceKind.PRIVATE, val withKey: Boolean = true) {
    val crypto = createCryptoProvider()
    val strong = listOf("correct", "horse", "Battery", "9", "staple").joinToString(" ")
    val wrong = strong.reversed()
    private val recovery = crypto.boxKeypairFromSeed(ByteArray(32) { 2 })
    private val recoveryKem = RecoveryKeys.kemFromSeed(crypto, ByteArray(32) { 2 })
    val fp: String = Escrow.recoveryFingerprint(crypto, recovery.publicKey, recoveryKem.publicKey)
    val s: FakeInstance =
        (if (withKey) FakeInstance(crypto, kind = kind, recoveryFp = fp) else FakeInstance(crypto, kind = kind)).also {
            if (withKey) {
                it.recoveryPub = recovery.publicKey
                it.recoveryKem = recoveryKem.publicKey
            }
        }
    val front = A359Front(s)

    fun app(client: WireClient): EngineAppApi = EngineAppApi(
        AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(s.origin to client)), MemoryDeviceState(), MemoryDeviceState(), crypto,
            { s.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
    ).also {
        it.linksFlow.answersPollMs = Long.MAX_VALUE
        it.start()
    }

    inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** Device A: the sign-up, its kit confirmed, the vault open. */
    suspend fun signUp(): EngineAppApi {
        val a = app(s)
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "alice@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        return a
    }

    /** Device B: a password sign-in through [front], with nothing of the account kept on it before. */
    suspend fun signIn(): EngineAppApi {
        val b = app(front)
        b.entry.openSignIn(b.at())
        b.entry.openPasswordSignIn(b.at())
        assertEquals(ServerResult.DONE, b.entry.chooseOwnServer(b.at(), s.origin))
        (b.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, b.entry.confirmTrustGate(it)) }
        assertEquals(SignInAnswer.DONE, b.entry.submitSignIn(b.at(), "alice@example.com", strong))
        assertEquals(AppPhase.UNLOCKED, b.snapshot.phase)
        return b
    }

    fun account(): FakeInstance.Account = s.accounts.values.single()

    /** What the server holds besides the account state: an escrow (sealed at the registration, say) or none. */
    fun escrowHeld(held: Boolean) {
        val acct = account()
        acct.posture = if (held) "operator" else "private"
        acct.escrowFp = if (held) fp else null
    }

    /**
     * The account state the server holds, re-sealed with A's key: its recovery record removed, then [raw] (the whole
     * `recovery` value as compact JSON) put in its place, or nothing when [raw] is null. [had] is how many readable
     * records the held state must carry before (1 after the sign-up's own write; 0 once one was removed).
     */
    fun serveRecovery(a: EngineAppApi, raw: String?, had: Int = 1) {
        val est = assertNotNull(a.keeper.established)
        val acct = account()
        val text = est.account.uvk.use { k -> Envelope.openB64(crypto, k, assertNotNull(acct.sealedState), Ad.accountState(est.userId)) }.decodeToString()
        val record = Regex(",\"recovery\":\\{[^{}]*\\}")
        assertEquals(had, record.findAll(text).count(), "readable records held before: $text")
        val stripped = record.replace(text, "")
        val next = if (raw == null) stripped else stripped.dropLast(1) + ",\"recovery\":" + raw + "}"
        acct.sealedState = est.account.uvk.use { k -> Envelope.sealB64(crypto, k, next.encodeToByteArray(), Ad.accountState(est.userId)) }
        acct.stateSeq++
    }

    suspend fun open(b: EngineAppApi): RecoveryScreen {
        assertEquals(PlainResult.DONE, b.recovery.openRecovery())
        return screen(b)
    }

    fun screen(b: EngineAppApi): RecoveryScreen = assertNotNull(b.snapshot.account?.recovery)

    fun routes(from: Int): List<WireRoute> = front.log.drop(from).map { it.first }

    /** Every request after [from] that writes the recovery posture, an escrow or the account state. */
    fun recoveryWrites(from: Int): List<WireRoute> = routes(from).filter { it in WRITES }

    /** The bodies of the `PUT /account/recovery` requests sent after [from]. */
    fun recoveryPuts(from: Int): List<AccountRecoveryPut> = front.log.drop(from).filter { it.first == WireRoute.ACCOUNT_RECOVERY_PUT }
        .map { WireJson.json.decodeFromString(AccountRecoveryPut.serializer(), assertNotNull(it.second)) }

    companion object {
        val WRITES = setOf(
            WireRoute.ACCOUNT_RECOVERY_PUT, WireRoute.ESCROW_SELF, WireRoute.ACCOUNT_STATE_PUT,
            WireRoute.RECOVERY_SELF_SETUP, WireRoute.RECOVERY_SELF_COMMIT, WireRoute.RECOVERY_SELF_CONFIRM,
        )

        /** The failures a write can meet: refused, unanswered, and `409 stale_state`. */
        val FAILURES: List<Pair<String, WireResult<Nothing>>> = listOf(
            "refused" to WireResult.Refused(400, WireError("invalid_request", "m")),
            "unanswered" to WireResult.NoAnswer(NoAnswerKind.TIMEOUT),
            "409 stale_state" to WireResult.Refused(409, WireError(WireErrors.STALE_STATE, "m")),
        )

        /** Recovery values this build cannot read (the shapes of the unreadable-record tests), ASCII. */
        val HEX = "ab".repeat(32)
        val UNREADABLE: List<Pair<String, String>> = listOf(
            "a posture of a newer build" to "{\"posture\":\"org\",\"fp\":\"$HEX\",\"at\":5}",
            "operator without fp" to "{\"posture\":\"operator\",\"at\":5}",
            "operator with an fp of 63 hex" to "{\"posture\":\"operator\",\"fp\":\"${"a".repeat(63)}\",\"at\":5}",
            "operator with an fp that is not hex" to "{\"posture\":\"operator\",\"fp\":\"xyz\",\"at\":5}",
            "private without at" to "{\"posture\":\"private\",\"fp\":\"none\"}",
            "private with at as text" to "{\"posture\":\"private\",\"fp\":\"none\",\"at\":\"5\"}",
            "a text" to "\"org\"",
            "an array" to "[1,2]",
        )
    }
}
