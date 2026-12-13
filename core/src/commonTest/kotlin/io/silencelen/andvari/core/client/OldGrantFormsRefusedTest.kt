package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.trust.Ids
import io.silencelen.andvari.core.trust.Party
import io.silencelen.andvari.core.trust.HybridGrantTestSeam as S
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The old grant forms end (spec 01 section 6.3, section 6.7), on the old account line while it lives: `Account.addGrant` takes no key
 * from an unsigned grant (the v1 `sealedVk`, which anyone, the server included, can make) or from a grant in the 0x01
 * form, whatever this device vouched for and whoever is pinned: the compatibility window and its promotion are gone.
 * And a 0x01 grant is never opened here either.
 *
 * When `addGrant` itself is retired, this whole file goes with it, by a written security review.
 *
 * A refusal here is either no exception at all or a `CryptoException`; anything else fails the case. Either way the key
 * is not held.
 */
class OldGrantFormsRefusedTest {
    private val crypto = createCryptoProvider()
    private val vaultId = "77777777-7777-4777-8777-777777777777"

    /** A vault key with no zero byte (the zero-key tripwire), as a server acting against the account would put one in a grant. */
    private val vk = ByteArray(32) { (0x61 + it).toByte() }
    private val vkTagHex get() = Bytes.toHexLower(crypto.sha256(vk))

    /** The owner who "grants": its identity key is the one the old line pins. */
    private val owner = Party(crypto, Ids.ALICE, 31)

    private fun row(userId: String, sealedVk: String? = null, signedGrant: String? = null, wrappedVk: String = "", role: String = "writer") =
        WireGrant(vaultId = vaultId, userId = userId, role = role, wrappedVk = wrappedVk, rev = 2, sealedVk = sealedVk, signedGrant = signedGrant)

    private fun notHeld(account: Account, row: WireGrant, why: String) {
        try {
            account.addGrant(row)
        } catch (e: CryptoException) {
            // A refusal: allowed.
        }
        assertFalse(account.hasVault(vaultId), "$why: the key is not held")
        assertNull(account.keySource(vaultId), "$why: no key source")
    }

    @Test
    fun anUnsignedV1Grant_isRefused_withOrWithoutThisDevicesVouch() {
        for ((why, vouch) in listOf("no vouch" to null, "a confirmed vouch for this exact key" to false, "pre-upgrade evidence for this exact key" to true)) {
            val (reg, account) = S.enroll(crypto, "v1-$why".replace(' ', '-') + "@example.com")
            vouch?.let { S.vouch(account, vaultId, vkTagHex, frozen = it) }
            notHeld(account, row(reg.userId, sealedVk = Bytes.toB64(S.v1Seal(crypto, account.identityPub, vaultId, vk))), "v1 sealedVk, $why")
            account.wipe()
        }
    }

    @Test
    fun aGrantInThe01Form_fromAPinnedCurrentSender_isRefused_andNeverOpened() {
        val (reg, account) = S.enroll(crypto, "old-signed@example.com")
        S.pinOnOldLine(account, owner.userId, owner.box.publicKey)
        val old = S.oldFormSignedGrant(crypto, owner.sign, owner.userId, reg.userId, account.identityPub, vaultId, vk)
        // The 0x01 grant alone, then beside the v1 seal of the same key (the old line's dual send), then the v1 seal first
        // and the signed one after it (the old promotion of a v1 key by a verified grant on a re-delivered row).
        notHeld(account, row(reg.userId, signedGrant = Bytes.toB64(old)), "a signed grant in the 0x01 form")
        notHeld(account, row(reg.userId, signedGrant = Bytes.toB64(old), sealedVk = Bytes.toB64(S.v1Seal(crypto, account.identityPub, vaultId, vk))), "the 0x01 grant and the v1 seal")
        S.vouch(account, vaultId, vkTagHex, frozen = true)
        notHeld(account, row(reg.userId, sealedVk = Bytes.toB64(S.v1Seal(crypto, account.identityPub, vaultId, vk))), "the v1 seal, vouched, before a re-delivery")
        notHeld(account, row(reg.userId, signedGrant = Bytes.toB64(old), sealedVk = Bytes.toB64(S.v1Seal(crypto, account.identityPub, vaultId, vk))), "the re-delivered row with the 0x01 grant")
        account.wipe()
    }

    @Test
    fun theAccountsOwnWrapStillGivesTheKey_control() {
        val (reg, account) = S.enroll(crypto, "own-wrap@example.com")
        val uvk = account.uvkCopyForPlatformWrap()
        account.addGrant(row(reg.userId, wrappedVk = Envelope.sealB64(crypto, uvk, vk, Ad.vk(vaultId, reg.userId)), role = "owner"))
        uvk.fill(0)
        assertTrue(account.hasVault(vaultId), "an own UVK wrap is not a legacy grant")
        assertEquals(Account.KeySource.UVK_WRAP, account.keySource(vaultId))
        account.wipe()
    }
}
