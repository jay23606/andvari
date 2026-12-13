package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.client.link.AccountContactBook
import io.silencelen.andvari.core.client.link.ContactCurrency
import io.silencelen.andvari.core.client.link.ContactUse
import io.silencelen.andvari.core.client.link.Currency
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.onboard.EstablishedSession
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.DeviceLink
import io.silencelen.andvari.core.trust.DeviceLinkBundle
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The bundle's per-contact ML-KEM hash still decides after `outer` moved to the hybrid seal (spec 03 section 16.9): each case
 * runs the whole link through the product's engines with the hybrid outer (read as 0x02 in the run, so the case is the sealed
 * link's), and the new device anchors a contact's ML-KEM key only where SHA-256 of the key its account state holds equals the
 * bundle's `kemHash`; another key is link again, never an anchor. A server that serves the inner of another link of the same
 * account (whose kemHash it might prefer) gets `bundle_unopenable`, and no contact is made current.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridLinkBundleKemHashTest {

    private suspend fun linkedAndBob(w: LinkWorld, n: WireDeviceLinks, need: NewStep.PasswordNeeded): Pair<EstablishedSession, ContactUse?> {
        assertIs<NewStep.Linked>(n.pickup(need, LinkText.password.toCharArray()))
        val s = w.nSink.sessions.single()
        val store = StoredAccountState(s.userId, s.account.uvk, w.server.client(s.userId), w.base, w.nState)
        val book = AccountContactBook(LinkAccount.of(s, "Alice", store), ContactCurrency(w.nState, w.base, w.instance.origin, s.userId), false, clock = { w.instance.now })
        return s to book.list().firstOrNull { it.record.userId == w.bob }?.use
    }

    private fun bundleOf(w: LinkWorld, linkId: String): DeviceLinkBundle {
        val inner = Bytes.fromB64Canonical(w.row(linkId).approve!!.inner)!!
        return assertIs<Checked.Ok<DeviceLinkBundle>>(w.acct.uvk.use { DeviceLink.openBundle(w.base, it, linkId, inner) }).value
    }

    @Test
    fun aMatchingKemHashAnchorsTheContact_inTheSealedLink() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val (_, keys, next) = w.approve(n)
        val need = assertIs<NewStep.PasswordNeeded>(next)
        assertEquals(0x02, w.storedOuter()[0].toInt() and 0xff, "the link's outer is the hybrid seal")
        val entry = bundleOf(w, keys.linkId).contacts.single { it.userId == w.bob }
        assertEquals(Bytes.toHexLower(w.base.sha256(w.bobEk)), entry.kemHash, "E names the SHA-256 of the ML-KEM key its current record holds")
        val (s, use) = linkedAndBob(w, n, need)
        assertEquals(ContactUse.CURRENT, use)
        assertEquals(Currency.BUNDLE, ContactCurrency(w.nState, w.base, w.instance.origin, s.userId).currency(w.bob, w.bobKey, w.bobEk.copyOf()))
    }

    @Test
    fun aKemHashOfAnotherKey_isLinkAgain_inTheSealedLink() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val (_, _, next) = w.approve(n)
        val need = assertIs<NewStep.PasswordNeeded>(next)
        assertEquals(0x02, w.storedOuter()[0].toInt() and 0xff, "the link's outer is the hybrid seal")
        val otherEk = AccountKem.fromIdentitySeed(w.base, ByteArray(32) { 7 }).also { it.privateKey.fill(0) }.publicKey
        w.acct.store.update { d -> d.copy(contacts = d.contacts + (w.bob to d.contacts.getValue(w.bob).copy(kemKey = Bytes.toB64(otherEk)))) }
        val (s, use) = linkedAndBob(w, n, need)
        assertEquals(ContactUse.LINK_AGAIN, use)
        assertNull(ContactCurrency(w.nState, w.base, w.instance.origin, s.userId).currency(w.bob, w.bobKey, otherEk.copyOf()), "the other key is never anchored")
    }

    @Test
    fun theInnerOfAnotherLinkOfTheSameAccount_isBundleUnopenable_andAnchorsNothing() = runBlocking<Unit> {
        // The first link: its inner names Bob's true kemHash.
        val w = LinkWorld().setUp()
        val first = w.n()
        val (_, firstKeys, _) = w.approve(first)
        val firstInner = w.row(firstKeys.linkId).approve!!.inner
        assertTrue(bundleOf(w, firstKeys.linkId).contacts.any { it.userId == w.bob && it.kemHash != null })
        // The second link: the server serves the first link's inner at the pickup.
        val n = w.n()
        val (_, keys, next) = w.approve(n)
        val need = assertIs<NewStep.PasswordNeeded>(next)
        assertTrue(keys.linkId != firstKeys.linkId)
        w.server.swapInner = firstInner
        assertEquals("bundle_unopenable", n.pickup(need, LinkText.password.toCharArray()).stopCode())
        w.assertNothingTakenOnN()
        assertNull(ContactCurrency(w.nState, w.base, w.instance.origin, w.acct.userId).anchor(w.bob, w.bobKey), "no contact made current")
    }
}
