package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.link.AccountContactBook
import io.silencelen.andvari.core.client.link.ContactCurrency
import io.silencelen.andvari.core.client.link.ContactUse
import io.silencelen.andvari.core.client.link.Currency
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.onboard.EstablishedSession
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SessionSink
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.client.pin.GateEntry
import io.silencelen.andvari.core.client.state.ContactRecord
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.DeviceLink
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * The device-link bundle's kemHash (spec 03, the bundle's `contacts[]`): the new
 * device anchors a contact's ML-KEM key only when SHA-256 of the key its account state holds equals the bundle's kemHash.
 * A mismatch, or a keyed contact the bundle names no kemHash for, is LINK AGAIN for that contact: never a silent anchor,
 * never a downgrade. Each case runs the whole link through the real engines (E fills and seals, N opens and imports).
 *
 * Change an assertion only with a written security review.
 */
class DeviceLinkKemHashTest {
    private val crypto = createCryptoProvider()
    private val password = "correct horse Battery 9 staple"
    private val bob = "22222222-2222-4222-8222-222222222222"
    private val bobKey = Bytes.toB64(ByteArray(32) { 5 })
    private val bobEk = AccountKem.fromIdentitySeed(crypto, ByteArray(32) { 6 }).also { it.privateKey.fill(0) }.publicKey
    private val otherEk = AccountKem.fromIdentitySeed(crypto, ByteArray(32) { 7 }).also { it.privateKey.fill(0) }.publicKey

    private class Sink : SessionSink {
        val sessions = ArrayList<EstablishedSession>()
        override suspend fun established(session: EstablishedSession) { sessions += session }
    }

    private inner class World {
        val instance = FakeInstance(crypto)
        val server = DeviceLinkServer(instance)
        val eState = MemoryDeviceState()
        lateinit var acct: LinkAccount
        lateinit var e: WireDeviceLinks
        val nState = MemoryDeviceState()
        val nSink = Sink()

        /** Alice on E holds Bob with his identity key and ML-KEM key [bobEk], current on E under both. */
        suspend fun setUp(): World {
            val eTrust = instance.pinnedTrust(eState)
            val sink = Sink()
            val onboarding = WireOnboarding(instance.origin, server.client(null), eTrust, KnownDevices(eState, crypto), sink, crypto, eState, "desktop", "Laptop",
                { instance.now }, work = Dispatchers.Unconfined)
            onboarding.signupStart("alice@example.com", true)
            val ticket = assertIs<SignupVerify.Ticket>(onboarding.signupVerify("alice@example.com", "482915"))
            val reg = assertIs<Registration.Registered>(onboarding.register(RegistrationAuth.Ticket(ticket),
                RegistrationForm("alice@example.com", "Alice", password.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Laptop", "desktop")))
            val session = sink.sessions.single()
            val store = StoredAccountState(reg.userId, session.account.uvk, server.client(reg.userId), crypto, eState)
            store.update { it.copy(contacts = it.contacts + (bob to ContactRecord(bob, bobKey, TrustGrammar.encodeName("Bob")!!, verifiedAt = 7, compared = true,
                madeOn = "dddddddd-dddd-4ddd-8ddd-dddddddddddd", kemKey = Bytes.toB64(bobEk), pqSig = ContactRecord.PQ_SIG_NONE))) }
            ContactCurrency(eState, crypto, instance.origin, reg.userId).mark(bob, bobKey, bobEk.copyOf(), Currency.LINK)
            acct = LinkAccount.of(session, "Alice", store)
            e = WireDeviceLinks({ server.client(reg.userId, it) }, eTrust, eState, crypto, { instance.now }, { acct }, KnownDevices(eState, crypto), sink,
                { _, _ -> }, "Laptop", "desktop")
            instance.pinnedTrust(nState)
            return this
        }

        fun n() = WireDeviceLinks({ server.client(null, it) }, instance.trust(nState), nState, crypto, { instance.now }, { null }, KnownDevices(nState, crypto), nSink,
            { _, _ -> }, "Pixel 9", "android")

        /** Runs both sides to E's approval (the bundle is sealed then); returns N's engine and its PasswordNeeded step. */
        suspend fun approved(n: WireDeviceLinks = n()): Pair<WireDeviceLinks, NewStep.PasswordNeeded> {
            val shown = assertIs<ExistingStep.Shown>(e.create())
            val claimed = assertIs<NewStep.Claimed>(n.start(shown.url, GateEntry.LINK_DEVICE_SCREEN))
            val fixed = assertIs<ExistingStep.ClaimFixed>(e.advance(shown))
            val code = assertIs<NewStep.ShowCode>(n.advance(claimed))
            val type = assertIs<ExistingStep.TypeDigits>(e.advance(fixed))
            val ok = assertIs<ExistingStep.Approvable>(e.typeDigits(type, code.code))
            assertIs<ExistingStep.Approved>(e.approve(ok))
            return n to assertIs<NewStep.PasswordNeeded>(n.advance(code))
        }

        /** N's session after the pickup, and how Bob stands in N's contact book. */
        suspend fun linkedAndBob(n: WireDeviceLinks, need: NewStep.PasswordNeeded): Pair<EstablishedSession, ContactUse?> {
            assertIs<NewStep.Linked>(n.pickup(need, password.toCharArray()))
            val s = nSink.sessions.single()
            val store = StoredAccountState(s.userId, s.account.uvk, server.client(s.userId), crypto, nState)
            val book = AccountContactBook(LinkAccount.of(s, "Alice", store), nCurrency(s), false, clock = { instance.now })
            return s to book.list().firstOrNull { it.record.userId == bob }?.use
        }

        fun nCurrency(s: EstablishedSession) = ContactCurrency(nState, crypto, instance.origin, s.userId)
    }

    @Test fun aKemHashThatMatchesTheAccountStatesKeyAnchorsTheContact() = runBlocking<Unit> {
        val w = World().setUp()
        val (n, need) = w.approved()
        val sealed = w.server.rows.values.single()
        val bundle = w.acct.uvk.use { DeviceLink.openBundle(crypto, it, sealed.linkId, Bytes.fromB64Canonical(sealed.approve!!.inner)!!) }
        val entry = assertIs<Checked.Ok<io.silencelen.andvari.core.trust.DeviceLinkBundle>>(bundle).value.contacts.single { it.userId == bob }
        assertEquals(Bytes.toHexLower(crypto.sha256(bobEk)), entry.kemHash, "E names the SHA-256 of the ML-KEM key its current record holds")
        val (s, use) = w.linkedAndBob(n, need)
        assertEquals(ContactUse.CURRENT, use, "the account state's key hashes to the bundle's kemHash: current on N")
        assertEquals(Currency.BUNDLE, w.nCurrency(s).currency(bob, bobKey, bobEk.copyOf()))
    }

    @Test fun aKemHashOfAnotherKeyIsLinkAgainNeverAnAnchor() = runBlocking<Unit> {
        val w = World().setUp()
        val (n, need) = w.approved()
        // After E sealed the bundle, any holder of the account key rewrites Bob's record with another (well-formed) key.
        w.acct.store.update { d -> d.copy(contacts = d.contacts + (bob to d.contacts.getValue(bob).copy(kemKey = Bytes.toB64(otherEk)))) }
        val (s, use) = w.linkedAndBob(n, need)
        assertEquals(ContactUse.LINK_AGAIN, use, "the account state's key does not hash to the bundle's kemHash: link again")
        assertNull(w.nCurrency(s).currency(bob, bobKey, otherEk.copyOf()), "the other key is never anchored")
        val anchor = w.nCurrency(s).anchor(bob, bobKey)
        assertTrue(anchor == null || anchor.ekHash != Bytes.toHexLower(crypto.sha256(otherEk)), "no anchor covers the other key")
    }

    @Test fun aKeyedContactTheBundleNamesNoKemHashForIsLinkAgain() = runBlocking<Unit> {
        val w = World().setUp()
        val (n, need) = w.approved()
        // The bundle as a build before kemHash would write it (or anyone who can seal under the UVK): no kemHash for Bob.
        val row = w.server.rows.values.single()
        val opened = w.acct.uvk.use { DeviceLink.openBundle(crypto, it, row.linkId, Bytes.fromB64Canonical(row.approve!!.inner)!!) }
        val bundle = assertIs<Checked.Ok<io.silencelen.andvari.core.trust.DeviceLinkBundle>>(opened).value
        assertNotNull(bundle.contacts.single { it.userId == bob }.kemHash)
        val stripped = bundle.copy(contacts = bundle.contacts.map { it.copy(kemHash = null) })
        w.server.swapInner = Bytes.toB64(w.acct.uvk.use { DeviceLink.sealBundle(crypto, it, row.linkId, stripped) })
        val (s, use) = w.linkedAndBob(n, need)
        assertEquals(ContactUse.LINK_AGAIN, use, "a keyed record with no kemHash in the bundle: link again, never a downgrade")
        assertNull(w.nCurrency(s).currency(bob, bobKey, bobEk.copyOf()), "the record's key is not anchored by the identity key alone")
    }
}
