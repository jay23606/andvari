package io.silencelen.andvari.recovery

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.recovery.EscrowAnchorCliTestSeam as Seam
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `recovery-cli assist` as the operator runs it, anchored on the account ID the person reads from their kit, which is the
 * short form of F3 (spec 04 §4 step 2, §7 step 3; spec 01 §5.6). The tool computes the account's F3 from the `kemKey` of
 * the account's version-3 genesis, which the escrow download carries ([Seam.DOWNLOAD_GENESIS_FIELD]):
 *
 * 1. The kit's ID as typed (plain, grouped with spaces, grouped with dashes) and every longer F3 prefix up to 64 hex
 *    produce the answer; the account shown before `RECOVER` is named by that same ID, never by the old form.
 * 2. The old form, a prefix of `hex(SHA-256(identityPub))` at 32 or 64 hex, typed plain or grouped, is
 *    `REFUSED (identity_fp_mismatch)`, and nothing is produced.
 * 3. A download whose genesis gives no F3 is refused for the kit's ID AND for the old form, and nothing is produced: a
 *    version-2 genesis, one signed by another key, another account's genesis, a filled `pqSig`; and a version-2 genesis
 *    beside fields that hand the tool the account's real ML-KEM key or its hash (the tool never takes an ML-KEM key from
 *    the download). A download with no genesis at all is refused as well.
 *
 * The seeds and F3 values are f3.json's (Bouncy Castle and Python, not this engine). Test bed: [AssistRun], used as it
 * is. Change an assertion only with a written security review.
 */
class AssistF3AnchorTest {
    private val r = AssistRun()
    private val crypto = r.crypto
    private val vault = "33333333-3333-4333-8333-333333333333"
    private val created = 1_794_744_000_000L
    private val mismatch = "identity_fp_mismatch"

    private class SeedRow(val name: String, val seed: ByteArray, val f3: String, val shortForm: String)

    /** f3.json's two seed rows, found from the module's directory upwards. */
    private fun seedRows(): List<SeedRow> {
        var dir: File? = File("").absoluteFile
        var file: File? = null
        while (dir != null && file == null) {
            file = File(dir, "spec/test-vectors/f3.json").takeIf { it.isFile }
            dir = dir.parentFile
        }
        val cases = Json.parseToJsonElement(assertNotNull(file, "spec/test-vectors/f3.json").readText()).jsonObject["cases"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, cases.size, "f3.json has its two seed rows")
        fun hex(o: JsonObject, k: String) = assertNotNull(Bytes.fromHexLower(o[k]!!.jsonPrimitive.content), k)
        return cases.map { SeedRow(it["name"]!!.jsonPrimitive.content, hex(it, "identitySeed"), it["f3"]!!.jsonPrimitive.content, it["shortForm"]!!.jsonPrimitive.content) }
    }

    private val rows = seedRows()

    /** A signed-statement frame of [statement], written byte for byte (spec 01 §5.1). */
    private fun frame(signer: KeyPairBytes, statement: String, purpose: Int = 0x05): ByteArray {
        val st = statement.encodeToByteArray()
        val sig = crypto.signDetached(signer.privateKey, SignedFrame.signedMessage(purpose, signer.publicKey, st))
        return byteArrayOf(0x61, 0x76, 0x73, 0x02, purpose.toByte()) + signer.publicKey + sig + st
    }

    /** An account of an f3.json seed: its copy sealed to the run's sheet as its client seals it, and its download. */
    private inner class Acct(row: SeedRow, val email: String, val userId: String) {
        private val seed = row.seed.copyOf()
        val f3: String = row.f3
        val shortForm: String = row.shortForm
        val identityPub: ByteArray = crypto.boxKeypairFromSeed(seed.copyOf()).publicKey
        val identityB64: String = Bytes.toB64(identityPub)
        val signing: KeyPairBytes = crypto.signKeypairFromSeed(seed.copyOf())
        val ek: ByteArray = AccountKem.fromIdentitySeed(crypto, seed.copyOf()).let { it.privateKey.fill(0); it.publicKey }
        val kemKey: String = Bytes.toHexLower(crypto.sha256(ek))
        val old: String = Escrow.fingerprint(crypto, identityPub)
        private val uvk = crypto.randomBytes(32)
        val sealed: String = Bytes.toB64(
            Escrow.sealUvkV3(
                crypto, r.org.publicKey, r.sheet.kem.publicKey, r.sheet.fp, userId, email, identityPub,
                crypto.signKeypairFromSeed(seed.copyOf()), uvk.copyOf(), 1_791_590_400_000L,
            ),
        )
        private val encryptedIdentitySeed = Envelope.sealB64(crypto, uvk.copyOf(), seed.copyOf(), Ad.idkey(userId))

        fun v3(identityKey: String = identityB64, kem: String = kemKey, pqSig: String = "none"): String =
            "{\"v\":3,\"purpose\":\"account-genesis\",\"userId\":\"$userId\",\"identityKey\":\"$identityKey\",\"kemKey\":\"$kem\"," +
                "\"pqSig\":\"$pqSig\",\"instanceId\":\"${r.instanceId}\",\"personalVaultId\":\"$vault\",\"createdAt\":$created}"

        fun v2(): String =
            "{\"v\":2,\"purpose\":\"account-genesis\",\"userId\":\"$userId\",\"identityKey\":\"$identityB64\"," +
                "\"instanceId\":\"${r.instanceId}\",\"personalVaultId\":\"$vault\",\"createdAt\":$created}"

        /** Its honest version-3 genesis, signed by its own key. */
        fun genesis(statement: String = v3(), signer: KeyPairBytes = signing): String = Bytes.toB64(frame(signer, statement))

        /** The download: the four fields the server sends, [genesis] under the genesis field when given, and [extra]. */
        fun download(genesis: String?, extra: Map<String, String> = emptyMap()): ByteArray {
            val m = linkedMapOf<String, JsonElement>(
                "userId" to JsonPrimitive(userId), "sealed" to JsonPrimitive(sealed),
                "encryptedIdentitySeed" to JsonPrimitive(encryptedIdentitySeed), "identityPub" to JsonPrimitive(identityB64),
            )
            genesis?.let { m[Seam.DOWNLOAD_GENESIS_FIELD] = JsonPrimitive(it) }
            for ((k, v) in extra) m[k] = JsonPrimitive(v)
            return JsonObject(m).toString().encodeToByteArray()
        }
    }

    private val alice = Acct(rows[0], "alice@family.example", "11111111-1111-4111-8111-111111111111")
    private val bob = Acct(rows[1], "bob@family.example", "22222222-2222-4222-8222-222222222222")

    private fun run(a: Acct, anchor: String, file: ByteArray): AssistRun.Seen {
        r.fileBytes = { file }
        return r.run(r.args("--user" to a.userId, "--email" to a.email, "--identity-fp" to anchor), listOf("RECOVER ${a.userId.take(8)}"))
    }

    private fun produced(seen: AssistRun.Seen, what: String) {
        assertEquals(0, seen.status, "$what: $seen")
        assertTrue(seen.out.toString().trim().lines().last().startsWith("andvari-answer:4:${r.requestId}:${r.rPub}:"), "$what: the answer token: $seen")
    }

    private fun refused(seen: AssistRun.Seen, codes: Set<String>, what: String) {
        assertEquals(1, seen.status, "$what: $seen")
        val line = seen.err.lines().firstOrNull { it.startsWith("REFUSED (") }
        val code = line?.let { Regex("^REFUSED \\(([a-z_]+)\\)").find(it)?.groupValues?.get(1) }
        assertTrue(code in codes, "$what: refused as one of $codes, not $code: $seen")
        assertTrue("andvari-answer" !in seen.out.toString(), "$what: nothing produced: $seen")
    }

    /** The hex digits of the account the tool shows before `RECOVER` (its `identity:` line), in order. */
    private fun shownIdentity(seen: AssistRun.Seen): String =
        assertNotNull(seen.err.lines().firstOrNull { it.startsWith("identity:") }, "the tool shows the account: $seen")
            .substringAfter("identity:").filter { it in "0123456789abcdef" }

    // ------------------------------------------------------------------ 1. the kit's ID

    @Test fun theKitsAccountIdAndLongerF3PrefixesProduceTheAnswer() {
        for (a in listOf(alice, bob)) {
            assertEquals(a.f3.take(32), a.shortForm)
            assertNotEquals(a.old.take(32), a.shortForm, "the two forms differ, so the test bites")
            val file = a.download(a.genesis())
            val typedForms = listOf(
                a.shortForm, a.shortForm.chunked(4).joinToString(" "), a.shortForm.chunked(4).joinToString("-"),
                a.f3.take(33), a.f3.take(48), a.f3.take(63), a.f3,
            )
            for (typed in typedForms) {
                val seen = run(a, typed, file)
                produced(seen, "${a.email}: --identity-fp '$typed'")
                assertTrue(shownIdentity(seen).startsWith(a.shortForm), "${a.email}: the account is shown by its kit's ID: $seen")
                for (line in seen.err.lines() + seen.out.lines()) {
                    assertTrue(a.old.take(32) !in line.filter { it in "0123456789abcdef" }, "${a.email}: the old form is shown nowhere: $line")
                }
            }
        }
    }

    // ------------------------------------------------------------------ 2. the old form

    @Test fun theOldFormIsRefusedIdentityFpMismatch() {
        for (a in listOf(alice, bob)) {
            val file = a.download(a.genesis())
            for (typed in listOf(a.old.take(32), a.old.take(32).chunked(4).joinToString(" "), a.old)) {
                refused(run(a, typed, file), setOf(mismatch), "${a.email}: the old form '$typed'")
            }
        }
    }

    // ------------------------------------------------------------------ 3. no F3 from this download

    @Test fun aDownloadWhoseGenesisGivesNoF3IsRefusedForTheKitsIdAndTheOldForm() {
        val a = alice
        val noF3 = setOf(Seam.NO_F3_ANCHOR_CODE, "bad_identity_file")
        val cases = listOf(
            "a version-2 genesis" to a.download(a.genesis(a.v2())),
            "her statement signed by another key" to a.download(a.genesis(signer = bob.signing)),
            "another account's genesis" to a.download(bob.genesis()),
            "a filled pqSig" to a.download(a.genesis(a.v3(pqSig = "ed25519"))),
            "a version-2 genesis beside her real ML-KEM key and its hash" to
                a.download(a.genesis(a.v2()), mapOf("ek" to Bytes.toB64(a.ek), "kemKey" to a.kemKey, "identityKem" to Bytes.toB64(a.ek))),
            "no genesis" to a.download(null),
        )
        for ((what, file) in cases) {
            val codes = if (what == "a filled pqSig") noF3 + "needs_newer_andvari" else noF3
            refused(run(a, a.shortForm, file), codes, "$what: her kit's ID")
            refused(run(a, a.old.take(32), file), codes, "$what: the old form is no fallback")
        }
        // Control: her honest genesis.
        produced(run(a, a.shortForm, a.download(a.genesis())), "control")
    }
}
