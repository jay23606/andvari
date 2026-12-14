package io.silencelen.andvari.core.client.account

import io.silencelen.andvari.core.client.pin.GatePin
import io.silencelen.andvari.core.client.pin.PinRoot
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The sign-in key a re-authentication hands out is wiped after its one use, as the password is. */
class ReauthSignKeyWipeTest {
    private val origin = "https://andvari.example.org"

    /** A session whose every proof answers a key over [held], a sign-in key the test can watch. */
    private fun reauth(held: () -> ByteArray, pins: List<GatePin> = listOf(GatePin(origin, PinRoot.TRUST_GATE))) = Reauth(object : ReauthSession {
        override val origin = this@ReauthSignKeyWipeTest.origin
        override val emailNorm = "alice@example.com"
        override suspend fun proveCurrentAuthKey(password: CharArray): ReauthKey = ReauthKey.Key(held(), "user-1")
    }) { pins }

    private fun held() = ByteArray(64) { (it + 1).toByte() }

    @Test fun theSignKeyIsWholeDuringItsUseAndWipedAfter() = runBlocking<Unit> {
        val sign = held()
        val pw = "pw-a1".toCharArray()
        var seen: ByteArray? = null
        val r = reauth({ sign }).proven(pw) { k ->
            val key = assertIs<ReauthKey.Key>(k)
            assertEquals("user-1", key.userId)
            assertTrue(key.signSecret.contentEquals(held()), "the sign-in key is whole while it is used")
            seen = key.signSecret
            "used"
        }
        assertEquals("used", r)
        assertSame(sign, seen)
        assertTrue(sign.all { it == 0.toByte() }, "the sign-in key is wiped after its use")
        assertTrue(pw.all { it == '\u0000' }, "the password is wiped")
    }

    @Test fun theSignKeyIsWipedWhenItsUseThrows() = runBlocking<Unit> {
        val sign = held()
        assertFailsWith<IllegalStateException> {
            reauth({ sign }).proven("pw-a1".toCharArray()) { error("the use failed") }
        }
        assertTrue(sign.all { it == 0.toByte() }, "the sign-in key is wiped whatever the use did")
    }

    @Test fun theTextKeyAloneCarriesAWipedSignKey() = runBlocking<Unit> {
        val sign = held()
        val k = assertIs<ReauthKey.Key>(reauth({ sign }).currentAuthKey("pw-a1".toCharArray()))
        assertEquals("user-1", k.userId, "the key handed over is the one derived")
        assertTrue(k.signSecret.all { it == 0.toByte() }, "the key answered for its text signs nothing")
    }

    @Test fun aRefusedGateDerivesNothingAndHandsOverNoKey() = runBlocking<Unit> {
        var derived = 0
        val pw = "pw-a1".toCharArray()
        val answer = reauth({ derived++; held() }, pins = emptyList()).proven(pw) { it }
        assertEquals(ReauthKey.Refused, answer)
        assertEquals(0, derived)
        assertTrue(pw.all { it == '\u0000' }, "the password is wiped")
    }
}
