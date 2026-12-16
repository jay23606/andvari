package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeviceRow
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.DevicesScreen
import io.silencelen.andvari.core.app.HowDeviceJoined
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.fake.FakeAccount
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeDevice
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The account's devices on Settings, each an entry with a menu: Sign this device out for every device but this one. It
 * asks no new question: its dialog, titled with the device, is its step, and the sign-out still takes the master
 * password, typed for that very press and held nowhere between two presses. It acts at once on the device the menu was
 * opened for, or on none.
 */
class DeviceMenusTest {
    /** The engine's devices, keeping every sign-out asked: the device's id and the password handed with it. */
    private class Counted(val inner: DevicesApi) : DevicesApi by inner {
        val revokes = ArrayList<Pair<String, String>>()

        override suspend fun revokeDevice(device: DeviceRow, password: String): ProofResult {
            revokes += device.deviceId to password
            return inner.revokeDevice(device, password)
        }
    }

    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        val counted = Counted(fake.devices)

        override val devices: DevicesApi get() = counted

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) EntryMenusSeam.snapshotWith(s, s.account, true) else s
            }

        /**
         * The flow the screens draw from (the model's snapshots): this Api's own, so busy reaches the drawn list, not only
         * [snapshot]. [hold] sets it from [snapshot]; the bed calls it before every read.
         */
        private val held = MutableStateFlow(fake.snapshot)
        override val snapshots: StateFlow<AppSnapshot> get() = held
        fun hold() {
            held.value = snapshot
        }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions: IphoneActions get() = screens.actions
        lateinit var amber: FakeDevice
        lateinit var cobalt: FakeDevice

        init {
            seen()
        }

        fun seen() {
            api.hold()
            m.onSnapshot(api.snapshot)
        }

        /** The list of the screen on show, read from the model's snapshots, held first. */
        fun list(): IphoneRowList {
            api.hold()
            return screens.rows
        }
        fun entry(label: String): IphoneEntry = MenuRig.entry(list(), label)
        fun item(label: String, words: String): EntryMenusSeam.MenuPress = MenuRig.item(entry(label), words)
        fun alert(): IphoneRow.Ask = MenuRig.alert(list())
        fun noAlert(why: String) = assertEquals(emptyList(), MenuRig.alerts(list()).map { it.id }, why)
        fun revokes(): List<Pair<String, String>> = api.counted.revokes.toList()

        fun push(p: EntryMenusSeam.MenuPress, text: String) {
            MenuRig.push(p, text)
            seen()
        }

        fun pushRow(p: IphoneRow.Press, text: String) {
            MenuRig.pushRow(p, text)
            seen()
        }

        fun account(): FakeAccount = assertNotNull(api.fake.session, "the bed: signed in").account
        fun screen(): DevicesScreen? = api.snapshot.account?.devices

        fun publish() {
            api.fake.publish()
            seen()
        }

        /** Settings drawn with the card of the devices open. */
        fun open() {
            if (!m.settingsOnShow() || screen() == null) EntryMenusSeam.openDevices(actions) { seen() }
            assertTrue(m.settingsOnShow(), "the bed: Settings")
            assertNotNull(screen(), "the bed: the devices are open")
        }

        /** The account's devices this one, then amber and cobalt, in that order, on Settings. */
        fun three() {
            account().devices.removeAll { it.deviceId != api.fake.deviceId }
            amber = account().addDevice("dev-amber", AppPlatform.IOS, HowDeviceJoined.REGISTERED)
            cobalt = account().addDevice("dev-cobalt", AppPlatform.IOS, HowDeviceJoined.PASSWORD)
            open()
            publish()
            assertEquals(3, assertNotNull(screen()).devices.size, "the bed: three devices")
            list()
        }

        /** A device called [name] put at [at] in the account's own order. */
        fun add(name: String, at: Int): FakeDevice {
            val d = account().addDevice(name, AppPlatform.IOS, HowDeviceJoined.PASSWORD)
            account().devices.remove(d)
            account().devices.add(at, d)
            publish()
            return d
        }

        fun drop(d: FakeDevice) {
            account().devices.remove(d)
            publish()
        }

        fun lock() {
            actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }
    }

    private companion object {
        val SIGN_OUT: String = IphoneSentences.placeholder(IphonePlaceholder.DEVICE_REVOKE).shown()
        const val PASSWORD = FakeScenes.PASSWORD
    }

    /** Attack: a sign-out offered for this device, or while busy; a menu press today's rows would not draw; a dialog not titled with its device. */
    @Test
    fun everyDeviceButThisOneOffersSignOutAndNothingElse() {
        val b = Bed()
        b.three()
        for (label in listOf("dev-amber", "dev-cobalt")) {
            val e = b.entry(label)
            assertEquals(setOf(SIGN_OUT), MenuRig.enabledWords(e), "$label: the press that acts")
            assertTrue(setOf(SIGN_OUT).containsAll(MenuRig.drawnWords(e)), "$label: nothing more: ${MenuRig.drawnWords(e)}")
            MenuRig.dialogNames(e, label)
        }
        val named = listOf("dev-amber", "dev-cobalt")
        for (e in MenuRig.entries(b.list()).filter { e -> named.none { e.title.shown().contains(it) } }) {
            assertFalse(SIGN_OUT in MenuRig.drawnWords(e), "no sign-out on '${e.title.shown()}' (this device's own line among them)")
        }
        b.api.busy = true
        b.seen()
        for (label in listOf("dev-amber", "dev-cobalt")) assertEquals(emptySet(), MenuRig.enabledWords(b.entry(label)), "busy: $label")
        b.api.busy = false
        b.seen()
        assertEquals(emptyList(), b.revokes(), "drawing asks nothing")
        b.crashes.none()
    }

    /**
     * Attack: a sign-out from the menu without the master password, or with one the model kept from an earlier press;
     * a new question in front of it (today none comes: the dialog is its step); the password drawn anywhere.
     */
    @Test
    fun signingADeviceOutActsFromItsDialogWithTheMasterPasswordAndNoNewQuestion() {
        val b = Bed()
        b.three()
        val p = b.item("dev-amber", SIGN_OUT)
        assertTrue(p.destructive, "signing a device out is destructive")

        // No password: nothing reaches the engine, and no question stands.
        b.push(p, "")
        assertEquals(emptyList(), b.revokes(), "no password, no sign-out")
        b.noAlert("no new question")

        // The password typed for this press: one press signs amber out, and only amber.
        b.push(b.item("dev-amber", SIGN_OUT), PASSWORD)
        assertEquals(listOf(b.amber.deviceId to PASSWORD), b.revokes(), "amber, with the password typed")
        b.noAlert("no new question")

        // A press with nothing typed for it signs nobody out: the model keeps no password from the press before.
        b.push(b.item("dev-cobalt", SIGN_OUT), "")
        assertEquals(1, b.revokes().size, "cobalt stays")

        // The password stands in no row of the page.
        for (r in MenuRig.rows(b.list())) {
            assertFalse(PASSWORD in r.id, "${r.id} holds the password")
            val words = when (r) {
                is IphoneRow.Line -> r.text.shown()
                is IphoneRow.Title -> r.text.shown()
                is IphoneRow.Press -> r.label.shown()
                is IphoneRow.Ask -> r.question.shown()
                else -> ""
            }
            assertFalse(PASSWORD in words, "${r.id} draws the password")
        }
        for (e in MenuRig.entries(b.list())) assertFalse(PASSWORD in e.id || PASSWORD in e.title.shown(), "${e.id} holds the password")
        b.crashes.none()
    }

    /** Attack: a kept sign-out acting on the device that now stands where its device stood. */
    @Test
    fun aKeptSignOutActsOnItsOwnDeviceOrOnNone() {
        val b = Bed()
        b.three()
        val first = b.list()
        val keptAmber = MenuRig.item(MenuRig.entry(first, "dev-amber"), SIGN_OUT)
        val keptCobalt = MenuRig.item(MenuRig.entry(first, "dev-cobalt"), SIGN_OUT)

        // A device added above: the kept press of amber signs amber out, and only amber.
        val dawn = b.add("dev-dawn", 0)
        b.list()
        b.push(keptAmber, PASSWORD)
        assertEquals(listOf(b.amber.deviceId to PASSWORD), b.revokes())

        // Cobalt went and another took its place: the kept press of cobalt signs nobody out.
        val at = b.account().devices.indexOf(b.cobalt)
        b.drop(b.cobalt)
        b.add("dev-ember", at)
        b.list()
        b.push(keptCobalt, PASSWORD)
        assertEquals(1, b.revokes().size, "cobalt went")

        // The device of a kept press went: nothing.
        val keptDawn = b.item("dev-dawn", SIGN_OUT)
        b.drop(dawn)
        b.list()
        b.push(keptDawn, PASSWORD)
        assertEquals(1, b.revokes().size, "dawn went")
        b.noAlert("nothing asked")
        b.crashes.none()
    }

    /** Attack: a menu that outlives a lock, or a kept press that signs a device out after it. */
    @Test
    fun aLockEndsTheMenuAndNothingKeptActsAfterIt() {
        val b = Bed()
        b.three()
        val keptAmber = b.item("dev-amber", SIGN_OUT)
        val keptCobalt = b.item("dev-cobalt", SIGN_OUT)
        b.lock()
        assertEquals(emptyList(), MenuRig.alerts(b.list()).map { it.id }, "the locked screen holds no alert")
        b.unlock()
        b.open()
        b.list()
        b.noAlert("no alert stands after the lock")
        b.push(keptAmber, PASSWORD)
        b.push(keptCobalt, PASSWORD)
        b.noAlert("a press kept from before the lock opens nothing")
        assertEquals(emptyList(), b.revokes(), "nothing kept from before the lock reaches the engine")
        b.crashes.none()
    }
}
