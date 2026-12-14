package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.AutofillVault
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExtensionAvailability
import io.silencelen.andvari.core.app.ExtensionGate
import io.silencelen.andvari.core.app.ExtensionUnlock
import io.silencelen.andvari.core.app.FillPickAsk
import io.silencelen.andvari.core.app.PasskeyAnswer
import io.silencelen.andvari.core.app.SaveNotQueued
import io.silencelen.andvari.core.iphone.IphoneSentences
import io.silencelen.andvari.core.iphone.IphoneText

/**
 * The words of the confirm the AutoFill list shows before it releases a login of another website
 * ([IosExtensionWords.of]): its [title], its [line], the press that fills ([fill]) and the one that does not ([cancel]).
 */
class IosFillAskWords internal constructor(val title: String, val line: String, val fill: String, val cancel: String)

/**
 * The sentence the iPhone's filling extension says for each answer of the new fill that is not a fill. The sentences of
 * a gate, an unlock and an availability are the earlier layer's, word for word: each of those answers names one of
 * [AutofillVault]'s constants for the same situation and nothing is typed again here. A reason a save was not queued
 * ([SaveNotQueued]) names a key of the shared copy ([CopyKey]) instead, drawn as the iPhone draws a key
 * ([IphoneSentences.key]): a placeholder while the key waits for its words. An answer that needs no sentence (a fill, a
 * cancelled prompt, a closed fill, a fill that may start) answers null. Every `when` is exhaustive with no `else`, so a
 * new gate, answer or reason stops the compile here. Two sentences have no answer behind them and stand here: the one
 * shown when andvari is chosen as the phone's AutoFill provider ([providerChosen]), and the one for a list with nothing
 * in it ([nothingToList]).
 */
object IosExtensionWords {
    private const val PROVIDER_CHOSEN = "To fill passwords with andvari, sign in to andvari on this iPhone, turn on Quick unlock in andvari's Settings, then unlock andvari once."
    private const val NO_LOGINS = "No logins to fill here yet. Add one in andvari."
    private const val NO_CODES = "No one-time codes to fill here yet. Add one to a login in andvari."

    /** The sentence shown when andvari has just been chosen as the phone's AutoFill provider. */
    fun providerChosen(): String = PROVIDER_CHOSEN

    /**
     * The sentence for a list with nothing to fill. [oneTimeCodes] says the list is for a one-time code, and [anyLogin]
     * that logins stand for this place before those without a code were left out: only both together say that a code
     * is what is missing; every other empty list says no login is there.
     */
    fun nothingToList(oneTimeCodes: Boolean, anyLogin: Boolean): String =
        if (oneTimeCodes && anyLogin) NO_CODES else NO_LOGINS

    /** The sentence for a gate that refused. */
    fun of(gate: ExtensionGate): String = when (gate) {
        ExtensionGate.NOTHING_TO_FILL -> AutofillVault.NO_SNAPSHOT
        ExtensionGate.NO_BIOMETRIC -> AutofillVault.NO_BIOMETRIC
        ExtensionGate.POLICY_FORBIDS -> AutofillVault.FORBIDDEN
        ExtensionGate.POLICY_STALE -> AutofillVault.POLICY_UNSEEN
        ExtensionGate.PASSWORD_DUE -> AutofillVault.EXPIRED
    }

    /** The sentence for an unlock's answer, or null where the answer needs none. */
    fun of(unlock: ExtensionUnlock): String? = when (unlock) {
        ExtensionUnlock.Unlocked -> null
        is ExtensionUnlock.Refused -> of(unlock.gate)
        ExtensionUnlock.Cancelled -> null
        ExtensionUnlock.UseApp -> AutofillVault.USE_APP
        ExtensionUnlock.KeyGone -> AutofillVault.NOT_ENROLLED
        ExtensionUnlock.FillCopyAbsent -> AutofillVault.NO_SNAPSHOT
        ExtensionUnlock.FillCopyUnreadable -> AutofillVault.USE_APP
        ExtensionUnlock.Closed -> null
    }

    /** The sentence for an availability, or null while a fill may start. */
    fun of(availability: ExtensionAvailability): String? = when (availability) {
        is ExtensionAvailability.Ready -> null
        is ExtensionAvailability.Refused -> of(availability.gate)
    }

    /**
     * The sentence for a save that was not queued, by its [reason]. Needs no fill: where the AutoFill part could not
     * start, [SaveNotQueued.FAULT]'s sentence is the one to say.
     */
    fun of(reason: SaveNotQueued): String = IphoneSentences.key(key(reason)).shown()

    /** The key of the shared copy whose sentence [of] says for [reason]: one key for each reason. */
    fun key(reason: SaveNotQueued): CopyKey = when (reason) {
        SaveNotQueued.NO_PUBLISHED_KEY -> CopyKey.SAVE_NOT_KEPT_NO_ACCOUNT
        SaveNotQueued.NOT_TAKEN -> CopyKey.SAVE_NOT_KEPT_NOT_TAKEN
        SaveNotQueued.QUEUE_FULL -> CopyKey.SAVE_NOT_KEPT_QUEUE_FULL
        SaveNotQueued.FAULT -> CopyKey.SAVE_NOT_KEPT_FAULT
        SaveNotQueued.APP_ID_NOT_A_SITE -> CopyKey.SAVE_NOT_KEPT_APP_ID
    }

    /**
     * The words of the confirm the list shows before it releases a login that is not for the website asking ([ask]),
     * drawn as the iPhone draws a key: its title, its line with the sites in its slots (core's host form), and its two
     * controls.
     */
    fun of(ask: FillPickAsk): IosFillAskWords = IosFillAskWords(
        title = IphoneSentences.key(ask.title).shown(),
        line = IphoneText.of(ask.line, *ask.values.toTypedArray()).shown(),
        fill = IphoneSentences.key(ask.fill).shown(),
        cancel = IphoneSentences.key(ask.cancel).shown(),
    )

    /**
     * The sentence for how making a passkey ended, by its [answer]: an excluded, an unsupported and a not kept passkey
     * each have one (not kept says the same whatever kept it from being kept); a made passkey needs none, and a malformed
     * request is cancelled with none.
     */
    fun of(answer: PasskeyAnswer): String? = key(answer)?.let { IphoneSentences.key(it).shown() }

    /** The key of the shared copy whose sentence [of] says for [answer]; null where it says none. */
    fun key(answer: PasskeyAnswer): CopyKey? = when (answer) {
        PasskeyAnswer.MADE -> null
        PasskeyAnswer.EXCLUDED -> CopyKey.PASSKEY_NOT_MADE_EXCLUDED
        PasskeyAnswer.NOT_SUPPORTED -> CopyKey.PASSKEY_NOT_MADE_NOT_SUPPORTED
        PasskeyAnswer.NOT_KEPT -> CopyKey.PASSKEY_NOT_MADE_NOT_KEPT
        PasskeyAnswer.INVALID -> null
    }
}
