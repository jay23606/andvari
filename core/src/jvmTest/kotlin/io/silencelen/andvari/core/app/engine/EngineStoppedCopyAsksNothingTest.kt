package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.*
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cardReadCarriedNothing
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cardReadFirst
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.items.BellLink
import io.silencelen.andvari.core.client.items.BellSocket
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.runBlocking
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import kotlin.coroutines.Continuation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A copy stopped at a jump of its server's change counter sends that server nothing but the routes allowed by name:
 * the read of the account's keys, the read of the recovery requests, the renewing of the
 * session's tokens, the logout and the session's end; and, as the one exception by name, the Cancel of a request for the
 * operator's help, which sends the cancelling and reads the list again. Over the real
 * engine and a server that records every route asked.
 *
 * The walk drives every intent of the computer's app interface, and of every interface it hands out, over a stopped
 * copy; the methods of those interfaces are counted by reflection against the walk's own table, both ways, so that a
 * new intent fails here until it is walked. Its twin drives the same table over a copy that is not stopped and shows
 * that the walk reaches the routes. JVM only: it uses Java reflection.
 */
class EngineStoppedCopyAsksNothingTest {
    private val crypto = createCryptoProvider()
    private val strong = RestoredStopRig.STRONG

    private val allowed = setOf(WireRoute.ACCOUNT_KEYS, WireRoute.ACCOUNT_RECOVERY_REQUESTS, WireRoute.REFRESH, WireRoute.LOGOUT, WireRoute.END_SESSION)

    /** The one intent a stopped copy still sends beyond the reads: the Cancel of a request for the operator's help. */
    private val cancel = "RecoveryApi.cancelRecoveryRequest/1"

    /** What the Cancel sends, in its order: the cancelling, then the list read again. */
    private val cancelSends = listOf(WireRoute.RECOVERY_REQUEST_VETO, WireRoute.ACCOUNT_RECOVERY_REQUESTS)

    private val ticket = """{"ticket":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","expiresInSeconds":30}"""

    /** The server's answer to a link made now for thirty minutes. */
    private fun linkMade(e: RestoredStopRig.Env) = """{"expiresAt":${e.instance.now + 30 * 60_000L},"ttlMs":${30 * 60_000L}}"""

    private fun transportOf(e: RestoredStopRig.Env): BearerTransport = e.app.engine.transport as BearerTransport

    private fun requestListed(now: Long) =
        """[{"requestId":"AAAAAAAAAAAAAAAAAAAAAA","state":"holding","createdAt":${now - 2_000},"verifiedAt":${now - 1_000},"holdEndsAt":${now - 1_000 + 7L * 86_400_000L},"platform":"ios"}]"""

    // ---- stand-ins for the arguments of a screen that is not on show ----

    private val unsafe: sun.misc.Unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").let {
        it.isAccessible = true
        it.get(null) as sun.misc.Unsafe
    }

    /** An object of [c] that no screen showed: the engine finds it is not the one on show. */
    private fun stand(c: Class<*>): Any = when {
        c.isEnum -> c.enumConstants[0]
        c.isInterface -> Proxy.newProxyInstance(c.classLoader, arrayOf(c)) { _, _, _ -> null }
        else -> unsafe.allocateInstance(c)
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T : Any> any(): T = stand(T::class.java) as T

    // ---- the interfaces walked, by reflection ----

    private val handedOutToo = listOf(FastUnlock::class.java, UnlockForFilling::class.java, WaitingChanges::class.java, MoveNotes::class.java, AskAgainApi::class.java, FillOnePick::class.java)

    /** The computer's app interface and every interface of the app package that one of its members hands out. */
    internal fun interfaces(): List<Class<*>> {
        val out = LinkedHashSet<Class<*>>()
        fun add(c: Class<*>) {
            if (!c.isInterface || !c.name.startsWith("io.silencelen.andvari.core.app") || !out.add(c)) return
            c.interfaces.forEach(::add)
            for (m in c.declaredMethods) if (!Modifier.isStatic(m.modifiers)) add(m.returnType)
        }
        add(DesktopAppApi::class.java)
        handedOutToo.forEach(::add)
        return out.toList()
    }

    private fun Method.key(on: Class<*>): String {
        val n = parameterTypes.size - if (parameterTypes.lastOrNull() == Continuation::class.java) 1 else 0
        return "${on.simpleName}.$name/$n"
    }

    private fun Method.suspends(): Boolean = parameterTypes.lastOrNull() == Continuation::class.java

    internal fun methods(): Map<String, Method> = interfaces().flatMap { c ->
        c.declaredMethods.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.map { it.key(c) to it }
    }.toMap()

    // ---- the walk ----

    private class Step(val key: String, val routes: List<WireRoute>, val result: Any?, val threw: Throwable?)

    /**
     * What the walk's "try the opening again" saw: its [result], whether the check it was given said the copy cannot be
     * opened ([unopenable], null where there was no check), and whether the open vault, the check and the copy at rest
     * with its mark stayed as they were (nothing deleted).
     */
    internal data class TryAgainStep(val result: PlainResult, val unopenable: Boolean?, val leftAsItWas: Boolean)

    /** Over an open stopped copy: the check carries no flag, so the act answers STALE and leaves everything as it was. */
    internal val tryAgainOverAnOpenCopy = TryAgainStep(PlainResult.STALE, unopenable = false, leftAsItWas = true)

    private fun table(e: RestoredStopRig.Env): LinkedHashMap<String, suspend () -> Any?> =
        table(e.app as DesktopAppApi, e.instance.now, e.server.origin, account = { e.account() }, atRest = { atRest(e) })

    /**
     * The account's copy at rest as the walk compares it: the file (the same object while it is not deleted and made
     * again), its mark of a stop, and what was deleted so far.
     */
    internal fun atRest(e: RestoredStopRig.Env): Any? {
        val name = e.cacheName()
        val cache = e.files.caches[name]
        return Triple(cache, cache?.clientState(ItemStore.RESTORED_STOP), e.files.deleted.toList())
    }

    /**
     * Every intent of [a], by its key, in the order walked: the sign-out and the end of the app come last. [now] is the
     * server's clock, [origin] the server's address, [account] the account open (as origin and user id), [strong] its
     * master password, [atRest] the copy at rest as the caller reads it (null where it reads none). The one table: the
     * stand-in's walk drives it too.
     */
    internal fun table(
        a: DesktopAppApi, now: Long, origin: String, account: () -> Pair<String, String>, strong: String = this.strong,
        atRest: () -> Any? = { null },
    ): LinkedHashMap<String, suspend () -> Any?> {
        val t = LinkedHashMap<String, suspend () -> Any?>()
        fun w(key: String, f: suspend () -> Any?) {
            check(key !in t) { "walked twice: $key" }
            t[key] = f
        }
        fun acc() = a.snapshot.account
        fun c(): VaultContent = a.content ?: any()
        fun bank(): String = a.content?.state?.items?.firstOrNull()?.itemId ?: "AAAAAAAAAAAAAAAAAAAAAA"
        fun vaultId(): String = a.content?.vaultsForNewItems()?.firstOrNull()?.vaultId ?: "AAAAAAAAAAAAAAAAAAAAAA"
        fun vault(): SharedVaultRow = acc()?.vaults?.firstOrNull() ?: any()
        fun requestRow(): RecoveryRequestRow =
            acc()?.prompts?.filterIsInstance<AccountPrompt.RecoveryRequest>()?.firstOrNull()?.requests?.firstOrNull() ?: acc()?.recovery?.requests?.firstOrNull() ?: any()
        fun device(): DeviceRow = acc()?.devices?.devices?.firstOrNull() ?: any()
        fun locked(): LockedScreen = a.snapshot.locked ?: any()

        // VaultContent: the content's own halt holds most of it; the walk shows nothing else leaves either.
        w("VaultContent.getState/0") { c().state }
        w("VaultContent.getStates/0") { c().states }
        w("VaultContent.observe/1") { c().observe { }.close() }
        w("VaultContent.setQuery/1") { c().setQuery("Bank") }
        w("VaultContent.itemDetail/1") { c().itemDetail(bank()) }
        w("VaultContent.revealSecret/2") { c().revealSecret(bank(), SecretField.PASSWORD) }
        w("VaultContent.keptLoginForm/1") { c().keptLoginForm(bank()) }
        w("VaultContent.keptCardForm/1") { c().keptCardForm(bank()) }
        w("VaultContent.keptNoteForm/1") { c().keptNoteForm(bank()) }
        w("VaultContent.passkeyForSigning/2") { c().passkeyForSigning(bank(), "Y3JlZGVudGlhbA") }
        w("VaultContent.passwordHistory/1") { c().passwordHistory(bank()) }
        w("VaultContent.previousPassword/2") { c().previousPassword(bank(), 0) }
        w("VaultContent.oneTimeCode/1") { c().oneTimeCode(bank()) }
        w("VaultContent.generatePassword/1") { c().generatePassword(GeneratorSettings(20, true, true, true, true, false)) }
        w("VaultContent.saveLogin/3") { c().saveLogin(null, RestoredStopRig.login("Walked"), null) }
        w("VaultContent.removePasskey/1") { c().removePasskey(bank()) }
        w("VaultContent.savePasskey/3") {
            c().savePasskey(
                io.silencelen.andvari.core.client.PasskeyRecord(
                    credentialId = "Y3JlZGVudGlhbA", rpId = "bank.test", userHandle = "dXNlcg", userName = "walker",
                    alg = -7, privateKey = "S0VZ", createdAt = now,
                ),
                "https://bank.test/",
                mustReachServer = true,
            )
        }
        w("VaultContent.saveCard/3") { c().saveCard(null, any(), null) }
        w("VaultContent.cardNumberWarning/1") { c().cardNumberWarning("4111111111111111") }
        w("VaultContent.saveNote/3") { c().saveNote(null, any(), null) }
        w("VaultContent.vaultsForNewItems/0") { c().vaultsForNewItems() }
        w("VaultContent.vaultName/1") { c().vaultName(vaultId()) }
        w("VaultContent.dismissVaultNotice/1") { c().dismissVaultNotice("x") }
        w("VaultContent.attachmentLimits/0") { c().attachmentLimits() }
        w("VaultContent.openAttachmentDraft/1") { c().openAttachmentDraft(bank()) }
        w("VaultContent.addAttachment/2") { c().addAttachment("a.txt", byteArrayOf(1, 2, 3)) }
        w("VaultContent.removeAttachment/1") { c().removeAttachment("AAAAAAAAAAAAAAAAAAAAAA") }
        w("VaultContent.closeAttachmentDraft/0") { c().closeAttachmentDraft() }
        w("VaultContent.editorUnsaved/1") { c().editorUnsaved(true) }
        w("VaultContent.readAttachment/2") { c().readAttachment(bank(), "AAAAAAAAAAAAAAAAAAAAAA") }
        w("VaultContent.openTrash/0") { c().openTrash() }
        w("VaultContent.restoreFromTrash/1") { c().restoreFromTrash(bank()) }
        w("VaultContent.purgeFromTrash/1") { c().purgeFromTrash(bank()) }
        w("VaultContent.closeTrash/0") { c().closeTrash() }
        w("VaultContent.openDeletedVaults/0") { c().openDeletedVaults() }
        w("VaultContent.closeDeletedVaults/0") { c().closeDeletedVaults() }
        w("VaultContent.openItemHistory/1") { c().openItemHistory(bank()) }
        w("VaultContent.historyPassword/2") { c().historyPassword(bank(), 1) }
        w("VaultContent.restoreItemVersion/2") { c().restoreItemVersion(bank(), 1) }
        w("VaultContent.closeItemHistory/0") { c().closeItemHistory() }
        w("VaultContent.moveTargets/1") { c().moveTargets(bank()) }
        w("VaultContent.canMoveOut/1") { c().canMoveOut(bank()) }
        w("VaultContent.cancelMove/1") { c().cancelMove(bank()) }
        w("VaultContent.moveOrCopyItem/3") { c().moveOrCopyItem(bank(), "AAAAAAAAAAAAAAAAAAAAAA", false) }
        w("VaultContent.moveOrCopyItemWithId/3") { c().moveOrCopyItemWithId(bank(), "AAAAAAAAAAAAAAAAAAAAAA", false) }
        w("VaultContent.saveVaultItemsToPersonal/1") { c().saveVaultItemsToPersonal("AAAAAAAAAAAAAAAAAAAAAA") }
        w("VaultContent.bringHeldItemsInto/3") { c().bringHeldItemsInto("AAAAAAAAAAAAAAAAAAAAAA", vaultId(), emptyList()) }
        w("VaultContent.spaceForMoveEverything/3") { c().spaceForMoveEverything(vaultId(), null, emptyList()) }
        w("VaultContent.heldItems/1") { c().heldItems("AAAAAAAAAAAAAAAAAAAAAA") }
        w("VaultContent.removeFromDevice/1") { c().removeFromDevice("AAAAAAAAAAAAAAAAAAAAAA") }
        w("VaultContent.renameSharedVault/2") { c().renameSharedVault("AAAAAAAAAAAAAAAAAAAAAA", "Renamed") }
        w("VaultContent.itemHealth/0") { c().itemHealth() }
        w("VaultContent.loginAges/0") { c().loginAges() }
        w("VaultContent.cardExpiry/1") { c().cardExpiry(bank()) }
        w("VaultContent.cardBrandOf/1") { c().cardBrandOf("4111111111111111") }
        w("VaultContent.openHealth/0") { c().openHealth() }
        w("VaultContent.refreshHealth/0") { c().refreshHealth() }
        w("VaultContent.setHealthShowSnoozed/1") { c().setHealthShowSnoozed(true) }
        w("VaultContent.dismissHealthMessage/0") { c().dismissHealthMessage() }
        w("VaultContent.checkBreaches/0") { c().checkBreaches() }
        w("VaultContent.mergeDuplicates/1") { c().mergeDuplicates("x") }
        w("VaultContent.keepDuplicate/2") { c().keepDuplicate("x", bank()) }
        w("VaultContent.markNotDuplicates/1") { c().markNotDuplicates("x") }
        w("VaultContent.restoreDuplicates/1") { c().restoreDuplicates("x") }
        w("VaultContent.startCheckRun/1") { c().startCheckRun(false) }
        w("VaultContent.checkLogin/1") { c().checkLogin(bank()) }
        w("VaultContent.skipCheck/0") { c().skipCheck() }
        w("VaultContent.recordCheck/2") { c().recordCheck(bank(), "changed") }
        w("VaultContent.stopCheckRun/0") { c().stopCheckRun() }
        w("VaultContent.unsnoozeLogin/1") { c().unsnoozeLogin(bank()) }
        w("VaultContent.trashGoneLogin/0") { c().trashGoneLogin() }
        w("VaultContent.keepGoneLogin/0") { c().keepGoneLogin() }
        w("VaultContent.answerBadOffer/1") { c().answerBadOffer(false) }
        w("VaultContent.closeHealth/0") { c().closeHealth() }
        w("VaultContent.importCsv/1") { c().importCsv("name,url,username,password\nImported,https://i.test,me,pw\n".encodeToByteArray()) }
        w("VaultContent.setImportVault/1") { c().setImportVault(vaultId()) }
        w("VaultContent.confirmImport/0") { c().confirmImport() }
        w("VaultContent.closeImport/0") { c().closeImport() }
        w("VaultContent.openExport/1") { c().openExport(ExportKind.BACKUP) }
        w("VaultContent.setExportVault/2") { c().setExportVault(vaultId(), true) }
        w("VaultContent.setExportAttachments/1") { c().setExportAttachments(true) }
        w("VaultContent.backupFile/2") { c().backupFile("correct horse battery staple", "correct horse battery staple") }
        w("VaultContent.backupFileChars/2") { c().backupFileChars("correct horse battery staple".toCharArray(), "correct horse battery staple".toCharArray()) }
        w("VaultContent.backupInto/3") { c().backupInto("correct horse battery staple".toCharArray(), "correct horse battery staple".toCharArray(), any()) }
        w("VaultContent.csvFile/2") { c().csvFile(true, true) }
        w("VaultContent.exportSaved/2") { c().exportSaved("backup.andvari", "Downloads") }
        w("VaultContent.exportNotSaved/1") { c().exportNotSaved(false) }
        w("VaultContent.closeExport/0") { c().closeExport() }
        w("VaultContent.fillLogins/1") { c().fillLogins(listOf("bank.test")) }
        w("VaultContent.fillMatches/2") { c().fillMatches(bank(), listOf("bank.test")) }
        w("VaultContent.fillCredential/1") { c().fillCredential(bank()) }
        w("VaultContent.fillCards/0") { c().fillCards() }
        w("VaultContent.fillCardField/2") { c().fillCardField(bank(), "number") }
        w("VaultContent.fillCredentialUnrecorded/1") { c().fillCredentialUnrecorded(bank()) }
        w("VaultContent.fillCardFieldUnrecorded/2") { c().fillCardFieldUnrecorded(bank(), "number") }
        w("VaultContent.recordFillPicked/1") { c().recordFillPicked(bank()) }
        w("VaultContent.recordFillPickedAt/2") { c().recordFillPickedAt(bank(), now) }
        w("VaultContent.markVaultClosedForWriting/2") { c().markVaultClosedForWriting("AAAAAAAAAAAAAAAAAAAAAA", null) }
        w("VaultContent.credentialIdentities/0") { c().credentialIdentities() }
        w("VaultContent.offerablePasskeys/1") { c().offerablePasskeys(null) }
        w("VaultContent.passkeyIdentities/0") { c().passkeyIdentities() }
        w("VaultContent.passkeyExcludes/1") { c().passkeyExcludes("bank.test") }
        w("VaultContent.readSaveQueue/0") { c().readSaveQueue() }
        w("VaultContent.pendingSavePassword/1") { c().pendingSavePassword("x") }
        w("VaultContent.confirmPendingSave/1") { c().confirmPendingSave("x") }
        w("VaultContent.discardPendingSave/1") { c().discardPendingSave("x") }
        w("VaultContent.undoAppliedSave/1") { c().undoAppliedSave("x") }
        w("VaultContent.undoAllAppliedSaves/0") { c().undoAllAppliedSaves() }
        w("VaultContent.dismissAppliedSaves/0") { c().dismissAppliedSaves() }
        w("VaultContent.keptSavesWaiting/0") { c().keptSavesWaiting() }
        w("VaultContent.movesWaiting/0") { c().movesWaiting() }
        w("VaultContent.dismissError/0") { c().dismissError() }
        w("VaultContent.dismissNotice/0") { c().dismissNotice() }
        w("VaultContent.noticeShown/1") { c().noticeShown(c().state.noticeToken ?: 0L) }
        w("VaultContent.refresh/0") { c().refresh() }
        w("VaultContent.syncQuietly/0") { c().syncQuietly() }
        w("VaultContent.deleteItem/1") { c().deleteItem(bank()) }

        // EntryApi: the signed-out journey; nothing of it is on show over an open account.
        val en = a.entry
        w("EntryApi.back/0") { en.back() }
        w("EntryApi.openInviteEntry/1") { en.openInviteEntry(any()) }
        w("EntryApi.createAccountOnAndvari/1") { en.createAccountOnAndvari(any()) }
        w("EntryApi.dismissNotice/1") { en.dismissNotice(any()) }
        w("EntryApi.removeHeldOperatorAccount/1") { en.removeHeldOperatorAccount(any()) }
        w("EntryApi.openOwnServer/1") { en.openOwnServer(any()) }
        w("EntryApi.openSignIn/1") { en.openSignIn(any()) }
        w("EntryApi.resumeOperatorHelp/1") { en.resumeOperatorHelp(any()) }
        w("EntryApi.submitInvite/3") { en.submitInvite(any(), "x", PayloadSource.PASTED) }
        w("EntryApi.joinFromInvite/1") { en.joinFromInvite(any()) }
        w("EntryApi.signInFromInvite/1") { en.signInFromInvite(any()) }
        w("EntryApi.signInWhereInvited/1") { en.signInWhereInvited(any()) }
        w("EntryApi.submitServerAddress/2") { en.submitServerAddress(any(), "h.example") }
        w("EntryApi.createAccountHere/1") { en.createAccountHere(any()) }
        w("EntryApi.signInHere/1") { en.signInHere(any()) }
        w("EntryApi.confirmTrustGate/1") { en.confirmTrustGate(any()) }
        w("EntryApi.declineTrustGate/1") { en.declineTrustGate(any()) }
        w("EntryApi.startSignUp/3") { en.startSignUp(any(), "x@example.com", true) }
        w("EntryApi.verifySignUpCode/2") { en.verifySignUpCode(any(), "482915") }
        w("EntryApi.resendSignUpCode/1") { en.resendSignUpCode(any()) }
        w("EntryApi.reviewOperatorRecovery/1") { en.reviewOperatorRecovery(any()) }
        w("EntryApi.acceptOperatorRecovery/2") { en.acceptOperatorRecovery(any(), true) }
        w("EntryApi.keepRecoveryPrivate/1") { en.keepRecoveryPrivate(any()) }
        w("EntryApi.chooseOnlyMe/1") { en.chooseOnlyMe(any()) }
        w("EntryApi.createAccount/2") { en.createAccount(any(), NewAccountInput("", "X", strong, true)) }
        w("EntryApi.retryServerSetup/2") { en.retryServerSetup(any(), strong) }
        w("EntryApi.finishServerSetup/1") { en.finishServerSetup(any()) }
        w("EntryApi.openLinkDevice/1") { en.openLinkDevice(any()) }
        w("EntryApi.openPasswordSignIn/1") { en.openPasswordSignIn(any()) }
        w("EntryApi.openForgot/1") { en.openForgot(any()) }
        w("EntryApi.choosePublicInstance/1") { en.choosePublicInstance(any()) }
        w("EntryApi.chooseOwnServer/2") { en.chooseOwnServer(any(), origin) }
        w("EntryApi.submitSignIn/3") { en.submitSignIn(any(), RestoredStopRig.EMAIL, strong) }
        w("EntryApi.submitSignInCode/2") { en.submitSignInCode(any(), "123456") }
        w("EntryApi.linkInstead/1") { en.linkInstead(any()) }
        w("EntryApi.submitDeviceLink/3") { en.submitDeviceLink(any(), "x", PayloadSource.PASTED) }
        w("EntryApi.submitLinkPassword/2") { en.submitLinkPassword(any(), strong) }
        w("EntryApi.submitLinkCode/2") { en.submitLinkCode(any(), "123456") }
        w("EntryApi.dismissLinkDevice/1") { en.dismissLinkDevice(any()) }
        w("EntryApi.openKitEntry/1") { en.openKitEntry(any()) }
        w("EntryApi.openAskOperator/1") { en.openAskOperator(any()) }
        w("EntryApi.submitKit/3") { en.submitKit(any(), "x", PayloadSource.PASTED) }
        w("EntryApi.submitTypedKit/4") { en.submitTypedKit(any(), RestoredStopRig.EMAIL, "h.example", "x") }
        w("EntryApi.confirmKitRecovery/1") { en.confirmKitRecovery(any()) }
        w("EntryApi.recoverAtNamedAddress/1") { en.recoverAtNamedAddress(any()) }
        w("EntryApi.chooseReplacementPassword/2") { en.chooseReplacementPassword(any(), strong) }
        w("EntryApi.requestOperatorHelp/2") { en.requestOperatorHelp(any(), RestoredStopRig.EMAIL) }
        w("EntryApi.requestOperatorHelpWithValue/3") { en.requestOperatorHelpWithValue(any(), RestoredStopRig.EMAIL, "x") }
        w("EntryApi.openMailboxValue/1") { en.openMailboxValue(any()) }
        w("EntryApi.verifyOperatorHelp/2") { en.verifyOperatorHelp(any(), "123456") }
        w("EntryApi.refreshOperatorHelp/1") { en.refreshOperatorHelp(any()) }
        w("EntryApi.acceptRecoveredAccount/1") { en.acceptRecoveredAccount(any()) }
        w("EntryApi.rejectRecoveredAccount/1") { en.rejectRecoveredAccount(any()) }
        w("EntryApi.recoveredAccountNotNow/1") { en.recoveredAccountNotNow(any()) }
        w("EntryApi.abandonOperatorHelp/1") { en.abandonOperatorHelp(any()) }
        w("EntryApi.askToForgetEarlierAccount/1") { en.askToForgetEarlierAccount(any()) }
        w("EntryApi.keepEarlierAccount/1") { en.keepEarlierAccount(any()) }
        w("EntryApi.forgetEarlierAccount/1") { en.forgetEarlierAccount(any()) }
        w("EntryApi.startOver/0") { en.startOver() }

        // KitApi: no kit on show over an open account.
        w("KitApi.kitDocument/1") { a.kit.kitDocument(acc()?.kit ?: any()) }
        w("KitApi.proceedToConfirm/1") { a.kit.proceedToConfirm(acc()?.kit ?: any()) }
        w("KitApi.showKitAgain/1") { a.kit.showKitAgain(acc()?.kit ?: any()) }
        w("KitApi.confirmKit/2") { a.kit.confirmKit(acc()?.kit ?: any(), emptyList()) }
        w("KitApi.retryKit/2") { a.kit.retryKit(acc()?.kit ?: any(), strong) }
        w("KitApi.setKitAside/1") { a.kit.setKitAside(acc()?.kit ?: any()) }
        w("KitApi.resumeHeldKit/0") { a.kit.resumeHeldKit() }

        // InstanceApi: a move or a change of kind is not on show; forgetting the server is the person's own end.
        val ins = a.instance
        w("InstanceApi.followMove/1") { ins.followMove(any()) }
        w("InstanceApi.finishMove/1") { ins.finishMove(any()) }
        w("InstanceApi.forgetServerAtNewAddress/1") { ins.forgetServerAtNewAddress(any()) }
        w("InstanceApi.forgetServerAtNewAddressCheck/1") { ins.forgetServerAtNewAddressCheck(any()) }
        w("InstanceApi.forgetServerAtNewAddressConfirmed/1") { ins.forgetServerAtNewAddressConfirmed(any()) }
        w("InstanceApi.acceptKindChange/1") { ins.acceptKindChange(any()) }
        w("InstanceApi.kindChangeNotNow/1") { ins.kindChangeNotNow(any()) }
        w("InstanceApi.forgetServer/1") { ins.forgetServer(any()) }
        w("InstanceApi.forgetServerCheck/1") { ins.forgetServerCheck(a.snapshot.instance ?: any()) }
        w("InstanceApi.forgetServerConfirmed/1") { ins.forgetServerConfirmed(any()) }

        // ContactsApi: the page on show since before the stop.
        val co = a.contacts
        w("ContactsApi.reviewPeople/1") { co.reviewPeople(acc()?.contacts ?: any()) }
        w("ContactsApi.removeContact/1") { co.removeContact(acc()?.contacts?.contacts?.firstOrNull() ?: any()) }
        w("ContactsApi.useOnThisDevice/1") { co.useOnThisDevice(acc()?.prompts?.filterIsInstance<AccountPrompt.NewPerson>()?.firstOrNull() ?: any()) }
        w("ContactsApi.dontUseOnThisDevice/1") { co.dontUseOnThisDevice(any()) }
        w("ContactsApi.confirmOnThisDevice/1") { co.confirmOnThisDevice(acc()?.contacts?.contacts?.firstOrNull() ?: any()) }
        w("ContactsApi.usePeople/2") { co.usePeople(acc()?.prompts?.filterIsInstance<AccountPrompt.PeopleList>()?.firstOrNull() ?: any(), emptyList()) }
        w("ContactsApi.peopleLater/1") { co.peopleLater(any()) }
        w("ContactsApi.openCompare/1") { co.openCompare(acc()?.contacts?.contacts?.firstOrNull() ?: any()) }
        w("ContactsApi.openCompareForNewKey/1") { co.openCompareForNewKey(acc()?.prompts?.filterIsInstance<AccountPrompt.KeyChanged>()?.firstOrNull() ?: any()) }
        w("ContactsApi.openCompareForIncoming/1") { co.openCompareForIncoming(acc()?.prompts?.filterIsInstance<AccountPrompt.IncomingVault>()?.firstOrNull() ?: any()) }
        w("ContactsApi.submitComparison/2") { co.submitComparison((acc()?.comparing as? CompareScreen.Ready) ?: any(), "123456") }
        w("ContactsApi.closeCompare/0") { co.closeCompare() }
        w("ContactsApi.openContacts/0") { co.openContacts() }
        w("ContactsApi.closeContacts/0") { co.closeContacts() }

        // LinksApi: the page on show since before the stop, with the invitation made then.
        val li = a.links
        w("LinksApi.linkToShare/1") { li.linkToShare(acc()?.links?.links?.firstOrNull() ?: any()) }
        w("LinksApi.linkTimeLeftMs/1") { li.linkTimeLeftMs(acc()?.links?.links?.firstOrNull() ?: any()) }
        w("LinksApi.createConnectLink/2") { li.createConnectLink(emptyList(), 30) }
        w("LinksApi.createInvitation/1") { li.createInvitation(30) }
        w("LinksApi.revokeLink/1") { li.revokeLink(acc()?.links?.links?.firstOrNull() ?: any()) }
        w("LinksApi.releaseShare/1") { li.releaseShare(any()) }
        w("LinksApi.openInvite/2") { li.openInvite("https://h.example/l#AAAAAAAAAAAAAAAAAAAAAA", PayloadSource.PASTED) }
        w("LinksApi.acknowledgeKeyChange/1") { li.acknowledgeKeyChange(any()) }
        w("LinksApi.connect/1") { li.connect((acc()?.opened as? OpenedInvite.Connect) ?: any()) }
        w("LinksApi.confirmOpenedGate/1") { li.confirmOpenedGate(any()) }
        w("LinksApi.dismissOpened/0") { li.dismissOpened() }
        w("LinksApi.retryConnection/1") { li.retryConnection(acc()?.prompts?.filterIsInstance<AccountPrompt.ConnectionNotMade>()?.firstOrNull() ?: any()) }
        w("LinksApi.dropConnection/1") { li.dropConnection(any()) }
        w("LinksApi.switchInstance/1") { li.switchInstance(any()) }
        w("LinksApi.switchInstanceConfirmed/2") { li.switchInstanceConfirmed(any(), any()) }
        w("LinksApi.ownName/0") { li.ownName() }
        w("LinksApi.setOwnName/1") { li.setOwnName("Alice") }
        w("LinksApi.openLinks/0") { li.openLinks() }
        w("LinksApi.closeLinks/0") { li.closeLinks() }

        // SharedVaultsApi, WaitingChanges, MoveNotes: the vault made before the stop, its members' page on show.
        val sv = a.vaults
        w("SharedVaultsApi.renameVault/2") { sv.renameVault(vault(), "Family 2") }
        // A person this account knows by a link, not yet current on this device (no second account is made for the walk).
        val bob = ContactRow("0c0c0c0c-0000-4000-8000-0000000000b0", "Bob", now, compared = false, currentHere = false, madeOn = "", codesReady = false)
        val bobInMove = MoveMemberRow(bob.userId, PersonName.Contact(bob.label), MemberRole.values().last(), ticked = false, canBeAdded = false)
        // Where no shared vault could be made (the rig's server keeps no vault plane), the screens these intents take are
        // made as a screen would hand them for a vault this account owns: the intent runs, and finds them not on show.
        val family = SharedVaultRow("AAAAAAAAAAAAAAAAAAAAAA", "Family", RoleInVault.OWNER, VaultLogState.VERIFIED, null, null, null,
            false, false, 0L, 0L, false, null, false, true, true, true)
        fun members(): MembersScreen = acc()?.members ?: MembersScreen(family, emptyList(), false, true)
        fun moving(): MoveEverythingScreen = acc()?.moving ?: MoveEverythingScreen(family, false, listOf(bobInMove), false, false, 0, 0, null, true, 0, null, CopyKey.values().first(), null, null)
        w("SharedVaultsApi.addMember/3") { sv.addMember(members(), bob, MemberRole.values().last()) }
        w("SharedVaultsApi.confirmUncomparedShare/1") { sv.confirmUncomparedShare(acc()?.shareWarning ?: any()) }
        w("SharedVaultsApi.cancelUncomparedShare/1") { sv.cancelUncomparedShare(any()) }
        w("SharedVaultsApi.changeRole/2") { sv.changeRole(acc()?.members?.members?.firstOrNull() ?: any(), MemberRole.values().last()) }
        w("SharedVaultsApi.removeMember/1") { sv.removeMember(any()) }
        w("SharedVaultsApi.offerOwnership/1") { sv.offerOwnership(any()) }
        w("SharedVaultsApi.cancelOffer/1") { sv.cancelOffer(vault()) }
        w("SharedVaultsApi.acceptOwnership/1") { sv.acceptOwnership(vault()) }
        w("SharedVaultsApi.restoreVault/1") { sv.restoreVault(vault()) }
        w("SharedVaultsApi.restoreDeletedVault/1") { sv.restoreDeletedVault(any()) }
        w("SharedVaultsApi.acceptIncoming/1") { sv.acceptIncoming(acc()?.prompts?.filterIsInstance<AccountPrompt.IncomingVault>()?.firstOrNull() ?: any()) }
        w("SharedVaultsApi.declineIncoming/1") { sv.declineIncoming(acc()?.prompts?.filterIsInstance<AccountPrompt.IncomingVault>()?.firstOrNull() ?: any()) }
        w("SharedVaultsApi.saveItemsElsewhere/2") { sv.saveItemsElsewhere(vault(), null) }
        w("SharedVaultsApi.openMoveEverything/1") { sv.openMoveEverything(vault()) }
        w("SharedVaultsApi.tickMember/3") { sv.tickMember(moving(), moving().members.firstOrNull() ?: bobInMove, true) }
        w("SharedVaultsApi.moveEverything/2") { sv.moveEverything(moving(), "Family moved") }
        w("SharedVaultsApi.openMoveEverythingRemoving/1") { sv.openMoveEverythingRemoving(any()) }
        w("SharedVaultsApi.closeMoveEverything/0") { sv.closeMoveEverything() }
        w("SharedVaultsApi.unfinishedMoveLater/1") {
            sv.unfinishedMoveLater(acc()?.unfinishedMoves?.firstOrNull() ?: UnfinishedVaultMove(vault(), false, CopyLine.of(CopyKey.values().first())))
        }
        w("SharedVaultsApi.bringLateIntoMove/1") { sv.bringLateIntoMove(any()) }
        w("SharedVaultsApi.dismissMoveStored/1") { sv.dismissMoveStored(any()) }
        w("SharedVaultsApi.openMembers/1") { sv.openMembers(vault()) }
        w("SharedVaultsApi.closeMembers/0") { sv.closeMembers() }
        w("SharedVaultsApi.createVault/1") { sv.createVault("Walked") }
        w("SharedVaultsApi.leaveVault/1") { sv.leaveVault(vault()) }
        w("SharedVaultsApi.removeFromThisDevice/1") { sv.removeFromThisDevice(any()) }
        w("SharedVaultsApi.deleteVault/1") { sv.deleteVault(vault()) }
        val wc = a.vaults as WaitingChanges
        w("WaitingChanges.withdrawWaiting/1") { wc.withdrawWaiting(any()) }
        w("WaitingChanges.deleteWaitingNow/1") { wc.deleteWaitingNow(any()) }
        w("WaitingChanges.dismissWaitingNotice/1") { wc.dismissWaitingNotice(any()) }
        w("WaitingChanges.closeFrozenMove/1") { wc.closeFrozenMove(vault()) }
        w("MoveNotes.dismissMoveNote/1") { (a.vaults as MoveNotes).dismissMoveNote(any()) }

        // DevicesApi: the page on show since before the stop.
        val de = a.devices
        w("DevicesApi.setRequireLink/2") { de.setRequireLink(true, strong) }
        w("DevicesApi.startDeviceLink/0") { de.startDeviceLink() }
        w("DevicesApi.deviceLinkToShow/1") { de.deviceLinkToShow((acc()?.deviceLink as? DeviceLinkHost.Shown) ?: any()) }
        w("DevicesApi.deviceLinkTimeLeftMs/0") { de.deviceLinkTimeLeftMs() }
        w("DevicesApi.submitDeviceDigits/2") { de.submitDeviceDigits((acc()?.deviceLink as? DeviceLinkHost.TypeDigits) ?: any(), "123456") }
        w("DevicesApi.approveWithPassword/2") { de.approveWithPassword((acc()?.deviceLink as? DeviceLinkHost.Approvable) ?: any(), strong) }
        w("DevicesApi.approveWithBiometrics/2") { de.approveWithBiometrics((acc()?.deviceLink as? DeviceLinkHost.Approvable) ?: any(), null) }
        w("DevicesApi.cancelDeviceLink/0") { de.cancelDeviceLink() }
        w("DevicesApi.dismissDeviceLink/0") { de.dismissDeviceLink() }
        w("DevicesApi.openDevices/0") { de.openDevices() }

        // RecoveryApi: the page and the alert on show since before the stop.
        val re = a.recovery
        w("RecoveryApi.reviewOperatorRecovery/1") { re.reviewOperatorRecovery(acc()?.recovery ?: any()) }
        w("RecoveryApi.turnOnOperatorRecovery/3") { re.turnOnOperatorRecovery(acc()?.recovery?.warning ?: any(), true, strong) }
        w("RecoveryApi.keepRecoveryPrivate/1") { re.keepRecoveryPrivate(acc()?.recovery?.warning ?: any()) }
        w("RecoveryApi.turnOffOperatorRecovery/2") { re.turnOffOperatorRecovery(acc()?.recovery ?: any(), strong) }
        w("RecoveryApi.makeKit/1") { re.makeKit(strong) }
        w("RecoveryApi.cancelRecoveryRequest/1") { re.cancelRecoveryRequest(requestRow()) }
        w("RecoveryApi.recoveryRequestWasMe/1") { re.recoveryRequestWasMe(acc()?.prompts?.filterIsInstance<AccountPrompt.RecoveryRequest>()?.firstOrNull() ?: any()) }
        w("RecoveryApi.answerRecoveryKeyChanged/3") { re.answerRecoveryKeyChanged(acc()?.prompts?.filterIsInstance<AccountPrompt.RecoveryKeyChanged>()?.firstOrNull() ?: any(), false, strong) }
        w("RecoveryApi.recoveryKeyChangedLater/1") { re.recoveryKeyChangedLater(any()) }
        w("RecoveryApi.answerKeepOperatorRecovery/3") { re.answerKeepOperatorRecovery(acc()?.prompts?.filterIsInstance<AccountPrompt.KeepOperatorRecovery>()?.firstOrNull() ?: any(), false, strong) }
        w("RecoveryApi.keepOperatorRecoveryNotNow/1") { re.keepOperatorRecoveryNotNow(any()) }
        w("RecoveryApi.kitAfterMoveLater/1") { re.kitAfterMoveLater(acc()?.kitAfterMove ?: any()) }
        w("RecoveryApi.openRecovery/0") { re.openRecovery() }
        w("RecoveryApi.closeRecovery/0") { re.closeRecovery() }

        // AccountSettingsApi: two-step and deletion on show since before the stop.
        val se = a.settings
        w("AccountSettingsApi.startTwoStep/2") { se.startTwoStep(acc()?.twoStep ?: any(), strong) }
        w("AccountSettingsApi.twoStepKey/1") { se.twoStepKey(any()) }
        w("AccountSettingsApi.confirmTwoStep/2") { se.confirmTwoStep(any(), "123456") }
        w("AccountSettingsApi.turnOffTwoStep/2") { se.turnOffTwoStep(acc()?.twoStep ?: any(), "123456") }
        w("AccountSettingsApi.turnOffTwoStepWithPassword/3") { se.turnOffTwoStepWithPassword(acc()?.twoStep ?: any(), "123456", strong) }
        w("AccountSettingsApi.replaceTwoStepKey/3") { se.replaceTwoStepKey(acc()?.twoStep ?: any(), "123456", strong) }
        w("AccountSettingsApi.openTwoStep/0") { se.openTwoStep() }
        w("AccountSettingsApi.closeTwoStep/0") { se.closeTwoStep() }
        w("AccountSettingsApi.checkDeletion/1") { se.checkDeletion(acc()?.deletion ?: any()) }
        w("AccountSettingsApi.openDeletion/0") { se.openDeletion() }
        w("AccountSettingsApi.turnOnQuickUnlock/1") { se.turnOnQuickUnlock(acc()?.quickUnlock ?: any()) }
        w("AccountSettingsApi.turnOffQuickUnlock/1") { se.turnOffQuickUnlock(acc()?.quickUnlock ?: any()) }
        w("AccountSettingsApi.quickUnlockNotNow/1") { se.quickUnlockNotNow(acc()?.quickUnlock ?: any()) }
        w("AccountSettingsApi.quickUnlockAskedInFront/1") { se.quickUnlockAskedInFront(acc()?.quickUnlock ?: any()) }
        w("AccountSettingsApi.quickUnlockNotNowInFront/1") { se.quickUnlockNotNowInFront(acc()?.quickUnlock ?: any()) }

        // OperatorApi: this account is not the operator; every act of the console is walked all the same.
        val op = a.operatorApi
        w("OperatorApi.getConsole/0") { op.console }
        w("OperatorApi.getConsoles/0") { op.consoles }
        w("OperatorApi.observeConsole/1") { op.observeConsole { }.close() }
        w("OperatorApi.openConsole/0") { op.openConsole() }
        w("OperatorApi.refreshConsole/0") { op.refreshConsole() }
        w("OperatorApi.finishServerSetup/1") { op.finishServerSetup(strong) }
        w("OperatorApi.disableAccount/3") { op.disableAccount("AAAAAAAAAAAAAAAAAAAAAA", DisableWhy.values().first(), strong) }
        w("OperatorApi.enableAccount/2") { op.enableAccount("AAAAAAAAAAAAAAAAAAAAAA", strong) }
        w("OperatorApi.deleteAccount/2") { op.deleteAccount("AAAAAAAAAAAAAAAAAAAAAA", strong) }
        w("OperatorApi.deleteAccountFor/3") { op.deleteAccountFor("AAAAAAAAAAAAAAAAAAAAAA", OperatorDeleteWhy.values().first(), strong) }
        w("OperatorApi.openAccountDevices/1") { op.openAccountDevices("AAAAAAAAAAAAAAAAAAAAAA") }
        w("OperatorApi.closeAccountDevices/0") { op.closeAccountDevices() }
        w("OperatorApi.revokeAccountDevice/2") { op.revokeAccountDevice("AAAAAAAAAAAAAAAAAAAAAA", strong) }
        w("OperatorApi.setAccountQuota/3") { op.setAccountQuota("AAAAAAAAAAAAAAAAAAAAAA", any(), strong) }
        w("OperatorApi.savePolicy/2") { op.savePolicy(any(), strong) }
        w("OperatorApi.loadAudit/3") { op.loadAudit(0L, null, null) }
        w("OperatorApi.downloadEscrow/2") { op.downloadEscrow("AAAAAAAAAAAAAAAAAAAAAA", strong) }
        w("OperatorApi.takeEscrow/0") { op.takeEscrow() }
        w("OperatorApi.fulfilRecovery/3") { op.fulfilRecovery("AAAAAAAAAAAAAAAAAAAAAA", "x", strong) }
        w("OperatorApi.renameInstance/2") { op.renameInstance("Renamed", strong) }
        w("OperatorApi.moveInstance/2") { op.moveInstance("https://other.example", strong) }
        w("OperatorApi.changeRecoveryKey/3") { op.changeRecoveryKey("x", null, strong) }
        w("OperatorApi.removeRecoveryKey/1") { op.removeRecoveryKey(strong) }
        w("OperatorApi.makeAcceptance/1") { op.makeAcceptance(0L) }
        w("OperatorApi.closeConsole/0") { op.closeConsole() }

        // BackupRestoreApi: a file that does not open.
        val rs = a.restores
        w("BackupRestoreApi.open/2") { rs.open("correct horse battery staple".toCharArray(), ByteArray(8)) }
        w("BackupRestoreApi.openFile/2") { rs.openFile("correct horse battery staple".toCharArray(), io.silencelen.andvari.core.client.BackupSource.of(ByteArray(8))) }
        w("BackupRestoreApi.preview/1") { rs.preview(any()) }
        w("BackupRestoreApi.restore/3") { rs.restore(any(), any()) { } }
        w("BackupRestoreApi.restoreAgain/3") { rs.restoreAgain(any(), emptySet()) { } }
        w("BackupRestoreApi.recordInMemoryOnly/0") { rs.recordInMemoryOnly() }
        w("BackupRestoreApi.unfinishedRestore/0") { rs.unfinishedRestore() }

        // AskAgainApi: each request puts the ask on show and hands nothing without a yes (what it handed by the end of its
        // step is its answer here); no fingerprint ask is on show for its members; turning the setting off is asked; the
        // cancel takes that ask away with nothing; an answer with no ask on show does nothing.
        val ask: AskAgainApi = a as? AskAgainApi ?: any()
        fun handed(request: ((Any?) -> Unit) -> Unit): List<Any?> {
            val got = ArrayList<Any?>()
            request { got += it }
            return got.toList()
        }
        w("AskAgainApi.requestSecret/4") { handed { h -> ask.requestSecret(bank(), SecretField.PASSWORD, SecretUse.SHOW) { h(it) } } }
        w("AskAgainApi.requestOneTimeCode/3") { handed { h -> ask.requestOneTimeCode(bank(), SecretUse.SHOW) { h(it) } } }
        w("AskAgainApi.requestHistoryPassword/4") { handed { h -> ask.requestHistoryPassword(bank(), 1L, SecretUse.SHOW) { h(it) } } }
        w("AskAgainApi.requestPendingSavePassword/3") { handed { h -> ask.requestPendingSavePassword("AAAAAAAAAAAAAAAAAAAAAA", SecretUse.SHOW) { h(it) } } }
        w("AskAgainApi.askChallenge/0") { ask.askChallenge() }
        w("AskAgainApi.answerAskWithBiometric/1") { ask.answerAskWithBiometric(any()) }
        w("AskAgainApi.useMasterPasswordForAsk/0") { ask.useMasterPasswordForAsk() }
        w("AskAgainApi.setAskAgain/1") { ask.setAskAgain(false) }
        w("AskAgainApi.cancelAsk/0") { ask.cancelAsk() }
        w("AskAgainApi.answerAskWithPassword/1") { ask.answerAskWithPassword(strong.toCharArray()) }

        // The app interface's own members, then the lock and the unlocks, then what ends.
        w("Subscription.close/0") { a.observe { }.close() }
        w("AppApi.getSnapshot/0") { a.snapshot }
        w("AppApi.getSnapshots/0") { a.snapshots }
        w("AppApi.observe/1") { a.observe { } }
        w("AppApi.start/0") { a.start() }
        w("AppApi.dismissKitWiped/1") { a.dismissKitWiped(any()) }
        w("AppApi.dismissNewAccountRemembered/1") { a.dismissNewAccountRemembered(any()) }
        w("AppApi.dismissPolicyWipe/1") { a.dismissPolicyWipe(any()) }
        w("AppApi.policyWipeOwed/2") { account().let { (o, u) -> a.policyWipeOwed(o, u) } }
        w("AppApi.returnedToForeground/0") { a.returnedToForeground() }
        w("AppApi.wentAway/0") { a.wentAway() }
        w("AppApi.networkReturned/0") { a.networkReturned() }
        w("AppApi.signOutCheck/0") { a.signOutCheck() }
        w("AppApi.waitingInMemory/0") { a.waitingInMemory() }
        w("AppApi.sendBeforeSignOut/1") { a.sendBeforeSignOut(a.signOutCheck() ?: any()) }
        // The first answer of the sign-out over a copy that cannot be opened. Over an open copy the check does not say
        // so: the act answers STALE and opens, deletes and sends nothing (what it leaves is pinned by the walks).
        w("AppApi.tryOpeningAgain/1") {
            val before = a.content
            val check = a.signOutCheck()
            val copyBefore = atRest()
            val answer = a.tryOpeningAgain(check ?: any())
            TryAgainStep(answer, check?.unopenableCopy, before != null && a.content === before && a.signOutCheck() === check && atRest() == copyBefore)
        }
        w("AppApi.forgetAfterUnknownDeletionCheck/0") { a.forgetAfterUnknownDeletionCheck() }
        w("AppApi.forgetAfterUnknownDeletion/1") { a.forgetAfterUnknownDeletion(a.forgetAfterUnknownDeletionCheck() ?: any()) }
        w("AppApi.retryOldDataRemoval/1") { a.retryOldDataRemoval(any()) }
        w("AppApi.acknowledgeOldData/1") { a.acknowledgeOldData(any()) }
        w("AppApi.dismissSignInNotice/0") { a.dismissSignInNotice() }
        w("AppApi.retryAfterSeconds/0") { a.retryAfterSeconds() }
        w("AppApi.openAppLink/1") { a.openAppLink("https://h.example/l#AAAAAAAAAAAAAAAAAAAAAA") }
        w("AppApi.getEntry/0") { a.entry }
        w("AppApi.getKit/0") { a.kit }
        w("AppApi.getInstance/0") { a.instance }
        w("AppApi.getContacts/0") { a.contacts }
        w("AppApi.getLinks/0") { a.links }
        w("AppApi.getVaults/0") { a.vaults }
        w("AppApi.getDevices/0") { a.devices }
        w("AppApi.getRecovery/0") { a.recovery }
        w("AppApi.getSettings/0") { a.settings }
        w("AppApi.getContent/0") { a.content }
        w("DesktopAppApi.getOperatorApi/0") { a.operatorApi }
        w("DesktopAppApi.getRestores/0") { a.restores }
        w("DesktopAppApi.keepOffCheck/0") { a.keepOffCheck() }
        w("DesktopAppApi.keepOffConfirmed/1") { a.keepOffConfirmed(any()) }
        w("AppApi.signInAgain/1") { a.signInAgain(any()) }
        w("AppApi.lock/0") { a.lock() }
        w("AppApi.quickUnlock/1") { a.quickUnlock(locked()) }
        // The quick unlock of the surface that only fills, at the lock screen as the app's own quick unlock was.
        w("UnlockForFilling.quickUnlockForFilling/2") {
            a.lock()
            (a as UnlockForFilling).quickUnlockForFilling(locked(), null)
        }
        w("UnlockForFilling.unlockForFilling/3") { (a as UnlockForFilling).unlockForFilling(locked(), strong, null) }
        w("FillOnePick.fillOnePick/3") { handed { h -> (a as FillOnePick).fillOnePick(bank(), FillRequester("com.example.shop", "shop.example")) { h(it) } } }
        w("FillOnePick.fillOneCardPick/3") { handed { h -> (a as FillOnePick).fillOneCardPick(bank(), FillRequester("com.example.shop", "shop.example")) { h(it) } } }
        w("FastUnlock.unlockPuttingOffReKey/2") {
            a.lock()
            (a as FastUnlock).unlockPuttingOffReKey(locked(), strong)
        }
        w("AppApi.unlock/2") {
            a.lock()
            a.unlock(locked(), strong).also {
                // A kit made before (the walk's own "Make a new kit") is shown first: confirmed, the vault opens.
                (a.snapshot.entry as? EntryScreen.Kit)?.let { k ->
                    val doc = assertNotNull(a.kit.kitDocument(k.kit))
                    a.kit.proceedToConfirm(k.kit)
                    val confirm = (a.snapshot.entry as EntryScreen.Kit).kit
                    a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] })
                }
            }
        }
        // What changes the account or ends it, last.
        w("AccountSettingsApi.changeMasterPassword/2") { se.changeMasterPassword(strong, "$strong and more") }
        w("DevicesApi.revokeDevice/2") { de.revokeDevice(device(), "$strong and more") }
        w("AccountSettingsApi.deleteAccount/4") { se.deleteAccount(acc()?.deletion ?: any(), RestoredStopRig.EMAIL, "$strong and more", null) }
        w("AccountSettingsApi.closeDeletion/0") { se.closeDeletion() }
        w("DevicesApi.closeDevices/0") { de.closeDevices() }
        w("AppApi.signOut/0") { a.signOut() }
        w("AppApi.signOutConfirmed/1") { a.signOutConfirmed(a.signOutCheck() ?: any()) }
        w("VaultContent.close/0") { c().close() }
        w("AppApi.close/0") { a.close() }
        return t
    }

    /** A computer's copy at rest with a recovery request listed and every page with an ask on show; [stopped]: then the jump. */
    internal suspend fun scene(stopped: Boolean): RestoredStopRig.Env {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.server.override[WireRoute.ACCOUNT_RECOVERY_REQUESTS] = WireResult.Ok(requestListed(e.instance.now), 200)
        e.server.override[WireRoute.EVENTS_TICKET] = WireResult.Ok(ticket, 200)
        e.server.override[WireRoute.LINK_CREATE] = WireResult.Ok(linkMade(e), 201)
        e.copyAtRest()
        val a = e.app
        a.vaults.createVault("Family")
        a.recovery.openRecovery()
        a.devices.openDevices()
        a.settings.openTwoStep()
        a.settings.openDeletion()
        a.contacts.openContacts()
        a.links.openLinks()
        a.links.createInvitation(30)
        a.vaults.openMembers(assertNotNull(a.snapshot.account).vaults.firstOrNull() ?: any())
        // "Move everything" on show too, so that its ticks and its move are driven with the screen it hands.
        a.vaults.openMoveEverything(assertNotNull(a.snapshot.account).vaults.firstOrNull() ?: any())
        if (stopped) e.jumpNow()
        e.server.seen.clear()
        return e
    }

    private suspend fun walk(e: RestoredStopRig.Env, label: String): List<Step> = table(e).map { (key, f) ->
        val from = e.server.seen.size
        val r = runCatching { f() }
        val routes = e.server.seen.subList(from, e.server.seen.size).toList()
        println("WALK|$label|$key|$routes|${r.getOrNull()?.let { if (it is IntentResult) "$it" else "-" }}|${r.exceptionOrNull()?.javaClass?.simpleName ?: ""}")
        Step(key, routes, r.getOrNull(), r.exceptionOrNull())
    }

    @Test fun everyIntentOverAStoppedCopyLeavesOnlyTheAllowedRoutes() = runBlocking<Unit> {
        val e = scene(stopped = true)
        val keys = table(e).keys
        val counted = methods()
        assertEquals(emptyList(), (counted.keys - keys).sorted(), "an intent of the interface that the walk does not drive")
        assertEquals(emptyList(), (keys - counted.keys).sorted(), "a walked name that the interface no longer has")
        val steps = walk(e, "stopped")
        val sharedVaults = listOf("SharedVaultsApi.addMember/3", "SharedVaultsApi.tickMember/3", "SharedVaultsApi.moveEverything/2", "SharedVaultsApi.unfinishedMoveLater/1")
        assertEquals(emptyList(), steps.filter { it.key in sharedVaults && it.threw != null }.map { "${it.key} ${it.threw}" }, "driven with arguments on which they run")
        val nature = counted.values.count { !it.suspends() }
        println("WALK-COUNT methods=${counted.size} walked=${steps.size} notSuspending=$nature interfaces=${interfaces().map { it.simpleName }}")
        val left = steps.filter { s -> s.key != cancel && s.routes.any { it !in allowed } }.map { s -> "${s.key} ${s.routes.filter { it !in allowed }}" }
        assertEquals(emptyList(), left, "a stopped copy sent its server a route that is not allowed")
        val cancelled = steps.single { it.key == cancel }
        assertEquals(cancelSends, cancelled.routes, "the Cancel sends the cancelling and the list read again, and nothing else")
        assertFalse((cancelled.result as? IntentResult)?.trouble?.name == "SERVER_STOPPED", "the Cancel is not refused: ${cancelled.result}")
        fun step(key: String) = steps.single { it.key == key }.let { Triple(it.routes, it.result, it.threw?.javaClass) }
        assertEquals(step("AppApi.quickUnlock/1"), step("UnlockForFilling.quickUnlockForFilling/2"), "the filling surface's quick unlock asks and answers as the app's own")
        assertEquals(step("VaultContent.dismissNotice/0"), step("VaultContent.noticeShown/1"), "a notice reported shown asks nothing and answers as a notice dismissed")
        val tried = steps.single { it.key == "AppApi.tryOpeningAgain/1" }
        assertEquals(tryAgainOverAnOpenCopy, tried.result, "the first answer over an open stopped copy: STALE, the vault and the check as they were (${tried.threw})")
        assertEquals(emptyList(), tried.routes, "the first answer over an open stopped copy sends nothing")
        val refused = steps.filter { s -> (s.result as? IntentResult)?.trouble?.name == "SERVER_STOPPED" }.map { it.key }
        println("WALK-REFUSED ${refused.size} $refused")
        for (key in sendersOverTheStop) {
            val s = steps.single { it.key == key }
            assertEquals("SERVER_STOPPED", (s.result as? IntentResult)?.trouble?.name, "$key answers the stopped server's own refusal: ${s.result}")
        }
    }

    /**
     * The intents that, over the scene, send a route that is not allowed on the copy that is not stopped, and that end
     * at the rule over the stopped one: each answers the stopped server's own refusal. "Create a vault" is among them
     * though it ends earlier, at the shared vaults' own stop before any request: there it answers the same refusal for a
     * copy stopped at a jump of the server's change counter (and FAILED for any other stop). Not among them, though it
     * sends over the copy that is not stopped: "Contacts" opens from what this device holds (its refused read leaves the
     * page as it was, DONE); nor the Cancel of a request for the operator's help, which a stopped copy still sends.
     */
    internal val sendersOverTheStop = listOf(
        "LinksApi.createConnectLink/2",
        "LinksApi.createInvitation/1",
        "LinksApi.revokeLink/1",
        "DevicesApi.setRequireLink/2",
        "DevicesApi.startDeviceLink/0",
        "DevicesApi.openDevices/0",
        "RecoveryApi.turnOffOperatorRecovery/2",
        "RecoveryApi.makeKit/1",
        "RecoveryApi.openRecovery/0",
        "AccountSettingsApi.openTwoStep/0",
        "AccountSettingsApi.openDeletion/0",
        "AccountSettingsApi.changeMasterPassword/2",
        "SharedVaultsApi.createVault/1",
        "OperatorApi.makeAcceptance/1",
    )

    @Test fun overACopyNotStoppedTheSameWalkReachesTheRoutes() = runBlocking<Unit> {
        val e = scene(stopped = false)
        val steps = walk(e, "twin")
        val silent = sendersOverTheStop.filter { k -> steps.single { it.key == k }.routes.none { it !in allowed } }
        assertEquals(emptyList(), silent, "an intent the walk should drive to a route it does not send there")
        val reached = steps.flatMap { it.routes }.toSet()
        println("TWIN-REACHED ${reached.size} ${reached.sorted()}")
        for (r in listOf(WireRoute.DEVICES, WireRoute.TOTP_STATUS, WireRoute.ACCOUNT_DELETE_PREVIEW, WireRoute.RECOVERY_REQUEST_VETO, WireRoute.LINK_CREATE,
            WireRoute.CLIENT_POLICY, WireRoute.ACCOUNT_STATE_GET, WireRoute.PASSWORD_CHANGE)) {
            assertTrue(r in reached, "the walk reaches $r over a copy that is not stopped: ${reached.sorted()}")
        }
    }

    /** The ask's requests over a stopped copy, in the order walked: each puts the ask on show and waits for a yes. */
    private val askRequests = listOf(
        "AskAgainApi.requestSecret/4",
        "AskAgainApi.requestOneTimeCode/3",
        "AskAgainApi.requestHistoryPassword/4",
        "AskAgainApi.requestPendingSavePassword/3",
    )

    /**
     * The ask over a stopped copy: every member of it is walked, none sends anything or throws, and each request hands
     * nothing while no yes was given.
     */
    @Test fun theAskOverAStoppedCopyHandsNothingAndSendsNothing() = runBlocking<Unit> {
        val steps = walk(scene(stopped = true), "stopped").filter { it.key.startsWith("AskAgainApi.") }
        val members = methods().keys.filter { it.startsWith("AskAgainApi.") }
        assertEquals(10, members.size, "the ask's members, counted by reflection")
        assertEquals(members.sorted(), steps.map { it.key }.sorted(), "every member of the ask is walked")
        for (s in steps) {
            assertNull(s.threw, "${s.key} throws nothing")
            assertEquals(emptyList(), s.routes, "${s.key} sends nothing")
        }
        for (key in askRequests) assertEquals(emptyList<Any?>(), steps.single { it.key == key }.result, "$key hands nothing without a yes")
    }

    /** The Cancel over the stopped scene answers as over the scene that is not stopped, and sends the same routes. */
    @Test fun theCancelOverAStoppedCopyAnswersAsOverACopyNotStopped() = runBlocking<Unit> {
        val stopped = walk(scene(stopped = true), "stopped").single { it.key == cancel }
        val live = walk(scene(stopped = false), "twin").single { it.key == cancel }
        assertEquals(cancelSends, live.routes, "over a copy that is not stopped the Cancel sends the cancelling and the list read again")
        assertEquals(live.routes, stopped.routes, "the same routes over the stopped copy")
        assertEquals(live.result, stopped.result, "the same answer over the stopped copy")
        // The rig's server gives the cancelling no answer of its own, so both answer that it could not be reached.
        assertEquals(PlainResult.UNREACHABLE, stopped.result)
    }

    /**
     * Whether [result] is the stopped server's own refusal: a result's member for it, or the content's sentence for it
     * (also as the result a bringing of held items carries).
     */
    private fun answersTheStop(result: Any?): Boolean =
        (result as? IntentResult)?.trouble?.name == "SERVER_STOPPED" ||
            ((result as? io.silencelen.andvari.core.app.content.HeldBrought)?.result ?: result).let {
                (it as? ActionResult.Failed)?.message == io.silencelen.andvari.core.app.content.ContentCopy.SERVER_STOPPED
            }

    /**
     * The intents that send a route the rule refuses over a copy that is not stopped, and answer something other than
     * the stopped server's refusal over a stopped one, each with its reason.
     */
    private val answerOtherwiseOverTheStop = mapOf(
        cancel to "the one intent a stopped copy still sends",
        "ContactsApi.openContacts/0" to "opens from what this device holds; its refused read leaves the page as it was",
        "LinksApi.openLinks/0" to "opens from what this device holds; its refused read leaves the page as it was",
        "AppApi.unlock/2" to "opens this device's own copy, stopped, with its reads only",
        "UnlockForFilling.unlockForFilling/3" to "opens this device's own copy, stopped, with its reads only",
        "VaultContent.spaceForMoveEverything/3" to "a reading before the move, not a send: null where it cannot be made, and the move answers the stop",
        "VaultContent.confirmImport/0" to "sends only a plan an import made; with none on show over the stopped copy it answers NotDone",
        "VaultContent.openExport/1" to "opens the export from this device's copy; its sync first fails as offline, which the screen says",
    )

    /**
     * Every intent that sends a route the rule refuses, over the scene that is not stopped, answers over the stopped
     * scene the stopped server's own refusal (a result's member for it, or the content's sentence that the server is
     * stopped), or is named above with its reason. A new intent that sends such a route and answers anything else fails
     * here, and so does a name above that no longer needs its place.
     */
    @Test fun everySenderOverAStoppedCopyAnswersTheStopOrANamedExemption() = runBlocking<Unit> {
        val twin = walk(scene(stopped = false), "twin").associateBy { it.key }
        val stopped = walk(scene(stopped = true), "stopped")
        val senders = stopped.filter { s -> twin.getValue(s.key).routes.any { it !in allowed } }
        assertEquals(emptyList(), sendersOverTheStop.filter { k -> senders.none { it.key == k } }, "the named senders send over the copy that is not stopped")
        val unmapped = senders.filter { s -> !answersTheStop(s.result) && s.key !in answerOtherwiseOverTheStop }.map { "${it.key}=${it.result ?: it.threw}" }
        assertEquals(emptyList(), unmapped, "an intent that sends a refused route answers neither the stop nor a named exemption over it")
        val needless = answerOtherwiseOverTheStop.keys.filter { k -> senders.none { it.key == k && !answersTheStop(it.result) } }
        assertEquals(emptyList(), needless, "a named exemption that no longer sends, or that answers the stop now")
    }

    // ---- every route, through the keeper's own client ----

    private fun pathOf(route: WireRoute): Map<String, String> =
        Regex("""\{(\w+)}""").findAll(route.path).associate { it.groupValues[1] to "AAAAAAAAAAAAAAAAAAAAAA" }

    /**
     * Every route asked once through the keeper's client for the kept account's server, as the transport below the
     * keeper records them (it answers the refresh and the logout itself); the server answers none.
     */
    private suspend fun everyRoute(e: RestoredStopRig.Env): Set<WireRoute> {
        for (r in WireRoute.entries) e.server.override[r] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        val t = transportOf(e)
        t.refreshAnswer = { WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
        t.sent.clear()
        val client = e.app.keeper.clientFor(e.server.origin)
        for (r in WireRoute.entries) {
            when (r) {
                WireRoute.ATTACHMENT_UPLOAD -> client.callBytes(r, pathOf(r), null, ByteArray(1)) { it }
                WireRoute.ATTACHMENT_GET -> client.fetchBytes(r, pathOf(r))
                else -> client.call(r, pathOf(r), null, if (r == WireRoute.REFRESH) """{"refreshToken":"x"}""" else null) { it }
            }
        }
        return t.sent.map { it.route }.toSet()
    }

    /** The rule's list, read by its name from the shared code. */
    private fun ruleAllows(route: WireRoute): Boolean {
        val rule = Class.forName("io.silencelen.andvari.core.client.net.StoppedCopyRule")
        val instance = rule.getField("INSTANCE").get(null)
        return rule.getMethod("allows", WireRoute::class.java).invoke(instance, route) as Boolean
    }

    /** The result types of the intents the rule can refuse: each carries the stopped server's own member. */
    private val refusable = listOf(PlainResult::class.java, RecoveryChangeResult::class.java, ProofResult::class.java, DigitsResult::class.java,
        TwoStepResult::class.java, PasswordChangeResult::class.java, DeletionResult::class.java, KitConfirmResult::class.java, ComparisonResult::class.java,
        ConnectResult::class.java, LinkCreateResult::class.java, InviteResult::class.java, ServerResult::class.java, MoveResult::class.java,
        VaultActionResult::class.java, WaitingResult::class.java, OperatorResult::class.java)

    @Test fun everyRouteIsClassed() = runBlocking<Unit> {
        assertEquals(allowed + WireRoute.RECOVERY_REQUEST_VETO, WireRoute.entries.filter { ruleAllows(it) }.toSet(), "the routes allowed over a stopped copy, by name: the five and the Cancel")
        assertEquals(listOf("STALE", "UNREACHABLE", "RATE_LIMITED", "UPDATE_REQUIRED", "FAILED", "SERVER_STOPPED"), Trouble.entries.map { it.name })
        for (c in refusable) {
            val members = c.enumConstants.map { it as IntentResult }.filter { it.trouble?.name == "SERVER_STOPPED" }
            assertEquals(1, members.size, "${c.simpleName} has one member for the stopped server's refusal")
        }
        val live = RestoredStopRig.env(crypto, desktop = true).also { it.copyAtRest() }
        val sentLive = everyRoute(live)
        val stopped = RestoredStopRig.env(crypto, desktop = true).also { it.stoppedThroughCourse() }
        val sentStopped = everyRoute(stopped)
        println("ROUTES live=${sentLive.size} stopped=${sentStopped.sorted()}")
        assertTrue(sentLive.size > 80, "over a copy that is not stopped the routes leave: ${sentLive.size}")
        assertEquals(sentLive.filter { it in allowed || it == WireRoute.RECOVERY_REQUEST_VETO }.toSet(), sentStopped, "over a stopped copy only the allowed routes and the Cancel leave")
    }

    // ---- who is held ----

    @Test fun aSecondAccountIsNotHeld() = runBlocking<Unit> {
        val before = RestoredStopRig.env(crypto)
        before.stoppedThroughCourse()
        val first = before.account()
        val name = before.cacheName()
        before.app.lock()
        before.app.close()
        before.secure.set(SessionKeeper.KEY, null)
        before.state.set(SessionKeeper.OWN_ENDS_KEY, "${first.first}|${first.second}|SIGNED_OUT")
        val e = RestoredStopRig.env(crypto, from = before)
        assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "the first account's stopped copy stays at rest")
        e.server.override[WireRoute.EVENTS_TICKET] = WireResult.Ok(ticket, 200)
        val a = e.app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "bob@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Bob", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        assertFalse(e.account() == first, "another account is kept now")
        e.server.seen.clear()
        a.lock()
        e.unlock()
        assertEquals(PlainResult.DONE, a.devices.openDevices())
        println("SECOND seen=${e.server.seen}")
        for (r in listOf(WireRoute.CLIENT_POLICY, WireRoute.ACCOUNT_STATE_GET, WireRoute.DEVICES)) assertTrue(r in e.server.seen, "the second account asks $r: ${e.server.seen}")
        assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "the first account's copy is still stopped")
    }

    @Test fun anUnreadableStopRefuses() = runBlocking<Unit> {
        fun locked(stopped: Boolean): RestoredStopRig.Env = runBlocking {
            val before = RestoredStopRig.env(crypto)
            if (stopped) before.stoppedThroughCourse() else before.copyAtRest()
            before.app.lock()
            before.app.close()
            RestoredStopRig.env(crypto, from = before).also { assertEquals(AppPhase.LOCKED, it.app.snapshot.phase) }
        }
        val asked = listOf(WireRoute.CLIENT_POLICY, WireRoute.ACCOUNT_STATE_GET, WireRoute.ACCOUNT_KEYS, WireRoute.DEVICES, WireRoute.ACCOUNT_RECOVERY_REQUESTS)
        suspend fun ask(e: RestoredStopRig.Env): List<WireRoute> {
            for (r in asked) e.server.override[r] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            e.server.seen.clear()
            val client = e.app.keeper.clientFor(e.server.origin)
            for (r in asked) client.call(r) { it }
            return e.server.seen.toList()
        }
        val readable = locked(stopped = false)
        assertEquals(cardReadFirst(asked), ask(readable), "a copy whose mark reads as not stopped asks freely")
        readable.cardReadCarriedNothing()
        for (stopped in listOf(false, true)) {
            val e = locked(stopped)
            e.files.failOpen = true
            assertEquals(cardReadFirst(listOf(WireRoute.ACCOUNT_KEYS, WireRoute.ACCOUNT_RECOVERY_REQUESTS)), ask(e), "a stop that cannot be read refuses (stopped before: $stopped)")
            e.cardReadCarriedNothing()
        }
    }

    // ---- the opening, and the senders with no tap ----

    /** A bell socket that records each socket it was asked to open, and opens none. */
    private class Bells : BellSocket {
        val opened = ArrayList<String>()
        override suspend fun <T> open(origin: String, ticket: String, block: suspend (BellLink) -> T): T? {
            opened += origin
            return null
        }
    }

    private fun bellOf(e: RestoredStopRig.Env): Bells = Bells().also { (e.app.engine.transport as BearerTransport).bell = it }

    /** The policy the server serves, asking [ops] rounds of the password's derivation. */
    private fun policyAsking(e: RestoredStopRig.Env, ops: Long) = WireJson.json.encodeToString(ClientPolicy.serializer(),
        ClientPolicy(emptyMap(), KdfParams(ops = ops, memBytes = KdfParams.DEFAULT.memBytes), 300, 30, true, 3600, 30, 1, 1, e.instance.now,
            SignupPolicy(SignupMode.OPEN, false, true, 0), false))

    /**
     * The opening after a full-password unlock: over a copy that is not stopped, the bell's ticket and socket, the
     * account state's read, the link answers and the quiet re-key go with no tap; over a stopped copy only its reads.
     */
    @Test fun theOpeningOfAStoppedCopyAsksOnlyItsReads() = runBlocking<Unit> {
        for (stopped in listOf(false, true)) {
            val e = RestoredStopRig.env(crypto)
            e.server.override[WireRoute.EVENTS_TICKET] = WireResult.Ok(ticket, 200)
            val bells = bellOf(e)
            if (stopped) e.stoppedThroughCourse() else e.copyAtRest()
            e.app.lock()
            e.server.override[WireRoute.CLIENT_POLICY] = WireResult.Ok(policyAsking(e, KdfParams.DEFAULT.ops + 1), 200)
            e.server.seen.clear()
            bells.opened.clear()
            e.unlock()
            val seen = e.server.seen.toList()
            println("OPENING stopped=$stopped seen=$seen bells=${bells.opened.size}")
            if (stopped) {
                assertEquals(emptyList(), seen.filter { it !in allowed }, "the opening of a stopped copy asks only its reads")
                assertEquals(0, bells.opened.size, "no bell socket over a stopped copy")
                assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
                assertNotNull(e.mark(), "the copy stays stopped")
            } else {
                for (r in listOf(WireRoute.EVENTS_TICKET, WireRoute.ACCOUNT_STATE_GET, WireRoute.LINK_ANSWERS, WireRoute.CLIENT_POLICY, WireRoute.PASSWORD_CHANGE)) {
                    assertTrue(r in seen, "the opening of a copy that is not stopped sends $r with no tap: $seen")
                }
                assertTrue(bells.opened.isNotEmpty(), "the bell's socket opens over a copy that is not stopped")
            }
        }
    }

    /** The link answers' acknowledgement: an answer to an invitation this device made and that ran out meanwhile. */
    @Test fun theLinkAnswersAreNotReadOverAStoppedCopy() = runBlocking<Unit> {
        for (stopped in listOf(false, true)) {
            val e = RestoredStopRig.env(crypto)
            e.copyAtRest()
            e.server.override[WireRoute.LINK_CREATE] = WireResult.Ok(linkMade(e), 201)
            println("LINKS made=${e.app.links.createInvitation(30)} opened=${e.app.links.openLinks()}")
            val link = assertNotNull(e.app.snapshot.account?.links?.links?.firstOrNull(), "the invitation is listed").linkId
            e.server.override[WireRoute.LINK_ANSWERS] = WireResult.Ok("""[{"linkId":"$link","answer":"AAAA","answererUserId":"AAAAAAAAAAAAAAAAAAAAAA","answeredAt":${e.instance.now}}]""", 200)
            if (stopped) e.jumpNow()
            e.app.lock()
            e.instance.now += 31 * 60_000L
            e.server.seen.clear()
            e.unlock()
            val seen = e.server.seen.toList()
            println("LINKS stopped=$stopped seen=$seen")
            if (stopped) {
                assertEquals(emptyList(), seen.filter { it !in allowed }, "no link answer is read or acknowledged over a stopped copy")
            } else {
                assertTrue(WireRoute.LINK_ANSWERS in seen && WireRoute.LINK_ACK in seen, "the answers are read and acknowledged with no tap: $seen")
            }
        }
    }

    // ---- the Cancel's own switch ----

    private fun cancelSwitch(e: RestoredStopRig.Env, on: Boolean) {
        val f = SessionKeeper::class.java.getDeclaredField("cancelOverStop")
        f.isAccessible = true
        f.setBoolean(e.app.keeper, on)
    }

    /**
     * The Cancel's switch ships on (the Cancel stays, as the one exception by name), and
     * each position does what it says: on, the cancelling goes and the list is read again, and nothing else; off, the
     * Cancel is refused like every other ask and the server sees nothing of it.
     */
    @Test fun theCancelHasItsOwnSwitch() = runBlocking<Unit> {
        assertTrue(io.silencelen.andvari.core.client.net.StoppedCopyRule.CANCEL_OVER_STOP, "the Cancel's switch ships on")
        for (on in listOf(false, true)) {
            val e = RestoredStopRig.env(crypto)
            e.server.override[WireRoute.ACCOUNT_RECOVERY_REQUESTS] = WireResult.Ok(requestListed(e.instance.now), 200)
            e.stoppedThroughCourse()
            e.app.lock()
            e.unlock()
            val alert = assertNotNull(e.app.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.RecoveryRequest>()?.singleOrNull(), "the alert stands")
            val f = SessionKeeper::class.java.getDeclaredField("cancelOverStop").also { it.isAccessible = true }
            assertTrue(f.getBoolean(e.app.keeper), "the keeper reads the switch as it ships")
            cancelSwitch(e, on)
            e.server.seen.clear()
            val r = e.app.recovery.cancelRecoveryRequest(alert.requests.single())
            val seen = e.server.seen.toList()
            println("CANCEL on=$on answered=$r seen=$seen")
            if (on) {
                assertEquals(cancelSends, seen, "with the switch on the cancelling goes, then the list is read again, and nothing else")
                assertFalse(r.trouble?.name == "SERVER_STOPPED", "and it is not refused: $r")
            } else {
                assertEquals("SERVER_STOPPED", r.trouble?.name, "with the switch off, as it ships, the Cancel is refused")
                assertEquals(emptyList(), seen.filter { it !in allowed }, "and the server sees nothing of it")
            }
        }
    }

    /** Under the alert on a stopped copy, the line that the Cancel still goes; none on a copy that is not stopped. */
    @Test fun theAlertOverAStoppedCopySaysTheCancelStillGoes() = runBlocking<Unit> {
        for (stopped in listOf(false, true)) {
            val e = RestoredStopRig.env(crypto)
            e.server.override[WireRoute.ACCOUNT_RECOVERY_REQUESTS] = WireResult.Ok(requestListed(e.instance.now), 200)
            if (stopped) e.stoppedThroughCourse() else e.copyAtRest()
            e.app.lock()
            e.unlock()
            val alert = assertNotNull(e.app.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.RecoveryRequest>()?.singleOrNull(), "the alert stands")
            assertEquals(CopyKey.RECOVERY_REQUEST_ALERT, alert.line)
            assertEquals(if (stopped) CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP else null, alert.stoppedLine, "stopped: $stopped")
            if (!stopped) {
                // The alert on show before the jump: once the open copy stops, the alert handed out says so too.
                e.jumpNow()
                val after = assertNotNull(e.app.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.RecoveryRequest>()?.singleOrNull(), "the alert still stands")
                assertNotNull(e.mark(), "the open copy stopped at the jump")
                assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, after.stoppedLine, "the alert on show before the stop")
            }
        }
    }

    // ---- the person's own sign-in, and the unlock's kit ----

    /** "Sign in again" over a stopped copy whose session the server ended: it goes, and the copy stays stopped. */
    @Test fun aSignInAgainGoesAndTheCopyStaysStopped() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedThroughCourse()
        // The server ends the session: its access token is answered 401, and its refresh is refused.
        val t = transportOf(e)
        t.expired += assertNotNull(t.sent.lastOrNull { it.bearer != null }?.bearer)
        t.refreshAnswer = { WireResult.Refused(401, WireError("refresh_revoked", "no")) }
        e.app.lock()
        e.unlock()
        println("ENDED phase=${e.app.snapshot.phase} locked=${e.app.snapshot.locked?.signedOutByServer} ended=${e.app.keeper.session?.endedByServer}")
        assertEquals(true, e.app.keeper.session?.endedByServer, "the server ended the session")
        t.refreshAnswer = null
        if (e.app.snapshot.phase == AppPhase.UNLOCKED) e.app.lock()
        e.app.snapshot.locked?.let { e.app.signInAgain(it) }
        e.server.seen.clear()
        assertEquals(SignInAnswer.DONE, e.signInAgain(), "the person's own sign-in goes")
        val seen = e.server.seen.toList()
        val after = seen.drop(seen.indexOf(WireRoute.LOGIN) + 1)
        println("SIGNIN seen=$seen")
        assertTrue(WireRoute.LOGIN in seen)
        assertNotNull(e.mark(), "the copy stays stopped after the sign-in")
        e.server.seen.clear()
        e.app.devices.openDevices()
        e.app.content?.syncQuietly()
        assertEquals(emptyList(), (after + e.server.seen).filter { it !in allowed }, "the list holds for the new session")
    }
}
