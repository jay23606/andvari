package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.autofill.AutofillSave
import io.silencelen.andvari.app.autofill.SavedCredentials
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.crypto.KeysGoneException
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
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
import io.silencelen.andvari.core.app.SignOutCheck
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Over the shared code's REAL implementation ([EngineAppApi] over [AppEngine]) and its own test server ([FakeInstance]),
 * with an item plane that answers as told and the phone's own save queue ([AndroidSaveQueue]): a copy kept at rest is
 * stopped by the number the server serves as its last jump, above this device's place, and each case walks what a person
 * meets through this app's model and its autofill rule ([AutofillSave]):
 *
 * - a login "Save to andvari?" catches while the stopped copy is open: none is taken, and "not now" is said;
 * - a login caught while locked, over a copy already stopped or through the unlock whose sync stops: it waits beside the
 *   copy (outside it and its backup file) through the sign-out the person answers, and the next sign-in of the same
 *   account takes it; a sign-out of a copy that is not stopped takes the queue, as it always did;
 * - a save with a new file kept to finish beside a copy that then stops;
 * - the one-step sign-out of a stopped copy, and the forgetting after a deletion of unknown outcome.
 *
 * The stop holds only as far as the mark in the copy holds: nothing here says more of what a server answers.
 */
class RestoredStopSavesEngineTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"
    private val passphrase = "correct horse battery staple"

    /** The name under which the shared code's item store writes the stop's mark into the copy. */
    private val markKey = "restore.stopped"

    /** How far above this device's place the server answers: far above the shared code's own bar. */
    private val jump = 1_000_000_000L

    /** The app the caught login belongs to; the content names the login after it. */
    private val shop = "com.example.shop"

    /** Cache files in memory that answer as durable (the copy is "at rest"), as the phone's database files are. */
    private class CacheFiles : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        val deleted = ArrayList<String>()

        /** While on, no copy's file opens. */
        var openFails = false

        override fun open(fileName: String, userId: String): VaultCache {
            if (openFails) throw IllegalStateException("this cache file cannot be opened now")
            return caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        }

        override fun delete(fileName: String): Boolean {
            deleted += fileName
            caches.remove(fileName)
            return true
        }
    }

    /** The content's kept records, in memory by name, as the phone's files are. */
    private class Records : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobs = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobs.getOrPut(name) { InMemoryBlobs() }
    }

    /**
     * [instance] with an honest item plane that keeps what is pushed and answers every pull at [rev], serving
     * [lastJumpRev] once set; [down]: no answer to a pull or a push; [override]: an answer the case sets for a route.
     */
    private class PlaneServer(private val instance: FakeInstance) : WireClient by instance {
        var rev = 1L
        var lastJumpRev: Long? = null
        var down = false
        val items = ArrayList<SyncItem>()
        val override = HashMap<WireRoute, WireResult<String>>()

        /** Something that happens on this device while the server holds a request of that route: run once, at its next request. */
        val during = HashMap<WireRoute, suspend () -> Unit>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        /** A request with a proof runs the same route logic, and the proof is handed on unchanged. */
        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            during.remove(route)?.invoke()
            override[route]?.let { r ->
                return when (r) {
                    is WireResult.Ok -> WireResult.Ok(decode(r.value), 200)
                    is WireResult.Refused -> r
                    is WireResult.NoAnswer -> r
                }
            }
            return when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.SYNC -> {
                    if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0, lastJumpRev = lastJumpRev)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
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
    }

    private val opened = ArrayList<EngineAppApi>()

    /** One phone: its server, its stores, the shared code over them, and this app's model over that. */
    private inner class Phone(val instance: FakeInstance = FakeInstance(crypto)) {
        val server = PlaneServer(instance)
        val files = CacheFiles()
        val records = Records()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val queue = AndroidSaveQueue(File(java.nio.file.Files.createTempDirectory("andvari-restored-saves").toFile(), "save-queue"))

        private fun engine() = EngineAppApi(
            AppEngine(
                AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto, { instance.now },
                baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, records, queue),
            ),
        ).also { opened += it }

        private fun modelOf(a: EngineAppApi) = TrustModel(a, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also {
            it.start()
            it.onSnapshot(a.snapshot)
        }

        var api = engine()
            private set
        var m = modelOf(api)
            private set

        /**
         * The app locked and closed, its session lost, and started again over the same files and stores: the copy at
         * rest is kept, and nothing of the account is open.
         */
        fun restartedWithoutSession() {
            lockNow()
            api.close()
            secure.set(SessionKeeper.KEY, null)
            api = engine()
            m = modelOf(api)
        }

        /** The sign-in's road to the refusal under an address whose account was made again, and the second step on show. */
        fun toEarlierAccountConfirmation(): EarlierAccountKnown {
            step { entry.openSignIn(at()) }
            step { entry.openPasswordSignIn(at()) }
            assertEquals(ServerResult.DONE, done { entry.chooseOwnServer(at(), server.origin) })
            (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> assertEquals(ServerResult.DONE, done { entry.confirmTrustGate(gate) }) }
            assertEquals(SignInAnswer.IDENTITY_FAULT, done { entry.submitSignIn(at(), alice, strong) })
            assertFalse(assertNotNull(api.snapshot.earlierAccount).confirming)
            m.askToForgetEarlierAccount()
            m.onSnapshot(api.snapshot)
            return assertNotNull(api.snapshot.earlierAccount).also { assertTrue(it.confirming) }
        }

        inline fun <reified T : EntryScreen> at(): T = assertIs<T>(api.snapshot.entry, "on ${api.snapshot.entry}")

        fun <R : IntentResult> done(intent: suspend AppApi.() -> R): R {
            var result: R? = null
            runBlocking { m.run(intent) { result = it }.join() }
            m.onSnapshot(api.snapshot)
            return assertNotNull(result, "the intent ended without a result: ${m.wentWrong.value?.text}")
        }

        fun step(intent: AppApi.() -> Unit) {
            m.act(intent)
            m.onSnapshot(api.snapshot)
        }

        val content: VaultContent get() = assertNotNull(api.content)

        fun names(): List<String> = content.state.items.map { it.name }

        /** A new account through the first screens, its kit typed back: the vault is open. */
        fun register() {
            step { entry.openOwnServer(at()) }
            assertEquals(ServerResult.DONE, done { entry.submitServerAddress(at(), "h.example") })
            (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> assertEquals(ServerResult.DONE, done { entry.confirmTrustGate(gate) }) }
            assertEquals(ServerResult.DONE, done { entry.createAccountHere(at()) })
            assertEquals(SignUpStartResult.DONE, done { entry.startSignUp(at(), alice, true) })
            assertEquals(CodeResult.DONE, done { entry.verifySignUpCode(at(), "482915") })
            assertEquals(CreateAccountResult.DONE, done { entry.createAccount(at(), NewAccountInput("", "P", strong, true)) })
            val reveal = at<EntryScreen.Kit>().kit
            val doc = assertNotNull(api.kit.kitDocument(reveal))
            step { kit.proceedToConfirm(reveal) }
            val confirm = at<EntryScreen.Kit>().kit
            assertEquals(KitConfirmResult.DONE, done { kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }) })
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        }

        fun lockNow() {
            step { lock() }
            assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        }

        fun unlockNow() = assertEquals(VaultUnlockResult.DONE, done { unlock(assertNotNull(snapshot.locked), strong) })

        /**
         * Signed up, and opened again so that the copy is kept at rest (the first opening composes before the policy is
         * read), with "Bank" saved and synced: the vault is open, and not stopped.
         */
        fun copyAtRest() {
            register()
            lockNow()
            unlockNow()
            assertEquals(ActionResult.Ok, runBlocking { content.saveLogin(null, LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false), null) })
            assertEquals(ActionResult.Ok, runBlocking { content.syncQuietly() })
            assertEquals(listOf("Bank"), names())
        }

        /** The server serves its last jump far above this device's place, as after the operator's restore command. */
        fun serverRestored() {
            server.rev += jump
            server.lastJumpRev = server.rev
        }

        /**
         * The open copy at rest meets the served number at its next pull and stops: the account carries the stop's three
         * lines, the server is not "stopped" as a fork's is, and the card says nothing of it.
         */
        fun stopsNow() {
            serverRestored()
            runBlocking { content.syncQuietly() }
            m.onSnapshot(api.snapshot)
            assertStopped()
        }

        fun assertStopped() {
            val account = assertNotNull(api.snapshot.account)
            assertEquals(listOf(CopyKey.RESTORED_STOPPED, CopyKey.RESTORED_KEEP_SAVES, CopyKey.RESTORED_ASK_OPERATOR), account.restoredStop.map { it.key })
            assertFalse(account.serverStopped)
            assertIs<InstanceCardState.Ok>(api.snapshot.instance?.card)
            assertNotNull(mark(), "the copy carries the mark")
        }

        /** The one copy's file name. */
        fun cacheName(): String = files.caches.keys.single()

        fun mark(): String? = files.caches.values.singleOrNull()?.clientState(markKey)

        /** "Save to andvari?" as the phone's service makes it: the session read from the snapshot, then the capture. */
        fun capture(password: String): AutofillSave.Outcome = AutofillSave.capture(
            queue, crypto, SavedCredentials(username = "caught@example.com", password = password, webDomain = null, appPackage = shop),
            false, AutofillSave.saveSession(api.snapshot), instance.now,
        )

        /** What the backup file made from the open copy, as the stop's line asks, holds: its items' names. */
        fun backupNames(): List<String> {
            assertEquals(ActionResult.Ok, runBlocking { content.openExport(ExportKind.BACKUP) })
            // The export asks first: the yes typed into the app's ask covers this export's file.
            m.answerAsk(strong.toCharArray())
            assertNull(api.snapshot.ask, "the yes took the export's ask away")
            val file = assertNotNull(runBlocking { content.backupFile(passphrase, passphrase) })
            return Backup.open(crypto, passphrase, file.bytes).payload.items.map { it.doc.name }
        }

        /** The sign-out as the person taps it: open, then the confirmation's button until signed out; the taps it took. */
        fun signOutAnswered(): Int {
            val ask = m.signOutAsk()
            ask.open()
            var taps = 0
            while (api.snapshot.phase != AppPhase.ENTRY && taps < 3) {
                ask.confirm()
                taps++
                m.onSnapshot(api.snapshot)
            }
            assertEquals(AppPhase.ENTRY, api.snapshot.phase, "signed out after $taps taps")
            return taps
        }

        /** From the first screen to the password screen of a sign-in at this server, then the sign-in, and a pull. */
        fun signInAgain() {
            step { entry.openSignIn(at()) }
            step { entry.openPasswordSignIn(at()) }
            assertEquals(ServerResult.DONE, done { entry.chooseOwnServer(at(), server.origin) })
            (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> assertEquals(ServerResult.DONE, done { entry.confirmTrustGate(gate) }) }
            assertEquals(SignInAnswer.DONE, done { entry.submitSignIn(at(), alice, strong) })
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
            runBlocking { content.syncQuietly() }
            m.onSnapshot(api.snapshot)
        }
    }

    private fun walk(body: () -> Unit) = try {
        body()
    } finally {
        opened.forEach { runCatching { it.close() } }
    }

    private val keepSaves: List<String> get() = listOf(UiText.of(CopyKey.RESTORED_KEEP_SAVES).shown())

    /** The sign-in whose opening of the kept copy fails: signed in, keys held, no vault. The file opens again once [CacheFiles.openFails] is off. */
    private fun Phone.signedInIntoTheDeadEnd() {
        copyAtRest()
        restartedWithoutSession()
        step { entry.openSignIn(at()) }
        step { entry.openPasswordSignIn(at()) }
        assertEquals(ServerResult.DONE, done { entry.chooseOwnServer(at(), server.origin) })
        (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> assertEquals(ServerResult.DONE, done { entry.confirmTrustGate(gate) }) }
        files.openFails = true
        assertTrue(runCatching { runBlocking { api.entry.submitSignIn(at(), alice, strong) } }.isFailure, "the sign-in's opening fails")
        m.onSnapshot(api.snapshot)
    }

    /** A model over [rec], a recording wrapper of this phone's shared code, and its sign-out question open. */
    private fun Phone.askOver(rec: RecordingSignOutApi): Pair<TrustModel, SignOutAsk> {
        val model = TrustModel(rec, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        model.onSnapshot(api.snapshot)
        val ask = model.signOutAsk()
        ask.open()
        return model to ask
    }

    private fun assertDeadEndAsk(ask: SignOutAsk, unlockTries: Boolean): SignOutCheck {
        val check = assertNotNull(ask.check)
        assertTrue(check.unopenableCopy, "the copy cannot be opened")
        assertEquals(unlockTries, check.unlockTriesAgain)
        assertEquals(listOf(CopyKey.SIGN_OUT_COPY_UNOPENABLE), unopenableLines(check).map { it.key })
        assertEquals(listOf(CopyKey.SIGN_OUT_UNOPENABLE_TRY_AGAIN, CopyKey.SIGN_OUT_UNOPENABLE_DELETE), unopenableAnswers(check).map { it.key })
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
        return check
    }

    @Test
    fun overTheSignInsDeadEndTheFirstAnswerDoneClosesTheQuestionAfterOneCall() = walk {
        val p = Phone()
        p.signedInIntoTheDeadEnd()
        val rec = RecordingSignOutApi(p.api).also { it.answer = { PlainResult.DONE } }
        val (_, ask) = p.askOver(rec)
        val check = assertDeadEndAsk(ask, unlockTries = false)
        ask.tryAgain()
        assertEquals(1, rec.tries)
        assertSame(check, rec.triedWith)
        assertEquals(SignOutAsk.Step.CLOSED, ask.step)
        assertFalse(ask.trying)
    }

    @Test
    fun overTheSignInsDeadEndTheFirstAnswerFailedKeepsTheSameQuestionAndSaysNothing() = walk {
        val p = Phone()
        p.signedInIntoTheDeadEnd()
        val rec = RecordingSignOutApi(p.api).also { it.answer = { PlainResult.FAILED } }
        val (model, ask) = p.askOver(rec)
        val check = assertDeadEndAsk(ask, unlockTries = false)
        val readsBefore = rec.reads
        ask.tryAgain()
        assertEquals(1, rec.tries)
        assertEquals(readsBefore, rec.reads, "the check is not read again")
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
        assertSame(check, ask.check, "the same check stands")
        assertEquals(1, unopenableLines(ask.check).size)
        assertNull(model.saidOn(p.api.snapshot))
        assertFalse(ask.trying)
    }

    @Test
    fun overTheSignInsDeadEndTheFirstAnswerStaleOpensTheQuestionAgainWithTheCheckHandedNow() = walk {
        val p = Phone()
        p.signedInIntoTheDeadEnd()
        val rec = RecordingSignOutApi(p.api).also { it.answer = { PlainResult.STALE } }
        val (_, ask) = p.askOver(rec)
        assertDeadEndAsk(ask, unlockTries = false)
        val readsBefore = rec.reads
        ask.tryAgain()
        assertEquals(1, rec.tries)
        assertEquals(readsBefore + 1, rec.reads, "the check is read again")
        val now = assertDeadEndAsk(ask, unlockTries = false)
        assertSame(p.api.signOutCheck(), now, "the check the shared code hands now")
        assertFalse(ask.trying)
    }

    @Test
    fun overTheSignInsDeadEndTheSecondAnswerDeletesTheCopyWithTheCheckOnShowAtTheFirstScreen() = walk {
        val p = Phone()
        p.signedInIntoTheDeadEnd()
        val rec = RecordingSignOutApi(p.api)
        val (_, ask) = p.askOver(rec)
        val check = assertDeadEndAsk(ask, unlockTries = false)
        ask.deleteCopy()
        assertEquals(1, rec.deletes)
        assertSame(check, rec.deletedWith)
        assertEquals(0, rec.tries)
        assertNotSame(SignOutAsk.Step.SECOND, ask.step)
        assertEquals(AppPhase.ENTRY, p.api.snapshot.phase)
        assertTrue(p.files.deleted.isNotEmpty(), "the copy's file is deleted")
    }

    @Test
    fun aSecondPressWhileTheFirstAnswerIsOnItsWayCallsNothingAndBothWorkAgainAfterwards() = walk {
        val p = Phone()
        p.signedInIntoTheDeadEnd()
        val gate = CompletableDeferred<PlainResult>()
        val rec = RecordingSignOutApi(p.api).also { it.answer = { gate.await() } }
        val (_, ask) = p.askOver(rec)
        assertDeadEndAsk(ask, unlockTries = false)
        ask.tryAgain()
        assertTrue(ask.trying)
        ask.tryAgain()
        ask.deleteCopy()
        assertEquals(1, rec.tries)
        assertEquals(0, rec.deletes)
        gate.complete(PlainResult.FAILED)
        assertFalse(ask.trying)
        ask.tryAgain()
        assertEquals(2, rec.tries, "the first answer works again")
        ask.deleteCopy()
        assertEquals(1, rec.deletes, "the second answer works again")
    }

    @Test
    fun aFaultAndACancellationOfTheTryLeaveItNotTryingAndTheQuestionStanding() = walk {
        val p = Phone()
        p.signedInIntoTheDeadEnd()
        val rec = RecordingSignOutApi(p.api)
        val (_, ask) = p.askOver(rec)
        val check = assertDeadEndAsk(ask, unlockTries = false)
        for (failure in listOf<Throwable>(IllegalStateException("the copy's own failure"), CancellationException("cancelled"))) {
            rec.answer = { throw failure }
            ask.tryAgain()
            assertFalse(ask.trying, "not trying after ${failure::class.simpleName}")
            assertEquals(SignOutAsk.Step.FIRST, ask.step)
            assertSame(check, ask.check)
        }
        assertEquals(2, rec.tries)
    }

    @Test
    fun anAnswerThatArrivesAfterThePersonClosedTheQuestionOpensNothing() = walk {
        val p = Phone()
        p.signedInIntoTheDeadEnd()
        for (late in listOf(PlainResult.FAILED, PlainResult.STALE)) {
            val gate = CompletableDeferred<PlainResult>()
            val rec = RecordingSignOutApi(p.api).also { it.answer = { gate.await() } }
            val (_, ask) = p.askOver(rec)
            assertDeadEndAsk(ask, unlockTries = false)
            ask.tryAgain()
            ask.close()
            gate.complete(late)
            assertEquals(SignOutAsk.Step.CLOSED, ask.step, "$late arrives late")
            assertFalse(ask.trying)
        }
    }

    @Test
    fun aConfirmPressedTwiceOverTheSignInsDeadEndMakesNoCall() = walk {
        val p = Phone()
        p.signedInIntoTheDeadEnd()
        val rec = RecordingSignOutApi(p.api)
        val (_, ask) = p.askOver(rec)
        assertDeadEndAsk(ask, unlockTries = false)
        repeat(2) {
            ask.confirm()
            assertEquals(SignOutAsk.Step.FIRST, ask.step)
        }
        assertEquals(0, rec.tries)
        assertEquals(0, rec.deletes)
        assertTrue(p.files.deleted.isEmpty())
    }

    /**
     * The engine's own try, reached from the question over the sign-in's dead end: while the file cannot be opened the
     * answer is FAILED, the same question stands and nothing is deleted; once the file opens again the same press
     * answers DONE, the question closes, the vault is open and still nothing was deleted.
     */
    @Test
    fun theEnginesOwnTryFromTheQuestionFailsWhileTheFileIsBadAndOpensTheVaultOnceItHeals() = walk {
        val p = Phone()
        p.signedInIntoTheDeadEnd()
        val rec = RecordingSignOutApi(p.api)
        val (model, ask) = p.askOver(rec)
        val check = assertDeadEndAsk(ask, unlockTries = false)
        val answers = ArrayList<PlainResult>()
        rec.answer = { p.api.tryOpeningAgain(assertNotNull(rec.triedWith)).also { answers += it } }
        ask.tryAgain()
        assertEquals(listOf(PlainResult.FAILED), answers, "the file is still bad")
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
        assertSame(check, ask.check)
        assertNull(model.saidOn(p.api.snapshot))
        assertFalse(ask.trying)
        assertNull(p.api.content, "no vault yet")
        assertTrue(p.files.deleted.isEmpty(), "nothing is deleted")
        assertEquals(0, rec.deletes)
        p.files.openFails = false
        // Once the file opens, the shared code's reading of the copy's mark succeeds and its check becomes a new object;
        // the next press over the check the question kept still tries, since a try deletes nothing, and opens the vault.
        ask.tryAgain()
        assertEquals(listOf(PlainResult.FAILED, PlainResult.DONE), answers)
        assertEquals(2, rec.tries)
        assertEquals(SignOutAsk.Step.CLOSED, ask.step)
        assertFalse(ask.trying)
        assertNotNull(p.api.content, "the vault is open")
        assertEquals(AppPhase.UNLOCKED, p.api.snapshot.phase)
        assertTrue(p.files.deleted.isEmpty(), "nothing is deleted")
        assertEquals(0, rec.deletes)
    }

    /**
     * A lock overtakes the try, and the try's answer arrives after it: whichever answer it is, the question opens
     * nothing (no vault), deletes nothing, and is no longer trying.
     */
    @Test
    fun aLockThatOvertakesTheTryLeavesTheLateAnswerOpeningNothingAndDeletingNothing() = walk {
        for (late in listOf<Any>(PlainResult.FAILED, PlainResult.STALE, PlainResult.DONE, KeysGoneException())) {
            val p = Phone()
            p.signedInIntoTheDeadEnd()
            val gate = CompletableDeferred<PlainResult>()
            val rec = RecordingSignOutApi(p.api).also { it.answer = { gate.await() } }
            val (_, ask) = p.askOver(rec)
            assertDeadEndAsk(ask, unlockTries = false)
            ask.tryAgain()
            assertTrue(ask.trying)
            p.step { lock() }
            assertEquals(AppPhase.LOCKED, p.api.snapshot.phase, "the lock overtook the try")
            if (late is Throwable) gate.completeExceptionally(late) else gate.complete(late as PlainResult)
            val name = late.toString()
            assertFalse(ask.trying, "after $name")
            assertNull(p.api.content, "no vault opened after $name")
            assertEquals(AppPhase.LOCKED, p.api.snapshot.phase, "after $name")
            assertEquals(0, rec.deletes, "after $name")
            assertTrue(p.files.deleted.isEmpty(), "nothing deleted after $name")
            assertEquals(1, rec.tries, "no second try after $name")
            assertEquals(
                when (late) {
                    PlainResult.DONE -> SignOutAsk.Step.CLOSED
                    else -> SignOutAsk.Step.FIRST
                },
                ask.step,
                "the question after $name",
            )
        }
    }

    /**
     * Locked after an unlock whose opening failed: the lock screen's question says the copy cannot be opened, its first
     * answer closes it with no call to the shared code (the unlock is the try), and the copy's file stays; once the file
     * opens, the unlock opens the vault.
     */
    @Test
    fun lockedAfterAFailedUnlockTheFirstAnswerClosesTheQuestionWithNoCallAndTheNextUnlockOpens() = walk {
        val p = Phone()
        p.copyAtRest()
        p.stopsNow()
        p.lockNow()
        p.files.openFails = true
        assertTrue(runCatching { runBlocking { p.api.unlock(assertNotNull(p.api.snapshot.locked), strong) } }.isFailure, "the unlock fails")
        p.m.onSnapshot(p.api.snapshot)
        assertEquals(AppPhase.LOCKED, p.api.snapshot.phase)
        val rec = RecordingSignOutApi(p.api)
        val (_, ask) = p.askOver(rec)
        assertDeadEndAsk(ask, unlockTries = true)
        ask.tryAgain()
        assertEquals(SignOutAsk.Step.CLOSED, ask.step)
        assertEquals(0, rec.tries)
        assertEquals(0, rec.deletes)
        assertTrue(p.files.deleted.isEmpty(), "the copy's file is not deleted")
        assertEquals(AppPhase.LOCKED, p.api.snapshot.phase)
        p.files.openFails = false
        p.unlockNow()
        assertEquals(AppPhase.UNLOCKED, p.api.snapshot.phase)
        assertNotNull(p.api.content, "the vault opened")
    }

    /**
     * Unlocked over a stopped copy, "Save to andvari?" takes no login: the person reads "not now", and nothing waits beside
     * the copy. The same scene not stopped takes it, and the next unlock saves it into the copy.
     */
    @Test
    fun aLoginCaughtWhileAStoppedCopyIsOpenIsNotTaken() = walk {
        val twin = Phone()
        twin.copyAtRest()
        assertTrue(AutofillSave.sessionTakesSaves(twin.api.snapshot), "not stopped: the session takes saves")
        assertNull(AutofillSave.saveSession(twin.api.snapshot).refusedAs)
        assertEquals(AutofillSave.Outcome.QUEUED, twin.capture("caught-pass-0"))
        assertEquals(1, twin.queue.entries().size)
        twin.lockNow()
        twin.unlockNow()
        runBlocking { twin.content.syncQuietly() }
        assertEquals(listOf("Bank", shop), twin.names().sorted(), "the next unlock saves it into the copy")

        val p = Phone()
        p.copyAtRest()
        p.stopsNow()
        assertEquals(AutofillSave.Outcome.NOT_NOW, AutofillSave.saveSession(p.api.snapshot).refusedAs, "said: not now")
        assertFalse(AutofillSave.sessionTakesSaves(p.api.snapshot), "a stopped copy takes no new login")
        assertEquals(AutofillSave.Outcome.NOT_NOW, p.capture("caught-pass-1"))
        assertEquals(0, p.queue.entries().size, "nothing waits beside the copy")
    }

    /**
     * Locked over a copy already stopped (its mark there before the lock), a login is caught: the locked phone cannot
     * tell, so it takes it. The lock screen's sign-out asks about the backup file first and is answered; the login still
     * waits, outside the copy and its backup file, and the next sign-in of the same account saves it into the new copy.
     * Held by the shared code: the answered sign-out of a stopped copy keeps the caught logins
     * (`EngineAppApi`'s `stores.drop(…, keepCaughtLogins = …StopEnd…keepsCaughtLogins…)`, and `ContentStores.drop`'s
     * `queue.publish(null)` in place of `queue.clear()`).
     */
    @Test
    fun aLoginCaughtWhileLockedOverAStoppedCopyIsKeptThroughTheAnsweredSignOutAndSavedAtTheNextSignIn() = walk {
        val p = Phone()
        p.copyAtRest()
        p.stopsNow()
        assertEquals(listOf("Bank"), p.backupNames(), "the backup file holds the copy")
        p.lockNow()
        assertTrue(AutofillSave.sessionTakesSaves(p.api.snapshot), "locked: the phone cannot tell that the copy is stopped")
        assertEquals(AutofillSave.Outcome.QUEUED, p.capture("caught-pass-2"))
        assertEquals(1, p.queue.entries().size)

        val ask = p.m.signOutAsk()
        ask.open()
        assertEquals(keepSaves, restoredLines(ask.check).map { it.shown() }, "the lock screen's sign-out asks about the backup file first")
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, ask.check?.line?.key, "locked: it cannot tell what waits")
        assertEquals(2, p.signOutAnswered())
        assertEquals(1, p.queue.entries().size, "the caught login waits through the answered sign-out")
        assertNull(p.queue.publication(), "nothing new is caught while signed out")

        p.signInAgain()
        assertEquals(listOf("Bank", shop), p.names().sorted(), "the next sign-in of the same account saves it into the copy")
        assertEquals(emptyList(), p.content.state.pendingSaves)
        assertEquals(emptyList(), assertNotNull(p.api.snapshot.account).restoredStop, "the new copy is not stopped")
    }

    /** After a catch while locked over a stopped copy, the catch's line and the sign-out question's line are the new ones. */
    @Test
    fun aLoginCaughtWhileLockedOverAStoppedCopyGetsTheStoppedCopyLineAndTheQuestionGetsItsLine() = walk {
        val p = Phone()
        p.copyAtRest()
        p.stopsNow()
        assertTrue(io.silencelen.andvari.app.autofill.copyIsStopped(p.api), "open: the copy is read as stopped")
        p.lockNow()
        assertTrue(io.silencelen.andvari.app.autofill.copyIsStopped(p.api), "locked: the copy is read as stopped")
        val o = p.capture("caught-pass-5")
        assertEquals(AutofillSave.Outcome.QUEUED, o)
        assertEquals(Placeholder.SAVE_QUEUED_COPY_STOPPED, assertIs<UiText.Ph>(io.silencelen.andvari.app.autofill.caughtWords(o, io.silencelen.andvari.app.autofill.copyIsStopped(p.api))).placeholder)
        val ask = p.m.signOutAsk()
        ask.open()
        val lines = caughtLoginsLines(ask.check, p.queue.entries().isNotEmpty(), caughtLoginsWaiting(p.queue, ask.check))
        assertEquals(listOf(Placeholder.SIGN_OUT_CAUGHT_LOGINS_KEPT), lines.map { assertIs<UiText.Ph>(it).placeholder })

        val twin = Phone()
        twin.copyAtRest()
        twin.lockNow()
        val o2 = twin.capture("caught-pass-6")
        assertEquals(AutofillSave.Outcome.QUEUED, o2)
        assertFalse(io.silencelen.andvari.app.autofill.copyIsStopped(twin.api))
        assertEquals(Placeholder.SAVE_QUEUED, assertIs<UiText.Ph>(io.silencelen.andvari.app.autofill.caughtWords(o2, false)).placeholder)
        val ask2 = twin.m.signOutAsk()
        ask2.open()
        // Over a copy that is not stopped the sign-out deletes the account's own caught login: the question says so.
        val lines2 = caughtLoginsLines(ask2.check, twin.queue.entries().isNotEmpty(), caughtLoginsWaiting(twin.queue, ask2.check))
        assertEquals(listOf(Placeholder.SIGN_OUT_CAUGHT_LOGINS_LOST_ONE), lines2.map { assertIs<UiText.Ph>(it).placeholder })
    }

    /**
     * A sign-out of a copy that is not stopped, with logins caught for this account and for another one: the question
     * counts this account's only, and the sign-out deletes those only. The other account's stays, sealed, for its own
     * next sign-in.
     */
    @Test
    fun theSignOutQuestionCountsThisAccountsCaughtLoginsAndTheSignOutDeletesOnlyThose() = walk {
        val p = Phone()
        p.copyAtRest()
        p.lockNow()
        assertEquals(AutofillSave.Outcome.QUEUED, p.capture("caught-pass-7"))
        assertEquals(AutofillSave.Outcome.QUEUED, p.capture("caught-pass-8"))
        val origin = io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(p.instance.origin)
        val another = "{\"v\":${io.silencelen.andvari.core.app.SaveQueue.VERSION},\"origin\":\"$origin\",\"userId\":\"eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee\",\"sealed\":\"AAAA\"}"
        assertTrue(p.queue.add("s-eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee", another.encodeToByteArray()))
        assertEquals(3, p.queue.entries().size)
        val ask = p.m.signOutAsk()
        ask.open()
        val lines = caughtLoginsLines(ask.check, p.queue.entries().isNotEmpty(), caughtLoginsWaiting(p.queue, ask.check))
        val many = assertIs<UiText.Ph>(lines.single())
        assertEquals(Placeholder.SIGN_OUT_CAUGHT_LOGINS_LOST_MANY, many.placeholder)
        assertEquals(listOf("2"), many.args, "this account's two, not the other account's")
        p.signOutAnswered()
        assertEquals(listOf("s-eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee"), p.queue.entries().keys.toList(), "only the other account's stays")
    }

    /**
     * A login caught while locked over a copy that is not stopped, and the next unlock is the one whose sync stops: the
     * stopped copy never reads the queue. Its sign-out, answered in one step from the open vault, keeps the login, and the
     * next sign-in saves it. Held by the same lines of the shared code as above.
     */
    @Test
    fun aLoginCaughtWhileLockedThenTheUnlocksSyncStopsIsKeptAndSavedAtTheNextSignIn() = walk {
        val p = Phone()
        p.copyAtRest()
        p.lockNow()
        assertEquals(AutofillSave.Outcome.QUEUED, p.capture("caught-pass-3"))
        p.serverRestored()
        p.unlockNow()
        runBlocking { p.content.syncQuietly() }
        p.m.onSnapshot(p.api.snapshot)
        p.assertStopped()
        assertEquals(1, p.queue.entries().size, "waiting, unread")
        assertEquals(emptyList(), p.content.state.pendingSaves)
        assertEquals(listOf("Bank"), p.names())

        assertEquals(1, p.signOutAnswered(), "the one-step sign-out: the backup line is all it asks")
        assertEquals(1, p.queue.entries().size, "the caught login waits through the answered sign-out")
        p.signInAgain()
        assertEquals(listOf("Bank", shop), p.names().sorted(), "the next sign-in of the same account saves it into the copy")
    }

    /**
     * After the answered sign-out of a stopped copy and a sign-in again, the copy is not stopped: saves are taken again,
     * and Settings offers its cards that ask the server again.
     */
    @Test
    fun afterTheAnsweredSignOutTheNextSignInTakesSavesAgain() = walk {
        val p = Phone()
        p.copyAtRest()
        p.stopsNow()
        assertFalse(AutofillSave.sessionTakesSaves(p.api.snapshot), "stopped: none")
        assertFalse(askingSectionsOffered(assertNotNull(p.api.snapshot.account)), "stopped: left out")
        assertEquals(1, p.signOutAnswered())
        p.signInAgain()
        assertEquals(emptyList(), assertNotNull(p.api.snapshot.account).restoredStop)
        assertTrue(askingSectionsOffered(assertNotNull(p.api.snapshot.account)), "Settings whole again")
        assertTrue(AutofillSave.sessionTakesSaves(p.api.snapshot), "the new copy takes saves again")
        assertEquals(AutofillSave.Outcome.QUEUED, p.capture("caught-pass-5"))
    }

    /** The twin: a sign-out of a copy that is not stopped takes the queue, as it always did. */
    @Test
    fun aSignOutOfACopyThatIsNotStoppedTakesTheCaughtLogins() = walk {
        val p = Phone()
        p.copyAtRest()
        p.lockNow()
        assertEquals(AutofillSave.Outcome.QUEUED, p.capture("caught-pass-4"))
        assertEquals(1, p.queue.entries().size)
        val ask = p.m.signOutAsk()
        ask.open()
        assertEquals(emptyList(), restoredLines(ask.check), "no backup question")
        assertEquals(2, p.signOutAnswered(), "locked: it cannot tell, so it asks twice")
        assertEquals(0, p.queue.entries().size, "the queue went with the sign-out")
    }

    /**
     * A save with a new file whose upload got no answer is kept to finish beside the copy, which then stops. As it is:
     * the sign-out counts it and asks twice; the backup file holds it; the answered sign-out deletes it, and the
     * next sign-in of the same account does not have it.
     */
    @Test
    fun aSaveWithAFileKeptToFinishBesideAStoppedCopyIsCountedAndInTheBackupAndGoneAfterTheAnsweredSignOut() = walk {
        val p = Phone()
        p.copyAtRest()
        p.server.down = true
        p.content.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, runBlocking { p.content.addAttachment("a.bin", ByteArray(1) { 7 }) })
        assertIs<ActionResult.Failed>(runBlocking { p.content.saveLogin(null, LoginInput("Doc", "me", "pw-doc", listOf("https://doc.test"), "", "", false), null) })
        assertEquals(1, p.content.keptSavesWaiting(), "kept to finish")
        p.server.down = false
        p.stopsNow()
        assertEquals(1, p.content.keptSavesWaiting(), "still kept: a stopped sync finishes nothing")

        val check = assertNotNull(p.api.signOutCheck())
        assertEquals(1, check.unsentChanges, "the sign-out counts it")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        assertEquals(listOf("Bank", "Doc"), p.backupNames().sorted(), "the backup file holds it")

        assertEquals(2, p.signOutAnswered(), "the backup line, then the count")
        p.signInAgain()
        assertEquals(listOf("Bank"), p.names(), "the next sign-in does not have it: the answered sign-out deleted it")
        assertEquals(0, p.content.keptSavesWaiting())
    }

    /**
     * The one-step sign-out through this app's model: a plain sign-out of a stopped copy is refused and deletes nothing;
     * the first confirmation says the backup line, and its one button signs out and deletes the copy.
     */
    @Test
    fun theStoppedCopysOneConfirmationSignsOutAndDeletesTheCopy() = walk {
        val p = Phone()
        p.copyAtRest()
        p.stopsNow()
        val name = p.cacheName()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, runBlocking { p.api.signOut() }, "a sign-out without the question")
        assertEquals(AppPhase.UNLOCKED, p.api.snapshot.phase)
        assertNotNull(p.files.caches[name], "the copy is still there")

        val ask = p.m.signOutAsk()
        ask.open()
        assertEquals(keepSaves, restoredLines(ask.check).map { it.shown() })
        assertNull(ask.check?.line)
        ask.confirm()
        p.m.onSnapshot(p.api.snapshot)
        assertEquals(AppPhase.ENTRY, p.api.snapshot.phase)
        assertTrue(name in p.files.deleted)
        assertNull(p.files.caches[name], "the copy's file is deleted")
    }

    /**
     * The deletion's request leaves before the copy stops (the copy meets the jump at a pull of its own while the server
     * holds the request) and its outcome is not known. A deletion opened over a stopped copy is refused as the server's stop.
     * The forgetting after it, offered on the lock screen: nothing goes before its confirmation; confirmed, the copy and
     * its mark go and the first screen follows.
     */
    @Test
    fun theForgettingAfterAnUnknownDeletionSentBeforeTheStopDeletesTheStoppedCopyAfterItsConfirmation() = walk {
        val p = Phone()
        p.copyAtRest()
        val name = p.cacheName()
        val personal = assertNotNull(p.instance.account(alice).personalWrap).vaultId
        p.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        p.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        p.server.during[WireRoute.ACCOUNT_DELETE] = {
            p.serverRestored()
            p.content.syncQuietly()
        }
        assertEquals(PlainResult.DONE, p.done { settings.openDeletion() })
        assertEquals(DeletionResult.OUTCOME_UNKNOWN, p.done { settings.deleteAccount(assertNotNull(snapshot.account?.deletion), alice, strong, null) })
        assertTrue(p.server.during.isEmpty(), "the copy met the jump while the deletion's request was held")
        assertNotNull(p.mark(), "the copy stopped meanwhile and carries its mark")
        assertEquals(AppPhase.UNLOCKED, p.api.snapshot.phase, "the open copy, its deletion's outcome unknown")
        p.lockNow()
        assertTrue(assertNotNull(p.api.snapshot.locked).deletionOutcomeUnknown, "the lock screen offers it")
        val check = assertNotNull(p.api.forgetAfterUnknownDeletionCheck())
        assertTrue(check.restoredStop, "the check carries the stop")
        assertFalse(name in p.files.deleted, "nothing deleted before the confirmation")
        assertNotNull(p.mark(), "the copy keeps its mark before the confirmation")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, check.restoredLine?.key)
        val second = forgetUnknownLines(check, confirming = true).map { it.shown() }
        val restored = assertNotNull(check.restoredLine)
        assertEquals(listOf(restored, check.confirmLine, check.unsentLine).map { UiText.of(it).shown() }, second, "the second step starts with the restored line")
        assertEquals(PlainResult.DONE, p.done { forgetAfterUnknownDeletion(check) })
        assertEquals(AppPhase.ENTRY, p.api.snapshot.phase)
        assertTrue(name in p.files.deleted, "the stopped copy is deleted")
        assertNull(p.files.caches[name], "with its mark")
        // The first screen as for a device that holds nothing: no kept account is offered, so nothing on it leads to a
        // copy.
        assertIs<EntryScreen.FirstRun>(p.api.snapshot.entry)
        assertNull(p.api.snapshot.keptSignedOut)
    }

    /**
     * "Forget this server" over a stopped copy with a change waiting, through the road its button takes: the plain call
     * and the question alone delete nothing; the person's confirmation of the check deletes the copy and its mark, and
     * the restored server is sent none of the waiting changes by any of it.
     */
    @Test
    fun forgetThisServerOverAStoppedCopyDeletesOnlyAfterTheConfirmationAndSendsTheServerNothing() = walk {
        val p = Phone()
        p.copyAtRest()
        val name = p.cacheName()
        p.server.down = true
        p.content.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, runBlocking { p.content.addAttachment("a.bin", ByteArray(1) { 7 }) })
        assertIs<ActionResult.Failed>(runBlocking { p.content.saveLogin(null, LoginInput("Waiting", "me", "pw-waiting", listOf("https://waiting.test"), "", "", false), null) })
        p.server.down = false
        val pushed = p.server.items.map { it.itemId }
        p.stopsNow()
        val instance = assertNotNull(p.api.snapshot.instance)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, runBlocking { p.api.instance.forgetServer(instance) })
        val check = assertNotNull(p.api.instance.forgetServerCheck(instance))
        assertEquals(listOf(CopyKey.RESTORED_KEEP_SAVES_FORGET, CopyKey.RESTORED_UNSENT_ONE), forgetCheckLines(check).first.map { it.key })
        assertTrue(forgetCheckLines(check).second)
        assertEquals(AppPhase.UNLOCKED, p.api.snapshot.phase, "the question alone deletes nothing")
        assertNotNull(p.files.caches[name], "the copy is still there")
        assertNotNull(p.mark(), "with its mark")
        assertFalse(name in p.files.deleted)
        p.m.forgetServerRoad(instance, check) { }
        p.m.onSnapshot(p.api.snapshot)
        assertEquals(AppPhase.ENTRY, p.api.snapshot.phase)
        assertTrue(name in p.files.deleted, "the copy is deleted after the confirmation")
        assertNull(p.files.caches[name], "with its mark")
        assertEquals(pushed, p.server.items.map { it.itemId }, "the restored server received none of the waiting changes")
    }

    /** The lines the second step of "Forget the earlier account" draws, as shown, beside the keys the shared code handed. */
    private fun drawnBesideKeys(confirm: EarlierAccountKnown): Pair<List<String>, List<CopyKey>> {
        val drawn = earlierAccountLines(confirm).map { it.shown() }
        val offset = if (confirm.confirmTitle != null) 1 else 0
        assertEquals(offset + confirm.confirmLines.size, drawn.size, "every line the shared code hands is drawn")
        return drawn.drop(offset) to confirm.confirmLines.map { it.key }
    }

    /**
     * The earlier account's question, over a stopped real copy kept at rest (the account made again under the address, the
     * session lost): the line that says the stopped copy goes is among the lines handed and is drawn in its place. The twin:
     * the same road over a copy that is not stopped hands no such line and draws none.
     */
    @Test
    fun theEarlierAccountsQuestionDrawsTheStoppedCopysLineOnlyOverAStoppedCopy() = walk {
        val stopped = Phone()
        stopped.copyAtRest()
        stopped.stopsNow()
        assertNotNull(stopped.mark(), "the copy carries the mark")
        stopped.restartedWithoutSession()
        stopped.instance.accounts.remove(alice)
        Phone(stopped.instance).register()
        val confirm = stopped.toEarlierAccountConfirmation()
        assertTrue(confirm.keptCopy, "the copy is kept")
        assertTrue(confirm.restoredStop, "the question carries the stop")
        val (drawn, keys) = drawnBesideKeys(confirm)
        val at = keys.indexOf(CopyKey.REMADE_ACCOUNT_CONFIRM_STOPPED_COPY)
        assertTrue(at >= 0, "the shared code hands the line")
        assertEquals(1, keys.count { it == CopyKey.REMADE_ACCOUNT_CONFIRM_STOPPED_COPY })
        assertEquals(UiText.of(confirm.confirmLines[at]).shown(), drawn[at], "drawn in the place it is handed")

        val plain = Phone()
        plain.copyAtRest()
        assertNull(plain.mark(), "twin: the copy carries no mark")
        plain.restartedWithoutSession()
        plain.instance.accounts.remove(alice)
        Phone(plain.instance).register()
        val twin = plain.toEarlierAccountConfirmation()
        assertTrue(twin.keptCopy, "twin: the copy is kept")
        assertFalse(twin.restoredStop, "twin: the question carries no stop")
        val (twinDrawn, twinKeys) = drawnBesideKeys(twin)
        assertFalse(CopyKey.REMADE_ACCOUNT_CONFIRM_STOPPED_COPY in twinKeys, "twin: the shared code hands no such line")
        assertFalse(UiText.of(CopyKey.REMADE_ACCOUNT_CONFIRM_STOPPED_COPY).shown() in twinDrawn, "twin: none is drawn")
    }

    /**
     * The backup screen over a stopped copy with a save kept to finish: what it counts in all is every
     * item the copy holds, the kept save with the rest, and the backup file written holds that many. The twin, the same
     * copy before it stopped, counts the one it held.
     */
    @Test
    fun theBackupScreenCountsTheKeptSaveOfAStoppedCopyAndTheFileHoldsAsMany() = walk {
        val p = Phone()
        p.copyAtRest()
        assertEquals(ActionResult.Ok, runBlocking { p.content.openExport(ExportKind.BACKUP) })
        val before = assertNotNull(p.content.state.exporting)
        assertEquals(1, before.count, "twin: one item before the stop")

        p.server.down = true
        p.content.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, runBlocking { p.content.addAttachment("a.bin", ByteArray(1) { 7 }) })
        assertIs<ActionResult.Failed>(runBlocking { p.content.saveLogin(null, LoginInput("Doc", "me", "pw-doc", listOf("https://doc.test"), "", "", false), null) })
        p.server.down = false
        p.stopsNow()
        assertEquals(1, p.content.keptSavesWaiting(), "kept to finish")

        assertEquals(ActionResult.Ok, runBlocking { p.content.openExport(ExportKind.BACKUP) })
        val view = assertNotNull(p.content.state.exporting)
        assertEquals(2, view.count, "the screen's count holds the kept save")
        assertEquals(view.count, p.backupNames().size, "the file written holds as many")
    }
}
