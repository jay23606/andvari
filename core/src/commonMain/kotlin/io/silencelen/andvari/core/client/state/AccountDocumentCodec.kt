package io.silencelen.andvari.core.client.state

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.MlKem768
import io.silencelen.andvari.core.model.wire.WireGrammar
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The account-state document's JSON (spec 02 §9):
 *
 * ```
 * {"v":2,"userId":…,"seq":…,
 *  "contacts":{<userId>:{"userId","identityPub","label","method":"link","verifiedAt","compared","madeOn","kemKey","pqSig"}},
 *  ("kemKey" and "pqSig" absent on a record pinned before keys were bound)
 *  "contactTombstones":{<userId>:<removedAt>},
 *  "vaults":{<vaultId>:{"genesisHash","seq","hash","parted"}},   ("parted" absent until a device saw the histories part)
 *  "accepted":{<vaultId>:{"owner","addSeq","at","decision"}},
 *  "recovery":{"posture","fp","at"},   (absent until chosen)
 *  …every other key, preserved as it came}
 * ```
 *
 * Decoding is strict per record and lenient per document: a record that fails its grammar (a `method`
 * other than `link`, a key that is not 32 bytes, a `decision` other than accept or decline, …) is
 * dropped and counted, never trusted. A vault record's `parted` mark that is not an int of zero or more reads as
 * parted at 0 and keeps the record: a dropped record would open what the mark closes. A document of another version or another account is refused as a
 * whole. Unknown top-level keys are kept verbatim so a newer build's records survive (design §5.4).
 */
object AccountDocumentCodec {
    const val VERSION = 2L
    private val KNOWN = setOf("v", "userId", "seq", "contacts", "contactTombstones", "vaults", "accepted", "recovery")
    private val CONTACT_FIELDS = setOf("userId", "identityPub", "label", "method", "verifiedAt", "compared", "madeOn", "kemKey", "pqSig")
    private val VAULT_FIELDS = setOf("genesisHash", "seq", "hash", "parted")
    private val ACCEPTED_FIELDS = setOf("owner", "addSeq", "at", "decision")
    private val RECOVERY_FIELDS = setOf("posture", "fp", "at")

    /** A contact's `kemKey`: exactly the canonical unpadded base64url of 1,184 bytes that pass FIPS 203's input check. */
    fun kemKeyInGrammar(text: String): Boolean {
        val ek = Bytes.fromB64Canonical(text) ?: return false
        return ekInGrammar(ek)
    }

    /** A contact's ML-KEM key as bytes: exactly 1,184 bytes that pass FIPS 203's input check. */
    fun ekInGrammar(ek: ByteArray): Boolean = ek.size == MlKem768.EK_BYTES && MlKem768.ekPasses(ek)

    /** A contact's `pqSig` (spec 01 §5.1): 1 to 200 printable ASCII characters, none a quote or a backslash. */
    fun pqSigInGrammar(text: String): Boolean = text.length in 1..200 && text.all { it.code in 0x20..0x7E && it != '"' && it != '\\' }

    /** A decoded document and how many records were dropped as malformed. */
    data class Decoded(val document: AccountDocument, val droppedRecords: Int)

    fun encode(userId: String, doc: AccountDocument): String = buildJsonObject {
        put("v", JsonPrimitive(VERSION))
        put("userId", JsonPrimitive(userId))
        put("seq", JsonPrimitive(doc.seq))
        put("contacts", JsonObject(inByteOrder(doc.contacts).mapValues { (_, c) ->
            buildJsonObject {
                put("userId", JsonPrimitive(c.userId)); put("identityPub", JsonPrimitive(c.identityPub)); put("label", JsonPrimitive(c.label))
                put("method", JsonPrimitive(c.method)); put("verifiedAt", JsonPrimitive(c.verifiedAt)); put("compared", JsonPrimitive(c.compared))
                put("madeOn", JsonPrimitive(c.madeOn))
                c.kemKey?.let { put("kemKey", JsonPrimitive(it)) }
                c.pqSig?.let { put("pqSig", JsonPrimitive(it)) }
                putExtra(c.extra, CONTACT_FIELDS)
            }
        }))
        put("contactTombstones", JsonObject(inByteOrder(doc.contactTombstones).mapValues { (_, t) -> JsonPrimitive(t.removedAt) }))
        put("vaults", JsonObject(inByteOrder(doc.vaults).mapValues { (_, v) ->
            buildJsonObject {
                put("genesisHash", JsonPrimitive(v.genesisHash)); put("seq", JsonPrimitive(v.seq)); put("hash", JsonPrimitive(v.hash))
                v.parted?.let { put("parted", JsonPrimitive(it)) }
                putExtra(v.extra, VAULT_FIELDS)
            }
        }))
        put("accepted", JsonObject(inByteOrder(doc.accepted).mapValues { (_, a) ->
            buildJsonObject { put("owner", JsonPrimitive(a.owner)); put("addSeq", JsonPrimitive(a.addSeq)); put("at", JsonPrimitive(a.at)); put("decision", JsonPrimitive(a.decision)); putExtra(a.extra, ACCEPTED_FIELDS) }
        }))
        doc.recovery?.let { r -> put("recovery", buildJsonObject { put("posture", JsonPrimitive(r.posture)); put("fp", JsonPrimitive(r.fp)); put("at", JsonPrimitive(r.at)); putExtra(r.extra, RECOVERY_FIELDS) }) }
        // A recovery value this build cannot read goes back as it came, in the one `recovery` key.
        if (doc.recovery == null) doc.unreadableRecovery?.let { raw -> put("recovery", io.silencelen.andvari.core.model.wire.WireJson.json.parseToJsonElement(raw)) }
        putExtra(doc.unknown, KNOWN)
    }.toString()

    /** Writes fields this build does not know back as they came, in byte order; never over a known one. */
    private fun kotlinx.serialization.json.JsonObjectBuilder.putExtra(extra: Map<String, String>, known: Set<String>) {
        for ((k, raw) in inByteOrder(extra)) {
            if (k in known) continue
            put(k, runCatching { io.silencelen.andvari.core.model.wire.WireJson.json.parseToJsonElement(raw) }.getOrDefault(JsonNull))
        }
    }

    private fun extraOf(o: JsonObject, known: Set<String>): Map<String, String> =
        o.filterKeys { it !in known }.mapValues { (_, v: JsonElement) -> v.toString() }

    /**
     * [map]'s entries in a map whose iteration order is its keys' ascending UTF-8 byte order (design §5.4,
     * "writers emit each map's keys in ascending byte order"). Sorted explicitly: `String.compareTo` is
     * UTF-16 code-unit order, which differs from byte order above U+FFFF, and `toSortedMap` is JVM-only.
     */
    internal fun <V> inByteOrder(map: Map<String, V>): Map<String, V> {
        val keyed = map.keys.map { it to it.encodeToByteArray() }.sortedWith { a, b -> compareBytes(a.second, b.second) }
        val out = LinkedHashMap<String, V>(map.size)
        for ((k, _) in keyed) out[k] = map.getValue(k)
        return out
    }

    /** Unsigned lexicographic comparison of two byte strings. */
    internal fun compareBytes(a: ByteArray, b: ByteArray): Int {
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    /** Decode [text] for [userId]; null when it is not a v2 document of this account. */
    fun decode(userId: String, text: String): Decoded? {
        val o = runCatching { io.silencelen.andvari.core.model.wire.WireJson.strict.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        if (WireGrammar.intOf(o["v"]) != VERSION) return null
        if (WireGrammar.stringOf(o["userId"]) != userId) return null
        val seq = WireGrammar.intOf(o["seq"]) ?: return null
        var dropped = 0
        fun <T> records(key: String, f: (String, JsonObject) -> T?): Map<String, T> {
            val m = o[key] as? JsonObject ?: return emptyMap()
            val out = HashMap<String, T>()
            for ((id, e) in m) {
                val r = (e as? JsonObject)?.let { f(id, it) }
                if (r == null) dropped++ else out[id] = r
            }
            return out
        }
        val contacts = records("contacts") { id, c ->
            val uid = WireGrammar.stringOf(c["userId"])?.takeIf { it == id && WireGrammar.isUuid(it) } ?: return@records null
            val key = WireGrammar.stringOf(c["identityPub"])?.takeIf(WireGrammar::isB64_32) ?: return@records null
            val label = WireGrammar.stringOf(c["label"])?.takeIf(WireGrammar::isName) ?: return@records null
            if (WireGrammar.stringOf(c["method"]) != ContactRecord.METHOD_LINK) return@records null
            val verifiedAt = WireGrammar.intOf(c["verifiedAt"]) ?: return@records null
            val compared = (c["compared"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull() ?: return@records null
            val madeOn = WireGrammar.stringOf(c["madeOn"])?.takeIf(WireGrammar::isUuid) ?: return@records null
            // The ML-KEM key: absent, or the canonical unpadded base64url of 1,184 bytes that pass FIPS 203's input
            // check. The signature place: absent, or its grammar ("none", or a filled place kept as found). Anything
            // else drops the record: a malformed key is never kept beside a record that would be used.
            val kemKey = when (val k = c["kemKey"]) {
                null -> null
                else -> WireGrammar.stringOf(k)?.takeIf(::kemKeyInGrammar) ?: return@records null
            }
            val pqSig = when (val p = c["pqSig"]) {
                null -> null
                else -> WireGrammar.stringOf(p)?.takeIf(::pqSigInGrammar) ?: return@records null
            }
            ContactRecord(uid, key, label, ContactRecord.METHOD_LINK, verifiedAt, compared, madeOn, extraOf(c, CONTACT_FIELDS), kemKey, pqSig)
        }
        val tombs = HashMap<String, ContactTombstone>()
        (o["contactTombstones"] as? JsonObject)?.forEach { (id, e) ->
            val at = WireGrammar.intOf(e)
            if (at == null || !WireGrammar.isUuid(id)) dropped++ else tombs[id] = ContactTombstone(id, at)
        }
        val vaults = records("vaults") { id, v ->
            if (!WireGrammar.isUuid(id)) return@records null
            val g = WireGrammar.stringOf(v["genesisHash"])?.takeIf(WireGrammar::isHex64) ?: return@records null
            val s = WireGrammar.intOf(v["seq"]) ?: return@records null
            val h = WireGrammar.stringOf(v["hash"])?.takeIf(WireGrammar::isHex64) ?: return@records null
            // An absent mark stays absent; any other value that is not an int of zero or more is parted at 0.
            val parted = if (v.containsKey("parted")) WireGrammar.intOf(v["parted"]) ?: 0L else null
            VaultRecord(id, g, s, h, extraOf(v, VAULT_FIELDS), parted)
        }
        val accepted = records("accepted") { id, a ->
            if (!WireGrammar.isUuid(id)) return@records null
            val owner = WireGrammar.stringOf(a["owner"])?.takeIf(WireGrammar::isUuid) ?: return@records null
            val addSeq = WireGrammar.intOf(a["addSeq"]) ?: return@records null
            val at = WireGrammar.intOf(a["at"]) ?: return@records null
            val d = WireGrammar.stringOf(a["decision"])?.takeIf { it == AcceptedRecord.ACCEPT || it == AcceptedRecord.DECLINE } ?: return@records null
            AcceptedRecord(id, owner, addSeq, at, d, extraOf(a, ACCEPTED_FIELDS))
        }
        val recoveryValue = o["recovery"]?.takeIf { it != JsonNull }
        val recovery = (recoveryValue as? JsonObject)?.let { r ->
            val p = WireGrammar.stringOf(r["posture"])?.takeIf { it == "private" || it == "operator" }
            val fp = WireGrammar.stringOf(r["fp"])?.takeIf(WireGrammar::isHex64n)
            val at = WireGrammar.intOf(r["at"])
            if (p == null || fp == null || at == null) null else RecoveryRecord(p, fp, at, extraOf(r, RECOVERY_FIELDS))
        }
        // A value this build cannot read is kept as it came, never acted on; an object of that kind still counts in
        // `dropped` as before (a record this build cannot use).
        val unreadableRecovery = if (recoveryValue != null && recovery == null) {
            if (recoveryValue is JsonObject) dropped++
            recoveryValue.toString()
        } else null
        val unknown = extraOf(o, KNOWN)
        return Decoded(AccountDocument(seq, contacts, tombs, vaults, accepted, recovery, unknown, unreadableRecovery), dropped)
    }
}
