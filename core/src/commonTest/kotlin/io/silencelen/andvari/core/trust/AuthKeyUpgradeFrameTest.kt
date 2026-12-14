package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The 0x0C upgrade statement lives outside [TrustPurpose] with a code of its own. These cases hold the three things that
 * keep that safe: the generic statement reader refuses a 0x0C frame, no [TrustPurpose] ever takes its code or literal,
 * and the upgrade statement is read by the same frame and statement checks as every other statement.
 */
class AuthKeyUpgradeFrameTest {
    private val crypto = createCryptoProvider()
    private val identity = crypto.signKeypairFromSeed(ByteArray(32) { 7 })
    private val stored = crypto.ed25519PkToCurve25519(identity.publicKey)
    private val userId = "0f1e2d3c-4b5a-4968-8776-a5b4c3d2e1f0"
    private val origin = "https://vault.example.org"
    private val newPub = crypto.signKeypairFromSeed(ByteArray(32) { 9 }).publicKey
    private val ticket = ByteArray(32) { (it * 3).toByte() }
    private val issuedAt = 1_800_000_000_000L
    private val frame = AuthKeyUpgrade.sign(crypto, identity, userId, origin, newPub, ticket, issuedAt)

    private fun checks(f: ByteArray) = AuthKeyUpgrade.check(crypto, f, stored, userId, origin, Bytes.toB64(newPub), Bytes.toB64(ticket))

    /** A frame with [statement] in place of the good one, signed by the right key under 0x0C. */
    private fun signedOver(statement: String): ByteArray = SignedFrame.signCode(crypto, identity, AuthKeyUpgrade.CODE, statement.encodeToByteArray())

    private val good = AuthKeyUpgrade.statement(userId, origin, Bytes.toB64(newPub), Bytes.toB64(ticket), issuedAt)

    @Test
    fun theGoodFrameIsAccepted() {
        assertTrue(checks(frame))
        assertTrue(checks(signedOver(good)), "the shared signer writes the same frame")
    }

    @Test
    fun theGenericReaderRefusesAnUpgradeFrame_forEveryPurpose() {
        val split = SignedFrame.split(frame)
        assertEquals(FrameVerdict.BAD_FRAME, split.verdictOrNull(), "the generic split never takes 0x0C")
        for (p in TrustPurpose.entries) {
            assertEquals(FrameVerdict.BAD_FRAME, StatementCodec.parseFrame(frame, p).verdictOrNull(), "read as ${p.literal}")
        }
        // The same frame with the veto's code in byte 4: the veto's reader refuses it (its template differs), and the
        // signature binds the code, so it is not a veto either.
        val asVeto = frame.copyOf().also { it[4] = TrustPurpose.RECOVERY_VETO.code.toByte() }
        assertFalse(RecoveryVeto.verify(crypto, asVeto, stored, userId, "AAAAAAAAAAAAAAAAAAAAAA").isOk)
        assertFalse(checks(asVeto))
    }

    @Test
    fun noTrustPurposeTakesTheUpgradeCodeOrLiteral() {
        assertTrue(TrustPurpose.entries.none { it.code == AuthKeyUpgrade.CODE }, "a TrustPurpose with code 0x0C")
        assertTrue(TrustPurpose.entries.none { it.literal == AuthKeyUpgrade.LITERAL }, "a TrustPurpose with the upgrade literal")
        assertEquals(null, TrustPurpose.fromCode(AuthKeyUpgrade.CODE))
    }

    @Test
    fun theFrameChecksAreTheGenericOnes() {
        // Each of these is refused by the generic split for the same reason, and by the upgrade check.
        val shortFrame = frame.copyOfRange(0, 3)
        val otherVersion = frame.copyOf().also { it[3] = 0x03 }
        val tooLong = SignedFrame.MAGIC + byteArrayOf(AuthKeyUpgrade.CODE.toByte()) + ByteArray(96) + ByteArray(SignedFrame.MAX_STATEMENT_BYTES + 1) { 0x20 }
        val tooShort = frame.copyOfRange(0, SignedFrame.STATEMENT_OFFSET + 1)
        assertEquals(FrameVerdict.BAD_FRAME, SignedFrame.shapeVerdict(shortFrame))
        assertEquals(FrameVerdict.UNKNOWN_FORMAT, SignedFrame.shapeVerdict(otherVersion))
        assertEquals(FrameVerdict.BAD_FRAME, SignedFrame.shapeVerdict(tooLong))
        assertEquals(FrameVerdict.BAD_FRAME, SignedFrame.shapeVerdict(tooShort))
        for (f in listOf(shortFrame, otherVersion, tooLong, tooShort)) {
            assertEquals(SignedFrame.shapeVerdict(f), SignedFrame.splitCode(f, AuthKeyUpgrade.CODE).verdictOrNull())
            assertFalse(checks(f))
        }
    }

    @Test
    fun theStatementChecksAreTheGenericOnes() {
        val cases = mapOf(
            "white space" to good.replace(",\"origin\"", ", \"origin\""),
            "keys out of order" to good.replace("\"v\":2,\"purpose\":\"auth-key-upgrade\"", "\"purpose\":\"auth-key-upgrade\",\"v\":2"),
            "a key twice" to good.replace("}", ",\"issuedAt\":$issuedAt}"),
            "an extra key" to good.replace("}", ",\"x\":\"y\"}"),
            "a nested object" to good.replace("\"origin\":\"$origin\"", "\"origin\":{\"a\":1}"),
            "an upper-case userId" to good.replace(userId, userId.uppercase()),
            "issuedAt with a leading zero" to good.replace(":$issuedAt", ":0$issuedAt"),
            "a non-printable byte" to good.replace("auth-key-upgrade", "auth-key-upgrade" + Char(1)),
            "an escape" to good.replace("auth-key-upgrade", "auth" + Char(92) + "u002dkey-upgrade"),
        )
        for ((name, statement) in cases) {
            assertEquals(FrameVerdict.NON_CANONICAL, StatementCodec.parseUpgrade(statement.encodeToByteArray()).verdictOrNull(), name)
            assertFalse(checks(signedOver(statement)), name)
        }
        val badStatement = mapOf(
            "version 3" to good.replace("\"v\":2", "\"v\":3"),
            "another statement's literal" to good.replace("auth-key-upgrade", "recovery-veto"),
        )
        for ((name, statement) in badStatement) {
            assertEquals(FrameVerdict.BAD_STATEMENT, StatementCodec.parseUpgrade(statement.encodeToByteArray()).verdictOrNull(), name)
            assertFalse(checks(signedOver(statement)), name)
        }
        assertTrue(StatementCodec.parseUpgrade(good.encodeToByteArray()).isOk)
    }
}
