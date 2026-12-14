package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The sign-in nonce store stays bounded whatever ids a caller asks about (spec 03 §2.1): every issue sweeps the
 * expired entries of the whole store, a device-link pickup nonce is kept only for a live link of that account, and one
 * session's device holds at most a fixed number of live challenges however many different ids it names.
 */
class ProofNonceBoundsTest {
    private val post = HttpMethod.Post
    private val flood = 10_000

    /** The most live challenges one session's device may hold at once. */
    private val perDevice = 16

    @Test
    fun anIssue_sweepsTheExpiredEntriesOfTheWholeStore() {
        var now = 1_000_000L
        val store = ProofNonces { now }
        val user = UUID.randomUUID().toString()
        for (i in 0 until flood) store.issue(user, PreloginPurpose.pickup(SigninKit.b64(SigninKit.random(16))))
        now += ProofNonces.LIFE_MS
        store.issue(user, PreloginPurpose.LOGIN)
        assertEquals(1, store.size(), "only the one live nonce is left once every other one has expired")
    }

    @Test
    fun oneDevice_holdsAFixedNumberOfLiveChallenges_whateverIdsItNames() {
        val now = 1_000_000L
        val store = ProofNonces { now }
        val user = UUID.randomUUID().toString()
        var last: ByteArray? = null
        var lastPurpose = ""
        for (i in 0 until flood) {
            lastPurpose = SigninSpec.reauthPurpose("POST", SigninSpec.adminRevokePath(UUID.randomUUID().toString()))
            last = store.issue(user, lastPurpose, "device-1").nonce
        }
        assertTrue(store.size() <= perDevice, "a flood of ids leaves at most $perDevice nonces: ${store.size()}")
        val e = assertNotNull(store.take(last!!), "the newest challenge is still kept")
        assertEquals(lastPurpose, e.purpose)
        assertEquals("device-1", e.deviceId)
    }

    @Test
    fun pickupPrelogins_forLinksThatAreNotLive_keepNothing_andALiveLinkKeepsOne() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "pickup-flood@example.org")
        val other = SigninKit.seedSigning(s, "other-account@example.org")
        for (i in 0 until flood) {
            s.limiter.clear()
            val r = SigninKit.prelogin(c, a.email, PreloginPurpose.pickup(SigninKit.b64(SigninKit.random(16))))
            assertEquals(200, r.status.value, r.bodyAsText())
        }
        assertEquals(0, s.proofNonces.size(), "no nonce is kept for a link that does not exist")

        // A link of another account, and an expired link of this account, keep nothing either.
        val now = s.clock.now()
        val foreign = SigninKit.b64(SigninKit.random(16))
        val expired = SigninKit.b64(SigninKit.random(16))
        val live = SigninKit.b64(SigninKit.random(16))
        s.db.tx { tx ->
            val sql = "INSERT INTO device_links(linkId,userId,deviceId,state,expiresAt,createdAt) VALUES(?,?,?,'open',?,?)"
            tx.exec(sql, foreign, other.userId, UUID.randomUUID().toString(), now + 60_000, now)
            tx.exec(sql, expired, a.userId, UUID.randomUUID().toString(), now, now - 60_000)
            tx.exec(sql, live, a.userId, UUID.randomUUID().toString(), now + 60_000, now)
        }
        for (id in listOf(foreign, expired)) {
            s.limiter.clear()
            assertEquals(200, SigninKit.prelogin(c, a.email, PreloginPurpose.pickup(id)).status.value)
        }
        assertEquals(0, s.proofNonces.size(), "a link of another account or past its deadline keeps nothing")
        SigninKit.issue(c, s, a.email, PreloginPurpose.pickup(live))
        assertEquals(1, s.proofNonces.size(), "a live link of the account keeps its nonce")
    }

    @Test
    fun challengesForAFloodOfIds_leaveTheStoreBounded() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedSigning(s, "challenge-flood@example.org")
        val (_, token) = SigninKit.mintSession(s, a.userId)
        for (i in 0 until flood) {
            s.limiter.clear()
            val purpose = SigninSpec.reauthPurpose("POST", SigninSpec.adminRevokePath(UUID.randomUUID().toString()))
            val r = SigninKit.send(c, post, SigninSpec.CHALLENGE, "{\"purpose\":\"$purpose\"}", null, token)
            assertEquals(200, r.status.value, r.bodyAsText())
        }
        assertTrue(s.proofNonces.size() <= perDevice, "a flood of ids leaves a bounded store: ${s.proofNonces.size()}")
    }
}
