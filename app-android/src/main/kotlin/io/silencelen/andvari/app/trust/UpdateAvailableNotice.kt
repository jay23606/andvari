package io.silencelen.andvari.app.trust

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.app.update.AndroidUpdateNotice
import io.silencelen.andvari.app.update.AndroidUpdateState
import io.silencelen.andvari.app.update.AndroidUpdates
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.client.UpdateChannelRules

// The direct download's new-version notice, as the screens draw it: a calm notice at the top of the vault's list while a
// newer version is offered, and Settings' one quiet update line. The check itself is the update notice's
// ([AndroidUpdates]); nothing here asks, downloads or installs anything, and every address comes from its state.

/** The one version the person set aside from the vault's notice (null: none), and the way to set one aside. */
internal interface UpdateSetAside {
    val version: String?

    fun setAside(version: String)
}

/**
 * [UpdateSetAside] in the app's plain UI preferences (beside the theme's mode; nothing secret), so a set-aside holds
 * across restarts. One version only: setting another aside replaces it.
 */
internal class PrefsUpdateSetAside(context: Context) : UpdateSetAside {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override val version: String? get() = prefs.getString(KEY, null)

    override fun setAside(version: String) {
        prefs.edit().putString(KEY, version).apply()
    }

    private companion object {
        const val PREFS_NAME = "andvari-ui"
        const val KEY = "update_set_aside_version"
    }
}

/**
 * What the screens read the notice from: its state and its one action ([updates]), the set-aside, and the model, which
 * says whether "this server needs a newer andvari" stands.
 */
internal class UpdateNoticeParts(val updates: AndroidUpdates, val setAside: UpdateSetAside, val model: TrustModel)

/**
 * The notice's parts where the app's activity provides them ([WithUpdateNotice]); null everywhere else (the autofill
 * windows, the drawn tests and the screen images), where no notice and no update line is drawn.
 */
internal val LocalUpdateNotice = staticCompositionLocalOf<UpdateNoticeParts?> { null }

/** [content] with the app's own notice provided: the one of this process, and the set-aside in the plain preferences. */
@Composable
internal fun WithUpdateNotice(context: Context, model: TrustModel, content: @Composable () -> Unit) {
    val parts = remember(model) { UpdateNoticeParts(AndroidUpdateNotice.forApp(context), PrefsUpdateSetAside(context), model) }
    CompositionLocalProvider(LocalUpdateNotice provides parts, content = content)
}

/**
 * Whether "this server needs a newer andvari" stands for the server on show: core's update-required, or the store
 * build's card that says the same.
 */
internal fun updateRequiredHere(model: TrustModel, s: AppSnapshot): Boolean =
    model.updateNoticeOn(s) || s.instance?.card is InstanceCardState.UpdateAndvari

/**
 * The offer the vault's notice shows: only an offer; not one whose version the person set aside ([setAside]), until a
 * strictly newer one comes (by the same comparison the check uses to call a version newer); and always while
 * "this server needs a newer andvari" stands ([updateRequired]), set aside or not.
 */
internal fun updateNoticeShown(state: AndroidUpdateState, setAside: String?, updateRequired: Boolean): AndroidUpdateState.Available? {
    val offer = state as? AndroidUpdateState.Available ?: return null
    if (updateRequired || setAside == null) return offer
    return offer.takeIf { UpdateChannelRules.compareVersions(it.version, setAside) > 0 }
}

/** The offer's sentence: its version, and the very address its press opens. */
internal fun updateOfferSentence(offer: AndroidUpdateState.Available): UiText =
    UiText.ph(Placeholder.UPDATE_AVAILABLE_FROM, offer.version, offer.downloadUrl)

/**
 * Settings' one update line for [state]: the offer's sentence while one stands (set aside or not); a quiet line for an
 * old list, a list that did not verify and no answer; nothing for the rest. None says up to date.
 */
internal fun updateSettingsLine(state: AndroidUpdateState): UiText? = when (state) {
    is AndroidUpdateState.Available -> updateOfferSentence(state)
    is AndroidUpdateState.Stale -> UiText.ph(Placeholder.UPDATE_LIST_OLD)
    AndroidUpdateState.Unverified -> UiText.ph(Placeholder.UPDATE_LIST_NOT_VERIFIED)
    AndroidUpdateState.Unreachable -> UiText.ph(Placeholder.UPDATE_COULD_NOT_CHECK)
    AndroidUpdateState.NotAsked, AndroidUpdateState.Disabled, is AndroidUpdateState.UpToDate -> null
}

/**
 * The offer's sentence, selectable, so the address can be copied when no browser opens it. Drawn as it is, with no break
 * marks put into the address, so what is copied is the very address the press opens.
 */
@Composable
private fun OfferSentence(offer: AndroidUpdateState.Available, style: TextStyle, color: Color) {
    SelectionContainer { Text(updateOfferSentence(offer).shown(), Modifier.padding(vertical = 4.dp), style = style, color = color) }
}

/**
 * The press that opens the download page through the notice's own action, and the quiet line under it while no browser
 * took the address (until the next press).
 */
@Composable
private fun OpenPagePress(updates: AndroidUpdates, offer: AndroidUpdateState.Available, rest: @Composable () -> Unit = {}) {
    var noBrowser by remember(offer) { mutableStateOf(false) }
    ButtonRow {
        Quieter(UiText.ph(Placeholder.UPDATE_OPEN_DOWNLOAD_PAGE)) { noBrowser = !updates.openDownload() }
        rest()
    }
    if (noBrowser) Quiet(UiText.ph(Placeholder.UPDATE_NO_BROWSER))
}

/**
 * The vault list's new-version notice, while [updateNoticeShown] gives an offer: a card in the default card colours, its
 * sentence in the plain ink (a state, never red), a polite live region, the press that opens the download page, and the
 * press that sets this one version aside, which is not drawn while "this server needs a newer andvari" stands.
 */
@Composable
internal fun UpdateAvailableNotice() {
    val parts = LocalUpdateNotice.current ?: return
    val state by parts.updates.state.collectAsState()
    val s by parts.model.snapshots.collectAsState()
    val required = updateRequiredHere(parts.model, s)
    var setAside by remember(parts) { mutableStateOf(parts.setAside.version) }
    val offer = updateNoticeShown(state, setAside, required) ?: return
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(12.dp)) {
            OfferSentence(offer, MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.onSurface)
            OpenPagePress(parts.updates, offer) {
                if (!required) {
                    val spoken = UiText.ph(Placeholder.UPDATE_SKIP_VERSION_SPOKEN, offer.version).shown()
                    TextButton(
                        onClick = {
                            parts.setAside.setAside(offer.version)
                            setAside = offer.version
                        },
                        modifier = Modifier.semantics { contentDescription = spoken },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                    ) { Say(UiText.ph(Placeholder.UPDATE_SKIP_VERSION)) }
                }
            }
        }
    }
}

/**
 * Settings' update line, at its foot ([updateSettingsLine]), muted: while an offer stands, set aside or not, its sentence
 * and the same download press; otherwise the one quiet line of the state, if it has one. No heading over it.
 */
@Composable
internal fun UpdateSettingsLines() {
    val parts = LocalUpdateNotice.current ?: return
    val state by parts.updates.state.collectAsState()
    val offer = state as? AndroidUpdateState.Available
    if (offer == null) {
        updateSettingsLine(state)?.let { Quiet(it) }
        return
    }
    OfferSentence(offer, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
    OpenPagePress(parts.updates, offer)
}
