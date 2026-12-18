// node --test. A card field the person chose in a payment provider's frame reaches the worker for sure, and is never
// taken where the person cannot see it. The choice counts as told only once the worker answered ok; a report that
// failed (the worker starting, a message lost) is sent again, a bounded number of times, backing off, and only while
// the choice is young; a choice past that limit is never told as new, and a report whose answer never comes counts as
// unanswered after a bounded wait. A field out of the top-level viewport at the tap (the on-screen keyboard rising,
// the page scrolling to the field) stays watched, by the viewport's own answers, until it shows or a bounded limit
// passes: a frame of another site hears nothing else of those moves. A field that was in the viewport but covered,
// faded or under an overlay is not looked at again. A field that does not show in time, that the page covers, or whose
// frame the person left meanwhile, is not chosen. The worker side, with the real background.ts, is in
// choicereport.harness.test.ts.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { CHOICE_TTL_MS } from "./cardrelease.ts";
import * as choice from "./choicereport.ts";
import {
  CHOICE_REPORT_ANSWER_LIMIT_MS,
  CHOICE_REPORT_FIRST_WAIT_MS,
  CHOICE_REPORT_TRIES,
  CHOICE_REPORT_WINDOW_MS,
  FIRST_VIEW_LIMIT_MS,
  SECOND_VIEW_LIMIT_MS,
  choiceTaken,
  type FieldLook,
  type FieldView,
} from "./choicereport.ts";
import { Clock, Frame, settle, type Answer, type Report } from "./testing/choiceframe.ts";

const content = readFileSync(new URL("./content.ts", import.meta.url), "utf8");

/** A worker that takes each report it receives; [down] makes a send fail before it gets there. */
class Worker {
  down = 0;
  heard: Report[] = [];
  link = async (r: Report): Promise<Answer> => {
    if (this.down > 0) {
      this.down--;
      throw new Error("Could not establish connection. Receiving end does not exist.");
    }
    this.heard.push(r);
    return { ok: true };
  };
  get choices(): number {
    return this.heard.filter((r) => r.choseNow && r.anchor !== null).length;
  }
}

test("a report of a choice that fails once is sent again, and the choice arrives once", async () => {
  const clock = new Clock();
  const worker = new Worker();
  worker.down = 1;
  const frame = new Frame(clock, worker.link);
  frame.choose();
  await settle();
  assert.equal(worker.choices, 0, "the first send failed");
  await clock.pass(CHOICE_REPORT_FIRST_WAIT_MS);
  assert.equal(worker.choices, 1, "sent again after a short wait, and it arrived");
  // Later reports of the frame (a rescan, a page change) no longer tell it as new, and nothing more is sent.
  frame.send();
  frame.send();
  await clock.pass(CHOICE_REPORT_WINDOW_MS * 2);
  await settle();
  assert.equal(worker.choices, 1, "the choice arrived once");
  assert.equal(worker.heard.length, 3);
  assert.equal(clock.pending(), 0, "no retry is left waiting");
});

test("an answer that is not ok is no answer: the choice is sent again", async () => {
  const clock = new Clock();
  let calls = 0;
  const heard: Report[] = [];
  const frame = new Frame(clock, async (r) => {
    heard.push(r);
    return { ok: ++calls > 1 };
  });
  frame.choose();
  await clock.pass(CHOICE_REPORT_FIRST_WAIT_MS);
  assert.deepEqual(heard.map((r) => r.choseNow), [true, true]);
  frame.send();
  await settle();
  assert.deepEqual(heard.map((r) => r.choseNow), [true, true, false], "told as new until the worker answered ok, then not");
});

test("a report that a rescan makes while the choice is in flight does not tell it a second time", async () => {
  const clock = new Clock();
  const heard: Report[] = [];
  let release: (a: Answer) => void = () => {};
  const frame = new Frame(clock, (r) => {
    heard.push(r);
    return heard.length === 1 ? new Promise<Answer>((res) => (release = res)) : Promise.resolve({ ok: true });
  });
  frame.choose();
  frame.send(); // the worker's rescan, while the first report has no answer yet
  await settle();
  release({ ok: true });
  await clock.pass(CHOICE_REPORT_WINDOW_MS);
  assert.deepEqual(heard.map((r) => r.choseNow), [true, false]);
});

test("a worker that starts cold while the frame reports gets the choice", async () => {
  const clock = new Clock();
  const worker = new Worker();
  worker.down = 3; // the browser is starting the worker: three sends find no receiving end
  const frame = new Frame(clock, worker.link);
  frame.choose();
  await clock.pass(CHOICE_REPORT_WINDOW_MS);
  assert.equal(worker.choices, 1, "the choice arrived once the worker was up");
  const told = frame.sent.filter((s) => s.choseNow);
  assert.equal(told.length, 4);
  // Backing off: each wait at least as long as the one before.
  const waits = told.slice(1).map((s, i) => s.at - told[i]!.at);
  assert.deepEqual(waits, [...waits].sort((a, b) => a - b));
  assert.ok(waits[0]! >= CHOICE_REPORT_FIRST_WAIT_MS);
});

test("sends are bounded: a worker that never answers gets the choice a bounded number of times, all while it is young", async () => {
  const clock = new Clock();
  const worker = new Worker();
  worker.down = Number.MAX_SAFE_INTEGER;
  const frame = new Frame(clock, worker.link);
  frame.choose();
  await clock.pass(CHOICE_TTL_MS * 2);
  const told = frame.sent.filter((s) => s.choseNow);
  assert.equal(told.length, CHOICE_REPORT_TRIES);
  assert.ok(told.every((s) => s.at - frame.at < CHOICE_REPORT_WINDOW_MS), "every one within the limit");
  assert.equal(clock.pending(), 0, "and then it stops");
  // A report after that (the popup's rescan) does not tell it as new either, even with the worker back.
  worker.down = 0;
  frame.send();
  await settle();
  assert.equal(worker.choices, 0, "a choice past its limit is never sent as new");
  assert.ok(CHOICE_REPORT_WINDOW_MS < CHOICE_TTL_MS, "the limit lies well within the choice's own life");
});

test("a choice older than its limit is not sent again, even when the frame's timers ran late", async () => {
  const clock = new Clock();
  const worker = new Worker();
  worker.down = 1;
  const frame = new Frame(clock, worker.link);
  frame.choose();
  await settle();
  // The frame's timers did not run (a frame in the background is throttled) until the choice is past its limit.
  clock.t += CHOICE_REPORT_WINDOW_MS;
  await clock.pass(0);
  frame.send();
  await settle();
  assert.equal(worker.choices, 0, "neither the late retry nor a later report tells it as new");
  assert.ok(worker.heard.every((r) => !r.choseNow));
});

test("a newer choice of the frame is told on its own; an answer to the older one does not count for it", async () => {
  const clock = new Clock();
  const heard: Report[] = [];
  let release: (a: Answer) => void = () => {};
  const frame = new Frame(clock, (r) => {
    heard.push(r);
    return heard.length === 1 ? new Promise<Answer>((res) => (release = res)) : Promise.resolve(undefined);
  });
  frame.choose(); // its report hangs
  frame.choose(); // a new choice: its report fails
  await settle();
  release({ ok: true }); // the older report's answer comes late
  await clock.pass(CHOICE_REPORT_FIRST_WAIT_MS);
  assert.deepEqual(heard.map((r) => r.choseNow), [true, true, true], "the newer one is sent again: the older answer did not count");
});

test("a frame never tapped never tells a choice, however often it reports", async () => {
  const clock = new Clock();
  const worker = new Worker();
  worker.down = 2;
  const frame = new Frame(clock, worker.link);
  for (let i = 0; i < 5; i++) frame.send();
  await clock.pass(CHOICE_REPORT_WINDOW_MS);
  assert.equal(worker.choices, 0);
  assert.ok(frame.sent.every((s) => !s.choseNow));
  assert.equal(clock.pending(), 0, "nothing to retry");
});

test("a report whose answer never comes counts as unanswered after a bounded wait, and the choice is sent again", async () => {
  const clock = new Clock();
  const heard: Report[] = [];
  const frame = new Frame(clock, (r) => {
    heard.push(r);
    // The first send never settles (a message the browser neither delivers nor fails); the next one is answered.
    return heard.length === 1 ? new Promise<Answer>(() => {}) : Promise.resolve({ ok: true });
  });
  frame.choose();
  await clock.pass(CHOICE_REPORT_ANSWER_LIMIT_MS - 1);
  frame.send(); // a rescan while the first report still waits
  await settle();
  assert.deepEqual(heard.map((r) => r.choseNow), [true, false], "not told twice while the answer may still come");
  await clock.pass(1 + CHOICE_REPORT_FIRST_WAIT_MS);
  assert.deepEqual(heard.map((r) => r.choseNow), [true, false, true], "told again once the wait for the answer ran out");
  frame.send();
  await clock.pass(CHOICE_REPORT_WINDOW_MS);
  assert.deepEqual(heard.map((r) => r.choseNow), [true, false, true, false], "and no more once the worker answered ok");
  assert.equal(clock.pending(), 0, "nothing left waiting");
  assert.ok(CHOICE_REPORT_ANSWER_LIMIT_MS > 0 && CHOICE_REPORT_ANSWER_LIMIT_MS < CHOICE_REPORT_WINDOW_MS);
});

test("an answer that comes after its wait ran out still counts when it is ok, and nothing more is sent", async () => {
  const clock = new Clock();
  const heard: Report[] = [];
  let release: (a: Answer) => void = () => {};
  const frame = new Frame(clock, (r) => {
    heard.push(r);
    return heard.length === 1 ? new Promise<Answer>((res) => (release = res)) : new Promise<Answer>(() => {});
  });
  frame.choose();
  await clock.pass(CHOICE_REPORT_ANSWER_LIMIT_MS + CHOICE_REPORT_FIRST_WAIT_MS);
  assert.deepEqual(heard.map((r) => r.choseNow), [true, true]);
  release({ ok: true }); // the first report's answer, late
  await clock.pass(CHOICE_REPORT_WINDOW_MS);
  frame.send();
  await settle();
  assert.deepEqual(heard.map((r) => r.choseNow), [true, true, false], "the worker has it: no further report tells it");
});

// ---- whether the chosen field is taken: the top-level viewport's answers, watched until the field shows ----

/**
 * A field as the frame sees it, on a clock the test moves: whether it passes the fill's visibility rules, the top-level
 * viewport's answers and when each comes (as an IntersectionObserver from inside the frame gives them; nothing else of
 * the viewport is heard, as in a frame of another site), and whether it still holds focus.
 */
function field(answers: [number, FieldView][], opts: { seen?: boolean[]; still?: () => boolean } = {}) {
  const clock = new Clock();
  const asked: string[] = [];
  const seen = opts.seen ?? [true];
  let seenAt = 0;
  let open = 0;
  let watches = 0;
  let endedAt = -1;
  const look: FieldLook = {
    seen: (): boolean => {
      asked.push("seen");
      return seen[Math.min(seenAt++, seen.length - 1)]!;
    },
    observe: (heard) => {
      watches++;
      open++;
      let closed = false;
      for (const [at, view] of answers) {
        clock.later(() => {
          if (closed) return;
          asked.push(view);
          heard(view);
        }, at);
      }
      return () => {
        if (closed) return;
        closed = true;
        open--;
      };
    },
    still: opts.still ?? ((): boolean => true),
  };
  return {
    clock,
    asked,
    /** Watches opened, and those not closed yet. */
    watches: (): number => watches,
    open: (): number => open,
    endedAt: (): number => endedAt,
    /** Takes the choice, with the clock run well past every limit. */
    async take(activated = true): Promise<boolean> {
      let taken: boolean | undefined;
      void choiceTaken(activated, look, clock).then((t) => {
        taken = t;
        endedAt = clock.t;
      });
      await clock.pass(FIRST_VIEW_LIMIT_MS + SECOND_VIEW_LIMIT_MS + 5000);
      assert.notEqual(taken, undefined, "the take ended");
      return taken!;
    },
  };
}

test("a field out of the viewport at the tap, shown 1 to 2 s later with no move of the viewport heard, is chosen", async () => {
  for (const later of [1000, 1500, 2000]) {
    const f = field([[50, "away"], [50 + later, "shown"]]);
    assert.equal(await f.take(), true, `shown ${later} ms after`);
    assert.equal(f.endedAt(), 50 + later, "taken when the viewport said shown, not after a fixed wait");
    assert.deepEqual(f.asked, ["seen", "away", "shown", "seen"], "the fill's rules asked again at the second look");
    assert.equal(f.watches(), 1, "one watch, kept open from the first answer to the second");
    assert.equal(f.open(), 0, "and closed at the end");
  }
});

test("a field out of the viewport at the tap that does not show within the limit is not chosen", async () => {
  const f = field([[50, "away"], [400, "away"], [50 + SECOND_VIEW_LIMIT_MS + 100, "shown"]]);
  assert.equal(await f.take(), false);
  assert.equal(f.endedAt(), 50 + SECOND_VIEW_LIMIT_MS, "ended by the limit");
  assert.ok(!f.asked.includes("shown"), "an answer after the limit is not heard");
  assert.equal(f.open(), 0, "the watch is closed");
});

test("a field out of the viewport at the tap and covered while it is watched is not chosen, at once", async () => {
  const f = field([[50, "away"], [800, "covered"], [1200, "shown"]]);
  assert.equal(await f.take(), false);
  assert.equal(f.endedAt(), 800, "ended by the covered answer");
  assert.ok(!f.asked.includes("shown"));
  assert.equal(f.open(), 0);
});

test("a field in the viewport but covered at the tap is not looked at again, and stays not chosen when the page uncovers it", async () => {
  const f = field([[50, "covered"], [500, "shown"]]);
  assert.equal(await f.take(), false);
  assert.deepEqual(f.asked, ["seen", "covered"], "no second look");
  assert.equal(f.endedAt(), 50);
  assert.equal(f.open(), 0);
});

test("a field the viewport gave no answer about at the tap, that no longer holds focus then, is not looked at again", async () => {
  const f = field([[FIRST_VIEW_LIMIT_MS + 100, "shown"]], { still: () => false });
  assert.equal(await f.take(), false);
  assert.equal(f.endedAt(), FIRST_VIEW_LIMIT_MS);
  assert.deepEqual(f.asked, ["seen"]);
  assert.equal(f.open(), 0);
});

test("a field shown at the first look is chosen without waiting", async () => {
  const f = field([[50, "shown"], [900, "away"]]);
  assert.equal(await f.take(), true);
  assert.equal(f.endedAt(), 50);
  assert.deepEqual(f.asked, ["seen", "shown"]);
  assert.equal(f.open(), 0);
});

test("a field the page made unseen while it was watched is not chosen, whatever the viewport says", async () => {
  const f = field([[50, "away"], [1500, "shown"]], { seen: [true, false] });
  assert.equal(await f.take(), false);
  assert.equal(f.open(), 0);
});

test("without the person's activation nothing is chosen, not even a field in plain view", async () => {
  const f = field([[50, "shown"]]);
  assert.equal(await f.take(false), false);
  assert.deepEqual(f.asked, [], "nothing is even looked at");
  assert.equal(f.watches(), 0);
});

test("a field that lost focus by the first answer is not chosen, and not watched on", async () => {
  const f = field([[50, "away"], [1000, "shown"]], { still: () => false });
  assert.equal(await f.take(), false);
  assert.equal(f.endedAt(), 50);
  assert.equal(f.open(), 0);
});

test("a frame the person left while its field was watched (a tap in another frame) is not chosen, though its field keeps focus there", async () => {
  // Tapping another frame takes focus from this frame's document; its own activeElement stays the field.
  let frameFocused = true;
  const still = (): boolean => choice.fieldHolds({ filling: false, connected: true, frameFocused, focused: true });
  const f = field([[50, "away"], [1500, "shown"]], { still });
  f.clock.later(() => (frameFocused = false), 700);
  assert.equal(await f.take(), false);
  assert.equal(f.open(), 0);
  // The same field in a frame that kept focus is chosen.
  frameFocused = true;
  const g = field([[50, "away"], [1500, "shown"]], { still });
  assert.equal(await g.take(), true);
  assert.equal(g.open(), 0);
});

test("a field holds only with no fill running, in the document, focused, in a frame that has focus", () => {
  const base = { filling: false, connected: true, frameFocused: true, focused: true };
  assert.equal(choice.fieldHolds(base), true);
  assert.equal(choice.fieldHolds({ ...base, filling: true }), false);
  assert.equal(choice.fieldHolds({ ...base, connected: false }), false);
  assert.equal(choice.fieldHolds({ ...base, frameFocused: false }), false);
  assert.equal(choice.fieldHolds({ ...base, focused: false }), false);
});

test("the top-level viewport's answer: covered only where the browser tells visibility, out of view otherwise", () => {
  // With IntersectionObserver v2 (isVisible): in the viewport but not visible is covered, never out of view.
  assert.equal(choice.fieldViewOf({ isIntersecting: true, intersectionRatio: 1, isVisible: false }, true), "covered");
  assert.equal(choice.fieldViewOf({ isIntersecting: true, intersectionRatio: 0.3, isVisible: false }, true), "covered");
  assert.equal(choice.fieldViewOf({ isIntersecting: true, intersectionRatio: 1 }, true), "covered", "no isVisible from a v2 browser is no yes");
  assert.equal(choice.fieldViewOf({ isIntersecting: true, intersectionRatio: 1, isVisible: true }, true), "shown");
  assert.equal(choice.fieldViewOf({ isIntersecting: true, intersectionRatio: 0.3, isVisible: true }, true), "away", "half or more out of view, uncovered");
  assert.equal(choice.fieldViewOf({ isIntersecting: false, intersectionRatio: 0, isVisible: false }, true), "away");
  // Without it (Firefox, Safari) a covered field cannot be told apart: whatever does not show is out of view.
  assert.equal(choice.fieldViewOf({ isIntersecting: true, intersectionRatio: 1 }, false), "shown");
  assert.equal(choice.fieldViewOf({ isIntersecting: true, intersectionRatio: 0.3 }, false), "away");
  assert.equal(choice.fieldViewOf({ isIntersecting: false, intersectionRatio: 0 }, false), "away");
});

// ---- the content script uses both ----

test("content.ts: the choice counts as told only after the worker answered, and the look waits for the viewport", () => {
  const report = content.slice(content.indexOf("function reportCardForm("), content.indexOf("/** Bumped by every choice of a card field"));
  // Told as new only once the report is sure to go (past the unchanged-report guard), and confirmed by the answer.
  const guard = report.indexOf("if (sig === lastCardSig && !again) return;");
  const carry = report.indexOf("const choseNow = anchor !== null && choiceReport !== null && choiceReport.carry(chosenSeq, chosenAt);");
  assert.ok(guard > 0 && carry > guard, "carried only by a report that goes");
  assert.match(report, /if \(choseNow\) \{\s*const seq = chosenSeq;\s*void sent\.then\(\(r\) => choiceReport\?\.answered\(seq, r\)\);\s*\}/);
  assert.ok(!/reportedChoice/.test(content), "nothing counts a choice as told before the worker answered");
  assert.match(content, /const choiceReport = __ANDVARI_CARDFILL__ \? new ChoiceReport\(\{ now: \(\) => performance\.now\(\), later: \(fn, ms\) => setTimeout\(fn, ms\), resend: \(\) => reportCardForm\(true\) \}\) : null;/);
  const fits = content.slice(content.indexOf("function chooseIfFits("), content.indexOf("/** The innermost element focus is on"));
  assert.match(fits, /if \(filling \|\| !cardBox \|\| !userActivated\(\)\) return;/);
  assert.match(fits, /const still = \(\): boolean => fieldHolds\(\{ filling, connected: t\.isConnected, frameFocused: document\.hasFocus\(\), focused: deepActiveElement\(\) === t \}\);/, "the frame must still have focus, not only the field within it");
  assert.match(fits, /void choiceTaken\(userActivated\(\), \{ seen: \(\) => chosenFieldSeen\(t\), observe: \(heard\) => watchInTopViewport\(t, heard\), still \}, choiceTimers\)\.then\(\(taken\) => \{\s*if \(!taken \|\| !still\(\)\) return;\s*setCardFocus\(t\);/);
  const view = content.slice(content.indexOf("function viewInTopViewport("), content.indexOf("/** How long the top-level viewport may take to answer"));
  assert.match(view, /finish\(fieldViewOf\(e, v2\)\);/, "the answer tells covered from out of view");
  assert.match(view, /setTimeout\(\(\) => finish\("unknown"\), SHOWN_TIMEOUT_MS\)/, "no answer in time is not out of view");
  assert.match(content, /function shownInTopViewport\(el: Element\): Promise<boolean> \{\s*return viewInTopViewport\(el\)\.then\(\(v\) => v === "shown"\);/, "the fill's own check is unchanged: shown, or no");
  // The field is watched by the same IntersectionObserver the fill asks, kept open: from inside a frame of another
  // site it is the one thing that hears the keyboard and the top page's scroll. Nothing waits on this frame's own
  // window or visual viewport, which hear neither there.
  const watch = content.slice(content.indexOf("function watchInTopViewport("), content.indexOf("/** Whether [t] passes the full fill rules"));
  assert.ok(watch.length > 0 && content.indexOf("function watchInTopViewport(") > 0);
  assert.match(watch, /if \(e !== undefined\) heard\(fieldViewOf\(e, v2\)\);/);
  assert.match(watch, /io\.observe\(el\);\s*return \(\) => io\.disconnect\(\);/, "closing the watch disconnects the observer");
  assert.ok(!/\broot\s*:/.test(watch), "the implicit root: the top-level viewport");
  const options = (s: string): string[] => s.split("\n").filter((l) => /const (v2|options) = /.test(l)).map((l) => l.trim());
  assert.equal(options(watch).length, 2);
  assert.deepEqual(options(watch), options(view), "the same observer options as the fill's own look");
  assert.ok(!/viewportSettled|settleAfterMoves|visualViewport/.test(content), "no wait on this frame's own viewport");
  assert.match(content, /const choiceTimers = \{ later: \(fn: \(\) => void, ms: number\) => setTimeout\(fn, ms\), cancel: \(h: unknown\) => clearTimeout\(h as ReturnType<typeof setTimeout>\) \};/);
});
