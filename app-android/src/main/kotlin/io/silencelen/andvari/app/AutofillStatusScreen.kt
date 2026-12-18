package io.silencelen.andvari.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.autofill.AutofillManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.app.autofill.ApprovedBrowsers
import io.silencelen.andvari.app.autofill.AutofillDebugLog
import io.silencelen.andvari.app.autofill.ContentFillSession
import io.silencelen.andvari.app.autofill.TrustBrowserActivity
import io.silencelen.andvari.app.autofill.TrustedBrowsers
import io.silencelen.andvari.app.trust.Placeholder
import io.silencelen.andvari.app.trust.UiText
import io.silencelen.andvari.core.client.autofill.BrowserCertPins
import io.silencelen.andvari.core.client.autofill.SavedUri
import io.silencelen.andvari.core.client.autofill.UriMatch

/**
 * Autofill, the page Settings opens from its autofill card. It opens with the state in plain words (andvari is the
 * phone's autofill service, or it isn't, or the phone has no autofill) and, only while andvari isn't the service on a
 * phone that has autofill, ONE main press that opens Android's own picker. Off is never drawn in red. Under it, quiet,
 * "Details for troubleshooting": the screenshot-me diagnostics a person copies to support: the service and
 * vault state, the LAST fill request as recorded by AutofillDebugLog (trust verdict, parsed fields, terminal reason), the
 * browsers trusted here, how each browser reaches andvari, and the debug ring buffer (24h toggle + copy-to-clipboard).
 * Read-only over the vault: shows only counts/enums/hosts, never item names or values. The state is read again each time
 * the window comes back (the person may have just changed it in Android's setting) and at the refresh press.
 * [docs] are the unlocked items to count, where the caller has them; without them no count is drawn.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutofillStatusScreen(onBack: () -> Unit, docs: List<io.silencelen.andvari.core.client.ItemDoc>? = null) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) } // bump to re-read everything below
    val service = rememberAutofillServiceState(tick)

    val supported = service != AutofillServiceState.NOT_SUPPORTED
    val enabled = service == AutofillServiceState.ON

    // Read from this app's own model (signedInHere says why), the auto-lock window and the idle time too; the debug
    // toggle's expiry is in the fill log's own preferences.
    val signedIn = remember(tick) { signedInHere(ctx) }
    val unlocked = remember(tick) { openHere(ctx) }
    val lock = remember(tick) { lockClockHere(ctx) }
    val last = remember(tick) { AutofillDebugLog.lastEvent(ctx) }
    var debugUntil by remember { mutableStateOf(AutofillDebugLog.debugUntil(ctx)) }

    // Item URI census (counts only), from the unlocked working set where the caller hands it.
    val census = remember(tick, docs) { docs?.let { uriCensus(it) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(UiText.ph(Placeholder.AUTOFILL_PAGE_TITLE).shown(), style = MaterialTheme.typography.titleLarge) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, UiText.ph(Placeholder.BACK).shown()) } },
                actions = { IconButton(onClick = { tick++ }) { Icon(Icons.Default.Refresh, UiText.ph(Placeholder.HEALTH_REFRESH).shown()) } },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
            // ---- the state, and the one main press ----
            var noPicker by remember { mutableStateOf(false) }
            AutofillSetUp(service, noPicker) { noPicker = !openAutofillPicker(ctx) }
            Spacer(Modifier.height(24.dp))

            // ---- details for troubleshooting: quiet, for support ----
            Text(UiText.ph(Placeholder.AUTOFILL_DETAILS).shown(), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))

            // ---- section 1: service + vault state ----
            Card(Modifier.fillMaxWidth(), colors = andvariCardColors()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Service", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(8.dp))
                    StatusRow("Autofill supported on this device", supported)
                    StatusRow("andvari is the selected autofill service", enabled)
                    Spacer(Modifier.height(8.dp))
                    VaultStateRows(signedIn, unlocked, census, lock)
                }
            }
            Spacer(Modifier.height(16.dp))

            // ---- section 2: last fill request ----
            Card(Modifier.fillMaxWidth(), colors = andvariCardColors()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Last fill request", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(8.dp))
                    if (last == null) {
                        Text(UiText.ph(Placeholder.AUTOFILL_DIAG_NO_REQUEST).shown(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        KeyValue("When", formatTs(last.ts))
                        KeyValue("From", "${last.pkg ?: "(unknown)"} · via ${last.origin}")
                        last.trust?.let { KeyValue("Browser trust", it) }
                        KeyValue("Keyboard inline UI requested", if (last.inline) "yes" else "no")
                        KeyValue("Outcome", last.reason + (last.detail?.let { " ($it)" } ?: ""))
                        outcomeHint(last)?.let {
                            Spacer(Modifier.height(4.dp))
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val obsPkg = last.pkg
                        val obsDigest = last.observedDigest
                        if (obsDigest != null && obsPkg != null) {
                            Spacer(Modifier.height(8.dp))
                            LastRequestTrust(obsPkg, tick)
                            Spacer(Modifier.height(6.dp))
                            Text("Observed signing-cert digest (safe to share):", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            SelectionContainer {
                                Text(obsDigest, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (last.fields.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text("Fields seen (${last.fields.size})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            last.fields.forEach { f ->
                                Text(
                                    buildString {
                                        append("• ").append(f.kind)
                                        f.host?.let { append(" · ").append(it) }
                                        if (f.signal.isNotEmpty()) append(" · ").append(f.signal)
                                        if (f.matches >= 0) append(" · ").append(f.matches).append(" match(es)")
                                    },
                                    style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))

            // ---- section 2b: browsers trusted on this device (self-service pins) ----
            val trusted = remember(tick) { ApprovedBrowsers.all(ctx) }
            if (trusted.isNotEmpty()) {
                Card(Modifier.fillMaxWidth(), colors = andvariCardColors()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Trusted browsers", style = MaterialTheme.typography.titleSmall)
                        Text(UiText.ph(Placeholder.AUTOFILL_DIAG_TRUSTED_LIST).shown(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        trusted.keys.sorted().forEach { pkg ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(browserLabel(pkg), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = { ApprovedBrowsers.revoke(ctx, pkg); tick++ }) { Text(UiText.ph(Placeholder.AUTOFILL_REVOKE).shown()) }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            // ---- section 2c: per-browser reach (2026-07-11 Fold triage: only Brave dispatched natively) ----
            Card(Modifier.fillMaxWidth(), colors = andvariCardColors()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Browser support", style = MaterialTheme.typography.titleSmall)
                    Text(UiText.ph(Placeholder.AUTOFILL_DIAG_BROWSERS).shown(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    browserSupportRows().forEach { (name, how) ->
                        Column(Modifier.padding(vertical = 4.dp)) {
                            Text(name, style = MaterialTheme.typography.bodyMedium)
                            Text(how, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))

            // ---- section 3: debug ring buffer ----
            Card(Modifier.fillMaxWidth(), colors = andvariCardColors()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Debug log", style = MaterialTheme.typography.titleSmall)
                    Text(
                        UiText.ph(Placeholder.AUTOFILL_DIAG_LOG_LINE, AutofillDebugLog.RING_MAX.toString()).shown(),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    val now = System.currentTimeMillis()
                    val armed = debugUntil > now
                    // AM-4: the whole side-effecting onCheckedChange lambda moves onto the
                    // toggleable row (no enabled guard exists to move); the Switch is inert.
                    Row(
                        Modifier.toggleable(value = armed, role = Role.Switch, onValueChange = { on ->
                            val v = if (on) System.currentTimeMillis() + AutofillDebugLog.DEBUG_WINDOW_MS else 0L
                            // Through the log module, not raw prefs: it refreshes the
                            // fill path's cached armed-check AND purges the ring file
                            // the moment the toggle is disarmed (off = deleted, not kept).
                            AutofillDebugLog.setDebugUntil(ctx, v)
                            debugUntil = v
                        }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(UiText.ph(Placeholder.AUTOFILL_DIAG_LOG_SWITCH).shown(), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = armed, onCheckedChange = null)
                    }
                    if (armed) {
                        Text(
                            "Recording — expires in ${remainingLabel(debugUntil - now)}.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    var copied by remember { mutableStateOf<String?>(null) }
                    OutlinedButton(
                        onClick = {
                            copied = runCatching {
                                val text = AutofillDebugLog.ringText(ctx)
                                if (text.isBlank()) {
                                    UiText.ph(Placeholder.AUTOFILL_DIAG_LOG_EMPTY).shown()
                                } else {
                                    // The events name apps and the hosts of visited sites: they go on the clipboard as a
                                    // secret does, marked sensitive and cleared after the account's clipboard time.
                                    copyToClipboard(ctx, "andvari autofill log", text, logClearSeconds(ctx))
                                    copiedLine(text.lineSequence().count { it.isNotBlank() }).shown()
                                }
                            }.getOrElse { UiText.ph(Placeholder.AUTOFILL_DIAG_NOT_READ).shown() }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(UiText.ph(Placeholder.AUTOFILL_DIAG_COPY).shown()) }
                    copied?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

// ---- the state and the one main press ----

/** Whether andvari is the phone's autofill service: on, off, or a phone that offers no autofill at all. */
internal enum class AutofillServiceState { ON, OFF, NOT_SUPPORTED }

/** The phone's answer now. A phone whose answer cannot be read counts as one with no autofill: no press is offered. */
internal fun autofillServiceState(context: Context): AutofillServiceState {
    val afm = runCatching { context.getSystemService(AutofillManager::class.java) }.getOrNull()
    val supported = runCatching { afm?.isAutofillSupported == true }.getOrDefault(false)
    if (!supported) return AutofillServiceState.NOT_SUPPORTED
    val enabled = runCatching { afm?.hasEnabledAutofillServices() == true }.getOrDefault(false)
    return if (enabled) AutofillServiceState.ON else AutofillServiceState.OFF
}

/**
 * The state, read again each time the window comes back (the person may have just changed it in Android's setting,
 * as the passkeys card reads its own) and whenever [tick] changes.
 */
@Composable
internal fun rememberAutofillServiceState(tick: Int = 0): AutofillServiceState {
    val context = LocalContext.current
    var state by remember { mutableStateOf(autofillServiceState(context)) }
    LaunchedEffect(tick) { state = autofillServiceState(context) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) state = autofillServiceState(context)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return state
}

/** The page's state line. */
internal fun autofillStateLine(state: AutofillServiceState): UiText = UiText.ph(
    when (state) {
        AutofillServiceState.ON -> Placeholder.AUTOFILL_STATE_ON
        AutofillServiceState.OFF -> Placeholder.AUTOFILL_STATE_OFF
        AutofillServiceState.NOT_SUPPORTED -> Placeholder.AUTOFILL_STATE_NOT_SUPPORTED
    },
)

/** Settings' autofill row's second line: the state, plainly. */
internal fun autofillRowLine(state: AutofillServiceState): UiText = UiText.ph(
    when (state) {
        AutofillServiceState.ON -> Placeholder.AUTOFILL_ROW_ON
        AutofillServiceState.OFF -> Placeholder.AUTOFILL_ROW_OFF
        AutofillServiceState.NOT_SUPPORTED -> Placeholder.AUTOFILL_ROW_NOT_SUPPORTED
    },
)

/**
 * The top of the page: the state in plain ink, then, only while andvari isn't the service on a phone that has autofill,
 * the one main press ([onUse] opens Android's picker), and under it, when the picker did not open ([pickerFailed]), the
 * line that says where to go instead, said once, politely. Off is never red; a phone with no autofill gets no press.
 */
@Composable
internal fun AutofillSetUp(state: AutofillServiceState, pickerFailed: Boolean, onUse: () -> Unit) {
    Text(autofillStateLine(state).shown(), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    if (state != AutofillServiceState.OFF) return
    Spacer(Modifier.height(12.dp))
    Button(onClick = onUse, modifier = Modifier.fillMaxWidth()) { Text(UiText.ph(Placeholder.AUTOFILL_USE).shown()) }
    if (pickerFailed) {
        Spacer(Modifier.height(4.dp))
        Text(
            UiText.ph(Placeholder.AUTOFILL_NO_SETTING).shown(),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            // Contrast: `error` on the filled-card tone is 4.38:1 in light;
            // onErrorContainer keeps the danger tint AND clears AA in both themes.
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
}

/**
 * Opens Android's picker for the autofill service, for this app; true when it opened.
 * Deliberately NOT gated on resolveActivity(): package visibility (API 30+) filters it and the manifest <queries>
 * lists only browser <package> entries, so it can return null even though the Settings picker exists. Just fire it; if
 * the device truly has no handler the ActivityNotFoundException lands in runCatching and the line under the press shows.
 * On some OEMs the picker is a full activity, so ON_STOP fires: the lock-on-background exemption is armed first, or
 * enabling autofill returns the person to a locked app with this flow gone (the openSite idiom, HealthScreen).
 * On the OEMs where it is a DIALOG instead, no lifecycle event fires and nothing here can consume or clear the arm,
 * which is why the arm self-expires (ExternalExcursion.ARM_TTL_MS) rather than waiting for a stop that never comes.
 */
internal fun openAutofillPicker(context: Context): Boolean {
    ExternalExcursion.begin()
    val ok = runCatching {
        context.startActivity(
            Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE)
                .setData(Uri.parse("package:${context.packageName}")),
        )
    }.isSuccess
    // Launch refused: drop the unused arm so it cannot exempt a later, unrelated backgrounding.
    if (!ok) ExternalExcursion.clear()
    return ok
}

// ---- a browser andvari did not fill in: what the last request's trust part says ----

/** What the last request's trust part shows for a browser andvari did not fill in. */
internal enum class BrowserTrustShown {
    /** Trusted on this device with the signer seen: the line to try again; no press. */
    TRUSTED,

    /** Not trusted yet, and the press can trust it: the line that offers trust, and the press. */
    OFFER,

    /** Trusted before with another signer: the changed-signer warning before the press, never the first-time line. */
    SIGNER_CHANGED,

    /** An id with a pinned certificate that does not carry it: the warning, and no press (it can never be trusted). */
    NOT_THIS_BROWSER,

    /** An install the Play Store did not make and the phone did not ship with: the line that says so, and no press. */
    NOT_VOUCHED,
}

/**
 * The trust part for browser [pkg] seen with signer [observed], approved here with [approved] (or never), its install
 * [vouched] or not ([TrustedBrowsers.installVouched]). The trust offer and its press stand only where
 * [ApprovedBrowsers.approve] can succeed: no pin for the id, and the install vouched.
 */
internal fun browserTrustShown(pkg: String, observed: String, approved: String?, vouched: Boolean): BrowserTrustShown {
    val offer = ApprovedBrowsers.offer(pkg, observed, approved)
    return when {
        offer == ApprovedBrowsers.Offer.PINNED_MISMATCH -> BrowserTrustShown.NOT_THIS_BROWSER
        !vouched -> BrowserTrustShown.NOT_VOUCHED
        approved == observed -> BrowserTrustShown.TRUSTED
        offer == ApprovedBrowsers.Offer.SIGNER_CHANGED -> BrowserTrustShown.SIGNER_CHANGED
        else -> BrowserTrustShown.OFFER
    }
}

/**
 * The trust part for browser [pkg], judged against the signer installed under [pkg] now, never the one the last request
 * logged: the app that asked may have been removed since, and another installed under its id. Null when nothing whose
 * signer can be read is installed under [pkg]: there is nothing to judge, and no trust part is drawn.
 */
internal fun browserTrustNow(context: Context, pkg: String): BrowserTrustShown? {
    val installed = TrustedBrowsers.observedCertDigest(context, pkg) ?: return null
    return browserTrustShown(pkg, installed, ApprovedBrowsers.approvedDigest(context, pkg), TrustedBrowsers.installVouched(context, pkg))
}

/**
 * Opens the trust screen for browser [pkg], the one way a browser is trusted on this device: it reads the signer again
 * at the tap and refuses a change, arms its press only after a delay, and drops touches that come through another
 * window. Nothing is approved here.
 */
internal fun openTrustScreen(context: Context, pkg: String) {
    runCatching { context.startActivity(Intent(context, TrustBrowserActivity::class.java).putExtra(TrustBrowserActivity.EXTRA_PKG, pkg)) }
}

/**
 * The last request's trust part for browser [pkg], as [browserTrustNow] judges it, read again at [tick] and each time
 * the page is back in front after another window (the trust screen, say). Its press approves nothing here: it opens
 * the trust screen ([openTrustScreen]).
 */
@Composable
internal fun LastRequestTrust(pkg: String, tick: Int) {
    val ctx = LocalContext.current
    var back by remember { mutableIntStateOf(0) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        var away = false
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) away = true
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && away) {
                away = false
                back++
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val shown = remember(pkg, tick, back) { browserTrustNow(ctx, pkg) } ?: return
    BrowserTrustLines(shown, browserLabel(pkg)) { openTrustScreen(ctx, pkg) }
}

/**
 * The lines and the press of [shown] for the browser named [browser]; [onTrust] is the press, which opens the trust
 * screen and approves nothing itself. Each warning label is
 * in warning ink, with the line that explains it right under it in the part's quiet ink. Only the first-time offer has
 * the filled main press; after a signer change the press is the quiet outlined one, so trusting again is never the
 * page's suggested step.
 */
@Composable
internal fun BrowserTrustLines(shown: BrowserTrustShown, browser: String, onTrust: () -> Unit) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    // Contrast: onErrorContainer keeps the danger tint and clears AA on the filled card in both themes.
    val warning = MaterialTheme.colorScheme.onErrorContainer
    when (shown) {
        BrowserTrustShown.TRUSTED -> Text(UiText.ph(Placeholder.AUTOFILL_DIAG_TRUSTED, browser).shown(), style = MaterialTheme.typography.bodySmall, color = quiet)
        BrowserTrustShown.NOT_THIS_BROWSER -> {
            Text(UiText.ph(Placeholder.AUTOFILL_DIAG_NOT_THIS_BROWSER, browser).shown(), style = MaterialTheme.typography.bodyMedium, color = warning)
            Spacer(Modifier.height(2.dp))
            Text(UiText.ph(Placeholder.AUTOFILL_DIAG_NOT_THIS_BROWSER_LINE, browser).shown(), style = MaterialTheme.typography.bodySmall, color = quiet)
        }
        BrowserTrustShown.NOT_VOUCHED -> Text(UiText.ph(Placeholder.AUTOFILL_DIAG_NOT_VOUCHED, browser).shown(), style = MaterialTheme.typography.bodySmall, color = quiet)
        BrowserTrustShown.SIGNER_CHANGED -> {
            Text(UiText.ph(Placeholder.AUTOFILL_DIAG_SIGNER_CHANGED, browser).shown(), style = MaterialTheme.typography.bodyMedium, color = warning)
            Spacer(Modifier.height(2.dp))
            Text(UiText.ph(Placeholder.AUTOFILL_DIAG_SIGNER_CHANGED_LINE, browser).shown(), style = MaterialTheme.typography.bodySmall, color = quiet)
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = onTrust) { Text(UiText.ph(Placeholder.AUTOFILL_DIAG_TRUST, browser).shown()) }
        }
        BrowserTrustShown.OFFER -> {
            Text(UiText.ph(Placeholder.AUTOFILL_DIAG_NOT_RECOGNIZED, browser).shown(), style = MaterialTheme.typography.bodySmall, color = quiet)
            Spacer(Modifier.height(6.dp))
            Button(onClick = onTrust) { Text(UiText.ph(Placeholder.AUTOFILL_DIAG_TRUST, browser).shown()) }
        }
    }
}

// ---- helpers ----

/**
 * Whether an account is signed in on this phone, read from this app's own session only. A phone updated in place
 * from the old line keeps that line's session store (the "andvari" preferences) on disk; it is never read, so with no
 * session of this app the row says signed out. False when the session cannot be told.
 */
internal fun signedInHere(context: Context): Boolean = runCatching {
    val snapshot = io.silencelen.andvari.app.trust.TrustSeam.model(context).api.snapshot
    io.silencelen.andvari.app.autofill.ContentFillSession.accessOf(snapshot, null) !is io.silencelen.andvari.app.autofill.ContentFillSession.Access.SignedOut
}.getOrDefault(false)

/**
 * Whether this app's own vault is open, as autofill reads it ([ContentFillSession.accessOf]): unlocked, with its
 * content. Not the old line's session, which nothing on this path opens. False when it cannot be told.
 */
internal fun openHere(context: Context): Boolean = runCatching {
    val model = io.silencelen.andvari.app.trust.TrustSeam.model(context)
    ContentFillSession.accessOf(model.api.snapshot, model.contentNow()) is ContentFillSession.Access.Open
}.getOrDefault(false)

/** The idle lock's window and the time since the last touch or key, in whole seconds. */
internal data class LockClock(val autoLockSeconds: Long, val idleSeconds: Long)

/** [LockClock] as [model] counts it: the window its idle lock acts at, and the idle time it counts toward that window. */
internal fun lockClockHere(model: io.silencelen.andvari.app.trust.TrustModel): LockClock =
    LockClock(model.autoLockMs() / 1000L, model.idleMs() / 1000L)

/**
 * [LockClock] of this app's own model, the one "Vault unlocked" reads ([openHere]). Not the old line's session, which
 * nothing on this path opens or touches. Null when it cannot be told.
 */
internal fun lockClockHere(context: Context): LockClock? =
    runCatching { lockClockHere(io.silencelen.andvari.app.trust.TrustSeam.model(context)) }.getOrNull()

/**
 * The service card's vault part: signed in, unlocked, the item counts where the caller has them, the auto-lock window,
 * and, while the vault is open, how long the person has been idle.
 */
@Composable
internal fun VaultStateRows(signedIn: Boolean, unlocked: Boolean, census: UriCensus?, lock: LockClock?) {
    StatusRow("Signed in", signedIn)
    StatusRow("Vault unlocked", unlocked)
    Spacer(Modifier.height(8.dp))
    if (!unlocked) {
        Text(UiText.ph(Placeholder.AUTOFILL_DIAG_UNLOCK_FOR_COUNTS).shown(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else if (census != null) {
        KeyValue("Items", "${census.total} (${census.logins} logins)")
        KeyValue("Logins with a web address", "${census.web}")
        KeyValue("Logins with an androidapp:// link", "${census.androidApp}")
        KeyValue("Logins with NO address (can never match)", "${census.noUri}")
    }
    if (lock != null) {
        KeyValue("Auto-lock window", if (lock.autoLockSeconds > 0) "${lock.autoLockSeconds}s" else "disabled")
        if (unlocked) KeyValue("Idle for", "${lock.idleSeconds}s")
    }
}

/**
 * How long a copied log stays on the clipboard, in whole seconds: the account's clipboard time, as for a secret
 * ([io.silencelen.andvari.app.trust.TrustModel.clipboardClearMs]), or its default when that cannot be read. Never 0,
 * which would keep the copy for good.
 */
internal fun logClearSeconds(context: Context): Int {
    val ms = runCatching { io.silencelen.andvari.app.trust.TrustSeam.model(context).clipboardClearMs() }
        .getOrDefault(io.silencelen.andvari.app.trust.TrustModel.DEFAULT_CLIPBOARD_CLEAR_S * 1000L)
    return maxOf(1, (ms / 1000L).toInt())
}

/** After a copy: how many events went to the clipboard, the one-form for one. */
internal fun copiedLine(count: Int): UiText =
    if (count == 1) UiText.ph(Placeholder.AUTOFILL_DIAG_COPIED_ONE) else UiText.ph(Placeholder.AUTOFILL_DIAG_COPIED, count.toString())

internal data class UriCensus(val total: Int, val logins: Int, val web: Int, val androidApp: Int, val noUri: Int)

private fun uriCensus(docs: List<io.silencelen.andvari.core.client.ItemDoc>): UriCensus {
    var logins = 0; var web = 0; var androidApp = 0; var noUri = 0
    for (doc in docs) {
        if (doc.type != "login") continue
        val login = doc.login ?: continue
        logins++
        val parsed = login.uris.mapNotNull { UriMatch.parseSavedUri(it) }
        if (parsed.any { it is SavedUri.Web }) web++
        if (parsed.any { it is SavedUri.AndroidApp }) androidApp++
        if (parsed.isEmpty()) noUri++
    }
    return UriCensus(docs.size, logins, web, androidApp, noUri)
}

/**
 * "Browser support" card rows: display-name → how a fill request reaches andvari there
 * (2026-07-11 Fold triage: of the installed browsers only Brave dispatched to us natively).
 * Derived from [BrowserCertPins.TABLE] so this card can never drift from the trust table;
 * channel packages (Chrome beta/dev/canary, Firefox flavors, Samsung beta) collapse into one
 * row via [browserLabel]. Samsung Internet + Edge must stay in lockstep with the
 * `<compatibility-package>` entries in res/xml/autofill_service.xml.
 */
private fun browserSupportRows(): List<Pair<String, String>> {
    val rows = LinkedHashMap<String, String>()
    for (pkg in BrowserCertPins.TABLE.keys) {
        val name = browserLabel(pkg)
        if (name in rows) continue
        rows[name] = UiText.ph(
            when (name) {
                "Brave" -> Placeholder.AUTOFILL_DIAG_BRAVE
                "Chrome" -> Placeholder.AUTOFILL_DIAG_CHROME
                "Samsung Internet", "Edge" -> Placeholder.AUTOFILL_DIAG_COMPAT
                else -> Placeholder.AUTOFILL_DIAG_OTHER_BROWSER
            },
        ).shown()
    }
    // Lead with the browsers that have a specific state/instruction; the sort is stable, so
    // the generic rows keep their trust-table order.
    val rank = mapOf("Brave" to 0, "Chrome" to 1, "Samsung Internet" to 2, "Edge" to 3)
    return rows.entries.sortedBy { rank[it.key] ?: 4 }.map { it.key to it.value }
}

/** One-line plain-English translation of the terminal reason, for the screenshot. */
/** Friendly name for a browser package id (the raw id is the fallback). `internal` so the autofill
 *  dropdown's "Trust this browser" row + activity show the same label. */
internal fun browserLabel(pkg: String): String = when {
    pkg.startsWith("com.sec.android.app.sbrowser") -> "Samsung Internet"
    pkg == "com.brave.browser" -> "Brave"
    pkg == "com.microsoft.emmx" -> "Edge"
    pkg == "com.opera.browser" || pkg == "com.opera.gx" -> "Opera"
    pkg == "com.vivaldi.browser" -> "Vivaldi"
    pkg == "com.duckduckgo.mobile.android" -> "DuckDuckGo"
    pkg == "com.kiwibrowser.browser" -> "Kiwi"
    pkg == "org.torproject.torbrowser" -> "Tor Browser"
    pkg.startsWith("com.android.chrome") || pkg == "com.google.android.apps.chrome" || pkg.startsWith("com.chrome") -> "Chrome"
    pkg.startsWith("org.mozilla") -> "Firefox"
    else -> pkg
}

private fun outcomeHint(e: AutofillDebugLog.FillEvent): String? = when (e.reason) {
    "NO_STRUCTURE" -> "The system sent no form data — usually a transient platform issue."
    "BINDING_REFUSED" -> "andvari refused to fill: the request did not come from the app it was opened for."
    "SELF_FILL" -> "andvari never fills its own screens."
    "SIGNED_OUT" -> "Not signed in on this device, so no suggestions are possible."
    "NO_FIELDS" -> "The screen had no field andvari recognizes as a username or password."
    "LOCKED_ROW_SHOWN" -> "Vault was locked — an “Unlock andvari” row was offered."
    "NO_ITEMS" -> "The vault has no usable logins (username or password required)."
    "NO_URI_MATCH" -> NO_URI_MATCH_SEEN + " " + UiText.ph(Placeholder.AUTOFILL_DIAG_ADD_ADDRESS).shown()
    "DATASETS" -> "Suggestions were offered (${e.detail ?: "?"} match(es))."
    "EXCEPTION" -> UiText.ph(Placeholder.AUTOFILL_DIAG_EXCEPTION).shown()
    "UNKNOWN" -> UiText.ph(Placeholder.AUTOFILL_DIAG_UNKNOWN).shown()
    else -> null
}

/**
 * NO_URI_MATCH's readout, word for word as before (its dash and quotes written as numbers, so the source stays ASCII);
 * the sentence on what to do after it is a keyed line.
 */
private val NO_URI_MATCH_SEEN: String =
    "Logins exist, but none list this site/app " + Char(0x2014) + " an " + Char(0x201C) + "Open andvari" + Char(0x201D) + " row was offered."

private fun formatTs(ts: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(ts))

private fun remainingLabel(ms: Long): String {
    val totalMin = ms / 60_000
    return if (totalMin >= 60) "${totalMin / 60}h ${totalMin % 60}m" else "${totalMin}m"
}

/** A yes/no line of the diagnostics. "No" is a state, not a fault: in plain ink, never red. */
@Composable
private fun StatusRow(label: String, ok: Boolean) {
    // a11yand-06: merge the row into one TalkBack stop ("label: yes/no") and drop the
    // decorative bullet from the a11y tree (yes/no text keeps it non-color-only).
    Row(Modifier.padding(vertical = 2.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Text(
            "●",
            color = if (ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.clearAndSetSemantics {},
        )
        Spacer(Modifier.width(8.dp))
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(if (ok) "yes" else "no", style = MaterialTheme.typography.bodyMedium, color = if (ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun KeyValue(label: String, value: String) {
    // a11yand-06: one merged TalkBack stop per "label: value" line.
    Row(Modifier.padding(vertical = 2.dp).semantics(mergeDescendants = true) {}) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
}
