package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.link.AccountContactBook
import io.silencelen.andvari.core.client.link.ContactCurrency
import io.silencelen.andvari.core.client.link.ContactUse
import io.silencelen.andvari.core.client.link.Currency
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.log.Adoption
import io.silencelen.andvari.core.client.log.AppendOutcome
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.client.log.VaultLogStatus
import io.silencelen.andvari.core.client.onboard.GuardedKey
import io.silencelen.andvari.core.client.onboard.GuardedKeyPair
import io.silencelen.andvari.core.client.state.ContactRecord
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * "Link again" and the vaults already shared (one row each):
 * (1) a vault this person shared WITH the link-again contact keeps the contact's access;
 * (2) a vault the contact shared with this person may show as waiting, but nothing is deleted, wiped or dropped from this
 *     device because of it, and it opens again after a fresh verified link;
 * (3) entries the contact signs stop counting as theirs and show as unconfirmed, never dropped.
 *
 * The contact's standing comes from the product's contact book ([AccountContactBook]) over this account's account state:
 * a record whose ML-KEM key this device's anchor does not cover is LINK_AGAIN. The vault-log host answers as the app
 * engine's host does (EngineVault: isCurrentContact = currentFor != null, labelFor = currentFor's label), so the trust
 * engine sees exactly what the book decides. The fresh link writes the anchor a verified link writes (the record's key).
 *
 * Change an assertion only with a written security review.
 */
class LinkAgainExistingSharesTest {
    private val crypto = createCryptoProvider()
    private val origin = "https://home.example"
    private val ekA = AccountKem.fromIdentitySeed(crypto, ByteArray(32) { 6 }).also { it.privateKey.fill(0) }.publicKey
    private val ekB = AccountKem.fromIdentitySeed(crypto, ByteArray(32) { 7 }).also { it.privateKey.fill(0) }.publicKey

    private class Bed(val bed: TrustBed, val book: AccountContactBook, val currency: ContactCurrency, val ownerPub: String)

    /** The owner is this account's contact, keyed with [ekA] and current here under all its keys. */
    private fun bed(): Bed {
        val bed = TrustBed()
        val r = bed.rig
        val ownerPub = assertNotNull(bed.contacts[bed.ownerId])
        val link = LinkAccount(origin, "me@example.com", r.userId, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee", "Me",
            GuardedKey.loose(ByteArray(32) { 9 }), GuardedKeyPair.loose(crypto.boxKeypairFromSeed(ByteArray(32) { 10 })),
            GuardedKeyPair.loose(crypto.signKeypairFromSeed(ByteArray(32) { 11 })), ekA.copyOf(), bed.accountState)
        val currency = ContactCurrency(bed.device, crypto, origin, r.userId)
        bed.accountState.doc = bed.accountState.doc.copy(contacts = bed.accountState.doc.contacts + (bed.ownerId to ContactRecord(
            bed.ownerId, ownerPub, TrustGrammar.encodeName("Owner")!!, verifiedAt = 1, compared = true, madeOn = link.deviceId,
            kemKey = Bytes.toB64(ekA), pqSig = ContactRecord.PQ_SIG_NONE)))
        assertTrue(currency.mark(bed.ownerId, ownerPub, ekA.copyOf(), Currency.LINK))
        val b = Bed(bed, AccountContactBook(link, currency, false, clock = { r.now }), currency, ownerPub)
        b.hostAnswers()
        assertEquals(ContactUse.CURRENT, b.use())
        return b
    }

    private fun Bed.use(): ContactUse? = book.list().firstOrNull { it.record.userId == bed.ownerId }?.use

    /** The vault-log host's answer, as the app engine's host gives it: current only when the book says CURRENT. */
    private fun Bed.hostAnswers() {
        if (book.currentFor(bed.ownerId, ownerPub) != null) bed.contacts[bed.ownerId] = ownerPub else bed.contacts.remove(bed.ownerId)
    }

    /** Any holder of the account key rewrites the owner's record with another well-formed key: link again here. */
    private fun Bed.linkAgain() {
        val d = bed.accountState.doc
        bed.accountState.doc = d.copy(contacts = d.contacts + (bed.ownerId to d.contacts.getValue(bed.ownerId).copy(kemKey = Bytes.toB64(ekB))))
        hostAnswers()
        assertEquals(ContactUse.LINK_AGAIN, use(), "the owner must be linked again here")
        assertNull(book.currentFor(bed.ownerId, ownerPub), "nothing from them counts as theirs")
    }

    /** A fresh verified link anchors the record's key again. */
    private fun Bed.linkedAfresh() {
        assertTrue(currency.mark(bed.ownerId, ownerPub, ekB.copyOf(), Currency.LINK))
        hostAnswers()
        assertEquals(ContactUse.CURRENT, use())
    }

    private fun Bed.served(s: TrustBed.Shared) = runBlocking {
        val r = bed.rig
        r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(bed.vaultRow(s)), grants = listOf(bed.grantRow(s))))
        r.engine.sync()
    }

    @Test fun aVaultThisPersonSharedWithALinkAgainContactKeepsTheContactsAccess() = runBlocking<Unit> {
        val b = bed()
        val bed = b.bed
        val vaultId = assertIs<AppendOutcome.Appended>(bed.logs.append(null, LogAction.Create("Mine"))).state.vaultId
        bed.rig.now += 1000
        assertIs<AppendOutcome.Appended>(bed.logs.append(vaultId, LogAction.Add(bed.ownerId, "writer")))
        val logLength = bed.logServer.logs.getValue(vaultId).size
        val grant = assertNotNull(bed.logServer.grants[vaultId to bed.ownerId], "the contact's grant")
        b.linkAgain()
        bed.logs.refresh(vaultId, null, null, force = true)
        bed.logsAfterRestart().refresh(vaultId, null, null, force = true)
        assertEquals(logLength, bed.logServer.logs.getValue(vaultId).size, "nothing is appended: no remove of the contact")
        assertEquals(grant, bed.logServer.grants[vaultId to bed.ownerId], "the contact's grant row is as it was")
        // The contact, on their own device, still reads the vault and is asked to accept it.
        bed.owner.refresh(vaultId, null, null, force = true)
        assertIs<Adoption.AskAccept>(bed.owner.adoption(vaultId), "the contact keeps their access")
    }

    @Test fun aVaultTheLinkAgainContactSharedLosesNothingHereAndOpensAfterAFreshLink() = runBlocking<Unit> {
        val b = bed()
        val bed = b.bed
        val r = bed.rig
        val s = bed.share { listOf(bed.row(it, r.id(), "wifi", 7)) }
        b.linkAgain()
        b.served(s)
        bed.logs.refresh(s.vaultId, null, null, force = true)
        val reopened = bed.logsAfterRestart().reopenAdopted(s.vaultId)
        assertTrue(reopened !is Adoption.Refused, "it may wait, but it is not refused at the next unlock: $reopened")
        assertEquals(listOf("wifi"), r.engine.items().filter { it.vaultId == s.vaultId }.map { it.doc.name }, "nothing is dropped from this device")
        assertTrue(r.engine.heldVaults().none { it.vaultId == s.vaultId }, "the vault is not turned into a removed (kept) copy")
        b.linkedAfresh()
        b.served(s)
        assertTrue(r.engine.vaults().any { it.vaultId == s.vaultId }, "it opens after a fresh verified link")
        assertEquals(listOf("wifi"), r.engine.items().filter { it.vaultId == s.vaultId }.map { it.doc.name })
    }

    @Test fun entriesTheLinkAgainContactSignedShowAsUnconfirmedNeverDropped() = runBlocking<Unit> {
        val b = bed()
        val bed = b.bed
        val s = bed.share()
        val signedByOwner = bed.logServer.logs.getValue(s.vaultId).size
        b.linkAgain()
        b.served(s)
        bed.logs.refresh(s.vaultId, null, null, force = true)
        assertTrue(bed.logs.status(s.vaultId) !is VaultLogStatus.Failed, "the owner's entries still verify: ${bed.logs.status(s.vaultId)}")
        assertEquals(signedByOwner, bed.logServer.logs.getValue(s.vaultId).size, "every entry the owner signed is still there")
        // What names them: no contact label (the app shows an unconfirmed person), the record itself kept.
        assertNull(bed.contacts[bed.ownerId], "the host does not count the owner as a current contact")
        assertNotNull(b.book.list().firstOrNull { it.record.userId == bed.ownerId }, "the record is kept, never dropped")
    }
}
