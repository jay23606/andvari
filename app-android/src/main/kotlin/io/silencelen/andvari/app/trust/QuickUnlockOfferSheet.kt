package io.silencelen.andvari.app.trust

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.QuickUnlockSetting
import io.silencelen.andvari.core.app.QuickUnlockState

/**
 * The quick unlock setting when its question may come to the front now: the shared code asks in front
 * ([QuickUnlockSetting.askInFront], once, right after the vault's first opening on this phone for this account, while it
 * can be turned on and is off), the vault is open, and nothing else is in front: no recovery kit step, no warning or
 * notice, no other question ([otherInFront]: one the app holds itself) and no work under way (a system sheet, such as
 * the fingerprint prompt, comes with work under way). Null otherwise.
 */
internal fun quickUnlockOfferInFront(s: AppSnapshot, otherInFront: Boolean): QuickUnlockSetting? {
    if (s.phase != AppPhase.UNLOCKED || otherInFront || s.busy) return null
    val account = s.account ?: return null
    val setting = account.quickUnlock
    if (!setting.askInFront || setting.state != QuickUnlockState.OFF) return null
    if (account.kit != null || account.deviceLink != null || account.opened != null || account.comparing != null) return null
    if (account.signInNotice != null || s.kitWiped != null || s.policyWipe != null || s.rememberedNewAccount != null) return null
    if (s.oldData?.tellNow == true) return null
    return setting
}

/**
 * Whether something the app holds itself is in front, so the question waits: the update notice ([updateNotice]), the
 * question for the name a link carries ([nameAsk]) or the notice of a fault the app contained ([wentWrong]).
 */
internal fun appHoldsTheFront(updateNotice: Boolean, nameAsk: TrustModel.NameAsk?, wentWrong: TrustModel.WentWrong?): Boolean =
    updateNotice || nameAsk != null || wentWrong != null

/** "Turn on" on the sheet: what Settings' switch does, with the setting standing now. */
internal fun quickUnlockOfferTurnOn(model: TrustModel, s: AppSnapshot) {
    val setting = s.account?.quickUnlock ?: return
    model.runSaying({ settings.turnOnQuickUnlock(setting) }, { quickEnrolWords(it, model.api.retryAfterSeconds()) })
}

/** "Not now" on the sheet, a swipe down or a tap outside it: the offer is put off with no later return. */
internal fun quickUnlockOfferNotNow(model: TrustModel, s: AppSnapshot) {
    val setting = s.account?.quickUnlock ?: return
    model.act { settings.quickUnlockNotNowInFront(setting) }
}

/**
 * The question over the open vault, once: when [quickUnlockOfferInFront] allows it the sheet comes up and the shared
 * code marks it shown at once, so it never comes again, whatever the answer and even if the app ends while it is up.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickUnlockOfferInFront(model: TrustModel, s: AppSnapshot, otherInFront: Boolean = false) {
    // Kept in memory only: after the app is ended with the sheet up it does not come again (the shared code marked it
    // shown). The app takes configuration changes itself, so a turn of the phone keeps it.
    var up by remember(s.account?.accountId) { mutableStateOf(false) }
    val nameAsk by model.nameAsk.collectAsState()
    val wentWrong by model.wentWrong.collectAsState()
    val ask = quickUnlockOfferInFront(s, appHoldsTheFront(otherInFront, nameAsk, wentWrong))
    LaunchedEffect(ask) {
        if (ask != null && !up) {
            up = true
            model.act { settings.quickUnlockAskedInFront(ask) }
        }
    }
    if (!up || s.phase != AppPhase.UNLOCKED) return
    val answer: (Boolean) -> Unit = { yes ->
        up = false
        if (yes) quickUnlockOfferTurnOn(model, s) else quickUnlockOfferNotNow(model, s)
    }
    ModalBottomSheet(
        onDismissRequest = { answer(false) },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        QuickUnlockOfferBody(onTurnOn = { answer(true) }, onNotNow = { answer(false) })
    }
}

/** The sheet's content: the mark, the question, the line under it, and the two presses. */
@Composable
internal fun QuickUnlockOfferBody(onTurnOn: () -> Unit, onNotNow: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Default.Fingerprint, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
        Say(
            UiText.ph(Placeholder.QUICK_UNLOCK_OFFER_QUESTION),
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.titleLarge.copy(textAlign = TextAlign.Center),
        )
        Say(
            UiText.ph(Placeholder.QUICK_UNLOCK_OFFER_CHANGE_LATER),
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // At least 48 dp, and taller where the words need it: at the largest text a fixed height clipped them.
        Button(onClick = onTurnOn, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Say(UiText.ph(Placeholder.TURN_ON)) }
        TextButton(onClick = onNotNow, modifier = Modifier.fillMaxWidth()) { Say(UiText.ph(Placeholder.NOT_NOW)) }
    }
}
