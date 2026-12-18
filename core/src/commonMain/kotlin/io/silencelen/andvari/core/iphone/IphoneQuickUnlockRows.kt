package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.QuickUnlockSetting
import io.silencelen.andvari.core.app.QuickUnlockState

/**
 * Settings' card Quick unlock, in Android's order: its title; its line, the offer while the engine offers it now, asked
 * as the question in front of the vault's list asks it for the biometric the phone said
 * ([IphoneVaultRows.quickFrontQuestion]), else the state's own line ([stateLine]); the answer said at the card, in the
 * error look; then by the state: with it off,
 * a quiet Turn on ([IphoneActions.turnOnQuickUnlock]) and, only while it is offered now, a quiet Not now
 * ([IphoneActions.quickUnlockNotNow]); with it on, a quiet Turn off ([IphoneActions.turnOffQuickUnlock]); where it cannot
 * be had or is not allowed, no press. Turn on and Turn off lead with the symbol of the biometric the phone said, as the
 * lock screen's quick unlock does ([IphoneLockRows.quickSymbol]), and with none where it said none. It is drawn always,
 * also where the sections that ask the server are left out, as Android draws it. The platform's own prompt is the
 * engine's: the card draws none.
 */
internal object IphoneQuickUnlockRows {
    const val ROOT = "vault.settings.quick"
    const val TITLE = "$ROOT.title"
    const val LINE = "$ROOT.line"
    const val SAID = "$ROOT.said"
    const val TURN_ON = "$ROOT.turnOn"
    const val NOT_NOW = "$ROOT.notNow"
    const val TURN_OFF = "$ROOT.turnOff"

    /** The card's presses are enabled: neither the engine nor the content is busy and no ask of the card is awaited. */
    fun enabled(appBusy: Boolean, contentBusy: Boolean, awaited: Boolean): Boolean = !appBusy && !contentBusy && !awaited

    /** The card for the quick unlock [setting] of the snapshot [s], with what [model] says in the card's section. */
    fun rows(form: IphoneForm, model: IphoneTrustModel, setting: QuickUnlockSetting, s: AppSnapshot, contentBusy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val said = model.saidIn(s, SaidSection.QUICK_UNLOCK)?.let { IphoneSentences.said(it) }
        return card(form, setting, s.busy, contentBusy, model.quickUnlockAwaited, said, actions, model.quickUnlockKind)
    }

    /** The card; [kind]: the biometric the phone said, which the offer names and whose symbol leads Turn on and Turn off. */
    fun card(
        form: IphoneForm, setting: QuickUnlockSetting, appBusy: Boolean, contentBusy: Boolean, awaited: Boolean, said: IphoneText?, actions: IphoneActions,
        kind: IphoneBiometryKind = IphoneBiometryKind.UNKNOWN,
    ): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        val enabled = enabled(appBusy, contentBusy, awaited)
        val symbol = IphoneLockRows.quickSymbol(kind)
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.QUICK_UNLOCK_TITLE), true, false)
        val line = if (setting.offerNow) IphoneSentences.placeholder(IphoneVaultRows.quickFrontQuestion(kind)) else stateLine(setting)
        rows += IphoneRow.Line(LINE, line, IphoneLineLook.PLAIN)
        said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
        when (setting.state) {
            QuickUnlockState.OFF -> {
                rows += form.press(TURN_ON, IphoneSentences.placeholder(IphonePlaceholder.TURN_ON), null, IphonePressStyle.QUIET, enabled, false, emptyList(), emptyList(), symbol = symbol) { _, run ->
                    actions.turnOnQuickUnlock { run.done() }
                }
                if (setting.offerNow) {
                    rows += form.press(NOT_NOW, IphoneSentences.placeholder(IphonePlaceholder.NOT_NOW), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                        actions.quickUnlockNotNow()
                        run.done()
                    }
                }
            }
            QuickUnlockState.ON -> rows += form.press(TURN_OFF, IphoneSentences.placeholder(IphonePlaceholder.TURN_OFF), null, IphonePressStyle.QUIET, enabled, false, emptyList(), emptyList(), symbol = symbol) { _, run ->
                actions.turnOffQuickUnlock()
                run.done()
            }
            QuickUnlockState.UNAVAILABLE, QuickUnlockState.NOT_ALLOWED -> Unit
        }
        return rows
    }

    /** The line for the state of [setting], as Android picks it. */
    fun stateLine(setting: QuickUnlockSetting): IphoneText = IphoneSentences.placeholder(
        when (setting.state) {
            QuickUnlockState.UNAVAILABLE -> IphonePlaceholder.QUICK_UNLOCK_UNAVAILABLE
            QuickUnlockState.NOT_ALLOWED -> IphonePlaceholder.QUICK_UNLOCK_NOT_ALLOWED
            QuickUnlockState.OFF -> IphonePlaceholder.QUICK_UNLOCK_OFF
            QuickUnlockState.ON -> IphonePlaceholder.QUICK_UNLOCK_ON
        },
    )
}
