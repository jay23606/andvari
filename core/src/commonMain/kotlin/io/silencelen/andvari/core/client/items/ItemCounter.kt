package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.CoreLog
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.VaultCache
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The per-item counter (spec 02 §3, §7): a whole JSON number under the top-level key [KEY] of a sealed item document.
 * The server's `rev` is not bound into an item's seal, so the counter is what orders the versions of one item: every
 * push seal writes one above the highest counter the device knows for the item, and the ceiling again once it is
 * reached. One rule for both core engines and both seals, graded by spec/test-vectors/itemcounter.json.
 *
 * The seal stamps the counter and the open takes it out of the document it hands on, so a caller never holds one and
 * can never seal an old counter again (a restore, a copy or an undo seals one above, never the old value).
 */
object ItemCounter {
    /** The key of the counter in the sealed item document. */
    const val KEY = "itemV"

    /** The highest counter, 2^53-1: a seal at it writes it again. */
    const val CEILING: Long = 9007199254740991L

    /** The counter a new id is sealed at: nothing is known of it, so one above 0. */
    const val FIRST: Long = 1L

    /** A device's high-water mark for one item: the highest counter it applied, and whether the item stands deleted. */
    data class Mark(val v: Long, val deleted: Boolean)

    /** What a device does with a delivered row of an item ([verdict]). */
    object Verdict {
        /** The row becomes the item. */
        const val APPLY = "apply"

        /** The device keeps the version it holds, under the delivered rev. */
        const val KEEP_HELD = "keep-held"

        /** The item stays deleted on the device. */
        const val KEEP_DELETED = "keep-deleted"

        /** The row is kept aside: never shown or filled. */
        const val SET_ASIDE = "set-aside"

        /** The row becomes the item, and the device keeps the version it holds as a conflict copy. */
        const val CONFLICT_COPY_HELD = "conflict-copy-held"
    }

    private val json = Json

    /**
     * The counter the decrypted item document [doc] carries: a JSON number under the top-level [KEY] that is a whole
     * number from 0 to [CEILING]. A string, a fraction, a negative number, null, true, an object, an array, a number past
     * the ceiling, a key that is not at the top level and no key at all read as 0 (the rule of a vault's `metaV`).
     */
    fun of(doc: JsonElement): Long {
        val p = (doc as? JsonObject)?.get(KEY) as? JsonPrimitive ?: return 0L
        return if (p.isString) 0L else ItemCodec.parseMetaV(p.content)
    }

    /** [of] for the document's text [docJson]; a text that is not JSON carries no counter. */
    fun parse(docJson: String): Long {
        val tree = try {
            json.parseToJsonElement(docJson)
        } catch (e: IllegalArgumentException) {
            return 0L
        }
        return of(tree)
    }

    /**
     * The counter a push seal writes: one above the highest of [mark]'s value (deleted or not), [held] (the counter of
     * the version this device holds) and [queued] (the highest counter among the item's puts still waiting), each absent
     * one counted as 0, and [CEILING] again once [CEILING] is reached.
     */
    fun next(mark: Mark?, held: Long?, queued: Long?): Long {
        val top = maxOf(mark?.v ?: 0L, held ?: 0L, queued ?: 0L)
        return if (top >= CEILING) CEILING else maxOf(top, 0L) + 1
    }

    /**
     * What a device does with a delivered row whose counter is [delivered] and whose conflict flag is [conflict], given
     * its [mark] for the item and the counter [held] of the version it holds (null when it holds none). No mark: the
     * device never saw the item and takes what it is served. A deleted mark: only a counter strictly above it brings the
     * item back, flag or not. A live mark: a counter at or above it applies (equal is no regression); below it, a row
     * without the flag keeps the held version, or is set aside when nothing is held; below it with the flag, the row
     * applies, and a held version above the row's counter is kept as a conflict copy.
     */
    fun verdict(mark: Mark?, held: Long?, delivered: Long, conflict: Boolean): String = when {
        mark == null -> Verdict.APPLY
        mark.deleted -> if (delivered > mark.v) Verdict.APPLY else Verdict.KEEP_DELETED
        delivered >= mark.v -> Verdict.APPLY
        !conflict -> if (held != null) Verdict.KEEP_HELD else Verdict.SET_ASIDE
        held != null && held > delivered -> Verdict.CONFLICT_COPY_HELD
        else -> Verdict.APPLY
    }

    /** [doc] as a reader is handed it: without the counter, which only the seal writes. */
    fun without(doc: ItemDoc): ItemDoc = if (KEY in doc.extras) doc.copy(extras = doc.extras - KEY) else doc

    /** The encoded document [tree] carrying counter [v] under [KEY], in place of any counter it carried. */
    fun stamped(tree: JsonObject, v: Long): JsonObject = JsonObject(tree - KEY + (KEY to JsonPrimitive(v)))

    // ==== the notice: one kind, three reasons ====

    /** The kind of the one notice of a replayed item, on both engines. */
    const val NOTICE_KIND = "item-replay"

    /** A row below the mark was kept off: the newer version held here was kept, or the row was set aside. */
    const val REASON_OLDER = "older"

    /** An item that stands deleted here was served live at or below its mark: it stays deleted here. */
    const val REASON_DELETED = "deleted"

    /** A row below the mark came with the conflict flag: it is the item, and the newer version held here is a copy. */
    const val REASON_OLDER_WON = "older-won"

    // ==== the marks: kept in the cache beside the item homes ====

    /**
     * This device's mark for [itemId] as [cache] keeps it; null when none is kept, or the entry does not read
     * ([unreadable]: the judging and the writing read that case on their own).
     */
    fun markOf(cache: VaultCache, itemId: String): Mark? = cache.itemMark(itemId)?.let { readMark(it) }

    /**
     * Whether [cache] keeps an entry for [itemId]'s mark that does not read: anything but decimal digits (a whole number
     * up to [CEILING]) with an optional ":d" ("+5", " 5", "5:x" and "" do not read). Such a mark is read as the counter
     * of the version this device holds ([judge]), and is never written over while it does not read ([write]).
     */
    fun unreadable(cache: VaultCache, itemId: String): Boolean = cache.itemMark(itemId)?.let { readMark(it) == null } == true

    /** [text] as a mark: decimal digits only, a whole number up to [CEILING], with an optional ":d"; null otherwise. */
    private fun readMark(text: String): Mark? {
        val deleted = text.endsWith(DELETED_SUFFIX)
        val digits = text.removeSuffix(DELETED_SUFFIX)
        if (digits.isEmpty() || digits.length > CEILING.toString().length || !digits.all { it in '0'..'9' }) return null
        val v = digits.toLongOrNull()?.takeIf { it in 0..CEILING } ?: return null
        return Mark(v, deleted)
    }

    private const val DELETED_SUFFIX = ":d"

    /** Write [mark] as [itemId]'s mark; an entry that does not read ([unreadable]) is left as it is. */
    private fun write(cache: VaultCache, itemId: String, mark: Mark) {
        if (unreadable(cache, itemId)) return
        if (markOf(cache, itemId) != mark) cache.setItemMark(itemId, if (mark.deleted) "${mark.v}$DELETED_SUFFIX" else mark.v.toString())
    }

    /**
     * A live version at counter [v] of [itemId] became the item here (a row applied at a pull, a put the server took, a
     * cached row opened at the start of a session) or was opened as the version a conflict displaced: the mark rises to
     * [v] when it is lower, and the item stands live. A row set aside or kept deleted before it is dropped. Never lowers
     * a mark: a version below it that is the item (a row with the conflict flag) leaves the mark where it is.
     */
    fun applied(cache: VaultCache, itemId: String, v: Long) {
        val old = markOf(cache, itemId)
        write(cache, itemId, Mark(maxOf(old?.v ?: 0L, v), false))
        if (cache.itemAside(itemId) != null) cache.setItemAside(itemId, null)
        if (cache.itemKeptDeleted(itemId) != null) cache.setItemKeptDeleted(itemId, null)
    }

    /**
     * The opened version at counter [v] of [itemId] that a conflict displaced (the server's answer to this device's put):
     * the mark rises to it, and nothing else changes (a deleted mark stays deleted).
     */
    fun displaced(cache: VaultCache, itemId: String, v: Long) {
        val old = markOf(cache, itemId)
        if (old == null || v > old.v) write(cache, itemId, Mark(maxOf(old?.v ?: 0L, v), old?.deleted ?: false))
    }

    /**
     * Seed the mark of [itemId] from the counter [v] of a cached row opened at the start of a session (an upgraded device
     * seeds its marks from its cache): raised when lower, never lowered, a deleted mark left as it is.
     */
    fun seeded(cache: VaultCache, itemId: String, v: Long) {
        val old = markOf(cache, itemId)
        if (old == null) write(cache, itemId, Mark(v, false)) else if (!old.deleted && v > old.v) write(cache, itemId, Mark(v, false))
    }

    /**
     * [itemId] was deleted (a served tombstone, or this device's delete the server took); [held] is the counter of the
     * version this device held of it (null: none that opens). The mark keeps the highest counter and stands deleted; an
     * item this device knows nothing of gets no mark. A row kept deleted or set aside before it is dropped.
     */
    fun deleted(cache: VaultCache, itemId: String, held: Long?) {
        val old = markOf(cache, itemId)
        val v = maxOf(old?.v ?: -1L, held ?: -1L)
        if (v >= 0) write(cache, itemId, Mark(v, true))
        if (cache.itemAside(itemId) != null) cache.setItemAside(itemId, null)
        if (cache.itemKeptDeleted(itemId) != null) cache.setItemKeptDeleted(itemId, null)
    }

    /**
     * Seed a deleted mark for [itemId] from the counter [v] of the envelope this device kept when the item was deleted
     * here, at the start of a session (a device that upgraded after the deletion keeps no mark for it). As [deleted]: the
     * mark keeps the highest counter and stands deleted, and is never lowered. A live mark is left as it is: the item
     * became live here after that deletion, and a kept envelope is pruned only later.
     */
    fun seededDeleted(cache: VaultCache, itemId: String, v: Long) {
        val old = markOf(cache, itemId)
        if (old == null || (old.deleted && v > old.v)) write(cache, itemId, Mark(maxOf(old?.v ?: 0L, v), true))
    }

    /**
     * [verdict] for a delivered row of [itemId], read against the mark [cache] keeps. A mark that does not read
     * ([unreadable]) is logged to [log] and read as the counter of the version this device holds ([held]), standing live;
     * with nothing held the row is set aside: it is never taken as first seen.
     */
    fun judge(cache: VaultCache, itemId: String, held: Long?, delivered: Long, conflict: Boolean, log: CoreLog = CoreLog.Silent): String {
        if (unreadable(cache, itemId)) {
            log.warn(CoreLog.EVENT_ITEM_MARK_UNREADABLE, if (held != null) "read as the held version's counter" else "no version held: the row is set aside")
            return if (held == null) Verdict.SET_ASIDE else verdict(Mark(held, false), held, delivered, conflict)
        }
        return verdict(markOf(cache, itemId), held, delivered, conflict)
    }

    /** The counter of the next push seal of [itemId]: [next] over the mark [cache] keeps, [held] and [queued]. */
    fun nextFor(cache: VaultCache, itemId: String, held: Long?, queued: Long?): Long = next(markOf(cache, itemId), held, queued)

    /**
     * What one pull kept off, to be said once per vault and reason with a count ([ReplayTally.groups]): the item's name
     * travels with a group that counts one. A row is said once per item and rev ([add] is told whether this rev is new).
     */
    class ReplayTally {
        /** One group of a pull's notice: a vault, a reason, whether its rows were set aside, how many, and the name of a lone one. */
        class Group(val vaultId: String, val reason: String, val setAside: Boolean, val count: Int, val itemName: String?)

        private class Key(val vaultId: String, val reason: String, val setAside: Boolean) {
            override fun equals(other: Any?): Boolean = other is Key && other.vaultId == vaultId && other.reason == reason && other.setAside == setAside
            override fun hashCode(): Int = (vaultId.hashCode() * 31 + reason.hashCode()) * 31 + setAside.hashCode()
        }

        private val byKey = LinkedHashMap<Key, MutableList<String?>>()

        /** One row of [vaultId] kept off for [reason] ([setAside]: with nothing held), named [itemName] when known. */
        fun add(vaultId: String, reason: String, itemName: String?, setAside: Boolean = false) {
            byKey.getOrPut(Key(vaultId, reason, setAside)) { ArrayList() }.add(itemName)
        }

        fun isEmpty(): Boolean = byKey.isEmpty()

        /** The groups in the order their first row came; a lone row's group carries its name, a set-aside one never does. */
        fun groups(): List<Group> = byKey.map { (k, names) ->
            Group(k.vaultId, k.reason, k.setAside, names.size, if (names.size == 1 && !k.setAside) names.single()?.takeIf { it.isNotBlank() } else null)
        }
    }
}
