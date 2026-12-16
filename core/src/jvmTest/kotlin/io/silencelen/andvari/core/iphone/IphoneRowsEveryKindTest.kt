package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * By reflection: the gallery of rows holds every kind of row and every value of every enum a row carries, so a kind
 * added later without its gallery row is red; and every entry screen gets its list that says it is not drawn yet.
 */
class IphoneRowsEveryKindTest {

    /** Every row of every gallery page, the question over the screen opened too. */
    private fun galleryRows(): List<IphoneRow> {
        val b = RowsBed()
        val out = ArrayList<IphoneRow>()
        for (p in 0 until b.screens.galleryPages) out += b.all(b.screens.gallery(p))
        out.filterIsInstance<IphoneRow.Press>().filter { it.id == "asks.over.open" }.forEach { it.tap.press(emptyMap()) }
        out += b.all(b.screens.gallery(b.screens.galleryPages - 1))
        return out
    }

    private val kinds: List<Class<*>> = IphoneRow::class.java.declaredClasses.filter { IphoneRow::class.java.isAssignableFrom(it) }

    /**
     * Kinds the iPhone app cannot draw yet, so no gallery page shows them (the app walks every gallery page). A kind
     * leaves this set when its gallery page is added; while it is here, the gallery must not show it.
     */
    private val notDrawnYet: Set<Class<*>> = emptySet()

    /**
     * Values of a row's enums the iPhone app cannot draw yet. A value leaves this set when Swift draws it and the gallery
     * shows it; while it is here, the gallery must not show it.
     */
    private val valuesNotDrawnYet: Set<Any> = emptySet()

    /** Attack: a kind of row, or a look, a style, a tone or a kind of input, that no gallery list holds. */
    @Test
    fun everyKindOfRowAndEveryValueOfItsEnumsIsInTheGallery() {
        val rows = galleryRows()
        val seen = rows.map { it.javaClass }.toSet()
        assertTrue(kinds.size >= 15, "the kinds are found: $kinds")
        for (k in kinds) {
            if (k in notDrawnYet) {
                assertTrue(k !in seen, "the gallery shows a ${k.simpleName}: take it out of the kinds not drawn yet")
            } else {
                assertTrue(k in seen, "the gallery holds a ${k.simpleName}")
            }
        }

        val drawn = rows.filterIsInstance<IphoneRow.Field>()
        assertTrue(drawn.any { it.masked } && drawn.any { !it.masked && it.eyePress != null } && drawn.any { it.clipDone }, "the gallery holds a hidden, a shown and a copied field")

        val fields = kinds.flatMap { k -> k.declaredFields.filter { it.type.isEnum } }
        val enums = fields.map { it.type }.toSet()
        assertTrue(
            enums.containsAll(listOf(IphoneLineLook::class.java, IphoneTone::class.java, IphonePressStyle::class.java, IphoneInputKind::class.java)),
            "the enums are found: $enums",
        )
        val values = HashSet<Any>()
        for (f in fields) {
            f.isAccessible = true
            for (r in rows) if (f.declaringClass.isInstance(r)) values += f.get(r)
        }
        for (e in enums) {
            for (v in e.enumConstants) {
                if (v in valuesNotDrawnYet) {
                    assertTrue(v !in values, "the gallery shows ${e.simpleName}.$v: take it out of the values not drawn yet")
                } else {
                    assertTrue(v in values, "the gallery holds ${e.simpleName}.$v")
                }
            }
        }
        assertTrue(IphonePressPlace::class.java in enums, "the place of a press is found: $enums")
    }

    /** Attack: an entry screen without its list, or with another screen's id or key. */
    @Test
    fun everyEntryScreenGetsItsNotDrawnList() {
        val screens = EntryScreen::class.java.declaredClasses.filter { EntryScreen::class.java.isAssignableFrom(it) && it != EntryScreen::class.java }
        assertTrue(screens.size >= 31, "the entry screens are found: ${screens.size}")
        val b = RowsBed()
        val keys = HashSet<String>()
        for (c in screens) {
            val l = IphoneScreenRows.notDrawn(b.form, Place(AppPhase.ENTRY, c.kotlin))
            val line = assertIs<IphoneRow.Line>(l.rows.single(), c.simpleName)
            assertTrue(line.id.contains(c.simpleName), "${c.simpleName}: ${line.id}")
            assertEquals(IphonePlaceholder.SCREEN_NOT_DRAWN, assertIs<IphoneText.Ph>(line.text).placeholder)
            assertTrue(keys.add(l.screenKey), "${c.simpleName} has a key of its own: ${l.screenKey}")
        }
    }

    /** Attack: a screen the engine's fake reaches is drawn as anything but its not-drawn list. */
    @Test
    fun everySceneOfTheFakeGetsTheListOfItsScreen() {
        val reached = HashSet<Class<*>>()
        for (scene in FakeScene.entries) {
            val api = if (FakeScenes.desktopOnly(scene)) FakeScenes.desktopAt(scene) else fake(scene)
            val crashes = Crashes()
            val m = model(api, crashes)
            val screens = IphoneScreens(m, crashes.scope, {})
            val l = screens.rows
            val s = api.snapshot
            val name = s.entry?.javaClass?.simpleName ?: s.locked?.javaClass?.simpleName ?: "none"
            s.entry?.let { reached += it.javaClass }
            // The phase and the class; an entry screen of a journey adds the mark of its journey.
            val journey = screens.form.journeyMark(s.entry?.journey)
            val key = s.phase.name + ":" + name + (if (journey == null) "" else "#$journey")
            // The open vault's list adds the mark of the vault's opening after the key of its phase and class; a device
            // link's page, the mark of the link.
            val vault = drawsOpenVault(m.placeOf(s), s)
            val mark = when {
                IphoneKitRows.showsInVault(m.placeOf(s), s) -> ""
                IphoneOpenedRows.shows(m.placeOf(s), s) -> "+opened"
                IphoneCompareRows.shows(m.placeOf(s), s) -> "+compare"
                IphoneMoveRows.shows(m.placeOf(s), s) -> "+move"
                IphoneDeviceLinkRows.shows(m.placeOf(s), s) -> "+deviceLink"
                else -> "@vault"
            }
            if (vault) assertTrue(l.screenKey.startsWith("$key$mark"), "$scene: ${l.screenKey}") else assertEquals(key, l.screenKey, "$scene")
            // The first screen, the sign-in choice, the forgotten password and the server choice are drawn as their own
            // rows (IphoneFirstRunRowsTest, IphoneSignInChoiceRowsTest, IphoneForgotRowsTest, IphoneSignInServerRowsTest), and
            // so is the sign-in, its password and its two-step code (IphoneSignInRowsTest, IphoneSignInCodeRowsTest), and the
            // screen that asks for a link (IphoneLinkRequiredRowsTest), the Trust Gate (IphoneTrustGateRowsTest) and "Use your
            // own server" (IphoneOwnServerRowsTest), and the server the app is connected to (IphoneServerScreenRowsTest), and
            // the address that served a card made for another address (IphoneAddressMismatchRowsTest), and the server an
            // invitation led to that takes no new accounts (IphoneNotTakingAccountsRowsTest), and the claimed device link
            // waiting for the other device (IphoneLinkWaitingRowsTest), and the screen that takes a device link
            // (IphoneLinkEntryRowsTest), and the digits of a device link (IphoneLinkCodeRowsTest), and the screen that takes
            // an invitation (IphoneInviteEntryRowsTest), and the master password of a device link
            // (IphoneLinkPasswordRowsTest), and the server an invitation led to where the person has no account yet
            // (IphoneJoinInviteRowsTest), and the first step of sign-up and its code step (IphoneSignUpEmailRowsTest,
            // IphoneSignUpCodeRowsTest), and the screen that takes a recovery kit (IphoneKitEntryRowsTest), and a device link
            // that ended without linking this device (IphoneLinkEndedRowsTest), and the warning before the operator's recovery
            // (IphoneRecoveryWarningRowsTest), and the new account's form (IphoneCreateAccountRowsTest), and the screen before
            // a kit recovers its account (IphoneKitRecoverRowsTest), and the new master password after a recovery
            // (IphoneReplacePasswordRowsTest), and the screen that asks the operator for help (IphoneAskOperatorRowsTest),
            // and the request for that help on its plain way (IphoneOperatorHelpRowsTest), and the check of the account it
            // delivered (IphoneCheckAccountRowsTest), and the lock screen (IphoneLockRowsTest); every other screen is not yet.
            val signIn = s.entry is EntryScreen.SignIn || s.entry is EntryScreen.LinkRequired || s.entry is EntryScreen.TrustGate || s.entry is EntryScreen.CheckAccount ||
                s.entry is EntryScreen.LinkDeviceWaiting || s.entry is EntryScreen.LinkDeviceEntry || s.entry is EntryScreen.LinkDeviceCode ||
                s.entry is EntryScreen.InviteEntry || s.entry is EntryScreen.LinkDevicePassword || s.entry is EntryScreen.SignUpEmail ||
                s.entry is EntryScreen.SignUpCode || s.entry is EntryScreen.KitEntry || s.entry is EntryScreen.LinkDeviceEnded ||
                s.entry is EntryScreen.RecoveryWarning || s.entry is EntryScreen.CreateAccount || s.entry is EntryScreen.KitRecover ||
                s.entry is EntryScreen.ReplacePassword || s.entry is EntryScreen.AskOperator || s.entry is EntryScreen.OperatorHelp ||
                s.entry is EntryScreen.Kit
            val own = s.entry is EntryScreen.OwnServer || s.entry is EntryScreen.Server || s.entry is EntryScreen.AddressMismatch ||
                s.entry is EntryScreen.NotTakingAccounts || s.entry is EntryScreen.JoinInvite ||
                s.entry.let { it is EntryScreen.ServerChanged && IphoneServerRows.serverChangedDrawn(it) }
            if (vault) assertOpenVaultRows(l, scene)
            if (vault || s.entry is EntryScreen.FirstRun || s.entry is EntryScreen.SignInChoice || s.entry is EntryScreen.Forgot || s.entry is EntryScreen.SignInServer || signIn || own || s.phase == AppPhase.LOCKED) {
                crashes.none()
                continue
            }
            val line =assertIs<IphoneRow.Line>(l.rows.single(), "$scene")
            assertEquals("notDrawn.$name", line.id, "$scene")
            assertEquals(key, l.screenKey, "$scene")
            crashes.none()
        }
        assertTrue(reached.isNotEmpty())
    }
}
