package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.EscrowOpenException
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.crypto.IdentityCheck
import io.silencelen.andvari.core.crypto.MlKem768
import io.silencelen.andvari.core.crypto.RecoveryKeys
import io.silencelen.andvari.core.crypto.SealedAlgorithmUnknownException
import io.silencelen.andvari.core.crypto.SharedGrant
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every blob the shared code seals to a public key starts with a one-byte algorithm id (spec 01 §6.7): 0x01 is
 * `crypto_box_seal`. A reader refuses any other id, an empty blob and a bare seal written without the byte with the
 * named `needs_newer_andvari` state, and never opens them another way. The device queues name their form by `v`,
 * which is 2.
 */
class SealedAlgorithmTest {
    private val crypto = createCryptoProvider()
    private val alice = Party(crypto, Ids.ALICE, 1)
    private val bob = Party(crypto, Ids.BOB, 2)
    private val bobKem = AccountKem.fromIdentitySeed(crypto, bob.seed)
    private val bobAnchor = crypto.sha256(bobKem.publicKey)
    private val needsNewer = "needs_newer_andvari"

    /** What a seal of [plainSize] bytes is with its id: the id, then `crypto_box_seal`'s 48 bytes and the plaintext. */
    private fun prefixedSize(plainSize: Int) = 1 + 48 + plainSize

    /** A bare `crypto_box_seal` whose first byte is not an id it knows (0x01 or 0x02), so no reader could take it for one. */
    private fun bare(pub: ByteArray, plain: ByteArray): ByteArray {
        repeat(64) {
            val b = crypto.sealTo(pub, plain)
            val first = b[0].toInt() and 0xff
            if (first != 0x01 && first != 0x02) return b
        }
        error("every one of 64 bare seals started with an id it knows (0x01 or 0x02)")
    }

    /** [good] with its first byte replaced by [id]: the same seal under another algorithm's name. */
    private fun renamed(good: ByteArray, id: Int): ByteArray = good.copyOf().also { it[0] = id.toByte() }

    private val unknownIds = listOf(0x00, 0x02, 0x03, 0x7f, 0x80, 0xff)

    // ---- grants (purpose 0x01 frames sealed to the member) ----

    private fun grantWorld(): Pair<LogBuilder, ByteArray> {
        val log = LogBuilder(crypto).also {
            it.genesis(alice)
            it.add(alice, bob, Ids.id16(1))
        }
        val frame = VaultGrant.sign(crypto, alice.sign, GrantFields(Ids.ALICE, Ids.BOB, bob.key, Ids.VAULT, Ids.id16(1), Ids.T0 + 5, log.vk))
        return log to frame
    }

    private fun openGrant(sealed: ByteArray, log: LogBuilder) =
        VaultGrant.open(crypto, bob.userId, bob.box.publicKey, bob.box.privateKey, bobKem.publicKey, bobKem.privateKey, Ids.VAULT, sealed, log.state)

    @Test
    fun aGrantIsWrittenWithId01AndOpens() {
        val (log, frame) = grantWorld()
        val sealed = VaultGrant.seal(crypto, bob.box.publicKey, bobKem.publicKey, bobAnchor, frame)
        assertEquals(0x02, sealed[0].toInt())
        assertEquals(1 + 32 + 1088 + 16, HybridSeal.OVERHEAD)
        assertEquals(HybridSeal.OVERHEAD + frame.size, sealed.size)
        val opened = assertIs<Checked.Ok<OpenedGrant>>(openGrant(sealed, log)).value
        assertContentEquals(log.vk, opened.vk)
        opened.wipe()
    }

    @Test
    fun aGrantUnderAnUnknownIdOrWithoutTheByteNeedsANewerAndvari() {
        val (log, frame) = grantWorld()
        val good = VaultGrant.seal(crypto, bob.box.publicKey, bobKem.publicKey, bobAnchor, frame)
        for (id in unknownIds.filter { it != 0x02 }) {
            assertEquals(needsNewer, assertIs<Checked.Refused<VaultGrantVerdict>>(openGrant(renamed(good, id), log)).verdict.code, "id $id")
        }
        assertEquals(needsNewer, assertIs<Checked.Refused<VaultGrantVerdict>>(openGrant(ByteArray(0), log)).verdict.code, "empty")
        assertEquals(needsNewer, assertIs<Checked.Refused<VaultGrantVerdict>>(openGrant(bare(bob.box.publicKey, frame), log)).verdict.code, "bare")
        // A known id whose seal does not open is still unopenable: the id is read first, the seal second.
        val carol = Party(crypto, Ids.CAROL, 3)
        val carolEk = AccountKem.fromIdentitySeed(crypto, carol.seed).publicKey
        val toCarol = VaultGrant.seal(crypto, carol.box.publicKey, carolEk, crypto.sha256(carolEk), frame)
        assertEquals("unopenable", assertIs<Checked.Refused<VaultGrantVerdict>>(openGrant(toCarol, log)).verdict.code)
    }

    // ---- the account's own grant forms, sealed by the add-member path of the session controller ----

    @Test
    fun theSignedGrantFormIsWrittenWithId01AndRefusesOthers() {
        val (log, frame) = grantWorld()
        val sealed = VaultGrant.seal(crypto, bob.box.publicKey, bobKem.publicKey, bobAnchor, frame)
        assertEquals(0x02, sealed[0].toInt())
        fun verdictOf(blob: ByteArray) = assertIs<Checked.Refused<VaultGrantVerdict>>(openGrant(blob, log)).verdict.code
        for (id in unknownIds.filter { it != 0x02 }) assertEquals(needsNewer, verdictOf(renamed(sealed, id)), "id $id")
        assertEquals(needsNewer, verdictOf(bare(bob.box.publicKey, frame)), "bare")
        // The older 0x01 form is never opened: it is old_seal, whatever follows the byte.
        assertEquals("old_seal", verdictOf(renamed(sealed, 0x01)))
    }

    @Test
    fun theSharedGrantFormIsWrittenWithId01AndRefusesOthers() {
        val vk = ByteArray(32) { (it + 1).toByte() }
        val sealed = SharedGrant.seal(crypto, bob.box.publicKey, Ids.VAULT, vk)
        assertEquals(0x01, sealed[0].toInt())
        assertEquals(prefixedSize(SharedGrant.canonicalPayload(Ids.VAULT, vk).size), sealed.size)
        assertContentEquals(vk, SharedGrant.open(crypto, bob.box.publicKey, bob.box.privateKey, Ids.VAULT, sealed))
        for (id in unknownIds) {
            val e = assertFailsWith<SealedAlgorithmUnknownException> { SharedGrant.open(crypto, bob.box.publicKey, bob.box.privateKey, Ids.VAULT, renamed(sealed, id)) }
            assertEquals(id, e.algorithm)
        }
        assertFailsWith<SealedAlgorithmUnknownException> {
            SharedGrant.open(crypto, bob.box.publicKey, bob.box.privateKey, Ids.VAULT, bare(bob.box.publicKey, SharedGrant.canonicalPayload(Ids.VAULT, vk)))
        }
    }

    // ---- escrow (the recovery copy sealed to the instance recovery key) ----

    private val org = crypto.boxKeypairFromSeed(ByteArray(32) { 0x31 })
    private val orgKem = RecoveryKeys.kemFromSeed(crypto, ByteArray(32) { 0x31 })
    private val orgFp = Escrow.recoveryFingerprint(crypto, org.publicKey, orgKem.publicKey)
    private val userId = "11111111-1111-4111-8111-111111111111"
    private val email = "ann@family.example"
    private val idSeed = ByteArray(32) { 0x41 }
    private val identityPub = crypto.boxKeypairFromSeed(idSeed).publicKey
    private val uvk = ByteArray(32) { 0x51 }
    private val check = IdentityCheck(Envelope.sealB64(crypto, uvk, idSeed, Ad.idkey(userId)), Bytes.toB64(identityPub))

    private fun escrowV3(): ByteArray =
        Escrow.sealUvkV3(crypto, org.publicKey, orgKem.publicKey, orgFp, userId, email, identityPub, crypto.signKeypairFromSeed(idSeed), uvk, 1_791_590_400_000L)

    private fun escrowVerdict(blob: ByteArray): String = assertFailsWith<EscrowOpenException> {
        Escrow.openForAssist(crypto, org, orgKem, blob, userId, email, null, check, Escrow.UNANCHORED_ACK)
    }.verdict.code

    @Test
    fun anEscrowCopyIsWrittenWithId02AndOpens() {
        val sealed = escrowV3()
        // The recovery copy is the hybrid seal now (id 0x02); the canary alone keeps 0x01.
        assertEquals(HybridSeal.ID, sealed[0].toInt())
        val opened = Escrow.openForAssist(crypto, org, orgKem, sealed, userId, email, null, check, Escrow.UNANCHORED_ACK)
        assertEquals(email, opened.email)
        opened.wipe()
        assertEquals(0x01, Escrow.sealCanary(crypto, org.publicKey)[0].toInt())
        Escrow.openCanary(crypto, org, Escrow.sealCanary(crypto, org.publicKey))
    }

    /** [bare], but its first byte is neither 0x01 nor the hybrid id, so no copy reader could take it for a form it knows. */
    private fun bareCopy(pub: ByteArray, plain: ByteArray): ByteArray {
        repeat(64) {
            val b = bare(pub, plain)
            if (b[0].toInt() != HybridSeal.ID) return b
        }
        error("every one of 64 bare seals started with 0x01 or 0x02")
    }

    @Test
    fun anEscrowCopyUnderAnUnknownIdOrWithoutTheByteNeedsANewerAndvari() {
        val sealed = escrowV3()
        for (id in unknownIds - HybridSeal.ID) assertEquals(needsNewer, escrowVerdict(renamed(sealed, id)), "id $id")
        // The old id is a form of its own: old_seal, and no key is used.
        assertEquals("old_seal", escrowVerdict(renamed(sealed, 0x01)), "id 1")
        assertEquals(needsNewer, escrowVerdict(ByteArray(0)), "empty")
        assertEquals(needsNewer, escrowVerdict(bareCopy(org.publicKey, "{}".encodeToByteArray())), "bare")
        assertEquals(needsNewer, assertFailsWith<EscrowOpenException> { Escrow.open(crypto, org, orgKem, renamed(sealed, 0x03), userId, null, check, Escrow.UNANCHORED_ACK) }.verdict.code)
        assertFailsWith<SealedAlgorithmUnknownException> { Escrow.openCanary(crypto, org, renamed(Escrow.sealCanary(crypto, org.publicKey), 0x02)) }
    }

    // ---- the device link's outer (sealed to the new device's one-time key) ----

    private val origin = "https://vault.example.org"
    private val keys = DeviceLink.deriveKeys(crypto, ByteArray(32) { (0x21 + it).toByte() })
    private val device = crypto.boxKeypairFromSeed(ByteArray(32) { (0x61 + it).toByte() })
    private val deviceKem = MlKem768.keypairFromSeed(crypto, ByteArray(64) { (0x71 + it).toByte() })
    private val anchor = crypto.sha256(deviceKem.publicKey)

    private fun openOuter(blob: ByteArray) =
        DeviceLink.openOuter(
            crypto, keys, device.publicKey, device.privateKey, deviceKem.publicKey, deviceKem.privateKey,
            blob, DeviceLink.approveMac(crypto, keys, blob), origin,
        )

    @Test
    fun theDeviceLinkOuterIsWrittenWithId01AndRefusesOthers() {
        val outer = DeviceLinkOuter(origin, Ids.ALICE, "alice@example.com")
        val sealed = DeviceLink.sealOuter(crypto, device.publicKey, deviceKem.publicKey, anchor, outer)
        assertEquals(0x02, sealed[0].toInt())
        assertEquals("alice@example.com", assertIs<Checked.Ok<DeviceLinkOuter>>(openOuter(sealed)).value.email)
        for (id in unknownIds.filter { it != 0x02 }) {
            assertEquals(needsNewer, assertIs<Checked.Refused<DeviceLinkVerdict>>(openOuter(renamed(sealed, id))).verdict.code, "id $id")
        }
        assertEquals("old_seal", assertIs<Checked.Refused<DeviceLinkVerdict>>(openOuter(renamed(sealed, 0x01))).verdict.code)
        assertEquals(needsNewer, assertIs<Checked.Refused<DeviceLinkVerdict>>(openOuter(ByteArray(0))).verdict.code, "empty")
        val plain = """{"v":2,"origin":"$origin","userId":"${Ids.ALICE}","email":"alice@example.com"}""".encodeToByteArray()
        assertEquals(needsNewer, assertIs<Checked.Refused<DeviceLinkVerdict>>(openOuter(bare(device.publicKey, plain))).verdict.code, "bare")
    }

    // ---- the device queues: their outside names the form, `v` 2 ----

    @Test
    fun theQueuesAreVersion2AndAVersion1EntryIsNotRead() {
        assertEquals(2, SaveQueue.VERSION)
        assertEquals(2, PasskeyQueue.VERSION)
        fun entry(v: Int) = """{"v":$v,"origin":"$origin","userId":"${Ids.ALICE}","sealed":"AAAA"}""".encodeToByteArray()
        assertNotNull(QueueEntries.decode(entry(2)))
        assertNull(QueueEntries.decode(entry(1)))
        assertNull(QueueEntries.decode(entry(3)))
        assertNull(PasskeyQueue.outside(entry(1)))
        assertNotNull(PasskeyQueue.outside(entry(2)))
        // An entry of another form is told apart, so a reader keeps it rather than removing it as unreadable.
        assertEquals(true, QueueEntries.otherForm(entry(1)))
        assertEquals(true, QueueEntries.otherForm(entry(3)))
        assertEquals(false, QueueEntries.otherForm(entry(2)))
        assertEquals(false, QueueEntries.otherForm("not json".encodeToByteArray()))
        assertEquals(false, QueueEntries.otherForm("""{"v":"1"}""".encodeToByteArray()))
    }
}
