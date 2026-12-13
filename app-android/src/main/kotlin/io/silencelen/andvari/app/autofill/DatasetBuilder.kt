package io.silencelen.andvari.app.autofill

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.autofill.Dataset
import android.service.autofill.FillResponse
import android.service.autofill.InlinePresentation
import android.service.autofill.Presentations
import android.service.autofill.SaveInfo
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.RemoteViews
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import com.silencelen.andvari.R
import io.silencelen.andvari.app.MainActivity
import io.silencelen.andvari.app.passkey.RequestCodes
import java.security.SecureRandom
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.app.browserLabel
import io.silencelen.andvari.core.client.autofill.AppFillGate
import io.silencelen.andvari.core.client.autofill.BrowserCertPins
import io.silencelen.andvari.core.client.autofill.CardFill
import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FillTarget
import io.silencelen.andvari.core.client.autofill.UriMatch

/**
 * Turns matched vault items into a [FillResponse]. LOGIN matching is PER FIELD: each field's
 * [FillTarget] embeds that field's own frame domain (only when the requesting package is a
 * trusted browser — otherwise null → androidapp:// package matching only), so one frame's
 * domain can never fill another frame's field. CARD datasets (0.7.0) are appended after the
 * login datasets under the same [MAX_DATASETS] cap — with [loginDatasetCap]'s [U20] headroom
 * so login rows can't consume every slot on a card-eligible form: every `type=="card"` item is offered
 * (deliberately NOT UriMatch-bound — wallet posture), values planned by the pure core
 * [CardFill.plan] (focused-frame-only fill + type-pinning), gated by an EXPLICIT browser-trust
 * check (a known-but-untrusted browser gets ZERO card datasets). WHAT each row holds
 * is [FillPlan]'s: card values ride a row only in a verified browser; in any
 * other app a card row carries no value and leads to [CardFillConfirmActivity]. Provides a dropdown
 * (RemoteViews) menu presentation always, plus an inline presentation when an
 * InlineSuggestionsRequest is present (API 30+). Item plaintext is read only from the
 * already-decrypted VaultItems; card presentations show brand + last4 + expiry ONLY.
 */
object DatasetBuilder {
    const val MAX_DATASETS = 10

    /**
     * The authentication activities' entry point: gate the browser trust and build the unlocked
     * response (or null) for [form] — the form the SERVICE parsed and baked into the PendingIntent
     * ([FillBinding]). Security review 2026-10 (root cause G): this used to take the activity's
     * `EXTRA_ASSIST_STRUCTURE` and parse it here, but that structure is delivered through the host
     * app and so names whatever package and web domains the host likes. It takes no structure now,
     * so no caller can re-derive identity from one.
     */
    fun responseForUnlocked(
        context: Context,
        form: ParsedForm,
        items: List<VaultItem>,
        inlineRequest: InlineSuggestionsRequest?,
        trace: AutofillDebugLog.FillTrace? = null,
        release: (String) -> VaultItem?,
    ): FillResponse? {
        trace?.pkg = form.appPackage.ifEmpty { null }
        trace?.setForm(form)
        trace?.setTrust(context, form)
        // This answer carries the dropdown's rows only (below), whatever the keyboard asked for.
        trace?.inline = false
        if (!form.fillable) return null // no login fields and no PAN-anchored card form
        // An authentication result: it travels through the requesting app. Its rows are the dropdown's alone: the
        // window that asked took the focus, so the keyboard is down when it closes, and a row in the keyboard's strip
        // would show only after the next tap. The dropdown is anchored to the field and shows at once.
        return buildUnlockedResponse(context, items, form, TrustedBrowsers.isTrusted(context, form.appPackage), null, trace, throughApp = true, release = release)
    }

    /**
     * [throughApp]: the response is an authentication RESULT, which travels through the requesting app's process
     * ([FillPlan.resultRows]); false only for the service's direct response, which stays with the system ([FillPlan.rows]).
     * [items] are offers ([ContentFill.offersFor]); [release] asks the shared code for one item's values. No row carries
     * them: a login's offer stands in (its value gate reads the login on a pick), so [release] is called only for a card,
     * whose values give its masked line and the fields it fills.
     */
    fun buildUnlockedResponse(
        context: Context,
        items: List<VaultItem>,
        form: ParsedForm,
        trusted: Boolean,
        inlineRequest: InlineSuggestionsRequest?,
        trace: AutofillDebugLog.FillTrace? = null,
        throughApp: Boolean,
        release: (String) -> VaultItem?,
    ): FillResponse? {
        // A login row the platform fills on a pick holds no value (its gate reads the login when it is picked), so a
        // login's offer stands in for its values and nothing of it is released now. A card's values are read for its
        // masked line and for which of the frame's fields it fills; they never ride the row either.
        val standIn = { id: String -> items.firstOrNull { it.itemId == id && it.doc.type == "login" } ?: release(id) }
        val datasets = buildDatasets(context, items, form, trusted, inlineRequest, throughApp, standIn)
        trace?.let { annotate(it, items, form, trusted, datasets.size) }
        // Only offer "Save to andvari?" where the saved login could actually FILL later: a native app
        // (matches by package) or a TRUSTED browser. In an UNTRUSTED known browser the fill path nulls
        // the web host, so a saved `https://host` login would never match there — a dead item. Skipping
        // save keeps save/fill symmetric: the user trusts the browser once, then both work.
        val offerSave = offersSave(form.appPackage, trusted, AutofillSave.takesSaves(context), isWebPage(form))
        val fillCapable = form.appPackage !in BrowserCertPins.TABLE || trusted
        if (datasets.isEmpty()) {
            // Honest failure (never absolute silence): the form HAS fillable fields —
            // classified USERNAME/PASSWORD or CC_* fields only, the gate that keeps this
            // row off every plain text box — so offer a single "Open andvari" row instead
            // of vanishing. Bitwarden/1Password convention; tapping launches the app.
            // A known-untrusted browser (== !fillCapable) gets the "Trust {browser}" onboarding row
            // instead of the generic "Open andvari" — surfaces the one-tap fix where the wall is.
            // The trust row only where the trust card may be shown ([ApprovedBrowsers.offersCard]): any other app under a
            // browser's id gets the generic row, which opens andvari and fills nothing.
            val trustRow = !fillCapable && ApprovedBrowsers.offersCard(context, form.appPackage)
            val fallback = (if (trustRow) trustBrowserDataset(context, form, inlineRequest) else openAppDataset(context, form, inlineRequest)) ?: return null
            val rb = FillResponse.Builder().addDataset(fallback)
            if (offerSave) saveInfoFor(form)?.let { rb.setSaveInfo(it) } // offer save even when nothing matched
            val response = runCatching { rb.build() }.getOrNull()
            // Only a DELIVERED row justifies the confident NO_URI_MATCH label downstream
            // (finishFromBuild); a failed build must read as UNKNOWN, not "no match".
            trace?.fallbackRowShown = response != null
            return response
        }
        val b = FillResponse.Builder()
        datasets.forEach { b.addDataset(it) }
        if (offerSave) saveInfoFor(form)?.let { b.setSaveInfo(it) }
        return b.build()
    }

    /**
     * A `SaveInfo` only while saving runs on the new code. It does now:
     * a save is sealed and queued for the content ([AutofillSave]), never handed to the old confirm.
     */
    internal const val SAVING_RUNS_ON_NEW_CODE = true

    /**
     * Whether a response for [appPackage] offers "Save to andvari?": only while [SAVING_RUNS_ON_NEW_CODE], only while
     * the session takes saves ([sessionTakes]: not under a copy the server signed out, nor a stopped server; see
     * [AutofillSave.sessionTakesSaves]), and only where the saved login could fill later (a native app, or a trusted
     * browser). Never for a web page shown inside an app that is not a verified browser
     * ([webPage]: a field of the form carries a web domain); [AutofillSave.captureSite] refuses such a capture too.
     */
    internal fun offersSave(appPackage: String, trusted: Boolean, sessionTakes: Boolean, webPage: Boolean = false): Boolean =
        SAVING_RUNS_ON_NEW_CODE && sessionTakes && (appPackage !in BrowserCertPins.TABLE || trusted) && (trusted || !webPage)

    /** A2: the form belongs to a web page (a login or card field carries a web domain, or is an HTML field: A3). */
    internal fun <I> isWebPage(form: FormOf<I>): Boolean =
        (form.fields + form.ccFields).any { it.webDomain != null || it.isHtml }

    /** The ids that trigger the save UI, and the ids that merely ride along with it. */
    data class SaveTrigger<T>(val required: List<T>, val optional: List<T>)

    /**
     * Which fields must CHANGE before Android offers "Save to andvari?", and which are only
     * carried to onSaveRequest. Factored pure (and generic over the id type) because
     * `SaveInfo` cannot be constructed in a JVM unit test — the loginDatasetCap idiom, and the
     * only red-when-reverted coverage this rule gets.
     *
     * **The password field(s) are the SOLE login trigger; the username is OPTIONAL.**
     *
     * The precise condition, established on-device 2026-08-22 (drill
     * `andvari-internal/drills/autofill-formlab`, five form shapes on a real phone), because the
     * obvious reading of the framework contract is WRONG in a way that matters: the save UI is
     * suppressed when a REQUIRED field is **EMPTY at commit** — not merely "unchanged". Measured:
     *
     *  - username present and TYPED           → prompt (fine)
     *  - username field ABSENT entirely       → prompt (fine — it was never required)
     *  - username present but PREFILLED       → prompt (fine — a prefilled value satisfies it)
     *  - **username present but left EMPTY**  → **NO PROMPT** ← the reported bug
     *
     * So the half-working case is a form that HAS a username field the user leaves blank — a
     * password- or PIN-only sign-in that still carries one, or a field StructureParser classified
     * optimistically. Fill kept working, save never fired (owner report 2026-08-22). Demoting the
     * username to optional makes the password the only required id, which is exactly this case.
     *
     * This is the same correction a card anchor gets here ([ccAnchor] is ONE required id, for
     * the same reason: requiring every PAN-ish field would suppress the prompt whenever one
     * stays empty; [saveInfoFor] passes none while cards from autofill are not kept). Demoting the username costs nothing: `setOptionalIds` still delivers its value
     * to onSaveRequest when the user did type one, and SaveConfirmActivity already handles a
     * null/empty username end to end (its planFor has an explicit no-username branch).
     */
    fun <T> saveTrigger(passwords: List<T>, usernames: List<T>, ccAnchor: T?, ccAll: List<T>): SaveTrigger<T> {
        val required = if (passwords.isNotEmpty()) passwords else listOfNotNull(ccAnchor)
        // Usernames ride along only on a login form; a card-only form has no login half to carry.
        val ride = if (passwords.isNotEmpty()) ccAll + usernames else ccAll
        return SaveTrigger(required, ride.filterNot { it in required }.distinct())
    }

    /**
     * SaveInfo for "Save to andvari?" — the login rule: watch the form's username + password
     * fields and REQUIRE a password (SAVE_DATA_TYPE_PASSWORD [+USERNAME]). Which of those ids
     * actually TRIGGERS the prompt is decided by [saveTrigger] — password-only since
     * 2026-08-22, read its KDoc before widening it back. The save types are only what a save
     * from autofill keeps ([AutofillSave.capture]: the user name and the password), never
     * SAVE_DATA_TYPE_CREDIT_CARD: the system dialog must not offer to save a card that is then
     * dropped. Classified cc field ids still ride as OPTIONAL ids on a login form. Null when the
     * form has no password field, a card-only checkout included (nothing on it would be kept).
     * Set on EVERY FillResponse (match, no-match fallback, and the locked auth row) so save is
     * offered regardless of the fill outcome.
     */
    fun saveInfoFor(form: ParsedForm): SaveInfo? {
        val pw = form.fields.filter { it.kind == FieldKind.PASSWORD }
        if (pw.isEmpty()) return null
        val user = form.fields.filter { it.kind == FieldKind.USERNAME }
        val type = SaveInfo.SAVE_DATA_TYPE_PASSWORD or (if (user.isNotEmpty()) SaveInfo.SAVE_DATA_TYPE_USERNAME else 0)
        // Required ids trigger the save UI; the cc fields ride along as optional. No card anchor:
        // a form with no password field got no SaveInfo above.
        val trigger = saveTrigger(
            passwords = pw.map { it.id },
            usernames = user.map { it.id },
            ccAnchor = null,
            ccAll = form.ccFields.map { it.id },
        )
        val required = trigger.required
        val optional = trigger.optional
        return runCatching {
            val b = SaveInfo.Builder(type, required.toTypedArray())
            if (optional.isNotEmpty()) b.setOptionalIds(optional.toTypedArray())
            b.build()
        }.getOrNull()
    }

    /**
     * Diagnostic counts for the Autofill-status screen (counts only — never names/values;
     * see AutofillDebugLog). Per-field counting mirrors [buildDatasets]' REAL fillability
     * rule — the item must carry a credential of the field's KIND (username for USERNAME
     * fields, password for PASSWORD) AND match that field's own target — so the screen
     * can't contradict what actually filled. The only deliberate difference: these are
     * RAW candidate counts, not capped at [MAX_DATASETS] (FieldSummary documents that).
     */
    private fun annotate(
        trace: AutofillDebugLog.FillTrace,
        items: List<VaultItem>,
        form: ParsedForm,
        trusted: Boolean,
        datasetCount: Int,
    ) {
        runCatching {
            trace.datasetCount = datasetCount
            val logins = items.mapNotNull { item ->
                if (item.doc.type != "login") return@mapNotNull null
                val login = item.doc.login ?: return@mapNotNull null
                if (login.username.isNullOrEmpty() && login.password.isNullOrEmpty()) return@mapNotNull null
                login
            }
            trace.loginItemCount = logins.size
            val fillable = fillPasswordFields(form)
            trace.setMatchCounts(
                form.fields.map { f ->
                    logins.count { login ->
                        val hasCred = when (f.kind) {
                            FieldKind.USERNAME -> !login.username.isNullOrEmpty()
                            // H21: a new/confirm box the builder leaves alone counts 0, like it fills.
                            FieldKind.PASSWORD -> !login.password.isNullOrEmpty() && f in fillable
                            else -> false
                        }
                        hasCred && FillPlan.fieldMatches(login.uris, f, form, trusted)
                    }
                },
            )
        }
    }

    /** Item 6: a login row is built only from released values, never from an offer's stand-in ([ContentFill.UNRELEASED]). */
    internal fun <I> carriesOnlyReleasedValues(row: FillRow.Login<I>): Boolean = row.values.none { it.second == ContentFill.UNRELEASED }

    /** [standIn] gives each row's item: a login's offer (its gate reads the values on a pick), or a card's values. */
    private fun buildDatasets(
        context: Context,
        items: List<VaultItem>,
        form: ParsedForm,
        trusted: Boolean,
        inlineRequest: InlineSuggestionsRequest?,
        throughApp: Boolean,
        standIn: (String) -> VaultItem?,
    ): List<Dataset> {
        val specs = inlineSpecs(inlineRequest)
        val maxInline = if (Build.VERSION.SDK_INT >= 30 && inlineRequest != null) inlineRequest.maxSuggestionCount else 0
        // A14 (F7): a non-browser app can only match `androidapp://` logins (package-only); whether
        // they fill silently is decided once, here, from PackageManager (never the host's structure).
        val appGate = appGateFor(context, form)
        // WHAT each row holds is FillPlan's (pure, JVM-tested); this only
        // turns each row into a Dataset. A result that travels through the app gets
        // FillPlan.resultRows (generic rows for an app that is not a verified browser); the direct response FillPlan.rows.
        val asker = FillPlan.asker(form.appPackage, trusted, appGate?.verdict)
        val rows = if (throughApp) FillPlan.resultRows(items, form, asker, release = standIn) else FillPlan.rows(items, form, asker, release = standIn)
        val out = ArrayList<Dataset>()
        for (row in rows) {
            val spec = specForIndex(specs, out.size, maxInline)
            // Per-row rail: one row that fails to build is a skip, never a lost fill.
            val dataset = runCatching {
                when (row) {
                    // A row that fills on a pick: no value of its own, only andvari's value gate ([valueGateDataset]).
                    is FillRow.Login -> valueGateDataset(context, row.itemId, row.title, row.subtitle, row.values.map { it.first }.distinct(), form, spec)
                    // Not a system app, not Play-installed, not a confirmed (package, signer), or a lookup
                    // failed: the row carries no credential; the tap opens the one-tap confirm.
                    is FillRow.LoginConfirm -> appGate?.let { confirmDataset(context, row, form, it, spec) }
                    is FillRow.Card -> valueGateDataset(context, row.itemId, row.title, row.subtitle, row.values.map { it.first }.distinct(), form, spec)
                    // Any app that is not a verified browser: no card value leaves until the card confirm.
                    is FillRow.CardConfirm -> appGate?.let { cardConfirmDataset(context, row, form, it, spec) }
                    // A result through an app: one row that names nothing, opening andvari's own chooser.
                    is FillRow.Choose -> appGate?.let { chooseDataset(context, row, form, it, spec) }
                }
            }.getOrNull()
            if (dataset != null) out.add(dataset)
        }
        return out
    }

    /**
     * Card datasets (0.7.0): one per `type=="card"` item whose [CardFill.plan] fills anything on
     * this form. Cards are deliberately NOT UriMatch-bound (wallet posture — any checkout in a
     * trusted surface may summon the card list), which is exactly why the browser-trust gate must
     * be EXPLICIT here: the login path's UriMatch would have nulled an untrusted browser's web
     * host, but cards never consult it. A KNOWN browser that is not trusted gets ZERO card
     * datasets; native apps (not in the pin table) and trusted browsers pass. The hostile-iframe
     * zero-fill + LIST/TEXT type-pinning live in core (CardFill.plan, vector-tested).
     */
    // The card rows themselves (which cards, which fields, which frame, and whether values ride them) are
    // FillPlan.cardRows'; CardFill.plan is called there for the focused frame only.

    /**
     * [U20] the pure headroom rule (unit-tested — framework Datasets can't be constructed in a
     * JVM test, so the cap must stand alone): login rows on a card-eligible form leave room
     * for up to 3 card rows. The reserve never trims below what cards will consume (cards
     * append under [MAX_DATASETS] after logins, so ≥ min(builtCards, 3) slots remain) and a
     * zero-card form keeps the full [MAX_DATASETS] for logins. [FillPlan.rows] applies it.
     */
    internal fun loginDatasetCap(builtCards: Int): Int = FillPlan.loginRowCap(builtCards, MAX_DATASETS)

    /**
     * H21 (audit 2026-09-13): the PASSWORD fields a stored password is written into. The dataset
     * used to broadcast one value to EVERY password-classified id — a change-password page's
     * new + confirm boxes included, so picking a login pre-filled the OLD password behind the
     * masking dots and a user who typed only the current field set the password to itself.
     * [NewPasswordSignal.fillablePasswordFields] keeps hinted new-password fields out whenever a
     * current-password field exists (the extension's primary rule); [annotate]'s match counts
     * go through the same seam so the status screen can't contradict what actually filled.
     */
    private fun fillPasswordFields(form: ParsedForm): List<ParsedField> = FillPlan.fillPasswordFields(form)

    /** CardFill's value shapes, mapped MECHANICALLY (forList on a TEXT node or forText on a LIST node crashes the fill). */
    private fun autofillValue(v: CardFill.Value): AutofillValue = when (v) {
        is CardFill.Value.Text -> AutofillValue.forText(v.text)
        is CardFill.Value.ListIndex -> AutofillValue.forList(v.index)
        is CardFill.Value.DateMs -> AutofillValue.forDate(v.ms)
    }

    /**
     * A row the platform fills on a pick (a vetted app's own login, a verified browser's login or card), in the
     * service's answer and in an unlock's result. The platform keeps a whole answer for its fill session and shows
     * its rows again without asking andvari, so such a row holds NO value: it names its item ([datasetId], so the
     * platform's record says which was picked) and covers [fields], and its tap fires [FillValueGateActivity],
     * andvari's own window that shows nothing. The gate reads the vault again and hands back this one item's values
     * only while the vault is open and the item is still there; after a lock, a sign-out or a wipe it hands back
     * nothing. The presentation is the row's as before: the item's name and user name, or a card's masked line.
     */
    private fun valueGateDataset(
        context: Context,
        itemId: String,
        title: String,
        subtitle: String?,
        fields: List<AutofillId>,
        form: ParsedForm,
        inlineSpec: InlinePresentationSpec?,
    ): Dataset? {
        if (itemId.isEmpty()) return null
        return valuelessAuthDataset(context, title, subtitle, fields, inlineSpec, FillValueGateActivity.bake(context, form, itemId), datasetId = itemId)
    }

    /**
     * What a value gate hands back for [itemId] on the baked [form]: the row the service would build for that item
     * now, with its values, as an authentication result; null unless the vault is open now and the item still fills
     * a row that carries values here. The browser's trust and the app's verdict are read again live, so a browser
     * no longer verified, or an app that must now confirm, gets nothing. [read] asks for the item's values.
     */
    @Suppress("DEPRECATION") // 2-arg setValue (Dataset.Field is API 33+)
    internal fun valueGateResult(context: Context, form: ParsedForm, itemId: String, content: io.silencelen.andvari.core.app.content.VaultContent, read: (String) -> VaultItem?): Dataset? {
        val trusted = TrustedBrowsers.isTrusted(context, form.appPackage)
        val asker = FillPlan.asker(form.appPackage, trusted, appGateFor(context, form)?.verdict)
        val offers = ContentFill.offersFor(content, form, trusted).filter { it.itemId == itemId }
        if (offers.isEmpty()) return null
        val row = FillPlan.rows(offers, form, asker) { id -> if (id == itemId) read(id) else null }.firstOrNull { it.itemId == itemId }
        val b = Dataset.Builder()
        when (row) {
            is FillRow.Login -> {
                if (!carriesOnlyReleasedValues(row) || row.values.isEmpty()) return null
                for ((id, value) in row.values) b.setValue(id, AutofillValue.forText(value))
            }
            is FillRow.Card -> {
                if (row.values.isEmpty()) return null
                for ((id, v) in row.values) b.setValue(id, autofillValue(v))
            }
            else -> return null
        }
        return runCatching { b.build() }.getOrNull()
    }

    // ---- A14 (F7): package-only app fills ----

    /**
     * The app-identity verdict for [form]'s requesting package, or null for a known browser (browsers
     * never match app URIs — [UriMatch]). PackageManager, read in this process; a lookup that throws
     * becomes [AppFillGate.Identity.lookupFailed] and so a confirm, never a silent fill.
     */
    internal fun appGateFor(context: Context, form: ParsedForm): AppFillBinding.AppGate? {
        if (form.appPackage in BrowserCertPins.TABLE) return null
        val identity = runCatching { AppIdentityLookup.lookup(context, form.appPackage) }
            .getOrElse { AppFillGate.Identity(form.appPackage, null, null, null, null, lookupFailed = true) }
        val remembered = runCatching { AppSignerBindings.rememberedDigest(context, form.appPackage) }.getOrNull()
        val installerLabel = runCatching { AppIdentityLookup.installerLabel(context, identity.installer) }.getOrNull()
        return AppFillBinding.AppGate(identity, AppFillGate.decide(identity, remembered), installerLabel)
    }

    /**
     * A confirm row for one matched app login: the item's name and username as usual, NULL values
     * for its fields (no credential leaves until the confirm), and an authentication IntentSender to
     * [AppFillConfirmActivity] whose BASE intent carries the parsed form and the service's identity
     * verdict (root cause G). Result-returning like the unlock row, so no NEW_TASK; MUTABLE for the
     * same platform reason as the other dataset-auth rows, while the activity reads only the bake.
     */
    @Suppress("DEPRECATION") // legacy setValue overloads pre-33
    private fun confirmDataset(
        context: Context,
        row: FillRow.LoginConfirm<AutofillId>,
        form: ParsedForm,
        appGate: AppFillBinding.AppGate,
        inlineSpec: InlinePresentationSpec?,
    ): Dataset? = valuelessAuthDataset(
        context, row.title, row.subtitle, row.fieldIds, inlineSpec,
        // A row for a web page inside the app bakes that page, which the confirm names.
        AppFillBinding.bake(FillBinding.bake(Intent(context, AppFillConfirmActivity::class.java), form), appGate, row.itemId, row.pageDomain),
    )

    /**
     * A card row in any app that is not a verified browser. No value; the tap opens
     * [CardFillConfirmActivity], whose base intent carries the parsed form, the service's identity verdict for the
     * app and the one card it names (root cause G: nothing the host app delivers is read).
     */
    private fun cardConfirmDataset(
        context: Context,
        row: FillRow.CardConfirm<AutofillId>,
        form: ParsedForm,
        appGate: AppFillBinding.AppGate,
        inlineSpec: InlinePresentationSpec?,
    ): Dataset? = valuelessAuthDataset(
        context, row.title, row.subtitle, row.fieldIds, inlineSpec,
        AppFillBinding.bake(FillBinding.bake(Intent(context, CardFillConfirmActivity::class.java), form), appGate, row.itemId),
    )

    /**
     * The one generic row of a result that travels through an app that is not a
     * verified browser. No value, no name; the tap opens [FillChooserActivity], whose base intent carries the parsed
     * form, the service's identity verdict for the app and the kind of item to choose (nothing the host delivers is read).
     */
    private fun chooseDataset(
        context: Context,
        row: FillRow.Choose<AutofillId>,
        form: ParsedForm,
        appGate: AppFillBinding.AppGate,
        inlineSpec: InlinePresentationSpec?,
    ): Dataset? = valuelessAuthDataset(
        context, row.title, row.subtitle, row.fieldIds, inlineSpec,
        FillChooserActivity.bake(AppFillBinding.bakeGate(FillBinding.bake(Intent(context, FillChooserActivity::class.java), form), appGate), row.kind),
    )

    /**
     * A row that carries NO value for any of [fields] and whose tap fires [launch] (result-returning, so no NEW_TASK;
     * MUTABLE for the same platform reason as the other dataset-auth rows, while the activity reads only the bake).
     * [datasetId] names the row's item, for a row the platform fills on a pick: the platform's own record of what was
     * picked ([android.service.autofill.FillEventHistory], read at the next request: [FillPicks]) then says which.
     */
    @Suppress("DEPRECATION") // legacy setValue overloads pre-33
    private fun valuelessAuthDataset(
        context: Context,
        title: String,
        subtitle: String?,
        fields: List<AutofillId>,
        inlineSpec: InlinePresentationSpec?,
        launch: Intent,
        datasetId: String? = null,
    ): Dataset? = runCatching {
        if (fields.isEmpty()) return null
        val menu = presentationRow(context, title, subtitle)
        val inline = if (Build.VERSION.SDK_INT >= 30 && inlineSpec != null) buildInline(context, title, subtitle, inlineSpec) else null
        val flags = if (Build.VERSION.SDK_INT >= 31) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_CANCEL_CURRENT
        } else {
            PendingIntent.FLAG_CANCEL_CURRENT
        }
        val pi = PendingIntent.getActivity(context, CONFIRM_REQUEST_BASE + confirmCounter.getAndIncrement(), launch, flags)
        val b = if (Build.VERSION.SDK_INT >= 33) {
            val pres = Presentations.Builder().setMenuPresentation(menu)
            if (inline != null) pres.setInlinePresentation(inline)
            Dataset.Builder(pres.build())
        } else {
            Dataset.Builder(menu)
        }
        datasetId?.let { b.setId(it) }
        for (id in fields) {
            when {
                Build.VERSION.SDK_INT >= 33 -> b.setValue(id, null)
                Build.VERSION.SDK_INT >= 30 && inline != null -> b.setValue(id, null, menu, inline)
                else -> b.setValue(id, null)
            }
        }
        b.setAuthentication(pi.intentSender)
        b.build()
    }.getOrNull()

    /**
     * The authentication RESULT for a confirmed app login: the item's username and password for the
     * baked form's fields, matched exactly as [buildDatasets] matches them (package-only, so no web
     * host). Null when the item no longer matches this form or carries nothing to fill.
     */
    @Suppress("DEPRECATION") // 2-arg setValue (Dataset.Field is API 33+)
    fun appLoginResultDataset(item: VaultItem, form: ParsedForm, pageDomain: String?): Dataset? {
        val values = FillPlan.appLoginResult(item, form, pageDomain) ?: return null
        val b = Dataset.Builder()
        for ((id, value) in values) b.setValue(id, AutofillValue.forText(value))
        return runCatching { b.build() }.getOrNull()
    }

    /**
     * The authentication RESULT for a confirmed card ([CardFillConfirmActivity]): that one card's values for the baked
     * form's focused card frame ([FillPlan.cardResult]), and nothing else. Null when nothing would fill.
     */
    @Suppress("DEPRECATION") // 2-arg setValue (Dataset.Field is API 33+)
    fun cardResultDataset(item: VaultItem, form: ParsedForm): Dataset? {
        val values = FillPlan.cardResult(item, form) ?: return null
        val b = Dataset.Builder()
        for ((id, v) in values) b.setValue(id, autofillValue(v))
        return runCatching { b.build() }.getOrNull()
    }

    private const val CONFIRM_REQUEST_BASE = 0x0A14_0000
    private val confirmCounter = java.util.concurrent.atomic.AtomicInteger(0)

    // ---- no-match fallback row ----

    /**
     * The always-present "Open andvari" row for a login form with ZERO matching items.
     * A dataset with `setAuthentication` and null values fills nothing — tapping launches
     * MainActivity so the user can add/inspect the login instead of concluding autofill
     * is broken. Built under runCatching: a failure degrades to the old null response.
     */
    @Suppress("DEPRECATION") // legacy setValue overloads pre-33
    private fun openAppDataset(context: Context, form: ParsedForm, inlineRequest: InlineSuggestionsRequest?): Dataset? =
        runCatching {
            val title = "Open andvari"
            val subtitle = "No match for this app or site"
            val menu = presentationRow(context, title, subtitle)
            val spec = inlineSpecs(inlineRequest).firstOrNull()
            val inline = if (Build.VERSION.SDK_INT >= 30 && spec != null) buildInline(context, title, subtitle, spec) else null
            // FLAG_MUTABLE for the same reason as the locked auth row: the platform injects
            // fill extras into an authentication IntentSender's launch intent.
            val flags = if (Build.VERSION.SDK_INT >= 31) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            // NEW_TASK is required: dataset-auth IntentSenders fire from the BROWSER's
            // activity (startIntentSenderForResult), so without it MainActivity would be
            // pushed onto the browser's task stack. NEW_TASK routes it to andvari's own
            // task (bringing an existing one forward — deliberately no CLEAR_TASK, which
            // would destroy whatever the user had open in the app).
            val launch = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pi = PendingIntent.getActivity(context, OPEN_APP_REQUEST_CODE, launch, flags)
            val b = if (Build.VERSION.SDK_INT >= 33) {
                val pres = Presentations.Builder().setMenuPresentation(menu)
                if (inline != null) pres.setInlinePresentation(inline)
                Dataset.Builder(pres.build())
            } else {
                Dataset.Builder(menu)
            }
            // Null values: the dataset must reference at least one field id to be shown,
            // but fills nothing — the tap only fires the authentication intent.
            for (f in form.fields + form.ccFields) { // cc ids too, or a card-only form shows nothing
                when {
                    Build.VERSION.SDK_INT >= 33 -> b.setValue(f.id, null)
                    Build.VERSION.SDK_INT >= 30 && inline != null -> b.setValue(f.id, null, menu, inline)
                    else -> b.setValue(f.id, null)
                }
            }
            b.setAuthentication(pi.intentSender)
            b.build()
        }.getOrNull()

    private const val OPEN_APP_REQUEST_CODE = 0x0AFD // stable id; intent is always identical

    /**
     * "Trust {browser} to fill here" row — shown INSTEAD of "Open andvari" when the caller is a
     * KNOWN browser andvari hasn't been trusted in yet (so nothing web can fill/save there). Tapping
     * launches [TrustBrowserActivity], which captures the browser's real on-device signing digest
     * and (with a confirm) approves it — surfacing the one-time trust step exactly where the user
     * hits the wall instead of buried in Settings. Same dataset-auth mechanics as [openAppDataset].
     */
    @Suppress("DEPRECATION")
    private fun trustBrowserDataset(context: Context, form: ParsedForm, inlineRequest: InlineSuggestionsRequest?): Dataset? =
        runCatching {
            // A pinned id that does not carry its pin is a warning (its card has no Trust button), and an
            // approval made for another signer says so before it asks again.
            val label = browserLabel(form.appPackage)
            val observed = TrustedBrowsers.observedCertDigest(context, form.appPackage)
            val offer = observed?.let { ApprovedBrowsers.offer(form.appPackage, it, ApprovedBrowsers.approvedDigest(context, form.appPackage)) }
            val (title, subtitle) = when (offer) {
                ApprovedBrowsers.Offer.PINNED_MISMATCH -> "This is not $label" to "andvari will not fill here — tap for details"
                ApprovedBrowsers.Offer.SIGNER_CHANGED -> "$label's signer changed" to "Tap to check before andvari fills here"
                else -> "Trust $label to fill here" to "Tap to let andvari fill in this browser"
            }
            val menu = presentationRow(context, title, subtitle)
            val spec = inlineSpecs(inlineRequest).firstOrNull()
            val inline = if (Build.VERSION.SDK_INT >= 30 && spec != null) buildInline(context, title, subtitle, spec) else null
            // MUTABLE so the platform can add the inline-suggestions request to the launch intent (as
            // for openAppDataset) — after trusting, the activity re-runs the fill from the BAKED form
            // and returns it, so the dropdown updates in place instead of waiting for a page reload.
            // A request code of its own for every row ([trustRowCodes]): a later fill request in the same browser
            // builds a new PendingIntent and leaves the row shown earlier live, bound to its own form. CANCEL_CURRENT
            // then only acts on a code met again after the process restarted: the older row is cancelled rather
            // than having its baked form rewritten under it.
            val flags = if (Build.VERSION.SDK_INT >= 31) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_CANCEL_CURRENT
            } else {
                PendingIntent.FLAG_CANCEL_CURRENT
            }
            // Root cause G: the refill after trusting uses the form baked HERE, never the structure the
            // host app delivers with the launch (FillBinding).
            // Result-returning like the unlock and confirm rows, so NO NEW_TASK:
            // an activity started into a new task has its result cancelled at once, so the refill never reached the
            // browser's fill session and the person was left inside andvari. Started in the browser's own task, the
            // translucent card returns the refreshed rows and finishing it leaves the person in the browser.
            val launch = FillBinding.bake(Intent(context, TrustBrowserActivity::class.java), form)
                .putExtra(TrustBrowserActivity.EXTRA_PKG, form.appPackage)
            val pi = PendingIntent.getActivity(context, trustRowCodes.next(), launch, flags)
            val b = if (Build.VERSION.SDK_INT >= 33) {
                val pres = Presentations.Builder().setMenuPresentation(menu)
                if (inline != null) pres.setInlinePresentation(inline)
                Dataset.Builder(pres.build())
            } else {
                Dataset.Builder(menu)
            }
            for (f in form.fields + form.ccFields) { // cc ids too, or a card-only form shows nothing
                when {
                    Build.VERSION.SDK_INT >= 33 -> b.setValue(f.id, null)
                    Build.VERSION.SDK_INT >= 30 && inline != null -> b.setValue(f.id, null, menu, inline)
                    else -> b.setValue(f.id, null)
                }
            }
            b.setAuthentication(pi.intentSender)
            b.build()
        }.getOrNull()

    /** Trust rows' request codes: counted on from a random base drawn once per process, one per built row. */
    private val trustRowCodes = RequestCodes(SecureRandom())

    // ---- locked-path presentations ----

    /** Menu presentation for the "Unlock andvari" authentication row. */
    fun lockedPresentation(context: Context, title: String): RemoteViews =
        presentationRow(context, title, "Tap to unlock your vault")

    /** Inline presentation for the locked auth row (API 30+ and an inline request present). */
    fun lockedInline(context: Context, inlineRequest: InlineSuggestionsRequest?): InlinePresentation? {
        if (Build.VERSION.SDK_INT < 30 || inlineRequest == null) return null
        val spec = inlineSpecs(inlineRequest).firstOrNull() ?: return null
        return buildInline(context, "Unlock andvari", "Tap to unlock your vault", spec)
    }

    // ---- helpers ----

    private fun presentationRow(context: Context, title: String, subtitle: String?): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.autofill_dataset)
        rv.setTextViewText(R.id.andvari_autofill_title, title)
        rv.setTextViewText(R.id.andvari_autofill_subtitle, subtitle ?: "")
        // One line each at the ordinary text sizes (the layout's own); from the large sizes they wrap, as the app's rows do.
        val lines = io.silencelen.andvari.app.trust.nameLines(context.resources.configuration.fontScale)
        if (lines > 1) {
            rv.setInt(R.id.andvari_autofill_title, "setMaxLines", lines)
            rv.setInt(R.id.andvari_autofill_subtitle, "setMaxLines", lines)
        }
        return rv
    }

    private fun inlineSpecs(req: InlineSuggestionsRequest?): List<InlinePresentationSpec> =
        if (Build.VERSION.SDK_INT >= 30 && req != null) req.inlinePresentationSpecs else emptyList()

    private fun specForIndex(specs: List<InlinePresentationSpec>, index: Int, max: Int): InlinePresentationSpec? {
        if (specs.isEmpty()) return null
        if (max > 0 && index >= max) return null // honor maxSuggestionCount
        return specs[minOf(index, specs.size - 1)] // reuse the last spec for overflow (platform convention)
    }

    @RequiresApi(30)
    private fun buildInline(context: Context, title: String, subtitle: String?, spec: InlinePresentationSpec): InlinePresentation? =
        runCatching {
            if (!UiVersions.getVersions(spec.style).contains(UiVersions.INLINE_UI_VERSION_1)) return null
            val attribution = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = InlineSuggestionUi.newContentBuilder(attribution).setTitle(title)
            if (!subtitle.isNullOrEmpty()) builder.setSubtitle(subtitle)
            builder.setStartIcon(Icon.createWithResource(context, R.drawable.ic_autofill))
            InlinePresentation(builder.build().slice, spec, false)
        }.getOrNull()
}
