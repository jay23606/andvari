package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.RecoveryApi
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A run whose answer comes after the page changed on the same screen: the master password typed into one of the two
 * recovery prompts drawn above every page of the open vault is pressed on Settings, the person goes Back to the list
 * before the answer, and the answer is a refusal. The field is still drawn under the same id and Swift still holds its
 * text, so the run's end still empties it. Where the screen's key changed in between, Swift forgot the text already and
 * the run's end empties nothing.
 */
class IphoneRunEndsAfterPageChangeTest {
    /** The fake, whose snapshot carries the case's prompts and whose two recovery answers wait for [gate]. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var prompts: List<AccountPrompt>? = null
        val gate = CompletableDeferred<RecoveryChangeResult>()
        var asked = 0

        inner class Recovery(inner: RecoveryApi) : RecoveryApi by inner {
            override suspend fun answerRecoveryKeyChanged(prompt: AccountPrompt.RecoveryKeyChanged, keep: Boolean, password: String): RecoveryChangeResult {
                asked++
                return gate.await()
            }

            override suspend fun answerKeepOperatorRecovery(prompt: AccountPrompt.KeepOperatorRecovery, keep: Boolean, password: String): RecoveryChangeResult {
                asked++
                return gate.await()
            }
        }

        override val recovery: RecoveryApi get() = Recovery(fake.recovery)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withPrompts(a, prompts ?: a.prompts) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, s.busy)
            }
    }

    /** The open vault, drawn on one form kept across reads under [KEY], as Swift reads it. */
    private class Bed(prompt: AccountPrompt) {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val form = IphoneForm(m, null, {}, {})

        init {
            api.prompts = listOf(prompt)
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)

        fun read(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(form, m, KEY, { s }, screens.actions) { it }
        }

        fun rows(list: IphoneRowList = read()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

        fun reset(id: String): Int = assertIs<IphoneRow.Input>(rows().single { it.id == id }, id).reset

        /** Settings is opened and read; [press] of the prompt is pressed there with [WORD] in [field]; its answer waits. */
        fun pressedOnSettings(press: String, field: String): IphoneRowList {
            screens.actions.openSettings()
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings")
            val settings = read()
            val p = assertIs<IphoneRow.Press>(rows(settings).single { it.id == press }, press)
            p.tap.press(mapOf(field to WORD))
            seen()
            assertEquals(1, api.asked, "the bed: the answer is asked")
            return settings
        }

        /** Settings' own Back, pressed from the list read now; the list is read again. */
        fun back(settings: IphoneRowList): IphoneRowList {
            assertIs<IphoneRow.Back>(rows().single { it.id == IphoneVaultRows.SETTINGS_BACK }).tap.press(emptyMap())
            seen()
            assertFalse(m.settingsOnShow(), "the bed: the list again")
            val list = read()
            assertNotEquals(settings.pageMark, list.pageMark, "the bed: another page of the same screen")
            assertEquals(settings.screenKey, list.screenKey, "the bed: the same screen key")
            return list
        }

        /** The waiting answer comes: a refusal. */
        fun refused() {
            assertTrue(api.gate.complete(RecoveryChangeResult.WRONG_PASSWORD), "the bed: the answer was waiting")
            seen()
        }
    }

    private companion object {
        const val KEY = "case"
        const val WORD = "q1w-typed"
        const val RK_AT = "vault.above.prompts.recoveryKey."
        const val KO_AT = "vault.above.prompts.keepOperator."

        fun hearth(): InstanceLabel = InstanceLabel("Hearth", "https://hearth.example", ServerKind.PRIVATE_SERVER, false)

        fun withPrompts(a: AccountSnapshot, p: List<AccountPrompt>) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = p,
            vaults = a.vaults,
            contacts = a.contacts,
            comparing = a.comparing,
            links = a.links,
            opened = a.opened,
            members = a.members,
            shareWarning = a.shareWarning,
            moving = a.moving,
            devices = a.devices,
            deviceLink = a.deviceLink,
            recovery = a.recovery,
            kit = a.kit,
            deletion = a.deletion,
            quickUnlock = a.quickUnlock,
            policy = a.policy,
            twoStep = a.twoStep,
            kitAfterMove = a.kitAfterMove,
            contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer,
            sessionNotConfirmed = a.sessionNotConfirmed,
            endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed,
            liveUpdates = a.liveUpdates,
            unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside,
            signInNotice = a.signInNotice,
            kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes,
            waitingNotices = a.waitingNotices,
            restoredStop = a.restoredStop,
        )
    }

    /** The prompt of [kind], a new object for each case. */
    private fun promptOf(kind: String): AccountPrompt =
        if (kind == KO_AT) AccountPrompt.KeepOperatorRecovery(hearth()) else AccountPrompt.RecoveryKeyChanged(hearth())

    /** Pressed on Settings, Back before the answer, a refusal: what each prompt's field's reset number did. */
    private fun backBeforeTheRefusal(press: String): Map<String, Boolean> {
        val got = LinkedHashMap<String, Boolean>()
        for (kind in listOf(KO_AT, RK_AT)) {
            val prompt = promptOf(kind)
            val b = Bed(prompt)
            val at = "$kind${b.screens.actions.operatorPromptNumber(prompt)}"
            val field = "$at.field"
            val settings = b.pressedOnSettings("$at.$press", field)
            b.back(settings)
            val before = b.reset(field)
            b.refused()
            got[kind] = b.reset(field) > before
            b.crashes.none()
        }
        return got
    }

    /** Attack: Keep pressed on Settings, Back before the answer, a refusal: the typed master password stays in the field. */
    @Test
    fun keepPressedOnSettingsThenBackBeforeARefusalStillEmptiesTheField() {
        assertEquals<Map<String, Boolean>>(mapOf(KO_AT to true, RK_AT to true), backBeforeTheRefusal("keep"))
    }

    /** Attack: Turn off pressed on Settings, Back before the answer, a refusal: the typed master password stays in the field. */
    @Test
    fun turnOffPressedOnSettingsThenBackBeforeARefusalStillEmptiesTheField() {
        assertEquals<Map<String, Boolean>>(mapOf(KO_AT to true, RK_AT to true), backBeforeTheRefusal("turnOff"))
    }

    /** Attack: a run's end that empties a field after the screen's key changed and came back, where Swift forgot the text already. */
    @Test
    fun afterTheKeyChangedAndCameBackTheRunsEndEmptiesNothing() {
        val got = LinkedHashMap<String, Int>()
        for (kind in listOf(KO_AT, RK_AT)) {
            val prompt = promptOf(kind)
            val b = Bed(prompt)
            val at = "$kind${b.screens.actions.operatorPromptNumber(prompt)}"
            val field = "$at.field"
            val settings = b.pressedOnSettings("$at.keep", field)
            b.back(settings)
            b.form.list("another", false, false, false) { emptyList() }
            val before = b.reset(field)
            b.refused()
            got[kind] = b.reset(field) - before
            assertFalse(b.form.running("$at.keep"), "$kind: the press is free once its run ended")
            b.crashes.none()
        }
        assertEquals<Map<String, Int>>(mapOf(KO_AT to 0, RK_AT to 0), got)
    }
}
