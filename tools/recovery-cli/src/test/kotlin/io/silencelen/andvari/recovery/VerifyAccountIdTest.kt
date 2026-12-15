package io.silencelen.andvari.recovery

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.Fingerprint
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.SignedFrame
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The fleet verify shows a row's account ID (F3, spec 01 §5.6) only from a stored genesis that verifies as signed by that
 * account's identity (the anchor's own check, spec 04 §4 step 2), never from a genesis that merely parses, and never the
 * old form `hex(SHA-256(identityPub))`. Without such a genesis the row still passes and shows no account ID.
 */
class VerifyAccountIdTest {
    private val crypto = createCryptoProvider()
    private val orgSeed = crypto.randomBytes(32)
    private val org = Sheet.of(crypto, orgSeed.copyOf())
    private val member = Member(crypto, org, "ann@family.example")
    private val other = Member(crypto, org, "bo@family.example")

    /** The verify's answer for [member]'s row with [genesis] in the dump's genesis column. */
    private fun detailWith(genesis: String?): String {
        val d = member.download
        val r = EscrowVerify.verify(
            crypto, orgSeed.copyOf(),
            listOf(EscrowDumpRow(member.userId, member.sealed, null, null, d.encryptedIdentitySeed, d.identityPub, genesis)),
        ).single()
        assertTrue(r.pass, "the copy itself passes whatever the genesis column holds: ${r.detail}")
        return r.detail
    }

    private val oldForm get() = Escrow.fingerprint(crypto, member.identityPub)

    private fun assertNoAccountId(detail: String, case: String) {
        assertFalse(", identity " in detail, "$case: no account ID is shown: $detail")
        assertFalse(Fingerprint.shortForm(oldForm) in detail, "$case: never the old form: $detail")
    }

    /** The member's own genesis statement's kemKey, read from its text. */
    private fun memberKemKey(): String {
        val frame = Bytes.fromB64(member.genesis)
        val statement = frame.copyOfRange(SignedFrame.STATEMENT_OFFSET, frame.size).decodeToString()
        return assertNotNull(Regex("\"kemKey\":\"([0-9a-f]{64})\"").find(statement)).groupValues[1]
    }

    @Test fun theAccountsOwnSignedGenesis_showsItsF3() {
        val detail = detailWith(member.genesis)
        assertTrue(detail.endsWith(", identity ${Fingerprint.shortForm(member.identityFp)}"), detail)
        assertFalse(Fingerprint.shortForm(oldForm) in detail, "never the old form: $detail")
    }

    @Test fun noGenesis_showsNoAccountId() {
        assertNoAccountId(detailWith(null), "no genesis")
    }

    @Test fun anotherAccountsGenesis_showsNoAccountId() {
        val detail = detailWith(other.genesis)
        assertNoAccountId(detail, "another account's genesis")
        assertFalse(Fingerprint.shortForm(other.identityFp) in detail, "not the other account's F3 either: $detail")
    }

    @Test fun aGenesisWithABrokenSignature_showsNoAccountId() {
        val frame = Bytes.fromB64(member.genesis)
        frame[SignedFrame.HEADER_BYTES + SignedFrame.SIGNER_BYTES] = (frame[SignedFrame.HEADER_BYTES + SignedFrame.SIGNER_BYTES].toInt() xor 1).toByte()
        assertNoAccountId(detailWith(Bytes.toB64(frame)), "a broken signature")
    }

    @Test fun aGenesisThatParsesAndNamesTheAccount_butIsSignedByAnotherKey_showsNoAccountId() {
        // Everything a bare parse would read is the account's own (the statement byte for byte, its userId, identityKey
        // and kemKey): only the signer is not. The product's signer refuses such a key, so the frame is laid out here.
        val own = Bytes.fromB64(member.genesis)
        val statement = own.copyOfRange(SignedFrame.STATEMENT_OFFSET, own.size)
        assertTrue("\"kemKey\":\"${memberKemKey()}\"" in statement.decodeToString(), "the account's own kemKey is named")
        val stranger = crypto.signKeypairFromSeed(crypto.randomBytes(32))
        val header = own.copyOfRange(0, SignedFrame.HEADER_BYTES)
        val message = SignedFrame.DOMAIN.encodeToByteArray() + byteArrayOf(0) + header + stranger.publicKey + statement
        val forged = header + stranger.publicKey + crypto.signDetached(stranger.privateKey, message) + statement
        stranger.privateKey.fill(0)
        assertNoAccountId(detailWith(Bytes.toB64(forged)), "a genesis signed by another key")
    }

    @Test fun aGenesisThatIsNotBase64url_showsNoAccountId() {
        assertNoAccountId(detailWith(member.genesis + "="), "a genesis that is not canonical base64url")
    }
}
