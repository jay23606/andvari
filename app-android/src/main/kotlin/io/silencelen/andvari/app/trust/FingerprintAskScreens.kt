package io.silencelen.andvari.app.trust

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot

/**
 * Settings' switch for confirming with fingerprint or face, with the line under it. Drawn only where the phone can ask
 * by fingerprint for the open account. It reads the key's state again whenever the screen comes back and after every
 * change made here. On asks for the master password first, every time; off goes at once.
 */
@Composable
internal fun FingerprintAskSetting(model: TrustModel, s: AppSnapshot) {
    val road = model.fingerprint
    val shown by road.state.collectAsState()
    val owner = LocalLifecycleOwner.current
    val returns = remember { mutableIntStateOf(0) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) returns.intValue++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val on = remember(s.account?.accountId, s.account?.quickUnlock?.state, shown.switchReads, returns.intValue) { road.switchState(s) } ?: return
    val change: (Boolean) -> Unit = { wanted -> if (wanted) road.turnOnFromSettings(s) else road.turnOffFromSettings(s) }
    Gap()
    Row(
        Modifier.fillMaxWidth().toggleable(value = on, enabled = !s.busy, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Say(UiText.ph(Placeholder.ASK_FINGERPRINT_ROW), Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null, enabled = !s.busy)
    }
    Quiet(UiText.ph(Placeholder.ASK_FINGERPRINT_LINE))
}

/**
 * The offer to turn the fingerprint ask on again, over the open vault, once the master password has answered the ask
 * whose key was gone and what that ask waited for is done. "Turn on" makes the new key straight away; "Not now", a swipe
 * down or a tap outside makes nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FingerprintAskOffer(model: TrustModel, s: AppSnapshot) {
    val road = model.fingerprint
    val shown by road.state.collectAsState()
    if (!shown.offer || s.phase != AppPhase.UNLOCKED) return
    ModalBottomSheet(
        onDismissRequest = { road.offerNotNow() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        FingerprintAskOfferBody(onTurnOn = { road.offerTurnOn() }, onNotNow = { road.offerNotNow() })
    }
}

/** The offer's content: the mark, the question, the line under it, and the two presses. */
@Composable
internal fun FingerprintAskOfferBody(onTurnOn: () -> Unit, onNotNow: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Default.Fingerprint, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
        Say(
            UiText.ph(Placeholder.ASK_FINGERPRINT_OFFER),
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.titleLarge.copy(textAlign = TextAlign.Center),
        )
        Say(
            UiText.ph(Placeholder.QUICK_UNLOCK_OFFER_CHANGE_LATER),
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onTurnOn, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Say(UiText.ph(Placeholder.TURN_ON)) }
        TextButton(onClick = onNotNow, modifier = Modifier.fillMaxWidth()) { Say(UiText.ph(Placeholder.NOT_NOW)) }
    }
}
