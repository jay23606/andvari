package io.silencelen.andvari.core.iphone

// An iPhone screen as a list of rows from top to bottom. The shared code decides what each screen shows and when a
// control is enabled, and tests it here; one Swift view draws any list. Swift keeps only what must be Swift: how a kind
// of row looks, the text a person is typing, the camera and the phone's services. Every class here is plain for Swift:
// no generic of its own, no default argument, nothing suspending, and no nullable number (a Boolean says whether a
// number counts). Swift reads the rows and never builds one: every constructor is the shared code's.

/** How the words of a [IphoneRow.Line] look. */
enum class IphoneLineLook {
    PLAIN,

    /** Small and grey. */
    QUIET,

    /** An address or an id, in a fixed-width face; the shared code has already put its break marks into it. */
    MONO,
    ERROR,

    /**
     * A caution the person must read before going on, such as the recovery kit's line that says to keep it private: in
     * plain ink and the semibold weight, at the size of a plain line. Never red, for it says nothing went wrong.
     */
    CAUTION,
}

/** What an [IphoneTile]'s count says of the vault: good, bad, neither, or not known yet. */
enum class IphoneTileTone {
    GOOD,
    BAD,
    NEUTRAL,
    UNKNOWN,
}

/** A count drawn as a tile: its [value] as text, its [words], its [tone] and what qualifies it ([hint]), where something does. */
class IphoneTile internal constructor(val value: String, val words: IphoneText, val tone: IphoneTileTone, val hint: String?)

/** The tone of a [IphoneRow.Notice]'s frame. */
enum class IphoneTone {
    PLAIN,
    CAUTION,
    ERROR,
}

/** How a [IphoneRow.Press] is drawn. */
enum class IphonePressStyle {
    MAIN,
    SECOND,

    /** A text link. */
    QUIET,
    DANGER,

    /** One of several equal, tall buttons. */
    CHOICE,
}

/** Where a [IphoneRow.Press] stands on its page. */
enum class IphonePressPlace {
    /** In the page's rows, where the list puts it. */
    LIST,

    /** In the page's top bar, at its leading edge. */
    BAR_LEADING,

    /** In the page's top bar, at its trailing edge. */
    BAR_TRAILING,
}

/**
 * What a press drawn as its words in the top bar is ([IphoneRow.Press.barRole]): there are four such presses, each with
 * its fixed place and role. [CANCEL] (Cancel) stands at the leading edge, as the system's cancellation action. [CONFIRM]
 * (Save, Done) stands at the trailing edge, as the system's confirmation action, which it draws bold. [PRIMARY] (Edit)
 * stands at the trailing edge, as the system's primary action, in the regular weight.
 */
enum class IphoneBarRole {
    CANCEL,
    CONFIRM,
    PRIMARY,
}

/**
 * What an [IphoneRow.Input] takes: it sets the keyboard, the autofill hint and what the keyboard may learn. A secret
 * kind is never echoed to the shared code ([IphoneRow.Input.echo]).
 */
enum class IphoneInputKind(internal val secret: Boolean) {
    PLAIN(false),
    NAME(false),
    EMAIL(false),

    /** The email of a sign-in. */
    USERNAME(false),
    ADDRESS(false),
    NUMBER(false),
    ONE_TIME_CODE(true),
    PASSWORD(true),
    NEW_PASSWORD(true),

    /** The master password, typed hidden: the system never offers to keep it nor fills or suggests one here. */
    MASTER_PASSWORD(true),

    /** A new master password or its repeat, typed hidden: the system never offers to keep it nor suggests one here. */
    NEW_MASTER_PASSWORD(true),

    /** A secret that is shown as typed: no correction, no suggestions, not learned. */
    NO_LEARN(true),

    /** What is typed to find something: the default keyboard, no autofill hint, no correction, no capitals. */
    SEARCH(false),
}

/**
 * One screen as Swift draws it. [screenKey] is the model's phase and the screen's class: it changes exactly when
 * another kind of screen comes on show, and Swift then forgets every typed text and tells a screen reader that the
 * screen changed. [centred]: the rows stand in the middle of the screen's height where they are shorter than it.
 * [backRefused]: the system's own way back does nothing. [keepAwake]: the screen does not dim while the list is on show.
 * [fileMark]: goes up each time a run of a press hands its form a file to save (0 while none ever did); when it changes,
 * Swift calls [takeFile] once and offers the file it gets to be saved. Every list read after the file began to wait
 * carries the same number, and any of them may take it.
 *
 * [pageMark] tells which page the list draws, for where Swift shows a page from its top: it differs between any two
 * pages a person would call different (the vault's list, its Settings, an item's page, an editor, the Trash, the
 * sharing pages, the first screens, each screen before sign-in), also where two of them share one [screenKey], and it is
 * the same for every drawing of one page: while a person types, while the clock ticks, when a notice or a question comes
 * or goes, when a card of the page opens or closes, when the list is searched or filtered, when an item is added or
 * removed. It is made of the screen key and, where a page names itself in its build ([IphoneForm.page]), that fixed
 * name; it carries nothing of a person's data, so the pages of two items share one mark.
 *
 * [sheet]: the key of the sheet this list is drawn in, null where it is drawn in none: "settings" for Settings and every
 * page opened inside it, "item.edit" for an item's editor, "item.new" for a new item's editor. One key stands for one
 * sheet for as long as it is open: a page opened inside the sheet keeps the key with a [pageMark] of its own, another
 * key is another sheet, and null ends it. A key is never a press's id and holds nothing of a person's data.
 *
 * [sheetBase]: while [sheet] is not null, the page under the sheet, built in the same build as this list with every
 * shown value hidden (no shown secret, no one-time code, no captured login's password, in any value of any row) and
 * without the rows above every screen (the ask before a secret is shown or copied among them); null exactly while
 * [sheet] is null. Swift draws it under the sheet, still, as this list carries it, never a list it kept from before the
 * sheet, and lets it go with the sheet. No tap of it ever acts: the form never offers its rows, so a press, an input, a
 * tick or a scan of it does nothing. Its own [sheet] is null, its [fileMark] 0, its [refresh] null and its [syncing]
 * false, and it gives no file.
 *
 * [refresh]: the list's pull to sync, null where the list offers none. Where it stands, Swift lets the person pull the
 * list down, calls [IphoneRefresh.pull] at the pull and holds its refresh control until the callback it handed is called.
 *
 * [syncing]: a sync runs now (a sync now, from its press or a pull, or the engine's own), false otherwise and on every
 * list but the vault's own. While it holds, Swift draws the sync mark, a small spinner, as the first of the bar's
 * trailing items: the place of the list's Sync now press, which the list does not draw while a sync runs, so the bar
 * does not shift. A screen reader hears the mark as [syncingSaid].
 */
class IphoneRowList internal constructor(
    val screenKey: String,
    val rows: List<IphoneRow>,
    val centred: Boolean,
    val backRefused: Boolean,
    val keepAwake: Boolean,
    val fileMark: Int,
    val pageMark: String,
    val sheet: String? = null,
    val sheetBase: IphoneRowList? = null,
    val refresh: IphoneRefresh? = null,
    val syncing: Boolean = false,
    private val take: () -> IphoneFile?,
    /**
     * Goes up each time a copy of a stored secret, answered through the ask, hands its form a clip to put on the
     * clipboard (0 while none ever did): the marker only, never the text. When it changes, Swift calls [takeClip] once,
     * writes the text it gets to the pasteboard with the existing copy options (local to this phone only, gone after the
     * clip's [IphoneClip.goneAfterMs]), and then calls the clip's [IphoneClip.written]; a take that gives nothing writes
     * nothing and says nothing.
     */
    val clipMark: Int,
    private val clipTake: () -> IphoneClip?,
) {
    /** The words a screen reader hears on the sync mark while [syncing]: "Syncing". None otherwise. */
    val syncingSaid: IphoneText? get() = if (syncing) IphoneText.ph(IphonePlaceholder.SYNCING) else null

    /**
     * The file a run handed the form, given once in all and forgotten in the same call: any list its form read after the
     * file began to wait may take it, and the first take of them gets it. Null when none waits, when another list took
     * it already, when this list was read before the file began to wait, or when the form was dropped.
     */
    fun takeFile(): IphoneFile? = take()

    /**
     * The clip a copy handed the form ([clipMark]), given once in all and forgotten in the same call: the first take of
     * a list read after it began to wait gets it. Null when none waits, when it was taken already, when this list was
     * read before it began to wait, when the form was dropped (another screen, a lock, a new opening), when the page or
     * the check run it was copied on stands no more, or when it waited untaken for a second or more.
     */
    fun takeClip(): IphoneClip? = clipTake()
}

/**
 * The pull to sync of an [IphoneRowList] ([IphoneRowList.refresh]). A pull starts the sync the list's tap starts, only
 * where that tap may start one now, as a press of the list would; where a sync already runs it starts none and waits for
 * that one; where none may start (something is busy, the vault is locked, another page stands now) it starts none.
 */
class IphoneRefresh internal constructor(private val form: IphoneForm, internal val tap: IphoneTap) {
    /**
     * The person pulled the list down. [done] is called exactly once, on the main thread: when the sync this pull started
     * or found running ends, whatever it answered (done, failed, not done), and also when a lock, a sign-out or the
     * model's end cuts it short; at once where no sync started and none runs. A fault [done] throws is said above the
     * screen, never thrown on.
     */
    fun pull(done: () -> Unit) = form.pull(this, done)
}

/**
 * One row of a screen. Every row, a gap too, has an [id] that is stable and unique within its list (the rows inside an
 * [Ask], the presses inside a [Notice] and a [Field], the items of a [Press]'s menu, and a field's value id count): Swift uses it as the row's identity and as its accessibility
 * identifier, and keeps a typed text under it.
 */
sealed class IphoneRow(val id: String) {
    /**
     * A heading; a screen reader hears it as one. A [small] title is a section's header, drawn in capitals as the system
     * draws one, unless [asWritten]: then its words are drawn as written, as a header that carries a name is.
     */
    class Title internal constructor(id: String, val text: IphoneText, val small: Boolean, val shrinkAtLargeType: Boolean, val asWritten: Boolean = false) : IphoneRow(id)

    /**
     * Words. A line that is also a count carries its [tile]; a view that draws tiles draws the tile and gives a screen
     * reader the line's [text].
     *
     * [announceKey]: null for every line but a status line, one that appears because of what the person just did (the
     * kit's line above a new kit after three wrong entries, the kit's line after a screenshot of it, the lock screen's
     * line after five wrong answers, the ask's line after a wrong answer, the import's closing line when rows were left
     * out, the bad-password offer's next step on its login's page once the save of its new password answered done, and
     * the offer's note that the new password is saved, said once in the open vault when that save answered done after
     * its login's page had gone). A screen reader says a status line once when it appears, at a polite priority that
     * does not cut off what it is reading, and not again while the list is drawn again with the same key under the same
     * id: the key names one appearance, so a line whose words change while it stands (the seconds of a wait) is not said
     * again, and a new appearance (a new wrong answer) gets a new key and is said. A line that goes and comes back is a
     * new appearance too.
     */
    class Line internal constructor(
        id: String,
        val text: IphoneText,
        val look: IphoneLineLook,
        val tile: IphoneTile? = null,
        val announceKey: String? = null,
    ) : IphoneRow(id)

    /** A moment in time, written after [label] in the phone's own way of writing dates; [atMs] is since the epoch. */
    class Moment internal constructor(id: String, val label: IphoneText, val atMs: Long) : IphoneRow(id)

    /**
     * Words set apart in a frame. [announce]: a screen reader speaks it when the row appears or its text changes.
     * [dismiss] (a quiet close) and [action] (one more control) are drawn inside the frame where they are there.
     */
    class Notice internal constructor(
        id: String,
        val text: IphoneText,
        val tone: IphoneTone,
        val announce: Boolean,
        val dismiss: Press?,
        val action: Press?,
    ) : IphoneRow(id)

    /**
     * A button or a text link. [under]: a line of words under the label. [busy]: a spinner stands in place of the label
     * and a press does nothing. [sends]: the ids of the [Input] rows whose typed text this press hands to [tap]; it is
     * enabled only while each of them holds text, and its tap gets no other text but that of [mayBeEmpty]. [mayBeEmpty]:
     * the ids of the [Input] rows that may be left empty; the tap gets each of them exactly as typed, the empty text
     * too, and they never keep the press from being pressed (an id that is no input of the list built at the tap, or
     * that has no entry among the typed texts, stops the run). [returnsFile]: Swift calls
     * [IphoneTap.file] in place of [IphoneTap.press] and offers the file it gets to be saved. [givesClip]: Swift calls
     * [IphoneTap.clip] in place of [IphoneTap.press], puts the text it gets on the clipboard and takes it off again once
     * the clip's time is up. [printsPage]: Swift calls [IphoneTap.page] in place of [IphoneTap.press], draws the page it
     * gets in memory, hands it to the phone's own print panel and keeps nothing of it. [asksFile]: Swift opens the
     * phone's own chooser of one file in place of calling [IphoneTap.press], asks [IphoneTap.fileRoom] for the most
     * bytes it may read, and hands what came to [IphoneTap.fileChosen], [IphoneTap.fileTooLarge] or
     * [IphoneTap.fileNotRead]; a chooser the person cancelled calls nothing. [opensAddress]: Swift calls
     * [IphoneTap.address] in place of [IphoneTap.press] and opens the web address it gets, where it gets one.
     * [place]: where the press stands, in the page's rows or in its top bar at one edge. [symbol]: the name of a system
     * symbol, with two uses. In the bar the symbol stands alone, in place of the words, and the words are the label. In the
     * page's rows the symbol leads the words, drawn before them; there only a [IphonePressStyle.QUIET], a
     * [IphonePressStyle.CHOICE] or a [IphonePressStyle.SECOND] press has one ([IphoneForm.press]). Either way its words
     * stay its [label], and they are what a screen reader reads. A press whose place is in the bar never has an [under]
     * line, is never [IphonePressStyle.DANGER], and has a symbol, or else is one of the four presses drawn as their words
     * ([barRole]).
     *
     * [barRole]: null for every press but the four the bar draws as their words (Cancel, Save, Done, Edit); for those, what
     * the press is and so where the system puts it ([IphoneBarRole]), and [symbol] is null. On each edge of the bar at most
     * one press is drawn as words, and never beside a press drawn as a symbol on that edge.
     *
     * [menu]: empty for every press but a bar press that opens a menu. Its tap then does nothing: Swift draws the press as a
     * menu whose items are [menu], in their order. An item is a [Press] in the rows' place with its words and a symbol (its
     * words are its label), a [Pick] that is one of several (never an on/off), its check mark shown while [Pick.chosen] and
     * its [Pick.detail] as a second line, or a [Gap] that parts two groups of items (never first, last, or beside another
     * gap). An item acts as any press or pick of the list does, by its own tap.
     */
    class Press internal constructor(
        id: String,
        val label: IphoneText,
        val under: IphoneText?,
        val style: IphonePressStyle,
        val enabled: Boolean,
        val busy: Boolean,
        val sends: List<String>,
        val mayBeEmpty: List<String>,
        val returnsFile: Boolean,
        val givesClip: Boolean,
        val printsPage: Boolean,
        val asksFile: Boolean,
        val opensAddress: Boolean,
        val tap: IphoneTap,
        val place: IphonePressPlace = IphonePressPlace.LIST,
        val symbol: String? = null,
        val barRole: IphoneBarRole? = null,
        val menu: List<IphoneRow> = emptyList(),
        /**
         * The press is a field's copy that hands its text over later, through its run ([IphoneForm.clipRunPress]): Swift
         * presses it as any press, and takes the clip when [IphoneRowList.clipMark] changes. Shared code only.
         */
        internal val handsClip: Boolean = false,
    ) : IphoneRow(id)

    /**
     * The screen's way back, drawn where the iPhone draws one. Where [barRole] is set it is a sheet's way out, drawn as its
     * words in the top bar as a words press is ([IphonePressPlace], [IphoneBarRole]): Cancel at the leading edge as the
     * system's cancellation action, Done at the trailing edge as its confirmation action, each alone on its edge; a swipe
     * down of the sheet presses it.
     */
    class Back internal constructor(id: String, val label: IphoneText, val enabled: Boolean, val tap: IphoneTap, val barRole: IphoneBarRole? = null) : IphoneRow(id)

    /**
     * One line of typed text, which lives in Swift only, under the row's [id]. [eye]: the text is hidden and a show or
     * hide control stands in the field. [strength]: Swift draws the shared code's strength lines of the typed text
     * under it. [echo] (never on a secret kind): Swift hands every change of the text to [tap]. [reset]: when it
     * differs from the last list's number for this id, Swift forgets the typed text. [returnKey]: the id of the [Input]
     * the return key moves to, or of the [Press] it stands for; null for none.
     *
     * [start]: null for an input without a start text. An input starts with a text only by asking the shared code for
     * it, once, when it first stands under its screen's key and its reset number. The row itself never holds the text:
     * it holds this tap, and the tap answers only while the form still holds it and the input stands in the newest list
     * read. What it answers is from then on the person's typed text in Swift, forgotten as typed text is.
     *
     * [lines]: the input is of many lines (false for one line). Its text reaches a press exactly as typed, with its line
     * breaks, and a start text with line breaks is shown with them. Swift draws it with the app's own field for a secret
     * of several lines, which lets the keyboard learn nothing; it is never drawn hidden, has no eye and no strength
     * lines, and its return key makes a new line.
     *
     * [kitText]: what is typed here is a recovery kit's, or groups of one. While the phone's screen is captured
     * (recorded, mirrored or shown over AirPlay), Swift draws the text hidden whatever the eye said, with no eye and
     * nothing to copy, and keeps the text as typed; the eye is closed again, so that the end of the capture shows the
     * text only after a press of the eye.
     *
     * [inBar]: Swift draws the input in the page's top bar as the system's search field, with its [label] as the
     * placeholder, and never among the rows; it keeps its id, its typed text and its echo as any input does. Only an
     * input of the kind [IphoneInputKind.SEARCH] stands there: the row refuses the bar to any other kind, whatever it
     * was built with.
     */
    class Input internal constructor(
        id: String,
        val label: IphoneText,
        val kind: IphoneInputKind,
        val mono: Boolean,
        val eye: Boolean,
        val strength: Boolean,
        echo: Boolean,
        val reset: Int,
        val returnKey: String?,
        tap: IphoneTextTap? = null,
        val start: IphoneStartTap? = null,
        val lines: Boolean = false,
        val kitText: Boolean = false,
        /**
         * Where set, the field is a stored secret KEPT as it is: the editor read nothing of it and its start is the empty
         * text. While the field stays empty Swift draws the fixed stand-in (eight dots) and gives this text, the kept
         * hint, as the field's spoken value; typing replaces the stored secret. Null for every other input.
         */
        val kept: IphoneText? = null,
        inBar: Boolean = false,
        /** What a change of the typed text tells ([changed]); null where it tells nothing. */
        private val onChange: (() -> Unit)? = null,
    ) : IphoneRow(id) {
        /**
         * Swift calls this at every change of the typed text, of any kind, and hands nothing of the text: an editor's
         * input tells its editor that it holds work not saved yet; any other input does nothing.
         */
        fun changed() {
            onChange?.invoke()
        }

        /** The row itself refuses an echo of a secret kind, whatever it was built with. */
        val echo: Boolean = echo && !kind.secret

        /** The row itself refuses the bar to any kind but a search, whatever it was built with. */
        val inBar: Boolean = inBar && kind == IphoneInputKind.SEARCH

        /** Where an echoed input hands its text; null where the row is not echoed. */
        val tap: IphoneTextTap? = if (this.echo) tap else null

        /**
         * Spoken only, never drawn: the name a screen reader hears on the eye while the value is hidden, with the
         * label's own words; null without an eye.
         */
        val eyeShow: IphoneText? = if (eye) IphoneText.ph(IphonePlaceholder.SHOW_FIELD_NAMED, label.shown()) else null

        /**
         * Spoken only, never drawn: the name a screen reader hears on the eye while the value is shown, with the
         * label's own words; null without an eye.
         */
        val eyeHide: IphoneText? = if (eye) IphoneText.ph(IphonePlaceholder.HIDE_FIELD_NAMED, label.shown()) else null

        /**
         * Drawn only, never text of the field and never sent: the fixed stand-in Swift draws while a [kept] field stays
         * empty, the eight bullets every hidden secret shows in its place ([IphoneItemRows.MASK]). A screen reader hears
         * [kept] in its place, never the bullets. Null where [kept] is null.
         */
        val keptFace: String? = if (kept != null) IphoneItemRows.MASK else null
    }

    /** A box with words; Swift hands a tick or a clear to [tap] and the state lives in the shared code's form. */
    class Tick internal constructor(id: String, val label: IphoneText, val on: Boolean, val enabled: Boolean, val tap: IphoneTickTap) : IphoneRow(id)

    /**
     * A choice, with a second line of words where [detail] is set: one of several, of which one is [chosen], or, where
     * [onOff], a lone choice that is an on/off by itself, on while [chosen]. Swift draws the system's switch for [chosen]
     * at the right of an on/off, and a check mark at the right of a chosen one of several; the row is one press either way.
     *
     * [segments]: the id of the segmented choice this choice is one segment of, or none. The choices of one segmented
     * choice stand together, two to four of them, each one of several (never an on/off) with short words and no second
     * line, at most one chosen. Swift draws them as one segmented control on a clear row, whose id is [segments]: each
     * segment says its choice's words, the chosen one is selected, and choosing a segment calls that choice's own [tap].
     * The id is no row's own.
     */
    class Pick internal constructor(
        id: String,
        val label: IphoneText,
        val detail: IphoneText?,
        val chosen: Boolean,
        val enabled: Boolean,
        val tap: IphoneTap,
        val onOff: Boolean,
        val segments: String? = null,
    ) : IphoneRow(id)

    /** Something is going on: a spinner, or a bar at [percent] where [hasPercent], or only the line. */
    class Waiting internal constructor(id: String, val text: IphoneText, val spinner: Boolean, val hasPercent: Boolean, val percent: Int) : IphoneRow(id)

    /**
     * Groups of characters a person reads off or compares, in a fixed-width face, each with its number where [numbered].
     *
     * [oneTime]: an item's one-time code, as one row: the groups on one line, one space apart, with a ring that counts
     * down [secondsLeft] of the code's [periodSeconds], [seconds] (its words of the seconds left) beside it, and at the
     * right [clipPress], drawn as a copy symbol and as a check while [clipDone]. The press is an ordinary [Press] held by
     * this row, offered and pressed as a [Field]'s presses are. A screen reader reads the code as its digits, then
     * [secondsSpoken] (the seconds left in words, never drawn) in place of [seconds], then the press its own label. A
     * code that is not [oneTime] has no seconds (0, 0 and null) and no press.
     *
     * [eyePress]: where a one-time code stands behind the ask, the press that hides it again, drawn as a struck eye to the
     * left of [clipPress], as a [Field]'s eye is while not masked. Null where the row has none.
     */
    class Code internal constructor(
        id: String,
        val label: IphoneText,
        val groups: List<String>,
        val numbered: Boolean,
        val large: Boolean,
        val oneTime: Boolean = false,
        val secondsLeft: Int = 0,
        val periodSeconds: Int = 0,
        val seconds: IphoneText? = null,
        val secondsSpoken: IphoneText? = null,
        val clipPress: Press? = null,
        val clipDone: Boolean = false,
        val eyePress: Press? = null,
    ) : IphoneRow(id)

    /**
     * One field of a page as one row: Swift draws [label] over [value] (in a fixed-width face where [mono]) and, at the
     * right, up to two small presses. [eyePress] is drawn as an eye while [masked] and as a struck eye when not; [clipPress]
     * as a copy symbol, and as a check while [clipDone]. Where [masked], [value] is what stands in place of the hidden
     * value (the mask, or for a card's number two bullets and its last four digits) and the row holds no other text of the
     * field. [valueId] is the value's own accessibility identifier. [spoken] is what a screen reader says as the row's
     * value in place of [value]; null where it reads [value] itself. The two presses are ordinary [Press] rows held by this
     * row, offered and pressed as any press is, as the presses inside a [Notice] are.
     *
     * [openPress]: a third kind of press, one that opens the web address the row shows ([Press.opensAddress]), drawn as
     * `arrow.up.right.square`; a row holds it only without an eye, so a row holds at most two presses. The copy press always
     * stands at the far right, and the eye or the open press to its left.
     */
    class Field internal constructor(
        id: String,
        val label: IphoneText,
        val value: IphoneText,
        val valueId: String,
        val mono: Boolean,
        val masked: Boolean,
        val eyePress: Press?,
        val clipPress: Press?,
        val clipDone: Boolean,
        val spoken: IphoneText?,
        val openPress: Press? = null,
    ) : IphoneRow(id)

    /**
     * A control that opens the camera in place to read a QR code; a code that was read goes to [read]. [kitCode]: the
     * code it reads is a recovery kit, so the camera's live picture of it is the kit: while the phone's screen is
     * captured, Swift draws the kit's hidden line in place of that picture, and the camera may go on reading under it.
     */
    class Scan internal constructor(id: String, val label: IphoneText, val enabled: Boolean, val read: IphoneScanRead, val kitCode: Boolean = false) : IphoneRow(id)

    /**
     * A picture to scan: a QR code in byte mode of the bytes [read] answers at the drawing; null: nothing to draw (the
     * source was let go or may not be read now). The row keeps no copy of the bytes. What [read] hands out depends on
     * its source: the kit's picture is the hold's own array, which the hold wipes when it lets go of it; the device
     * link's and the two-step set-up's are made fresh at each read. [label] is what a screen reader says; null: the picture is
     * not announced. A view that draws it calls [read] at every drawing, draws nothing where it answers null, and keeps
     * no copy of the bytes or of an image made from them.
     */
    class Picture internal constructor(id: String, val label: IphoneText?, val read: () -> ByteArray?) : IphoneRow(id)

    /**
     * A question with two answers, [body] drawn between the question and the answers. [over] false: drawn in place;
     * true: drawn over the screen as the iPhone's own question.
     *
     * [sheet]: an [over] question with [sheet] true is drawn as a sheet over the page that holds its [body]'s rows and
     * cannot be swiped away; without it, as the system's own question.
     */
    class Ask internal constructor(
        id: String,
        val question: IphoneText,
        val body: List<IphoneRow>,
        val yes: Press,
        val no: Press,
        val over: Boolean,
        val sheet: Boolean = false,
    ) : IphoneRow(id)

    /**
     * One row that holds an ordered list of [entries], however long (a vault's hundreds of logins, say). The tap of an
     * entry is told apart by this row's [id] and the entry's own id, never by where the entry stands in the list, so an
     * entry added or taken away above another, or a new order, does not change what a kept tap acts on. May be empty.
     */
    class Many internal constructor(id: String, val entries: List<IphoneEntry>) : IphoneRow(id)

    /**
     * The head of an item's page, its first row: the tile of the item's [kind] (for a login or an item of no kind, the
     * [initial] of its name, a middle dot where the name has none), then one [line] (the kind and vault line). The item's name is
     * the page's title, so the head does not say it again. The tile says nothing a screen reader hears: [line] is read.
     */
    class Header internal constructor(id: String, val kind: IphoneEntryKind, val initial: String, val line: IphoneText) : IphoneRow(id)

    /**
     * The app's mark at the top of a first screen, under any notice that stands there ([IphoneMarkVariant.BRAND]), or the
     * empty-hoard diamond directly over the line that says a list holds nothing, or that nothing in it matches a search
     * or a filter ([IphoneMarkVariant.EMPTY]); a screen reader passes the diamond by. [size]:
     * how large the brand's mark is drawn ([IphoneMarkSize]); the diamond keeps its own one size.
     */
    class Mark internal constructor(
        id: String,
        val variant: IphoneMarkVariant = IphoneMarkVariant.BRAND,
        val size: IphoneMarkSize = IphoneMarkSize.FULL,
    ) : IphoneRow(id)

    /** Space between two groups of rows. */
    class Gap internal constructor(id: String) : IphoneRow(id)
}

/**
 * One entry of a [IphoneRow.Many]: an [id] unique within its row, a [title], an optional second line [detail], and
 * whether it is [enabled]. Swift uses the row's id with [id] as the entry's identity and accessibility identifier, and
 * calls [IphoneTap.press] of [tap] with no texts when the entry is tapped. [row] is the id of the row it was made for:
 * drawn in a row of another id, it never acts. [spoken] is what a screen reader says in place of [detail] where that
 * line holds marks that are not words; none where it hears the second line as drawn.
 *
 * [kind] is what its tile shows (a login's initial, a card, a note; none: no tile of a kind), heard as [kindSaid].
 * [mark] is short words at its right (a shared vault's name, a member's role), never part of [detail]. [waiting] holds
 * while a save of it waits to be sent, heard as [waitingSaid]. [acts] false: the entry only says what it says; its tap
 * never acts, whatever [enabled] says, and its presses stand as rows of their own after it, where it has any.
 *
 * [menu]: the entry's own presses, in the order Swift draws them; empty for an entry with none. An entry with a menu
 * ([acts] true) is tapped to open a dialog of its presses, and a long press opens the same presses as a context menu;
 * both are titled [menuTitle], always shown, and draw a press of the [IphonePressStyle.DANGER] look with the
 * destructive role. Swift calls a press's [IphoneRow.Press.tap] from either with the texts of its sends, as it calls a
 * row's, and never calls the entry's own [tap], which is never offered. A press acts only as the press of the same id
 * of the menu of the entry of the same id in the same row of the newest list ([IphoneForm.menuPress]), never by where
 * the entry stands; a press whose entry went, or that the newest list no longer offers for that entry, does nothing.
 */
class IphoneEntry internal constructor(
    val id: String,
    val title: IphoneText,
    val detail: IphoneText?,
    val enabled: Boolean,
    internal val row: String,
    val tap: IphoneTap,
    val spoken: IphoneText?,
    val kind: IphoneEntryKind = IphoneEntryKind.NONE,
    val mark: IphoneText? = null,
    val waiting: Boolean = false,
    val acts: Boolean = true,
    val menu: List<IphoneRow.Press> = emptyList(),
) {
    /** The words of the tile's kind, for a screen reader: the tile itself is hidden from it. None for no kind. */
    val kindSaid: IphoneText? get() = kind.said

    /** The words of the waiting mark while [waiting]: the existing "Not on the server yet". None otherwise. */
    val waitingSaid: IphoneText? get() = if (waiting) IphoneText.ph(IphonePlaceholder.ITEM_WAITING) else null

    /**
     * The title of the dialog and of the context menu of [menu], always shown: the entry's own [title], which names the
     * entry; none for an entry with no menu.
     */
    val menuTitle: IphoneText? get() = if (menu.isEmpty()) null else title
}

/** What an entry's or a page head's tile shows: a login, a card, a note, or no kind (a file, a person, a vault). */
enum class IphoneEntryKind {
    LOGIN,
    CARD,
    NOTE,
    NONE,
    ;

    /** The kind's existing words (Login, Card, Secure note); none for [NONE]. */
    val said: IphoneText?
        get() = when (this) {
            LOGIN -> IphoneText.ph(IphonePlaceholder.KIND_LOGIN)
            CARD -> IphoneText.ph(IphonePlaceholder.KIND_CARD)
            NOTE -> IphoneText.ph(IphonePlaceholder.KIND_NOTE)
            NONE -> null
        }

    internal companion object {
        /** The kind of an item's type as the engine names it; [NONE] for any other type, or none known. */
        fun of(type: String?): IphoneEntryKind = when (type) {
            "login" -> LOGIN
            "card" -> CARD
            "note" -> NOTE
            else -> NONE
        }
    }
}

/**
 * A file a press made, to be offered to the phone's own way of saving a file. Swift calls [copied] once it holds its own
 * copy of [bytes], and then one of [saved] and [notSaved] when the phone's sheet closed. The first of [saved] and
 * [notSaved] tells the maker's [end] what became of the file, once; every later call of either tells nothing. Each of
 * the three leaves only zeros in [bytes]. A fault thrown by [end] stays inside: it never reaches Swift.
 */
class IphoneFile internal constructor(
    val bytes: ByteArray,
    val name: String,
    private val end: ((IphoneFileEnd) -> Unit)? = null,
) {
    private var told = false

    /** Swift holds its own copy: the bytes are overwritten with zeros. A second call changes nothing. */
    fun copied() {
        bytes.fill(0)
    }

    /** The phone saved the file under [name]. */
    fun saved(name: String) = tell(IphoneFileEnd.Saved(name))

    /** The phone's sheet closed without saving the file, or the file was let go before it was offered. */
    fun notSaved() = tell(IphoneFileEnd.NotSaved)

    private fun tell(what: IphoneFileEnd) {
        bytes.fill(0)
        if (told) return
        told = true
        val to = end ?: return
        try {
            to(what)
        } catch (_: Throwable) {
            // The call comes from Swift, outside any tap: a fault of the maker's end has nowhere to go but here.
        }
    }
}

/** What became of an [IphoneFile]: saved by the phone under [Saved.name], or [NotSaved]. */
sealed class IphoneFileEnd {
    class Saved internal constructor(val name: String) : IphoneFileEnd()

    object NotSaved : IphoneFileEnd()
}

/**
 * A text for the clipboard, and the milliseconds after which the copy must be gone from it: made by a press at its tap
 * ([IphoneTap.clip]), or handed over once by [IphoneRowList.takeClip] after a copy of a stored secret answered through
 * the ask. Kept nowhere by the shared code once given; a plain class, so that its text never shows when it is printed.
 *
 * [written]: Swift wrote the text to the pasteboard. Only then does the page (or the check run) the copy was made on show
 * that it copied, and only while that page still stands; a second call, a clip made at a tap and a clip the form let go
 * say nothing.
 */
class IphoneClip internal constructor(
    val text: String,
    val goneAfterMs: Long,
    /** The page or the run the copy was made on still stands; a clip whose page went is never given. */
    private val stands: () -> Boolean = { true },
    /** The sign that it copied, set once Swift wrote the text; null for a clip that signs nothing here. */
    private var wrote: (() -> Unit)? = null,
) {
    /** The form's own telling of the change once the sign is set; set by the form that gives the clip. */
    internal var afterWritten: (() -> Unit)? = null

    /** The page or the run of the copy stands now; false where the check throws. */
    internal fun standing(): Boolean = try {
        stands()
    } catch (_: Throwable) {
        false
    }

    /** The clip was let go without being given: a later [written] says nothing. */
    internal fun dropped() {
        wrote = null
        afterWritten = null
    }

    /** Swift wrote the text to the pasteboard with the copy options: the sign that it copied, once. */
    fun written() {
        val sign = wrote ?: return
        wrote = null
        val told = afterWritten
        afterWritten = null
        try {
            sign()
            told?.invoke()
        } catch (_: Throwable) {
            // The call comes from Swift, outside any tap: a fault of the sign has nowhere to go but here.
        }
    }
}

/**
 * A page a press made at its tap for the phone's print panel: [title], the print job's name; [lines], the page's lines
 * from the top, as plain text; [picture], the bytes of a QR code in byte mode drawn after the first [linesAbove] lines,
 * or null for none. Made anew at each tap and kept nowhere by the shared code; a plain class, so that nothing of it shows
 * when it is printed. [picture] may be an array its maker wipes once the page's source is let go of.
 */
class IphonePrintPage internal constructor(val title: String, val lines: List<String>, val picture: ByteArray?, val linesAbove: Int)

/**
 * What the phone answered a press that [IphoneRow.Press.asksFile]: the chosen file read whole ([Read]), a file larger
 * than the room the press gave ([TooLarge], with its size in bytes), or a file that could not be read ([NotRead]).
 */
internal sealed class IphoneAsked {
    class Read(val name: String, val bytes: ByteArray) : IphoneAsked()

    class TooLarge(val size: Long) : IphoneAsked()

    object NotRead : IphoneAsked()
}

/**
 * What a [IphoneRow.Press], a [IphoneRow.Back], a [IphoneRow.Pick] or an [IphoneEntry] does. Swift calls it from the main thread with the
 * texts of the [IphoneRow.Press.sends] and [IphoneRow.Press.mayBeEmpty] rows. It returns nothing and never throws into Swift: what happened shows in the
 * next list. A press already running is not started a second time. A tap may be kept across lists of its screen: it acts
 * while exactly one row of the newest list of its screen draws the same tap enabled at the same place, and exactly one
 * row of that list built again at the tap does too, and then as the tap of that fresh list does. A tap whose screen has
 * moved on, or was left and read again since, does nothing; so does a tap that was never read in a list. Within one
 * screen too, a tap does nothing once a page turned since its list was read (an item's page or an editor opened or
 * closed) or a list of another page of that screen was read: Swift draws the page again from the fresh rows, whose
 * taps act. The place of an [IphoneEntry] is its row's id, whatever its position among the row's entries; the place of
 * a press of an entry's [IphoneEntry.menu] is its row's id and its entry's id together.
 */
class IphoneTap internal constructor(
    private val form: IphoneForm,
    internal val key: String?,
    internal val generation: Int,
    /** What the tap is (its kind, its id, a pick's group too): the same tap in a later list of the screen is the same offer. */
    internal val offer: List<String>,
    internal val id: String,
    internal val sends: List<String>,
    internal val mayBeEmpty: List<String>,
    internal val live: Boolean,
    internal val action: ((Map<String, String>, IphoneRun) -> Unit)?,
    internal val makeFile: ((Map<String, String>) -> IphoneFile?)?,
    internal val makeClip: (() -> IphoneClip?)?,
    /** The most bytes the phone may read for a press that asks a file, read at each ask; null for every other tap. */
    internal val room: (() -> Long)? = null,
    /** What a press that asks a file does with the phone's answer; null for every other tap. */
    internal val asked: ((IphoneAsked, IphoneRun) -> Unit)? = null,
    /** What a press that prints a page makes at each call of [page]; null for every other tap. */
    internal val makePage: (() -> IphonePrintPage?)? = null,
    /** What a press that opens an address answers, read at each call of [address]; null for every other tap. */
    internal val makeAddress: (() -> String?)? = null,
) {
    /** Where the list that read this tap draws its row ([IphoneForm.list]); null before a list read and for two places. */
    internal var place: List<String>? = null

    fun press(typed: Map<String, String>) = form.press(this, typed)

    /** The file of a press that [IphoneRow.Press.returnsFile]; null when there is none (nothing to save). */
    fun file(typed: Map<String, String>): IphoneFile? = form.file(this, typed)

    /** The clip of a press that [IphoneRow.Press.givesClip], made at this call; null when there is none (nothing to copy). */
    fun clip(): IphoneClip? = form.clip(this)

    /** The page of a press that [IphoneRow.Press.printsPage], made at this call; null when there is none (nothing to print). */
    fun page(): IphonePrintPage? = form.page(this)

    /**
     * The web address of a press that [IphoneRow.Press.opensAddress], made at this call; null when there is none
     * (nothing to open).
     */
    fun address(): String? = form.address(this)

    /**
     * The most bytes the phone may read for a press that [IphoneRow.Press.asksFile], read now; 0 for a tap that may not
     * act now (as [press] says) and for every other tap.
     */
    fun fileRoom(): Long = form.fileRoom(this)

    /**
     * The person chose a file and the phone read it whole: the press's run starts with it as [press] starts one. Bytes
     * longer than the room are handed on as too large, with their length. Bytes that start no run, or that are too
     * large, hold only zeros when this returns; the shared code keeps no reference to them after its action.
     */
    fun fileChosen(name: String, bytes: ByteArray) = form.fileChosen(this, name, bytes)

    /** The chosen file is [size] bytes, more than [fileRoom]: the press's run starts with that, as [press] starts one. */
    fun fileTooLarge(size: Long) = form.fileTooLarge(this, size)

    /** The chosen file could not be read: the press's run starts with that, as [press] starts one. */
    fun fileNotRead() = form.fileNotRead(this)
}

/**
 * Where a [IphoneRow.Scan] hands a code it read. It never throws into Swift, except a cancellation thrown by the row's
 * reader or by the list's build at the read, which passes through as it is. A scan that is not drawn enabled by exactly
 * one row of the newest list of its screen at the same place, and of that list built again at the read, whose screen has moved on or was left and read again
 * since, whose page turned or whose screen's other page was read since (as for an [IphoneTap]), or that was never read
 * in a list, hands the code to nobody.
 */
class IphoneScanRead internal constructor(
    private val form: IphoneForm,
    internal val key: String?,
    internal val generation: Int,
    internal val offer: List<String>,
    internal val enabled: Boolean,
    internal val reader: (String) -> Unit,
) {
    /** As [IphoneTap.place]. */
    internal var place: List<String>? = null

    fun read(text: String) = form.read(this, text)
}

/**
 * Where a [IphoneRow.Tick] is ticked or cleared. It acts as an [IphoneTap] acts: while its screen has not moved on or been
 * left and read again since, no page turned and no other page of its screen was read since, and while the newest list
 * of its screen draws the same tick enabled. Otherwise it does nothing, and Swift draws the tick again from the fresh
 * rows.
 */
class IphoneTickTap internal constructor(private val form: IphoneForm, internal val key: String?, internal val generation: Int, internal val id: String) {
    fun tick(on: Boolean) = form.tick(this, on)
}

/**
 * Where an echoed [IphoneRow.Input] hands every change of its text. It acts as an [IphoneTap] acts: while its screen has
 * not moved on or been left and read again since, no page turned and no other page of its screen was read since, and
 * while the newest list of its screen draws the same input echoed. Otherwise it does nothing, and Swift draws the input
 * again from the fresh rows.
 */
class IphoneTextTap internal constructor(private val form: IphoneForm, internal val key: String?, internal val generation: Int, internal val id: String) {
    fun typed(text: String) = form.typed(this, text)
}

/**
 * Where an [IphoneRow.Input] asks for the text it starts with. It answers while its screen has not moved on or been left
 * and read again since, no page turned and no other page of its screen was read since, and while the newest list of
 * its screen draws exactly one input of its id, with a start; the
 * text is made at the call and kept by neither the tap nor the form. Otherwise it answers null and asks nothing.
 */
class IphoneStartTap internal constructor(private val form: IphoneForm, internal val key: String?, internal val generation: Int, internal val id: String) {
    fun start(): String? = form.start(this)
}

/** What an [IphoneRow.Mark] draws. */
enum class IphoneMarkVariant {
    /** The app's sigil over its wordmark, read once as the wordmark's word. */
    BRAND,

    /**
     * The empty-hoard diamond over a list's empty line, or over its line that nothing matches a search or a filter, in
     * gold and centred; hidden from a screen reader.
     */
    EMPTY,
}

/**
 * How large the app's [IphoneRow.Mark] is drawn, centred. It is a picture, so it does not grow with the text size; at
 * the accessibility text sizes Swift draws a FULL mark as COMPACT.
 */
enum class IphoneMarkSize {
    /** The 52 pt sigil over the serif wordmark: the first screen and the lock screen. */
    FULL,

    /** A 36 pt sigil over the wordmark at the same ratio: every other signed-out screen that carries the mark. */
    COMPACT,
}
