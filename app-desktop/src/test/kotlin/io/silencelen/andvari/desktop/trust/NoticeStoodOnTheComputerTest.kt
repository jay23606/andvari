package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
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

/**
 * The computer reports the content's notice as shown ([VaultContent.noticeShown]) once it has stood ten seconds on the
 * screen, the window neither minimised nor hidden, and only then does a line of changes not saved count as told: the
 * computer's own [TrustModel] over the real engine, the copy in memory, on a clock the cases move. The screens tell
 * the model what they draw ([NoticeOnShow]); the model counts.
 */
class NoticeStoodOnTheComputerTest {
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

    private class Server(val instance: FakeInstance) : WireClient by instance {
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L
        var afterSync: (() -> Unit)? = null
        var onPush: (() -> WireResult<Nothing>?)? = null
        val pushedIds = ArrayList<String>()
        var holdAt: WireRoute? = null
        val hold = CompletableDeferred<Unit>()

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            if (holdAt != null && route == holdAt) {
                holdAt = null
                hold.await()
            }
            val user = instance.accounts.values.firstOrNull()?.userId
            fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
            return when (route) {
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
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun register(a: DesktopAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), alice, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Someone", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private suspend fun signIn(a: DesktopAppApi, server: Server, transport: BearerTransport): SignInAnswer {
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

    // ---- the model, its clock and what it reports ----

    /** The model's clock ([TrustModel]'s monotonic and wall clocks), moved by the cases. */
    private val clock = LongArray(1)

    /** Every report of a notice shown ([VaultContent.noticeShown]) the model made, by token, in order. */
    private val reports = ArrayList<Long>()

    /** [api] as the model reaches it: its content records each [VaultContent.noticeShown] in [reports]. */
    private fun recording(api: DesktopAppApi): DesktopAppApi = object : DesktopAppApi by api {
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

    private fun model(api: DesktopAppApi): TrustModel =
        TrustModel(recording(api), CoroutineScope(Dispatchers.Unconfined), { clock[0] }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }

    /** [ms] pass on the model's clock, with the window's tick once a second as the app's own timer makes it. */
    private fun TrustModel.pass(ms: Long) {
        repeat((ms / 1000).toInt()) {
            clock[0] += 1000
            tick()
        }
    }

    /** The vault's list draws the content's notice ([NoticeOnShow]): its token, or null with no notice. */
    private fun TrustModel.drawNotice(): Long? = content.value?.state?.noticeToken?.also { noticeDrawn(it) }

    /** The notice on show stands ten seconds, then the list is left, as for a person who read it. */
    private fun TrustModel.standsTenSeconds() {
        val token = drawNotice() ?: return
        pass(TrustModel.NOTICE_STOOD_MS)
        noticeNotDrawn(token)
    }

    private fun computer(server: Server, transport: BearerTransport): EngineDesktopAppApi = EngineDesktopAppApi(
        AppEngine(
            TrustSeam.desktopPlatform(), "test", transport, MemoryDeviceState(), MemoryDeviceState(), crypto, { server.instance.now },
            baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = Files(), keepsAtRest = { false },
        ),
    )

    private class Computer(val server: Server, val api: EngineDesktopAppApi, val model: TrustModel, val pushedBeforeTheCut: Int)

    /**
     * Alice on this computer, the vault open by an unlock, and an import of 201 rows cut short by a lock at its first
     * batch's push, before the server applied it: 200 kept, 1 not saved. Then [course].
     */
    private fun withAnImportCutByALock(course: suspend Computer.() -> Unit) = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val transport = BearerTransport(mapOf(server.instance.origin to server))
        val api = computer(server, transport)
        try {
            api.start()
            val m = model(api)
            register(api)
            m.onSnapshot(api.snapshot)
            api.lock()
            m.onSnapshot(api.snapshot)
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
            assertEquals(emptyList(), reports, "bed: nothing reported yet")
            Computer(server, api, m, start).course()
        } finally {
            runCatching { api.close() }
        }
    }

    private fun Computer.lock() {
        api.lock()
        model.onSnapshot(api.snapshot)
    }

    /** An unlock: what the list shows of the cut at that opening, the moment it opens. */
    private suspend fun Computer.unlockShowing(): List<String> {
        assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
        model.onSnapshot(api.snapshot)
        return linesOf(model.content.value)
    }

    /** An unlock whose notice stands ten seconds on the list: what the list showed of the cut. */
    private suspend fun Computer.unlockReading(): List<String> {
        val shown = unlockShowing()
        model.standsTenSeconds()
        return shown
    }

    private fun Computer.keptSentOnce() {
        val sent = server.pushedIds.drop(pushedBeforeTheCut)
        assertEquals(200, sent.size, "the 200 kept are sent")
        assertEquals(200, sent.toSet().size, "each once")
    }

    // ---- 1. an ordinary opening ----

    /** The unlock, its first exchange with the server and the sending of what waited: the line stands, then counts. */
    @Test fun anOrdinaryOpeningLetsTheLineStandTenSecondsReportsItOnceAndTheNextOpeningDoesNotTellIt() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), unlockShowing(), "told at the unlock")
        keptSentOnce()
        val a = assertNotNull(model.drawNotice(), "bed: the opening's notice has a token")
        model.pass(9_000)
        assertEquals(emptyList(), reports, "nine seconds: no report")
        assertEquals(a, model.content.value?.state?.noticeToken, "the opening did not replace its notice")
        model.pass(1_000)
        assertEquals(listOf(a), reports, "reported once it stood ten seconds")
        model.pass(20_000)
        assertEquals(listOf(a), reports, "and once only")
        model.noticeNotDrawn(a)
        lock()
        assertEquals(emptyList(), unlockShowing(), "not told at the next opening")
        keptSentOnce()
    }

    // ---- 2. under ten seconds, then a lock ----

    @Test fun underTenSecondsThenALockTellsItAgainAndNineSecondsTwiceIsNoReport() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), unlockShowing(), "told at the unlock")
        val a = assertNotNull(model.drawNotice())
        model.pass(9_000)
        lock()
        model.noticeNotDrawn(a)
        model.pass(5_000)
        assertEquals(emptyList(), reports, "nine seconds, then a lock: no report")
        assertEquals(listOf("import 200/201"), unlockShowing(), "told again at the next unlock, with the same counts")
        val b = assertNotNull(model.drawNotice())
        model.pass(9_000)
        model.noticeNotDrawn(b)
        model.pass(1_000)
        model.noticeDrawn(b)
        model.pass(9_000)
        assertEquals(emptyList(), reports, "nine seconds twice is no report")
        model.noticeNotDrawn(b)
        lock()
        assertEquals(listOf("import 200/201"), unlockReading(), "told again, with the same counts")
        assertEquals(1, reports.size, "reported once it stood ten seconds")
        lock()
        assertEquals(emptyList(), unlockShowing(), "then told once")
        keptSentOnce()
    }

    // ---- 3. the window minimised or hidden ----

    @Test fun theWindowMinimisedOrHiddenWithinTenSecondsReportsNothingAndItsReturnCountsAnew() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), unlockShowing(), "told at the unlock")
        val a = assertNotNull(model.drawNotice())
        model.pass(5_000)
        model.wentAway()
        model.pass(10_000)
        assertEquals(emptyList(), reports, "the window went away: no report")
        // The list composed again while away: nothing counts while the window is minimised or hidden.
        model.noticeNotDrawn(a)
        model.noticeDrawn(a)
        model.pass(10_000)
        assertEquals(emptyList(), reports, "nothing counts while away")
        model.cameBack()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "bed: the return did not lock")
        model.pass(9_000)
        assertEquals(emptyList(), reports, "back on the screen, the count starts anew")
        model.pass(1_000)
        assertEquals(listOf(a), reports, "after its own ten seconds on the screen")
        model.noticeNotDrawn(a)
        lock()
        assertEquals(emptyList(), unlockShowing(), "told once")
        keptSentOnce()
    }

    /** Focus that comes back to a window that stayed on the screen (another application was in front) keeps the count. */
    @Test fun focusComingBackToAWindowOnTheScreenKeepsTheCount() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), unlockShowing(), "told at the unlock")
        val a = assertNotNull(model.drawNotice())
        model.pass(5_000)
        model.cameBack()
        assertEquals(a, model.content.value?.state?.noticeToken, "bed: the return of the focus left the notice as it was")
        model.pass(5_000)
        assertEquals(listOf(a), reports, "ten seconds on the screen, the focus's return inside them")
        model.noticeNotDrawn(a)
        lock()
        assertEquals(emptyList(), unlockShowing(), "told once")
    }

    /** A tick that comes ten seconds late (the app did not run): that time is never a notice on show. */
    @Test fun aLateTickCountsNoTimeOnShow() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), unlockShowing(), "told at the unlock")
        val a = assertNotNull(model.drawNotice())
        model.pass(5_000)
        clock[0] += TrustModel.LATE_TICK_MS
        model.tick()
        model.onSnapshot(api.snapshot)
        assertEquals(emptyList(), reports, "the late tick reports nothing")
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "bed: the late tick locks")
        model.noticeNotDrawn(a)
        assertEquals(listOf("import 200/201"), unlockReading(), "told again, with the same counts")
        lock()
        assertEquals(emptyList(), unlockShowing(), "then once")
    }

    // ---- 4. the notice changes ----

    /** A second notice replaces the first within its ten seconds (here the "Synced." of a refresh: a new token). */
    @Test fun aNoticeReplacedWithinTenSecondsIsNeverReportedAndTheNewOneCountsItsOwnTen() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), unlockShowing(), "told at the unlock")
        val a = assertNotNull(model.drawNotice())
        model.pass(5_000)
        runCatching { model.content.value?.refresh() }
        val b = assertNotNull(model.content.value?.state?.noticeToken, "bed: the refresh says a notice")
        assertNotEquals(a, b, "bed: a new token")
        // The window's timer ticks before the list has drawn the new notice.
        model.pass(5_000)
        assertEquals(emptyList(), reports, "the first token is never reported")
        // The list draws the new notice before it lets the first one go.
        model.noticeDrawn(b)
        model.pass(5_000)
        model.noticeNotDrawn(a)
        assertEquals(emptyList(), reports, "the new one counts from its own start")
        model.pass(5_000)
        assertEquals(listOf(b), reports, "the new one after its own ten seconds")
        model.noticeNotDrawn(b)
        lock()
        assertEquals(listOf("import 200/201"), unlockReading(), "the first notice's line is told again, with the same counts")
        lock()
        assertEquals(emptyList(), unlockShowing(), "then once")
        keptSentOnce()
    }

    // ---- 5. the screen that draws the notice is left ----

    /**
     * The notice is drawn on the vault's list (in the lines above its items, so scrolling them out of view leaves it too)
     * and in the trash. An item, its editor, its history, health, an import or an export, Settings and the other pages do
     * not draw it: going to one ends the showing.
     */
    @Test fun leavingTheScreenThatDrawsTheNoticeWithinTenSecondsReportsNothing() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), unlockShowing(), "told at the unlock")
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
        assertEquals(emptyList(), unlockShowing(), "told once")
        keptSentOnce()
    }

    // ---- 6. the session ends at the opening's first exchange ----

    /**
     * An import cut by the server's end of the session; the next sign-in's opening is ended at its first exchange (the
     * sync), either while the model follows it or after its step returned with the line drawn nine seconds.
     */
    private fun endAtTheOpeningsSync(held: Boolean) = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val transport = BearerTransport(mapOf(server.instance.origin to server))
        val api = computer(server, transport)
        try {
            api.start()
            val m = model(api)
            register(api)
            m.onSnapshot(api.snapshot)
            api.lock()
            m.onSnapshot(api.snapshot)
            assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
            m.onSnapshot(api.snapshot)
            val c0 = assertNotNull(m.content.value, "bed: the model holds the opening")
            assertEquals(ActionResult.Ok, c0.refresh())
            assertEquals(ActionResult.Ok, c0.importCsv(csv(201, "I")))
            server.afterSync = { endsAtTheNextContact(transport) }
            assertEquals(ActionResult.NotDone(null), c0.confirmImport())
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "bed: ended")
            m.onSnapshot(api.snapshot)
            val start = server.pushedIds.size
            var heldAtRequest = false
            if (!held) {
                server.afterSync = {
                    m.onSnapshot(api.snapshot)
                    heldAtRequest = m.content.value != null
                    m.drawNotice()
                    endsAtTheNextContact(transport)
                }
                signIn(api, server, transport)
            } else {
                server.holdAt = WireRoute.SYNC
                assertNotNull(withTimeoutOrNull(20_000) { signIn(api, server, transport) }, "bed: the step returned")
                m.onSnapshot(api.snapshot)
                heldAtRequest = m.content.value != null
                assertEquals(listOf("import 200/201"), linesOf(m.content.value), "bed: the sign-in's opening shows the line")
                val first = assertNotNull(m.drawNotice())
                m.pass(9_000)
                server.afterSync = { endsAtTheNextContact(transport) }
                server.hold.complete(Unit)
                var waited = 0
                while (api.snapshot.phase == AppPhase.UNLOCKED && waited < 100) {
                    delay(10)
                    waited++
                }
                m.noticeNotDrawn(first)
            }
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "bed: the second end closed the sign-in's opening")
            assertEquals(true, heldAtRequest, "bed: the model held that opening's content while the request was out")
            m.onSnapshot(api.snapshot)
            m.pass(10_000)
            assertEquals(emptyList(), reports, "the end came before ten seconds: no report")
            // The next sign-in that stays.
            assertEquals(SignInAnswer.DONE, signIn(api, server, transport))
            m.onSnapshot(api.snapshot)
            assertEquals(listOf("import 200/201"), linesOf(m.content.value), "told at the next opening that stays, with true counts")
            m.standsTenSeconds()
            assertEquals(1, reports.size, "reported once it stood ten seconds")
            api.lock()
            m.onSnapshot(api.snapshot)
            assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
            m.onSnapshot(api.snapshot)
            assertEquals(emptyList(), linesOf(m.content.value), "not told a third time")
            assertEquals(200, server.pushedIds.size - start, "the 200 kept are sent")
            assertEquals(200, server.pushedIds.drop(start).toSet().size, "each once")
        } finally {
            runCatching { api.close() }
        }
    }

    @Test fun theSessionEndingAtTheOpeningsSyncWhileTheModelFollowsTellsTheLineAgainThenOnce() = endAtTheOpeningsSync(held = false)

    @Test fun aLineDrawnNineSecondsBeforeTheEndAtTheOpeningsSyncIsToldAgainThenOnce() = endAtTheOpeningsSync(held = true)

    // ---- 7. one report per token ----

    @Test fun aNoticeIsReportedOncePerTokenWhateverDrawsItAgain() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), unlockShowing(), "told at the unlock")
        val a = assertNotNull(model.drawNotice())
        // A second place draws it too, and lets it go before the ten seconds: the first one still counts.
        model.noticeDrawn(a)
        model.pass(5_000)
        model.noticeNotDrawn(a)
        model.pass(5_000)
        assertEquals(listOf(a), reports, "reported after ten seconds")
        model.pass(10_000)
        // The list drawn again (the screen left and come back to).
        model.noticeNotDrawn(a)
        model.noticeDrawn(a)
        model.pass(10_000)
        model.pass(10_000)
        assertEquals(listOf(a), reports, "one report per token")
        model.noticeNotDrawn(a)
        lock()
        assertEquals(emptyList(), unlockShowing(), "told once")
        keptSentOnce()
    }

    /** The screen's own part ([ContentSaid], [NoticeOnShow]): a frame, a second frame and a second window size. */
    @Test fun theDrawnNoticeTellsTheModelOnceAndASecondFrameOrSizeMakesNoSecondReport() = withAnImportCutByALock {
        assertEquals(listOf("import 200/201"), unlockShowing(), "told at the unlock")
        val c = assertNotNull(model.content.value)
        val a = assertNotNull(c.state.noticeToken)
        // Drawn, then the screen is left within the ten seconds: nothing.
        val left = ImageComposeScene(480, 300, Density(1f)) { MaterialTheme { Column { ContentSaid(model, c, c.state) } } }
        try {
            left.render()
            model.pass(5_000)
        } finally {
            left.close()
        }
        model.pass(10_000)
        assertEquals(emptyList(), reports, "the screen was left: no report")
        val scene = ImageComposeScene(480, 300, Density(1f)) { MaterialTheme { Column { ContentSaid(model, c, c.state) } } }
        try {
            scene.render()
            scene.render()
            model.pass(5_000)
            scene.constraints = Constraints(maxWidth = 900, maxHeight = 700)
            scene.render()
            model.pass(5_000)
            assertEquals(listOf(a), reports, "drawn ten seconds: reported")
            scene.render()
            scene.constraints = Constraints(maxWidth = 480, maxHeight = 300)
            scene.render()
            model.pass(10_000)
            assertEquals(listOf(a), reports, "a second frame and a second size make no second report")
        } finally {
            scene.close()
        }
        lock()
        assertEquals(emptyList(), unlockShowing(), "told once")
    }
}
