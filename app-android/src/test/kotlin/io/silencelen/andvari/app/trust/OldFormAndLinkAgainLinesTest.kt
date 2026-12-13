package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/**
 * On the phone: a vault shared in the older grant form says its own line, and an addition refused because the contact
 * must be connected again says so, never the line that promises a tap.
 */
class OldFormAndLinkAgainLinesTest {
    private val oldSealLong =
        "andvari can't open this shared vault: it was shared with you by an early test version of andvari, in a form this version no longer reads. The owner still has everything in it. Ask them to share it with you again."
    private val linkAgainFull = "Connect with this person again first: andvari can't confirm their keys any more."
    private val needsNewerFull = "Update andvari first: this person uses something this version of andvari can't check yet."

    @Test fun anOldFormVaultRowSaysItsOwnLine() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        val vault = assertNotNull(app.script.oldFormVaultShared("Garden"))
        val row = assertNotNull(app.snapshot.account).vaults.single { it.vaultId == vault.vaultId }
        assertEquals(VaultLogState.OLD_SEAL, row.log)
        assertEquals(oldSealLong, logStateLine(row)?.shown())
        assertEquals(oldSealLong, OutcomeWords.vaultLogState(VaultLogState.OLD_SEAL)?.shown())
    }

    @Test fun anAdditionToALinkAgainContactSaysConnectAgain() {
        val shown = assertNotNull(UiText.forResult(VaultActionResult.LINK_AGAIN, 30)).shown()
        assertEquals(linkAgainFull, shown)
        assertFalse("Confirm them in People first" in shown)
    }

    @Test fun anAdditionToANeedsNewerContactSaysUpdateFirst() {
        val shown = assertNotNull(UiText.forResult(VaultActionResult.NEEDS_NEWER, 30)).shown()
        assertEquals(needsNewerFull, shown)
        assertFalse("Confirm them in People first" in shown)
    }
}
