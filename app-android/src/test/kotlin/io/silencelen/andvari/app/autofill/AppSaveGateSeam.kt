package io.silencelen.andvari.app.autofill

import android.content.Context
import io.silencelen.andvari.app.trust.Placeholder
import io.silencelen.andvari.app.trust.UiText
import io.silencelen.andvari.app.trust.pendingSaveControls
import io.silencelen.andvari.app.trust.pendingSaveLines
import io.silencelen.andvari.core.app.PendingSaveView
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.client.autofill.AppFillGate
import io.silencelen.andvari.core.crypto.CryptoProvider

/**
 * THE SEAM OF THE ANDROID TESTS of this set: the only Android test file of this set that whoever makes the change may
 * edit, and only to align a name (a function, a parameter, a class, a copy key, a source marker) with the code the
 * change adds. The tests were written ahead of the change, from a written security review; no assertion, fixture value
 * or rig step outside this file changes without that review's written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's code does not have: today they compile against the real calls and do not do what they mean, so the
 * tests that need them fail; the change replaces the body with a call to the product's own code of that meaning. An
 * entry that cannot keep its meaning with the real code is a question for the security review, not an edit.
 */
internal object AppSaveGateSeam {

    // ---- The gate: one function, asked by the fill and by the save ----

    /**
     * MEANING: the name of the ONE product function that reads the asking app's identity from PackageManager in
     * andvari's own process, reads the signer this phone remembered for it, and asks [AppFillGate.decide]. The fill asks
     * it before it releases an app login; after the change the save asks it too. No other function calls
     * [AppFillGate.decide].
     *
     * TODAY: DatasetBuilder.appGateFor(context, form). MUST BECOME: the name of that function after the change (the same,
     * or the shared function both paths call if the change moves it).
     */
    const val GATE_FUNCTION = "appGateFor"

    /**
     * MEANING: the gate's verdict for the app installed under [pkg] now, as the fill would get it; null for a package the
     * gate does not judge (a known browser's id).
     *
     * TODAY: [DatasetBuilder.appGateFor] on a form of that package (it reads only the package). MUST BECOME: a call to
     * [GATE_FUNCTION] after the change.
     */
    fun gateVerdict(context: Context, pkg: String): AppFillGate.Verdict? =
        DatasetBuilder.appGateFor(context, ParsedForm(emptyList(), pkg))?.verdict

    // ---- The save sheet ----

    /**
     * The save path: each entry is a source file under app-android/src/main/kotlin and the start of a function in it.
     * Their bodies together are what onSaveRequest runs on a capture once it has read the submitted structure.
     *
     * TODAY: onSaveRequest alone. MUST BECOME: onSaveRequest, plus each product function it hands the capture to on the
     * way to the queue (for example a new AutofillSave function), so that a call made in any of them counts.
     */
    val SAVE_PATH: List<Pair<String, String>> = listOf(
        "io/silencelen/andvari/app/autofill/AndvariAutofillService.kt" to "override fun onSaveRequest(",
        "io/silencelen/andvari/app/autofill/AutofillSave.kt" to "fun fromSheet(",
    )

    /**
     * MEANING: what the phone does with a login the person submitted on the system's save sheet, once it
     * has read the submitted structure into [raw]: everything onSaveRequest does after that point, the gate's verdict
     * read at this moment included, into [queue] sealed with [crypto], under [session], at [nowMs]. Null where it ends
     * without an outcome (andvari's own screens).
     *
     * NOW: [AutofillSave.fromSheet], the product function onSaveRequest hands the capture to (listed in [SAVE_PATH]),
     * with this queue, crypto, session and clock passed in.
     */
    fun saveFromSheet(
        context: Context,
        queue: SaveQueueStore,
        crypto: CryptoProvider,
        raw: SavedCredentials,
        session: AutofillSave.SaveSession,
        nowMs: Long,
    ): AutofillSave.Outcome? = AutofillSave.fromSheet(context, queue, crypto, raw, session, nowMs)

    // ---- The update step, in the list of logins from autofill to check ----

    /** The update step a listed capture is: the asking app ([appLabel], null when unknown, and [appPackage]) and the saved login it would update. */
    class Step(val appLabel: String?, val appPackage: String, val login: String)

    /**
     * MEANING: the update step [view] is, when it is a capture from an app the gate would not fill without
     * asking that would replace a saved login's password; null for any other listed capture.
     *
     * NOW: read from [PendingSaveView.app], the field the change adds (label, package, login).
     */
    fun stepOf(view: PendingSaveView): Step? = view.app?.let { Step(it.label, it.packageName, it.login) }

    /**
     * The step's copy keys, the approved words for the update step, by the name of their [Placeholder] entry. The tests
     * look each up by name and never read its words.
     *
     * NOW: the five [Placeholder] entries the change adds, under these same names.
     */
    const val KEY_TITLE = "APP_UPDATE_TITLE"
    const val KEY_LINE = "APP_UPDATE_LINE"
    const val KEY_NOT_VERIFIED = "APP_UPDATE_NOT_VERIFIED"
    const val KEY_UPDATE = "APP_UPDATE_CONFIRM"
    const val KEY_KEEP = "APP_UPDATE_KEEP"

    /**
     * MEANING: every line one listed capture's row draws, in order, from the row's first line to the last
     * one before its controls (the user name line and the capture's own detail sentence may be left out: they are drawn
     * from the view's fields as plain text). A pure function the screen draws from.
     *
     * NOW: [pendingSaveLines] (VaultItemsScreens), the function the row draws its lines from ([STEP_LINES_CALL]).
     */
    fun stepLines(view: PendingSaveView): List<UiText> = pendingSaveLines(view)

    /**
     * MEANING: the controls one listed capture's row draws, in order. A pure function the screen draws from.
     *
     * NOW: [pendingSaveControls] (VaultItemsScreens), the function the row draws its controls from
     * ([STEP_CONTROLS_CALL]).
     */
    fun stepControls(view: PendingSaveView): List<Placeholder> = pendingSaveControls(view)

    /** Where the rows are drawn: the screen file under app-android/src/main/kotlin, the section, and the loop over listed captures. */
    const val SCREEN_FILE = "io/silencelen/andvari/app/trust/VaultItemsScreens.kt"
    const val SCREEN_SECTION = "private fun AutofillSavesSection("
    const val ROWS_LOOP = "state.pendingSaves.forEach"

    /** MEANING: how the screen calls [stepLines]'s product function and [stepControls]'s. NOW: each row calls both. */
    const val STEP_LINES_CALL = "pendingSaveLines("
    const val STEP_CONTROLS_CALL = "pendingSaveControls("

    /** MEANING: the call the row's confirm control makes. TODAY: the row's Save it. MUST BECOME: unchanged, or the step's own confirm call. */
    const val CONFIRM_CALL = "c.confirmPendingSave("
}
