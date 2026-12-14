package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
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
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A followed move of the server on this computer, with the shared code's real engine over this computer's real stores
 * ([DesktopHome]) as [TrustSeam] wires them. Where the person keeps the sign-in here, the copy at rest holds the changes
 * the server has not taken yet; the move carries that copy, all its files together, to the new address's name, so the
 * changes wait there and go to the server at its new address. Nothing is put over a file that is already there.
 */
class FollowedMoveCarriesCopyAtRestTest {
    private companion object {
        const val EMAIL = "alice@example.com"
        const val MOVED = "https://moved.example"

        /** The names SQLite gives the files beside a database: the database's name and one of these. */
        val BESIDE = listOf("-wal", "-shm", "-journal")
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** The test server: an honest item plane; answers set for a route; each change it applied, with the address it came in at. */
    private class ItemServer(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L
        val items = ArrayList<SyncItem>()
        val answers = HashMap<WireRoute, WireResult<String>>()

        /** The address of the request being answered. */
        var door: String? = null

        /** Each change applied, as (address it came in at, item id). */
        val applied = ArrayList<Pair<String?, String>>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            answers[route]?.let { set ->
                return when (set) {
                    is WireResult.Ok -> WireResult.Ok(decode(set.value), set.status)
                    is WireResult.Refused -> set
                    is WireResult.NoAnswer -> set
                }
            }
            return when (route) {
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
                        applied += door to m.itemId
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

    /** The one server as reached at the address [at]: each request it answers is marked with that address. */
    private class Door(private val at: String, private val server: ItemServer) : WireClient {
        override val origin: String get() = server.origin
        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            server.door = at
            try {
                return server.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            } finally {
                server.door = null
            }
        }
    }

    /**
     * The real cache files, with the last file opened (its name and account), every rename with its answer, and in
     * order each file opened, each mark read and each rename asked, as (what, file name).
     */
    private class Recording(private val inner: VaultCacheFiles) : VaultCacheFiles by inner {
        var last: Pair<String, String>? = null
        val renames = ArrayList<Triple<String, String, Boolean>>()
        val events = ArrayList<Pair<String, String>>()
        override fun open(fileName: String, userId: String): VaultCache {
            last = fileName to userId
            events += "open" to fileName
            return inner.open(fileName, userId)
        }

        override fun stopMarked(fileName: String, userId: String): Boolean? {
            events += "mark" to fileName
            return inner.stopMarked(fileName, userId)
        }

        override fun rename(from: String, to: String): Boolean {
            events += "rename" to from
            return inner.rename(from, to).also { renames += Triple(from, to, it) }
        }
    }

    private class Run(val home: DesktopHome, val api: EngineDesktopAppApi, val m: TrustModel, val files: Recording, val server: ItemServer)

    /** One start of the app over a new folder, as [TrustSeam] builds it, on a computer with no key store. */
    private fun newRun(name: String): Run {
        val instance = FakeInstance(crypto)
        val server = ItemServer(instance)
        val dir = java.nio.file.Files.createTempDirectory("andvari-move-carry-$name").toFile()
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val files = Recording(home.cacheFiles)
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test",
                transport = BearerTransport(mapOf(instance.origin to Door(instance.origin, server), MOVED to Door(MOVED, server))),
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        return Run(home, api, m, files, server)
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun Run.signUp() {
        val a = api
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
        m.onSnapshot(api.snapshot)
    }

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    private suspend fun Run.unlock() {
        assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
        m.onSnapshot(api.snapshot)
    }

    private fun Run.lock() {
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    /** The files in the cache folder whose names begin with [name]. */
    private fun Run.named(name: String): List<String> = home.cacheDir.listFiles().orEmpty().map { it.name }.filter { it.startsWith(name) }.sorted()

    private fun Run.listing(): List<String> = home.cacheDir.listFiles().orEmpty().map { it.name }.sorted()

    /**
     * Signed up with the sign-in kept on this computer (a copy at rest), one login saved and sent; then a second saved while
     * the server takes no change, so one change waits in the copy; open. [beforeTheChange] runs just before the second
     * login is saved. Answers the copy's file name and its account.
     */
    private suspend fun Run.changeWaitingAtRest(beforeTheChange: () -> Unit = {}): Pair<String, String> {
        signUp()
        m.setKeepSignIn(true)
        m.answerNoKeyStore(true)
        assertTrue(m.keepSignIn.value)
        lock()
        unlock()
        val copy = assertNotNull(files.last, "bed: a copy opened")
        assertTrue(File(home.cacheDir, copy.first).isFile, "bed: the copy is at rest")
        val c = assertNotNull(api.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(1, server.items.size, "bed: the first change reached the server")
        server.answers[WireRoute.PUSH] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        beforeTheChange()
        assertEquals(ActionResult.Ok, assertNotNull(api.content).saveLogin(null, login("Shop"), null))
        assertEquals(1, server.items.size, "bed: the second change did not reach the server")
        assertEquals(1, api.signOutCheck()?.unsentChanges, "bed: one change waits")
        return copy
    }

    /** The server's next card names the new address; a sync sees it. Answers the card on show. */
    private suspend fun Run.serverMoves(): InstanceCardState.Moved {
        val s = server.instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), MOVED, "Home", s.kind,
                "99999999-9999-4999-8999-999999999999", Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        assertNotNull(api.content).syncQuietly()
        m.onSnapshot(api.snapshot)
        return movedCard()
    }

    private fun Run.movedCard(): InstanceCardState.Moved =
        assertIs<InstanceCardState.Moved>(assertNotNull(api.snapshot.instance, "bed: a server on show").card, "bed: the card says the server moved")

    private suspend fun Run.follow(card: InstanceCardState.Moved) {
        assertEquals(MoveResult.DONE, api.instance.followMove(card))
        m.onSnapshot(api.snapshot)
    }

    /** The bytes of each file whose name begins with [name], by the part of its name after [name]. */
    private fun Run.bytesOf(name: String): Map<String, ByteArray> =
        named(name).associate { it.removePrefix(name) to File(home.cacheDir, it).readBytes() }

    /** The copy at rest with a change waiting, the server moved, the move followed while open: the change goes to the new address. */
    @Test
    fun theWaitingChangeGoesWithTheCopyAndIsSentAtTheNewAddress() = runBlocking<Unit> {
        withTimeout(120_000) {
            val r = newRun("proof")
            val (oldName, user) = r.changeWaitingAtRest()
            val newName = ItemCacheNames.fileName(crypto, MOVED, user)
            val card = r.serverMoves()
            val before = r.server.applied.size
            r.follow(card)
            r.server.answers.remove(WireRoute.PUSH)

            assertEquals(newName, r.files.last?.first, "the copy opens at the new address's name")
            assertEquals(emptyList(), r.named(oldName), "no file of the copy is left under the old name")
            assertEquals(ActionResult.Ok, assertNotNull(r.api.content).syncQuietly())
            val sent = r.server.applied.drop(before)
            assertEquals(1, sent.size, "the waiting change is sent once: $sent")
            assertEquals(MOVED, sent.single().first, "it is sent at the new address")
            assertEquals(2, r.server.items.size, "the server holds both changes")
            assertEquals(0, r.api.signOutCheck()?.unsentChanges, "nothing waits any more")
        }
    }

    /** A file already at the new address's name: the rename answers false, and both files stay as they were. */
    @Test
    fun aFileAtTheNewNameIsNeverReplaced() = runBlocking<Unit> {
        withTimeout(120_000) {
            val r = newRun("taken")
            val (oldName, user) = r.changeWaitingAtRest()
            val newName = ItemCacheNames.fileName(crypto, MOVED, user)
            r.serverMoves()
            r.lock()
            // Another database already stands at the new name.
            SqliteVaultCacheFiles(r.home.cacheDir.absolutePath) { true }.open(newName, user).close()
            val old = r.bytesOf(oldName)
            val there = r.bytesOf(newName)
            assertTrue("" in old && "" in there, "bed: both databases are there")
            val listing = r.listing()

            r.follow(r.movedCard())

            assertEquals(listOf(Triple(oldName, newName, false)), r.files.renames.filter { it.first == oldName }, "the rename answers false")
            assertEquals(listing, r.listing(), "no file is made or moved")
            assertEquals(old.keys, r.bytesOf(oldName).keys)
            old.forEach { (k, v) -> assertContentEquals(v, r.bytesOf(oldName)[k], "the old file$k is as it was") }
            assertEquals(there.keys, r.bytesOf(newName).keys)
            there.forEach { (k, v) -> assertContentEquals(v, r.bytesOf(newName)[k], "the file$k at the new name is as it was") }
        }
    }

    /** A file beside the database at the new name is enough: nothing of the copy moves. */
    @Test
    fun aFileBesideTheNewNameKeepsTheWholeCopyWhereItIs() = runBlocking<Unit> {
        withTimeout(120_000) {
            val r = newRun("beside")
            val (oldName, user) = r.changeWaitingAtRest()
            val newName = ItemCacheNames.fileName(crypto, MOVED, user)
            r.lock()
            File(r.home.cacheDir, newName + BESIDE.first()).writeBytes(byteArrayOf(1, 2, 3))
            val old = r.bytesOf(oldName)
            val listing = r.listing()

            assertFalse(r.home.cacheFiles.rename(oldName, newName), "the rename answers false")
            assertEquals(listing, r.listing(), "no file is made or moved")
            old.forEach { (k, v) -> assertContentEquals(v, r.bytesOf(oldName)[k], "the old file$k is as it was") }
            assertContentEquals(byteArrayOf(1, 2, 3), File(r.home.cacheDir, newName + BESIDE.first()).readBytes())
        }
    }

    /** The sign-in not kept here: no copy at rest; the move is followed as before and no file is renamed or made. */
    @Test
    fun noCopyAtRestMovesNoFile() = runBlocking<Unit> {
        withTimeout(120_000) {
            val r = newRun("memory")
            r.signUp()
            assertFalse(r.m.keepSignIn.value, "bed: the sign-in is not kept")
            val card = r.serverMoves()
            val listing = r.listing()
            assertTrue(listing.none { it.startsWith("vault-") }, "bed: no copy at rest: $listing")

            r.follow(card)

            assertEquals(MOVED, r.api.snapshot.instance?.label?.origin, "the move is followed")
            assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase)
            assertEquals(listing, r.listing(), "no file is made or moved")
            assertTrue(r.files.renames.all { it.third }, "nothing to carry: ${r.files.renames}")
        }
    }

    /**
     * The state after the app stopped with the copy open: the database and the files SQLite keeps beside it. The move,
     * followed while locked, carries every one of them; the copy opens at the new name with the change still waiting.
     */
    @Test
    fun theFilesBesideTheDatabaseGoWithIt() = runBlocking<Unit> {
        withTimeout(120_000) {
            val r = newRun("beside-files")
            val (oldName, user) = r.changeWaitingAtRest()
            val newName = ItemCacheNames.fileName(crypto, MOVED, user)
            r.serverMoves()
            // While the copy is open its files are as they would be left by a stop of the app.
            val open = r.bytesOf(oldName)
            assertTrue(BESIDE.first() in open, "bed: the open copy keeps its write-ahead file: ${open.keys}")
            r.lock()
            open.forEach { (k, v) -> File(r.home.cacheDir, oldName + k).writeBytes(v) }
            assertEquals(open.keys.map { oldName + it }.sorted(), r.named(oldName), "bed: the files as the stop left them")

            r.follow(r.movedCard())

            assertEquals(emptyList(), r.named(oldName), "no file whose name begins with the old name is left")
            assertEquals(open.keys.map { newName + it }.sorted(), r.named(newName), "every file is at the new name")
            open.forEach { (k, v) -> assertContentEquals(v, File(r.home.cacheDir, newName + k).readBytes(), "the file$k is carried as it was") }
            r.unlock()
            assertEquals(newName, r.files.last?.first, "the copy opens at the new name")
            assertEquals(1, r.api.signOutCheck()?.unsentChanges, "the change still waits")
            r.server.answers.remove(WireRoute.PUSH)
            val before = r.server.applied.size
            assertEquals(ActionResult.Ok, assertNotNull(r.api.content).syncQuietly())
            assertEquals(listOf(MOVED), r.server.applied.drop(before).map { it.first }, "the change is sent once, at the new address")
        }
    }

    /**
     * A change that lives only in the copy's write-ahead file, as a stop part way leaves it (the database file is as it
     * was before the change): the move, followed while locked, opens nothing of the copy before its rename; after the
     * unlock the change is sent once, at the new address.
     */
    @Test
    fun aChangeOnlyInTheWriteAheadFileIsSentOnceAfterALockedFollow() = runBlocking<Unit> {
        withTimeout(120_000) {
            val r = newRun("write-ahead-only")
            var database: ByteArray? = null
            val (oldName, user) = r.changeWaitingAtRest { database = r.bytesOf(assertNotNull(r.files.last).first)[""] }
            val newName = ItemCacheNames.fileName(crypto, MOVED, user)
            r.serverMoves()
            val open = r.bytesOf(oldName)
            assertTrue(BESIDE.first() in open, "bed: the open copy keeps its write-ahead file: ${open.keys}")
            assertContentEquals(assertNotNull(database, "bed: the database read before the change"), open[""], "bed: the change is only in the write-ahead file")
            r.lock()
            open.forEach { (k, v) -> File(r.home.cacheDir, oldName + k).writeBytes(v) }
            assertEquals(open.keys.map { oldName + it }.sorted(), r.named(oldName), "bed: the files as the stop left them")
            r.files.events.clear()

            r.follow(r.movedCard())
            val atTheFollow = r.files.events.filter { it.second.startsWith(oldName) }

            r.unlock()
            assertEquals(newName, r.files.last?.first, "the copy opens at the new name")
            assertEquals(1, r.api.signOutCheck()?.unsentChanges, "the change still waits")
            r.server.answers.remove(WireRoute.PUSH)
            val before = r.server.applied.size
            assertEquals(ActionResult.Ok, assertNotNull(r.api.content).syncQuietly())
            assertEquals(listOf(MOVED), r.server.applied.drop(before).map { it.first }, "the change is sent once, at the new address")
            assertEquals(2, r.server.items.size, "the server holds both changes")
            assertEquals("rename", atTheFollow.firstOrNull()?.first, "nothing of the copy is opened before its rename: $atTheFollow")
        }
    }

    /** After the move, the count the sign-out shows includes the carried change. */
    @Test
    fun theSignOutCountsTheCarriedChange() = runBlocking<Unit> {
        withTimeout(120_000) {
            val r = newRun("count")
            r.changeWaitingAtRest()
            r.follow(r.serverMoves())
            assertEquals(1, r.api.signOutCheck()?.unsentChanges, "the carried change is counted")
        }
    }
}
