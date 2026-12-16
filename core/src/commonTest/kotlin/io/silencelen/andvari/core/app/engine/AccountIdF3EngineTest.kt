package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.onboard.AccountIdRig
import io.silencelen.andvari.core.client.onboard.KemSpy
import io.silencelen.andvari.core.client.onboard.KeysAccountIdTestSeam as Seam
import io.silencelen.andvari.core.client.onboard.KeysRig
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Over the real app interface: the account ID the person sees is the short form of F3 over the seed-derived keys (spec
 * 01 §5: "shown as the account ID on the recovery kit and in every notice"; §5.6: "the account ID on the recovery kit and
 * in every notice" is among the places F3 replaces), on the kit page, in the account view after the sign-up and after an
 * unlock, and in the export's `identityFingerprint`; and the app's lock and its sign-out leave no dk alive anywhere.
 *
 * The seed is the one the product derived the identity key from, as the spy provider saw it; the expected ID is made from
 * it outside the product. The old form (`SHA-256(identityPub)` cut to 32 hex) is checked to differ, so the test bites.
 *
 * Test beds, used as they are: `SweepSteps` (`AccountSweepWorld.kt`: sign-up keeping the kit, lock, unlock, sign-out) and
 * `RestoredStopRig` (an app whose server keeps items, for the backup file). Change an assertion only with a written
 * security review.
 */
class AccountIdF3EngineTest {
    private val base = createCryptoProvider()
    private val passphrase = "correct horse battery staple"

    @Test fun theKitPageAndTheAccountViewShowF3_andTheLockAndTheSignOutLeaveNoDk() = runBlocking<Unit> {
        val spy = KemSpy(base)
        val steps = SweepSteps(spy)
        val w = steps.world()
        val (_, kit) = steps.registerKeepingKit(w.app, "h.example", steps.alice)
        val account = assertNotNull(w.app.keeper.established).account
        val expected = AccountIdRig.accountIdOf(base, spy.seedOf(account.identityPub()))
        assertNotEquals(AccountIdRig.oldAccountId(base, account.identityPub()), expected, "the old form and F3 differ for this account")
        assertEquals(expected, kit.accountId, "the kit page shows the short form of F3")
        assertEquals(expected, assertNotNull(w.app.snapshot.account).accountId, "the account view shows the short form of F3")
        val dk = Seam.liveKemPrivateKey(account)

        w.app.lock()
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase)
        assertNull(w.app.keeper.established, "no session is open after the lock")
        assertTrue(KeysRig.allZero(dk), "the lock zeroes the dk")
        assertEquals(emptyList(), spy.liveDks().map { it.mark }, "a dk is alive after the lock")

        assertEquals(VaultUnlockResult.DONE, w.app.unlock(assertNotNull(w.app.snapshot.locked), steps.strong))
        assertEquals(expected, assertNotNull(w.app.snapshot.account).accountId, "the account view after an unlock")
        val dkAgain = Seam.liveKemPrivateKey(assertNotNull(w.app.keeper.established).account)

        steps.signOut(w.app)
        assertNull(w.app.keeper.established, "no session is open after the sign-out")
        assertNull(w.app.snapshot.account)
        assertTrue(KeysRig.allZero(dkAgain), "the sign-out zeroes the dk")
        assertEquals(emptyList(), spy.liveDks().map { it.mark }, "a dk is alive after the sign-out")
    }

    @Test fun theExportsIdentityFingerprintIsTheF3ShortFormTheKitShows() = runBlocking<Unit> {
        val spy = KemSpy(base)
        val e = RestoredStopRig.env(spy)
        val a = e.app
        // The sign-up of RestoredStopRig.signUp, keeping the kit's document.
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), RestoredStopRig.EMAIL, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", RestoredStopRig.STRONG, true)))
        val kitScreen = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kitScreen.kit))
        a.kit.proceedToConfirm(kitScreen.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)

        val account = assertNotNull(a.keeper.established).account
        val expected = AccountIdRig.accountIdOf(base, spy.seedOf(account.identityPub()))
        assertEquals(expected, doc.accountId, "the kit page")

        // Locked and opened again (the kept session's unlock), one item saved, then the backup file.
        a.lock()
        e.unlock()
        val c = assertNotNull(a.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP))
        e.app.answerTheAskForSetup(RestoredStopRig.STRONG)
        val file = assertNotNull(c.backupFile(passphrase, passphrase), "the backup file is made")
        c.closeExport()
        val payload = Backup.open(base, passphrase, file.bytes).payload
        assertEquals(expected, payload.identityFingerprint, "the export's identityFingerprint is the short form of F3")
        assertEquals(doc.accountId, payload.identityFingerprint, "the export names the account as its kit does")
    }
}
