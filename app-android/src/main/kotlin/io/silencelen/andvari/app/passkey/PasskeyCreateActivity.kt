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
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.domerrors.NotSupportedError
import androidx.credentials.exceptions.domerrors.SecurityError
import androidx.credentials.exceptions.domerrors.UnknownError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The person picked andvari's place to create a passkey in the system's sheet. The one-use value is spent first and
 * the request read again ([PasskeyCreation.open]); a locked vault is unlocked with the fill window's own unlock (the
 * same card, the same password and quick unlock, the same words). Then the caller and the exclude list are checked
 * ([PasskeyCreation.vet]), the system is asked to verify the person for this request ([PasskeySeams.createPersonCheck]),
 * and the passkey is made and kept in the personal vault ([PasskeyCreation.make]); the site gets the new passkey
 * only after the vault kept it, and a DOM error with nothing in it otherwise. The idle lock is armed afterwards.
 */
@RequiresApi(34)
class PasskeyCreateActivity : FragmentActivity() {

    private var busy by mutableStateOf(false)
    private var errorText by mutableStateOf<String?>(null)
    private var answered = false

    private val model: TrustModel by lazy { TrustSeam.model(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        window.setHideOverlayWindows(true)
        window.decorView.filterTouchesWhenObscured = true
        setResult(RESULT_CANCELED)
        val request = runCatching { PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent) }.getOrNull()
        val picked = PasskeyCreation.open(PasskeyTokens.of(intent), PasskeyTokens.creates, request)
        if (picked !is CreateStep.Picked) {
            answer(picked); return
        }
        TrustSeam.keyWrap(applicationContext).attach(this)
        lifecycleScope.launch {
            withTimeoutOrNull(STARTING_WAIT_MS) { model.api.snapshots.first { it.phase != AppPhase.STARTING } }
            when (val access = PasskeySeams.access(applicationContext)) {
                is ContentFillSession.Access.Open -> proceed(picked, access.content)
                ContentFillSession.Access.SignedOut -> answer(null)
                ContentFillSession.Access.Locked -> showUnlock(picked)
            }
        }
    }

    override fun onDestroy() {
        runCatching { TrustSeam.keyWrap(applicationContext).detach(this) }
        super.onDestroy()
    }

    private val obscuredTold = BooleanArray(1)

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean = FillWindow.dispatch(this, ev, obscuredTold) { super.dispatchTouchEvent(it) }

    private fun showUnlock(picked: CreateStep.Picked) {
        val locked = model.api.snapshot.locked ?: run { answer(null); return }
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            AndvariTheme {
                UnlockCard(
                    email = locked.prompt.email.orEmpty(),
                    busy = busy,
                    error = errorText,
                    offerBiometricHint = false,
                    notice = fillUnlockNoticeText(locked),
                    onUnlock = { pw -> unlockWith(locked, pw, picked) },
                    onCancel = { finish() },
                )
            }
        }
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (locked.quickUnlock) tryQuickUnlock(locked, picked)
    }

    private fun tryQuickUnlock(locked: LockedScreen, picked: CreateStep.Picked) {
        if (busy) return
        lifecycleScope.launch {
            val r = runCatching { overlayQuickUnlock(model.api, locked, PASSKEY_UNLOCK_GRANTS_NO_FILL) }.getOrElse { t ->
                errorText = unlockFaultWords(t, model.api.snapshot).shown()
                return@launch
            }
            if (r == QuickUnlockResult.DONE) {
                unlocked(picked)
            } else {
                quickUnlockWords(r, model.api.retryAfterSeconds())?.let { errorText = it.shown() }
            }
        }
    }

    private fun unlockWith(locked: LockedScreen, password: String, picked: CreateStep.Picked) {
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
                unlocked(picked)
            } else {
                busy = false
                errorText = (UiText.forResult(r, model.api.retryAfterSeconds()) ?: UiText.ph(Placeholder.REFUSAL)).shown()
            }
        }
    }

    /** As the fill window: the person just acted, the idle lock is armed, and the first sync is awaited (bounded). */
    private suspend fun unlocked(picked: CreateStep.Picked) {
        busy = true
        model.touched()
        InProcessOverlays.noteVaultOpenedByFillWindow()
        ContentFillSession.HardLock.arm(applicationContext)
        val access = PasskeySeams.access(applicationContext)
        if (access !is ContentFillSession.Access.Open) {
            answer(null); return
        }
        ContentFillSession.ready(access.content)
        proceed(picked, access.content)
    }

    private suspend fun proceed(picked: CreateStep.Picked, content: VaultContent) {
        val step = runCatching {
            val origin = PasskeySeams.callerOrigin(applicationContext)
            PasskeyCreation.proceed(
                picked,
                vet = { p -> withContext(Dispatchers.IO) { PasskeyCreation.vet(p, content, origin::check) } },
                check = { ready -> PasskeyCreation.personCheck(ready, this@PasskeyCreateActivity) },
                make = { ready, person -> PasskeyCreation.make(ready, content, person, System.currentTimeMillis(), TrustSeam.crypto(applicationContext)) },
            )
        }.getOrNull()
        answer(step)
    }

    private fun answer(step: CreateStep?) {
        if (answered) return
        answered = true
        val result = Intent()
        when (step) {
            is CreateStep.Answer ->
                PendingIntentHandler.setCreateCredentialResponse(result, CreatePublicKeyCredentialResponse(step.responseJson))
            is CreateStep.Refused -> if (step.error == CreateRefusal.CANCELLED) {
                PendingIntentHandler.setCreateCredentialException(result, CreateCredentialCancellationException())
            } else PendingIntentHandler.setCreateCredentialException(
                result,
                CreatePublicKeyCredentialDomException(
                    when (step.error) {
                        CreateRefusal.SECURITY -> SecurityError()
                        CreateRefusal.INVALID_STATE -> InvalidStateError()
                        CreateRefusal.NOT_SUPPORTED -> NotSupportedError()
                        CreateRefusal.NOT_KEPT -> UnknownError()
                        CreateRefusal.NOT_ALLOWED, CreateRefusal.CANCELLED -> NotAllowedError()
                    },
                ),
            )
            else -> PendingIntentHandler.setCreateCredentialException(result, CreateCredentialUnknownException())
        }
        runCatching { ContentFillSession.HardLock.arm(applicationContext) }
        setResult(RESULT_OK, result)
        finish()
    }

    private companion object {
        /** How long a cold process may take to read its stored state, as the fill window waits. */
        const val STARTING_WAIT_MS = 5_000L
    }
}
