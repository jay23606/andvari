package io.silencelen.andvari.app.autofill

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.app.BrandSigil
import io.silencelen.andvari.app.SigilMark
import io.silencelen.andvari.app.andvariCardColors

/** The old save confirm runs on the old code and never runs in this app: saves are queued by [AutofillSave]. */
internal const val OLD_SAVE_CONFIRM_RETIRED = true

/**
 * Strip every caller-claimed domain out of a capture whose requesting package is NOT a
 * cert-pinned browser (G11; audit 2026-09-13 H55).
 *
 * `webDomain` is ATTACKER-CONTROLLED — any app populates its own AssistStructure, so a package
 * can put `webDomain = "paypal.com"` on the node it hands us. G11 laundered the login-level
 * field and stopped there, but [SavedCard] carries its OWN copy of the frame domain
 * ([SaveExtractor] sets it from the CC_NUMBER node), and a `copy(webDomain = null)` on the
 * outer class does not reach a nested data class. A card-only capture therefore still put the
 * claimed host in the "Unlock to save a card for paypal.com" subject — the sentence the user
 * reads while deciding whether to type their master password.
 *
 * Pure and file-level so `SaveConfirmLaunderTest` can pin BOTH halves without an Activity (the
 * DatasetBuilderSaveTriggerTest idiom): the rule is "an untrusted caller's claim never reaches
 * the screen and never reaches the store", not "these two
 * fields happen to be nulled today", so a THIRD domain-bearing field added later must be nulled
 * here too.
 */
internal fun launderUntrustedCapture(raw: SavedCredentials, trusted: Boolean): SavedCredentials =
    // webScheme (H124) is the third domain-bearing claim this KDoc foresaw (R45): an untrusted
    // caller's "http" must not survive to shape the stored uri any more than its host may.
    if (trusted) raw else raw.copy(webDomain = null, webScheme = null, card = raw.card?.copy(webDomain = null))

/**
 * What the unlock prompt says it is unlocking FOR ("a card & login for github.com"). File-level
 * and pure for the same reason as [launderUntrustedCapture] — this is the string H55 was about.
 */
internal fun saveSubject(creds: SavedCredentials): String {
    val what = buildList {
        if (creds.card != null) add("a card")
        if (creds.savable) add("a login")
    }.joinToString(" & ")
    // Card-only capture: the login title() is the app package's label (there is no login), so the
    // card's frame domain is the only site name available — laundered above when untrusted.
    val site = (if (!creds.savable) creds.card?.webDomain else null) ?: creds.title()
    return "$what for $site"
}

/**
 * Card confirm variant, resolved POST-unlock (the normalized-PAN dedupe needs the decrypted
 * working set). [display] is brand + masked last4 ("Visa ••4242") — the ONLY card identity
 * the confirm surface ever shows: never a full PAN, never any CVV.
 */
internal sealed interface CardPlan {
    val display: String

    data class Update(override val display: String, val itemId: String) : CardPlan
    data class New(override val display: String) : CardPlan
}

/**
 * Login confirm variant, resolved POST-unlock (dedupe needs the decrypted working set). Update
 * carries only (itemId, name, username) — NO doc — which FORCES doSave to re-read the item and
 * .copy()-materialize it (swap only the password), never a field-by-field rebuild (the 0.2.x
 * data-loss class, see :77). `username` is the EXISTING item's username, shown in the confirm so a
 * user can tell a password change from a wrong-account merge (auto-saved logins are named by host).
 * Twin of the extension's saveTargetFor (savetarget.test.ts pins the shared 2a/2b/2c rule).
 */
internal sealed interface LoginPlan {
    data class Update(val itemId: String, val name: String, val username: String?) : LoginPlan
    object New : LoginPlan
}

/**
 * The old "Save to andvari?" window. Saves are queued by [AutofillSave] from the service now, and nothing launches
 * this activity; it stays declared (not exported) and ends at once when it is started anyway, as a secure window
 * that hides other apps' overlays and reports nothing saved. It reads no open vault and holds no engine: the save
 * it used to run went through the old path's vault, which no shipped build reaches. The capture's laundering
 * ([launderUntrustedCapture], which the service uses) and the cards this window drew ([SaveCard], [CardSaveCard],
 * [UnlockToSaveCard]) stay in this file.
 */
class SaveConfirmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Set BEFORE any content: login AND card confirms render secret-adjacent material here.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        // Other apps' overlays are hidden while this is shown (API 31+).
        if (android.os.Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        setResult(RESULT_CANCELED) // back / dismiss = don't save
        // The old session store must not be constructed by anything the new app
        // runs. Saving runs on the new code now (AutofillSave queues it from the service) and nothing launches this
        // activity; one that is started anyway is refused before anything of the old path is touched.
        if (OLD_SAVE_CONFIRM_RETIRED) { finish(); return }
        // Nothing of the old save is left here: it read the old path's open vault, which no shipped build reaches. A
        // start with the switch off ends the same way, before anything is read or drawn.
        finish()
    }


}

@Composable
internal fun SaveCard(
    plan: LoginPlan,
    site: String,
    username: String?,
    busy: Boolean,
    error: String?,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    val update = plan as? LoginPlan.Update
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Card(Modifier.fillMaxWidth(), colors = andvariCardColors()) {
            Column(Modifier.padding(20.dp)) {
                Text(if (update != null) "Update login?" else "Save to andvari?", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (update != null) "The password for this saved login will be updated. Its username and other details stay."
                    else "A new login will be saved to your personal vault.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                if (update != null) {
                    // Show the EXISTING item's name + username so a wrong-account merge is visible (amend A).
                    LabeledValue("Login", update.name)
                    if (!update.username.isNullOrEmpty()) { Spacer(Modifier.height(8.dp)); LabeledValue("Username", update.username) }
                } else {
                    LabeledValue("Site", site)
                    if (!username.isNullOrEmpty()) { Spacer(Modifier.height(8.dp)); LabeledValue("Username", username) }
                }
                Spacer(Modifier.height(8.dp))
                LabeledValue("Password", "•••••••• (will be saved)")
                if (error != null) InlineOverlayError(error)
                Spacer(Modifier.height(20.dp))
                val saveLabel = if (update != null) "Update login" else "Save to andvari"
                Button(onClick = onSave, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    // a11yand-08: name the busy spinner with the button's action.
                    if (busy) CircularProgressIndicator(Modifier.height(18.dp).semantics { contentDescription = saveLabel; stateDescription = "working" }, strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    else Text(saveLabel)
                }
                TextButton(onClick = onCancel, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Not now") }
            }
        }
    }
}

/**
 * The card stage ("Update card?" / "Save card to andvari?"). Shows brand + masked last4 ONLY —
 * never the full PAN, never any CVV (FLAG_SECURE is set in onCreate; verified). "Not now" falls
 * through to the login stage when one was captured.
 */
@Composable
internal fun CardSaveCard(
    plan: CardPlan,
    busy: Boolean,
    error: String?,
    onConfirm: () -> Unit,
    onSkip: () -> Unit,
) {
    val isUpdate = plan is CardPlan.Update
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Card(Modifier.fillMaxWidth(), colors = andvariCardColors()) {
            Column(Modifier.padding(20.dp)) {
                Text(if (isUpdate) "Update card?" else "Save card to andvari?", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (isUpdate) "This card is already in your vault — its details (expiry, security code, cardholder) will be updated from this checkout. Its name and number stay as they are."
                    else "A new card will be saved to your personal vault.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                LabeledValue("Card", plan.display)
                if (error != null) InlineOverlayError(error)
                Spacer(Modifier.height(20.dp))
                val confirmLabel = if (isUpdate) "Update card" else "Save card"
                Button(onClick = onConfirm, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    // a11yand-08: name the busy spinner with the button's action.
                    if (busy) CircularProgressIndicator(Modifier.height(18.dp).semantics { contentDescription = confirmLabel; stateDescription = "working" }, strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    else Text(confirmLabel)
                }
                TextButton(onClick = onSkip, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Not now") }
            }
        }
    }
}

@Composable
internal fun UnlockToSaveCard(
    email: String,
    subject: String,
    busy: Boolean,
    error: String?,
    onUnlock: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Card(Modifier.fillMaxWidth(), colors = andvariCardColors()) {
            Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                // #25: geometry, not the raw ᛅ codepoint (tofu on font-hostile surfaces) — see
                // Theme.kt BrandSigil.
                SigilMark(BrandSigil, 40.dp)
                Text("Unlock to save", style = MaterialTheme.typography.titleLarge)
                Text("$email · saving $subject", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
                // a11yand-07: a one-field password form over another app — the IME's Done must
                // submit it (same gate as the button), not merely close the keyboard.
                val submit = { if (password.isNotBlank() && !busy) onUnlock(password) }
                OutlinedTextField(
                    value = password, onValueChange = { password = it }, label = { Text("Master password") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), visualTransformation = PasswordVisualTransformation(),
                    // Cut E (v2 #4): declare the secret to the IME — no suggestions, no learning.
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                )
                if (error != null) InlineOverlayError(error)
                Spacer(Modifier.height(16.dp))
                Button(onClick = { onUnlock(password) }, enabled = password.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) {
                    // a11yand-08: name the busy spinner with the button's action.
                    if (busy) CircularProgressIndicator(Modifier.height(18.dp).semantics { contentDescription = "Unlock"; stateDescription = "working" }, strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    else Text("Unlock")
                }
                TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel") }
            }
        }
    }
}

/**
 * a11yand-15: the one inline-error line for this overlay's three cards. They previously used
 * `onErrorContainer` on a plain Card — a container ink on a non-container surface, and a different
 * token from the sibling AutofillUnlockActivity for the identical error — and none of them
 * announced. Now the main app's idiom: `error` on surface, assertive like ErrorBar.
 */
@Composable
private fun InlineOverlayError(msg: String) {
    Spacer(Modifier.height(12.dp))
    Text(
        msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
    )
}

@Composable
private fun LabeledValue(label: String, value: String) {
    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
}
