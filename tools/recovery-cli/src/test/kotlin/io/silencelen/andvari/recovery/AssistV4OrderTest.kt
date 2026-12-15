package io.silencelen.andvari.recovery

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.MlKem768
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `assist`'s refusals for a request of the two-key form (`--request-key <rPub>.<rKem>`, the version-4 answer), in the
 * order the tool applies them (spec 04 §7 step 3.1 and 3.2): the command line as given, then `--instance`, `--request`,
 * `--request-key` (the one-key form of an earlier version, then a malformed pair, then a low-order `rPub`), then the
 * account arguments, `--email`, a copy given on the command line, and last the request code over BOTH keys; the clock
 * after all of them. Every one of these is said before any file is read and before the sheet's seed is asked for.
 *
 * Each case is the honest command line with one or two things wrong; with two, the earlier check names the refusal.
 */
class AssistV4OrderTest {
    private val r = AssistRun()

    /** A request key the server could show: [pub] and [kem] each base64url, joined by one '.'. */
    private fun keyText(pub: ByteArray, kem: ByteArray) = Bytes.toB64(pub) + "." + Bytes.toB64(kem)

    /** The low-order `rPub` (the all-zero point), with the request's genuine ML-KEM key. */
    private val lowOrderKey = keyText(ByteArray(32), r.requestKem.publicKey)

    /** A pair whose ML-KEM half has the right length but fails FIPS 203's check (every coefficient 4,095). */
    private val badKemKey = keyText(r.request.publicKey, ByteArray(MlKem768.EK_BYTES) { 0xFF.toByte() })

    /** The honest command line with [flag] and its value left out. */
    private fun without(args: List<String>, flag: String): List<String> {
        val i = args.indexOf(flag)
        return if (i < 0) args else args.subList(0, i) + args.subList(i + 2, args.size)
    }

    private fun refusedBeforeAnything(args: List<String>, verdict: String, what: String): AssistRun.Seen {
        val seen = r.run(args)
        assertEquals(1, seen.status, "$what: $seen")
        assertTrue(seen.err.startsWith("REFUSED ($verdict)"), "$what: the refusal is $verdict: $seen")
        assertEquals(emptyList(), seen.filesRead, "$what: nothing is read: $seen")
        assertEquals(0, seen.secretsAsked, "$what: the sheet's seed is not asked for: $seen")
        assertEquals(0, seen.linesAsked, "$what: nothing is asked: $seen")
        assertEquals("", seen.out.toString(), "$what: nothing is produced: $seen")
        return seen
    }

    @Test
    fun theHonestTwoKeyCommandLine_producesAVersion4Answer_control() {
        val seen = r.run(r.args())
        assertEquals(0, seen.status, seen.toString())
        assertEquals(1, seen.secretsAsked, seen.toString())
        assertTrue(seen.out.lines().last { it.isNotEmpty() }.startsWith("andvari-answer:4:${r.requestId}:${r.rPub}:"), seen.toString())
    }

    /** Step 3.1's request key: each fault of the two-key text alone, each by its own name and sentence. */
    @Test
    fun eachFaultOfTheRequestKey_isRefusedByItsName_beforeTheSheetIsAskedFor() {
        val earlier = refusedBeforeAnything(r.args("--request-key" to r.rPub), "bad_request_key", "the one-key form of an earlier version")
        assertTrue("earlier version of andvari" in earlier.err, earlier.toString())
        val low = refusedBeforeAnything(r.args("--request-key" to lowOrderKey), "low_order_request_key", "a low-order rPub")
        assertTrue("nothing may be sealed to it" in low.err, low.toString())
        for ((what, key) in listOf(
            "an ML-KEM key that fails its check" to badKemKey,
            "an ML-KEM key one byte short" to keyText(r.request.publicKey, r.requestKem.publicKey.copyOf(MlKem768.EK_BYTES - 1)),
            "an rPub of 31 bytes" to keyText(ByteArray(31) { 9 }, r.requestKem.publicKey),
            "the two halves the wrong way round" to keyText(r.requestKem.publicKey, r.request.publicKey),
            "a third part" to r.requestKey + "." + r.rPub,
            "no rKem after the dot" to r.rPub + ".",
            "nothing before the dot" to "." + Bytes.toB64(r.requestKem.publicKey),
            "an empty key" to "",
        )) {
            refusedBeforeAnything(r.args("--request-key" to key), "bad_request_key", what)
        }
        refusedBeforeAnything(without(r.args(), "--request-key"), "bad_request_key", "no --request-key")
    }

    /** Step 3.2: the typed code is the one over both request keys; a code over one key, or over another pair, is refused. */
    @Test
    fun theCodeIsOverBothKeys_anyOtherCodeIsRefused_beforeTheSheetIsAskedFor() {
        val otherKem = MlKem768.keypairFromSeed(r.crypto, r.crypto.randomBytes(64)).publicKey
        val otherPub = r.crypto.boxKeypairFromSeed(r.crypto.randomBytes(32)).publicKey
        for ((what, code) in listOf(
            "the code over rPub alone (the earlier form)" to RecoveryCopyCliSeam.oneKeyRequestCodeOf(r.crypto, r.request.publicKey),
            "the code over rPub and another ML-KEM key" to RecoveryCopyCliSeam.requestCodeOf(r.crypto, r.request.publicKey, otherKem),
            "the code over another rPub and this ML-KEM key" to RecoveryCopyCliSeam.requestCodeOf(r.crypto, otherPub, r.requestKem.publicKey),
            "an empty code" to "",
        )) {
            refusedBeforeAnything(r.args("--request-code" to code), "request_code_mismatch", what)
        }
        refusedBeforeAnything(without(r.args(), "--request-code"), "request_code_mismatch", "no --request-code")
        // The control: the code the request shows, over both keys, is the one the honest command line carries.
        assertEquals(r.code, RecoveryCopyCliSeam.requestCodeOf(r.crypto, r.request.publicKey, r.requestKem.publicKey))
    }

    /** Two faults at once: the check that comes first in the tool's order names the refusal. */
    @Test
    fun twoFaultsAtOnce_theEarlierCheckDecides() {
        val wrongCode = RecoveryCopyCliSeam.oneKeyRequestCodeOf(r.crypto, r.request.publicKey)
        for ((what, args, verdict) in listOf(
            Triple("an unknown option and a bad instance", r.args("--instance" to "x") + "--colour", "unknown_option"),
            Triple("a repeated option and a low-order key", r.args("--request-key" to lowOrderKey) + listOf("--request", r.requestId), "repeated_option"),
            Triple("a bad instance and a low-order key", r.args("--instance" to "x", "--request-key" to lowOrderKey), "bad_instance"),
            Triple("a bad request id and a low-order key", r.args("--request" to "x", "--request-key" to lowOrderKey), "bad_request_id"),
            Triple("the one-key form and a wrong code", r.args("--request-key" to r.rPub, "--request-code" to wrongCode), "bad_request_key"),
            Triple("a failing ML-KEM key and a low-order rPub", r.args("--request-key" to keyText(ByteArray(32), ByteArray(MlKem768.EK_BYTES) { 0xFF.toByte() })), "bad_request_key"),
            Triple("a failing ML-KEM key and a wrong code", r.args("--request-key" to badKemKey, "--request-code" to wrongCode), "bad_request_key"),
            Triple("a low-order key and a bad account id", r.args("--request-key" to lowOrderKey, "--user" to "x"), "low_order_request_key"),
            Triple("a low-order key and no address", without(r.args("--request-key" to lowOrderKey), "--email"), "low_order_request_key"),
            Triple("a low-order key and a bad copy", r.args("--request-key" to lowOrderKey, "--copy" to " x"), "low_order_request_key"),
            Triple("a low-order key and a wrong code", r.args("--request-key" to lowOrderKey, "--request-code" to wrongCode), "low_order_request_key"),
            Triple("a bad account id and no address", without(r.args("--user" to "x"), "--email"), "bad_user_id"),
            Triple("no address and a wrong code", without(r.args("--request-code" to wrongCode), "--email"), "bad_email"),
            Triple("an address that is none and a wrong code", r.args("--email" to "not an address", "--request-code" to wrongCode), "bad_email"),
            Triple("a bad copy and a wrong code", r.args("--copy" to " ${r.member.sealed}", "--request-code" to wrongCode), "bad_copy"),
        )) {
            refusedBeforeAnything(args, verdict, what)
        }
    }

    /** The clock comes after every argument and before anything is read: a wrong code with a wrong clock is the code's refusal. */
    @Test
    fun theClockIsCheckedAfterTheArguments_andBeforeAnythingIsRead() {
        r.clock = 999L
        refusedBeforeAnything(r.args("--request-code" to RecoveryCopyCliSeam.oneKeyRequestCodeOf(r.crypto, r.request.publicKey)), "request_code_mismatch", "a wrong code and a wrong clock")
        refusedBeforeAnything(r.args("--request-key" to lowOrderKey), "low_order_request_key", "a low-order key and a wrong clock")
        refusedBeforeAnything(r.args(), "bad_clock", "the honest command line and a wrong clock")
    }
}
