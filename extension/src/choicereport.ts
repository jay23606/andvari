/**
 * A payment provider's frame and the card field the person chose in it (content.ts): when the choice is taken, and how
 * it reaches the worker. Kept apart from the content script so its rules run under test.
 *
 * Told for sure: a report counts the choice as told only once the worker answered ok. A report that failed (the
 * worker was starting, the message was lost, the answer was not ok, or no answer came within
 * [CHOICE_REPORT_ANSWER_LIMIT_MS]) is sent again, a bounded number of times, each wait twice the one before, and only
 * while the choice is young ([CHOICE_REPORT_WINDOW_MS], well within the two minutes a choice stands). A choice past
 * that limit is never told as new. Only the frame's own choice is ever told: a frame the person never chose in has
 * nothing to send again, and the worker still takes a choice only from the frame that reports it.
 *
 * Taken only where the person can see it: the person's activation is required at the press, and the field must pass
 * the fill's visibility rules and show in the top-level viewport. A field the first look found out of the viewport
 * (the on-screen keyboard rising, the page scrolling to the field) stays watched by the same look, the viewport's own
 * answers, for at most [SECOND_VIEW_LIMIT_MS]: in a frame of another site that look is the one thing that hears the
 * keyboard and the top page's scroll, so the second look comes when the field shows, not after a fixed wait. When it
 * shows, every rule is asked again; one that does not show in time, or that is covered meanwhile, is not taken. A
 * field the first look found in the viewport but not visible (covered, faded, under an overlay) is never looked at
 * again: a page that uncovers it after the tap does not make it the choice. Only a browser with IntersectionObserver
 * v2 (Chrome) tells covered from out of view; elsewhere (Firefox, Safari) every field that does not show at the tap is
 * taken as out of view and looked at again, and the fill's own rules (seen) are what keep a covered one out. A first
 * answer that comes after [FIRST_VIEW_LIMIT_MS] (a page still loading can hold it back) is still heard by the same look
 * while the person's choice stands, up to [LATE_VIEW_LIMIT_MS] after the take began: only "shown" takes the field
 * then, every rule asked again, and the late look ends at once when the person moves on ([endLateLooks]). Whatever
 * the look, the field must still hold focus in a frame that still has focus.
 */
import { CHOICE_TTL_MS } from "./cardrelease.ts";

/** How many reports may tell one choice as new, the first one included. */
export const CHOICE_REPORT_TRIES = 6;
/** The wait before the first report is sent again; each later wait is twice the one before (250 ms to 4 s, 7.75 s in all). */
export const CHOICE_REPORT_FIRST_WAIT_MS = 250;
/** How long after the choice a report may still tell it as new. */
export const CHOICE_REPORT_WINDOW_MS = 10_000;

/** How long a report that told a choice waits for the worker's answer before it counts as unanswered. */
export const CHOICE_REPORT_ANSWER_LIMIT_MS = 2000;

/** How long the top-level viewport may take to give its first answer about the chosen field. */
export const FIRST_VIEW_LIMIT_MS = 1500;
/** How long a field out of the viewport at the first answer is watched for an answer that it shows. */
export const SECOND_VIEW_LIMIT_MS = 3000;
/** How long after the take began a first answer that came after [FIRST_VIEW_LIMIT_MS] may still take the field. */
export const LATE_VIEW_LIMIT_MS = 5000;

/**
 * The words for the step a choice reached, as it reaches each one: the person's activation was missing; the field
 * no longer held focus in a focused frame; the viewport gave no first answer in time; it answered covered, out of
 * view, or shown; the fill's rules did not see the field; the field was chosen; the worker answered ok to the report
 * that told it; or the report went unanswered. Only the UI-test build writes them anywhere (content.ts); every other
 * build sets no writer, and noting a word then does nothing.
 */
export const TAKE_WORDS = ["noactivation", "nofocus", "unknown", "covered", "away", "shown", "unseen", "chosen", "reported", "unanswered"] as const;
export type TakeWord = (typeof TAKE_WORDS)[number];

let takeWriter: ((word: TakeWord) => void) | null = null;

/** Sets where the words go ([TAKE_WORDS]), or none. */
export function noteTakeWith(writer: ((word: TakeWord) => void) | null): void {
  takeWriter = writer;
}

/** Notes the step a choice reached, when a writer is set. */
export function noteTake(word: TakeWord): void {
  takeWriter?.(word);
}

export interface Timers {
  later(fn: () => void, ms: number): unknown;
  cancel(handle: unknown): void;
  /** The time in ms on the clock the timers run by; performance.now() when not given. A timer can run late (a busy page
   *  holds it back), so a limit counted from a fixed moment is read on this clock, not left to a timer alone. */
  now?(): number;
}

/** The worker's answer to a report, or undefined when the send failed. */
export type ReportAnswer = { ok: boolean } | undefined;

/**
 * Whether each report of a frame tells its current choice as new, and when to send the report again. A choice is
 * named by the frame's sequence number for it (1 and up) and when it was made, on the clock [now] reads.
 */
export class ChoiceReport {
  /** The newest choice the worker answered ok to. */
  private told = 0;
  /** The newest choice given up on: past its limit, or out of tries. */
  private given = 0;
  /** The choice being told, how many reports told it, and whether one of them waits for its answer. */
  private seq = 0;
  private at = 0;
  private tries = 0;
  private inFlight = false;
  /** Counts the reports that told a choice, so a wait for an answer ends only the report it was started for. */
  private sends = 0;

  private readonly deps: { now(): number; later(fn: () => void, ms: number): unknown; resend(): void };

  constructor(deps: { now(): number; later(fn: () => void, ms: number): unknown; resend(): void }) {
    this.deps = deps;
  }

  /**
   * Whether the report about to go tells choice [seq], made at [at], as new. When it does, the caller hands the
   * worker's answer to [answered]. While one report of the choice waits for its answer, the others do not tell it.
   */
  carry(seq: number, at: number): boolean {
    if (seq <= 0 || seq <= this.told || seq <= this.given) return false;
    if (seq !== this.seq) {
      this.seq = seq;
      this.at = at;
      this.tries = 0;
      this.inFlight = false;
    }
    if (this.inFlight) return false;
    if (!this.young() || this.tries >= CHOICE_REPORT_TRIES) {
      this.given = seq;
      return false;
    }
    this.tries++;
    this.inFlight = true;
    // A send whose promise never settles would hold the choice in flight for good: past the limit it counts as
    // unanswered, and the choice is sent again as after a failed send.
    const send = ++this.sends;
    this.deps.later(() => {
      if (send === this.sends && this.inFlight && seq === this.seq) this.answered(seq, undefined);
    }, CHOICE_REPORT_ANSWER_LIMIT_MS);
    return true;
  }

  /**
   * The worker's answer to the report that told choice [seq]. Anything but ok sends the report again, later. An ok
   * counts even when it comes after its wait ran out; anything else then is not heard (the retry is already set).
   */
  answered(seq: number, answer: ReportAnswer): void {
    if (seq !== this.seq || seq <= this.told) return; // a newer choice took over
    if (answer?.ok === true) {
      this.inFlight = false;
      this.told = seq;
      noteTake("reported");
      return;
    }
    if (!this.inFlight) return;
    this.inFlight = false;
    noteTake("unanswered");
    if (this.tries >= CHOICE_REPORT_TRIES || !this.young()) {
      this.given = Math.max(this.given, seq);
      return;
    }
    const wait = CHOICE_REPORT_FIRST_WAIT_MS * 2 ** (this.tries - 1);
    this.deps.later(() => {
      if (seq !== this.seq || this.inFlight || seq <= this.told || seq <= this.given) return;
      if (!this.young()) {
        this.given = seq;
        return;
      }
      this.deps.resend();
    }, wait);
  }

  private young(): boolean {
    const age = this.deps.now() - this.at;
    return age >= 0 && age < CHOICE_REPORT_WINDOW_MS && age < CHOICE_TTL_MS;
  }
}

/**
 * The top-level viewport's answer about a field: it shows there; it is in the viewport but not visible (covered,
 * faded, under an overlay); it is out of the viewport, wholly or for more than half of it; or no answer came in time.
 */
export type FieldView = "shown" | "covered" | "away" | "unknown";

/** What an IntersectionObserver entry says of the field; [isVisible] is there only with IntersectionObserver v2. */
export interface ViewEntry {
  isIntersecting: boolean;
  intersectionRatio: number;
  isVisible?: boolean;
}

/**
 * The viewport's answer from one entry. [v2]: the browser has IntersectionObserver v2, so an entry in the viewport that
 * is not visible is covered. Without it a covered field cannot be told apart, and whatever does not show is out of view.
 * Shown is exactly what the fill requires: in the viewport, at least half of it, and visible where the browser tells.
 */
export function fieldViewOf(e: ViewEntry, v2: boolean): FieldView {
  if (!e.isIntersecting) return "away";
  if (v2 && e.isVisible !== true) return "covered";
  return e.intersectionRatio >= 0.5 ? "shown" : "away";
}

/** Whether the field the person put focus in still holds: no fill running, in the document, the focused element of its
 *  frame, and the frame itself has focus (a tap in another frame takes it, though the field stays this frame's focus). */
export function fieldHolds(s: { filling: boolean; connected: boolean; frameFocused: boolean; focused: boolean }): boolean {
  const holds = !s.filling && s.connected && s.frameFocused && s.focused;
  if (!holds) noteTake("nofocus");
  return holds;
}

/** How a frame looks at the field the person put focus in. */
export interface FieldLook {
  /** It passes the fill's visibility rules now. */
  seen(): boolean;
  /** Starts watching the top-level viewport's answers about the field ([FieldView]), each one as it comes, the first
   *  included; returns the function that stops the watch. */
  observe(heard: (view: FieldView) => void): () => void;
  /** It still holds ([fieldHolds]). */
  still(): boolean;
}

/** For each take in progress, what ends its late look ([endLateLooks]). */
const lateLooks: (() => void)[] = [];

/**
 * The person moved on: focus left the field or its frame, they typed, another take began or a field was chosen, a fill
 * request reached the frame, the choice was let go, or the page went or changed its route. No take in progress is then
 * taken by a late first answer: one waiting for it ends now, not taken, its watch closed; one still at its first look
 * ends at [FIRST_VIEW_LIMIT_MS] if no answer came by then. Answers that come in time are heard as before.
 */
export function endLateLooks(): void {
  for (const end of [...lateLooks]) end();
}

/**
 * Whether the field is taken as the person's choice: [activated] (the page held the person's activation at the press),
 * it passes the fill's rules, and the top-level viewport shows it at its first answer, or, when that answer found it
 * out of the viewport, at the first later answer that it shows, within [SECOND_VIEW_LIMIT_MS]; then the fill's rules
 * are asked again. A field covered at the first answer is not taken; nor one covered while it is watched, nor one that
 * does not show in time. One watch serves the whole take, and it is stopped however it ends.
 *
 * No first answer within [FIRST_VIEW_LIMIT_MS] is noted as before ("unknown"). The take then ends there, not taken,
 * unless the person's choice still stands: the field still holds, and nothing ended the take's late look since it
 * began ([endLateLooks]; a take that begins ends the late look of every one before it). While it stands, the same
 * watch waits for that first answer until [LATE_VIEW_LIMIT_MS] after the take began: "shown" takes the field when it
 * still holds and passes the fill's rules, asked again then; any other answer ends the take, not taken. That limit is
 * read on the timers' clock ([Timers.now]), so a timer the page held back does not stretch it: a first look that ends
 * late leaves only what is left of it, none when nothing is, and an answer heard once it has passed is not taken.
 */
export function choiceTaken(activated: boolean, look: FieldLook, timers: Timers): Promise<boolean> {
  // A take begins: the person chose again, so no take before it is taken late.
  endLateLooks();
  // The late look's limit counts from here.
  const now = (): number => timers.now?.() ?? performance.now();
  const began = now();
  if (!activated) {
    noteTake("noactivation");
    return Promise.resolve(false);
  }
  const seen = (): boolean => {
    const ok = look.seen();
    if (!ok) noteTake("unseen");
    return ok;
  };
  if (!seen()) return Promise.resolve(false);
  return new Promise((resolve) => {
    let phase: "first" | "away" | "late" | "done" = "first";
    let stop: (() => void) | null = null;
    let timer: unknown = null;
    /** The person's choice still stands for a late answer: nothing ended this take's late look since it began. */
    let stands = true;
    const ended = (): boolean => phase === "done";
    const end = (taken: boolean): void => {
      if (phase === "done") return;
      phase = "done";
      const at = lateLooks.indexOf(movedOn);
      if (at >= 0) lateLooks.splice(at, 1);
      timers.cancel(timer);
      stop?.();
      resolve(taken);
    };
    const movedOn = (): void => {
      stands = false;
      if (phase === "late") end(false);
    };
    lateLooks.push(movedOn);
    const heard = (view: FieldView): void => {
      if (phase !== "done") noteTake(view);
      if (phase === "first") {
        if (view === "shown") return end(look.still());
        if (view !== "away" || !look.still()) return end(false);
        phase = "away";
        timers.cancel(timer);
        timer = timers.later(() => end(false), SECOND_VIEW_LIMIT_MS);
        return;
      }
      if (phase === "late") {
        // The first answer, late: only "shown" takes the field, held to the same rules as at the second look, and only
        // within the limit by the clock, as the timer that ends the late look can run late itself.
        if (view !== "shown" || now() - began >= LATE_VIEW_LIMIT_MS) return end(false);
        return end(look.still() && seen() && look.still());
      }
      if (phase !== "away") return;
      if (view === "covered") return end(false);
      if (view !== "shown") return;
      end(look.still() && seen() && look.still());
    };
    timer = timers.later(() => {
      noteTake("unknown");
      // No first answer in time. While the person's choice stands, the same watch waits on for one, up to the cap,
      // counted from the take's start: this timer itself can run late, and the late look gets only what is left.
      const left = LATE_VIEW_LIMIT_MS - (now() - began);
      if (!stands || !look.still() || left <= 0) return end(false);
      phase = "late";
      timer = timers.later(() => end(false), left);
    }, FIRST_VIEW_LIMIT_MS);
    const close = look.observe(heard);
    if (ended()) close(); // it ended while the watch was starting
    else stop = close;
  });
}
