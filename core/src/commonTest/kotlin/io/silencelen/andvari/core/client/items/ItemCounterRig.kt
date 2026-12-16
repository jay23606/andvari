package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.model.wire.ItemUpload
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** JSON as the item codec writes a document. */
private val counterDocJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/**
 * [doc] as a writer's plaintext, with the counter written as the raw JSON token [token] at the top level (null: no
 * counter key at all). The token is written as given, so a test can seal what no honest client writes ("9", -1, 1.5).
 */
fun plaintextWithCounter(doc: ItemDoc, token: String?): String {
    val body = counterDocJson.encodeToString(ItemDoc.serializer(), doc.copy(extras = doc.extras - ItemCounterSeam.K))
    return if (token == null) body else "{\"${ItemCounterSeam.K}\":$token," + body.removePrefix("{")
}

/** An item envelope sealed by a co-writer who holds [key]: [doc] with the counter [token] (see [plaintextWithCounter]). */
fun sealWithCounter(crypto: CryptoProvider, key: ByteArray, vaultId: String, itemId: String, doc: ItemDoc, token: String?, formatVersion: Int = 1): String =
    Envelope.sealB64(crypto, key, plaintextWithCounter(doc, token).encodeToByteArray(), Ad.item(vaultId, itemId, formatVersion))

/**
 * The counter a sealed item carries, opened in the test under [key] and read by the parse rule (a JSON number that is a
 * whole number from 0 to 2^53-1; anything else 0); null when the document has no counter key at all.
 */
fun counterIn(crypto: CryptoProvider, key: ByteArray, vaultId: String, itemId: String, formatVersion: Int, blob: String): Long? {
    val plain = Envelope.openB64(crypto, key, blob, Ad.item(vaultId, itemId, formatVersion))
    val tree = try {
        Json.parseToJsonElement(plain.decodeToString()) as JsonObject
    } finally {
        plain.fill(0)
    }
    if (!tree.containsKey(ItemCounterSeam.K)) return null
    val p = tree[ItemCounterSeam.K] as? JsonPrimitive ?: return 0L
    return if (p.isString) 0L else ItemCodec.parseMetaV(p.content)
}

/** The login the tests write at counter [n]: its password names the version. */
fun itemAt(n: Long, name: String = "Router"): ItemDoc = ItemDoc(type = "login", name = name, login = LoginData(username = "admin", password = passwordAt(n)))

/** The password of the version written at counter [n]. */
fun passwordAt(n: Long): String = "password at $n"

/** The password each of two devices writes in an edit of its own. */
const val FIRST_DEVICE_PASSWORD = "the first device's password"
const val SECOND_DEVICE_PASSWORD = "the second device's password"

/**
 * One device of the account: a real item engine over a durable cache of its own, on the rig's server, keys and gate.
 * [restart] is the app after a restart: a new engine over the same cache.
 */
class CounterDevice(private val rig: ItemCounterRig, val cache: VaultCache) {
    var engine: ItemEngine = rig.newEngine(cache)
        private set

    fun restart() {
        engine = rig.newEngine(cache)
    }

    fun sync() = runBlocking { engine.sync() }

    fun syncOk() {
        sync().ok()
    }

    /** The whole document of [itemId] as this device shows it; it must be shown. */
    fun open(itemId: String): ItemDoc = engine.open(itemId)?.doc ?: throw AssertionError("the device does not show $itemId")

    /** The password of [itemId] as this device would fill it; null when it is not shown. */
    fun password(itemId: String): String? = engine.open(itemId)?.doc?.login?.password

    /** The envelope this device holds for [itemId], as stored. */
    fun envelope(itemId: String): SyncItem? = engine.envelopes().firstOrNull { it.itemId == itemId }

    fun told(): List<ItemCounterSeam.Told> = ItemCounterSeam.told(engine)

    fun mark(itemId: String): ItemCounterSeam.Mark? = ItemCounterSeam.markOf(cache, itemId)

    fun save(itemId: String?, doc: ItemDoc, vaultId: String, baseItemRev: Long? = null) =
        runBlocking { engine.save(itemId, doc, vaultId, baseItemRev = baseItemRev) }

    /** An edit of [itemId] as the editor makes one: the shown document, changed by [change], saved to its vault. */
    fun edit(itemId: String, change: (ItemDoc) -> ItemDoc) =
        save(itemId, change(open(itemId)), engine.open(itemId)?.vaultId ?: rig.shared)

    fun remove(itemId: String) = runBlocking { engine.remove(itemId) }
}

/**
 * A server that keeps old versions, and one account with two vaults on it ("Personal" and the shared vault "Family",
 * which it writes). Device [a] is past its first pulls; [device] adds another device of the same account.
 *
 * The scripted server ([FakeItemServer]) grades a push as the real one does (a put conflicts when its base is below the
 * stored row's rev; a put over a deletion brings the item back without the conflict mark, as the server does today) and
 * serves every stored row newer than a device's cursor. The rig writes rows as a co-writer would ([peerWrites]),
 * deletes them ([peerDeletes]) and plays what a server that keeps old versions can do with them: write an archived
 * blob back as the live row under a new rev ([replay]), with or without the conflict flag, an item deleted or not. A
 * co-writer seals its rows in the test, with the counter the test chooses; nothing here asks the code under test to
 * seal them.
 */
class ItemCounterRig {
    val r = ItemRig(DurableCache(), firstPull = false)
    val server: FakeItemServer get() = r.server
    val shared: String get() = r.shared
    val personal: String get() = r.personal

    /** The first device. */
    val a: CounterDevice

    init {
        r.server.echo = true
        r.server.journal = true
        r.server.marksBroughtBack = false
        a = CounterDevice(this, r.cache)
        r.server.queue.add(r.response(5, full = true, vaults = listOf(personalRow()), grants = listOf(r.personalGrant)))
        a.syncOk()
        r.keys.put(r.shared, r.sharedKey, "writer", VaultStanding.VERIFIED, LogHeadStamp(3, "ab".repeat(32)))
        r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(sharedRow()), grants = listOf(r.grantRow(r.shared, "writer"))))
        a.syncOk()
    }

    fun newEngine(cache: VaultCache): ItemEngine = ItemEngine(r.server, r.keys, r.gate, cache, r.userId, r.crypto, { r.now })

    fun personalRow() = r.vaultRow(r.personal, r.personalKey, "personal", "Personal")

    fun sharedRow() = r.vaultRow(r.shared, r.sharedKey, "shared", "Family")

    fun keyOf(vaultId: String): ByteArray = if (vaultId == r.shared) r.sharedKey else r.personalKey

    /** Another device of the account with an empty cache of its own, past its first pull (the whole list). */
    fun device(): CounterDevice {
        val d = CounterDevice(this, DurableCache())
        r.server.queue.add(
            r.response(
                r.server.rev, full = true, vaults = listOf(personalRow(), sharedRow()),
                grants = listOf(r.personalGrant, r.grantRow(r.shared, "writer")), items = r.server.itemRows.values.toList(),
            ),
        )
        d.syncOk()
        return d
    }

    /** Arm the next pull to answer `410 resync_required` and then the whole list holding [items]. */
    fun armResync(items: List<SyncItem> = r.server.itemRows.values.toList()) {
        r.server.goneOnce = true
        r.server.queue.add(
            r.response(
                r.server.rev, full = true, vaults = listOf(personalRow(), sharedRow()),
                grants = listOf(r.personalGrant, r.grantRow(r.shared, "writer")), items = items,
            ),
        )
    }

    /** [doc] written by a co-writer as the live row of [itemId] at a new rev, sealed with the counter [k] (null: none). */
    fun peerWrites(itemId: String, doc: ItemDoc, k: Long?, conflict: Boolean = false, vaultId: String = shared): SyncItem =
        peerWritesRaw(itemId, doc, k?.toString(), conflict, vaultId)

    /** As [peerWrites], with the counter written as the raw JSON token [token]. */
    fun peerWritesRaw(itemId: String, doc: ItemDoc, token: String?, conflict: Boolean = false, vaultId: String = shared): SyncItem =
        putRow(itemId, vaultId, sealWithCounter(r.crypto, keyOf(vaultId), vaultId, itemId, doc, token), 1, conflict)

    /** A co-writer deleted [itemId]: its last blob is archived, the row is a tombstone at a new rev. */
    fun peerDeletes(itemId: String): SyncItem {
        archive(itemId)
        val prev = r.server.itemRows.getValue(itemId)
        val rev = ++r.server.rev
        val row = prev.copy(rev = rev, updatedAt = rev, deleted = true, conflict = false, attachmentIds = emptyList(), blob = null)
        r.server.itemRows[itemId] = row
        return row
    }

    /**
     * The server writes the archived version of [itemId] that carries the counter [k] back as the live row under a new
     * rev (the live blob, when there is one, archived first), with the conflict flag [conflict]. A deleted item comes
     * back live this way too.
     */
    fun replay(itemId: String, k: Long, conflict: Boolean = false): SyncItem {
        val vaultId = r.server.itemRows.getValue(itemId).vaultId
        val old = r.server.versions[itemId].orEmpty().firstOrNull { counterIn(r.crypto, keyOf(vaultId), vaultId, itemId, it.formatVersion, it.blob) == k }
            ?: throw AssertionError("rig: the server keeps no version of $itemId at counter $k")
        return putRow(itemId, vaultId, old.blob, old.formatVersion, conflict)
    }

    /** A row whose blob was sealed for another item, served as [itemId]'s row. */
    fun serveRaw(itemId: String, blob: String, vaultId: String = shared): SyncItem = putRow(itemId, vaultId, blob, 1, false)

    private fun archive(itemId: String) {
        val prev = r.server.itemRows[itemId] ?: return
        val blob = prev.blob ?: return
        r.server.versions.getOrPut(itemId) { ArrayList() }.add(0, ItemVersion(prev.rev, blob, prev.formatVersion, r.server.rev + 1))
    }

    private fun putRow(itemId: String, vaultId: String, blob: String, formatVersion: Int, conflict: Boolean): SyncItem {
        archive(itemId)
        val prev = r.server.itemRows[itemId]
        val rev = ++r.server.rev
        val row = SyncItem(itemId, vaultId, rev, prev?.createdAt ?: rev, rev, false, conflict, formatVersion, emptyList(), blob)
        r.server.itemRows[itemId] = row
        return row
    }

    /**
     * A new item in the shared vault, written by a co-writer at each counter of [counters] in turn; after each write every
     * device of [by] pulls. Answers its id.
     */
    fun itemSeenAt(vararg counters: Long, by: List<CounterDevice> = listOf(a), name: String = "Router"): String {
        val x = r.id()
        for (k in counters) {
            peerWrites(x, itemAt(k, name), k)
            by.forEach { it.syncOk() }
        }
        return x
    }

    fun counterOf(row: SyncItem): Long? =
        counterIn(r.crypto, keyOf(row.vaultId), row.vaultId, row.itemId, row.formatVersion, row.blob ?: throw AssertionError("rig: a tombstone carries no counter"))

    fun counterOf(m: Mutation): Long? = counterOf(m.itemId, m.vaultId, m.item ?: throw AssertionError("rig: a delete carries no counter"))

    fun counterOf(m: io.silencelen.andvari.core.model.Mutation): Long? {
        val up = m.item ?: throw AssertionError("rig: a delete carries no counter")
        return counterIn(r.crypto, keyOf(m.vaultId), m.vaultId, m.itemId, up.formatVersion, up.blob)
    }

    fun counterOf(itemId: String, vaultId: String, up: ItemUpload): Long? = counterIn(r.crypto, keyOf(vaultId), vaultId, itemId, up.formatVersion, up.blob)

    /** [row] opened whole in the test, as a member opens it. */
    fun openRow(row: SyncItem): ItemDoc = r.codec.open(keyOf(row.vaultId), row)

    /** [m]'s document opened whole in the test. */
    fun openPut(m: Mutation): ItemDoc {
        val up = m.item ?: throw AssertionError("rig: a delete carries no document")
        return r.codec.open(keyOf(m.vaultId), SyncItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob))
    }

    /** Every put of [itemId] the server was sent, by any device, in order. */
    fun putsOf(itemId: String): List<Mutation> = r.server.pushes.flatten().filter { it.itemId == itemId && it.op == MutationOp.PUT }

    /** The live rows of [vaultId] on the server. */
    fun liveRows(vaultId: String = shared): List<SyncItem> = r.server.itemRows.values.filter { !it.deleted && it.vaultId == vaultId }

    /** The live rows of the shared vault other than [itemId]: its conflict copies, in these tests. */
    fun copiesOf(itemId: String): List<SyncItem> = liveRows().filter { it.itemId != itemId }

    /** Two devices that both edited the same version of one item: what [playConcurrentEdits] left. */
    class ConcurrentEdits(val itemId: String, val b: CounterDevice, val firstPut: Mutation, val secondPut: Mutation, val flaggedRev: Long)

    /**
     * Devices [a] and a new one both hold the item at counter 4 and both edit it. [a]'s edit lands first; the other's,
     * from the same version, is a conflict: the server keeps it, flags it and hands back [a]'s as the version it displaced,
     * of which that device makes its conflict copy. Its next pull gets no answer, so the flag is still on when [a] next
     * pulls.
     */
    fun playConcurrentEdits(): ConcurrentEdits {
        val b = device()
        val x = itemSeenAt(4, by = listOf(a, b))
        a.edit(x) { it.copy(login = it.login?.copy(password = FIRST_DEVICE_PASSWORD)) }.ok()
        val firstPut = putsOf(x).last()
        val before = r.server.pushes.size
        r.server.hold = { route -> if (route == "pull" && r.server.pushes.size >= before + 2) r.server.offline = true }
        b.edit(x) { it.copy(login = it.login?.copy(password = SECOND_DEVICE_PASSWORD)) } // its answer is not judged here
        r.server.hold = null
        r.server.offline = false
        val secondPut = putsOf(x).last()
        val flagged = r.server.itemRows.getValue(x)
        check(flagged.conflict && secondPut.mutationId != firstPut.mutationId) { "rig: the second edit is a conflict the server flagged" }
        return ConcurrentEdits(x, b, firstPut, secondPut, flagged.rev)
    }
}
