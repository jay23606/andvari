package io.silencelen.andvari.desktop

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.crypto.Totp
import kotlinx.coroutines.runBlocking
import io.silencelen.andvari.desktop.trust.TOTP_URI_UNREADABLE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ux-error--6 (polish audit 2026-07-27): the item detail's TOTP row answered an unreadable stored
 * `otpauth://` URI by putting the literal string "invalid" in the CODE slot — monospace headline,
 * a frozen "30s" beside it, and the copy button still live, so clicking it put the word "invalid"
 * on the clipboard with a scheduled auto-clear. The row now branches on the parse BEFORE it
 * renders anything code-shaped; these pin the two facts that branch rests on.
 */
class TotpRowTest {

    /** The parse the row's `remember(uri)` performs — garbage must be a clean null (never a
     *  throw escaping composition, and never a "code"). */
    @Test
    fun anUnreadableUriParsesToNullRatherThanACode() {
        for (bad in listOf("", "invalid", "otpauth://totp/", "https://example.org", "not a uri at all")) {
            assertNull(runCatching { Totp.parseUri(bad) }.getOrNull(), "'$bad' must not parse to a TOTP config")
        }
    }

    /** …and a real URI still parses, so the failure branch can't swallow working codes. */
    @Test
    fun aRealUriStillParses() {
        val cfg = assertNotNull(runCatching { Totp.parseUri("otpauth://totp/andvari:e@x?secret=JBSWY3DPEHPK3PXP&issuer=andvari") }.getOrNull())
        // The row seeds its countdown from the parsed period instead of a hardcoded 30 — so a
        // non-default-period URI no longer shows a wrong first frame.
        val remaining = Totp.secondsRemaining(cfg, 0)
        assertTrue(remaining in 1..cfg.periodSeconds, "the seeded countdown must be inside the parsed period")
    }

    private val personal = FakeVaultContent.PERSONAL_VAULT_ID
    private val rfcKey = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"

    private fun loginWith(c: FakeVaultContent, totp: String): String =
        c.seed(personal, ItemDoc(type = "login", name = "T", login = LoginData(password = "pw", totp = totp)))

    /** What the row reads each second: the digits and the seconds left, then the next code a step later. */
    @Test
    fun theRowReadsTheRealCodeAndItsSecondsAndTheNextOneAStepLater() {
        val c = FakeVaultContent()
        val id = loginWith(c, "otpauth://totp/x?secret=$rfcKey")
        c.nowMs = 1_111_111_109_000
        val first = assertNotNull(c.oneTimeCode(id))
        assertEquals("081804", first.code)
        assertEquals(1, first.secondsRemaining)
        assertEquals(30, first.periodSeconds)
        c.nowMs = 1_111_111_111_000
        val next = assertNotNull(c.oneTimeCode(id))
        assertEquals("050471", next.code)
        assertEquals(29, next.secondsRemaining)
        // The same code a second later inside one period: only the countdown moves.
        c.nowMs = 1_111_111_112_000
        val same = assertNotNull(c.oneTimeCode(id))
        assertEquals("050471", same.code)
        assertEquals(28, same.secondsRemaining)
    }

    /** A 60 s period and 8 digits reach the row as such, and a bare key shows what its otpauth form shows. */
    @Test
    fun aLongPeriodEightDigitsAndABareKeyAreReadAsTheyAreWritten() {
        val c = FakeVaultContent()
        val eight = loginWith(c, "otpauth://totp/x?secret=$rfcKey&digits=8&period=60")
        val six = loginWith(c, "otpauth://totp/x?secret=$rfcKey&period=60")
        val bare = loginWith(c, rfcKey)
        val plain = loginWith(c, "otpauth://totp/andvari?secret=$rfcKey")
        c.nowMs = 1_111_111_109_000
        val long = assertNotNull(c.oneTimeCode(eight))
        assertEquals(60, long.periodSeconds)
        assertEquals(8, long.code.length)
        assertEquals(60 - (1_111_111_109L % 60).toInt(), long.secondsRemaining)
        assertEquals(assertNotNull(c.oneTimeCode(six)).code, long.code.takeLast(6), "the same counter, truncated to six")
        assertEquals(assertNotNull(c.oneTimeCode(plain)), assertNotNull(c.oneTimeCode(bare)))
    }

    /** A key changed in the editor is what the row reads next; a key that is no code is refused by the save. */
    @Test
    fun aKeyEditedInTheEditorIsReadAtOnce() = runBlocking<Unit> {
        val c = FakeVaultContent()
        val id = loginWith(c, "otpauth://totp/x?secret=$rfcKey")
        c.nowMs = 1_111_111_109_000
        assertEquals("081804", assertNotNull(c.oneTimeCode(id)).code)
        val other = "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP"
        assertEquals(ActionResult.Ok, c.saveLogin(id, LoginInput("T", "", "pw", emptyList(), "", other, false), null))
        val changed = assertNotNull(c.oneTimeCode(id))
        assertTrue(changed.code != "081804" && changed.code.length == 6, changed.code)
        // The editor refuses a key that is no code, so the row keeps reading the last good one.
        assertIs<ActionResult.Failed>(c.saveLogin(id, LoginInput("T", "", "pw", emptyList(), "", "otpauth://totp/x?secret=", false), null))
        assertEquals(changed, c.oneTimeCode(id))
    }

    /** The replacement copy: it names the fix the user can actually perform. Desktop-local (a
     *  stored-data problem, not one of the canon's mapped failures) — pinned so it can't drift
     *  back into a bare token. */
    @Test
    fun theUnreadableNoticeNamesTheRepair() {
        assertEquals("andvari can't make a code from this item's setup key. Edit the item and enter the key again.", TOTP_URI_UNREADABLE)
    }
}
