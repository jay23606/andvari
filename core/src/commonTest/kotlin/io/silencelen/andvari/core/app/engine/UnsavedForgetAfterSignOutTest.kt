package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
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
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.LogAppendRequest
import io.silencelen.andvari.core.model.wire.LogAppendResponse
import io.silencelen.andvari.core.model.wire.LogHead
import io.silencelen.andvari.core.model.wire.LogPage
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncGrant
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncLogHead
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.KnownHashes
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.VaultLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forget this server" takes what a lock overtook of every account of that server, also of an account that signed out
 * before (it is then no longer among the accounts the device holds), in the same process and in a new one, whichever
 * account is signed in when the person forgets it. A sign-out with no forgetting still tells the line at the next
 * sign-in, and forgetting another server takes nothing of this one.
 */
class UnsavedForgetAfterSignOutTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"
    private val bob = "bob@example.com"

    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache = caches.getOrPut(fileName) {
            object : VaultCache by InMemoryVaultCache() {
                override val durable = true
            }
        }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    /** The platform's files of the content's kept records, shared by every process of one device. */
    private class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }

        /** The names that hold something. */
        fun holds(): List<String> = (records.filterValues { it.read() != null }.keys + blobSets.filterValues { it.ids().isNotEmpty() }.keys).sorted()
    }

    private inner class Server(val instance: FakeInstance) {
        val logs = LinkedHashMap<String, MutableList<String>>()
        val meta = HashMap<String, String>()
        val grants = HashMap<Pair<String, String>, SyncGrant>()
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L
        var afterSync: (() -> Unit)? = null
        var onPush: (() -> WireResult<Nothing>?)? = null
        var forbid = false

        private fun head(log: List<String>) = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last())))

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        fun client(caller: () -> String?): WireClient = object : WireClient {
            override val origin: String = instance.origin
            override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                instance.callBytes(route, pathParams, query, body, authenticated, decode)

            override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> =
                instance.fetchBytes(route, pathParams, query, authenticated)

            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

            override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

            private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                val user = caller()
                fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
                return when (route) {
                    WireRoute.CLIENT_POLICY -> if (forbid) ok(policy()) else instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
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
                        val mine = grants.values.filter { it.userId == user }
                        val personal = instance.accounts.values.firstOrNull { it.userId == user }?.personalWrap?.vaultId
                        val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty() + mine.mapNotNull { g ->
                            val log = logs[g.vaultId] ?: return@mapNotNull null
                            SyncVault(g.vaultId, "shared", rev, meta[g.vaultId].orEmpty(), 0, SyncLogHead(log.size - 1L, head(log)))
                        }
                        val served = items.values.filter { i -> i.vaultId == personal || mine.any { it.vaultId == i.vaultId } }
                        afterSync?.let { afterSync = null; it() }
                        ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, mine, served, emptyList<String>(), emptyList(), 0, 0)))
                    }
                    WireRoute.PUSH -> {
                        onPush?.let { hook -> onPush = null; hook()?.let { return it } }
                        val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                        val results = req.mutations.map { m ->
                            val r = rev++
                            val body = m.item
                            items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                                body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                            MutationResult(m.mutationId, "applied", newItemRev = r)
                        }
                        ok(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                    }
                    WireRoute.LOG_FETCH -> {
                        val log = logs[pathParams.getValue("vaultId")] ?: return WireResult.Refused(403, WireError("no_grant", "m"))
                        val from = ((query?.removePrefix("after=")?.toLong() ?: -1) + 1).toInt()
                        val page = if (from < log.size) log.subList(from, log.size).toList() else emptyList()
                        ok(WireJson.json.encodeToString(LogPage.serializer(), LogPage(page, LogHead(log.size - 1L, head(log), 0), deleted = null)))
                    }
                    WireRoute.LOG_APPEND -> {
                        val vaultId = pathParams.getValue("vaultId")
                        val log = logs.getOrPut(vaultId) { ArrayList() }
                        val req = WireJson.json.decodeFromString(LogAppendRequest.serializer(), bodyJson!!)
                        if (req.entry !in log) {
                            val frame = Bytes.fromB64(req.entry)
                            val prior = if (log.isEmpty()) null else VaultLog.replay(crypto, vaultId, log.map { Bytes.fromB64(it) }, from = null, known = KnownHashes.NONE_HELD).state
                            if (VaultLog.verify(crypto, vaultId, prior, frame, KnownHashes.NONE_HELD) !is Checked.Ok) return WireResult.Refused(400, WireError("bad_entry", "m"))
                            log += req.entry
                            when (val entry = VaultLog.parse(crypto, frame).valueOrNull()?.entry) {
                                is LogEntry.Genesis -> grants[vaultId to user!!] = SyncGrant(vaultId, user, "owner", req.wrappedVk!!, rev)
                                is LogEntry.Add -> grants[vaultId to entry.member] = SyncGrant(vaultId, entry.member, entry.role.literal, "", rev, req.grant)
                                is LogEntry.Remove -> grants.remove(vaultId to entry.member)
                                else -> {}
                            }
                            req.metaBlob?.let { meta[vaultId] = it }
                        }
                        ok(WireJson.json.encodeToString(LogAppendResponse.serializer(), LogAppendResponse(rev++, LogHead(log.size - 1L, head(log), 0), null)))
                    }
                    WireRoute.VAULTS_DELETED -> ok("[]")
                    WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                }
            }
        }
    }

    /** A device state that writes like [MemoryDeviceState] until told not to: for every key, or for the one in [failKey]. */
    private class FlakyState(private val inner: MemoryDeviceState = MemoryDeviceState()) : DeviceState by inner {
        var failAll = false
        var failKey: String? = null
        override fun set(key: String, value: String?) {
            if (failAll || key == failKey) error("unwritable")
            inner.set(key, value)
        }
    }

    /** One device: what a new process of it finds again is [state], [secure], [files] and [disk] (null: no disk). */
    private class Device(val platform: AppPlatform, val keep: Boolean, val disk: Disk?) {
        val state = FlakyState()
        val secure = MemoryDeviceState()
        val files = Files()
    }

    private class World(val server: Server, val device: Device, val transport: BearerTransport, val app: EngineAppApi) {
        var aliceId: String = ""
    }

    /** A process of [device]: a new [EngineAppApi] over what the device keeps. */
    private fun appOn(server: Server, device: Device): World {
        var self: EngineAppApi? = null
        val client = server.client { self?.keeper?.session?.userId }
        val transport = BearerTransport(mapOf(server.instance.origin to client))
        val app = EngineAppApi(
            AppEngine(device.platform, "Device", transport, device.state, device.secure, crypto,
                { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = device.files, keepsAtRest = { device.keep }, contentStores = device.disk?.let { ContentStores(crypto, it) }),
        )
        self = app
        app.linksFlow.answersPollMs = Long.MAX_VALUE
        app.start()
        return World(server, device, transport, app)
    }

    private fun appOn(server: Server, platform: AppPlatform, keep: Boolean, disk: Disk?): World = appOn(server, Device(platform, keep, disk))

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun open(a: EngineAppApi, email: String) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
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

    private fun endsAtTheNextContact(w: World) {
        w.transport.expired += "at-${w.app.keeper.session!!.deviceId}"
        w.transport.refreshAnswer = { WireResult.Refused(401, WireError("refresh_reuse", "x")) }
    }

    private suspend fun iphone(server: Server, disk: Disk?): World {
        open(appOn(server, AppPlatform.WINDOWS, true, null).app, alice)
        val w = appOn(server, AppPlatform.IOS, true, disk)
        assertEquals(SignInAnswer.DONE, signIn(w, alice))
        assertFalse(w.app.vault!!.keptAtRest, "bed: in memory")
        assertEquals(ActionResult.Ok, w.app.content!!.refresh())
        return w
    }

    private suspend fun computerKeepOff(server: Server, disk: Disk?): World {
        val w = appOn(server, AppPlatform.WINDOWS, false, disk)
        val a = w.app
        open(a, alice)
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.vault!!.keptAtRest, "bed: in memory")
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        return w
    }

    private suspend fun phoneForbidden(server: Server, disk: Disk?): World {
        open(appOn(server, AppPlatform.WINDOWS, true, null).app, alice)
        server.forbid = true
        val w = appOn(server, AppPlatform.ANDROID, true, disk)
        val a = w.app
        assertEquals(SignInAnswer.DONE, signIn(w, alice))
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.vault!!.keptAtRest, "bed: in memory")
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        return w
    }

    private val devices: List<Pair<String, suspend (Server, Disk?) -> World>> = listOf(
        "iphone" to { s, d -> iphone(s, d) },
        "computer without Keep me signed in" to { s, d -> computerKeepOff(s, d) },
        "phone under a policy that forbids a copy" to { s, d -> phoneForbidden(s, d) },
    )

    /** Every device, with the platform's disk and with none. */
    private fun beds(): List<Triple<Int, Boolean, String>> =
        listOf(true, false).flatMap { disk -> devices.indices.map { Triple(it, disk, devices[it].first + if (disk) ", disk" else ", no disk") } }

    private suspend fun signIn(w: World, email: String): SignInAnswer {
        val a = w.app
        w.transport.expired.clear()
        w.transport.refreshAnswer = null
        val form = when (val now = a.snapshot.entry) {
            is EntryScreen.SignIn -> now
            else -> {
                if (a.snapshot.phase == AppPhase.LOCKED) a.signInAgain(assertNotNull(a.snapshot.locked))
                a.entry.openSignIn(a.at())
                a.entry.openPasswordSignIn(a.at())
                assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), w.server.instance.origin))
                val gate = a.snapshot.entry
                if (gate is EntryScreen.TrustGate) {
                    assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(gate))
                    a.at<EntryScreen.SignIn>()
                } else assertIs<EntryScreen.SignIn>(gate)
            }
        }
        return a.entry.submitSignIn(form, email, strong)
    }

    private fun csv(n: Int, prefix: String) = buildString {
        append("name,url,username,password,note\n")
        for (i in 1..n) append("$prefix$i,https://$prefix$i.test,u$i,pw$i,\n")
    }.encodeToByteArray()

    private fun lines(a: EngineAppApi): List<String> = a.content?.state?.lockCut.orEmpty().map {
        when (it.kind) {
            LockCutKind.CSV_IMPORT -> "import ${it.done}/${it.total}"
            LockCutKind.SAVE -> "save ${it.name}"
            else -> "${it.kind}"
        }
    }

    /** A lock overtakes an import of 201: 200 are kept, the line waits for alice's next opening. */
    private suspend fun endedWith201(device: Int, server: Server, disk: Disk?): World {
        val w = devices[device].second(server, disk)
        val a = w.app
        w.aliceId = assertNotNull(a.keeper.session).userId
        assertEquals(ActionResult.Ok, a.content!!.importCsv(csv(201, "I")))
        server.afterSync = { endsAtTheNextContact(w) }
        assertEquals(ActionResult.NotDone(null), a.content!!.confirmImport())
        assertEquals(AppPhase.LOCKED, a.snapshot.phase)
        return w
    }

    /** A sign-in whose opening the person never sees: a second end closes it, and the line waits on. */
    private suspend fun anUnseenSignIn(w: World) {
        w.server.onPush = { endsAtTheNextContact(w); WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
        signIn(w, alice)
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "bed: the second end closed the sign-in's opening")
    }

    private suspend fun signOut(a: EngineAppApi, bed: String) {
        val check = assertNotNull(a.signOutCheck(), "$bed: a check")
        assertEquals(PlainResult.DONE, if (check.needsConfirmation) a.signOutConfirmed(check) else a.signOut(), "$bed: signed out")
    }

    /** The server's card on the first screens, reached the way a person reaches it there. */
    private suspend fun forgetTheServer(w: World, bed: String) {
        val a = w.app
        val card = a.snapshot.instance ?: run {
            a.entry.openSignIn(a.at())
            a.entry.openPasswordSignIn(a.at())
            assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), w.server.instance.origin))
            (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
            assertNotNull(a.snapshot.instance, "$bed: a card to forget, on ${a.snapshot.entry}")
        }
        assertEquals(PlainResult.DONE, a.instance.forgetServer(card), "$bed: forgotten")
    }

    /** The record of what a lock overtook of [userId] at [w]'s server on the device's disk; null: none (or no disk). */
    private fun record(w: World, userId: String): ByteArray? =
        w.device.disk?.records?.get(ItemCacheNames.keptPrefix(crypto, w.server.instance.origin, userId) + ContentStores.UNSAVED)?.read()

    private fun bounded(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(180_000) { body() } }

    // ---- attack 1: a sign-out, then "Forget this server", then the same account signs in again ----

    @Test fun aSignOutThenForgetThisServer_theNextSignInTellsNothing_andTheDiskHoldsNothingOfTheAccount() = bounded {
        for ((device, disk, bed) in beds()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server, if (disk) Disk() else null)
            val a = w.app
            anUnseenSignIn(w)
            signOut(a, bed)
            if (disk) assertNotNull(record(w, w.aliceId), "$bed: the record outlasts the sign-out")
            forgetTheServer(w, bed)
            assertNull(record(w, w.aliceId), "$bed: Forget this server took the record")
            assertEquals(emptyList(), w.device.disk?.holds().orEmpty(), "$bed: nothing of the account on the disk")
            assertEquals(SignInAnswer.DONE, signIn(w, alice), "$bed: signs in again")
            assertEquals(emptyList(), lines(a), "$bed: Forget this server took the line")
        }
    }

    /** The iPhone and the computer: the phone's bed signs alice in under the policy, which this bed's second account does not pass. */
    @Test fun aSignOutThenAnotherAccountSignsInAndForgetsTheServer_theFirstAccountsNextSignInTellsNothing() = bounded {
        for ((device, disk, bed) in beds().filter { it.first != 2 }) {
            val server = Server(FakeInstance(crypto))
            open(appOn(server, AppPlatform.WINDOWS, true, null).app, bob)
            val w = endedWith201(device, server, if (disk) Disk() else null)
            val a = w.app
            anUnseenSignIn(w)
            signOut(a, bed)
            assertEquals(SignInAnswer.DONE, signIn(w, bob), "$bed: bob signs in")
            assertEquals(emptyList(), lines(a), "$bed: bob never hears alice's line")
            a.content?.state?.noticeToken?.let { a.content!!.noticeShown(it) }
            forgetTheServer(w, "$bed, bob")
            assertNull(record(w, w.aliceId), "$bed: alice's record went with bob's forgetting")
            assertEquals(SignInAnswer.DONE, signIn(w, alice), "$bed: alice signs in again")
            assertEquals(emptyList(), lines(a), "$bed: Forget this server took alice's line too")
        }
    }

    // ---- attack 2: a new process between the sign-out and the forgetting ----

    @Test fun aNewProcessBetweenTheSignOutAndTheForgetting_theRecordStillGoes() = bounded {
        for (device in devices.indices) {
            val bed = devices[device].first
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server, Disk())
            anUnseenSignIn(w)
            signOut(w.app, bed)
            assertNotNull(record(w, w.aliceId), "$bed: kept across the sign-out")
            val next = appOn(server, w.device).also { it.aliceId = w.aliceId }
            forgetTheServer(next, "$bed, new process")
            assertNull(record(next, next.aliceId), "$bed: the new process's forgetting took the record")
            assertEquals(emptyList(), next.device.disk!!.holds(), "$bed: nothing on the disk")
            val third = appOn(server, w.device)
            assertEquals(SignInAnswer.DONE, signIn(third, alice), "$bed: signs in in a third process")
            assertEquals(emptyList(), lines(third.app), "$bed: nothing told")
        }
    }

    // ---- attack 3: what stays ----

    @Test fun aSignOutWithNoForgetting_tellsTheLineAtTheNextSignIn_inTheSameProcessAndInANewOne() = bounded {
        for ((device, disk, bed) in beds()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server, if (disk) Disk() else null)
            anUnseenSignIn(w)
            signOut(w.app, bed)
            assertEquals(SignInAnswer.DONE, signIn(w, alice), "$bed: signs in")
            assertEquals(listOf("import 200/201"), lines(w.app), "$bed: the same process tells it")
            if (!disk) continue
            signOut(w.app, "$bed (2)")
            val next = appOn(server, w.device)
            assertEquals(SignInAnswer.DONE, signIn(next, alice), "$bed: a new process signs in")
            assertEquals(listOf("import 200/201"), lines(next.app), "$bed: a new process tells it")
        }
    }

    @Test fun forgettingAnotherServer_leavesThisServersRecordAndItsLine() = bounded {
        for ((device, disk, bed) in beds()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server, if (disk) Disk() else null)
            anUnseenSignIn(w)
            signOut(w.app, bed)
            val kept = record(w, w.aliceId)
            w.app.instancePart.forgetOrigin("https://other.example")
            assertEquals(kept?.decodeToString(), record(w, w.aliceId)?.decodeToString(), "$bed: this server's record stays")
            assertEquals(SignInAnswer.DONE, signIn(w, alice), "$bed: signs in")
            assertEquals(listOf("import 200/201"), lines(w.app), "$bed: the line is told")
        }
    }

    // ---- attack 4: what lies at rest for this ----

    @Test fun afterASignOut_theDeviceStateNamesTheRecordOnly_andTheLineGoesWithTheRecordsReport() = bounded {
        for (device in devices.indices) {
            val bed = devices[device].first
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server, Disk())
            anUnseenSignIn(w)
            signOut(w.app, bed)
            val text = assertNotNull(w.device.state.get(EngineUnsavedKept.KEY), "$bed: the record is noted")
            println("U8B3-AT-REST $bed: ${EngineUnsavedKept.KEY}=<$text> disk=${w.device.disk!!.holds()}")
            for (secret in listOf(server.instance.origin, "h.example", w.aliceId, w.aliceId.replace("-", ""), alice, "alice")) {
                assertFalse(secret in text, "$bed: no $secret in the note")
            }
            assertEquals(ItemCacheNames.keptPrefix(crypto, server.instance.origin, w.aliceId), text.substringBefore(' '), "$bed: the record's own name")
            assertTrue(Regex("kept-[0-9a-f]{32} [0-9a-f]{32}").matches(text), "$bed: one line, a name and a tag")
            assertEquals(listOf(ItemCacheNames.keptPrefix(crypto, server.instance.origin, w.aliceId) + ContentStores.UNSAVED), w.device.disk!!.holds(), "$bed: the disk holds the record alone")
            assertEquals(SignInAnswer.DONE, signIn(w, alice), "$bed: signs in")
            assertEquals(listOf("import 200/201"), lines(w.app), "$bed: told")
            w.app.content!!.noticeShown(assertNotNull(w.app.content!!.state.noticeToken))
            assertNull(record(w, w.aliceId), "$bed: the report took the record")
            assertNull(w.device.state.get(EngineUnsavedKept.KEY), "$bed: and the note with it")
        }
    }

    // ---- attack 5: a policy's removal with the account still signed in, then "Forget this server" ----

    @Test fun aPolicysRemovalWithTheAccountSignedIn_thenForgetThisServer_takesTheRecord() = bounded {
        for (disk in listOf(true, false)) {
            val bed = "phone, ${if (disk) "disk" else "no disk"}"
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(2, server, if (disk) Disk() else null)
            if (disk) assertNotNull(record(w, w.aliceId), "$bed: the record of the lock")
            w.app.instancePart.forgetOrigin(server.instance.origin)
            assertNull(record(w, w.aliceId), "$bed: gone with the server")
            assertEquals(emptyList(), w.device.disk?.holds().orEmpty(), "$bed: nothing on the disk")
            assertEquals(SignInAnswer.DONE, signIn(w, alice), "$bed: signs in")
            assertEquals(emptyList(), lines(w.app), "$bed: nothing told")
        }
    }

    // ---- a line told and not reported, then a sign-out ----

    @Test fun aLineToldAndNotReported_thenASignOut_isToldAgainAtTheNextSignIn_andItsReportTakesTheRecord() = bounded {
        for ((device, disk, bed) in beds()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server, if (disk) Disk() else null)
            assertEquals(SignInAnswer.DONE, signIn(w, alice), "$bed: signs in")
            assertEquals(listOf("import 200/201"), lines(w.app), "$bed: told")
            signOut(w.app, bed)
            if (disk) assertNotNull(record(w, w.aliceId), "$bed: the record outlasts the sign-out of a line not reported")
            assertEquals(SignInAnswer.DONE, signIn(w, alice), "$bed: signs in again")
            assertEquals(listOf("import 200/201"), lines(w.app), "$bed: told again, in the same process")
            val last = if (disk) {
                signOut(w.app, "$bed (2)")
                appOn(server, w.device).also { next ->
                    assertEquals(SignInAnswer.DONE, signIn(next, alice), "$bed: a new process signs in")
                    assertEquals(listOf("import 200/201"), lines(next.app), "$bed: told again, in a new process")
                }
            } else w
            last.app.content!!.noticeShown(assertNotNull(last.app.content!!.state.noticeToken))
            assertNull(record(w, w.aliceId), "$bed: the report took the record")
            assertNull(w.device.state.get(EngineUnsavedKept.KEY), "$bed: and its line")
            signOut(last.app, "$bed (3)")
            assertEquals(SignInAnswer.DONE, signIn(last, alice), "$bed: signs in after the report")
            assertEquals(emptyList(), lines(last.app), "$bed: nothing told after the report")
        }
    }

    // ---- a sign-out where the device's state cannot be written ----

    /**
     * Pinned as it is today: where only the list of records cannot be written, the sign-out is done and the next
     * sign-in tells the line; the record has no line then, so "Forget this server" does not find it, and the same
     * account signing in again is told the line (a record whose line was never written outlasts the forgetting).
     */
    @Test fun aSignOutWhereOnlyTheListOfRecordsCannotBeWritten_isDone_andForgettingTheServerThenLeavesTheRecord() = bounded {
        for ((device, disk, bed) in beds()) {
            val server = Server(FakeInstance(crypto))
            val w = endedWith201(device, server, if (disk) Disk() else null)
            anUnseenSignIn(w)
            w.device.state.failKey = EngineUnsavedKept.KEY
            signOut(w.app, bed)
            assertNull(w.device.state.get(EngineUnsavedKept.KEY), "$bed: no line was written")
            w.device.state.failKey = null
            assertEquals(SignInAnswer.DONE, signIn(w, alice), "$bed: signs in")
            assertEquals(listOf("import 200/201"), lines(w.app), "$bed: told")
            if (!disk) continue
            w.app.content!!.noticeShown(assertNotNull(w.app.content!!.state.noticeToken))
            signOut(w.app, "$bed (2)")
            assertNull(record(w, w.aliceId), "$bed: the report took the record")
        }
    }

    @Test fun aRecordWhoseLineWasNeverWritten_staysAfterForgetThisServer_asToday() = bounded {
        val server = Server(FakeInstance(crypto))
        val w = endedWith201(0, server, Disk())
        anUnseenSignIn(w)
        w.device.state.failKey = EngineUnsavedKept.KEY
        signOut(w.app, "iphone")
        w.device.state.failKey = null
        assertNotNull(record(w, w.aliceId), "the record outlasts the sign-out")
        forgetTheServer(w, "iphone")
        assertNotNull(record(w, w.aliceId), "no line names it, so Forget this server leaves it")
        assertEquals(SignInAnswer.DONE, signIn(w, alice), "signs in again")
        assertEquals(listOf("import 200/201"), lines(w.app), "and is told the line")
    }

    // ---- two accounts at one server, both signed out, then "Forget this server" ----

    /** A lock overtakes bob's import of 201 at [w]; bob stays locked. Returns bob's user id. */
    private suspend fun bobCutBy201(w: World, bed: String): String {
        val a = w.app
        assertEquals(SignInAnswer.DONE, signIn(w, bob), "$bed: bob signs in")
        val bobId = assertNotNull(a.keeper.session).userId
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        assertEquals(ActionResult.Ok, a.content!!.importCsv(csv(201, "B")))
        w.server.afterSync = { endsAtTheNextContact(w) }
        assertEquals(ActionResult.NotDone(null), a.content!!.confirmImport(), "$bed: bob's import cut")
        assertEquals(AppPhase.LOCKED, a.snapshot.phase)
        return bobId
    }

    @Test fun twoAccountsAtOneServerBothSignedOut_thenForgetThisServer_takesBothRecords_andBothLines() = bounded {
        // The phone's bed (policy forbids a copy) cannot hold two accounts here: its alice cannot sign in beside bob (WRONG_PASSWORD at its setup).
        for ((device, disk, bed) in beds().filter { it.first != 2 }) {
            val server = Server(FakeInstance(crypto))
            open(appOn(server, AppPlatform.WINDOWS, true, null).app, bob)
            val w = endedWith201(device, server, if (disk) Disk() else null)
            anUnseenSignIn(w)
            signOut(w.app, bed)
            val bobId = bobCutBy201(w, bed)
            signOut(w.app, "$bed, bob")
            if (disk) {
                assertNotNull(record(w, w.aliceId), "$bed: alice's record outlasts her sign-out")
                assertNotNull(record(w, bobId), "$bed: bob's record outlasts his")
                assertEquals(2, w.device.state.get(EngineUnsavedKept.KEY)!!.split('\n').size, "$bed: two lines")
            }
            forgetTheServer(w, bed)
            assertNull(record(w, w.aliceId), "$bed: alice's record is gone")
            assertNull(record(w, bobId), "$bed: bob's record is gone")
            assertEquals(emptyList(), w.device.disk?.holds().orEmpty(), "$bed: nothing on the disk")
            assertNull(w.device.state.get(EngineUnsavedKept.KEY), "$bed: no line stays")
            assertEquals(SignInAnswer.DONE, signIn(w, alice), "$bed: alice signs in again")
            assertEquals(emptyList(), lines(w.app), "$bed: alice is told nothing")
            signOut(w.app, "$bed, alice again")
            assertEquals(SignInAnswer.DONE, signIn(w, bob), "$bed: bob signs in again")
            assertEquals(emptyList(), lines(w.app), "$bed: bob is told nothing")
        }
    }
}
