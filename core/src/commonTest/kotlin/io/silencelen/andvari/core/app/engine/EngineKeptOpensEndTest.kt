package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Over the real engine: the record of each kept form's open lives in the open vault's content only, and a lock, a
 * sign-out and a sign-in to another account each wipe every record with the key of their digests.
 */
class EngineKeptOpensEndTest {
    private enum class End { LOCK, SIGN_OUT, ANOTHER_ACCOUNT }

    private suspend fun RestoredStopRig.Env.signOut() =
        assertEquals(PlainResult.DONE, app.signOutConfirmed(assertNotNull(app.signOutCheck())))

    /** Another account signed up on this device, through the screens: its vault is open. */
    private suspend fun RestoredStopRig.Env.signUpAnother() = with(RestoredStopRig) {
        val a = app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        if (a.snapshot.entry is EntryScreen.TrustGate) assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "bob@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Bob", STRONG, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private fun wipedAt(how: End) = runBlocking<Unit> {
        val env = RestoredStopRig.env(createCryptoProvider())
        with(RestoredStopRig) { env.signUp() }
        val c = assertIs<EngineVaultContent>(env.app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, RestoredStopRig.login("Bank"), null))
        val id = c.state.items.single { it.name == "Bank" }.itemId
        assertEquals(setOf(SecretField.PASSWORD), assertNotNull(c.keptLoginForm(id)).keptFields)
        assertEquals(1, c.keptOpensHeld, "the open is recorded")
        assertTrue(c.keptKeyHeld)
        when (how) {
            End.LOCK -> env.app.lock()
            End.SIGN_OUT -> env.signOut()
            End.ANOTHER_ACCOUNT -> {
                env.signOut()
                env.signUpAnother()
            }
        }
        assertEquals(0, c.keptOpensHeld, "after the $how no record is held")
        assertFalse(c.keptKeyHeld, "after the $how the key of the digests is gone")
    }

    @Test fun aLockWipesTheRecordsOfKeptOpens() = wipedAt(End.LOCK)

    @Test fun aSignOutWipesTheRecordsOfKeptOpens() = wipedAt(End.SIGN_OUT)

    @Test fun aSignInToAnotherAccountWipesTheRecordsOfKeptOpens() = wipedAt(End.ANOTHER_ACCOUNT)
}
