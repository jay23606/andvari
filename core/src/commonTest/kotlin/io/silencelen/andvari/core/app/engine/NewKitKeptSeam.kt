package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.client.onboard.KitBeforeSend
import io.silencelen.andvari.core.client.onboard.RevealedKit

/**
 * Every name the new-kit tests read that the change must give. Each entry says what it MEANS; its body is a
 * placeholder that reads today's code. The change replaces a body so that it keeps that meaning (and changes nothing
 * else in the tests): a new result type, a new hand-over hook or a new line key is named here and nowhere else.
 *
 * Two layers are read:
 * - the rotation itself ([io.silencelen.andvari.core.client.account.WireAccountSettings.rotateKit]): what its result
 *   hands over and what it says;
 * - the app's Settings screen ([io.silencelen.andvari.core.app.RecoveryApi.makeKit] and the kit screen of
 *   [io.silencelen.andvari.core.app.AccountSnapshot.kit]): what the person is shown and told.
 */
internal object NewKitKeptSeam {

    // ---- the rotation's result ----

    /**
     * The new kit's groups (the 11 groups of its secret, in order) that the rotation handed over to the person, through its
     * result [r] or to its hand-over hook just before the request was sent ([before]), or null when it handed none over.
     * Placeholder (today's code): the groups of [Reauthed.Done], else the groups the hook was given.
     */
    fun handedGroups(r: Reauthed<RevealedKit>, before: KitBeforeSend?): List<String>? = (r as? Reauthed.Done)?.value?.groups ?: before?.groups

    /**
     * The new secret's bytes as [r] holds them for the hand-over (the very array a later [doneWith] zeroes), or null when
     * [r] holds none. Placeholder: the kit's own copy in [Reauthed.Done].
     */
    fun handedSecret(r: Reauthed<RevealedKit>): ByteArray? = (r as? Reauthed.Done)?.value?.secret

    /**
     * The person is done with what [r] handed over (it was saved, checked or left): everything [r] holds of the new
     * secret is zeroed. Placeholder: [RevealedKit.wipe].
     */
    fun doneWith(r: Reauthed<RevealedKit>) {
        (r as? Reauthed.Done)?.value?.wipe()
    }

    /**
     * [r] says that the server took the new kit: the old kit no longer works and the new one must be saved now. Never a
     * refusal, never "no change". Placeholder: [Reauthed.Done].
     */
    fun saysMade(r: Reauthed<RevealedKit>): Boolean = r is Reauthed.Done

    /**
     * [r] says that the kit may have changed: the request left this device and no usable answer came, so the server may
     * have taken the new kit (and the old one may no longer work). Placeholder: [Reauthed.Unknown], whose own words are
     * "the change may have landed".
     */
    fun saysMayHaveChanged(r: Reauthed<RevealedKit>): Boolean = r == Reauthed.Unknown

    // ---- the app's Settings screen ----

    /**
     * What "Make a new recovery kit" answers when the server took the new kit, whatever was wrong with the rest of its
     * answer. Placeholder: [RecoveryChangeResult.DONE], the answer of a kit made in full.
     */
    val MADE_RESULTS: Set<RecoveryChangeResult> = setOf(RecoveryChangeResult.DONE)

    /**
     * What "Make a new recovery kit" answers when its request left and no usable answer came (the kit may have changed).
     * PLACEHOLDER: [RecoveryChangeResult.DONE] (the kit is on screen); the change names the answer it gives.
     */
    val MAY_HAVE_CHANGED_RESULTS: Set<RecoveryChangeResult> = setOf(RecoveryChangeResult.DONE)

    /**
     * The new kit's groups that the Settings kit screen hands to the person now (shown, printed or saved), or null when
     * none are. Placeholder: the kit document of the Settings kit screen, readable on its reveal only.
     */
    fun shownGroups(app: EngineAppApi): List<String>? =
        app.snapshot.account?.kit?.let { app.kit.kitDocument(it)?.groups }

    /**
     * The line the Settings kit screen shows with the kit about how things stand at the server, or null. PLACEHOLDER:
     * [io.silencelen.andvari.core.app.KitScreen.notKeptLine], the one slot a kit screen has today for "this kit is the
     * account's only kit"; the change names the slot it uses.
     */
    fun lineOn(app: EngineAppApi): CopyKey? = app.snapshot.account?.kit?.earlierKitVoidLine

    /**
     * The words for "the kit was made, any earlier kit no longer works, save it now": existing words that say exactly
     * that. The Settings road may be given approved words of its own; then this names them.
     */
    val MADE_SAVE_NOW_LINE: CopyKey = CopyKey.KIT_NOT_KEPT_HERE

    /**
     * The words for "your kit may have changed: the server may have taken this new kit, so save it now; your earlier kit
     * may no longer work". PLACEHOLDER: no existing line says this. Null until the approved line exists.
     */
    val MAY_HAVE_CHANGED_LINE: CopyKey? = CopyKey.KIT_ANSWER_LOST_KEEP_BOTH
}
