package io.silencelen.andvari.hostile

import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The wait for the server's offer: a bounded number of asks, and a true "not offered" still ends as a failure. */
class OfferOnceItComesTest {
    @Test fun aServerThatOffersNothingEndsTheWaitAsAFailureThatSaysTheOfferNeverCame() = world {
        operator()
        val ah = member("alice")
        val settings = ah.recoverySettings(ah.session(origin)!!)
        val failure = assertFailsWith<AssertionError> { settings.offerOnceItComes() }
        assertTrue(failure.message.orEmpty().contains("never came"), failure.message)
    }

    @Test fun aServerThatOffersRecoveryAnswersWithTheOffer() {
        val crypto = createCryptoProvider()
        val recoveryKey = TestRecoveryKey.random(crypto)
        world(extraSetup = recoveryKey.setup) {
            operator()
            val ah = member("alice")
            val settings = ah.recoverySettings(ah.session(origin)!!)
            assertNotNull(settings.offerOnceItComes())
        }
    }
}
