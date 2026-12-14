package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider

/**
 * The proof side of a test server (spec 03 §2.1): it issues 32-byte nonces, each bound to one purpose and good once, and
 * checks an `X-Andvari-Proof` header over the exact body bytes, the purpose, the origin and the subject, by a stored
 * public key. A nonce named by a header is spent whether or not the signature then holds, as on the server.
 */
class FakeProofs(private val crypto: CryptoProvider, private val origin: String) {
    private val issued = HashMap<String, String>()
    private var counter = 0

    /** Every header this server was sent, in order. */
    val seen = ArrayList<String>()

    /** A new nonce for [purpose], kept until a header spends it. */
    fun issue(purpose: String): String {
        counter++
        val b64 = Bytes.toB64(ByteArray(AuthProof.NONCE_BYTES) { (counter * 37 + it).toByte() })
        issued[b64] = purpose
        return b64
    }

    /**
     * Fails unless [header] verifies STRICTLY as [subject]'s proof under [pub] ([signer]: a nonce this server issued for
     * [purpose] and not yet spent, the exact [body] bytes, this server's origin), and unless [body] carries no
     * authKey-family field.
     */
    fun assertProvedBy(header: String?, purpose: String, body: String?, subject: String, pub: String) {
        kotlin.test.assertEquals(subject, signer(header, purpose, body, listOf(subject to pub)), "the proof verifies for $purpose over the bytes sent")
        assertNoAuthKeyField(body)
    }

    /** Fails when [body] names an authKey-family field at any depth (objects and arrays), or a reauth authKey anywhere. */
    fun assertNoAuthKeyField(body: String?) {
        val text = body ?: return
        val named = ArrayList<String>()
        familyKeys(kotlinx.serialization.json.Json.parseToJsonElement(text), "", named)
        kotlin.test.assertEquals(emptyList(), named, "no authKey-family field in the body")
        kotlin.test.assertFalse(text.contains("currentAuthKey"), "no reauth authKey anywhere in the body")
    }

    /** Adds to [into] the path of every key of the family in [e], walking every object and array. */
    private fun familyKeys(e: kotlinx.serialization.json.JsonElement, at: String, into: MutableList<String>) {
        when (e) {
            is kotlinx.serialization.json.JsonObject -> e.forEach { (k, v) ->
                if (k.equals("authKey", ignoreCase = true) || k.endsWith("AuthKey")) into += "$at/$k"
                familyKeys(v, "$at/$k", into)
            }
            is kotlinx.serialization.json.JsonArray -> e.forEachIndexed { i, v -> familyKeys(v, "$at/$i", into) }
            else -> Unit
        }
    }

    /** A nonce of the same shape that this server does not keep (the answer for an address it does not know). */
    fun unkept(): String { counter++; return Bytes.toB64(ByteArray(AuthProof.NONCE_BYTES) { (counter * 41 + it + 1).toByte() }) }

    /**
     * The first of [candidates] (subject to public key, b64) whose key signed [header] for [purpose] over [body]; null
     * when the nonce was not issued for [purpose], was spent already, or no candidate's key signed it. [nonce], when given,
     * is the only nonce the header may carry (a ticket's bytes).
     */
    fun signer(header: String?, purpose: String, body: String?, candidates: List<Pair<String, String?>>, nonce: String? = null): String? {
        if (header == null) return null
        seen += header
        val parts = header.split('.')
        if (parts.size != 2) return null
        val n = Bytes.fromB64Canonical(parts[0])?.takeIf { it.size == AuthProof.NONCE_BYTES } ?: return null
        val sig = Bytes.fromB64Canonical(parts[1])?.takeIf { it.size == 64 } ?: return null
        val key = Bytes.toB64(n)
        if (nonce != null && nonce != key) return null
        if (issued.remove(key) != purpose) return null
        val bytes = body?.encodeToByteArray() ?: ByteArray(0)
        for ((subject, pub) in candidates) {
            val p = pub?.let { Bytes.fromB64Canonical(it) }?.takeIf { it.size == 32 } ?: continue
            val m = AuthProof.message(crypto, purpose, origin, subject, n, bytes)
            if (runCatching { crypto.signVerifyDetached(p, sig, m) }.getOrDefault(false)) return subject
        }
        return null
    }
}
