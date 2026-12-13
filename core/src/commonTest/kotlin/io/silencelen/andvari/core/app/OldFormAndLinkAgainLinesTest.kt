package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.link.ContactWords
import io.silencelen.andvari.core.iphone.IphoneOutcomeWords
import io.silencelen.andvari.core.iphone.IphoneSentences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The lines of a vault shared in the older grant form, of a held addition in that form let go (known not made, and may
 * have reached the server), and of an addition refused because the contact must be connected again or andvari updated
 * first: byte for byte in the shared code and on the iPhone, and never the line that promises a tap.
 */
class OldFormAndLinkAgainLinesTest {
    private val oldSealLong =
        "andvari can't open this shared vault: it was shared with you by an early test version of andvari, in a form this version no longer reads. The owner still has everything in it. Ask them to share it with you again."
    private val oldFormNotMade =
        "Your addition to Family wasn't sent: you made it in an early test version of andvari, in a form this version no longer sends. Nothing in Family changed, and the person wasn't added. Add them again now to share it with them."
    private val oldFormMayHaveReached =
        "Your addition to Family wasn't sent: you made it in an early test version of andvari, in a form this version no longer sends. An earlier try may have reached the server, so the person may already be added, but in that older form, which they can't open. If they were added, they'll show in Family's members: remove them, then add them again. Its items haven't changed."
    private val linkAgainFull = "Connect with this person again first: andvari can't confirm their keys any more."
    private val linkAgainShort = "connect with this person again first: their keys can't be confirmed any more"
    private val needsNewerFull = "Update andvari first: this person uses something this version of andvari can't check yet."
    private val needsNewerShort = "update andvari first: this version can't check this person yet"
    private val untrue = "Confirm them in People first"

    @Test fun anOldFormVaultRowSaysItsOwnLineWithNoName() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        val vault = assertNotNull(app.script.oldFormVaultShared("Garden"))
        val row = assertNotNull(app.snapshot.account).vaults.single { it.vaultId == vault.vaultId }
        assertEquals(VaultLogState.OLD_SEAL, row.log)
        assertNull(row.name)
        assertEquals(oldSealLong, assertNotNull(row.log.sentence).english)
        assertEquals(oldSealLong, IphoneSentences.vaultLogState(VaultLogState.OLD_SEAL)?.shown())
    }

    @Test fun aHeldOldFormAdditionLetGoSaysWhetherItIsKnownNotMade() {
        assertEquals(oldFormNotMade, CopyLine.of(CopyKey.WAITING_FOUND_OLD_FORM_NOT_MADE, "Family").english)
        assertEquals(oldFormMayHaveReached, CopyLine.of(CopyKey.WAITING_FOUND_OLD_FORM, "Family").english)
    }

    @Test fun anAdditionToALinkAgainContactSaysConnectAgainAndNeverConfirm() {
        assertEquals(linkAgainFull, ContactWords.PICK_LINK_AGAIN)
        assertNull(VaultActionResult.LINK_AGAIN.sentence)
        assertNull(VaultActionResult.LINK_AGAIN.trouble)
        assertEquals(linkAgainFull, IphoneOutcomeWords.words[VaultActionResult.LINK_AGAIN])
        assertEquals(linkAgainShort, IphoneOutcomeWords.refusals[VaultActionResult.LINK_AGAIN])
        assertFalse(untrue in assertNotNull(IphoneOutcomeWords.words[VaultActionResult.LINK_AGAIN]))
    }

    @Test fun anAdditionToANeedsNewerContactSaysUpdateAndNeverConfirm() {
        assertEquals(needsNewerFull, ContactWords.PICK_NEEDS_NEWER)
        assertNull(VaultActionResult.NEEDS_NEWER.sentence)
        assertNull(VaultActionResult.NEEDS_NEWER.trouble)
        assertEquals(needsNewerFull, IphoneOutcomeWords.words[VaultActionResult.NEEDS_NEWER])
        assertEquals(needsNewerShort, IphoneOutcomeWords.refusals[VaultActionResult.NEEDS_NEWER])
        assertFalse(untrue in assertNotNull(IphoneOutcomeWords.words[VaultActionResult.NEEDS_NEWER]))
        assertFalse(untrue in assertNotNull(IphoneOutcomeWords.refusals[VaultActionResult.NEEDS_NEWER]))
    }
}
