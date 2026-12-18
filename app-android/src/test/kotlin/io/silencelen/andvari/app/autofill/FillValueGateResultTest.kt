package io.silencelen.andvari.app.autofill

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.view.autofill.AutofillManager
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Source
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What the value gate hands back after a pick. Without a mark, the platform keeps the gate's values in place of the
 * picked row for the rest of its fill session and fills them again on a later tap without asking andvari, a lock in
 * between included. From Android 12 the gate marks its result as used once, so every pick asks the gate again. Android
 * 10 and 11 have no such mark.
 *
 * The phone runtimes here are Android 14 and 15. Android 11, 12, 12L and 13 are run on each runtime with the version
 * number set to theirs, which is the number the gate reads.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35])
class FillValueGateResultTest {
    private val rig = BrowserTrustRig()
    private val ctx get() = rig.ctx
    private val shop = "com.example.shop"
    private val realSdk = Build.VERSION.SDK_INT

    private lateinit var vault: BrowserTrustRig.Vault

    @Before
    fun setUp() {
        rig.setUp()
        vault = rig.openVault()
        rig.addLogin(vault, "Shop A", "a@example.com", "pw-shpa", "androidapp://$shop")
        rig.install(shop, Source.PLAY_STORE, rig.cert("the shop app's own certificate"))
        gate = run {
            val r = BrowserTrustSeam.directResponse(ctx, vault.content, rig.appLoginForm(shop))
            val rows = rig.datasets(r)
            assertEquals(1, rows.size, "rig: one login, one row")
            assertNotNull(BrowserTrustSeam.valueGateOf(rows.single()), "rig: the row is behind the gate")
        }
    }

    private lateinit var gate: Intent

    /** Every gate a pick launched: each is destroyed after the test, so none stays into the next test. */
    private val launched = ArrayList<ActivityController<Activity>>()

    @After
    fun tearDown() {
        for (c in launched) runCatching { if (!c.get().isDestroyed) c.destroy() }
        launched.clear()
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", realSdk)
        rig.tearDown()
    }

    /** Fires the gate as the platform does on a pick and returns its result intent; the vault is open. */
    private fun pick(sdk: Int): Intent {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
        // The pick is covered by a fill unlock for the shop's form, as after the autofill unlock: its one fill goes at once.
        vault = rig.fillUnlock(vault, rig.appLoginForm(shop))
        @Suppress("UNCHECKED_CAST")
        val cls = Class.forName(checkNotNull(gate.component).className) as Class<Activity>
        val controller = Robolectric.buildActivity(cls, Intent(gate)).also { launched += it }
        val activity = controller.create().get()
        assertTrue(activity.isFinishing, "API $sdk: the gate shows no window")
        val sa = shadowOf(activity)
        assertEquals(Activity.RESULT_OK, sa.resultCode, "API $sdk: the gate refused while the vault is open")
        val result = assertNotNull(sa.resultIntent, "API $sdk: the gate handed nothing back")
        assertTrue(result.hasExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT), "API $sdk: the result holds the row")
        return result
    }

    @Test
    fun fromAndroid12EveryPickAsksTheGateAgain() {
        for (sdk in listOf(31, 32, 33, realSdk)) {
            val result = pick(sdk)
            assertTrue(
                result.getBooleanExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT_EPHEMERAL_DATASET, false),
                "API $sdk: the platform would keep the values in place of the row",
            )
        }
    }

    @Test
    fun beforeAndroid12ThereIsNoSuchMark() {
        val result = pick(30)
        assertFalse(result.hasExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT_EPHEMERAL_DATASET), "API 30 has no such mark")
    }
}
