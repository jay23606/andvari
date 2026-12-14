package io.silencelen.andvari.server

import com.goterl.lazysodium.SodiumJava
import io.silencelen.andvari.core.crypto.SignPublicKey
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

/**
 * The server's one Ed25519 check for sign-in proofs (spec 03 §2.1): libsodium `crypto_sign_verify_detached` through
 * lazysodium, which refuses a non-canonical S, a small-order R and a small-order public key. No other Ed25519 verify
 * is used for a proof. Total: a key or a signature of any other length is false, never an exception.
 */
object ProofVerify {
    private val native = SodiumJava()

    /** Every verify this object has run in this process (refused proofs included); read by tests, like [ServerCrypto.argon2Calls]. */
    val calls = AtomicLong()

    fun verify(pub: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        calls.incrementAndGet()
        if (pub.size != 32 || signature.size != 64) return false
        return runCatching { native.crypto_sign_verify_detached(signature, message, message.size.toLong(), pub) == 0 }.getOrDefault(false)
    }

    /** `crypto_sign_ed25519_pk_to_curve25519`, or null when the key has no curve image. */
    internal fun edToCurve(pub: ByteArray): ByteArray? {
        if (pub.size != 32) return null
        val out = ByteArray(32)
        return if (runCatching { native.crypto_sign_ed25519_pk_to_curve25519(out, pub) == 0 }.getOrDefault(false)) out else null
    }

    /** A fixed valid public key, verified against when the account has no signing key, so every check costs one verify. */
    internal val DUMMY_PUB: ByteArray by lazy {
        val pk = ByteArray(32)
        val sk = ByteArray(64)
        val seed = MessageDigest.getInstance("SHA-256").digest("andvari/v2|auth-proof dummy key".toByteArray(Charsets.US_ASCII))
        check(native.crypto_sign_seed_keypair(pk, sk, seed) == 0) { "crypto_sign_seed_keypair failed" }
        sk.fill(0)
        pk
    }
}

/** Unpadded base64url, read strictly: the text must decode to exactly [size] bytes and encode back to itself. */
internal object B64Url {
    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()

    fun encode(b: ByteArray): String = enc.encodeToString(b)

    fun decodeExact(text: String, size: Int): ByteArray? = decodeStrict(text)?.takeIf { it.size == size }

    /** [text] decoded when it is canonical unpadded base64url of any length, else null. */
    fun decodeStrict(text: String): ByteArray? {
        if (text.isEmpty() || text.any { !(it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_') }) return null
        val b = runCatching { dec.decode(text) }.getOrNull() ?: return null
        return b.takeIf { enc.encodeToString(it) == text }
    }
}

/** The form of a stored `users.verifier` or `member_recovery.recoveryVerifier` (spec 01 §3). */
enum class VerifierForm {
    SIGNING, LEGACY, NEVER;

    companion object {
        const val PREFIX = "ed25519:v1:"
        private const val LEGACY_HEX_PREFIX = "246172676F6E32696424"

        /** What an old-form kit row holds once its account moved to the signing form: a [NEVER] value. */
        const val RETIRED = "retired"

        fun of(stored: String): VerifierForm = when {
            signingKey(stored) != null -> SIGNING
            stored.length >= LEGACY_HEX_PREFIX.length && stored.length % 2 == 0 &&
                stored.substring(0, LEGACY_HEX_PREFIX.length).uppercase() == LEGACY_HEX_PREFIX &&
                stored.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } -> LEGACY
            else -> NEVER
        }

        /**
         * The 32-byte public key of a signing-form string, or null for any other string. The key must be a point of
         * the main subgroup that is not of small order (libsodium's `crypto_sign_ed25519_pk_to_curve25519` refuses
         * any other), so a stored neutral point is never a signing key.
         */
        fun signingKey(stored: String): ByteArray? {
            if (!stored.startsWith(PREFIX) || stored.length != PREFIX.length + 43) return null
            return StoredKeys.signPub(stored.substring(PREFIX.length))
        }
    }
}

/**
 * A public key sent to be stored as a sign-in or kit key (spec 01 §3): canonical unpadded base64url of exactly 32 bytes
 * that passes the shared key check ([SignPublicKey]), or null. The same check reads a stored signing-form string.
 */
object StoredKeys {
    private val crypto = io.silencelen.andvari.core.crypto.createCryptoProvider()

    fun signPub(b64: String): ByteArray? {
        val k = B64Url.decodeExact(b64, SignPublicKey.BYTES) ?: return null
        return k.takeIf { SignPublicKey.accepts(crypto, it) && ProofVerify.edToCurve(it) != null }
    }

    /** The stored signing form of [b64], or null when the key fails the check. */
    fun signingForm(b64: String): String? = signPub(b64)?.let { VerifierForm.PREFIX + b64 }
}

/**
 * The in-memory store of sign-in nonces (spec 03 §2.1): 32 random bytes each, single use (taken at the first check
 * whatever its outcome), valid while `now < expiresAt` with `expiresAt = issuedAt + 120 000` ms, bound to one account,
 * one exact purpose and, for a challenge issued on a session, that session's device. At most [PER_PAIR] live nonces per
 * (account, purpose), and at most [PER_DEVICE] per (account, device) for challenges issued on a session: a new issue
 * drops the oldest of the pair or the device. Every issue first sweeps the expired entries of the WHOLE store (they are
 * kept in issue order), so a purpose that is never issued again leaves nothing behind. Nothing is written to the
 * database; a restart drops them all.
 */
class ProofNonces(private val clock: () -> Long) {
    class Entry(val nonce: ByteArray, val userId: String, val purpose: String, val deviceId: String?, val expiresAt: Long)
    class Issued(val nonce: ByteArray, val expiresAt: Long)

    private val rng = SecureRandom()
    private val byNonce = HashMap<String, Entry>()
    private val byPair = HashMap<Pair<String, String>, ArrayDeque<String>>()
    private val byDevice = HashMap<Pair<String, String>, ArrayDeque<String>>()
    private val inIssueOrder = ArrayDeque<String>()

    private fun fresh(): ByteArray = ByteArray(32).also { rng.nextBytes(it) }

    /** Removes [key]'s entry from every index; the entry, or null when it was already gone. */
    private fun drop(key: String): Entry? {
        val e = byNonce.remove(key) ?: return null
        val pair = e.userId to e.purpose
        byPair[pair]?.let { q -> q.remove(key); if (q.isEmpty()) byPair.remove(pair) }
        e.deviceId?.let { d ->
            val dev = e.userId to d
            byDevice[dev]?.let { q -> q.remove(key); if (q.isEmpty()) byDevice.remove(dev) }
        }
        return e
    }

    /** Drops every expired entry, oldest first, and forgets keys already taken or dropped. */
    private fun sweep(now: Long) {
        while (inIssueOrder.isNotEmpty()) {
            val head = byNonce[inIssueOrder.first()]
            if (head != null && head.expiresAt > now) break
            drop(inIssueOrder.removeFirst())
        }
    }

    /** A nonce bound to ([userId], [purpose], [deviceId]) and kept. */
    @Synchronized
    fun issue(userId: String, purpose: String, deviceId: String? = null): Issued {
        val now = clock()
        sweep(now)
        val pair = userId to purpose
        byPair[pair]?.let { q -> while (q.size >= PER_PAIR) drop(q.first()) }
        if (deviceId != null) byDevice[userId to deviceId]?.let { q -> while (q.size >= PER_DEVICE) drop(q.first()) }
        val nonce = fresh()
        val key = B64Url.encode(nonce)
        val e = Entry(nonce, userId, purpose, deviceId, now + LIFE_MS)
        byNonce[key] = e
        byPair.getOrPut(pair) { ArrayDeque() }.addLast(key)
        if (deviceId != null) byDevice.getOrPut(userId to deviceId) { ArrayDeque() }.addLast(key)
        inIssueOrder.addLast(key)
        return Issued(nonce, e.expiresAt)
    }

    /** A nonce of the same shape that is never kept (an unknown address, or a purpose the account cannot use). */
    fun unstored(): Issued = Issued(fresh(), clock() + LIFE_MS)

    /** Takes [nonce] out of the store: the entry when it was kept (expired or not), else null. */
    @Synchronized
    fun take(nonce: ByteArray): Entry? = drop(B64Url.encode(nonce))

    @Synchronized
    fun size(): Int = byNonce.size

    companion object {
        const val LIFE_MS = 120_000L
        const val PER_PAIR = 8

        /** The most live challenges one session's device holds at once, whatever ids their purposes name. */
        const val PER_DEVICE = 16
    }
}

/**
 * The legacy upgrade's tickets (spec 03 §2.2): 32 random bytes, single use (taken by any attempt), valid while
 * `now < expiresAt` with a life of five minutes, bound to the account and the verifier phase 1 passed. In memory only.
 */
class UpgradeTickets(private val clock: () -> Long) {
    class Entry(val userId: String, val verifier: String, val expiresAt: Long)

    private val rng = SecureRandom()
    private val byTicket = HashMap<String, Entry>()

    @Synchronized
    fun mint(userId: String, verifier: String): ByteArray {
        val now = clock()
        byTicket.entries.removeIf { it.value.expiresAt <= now }
        val t = ByteArray(32).also { rng.nextBytes(it) }
        byTicket[B64Url.encode(t)] = Entry(userId, verifier, now + LIFE_MS)
        return t
    }

    /** Takes [ticket] out: its entry while unexpired, else null (an expired one is removed all the same). */
    @Synchronized
    fun take(ticket: ByteArray): Entry? {
        val e = byTicket.remove(B64Url.encode(ticket)) ?: return null
        return e.takeIf { clock() < it.expiresAt }
    }

    companion object {
        const val LIFE_MS = 5 * 60_000L
    }
}

/**
 * The sign-in proof of spec 03 §2.1: the `X-Andvari-Proof` header, the message M, and the check in one shape.
 */
object SignInProof {
    const val HEADER = "X-Andvari-Proof"
    private const val LABEL = "andvari/v2|auth-proof"

    /** `<b64url(nonce), 43>.<b64url(signature), 86>`, read strictly; null for anything else. */
    fun parseHeader(h: String?): Pair<ByteArray, ByteArray>? {
        if (h == null || h.length != 43 + 1 + 86 || h[43] != '.') return null
        val nonce = B64Url.decodeExact(h.substring(0, 43), 32) ?: return null
        val sig = B64Url.decodeExact(h.substring(44), 64) ?: return null
        return nonce to sig
    }

    fun message(purpose: String, origin: String, subject: String, nonce: ByteArray, bodyHash: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in listOf(LABEL, purpose, origin, subject)) {
            out.write(part.toByteArray(Charsets.US_ASCII))
            out.write(0)
        }
        out.write(nonce)
        out.write(bodyHash)
        return out.toByteArray()
    }

    fun bodyHash(body: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(body)

    /**
     * The check, in one shape: the header is parsed (a missing or malformed one goes on with a dummy), the nonce is
     * taken out of the store, the key is [pub] or the dummy, and exactly one verify runs over M built from the server's
     * own [origin], the route's [purpose], the [subject] and the raw [body]. True only when the nonce was kept, is
     * unexpired, names [userId], [purpose] and [deviceId], [pub] is the account's key, and the signature verifies.
     * [takeNonce] lets a route whose nonce is a ticket of its own (spec 03 §2.2, §12) say whether that ticket held.
     */
    fun check(
        nonces: ProofNonces, now: Long, header: String?, purpose: String, origin: String, subject: String,
        userId: String?, pub: ByteArray?, deviceId: String?, body: ByteArray,
        takeNonce: ((ByteArray) -> Boolean)? = null,
    ): Boolean {
        val parsed = parseHeader(header)
        val nonce = parsed?.first ?: ByteArray(32)
        val sig = parsed?.second ?: ByteArray(64)
        val bound = if (parsed == null) {
            false
        } else if (takeNonce != null) {
            takeNonce(nonce)
        } else {
            binds(nonces.take(nonce), now, userId, purpose, deviceId)
        }
        val key = pub ?: ProofVerify.DUMMY_PUB
        val verified = ProofVerify.verify(key, message(purpose, origin, subject, nonce, bodyHash(body)), sig)
        return parsed != null && bound && pub != null && verified
    }

    /**
     * Whether a nonce entry taken out of the store binds a proof: it was held ([e] not null), is unexpired, and names
     * [userId], [purpose] and [deviceId]. The one rule [check] applies, for a route that takes the nonce itself.
     */
    fun binds(e: ProofNonces.Entry?, now: Long, userId: String?, purpose: String, deviceId: String?): Boolean =
        e != null && now < e.expiresAt && userId != null && e.userId == userId && e.purpose == purpose && e.deviceId == deviceId
}

/**
 * The server's check of a 0x0C `auth-key-upgrade` statement (spec 01 §5.1, spec 03 §2.2). The one implementation is the
 * shared code's [io.silencelen.andvari.core.trust.AuthKeyUpgrade]; the server keeps no second one.
 */
object UpgradeStatement {
    private val crypto = io.silencelen.andvari.core.crypto.createCryptoProvider()

    fun check(frame: ByteArray, storedIdentityPubB64: String, userId: String, origin: String, newAuthPubB64: String, ticketB64: String): Boolean {
        val stored = B64Url.decodeExact(storedIdentityPubB64, 32) ?: return false
        return io.silencelen.andvari.core.trust.AuthKeyUpgrade.check(crypto, frame, stored, userId, origin, newAuthPubB64, ticketB64)
    }
}
