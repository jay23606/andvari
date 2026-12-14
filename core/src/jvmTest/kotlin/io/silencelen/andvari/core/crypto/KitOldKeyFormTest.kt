package io.silencelen.andvari.core.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The recovery kit's old key is held only as bytes the caller wipes. A new kit carries no encoded copy of it, and no
 * function of the kit code hands it out as text, so no unwipeable copy of it is ever left in memory.
 */
class KitOldKeyFormTest {
    private val crypto = createCryptoProvider()

    @Test
    fun aNewKitCarriesNoTextCopyOfTheOldKey() {
        val fields = MemberRecovery.Piece::class.java.declaredFields.map { it.name }.toSet()
        assertFalse("recoveryAuthKey" in fields, "the kit piece holds no copy of the old key: $fields")
        val texts = MemberRecovery.Piece::class.java.declaredFields.filter { it.type == String::class.java }.map { it.name }
        assertEquals(listOf("recoveryWrappedUvk"), texts, "the only text a new kit carries is its wrapped key")
    }

    @Test
    fun noKitFunctionHandsOutTheOldKeyAsText() {
        val textual = MemberRecovery::class.java.declaredMethods.filter { it.returnType == String::class.java }.map { it.name }.toSet()
        assertFalse("deriveAuthKey" in textual, "the old key is never given out as text: $textual")
    }

    @Test
    fun theOldKeyIsAFreshArrayTheCallerCanWipe() {
        val secret = ByteArray(32) { (it * 7 + 3).toByte() }
        val first = MemberRecovery.authKey(crypto, secret)
        val second = MemberRecovery.authKey(crypto, secret)
        assertEquals(first.toList(), second.toList(), "the same kit gives the same old key")
        first.fill(0)
        assertTrue(first.all { it == 0.toByte() }, "the caller wiped its copy")
        assertTrue(second.any { it != 0.toByte() }, "wiping one copy leaves the next untouched")
        assertTrue(secret.any { it != 0.toByte() }, "the kit secret is the caller's own to wipe")
    }
}
