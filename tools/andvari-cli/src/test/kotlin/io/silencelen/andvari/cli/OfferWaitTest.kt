package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertTrue

/** The wait for the server's offer in the tool's tests: a true "not offered" stays what it is, an offer is reached. */
class OfferWaitTest {
    private val sentence = "this server offers no operator recovery"

    @Test fun aServerThatOffersNothingStillEndsWithTheToolsOwnSentenceAfterTheAsks() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val a = w.account("nooffer@example.org")
            val run = w.onceTheOfferComes(a, "recovery", "operator", "--i-understand").exits(1)
            assertTrue(run.err.contains(sentence), run.err)
        }
    }

    @Test fun aServerThatOffersRecoveryAnswersAndAskingAgainForTheSameAccountDoesNotFail() {
        val crypto = createCryptoProvider()
        TestServer(extraSetup = TestRecoveryKey.random(crypto).setup).use { s ->
            val w = CliWorld(s)
            val a = w.account("offered@example.org")
            val first = w.onceTheOfferComes(a, "recovery", "operator", "--i-understand").ok()
            assertTrue(first.contains("recovery: operator"), first)
            w.onceTheOfferComes(a, "recovery", "operator", "--i-understand").ok()
        }
    }
}
