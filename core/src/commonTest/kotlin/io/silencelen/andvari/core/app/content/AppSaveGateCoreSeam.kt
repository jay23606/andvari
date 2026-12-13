package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.PendingSaveView
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.client.autofill.AppFillGate
import io.silencelen.andvari.core.crypto.CryptoProvider

/**
 * THE SEAM OF THE CORE TESTS of this set: the only core test file that whoever makes the change may edit, and only to
 * align a name (a function, a parameter, a class, a field) with the code the change adds. The tests were written ahead
 * of the change, from a written security review; no assertion, fixture value or rig step outside this file changes
 * without that review's written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's code does not have: today they compile against the real calls and do not do what they mean, so the
 * tests that need them fail; the change replaces the body with a call to the product's own code of that meaning. An
 * entry that cannot keep its meaning with the real code is a question for the security review, not an edit.
 */
internal object AppSaveGateCoreSeam {

    /**
     * What the phone's save sheet knew about the app that asked to save, read at save time from the same gate the fill
     * asks: [verdict] is that gate's verdict for the app ([AppFillGate.decide]), [label] the app's own label as the
     * phone read it (null when it could not be read).
     */
    class AskingApp(val verdict: AppFillGate.Verdict, val label: String?)

    /**
     * MEANING: the phone's autofill service queues one login typed in the app [pkg] (its address is
     * `androidapp://` and the package), carrying what it knew of the app at save time ([app]: the gate's verdict and the
     * app's label), sealed with the rest of the capture, so that the vault, when it reads the queue later, knows whether
     * the app was one the gate fills without asking.
     *
     * NOW: [ContentCapture.queue] with the app's address and its new last parameter, [ContentCapture.AppAtSave], which
     * carries [app] whole (the service's own call, through AutofillSave.capture).
     */
    fun queueFromApp(
        store: SaveQueueStore,
        crypto: CryptoProvider,
        pkg: String,
        username: String,
        password: String,
        nowMs: Long,
        app: AskingApp,
    ): SaveQueued {
        val site = checkNotNull(ContentCapture.appSite(pkg)) { "rig: $pkg is a package" }
        return ContentCapture.queue(store, crypto, site, username, password, nowMs, ContentCapture.AppAtSave(app.verdict, app.label))
    }

    /**
     * MEANING: an app capture exactly as an earlier version of andvari queued it, with no verdict and no label (one
     * waiting in the queue on a phone that then installs the change).
     *
     * TODAY: [SaveQueue.enqueue] with the app's address and the autofill source, which is what today's service writes.
     * MUST BECOME: unchanged, unless the change alters what [SaveQueue.enqueue] writes; then a body that writes the old
     * sealed form (the capture without the new fields) into [store].
     */
    fun queueAsAnEarlierVersionDid(store: SaveQueueStore, crypto: CryptoProvider, pkg: String, username: String, password: String, nowMs: Long): SaveQueued =
        SaveQueue.enqueue(store, crypto, "androidapp://$pkg", username, password, nowMs, ContentCapture.SOURCE)

    /**
     * The update step a listed capture is: the app that asked ([appLabel], null when its label was not known, and
     * [appPackage]) and the saved login it would update ([login]: the login's name, or its address when it has none).
     */
    class Step(val appLabel: String?, val appPackage: String, val login: String)

    /**
     * MEANING: the update step [view] is, when it is a capture from an app the gate would not fill without
     * asking that would replace a saved login's password; null for any other listed capture.
     *
     * NOW: read from [PendingSaveView.app], the field the change adds (label, package, login).
     */
    fun stepOf(view: PendingSaveView): Step? = view.app?.let { Step(it.label, it.packageName, it.login) }

    /**
     * MEANING: the person's yes on the step: "Update password".
     *
     * TODAY: [VaultContent.confirmPendingSave], the listed capture's Save. MUST BECOME: unchanged, or the step's own call.
     */
    suspend fun confirm(content: VaultContent, id: String): ActionResult = content.confirmPendingSave(id)

    /**
     * MEANING: the person's no on the step: "Keep current password". Writes nothing.
     *
     * TODAY: [VaultContent.discardPendingSave]. MUST BECOME: unchanged, or the step's own call.
     */
    suspend fun decline(content: VaultContent, id: String): ActionResult = content.discardPendingSave(id)
}
