package io.silencelen.andvari.core.app.engine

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
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.client.items.copyOut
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
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A clear of a conflict flag that the sync queued on its own waits over the flagged row this device holds, and that row
 * is kept aside as a pull keeps it where the vault does not read ([VaultCache.setItemReplacedFlagged], the envelope as
 * held), the item served deleted, or another row of it served, in place of it. Then the queue goes by one of the app's
 * roads that carry or send it: the lock of an opening held in memory only, the platform's consent to keep a copy at rest
 * turned off while the vault is open over it, and the one attempt before a server's policy removes the copy.
 *
 * The rule these tests hold each road to: the sync's own clear never goes over the row that took the place of the
 * flagged row it was planned over. Where the vault reads, it is answered as a pull answers it: taken out, never sent and
 * never counted. A change the person made over the flagged row is not lost on any road.
 *
 * Over the real engine and a server of the test's own that takes every change it is sent, each once by its id. The
 * personal vault always reads, so no pull here can keep a row aside: each test writes the kept row as that pull writes
 * it, and, for a deletion, takes the item out of the copy as that pull does.
 */
class QueuedClearLeavesWithItsFlaggedRowAppRoadsTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private class Files : VaultCacheFiles {
        val deleted = ArrayList<String>()
        val caches = HashMap<String, VaultCache>()

        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }

        override fun delete(fileName: String): Boolean {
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
    private enum class Versions { ANSWER, FAIL }

    /**
     * [instance] with an item plane that takes every change it is sent (each once, by its id: a put over a deletion brings
     * the item back, a put over another row replaces it), serves the rows back, and serves each item's archived versions as
     * [versionsAnswer] says. Its policy forbids the copy while [forbid].
     */
    private class Server(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var forbid = false
        var versionsAnswer = Versions.ANSWER
        var rev = 1L
        val items = LinkedHashMap<String, SyncItem>()
        val versions = HashMap<String, List<ItemVersion>>()
        private val taken = HashMap<String, Long>()

        /** Every change a push carried here, in order. */
        val tried = ArrayList<Mutation>()

        fun policy(forbids: Boolean): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, !forbids, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            WireResult.NoAnswer(NoAnswerKind.TRANSPORT)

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
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    tried += b.mutations
                    val results = b.mutations.map { m ->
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
                    if (versionsAnswer == Versions.FAIL) {
                        WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    } else {
                        WireResult.Ok(decode(WireJson.json.encodeToString(ItemVersionsResponse.serializer(), ItemVersionsResponse(id, versions[id].orEmpty()))), 200)
                    }
                }
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    /** The platform's own consent to keep a copy at rest ([AppEngine.keepsAtRest]), as the test turns it. */
    private class Consent(var keeps: Boolean)

    private class Env(val instance: FakeInstance, val server: Server, val files: Files, val consent: Consent, val app: EngineAppApi)

    private fun env(keeps: Boolean): Env {
        val instance = FakeInstance(crypto)
        val server = Server(instance)
        val files = Files()
        val consent = Consent(keeps)
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to server)), MemoryDeviceState(), MemoryDeviceState(), crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { consent.keeps }, contentStores = ContentStores(crypto, Records())),
        ).also { it.start() }
        return Env(instance, server, files, consent, app)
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

    /** Signed up and opened again: at rest while the platform's consent keeps a copy, else in memory. */
    private suspend fun Env.opened() {
        open(app)
        app.lock()
        app.unlockWith()
        assertEquals(consent.keeps, assertNotNull(app.vault).keptAtRest, "rig: the opening is at rest exactly while the platform's consent keeps a copy")
    }

    /** The personal vault's id and key, as the account holds them. */
    private fun Env.personal(): Pair<String, ByteArray> {
        val pv = assertNotNull(instance.accounts.values.lastOrNull()?.personalWrap?.vaultId)
        val vk = assertNotNull(app.keeper.established?.account?.personalVk).copyOut()
        return pv to vk
    }

    /** The cache of the open vault: the copy at rest while it is kept there, else the cache in memory. */
    private fun Env.copy(): VaultCache = assertNotNull(app.vault?.takeIf { !it.closed }, "rig: the vault is open").copyForRun()

    /** A live row of [x] in the personal vault at a new revision, sealed by a co-writer with the counter [k]. */
    private fun Env.row(x: String, k: Long, conflict: Boolean = false): SyncItem {
        val (pv, vk) = personal()
        val rev = ++server.rev
        return SyncItem(x, pv, rev, instance.now, instance.now, false, conflict, 1, emptyList(), sealWithCounter(crypto, vk, pv, x, itemAt(k), k.toString()))
    }

    private fun Env.passwordOfSealed(itemId: String, vaultId: String, formatVersion: Int, blob: String?): String? {
        val (_, vk) = personal()
        if (blob == null) return null
        return runCatching { ItemCodec(crypto).open(vk, SyncItem(itemId, vaultId, 0, 0, 0, false, false, formatVersion, emptyList(), blob)).login?.password }.getOrNull()
    }

    private fun Env.passwordOfRow(row: SyncItem?): String? = row?.let { passwordOfSealed(it.itemId, it.vaultId, it.formatVersion, it.blob) }

    private fun Env.passwordOfPut(m: io.silencelen.andvari.core.model.Mutation): String? =
        m.item?.let { passwordOfSealed(m.itemId, m.vaultId, it.formatVersion, it.blob) }

    private fun Env.rowLine(x: String): String {
        val row = server.items[x]
        return when {
            row == null -> "no row"
            row.deleted -> "a deletion at rev ${row.rev}"
            else -> "a live row at rev ${row.rev}, ${passwordOfRow(row)}"
        }
    }

    /** The puts of [x] waiting in [cache]'s queue. */
    private fun waiting(cache: VaultCache, x: String): List<io.silencelen.andvari.core.model.Mutation> =
        cache.pending().filter { it.itemId == x && it.op == MutationOp.PUT }

    /** Every put of [x] the server was sent from the revision [base]. */
    private fun Env.putsFrom(x: String, base: Long): List<Mutation> = server.tried.filter { it.itemId == x && it.op == MutationOp.PUT && it.baseItemRev == base }

    private fun newId(): String = Bytes.uuidV4FromBytes(crypto.randomBytes(16))

    // ==== the stage ====

    /**
     * The device holds [x] at counter 5. The server writes its version 3 back as the live row with the conflict flag (its
     * archived versions go up to 9), and the device pulls it while the item's versions cannot be read: the copy of
     * version 5 lands, and the sync's own clear of the flag waits in the queue, planned over the flagged row. With
     * [personsChange], the person then changes the item over the flagged row, and the clear folds into that put. Answers
     * the flagged row.
     */
    private suspend fun Env.clearWaits(x: String, personsChange: Boolean): SyncItem {
        val (pv, vk) = personal()
        val c = assertNotNull(app.content)
        server.items[x] = row(x, 5)
        c.syncQuietly()
        assertEquals(server.items.getValue(x).rev, copy().envelope(x)?.rev, "rig: the device holds the item at counter 5")
        server.versions[x] = listOf(9L, 5L, 4L, 1L).map { k -> ItemVersion(k, sealWithCounter(crypto, vk, pv, x, itemAt(k), k.toString()), 1, instance.now) }
        server.versionsAnswer = Versions.FAIL
        val flagged = row(x, 3, conflict = true)
        server.items[x] = flagged
        repeat(SETTLE) { c.syncQuietly() }
        assertEquals(passwordAt(5), passwordOfRow(server.items[ConflictCopy.id(crypto, x, flagged.rev)]), "rig: the copy of version 5 is on the server")
        assertEquals(flagged.rev, copy().envelope(x)?.rev, "rig: the device holds the flagged row")
        assertEquals(listOf(flagged.rev), waiting(copy(), x).map { it.baseItemRev }, "rig: the sync's own clear waits in the queue, planned over the flagged row")
        assertEquals(passwordAt(3), passwordOfPut(waiting(copy(), x).single()), "rig: it holds the flagged row's document")
        if (personsChange) {
            c.saveLogin(x, LoginInput("Router", "admin", PERSONS_PASSWORD, emptyList(), "", "", false), pv)
            assertEquals(listOf(flagged.rev), waiting(copy(), x).map { it.baseItemRev }, "rig: one change of the item waits, made over the flagged row")
            assertEquals(PERSONS_PASSWORD, passwordOfPut(waiting(copy(), x).single()), "rig: it holds the person's change")
        }
        assertTrue(putsFrom(x, flagged.rev).isEmpty(), "rig: nothing of it was sent")
        return flagged
    }

    /** What the server serves in place of the flagged row: the item deleted elsewhere, or a peer's edit (version 7). */
    private enum class Served { DELETION, REPLACEMENT }

    /**
     * [served] takes [flagged]'s place on the server, and the copy keeps [flagged] aside as a pull of a vault that does not
     * read writes it ([VaultCache.setItemReplacedFlagged], the envelope as held); for a deletion, the item leaves the copy
     * as that pull takes it out. Answers the row the server now holds.
     */
    private fun Env.keptAsServed(x: String, flagged: SyncItem, served: Served): SyncItem {
        val cache = copy()
        val held = assertNotNull(cache.envelope(x), "rig: the copy holds the flagged row")
        assertEquals(flagged.rev, held.rev, "rig: the row held is the flagged row")
        val now = when (served) {
            Served.DELETION -> server.items.getValue(x).copy(rev = ++server.rev, updatedAt = server.rev, deleted = true, conflict = false, attachmentIds = emptyList(), blob = null)
            Served.REPLACEMENT -> row(x, 7)
        }
        server.items[x] = now
        cache.setItemReplacedFlagged(x, held)
        if (served == Served.DELETION) cache.deleteItem(x)
        assertEquals(listOf(flagged.rev), cache.itemsReplacedFlagged().filter { it.itemId == x }.map { it.rev }, "rig: the flagged row is kept aside")
        assertEquals(listOf(flagged.rev), waiting(cache, x).map { it.baseItemRev }, "rig: the put made over it waits")
        when (served) {
            Served.DELETION -> {
                assertTrue(server.items.getValue(x).deleted, "rig: the deletion was served")
                assertEquals(null, cache.envelope(x), "rig: and the copy holds no row of the item")
            }
            Served.REPLACEMENT -> assertEquals(passwordAt(7), passwordOfRow(server.items.getValue(x)), "rig: the replacement was served")
        }
        return now
    }

    /** The open vault syncs [QUIET] times. */
    private suspend fun Env.syncs() = repeat(QUIET) { assertNotNull(app.content).syncQuietly() }

    // ==== the lock of an opening held in memory only ====

    /**
     * The platform keeps no copy at rest, so every opening is in memory. The stage is set ([clearWaits], [keptAsServed]);
     * the vault locks, so what waits in its queue is kept for the next opening (keepWaitingAtLock), and the next opening
     * takes it and syncs, the item's versions read again. Answers the flagged row and the row the server held.
     */
    private suspend fun Env.lockedAndOpenedAgain(x: String, served: Served, personsChange: Boolean): Pair<SyncItem, SyncItem> {
        opened()
        val flagged = clearWaits(x, personsChange)
        val now = keptAsServed(x, flagged, served)
        app.lock()
        server.versionsAnswer = Versions.ANSWER
        app.unlockWith()
        assertEquals(false, assertNotNull(app.vault).keptAtRest, "rig: the next opening is in memory")
        syncs()
        return flagged to now
    }

    /**
     * PROVES: the lock of an opening in memory, with a waiting clear of the sync's own whose flagged row is kept aside (the
     * item served deleted in its place): the next opening drops that clear; the item stays deleted on the server; no put
     * of the item goes from the flagged row's revision.
     *
     * RED TODAY: the lock keeps the queue without the kept row (EngineVault.queued(), keepWaitingAtLock; carried in by
     * openVaultAfterClose and QueuedCarry.into). The next opening holds no flagged base and no kept row, so its first
     * drain sends the clear from the flagged row's revision (sealQueuedAboveArchived, nextBatch), and the server brings
     * the item back. "The item stays deleted on the server" fails.
     *
     * GREEN WITH: the lock's carry takes the kept row and writes it into the next opening, whose first drain drops the
     * sync's own clear (settleReplacedFlagged; the personal vault reads) before anything is sent.
     */
    @Test
    fun theLockOfAnOpeningInMemory_withTheFlaggedRowKeptAsTheItemWasServedDeleted_theNextOpeningDropsTheOwnClear_theItemStaysDeleted() = runBlocking<Unit> {
        val e = env(keeps = false)
        val x = newId()
        val (flagged, _) = e.lockedAndOpenedAgain(x, Served.DELETION, personsChange = false)

        val why = "the item served deleted, then the lock of an opening in memory"
        assertTrue(e.server.items.getValue(x).deleted, "the item stays deleted on the server ($why): ${e.rowLine(x)}")
        assertEquals(emptyList(), e.putsFrom(x, flagged.rev).map { e.passwordOfSealed(it.itemId, it.vaultId, it.item?.formatVersion ?: 1, it.item?.blob) }, "no put of the item goes from the flagged row's revision ($why)")
        assertEquals(emptyList(), waiting(e.copy(), x).map { it.baseItemRev }, "the next opening dropped the sync's own clear: it waits no more ($why)")
    }

    /**
     * PROVES: as above, with a peer's edit served in place of the flagged row: the next opening drops the sync's own clear;
     * the edit stands on the server; no put of the item goes from the flagged row's revision.
     *
     * RED TODAY: the lock's carry leaves the kept row behind (keepWaitingAtLock, EngineVault.queued()); the next
     * opening's first drain sends the clear from the flagged row's revision over the edit (sealQueuedAboveArchived,
     * nextBatch). "The replacement stands on the server" fails.
     *
     * GREEN WITH: the kept row comes with the carry, and the next opening's first drain drops the clear (settleReplacedFlagged).
     */
    @Test
    fun theLockOfAnOpeningInMemory_withTheFlaggedRowKeptAsAPeersEditWasServed_theNextOpeningDropsTheOwnClear_theEditStands() = runBlocking<Unit> {
        val e = env(keeps = false)
        val x = newId()
        val (flagged, edit) = e.lockedAndOpenedAgain(x, Served.REPLACEMENT, personsChange = false)

        val why = "a peer's edit served, then the lock of an opening in memory"
        val row = e.server.items.getValue(x)
        assertEquals(edit.rev, row.rev, "the replacement stands on the server: nothing goes over it ($why): ${e.rowLine(x)}")
        assertEquals(passwordAt(7), e.passwordOfRow(row), "the server's row holds the peer's edit ($why)")
        assertEquals(emptyList(), e.putsFrom(x, flagged.rev).map { it.mutationId }, "no put of the item goes from the flagged row's revision ($why)")
        assertEquals(emptyList(), waiting(e.copy(), x).map { it.baseItemRev }, "the next opening dropped the sync's own clear: it waits no more ($why)")
    }

    /**
     * [server] behind a switch, for the lock road's control: while [down], a push gets no answer (the server cannot be
     * reached for it); every other request goes to [server] as it is.
     */
    private class PushesDown(private val server: Server) : WireClient {
        var down = false
        override val origin: String get() = server.origin

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            if (down && route == WireRoute.PUSH) WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else server.call(route, pathParams, query, bodyJson, authenticated, decode)
    }

    /** As [env], with the app reaching the server through [PushesDown]: answers the env and its switch. */
    private fun envWithPushesDown(keeps: Boolean): Pair<Env, PushesDown> {
        val instance = FakeInstance(crypto)
        val server = Server(instance)
        val pushes = PushesDown(server)
        val files = Files()
        val consent = Consent(keeps)
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to pushes)), MemoryDeviceState(), MemoryDeviceState(), crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { consent.keeps }, contentStores = ContentStores(crypto, Records())),
        ).also { it.start() }
        return Env(instance, server, files, consent, app) to pushes
    }

    /**
     * PROVES, a control: the person changed the item over the flagged row (the clear folded into that put) where the
     * queue is durable, in the copy at rest; the item is served deleted; the platform's consent to keep a copy at rest
     * then turns off while the server takes no push, so the vault is composed again in memory with that change waiting
     * in its queue; and that opening in memory locks. The person's change is not lost: the next opening sends it, and it
     * brings the item back on the server.
     *
     * Why it is staged so: in an opening held in memory, the person's save over the flagged row does not wait in the
     * queue while the item's versions cannot be read; it fails, and the queue is left as it was (ItemEngine.sendOrQueue).
     * And with pushes answered, the opening in memory would send the change at its first sync, before the lock: a sync
     * drains before it pulls, and a cache that starts from the server holds no flagged base to hold the change
     * (ItemEngine.cycle, sealQueuedAboveArchived). The pushes stay unanswered through the next opening's first sync too,
     * which its start runs (EngineVault.start): with pushes answered, that sync would send the change, and its pull's
     * settle would then let the kept row go (settleReplacedFlagged), so the rig could not see the row there.
     *
     * TODAY: green: the carried put goes as any put over a deletion does.
     *
     * GREEN WITH: green: the kept row comes with the lock's carry; the put holds other content than that row, so it stays
     * in the queue and goes (settleReplacedFlagged, ownClearOver).
     */
    @Test
    fun control_theLockOfAnOpeningInMemory_aPersonsChangeOverTheFlaggedRow_isNotLost() = runBlocking<Unit> {
        val (e, pushes) = envWithPushesDown(keeps = true)
        val x = newId()
        e.opened()
        val flagged = e.clearWaits(x, personsChange = true)
        e.keptAsServed(x, flagged, Served.DELETION)
        pushes.down = true
        e.consent.keeps = false
        e.app.atRestConsentChanged()
        assertEquals(false, assertNotNull(e.app.vault).keptAtRest, "rig: the vault is composed again in memory")
        assertEquals(listOf(flagged.rev), waiting(e.copy(), x).map { it.baseItemRev }, "rig: the person's change waits in the opening in memory, made over the flagged row")
        assertEquals(PERSONS_PASSWORD, e.passwordOfPut(waiting(e.copy(), x).single()), "rig: it holds the person's change")
        assertEquals(listOf(flagged.rev), e.copy().itemsReplacedFlagged().filter { it.itemId == x }.map { it.rev }, "rig: the kept row is present at the lock")
        e.app.lock()
        e.server.versionsAnswer = Versions.ANSWER
        e.app.unlockWith()
        assertEquals(false, assertNotNull(e.app.vault).keptAtRest, "rig: the next opening is in memory")
        assertEquals(listOf(flagged.rev), e.copy().itemsReplacedFlagged().filter { it.itemId == x }.map { it.rev }, "rig: the kept row is present at the next opening")
        pushes.down = false
        e.syncs()

        val why = "the person's change over the flagged row, the item served deleted, then the lock of an opening in memory"
        val row = e.server.items.getValue(x)
        assertFalse(row.deleted, "the person's change brings the item back on the server ($why): ${e.rowLine(x)}")
        assertEquals(PERSONS_PASSWORD, e.passwordOfRow(row), "the person's change stands on the server ($why)")
    }

    // ==== the platform's consent turned off while the vault is open over its copy at rest ====

    /**
     * The vault is open over its copy at rest; the stage is set ([clearWaits], [keptAsServed]); the platform's consent to
     * keep a copy at rest then turns off, so the vault is composed again in memory carrying what waits in its queue
     * (recompose), and that opening syncs, the item's versions read again. Answers the flagged row and the row the server
     * held.
     */
    private suspend fun Env.consentTurned(x: String, served: Served, personsChange: Boolean): Pair<SyncItem, SyncItem> {
        opened()
        val flagged = clearWaits(x, personsChange)
        val now = keptAsServed(x, flagged, served)
        server.versionsAnswer = Versions.ANSWER
        consent.keeps = false
        app.atRestConsentChanged()
        assertEquals(false, assertNotNull(app.vault).keptAtRest, "rig: the vault is composed again in memory")
        syncs()
        return flagged to now
    }

    /**
     * PROVES: the consent's turn, with a waiting clear of the sync's own whose flagged row is kept aside (the item served
     * deleted in its place): the opening in memory drops that clear; the item stays deleted on the server; no put of the
     * item goes from the flagged row's revision.
     *
     * RED TODAY: the turn carries the queue without the kept row (recompose, EngineVault.queued(), into the cache in
     * memory by cacheFor). That opening's first drain sends the clear from the flagged row's revision
     * (sealQueuedAboveArchived, nextBatch): the server brings the item back. "The item stays deleted on the server"
     * fails.
     *
     * GREEN WITH: the turn's carry takes the kept row, and the opening in memory drops the clear (settleReplacedFlagged).
     */
    @Test
    fun theConsentTurnedOff_withTheFlaggedRowKeptAsTheItemWasServedDeleted_theOpeningInMemoryDropsTheOwnClear_theItemStaysDeleted() = runBlocking<Unit> {
        val e = env(keeps = true)
        val x = newId()
        val (flagged, _) = e.consentTurned(x, Served.DELETION, personsChange = false)

        val why = "the item served deleted, then the platform's consent turned off"
        assertTrue(e.server.items.getValue(x).deleted, "the item stays deleted on the server ($why): ${e.rowLine(x)}")
        assertEquals(emptyList(), e.putsFrom(x, flagged.rev).map { it.mutationId }, "no put of the item goes from the flagged row's revision ($why)")
        assertEquals(emptyList(), waiting(e.copy(), x).map { it.baseItemRev }, "the opening in memory dropped the sync's own clear: it waits no more ($why)")
    }

    /**
     * PROVES: as above, with a peer's edit served in place of the flagged row: the opening in memory drops the sync's own
     * clear; the edit stands on the server; no put of the item goes from the flagged row's revision.
     *
     * RED TODAY: the turn's carry leaves the kept row behind (recompose, EngineVault.queued()); the opening in memory
     * sends the clear from the flagged row's revision over the edit (sealQueuedAboveArchived, nextBatch). "The
     * replacement stands on the server" fails.
     *
     * GREEN WITH: the kept row comes with the carry, and the clear is dropped (settleReplacedFlagged).
     */
    @Test
    fun theConsentTurnedOff_withTheFlaggedRowKeptAsAPeersEditWasServed_theOpeningInMemoryDropsTheOwnClear_theEditStands() = runBlocking<Unit> {
        val e = env(keeps = true)
        val x = newId()
        val (flagged, edit) = e.consentTurned(x, Served.REPLACEMENT, personsChange = false)

        val why = "a peer's edit served, then the platform's consent turned off"
        val row = e.server.items.getValue(x)
        assertEquals(edit.rev, row.rev, "the replacement stands on the server: nothing goes over it ($why): ${e.rowLine(x)}")
        assertEquals(passwordAt(7), e.passwordOfRow(row), "the server's row holds the peer's edit ($why)")
        assertEquals(emptyList(), e.putsFrom(x, flagged.rev).map { it.mutationId }, "no put of the item goes from the flagged row's revision ($why)")
        assertEquals(emptyList(), waiting(e.copy(), x).map { it.baseItemRev }, "the opening in memory dropped the sync's own clear: it waits no more ($why)")
    }

    /**
     * PROVES, a control: the person changed the item over the flagged row (the clear folded into that put); the item is
     * served deleted and the platform's consent turns off. The person's change is not lost: the opening in memory sends
     * it, and it brings the item back on the server.
     *
     * TODAY: green: the carried put goes as any put over a deletion does.
     *
     * GREEN WITH: green: the put holds other content than the kept row, so it stays in the queue and goes (ownClearOver).
     */
    @Test
    fun control_theConsentTurnedOff_aPersonsChangeOverTheFlaggedRow_isNotLost() = runBlocking<Unit> {
        val e = env(keeps = true)
        val x = newId()
        e.consentTurned(x, Served.DELETION, personsChange = true)

        val why = "the person's change over the flagged row, the item served deleted, then the platform's consent turned off"
        val row = e.server.items.getValue(x)
        assertFalse(row.deleted, "the person's change brings the item back on the server ($why): ${e.rowLine(x)}")
        assertEquals(PERSONS_PASSWORD, e.passwordOfRow(row), "the person's change stands on the server ($why)")
    }

    // ==== the one attempt before a server's policy removes the copy ====

    /**
     * The vault is open over its copy at rest; the stage is set ([clearWaits], [keptAsServed]); the vault locks, the
     * policy then forbids keeping data, and the next opening runs the one attempt (the item's versions read) and removes
     * the copy. Answers the flagged row, the row the server held, and the attempt's notice.
     */
    private suspend fun Env.wiped(x: String, served: Served, personsChange: Boolean): Triple<SyncItem, SyncItem, PolicyWipeNotice> {
        opened()
        val flagged = clearWaits(x, personsChange)
        val now = keptAsServed(x, flagged, served)
        app.lock()
        server.versionsAnswer = Versions.ANSWER
        val removedBefore = files.deleted.size
        app.policies.record(instance.origin, WireJson.json.decodeFromString(ClientPolicy.serializer(), server.policy(true)), instance.now)
        server.forbid = true
        app.unlockWith()
        app.policyWipe.running?.join()
        assertTrue(files.deleted.size > removedBefore, "rig: the copy was removed")
        return Triple(flagged, now, assertNotNull(app.snapshot.policyWipe, "rig: the removal's notice is set"))
    }

    /**
     * PROVES: the one attempt before the policy removes the copy, over a waiting clear of the sync's own whose flagged row
     * is kept aside (the item served deleted in its place): the clear is not sent, and not counted as not sent (the sync's
     * own clears are not counted); the deletion stays on the server.
     *
     * RED TODAY: the attempt reads the copy's queue and its flagged rows itself (readCopy, flaggedPuts). The copy holds
     * no row of the item, so the clear is not taken as a put over a flagged row and is sent as it is (runOver): the server
     * brings the item back. "The sync's own clear is not sent" fails.
     *
     * GREEN WITH: the attempt settles the kept rows first, without writing the copy: where the vault reads, the sync's own
     * clears are answered, never sent and never counted.
     */
    @Test
    fun theAttemptBeforeThePolicyRemovesTheCopy_withTheFlaggedRowKeptAsTheItemWasServedDeleted_doesNotSendTheOwnClear_theDeletionStays() = runBlocking<Unit> {
        val e = env(keeps = true)
        val x = newId()
        val (flagged, _, notice) = e.wiped(x, Served.DELETION, personsChange = false)

        val why = "the item served deleted, then the attempt before the policy removes the copy"
        assertEquals(emptyList(), e.putsFrom(x, flagged.rev).map { it.mutationId }, "the sync's own clear is not sent in the attempt ($why)")
        assertEquals(0, notice.notSent, "nor counted as not sent: the sync's own clears are not counted ($why)")
        assertEquals(0, notice.unsure, "nor as one that may have arrived ($why)")
        assertTrue(e.server.items.getValue(x).deleted, "the deletion stays on the server ($why): ${e.rowLine(x)}")
    }

    /**
     * PROVES: as above, with a peer's edit served in place of the flagged row (the copy still holds the flagged row, as
     * a pull that parks the edit leaves it): the clear is not sent, and not counted as not sent; the edit stands on the
     * server.
     *
     * RED TODAY: the clear is taken as a put over a flagged row (readCopy, flaggedPuts), sealed again above the archived
     * versions as they read (runOver, ItemEngine.sealedAbove) and sent (runOver) over the edit. "The sync's own clear is
     * not sent" fails.
     *
     * GREEN WITH: the attempt settles the kept rows first: the sync's own clear is answered, so it never reaches the flagged
     * loop (runOver), and is neither sealed again nor sent.
     */
    @Test
    fun theAttemptBeforeThePolicyRemovesTheCopy_withTheFlaggedRowKeptAsAPeersEditWasServed_doesNotSendTheOwnClear_theEditStands() = runBlocking<Unit> {
        val e = env(keeps = true)
        val x = newId()
        val (flagged, edit, notice) = e.wiped(x, Served.REPLACEMENT, personsChange = false)

        val why = "a peer's edit served, then the attempt before the policy removes the copy"
        assertEquals(emptyList(), e.putsFrom(x, flagged.rev).map { it.mutationId }, "the sync's own clear is not sent in the attempt ($why)")
        assertEquals(0, notice.notSent, "nor counted as not sent: the sync's own clears are not counted ($why)")
        assertEquals(0, notice.unsure, "nor as one that may have arrived ($why)")
        val row = e.server.items.getValue(x)
        assertEquals(edit.rev, row.rev, "the replacement stands on the server: nothing goes over it ($why): ${e.rowLine(x)}")
        assertEquals(passwordAt(7), e.passwordOfRow(row), "the server's row holds the peer's edit ($why)")
    }

    /**
     * PROVES, a control: the person changed the item over the flagged row (the clear folded into that put); the item is
     * served deleted, and the policy then removes the copy. The person's change is not lost: the attempt sends it, it
     * brings the item back on the server, and nothing is counted as not sent.
     *
     * TODAY: green: the put goes as it is in the attempt.
     *
     * GREEN WITH: green: the attempt's settle compares the put with the kept row under the vault's key; it holds other
     * content, so it is sent as before.
     */
    @Test
    fun control_theAttemptBeforeThePolicyRemovesTheCopy_aPersonsChangeOverTheFlaggedRow_isNotLost() = runBlocking<Unit> {
        val e = env(keeps = true)
        val x = newId()
        val (_, _, notice) = e.wiped(x, Served.DELETION, personsChange = true)

        val why = "the person's change over the flagged row, the item served deleted, then the attempt before the policy removes the copy"
        val row = e.server.items.getValue(x)
        assertFalse(row.deleted, "the person's change brings the item back on the server ($why): ${e.rowLine(x)}")
        assertEquals(PERSONS_PASSWORD, e.passwordOfRow(row), "the person's change stands on the server ($why)")
        assertEquals(0, notice.notSent, "nothing is counted as not sent ($why)")
    }

    private companion object {
        /** The password the person types over the flagged row in the controls. */
        const val PERSONS_PASSWORD = "edited"

        /** Syncs that set the stage up: enough for the copy of version 5 and the clear, with room. */
        const val SETTLE = 3

        /** Syncs after a road: enough for a drain and a pull, with room. */
        const val QUIET = 4
    }
}
