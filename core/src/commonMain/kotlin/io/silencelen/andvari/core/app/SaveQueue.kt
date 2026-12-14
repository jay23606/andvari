package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.client.Account
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The account an extension may seal a captured login to: published by the unlocked app, removed with the session.
 * Public material only. [identityPub] is the account's X25519 identity key, the one grants are sealed to.
 */
@Serializable
data class SaveKeyPublication(val v: Int = SaveQueue.VERSION, val origin: String, val userId: String, val identityPub: String)

/**
 * One queued save as it is kept: who it is for, the login sealed to that account's key, and outside the seal the time
 * it was caught ([caughtAtMs], unix milliseconds). No plaintext. The outside time is not protected: it decides only
 * for an entry the account reading the queue cannot open ([SaveQueue.ageOthers]); an account's own entry is judged by
 * the time inside its seal. An entry written before entries carried a time has none.
 */
@Serializable
data class QueuedSave(val v: Int = SaveQueue.VERSION, val origin: String, val userId: String, val sealed: String, val caughtAtMs: Long? = null)

/** What is inside the seal. It names its account again, so an entry moved to another account's queue does not open as theirs. */
@Serializable
data class CapturedLogin(
    val magic: String = SaveQueue.MAGIC,
    val origin: String,
    val userId: String,
    /** The page or app the login is for: an origin, a URL or a domain. */
    val site: String,
    val username: String,
    val password: String,
    val capturedAtMs: Long,
    /** "safari" or "autofill". */
    val source: String,
    /**
     * For a login typed in an app (`androidapp://`): the fill gate's verdict for that app, read by the phone's own
     * autofill service when the person saved (the name of an AppFillGate.Verdict). Null for every other capture, and
     * for an app capture an earlier version queued: such a capture never replaces a saved password by itself.
     * Omitted from the encoding while null, so every other capture stays byte-identical.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val appVerdict: String? = null,
    /** The app's own label as the phone read it when the person saved; null when unknown. Omitted while null. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val appLabel: String? = null,
)

/**
 * Where the queue is kept: the published key and a bounded set of small entries (iOS: files in the App Group
 * container, which the Safari extension's native handler writes in the same layout). Never throws.
 */
interface SaveQueueStore {
    fun publication(): ByteArray?

    /** Publish the key, or remove it with null. */
    fun publish(bytes: ByteArray?)

    /** The entries, by id. */
    fun entries(): Map<String, ByteArray>

    /**
     * Add entry [id] (letters, digits and dashes) only if no entry has that id: an entry is never replaced. Returns
     * whether it was written; false when [id] is taken or the write failed.
     */
    fun add(id: String, bytes: ByteArray): Boolean

    fun remove(id: String)

    /** Remove every entry and the key. */
    fun clear()

    /**
     * How many entries there are. A store another process writes to counts them without reading or removing any
     * ([UseQueue.enqueue] asks it from the AutoFill extension).
     */
    fun count(): Int = entries().size

    /** A host with no extension that saves. */
    object None : SaveQueueStore {
        override fun publication(): ByteArray? = null
        override fun publish(bytes: ByteArray?) {}
        override fun entries(): Map<String, ByteArray> = emptyMap()
        override fun add(id: String, bytes: ByteArray) = false
        override fun remove(id: String) {}
        override fun clear() {}
        override fun count(): Int = 0
    }
}

/** [SaveQueueStore] in memory (tests). */
class InMemorySaveQueue : SaveQueueStore {
    var key: ByteArray? = null
    val map = LinkedHashMap<String, ByteArray>()

    override fun publication(): ByteArray? = key

    override fun publish(bytes: ByteArray?) {
        key = bytes
    }

    override fun entries(): Map<String, ByteArray> = LinkedHashMap(map)

    override fun add(id: String, bytes: ByteArray): Boolean {
        if (id in map) return false
        map[id] = bytes
        return true
    }

    override fun remove(id: String) {
        map.remove(id)
    }

    override fun clear() {
        key = null
        map.clear()
    }

    override fun count(): Int = map.size
}

/** How queuing a captured login ended. */
enum class SaveQueued {
    QUEUED,

    /** The app has published no key: nobody is signed in, or the server's policy forbids keeping data here. */
    NO_ACCOUNT,

    /** The queue is full, or a field is too long, or there is no password. Nothing was written. */
    REFUSED,
}

/**
 * Why a captured login was not queued ([SaveQueue.enqueueOrWhy]). A value only: it carries nothing of the login.
 * [NO_PUBLISHED_KEY] is [SaveQueued.NO_ACCOUNT]; every other value is [SaveQueued.REFUSED].
 */
enum class SaveNotQueued {
    /** The app has published no key: nobody is signed in, the app was not unlocked here since sign-in, or the server's policy forbids keeping data here. */
    NO_PUBLISHED_KEY,

    /** A login the queue does not take: no password, a field or the site too long, or its sealed entry over the size bound. */
    NOT_TAKEN,

    /** The published account already has [SaveQueue.MAX_ENTRIES] entries waiting. */
    QUEUE_FULL,

    /** The seal or its encoding failed, no write succeeded, a minted id was not valid, or something threw. */
    FAULT,

    /**
     * The system named the save's site only by an app's App ID (`TEAMID.bundle.id`): an App ID names an app, never a web
     * site, and every client would read it as one, so nothing is queued and nothing is written.
     */
    APP_ID_NOT_A_SITE,
}

/**
 * The saves an extension captured for the app to import (design 2026-11-09, "Saving"). The extensions never contact
 * the server and hold no vault key, so a new login is sealed (libsodium sealed box) to the account's public key and
 * queued; only the unlocked app can open it, and it writes nothing until the person confirms each one. Anything that
 * can write to the App Group can queue an entry, so an entry is a proposal, never a write.
 */
object SaveQueue {
    /** The form of an entry's outside and of its seal: 2 is a bare `crypto_box_seal` to the published key. */
    const val VERSION = 2
    const val MAGIC = "andvari-queued-save-v1"
    /** How many entries one account (an id at a server) may have waiting: another account's entries never count. */
    const val MAX_ENTRIES = 50

    /**
     * How many entries a store lists at most, whoever they are for: the bound against a writer that fills the directory
     * (iOS, where the Safari extension writes too). Room for the [MAX_ENTRIES] of ten accounts.
     */
    const val MAX_STORED = 500
    const val MAX_ENTRY_BYTES = 8 * 1024
    const val MAX_FIELD_CHARS = 1024
    const val MAX_SITE_CHARS = 2048

    /** A capture nobody confirmed within this long is dropped: a stale password should not be offered as current. */
    const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val ID = Regex("[A-Za-z0-9-]{1,64}")

    fun validId(id: String): Boolean = ID.matches(id)

    fun publication(origin: String, account: Account): ByteArray =
        json.encodeToString(SaveKeyPublication.serializer(), SaveKeyPublication(origin = OriginCanon.canonicalOrigin(origin), userId = account.userId, identityPub = Bytes.toB64(account.identityPub)))
            .encodeToByteArray()

    fun decodePublication(bytes: ByteArray?): SaveKeyPublication? =
        bytes?.let { runCatching { json.decodeFromString(SaveKeyPublication.serializer(), it.decodeToString()) }.getOrNull() }?.takeIf { it.v == VERSION }

    /** How many ids one capture tries before it gives up: a taken id is retried under a new one. */
    const val ID_ATTEMPTS = 3

    /** A new entry id: 128 bits from the crypto provider's random source (libsodium's, the system CSPRNG). */
    fun newId(crypto: CryptoProvider): String = "s-" + crypto.randomBytes(16).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    /**
     * Seal a captured login to the published account and queue it as an entry of its own. Every capture gets a new id
     * from [mintId] (tests pass their own); nothing a caller holds, such as the system's save-request session, names
     * an entry, so one capture never replaces another. The store never replaces an entry either: a taken id is tried
     * again under a new one, at most [ID_ATTEMPTS] times.
     */
    fun enqueue(
        store: SaveQueueStore,
        crypto: CryptoProvider,
        site: String,
        username: String,
        password: String,
        nowMs: Long,
        source: String,
        mintId: () -> String = { newId(crypto) },
    ): SaveQueued = when (enqueueOrWhy(store, crypto, site, username, password, nowMs, source, mintId)) {
        null -> SaveQueued.QUEUED
        SaveNotQueued.NO_PUBLISHED_KEY -> SaveQueued.NO_ACCOUNT
        SaveNotQueued.NOT_TAKEN, SaveNotQueued.QUEUE_FULL, SaveNotQueued.FAULT, SaveNotQueued.APP_ID_NOT_A_SITE -> SaveQueued.REFUSED
    }

    /**
     * As [enqueue], the same work on every road, answering why nothing was queued: null once the login is queued, else
     * the reason ([SaveNotQueued]). Nothing is written on a refusal. Throws where [enqueue] throws (a store that throws).
     */
    fun enqueueOrWhy(
        store: SaveQueueStore,
        crypto: CryptoProvider,
        site: String,
        username: String,
        password: String,
        nowMs: Long,
        source: String,
        mintId: () -> String = { newId(crypto) },
    ): SaveNotQueued? = sealAndAdd(store, crypto, site, username, password, nowMs, source, mintId, null, null)

    /**
     * As [enqueue], for a login typed in an app: sealed with what the phone's own autofill service read of that app
     * when the person saved, [appVerdict] (the fill gate's verdict, by name) and [appLabel] (the app's label; left out
     * when it is longer than [MAX_FIELD_CHARS]).
     */
    fun enqueueFromApp(
        store: SaveQueueStore,
        crypto: CryptoProvider,
        site: String,
        username: String,
        password: String,
        nowMs: Long,
        source: String,
        appVerdict: String,
        appLabel: String?,
    ): SaveQueued = when (sealAndAdd(store, crypto, site, username, password, nowMs, source, { newId(crypto) }, appVerdict, appLabel?.takeIf { it.length <= MAX_FIELD_CHARS })) {
        null -> SaveQueued.QUEUED
        SaveNotQueued.NO_PUBLISHED_KEY -> SaveQueued.NO_ACCOUNT
        SaveNotQueued.NOT_TAKEN, SaveNotQueued.QUEUE_FULL, SaveNotQueued.FAULT, SaveNotQueued.APP_ID_NOT_A_SITE -> SaveQueued.REFUSED
    }

    private fun sealAndAdd(
        store: SaveQueueStore,
        crypto: CryptoProvider,
        site: String,
        username: String,
        password: String,
        nowMs: Long,
        source: String,
        mintId: () -> String,
        appVerdict: String?,
        appLabel: String?,
    ): SaveNotQueued? {
        val key = decodePublication(store.publication()) ?: return SaveNotQueued.NO_PUBLISHED_KEY
        if (password.isEmpty() || password.length > MAX_FIELD_CHARS || username.length > MAX_FIELD_CHARS || site.isBlank() || site.length > MAX_SITE_CHARS) {
            return SaveNotQueued.NOT_TAKEN
        }
        // The limit counts the published account's own entries: another account's never refuse a login caught for it.
        val own = store.entries().values.count { b -> QueueEntries.decode(b)?.let { it.userId == key.userId && it.origin == key.origin } == true }
        if (own >= MAX_ENTRIES) return SaveNotQueued.QUEUE_FULL
        val bytes = runCatching {
            val plain = json.encodeToString(CapturedLogin.serializer(), CapturedLogin(origin = key.origin, userId = key.userId, site = site, username = username, password = password, capturedAtMs = nowMs, source = source, appVerdict = appVerdict, appLabel = appLabel))
            val sealed = crypto.sealTo(Bytes.fromB64(key.identityPub), plain.encodeToByteArray())
            json.encodeToString(QueuedSave.serializer(), QueuedSave(origin = key.origin, userId = key.userId, sealed = Bytes.toB64(sealed), caughtAtMs = nowMs)).encodeToByteArray()
        }.getOrNull() ?: return SaveNotQueued.FAULT
        if (bytes.size > MAX_ENTRY_BYTES) return SaveNotQueued.NOT_TAKEN
        repeat(ID_ATTEMPTS) {
            val id = mintId()
            if (!validId(id)) return SaveNotQueued.FAULT
            if (store.add(id, bytes)) return null
        }
        return SaveNotQueued.FAULT
    }

    /**
     * At a read of the queue by the account [userId] at [origin]: the [entries] of [store] filed for another account
     * (another id, or this id at another server) go by age, unopened. One whose outside time is [MAX_AGE_MS] or more
     * before [nowMs] is removed; an outside time later than [nowMs] counts as [nowMs], so a clock set back removes
     * nothing early. One with no outside time (written before entries carried one, or whose time is no number) is filed
     * again under a new id with [nowMs] as its time and its seal as it was, and goes [MAX_AGE_MS] after this read; where
     * that write fails it stays as it is and the next read tries again. Where an entry of the same account with the
     * same seal already has a time (a filing whose removal failed), the one without a time is only removed, so copies
     * never grow. An outside time below zero counts as long past. The account's own entries are not touched here:
     * the time inside their seal judges them when they are opened, whatever their outside says. An entry whose outside
     * names no account is left to the caller. Never throws.
     */
    fun ageOthers(store: SaveQueueStore, crypto: CryptoProvider, entries: Map<String, ByteArray>, origin: String, userId: String, nowMs: Long) {
        val here = runCatching { OriginCanon.canonicalOrigin(origin) }.getOrNull() ?: return
        val decoded = entries.mapNotNull { (id, bytes) -> QueueEntries.decode(bytes)?.let { id to it } }
        val timed = HashSet<Triple<String, String, String>>()
        for ((_, e) in decoded) if (e.caughtAtMs != null) timed += Triple(e.origin, e.userId, e.sealed)
        for ((id, e) in decoded) {
            if (e.userId == userId && e.origin == here) continue
            val at = e.caughtAtMs
            if (at == null) {
                val seal = Triple(e.origin, e.userId, e.sealed)
                if (seal in timed) {
                    runCatching { store.remove(id) }
                    continue
                }
                val stamped = QueueEntries.encode(QueueEntry(origin = e.origin, userId = e.userId, sealed = e.sealed, carriedFrom = e.carriedFrom, caughtAtMs = nowMs))
                if (stamped.size <= MAX_ENTRY_BYTES && QueueEntries.addNew(store, crypto, stamped)) {
                    timed += seal
                    runCatching { store.remove(id) }
                }
            } else if (at < 0 || (nowMs > at && nowMs - at >= MAX_AGE_MS)) {
                // Both sides are at least zero here, so the difference cannot overflow.
                runCatching { store.remove(id) }
            }
        }
    }

    /**
     * Open one entry as [account] at [origin]; null for anything that is not a save sealed to this account here: an
     * oversized or malformed entry, another account's, a seal that does not open, an inside that names another
     * account than its outside, or a capture older than [MAX_AGE_MS].
     */
    fun open(account: Account, origin: String, bytes: ByteArray, nowMs: Long): CapturedLogin? = runCatching {
        if (bytes.size > MAX_ENTRY_BYTES) return null
        val entry = json.decodeFromString(QueuedSave.serializer(), bytes.decodeToString())
        val here = OriginCanon.canonicalOrigin(origin)
        if (entry.v != VERSION || entry.userId != account.userId || entry.origin != here) return null
        val plain = account.openQueuedSave(Bytes.fromB64(entry.sealed))
        val login = try {
            json.decodeFromString(CapturedLogin.serializer(), plain.decodeToString())
        } finally {
            plain.fill(0)
        }
        login.takeIf {
            it.magic == MAGIC && it.userId == account.userId && it.origin == here && it.password.isNotEmpty() &&
                nowMs - it.capturedAtMs < MAX_AGE_MS &&
                it.password.length <= MAX_FIELD_CHARS && it.username.length <= MAX_FIELD_CHARS && it.site.isNotBlank() && it.site.length <= MAX_SITE_CHARS
        }
    }.getOrNull()
}
