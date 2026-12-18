package io.silencelen.andvari.app.autofill

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import io.silencelen.andvari.app.trust.AskPasswordDialog
import io.silencelen.andvari.app.trust.FingerprintAsk
import io.silencelen.andvari.app.trust.FingerprintAskResult
import io.silencelen.andvari.app.trust.KeystoreAskSigner
import io.silencelen.andvari.app.trust.SystemAskPrompt
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The ask to fill, drawn by an autofill window while its one pick waits on that ask. The app's own ask dialog leaves a
 * fill's ask to the autofill window, so the window draws it here, with the words the app already has: the master
 * password dialog, or the fingerprint prompt over [activity], shown once per ask. When the prompt sends the ask to the
 * master password, or cannot be shown, the dialog draws. Nothing is drawn while no ask to fill is on show. The master
 * password goes to [TrustModel.answerAsk]; Cancel or a dismiss calls [onCancel].
 */
internal class FillAsk(
    private val activity: FragmentActivity,
    private val model: TrustModel,
    private val onCancel: () -> Unit,
) {
    private val fingerprint by lazy { FingerprintAsk(KeystoreAskSigner(activity.applicationContext), SystemAskPrompt(activity)::show) }

    /** The ask the fingerprint prompt was shown for (its use and item); the prompt is shown once per ask. */
    private var prompted by mutableStateOf<Pair<SecretUse, String?>?>(null)

    /** While the fingerprint prompt is up, the master password dialog waits behind it. */
    private var promptUp by mutableStateOf(false)

    /** The fingerprint key of this ask is gone, which the dialog's first line says. */
    private var keyGone by mutableStateOf(false)

    @Composable
    fun OnShow() {
        val s by model.api.snapshots.collectAsState(model.api.snapshot)
        val asking = (s.ask as? AskState.Asking)?.takeIf { it.use == SecretUse.FILL } ?: return
        if (asking.method == AskMethod.BIOMETRIC && prompted != (asking.use to asking.itemId)) {
            SideEffect { promptOnce(s, asking) }
            return
        }
        if (promptUp) return
        AskPasswordDialog(
            SecretUse.FILL, model.askWrongShown(s), asking.waitUntilMs, keyGone = keyGone,
            forExport = asking.forExport, opensGrace = asking.opensGrace,
            onCancel = onCancel,
        ) { model.answerAsk(it) }
    }

    /** The fingerprint prompt for [asking], once; with no account or no ask interface, the dialog draws instead. */
    private fun promptOnce(s: AppSnapshot, asking: AskState.Asking) {
        val which = asking.use to asking.itemId
        if (prompted == which) return
        prompted = which
        val gate = model.askAgain
        val accountId = s.account?.takeIf { s.phase == AppPhase.UNLOCKED }?.accountId
        if (gate == null || accountId == null) return
        promptUp = true
        activity.lifecycleScope.launch {
            val result = try {
                fingerprint.answer(gate, SecretUse.FILL, accountId, forExport = false, opensGrace = asking.opensGrace)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The prompt could not be shown or ended in a fault: this ask goes to the master password.
                gate.useMasterPasswordForAsk()
                FingerprintAskResult.BY_PASSWORD
            } finally {
                promptUp = false
            }
            if (result == FingerprintAskResult.KEY_GONE) keyGone = true
        }
    }
}
