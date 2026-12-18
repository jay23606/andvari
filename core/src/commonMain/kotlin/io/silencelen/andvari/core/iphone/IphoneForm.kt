package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.client.ClientPolicyClamps
import kotlinx.coroutines.CancellationException

/**
 * What a screen keeps beside the text a person types, as the phone's view keeps it: ticks, the chosen pick of each
 * group, flags (a question that is open, "answer now" pressed, a notice closed), the echoed texts, each input's reset
 * number, a line said by the screen itself, and the presses in flight. It belongs to one [IphoneRowList.screenKey]: a
 * list of another key drops all of it but the runs in flight, and an answer of a run started before that changes nothing
 * of the new form.
 *
 * A tap acts only while the form it was built for has not been dropped since, nor an item's page or an editor of the
 * open vault opened or closed since ([turned]), nor a list of another page of its key read since ([page]), where
 * [keyNow] gives the key of the screen
 * on show now, while that key is still the tap's, and while exactly one row of the newest list of this form still draws
 * the same tap (same kind, same id, a pick's same group) enabled at the same place (at the top of the list, or inside the
 * body, the yes or the no of the question of one id, as the dismiss or the action of the notice of one id, as the eye
 * or the clip press of the field of one id, or in the menu of the entry of one id of the row of one id). The list
 * is then built again by the build of that newest list, as the state stands at the moment of the tap: only when exactly
 * one row of that fresh list draws the same tap enabled at the same place does it act, and it acts as the fresh row does
 * (its action, its sends). A tap the fresh list no longer offers does nothing and tells the change once, so that the view
 * reads the list again; a build that throws at a tap is said as a tap's fault is said. A tap, a file request or a scan
 * read that arrives while the form builds (a list read or at a tap) does nothing and tells nothing (a build that taps
 * never builds again), a build cannot read its own form's list, and a tap whose build dropped the form does nothing. The
 * list built at a tap moves no tap of the list read: each keeps the place it was read at. Where two
 * rows of one list claim one offer, neither is offered: that is a fault of the screen's code, and the wrong action
 * never runs for it. A tap built outside a list read is never offered. Reading the same screen again with nothing changed therefore leaves every
 * tap of the earlier list acting. A run in flight keeps its press of its key busy until it ends, whatever lists are read
 * in between. A screen's build therefore reads the state it draws when it runs, not when the list was first asked for.
 *
 * Every change calls [changed] once, so that Swift asks for the rows again; every list read calls [listed]. Taps run
 * inside the containment of a plain call of [IphoneActions]: a fault is said once above the screen, the lock is said as
 * the lock, a cancellation leaves the call. It keeps no typed text but that of an echoed input of the newest list; a
 * secret kind is never echoed ([IphoneRow.Input.echo]). Of an input's start text it keeps the reader only, never an
 * answer ([start]).
 */
internal class IphoneForm(
    private val model: IphoneTrustModel,
    private val keyNow: (() -> String)?,
    private val listed: (IphoneForm) -> Unit,
    private val changed: () -> Unit,
) {
    var key: String? = null
        private set

    /**
     * Moves when the form is dropped ([follow] of another key), when an item's page or an editor opened or closed
     * ([turned]), and when a list read draws another page of the same key ([page]). A tap of an older generation does
     * nothing. A run of an older generation changes nothing of the form but the end of its busy press and, where the key
     * did not change since the run began ([keyChanges]), the inputs its answer empties ([ended]).
     */
    private var generation = 0

    /**
     * How many times the form followed another key ([follow]); nothing else moves it. A run holds it from its start:
     * while it has not moved, Swift still holds the typed text of the run's inputs, so the run's end still empties them
     * whatever moved the [generation] ([ended]).
     */
    private var keyChanges = 0

    /** What [IphoneTrustModel.pageTurn] told when the form last looked ([turned]). */
    private var turnSeen: Any? = null

    /**
     * Moves the [generation] where [IphoneTrustModel.pageTurn] changed since the form last looked: an item's page, its
     * editor or the new item's editor opened or closed since, so that no tap of a list read before that acts, whether
     * the list was read again or not. What the form keeps (ticks, picks, flags, texts) stays: these pages share the
     * list's key.
     */
    private fun turned() {
        val now = model.pageTurn()
        if (now == turnSeen) return
        turnSeen = now
        generation++
    }

    /** What [IphoneTrustModel.pageTurn] tells after a build: a build that lets go of an item that is gone moves nothing. */
    private fun lookedAfterBuild() {
        turnSeen = model.pageTurn()
    }

    /**
     * The taps and scans the newest list draws enabled, each under its [IphoneTap.offer] followed by its place, where
     * exactly one row of that list claims that offer at that place: only what is here acts.
     */
    private var offers: Map<List<String>, IphoneTap> = HashMap()
    private var scans: Map<List<String>, IphoneScanRead> = HashMap()

    /**
     * The reader of the start text of each input the newest list read draws exactly once, with a start ([start]), by
     * the input's id. [startsMade] holds the readers the build under way has made ([input]); a list read keeps only
     * those of the inputs its walk finds so, and a build at a tap keeps none.
     */
    private var starts: Map<String, () -> String?> = HashMap()
    private var startsMade = HashMap<String, () -> String?>()

    /**
     * The build of the newest list of this form ([list]): a tap that the newest list offers is checked against the list
     * this build makes at the moment of the tap, and acts through that fresh list's row.
     */
    private var build: (() -> List<IphoneRow>)? = null

    /**
     * How deep the form is inside its own build, of a list read ([list]) or at a tap ([fresh]); 0 outside it. A tap, a
     * file request or a scan read that arrives while it is above 0 does nothing and tells nothing, so that a build that
     * taps never builds again, and a list read while it is above 0 is refused ([list]).
     */
    private var building = 0

    /** The name the running build gave its page ([page]); null while it gave none. */
    private var pageNamed: String? = null

    /** The page the newest list read drew ([page]); null where its build named none. */
    private var pageRead: String? = null

    /** A build of a list read runs now ([list]), not a build at a tap ([fresh]) nor a sheet's base ([sheet]). */
    private var reading = false

    /**
     * Names the page the running build draws, for [IphoneRowList.pageMark]: a fixed word for a page that shares its screen
     * key with another page, never a person's data. Only a build of a list read ([list]) counts, and the last name given
     * in it wins; outside a build it does nothing. A list read that names another page than the newest list read drew
     * moves the [generation] here, so that no tap of a list drawn on another page acts: a build names its page before it
     * builds any tap.
     */
    fun page(name: String) {
        if (building == 0) return
        pageNamed = name
        if (reading && name != pageRead) {
            pageRead = name
            generation++
        }
    }

    /** The key of the sheet the running build of a list read named ([sheet]); null while it named none. */
    private var sheetNamed: String? = null

    /** The rows of the base that build made ([sheet]), with the name the base's own build gave its page. */
    private var baseMade: Pair<List<IphoneRow>, String?>? = null

    /**
     * Says that the running build of a list read draws its page in the sheet [key] ([IphoneRowList.sheet] holds its
     * [IphoneSheet.key]), over the page
     * [base] builds, which the list carries as its [IphoneRowList.sheetBase]. [base] runs here, at once, inside the same
     * build: what it names its page names the base's page and leaves the sheet's own name as it was ([page]), and is no
     * page read, so it moves no [generation] and the sheet's own taps of the same read act; the start
     * readers of its inputs are not kept, and its rows are never walked, so that none of its taps, inputs, ticks or scans is
     * ever offered and each does nothing. A pull to sync ([refresh]) or a sync mark ([syncing]) that [base] gives is
     * let go with it: neither the base nor the sheet's own list carries it. The last call of a build wins. A build at a
     * tap and a call outside a build do nothing, and [base] is not run then.
     */
    fun sheet(key: IphoneSheet, base: () -> List<IphoneRow>) {
        if (building == 0 || !reading) return
        val named = pageNamed
        val made = startsMade
        val pull = refreshMade
        val syncs = syncingMade
        pageNamed = null
        startsMade = HashMap()
        reading = false
        try {
            baseMade = base() to pageNamed
            sheetNamed = key.key
        } finally {
            pageNamed = named
            startsMade = made
            refreshMade = pull
            syncingMade = syncs
            reading = true
        }
    }

    /** The tap of the pull to sync the running build gave its list ([refresh]); null while it gave none. */
    private var refreshMade: IphoneTap? = null

    /**
     * Gives the list the running build draws its pull to sync ([IphoneRowList.refresh]), of id [id]: a pull acts as a
     * press of that id would ([press]), offered only while [enabled] and while no run of [id] is in flight on this key,
     * and its [action] runs as a press's run, one in flight for [id] on this key. Only a build of a list counts (a read or
     * at a tap), and the last one given in it wins; outside a build it does nothing.
     */
    fun refresh(id: String, enabled: Boolean, action: (Map<String, String>, IphoneRun) -> Unit) {
        if (building == 0) return
        refreshMade = tapOf(listOf(REFRESH, id), id, emptyList(), enabled && !running(id), action, null)
    }

    /** Whether the running build said a sync runs ([syncing]); false while it said nothing. */
    private var syncingMade = false

    /**
     * Says, for the list the running build draws, whether a sync runs ([IphoneRowList.syncing]). Only a build of a list
     * read counts, and the last word in it wins; outside a build it does nothing.
     */
    fun syncing(on: Boolean) {
        if (building > 0) syncingMade = on
    }

    private val ticks = HashMap<String, Boolean>()
    private val picks = HashMap<String, String>()
    private val flags = HashSet<String>()
    private val echoes = HashMap<String, String>()
    private val resets = HashMap<String, Int>()

    /** The presses whose run has not ended, each with the screen key it was started on; kept across a drop. */
    private val inFlight = HashSet<Pair<String?, String>>()
    private var saidLine: IphoneText? = null

    /**
     * The one file a run ended with that waits for a list to take it ([IphoneRun.doneWithFile]); let go when the form is
     * dropped. [fileMark] goes up each time a file begins to wait (0 while none ever did), so that any list read after
     * the file began to wait may take it, and only the first take of them gets it.
     */
    private var waitingFile: IphoneFile? = null
    private var fileMark = 0

    /**
     * The one clip a run ended with that waits for a list to take it ([IphoneRun.doneWithClip]), as the waiting file
     * waits: a newer clip replaces it, a dropped form lets it go, and so does a second of waiting untaken (from
     * [clipSince], on the model's clock) or the page or run it was copied on going ([IphoneClip.standing]). [clipMark]
     * goes up each time a clip begins to wait (0 while none ever did): the only thing of it a list carries.
     */
    private var waitingClip: IphoneClip? = null
    private var clipMark = 0
    private var clipSince = 0L

    /** How deep the taps' own calls are nested now (a press's action, a file's maker, a scan's reader); 0 outside them. */
    private var acting = 0

    /**
     * The journey [journeyMark] was last asked for, and the mark it was given: one slot, so that the form holds no
     * record of past journeys.
     */
    private var journey: Any? = null
    private var mark = 0L

    /**
     * The mark of [of], the journey of an entry screen a key is made for ([IphoneScreenRows.keyOf]): the same while [of]
     * is the very object asked for last, and a number never given before once another object is asked for, so that no
     * two journeys share a mark. Journeys are compared by identity only. Null for no journey, which lets go of the one
     * held: a journey asked for again after that gets a new mark.
     */
    fun journeyMark(of: Any?): Long? {
        if (of == null) {
            journey = null
            return null
        }
        if (of !== journey) {
            journey = of
            mark++
        }
        return mark
    }

    /**
     * The notice of a wiped kit [noticeMark] was last asked for, and the mark it was given: one slot, as for a journey,
     * so that the form holds nothing of a notice once none is on show.
     */
    private var notice: Any? = null
    private var noticeNumber = 0L

    /**
     * The mark of [of], the notice of a wiped kit on show ([io.silencelen.andvari.core.app.AppSnapshot.kitWiped]), for
     * the ids of its rows: the same while [of] is the very object asked for last, and a number never given before once
     * another object is asked for, so that two notices with the same words never share a mark. Compared by identity
     * only; never the account it names. Null for no notice, which lets go of the one held.
     */
    fun noticeMark(of: Any?): Long? {
        if (of == null) {
            notice = null
            return null
        }
        if (of !== notice) {
            notice = of
            noticeNumber++
        }
        return noticeNumber
    }

    /**
     * The first notice of old data [oldDataMark] was last asked for, and the mark it was given: a slot of its own, apart
     * from the wiped kit's, so that both notices on show keep their marks.
     */
    private var oldDataNotice: Any? = null
    private var oldDataNumber = 0L

    /**
     * The mark of [of], the first notice of old data on show ([io.silencelen.andvari.core.app.AppSnapshot.oldData]), for
     * the ids of its rows, as [noticeMark] gives one: the same while [of] is the very object asked for last, a number
     * never given before once another object is asked for. Compared by identity only; never the stores it lists. Null
     * for no notice, which lets go of the one held.
     */
    fun oldDataMark(of: Any?): Long? {
        if (of == null) {
            oldDataNotice = null
            return null
        }
        if (of !== oldDataNotice) {
            oldDataNotice = of
            oldDataNumber++
        }
        return oldDataNumber
    }

    /**
     * The notice that the server's policy removed this device's copy [policyWipeMark] was last asked for, and the mark
     * it was given: a slot of its own, apart from the wiped kit's and the old data's, so that the notices on show
     * together keep their marks.
     */
    private var policyWipeNotice: Any? = null
    private var policyWipeNumber = 0L

    /**
     * The mark of [of], the notice that the server's policy removed this device's copy
     * ([io.silencelen.andvari.core.app.AppSnapshot.policyWipe]), for the ids of its rows, as [noticeMark] gives one: the
     * same while [of] is the very object asked for last, a number never given before once another object is asked for.
     * Compared by identity only; never the server it names. Null for no notice, which lets go of the one held.
     */
    fun policyWipeMark(of: Any?): Long? {
        if (of == null) {
            policyWipeNotice = null
            return null
        }
        if (of !== policyWipeNotice) {
            policyWipeNotice = of
            policyWipeNumber++
        }
        return policyWipeNumber
    }

    /** The ids the newest list draws as an echoed input and as an enabled tick: only these take [typed] and [tick]. */
    private var echoIds: Set<String> = emptySet()
    private var tickIds: Set<String> = emptySet()

    /**
     * Drop everything but the runs in flight when [screenKey] is not the form's; the drop calls nothing (the list it is
     * for is being read).
     */
    fun follow(screenKey: String) {
        if (screenKey == key) return
        key = screenKey
        keyChanges++
        generation++
        ticks.clear()
        picks.clear()
        flags.clear()
        echoes.clear()
        resets.clear()
        saidLine = null
        waitingFile?.notSaved()
        waitingFile = null
        dropClip()
        echoIds = emptySet()
        tickIds = emptySet()
        offers = HashMap()
        scans = HashMap()
        starts = HashMap()
        build = null
    }

    /**
     * The list for [screenKey], built by [build] over this form after the form followed the key. What the list does not
     * draw as an echoed input loses its echoed text at once, as Swift forgets the typed text of an input it no longer has.
     *
     * A build cannot change the form it is built for: called while a build of this form runs (of a list read or at a
     * tap), it builds nothing, changes nothing of the form and throws [IllegalStateException]. A tap, a file request or a
     * scan read that arrives while [build] runs does nothing ([building]). The list of another form may be read.
     */
    fun list(screenKey: String, centred: Boolean, backRefused: Boolean, keepAwake: Boolean, build: () -> List<IphoneRow>): IphoneRowList {
        check(building == 0) { "a build cannot read the list of its own form" }
        follow(screenKey)
        turned()
        listed(this)
        this.build = build
        startsMade = HashMap()
        pageNamed = null
        sheetNamed = null
        baseMade = null
        var sheet: String? = null
        var baseOf: Pair<List<IphoneRow>, String?>? = null
        refreshMade = null
        syncingMade = false
        building++
        reading = true
        val rows = try {
            build()
        } finally {
            building--
            reading = false
            sheet = sheetNamed
            baseOf = baseMade
            sheetNamed = null
            baseMade = null
        }
        lookedAfterBuild()
        pageRead = pageNamed
        barEdges(rows)
        val page = pageNamed?.let { screenKey + PAGE_MARK + it } ?: screenKey
        pageNamed = null
        // The base the build made for its sheet is never walked: it offers no tap, no pull and no sync mark, and hands
        // out no file and no clip.
        val base = baseOf?.takeIf { sheet != null }?.let { (baseRows, baseName) ->
            IphoneRowList(screenKey, baseRows, centred, backRefused, keepAwake, 0, baseName?.let { screenKey + PAGE_MARK + it } ?: screenKey, null, null, null, false, { null }, 0) { null }
        }
        val pull = refreshMade
        refreshMade = null
        val syncs = syncingMade
        syncingMade = false
        val made = startsMade
        startsMade = HashMap()
        val walked = walked(rows, pull)
        // A read places the taps it hands out; a build at a tap ([fresh]) never moves them.
        walked.placeTaps()
        echoIds = walked.echo
        tickIds = walked.tick
        offers = walked.taps
        scans = walked.scans
        starts = made.filterKeys { it in walked.starts }
        echoes.keys.retainAll(walked.echo)
        val of = generation
        val mark = fileMark
        // A clip whose time or page is over is let go at the read too, so that its text never waits for a take.
        if (waitingClip != null && !clipStands()) dropClip()
        val clipOf = clipMark
        return IphoneRowList(
            screenKey, rows, centred, backRefused, keepAwake, mark, page, sheet, base, pull?.let { IphoneRefresh(this, it) }, syncs,
            { takeFile(of, screenKey, mark) }, clipOf,
        ) {
            takeClip(of, screenKey, clipOf)
        }
    }

    /**
     * The bar's edges of [rows], the list's own presses and its way out: on each edge at most one press or way out drawn
     * as its words ([IphoneRow.Press.barRole], [IphoneRow.Back.barRole]), and none beside a press drawn as a symbol on that
     * edge. A list that breaks it is a fault of its build and is refused.
     */
    private fun barEdges(rows: List<IphoneRow>) {
        for (edge in listOf(IphonePressPlace.BAR_LEADING, IphonePressPlace.BAR_TRAILING)) {
            val on = rows.filter { it is IphoneRow.Press && it.place == edge }.map { it as IphoneRow.Press }
            val ways = rows.count { it is IphoneRow.Back && it.barRole != null && edgeOf(it.barRole) == edge }
            val words = on.count { it.barRole != null } + ways
            check(words <= 1) { "one press drawn as words on each edge of the bar" }
            check(words == 0 || on.size + ways == 1) { "a press drawn as words stands alone on its edge of the bar" }
        }
    }

    /** The edge of the bar a way out drawn as its words with [role] stands at. */
    private fun edgeOf(role: IphoneBarRole): IphonePressPlace = IphoneBarWord.entries.first { it.role == role }.place

    /**
     * What one built list offers: its enabled taps and scans by offer and place, its echoed inputs and enabled ticks, and
     * the place of each tap and scan of the list (null for one drawn at two places), kept here and written into the taps
     * only by [placeTaps].
     */
    private class Walked(
        val taps: Map<List<String>, IphoneTap>,
        val scans: Map<List<String>, IphoneScanRead>,
        val echo: Set<String>,
        val tick: Set<String>,
        /**
         * Each input id the list draws, with whether it is a secret: true only where every input of that id is of a
         * secret kind, so that an id drawn once as a secret and once not is held to the rule of a plain input.
         */
        val inputs: Map<String, Boolean>,
        /** The ids drawn by exactly one input, and that input with a start of its own id. */
        val starts: Set<String>,
        private val tapPlaces: Map<IphoneTap, List<String>?>,
        private val scanPlaces: Map<IphoneScanRead, List<String>?>,
    ) {
        /** Give each tap and scan of this list its place: done for a list read, the list the taps were handed out in. */
        fun placeTaps() {
            for ((tap, place) in tapPlaces) tap.place = place
            for ((scan, place) in scanPlaces) scan.place = place
        }
    }

    /**
     * Walk [rows] as one list: only an enabled tap or scan claimed by exactly one row at its place is offered. The walk
     * writes nothing into a tap or a scan: a list built at a tap reads places, it does not move them, whether its build
     * returns the row objects of the read or new ones. The tap of the list's pull to sync ([refresh]), where the build
     * gave one, stands at its own place, apart from every row.
     */
    private fun walked(rows: List<IphoneRow>, refresh: IphoneTap? = null): Walked {
        val echo = HashSet<String>()
        val tick = HashSet<String>()
        val inputs = HashMap<String, Boolean>()
        val inputCount = HashMap<String, Int>()
        val started = HashSet<String>()
        val offered = HashMap<List<String>, IphoneTap>()
        val scanned = HashMap<List<String>, IphoneScanRead>()
        val claims = HashMap<List<String>, Int>()
        // Keyed by the object itself (neither class has its own equality): one tap drawn at two places of one list has
        // no place, so it acts at neither.
        val tapPlaces = HashMap<IphoneTap, List<String>?>()
        val scanPlaces = HashMap<IphoneScanRead, List<String>?>()
        fun claim(tap: IphoneTap, place: List<String>, offerable: Boolean) {
            val at = tap.offer + place
            claims[at] = (claims[at] ?: 0) + 1
            tapPlaces[tap] = if (tap !in tapPlaces || tapPlaces[tap] == place) place else null
            if (tap.live && offerable) offered[at] = tap
        }
        placed(rows, TOP) { r, place ->
            if (r is IphoneRow.Input && r.echo) echo += r.id
            if (r is IphoneRow.Input) {
                inputs[r.id] = (inputs[r.id] ?: true) && r.kind.secret
                inputCount[r.id] = (inputCount[r.id] ?: 0) + 1
                if (r.start?.id == r.id) started += r.id
            }
            if (r is IphoneRow.Tick && r.enabled) tick += r.id
            val tap = when (r) {
                is IphoneRow.Press -> r.tap
                is IphoneRow.Back -> r.tap
                is IphoneRow.Pick -> r.tap
                else -> null
            }
            if (tap != null) claim(tap, place, true)
            if (r is IphoneRow.Many) {
                // Every entry of the row stands at one place, the row's own, so that its position among the entries
                // never decides which entry a tap acts on; two entries of one id in one row claim one offer at it.
                val at = listOf("many", r.id)
                for (e in r.entries) {
                    claim(e.tap, at, e.row == r.id)
                    // Each press of an entry's menu stands at that entry's own place in the row, so that a press is told
                    // apart by the row, the entry and its own id together; one made for another row or entry, or drawn in
                    // a row the entry was not made for, is never offered, and two entries of one id claim one offer.
                    val menuAt = listOf(MENU, r.id, e.id)
                    for (p in e.menu) claim(p.tap, menuAt, e.row == r.id && p.tap.offer.size == 4 && p.tap.offer.subList(0, 3) == menuAt)
                }
            }
            if (r is IphoneRow.Scan) {
                val scan = r.read
                val at = scan.offer + place
                claims[at] = (claims[at] ?: 0) + 1
                scanPlaces[scan] = if (scan !in scanPlaces || scanPlaces[scan] == place) place else null
                if (scan.enabled) scanned[at] = scan
            }
        }
        if (refresh != null) claim(refresh, REFRESH_AT, true)
        // Two rows that claim one offer at one place: neither is offered, so that neither runs the other's action.
        for ((at, n) in claims) {
            if (n > 1) {
                offered -= at
                scanned -= at
            }
        }
        // An id drawn by two inputs has no start: neither asks the other's reader.
        val startIds = started.filterTo(HashSet()) { inputCount[it] == 1 }
        return Walked(offered, scanned, echo, tick, inputs, startIds, tapPlaces, scanPlaces)
    }

    /**
     * The list the newest build makes now, walked; null when there is no build or it threw. A throw is said as a tap's
     * own fault is said ([tell]), and nothing acts for it. While it builds, every tap, file request and scan read of the
     * form does nothing ([building]); the guard is let go when the build ends, also when it throws.
     */
    private fun fresh(): Walked? {
        val make = build ?: return null
        refreshMade = null
        building++
        val rows = try {
            make()
        } catch (t: Throwable) {
            tell(t)
            return null
        } finally {
            building--
            startsMade = HashMap()
        }
        lookedAfterBuild()
        val pull = refreshMade
        refreshMade = null
        return walked(rows, pull)
    }

    // ---- what Swift hands ----

    fun tick(id: String, on: Boolean) {
        if (id !in tickIds || ticks[id] == on) return
        ticks[id] = on
        changed()
    }

    fun typed(id: String, text: String) {
        if (id !in echoIds || echoes[id] == text) return
        echoes[id] = text
        changed()
    }

    /** A tick of its row: only while the form still holds [tap] (see [holds]). */
    fun tick(tap: IphoneTickTap, on: Boolean) {
        if (holds(tap.key, tap.generation)) tick(tap.id, on)
    }

    /** A text of its echoed row: only while the form still holds [tap] (see [holds]). */
    fun typed(tap: IphoneTextTap, text: String) {
        if (holds(tap.key, tap.generation)) typed(tap.id, text)
    }

    // ---- what a screen's rows read ----

    fun ticked(id: String): Boolean = ticks[id] == true

    fun chosen(group: String): String? = picks[group]

    fun flag(name: String): Boolean = name in flags

    fun echoed(id: String): String = echoes[id] ?: ""

    fun resetOf(id: String): Int = resets[id] ?: 0

    /** A run of [id] started on this form's key has not ended (also one started before the key was left and read again). */
    fun running(id: String): Boolean = (key to id) in inFlight

    val said: IphoneText? get() = saidLine

    /** For the tests: the texts this form keeps. */
    internal val keptTexts: Map<String, String> get() = echoes

    // ---- what a screen's taps change ----

    /*
     * The form's own setFlag, choose and say act only from inside a tap's own call ([acting]): a run that goes on after
     * that call returned changes nothing through the form, and changes it through the run instead ([IphoneRun.setFlag],
     * [IphoneRun.choose], [IphoneRun.say]), which acts only while the run's form and screen live. A waiting run never
     * opens this guard. What the form cannot tell is a run's code that calls the form's own functions while some other
     * tap is inside its own call: such a change acts as that tap's.
     */

    fun setFlag(name: String, on: Boolean) {
        if (acting > 0) putFlag(name, on)
    }

    fun choose(group: String, id: String) {
        if (acting > 0) putPick(group, id)
    }

    /** A line said by the screen itself, only from inside a tap's own call (see above). */
    fun say(line: IphoneText?) {
        if (acting > 0) putLine(line)
    }

    private fun putFlag(name: String, on: Boolean) {
        val was = name in flags
        if (was == on) return
        if (on) flags += name else flags -= name
        changed()
    }

    private fun putPick(group: String, id: String) {
        if (picks[group] == id) return
        picks[group] = id
        changed()
    }

    private fun putLine(line: IphoneText?) {
        if (saidLine === line) return
        saidLine = line
        changed()
    }

    // A change made by a run of form [of] started on [keyOf] (its end not yet come; [IphoneRun] checks that) acts only
    // while the run's form holds it ([runHolds]); otherwise it does nothing and tells nothing.

    internal fun runFlag(of: Int, keyOf: String?, name: String, on: Boolean) {
        if (runHolds(of, keyOf)) putFlag(name, on)
    }

    internal fun runPick(of: Int, keyOf: String?, group: String, id: String) {
        if (runHolds(of, keyOf)) putPick(group, id)
    }

    internal fun runLine(of: Int, keyOf: String?, line: IphoneText?) {
        if (runHolds(of, keyOf)) putLine(line)
    }

    internal fun runTick(of: Int, keyOf: String?, id: String, on: Boolean) {
        if (runHolds(of, keyOf) && ticked(id) != on) {
            ticks[id] = on
            changed()
        }
    }

    /**
     * A run of form [of] started on [keyOf] may change the form: the [generation] has not moved since the run began (no
     * drop, no item's page or editor opened or closed, no other page of the key read), and the screen on show now (where
     * [keyNow] can tell it) is still the run's key.
     */
    private fun runHolds(of: Int, keyOf: String?): Boolean =
        of == generation && keyOf == key && (keyNow == null || keyNow.invoke() == keyOf)

    // ---- the rows that carry a tap or keep a state here ----

    fun press(
        id: String,
        label: IphoneText,
        under: IphoneText?,
        style: IphonePressStyle,
        enabled: Boolean,
        busy: Boolean,
        sends: List<String>,
        action: (Map<String, String>, IphoneRun) -> Unit,
    ): IphoneRow.Press = press(id, label, under, style, enabled, busy, sends, emptyList(), action = action)

    /**
     * A press that also hands its action the inputs of [mayBeEmpty], each exactly as typed, the empty text too; an
     * input with no entry stops the run ([IphoneRow.Press.mayBeEmpty]). [symbol]: the name of the system symbol that
     * leads its words in the page's rows ([IphoneRow.Press.symbol]), null for none. Only a quiet, a choice or a second
     * press carries one: a symbol on a [IphonePressStyle.MAIN] or a [IphonePressStyle.DANGER] press, or an empty one, is
     * refused.
     */
    fun press(
        id: String,
        label: IphoneText,
        under: IphoneText?,
        style: IphonePressStyle,
        enabled: Boolean,
        busy: Boolean,
        sends: List<String>,
        mayBeEmpty: List<String>,
        symbol: String? = null,
        action: (Map<String, String>, IphoneRun) -> Unit,
    ): IphoneRow.Press {
        require(symbol == null || symbol.isNotEmpty()) { "a press's symbol has a name" }
        require(symbol == null || (style != IphonePressStyle.MAIN && style != IphonePressStyle.DANGER)) { "no symbol on a main or a danger press" }
        val shownBusy = busy || running(id)
        return IphoneRow.Press(
            id, label, under, style, enabled, shownBusy, sends, mayBeEmpty,
            returnsFile = false, givesClip = false, printsPage = false, asksFile = false, opensAddress = false,
            tap = tapOf(listOf("press", id), id, sends, enabled && !shownBusy, action, null, mayBeEmpty = mayBeEmpty),
            symbol = symbol,
        )
    }

    /**
     * A press that stands in the page's top bar at the edge [place] says, drawn there as the system symbol [symbol]
     * ([IphoneRow.Press.place], [IphoneRow.Press.symbol]); its [label] stays what a screen reader reads. It has no line
     * under it and sends no input; it is drawn busy while its run is in flight, as [press] draws one. A place in the rows
     * ([IphonePressPlace.LIST]), an empty symbol or the danger style is refused.
     */
    fun barPress(
        id: String,
        label: IphoneText,
        style: IphonePressStyle,
        enabled: Boolean,
        place: IphonePressPlace,
        symbol: String,
        action: (Map<String, String>, IphoneRun) -> Unit,
    ): IphoneRow.Press {
        require(place != IphonePressPlace.LIST) { "a press for the bar stands in the bar" }
        require(symbol.isNotEmpty()) { "a press in the bar has a symbol" }
        require(style != IphonePressStyle.DANGER) { "no danger press in the bar" }
        val shownBusy = running(id)
        return IphoneRow.Press(
            id, label, null, style, enabled, shownBusy, emptyList(), emptyList(),
            returnsFile = false, givesClip = false, printsPage = false, asksFile = false, opensAddress = false,
            tap = tapOf(listOf("press", id), id, emptyList(), enabled && !shownBusy, action, null, mayBeEmpty = emptyList()),
            place = place,
            symbol = symbol,
        )
    }

    /**
     * A press in the page's top bar that opens a menu of [menu] ([IphoneRow.Press.menu]), drawn as the system symbol
     * [symbol] at the edge [place] says, its [label] what a screen reader reads. Its own tap does nothing: each item acts
     * by its own. Refused: a place in the rows, an empty symbol, the danger style, an empty menu, and an item that is not
     * one of a plain press with a symbol, a choice of several, or a gap between two items (see [IphoneRow.Press.menu]).
     */
    fun barMenu(
        id: String,
        label: IphoneText,
        style: IphonePressStyle,
        enabled: Boolean,
        place: IphonePressPlace,
        symbol: String,
        menu: List<IphoneRow>,
    ): IphoneRow.Press {
        require(place != IphonePressPlace.LIST) { "a press for the bar stands in the bar" }
        require(symbol.isNotEmpty()) { "a press in the bar has a symbol" }
        require(style != IphonePressStyle.DANGER) { "no danger press in the bar" }
        menuItems(menu)
        return IphoneRow.Press(
            id, label, null, style, enabled, false, emptyList(), emptyList(),
            returnsFile = false, givesClip = false, printsPage = false, asksFile = false, opensAddress = false,
            tap = tapOf(listOf("menu", id), id, emptyList(), false, null, null),
            place = place,
            symbol = symbol,
            menu = menu,
        )
    }

    /**
     * A press for a bar press's menu ([barMenu]): its [label] and the system symbol [symbol], in the rows' place, with no
     * line under it, sending no input; drawn busy while its run is in flight, as [press] draws one. An empty symbol is
     * refused.
     */
    fun menuPress(id: String, label: IphoneText, enabled: Boolean, symbol: String, action: (Map<String, String>, IphoneRun) -> Unit): IphoneRow.Press {
        require(symbol.isNotEmpty()) { "a menu's press has a symbol" }
        val shownBusy = running(id)
        return IphoneRow.Press(
            id, label, null, IphonePressStyle.QUIET, enabled, shownBusy, emptyList(), emptyList(),
            returnsFile = false, givesClip = false, printsPage = false, asksFile = false, opensAddress = false,
            tap = tapOf(listOf("press", id), id, emptyList(), enabled && !shownBusy, action, null, mayBeEmpty = emptyList()),
            symbol = symbol,
        )
    }

    /** The items a bar press's menu may hold ([IphoneRow.Press.menu]); anything else is refused. */
    private fun menuItems(menu: List<IphoneRow>) {
        require(menu.isNotEmpty()) { "a menu has items" }
        menu.forEachIndexed { i, item ->
            when (item) {
                is IphoneRow.Press -> {
                    require(item.place == IphonePressPlace.LIST && item.barRole == null && item.menu.isEmpty()) { "a menu's press stands in its menu" }
                    require(!item.symbol.isNullOrEmpty()) { "a menu's press has a symbol" }
                    require(item.style != IphonePressStyle.DANGER) { "no danger press in the bar" }
                    require(item.under == null && item.sends.isEmpty() && item.mayBeEmpty.isEmpty()) { "a menu's press has its words alone" }
                    require(!item.returnsFile && !item.givesClip && !item.printsPage && !item.asksFile && !item.opensAddress) { "a menu's press is a plain press" }
                }
                is IphoneRow.Pick -> require(!item.onOff) { "a menu's choice is one of several" }
                is IphoneRow.Gap -> require(i > 0 && i < menu.size - 1 && menu[i - 1] !is IphoneRow.Gap) { "a menu's gap stands between two items" }
                else -> throw IllegalArgumentException("a menu holds presses, choices and gaps")
            }
        }
    }

    /**
     * One of the four presses the top bar draws as their words ([IphoneRow.Press.barRole]): [word] gives its words, its
     * edge, its role and its style; there is no symbol. It is enabled as [press] makes one (only while each of [sends]
     * holds text, and never while busy), drawn busy where [busy] says so or while its run is in flight, and hands its
     * action the texts of [sends] and [mayBeEmpty] as [press] does.
     */
    fun barWords(
        id: String,
        word: IphoneBarWord,
        enabled: Boolean,
        busy: Boolean,
        sends: List<String>,
        mayBeEmpty: List<String>,
        action: (Map<String, String>, IphoneRun) -> Unit,
    ): IphoneRow.Press {
        val shownBusy = busy || running(id)
        return IphoneRow.Press(
            id, IphoneSentences.placeholder(word.words), null, word.style, enabled, shownBusy, sends, mayBeEmpty,
            returnsFile = false, givesClip = false, printsPage = false, asksFile = false, opensAddress = false,
            tap = tapOf(listOf("press", id), id, sends, enabled && !shownBusy, action, null, mayBeEmpty = mayBeEmpty),
            place = word.place,
            symbol = null,
            barRole = word.role,
        )
    }

    /** A press whose tap makes a file to save ([IphoneTap.file]); its [IphoneTap.press] does nothing. */
    fun filePress(id: String, label: IphoneText, style: IphonePressStyle, enabled: Boolean, sends: List<String>, file: (Map<String, String>) -> IphoneFile?): IphoneRow.Press =
        IphoneRow.Press(
            id, label, null, style, enabled, false, sends, emptyList(),
            returnsFile = true, givesClip = false, printsPage = false, asksFile = false, opensAddress = false,
            tap = tapOf(listOf("file", id), id, sends, enabled, null, file),
        )

    /**
     * A press that asks the phone for one file the person chooses ([IphoneRow.Press.asksFile]). [room] is called at each
     * ask of the tap ([IphoneTap.fileRoom]) for the most bytes the phone may read; [action] gets what the phone answered
     * and the run, as a press's action gets the typed texts. Its [IphoneTap.press], [IphoneTap.file] and
     * [IphoneTap.clip] do nothing. It is drawn busy while its run is in flight.
     */
    fun fileAskPress(
        id: String,
        label: IphoneText,
        under: IphoneText?,
        style: IphonePressStyle,
        enabled: Boolean,
        room: () -> Long,
        action: (IphoneAsked, IphoneRun) -> Unit,
    ): IphoneRow.Press {
        val shownBusy = running(id)
        val tap = tapOf(listOf("ask", id), id, emptyList(), enabled && !shownBusy, null, null, room = room, asked = action)
        return IphoneRow.Press(
            id, label, under, style, enabled, shownBusy, emptyList(), emptyList(),
            returnsFile = false, givesClip = false, printsPage = false, asksFile = true, opensAddress = false,
            tap = tap,
        )
    }

    /**
     * A press whose tap gives a text for the clipboard ([IphoneTap.clip]); its [IphoneTap.press] and [IphoneTap.file] do
     * nothing. [text] and [goneAfterMs] are called only at a tap the list built then offers, once each, never at a read;
     * a null or empty [text] gives no clip, and the time is clamped into one second to the clipboard's ceiling.
     */
    fun clipPress(
        id: String,
        label: IphoneText,
        under: IphoneText?,
        style: IphonePressStyle,
        enabled: Boolean,
        goneAfterMs: () -> Long,
        text: () -> String?,
    ): IphoneRow.Press {
        val clip = {
            val made = text()
            if (made.isNullOrEmpty()) null else IphoneClip(made, clipTime(goneAfterMs()))
        }
        return IphoneRow.Press(
            id, label, under, style, enabled, false, emptyList(), emptyList(),
            returnsFile = false, givesClip = true, printsPage = false, asksFile = false, opensAddress = false,
            tap = tapOf(listOf("clip", id), id, emptyList(), enabled, null, null, clip),
        )
    }

    /**
     * A field's copy whose text comes later, through the ask ([IphoneRow.Press.handsClip]): an ordinary press for Swift
     * (it gives no clip at the tap), whose [action] starts a run that ends with [IphoneRun.doneWithClip] on a text and
     * [IphoneRun.done] on nothing. It is drawn busy while its run is in flight, as [press] draws one; it sends no input.
     */
    fun clipRunPress(
        id: String,
        label: IphoneText,
        under: IphoneText?,
        style: IphonePressStyle,
        enabled: Boolean,
        action: (Map<String, String>, IphoneRun) -> Unit,
    ): IphoneRow.Press {
        val shownBusy = running(id)
        return IphoneRow.Press(
            id, label, under, style, enabled, shownBusy, emptyList(), emptyList(),
            returnsFile = false, givesClip = false, printsPage = false, asksFile = false, opensAddress = false,
            tap = tapOf(listOf("press", id), id, emptyList(), enabled && !shownBusy, action, null),
            handsClip = true,
        )
    }

    /**
     * A field whose value is never hidden: [label] over [value], with [clipPress] at its right where there is one
     * ([IphoneRow.Field]). [clipDone]: the clip press is drawn as done; refused without a clip press, and a press that
     * gives no clip at its tap or through its run ([clipRunPress]) is refused as the clip press. [openPress]: the press
     * that opens the address the row shows, to the clip press's left; a press that opens no address, or that gives or
     * hands a clip, is refused as the open press.
     */
    fun field(
        id: String,
        label: IphoneText,
        value: IphoneText,
        mono: Boolean,
        clipPress: IphoneRow.Press? = null,
        clipDone: Boolean = false,
        openPress: IphoneRow.Press? = null,
    ): IphoneRow.Field {
        fieldPresses(null, clipPress, clipDone, openPress)
        return IphoneRow.Field(id, label, value, id + VALUE, mono, false, null, clipPress, clipDone, null, openPress)
    }

    /**
     * A field whose value may be hidden: [shown] null draws [hiddenValue] (the mask where none is given) and nothing else
     * as its value, the row is masked, and a screen reader says [hiddenSpoken] (the sentence for a hidden value where none
     * is given) in place of it ([IphoneRow.Field.spoken]); a text draws that text, the row is not masked, a screen reader
     * reads the text itself, and [hiddenValue] and [hiddenSpoken] change nothing. [eyePress] shows or hides it and must
     * give no clip; the rest is as [field].
     */
    fun secretField(
        id: String,
        label: IphoneText,
        shown: IphoneText?,
        mono: Boolean,
        eyePress: IphoneRow.Press,
        clipPress: IphoneRow.Press? = null,
        clipDone: Boolean = false,
        hiddenValue: IphoneText? = null,
        hiddenSpoken: IphoneText? = null,
    ): IphoneRow.Field {
        fieldPresses(eyePress, clipPress, clipDone)
        if (shown != null) return IphoneRow.Field(id, label, shown, id + VALUE, mono, false, eyePress, clipPress, clipDone, null)
        val value = hiddenValue ?: IphoneText.Plain(IphoneItemRows.MASK)
        val spoken = hiddenSpoken ?: IphoneSentences.placeholder(IphonePlaceholder.ITEM_HIDDEN_VALUE_SPOKEN)
        return IphoneRow.Field(id, label, value, id + VALUE, mono, true, eyePress, clipPress, clipDone, spoken)
    }

    /**
     * An item's one-time code as one row ([IphoneRow.Code.oneTime]): [groups] large and not numbered under [label], the
     * ring's [secondsLeft] of [periodSeconds], the seconds left in words as the page has always written them ("28s") and
     * as a screen reader says them ("28 seconds left", the words of the time left), and [clipPress], drawn as done while
     * [clipDone]. The press must give a clip, as a field's clip press must. [eyePress], where given, is the press that
     * hides the code again ([IphoneRow.Code.eyePress]) and must give no clip, as a field's eye must. The row reads nothing
     * itself: the code comes from the caller.
     */
    fun timedCode(
        id: String,
        label: IphoneText,
        groups: List<String>,
        secondsLeft: Int,
        periodSeconds: Int,
        clipPress: IphoneRow.Press,
        clipDone: Boolean,
        eyePress: IphoneRow.Press? = null,
    ): IphoneRow.Code {
        fieldPresses(eyePress, clipPress, clipDone)
        val seconds = IphoneText.Plain("${secondsLeft}s")
        val spoken = counted(secondsLeft.toLong(), IphonePlaceholder.DEVICE_LINK_TIME_LEFT, IphonePlaceholder.DEVICE_LINK_TIME_LEFT_ONE)
        return IphoneRow.Code(id, label, groups, false, true, true, secondsLeft, periodSeconds, seconds, spoken, clipPress, clipDone, eyePress)
    }

    /**
     * The presses a field may hold: an eye that gives or hands no clip, a clip press that gives one at its tap or hands
     * one through its run, done only with one, and an open press that opens an address and gives or hands no clip, never
     * beside an eye.
     */
    private fun fieldPresses(eyePress: IphoneRow.Press?, clipPress: IphoneRow.Press?, clipDone: Boolean, openPress: IphoneRow.Press? = null) {
        require(!clipDone || clipPress != null)
        require(clipPress == null || clipPress.givesClip || clipPress.handsClip)
        require(eyePress == null || (!eyePress.givesClip && !eyePress.handsClip))
        require(openPress == null || (openPress.opensAddress && !openPress.givesClip && !openPress.handsClip && eyePress == null))
    }

    /**
     * A press whose tap gives a page for the phone's print panel ([IphoneTap.page]); its [IphoneTap.press],
     * [IphoneTap.file] and [IphoneTap.clip] do nothing. [page] is called only at a tap the list built then offers, once,
     * never at a read, and it is the [page] of the list the tap was drawn in, so that what it prints is what that list
     * drew; a fault it throws gives no page.
     */
    fun pagePress(id: String, label: IphoneText, under: IphoneText?, style: IphonePressStyle, enabled: Boolean, page: () -> IphonePrintPage?): IphoneRow.Press =
        IphoneRow.Press(
            id, label, under, style, enabled, false, emptyList(), emptyList(),
            returnsFile = false, givesClip = false, printsPage = true, asksFile = false, opensAddress = false,
            tap = tapOf(listOf("page", id), id, emptyList(), enabled, null, null, page = page),
        )

    /**
     * A press whose tap gives a web address to open ([IphoneTap.address]); its [IphoneTap.press], [IphoneTap.file] and
     * [IphoneTap.clip] do nothing. [address] is called only at a tap the list built then offers, once, never at a read.
     */
    fun addressPress(
        id: String,
        label: IphoneText,
        under: IphoneText?,
        style: IphonePressStyle,
        enabled: Boolean,
        address: () -> String?,
    ): IphoneRow.Press =
        IphoneRow.Press(
            id, label, under, style, enabled, false, emptyList(), emptyList(),
            returnsFile = false, givesClip = false, printsPage = false, asksFile = false, opensAddress = true,
            tap = tapOf(listOf("address", id), id, emptyList(), enabled, null, null, address = address),
        )

    fun back(id: String, label: IphoneText, enabled: Boolean, action: () -> Unit): IphoneRow.Back =
        IphoneRow.Back(id, label, enabled, tapOf(listOf("back", id), id, emptyList(), enabled && !running(id), { _, run -> action(); run.done() }, null))

    /**
     * A sheet's way out, as [back] makes a way back, drawn as its [word] in the top bar ([IphoneRow.Back.barRole]): Cancel at
     * the leading edge or Done at the trailing edge, nothing else.
     */
    fun backWords(id: String, word: IphoneBarWord, enabled: Boolean, action: () -> Unit): IphoneRow.Back {
        require(word == IphoneBarWord.CANCEL || word == IphoneBarWord.DONE) { "a way out is Cancel or Done" }
        val way = back(id, IphoneSentences.placeholder(word.words), enabled, action)
        return IphoneRow.Back(way.id, way.label, way.enabled, way.tap, word.role)
    }

    /** One choice of [group]; its tap chooses it. */
    fun pick(id: String, group: String, label: IphoneText, detail: IphoneText?, enabled: Boolean): IphoneRow.Pick =
        IphoneRow.Pick(id, label, detail, chosen(group) == id, enabled, tapOf(listOf("pick", group, id), id, emptyList(), enabled, { _, run -> choose(group, id); run.done() }, null), false)

    /**
     * One choice of several whose mark is [chosen] as the caller hands it in, for a choice whose state lives outside the
     * form; its tap runs [action] and writes nothing into the form. Where [segments] is given, it is one segment of that
     * segmented choice ([IphoneRow.Pick.segments]), and [detail] must be none.
     */
    fun choice(id: String, label: IphoneText, detail: IphoneText?, chosen: Boolean, enabled: Boolean, segments: String? = null, action: () -> Unit): IphoneRow.Pick =
        IphoneRow.Pick(id, label, detail, chosen, enabled, choiceTap(id, enabled, action), false, segments)

    /**
     * A lone choice that is an on/off by itself ([IphoneRow.Pick.onOff]), on where [on] as the caller hands it in, with no
     * second line. Its tap is that of a [choice] of the same [id]: it runs [action] and writes nothing into the form.
     */
    fun onOff(id: String, label: IphoneText, on: Boolean, enabled: Boolean, action: () -> Unit): IphoneRow.Pick =
        IphoneRow.Pick(id, label, null, on, enabled, choiceTap(id, enabled, action), true)

    private fun choiceTap(id: String, enabled: Boolean, action: () -> Unit): IphoneTap =
        tapOf(listOf("choice", id), id, emptyList(), enabled, { _, run -> action(); run.done() }, null)

    /** A row of [entries] in their order, each made by [entry] for this row's [id]; it may hold none. */
    fun many(id: String, entries: List<IphoneEntry>): IphoneRow.Many = IphoneRow.Many(id, entries)

    /**
     * An entry of the [IphoneRow.Many] of id [row]. Its tap is told apart by [row] and [id], never by its position: it
     * acts as the entry of that id in that row of the list built at the tap, while exactly one entry of that id stands
     * enabled in that row both of the newest list read and of the list built at the tap. One run in flight for each
     * entry of each key: a second tap before [action]'s run ended does nothing. [spoken] is what a screen reader says in
     * place of [detail] where that line holds marks that are not words. [kind], [mark] and [waiting]: what its tile
     * shows, its words at the right, and whether a save of it waits to be sent ([IphoneEntry]).
     */
    fun entry(
        row: String,
        id: String,
        title: IphoneText,
        detail: IphoneText?,
        enabled: Boolean,
        spoken: IphoneText? = null,
        kind: IphoneEntryKind = IphoneEntryKind.NONE,
        mark: IphoneText? = null,
        waiting: Boolean = false,
        action: (IphoneRun) -> Unit,
    ): IphoneEntry {
        val runId = entryRun(row, id)
        val tap = tapOf(listOf("entry", row, id), runId, emptyList(), enabled && !running(runId), { _, run -> action(run) }, null)
        return IphoneEntry(id, title, detail, enabled, row, tap, spoken, kind, mark, waiting)
    }

    /**
     * An entry of the [IphoneRow.Many] of id [row] that only says what it says ([IphoneEntry.acts] false): drawn as
     * enabled, its tap is never offered and does nothing. For a list whose presses still stand as rows of their own
     * after each entry.
     */
    fun shownEntry(
        row: String,
        id: String,
        title: IphoneText,
        detail: IphoneText?,
        kind: IphoneEntryKind = IphoneEntryKind.NONE,
        mark: IphoneText? = null,
    ): IphoneEntry {
        val tap = tapOf(listOf("entry", row, id), entryRun(row, id), emptyList(), false, null, null)
        return IphoneEntry(id, title, detail, true, row, tap, null, kind, mark, false, acts = false)
    }

    /**
     * An entry of the [IphoneRow.Many] of id [row] whose presses are its [menu] ([IphoneEntry.menu]), each made by
     * [menuPress] for this row and this entry's [id]. Its own tap is never offered and does nothing: a tap of the entry
     * opens its menu in Swift. With no press at all it only says what it says ([IphoneEntry.acts] false).
     */
    fun menuEntry(
        row: String,
        id: String,
        title: IphoneText,
        detail: IphoneText?,
        kind: IphoneEntryKind = IphoneEntryKind.NONE,
        mark: IphoneText? = null,
        menu: List<IphoneRow.Press>,
    ): IphoneEntry {
        val tap = tapOf(listOf("entry", row, id), entryRun(row, id), emptyList(), false, null, null)
        return IphoneEntry(id, title, detail, true, row, tap, null, kind, mark, false, acts = menu.isNotEmpty(), menu = menu)
    }

    /**
     * A press of the menu of the entry [entry] of the [IphoneRow.Many] of id [row], of id [id] among that entry's
     * presses, drawn with the destructive role where [danger] ([IphonePressStyle.DANGER]). Its tap is told apart by
     * [row], [entry] and [id], never by where the entry stands: it acts as the press of that id of the menu of the entry
     * of that id in that row of the list built at the tap, while exactly one entry of that id stands in that row, made for
     * it, offering that press enabled, both in the newest list read and in the list built at the tap; drawn in the menu
     * of another entry or another row, it never acts. It sends [sends] and [mayBeEmpty] as a press of the rows does
     * ([press]), and it is drawn busy while its run is in flight.
     */
    fun menuPress(
        row: String,
        entry: String,
        id: String,
        label: IphoneText,
        danger: Boolean,
        enabled: Boolean,
        sends: List<String>,
        mayBeEmpty: List<String> = emptyList(),
        action: (Map<String, String>, IphoneRun) -> Unit,
    ): IphoneRow.Press {
        val runId = menuRun(row, entry, id)
        val shownBusy = running(runId)
        val style = if (danger) IphonePressStyle.DANGER else IphonePressStyle.QUIET
        return IphoneRow.Press(
            id, label, null, style, enabled, shownBusy, sends, mayBeEmpty,
            returnsFile = false, givesClip = false, printsPage = false, asksFile = false, opensAddress = false,
            tap = tapOf(listOf(MENU, row, entry, id), runId, sends, enabled && !shownBusy, action, null, mayBeEmpty = mayBeEmpty),
        )
    }

    fun tickRow(id: String, label: IphoneText, enabled: Boolean): IphoneRow.Tick = IphoneRow.Tick(id, label, ticked(id), enabled, IphoneTickTap(this, key, generation, id))

    /**
     * A tick row whose state starts as [first] until the person ticks or clears it under this form's key; from then on
     * the form holds it ([ticked] reads it so).
     */
    fun tickRow(id: String, label: IphoneText, enabled: Boolean, first: Boolean): IphoneRow.Tick {
        if (id !in ticks) ticks[id] = first
        return IphoneRow.Tick(id, label, ticked(id), enabled, IphoneTickTap(this, key, generation, id))
    }

    /**
     * An input with this form's reset number for [id]; a secret [kind] is never echoed ([IphoneRow.Input.echo]). With a
     * [start], the row gets an [IphoneStartTap] and the form keeps [start] for [id] of the list being built: it is called
     * only at an ask of that tap ([start]), never here. With [lines] the input is of many lines ([IphoneRow.Input.lines])
     * and is made with no eye, no strength and no return key, whatever was asked; a hidden kind is always of one line.
     * [kitText]: a recovery kit's text, or groups of one, typed here ([IphoneRow.Input.kitText]). [inBar]: asked to
     * stand in the page's top bar, which the row grants a search only ([IphoneRow.Input.inBar]). [changed]: what a change
     * of the typed text tells, with nothing of the text ([IphoneRow.Input.changed]).
     */
    fun input(
        id: String,
        label: IphoneText,
        kind: IphoneInputKind,
        mono: Boolean,
        eye: Boolean,
        strength: Boolean,
        echo: Boolean,
        returnKey: String?,
        lines: Boolean = false,
        kitText: Boolean = false,
        kept: IphoneText? = null,
        inBar: Boolean = false,
        changed: (() -> Unit)? = null,
        start: (() -> String?)? = null,
    ): IphoneRow.Input {
        if (start != null) startsMade[id] = start
        val startTap = if (start != null) IphoneStartTap(this, key, generation, id) else null
        val many = lines && kind != IphoneInputKind.PASSWORD && kind != IphoneInputKind.NEW_PASSWORD &&
            kind != IphoneInputKind.MASTER_PASSWORD && kind != IphoneInputKind.NEW_MASTER_PASSWORD
        return IphoneRow.Input(
            id,
            label,
            kind,
            mono,
            eye && !many,
            strength && !many,
            echo,
            resetOf(id),
            if (many) null else returnKey,
            IphoneTextTap(this, key, generation, id),
            startTap,
            many,
            kitText,
            kept,
            inBar,
            changed,
        )
    }

    /** A camera's control; [kitCode]: what it reads is a recovery kit ([IphoneRow.Scan.kitCode]). */
    fun scan(id: String, label: IphoneText, enabled: Boolean, kitCode: Boolean = false, reader: (String) -> Unit): IphoneRow.Scan =
        IphoneRow.Scan(id, label, enabled, IphoneScanRead(this, key, generation, listOf("scan", id), enabled, reader), kitCode)

    /**
     * A tap that holds the form being built on: this form's key and generation, and what the tap is ([offer]). It is
     * offered only once a list read walks its row.
     */
    private fun tapOf(
        offer: List<String>,
        id: String,
        sends: List<String>,
        live: Boolean,
        action: ((Map<String, String>, IphoneRun) -> Unit)?,
        file: ((Map<String, String>) -> IphoneFile?)?,
        clip: (() -> IphoneClip?)? = null,
        mayBeEmpty: List<String> = emptyList(),
        room: (() -> Long)? = null,
        asked: ((IphoneAsked, IphoneRun) -> Unit)? = null,
        page: (() -> IphonePrintPage?)? = null,
        address: (() -> String?)? = null,
    ) = IphoneTap(
        this, key, generation, offer, id, sends, mayBeEmpty, live, action, file, clip,
        room = room, asked = asked, makePage = page, makeAddress = address,
    )

    // ---- the taps ----

    /**
     * A tap built at [of] for [keyOf] may act: since it was built the form has not been dropped ([follow]), no item's page
     * or editor opened or closed ([turned]) and no list read drew another page of the key ([page]); and the screen on
     * show now (where [keyNow] can tell it) is still of that key.
     */
    private fun holds(keyOf: String?, of: Int): Boolean {
        turned()
        return of == generation && keyOf == key && (keyNow == null || keyNow.invoke() == keyOf)
    }

    /**
     * The tap of the list built now that [tap] stands for: the form still holds [tap], exactly one row of the newest list
     * read draws it enabled at the place of [tap]'s own row, and exactly one row of the list the newest build makes at
     * this moment does too. The build runs once for the tap, and only when the newest list read offers it. Where the
     * fresh list no longer offers it, nothing acts and the change is told once, so that the view reads the list again.
     * A build that dropped the form ([follow] of another key) leaves the form holding [tap] no more: nothing acts then,
     * and nothing of the fresh list is used.
     */
    private fun offered(tap: IphoneTap): IphoneTap? = offeredIn(tap)?.first

    /** As [offered], with the fresh list the tap was found in, whose inputs [named] reads. */
    private fun offeredIn(tap: IphoneTap): Pair<IphoneTap, Walked>? {
        if (building > 0) return null
        val at = tap.offer + (tap.place ?: return null)
        if (!holds(tap.key, tap.generation) || offers[at] == null) return null
        val now = fresh() ?: return null
        if (!holds(tap.key, tap.generation)) return null
        val found = now.taps[at] ?: run {
            changed()
            return null
        }
        return found to now
    }

    /**
     * A press acts as the same press of the list built at the tap: its action gets the texts that row [IphoneTap.sends]
     * and [IphoneTap.mayBeEmpty] and no other, and runs only while each of them is an input of that list and each of
     * its sends holds a text it takes ([named]). One run in flight for each press of each key: a second press before
     * the first ended does nothing.
     */
    fun press(tap: IphoneTap, typed: Map<String, String>) {
        val (now, list) = offeredIn(tap) ?: return
        val action = now.action ?: return
        val given = named(now.sends, now.mayBeEmpty, list, typed) ?: return
        val running = now.key to now.id
        if (running in inFlight) return
        inFlight += running
        val run = IphoneRun(this, generation, keyChanges, now.key, now.id)
        changed()
        contained({ run.end(emptyList(), true) }) { action(given, run) }
    }

    /**
     * A pull to sync of a list this form built ([IphoneRefresh.pull]). Where no sync runs ([IphoneTrustModel.syncRuns]),
     * the pull acts as a press of its tap ([press]): it starts its run only where the newest list read offers that tap
     * enabled and the list built at the pull does too, so a pull kept from a list that no longer stands, or made while
     * the run may not start (busy, locked), starts nothing. Then [done] waits for the end of the sync that runs, the one
     * the pull started or the one it found running ([IphoneTrustModel.whenSyncEnds]); at once where none runs. A pull
     * while the form builds, or whose form no longer holds its tap (another screen, the form dropped), starts nothing,
     * waits for nothing, and [done] is called at once. [done] is called once in all.
     */
    fun pull(refresh: IphoneRefresh, done: () -> Unit) {
        val end = model.syncEnd(done)
        val tap = refresh.tap
        if (building > 0 || !holds(tap.key, tap.generation)) return end()
        try {
            if (!model.syncRuns) press(tap, emptyMap())
        } finally {
            model.whenSyncEnds(end)
        }
    }

    fun file(tap: IphoneTap, typed: Map<String, String>): IphoneFile? {
        val (now, list) = offeredIn(tap) ?: return null
        val make = now.makeFile ?: return null
        val given = named(now.sends, now.mayBeEmpty, list, typed) ?: return null
        var made: IphoneFile? = null
        contained({}) { made = make(given) }
        return made
    }

    /** The clip of the same clip press of the list built at the tap, made now, as [offered] says; null for any other tap. */
    fun clip(tap: IphoneTap): IphoneClip? {
        val now = offered(tap) ?: return null
        val make = now.makeClip ?: return null
        var made: IphoneClip? = null
        contained({}) { made = make() }
        return made
    }

    /**
     * The page of a press that prints, made now by the maker of the list [tap] was drawn in, and only where [offered]
     * says the list built at the tap offers the same press; null for any other tap. Nothing of it is kept here.
     */
    fun page(tap: IphoneTap): IphonePrintPage? {
        val now = offered(tap) ?: return null
        if (now.makePage == null) return null
        val make = tap.makePage ?: return null
        var made: IphonePrintPage? = null
        contained({}) { made = make() }
        return made
    }

    /**
     * The address of a press that opens one, made now by the maker of the press tapped (not of the list built at the
     * tap), so that a maker that holds the address it was drawn with answers that address or nothing; only where
     * [offered] says the press is still offered as an address press, and null for any other tap. What the maker answers
     * is handed out only where the one rule for an opened address ([IphoneSiteOpening]) gives it back as it is: never
     * another scheme, a user before the host or a backslash.
     */
    fun address(tap: IphoneTap): String? {
        val now = offered(tap) ?: return null
        if (now.makeAddress == null) return null
        val make = tap.makeAddress ?: return null
        var made: String? = null
        contained({}) { made = make() }
        val address = made ?: return null
        return address.takeIf { (IphoneSiteOpening.of(it) as? IphoneSiteOpen.Address)?.address == it }
    }

    /**
     * The room of the same press that asks a file of the list built at the tap, read now and never below 0; 0 where
     * [offered] says no, for any other tap, while the press's run is in flight, and where the reader throws (said as a
     * press's fault is said).
     */
    fun fileRoom(tap: IphoneTap): Long {
        val now = offered(tap) ?: return 0
        if (now.asked == null || (now.key to now.id) in inFlight) return 0
        return roomOf(now) ?: 0
    }

    /** [IphoneTap.fileChosen]: within the room the action gets the file, past it the bytes are zeroed and it gets their length. */
    fun fileChosen(tap: IphoneTap, name: String, bytes: ByteArray) = answer(tap, bytes) { now ->
        roomOf(now)?.let { room -> if (bytes.size > room) IphoneAsked.TooLarge(bytes.size.toLong()) else IphoneAsked.Read(name, bytes) }
    }

    fun fileTooLarge(tap: IphoneTap, size: Long) = answer(tap, null) { IphoneAsked.TooLarge(size) }

    fun fileNotRead(tap: IphoneTap) = answer(tap, null) { IphoneAsked.NotRead }

    /** The room [tap]'s reader gives now, never below 0; null where it has none or throws (said as a press's fault). */
    private fun roomOf(tap: IphoneTap): Long? {
        val read = tap.room ?: return null
        var room: Long? = null
        contained({}) { room = read().coerceAtLeast(0) }
        return room
    }

    /**
     * The phone's answer to a press that asks a file starts that press's run as [press] starts one: only for the same
     * press of the list built at the tap ([offered]), one run in flight for each press of each key. [make] makes the
     * answer from the fresh tap; null refuses it. [bytes] that start no run, or that the answer does not carry, are
     * overwritten with zeros before this returns or throws, and the form keeps no reference to them once its action was
     * called.
     */
    private fun answer(tap: IphoneTap, bytes: ByteArray?, make: (IphoneTap) -> IphoneAsked?) {
        var handed = false
        try {
            val now = offered(tap) ?: return
            val action = now.asked ?: return
            val running = now.key to now.id
            if (running in inFlight) return
            val asked = make(now) ?: return
            // [make] reads the room, which is screen code and may answer this tap itself: checked again after it.
            if (running in inFlight) return
            if (bytes != null && (asked as? IphoneAsked.Read)?.bytes !== bytes) bytes.fill(0)
            inFlight += running
            val run = IphoneRun(this, generation, keyChanges, now.key, now.id)
            changed()
            handed = true
            contained({ run.end(emptyList(), true) }) { action(asked, run) }
        } finally {
            if (!handed) bytes?.fill(0)
        }
    }

    /**
     * The text the input of [tap] starts with: the reader of [tap]'s id in the newest list read is called now and its
     * answer returned, only while the form holds [tap] ([holds]) and that list draws exactly one input of that id, with a
     * start; otherwise null, and no reader is called. Asked while the form builds, it answers null. A reader that throws
     * is said as a press's fault is said ([tell]) and answers null. The form keeps nothing of the answer.
     */
    fun start(tap: IphoneStartTap): String? {
        if (building > 0) return null
        if (!holds(tap.key, tap.generation)) return null
        val reader = starts[tap.id] ?: return null
        return try {
            reader()
        } catch (t: Throwable) {
            tell(t)
            null
        }
    }

    /** A scan read hands its code to the reader of the same scan of the list built at the read, as [offered] says. */
    fun read(scan: IphoneScanRead, text: String) {
        if (building > 0) return
        val at = scan.offer + (scan.place ?: return)
        if (!holds(scan.key, scan.generation) || scans[at] == null) return
        val fresh = fresh() ?: return
        if (!holds(scan.key, scan.generation)) return
        val now = fresh.scans[at] ?: return changed()
        contained({}) { now.reader(text) }
    }

    /**
     * The run of [id] on [keyOf], of generation [of], begun when the form had followed [keyChangesOf] keys, ended: its
     * press is free. The answer empties the inputs [resetIds] names (their reset number goes up) wherever the key did not
     * change since the run began ([keyChanges]): Swift still holds their text then, also where the [generation] moved
     * for another page of the same key, as an input drawn above every page keeps its id. Where the key changed, Swift
     * forgot that text already and nothing is emptied, even when the key on show is the run's again. A run whose
     * generation moved changes nothing else: a [file] it ended with is told at once that it was not saved, a [clip] is
     * let go, nothing is said, and [changed] is called only when its key is on show (its press is drawn free). Otherwise
     * a [file] waits in the form only while the run may still change it ([runHolds]); it replaces a file that waits not
     * taken, and the number of files ([fileMark]) goes up before the change is told, so that the list read then carries
     * the new number. A [clip] waits the same way ([clipMark]), and only while its page stands; one let go is told nothing
     * and never says copied.
     */
    fun ended(of: Int, keyChangesOf: Int, keyOf: String?, id: String, resetIds: List<String>, file: IphoneFile? = null, clip: IphoneClip? = null) {
        inFlight -= (keyOf to id)
        if (keyChangesOf == keyChanges) spend(resetIds)
        if (of != generation) {
            file?.notSaved()
            clip?.dropped()
            if (keyOf == key) changed()
            return
        }
        // A clip waits only in the form its run began in, while its page stands; it replaces one that waits untaken.
        if (clip != null && runHolds(of, keyOf) && clip.standing()) {
            if (waitingClip !== clip) waitingClip?.dropped()
            waitingClip = clip
            clipSince = model.clipNow()
            clipMark++
        } else {
            clip?.dropped()
        }
        if (file != null && runHolds(of, keyOf)) {
            if (waitingFile !== file) waitingFile?.notSaved()
            waitingFile = file
            fileMark++
        } else {
            file?.notSaved()
        }
        changed()
    }

    /** The inputs [ids] forget their text: their reset number goes up and no echoed text of theirs is kept. */
    private fun spend(ids: List<String>) {
        for (r in ids) {
            resets[r] = resetOf(r) + 1
            echoes -= r
        }
    }

    /**
     * The file that waits, given to a list read at [of] for [keyOf] with the number [markOf] and forgotten in the same
     * call, so that of all the lists read after it began to wait only the first to take it gets it: only while that list
     * was built after the file began to wait, the [generation] of that list still stands (no drop, no item's page or
     * editor opened or closed, no other page of the key read since) and the screen on show is still its key. A
     * second read before the take therefore never leaves the file waiting: the list read first takes it as well as the
     * newer one. A screen on show of another key lets the file go without giving it. Null otherwise, and while the form
     * builds.
     */
    private fun takeFile(of: Int, keyOf: String?, markOf: Int): IphoneFile? {
        if (building > 0 || of != generation || keyOf != key) return null
        if (keyNow != null && keyNow.invoke() != keyOf) {
            waitingFile?.notSaved()
            waitingFile = null
            return null
        }
        if (markOf != fileMark) return null
        val file = waitingFile
        waitingFile = null
        return file
    }

    /** The clip that waits is let go, untaken: it says nothing, ever ([IphoneClip.dropped]). */
    private fun dropClip() {
        waitingClip?.dropped()
        waitingClip = null
    }

    /**
     * The clip that waits may still be given: less than [CLIP_WAIT_MS] went by on the model's clock since it began to
     * wait (a clock that went back gives it no more), and the page or run it was copied on stands.
     */
    private fun clipStands(): Boolean {
        val clip = waitingClip ?: return false
        val waited = model.clipNow() - clipSince
        return waited in 0 until CLIP_WAIT_MS && clip.standing()
    }

    /**
     * The clip that waits, given to a list read at [of] for [keyOf] with the number [markOf] and forgotten in the same
     * call, as [takeFile] gives the waiting file: only while that list was read after the clip began to wait, the form
     * was not dropped since, the screen on show is still its key, and the clip may still be given ([clipStands]). A
     * clip that may not be given, or a screen of another key, lets it go. Once given, its write tells the form's change
     * ([IphoneClip.written]), so that the sign it sets is drawn. Null otherwise, and while the form builds.
     */
    private fun takeClip(of: Int, keyOf: String?, markOf: Int): IphoneClip? {
        if (building > 0 || of != generation || keyOf != key) return null
        if (keyNow != null && keyNow.invoke() != keyOf) {
            dropClip()
            return null
        }
        if (markOf != clipMark || waitingClip == null) return null
        if (!clipStands()) {
            dropClip()
            return null
        }
        val clip = waitingClip ?: return null
        waitingClip = null
        clip.afterWritten = { changed() }
        return clip
    }

    /**
     * The texts of [sends], each from [typed] exactly as typed; null when one of them is no input of [list] (the list
     * built at the tap, never what the tap says), is missing, or holds no text it takes. A secret input takes any text
     * but the empty one, spaces only too, as a password made of spaces is sent as typed; every other input takes no
     * blank text. After them the texts of [mayBeEmpty], each from [typed] exactly as typed, the empty text too;
     * null when one of them is no input of [list] or has no entry in [typed] (the row pressed did not name it). An id that stands in [sends] as well is held to
     * the rule of [sends] alone.
     */
    private fun named(sends: List<String>, mayBeEmpty: List<String>, list: Walked, typed: Map<String, String>): Map<String, String>? {
        val out = LinkedHashMap<String, String>()
        for (id in sends) {
            val secret = list.inputs[id] ?: return null
            val t = typed[id] ?: return null
            if (if (secret) t.isEmpty() else t.isBlank()) return null
            out[id] = t
        }
        for (id in mayBeEmpty) {
            if (id in out) continue
            if (id !in list.inputs) return null
            out[id] = typed[id] ?: return null
        }
        return out
    }

    /**
     * [block] as a plain call of [IphoneActions] runs: a fault is said once above the screen, the lock is said as the
     * lock where the person is, and a cancellation leaves the call. [after] runs first in every case of a throw.
     */
    private inline fun contained(after: () -> Unit, block: () -> Unit) {
        acting++
        try {
            block()
        } catch (t: Throwable) {
            after()
            tell(t)
        } finally {
            acting--
        }
    }

    /** [t], thrown by a tap's call or by a build at a tap: a cancellation leaves, the lock is said as the lock, else a fault. */
    private fun tell(t: Throwable) {
        when {
            t is CancellationException -> throw t
            Overtaken.isLock(t) -> model.sayLockOvertook()
            else -> model.fault(null)
        }
    }

    companion object {
        /** The place of a row drawn straight in the list. */
        private val TOP = listOf("top")

        /** What a field's [IphoneRow.Field.valueId] adds to its id. */
        private const val VALUE = ".value"

        /** What a page mark carries between the screen key and the name its build gave the page ([page]). */
        private const val PAGE_MARK = "/page:"

        /** What the offer of a list's pull to sync starts with ([refresh]), and the place its tap stands at. */
        private const val REFRESH = "refresh"
        private val REFRESH_AT = listOf(REFRESH)

        /** The time after which a copy must be gone, clamped into one second to the clipboard's ceiling. */
        internal fun clipTime(ms: Long): Long = ms.coerceIn(1_000L, ClientPolicyClamps.CLIPBOARD_CLEAR_MAX_SECONDS * 1_000L)

        /** How long a clip a run handed over may wait untaken ([IphoneRowList.takeClip]): one second. */
        internal const val CLIP_WAIT_MS = 1_000L

        /**
         * The name under which the run of the entry [id] of row [row] is kept in flight: the row's length first, so that
         * no two pairs of a row and an entry share one.
         */
        private fun entryRun(row: String, id: String): String = "entry:${row.length}:$row:$id"

        /** What the offer of a press of an entry's menu starts with, and the first part of its place ([menuPress]). */
        private const val MENU = "menu"

        /**
         * The name under which the run of the press [id] of the menu of the entry [entry] of row [row] is kept in flight:
         * the lengths of the row and of the entry first, so that no two of them share one.
         */
        private fun menuRun(row: String, entry: String, id: String): String = "menu:${row.length}:${entry.length}:$row:$entry:$id"

        /**
         * Every row of [rows] with its place: [place] for the rows of [rows] themselves; inside a question of id q, its
         * body at ("body", q) and its answers at ("yes", q) and ("no", q); inside a notice of id n, its controls at
         * ("dismiss", n) and ("action", n); inside a field of id f, its presses at ("eye", f) and ("clip", f); inside a
         * code of id c, its presses at ("eye", c) and ("clip", c); in the menu of a press of id p, its items at ("menu", p).
         * A field's open press stands at ("open", f).
         */
        private fun placed(rows: List<IphoneRow>, place: List<String>, each: (IphoneRow, List<String>) -> Unit) {
            for (r in rows) {
                each(r, place)
                when (r) {
                    is IphoneRow.Ask -> {
                        placed(r.body, listOf("body", r.id), each)
                        each(r.yes, listOf("yes", r.id))
                        each(r.no, listOf("no", r.id))
                    }
                    is IphoneRow.Notice -> {
                        r.dismiss?.let { each(it, listOf("dismiss", r.id)) }
                        r.action?.let { each(it, listOf("action", r.id)) }
                    }
                    is IphoneRow.Field -> {
                        r.eyePress?.let { each(it, listOf("eye", r.id)) }
                        r.openPress?.let { each(it, listOf("open", r.id)) }
                        r.clipPress?.let { each(it, listOf("clip", r.id)) }
                    }
                    is IphoneRow.Code -> {
                        r.eyePress?.let { each(it, listOf("eye", r.id)) }
                        r.clipPress?.let { each(it, listOf("clip", r.id)) }
                    }
                    is IphoneRow.Press -> for (item in r.menu) each(item, listOf("menu", r.id))
                    else -> Unit
                }
            }
        }

        /**
         * Every row of [rows], the rows inside an ask, the presses inside a notice, a field and a code, the presses of
         * each entry's menu (right after its row of entries, entry by entry in the order drawn), and a press's menu too,
         * so that a sweep of ids, texts or presses sees every press Swift can draw.
         */
        fun walk(rows: List<IphoneRow>, each: (IphoneRow) -> Unit) {
            for (r in rows) {
                each(r)
                when (r) {
                    is IphoneRow.Many -> for (e in r.entries) for (p in e.menu) each(p)
                    is IphoneRow.Ask -> {
                        walk(r.body, each)
                        each(r.yes)
                        each(r.no)
                    }
                    is IphoneRow.Notice -> {
                        r.dismiss?.let(each)
                        r.action?.let(each)
                    }
                    is IphoneRow.Field -> {
                        r.eyePress?.let(each)
                        r.openPress?.let(each)
                        r.clipPress?.let(each)
                    }
                    is IphoneRow.Code -> {
                        r.eyePress?.let(each)
                        r.clipPress?.let(each)
                    }
                    is IphoneRow.Press -> r.menu.forEach(each)
                    else -> Unit
                }
            }
        }
    }
}

/**
 * One run of a press: it is in flight until [answered] or [done] is called, or until its action throws. Only the first
 * of these counts. An action that waits changes its form only through its run ([say], [setFlag], [choose]). It holds the
 * form's generation and the number of keys the form had followed ([keyChanges]) at its start.
 */
internal class IphoneRun(
    private val form: IphoneForm,
    private val generation: Int,
    private val keyChanges: Int,
    private val key: String?,
    private val id: String,
) {
    private var over = false

    /**
     * The answer came: the inputs [resetIds] names forget their text (their reset number goes up), unless the form
     * followed another key since the run began ([IphoneForm.ended]).
     */
    fun answered(resetIds: List<String>) = end(resetIds, false)

    /** The run ended with nothing to forget. */
    fun done() = end(emptyList(), false)

    /**
     * The run ended as [done] does, and hands its form [file] to wait for the next list ([IphoneRowList.takeFile]). The
     * file is held only where this is the run's first end, its form's generation has not moved since it began and the
     * screen on show is still its key; otherwise it is held nowhere and is told at once that it was not saved
     * ([IphoneFile.notSaved]), as is a waiting file the form lets go before a list took it.
     */
    fun doneWithFile(file: IphoneFile) = end(emptyList(), false, file)

    /**
     * The run ended as [done] does, and hands its form [clip] to wait for the next list ([IphoneRowList.takeClip]), as
     * [doneWithFile] hands a file: held only where this is the run's first end, its form was not dropped since it began,
     * the screen on show is still its key and the clip's page stands; otherwise it is let go at once and says nothing.
     */
    fun doneWithClip(clip: IphoneClip) = end(emptyList(), false, null, clip)

    /*
     * What an awaited action changes of its form, after its wait as well as inside its own call: each acts only while
     * the run has not ended, its form's generation has not moved since it began and the screen on show is still its key; otherwise
     * it does nothing and tells nothing. A change made is told once as a change of the form, like a tap's.
     */

    /** Say [line] above the screen (null takes the line away), as [IphoneForm.say] does inside a tap. */
    fun say(line: IphoneText?) {
        if (!over) form.runLine(generation, key, line)
    }

    /** Set or clear the flag [name], as [IphoneForm.setFlag] does inside a tap. */
    fun setFlag(name: String, on: Boolean) {
        if (!over) form.runFlag(generation, key, name, on)
    }

    /** Choose [id] in [group], as [IphoneForm.choose] does inside a tap. */
    fun choose(group: String, id: String) {
        if (!over) form.runPick(generation, key, group, id)
    }

    /** Set the tick [id] on or off, as a tap of its row would ([IphoneForm.ticked] reads it so). */
    fun tick(id: String, on: Boolean) {
        if (!over) form.runTick(generation, key, id, on)
    }

    internal fun end(resetIds: List<String>, thrown: Boolean, file: IphoneFile? = null, clip: IphoneClip? = null) {
        if (over) {
            // A file or a clip handed after the run's first end is held nowhere: it is let go at once.
            file?.notSaved()
            clip?.dropped()
            return
        }
        over = true
        // A run that threw spends nothing: the typed text stays, as on the phone after a fault that was contained.
        form.ended(generation, keyChanges, key, id, if (thrown) emptyList() else resetIds, file, clip)
    }
}

/**
 * The four presses the top bar may draw as their words ([IphoneForm.barWords]), each with its existing [words], its
 * [place], its [role] and its [style]: Cancel at the leading edge; Save and Done at the trailing edge, confirming; Edit at
 * the trailing edge, in the regular weight. No other press is drawn in the bar without a symbol.
 */
internal enum class IphoneBarWord(val words: IphonePlaceholder, val place: IphonePressPlace, val role: IphoneBarRole, val style: IphonePressStyle) {
    CANCEL(IphonePlaceholder.ITEM_CANCEL, IphonePressPlace.BAR_LEADING, IphoneBarRole.CANCEL, IphonePressStyle.QUIET),
    SAVE(IphonePlaceholder.ITEM_SAVE, IphonePressPlace.BAR_TRAILING, IphoneBarRole.CONFIRM, IphonePressStyle.MAIN),
    DONE(IphonePlaceholder.DONE, IphonePressPlace.BAR_TRAILING, IphoneBarRole.CONFIRM, IphonePressStyle.MAIN),
    EDIT(IphonePlaceholder.ITEM_EDIT_BUTTON, IphonePressPlace.BAR_TRAILING, IphoneBarRole.PRIMARY, IphonePressStyle.SECOND),
}

/**
 * The sheets a page is drawn in, each with the [key] its list carries ([IphoneForm.sheet], [IphoneRowList.sheet]):
 * Settings, with every page opened inside it; an item's editor; a new item's editor. A build names its sheet only as one
 * of these, so the tests that walk every sheet's base walk each of them.
 */
internal enum class IphoneSheet(val key: String) {
    SETTINGS("settings"),
    EDIT("item.edit"),
    NEW("item.new"),
}
