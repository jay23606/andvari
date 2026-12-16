package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.HouseholdCopy
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.client.items.ItemCounter
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.items.copyOut
import io.silencelen.andvari.core.client.items.counterIn
import io.silencelen.andvari.core.client.items.itemAt
import io.silencelen.andvari.core.client.items.passwordAt
import io.silencelen.andvari.core.client.items.sealWithCounter
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AttachmentMeta
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.ItemVersionsResponse
import io.silencelen.andvari.core.model.wire.Mutation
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
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The one attempt before a server's policy removes the copy, over a row that carries the conflict flag: a change of
 * the item waiting in the queue, and a save of it kept to finish, each go only after one read of the item's archived
 * versions, sealed above the highest of them (the queued one under its own change id). A read that fails, or does not
 * decode, sends nothing over that row and counts it as not sent, and the attempt goes on with the rest. A row without
 * the flag goes as it always did. Over the real engine and a server that keeps the versions it archived.
 */
class EnginePolicyWipeFlaggedRowsTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private class Files : VaultCacheFiles {
        val deleted = ArrayList<String>()
        val caches = HashMap<String, VaultCache>()

        /** Told the name of each file deleted, before it goes. */
        var onDelete: (String) -> Unit = {}
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean {
            onDelete(fileName)
            deleted += fileName
            caches.remove(fileName)
            return true
        }
    }

    private class Records : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobs = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobs.getOrPut(name) { InMemoryBlobs() }
    }

    /** How the server answers a read of an item's archived versions. */
    private enum class Versions { ANSWER, FAIL, UNDECODABLE }

    /**
     * [instance] with an item plane that keeps what it is sent (each change once, by its id), serves it back, keeps the
     * files uploaded to it and serves each item's archived versions as [versionsAnswer] says. [filesDown]: an upload
     * gets no answer; [pushesDown]: a push gets none; [pushesDownFor]: a push that carries a change of one of these items
     * gets none; [pushesHangFor]: a push that carries a change of one of these items is taken and never answered, until
     * its caller gives up; [overQuota]: a put of one of these items is refused for its row, as over the space of the
     * vault's owner. Its policy forbids the copy while [forbid].
     */
    private class Server(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var forbid = false
        var filesDown = false
        var pushesDown = false
        val pushesDownFor = HashSet<String>()
        val pushesHangFor = HashSet<String>()
        val overQuota = HashSet<String>()
        var versionsAnswer = Versions.ANSWER
        var rev = 1L
        val items = LinkedHashMap<String, SyncItem>()
        val versions = HashMap<String, List<ItemVersion>>()

        /** Every read of an item's versions, by item, in order. */
        val versionsRead = ArrayList<String>()

        /**
         * [versionsRead] as it stood when the removal the policy asks for deleted the copy: the reads of the attempt
         * before it, never those of the copy opened again afterwards.
         */
        var readsAtWipe: List<String>? = null
        val files = LinkedHashMap<String, ByteArray>()
        private val taken = HashMap<String, Long>()
        val received = ArrayList<Mutation>()

        /** Every change a push carried here, answered or not, in order. */
        val tried = ArrayList<Mutation>()

        /** How many changes [tried] held when the removal the policy asks for deleted the copy (as [readsAtWipe]). */
        var triedAtWipe: Int? = null

        fun policy(forbids: Boolean): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, !forbids, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            if (route != WireRoute.ATTACHMENT_UPLOAD || filesDown) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            val q = query.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
            val id = pathParams.getValue("attachmentId")
            files[id] = body.copyOf()
            val meta = AttachmentMeta(id, q["itemId"].orEmpty(), q["vaultId"].orEmpty(), body.size.toLong(), Bytes.toHexLower(createCryptoProvider().sha256(body)), instance.now)
            return WireResult.Ok(decode(WireJson.json.encodeToString(AttachmentMeta.serializer(), meta)), 200)
        }

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            return when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy(forbid)), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.substringBefore('&')?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val rows = items.values.filter { since == 0L || it.rev > since }
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), rows, emptyList(), emptyList(), 0, 0)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    if (pushesDown) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    tried += b.mutations
                    if (b.mutations.any { it.itemId in pushesDownFor }) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    if (b.mutations.any { it.itemId in pushesHangFor }) awaitCancellation()
                    val results = b.mutations.map { m ->
                        if (m.op == MutationOp.PUT && m.itemId in overQuota) return@map MutationResult(m.mutationId, MutationStatus.REJECTED, reason = WireErrors.QUOTA_EXCEEDED)
                        received += m
                        val at = taken.getOrPut(m.mutationId) {
                            rev++
                            items[m.itemId] = SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                                m.item?.formatVersion ?: 1, m.item?.attachmentIds.orEmpty(), m.item?.blob)
                            rev
                        }
                        MutationResult(m.mutationId, MutationStatus.APPLIED, at)
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                WireRoute.ITEM_VERSIONS -> {
                    val id = pathParams.getValue("itemId")
                    versionsRead += id
                    when (versionsAnswer) {
                        Versions.FAIL -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        // An answer that is not the versions: the client's decode fails on it, as the real client's would.
                        Versions.UNDECODABLE -> try {
                            WireResult.Ok(decode("<html>not the versions</html>"), 200)
                        } catch (e: Exception) {
                            WireResult.NoAnswer(NoAnswerKind.UNDECODABLE)
                        }
                        Versions.ANSWER -> WireResult.Ok(decode(WireJson.json.encodeToString(ItemVersionsResponse.serializer(), ItemVersionsResponse(id, versions[id].orEmpty()))), 200)
                    }
                }
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    private class Env(val instance: FakeInstance, val server: Server, val files: Files, val app: EngineAppApi)

    private fun env(): Env {
        val instance = FakeInstance(crypto)
        val server = Server(instance)
        val files = Files()
        // The copy's own file (never the held store's): its removal ends the attempt.
        files.onDelete = { name ->
            if (name.startsWith("vault-") && server.forbid && server.readsAtWipe == null) {
                server.readsAtWipe = server.versionsRead.toList()
                server.triedAtWipe = server.tried.size
            }
        }
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to server)), MemoryDeviceState(), MemoryDeviceState(), crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, Records())),
        ).also { it.start() }
        return Env(instance, server, files, app)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun open(a: EngineAppApi) {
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
    }

    private suspend fun EngineAppApi.unlockWith() = assertEquals(VaultUnlockResult.DONE, unlock(snapshot.locked!!, strong))

    /** Signed up and opened again, so the copy is kept at rest. */
    private suspend fun Env.opened() {
        open(app)
        app.lock()
        app.unlockWith()
    }

    /** The personal vault's id and key, as the account holds them. */
    private fun Env.personal(): Pair<String, ByteArray> {
        val pv = assertNotNull(instance.accounts.values.lastOrNull()?.personalWrap?.vaultId)
        val vk = assertNotNull(app.keeper.established?.account?.personalVk).copyOut()
        return pv to vk
    }

    /**
     * [itemId] written on the server as a row with the conflict flag, its version at counter 2, after versions it archived
     * at 1, 3, 4 and 5 (the highest is [TOP]), with its conflict copy already there; then the device pulls it while the
     * versions cannot be read, and a person's edit of the item (a put over the flagged row) is made while pushes get no
     * answer, so it waits in its queue. Answers that put.
     */
    private suspend fun Env.flaggedAndPulled(itemId: String): io.silencelen.andvari.core.model.Mutation {
        val (pv, vk) = personal()
        server.versions[itemId] = listOf(5L, 4L, 3L, 1L).map { k -> ItemVersion(k, sealWithCounter(crypto, vk, pv, itemId, itemAt(k), k.toString()), 1, instance.now) }
        val row = ++server.rev
        server.items[itemId] = SyncItem(itemId, pv, row, instance.now, instance.now, false, true, 1, emptyList(), sealWithCounter(crypto, vk, pv, itemId, itemAt(2), "2"))
        val copyId = ConflictCopy.id(crypto, itemId, row)
        server.items[copyId] = SyncItem(copyId, pv, ++server.rev, instance.now, instance.now, false, false, 1, emptyList(), sealWithCounter(crypto, vk, pv, copyId, itemAt(2, "Router (conflict)"), "1"))
        server.versionsAnswer = Versions.FAIL
        val c = assertNotNull(app.content)
        c.syncQuietly()
        server.pushesDown = true
        assertEquals(ActionResult.Ok, c.saveLogin(itemId, LoginInput("Router", "admin", "edited", emptyList(), "", "", false), pv))
        server.pushesDown = false
        val queued = queued().filter { it.itemId == itemId }
        assertEquals(1, queued.size, "rig: the person's edit of the flagged item waits in the queue: $queued")
        assertTrue(server.received.none { it.itemId == itemId }, "rig: nothing of it was sent")
        return queued.single()
    }

    /** The queue of the copy at rest, as its file holds it. */
    private fun Env.queued(): List<io.silencelen.andvari.core.model.Mutation> = files.caches.values.flatMap { it.pending() }

    /** A save of [itemId] (or of a new login, where null) with one file, made while files cannot go up: kept to finish. */
    private suspend fun Env.keptSave(itemId: String?, name: String) {
        val (pv, _) = personal()
        server.filesDown = true
        val c = assertNotNull(app.content)
        val before = c.keptSavesWaiting() ?: 0
        c.openAttachmentDraft(itemId)
        assertEquals(ActionResult.Ok, c.addAttachment("$name.bin", ByteArray(1) { 7 }))
        val saved = c.saveLogin(itemId, LoginInput(name, "me", "pw of $name", listOf("https://$name.test"), "", "", false), if (itemId == null) null else pv)
        assertTrue(saved is ActionResult.Failed, "rig: kept to finish: $saved")
        assertEquals(before + 1, c.keptSavesWaiting(), "rig: one more save kept to finish")
        server.filesDown = false
    }

    /** Locked; the policy then forbids keeping data, and the next opening runs the attempt and removes the copy. */
    private suspend fun Env.wiped(versionsDuringTheAttempt: Versions): PolicyWipeNotice {
        app.lock()
        server.versionsAnswer = versionsDuringTheAttempt
        app.policies.record(instance.origin, WireJson.json.decodeFromString(ClientPolicy.serializer(), server.policy(true)), instance.now)
        server.forbid = true
        app.unlockWith()
        app.policyWipe.running?.join()
        assertTrue(files.deleted.isNotEmpty(), "the copy was removed")
        return assertNotNull(app.snapshot.policyWipe)
    }

    /** The counter a put the server received carries. */
    private fun Env.counterOf(m: Mutation): Long? {
        val (pv, vk) = personal()
        val up = assertNotNull(m.item)
        return counterIn(crypto, vk, pv, m.itemId, up.formatVersion, up.blob)
    }

    /** The counter a put waiting in the queue carries. */
    private fun Env.counterOf(m: io.silencelen.andvari.core.model.Mutation): Long? {
        val (pv, vk) = personal()
        val up = assertNotNull(m.item)
        return counterIn(crypto, vk, pv, m.itemId, up.formatVersion, up.blob)
    }

    private fun newId(): String = Bytes.uuidV4FromBytes(crypto.randomBytes(16))

    /**
     * A change that clears the flag waits in the queue, sealed at 3, and a save of the same item with a file
     * is kept to finish; the item's archived versions go up to 5. The attempt reads them once, and each put goes above
     * them: the queued one under its own change id, then the kept save above it.
     */
    @Test fun aQueuedPutAndAKeptSaveOverAFlaggedRow_areEachSealedAboveTheArchivedVersions() = runBlocking<Unit> {
        val e = env()
        e.opened()
        val y = newId()
        val clear = e.flaggedAndPulled(y)
        assertTrue(assertNotNull(e.counterOf(clear)) <= TOP, "rig: it was sealed at or below the archived versions")
        e.keptSave(y, "Router")
        val sentBefore = e.server.received.size
        val readsBefore = e.server.versionsRead.count { it == y }
        val notice = e.wiped(Versions.ANSWER)
        assertEquals(0, notice.notSent, "nothing is lost")
        assertEquals(0, notice.unsure)
        assertEquals(1, assertNotNull(e.server.readsAtWipe).count { it == y } - readsBefore, "one read of the item's versions in the attempt")
        val puts = e.server.received.drop(sentBefore).filter { it.itemId == y && it.op == MutationOp.PUT }
        assertEquals(2, puts.size, "the queued put and the kept save: $puts")
        val (queuedPut, keptPut) = puts
        assertEquals(clear.mutationId, queuedPut.mutationId, "the queued put goes under its own change id")
        val queuedAt = assertNotNull(e.counterOf(queuedPut))
        val keptAt = assertNotNull(e.counterOf(keptPut))
        assertTrue(queuedAt > TOP, "the queued put is sealed above the archived versions: $queuedAt")
        assertTrue(keptAt > TOP, "the kept save is sealed above the archived versions: $keptAt")
        assertTrue(keptAt > queuedAt, "and above the change sent before it: $keptAt, $queuedAt")
        assertEquals(1, keptPut.item?.attachmentIds?.size, "the kept save names its file")
    }

    private suspend fun readFailsOrDoesNotDecode(answer: Versions) {
        val e = env()
        e.opened()
        val y = newId()
        e.flaggedAndPulled(y)
        e.keptSave(y, "Router")
        val sentBefore = e.server.received.size
        val readsBefore = e.server.versionsRead.count { it == y }
        val notice = e.wiped(answer)
        assertTrue(e.server.received.drop(sentBefore).none { it.itemId == y }, "nothing over the flagged row is sent")
        assertEquals(2, notice.notSent, "the queued put and the kept save are counted as not sent")
        assertEquals(0, notice.unsure)
        assertEquals(1, assertNotNull(e.server.readsAtWipe).count { it == y } - readsBefore, "one read of the item's versions in the attempt")
    }

    /** A read of the versions that fails sends nothing over that row, and counts it as not sent. */
    @Test fun aVersionsReadThatFails_sendsNothingOverTheFlaggedRow_andCountsItAsNotSent() = runBlocking<Unit> {
        readFailsOrDoesNotDecode(Versions.FAIL)
    }

    /** So does a read whose answer does not decode. */
    @Test fun aVersionsReadThatDoesNotDecode_sendsNothingOverTheFlaggedRow_andCountsItAsNotSent() = runBlocking<Unit> {
        readFailsOrDoesNotDecode(Versions.UNDECODABLE)
    }

    /**
     * Beside a flagged row whose versions cannot be read, a change of another item waiting in the queue
     * and a save of a new item kept to finish go as they always did: no read of their versions, the queued one as it
     * was sealed, the kept one with its file.
     */
    @Test fun anUnflaggedRow_isSentAsBefore_besideAFlaggedRowWhoseReadFails() = runBlocking<Unit> {
        val e = env()
        e.opened()
        val y = newId()
        e.flaggedAndPulled(y)
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Shed", "me", "pw-1", listOf("https://shed.test"), "", "", false), null))
        val shed = c.state.items.single { it.name == "Shed" }
        e.server.pushesDown = true
        assertEquals(ActionResult.Ok, c.saveLogin(shed.itemId, LoginInput("Shed", "me", "pw-2", listOf("https://shed.test"), "", "", false), shed.vaultId))
        e.server.pushesDown = false
        val waiting = e.queued().single { it.itemId == shed.itemId }
        e.keptSave(null, "Doc")
        val sentBefore = e.server.received.size
        val readsBefore = e.server.versionsRead.size
        val notice = e.wiped(Versions.FAIL)
        val sent = e.server.received.drop(sentBefore)
        val edit = sent.single { it.itemId == shed.itemId }
        assertEquals(waiting.mutationId, edit.mutationId, "the queued change goes as it was queued")
        assertEquals(waiting.item?.blob, edit.item?.blob, "sealed as it was")
        val doc = sent.single { it.itemId != shed.itemId && it.itemId != y }
        assertEquals(1, doc.item?.attachmentIds?.size, "the kept save goes with its file")
        val attemptReads = assertNotNull(e.server.readsAtWipe).drop(readsBefore)
        assertEquals(listOf(y), attemptReads, "one read, of the flagged item's versions, and none of theirs")
        assertTrue(sent.none { it.itemId == y }, "nothing over the flagged row whose read failed")
        assertEquals(1, notice.notSent, "only that row is not sent")
        assertEquals(0, notice.unsure)
    }

    // ==== a held-newer copy that waits: the copy of the newer version this device held, its put not taken ====

    /**
     * [x] held by this device at counter 5, then written back by the server at 3 with the conflict flag: the device owes
     * the copy of the newer version it held. Its put meets what [arm] sets on the server for the copy's id, so its job
     * waits, kept at rest with its source. Answers the copy's id.
     */
    private suspend fun Env.heldCopyWaiting(x: String, arm: (String) -> Unit): String {
        val (pv, vk) = personal()
        val c = assertNotNull(app.content)
        server.items[x] = SyncItem(x, pv, ++server.rev, instance.now, instance.now, false, false, 1, emptyList(), sealWithCounter(crypto, vk, pv, x, itemAt(5), "5"))
        c.syncQuietly()
        val row = ++server.rev
        server.items[x] = SyncItem(x, pv, row, instance.now, instance.now, false, true, 1, emptyList(), sealWithCounter(crypto, vk, pv, x, itemAt(3), "3"))
        val copyId = ConflictCopy.id(crypto, x, row)
        arm(copyId)
        c.syncQuietly()
        assertTrue(server.tried.any { it.itemId == copyId && it.op == MutationOp.PUT }, "rig: the copy's put was tried")
        assertNull(server.items[copyId], "rig: and not taken")
        assertTrue(files.caches.values.any { it.clientStates(ItemStore.CC_JOB_PREFIX).isNotEmpty() }, "rig: its job waits at rest")
        assertTrue(files.caches.values.any { it.itemCopySource(x) != null }, "rig: with its source")
        return copyId
    }

    /** The changes of [copyId] the attempt sent before the removal, out of those [Server.tried] holds after [before]. */
    private fun Env.triedInTheAttempt(copyId: String, before: Int): List<Mutation> =
        server.tried.subList(before, assertNotNull(server.triedAtWipe, "the copy was removed")).filter { it.itemId == copyId }

    /** What the vault composed after the removal shows among its notices. */
    private fun Env.shown(): List<String> = assertNotNull(app.content).state.vaultNotices.map { it.text }

    /** The given-up line of a held-newer copy of [item]. */
    private fun givenUpLine(item: String): String = CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER.english.replace("{0}", item)

    /**
     * The copy of the newer version this device held waits (its put got no answer), and the account's rule then forbids
     * the copy: the attempt runs it once before the removal, and it lands as any copy does, older-won said after it.
     */
    @Test fun aHeldCopyThatWaits_goesOnceInTheAttempt_andLandsAsAnyCopy() = runBlocking<Unit> {
        val e = env()
        e.opened()
        val (_, vk) = e.personal()
        val x = newId()
        val copyId = e.heldCopyWaiting(x) { e.server.pushesDownFor += it }
        e.server.pushesDownFor.clear()
        val before = e.server.tried.size
        val notice = e.wiped(Versions.ANSWER)
        val sent = e.triedInTheAttempt(copyId, before)
        assertEquals(1, sent.size, "the copy goes once in the attempt, before the removal: $sent")
        val copy = assertNotNull(e.server.items[copyId], "the server took it")
        assertEquals(passwordAt(5), ItemCodec(crypto).open(vk, copy).login?.password, "the newer version this device held")
        assertEquals(0, notice.notSent, "nothing is lost")
        assertEquals(0, notice.unsure)
        val shown = e.shown()
        assertTrue(HouseholdCopy.itemReplayNotice(ItemCounter.REASON_OLDER_WON, false, 1, "Router").first in shown, "older-won is said after the removal: $shown")
        assertTrue(givenUpLine("Router") !in shown, "nothing is said given up: $shown")
    }

    /**
     * A put refused for its row, over the space of the vault's owner, at every try: counted as a change not sent, and
     * its given-up line is said beside the removal's notice.
     */
    @Test fun aHeldCopyRefusedForTheOwnersSpace_isCountedAsNotSent_andSaidGivenUp() = runBlocking<Unit> {
        val e = env()
        e.opened()
        val x = newId()
        val copyId = e.heldCopyWaiting(x) { e.server.overQuota += it }
        val before = e.server.tried.size
        val notice = e.wiped(Versions.ANSWER)
        assertEquals(1, notice.notSent, "the copy still waiting is counted as a change not sent")
        assertEquals(0, notice.unsure)
        val shown = e.shown()
        assertTrue(givenUpLine("Router") in shown, "its given-up line is said beside the removal's notice: $shown")
        assertEquals(1, e.triedInTheAttempt(copyId, before).size, "tried once in the attempt")
    }

    /**
     * A held copy whose put gets no answer in the attempt: the put may have arrived, so the copy is counted with the
     * changes that may or may not have arrived, never as a change not sent, and no given-up line is said for it.
     */
    @Test fun aHeldCopyWhosePutGetsNoAnswerInTheAttempt_isCountedAsUnsure_notAsNotSent_andNoGivenUpLineIsSaid() = runBlocking<Unit> {
        val e = env()
        e.opened()
        val x = newId()
        val copyId = e.heldCopyWaiting(x) { e.server.pushesDownFor += it }
        val before = e.server.tried.size
        val notice = e.wiped(Versions.ANSWER)
        assertEquals(1, e.triedInTheAttempt(copyId, before).size, "its put goes once in the attempt")
        assertEquals(1, notice.unsure, "the copy whose put got no answer may have arrived")
        assertEquals(0, notice.notSent, "it is not counted as a change not sent")
        val shown = e.shown()
        assertTrue(givenUpLine("Router") !in shown, "no given-up line is said for it: $shown")
    }

    /**
     * A held copy whose put is taken and never answered, the attempt's whole limit ending it while it is out (a request's
     * own limit is far beyond the whole limit, so only the whole limit can end it): counted the same way as one whose put
     * got no answer, with no given-up line.
     */
    @Test fun aHeldCopyWhosePutTheWholeLimitCutsOff_isCountedAsUnsure_notAsNotSent_andNoGivenUpLineIsSaid() = runBlocking<Unit> {
        val e = env()
        e.opened()
        val x = newId()
        val copyId = e.heldCopyWaiting(x) { e.server.pushesDownFor += it }
        e.server.pushesDownFor.clear()
        e.server.pushesHangFor += copyId
        e.app.policyWipe.requestMs = 600_000
        e.app.policyWipe.wholeMs = 1_000
        val before = e.server.tried.size
        val notice = e.wiped(Versions.ANSWER)
        assertEquals(1, e.triedInTheAttempt(copyId, before).size, "its put went out once in the attempt")
        assertEquals(1, notice.unsure, "the copy whose put was out when the whole limit struck may have arrived")
        assertEquals(0, notice.notSent, "it is not counted as a change not sent")
        val shown = e.shown()
        assertTrue(givenUpLine("Router") !in shown, "no given-up line is said for it: $shown")
    }

    /** A held copy whose job record was not kept is made again from its source in the attempt, and lands. */
    @Test fun aHeldCopyWhoseJobRecordWasLost_isMadeAgainFromItsSource_andGoesInTheAttempt() = runBlocking<Unit> {
        val e = env()
        e.opened()
        val (_, vk) = e.personal()
        val x = newId()
        val copyId = e.heldCopyWaiting(x) { e.server.pushesDownFor += it }
        for (c in e.files.caches.values) for ((key, _) in c.clientStates(ItemStore.CC_JOB_PREFIX)) c.setClientState(key, null)
        e.server.pushesDownFor.clear()
        val before = e.server.tried.size
        val notice = e.wiped(Versions.ANSWER)
        assertEquals(1, e.triedInTheAttempt(copyId, before).size, "the copy is made from its source and goes in the attempt")
        assertEquals(passwordAt(5), ItemCodec(crypto).open(vk, assertNotNull(e.server.items[copyId])).login?.password)
        assertEquals(0, notice.notSent, "nothing is lost")
    }

    private companion object {
        /** The highest counter among the flagged items' archived versions. */
        const val TOP = 5L
    }
}
