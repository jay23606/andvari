package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.ItemVersionsResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * The rig of the tests of asking before showing or copying. It pins required behaviour. It uses only names that exist
 * in the code the tests were written against (with items closed in memory and the kit kept on the device); nothing in
 * it is a placeholder. Changing what it builds, or any value in [AskCanary], needs a written security review like
 * any assertion.
 */

/** The values the rig stores. Each is unique, so finding one anywhere means that secret was handed out. */
internal object AskCanary {
    const val PASSWORD = "pw-canary-Q7v2Lx9R"
    const val OLD_PASSWORD = "old-canary-K3m9Zt4W"
    const val NOTES = "note-canary-W8r4Jh2N"

    /** A base32 TOTP secret (RFC 6238's example key). */
    const val TOTP = "JBSWY3DPEHPK3PXP"
    const val CARD_NUMBER = "4242424242424242"
    const val CARD_CODE = "737"

    /** The password of a login an extension caught: a pending save. */
    const val CAUGHT = "caught-canary-P5n1Vd6S"

    /** The values that are long and unique enough to search for in any text (the card code is too short). */
    val searchable: List<String> = listOf(PASSWORD, OLD_PASSWORD, NOTES, TOTP, CARD_NUMBER, CAUGHT)
}

/**
 * The engine's `work` context, held at will: while [holding], every task sent to it waits in a queue until
 * [release]; otherwise it runs at once, in its caller (as `Dispatchers.Unconfined`). A test holds it around one call to
 * see what the engine left for later.
 */
internal class HeldWork : CoroutineDispatcher() {
    var holding = false
    private val queue = ArrayDeque<Runnable>()

    /** How many tasks wait now. */
    val waiting: Int get() = queue.size

    override fun isDispatchNeeded(context: CoroutineContext): Boolean = holding

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (holding) queue.addLast(block) else block.run()
    }

    /** Stop holding and run everything that waited, and whatever that sends on, until nothing waits. */
    fun release() {
        holding = false
        while (queue.isNotEmpty()) queue.removeFirst().run()
    }
}

/**
 * One device with the real engine over a fake server that keeps items ([RestoredStopRig.Server]), its stores kept
 * across a restart ([restart]), a monotonic clock and a wall clock the test moves ([clocks]; the engine's own wall
 * clock is the server's [FakeInstance.now], always moved with [TestClocks.wall]), and a `work` context the test can hold
 * ([work]). [platform]: ANDROID (a phone: FILL is asked) or LINUX (a computer: [EngineDesktopAppApi]). [quick]: the
 * platform has a key wrap for quick unlock ([keyWrap], one for the device, kept across a restart).
 */
internal class AskWorld(val platform: AppPlatform = AppPlatform.ANDROID, quick: Boolean = false) {
    val crypto: CryptoProvider = createCryptoProvider()
    val instance = FakeInstance(crypto)
    val server = RestoredStopRig.Server(instance)
    val files = RestoredStopRig.Files()
    val state = MemoryDeviceState()
    val secure = MemoryDeviceState()
    val records = RestoredStopRig.Records()
    val queue = InMemorySaveQueue()
    val clocks = TestClocks(wall = instance.now)
    val work = HeldWork()
    val keyWrap: TestKeyWrap? = if (quick) TestKeyWrap() else null

    lateinit var app: EngineAppApi
        private set

    /** A process of the app over this device's stores. */
    fun start(): EngineAppApi {
        server.sent.clear()
        val engine = AppEngine(
            platform, "Device", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = work,
            cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, records, queue), keyWrap = keyWrap, clocks = clocks,
        )
        app = (if (platform == AppPlatform.ANDROID || platform == AppPlatform.IOS) EngineAppApi(engine) else EngineDesktopAppApi(engine))
            .also { it.start() }
        return app
    }

    /** The app is closed and started again on the same device: memory goes, the device's stores stay. */
    fun restart(): EngineAppApi {
        app.close()
        return start()
    }

    private fun env(): RestoredStopRig.Env =
        RestoredStopRig.Env(instance, server, files, state, secure, records, queue, RestoredStopRig.Consent(), app)

    /** Sign up through the screens and confirm the first kit: the vault is open. */
    suspend fun signUp() {
        val e = env()
        with(RestoredStopRig) { e.signUp() }
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)
    }

    /** A full unlock with the master password. */
    suspend fun unlock() {
        assertEquals(AppPhase.LOCKED, app.snapshot.phase, "locked before the unlock")
        assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), RestoredStopRig.STRONG))
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)
    }

    val content: VaultContent get() = assertNotNull(app.content, "the vault's content is open")

    /** Quick unlock turned on in Settings (a world made with `quick = true`). */
    suspend fun turnOnQuickUnlock() {
        assertNotNull(keyWrap, "a world made with quick = true")
        val setting = assertNotNull(app.snapshot.account).quickUnlock
        assertEquals(QuickEnrolResult.DONE, app.settings.turnOnQuickUnlock(setting), "quick unlock is turned on")
    }

    /** A quick unlock from the lock screen, as the platform's biometric would answer it. */
    suspend fun quickUnlock(): QuickUnlockResult = app.quickUnlock(assertNotNull(app.snapshot.locked, "on the lock screen"))

    // ---- time ----

    /** Both clocks move on by [ms]. */
    fun advance(ms: Long) {
        instance.now += ms
        clocks.advance(ms)
    }

    /** Only the monotonic clock moves on: the wall clock stands still (as if the person had set it back). */
    fun advanceMonotonicOnly(ms: Long) {
        clocks.mono += ms
    }

    /** Only the wall clock moves on (as if the person had set it forward): the monotonic clock stands still. */
    fun advanceWallOnly(ms: Long) {
        instance.now += ms
        clocks.wall += ms
    }

    // ---- the ask ----

    /** The engine's ask. Today the engine does not implement it, so every test that asks is red here, by name. */
    val gate: AskAgainApi
        get() = assertNotNull(app as? AskAgainApi, "the engine does not answer the ask: EngineAppApi must implement AskAgainApi (asking before showing or copying)")

    fun asking(): AskState.Asking = assertIs<AskState.Asking>(app.snapshot.ask, "an ask is on show")

    fun noAsk(why: String = "no ask is on show") = assertNull(app.snapshot.ask, why)

    /** Wait out the rising delay the ask on show names, if any, on both clocks. */
    fun waitOutTheAsk() {
        val until = (app.snapshot.ask as? AskState.Asking)?.waitUntilMs ?: return
        if (until >= instance.now) advance(until - instance.now + 1)
    }

    /** Answer the ask on show with [password] (switching a biometric ask to the master password first). */
    fun answer(password: String) {
        val a = asking()
        if (a.method == AskMethod.BIOMETRIC) gate.useMasterPasswordForAsk()
        waitOutTheAsk()
        gate.answerAskWithPassword(password.toCharArray())
    }

    fun yes() = answer(RestoredStopRig.STRONG)

    fun wrong() = answer(WRONG)

    /** What each call back of one [AskAgainApi.requestSecret] handed over, in order. */
    class Got {
        val values = ArrayList<String?>()
        val onResult: (String?) -> Unit = { values += it }
    }

    fun request(itemId: String, field: SecretField = SecretField.PASSWORD, use: SecretUse = SecretUse.SHOW): Got =
        Got().also { gate.requestSecret(itemId, field, use, it.onResult) }

    /** Open the grace with a yes to a show of [itemId]'s password; the value comes once, after the yes. */
    fun openGrace(itemId: String) {
        val got = request(itemId)
        if (got.values.isEmpty()) yes()
        assertEquals(listOf<String?>(AskCanary.PASSWORD), got.values, "the yes hands the value over once")
        noAsk()
    }

    // ---- what the vault holds ----

    /** The items [seed] made: their ids, and the archived version of the login the server serves as its history. */
    class Seeded(val loginId: String, val cardId: String, val oldRev: Long)

    /**
     * A login "Bank" (a password, an earlier password, notes, a one-time code; its earlier version served as its
     * history) and a card "Visa" (number and code). The pending save is made by [catchALogin].
     *
     * The earlier password is written the way the vault's format writes one (spec 02 §3): a captured save that replaces
     * the password and is kept. An editor's save writes no earlier password, so it is not used for that.
     */
    suspend fun seed(): Seeded {
        val c = content
        assertEquals(ActionResult.Ok, c.saveLogin(null, bank(AskCanary.OLD_PASSWORD), null), "the login is saved")
        val loginId = c.state.items.single { it.name == "Bank" }.itemId
        assertEquals(ActionResult.Ok, c.syncQuietly())
        val first = assertNotNull(server.items.singleOrNull { it.itemId == loginId }, "the server holds the login's first version")
        keepACapturedPassword(AskCanary.PASSWORD)
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(
            ActionResult.Ok,
            c.saveCard(null, CardInput("Visa", "A Holder", AskCanary.CARD_NUMBER, "07", "2031", AskCanary.CARD_CODE, "90210", "", false), null),
            "the card is saved",
        )
        val cardId = c.state.items.single { it.name == "Visa" }.itemId
        // The server keeps the login's first version as its history, as a real server does.
        val versions = ItemVersionsResponse(loginId, listOf(ItemVersion(first.rev, assertNotNull(first.blob), first.formatVersion, instance.now)))
        server.override[WireRoute.ITEM_VERSIONS] = WireResult.Ok(WireJson.json.encodeToString(ItemVersionsResponse.serializer(), versions), 200)
        // What the roads will hand out is there (read without any secret).
        val detail = assertNotNull(c.itemDetail(loginId))
        assertTrue(detail.hasPassword && detail.hasNotes && detail.hasTotp, "the login has a password, notes and a one-time code")
        assertTrue(detail.previousPasswords >= 1, "the login has an earlier password")
        val card = assertNotNull(assertNotNull(c.itemDetail(cardId)).card)
        assertTrue(card.hasNumber && card.hasCode, "the card has a number and a code")
        return Seeded(loginId, cardId, first.rev)
    }

    private fun bank(password: String) =
        LoginInput("Bank", "me", password, listOf("https://bank.test"), AskCanary.NOTES, AskCanary.TOTP, false)

    /**
     * An extension caught [password] for "Bank" two days before the login's last change, so it is not saved by itself and
     * waits for the person; the person keeps it. The password it replaces becomes the login's earlier password. Two days
     * back, so it is older than [catchALogin]'s capture and never stands in its way.
     */
    private suspend fun keepACapturedPassword(password: String) {
        val queued = io.silencelen.andvari.core.app.SaveQueue.enqueue(
            queue, crypto, "https://bank.test", "me", password, instance.now - 2 * 86_400_000L, "safari",
        )
        assertEquals(io.silencelen.andvari.core.app.SaveQueued.QUEUED, queued, "the capture is queued (the account published its queue key)")
        assertEquals(ActionResult.Ok, content.readSaveQueue())
        val waiting = assertNotNull(content.state.pendingSaves.singleOrNull(), "the capture waits for the person").id
        assertEquals(ActionResult.Ok, content.confirmPendingSave(waiting), "the person keeps the captured password")
        assertTrue(content.state.pendingSaves.isEmpty(), "the kept capture is no longer waiting")
    }

    /**
     * An extension caught a login for "Bank" older than the login's last change, so it is not saved by itself and waits
     * for the person ([io.silencelen.andvari.core.app.content.ContentState.pendingSaves]): its id.
     */
    suspend fun catchALogin(): String {
        val queued = io.silencelen.andvari.core.app.SaveQueue.enqueue(
            queue, crypto, "https://bank.test", "me", AskCanary.CAUGHT, instance.now - 86_400_000L, "safari",
        )
        assertEquals(io.silencelen.andvari.core.app.SaveQueued.QUEUED, queued, "the capture is queued (the account published its queue key)")
        assertEquals(ActionResult.Ok, content.readSaveQueue())
        return assertNotNull(content.state.pendingSaves.firstOrNull(), "the capture waits for the person").id
    }

    companion object {
        const val WRONG = "not the master password"
        const val GRACE_MS = 30_000L
        const val LOCK_AFTER = 5
        const val BACKUP_PASSPHRASE = "correct horse battery staple"
    }
}
