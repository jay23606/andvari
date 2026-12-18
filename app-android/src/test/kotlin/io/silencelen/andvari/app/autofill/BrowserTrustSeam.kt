package io.silencelen.andvari.app.autofill

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.Parcelable
import android.service.autofill.Dataset
import android.service.autofill.FillResponse
import android.view.autofill.AutofillManager
import io.silencelen.andvari.app.MainActivity
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.autofill.AppFillGate
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.fakes.RoboIntentSender
import java.time.Duration

/**
 * THE SEAM OF THESE TESTS: the only file of this set that whoever makes the change may edit, and only to align a name
 * (a function, a parameter, a class) with the code the change adds. The tests were written ahead of the change, from a
 * written security review; no assertion, fixture value or rig step outside this file changes without that review's
 * written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's product code does not have: today they are backed by the real calls the change is expected to use,
 * so the tests compile and the rig checks run, and the change replaces the body with a call to the product's own
 * function of that meaning. An entry that cannot keep its meaning with the real code is a question for the security
 * review, not an edit.
 */
internal object BrowserTrustSeam {

    // ---- Browser trust: who may be offered and given "Trust {browser}" ----

    /**
     * PLACEHOLDER. MEANING: the installed app under [pkg] was installed by the Play Store, or is itself a system app
     * (FLAG_SYSTEM or FLAG_UPDATED_SYSTEM_APP), read from PackageManager in andvari's own process at the moment of the
     * question. "Installed by the Play Store" is [AppFillGate.isPlayInstall]: the recorded installer is the Play
     * package AND that package is itself a system app. A failed lookup is false.
     *
     * TODAY: the product has no such check on the browser trust path. This body is the real PackageManager reading the
     * change is expected to use ([AppIdentityLookup.lookup] and [AppFillGate.isPlayInstall]); it is used by the tests
     * only to check the rig. MUST BECOME: a call to the product function the trust row, the trust card, the approval and
     * the fill-time trust all ask (for example a new TrustedBrowsers or ApprovedBrowsers function).
     *
     * Every test chooses its cases by asking this, never the rig's own labels, so a different rule (for example "only
     * browsers whose signer is pinned": `!BrowserCertPins.TABLE[pkg].isNullOrEmpty()`) is a change to this body alone,
     * made only on the security review's written word.
     */
    fun installVouched(context: Context, pkg: String): Boolean = TrustedBrowsers.installVouched(context, pkg)

    /**
     * MEANING: the store-side approval the trust card's tap makes, for [pkg] carrying [digest] (the standard base64
     * certificate digest [TrustedBrowsers.observedCertDigest] reports). True only when the approval was stored. It must
     * refuse (false, nothing stored) for an app that is not [installVouched], as it already refuses a pinned id.
     *
     * TODAY: [ApprovedBrowsers.approve]. It refuses only a pinned id. MUST BECOME: the same call, or the one the change
     * routes approvals through if it adds a parameter (an identity, a context already present here).
     */
    fun approve(context: Context, pkg: String, digest: String): Boolean = ApprovedBrowsers.approve(context, pkg, digest)

    /**
     * MEANING: whether the trust card, opened for [pkg] now, shows its Trust button (an approval can be given from it).
     *
     * TODAY: the card reads the observed digest and [ApprovedBrowsers.offer], and shows the button for every offer but
     * PINNED_MISMATCH (TrustBrowserActivity's TrustCard); a card whose digest cannot be read finishes at once. This body
     * is that rule. MUST BECOME: the rule the changed card uses (for example a new Offer value that has no button), so
     * that this answers false exactly when the card shows no Trust button.
     */
    fun cardOffersTrust(context: Context, pkg: String): Boolean {
        if (!ApprovedBrowsers.offersCard(context, pkg)) return false
        val observed = TrustedBrowsers.observedCertDigest(context, pkg) ?: return false
        return ApprovedBrowsers.offer(pkg, observed, ApprovedBrowsers.approvedDigest(context, pkg)) != ApprovedBrowsers.Offer.PINNED_MISMATCH
    }

    /** What the trust card ended with: whether it finished before it showed anything, its result code and its refill. */
    class CardOutcome(val finishedAtOnce: Boolean, val resultCode: Int, val refill: FillResponse?)

    /**
     * MEANING: the trust row's tap as the platform makes it: the trust card started from its baked intent for [pkg] and
     * [form], given window focus, left for longer than its arming delay, and then its Trust button pressed with the
     * signer the card read when it opened. [beforeTap] runs between the arming and the press (a signer change, say). A
     * card that finished at once is not pressed. Returns what the card ended with.
     *
     * TODAY: the press is TrustBrowserActivity's private approveAndRefill(pkg, digest), reached by reflection, the same
     * function the Trust button calls. MUST BECOME: the changed card's own press, by whatever name it has. If the change
     * finishes the card at once for an app that is not [installVouched], this is already right.
     */
    fun openCardAndTapTrust(context: Context, pkg: String, form: ParsedForm, beforeTap: () -> Unit = {}): CardOutcome {
        val intent = FillBinding.bake(Intent(context, TrustBrowserActivity::class.java), form).putExtra(TrustBrowserActivity.EXTRA_PKG, pkg)
        val shown = TrustedBrowsers.observedCertDigest(context, pkg)
        val controller = Robolectric.buildActivity(TrustBrowserActivity::class.java, intent).create()
        val activity = controller.get()
        val atOnce = activity.isFinishing
        if (!atOnce && shown != null) {
            controller.start().resume().visible().windowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AppFillConfirmActivity.ARM_DELAY_MS + 100))
            beforeTap()
            val press = TrustBrowserActivity::class.java.getDeclaredMethod("approveAndRefill", String::class.java, String::class.java)
            press.isAccessible = true
            press.invoke(activity, pkg, shown)
            shadowOf(Looper.getMainLooper()).idle()
        }
        val sa = shadowOf(activity)
        return CardOutcome(atOnce, sa.resultCode, authResultOf(sa.resultIntent) as? FillResponse)
    }

    /**
     * MEANING: put on this device the approval an earlier version of andvari stored for [pkg] with [digest], as it
     * stored it, without asking any rule of today's code (an update installed over an approval given before the change).
     *
     * TODAY: the approvals are the private preferences file ApprovedBrowsers keeps, one string per package. MUST BECOME:
     * unchanged, unless the change moves or migrates that store; then it writes what an older version left behind, so
     * that the migration (or the fill-time check) is what the tests see.
     */
    fun plantOldApproval(context: Context, pkg: String, digest: String) {
        context.getSharedPreferences("andvari_trusted_browsers", Context.MODE_PRIVATE).edit().putString(pkg, digest).commit()
    }

    // ---- The two answers a fill gets ----

    /**
     * MEANING: the service's direct answer to a fill request for [form] while the vault is open, built exactly as the
     * service builds it (the live browser trust, the offers, values released only for rows that carry them).
     *
     * TODAY: AndvariAutofillService.handleFill's open branch. MUST BECOME: the same lines after the change (a new
     * argument the change gives buildUnlockedResponse, or a call the service makes instead).
     */
    fun directResponse(context: Context, content: VaultContent, form: ParsedForm): FillResponse? {
        val trusted = TrustedBrowsers.isTrusted(context, form.appPackage)
        return DatasetBuilder.buildUnlockedResponse(
            context, ContentFill.offersFor(content, form, trusted), form, trusted, inlineRequest = null, throughApp = false,
        ) { id -> ContentFill.release(content, id) }
    }

    /**
     * MEANING: the result an "Unlock andvari" row hands back once the vault is open (the unlock's own fast path when it
     * was already open, or after the person unlocked), for the form the service baked.
     *
     * TODAY: AutofillUnlockActivity.finishFromContent. MUST BECOME: the same lines after the change.
     */
    fun unlockResult(context: Context, content: VaultContent, form: ParsedForm): FillResponse? {
        val trusted = TrustedBrowsers.isTrusted(context, form.appPackage)
        return DatasetBuilder.responseForUnlocked(context, form, ContentFill.offersFor(content, form, trusted), null, null) { id ->
            ContentFill.release(content, id)
        }
    }

    // ---- Values after a lock: the gate on rows that fill on a pick ----

    /** Windows a row may open that are NOT the gate: each shows itself to the person, or is the app. */
    private val NOT_THE_GATE = setOf(
        MainActivity::class.java.name,
        AppFillConfirmActivity::class.java.name,
        CardFillConfirmActivity::class.java.name,
        FillChooserActivity::class.java.name,
        TrustBrowserActivity::class.java.name,
        AutofillUnlockActivity::class.java.name,
    )

    /**
     * MEANING: the launch intent of the authentication that guards [dataset] when that authentication is andvari's
     * value gate: a window of andvari's own that shows nothing, reads the vault again, and hands back this one row's
     * values only while the vault is open. Null when the row has no authentication, or its authentication opens one of
     * the windows that show themselves ([NOT_THE_GATE]).
     *
     * TODAY: the row's authentication sender (the hidden Dataset.getAuthentication, as the other autofill tests read
     * it), its PendingIntent's saved intent. No value row has one today, so this is null for every value row. MUST
     * BECOME: unchanged if the gate is a dataset authentication (the route the review asks for). If the change guards
     * rows another way, this returns that guard's launch intent.
     */
    fun valueGateOf(dataset: Dataset): Intent? {
        val sender = Dataset::class.java.getMethod("getAuthentication").invoke(dataset) ?: return null
        val intent = shadowOf((sender as RoboIntentSender).pendingIntent).savedIntent ?: return null
        val name = intent.component?.className ?: return null
        return intent.takeUnless { name in NOT_THE_GATE }
    }

    /**
     * What a gate handed back. [dataset] is the authentication result when it is a Dataset (the shape a dataset's
     * authentication must return); [stillShowing] is true when the gate's window had not finished once started and
     * the main looper ran dry (a gate that waits for the person).
     */
    class GateAnswer(val resultCode: Int, val dataset: Dataset?, val response: FillResponse?, val stillShowing: Boolean)

    /**
     * MEANING: the platform firing a gate: the gate's activity started from [gate] (the sender's saved intent; the
     * platform's own fill-in extras are not needed by a gate that reads only its bake) and run until its main looper is
     * idle. Returns what it handed back.
     *
     * TODAY: no gate exists, so this is never reached on today's code (each test stops earlier, at a gate that is not
     * there). MUST BECOME: unchanged, unless the gate needs a step this does not take (a resume, a fill-in extra); then
     * that step, and nothing that changes what the gate is given about the vault.
     */
    fun runGate(gate: Intent): GateAnswer {
        @Suppress("UNCHECKED_CAST")
        val cls = Class.forName(checkNotNull(gate.component).className) as Class<Activity>
        val controller = Robolectric.buildActivity(cls, Intent(gate)).create()
        val started = !controller.get().isFinishing
        if (started) controller.start().resume()
        shadowOf(Looper.getMainLooper()).idle()
        val activity = controller.get()
        val sa = shadowOf(activity)
        val result = authResultOf(sa.resultIntent)
        val answer = GateAnswer(sa.resultCode, result as? Dataset, result as? FillResponse, !activity.isFinishing)
        // Read, the gate is ended: one left started (waiting on its ask) would stay into later tests.
        runCatching { if (!activity.isDestroyed) (if (started) controller.pause().stop() else controller).destroy() }
        return answer
    }

    private fun authResultOf(intent: Intent?): Parcelable? {
        @Suppress("DEPRECATION")
        return intent?.extras?.getParcelable(AutofillManager.EXTRA_AUTHENTICATION_RESULT)
    }
}
