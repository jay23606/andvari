package io.silencelen.andvari.app.passkey

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.PendingIntentHandler
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.InProcessOverlays
import io.silencelen.andvari.app.autofill.ContentFillSession
import io.silencelen.andvari.app.autofill.FillWindow
import io.silencelen.andvari.app.autofill.UnlockCard
import io.silencelen.andvari.app.autofill.fillUnlockNoticeText
import io.silencelen.andvari.app.autofill.overlayQuickUnlock
import io.silencelen.andvari.app.autofill.overlayUnlock
import io.silencelen.andvari.app.autofill.unlockFaultWords
import io.silencelen.andvari.app.trust.Placeholder
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.app.trust.TrustSeam
import io.silencelen.andvari.app.trust.UiText
import io.silencelen.andvari.app.trust.quickUnlockWords
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.VaultContent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The passkey sheet's unlock row: the fill window's own unlock (the same card, the same password and quick unlock,
 * the same words), which answers the system with the passkey entries once the vault is open ([PasskeyEntries.offers]).
 * The row's one-use value is spent when it answers, so the same row cannot be answered twice; a cancel leaves it live.
 */
@RequiresApi(34)
class PasskeyUnlockActivity : FragmentActivity() {

    private var busy by mutableStateOf(false)
    private var errorText by mutableStateOf<String?>(null)
    private var oneUse: String? = null

    private val model: TrustModel by lazy { TrustSeam.model(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        window.setHideOverlayWindows(true)
        window.decorView.filterTouchesWhenObscured = true
        setResult(RESULT_CANCELED)
        oneUse = PasskeyTokens.of(intent)
        val request = runCatching { PendingIntentHandler.retrieveBeginGetCredentialRequest(intent) }.getOrNull()
        if (request == null || !PasskeyTokens.unlocks.isLive(oneUse)) {
            finish(); return
        }
        TrustSeam.keyWrap(applicationContext).attach(this)
        lifecycleScope.launch {
            withTimeoutOrNull(STARTING_WAIT_MS) { model.api.snapshots.first { it.phase != AppPhase.STARTING } }
            begin(request)
        }
    }

    override fun onDestroy() {
        runCatching { TrustSeam.keyWrap(applicationContext).detach(this) }
        super.onDestroy()
    }

    private val obscuredTold = BooleanArray(1)

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean = FillWindow.dispatch(this, ev, obscuredTold) { super.dispatchTouchEvent(it) }

    private fun begin(request: BeginGetCredentialRequest) {
        when (val access = PasskeySeams.access(applicationContext)) {
            is ContentFillSession.Access.Open -> {
                ContentFillSession.HardLock.arm(applicationContext)
                answer(request, access.content)
                return
            }
            ContentFillSession.Access.SignedOut -> {
                finish(); return
            }
            ContentFillSession.Access.Locked -> Unit
        }
        val locked = model.api.snapshot.locked ?: run { finish(); return }
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            AndvariTheme {
                UnlockCard(
                    email = locked.prompt.email.orEmpty(),
                    busy = busy,
                    error = errorText,
                    offerBiometricHint = false,
                    notice = fillUnlockNoticeText(locked),
                    onUnlock = { pw -> unlockWith(locked, pw, request) },
                    onCancel = { finish() },
                )
            }
        }
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (locked.quickUnlock) tryQuickUnlock(locked, request)
    }

    private fun tryQuickUnlock(locked: LockedScreen, request: BeginGetCredentialRequest) {
        if (busy) return
        lifecycleScope.launch {
            val r = runCatching { overlayQuickUnlock(model.api, locked, PASSKEY_UNLOCK_GRANTS_NO_FILL) }.getOrElse { t ->
                errorText = unlockFaultWords(t, model.api.snapshot).shown()
                return@launch
            }
            if (r == QuickUnlockResult.DONE) {
                unlocked(request)
            } else {
                quickUnlockWords(r, model.api.retryAfterSeconds())?.let { errorText = it.shown() }
            }
        }
    }

    private fun unlockWith(locked: LockedScreen, password: String, request: BeginGetCredentialRequest) {
        if (busy) return
        busy = true
        errorText = null
        lifecycleScope.launch {
            val r = runCatching { overlayUnlock(model.api, locked, password, PASSKEY_UNLOCK_GRANTS_NO_FILL) }.getOrElse { t ->
                busy = false
                errorText = unlockFaultWords(t, model.api.snapshot).shown()
                return@launch
            }
            if (r == VaultUnlockResult.DONE) {
                unlocked(request)
            } else {
                busy = false
                errorText = (UiText.forResult(r, model.api.retryAfterSeconds()) ?: UiText.ph(Placeholder.REFUSAL)).shown()
            }
        }
    }

    /** As the fill window: the person just acted, the idle lock is armed, and the first sync is awaited (bounded). */
    private suspend fun unlocked(request: BeginGetCredentialRequest) {
        busy = true
        model.touched()
        InProcessOverlays.noteVaultOpenedByFillWindow()
        ContentFillSession.HardLock.arm(applicationContext)
        val access = PasskeySeams.access(applicationContext)
        if (access !is ContentFillSession.Access.Open) {
            finish(); return
        }
        ContentFillSession.ready(access.content)
        answer(request, access.content)
    }

    private fun answer(request: BeginGetCredentialRequest, content: VaultContent) {
        if (!PasskeyTokens.unlocks.retire(oneUse)) {
            setResult(RESULT_CANCELED); finish(); return
        }
        val response = runCatching { PasskeyEntries.offers(this, request, content) }.getOrNull()
        if (response == null) {
            setResult(RESULT_CANCELED); finish(); return
        }
        val result = Intent()
        PendingIntentHandler.setBeginGetCredentialResponse(result, response)
        setResult(RESULT_OK, result)
        finish()
    }

    private companion object {
        /** How long a cold process may take to read its stored state, as the fill window waits. */
        const val STARTING_WAIT_MS = 5_000L
    }
}
