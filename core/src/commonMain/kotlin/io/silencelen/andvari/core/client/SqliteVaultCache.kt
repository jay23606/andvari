package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock

/**
 * Durable client cache (spec 02 §8): item ENVELOPES, grant/vault rows, sync cursor,
 * and the outbound queue at rest — every persisted field is a subset of the spec 02
 * §5 server-visible table, so the client-at-rest surface ⊆ server-at-rest by
 * construction. The decrypted working set stays in an in-memory map exactly like
 * [InMemoryVaultCache]; plaintext never touches disk. One file per account
 * (`vault-<userId>.db`), deleted on sign-out, retained on lock (spec 05 T3).
 *
 * Thread-safe via a ReentrantLock (ViewModel coroutines and the autofill service may
 * interleave); [atomically] additionally wraps a whole pull application in one SQLite
 * transaction so a 410 resync replacement commits all-or-nothing.
 */
class SqliteVaultCache(private val db: SqlBox, private val accountUserId: String) : VaultCache {
    /** The queue is a SQLite table that outlives lock, quit and process death — the one
     *  impl whose "queued" promise is true (H17/H18; see [VaultCache.durable]). */
    override val durable: Boolean get() = true
    private val lock = reentrantLock()
    private val items = LinkedHashMap<String, VaultItem>()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val idList = ListSerializer(String.serializer())

    /** How many savepoints are open inside the box's transaction; each one's name is its depth. Declared before the
     *  first open's form steps use it. */
    private var savepoints = 0

    init {
        migrate()
        // Same-file/different-account sanity (defense in depth on top of per-user names):
        // a mismatch wipes EVERYTHING including the queue (it belongs to another account).
        val owner = kv("userId")
        if (owner == null) {
            db.exec("INSERT OR REPLACE INTO kv(key,value) VALUES('userId',?)", accountUserId)
        } else if (owner != accountUserId) {
            db.tx {
                db.exec("DELETE FROM items"); db.exec("DELETE FROM grants"); db.exec("DELETE FROM vaults")
                db.exec("DELETE FROM queue"); db.exec("DELETE FROM kv")
                db.exec("DELETE FROM held"); db.exec("DELETE FROM held_rows")
                db.exec("DELETE FROM consumed_delete_ids"); db.exec("DELETE FROM transfer_seq")
                db.exec("INSERT INTO kv(key,value) VALUES('userId',?)", accountUserId)
            }
        }
    }

    private fun migrate() {
        if (db.userVersion == 0) {
            db.tx {
                db.exec("CREATE TABLE IF NOT EXISTS kv(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
                db.exec(
                    """CREATE TABLE IF NOT EXISTS items(itemId TEXT PRIMARY KEY, vaultId TEXT NOT NULL,
                       rev INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL,
                       deleted INTEGER NOT NULL, conflict INTEGER NOT NULL, formatVersion INTEGER NOT NULL,
                       attachmentIds TEXT NOT NULL, blob TEXT)""",
                )
                db.exec("CREATE INDEX IF NOT EXISTS items_vault ON items(vaultId)")
                db.exec(
                    """CREATE TABLE IF NOT EXISTS grants(vaultId TEXT PRIMARY KEY, userId TEXT NOT NULL,
                       role TEXT NOT NULL, wrappedVk TEXT NOT NULL, rev INTEGER NOT NULL, sealedVk TEXT)""",
                )
                db.exec(
                    """CREATE TABLE IF NOT EXISTS vaults(vaultId TEXT PRIMARY KEY, type TEXT NOT NULL,
                       rev INTEGER NOT NULL, metaBlob TEXT NOT NULL, createdAt INTEGER NOT NULL)""",
                )
                db.exec(
                    """CREATE TABLE IF NOT EXISTS queue(seq INTEGER PRIMARY KEY AUTOINCREMENT,
                       mutationId TEXT NOT NULL UNIQUE, vaultId TEXT NOT NULL, json TEXT NOT NULL)""",
                )
            }
            db.userVersion = 1
        }
        if (db.userVersion == 1) {
            // v2 (client 0.5.0, spec 03 §11): the durable holding area + replay-protection
            // state, plus the queue's staged-denied flag (a denied mutation awaiting its
            // park-vs-genuine verdict from a fresh pull — must survive process death, F21).
            // `held.json` is a serialized HeldVaultRecord — ciphertext/wire material only
            // (the decrypted name is deliberately not part of the record), so the spec 02
            // §8 at-rest surface is unchanged.
            db.tx {
                db.exec("CREATE TABLE IF NOT EXISTS held(vaultId TEXT PRIMARY KEY, json TEXT NOT NULL, expungeAt INTEGER NOT NULL)")
                db.exec("CREATE TABLE IF NOT EXISTS consumed_delete_ids(deleteId TEXT PRIMARY KEY)")
                db.exec("CREATE TABLE IF NOT EXISTS transfer_seq(vaultId TEXT PRIMARY KEY, seq INTEGER NOT NULL)")
                db.exec("ALTER TABLE queue ADD COLUMN staged INTEGER NOT NULL DEFAULT 0")
            }
            db.userVersion = 2
        }
        if (db.userVersion == 2) {
            // v3: the 0.5.0 wave widened WireVault with the additive lifecycle fields
            // (pendingTransfer/lastTransfer/restoreProof/deleteId, spec 03 §11) but left
            // this table at its 5 typed columns, so every vaults() read handed back a
            // stripped row (deltas never re-send it — the loss was permanent). Store the
            // FULL serialized WireVault instead of four more typed columns: the exact
            // pattern `held.json` already uses for HeldVaultRecord, and the next additive
            // WireVault field rides along with no v4. Wire material only (metaBlob stays
            // ciphertext), so the spec 02 §8 at-rest surface is unchanged. Pre-v3 rows
            // keep wireJson NULL — the lifecycle fields were never stored (nothing to
            // backfill) and each row self-heals on its next delivery.
            db.tx { db.exec("ALTER TABLE vaults ADD COLUMN wireJson TEXT") }
            db.userVersion = 3
        }
        if (db.userVersion == 3) {
            // v4: no stored value grows with the number of items. A held vault kept every item and every parked write
            // inside its one `held.json`, and the quarantined rows were one list in one client-state value: on Android,
            // whose cursor reads one row through a window of fixed size, one such row past the window could no longer be
            // read at all, and every sync stopped there. Now a held vault's items and parked writes are rows of
            // `held_rows`, and each quarantined row is a client-state entry of its own. The step splits what the older
            // form holds at the JSON level, element by element and in order, so nothing is dropped; it reads each old
            // value in pieces, so a value larger than any window still moves. Idempotent: a stop before the version is
            // written does the step again over a form it has already split, which changes nothing.
            //
            // Each value moves under a savepoint of its own. A value that cannot be moved now (the step runs out of
            // memory on it, or any other failure) is left exactly as it was, the others move, the store opens, and the
            // form stays 3, so that the next open tries that value again. A value that is not JSON at all is no such
            // failure: it can never move, it is left as it is, and the form becomes 4.
            var allMoved = true
            db.tx {
                db.exec(
                    """CREATE TABLE IF NOT EXISTS held_rows(vaultId TEXT NOT NULL, kind TEXT NOT NULL, n INTEGER NOT NULL,
                       json TEXT NOT NULL, PRIMARY KEY(vaultId, kind, n))""",
                )
                for (vaultId in db.query("SELECT vaultId FROM held") { it.string(0)!! }) {
                    if (!moved { splitHeld(vaultId) }) allMoved = false
                }
                if (!moved(::splitQuarantine)) allMoved = false
            }
            if (allMoved) db.userVersion = 4
        }
    }

    /** Run one value's step of the v4 move under a savepoint: true when it went through, false when it was left as it was. */
    private fun moved(step: () -> Unit): Boolean = try {
        underSavepoint(step)
        true
    } catch (e: Throwable) {
        // Not swallowed: the value stays in the older form and the form number stays, so the next open tries again.
        false
    }

    private fun splitHeld(vaultId: String) {
        val obj = wholeText("held", "json", "vaultId", vaultId)?.let(::jsonObject) ?: return
        val items = obj[HELD_ITEMS] as? JsonArray
        val parked = obj[HELD_PARKED] as? JsonArray
        if (items.isNullOrEmpty() && parked.isNullOrEmpty()) return
        items?.forEachIndexed { n, el -> putHeldRow(vaultId, HELD_ITEMS, n, el.toString()) }
        parked?.forEachIndexed { n, el -> putHeldRow(vaultId, HELD_PARKED, n, el.toString()) }
        val header = JsonObject(obj + mapOf(HELD_ITEMS to JsonArray(emptyList()), HELD_PARKED to JsonArray(emptyList())))
        db.exec("UPDATE held SET json=? WHERE vaultId=?", header.toString(), vaultId)
    }

    /** The quarantined rows: one list in one value before, one entry per row now, in order. */
    private fun splitQuarantine() {
        val quarantineKey = "cs:" + VaultCache.QUARANTINE_KEY
        val quarantined = wholeText("kv", "value", "key", quarantineKey)?.let { jsonElement(it) as? JsonArray } ?: return
        quarantined.forEachIndexed { n, el ->
            db.exec("INSERT OR REPLACE INTO kv(key,value) VALUES(?,?)", "cs:" + VaultCache.quarantineKey(n), el.toString())
        }
        db.exec("DELETE FROM kv WHERE key=?", quarantineKey)
    }

    /**
     * The whole TEXT of [column] in the row of [table] whose [keyColumn] is [key], read in pieces of [PIECE_CHARS]
     * characters, each far under any cursor window: a value larger than the window still reads. Null when no row.
     */
    private fun wholeText(table: String, column: String, keyColumn: String, key: String): String? {
        val length = db.query("SELECT length($column) FROM $table WHERE $keyColumn=?", key) { it.long(0) }.firstOrNull() ?: return null
        val out = StringBuilder()
        var at = 1L
        while (at <= length) {
            out.append(db.query("SELECT substr($column, $at, $PIECE_CHARS) FROM $table WHERE $keyColumn=?", key) { it.string(0) }.firstOrNull().orEmpty())
            at += PIECE_CHARS
        }
        return out.toString()
    }

    /** [text] as JSON; null only when it is not JSON. Every other failure (running out of memory among them) is thrown. */
    private fun jsonElement(text: String): JsonElement? = try {
        json.parseToJsonElement(text)
    } catch (e: SerializationException) {
        null
    }

    private fun jsonObject(text: String): JsonObject? = jsonElement(text) as? JsonObject

    private fun putHeldRow(vaultId: String, kind: String, n: Int, text: String) =
        db.exec("INSERT OR REPLACE INTO held_rows(vaultId,kind,n,json) VALUES(?,?,?,?)", vaultId, kind, n, text)

    private fun kv(key: String): String? =
        db.query("SELECT value FROM kv WHERE key=?", key) { it.string(0) }.firstOrNull()

    override fun cursor(): Long = lock.withLock { kv("cursor")?.toLongOrNull() ?: 0L }

    override fun cursorRead(): Long? = lock.withLock {
        val kept = kv("cursor")
        if (kept == null) 0L else kept.toLongOrNull()?.takeIf { it >= 0 }
    }

    // Root cause A, A5: client state rides the same kv table under a "cs:" prefix. clear() resets only
    // the cursor, so a resync keeps the account-state high-water mark (a rollback guard that a resync
    // could wipe would be no guard).
    override fun clientState(key: String): String? = lock.withLock { kv("cs:$key") }

    override fun setClientState(key: String, value: String?): Unit = lock.withLock {
        if (value == null) db.exec("DELETE FROM kv WHERE key=?", "cs:$key")
        else db.exec("INSERT OR REPLACE INTO kv(key,value) VALUES(?,?)", "cs:$key", value)
    }

    // A family is the keys from "cs:<prefix>" up to the key just past every key that starts with it (the prefix with its
    // last character raised by one): TEXT comparisons only, as the box's contract asks.
    override fun clientStates(prefix: String): List<Pair<String, String>> = lock.withLock {
        db.query("SELECT key,value FROM kv WHERE key>=? AND key<? ORDER BY key", "cs:$prefix", "cs:" + pastPrefix(prefix)) { r ->
            r.string(0)!!.removePrefix("cs:") to r.string(1)!!
        }
    }

    override fun clearClientStates(prefix: String): Unit = lock.withLock {
        db.exec("DELETE FROM kv WHERE key>=? AND key<?", "cs:$prefix", "cs:" + pastPrefix(prefix))
    }

    private fun pastPrefix(prefix: String): String {
        require(prefix.isNotEmpty()) { "a family needs a prefix" }
        return prefix.dropLast(1) + (prefix.last() + 1)
    }

    override fun setCursor(rev: Long): Unit = lock.withLock {
        db.exec("INSERT OR REPLACE INTO kv(key,value) VALUES('cursor',?)", rev.toString())
    }

    override fun upsertItem(wire: WireItem, item: VaultItem?): Unit = lock.withLock {
        db.exec(
            """INSERT OR REPLACE INTO items(itemId,vaultId,rev,createdAt,updatedAt,deleted,conflict,formatVersion,attachmentIds,blob)
               VALUES(?,?,?,?,?,?,?,?,?,?)""",
            wire.itemId, wire.vaultId, wire.rev, wire.createdAt, wire.updatedAt,
            if (wire.deleted) 1 else 0, if (wire.conflict) 1 else 0, wire.formatVersion,
            json.encodeToString(idList, wire.attachmentIds), wire.blob,
        )
        if (item != null) items[wire.itemId] = item else items.remove(wire.itemId)
    }

    override fun deleteItem(itemId: String): Unit = lock.withLock {
        items.remove(itemId)
        db.exec("DELETE FROM items WHERE itemId=?", itemId)
    }

    override fun allItems(): List<VaultItem> = lock.withLock { items.values.toList() }
    override fun getItem(itemId: String): VaultItem? = lock.withLock { items[itemId] }

    override fun envelopes(): List<WireItem> = lock.withLock {
        db.query("SELECT itemId,vaultId,rev,createdAt,updatedAt,deleted,conflict,formatVersion,attachmentIds,blob FROM items") { r ->
            WireItem(
                itemId = r.string(0)!!, vaultId = r.string(1)!!, rev = r.long(2),
                createdAt = r.long(3), updatedAt = r.long(4),
                deleted = r.int(5) != 0, conflict = r.int(6) != 0, formatVersion = r.int(7),
                attachmentIds = json.decodeFromString(idList, r.string(8)!!), blob = r.string(9),
            )
        }
    }

    override fun envelope(itemId: String): WireItem? = lock.withLock {
        db.query("SELECT itemId,vaultId,rev,createdAt,updatedAt,deleted,conflict,formatVersion,attachmentIds,blob FROM items WHERE itemId=?", itemId) { r ->
            WireItem(
                itemId = r.string(0)!!, vaultId = r.string(1)!!, rev = r.long(2),
                createdAt = r.long(3), updatedAt = r.long(4),
                deleted = r.int(5) != 0, conflict = r.int(6) != 0, formatVersion = r.int(7),
                attachmentIds = json.decodeFromString(idList, r.string(8)!!), blob = r.string(9),
            )
        }.firstOrNull()
    }

    override fun upsertGrant(grant: WireGrant): Unit = lock.withLock {
        db.exec(
            "INSERT OR REPLACE INTO grants(vaultId,userId,role,wrappedVk,rev,sealedVk) VALUES(?,?,?,?,?,?)",
            grant.vaultId, grant.userId, grant.role, grant.wrappedVk, grant.rev, grant.sealedVk,
        )
    }

    override fun grants(): List<WireGrant> = lock.withLock {
        db.query("SELECT vaultId,userId,role,wrappedVk,rev,sealedVk FROM grants") { r ->
            WireGrant(r.string(0)!!, r.string(1)!!, r.string(2)!!, r.string(3)!!, r.long(4), r.string(5))
        }
    }

    override fun upsertVault(vault: WireVault): Unit = lock.withLock {
        // wireJson is the authoritative row (v3 — carries the spec 03 §11 lifecycle
        // fields); the typed columns stay written so a downgraded client still reads a
        // coherent (pre-v3-shaped) row.
        db.exec(
            "INSERT OR REPLACE INTO vaults(vaultId,type,rev,metaBlob,createdAt,wireJson) VALUES(?,?,?,?,?,?)",
            vault.vaultId, vault.type, vault.rev, vault.metaBlob, vault.createdAt,
            json.encodeToString(WireVault.serializer(), vault),
        )
    }

    override fun vaults(): List<WireVault> = lock.withLock {
        db.query("SELECT vaultId,type,rev,metaBlob,createdAt,wireJson FROM vaults") { r ->
            // A pre-v3 row has wireJson NULL: reconstruct from the typed columns (its
            // lifecycle fields were never stored; it self-heals on its next delivery).
            r.string(5)?.let { json.decodeFromString(WireVault.serializer(), it) }
                ?: WireVault(r.string(0)!!, r.string(1)!!, r.long(2), r.string(3)!!, r.long(4))
        }
    }

    override fun dropVault(vaultId: String): Unit = lock.withLock {
        items.values.filter { it.vaultId == vaultId }.map { it.itemId }.forEach { items.remove(it) }
        db.exec("DELETE FROM items WHERE vaultId=?", vaultId)
        db.exec("DELETE FROM grants WHERE vaultId=?", vaultId)
        db.exec("DELETE FROM vaults WHERE vaultId=?", vaultId)
    }

    override fun clear(): Unit = lock.withLock {
        items.clear()
        db.exec("DELETE FROM items"); db.exec("DELETE FROM grants"); db.exec("DELETE FROM vaults")
        db.exec("INSERT OR REPLACE INTO kv(key,value) VALUES('cursor','0')")
    }

    /** How deep the calls of [atomically] on this thread are; only the outermost opens the box's transaction. */
    private var txDepth = 0

    // Re-entrant: a write that is several statements (a held vault and its rows, the quarantined rows) runs in a
    // transaction of its own when its caller has none, and inside its caller's when it has one, under a savepoint: a
    // block that throws leaves none of its own writes behind, whatever its caller then does (a caller that catches the
    // failure and commits commits what came before the block, and nothing of it). Not the box's own nesting: the
    // desktop's and the iPhone's boxes do not nest transactions, and the Android box's nested transaction fails the
    // whole outer one instead.
    override fun atomically(block: () -> Unit): Unit = lock.withLock {
        if (txDepth > 0) {
            txDepth++
            try {
                underSavepoint(block)
            } finally {
                txDepth--
            }
        } else {
            txDepth++
            try {
                db.tx(block)
            } finally {
                txDepth--
            }
        }
    }

    /**
     * Run [block] inside the box's open transaction under a savepoint of its own: when it throws, every write it made
     * is undone and the transaction goes on as it was before the block; the failure is thrown on.
     */
    private fun <T> underSavepoint(block: () -> T): T {
        val name = "sp" + (++savepoints)
        try {
            db.exec("SAVEPOINT $name")
            try {
                val result = block()
                db.exec("RELEASE $name")
                return result
            } catch (t: Throwable) {
                db.exec("ROLLBACK TO $name")
                db.exec("RELEASE $name")
                throw t
            }
        } finally {
            savepoints--
        }
    }

    override fun evictDecrypted(): Unit = lock.withLock { items.clear() } // durable rows kept

    override fun close(): Unit = lock.withLock { db.close() }

    override fun enqueue(mutation: Mutation): Unit = lock.withLock {
        // INSERT OR REPLACE also resets staged=0: a re-enqueue (reinstate replay) returns
        // the row to the pushable state.
        db.exec(
            "INSERT OR REPLACE INTO queue(mutationId,vaultId,json,staged) VALUES(?,?,?,0)",
            mutation.mutationId, mutation.vaultId, json.encodeToString(Mutation.serializer(), mutation),
        )
    }

    override fun pending(): List<Mutation> = lock.withLock {
        db.query("SELECT json FROM queue WHERE staged=0 ORDER BY seq") { r ->
            json.decodeFromString(Mutation.serializer(), r.string(0)!!)
        }
    }

    override fun dequeue(mutationId: String): Unit = lock.withLock {
        db.exec("DELETE FROM queue WHERE mutationId=?", mutationId)
    }

    override fun dropPending(vaultId: String): Unit = lock.withLock {
        db.exec("DELETE FROM queue WHERE vaultId=?", vaultId)
    }

    override fun markStagedDenied(mutationId: String): Unit = lock.withLock {
        db.exec("UPDATE queue SET staged=1 WHERE mutationId=?", mutationId)
    }

    override fun stagedDenied(): List<Mutation> = lock.withLock {
        db.query("SELECT json FROM queue WHERE staged=1 ORDER BY seq") { r ->
            json.decodeFromString(Mutation.serializer(), r.string(0)!!)
        }
    }

    override fun queueInOrder(): List<Pair<Mutation, Boolean>> = lock.withLock {
        db.query("SELECT json, staged FROM queue ORDER BY seq") { r ->
            json.decodeFromString(Mutation.serializer(), r.string(0)!!) to (r.int(1) != 0)
        }
    }

    // ---- vault lifecycle (spec 03 §11) — durable: the holding area's retention promise
    // and the replay floors must survive process restarts. NOT wiped by [clear] (like the
    // queue: safety state a 410 resync must not erase).

    // A held vault is one `held` row (the record without its items and parked writes) and one `held_rows` row per item
    // and per parked write, in order (v4): no row grows with the number of items.

    override fun putHeld(held: HeldVaultRecord): Unit = atomically {
        val id = held.vault.vaultId
        db.exec(
            "INSERT OR REPLACE INTO held(vaultId,json,expungeAt) VALUES(?,?,?)",
            id, json.encodeToString(HeldVaultRecord.serializer(), held.copy(items = emptyList(), parked = emptyList())), held.expungeAt,
        )
        db.exec("DELETE FROM held_rows WHERE vaultId=?", id)
        held.items.forEachIndexed { n, row -> putHeldRow(id, HELD_ITEMS, n, json.encodeToString(WireItem.serializer(), row)) }
        held.parked.forEachIndexed { n, m -> putHeldRow(id, HELD_PARKED, n, json.encodeToString(Mutation.serializer(), m)) }
    }

    override fun getHeld(vaultId: String): HeldVaultRecord? = lock.withLock {
        val header = db.query("SELECT json FROM held WHERE vaultId=?", vaultId) { r ->
            json.decodeFromString(HeldVaultRecord.serializer(), r.string(0)!!)
        }.firstOrNull() ?: return@withLock null
        withRows(header, db.query("SELECT kind,json FROM held_rows WHERE vaultId=? ORDER BY kind, n", vaultId) { r -> r.string(0)!! to r.string(1)!! })
    }

    override fun heldVaults(): List<HeldVaultRecord> = lock.withLock {
        val rows = HashMap<String, MutableList<Pair<String, String>>>()
        db.query("SELECT vaultId,kind,json FROM held_rows ORDER BY vaultId, kind, n") { r ->
            rows.getOrPut(r.string(0)!!) { ArrayList() }.add(r.string(1)!! to r.string(2)!!)
        }
        db.query("SELECT json FROM held") { r -> json.decodeFromString(HeldVaultRecord.serializer(), r.string(0)!!) }
            .map { withRows(it, rows[it.vault.vaultId].orEmpty()) }
    }

    /** [header] with its items and parked writes from [rows] (kind, json), after any the header still holds itself. */
    private fun withRows(header: HeldVaultRecord, rows: List<Pair<String, String>>): HeldVaultRecord {
        if (rows.isEmpty()) return header
        return header.copy(
            items = header.items + rows.filter { it.first == HELD_ITEMS }.map { json.decodeFromString(WireItem.serializer(), it.second) },
            parked = header.parked + rows.filter { it.first == HELD_PARKED }.map { json.decodeFromString(Mutation.serializer(), it.second) },
        )
    }

    override fun removeHeld(vaultId: String): Unit = atomically {
        db.exec("DELETE FROM held WHERE vaultId=?", vaultId)
        db.exec("DELETE FROM held_rows WHERE vaultId=?", vaultId)
    }

    override fun addConsumedDeleteId(deleteId: String): Unit = lock.withLock {
        db.exec("INSERT OR REPLACE INTO consumed_delete_ids(deleteId) VALUES(?)", deleteId)
    }

    override fun isConsumedDeleteId(deleteId: String): Boolean = lock.withLock {
        db.query("SELECT deleteId FROM consumed_delete_ids WHERE deleteId=?", deleteId) { it.string(0) }.isNotEmpty()
    }

    override fun lastVerifiedTransferSeq(vaultId: String): Long = lock.withLock {
        db.query("SELECT seq FROM transfer_seq WHERE vaultId=?", vaultId) { it.long(0) }.firstOrNull() ?: 0L
    }

    override fun setLastVerifiedTransferSeq(vaultId: String, seq: Long): Unit = lock.withLock {
        db.exec("INSERT OR REPLACE INTO transfer_seq(vaultId,seq) VALUES(?,?)", vaultId, seq)
    }

    private companion object {
        /** The `held_rows.kind` of a held item, and the field of the held record its items were kept in before v4. */
        const val HELD_ITEMS = "items"

        /** The `held_rows.kind` of a parked write, and the field of the held record they were kept in before v4. */
        const val HELD_PARKED = "parked"

        /** How many characters of an old value one query of the v4 step reads: at most 1 MiB in UTF-8. */
        const val PIECE_CHARS = 262_144L
    }
}

/** Factory: open (or create) the per-account durable cache at [path]. */
fun sqliteVaultCache(path: String, userId: String): VaultCache = SqliteVaultCache(openSqlBox(path), userId)

/**
 * Whether the durable cache at [path] carries the mark of a stop at a jump of the server's change counter (the client
 * state [io.silencelen.andvari.core.client.items.ItemStore.RESTORED_STOP], kept as [SqliteVaultCache.clientState] keeps
 * it): read straight from the database, without the account check, the migration or any table being made. False where
 * the database holds no client state at all; null where it cannot be read.
 */
internal fun sqliteRestoredStopMarked(path: String): Boolean? = runCatching {
    val db = openSqlBox(path)
    try {
        val kv = db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='kv'") { it.string(0) }
        kv.isNotEmpty() && db.query("SELECT value FROM kv WHERE key=?", "cs:" + io.silencelen.andvari.core.client.items.ItemStore.RESTORED_STOP) { it.string(0) }.isNotEmpty()
    } finally {
        db.close()
    }
}.getOrNull()

/**
 * Whether the durable cache at [path] holds changes that were never sent, as the sign-out counts them: a row of the
 * queue (staged or not), or a change parked with a held vault. Read straight from the database, without the account's
 * key, the account check, the migration or any table being made. False where the database holds no table at all (made
 * empty, never written). Null where it cannot be told: the file cannot be read, it has tables but no queue, or it
 * holds a held vault in a form older than the one that keeps parked changes as rows of their own.
 */
internal fun sqliteHoldsUnsent(path: String): Boolean? = runCatching {
    val db = openSqlBox(path)
    try {
        val tables = db.query("SELECT name FROM sqlite_master WHERE type='table'") { it.string(0) }.filterNotNull().toSet()
        when {
            tables.isEmpty() -> false
            "queue" !in tables -> null
            db.query("SELECT seq FROM queue LIMIT 1") { it.long(0) }.isNotEmpty() -> true
            "held_rows" in tables && db.query("SELECT n FROM held_rows WHERE kind=? LIMIT 1", "parked") { it.long(0) }.isNotEmpty() -> true
            "held" in tables && db.query("SELECT expungeAt FROM held LIMIT 1") { it.long(0) }.isNotEmpty() && ("held_rows" !in tables || db.userVersion < 4) -> null
            else -> false
        }
    } finally {
        db.close()
    }
}.getOrNull()
