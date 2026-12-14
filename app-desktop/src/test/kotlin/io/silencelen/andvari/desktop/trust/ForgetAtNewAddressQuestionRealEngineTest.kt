package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Over the real engine and this computer's real stores: the server signed in here moved to an address where this computer
 * already knows a server and holds a copy of another account. The drawn question before that server is forgotten reads the
 * shared code's check when it opens and draws its lines as the question of "Forget this server" does; only its
 * confirmation forgets, with that very check; an answer that the check no longer holds deletes nothing and the question
 * stays up with the check read anew. The server the session is at keeps its pin, its session and its copy throughout.
 */
class ForgetAtNewAddressQuestionRealEngineTest {
    private companion object {
        const val EMAIL = "alice@example.com"
        const val MOVED = "https://moved.example"
        const val THERE = "0d0d0d0d-0000-4000-8000-000000000004"

        /** The record of the accounts whose copy this computer holds, one origin and user id per line. */
        const val HELD_RECORD = "ovh.content.held"

        /** The name under which the shared code's item store writes a stop's mark into a copy. */
        const val STOP_MARK = "restore.stopped"

        /** How far above the copy's place the server answered when the copy stopped. */
        const val JUMP = 1_000_000_000L
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private val otherButton = UiText.ph(Placeholder.FORGET_OTHER_SERVER).shown()
    private val forgetButton = UiText.of(CopyKey.FORGET_THIS_SERVER).shown()
    private val cancel = UiText.of(CopyKey.CANCEL).shown()

    private class ItemServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L
        val items = ArrayList<SyncItem>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = b.mutations.map { m ->
                        rev++
                        items.removeAll { it.itemId == m.itemId }
                        val up = m.item
                        items += SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                            up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob)
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
    }

    private class Run(val home: DesktopHome, val state: JsonDeviceState, val api: EngineDesktopAppApi, val m: TrustModel, val instance: FakeInstance)

    private fun newRun(name: String): Run {
        val instance = FakeInstance(crypto)
        val server = ItemServer(instance)
        val dir = java.nio.file.Files.createTempDirectory("andvari-forget-other-$name").toFile()
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val state = JsonDeviceState(home.stateFile())
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = BearerTransport(mapOf(instance.origin to server)),
                state = state, secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = home.cacheFiles, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        return Run(home, state, api, m, instance)
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun signUp(a: DesktopAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), EMAIL, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private val thereName: String get() = ItemCacheNames.fileName(crypto, MOVED, THERE)

    private fun Run.thereFiles() = SqliteVaultCacheFiles(home.cacheDir.absolutePath) { true }

    private fun Run.heldLines(): List<String> = state.get(HELD_RECORD).orEmpty().split('\n').filter { it.isNotEmpty() }

    /** Another account's copy at the new address: [waiting] with one change that never reached that server, [stopped] by a mark. */
    private fun Run.holdThere(waiting: Boolean, stopped: Boolean) {
        val cache = thereFiles().open(thereName, THERE)
        try {
            if (waiting) cache.enqueue(Mutation("m-there", "delete", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "vault-there", 3))
            if (stopped) cache.setClientState(STOP_MARK, "0 $JUMP")
        } finally {
            cache.close()
        }
        if ("$MOVED|$THERE" !in heldLines()) state.set(HELD_RECORD, (heldLines() + "$MOVED|$THERE").joinToString("\n"))
    }

    /** The operator signs the next card of the chain, at [origin]. */
    private fun Run.nextCard(origin: String) {
        val s = instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(
                s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), origin, "Home", s.kind,
                "99999999-9999-4999-8999-999999999999", Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp,
                s.now - 10_000 + s.cards.size * 1_000L,
            ),
        )
    }

    private suspend fun Run.sync() {
        assertEquals(ActionResult.Ok, assertNotNull(api.content).syncQuietly())
        m.onSnapshot(api.snapshot)
    }

    /**
     * Signed up with "Bank" saved; this computer pins a server at [MOVED] and, where [waiting] or [stopped], holds a copy
     * there; the server signs a move there, and following it is refused for that pin. The card on show asks.
     */
    private suspend fun Run.movedOver(waiting: Boolean, stopped: Boolean = false): InstanceCardState.Moved {
        signUp(api)
        m.onSnapshot(api.snapshot)
        assertEquals(ActionResult.Ok, assertNotNull(api.content).saveLogin(null, LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false), null))
        sync()
        val store = PinStore(state)
        store.put(assertNotNull(store.get(instance.origin)).copy(origin = MOVED, instanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"))
        if (waiting || stopped) holdThere(waiting, stopped)
        nextCard(MOVED)
        sync()
        val first = assertIs<InstanceCardState.Moved>(api.snapshot.instance?.card)
        assertEquals(MoveResult.ALREADY_PINNED_THERE, api.instance.followMove(first))
        m.onSnapshot(api.snapshot)
        return onShow()
    }

    private fun Run.onShow(): InstanceCardState.Moved {
        val card = assertIs<InstanceCardState.Moved>(api.snapshot.instance?.card)
        assertTrue(card.alreadyPinnedThere)
        assertEquals(MOVED, card.toOrigin)
        return card
    }

    private fun Run.keptThere(waiting: Boolean) {
        assertTrue(File(home.cacheDir, thereName).exists(), "the copy there is kept")
        if (waiting) {
            val cache = thereFiles().open(thereName, THERE)
            try {
                assertEquals(1, cache.pending().size, "its change still waits")
            } finally {
                cache.close()
            }
        }
        assertTrue("$MOVED|$THERE" in heldLines(), "and stays held")
        assertNotNull(PinStore(state).get(MOVED), "the server there stays pinned")
    }

    private fun Run.goneThere() {
        assertFalse(File(home.cacheDir, thereName).exists(), "the copy there is deleted")
        assertFalse("$MOVED|$THERE" in heldLines())
        assertNull(PinStore(state).get(MOVED), "the server there is forgotten")
    }

    private fun Run.oldServerUntouched() {
        assertNotNull(PinStore(state).get(instance.origin), "the old server stays pinned")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the session stays")
        assertEquals(instance.origin, api.snapshot.instance?.label?.origin)
        assertEquals(listOf("Bank"), assertNotNull(api.content).state.items.map { it.name }, "the old server's copy stays")
    }

    /** Nothing on show says the sign-out's line that changes may be lost, which is not what happens here. */
    private fun Run.notSaidNotConfirmed() {
        val said = m.said.value
        assertFalse(said?.result === PlainResult.UNSENT_NOT_CONFIRMED, "said: ${said?.text}")
        assertFalse(said?.text?.shown() == UiText.of(CopyKey.UNSENT_NOT_CONFIRMED).shown(), "said: ${said?.text}")
    }

    /** The card as it is on show now, drawn, with the question opened from its button. */
    private fun Run.question(): RestoreTestKit.Drawn {
        val s = api.snapshot
        val instance = assertNotNull(s.instance)
        val d = RestoreTestKit.Drawn { InstanceCard(m, s, instance) }
        assertTrue(d.press(otherButton), "the button is there: ${d.lines()}")
        assertTrue(cancel in d.lines(), "the question is open: ${d.lines()}")
        return d
    }

    /** Presses the question's confirmation, then reads what the model said. */
    private fun Run.yes(d: RestoreTestKit.Drawn) {
        assertTrue(d.pressLast(forgetButton), "the confirmation is there: ${d.lines()}")
        m.onSnapshot(api.snapshot)
        notSaidNotConfirmed()
    }

    /** The check's own lines as shown, in the order the question of "Forget this server" draws them. */
    private fun ownLines(check: ForgetServerCheck): List<String> = listOfNotNull(check.restoredLine, check.countLine).map { UiText.of(it).shown() }

    /** Asserts [seq] appears in [lines] as consecutive lines. */
    private fun consecutive(lines: List<String>, seq: List<String>) {
        assertTrue(seq.isNotEmpty())
        val at = lines.indexOf(seq.first())
        assertTrue(at >= 0, "missing ${seq.first()} in $lines")
        assertEquals(seq, lines.subList(at, minOf(lines.size, at + seq.size)), "in order and adjacent: $lines")
    }

    @Test
    fun aCopyWithAChangeWaitingThereIsAskedWithTheChecksLinesAndForgottenOnlyByTheConfirmation() = runBlocking<Unit> {
        val r = newRun("waiting")
        val card = r.movedOver(waiting = true)
        val check = assertNotNull(r.api.instance.forgetServerAtNewAddressCheck(card))
        assertTrue(check.needsConfirmation)
        val d = r.question()
        try {
            val lines = d.lines()
            consecutive(lines, ownLines(check))
            assertTrue(MOVED in lines, "the address is named: $lines")
            assertFalse(UiText.ph(Placeholder.EXPORT_BACKUP).shown() in lines, "no backup of a copy held at another server: $lines")
            r.keptThere(waiting = true)
            r.oldServerUntouched()
            r.yes(d)
            assertFalse(cancel in d.lines(), "the answer that held closes the question")
        } finally {
            d.close()
        }
        r.goneThere()
        r.oldServerUntouched()
        r.api.close()
    }

    @Test
    fun aChangeThereAfterTheQuestionOpenedDeletesNothingAndTheQuestionStaysWithTheCheckReadAnew() = runBlocking<Unit> {
        val r = newRun("stale")
        val card = r.movedOver(waiting = true)
        val d = r.question()
        try {
            consecutive(d.topLayerLines(), ownLines(assertNotNull(r.api.instance.forgetServerAtNewAddressCheck(card))))
            r.holdThere(waiting = false, stopped = true)
            val now = assertNotNull(r.api.instance.forgetServerAtNewAddressCheck(card))
            assertTrue(now.restoredStop)
            r.yes(d)
            r.keptThere(waiting = true)
            r.oldServerUntouched()
            val after = d.lines()
            assertTrue(cancel in after, "the question stays up: $after")
            consecutive(d.topLayerLines(), ownLines(now))
            r.yes(d)
            assertFalse(cancel in d.lines(), "the answer that held closes the question")
        } finally {
            d.close()
        }
        r.goneThere()
        r.oldServerUntouched()
        r.api.close()
    }

    @Test
    fun nothingHeldThereDrawsTodaysQuestionAndItsConfirmationForgets() = runBlocking<Unit> {
        val r = newRun("nothing")
        val card = r.movedOver(waiting = false)
        assertFalse(assertNotNull(r.api.instance.forgetServerAtNewAddressCheck(card)).needsConfirmation)
        val d = r.question()
        try {
            val lines = d.lines()
            assertTrue(UiText.ph(Placeholder.FORGET_DELETES_COPY).shown() in lines, "$lines")
            assertTrue(MOVED in lines, "$lines")
            r.yes(d)
            assertFalse(cancel in d.lines(), "the question closes")
        } finally {
            d.close()
        }
        assertNull(PinStore(r.state).get(MOVED), "the server there is forgotten")
        r.oldServerUntouched()
        r.api.close()
    }

    @Test
    fun cancelDeletesNothingAndUsesUpNoCheck() = runBlocking<Unit> {
        val r = newRun("cancel")
        val card = r.movedOver(waiting = true)
        val check = assertNotNull(r.api.instance.forgetServerAtNewAddressCheck(card))
        val d = r.question()
        try {
            assertTrue(d.pressLast(cancel), "Cancel is there")
            assertFalse(cancel in d.lines(), "Cancel closes the question")
        } finally {
            d.close()
        }
        r.m.onSnapshot(r.api.snapshot)
        r.keptThere(waiting = true)
        r.oldServerUntouched()
        r.notSaidNotConfirmed()
        assertSame(check, r.api.instance.forgetServerAtNewAddressCheck(r.onShow()), "no check used up")
        val again = r.question()
        try {
            consecutive(again.lines(), ownLines(check))
            r.yes(again)
        } finally {
            again.close()
        }
        r.goneThere()
        r.oldServerUntouched()
        r.api.close()
    }

    @Test
    fun aCardRenewedWhileTheQuestionIsOpenTakesNoConfirmation() = runBlocking<Unit> {
        val r = newRun("renewed")
        val card = r.movedOver(waiting = true)
        val d = r.question()
        try {
            r.sync()
            assertNotSame(card, r.onShow(), "the card on show is another one")
            r.yes(d)
            assertFalse(cancel in d.lines(), "the question over the old card closes")
        } finally {
            d.close()
        }
        r.keptThere(waiting = true)
        r.oldServerUntouched()
        val fresh = r.question()
        try {
            r.yes(fresh)
        } finally {
            fresh.close()
        }
        r.goneThere()
        r.oldServerUntouched()
        r.api.close()
    }

    @Test
    fun aStoppedCopyThereIsAskedAndDeletedOnlyAfterTheConfirmation() = runBlocking<Unit> {
        val r = newRun("stopped")
        val card = r.movedOver(waiting = false, stopped = true)
        val check = assertNotNull(r.api.instance.forgetServerAtNewAddressCheck(card))
        assertTrue(check.restoredStop)
        val d = r.question()
        try {
            val lines = d.lines()
            consecutive(d.topLayerLines(), ownLines(check))
            assertTrue(UiText.of(CopyKey.RESTORED_KEEP_SAVES_FORGET).shown() in lines, "$lines")
            assertFalse(UiText.ph(Placeholder.EXPORT_BACKUP).shown() in lines, "no backup of a copy held at another server: $lines")
            r.keptThere(waiting = false)
            r.yes(d)
        } finally {
            d.close()
        }
        r.goneThere()
        r.oldServerUntouched()
        r.api.close()
    }
}
