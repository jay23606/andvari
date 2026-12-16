package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.NewAccountRememberedNotice
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The fake, counting every call that ends something or deletes something, and able to hold those calls under way
 * ([hold]) or make the next one throw ([throwNext]), as the engine's slow or failing work would.
 */
internal class Ends(val fake: FakeAppApi) : AppApi by fake {
    private val calls = HashMap<String, Int>()

    /** Set: every counted call waits for it before it runs. */
    var hold: CompletableDeferred<Unit>? = null

    /** Set: the next counted call throws it, before it runs. */
    var throwNext: Throwable? = null

    fun count(name: String): Int = calls[name] ?: 0

    fun release() {
        val h = hold
        hold = null
        h?.complete(Unit)
    }

    private suspend fun pass(name: String) {
        calls[name] = count(name) + 1
        throwNext?.let {
            throwNext = null
            throw it
        }
        hold?.await()
    }

    override suspend fun signOut(): PlainResult {
        pass("signOut")
        return fake.signOut()
    }

    override suspend fun signOutConfirmed(check: SignOutCheck): PlainResult {
        pass("signOut")
        return fake.signOutConfirmed(check)
    }

    override suspend fun sendBeforeSignOut(check: SignOutCheck): SendFirstResult {
        pass("sendFirst")
        return fake.sendBeforeSignOut(check)
    }

    override suspend fun tryOpeningAgain(check: SignOutCheck): PlainResult {
        pass("tryOpening")
        return fake.tryOpeningAgain(check)
    }

    override fun dismissPolicyWipe(notice: PolicyWipeNotice) {
        calls["dismissPolicyWipe"] = count("dismissPolicyWipe") + 1
        fake.dismissPolicyWipe(notice)
    }

    override fun dismissNewAccountRemembered(notice: NewAccountRememberedNotice) {
        calls["dismissRemembered"] = count("dismissRemembered") + 1
        fake.dismissNewAccountRemembered(notice)
    }

    override suspend fun forgetAfterUnknownDeletion(check: ForgetUnknownDeletion): PlainResult {
        pass("forgetUnknown")
        return fake.forgetAfterUnknownDeletion(check)
    }

    override val entry: EntryApi = object : EntryApi by fake.entry {
        override suspend fun removeHeldOperatorAccount(account: HeldOperatorAccount): PlainResult {
            pass("removeHeld")
            return fake.entry.removeHeldOperatorAccount(account)
        }

        override suspend fun forgetEarlierAccount(confirmation: EarlierAccountKnown): ForgetEarlierResult {
            pass("forgetEarlier")
            return fake.entry.forgetEarlierAccount(confirmation)
        }
    }

    override val settings: AccountSettingsApi = object : AccountSettingsApi by fake.settings {
        override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult {
            pass("delete")
            return fake.settings.deleteAccount(screen, typedEmail, password, code)
        }
    }

    override val links: LinksApi = object : LinksApi by fake.links {
        override suspend fun switchInstance(prompt: OpenedInvite.OtherInstance): ServerResult {
            pass("switch")
            return fake.links.switchInstance(prompt)
        }

        override suspend fun switchInstanceConfirmed(prompt: OpenedInvite.OtherInstance, check: SignOutCheck): ServerResult {
            pass("switch")
            return fake.links.switchInstanceConfirmed(prompt, check)
        }
    }
}

/** A login saved while the server does not answer: one change waits on this phone. */
internal fun FakeAppApi.offlineSave(name: String) {
    val c = assertNotNull(fakeContent)
    c.setOffline(true)
    assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false), null) })
}

/** The server answers again and what waited is sent. */
internal fun FakeAppApi.sendWaiting() {
    val c = assertNotNull(fakeContent)
    c.setOffline(false)
    runBlocking { c.refresh() }
}

internal val SignOutAsk.step: SignOutStep get() = state.value.step
internal val SignOutAsk.check: SignOutCheck? get() = state.value.check

/**
 * The fake's ask before a secret is shown or copied turned off, for a bed that tests what a page shows rather than the
 * ask: turning it off is asked first, and answered with the scene's master password, as a person would.
 */
internal fun FakeAppApi.askOff() {
    setAskAgain(false)
    // A phone with quick unlock is asked by Face ID first; the answer here is the master password, as a person may choose.
    useMasterPasswordForAsk()
    answerAskWithPassword(io.silencelen.andvari.core.app.fake.FakeScenes.PASSWORD.toCharArray())
    check(!askAgainOnNow()) { "the bed: the ask is still on" }
}

/** Whether the fake's ask setting stands on now, as its snapshot says. */
private fun FakeAppApi.askAgainOnNow(): Boolean = snapshot.askAgainOn
