package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.KitAside
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.SecretUse

/**
 * THE SEAM OF THESE TESTS IN CORE: the only file of the core tests that whoever builds the change may edit, and only
 * to align a name.
 *
 * Every test here of asking before showing or copying reaches the names below through this object and nowhere else.
 * Each entry says what it must MEAN; if the real code cannot keep that meaning, that is a question for a written
 * security review, not an edit.
 *
 * The ask itself is the contract's [io.silencelen.andvari.core.app.AskAgainApi] (already in the code), and the tests
 * reach it as `app as? AskAgainApi`. What is here:
 *  - the names of the kit kept on the device (no placeholder: they are in the base);
 *  - PLACEHOLDERS, each marked so: the ask's three further calls (the current one-time code, an earlier version's
 *    password, a caught login's password), named and shaped as the contract's additions name them, which are not in
 *    the code the tests were run against; and one pick of the phone's value gate. A placeholder's right-hand side is
 *    replaced with the real call, and nothing else changes. Until then the three calls fail at run time (never at
 *    compile time), and the pick reads today's fill road, which asks nothing.
 */
internal object AskTestSeam {
    // ---- the kit kept on the device (KitApi.setKitAside / resumeHeldKit, AccountSnapshot.heldKitAtReveal, EngineKit). ----

    /**
     * MEANING: the person sets the kit on show in Settings aside at its reveal ("Show it later"): it leaves the screen
     * and memory and is kept sealed on the device. True when it is now held at its reveal.
     */
    fun setKitAsideAtReveal(app: EngineAppApi, screen: KitScreen): Boolean = app.kit.setKitAside(screen) == KitAside.REVEAL_HELD

    /**
     * MEANING: the person asks, from Settings, to see the kit held at its reveal again, inside the same unlocked
     * session. What it returns is not judged by the tests: only what is on show, and what is asked, after it.
     */
    fun resumeHeldKit(app: EngineAppApi) {
        app.kit.resumeHeldKit()
    }

    /** MEANING: a kit is held on the device at its reveal, for the account open now, and none is on show. */
    fun heldKitAtReveal(app: EngineAppApi): Boolean = app.snapshot.account?.heldKitAtReveal == true

    /** MEANING: a kit's secret is in the engine's memory in the clear (a kit is on show). */
    fun kitInTheClear(app: EngineAppApi): Boolean = app.kitFlow.holdsKitInTheClear

    // ---- the ask's further calls (the contract's additions). PLACEHOLDERS. ----

    /**
     * MEANING: [AskAgainApi]'s call for the CURRENT one-time code of the item [itemId] for [use]. [onResult] is called once,
     * as `requestSecret`'s is: at once inside the grace, after the yes outside it, and with null (nothing handed out) on a
     * cancel, a lock (the lock after five wrong answers included), a later request in its place, or an item that is gone.
     * What it hands out when the use may go ahead: the code (never the stored key), or the answer that the stored key
     * makes no code; either counts as handed out, and never comes before the yes.
     * PLACEHOLDER: the real call is `ask.requestOneTimeCode(itemId, use, onResult)`.
     */
    fun requestOneTimeCode(ask: AskAgainApi, itemId: String, use: SecretUse, onResult: (Any?) -> Unit) {
        ask.requestOneTimeCode(itemId, use, onResult)
    }

    /**
     * MEANING: [AskAgainApi]'s call for an earlier password of the item [itemId], the one of its version [rev], for [use].
     * [onResult] is called once, as `requestSecret`'s is; null also when [rev] is not a version of [itemId] in this vault.
     * PLACEHOLDER: the real call is `ask.requestHistoryPassword(itemId, rev, use, onResult)`.
     */
    fun requestHistoryPassword(ask: AskAgainApi, itemId: String, rev: Long, use: SecretUse, onResult: (String?) -> Unit) {
        ask.requestHistoryPassword(itemId, rev, use, onResult)
    }

    /**
     * MEANING: [AskAgainApi]'s call for the password of a save an extension caught that waits for the person ([saveId] is
     * its id in the content's pending saves), for [use]. [onResult] is called once, as `requestSecret`'s is; null also
     * when the save is gone or was applied.
     * PLACEHOLDER: the real call is `ask.requestPendingSavePassword(saveId, use, onResult)`.
     */
    fun requestPendingSavePassword(ask: AskAgainApi, saveId: String, use: SecretUse, onResult: (String?) -> Unit) {
        ask.requestPendingSavePassword(saveId, use, onResult)
    }

    // ---- the phone's value gate, as the engine sees it. PLACEHOLDER. ----

    /**
     * MEANING: ONE pick on a phone: the person picked the row of the login [itemId] for one fill, and the value gate (the
     * only place a fill's value leaves) makes the engine calls it makes for that pick: the FILL ask where one is due, then
     * the login's values. [onResult] hears what the gate hands over for the fill: the login's credential, once, when the
     * use may go ahead; null when the ask ends with no yes. The use goes ahead with no ask inside the grace, and for the
     * one fill a fill unlock was started for (that unlock is the yes for that fill only).
     * PLACEHOLDER: no ask is wired yet; the gate reads the fill road as it does today.
     */
    fun pickToFill(app: EngineAppApi, itemId: String, onResult: (FillCredential?) -> Unit) {
        app.fillOnePick(itemId, onResult)
    }
}
