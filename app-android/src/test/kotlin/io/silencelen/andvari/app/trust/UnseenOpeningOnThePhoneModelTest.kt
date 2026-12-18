package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.autofill.ContentFill
import io.silencelen.andvari.app.autofill.overlayQuickUnlock
import io.silencelen.andvari.app.autofill.overlayUnlock
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.client.session.Clocks
import io.silencelen.andvari.core.client.session.KeyWrapOpen
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.KeyWrapPrepared
import io.silencelen.andvari.core.client.session.PlatformKeyWrap
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.client.autofill.FillTarget
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The phone's own [TrustModel] over the real engine, its copy in memory (the server's policy forbids one): an import cut
 * by the server's end of the session, then a sign-in whose own opening a second end closes while the model follows the
 * snapshots (it reads the content on every unlocked one). The next opening that stays tells what was not saved, once,
 * with true counts, and what was kept is sent once: the model's reading of the content marks nothing as seen.
 *
 * The autofill window unlocks the same session with an unlock of its own ([overlayUnlock]) and shows no line: the opening
 * it makes does not count as seen, so a line it took goes back when it closes, and the app's own next opening tells it.
 */
class UnseenOpeningOnThePhoneModelTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"

    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    /** One account's item plane; [afterSync] and [onPush] are the hooks of the road. */
    private class Server(val instance: FakeInstance) : WireClient by instance {
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L
        var afterSync: (() -> Unit)? = null
        var onPush: (() -> WireResult<Nothing>?)? = null
        val pushedIds = ArrayList<String>()
        var forbid = false

        /** The next request on this route waits until [hold] completes. */
        var holdAt: WireRoute? = null
        val hold = CompletableDeferred<Unit>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            if (holdAt != null && route == holdAt) {
                holdAt = null
                hold.await()
            }
            val user = instance.accounts.values.firstOrNull()?.userId
            fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
            return when (route) {
                WireRoute.CLIENT_POLICY -> if (forbid) ok(policy()) else instance.call(route, pathParams, query, bodyJson, authenticated, decode)
                WireRoute.ACCOUNT_STATE_GET -> {
                    val (sealed, seq) = states[user] ?: (null to 0L)
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, seq)))
                }
                WireRoute.ACCOUNT_STATE_PUT -> {
                    val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                    val seq = states[user]?.second ?: 0L
                    if (put.baseSeq != seq) return WireResult.Refused(409, WireError("stale_state", "m"))
                    states[user!!] = put.sealedState to seq + 1
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(put.sealedState, seq + 1)))
                }
                WireRoute.SYNC -> {
                    val since = query?.removePrefix("since=")?.toLongOrNull()
                    val personal = instance.accounts.values.firstOrNull()?.personalWrap?.vaultId
                    val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val served = items.values.filter { it.vaultId == personal }
                    afterSync?.let { afterSync = null; it() }
                    ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, emptyList(), served, emptyList<String>(), emptyList(), 0, 0)))
                }
                WireRoute.PUSH -> {
                    onPush?.let { hook -> onPush = null; hook()?.let { return it } }
                    val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = req.mutations.map { m ->
                        val r = rev++
                        val body = m.item
                        items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                            body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                        pushedIds += m.mutationId
                        MutationResult(m.mutationId, "applied", newItemRev = r)
                    }
                    ok(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                }
                WireRoute.VAULTS_DELETED -> ok("[]")
                WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    private val opened = ArrayList<EngineAppApi>()

    /** The model's clock ([TrustModel]'s monotonicMs), moved by the cases. */
    private val clock = LongArray(1)

    /** Every report of a notice shown ([VaultContent.noticeShown]) the model made, by token, in order. */
    private val reports = ArrayList<Long>()

    /** [api] as the model reaches it: its content records each [VaultContent.noticeShown] in [reports]. */
    private fun recording(api: AppApi): AppApi = object : AppApi by api {
        private var last: Pair<VaultContent, VaultContent>? = null

        override val content: VaultContent?
            get() {
                val raw = api.content ?: return null
                last?.let { if (it.first === raw) return it.second }
                val wrapped = object : VaultContent by raw {
                    override fun noticeShown(token: Long) {
                        reports += token
                        raw.noticeShown(token)
                    }
                }
                last = raw to wrapped
                return wrapped
            }
    }

    private fun model(api: AppApi): TrustModel =
        TrustModel(recording(api), CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { clock[0] }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }

    /** [ms] pass on the model's clock, and the app's timer ticks. */
    private fun TrustModel.pass(ms: Long) {
        clock[0] += ms
        tick()
    }

    /** The vault screens draw the content's notice ([NoticeOnShow]): its token, or null with no notice. */
    private fun TrustModel.drawNotice(): Long? = content.value?.state?.noticeToken?.also { noticeDrawn(it) }

    /** The notice on show stands ten seconds in front, then the screen is left, as for a person who read it. */
    private fun TrustModel.standsTenSeconds() {
        val token = drawNotice() ?: return
        pass(TrustModel.NOTICE_STOOD_MS)
        noticeNotDrawn(token)
    }

    private fun app(server: Server, transport: BearerTransport, platform: AppPlatform): EngineAppApi = EngineAppApi(
        AppEngine(
            platform, "Pixel", transport, MemoryDeviceState(), MemoryDeviceState(), crypto, { server.instance.now },
            baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = Files(), keepsAtRest = { true },
        ),
    ).also { opened += it }

    private inline fun <reified T : EntryScreen> AppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun register(a: AppApi, email: String) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Someone", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private suspend fun signIn(a: AppApi, server: Server, transport: BearerTransport): SignInAnswer {
        transport.expired.clear()
        transport.refreshAnswer = null
        val form = when (val now = a.snapshot.entry) {
            is EntryScreen.SignIn -> now
            else -> {
                if (a.snapshot.phase == AppPhase.LOCKED) a.signInAgain(assertNotNull(a.snapshot.locked))
                a.entry.openSignIn(a.at())
                a.entry.openPasswordSignIn(a.at())
                assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), server.instance.origin))
                val gate = a.snapshot.entry
                if (gate is EntryScreen.TrustGate) {
                    assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(gate))
                    a.at<EntryScreen.SignIn>()
                } else assertIs<EntryScreen.SignIn>(gate)
            }
        }
        return a.entry.submitSignIn(form, alice, strong)
    }

    /** The session ends at the next authenticated contact: the bearer in use now is expired, and no refresh works. */
    private fun endsAtTheNextContact(transport: BearerTransport) {
        transport.sent.lastOrNull { it.bearer != null }?.bearer?.let { transport.expired += it }
        transport.refreshAnswer = { WireResult.Refused(401, WireError("refresh_reuse", "x")) }
    }

    private fun linesOf(c: VaultContent?): List<String> = c?.state?.lockCut.orEmpty().map {
        when (it.kind) {
            LockCutKind.CSV_IMPORT -> "import ${it.done}/${it.total}"
            LockCutKind.SAVE -> "save ${it.name}"
            else -> "${it.kind}"
        }
    }

    private fun csv(n: Int, prefix: String) = buildString {
        append("name,url,username,password,note\n")
        for (i in 1..n) append("$prefix$i,https://$prefix$i.test,u$i,pw$i,\n")
    }.encodeToByteArray()

    /**
     * The model follows the snapshot on show while the second end's request is out, as its collector does on the main
     * thread in the app (the bed drives [TrustModel.onSnapshot] there itself: its Unconfined collector inside runBlocking
     * is queued and would run late).
     */
    private fun road(atPush: Boolean, held: Boolean = false) = try {
        require(!(held && atPush)) { "the held road ends at the opening's sync" }
        runBlocking<Unit> {
            val server = Server(FakeInstance(crypto))
            val pc = BearerTransport(mapOf(server.instance.origin to server))
            val computer = app(server, pc, AppPlatform.WINDOWS)
            computer.start()
            register(computer, alice)
            server.forbid = true
            val transport = BearerTransport(mapOf(server.instance.origin to server))
            val api = app(server, transport, AppPlatform.ANDROID)
            val m = model(api)
            assertEquals(SignInAnswer.DONE, signIn(api, server, transport))
            api.lock()
            assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
            m.onSnapshot(api.snapshot)
            val c0 = assertNotNull(m.content.value, "bed: the model holds the opening")
            assertEquals(ActionResult.Ok, c0.refresh())
            // The end at the import's first batch: 200 kept, 1 not saved.
            assertEquals(ActionResult.Ok, c0.importCsv(csv(201, "I")))
            server.afterSync = { endsAtTheNextContact(transport) }
            assertEquals(ActionResult.NotDone(null), c0.confirmImport())
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "bed: ended")
            m.onSnapshot(api.snapshot)
            var heldAtRequest = false
            val start = server.pushedIds.size
            if (!held) {
                val follow = {
                    m.onSnapshot(api.snapshot)
                    heldAtRequest = m.content.value != null
                }
                if (atPush) server.onPush = { follow(); endsAtTheNextContact(transport); WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
                else server.afterSync = { follow(); endsAtTheNextContact(transport) }
                signIn(api, server, transport)
            } else {
                // The sign-in's step returns while its opening's first exchange is out; the screens draw the line for
                // nine seconds; then that exchange meets the end.
                server.holdAt = WireRoute.SYNC
                assertNotNull(withTimeoutOrNull(20_000) { signIn(api, server, transport) }, "bed: the step returned")
                m.onSnapshot(api.snapshot)
                heldAtRequest = m.content.value != null
                assertEquals(listOf("import 200/201"), linesOf(m.content.value), "bed: the sign-in's opening shows the line")
                val first = assertNotNull(m.drawNotice())
                m.pass(9_000)
                // The held sync answers, and the opening's next contact meets the end.
                server.afterSync = { endsAtTheNextContact(transport) }
                server.hold.complete(Unit)
                var waited = 0
                while (api.snapshot.phase == AppPhase.UNLOCKED && waited < 100) {
                    delay(10)
                    waited++
                }
                m.noticeNotDrawn(first)
                assertEquals(emptyList(), reports, "nine seconds before the end: no report")
            }
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "bed: the second end closed the sign-in's opening")
            assertEquals(true, heldAtRequest, "bed: the model held that opening's content while the request was out")
            m.onSnapshot(api.snapshot)
            // The next sign-in that stays.
            assertEquals(SignInAnswer.DONE, signIn(api, server, transport))
            m.onSnapshot(api.snapshot)
            assertEquals(listOf("import 200/201"), linesOf(m.content.value), "told at the next opening that stays, with true counts")
            m.standsTenSeconds()
            assertEquals(1, reports.size, "reported once it stood ten seconds")
            runCatching { m.content.value?.refresh() }
            api.lock()
            m.onSnapshot(api.snapshot)
            assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
            m.onSnapshot(api.snapshot)
            assertEquals(emptyList(), linesOf(m.content.value), "told once")
            runCatching { m.content.value?.refresh() }
            assertEquals(200, server.pushedIds.size - start, "the 200 kept are sent")
            assertEquals(200, server.pushedIds.drop(start).toSet().size, "each once")
        }
    } finally {
        opened.forEach { runCatching { it.close() } }
        opened.clear()
    }

    @Test fun theModelFollowingTheSignInsOpeningDoesNotLoseTheLineWhenTheEndComesAfterItsSync() = road(atPush = false)
    @Test fun theModelFollowingTheSignInsOpeningDoesNotLoseTheLineWhenTheEndComesAtItsPush() = road(atPush = true)
    @Test fun aLineDrawnNineSecondsBeforeTheEndAtTheOpeningsSyncIsToldAgainThenOnce() = road(atPush = false, held = true)

    // ---- The autofill window's unlock: its opening shows no line, so it does not count as seen ----

    private class Phone(val server: Server, val api: EngineAppApi, val model: TrustModel, val fastUnlocks: IntArray, val pushedBeforeTheCut: Int)

    /** The phone's engine, counting the calls of the fast unlock ([io.silencelen.andvari.core.app.FastUnlock]). */
    private fun phoneEngine(server: Server, transport: BearerTransport, fastUnlocks: IntArray, quick: Boolean = false): EngineAppApi = object : EngineAppApi(
        AppEngine(
            AppPlatform.ANDROID, "Pixel", transport, MemoryDeviceState(), MemoryDeviceState(), crypto, { server.instance.now },
            baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            keyWrap = if (quick) Biometric() else null, clocks = if (quick) StillClocks(server.instance.now) else null,
            cacheFiles = Files(), keepsAtRest = { true },
        ),
    ) {
        override suspend fun unlockPuttingOffReKey(screen: LockedScreen, password: String): VaultUnlockResult {
            fastUnlocks[0]++
            return super.unlockPuttingOffReKey(screen, password)
        }
    }.also { opened += it }

    /**
     * Alice on a phone whose server forbids a copy, the vault open by the app's unlock, and an import of 201 rows cut short
     * by a lock at its first batch's push, before the server applied it: 200 kept, 1 not saved. Then [course].
     */
    private fun withAnImportCutByALock(quick: Boolean = false, course: suspend Phone.() -> Unit) = try {
        runBlocking<Unit> {
            val server = Server(FakeInstance(crypto))
            val computer = app(server, BearerTransport(mapOf(server.instance.origin to server)), AppPlatform.WINDOWS)
            computer.start()
            register(computer, alice)
            // Quick unlock keeps a key at rest, which a policy that forbids a copy does not allow.
            server.forbid = !quick
            val transport = BearerTransport(mapOf(server.instance.origin to server))
            val fast = IntArray(1)
            val api = phoneEngine(server, transport, fast, quick)
            val m = model(api)
            assertEquals(SignInAnswer.DONE, signIn(api, server, transport))
            if (quick) assertEquals(QuickEnrolResult.DONE, api.settings.turnOnQuickUnlock(assertNotNull(api.snapshot.account).quickUnlock), "bed: quick unlock on")
            api.lock()
            assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
            m.onSnapshot(api.snapshot)
            val c0 = assertNotNull(m.content.value, "bed: the model holds the opening")
            assertEquals(ActionResult.Ok, c0.refresh())
            assertEquals(ActionResult.Ok, c0.importCsv(csv(201, "I")))
            val start = server.pushedIds.size
            server.onPush = { api.lock(); WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
            runCatching { c0.confirmImport() }
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "bed: the lock cut the import")
            m.onSnapshot(api.snapshot)
            Phone(server, api, m, fast, start).course()
        }
    } finally {
        opened.forEach { runCatching { it.close() } }
        opened.clear()
    }

    private fun Phone.lock() {
        api.lock()
        model.onSnapshot(api.snapshot)
    }

    /** The app's own unlock: what its screens show of the cut at that opening, standing there ten seconds. */
    private suspend fun Phone.appUnlock(): List<String> {
        val shown = appUnlockShowing()
        model.standsTenSeconds()
        runCatching { model.content.value?.refresh() }
        return shown
    }

    /** The app's own unlock: what its screens show of the cut at that opening, the moment it opens. */
    private suspend fun Phone.appUnlockShowing(): List<String> {
        assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
        model.onSnapshot(api.snapshot)
        return linesOf(model.content.value)
    }

    /**
     * The autofill window's unlock with the master password, and a fill from the open content as that window makes one:
     * what that opening's content holds of the cut (the window shows none of it).
     */
    private suspend fun Phone.fillUnlockAndFill(): List<String> {
        assertEquals(VaultUnlockResult.DONE, overlayUnlock(api, assertNotNull(api.snapshot.locked), strong, null))
        model.onSnapshot(api.snapshot)
        val c = assertNotNull(model.content.value, "bed: the window's opening is open")
        // The window waits for the opening's first sync, bounded; it refreshes nothing itself.
        io.silencelen.andvari.app.autofill.ContentFillSession.ready(c)
        val held = linesOf(c)
        val offers = ContentFill.offersFor(c, listOf(FillTarget(webHost = "i1.test", packageName = "com.android.chrome")), listOf("i1.test"), cards = false)
        answerTheFillsAsk(offers.first().itemId)
        assertNotNull(ContentFill.release(c, offers.first().itemId), "bed: a kept row is filled")
        return held
    }

    /**
     * A fill on the phone is asked first: the FILL ask for [itemId], answered with the master password as the app's ask
     * takes it. Its yes opens the grace in which the window's release reads the login.
     */
    private fun Phone.answerTheFillsAsk(itemId: String) {
        api.requestSecret(itemId, SecretField.PASSWORD, SecretUse.FILL) {}
        val ask = assertIs<AskState.Asking>(api.snapshot.ask, "bed: the fill is asked")
        if (ask.method == AskMethod.BIOMETRIC) api.useMasterPasswordForAsk()
        api.answerAskWithPassword(strong.toCharArray())
        assertNull(api.snapshot.ask, "bed: the yes took the ask away")
    }

    private fun Phone.keptSentOnce() {
        val sent = server.pushedIds.drop(pushedBeforeTheCut)
        assertEquals(200, sent.size, "the 200 kept are sent")
        assertEquals(200, sent.toSet().size, "each once")
        assertEquals(0, fastUnlocks[0], "the window's unlock on the engine is the unlock for filling, never the fast unlock")
    }

    @Test fun anUnlockForFillingAndAFillThenALockLeaveTheLineForTheAppsOwnUnlock() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), fillUnlockAndFill(), "bed: the window's opening took the line")
        lock()
        assertEquals(listOf("import 200/201"), appUnlock(), "told at the app's own next opening, with true counts")
        lock()
        assertEquals(emptyList(), appUnlock(), "told once")
        keptSentOnce()
    }

    @Test fun twoFillsInARowLeaveOneLineWithItsTrueCounts() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), fillUnlockAndFill(), "bed: the first fill's opening took the line")
        lock()
        assertEquals(listOf("import 200/201"), fillUnlockAndFill(), "the second fill's opening holds the same line, not doubled")
        lock()
        assertEquals(listOf("import 200/201"), appUnlock(), "told at the app's own opening, with true counts")
        lock()
        assertEquals(emptyList(), appUnlock(), "told once")
        keptSentOnce()
    }

    @Test fun aLineToldAtTheAppsUnlockIsNotTakenAgainByALaterUnlockForFilling() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), appUnlock(), "told at the app's unlock")
        lock()
        assertEquals(emptyList(), fillUnlockAndFill(), "the window's opening takes nothing")
        lock()
        assertEquals(emptyList(), appUnlock(), "nor is it told again")
        keptSentOnce()
    }

    /**
     * The person opens andvari after a fill while the window's opening stays open: the app's screens show the line on
     * that content, which still counts as unseen (no step of the app made it). After a lock the app's next unlock tells it
     * a second time with the same counts, never doubled; then never again.
     */
    @Test fun theAppComingToTheFrontOnTheFillsOpeningShowsTheLineAndItsNextUnlockTellsItWithTheSameCounts() = withAnImportCutByALock {
        fillUnlockAndFill()
        model.openedAsTheApp()
        model.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "bed: the app came to the front on the same opening")
        assertEquals(listOf("import 200/201"), linesOf(model.content.value), "the app's screens show the line")
        lock()
        assertEquals(listOf("import 200/201"), appUnlock(), "told again at the app's unlock, with the same counts")
        lock()
        assertEquals(emptyList(), appUnlock(), "and then never again")
        keptSentOnce()
    }

    // ---- The autofill window's quick unlock: its opening shows no line either ----

    /** A strong biometric that always consents: a key per slot in memory, sealing by XOR with it. */
    private class Biometric : PlatformKeyWrap {
        private val keys = HashMap<String, ByteArray>()

        override fun strongBiometric(): Boolean = true

        override suspend fun prepare(slot: String, aad: ByteArray): KeyWrapPrepare {
            val key = ByteArray(32) { (it * 7 + slot.length + 3).toByte() }
            keys[slot] = key
            return KeyWrapPrepare.Prepared(object : KeyWrapPrepared {
                private var used = false

                override fun seal(secret: ByteArray): ByteArray? {
                    if (used) return null
                    used = true
                    return ByteArray(secret.size) { (secret[it].toInt() xor key[it % key.size].toInt()).toByte() }
                }

                override fun discard() {
                    used = true
                }
            })
        }

        override suspend fun open(slot: String, sealed: ByteArray, aad: ByteArray): KeyWrapOpen {
            val key = keys[slot] ?: return KeyWrapOpen.Invalidated
            return KeyWrapOpen.Opened(ByteArray(sealed.size) { (sealed[it].toInt() xor key[it % key.size].toInt()).toByte() })
        }

        override fun destroy(slot: String) {
            keys.remove(slot)
        }
    }

    /** Clocks that stand still: the master password typed in the bed stays recent. */
    private class StillClocks(private val wall: Long) : Clocks {
        override fun wallMs(): Long = wall
        override fun monotonicMs(): Long = 5_000_000L
        override fun bootId(): String? = "boot-1"
    }

    /** The autofill window's quick unlock ([overlayQuickUnlock]) and a fill, as [fillUnlockAndFill] makes them. */
    private suspend fun Phone.quickFill(): List<String> {
        assertEquals(QuickUnlockResult.DONE, overlayQuickUnlock(api, assertNotNull(api.snapshot.locked), null))
        model.onSnapshot(api.snapshot)
        val c = assertNotNull(model.content.value, "bed: the window's opening is open")
        io.silencelen.andvari.app.autofill.ContentFillSession.ready(c)
        val held = linesOf(c)
        val offers = ContentFill.offersFor(c, listOf(FillTarget(webHost = "i1.test", packageName = "com.android.chrome")), listOf("i1.test"), cards = false)
        answerTheFillsAsk(offers.first().itemId)
        assertNotNull(ContentFill.release(c, offers.first().itemId), "bed: a kept row is filled")
        return held
    }

    /** The quick unlock on the app's own lock screen: what its screens show of the cut at that opening. */
    private suspend fun Phone.appQuickUnlock(): List<String> {
        assertEquals(QuickUnlockResult.DONE, api.quickUnlock(assertNotNull(api.snapshot.locked)))
        model.onSnapshot(api.snapshot)
        val shown = linesOf(model.content.value)
        model.standsTenSeconds()
        runCatching { model.content.value?.refresh() }
        return shown
    }

    @Test fun aQuickUnlockForFillingAndAFillThenALockLeaveTheLineForTheAppsOwnUnlock() = withAnImportCutByALock(quick = true) {
        assertEquals(listOf("import 200/201"), quickFill(), "bed: the window's opening took the line")
        lock()
        assertEquals(listOf("import 200/201"), appUnlock(), "told at the app's own next opening, with true counts")
        lock()
        assertEquals(emptyList(), appUnlock(), "told once")
        keptSentOnce()
    }

    @Test fun aQuickUnlockForFillingLeavesTheLineForTheAppsOwnQuickUnlock() = withAnImportCutByALock(quick = true) {
        assertEquals(listOf("import 200/201"), quickFill(), "bed: the window's opening took the line")
        lock()
        assertEquals(listOf("import 200/201"), appQuickUnlock(), "told at the app's own quick unlock, with true counts")
        lock()
        assertEquals(emptyList(), appQuickUnlock(), "told once")
        keptSentOnce()
    }

    @Test fun aLineToldAtTheAppsQuickUnlockIsNotTakenAgainByALaterQuickUnlockForFilling() = withAnImportCutByALock(quick = true) {
        assertEquals(listOf("import 200/201"), appQuickUnlock(), "told at the app's quick unlock")
        lock()
        assertEquals(emptyList(), quickFill(), "the window's opening takes nothing")
        lock()
        assertEquals(emptyList(), appUnlock(), "nor is it told again")
        keptSentOnce()
    }

    @Test fun twoQuickFillsInARowLeaveOneLineWithItsTrueCounts() = withAnImportCutByALock(quick = true) {
        assertEquals(listOf("import 200/201"), quickFill(), "bed: the first fill's opening took the line")
        lock()
        assertEquals(listOf("import 200/201"), quickFill(), "the second fill's opening holds the same line, not doubled")
        lock()
        assertEquals(listOf("import 200/201"), appUnlock(), "told at the app's own opening, with true counts")
        lock()
        assertEquals(emptyList(), appUnlock(), "told once")
        keptSentOnce()
    }

    @Test fun theAppComingToTheFrontOnTheQuickFillsOpeningShowsTheLineAndItsNextUnlockTellsItWithTheSameCounts() = withAnImportCutByALock(quick = true) {
        quickFill()
        model.openedAsTheApp()
        model.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "bed: the app came to the front on the same opening")
        assertEquals(listOf("import 200/201"), linesOf(model.content.value), "the app's screens show the line")
        lock()
        assertEquals(listOf("import 200/201"), appUnlock(), "told again at the app's unlock, with the same counts")
        lock()
        assertEquals(emptyList(), appUnlock(), "and then never again")
        keptSentOnce()
    }

    /** An app interface without the filling unlocks: the window's quick unlock is the app's own, which counts as seen. */
    @Test fun onAnApiWithoutTheUnlockForFillingTheWindowsQuickUnlockIsTheAppsOwn() = withAnImportCutByALock(quick = true) {
        val asked = IntArray(1)
        val plain = object : AppApi by api {
            override suspend fun quickUnlock(screen: LockedScreen): QuickUnlockResult {
                asked[0]++
                return api.quickUnlock(screen)
            }
        }
        assertEquals(QuickUnlockResult.DONE, overlayQuickUnlock(plain, assertNotNull(api.snapshot.locked), null))
        assertEquals(1, asked[0], "the app's quick unlock, once")
        model.onSnapshot(api.snapshot)
        assertEquals(listOf("import 200/201"), linesOf(model.content.value), "its opening took the line")
        lock()
        // The window draws no line, so nothing was reported: the app's next opening tells it, then never again.
        assertEquals(listOf("import 200/201"), appUnlock(), "told at the app's next unlock, with the same counts")
        lock()
        assertEquals(emptyList(), appUnlock(), "told once")
        keptSentOnce()
    }

    // ---- The notice counts as told once it stood ten seconds on the screen, in front ----

    @Test fun underTenSecondsThenALockTellsItAgainAndNineSecondsTwiceIsNoReport() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), appUnlockShowing(), "told at the app's unlock")
        val a = assertNotNull(model.drawNotice())
        model.pass(9_000)
        lock()
        model.noticeNotDrawn(a)
        assertEquals(emptyList(), reports, "nine seconds, then a lock: no report")
        assertEquals(listOf("import 200/201"), appUnlockShowing(), "told again at the next unlock, with the same counts")
        val b = assertNotNull(model.drawNotice())
        model.pass(9_000)
        model.noticeNotDrawn(b)
        model.pass(1_000)
        model.noticeDrawn(b)
        model.pass(9_000)
        assertEquals(emptyList(), reports, "nine seconds twice is no report")
        model.noticeNotDrawn(b)
        lock()
        assertEquals(listOf("import 200/201"), appUnlock(), "told again, with the same counts")
        assertEquals(1, reports.size, "reported once it stood ten seconds")
        lock()
        assertEquals(emptyList(), appUnlock(), "then told once")
        keptSentOnce()
    }

    @Test fun theAppLeavingTheFrontWithinTenSecondsReportsNothingAndItsReturnCountsAnew() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), appUnlockShowing(), "told at the app's unlock")
        val a = assertNotNull(model.drawNotice())
        model.pass(5_000)
        model.wentAway()
        model.pass(10_000)
        assertEquals(emptyList(), reports, "the app left the front: no report")
        // Drawn again while away (the screen composed behind): nothing counts while the app is not in front.
        model.noticeNotDrawn(a)
        model.noticeDrawn(a)
        model.pass(10_000)
        assertEquals(emptyList(), reports, "nothing counts while away")
        model.returnedToForeground()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "bed: the return did not lock")
        model.pass(9_000)
        assertEquals(emptyList(), reports, "back in front, the count starts anew")
        model.pass(1_000)
        assertEquals(listOf(a), reports, "after its own ten seconds in front")
        model.noticeNotDrawn(a)
        lock()
        assertEquals(emptyList(), appUnlock(), "told once")
        keptSentOnce()
    }

    /** A second notice replaces the first within its ten seconds (here the "Synced." of a refresh: a new token). */
    @Test fun aNoticeReplacedWithinTenSecondsIsNeverReportedAndTheNewOneCountsItsOwnTen() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), appUnlockShowing(), "told at the app's unlock")
        val a = assertNotNull(model.drawNotice())
        model.pass(5_000)
        runCatching { model.content.value?.refresh() }
        val b = assertNotNull(model.content.value?.state?.noticeToken, "bed: the refresh says a notice")
        assertNotEquals(a, b, "bed: a new token")
        // The app's timer ticks before the screen has drawn the new notice.
        model.pass(5_000)
        assertEquals(emptyList(), reports, "the first token is never reported")
        // The screen draws the new notice before it lets the first one go.
        model.noticeDrawn(b)
        model.pass(5_000)
        model.noticeNotDrawn(a)
        assertEquals(emptyList(), reports, "the new one counts from its own start")
        model.pass(5_000)
        assertEquals(listOf(b), reports, "the new one after its own ten seconds")
        model.noticeNotDrawn(b)
        lock()
        assertEquals(listOf("import 200/201"), appUnlock(), "the first notice's line is told again, with the same counts")
        lock()
        assertEquals(emptyList(), appUnlock(), "then once")
        keptSentOnce()
    }

    /**
     * The notice is drawn above every vault screen (the list, an item, an editor, the trash, health): Settings and the
     * other signed-in pages do not draw it, and leaving for one ends the showing.
     */
    @Test fun leavingTheScreenThatDrawsTheNoticeWithinTenSecondsReportsNothing() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), appUnlockShowing(), "told at the app's unlock")
        val a = assertNotNull(model.drawNotice())
        model.pass(5_000)
        model.noticeNotDrawn(a)
        model.pass(10_000)
        assertEquals(emptyList(), reports, "the screen was left: no report")
        model.noticeDrawn(a)
        model.pass(9_000)
        assertEquals(emptyList(), reports, "back on it, the count starts anew")
        model.pass(1_000)
        assertEquals(listOf(a), reports, "after its own ten seconds")
        model.noticeNotDrawn(a)
        lock()
        assertEquals(emptyList(), appUnlock(), "told once")
        keptSentOnce()
    }

    @Test fun aNoticeIsReportedOncePerTokenWhateverDrawsItAgain() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), appUnlockShowing(), "told at the app's unlock")
        val a = assertNotNull(model.drawNotice())
        // A second frame draws it too, and lets it go before the ten seconds: the first one still counts.
        model.noticeDrawn(a)
        model.pass(5_000)
        model.noticeNotDrawn(a)
        model.pass(5_000)
        assertEquals(listOf(a), reports, "reported after ten seconds")
        model.pass(1_000)
        model.pass(10_000)
        // The screen drawn again (a recreated window, the screen left and come back to).
        model.noticeNotDrawn(a)
        model.noticeDrawn(a)
        model.pass(10_000)
        model.pass(10_000)
        assertEquals(listOf(a), reports, "one report per token")
        model.noticeNotDrawn(a)
        lock()
        assertEquals(emptyList(), appUnlock(), "told once")
        keptSentOnce()
    }

    @Test fun aSecondPlaceDrawingTheSameTokenKeepsTheCount() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), appUnlockShowing(), "told at the app's unlock")
        val a = assertNotNull(model.drawNotice())
        model.pass(6_000)
        // A second place draws the same notice, and lets it go: the first place still stands, its count unbroken.
        model.noticeDrawn(a)
        model.pass(1_000)
        model.noticeNotDrawn(a)
        model.pass(3_000)
        assertEquals(listOf(a), reports, "ten seconds on the screen in a row: reported")
        model.noticeNotDrawn(a)
        lock()
        assertEquals(emptyList(), appUnlock(), "told once")
        keptSentOnce()
    }

    @Test fun aFillsWindowReportsNothingAndTheAppThenReportsAfterTenSeconds() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), fillUnlockAndFill(), "bed: the window's opening took the line")
        // The window's own timer ticks; it draws no notice.
        model.pass(10_000)
        model.pass(10_000)
        assertEquals(emptyList(), reports, "the fill's window reports nothing")
        model.openedAsTheApp()
        model.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "bed: the app came to the front on the same opening")
        assertEquals(listOf("import 200/201"), linesOf(model.content.value), "the app's screens show the line")
        model.standsTenSeconds()
        assertEquals(1, reports.size, "the app reports it after ten seconds")
        lock()
        assertEquals(emptyList(), appUnlock(), "told once")
        keptSentOnce()
    }
}
