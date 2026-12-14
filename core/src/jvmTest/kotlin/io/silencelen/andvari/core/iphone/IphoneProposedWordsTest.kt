package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHostStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.Strength
import io.silencelen.andvari.core.model.wire.QuotaMeter
import io.silencelen.andvari.core.model.wire.QuotaUse
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lines of the iPhone's screens that were given approved words in one step, read from a fixture of names and words: each
 * holds exactly those words, every slot of them is filled where the line is drawn, and no other line gained words.
 */
class IphoneProposedWordsTest {

    private class Given(val name: String, val words: String)

    /** The first fixture's rows, header left out. */
    private fun given(): List<Given> = given(FIXTURE)

    /** The second fixture's rows (the lines under a new master password and the approve line of a device link). */
    private fun second(): List<Given> = given(FIXTURE_2)

    private fun words2(name: String): String = second().single { it.name == name }.words

    /** The third fixture's rows (the four lines of the account's space on its server). */
    private fun third(): List<Given> = given(FIXTURE_3)

    private fun words3(name: String): String = third().single { it.name == name }.words

    /** The fourth fixture's rows (the line before the recovery kit's Print press). */
    private fun fourth(): List<Given> = given(FIXTURE_4)

    /** The fifth fixture's rows (the line of a screen not in the app yet, and the line in place of the forget question's yes). */
    private fun fifth(): List<Given> = given(FIXTURE_5)

    private fun words5(name: String): String = fifth().single { it.name == name }.words

    /**
     * The ninth fixture's rows (the kit's line while the screen is captured, its line after a screenshot of it, and the
     * spoken name of the camera's live picture).
     */
    private fun ninth(): List<Given> = given(FIXTURE_9)

    private fun words9(name: String): String = ninth().single { it.name == name }.words

    /** A fixture's rows, header left out. */
    private fun given(fixture: String): List<Given> {
        val text = assertNotNull(IphoneProposedWordsTest::class.java.getResource(fixture), "the fixture $fixture").readText(Charsets.UTF_8)
        val lines = text.split("\n").filter { it.isNotEmpty() }
        assertTrue(lines.size in 2..MAX_ROWS, "the fixture's size: ${lines.size}")
        assertEquals(listOf("name", "words"), lines.first().split("\t"), "the fixture's header")
        return lines.drop(1).map { line ->
            val cells = line.split("\t")
            assertEquals(2, cells.size, "two cells: $line")
            Given(cells[0], cells[1])
        }
    }

    private fun entry(name: String): IphonePlaceholder =
        assertNotNull(IphonePlaceholder.entries.firstOrNull { it.name == name }, "an entry of the iPhone's lines: $name")

    private fun slots(words: String): Set<Int> = SLOT.findAll(words).map { it.groupValues[1].toInt() }.toSet()

    private fun occurrences(text: String, part: String): Int {
        var n = 0
        var at = text.indexOf(part)
        while (at >= 0 && n <= text.length) {
            n++
            at = text.indexOf(part, at + part.length)
        }
        return n
    }

    /** Text as a person reads it once drawn: no slot left open and no placeholder's mark. */
    private fun assertWhole(text: String, what: String) {
        assertFalse(text.contains('{'), "$what: no open slot in $text")
        assertFalse(text.contains('⟦') || text.contains('⟧'), "$what: no placeholder in $text")
    }

    /** Attack: one byte of a line's words other than the fixture's; a name of the fixture that is no line here. */
    @Test
    fun everyLineOfTheFixtureHoldsItsWordsByteForByte() {
        val rows = given()
        assertEquals(rows.size, rows.map { it.name }.toSet().size, "each name once")
        for (g in rows) {
            val words = assertNotNull(entry(g.name).words, "${g.name}: words")
            assertEquals(g.words, words, g.name)
            assertTrue(g.words.encodeToByteArray().contentEquals(words.encodeToByteArray()), "${g.name}: the same bytes")
        }
    }

    /** Attack: a slot numbered past what a caller can fill (a gap in the numbers). */
    @Test
    fun theSlotsOfEveryLineAreNumberedFromZeroWithoutAGap() {
        for (g in given()) {
            val s = slots(g.words)
            assertEquals((0 until s.size).toSet(), s, "${g.name}: slots ${g.words}")
        }
    }

    /**
     * Attack: a line lost its words. The count is a floor and not a total: a later piece may bring a new line with
     * its words, and a total would then fail for a reason that is no fault. The floor is the count before the third
     * fixture's lines were given words, the first and second fixtures' lines among them, and then each line of the third,
     * the fourth and the fifth.
     */
    @Test
    fun noLineLostItsWords() {
        val rows = third() + fourth() + fifth()
        val worded = IphonePlaceholder.entries.count { it.words != null }
        assertTrue(worded >= WORDS_BEFORE + rows.size, "lines with words: $worded")
    }

    /** Attack: a row of the fixture lost or added. */
    @Test
    fun theFixtureHoldsItsRows() {
        assertEquals(FIXTURE_ROWS, given().size, "the fixture's rows")
    }

    /**
     * Attack: words for a line that keeps none, or a line that lost its words, beside the lines a fixture gives words;
     * a line that went still an entry, or named in a fixture. The lines with no words are exactly [KEEP_NO_WORDS].
     */
    @Test
    fun theLinesThatKeepNoWordsStillHaveNone() {
        val names = (given() + second() + third() + fourth() + fifth()).map { it.name }.toSet()
        val none = IphonePlaceholder.entries.filter { it.words == null }.map { it.name }.toSet()
        assertEquals(KEEP_NO_WORDS, none, "the lines with no words")
        for (name in KEEP_NO_WORDS) {
            assertNull(entry(name).words, name)
            assertFalse(name in names, "$name: not in a fixture")
        }
        for (gone in listOf("SIGN_IN_BUTTON", "HEALTH_VERDICT", "RESERVED_COPY", "TROUBLE", "GALLERY", "AWAITING_OWNER", "OUTCOME")) {
            assertTrue(IphonePlaceholder.entries.none { it.name == gone }, "$gone: not an entry")
            assertFalse(gone in names, "$gone: not in the fixture")
        }
    }

    /**
     * Attack: an answer of the check run given another answer's words: the fixture holds the four in the order of the
     * page's parts, and the rows draw the codes in that same order, each with the entry of its own name.
     */
    @Test
    fun theCheckRunsAnswersTakeThePagesPartsInTheCodesOrder() {
        val verdicts = given().filter { it.name.startsWith(VERDICT) }
        assertEquals(IphoneHealthRows.VERDICTS.size, verdicts.size, "one row for each code: ${verdicts.map { it.name }}")
        assertEquals(IphoneHealthRows.VERDICTS.map { VERDICT + it.uppercase() }, verdicts.map { it.name }, "the page's order is the codes' order")
        for (g in verdicts) {
            val words = assertNotNull(entry(g.name).words, g.name)
            assertTrue(g.words.encodeToByteArray().contentEquals(words.encodeToByteArray()), "${g.name}: the same bytes")
            assertWhole(words, g.name)
        }
        assertEquals(verdicts.size, verdicts.map { it.words }.toSet().size, "four different texts")
    }

    /** Attack: the percent said twice, or the slot left open, in the note of sign-up's work. */
    @Test
    fun theWorkOfSignUpSaysItsPercentOnce() {
        val words = given().single { it.name == IphonePlaceholder.PROVING_WORK.name }.words
        val crashes = Crashes()
        val api = fake(FakeScene.SIGN_UP_PROVING_WORK)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val shown = assertIs<EntryScreen.SignUpEmail>(api.snapshot.entry, "the bed: the first step of sign-up")
        assertTrue(shown.provingWork, "the bed: the work runs")
        val text = drawn(screens.rows).filterIsInstance<IphoneRow.Waiting>()
            .single { (it.text as? IphoneText.Ph)?.placeholder == IphonePlaceholder.PROVING_WORK }.text.shown()
        assertWhole(text, "the work")
        assertEquals(1, occurrences(text, "%"), "one percent sign: $text")
        assertEquals(1, occurrences(text, "${shown.workPercent}%"), "the percent once: $text")
        assertEquals(words.replace("{0}", shown.workPercent.toString()), text)
        crashes.none()
    }

    /** Attack: an answer not made drawn with its slot open, the person twice, or a value the words have no place for. */
    @Test
    fun aConnectionNotMadeSaysThePersonOnce() {
        val rows = given()
        for (retry in listOf(true, false)) {
            val p = if (retry) IphonePlaceholder.CONNECTION_NOT_MADE_RETRY else IphonePlaceholder.CONNECTION_NOT_MADE
            val words = rows.single { it.name == p.name }.words
            val person = "Ada"
            val prompt = AccountPrompt.ConnectionNotMade(person, if (retry) ConnectResult.UNREACHABLE else ConnectResult.EXPIRED, retry)
            val crashes = Crashes()
            val api = Prompts(fake(FakeScene.VAULTS), listOf(prompt))
            val m = model(api, crashes)
            val screens = IphoneScreens(m, crashes.scope, {})
            val s = api.snapshot
            val list = IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
            val line = drawn(list).filterIsInstance<IphoneRow.Line>().single { (it.text as? IphoneText.Ph)?.placeholder == p }
            val text = line.text.shown()
            assertWhole(text, p.name)
            assertEquals(1, occurrences(text, ItemText.label(person)), "${p.name}: the person once: $text")
            assertEquals(words.replace("{0}", ItemText.label(person)), text, p.name)
            assertEquals(listOf(ItemText.label(person)), (line.text as IphoneText.Ph).args, "${p.name}: the person and nothing more")
            crashes.none()
        }
    }

    /** Attack: a wait the server did not name drawn with its slot open. */
    @Test
    fun aWaitWithNoLengthIsSaidWhole() {
        val text = IphoneOutcomeWords.trouble(Trouble.RATE_LIMITED, 0).shown()
        assertWhole(text, "no length of wait")
        val words = given().single { it.name == IphonePlaceholder.TROUBLE_RATE_LIMITED_NO_WAIT.name }.words
        assertEquals(words.replace("{0}", IphoneOutcomeWords.waitLength(0).shown()), text)
    }

    /** Attack: one byte of a line's words other than the second fixture's; a name of it that is no line here; a row lost. */
    @Test
    fun everyLineOfTheSecondFixtureHoldsItsWordsByteForByte() {
        val rows = second()
        assertEquals(FIXTURE_2_ROWS, rows.size, "the second fixture's rows")
        assertEquals(rows.size, rows.map { it.name }.toSet().size, "each name once")
        assertTrue(rows.none { it.name in given().map { g -> g.name } }, "no name of the first fixture")
        for (g in rows) {
            val words = assertNotNull(entry(g.name).words, "${g.name}: words")
            assertTrue(g.words.encodeToByteArray().contentEquals(words.encodeToByteArray()), "${g.name}: the same bytes")
            val s = slots(g.words)
            assertEquals((0 until s.size).toSet(), s, "${g.name}: slots numbered from zero")
        }
    }

    /** Attack: a line under a new master password drawn as a placeholder, with its slot open, or with another value in it. */
    @Test
    fun theStrengthLinesSayTheStrengthInTheirWords() {
        val eAcute = Char(0xE9).toString()
        val cases = listOf(
            "zqxjv" to IphonePlaceholder.STRENGTH_TOO_WEAK,
            "Password1!Password1!" to IphonePlaceholder.STRENGTH_WEAKER_THAN_IT_LOOKS,
            "Tq7#mZ2!vR9xLp4%" to IphonePlaceholder.STRENGTH_LABEL,
            "Tq7#mZ2!vR9xLp4%$eAcute" to IphonePlaceholder.STRENGTH_LABEL,
        )
        var wide = 0
        for ((typed, first) in cases) {
            val label = Strength.label(Strength.estimateStrength(typed))
            val lines = IphoneStrengthLines.lines(typed)
            assertTrue(lines.size in 1..3, "the bed: lines for a text of ${typed.length} characters")
            val head = assertIs<IphoneText.Ph>(lines.first().text, "the first line")
            assertEquals(first, head.placeholder, "the bed: the branch for a text of ${typed.length} characters")
            assertEquals(listOf(label), head.args, "${first.name}: the label and nothing more")
            val text = head.shown()
            assertWhole(text, first.name)
            assertEquals(words2(first.name).replace("{0}", label), text, first.name)
            for (line in lines) assertWhole(line.text.shown(), "${first.name}: every line")
            val nonAscii = lines.mapNotNull { it.text as? IphoneText.Ph }.filter { it.placeholder == IphonePlaceholder.STRENGTH_NON_ASCII }
            assertEquals(if (typed.endsWith(eAcute)) 1 else 0, nonAscii.size, "the caution about characters outside ASCII")
            for (ph in nonAscii) {
                wide++
                assertTrue(ph.args.isEmpty(), "no value for a line with no slot")
                assertEquals(words2(IphonePlaceholder.STRENGTH_NON_ASCII.name), ph.shown())
            }
        }
        assertEquals(1, wide, "the bed: one text outside ASCII")
    }

    /** Attack: the press of fingerprint or face named on a page that does not draw it; its slots left open. */
    @Test
    fun theApproveLineWithoutTheFingerprintPressSaysTheMasterPasswordOnly() {
        val b = LinkBed()
        b.start("Ada's tablet", AppPlatform.ANDROID, offered = false)
        assertFalse(b.bioDrawn(), "the bed: no press of fingerprint or face")
        val line = b.approveLine()
        assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVE, line.placeholder)
        val text = line.shown()
        assertWhole(text, "the approve line")
        val name = ItemText.label("Ada's tablet")
        val platform = ItemText.label(AppPlatform.ANDROID.wireName)
        assertEquals(words2(IphonePlaceholder.DEVICE_LINK_APPROVE.name).replace("{1}", platform).replace("{0}", name), text)
        assertTrue(name in text && platform in text, "the name and the platform: $text")
        val press = assertNotNull(IphonePlaceholder.DEVICE_LINK_APPROVE_BIOMETRIC.words, "the press's words")
        assertFalse(press in text, "the press it does not draw is not named: $text")
        b.crashes.none()
    }

    /** Attack: the line of the master password only on a page that draws the press of fingerprint or face; a second source of the choice. */
    @Test
    fun theApproveLineWithTheFingerprintPressNamesIt() {
        val b = LinkBed()
        b.start("Ada's tablet", AppPlatform.IOS, offered = true)
        assertTrue(b.bioDrawn(), "the bed: the press of fingerprint or face")
        val name = ItemText.label("Ada's tablet")
        val platform = ItemText.label(AppPlatform.IOS.wireName)
        val line = b.approveLine()
        assertEquals(WITH_BIOMETRIC, line.placeholder.name)
        assertEquals(listOf(name, platform), line.args)
        val text = line.shown()
        assertWhole(text, "the approve line")
        assertEquals(words2(WITH_BIOMETRIC).replace("{1}", platform).replace("{0}", name), text)
        val press = assertNotNull(IphonePlaceholder.DEVICE_LINK_APPROVE_BIOMETRIC.words, "the press's words")
        assertTrue(press in text, "the press it draws is named: $text")
        // The same standing state turned off and on again: the line follows the press each time.
        for (round in 0 until 4) {
            val on = round % 2 == 1
            b.offer(on)
            assertEquals(on, b.bioDrawn(), "round $round: the press")
            assertEquals(if (on) WITH_BIOMETRIC else IphonePlaceholder.DEVICE_LINK_APPROVE.name, b.approveLine().placeholder.name, "round $round: the line")
        }
        b.crashes.none()
    }

    /** Attack: a device's name taken for a slot or for a template's dollar sign, or cut, when it holds them itself. */
    @Test
    fun aDeviceNameWithASlotOrADollarIsDrawnAsItIs() {
        val names = listOf("dev {0} ice", "phone {1}", "a\$1b \$0", "{0}{1}\$")
        for (offered in listOf(false, true)) {
            val b = LinkBed()
            b.start("first", AppPlatform.WEB, offered)
            val platform = ItemText.label(AppPlatform.WEB.wireName)
            for (name in names) {
                b.rename(name)
                assertEquals(name, ItemText.label(name), "the bed: the name stays as it is in a label")
                val line = b.approveLine()
                val words = words2(line.placeholder.name)
                val text = line.shown()
                assertEquals(words.replace("{1}", platform).replace("{0}", name), text, "$offered: $name")
                assertEquals(1, occurrences(text, name), "$offered: the name once: $text")
                assertFalse(text.contains('⟦') || text.contains('⟧'), "$offered: no placeholder in $text")
            }
            b.crashes.none()
        }
    }

    /** Attack: one byte of a line's words other than the third fixture's; a name of it that is no line here; a row lost. */
    @Test
    fun everyLineOfTheThirdFixtureHoldsItsWordsByteForByte() {
        val rows = third()
        assertEquals(STORAGE_LINES, rows.map { it.name }, "the third fixture's rows, in the section's order")
        val earlier = (given() + second()).map { it.name }.toSet()
        for (g in rows) {
            assertFalse(g.name in earlier, "${g.name}: in no earlier fixture")
            val words = assertNotNull(entry(g.name).words, "${g.name}: words")
            assertEquals(g.words, words, g.name)
            assertTrue(g.words.encodeToByteArray().contentEquals(words.encodeToByteArray()), "${g.name}: the same bytes")
            assertEquals(setOf(0, 1), slots(g.words), "${g.name}: what is used, then the limit")
        }
    }

    /** Attack: a line of the section drawn as a placeholder, with a slot open, or with its limit before its use. */
    @Test
    fun theSpaceLinesSayTheirUseBeforeTheirLimit() {
        val b = StorageBed()
        // Eight different numbers, so a swap of any two shows.
        val served = QuotaUse(QuotaMeter(1536L, 104_857_600L), QuotaMeter(37L, 1000L), QuotaMeter(2L, 5L), QuotaMeter(3L, 20L))
        b.serve(served)
        val pairs = b.pairs(served)
        assertEquals(4, pairs.map { it.second }.toSet().size, "the bed: four different pairs")
        for ((id, pair) in pairs) {
            val (used, limit) = pair
            assertTrue(used != limit, "the bed: $id")
            val line = b.line(id)
            assertEquals(listOf(used, limit), line.args, "$id: used first, then the limit")
            val words = words3(line.placeholder.name)
            val text = line.shown()
            assertWhole(text, id)
            assertEquals(words.replace("{0}", used).replace("{1}", limit), text, id)
            assertTrue(text != words.replace("{0}", limit).replace("{1}", used), "$id: the swap would show")
        }
        b.crashes.none()
    }

    /** Attack: a use above its limit or a limit of zero clamped, hidden or drawn as a placeholder. */
    @Test
    fun aUseAboveItsLimitAndALimitOfZeroStandAsServed() {
        val b = StorageBed()
        val served = QuotaUse(QuotaMeter(3_145_728L, 1_048_576L), QuotaMeter(5L, 0L), QuotaMeter(7L, 2L), QuotaMeter(9L, 0L))
        b.serve(served)
        val expected = mapOf(BYTES to ("3.0 MB" to "1.0 MB"), ITEMS to ("5" to "0"), SHARED to ("7" to "2"), LINKS to ("9" to "0"))
        assertEquals(expected, b.pairs(served).toMap(), "the bed: the values as served")
        for ((id, pair) in expected) {
            val line = b.line(id)
            val text = line.shown()
            assertWhole(text, id)
            assertEquals(words3(line.placeholder.name).replace("{0}", pair.first).replace("{1}", pair.second), text, id)
        }
        b.crashes.none()
    }

    /** Attack: the bytes written otherwise than as the item rows write a size, or a size drawn with its slot open. */
    @Test
    fun theBytesLineWritesSizesAsTheItemRowsDo() {
        val b = StorageBed()
        val sizes = listOf(0L to 1023L, 1536L to 1_048_575L, 1_048_576L + 52_429L to 104_857_600L, Long.MAX_VALUE to 1_000_000_000_000_000_000L)
        for ((used, limit) in sizes) {
            b.serve(QuotaUse(QuotaMeter(used, limit), QuotaMeter(1L, 2L), QuotaMeter(3L, 4L), QuotaMeter(5L, 6L)))
            val line = b.line(BYTES)
            assertEquals(IphonePlaceholder.STORAGE_BYTES, line.placeholder)
            val shownUsed = IphoneItemRows.sizeText(used)
            val shownLimit = IphoneItemRows.sizeText(limit)
            assertEquals(listOf(shownUsed, shownLimit), line.args, "$used of $limit")
            val text = line.shown()
            assertWhole(text, "$used of $limit")
            assertEquals(words3(line.placeholder.name).replace("{0}", shownUsed).replace("{1}", shownLimit), text)
        }
        b.crashes.none()
    }

    /** Attack: one byte of the line's words other than the fourth fixture's; a name or a row more or less; a slot in it. */
    @Test
    fun theLineBeforeThePrintPressHoldsItsWordsByteForByte() {
        val rows = fourth()
        assertEquals(listOf(PRINT_LINE), rows.map { it.name }, "the fourth fixture's one row")
        val earlier = (given() + second() + third()).map { it.name }.toSet()
        assertFalse(PRINT_LINE in earlier, "$PRINT_LINE: in no earlier fixture")
        val words = assertNotNull(entry(PRINT_LINE).words, "$PRINT_LINE: words")
        assertEquals(rows.single().words, words, PRINT_LINE)
        assertTrue(rows.single().words.encodeToByteArray().contentEquals(words.encodeToByteArray()), "$PRINT_LINE: the same bytes")
        assertTrue(slots(words).isEmpty(), "$PRINT_LINE: no slot to fill")
    }

    /** Attack: the kit's reveal drawn with the line as a placeholder, with other words, or after the Print press. */
    @Test
    fun theKitsRevealSaysItsWordsBeforeThePrintPress() {
        val crashes = Crashes()
        val api = fake(FakeScene.KIT_REVEAL)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        m.onSnapshot(api.snapshot)
        val ids = drawn(screens.rows).map { it.id }
        val at = ids.indexOf(PRINT_LINE_ROW)
        assertTrue(at >= 0, "the line is drawn on the reveal")
        assertEquals(PRINT_PRESS, ids[at + 1], "the line stands before the Print press")
        val line = assertIs<IphoneRow.Line>(drawn(screens.rows).single { it.id == PRINT_LINE_ROW }, PRINT_LINE_ROW)
        val text = line.text.shown()
        assertWhole(text, PRINT_LINE_ROW)
        assertEquals(fourth().single().words, text, PRINT_LINE_ROW)
        crashes.none()
    }

    /**
     * Attack: one byte of either line's words other than the fifth fixture's; a name or a row more or less; a slot in
     * them; the two places sharing one entry or one text.
     */
    @Test
    fun theTwoNotDrawnLinesHoldTheirWordsByteForByte() {
        val rows = fifth()
        assertEquals(listOf(NOT_IN_APP, YES_ELSEWHERE), rows.map { it.name }, "the fifth fixture's two rows")
        val earlier = (given() + second() + third() + fourth()).map { it.name }.toSet()
        for (g in rows) {
            assertFalse(g.name in earlier, "${g.name}: in no earlier fixture")
            val words = assertNotNull(entry(g.name).words, "${g.name}: words")
            assertEquals(g.words, words, g.name)
            assertTrue(g.words.encodeToByteArray().contentEquals(words.encodeToByteArray()), "${g.name}: the same bytes")
            assertTrue(slots(words).isEmpty(), "${g.name}: no slot to fill")
        }
        assertNotEquals(rows[0].words, rows[1].words, "each place its own words")
    }

    /**
     * Attack: one byte of a line's words other than the ninth fixture's; a name or a row more or less; a slot in them; a
     * fixture name of an earlier fixture.
     */
    @Test
    fun theKitsCaptureAndScreenshotLinesHoldTheirWordsByteForByte() {
        val rows = ninth()
        assertEquals(listOf(KIT_HIDDEN, KIT_SCREENSHOT, CAMERA_VIEW), rows.map { it.name }, "the ninth fixture's three rows")
        val earlier = (given() + second() + third() + fourth() + fifth()).map { it.name }.toSet()
        for (g in rows) {
            assertFalse(g.name in earlier, "${g.name}: in no earlier fixture")
            val words = assertNotNull(entry(g.name).words, "${g.name}: words")
            assertEquals(g.words, words, g.name)
            assertTrue(g.words.encodeToByteArray().contentEquals(words.encodeToByteArray()), "${g.name}: the same bytes")
            assertTrue(slots(words).isEmpty(), "${g.name}: no slot to fill")
        }
    }

    /**
     * Attack: the kit's reveal drawn while the screen is captured with the line as a placeholder or with other words;
     * the line after a screenshot of the kit drawn so, or not drawn.
     */
    @Test
    fun theKitsRevealSaysBothLinesInTheirWords() {
        val crashes = Crashes()
        val api = fake(FakeScene.KIT_REVEAL)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        m.onSnapshot(api.snapshot)
        assertTrue(drawn(screens.rows).any { it.id == PRINT_PRESS }, "the bed: the kit's reveal is drawn")
        m.screenshotTaken()
        val said = assertIs<IphoneRow.Line>(drawn(screens.rows).single { it.id == IphoneKitRows.ENTRY + "screenshot" }, "the line after a screenshot")
        assertWhole(said.text.shown(), "the line after a screenshot")
        assertEquals(words9(KIT_SCREENSHOT), said.text.shown(), "the line after a screenshot")
        assertEquals(IphoneKitRows.SCREENSHOT_ANNOUNCED, said.announceKey, "the line after a screenshot is a status line")
        m.screenCaptured(true)
        val hidden = assertIs<IphoneRow.Line>(drawn(screens.rows).single { it.id == IphoneKitRows.ENTRY + "hiddenWhileCaptured" }, "the line while captured")
        assertWhole(hidden.text.shown(), "the line while captured")
        assertEquals(words9(KIT_HIDDEN), hidden.text.shown(), "the line while captured")
        crashes.none()
    }

    /**
     * Attack: outside the vault's own pages, with a backup offered, a yes drawn; the line in its place given the words of a
     * screen not in the app, or other words; its id or its quiet look changed; cancel gone.
     */
    @Test
    fun outsideTheVaultABackupOfferedDrawsTheLineInPlaceOfTheYes() {
        val check = stoppedCheck(open = true)
        assertTrue(check.backupOffered, "the bed: a backup offered")
        val b = ForgetQuestionBed(FakeScene.SERVER_STOPPED, check)
        b.open(ENTRY_FORGET)
        assertEquals(questionIds(ENTRY_FORGET, listOf("line.1", "line.2", "notDrawn")), b.ids(ENTRY_FORGET), "no yes: the line in its place, then cancel")
        val line = assertIs<IphoneRow.Line>(b.all().single { it.id == ENTRY_FORGET + "notDrawn" }, "the line")
        assertEquals(IphoneLineLook.QUIET, line.look, "its quiet look")
        assertEquals(YES_ELSEWHERE, assertIs<IphoneText.Ph>(line.text).placeholder.name, "its own entry")
        val text = line.text.shown()
        assertWhole(text, YES_ELSEWHERE)
        assertEquals(words5(YES_ELSEWHERE), text, "its words")
        assertTrue(b.placeholders().none { it == NOT_IN_APP }, "not the line of a screen not in the app")
        assertIs<IphoneRow.Press>(b.all().single { it.id == ENTRY_FORGET + "cancel" }, "cancel")
        b.crashes.none()
    }

    /** Attack: on the open vault's server card, with a backup offered, the backup press or the yes gone, or that line drawn. */
    @Test
    fun inTheVaultTheBackupPressAndTheYesStandAndNotThatLine() {
        for (scene in listOf(FakeScene.CARD_STOPPED, FakeScene.CARD_DAMAGED)) {
            val b = ForgetQuestionBed(scene, stoppedCheck(open = true))
            b.open(CARD_FORGET)
            assertEquals(questionIds(CARD_FORGET, listOf("line.1", "backup", "line.2", "yes")), b.ids(CARD_FORGET), "$scene: the backup press and the yes")
            assertIs<IphoneRow.Press>(b.all().single { it.id == CARD_FORGET + "yes" }, "$scene: the yes")
            assertTrue(b.placeholders().none { it == YES_ELSEWHERE || it == NOT_IN_APP }, "$scene: no line in place of the yes")
            assertTrue(b.texts().none { it == words5(YES_ELSEWHERE) }, "$scene: not its words either")
            b.crashes.none()
        }
    }

    /** Attack: with no backup offered, the yes gone, or the line drawn in its place, outside the vault or on its card. */
    @Test
    fun withNoBackupOfferedTheYesStandsAndNotThatLine() {
        val check = stoppedCheck(open = false)
        assertFalse(check.backupOffered, "the bed: no backup offered")
        val places = listOf(FakeScene.SERVER_STOPPED to ENTRY_FORGET, FakeScene.CARD_STOPPED to CARD_FORGET, FakeScene.CARD_DAMAGED to CARD_FORGET)
        for ((scene, prefix) in places) {
            val b = ForgetQuestionBed(scene, check)
            b.open(prefix)
            assertEquals(questionIds(prefix, listOf("line.1", "line.2", "yes")), b.ids(prefix), "$scene: the yes, then cancel")
            assertIs<IphoneRow.Press>(b.all().single { it.id == prefix + "yes" }, "$scene: the yes")
            assertTrue(b.placeholders().none { it == YES_ELSEWHERE || it == NOT_IN_APP }, "$scene: no line in place of the yes")
            b.crashes.none()
        }
    }

    /** Attack: a screen no rows builder claims drawn without its line, under another id, or with the forget line's words. */
    @Test
    fun aScreenNoBuilderClaimsSaysItIsNotInTheAppYet() {
        val b = ForgetQuestionBed(FakeScene.SERVER_STOPPED, stoppedCheck(open = false))
        val snapshot = b.api.snapshot
        assertFalse(snapshot.entry is EntryScreen.FirstRun, "the bed: another screen is on show")
        val list = IphoneScreenRows.of(b.screens.form, b.m, Place(AppPhase.ENTRY, EntryScreen.FirstRun::class), snapshot, b.screens.actions) { snapshot }
        val own = drawn(list).filter { it.id.startsWith("notDrawn.") }
        assertEquals(listOf("notDrawn.FirstRun"), own.map { it.id }, "the line, its id naming the screen")
        val line = assertIs<IphoneRow.Line>(own.single(), "the line")
        assertEquals(IphoneLineLook.QUIET, line.look, "its quiet look")
        assertEquals(NOT_IN_APP, assertIs<IphoneText.Ph>(line.text).placeholder.name, "its own entry")
        val text = line.text.shown()
        assertWhole(text, NOT_IN_APP)
        assertEquals(words5(NOT_IN_APP), text, "its words")
        b.crashes.none()
    }

    /** The engine's fake whose forget question's check is [check], whatever server it is asked for. */
    private class CheckStandIn(val inner: FakeAppApi, val check: ForgetServerCheck) : AppApi by inner {
        override val instance: InstanceApi = object : InstanceApi by inner.instance {
            override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck? = check
        }
    }

    /** The iPhone's model and screens over [scene], the forget question asking [check]. */
    private class ForgetQuestionBed(scene: FakeScene, check: ForgetServerCheck) {
        val crashes = Crashes()
        val api = CheckStandIn(fake(scene), check)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            m.onSnapshot(api.snapshot)
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(prefix: String): List<String> = all().map { it.id }.filter { it.startsWith(prefix) }
        fun placeholders(): List<String> = all().mapNotNull { ((it as? IphoneRow.Line)?.text as? IphoneText.Ph)?.placeholder?.name }
        fun texts(): List<String> = all().mapNotNull { (it as? IphoneRow.Line)?.text?.shown() }

        /** The question opened by its press under [prefix]. */
        fun open(prefix: String) {
            assertIs<IphoneRow.Press>(all().single { it.id == prefix + "forget" }, prefix + "forget").tap.press(emptyMap())
            assertNotNull(screens.actions.forgetServerAsked, "the bed: the question is open")
        }
    }

    /** Settings with the account's space on its server, on the iPhone's fake. */
    private class StorageBed {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
            assertIs<IphoneRow.Press>(all().single { it.id == SETTINGS }, SETTINGS).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings")
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

        /** The pretend server serves [q] from now on, and a sync runs. */
        fun serve(q: QuotaUse) {
            val content = assertNotNull(api.fakeContent, "the bed: the vault is open")
            content.setQuota(q)
            crashes.scope.launch { content.syncQuietly() }
            seen()
        }

        fun line(id: String): IphoneText.Ph =
            assertIs<IphoneText.Ph>(assertIs<IphoneRow.Line>(all().single { it.id == id }, id).text, id)

        /** Each line's id with what is used and the limit, as the section writes them for [q]. */
        fun pairs(q: QuotaUse): List<Pair<String, Pair<String, String>>> = listOf(
            BYTES to (IphoneItemRows.sizeText(q.accountBytes.used) to IphoneItemRows.sizeText(q.accountBytes.limit)),
            ITEMS to (q.items.used.toString() to q.items.limit.toString()),
            SHARED to (q.ownedSharedVaults.used.toString() to q.ownedSharedVaults.limit.toString()),
            LINKS to (q.openLinks.used.toString() to q.openLinks.limit.toString()),
        )
    }

    /** The page of a device link on its step of approval, from the card's press, on the iPhone's fake. */
    private class LinkBed {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m = model(api, crashes, { 1_000L })
        val screens = IphoneScreens(m, crashes.scope, {})

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun tap(id: String) {
            assertIs<IphoneRow.Press>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        fun publish() {
            api.publish()
            seen()
        }

        fun start(name: String, platform: AppPlatform, offered: Boolean) {
            if (!m.settingsOnShow()) tap(SETTINGS)
            if (api.snapshot.account?.devices == null) tap(OPEN)
            tap(ADD)
            assertIs<DeviceLinkHost.Shown>(api.snapshot.account?.deviceLink, "the bed: a link stands")
            val link = assertNotNull(api.session?.hostLink, "the bed: the engine's link")
            link.step = FakeHostStep.APPROVABLE
            link.name = name
            link.platform = platform
            offer(offered)
        }

        fun offer(on: Boolean) {
            api.script.quickUnlock = on
            publish()
            assertEquals(on, assertIs<DeviceLinkHost.Approvable>(api.snapshot.account?.deviceLink, "the bed: approvable").biometricsOffered, "the bed: offered $on")
        }

        fun rename(name: String) {
            assertNotNull(api.session?.hostLink, "the bed: the engine's link").name = name
            publish()
        }

        fun bioDrawn(): Boolean = all().any { it is IphoneRow.Press && it.id.startsWith(BIOMETRIC) }
        fun approveLine(): IphoneText.Ph =
            assertIs<IphoneText.Ph>(assertIs<IphoneRow.Line>(all().single { it.id == APPROVE_LINE }, APPROVE_LINE).text, APPROVE_LINE)
    }

    private fun drawn(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The fake with the account's prompts replaced by [prompts]. */
    private class Prompts(val fake: FakeAppApi, val prompts: List<AccountPrompt>) : AppApi by fake {
        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withPrompts(a, prompts) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, s.busy)
            }

        fun withPrompts(a: AccountSnapshot, p: List<AccountPrompt>) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = p,
            vaults = a.vaults,
            contacts = a.contacts,
            comparing = a.comparing,
            links = a.links,
            opened = a.opened,
            members = a.members,
            shareWarning = a.shareWarning,
            moving = a.moving,
            devices = a.devices,
            deviceLink = a.deviceLink,
            recovery = a.recovery,
            kit = a.kit,
            deletion = a.deletion,
            quickUnlock = a.quickUnlock,
            policy = a.policy,
            twoStep = a.twoStep,
            kitAfterMove = a.kitAfterMove,
            contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer,
            sessionNotConfirmed = a.sessionNotConfirmed,
            endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed,
            liveUpdates = a.liveUpdates,
            unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside,
            signInNotice = a.signInNotice,
            kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes,
            waitingNotices = a.waitingNotices,
            restoredStop = a.restoredStop,
        )
    }

    private companion object {
        const val FIXTURE = "/iphone-proposed-words-1.tsv"
        const val FIXTURE_2 = "/iphone-proposed-words-2.tsv"
        const val MAX_ROWS = 200

        /** The fixture's rows, header left out. */
        const val FIXTURE_ROWS = 58

        /** The second fixture's rows, header left out. */
        const val FIXTURE_2_ROWS = 6

        /** The start of the names of the check run's four answers. */
        const val VERDICT = "HEALTH_VERDICT_"

        const val FIXTURE_3 = "/iphone-proposed-words-3.tsv"

        /** The lines of [IphonePlaceholder] that had words before the third fixture's were given. */
        const val WORDS_BEFORE = 531

        /** The lines of [IphonePlaceholder] that keep no words. */
        val KEEP_NO_WORDS = emptySet<String>()

        const val FIXTURE_4 = "/iphone-proposed-words-4.tsv"

        const val FIXTURE_5 = "/iphone-proposed-words-5.tsv"

        const val FIXTURE_9 = "/iphone-proposed-words-9.tsv"

        /** The line in the kit's place while the screen is captured, and the line on the kit's reveal after a screenshot. */
        const val KIT_HIDDEN = "KIT_HIDDEN_WHILE_CAPTURED"
        const val KIT_SCREENSHOT = "KIT_SCREENSHOT_TAKEN"

        /** The spoken name of the camera's live picture. */
        const val CAMERA_VIEW = "SCAN_CAMERA_VIEW"

        /** The line of a screen no rows builder claims, and the line in place of the forget question's yes. */
        const val NOT_IN_APP = "SCREEN_NOT_DRAWN"
        const val YES_ELSEWHERE = "FORGET_SERVER_YES_ELSEWHERE"

        /** The forget question's ids on the screen of a changed server and on the open vault's server card. */
        const val ENTRY_FORGET = "serverChanged.forget."
        const val CARD_FORGET = "vault.card.forget."
        const val STOPPED_AT = "https://stopped.example"

        /** A check over a stopped copy with changes not sent; [open] says whether the vault is open, so a backup is offered. */
        fun stoppedCheck(open: Boolean) = ForgetServerCheck(STOPPED_AT, true, 3, open)

        /** The question's rows under [prefix]: its title, the server's name and address, [middle], and cancel last. */
        fun questionIds(prefix: String, middle: List<String>): List<String> =
            (listOf("title", "name", "origin") + middle + "cancel").map { prefix + it }

        /** The line before the recovery kit's Print press, and the ids of its row and of the press, on the reveal step. */
        const val PRINT_LINE = "KIT_PRINT_HANDS_OVER_IPHONE"
        const val PRINT_LINE_ROW = IphoneKitRows.ENTRY + "printHandsOver"
        const val PRINT_PRESS = IphoneKitRows.ENTRY + "print"

        /** The four lines of the account's space on its server, in the section's order. */
        val STORAGE_LINES = listOf("STORAGE_BYTES", "STORAGE_ITEMS", "STORAGE_SHARED_VAULTS", "STORAGE_LINKS")

        const val BYTES = "vault.settings.storage.bytes"
        const val ITEMS = "vault.settings.storage.items"
        const val SHARED = "vault.settings.storage.sharedVaults"
        const val LINKS = "vault.settings.storage.links"

        /** The approve line of a device link on a page that also draws the press of fingerprint or face. */
        const val WITH_BIOMETRIC = "DEVICE_LINK_APPROVE_WITH_BIOMETRIC"

        const val SETTINGS = "vault.settings"
        const val OPEN = "vault.settings.devices.open"
        const val ADD = "vault.settings.devices.add"
        const val APPROVE_LINE = "vault.deviceLink.approve.line"
        const val BIOMETRIC = "vault.deviceLink.approveBiometric."
        val SLOT = Regex("""\{(\d+)\}""")
    }
}
