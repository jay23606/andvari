package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.FillSnapshotStore
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int

/** What [ContentState.notice] is about, so an app can tell its notices apart without reading the sentence. */
enum class ContentNoticeKind {
    /** Something the person asked for went well ("Synced.", moved, copied, restored, deleted for good). */
    DONE,

    /** The change waits on this device and is sent when the server can be reached. */
    QUEUED,

    /** A refusal or failure of an intent whose screen had already gone. */
    REFUSED,

    /** A save with files that was cut short: finished now, finished in part, or not yet. */
    KEPT_SAVE,

    /** What this device keeps for later (kept saves, unfinished moves, the automatic saves) could not be read or carried over. */
    RECORDS,

    /** What a lock cut short before it finished, said at the next unlock: [ContentState.lockCut] lists each. */
    LOCK,

    /**
     * A restore from the trash or a delete for good that the server answered as done and did not perform: the next read
     * of the trash still lists the item. Said once; a warning, not a success.
     */
    NOT_DONE_ON_SERVER,

    /**
     * An item restored or deleted for good on this device is in the trash again, after a later deletion by another
     * device or member: said as what is so, once, accusing nobody.
     */
    IN_TRASH_AGAIN,
}

/** What a lock cut short ([LockCut.kind]). */
enum class LockCutKind {
    /** A save not kept on this device ([io.silencelen.andvari.core.client.items.LockedBeforeKept]). [LockCut.name]: the item. */
    SAVE,

    /** An import the lock stopped: [LockCut.done] items saved of [LockCut.total]. */
    CSV_IMPORT,

    /** A copy of a held vault's items into a vault ([VaultContent.bringHeldItemsInto]): at least [LockCut.done] of [LockCut.total] copied, from [LockCut.name] into [LockCut.target]. */
    VAULT_COPY,

    /** A move of the item [LockCut.name] into [LockCut.target] that may not have finished. */
    MOVE,

    /** A copy of the one item [LockCut.name] into [LockCut.target] that may not have finished. */
    ITEM_COPY,

    /** A delete of the item [LockCut.name] that may not have finished. */
    ITEM_DELETE,

    /** The file [LockCut.name] was being added to an editor's item and was not. */
    FILE,

    /** A restore of [LockCut.name] from the trash that may not have finished. */
    RESTORE,

    /** Putting back an earlier version of [LockCut.name], not done. */
    VERSION,

    /**
     * A copy of a vault's items into the personal vault ([VaultContent.saveVaultItemsToPersonal]): at least [LockCut.done]
     * of [LockCut.total] copied, from [LockCut.name] into [LockCut.target]. Copying again copies every item again, the
     * ones already copied too, so its line never says that a second run makes no duplicates.
     */
    PERSONAL_COPY,

    /**
     * An editor of the existing item [LockCut.name] that held work not saved yet ([VaultContent.editorUnsaved]) when a
     * lock closed it: the work was not kept. Told from the record at rest ([LockCut.named] false) it names no item and
     * stands for [LockCut.total] such editors.
     */
    EDIT,

    /**
     * An editor of a new item, never saved, that held something ([VaultContent.editorUnsaved]) when a lock closed it: the
     * item was not saved. It has no name; [LockCut.total] is how many such editors, named or told from the record at rest.
     */
    ADDING,
}

/**
 * One thing a lock cut short, as the next unlock's content says it ([ContentState.lockCut], with
 * [ContentNoticeKind.LOCK]). Names are labels (an item's name cut to a line, a file's safe name, a vault's name as this
 * device knows it), never a secret.
 */
class LockCut internal constructor(
    val kind: LockCutKind,
    val name: String,
    /** The vault written into, for COPY, MOVE and COPY_ITEM; "" otherwise. */
    val target: String,
    /** COPY and IMPORT: how many were done (at least), of [total]; 0 otherwise. EDIT and ADDING: [total] editors. */
    val done: Int,
    val total: Int,
    /**
     * False for one told from the record at rest alone ([UnsavedAtLock]): an earlier run of the app noted it and kept
     * its kind and counts, never its name, so [name] and [target] are "" and the line says it without one. A SAVE of
     * this kind stands for [total] saves.
     */
    internal val named: Boolean = true,
) {
    /** The sentence for this one ([ContentState.notice] joins them). */
    val line: String get() = ContentCopy.lockCut(this)
}

/**
 * Changes the person made that a lock overtook before this device kept them
 * ([io.silencelen.andvari.core.client.items.LockedBeforeKept]): a plain save (no files) not yet sealed, and the batches
 * of an import a lock stopped; and work a lock cut short before it finished (a copy into a vault with its counts, a move,
 * a delete, a file being added, a restore, an editor's work not saved yet). Keeping them would need a seal the lock has taken away, and the screen that
 * would have been told has gone, so the next unlock's content says it instead ([ContentState.notice], of kind
 * [ContentNoticeKind.LOCK], each in [ContentState.lockCut]).
 *
 * Held in this process's memory with its names: an item's name (never a secret of it), a file's or a vault's name, and
 * counts. One per account at one server ([ContentStores]), so another account never sees it; said until the app
 * reports its notice shown, and dropped with the account's other kept records when the person forgets the server or
 * the account, or the account is deleted ([ContentStores.drop]); a sign-out or a policy's removal of the copy keeps it.
 *
 * Beside it, [rest] keeps kinds and numbers only, so that an app the system ends while it is locked still tells it at
 * the next opening: how many saves were not kept, an import's kept and lost, and for each piece of other work cut
 * short its kind, done and total. No name of an item, a file or a vault, and no item's id. It is written before the
 * call that notes something returns, and holds everything this holder still has to tell and everything [taken] gave
 * out that is neither reported shown ([shown]) nor given back ([giveBack]). A holder made in a new process starts
 * from it: what it holds is told from the counts alone, and since this process never held their names, nothing is
 * counted twice. A record that cannot be read counts as holding nothing; nothing throws.
 */
class UnsavedAtLock internal constructor(
    /** The record at rest of this holder ([ContentStores.UNSAVED]); null: none, this holder alone. */
    private var rest: FillSnapshotStore? = null,
) {
    private val lock = SynchronizedObject()
    /** The items whose save was not kept, by item ([save]'s key), each with its label: items are counted, not names. */
    private val names = LinkedHashMap<String, String>()
    private var unkeyed = 0
    private var importKept = 0
    private var importLost = 0
    private val cuts = ArrayList<LockCut>()

    /** Saves an earlier run of the app noted, read from [rest]: a number, with no name and no item. */
    private var restSaves = 0

    /** What [taken] gave out that is neither reported shown ([shown]) nor given back ([giveBack]): kept in [rest] until then. */
    private val out = ArrayList<Taken>()

    /**
     * Notices said once of conflict copies that an opening held, not put away and not shown, when it closed: the next
     * opening of the account says them again ([takeNotices]). In this process's memory only, never in [rest]: a process
     * that ends drops them. They go with [clear] and [dropNotices].
     */
    private val notices = ArrayList<io.silencelen.andvari.core.client.items.ItemNotice>()

    init {
        synchronized(lock) { load() }
    }

    /**
     * A save of the item named [name] was not kept. [item] tells items apart (its id, or a new item's minted id): two
     * items with the same name, or two with no name, are two changes; a second save of the same item is one. Null: an
     * item this content cannot name by id, counted on its own.
     */
    internal fun save(name: String, item: String? = null) = synchronized(lock) {
        names[item ?: "unkeyed|${unkeyed++}"] = ItemText.label(name)
        persist()
    }

    /** An import kept [kept] of its items and not [lost] more. */
    internal fun import(kept: Int, lost: Int) = synchronized(lock) {
        importKept += kept
        importLost += lost
        persist()
    }

    /** Work of [kind] a lock cut short ([LockCut]). */
    internal fun cut(kind: LockCutKind, name: String, target: String = "", done: Int = 0, total: Int = 0) = synchronized(lock) {
        val label = if (kind == LockCutKind.FILE) name else ItemText.label(name)
        cuts += LockCut(kind, label, target, done, total)
        persist()
    }

    /**
     * What to tell the person, once, and each thing in it: null when nothing was lost or cut short. It stays in [rest]
     * until it is reported shown ([shown]) or given back ([giveBack]).
     */
    internal fun taken(): Taken? = synchronized(lock) {
        if (names.isEmpty() && restSaves == 0 && importLost == 0 && cuts.isEmpty()) return@synchronized null
        val all = ArrayList<LockCut>()
        names.values.forEach { all += LockCut(LockCutKind.SAVE, it, "", 0, 0) }
        if (restSaves > 0) all += LockCut(LockCutKind.SAVE, "", "", 0, restSaves, named = false)
        if (importLost > 0) all += LockCut(LockCutKind.CSV_IMPORT, "", "", importKept, importKept + importLost)
        val told = counted(cuts)
        all += told
        val saves = listOf(
            ContentCopy.unsavedAtLock(names.values.toList(), 0, 0),
            if (restSaves > 0) ContentCopy.unsavedAtRest(restSaves) else "",
            ContentCopy.unsavedAtLock(emptyList(), importKept, importLost),
        )
        val said = saves.filter { it.isNotEmpty() } + told.map { it.line }
        val t = Taken(said.joinToString(" "), all, LinkedHashMap(names), importKept, importLost, cuts.toList(), restSaves)
        names.clear()
        importKept = 0
        importLost = 0
        cuts.clear()
        restSaves = 0
        out += t
        t
    }

    /**
     * An editor a lock closed with work not saved yet ([LockCutKind.EDIT] of the item named [name], [LockCutKind.ADDING]
     * with no name), noted as [cut] notes work: the entry itself, so that a Save pressed as the lock came can take it
     * back ([forget]) and be told alone.
     */
    internal fun editor(kind: LockCutKind, name: String): LockCut = synchronized(lock) {
        LockCut(kind, ItemText.label(name), "", 0, 1).also {
            cuts += it
            persist()
        }
    }

    /** The entry [cut] ([editor]) goes, here and at rest, unless it was taken to be said already. */
    internal fun forget(cut: LockCut) = synchronized(lock) {
        if (cuts.removeAll { it === cut }) persist()
    }

    /**
     * The account signed out: the editors a lock closed ([LockCutKind.EDIT], [LockCutKind.ADDING]) go, here and at
     * rest, since the person ended that session themselves. Everything else this holder holds stays, as before. What a
     * notice took and no report marked was given back by the vault's close before the sign-out, so it is among them.
     */
    internal fun dropEditors() = synchronized(lock) {
        if (cuts.removeAll { it.kind == LockCutKind.EDIT || it.kind == LockCutKind.ADDING }) persist()
    }

    /**
     * [cuts] as they are said: the editors of new items ([LockCutKind.ADDING]) are one entry with their count, and so
     * are the editors told from the record at rest ([LockCutKind.EDIT], named false), each where its first stood. An edit
     * with its item's name stays one entry of its own. What is kept and given back is [cuts] as noted.
     */
    private fun counted(cuts: List<LockCut>): List<LockCut> {
        val out = ArrayList<LockCut>()
        for (c in cuts) {
            val together = c.kind == LockCutKind.ADDING || (c.kind == LockCutKind.EDIT && !c.named)
            val i = if (together) out.indexOfFirst { it.kind == c.kind && (c.kind == LockCutKind.ADDING || it.named == c.named) } else -1
            if (i < 0) out += c else out[i] = LockCut(c.kind, "", "", 0, out[i].total + c.total, out[i].named && c.named)
        }
        return out
    }

    /**
     * [t], taken by an opening that closed before the person was shown it, waits again for the next opening, with
     * nothing counted twice: a save of an item noted again since is one change, under its newer label.
     */
    internal fun giveBack(t: Taken) = synchronized(lock) {
        out.removeAll { it === t }
        t.names.forEach { (item, label) -> if (item !in names) names[item] = label }
        importKept += t.importKept
        importLost += t.importLost
        restSaves += t.restSaves
        cuts.addAll(0, t.rawCuts)
        persist()
    }

    /**
     * The notice that said [t] was reported shown: exactly what [t] held leaves [rest]; anything noted after [t] was
     * built stays, to be told by the next notice.
     */
    internal fun shown(t: Taken) = synchronized(lock) {
        if (out.removeAll { it === t }) persist()
    }

    /** [taken]'s sentence alone. */
    internal fun take(): String? = taken()?.text

    internal fun clear() = synchronized(lock) {
        names.clear()
        importKept = 0
        importLost = 0
        cuts.clear()
        restSaves = 0
        out.clear()
        notices.clear()
        persist()
    }

    /** [said] waits for the next opening; a notice held already (by its id) is not held twice. */
    internal fun carryNotices(said: List<io.silencelen.andvari.core.client.items.ItemNotice>) = synchronized(lock) {
        for (n in said) if (notices.none { it.id == n.id }) notices += n
    }

    /** What [carryNotices] holds, given out once, for the opening that says it. */
    internal fun takeNotices(): List<io.silencelen.andvari.core.client.items.ItemNotice> = synchronized(lock) {
        notices.toList().also { notices.clear() }
    }

    /** The account signed out, or a policy removed its copy: what [carryNotices] holds goes. */
    internal fun dropNotices() = synchronized(lock) { notices.clear() }

    /** True when this holder has anything to tell or anything told and not yet reported. */
    internal fun holdsAny(): Boolean = synchronized(lock) {
        names.isNotEmpty() || restSaves > 0 || importKept > 0 || importLost > 0 || cuts.isNotEmpty() || out.isNotEmpty()
    }

    /**
     * The account's records moved to another name ([ContentStores.carry]): the record at rest is written at [to] and
     * then removed from where it was.
     */
    internal fun refile(to: FillSnapshotStore) = synchronized(lock) {
        val from = rest
        rest = to
        persist()
        if (from != null && from !== to) runCatching { from.delete() }
    }

    /** [rest] read into this holder; a record that is not there, or cannot be read, holds nothing. */
    private fun load() {
        val held = runCatching { rest?.read()?.let { decode(it) } }.getOrNull() ?: return
        restSaves = held.saves
        importKept = held.importKept
        importLost = held.importLost
        held.cuts.forEach { (kind, done, total) -> cuts += LockCut(kind, "", "", done, total, named = false) }
    }

    /**
     * [rest] made to say what this holder holds, in kinds and numbers: every item noted once (one noted again since its
     * notice was taken is one change, as [giveBack] counts it), the saves of an earlier run, the import's counts and
     * each cut. Nothing to say removes it. A write that fails is not thrown: the holder in memory still tells it.
     */
    private fun persist() {
        val store = rest ?: return
        val items = LinkedHashSet<String>()
        out.forEach { items += it.names.keys }
        items += names.keys
        val saves = items.size + restSaves + out.sumOf { it.restSaves }
        val kept = importKept + out.sumOf { it.importKept }
        val lost = importLost + out.sumOf { it.importLost }
        val all = out.flatMap { it.rawCuts } + cuts
        if (saves == 0 && kept == 0 && lost == 0 && all.isEmpty()) {
            runCatching { store.delete() }
            return
        }
        runCatching { store.write(encode(AtRest(saves, kept, lost, all.map { Triple(it.kind, it.done, it.total) }))) }
    }

    /** [text] and [cuts] are what is said; the rest is what [giveBack] puts back as it was. */
    internal class Taken(
        val text: String,
        val cuts: List<LockCut>,
        val names: Map<String, String>,
        val importKept: Int,
        val importLost: Int,
        val rawCuts: List<LockCut>,
        /** Saves of an earlier run, told by their number alone. */
        val restSaves: Int = 0,
    )

    /** The record at rest: kinds and numbers only. */
    internal class AtRest(val saves: Int, val importKept: Int, val importLost: Int, val cuts: List<Triple<LockCutKind, Int, Int>>)

    internal companion object {
        /** `{"saves":n,"importKept":n,"importLost":n,"cuts":[["KIND",done,total],…]}` */
        fun encode(r: AtRest): ByteArray = JsonObject(
            mapOf(
                "saves" to JsonPrimitive(r.saves),
                "importKept" to JsonPrimitive(r.importKept),
                "importLost" to JsonPrimitive(r.importLost),
                "cuts" to JsonArray(r.cuts.map { (k, d, t) -> JsonArray(listOf(JsonPrimitive(k.name), JsonPrimitive(d), JsonPrimitive(t))) }),
            ),
        ).toString().encodeToByteArray()

        /** [bytes] as a record, or null where anything in it is not as [encode] writes it. */
        fun decode(bytes: ByteArray): AtRest? = runCatching {
            val o = Json.parseToJsonElement(bytes.decodeToString()) as JsonObject
            fun count(e: JsonElement?): Int = (e as JsonPrimitive).also { require(!it.isString) }.int.also { require(it >= 0) }
            val cuts = (o["cuts"] as JsonArray).map { e ->
                val a = e as JsonArray
                require(a.size == 3)
                val kind = (a[0] as JsonPrimitive).also { require(it.isString) }.content
                Triple(LockCutKind.entries.first { it.name == kind }, count(a[1]), count(a[2]))
            }
            AtRest(count(o["saves"]), count(o["importKept"]), count(o["importLost"]), cuts)
        }.getOrNull()
    }
}
