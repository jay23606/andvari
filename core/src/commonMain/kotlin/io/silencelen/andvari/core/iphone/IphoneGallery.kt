package io.silencelen.andvari.core.iphone

/**
 * The gallery of rows: lists that hold every kind of row in every look, style, tone and kind, and every behaviour a
 * row has (an echo that changes a title, a press that sends two of three inputs, a reset after an answer and none after
 * a fault, a return-key chain, an input that starts with a text, a tick and a pick that change a line, an ask with a body in place and over the screen, a
 * notice with its two presses, waiting in its three forms, a busy press, presses in the top bar, the bar's presses drawn as their words, a sheet's
 * way out drawn as its words in each of its two roles, a press that returns a file, a press that gives
 * a clip and says each one on its page's line, a field with an eye and a clip press at its right). The Swift view
 * is walked over it. None of its words is a sentence for a person, and none is a line of the app's: each is plain text
 * whose parts, joined by [PARTS], say what the row shows. Only a build made for developers shows the gallery.
 */
internal class IphoneGallery(private val form: IphoneForm) {
    /** The run of the slow press, answered by its own answer press. */
    private var slow: IphoneRun? = null

    /** How many clips the clip press has made. */
    private var clips = 0

    /** What the last file of the press that hands a file with an end was told; null while none was told. */
    private var fileEnd: IphoneFileEnd? = null

    fun page(page: Int): IphoneRowList {
        val p = page.coerceIn(0, PAGES - 1)
        return when (p) {
            0 -> form.list("gallery:words", true, false, false) { words() }
            1 -> form.list("gallery:notices", false, false, true) { notices() }
            2 -> form.list("gallery:presses", false, false, false) { presses() }
            3 -> form.list("gallery:inputs", false, false, false) { inputs() }
            4 -> form.list("gallery:asks", false, true, false) { asks() }
            5 -> form.list("gallery:lists", false, false, false) { lists() }
            6 -> form.list("gallery:barItem", false, false, false) { barItem() }
            7 -> form.list("gallery:barEditor", false, false, false) { barEditor() }
            8 -> form.list("gallery:backCancel", false, false, false) { backCancel() }
            else -> form.list("gallery:backDone", false, false, false) { backDone() }
        }
    }

    private fun g(vararg parts: String): IphoneText = IphoneText.Plain(parts.joinToString(PARTS))

    /** What a press of the page said, as the line under the page's title. */
    private fun said(page: String): List<IphoneRow> = form.said?.let { listOf(IphoneRow.Line("$page.said", it, IphoneLineLook.QUIET)) } ?: emptyList()

    private fun saying(vararg parts: String): (Map<String, String>, IphoneRun) -> Unit = { _, run ->
        form.say(g(*parts))
        run.done()
    }

    // ---- 0: the words ----

    private fun words(): List<IphoneRow> = buildList {
        add(IphoneRow.Mark("words.mark"))
        add(IphoneRow.Mark("words.mark.compact", size = IphoneMarkSize.COMPACT))
        add(IphoneRow.Mark("words.empty.mark", IphoneMarkVariant.EMPTY))
        add(IphoneRow.Line("words.empty", g("an empty list's line", "under its diamond"), IphoneLineLook.QUIET))
        add(IphoneRow.Title("words.title", g("a title"), false, false))
        add(IphoneRow.Title("words.title.small", g("a small title"), true, false))
        add(IphoneRow.Title("words.title.shrink", g("a title that shrinks at large type"), false, true))
        addAll(said("words"))
        for (look in IphoneLineLook.entries) add(IphoneRow.Line("words.line." + look.name.lowercase(), g("a line", look.name.lowercase()), look))
        add(IphoneRow.Moment("words.moment", g("a moment"), MOMENT_MS))
        add(IphoneRow.Gap("words.gap"))
        add(IphoneRow.Code("words.code.numbered", g("a numbered code"), listOf("ABCD", "EFGH", "JKMN", "PQRS", "TUVW"), true, false))
        add(IphoneRow.Code("words.code.large", g("a large code"), listOf("123", "456"), false, true))
        add(form.back("words.back", g("back"), true) { form.say(g("back was pressed")) })
    }

    // ---- 1: notices and waiting ----

    private fun notices(): List<IphoneRow> = buildList {
        add(IphoneRow.Title("notices.title", g("notices and waiting"), false, false))
        addAll(said("notices"))
        for (tone in IphoneTone.entries) {
            val id = "notices." + tone.name.lowercase()
            if (form.flag("$id.closed")) continue
            val dismiss = form.press("$id.dismiss", g("close"), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
                form.setFlag("$id.closed", true)
                run.done()
            }
            val action = form.press("$id.action", g("the notice's own control"), null, IphonePressStyle.QUIET, true, false, emptyList(), saying("the notice's control was pressed", tone.name.lowercase()))
            add(IphoneRow.Notice(id, g("a notice", tone.name.lowercase()), tone, tone != IphoneTone.PLAIN, dismiss, action))
        }
        add(IphoneRow.Notice("notices.bare", g("a notice with no control"), IphoneTone.PLAIN, false, null, null))
        add(form.press("notices.again", g("show the closed notices again"), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
            for (tone in IphoneTone.entries) form.setFlag("notices." + tone.name.lowercase() + ".closed", false)
            run.done()
        })
        add(IphoneRow.Gap("notices.gap"))
        add(IphoneRow.Waiting("notices.waiting.spinner", g("waiting with a spinner"), true, false, 0))
        add(IphoneRow.Waiting("notices.waiting.percent", g("waiting with a bar"), false, true, 40))
        add(IphoneRow.Waiting("notices.waiting.line", g("waiting as a line only"), false, false, 0))
    }

    // ---- 2: presses and picks ----

    private fun presses(): List<IphoneRow> = buildList {
        add(IphoneRow.Title("presses.title", g("presses"), false, false))
        addAll(said("presses"))
        for (style in IphonePressStyle.entries) {
            val name = style.name.lowercase()
            add(form.press("presses.$name", g("a press", name), null, style, true, false, emptyList(), saying("pressed", name)))
        }
        add(form.press("presses.under", g("a press with a line under it"), g("the line under it"), IphonePressStyle.CHOICE, true, false, emptyList(), saying("pressed", "with a line under it")))
        add(form.press("presses.disabled", g("a press that is not enabled"), null, IphonePressStyle.MAIN, false, false, emptyList(), saying("a press that is not enabled ran")))
        add(form.press("presses.busy", g("a busy press"), null, IphonePressStyle.MAIN, true, true, emptyList(), saying("a busy press ran")))
        // Presses that stand in the top bar, one at each edge, and one at the trailing edge that is not enabled: drawn in
        // the bar, they take no room in the page, so no row below them moves.
        add(form.barPress("presses.bar.leading", g("a bar press", "leading"), IphonePressStyle.QUIET, true, IphonePressPlace.BAR_LEADING, "star", saying("pressed", "bar leading")))
        add(form.barPress("presses.bar.trailing", g("a bar press", "trailing"), IphonePressStyle.QUIET, true, IphonePressPlace.BAR_TRAILING, "bell", saying("pressed", "bar trailing")))
        add(form.barPress("presses.bar.disabled", g("a bar press that is not enabled"), IphonePressStyle.QUIET, false, IphonePressPlace.BAR_TRAILING, "moon", saying("a bar press that is not enabled ran")))
        // In flight until the next press answers it: busy meanwhile, and a second press of it does nothing.
        add(form.press("presses.slow", g("a press that waits for its answer"), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run -> slow = run })
        add(form.press("presses.slow.answer", g("answer the waiting press"), null, IphonePressStyle.QUIET, form.running("presses.slow"), false, emptyList()) { _, run ->
            slow?.done()
            slow = null
            run.done()
        })
        add(form.filePress("presses.file", g("a press that returns a file"), IphonePressStyle.SECOND, true, emptyList()) { _ -> IphoneFile(FILE_BYTES.encodeToByteArray(), FILE_NAME) })
        // Each clip is said with the count of clips made, so that a second copy changes the line again.
        add(form.clipPress("presses.clip", g("a press that gives a clip"), null, IphonePressStyle.SECOND, true, { CLIP_MS }) {
            clips++
            form.say(g("a clip was made", clips.toString()))
            CLIP_TEXT
        })
        add(IphoneRow.Gap("presses.gap"))
        for (n in PICKS) add(form.pick("presses.pick.$n", "presses.pick", g("a choice", n), g("its second line", n), true))
        add(form.pick("presses.pick.disabled", "presses.pick", g("a choice that is not enabled"), null, false))
        add(IphoneRow.Line("presses.pick.line", g("chosen", form.chosen("presses.pick") ?: "nothing"), IphoneLineLook.PLAIN))
        // Second to last on the page, below every row the screen tests look for, so that none of them is pushed lower.
        // An ordinary press whose run ends at once by handing the form the file the file press makes.
        add(form.press("presses.fileAfterRun", g("a press that returns a file after its run"), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
            run.doneWithFile(IphoneFile(FILE_BYTES.encodeToByteArray(), FILE_NAME))
        })
        // Below the press above, so that nothing above it moves: it asks the phone for a file and says only the kind of
        // answer that came and, for a file read, its length.
        add(form.fileAskPress("presses.fileAsked", g("a press that asks for a file"), null, IphonePressStyle.SECOND, true, { ASK_ROOM }) { asked, run ->
            form.say(
                when (asked) {
                    is IphoneAsked.Read -> g("a file was read", asked.bytes.size.toString())
                    is IphoneAsked.TooLarge -> g("the file was too large")
                    IphoneAsked.NotRead -> g("the file was not read")
                },
            )
            run.done()
        })
        // Last on the page: a run that hands a file with an end, and under it, once the end came, a line that says
        // which: yes for saved, no for not saved. The line shows at the page's next drawing.
        add(form.press("presses.fileEnd", g("a press that returns a file after its run"), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
            run.doneWithFile(IphoneFile(FILE_BYTES.encodeToByteArray(), FILE_NAME) { fileEnd = it })
        })
        fileEnd?.let { add(IphoneRow.Line("presses.fileEnd.line", if (it is IphoneFileEnd.Saved) g("yes") else g("no"), IphoneLineLook.PLAIN)) }
    }

    // ---- 3: inputs, ticks and the camera ----

    private fun inputs(): List<IphoneRow> = buildList {
        add(IphoneRow.Title("inputs.echo.title", g("a title that follows the echoed input", form.echoed("inputs.echo")), false, false))
        addAll(said("inputs"))
        add(form.input("inputs.echo", g("an echoed input"), IphoneInputKind.PLAIN, false, false, false, true, null))
        for (kind in IphoneInputKind.entries) {
            val name = kind.name.lowercase()
            val newOne = kind == IphoneInputKind.NEW_PASSWORD || kind == IphoneInputKind.NEW_MASTER_PASSWORD
            val eye = newOne || kind == IphoneInputKind.PASSWORD || kind == IphoneInputKind.MASTER_PASSWORD
            add(form.input("inputs.kind.$name", g("an input", name), kind, kind == IphoneInputKind.ADDRESS, eye, newOne, false, null))
        }
        add(IphoneRow.Gap("inputs.gap.three"))
        for (n in THREE) add(form.input("inputs.three.$n", g("one of three inputs", n), IphoneInputKind.PLAIN, false, false, false, false, null))
        add(form.press("inputs.three.send", g("send the first and the third"), null, IphonePressStyle.MAIN, true, false, listOf("inputs.three.a", "inputs.three.c")) { typed, run ->
            form.say(g("the press got", typed.keys.sorted().joinToString(" ")))
            run.done()
        })
        add(IphoneRow.Gap("inputs.gap.reset"))
        add(form.input("inputs.reset", g("an input forgotten after the answer"), IphoneInputKind.PLAIN, false, false, false, false, null))
        add(form.press("inputs.reset.answer", g("answer"), null, IphonePressStyle.MAIN, true, false, listOf("inputs.reset")) { _, run ->
            form.say(g("answered: the input is forgotten"))
            run.answered(listOf("inputs.reset"))
        })
        add(form.press("inputs.reset.fault", g("a press whose action faults"), null, IphonePressStyle.DANGER, true, false, listOf("inputs.reset")) { _, _ ->
            throw IllegalStateException("the gallery's fault")
        })
        add(IphoneRow.Gap("inputs.gap.chain"))
        add(form.input("inputs.chain.first", g("the return key moves on"), IphoneInputKind.USERNAME, false, false, false, false, "inputs.chain.second"))
        add(form.input("inputs.chain.second", g("the return key presses"), IphoneInputKind.PASSWORD, false, true, false, false, "inputs.chain.go"))
        add(form.press("inputs.chain.go", g("the press the return key stands for"), null, IphonePressStyle.MAIN, true, false, listOf("inputs.chain.first", "inputs.chain.second"), saying("the chain was sent")))
        add(IphoneRow.Gap("inputs.gap.start"))
        add(form.input("inputs.start", g("an input that starts with a text"), IphoneInputKind.PLAIN, false, false, false, false, null) { START_TEXT })
        add(IphoneRow.Gap("inputs.gap.empty"))
        add(form.input("inputs.empty.a", g("an input that may be left empty"), IphoneInputKind.PLAIN, false, false, false, false, null))
        add(form.press("inputs.empty.send", g("send the started input and the one that may be empty"), null, IphonePressStyle.MAIN, true, false, listOf("inputs.start"), listOf("inputs.empty.a")) { typed, run ->
            form.say(g("the press got", typed.keys.sorted().joinToString(" ")))
            run.done()
        })
        add(IphoneRow.Gap("inputs.gap.lines"))
        add(form.input("inputs.lines", g("an input of many lines"), IphoneInputKind.PLAIN, false, false, false, false, null, true) { LINES_TEXT })
        add(IphoneRow.Gap("inputs.gap.tick"))
        add(form.tickRow("inputs.tick", g("a tick"), true))
        add(IphoneRow.Line("inputs.tick.line", g("the tick is", if (form.ticked("inputs.tick")) "on" else "off"), IphoneLineLook.PLAIN))
        add(form.tickRow("inputs.tick.disabled", g("a tick that is not enabled"), false))
        add(form.scan("inputs.scan", g("read a code"), true) { text -> form.say(g("a code was read", text.length.toString())) })
        add(form.scan("inputs.scan.disabled", g("a camera that is not enabled"), false) { _ -> })
        add(IphoneRow.Picture("inputs.picture", g("a picture to scan"), { "andvari gallery picture".encodeToByteArray() }))
        add(IphoneRow.Picture("inputs.picture.none", null, { null }))
    }

    // ---- 4: asks ----

    private fun asks(): List<IphoneRow> = buildList {
        add(IphoneRow.Title("asks.title", g("questions"), false, false))
        addAll(said("asks"))
        val body = listOf(
            IphoneRow.Line("asks.inPlace.line", g("a line of the question's body"), IphoneLineLook.PLAIN),
            IphoneRow.Notice("asks.inPlace.notice", g("a notice of the question's body"), IphoneTone.CAUTION, false, null, null),
            form.press("asks.inPlace.more", g("a press of the question's body"), null, IphonePressStyle.QUIET, true, false, emptyList(), saying("the body's press was pressed")),
        )
        val yes = form.press("asks.inPlace.yes", g("yes"), null, IphonePressStyle.DANGER, true, false, emptyList(), saying("yes was answered in place"))
        val no = form.press("asks.inPlace.no", g("no"), null, IphonePressStyle.SECOND, true, false, emptyList(), saying("no was answered in place"))
        add(IphoneRow.Ask("asks.inPlace", g("a question in place"), body, yes, no, false))
        add(form.press("asks.over.open", g("ask over the screen"), null, IphonePressStyle.MAIN, !form.flag("asks.over"), false, emptyList()) { _, run ->
            form.setFlag("asks.over", true)
            run.done()
        })
        if (form.flag("asks.over")) {
            val overBody = listOf(IphoneRow.Line("asks.over.line", g("a line of the question over the screen"), IphoneLineLook.QUIET))
            val overYes = form.press("asks.over.yes", g("yes"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, run ->
                form.setFlag("asks.over", false)
                form.say(g("yes was answered over the screen"))
                run.done()
            }
            val overNo = form.press("asks.over.no", g("no"), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
                form.setFlag("asks.over", false)
                run.done()
            }
            add(IphoneRow.Ask("asks.over", g("a question over the screen"), overBody, overYes, overNo, true))
        }
    }

    // ---- 5: a long list ----

    private fun lists(): List<IphoneRow> = buildList {
        add(IphoneRow.Title("lists.title", g("a long list"), false, false))
        addAll(said("lists"))
        val entries = (1..ENTRIES).map { n ->
            val id = "e" + n.toString().padStart(2, '0')
            // Every kind of tile in turn; a mark on every fifth entry; a save waiting on every third.
            form.entry(
                "lists.many", id, g("entry", n.toString()), if (n % 2 == 1) g("its second line", n.toString()) else null, n != 2,
                kind = IphoneEntryKind.entries[n % IphoneEntryKind.entries.size], mark = if (n % 5 == 0) g("a mark", n.toString()) else null,
                waiting = n % 3 == 0,
            ) { run ->
                form.say(g("tapped", id))
                run.done()
            }
        }
        add(form.many("lists.many", entries))
        // Below the long list, so that nothing above moves: three fields, each one row with its presses at its right.
        // The eye of each field that hides its value flips its own flag of the form; the second starts hidden, the third shown.
        add(form.field("lists.field.plain", g("a field"), g("its value"), false, fieldClip("lists.field.plain.clip")))
        add(hiddenField("lists.field.masked", g("a field that hides its value"), false, startsShown = false, done = false))
        add(hiddenField("lists.field.shown", g("a field that hides its value", "mono", "copied"), true, startsShown = true, done = true))
        // Below the fields: a page's head of each kind, its tile and its one line.
        for (k in IphoneEntryKind.entries) add(IphoneRow.Header("lists.header." + k.name.lowercase(), k, "G", g("a page's head", k.name.lowercase())))
    }

    // ---- 6 and 7: the bar's presses drawn as their words ----
    // Pages of their own, after every other page, so that no row of the pages before moves. A press drawn as its words
    // stands alone on its edge of the bar, so they cannot join the bar presses of the page of presses; and Edit and
    // Save both stand at the trailing edge, so they take a page each: an item's page with Edit, an editor with Cancel
    // and Save, as the app draws them.

    private fun barItem(): List<IphoneRow> = buildList {
        add(IphoneRow.Title("barItem.title", g("the bar's words", "an item's page"), false, false))
        addAll(said("barItem"))
        add(barWord("barItem.bar.edit", IphoneBarWord.EDIT, g("a bar press as its words", "primary"), saying("pressed", "bar edit")))
    }

    private fun barEditor(): List<IphoneRow> = buildList {
        add(IphoneRow.Title("barEditor.title", g("the bar's words", "an editor"), false, false))
        addAll(said("barEditor"))
        // Short words, as short as the app's own: two long ones do not both fit the bar of a narrow phone, and the
        // system then moves the second into its overflow menu, out of the bar.
        add(barWord("barEditor.bar.cancel", IphoneBarWord.CANCEL, g("bar", "cancel"), saying("pressed", "bar cancel")))
        add(barWord("barEditor.bar.save", IphoneBarWord.SAVE, g("bar", "confirm"), saying("pressed", "bar save")))
    }

    // ---- 8 and 9: a sheet's way out drawn as its words ----
    // Pages of their own, after every other page, so that no row of the pages before moves. A page has one way out, and
    // Cancel and Done would be two, so each takes a page: Cancel at the bar's leading edge and Done at its trailing edge,
    // as a sheet of the app draws them, with no system way back beside them.

    private fun backCancel(): List<IphoneRow> = buildList {
        add(IphoneRow.Title("backCancel.title", g("the bar's words", "back", "cancel"), false, false))
        addAll(said("backCancel"))
        add(wayOut("backCancel.back", IphoneBarWord.CANCEL, g("back", "cancel"), g("pressed", "back", "cancel")))
    }

    private fun backDone(): List<IphoneRow> = buildList {
        add(IphoneRow.Title("backDone.title", g("the bar's words", "back", "confirm"), false, false))
        addAll(said("backDone"))
        add(wayOut("backDone.back", IphoneBarWord.DONE, g("back", "confirm"), g("pressed", "back", "confirm")))
    }

    /**
     * A sheet's way out drawn as its words, as [IphoneForm.backWords] makes it (its role and its tap), but with the
     * gallery's plain [label] in place of the app's own word; a press on it says [says] on the page's line.
     */
    private fun wayOut(id: String, word: IphoneBarWord, label: IphoneText, says: IphoneText): IphoneRow.Back {
        val way = form.backWords(id, word, true) { form.say(says) }
        return IphoneRow.Back(way.id, label, way.enabled, way.tap, way.barRole)
    }

    /**
     * One of the bar's presses drawn as its words, as [IphoneForm.barWords] makes it (its edge, role, style and tap), but
     * with the gallery's plain [label] in place of the app's own word: no text of the gallery is a line of the app's.
     */
    private fun barWord(id: String, word: IphoneBarWord, label: IphoneText, action: (Map<String, String>, IphoneRun) -> Unit): IphoneRow.Press {
        val p = form.barWords(id, word, true, false, emptyList(), emptyList(), action)
        return IphoneRow.Press(
            p.id, label, p.under, p.style, p.enabled, p.busy, p.sends, p.mayBeEmpty,
            returnsFile = p.returnsFile, givesClip = p.givesClip, printsPage = p.printsPage, asksFile = p.asksFile, opensAddress = p.opensAddress,
            tap = p.tap, place = p.place, symbol = p.symbol, barRole = p.barRole, menu = p.menu,
        )
    }

    /** A clip press of a field: it gives the gallery's clip and says it on the page's line, as the clip press does. */
    private fun fieldClip(id: String): IphoneRow.Press =
        form.clipPress(id, g("copy"), null, IphonePressStyle.QUIET, true, { CLIP_MS }) {
            clips++
            form.say(g("a clip was made", clips.toString()))
            CLIP_TEXT
        }

    /** A field that hides its value: it starts shown where [startsShown], hidden where not, and its eye flips that. */
    private fun hiddenField(id: String, label: IphoneText, mono: Boolean, startsShown: Boolean, done: Boolean): IphoneRow.Field {
        val flipped = "$id.flipped"
        val shown = form.flag(flipped) != startsShown
        val eye = form.press("$id.eye", g("show or hide"), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
            form.setFlag(flipped, !form.flag(flipped))
            run.done()
        }
        return form.secretField(id, label, if (shown) g("its value", "shown") else null, mono, eye, fieldClip("$id.clip"), done)
    }

    companion object {
        const val PAGES = 10

        /** What stands between the parts of a gallery text. */
        internal const val PARTS = ", "
        private const val ENTRIES = 40
        private const val MOMENT_MS = 1_764_000_000_000L
        private const val FILE_NAME = "gallery.txt"
        private const val FILE_BYTES = "a file of the gallery"
        internal const val CLIP_TEXT = "a clip of the gallery"
        internal const val CLIP_MS = 20_000L

        /** The most bytes the gallery's press that asks a file lets the phone read. */
        internal const val ASK_ROOM = 1_024L

        /** The text the gallery's started input starts with. */
        internal const val START_TEXT = "gallery start"

        /** The text the gallery's input of many lines starts with: two lines. */
        internal const val LINES_TEXT = "first line\nsecond line"
        private val PICKS = listOf("one", "two", "three")
        private val THREE = listOf("a", "b", "c")
    }
}
