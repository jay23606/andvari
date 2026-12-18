// node --test. A card field is chosen only where the top-level viewport shows it. A page still loading can hold the
// viewport's first answer about the field back past the first look's limit (FIRST_VIEW_LIMIT_MS): the take still notes
// that no answer came in time, but while the person's choice stands the same watch stays open for that first answer,
// up to a cap (LATE_VIEW_LIMIT_MS, at most five seconds after the take began). A late answer that the field shows
// chooses it through every rule an answer in time passes, the fill's rules asked again then; a late answer that it is
// covered or out of view ends the take, as the cap does. The late look ends at once, not chosen, when the person moves
// on: focus leaves the field or its frame, they type, another take begins or a field is chosen, a fill request reaches
// the frame, the worker lets the choice go, or the page goes or changes its route. A late choice does only what a
// choice in time does (the choice and its report), and the worker never fills because of a report. The roads in time
// are as they were (choicereport.test.ts holds them).
import { strict as assert } from "node:assert";
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import * as esbuild from "esbuild";
import * as choice from "./choicereport.ts";
import { FIRST_VIEW_LIMIT_MS, SECOND_VIEW_LIMIT_MS, choiceTaken, noteTakeWith, type FieldLook, type FieldView, type TakeWord } from "./choicereport.ts";
import { Clock } from "./testing/choiceframe.ts";

const read = (f: string): string => readFileSync(new URL(f, import.meta.url), "utf8");
const content = read("./content.ts");
const background = read("./background.ts");

/** The most a late look may last, counted from the press or focus that began the take. */
const CAP_BOUND_MS = 5000;

/**
 * The events on which the content script ends every late look (choicereport.ts endLateLooks): focus leaving the field
 * and the person typing (any key or edit, as a page that writes the field's value itself fires no input), on its
 * document; its frame losing focus, the page going and the page's route changing, on its window. A test below holds
 * content.ts to these lists.
 */
const ENDS = { document: ["focusout", "input", "keydown", "beforeinput"], window: ["blur", "pagehide", "popstate", "hashchange"] };

/** Stand-ins for the frame's document and window, listening as the content script does. */
const page = { document: new EventTarget(), window: new EventTarget() };
for (const type of ENDS.document) page.document.addEventListener(type, choice.endLateLooks, true);
for (const type of ENDS.window) page.window.addEventListener(type, choice.endLateLooks);

/** One take of a field: what was asked of it and heard about it, whether it was taken and when, and its watches. */
interface Take {
  taken: boolean | undefined;
  endedAt: number;
  asked: string[];
  watches: number;
  open: number;
}

/**
 * Begins a take of a field on [clock], as the content script begins one at the person's press or focus. [answers]: the
 * top-level viewport's answers about the field, each at its time after the take began, as an IntersectionObserver
 * from inside the frame gives them (nothing else of the viewport is heard, as in a frame of another site). [seen]: the
 * fill's rules, answered in turn (the last answer stays). [holds]: whether the field still holds focus in a frame that
 * has focus.
 */
function begin(clock: Clock, answers: [number, FieldView][], opts: { seen?: boolean[]; holds?: () => boolean } = {}): Take {
  const take: Take = { taken: undefined, endedAt: -1, asked: [], watches: 0, open: 0 };
  const seen = opts.seen ?? [true];
  let seenAt = 0;
  const look: FieldLook = {
    seen: (): boolean => {
      take.asked.push("seen");
      return seen[Math.min(seenAt++, seen.length - 1)]!;
    },
    observe: (heard) => {
      take.watches++;
      take.open++;
      let closed = false;
      for (const [at, view] of answers) {
        clock.later(() => {
          if (closed) return;
          take.asked.push(view);
          heard(view);
        }, at);
      }
      return () => {
        if (closed) return;
        closed = true;
        take.open--;
      };
    },
    still: opts.holds ?? ((): boolean => true),
  };
  void choiceTaken(true, look, clock).then((taken) => {
    take.taken = taken;
    take.endedAt = clock.t;
  });
  return take;
}

/** Moves [clock] well past every limit, so that every take has ended. */
function runOut(clock: Clock): Promise<void> {
  return clock.pass(FIRST_VIEW_LIMIT_MS + SECOND_VIEW_LIMIT_MS + 2 * CAP_BOUND_MS);
}

/**
 * The page keeps the main thread busy until [clock] reads [to]: nothing runs meanwhile, then every timer and answer
 * that fell due by then runs, late, in the order it fell due.
 */
async function busyUntil(clock: Clock, to: number): Promise<void> {
  clock.t = to;
  await clock.pass(0);
}

/** The person's focus on the field: [leave] moves it away, with the focusout the browser fires then; [back] returns it. */
function focus(): { holds: () => boolean; leave: () => void; back: () => void } {
  let on = true;
  return {
    holds: () => on,
    leave: () => {
      on = false;
      page.document.dispatchEvent(new Event("focusout"));
    },
    back: () => {
      on = true;
    },
  };
}

/** A time [ms] after the first look's limit. */
const late = (ms: number): number => FIRST_VIEW_LIMIT_MS + ms;

// ---- a late answer that the field shows, while the person's choice stands ----

test("a first answer 50 ms after the first look's limit that the field shows, focus held, chooses it", async () => {
  const words: TakeWord[] = [];
  noteTakeWith((w) => words.push(w));
  try {
    const clock = new Clock();
    const t = begin(clock, [[late(50), "shown"]]);
    await runOut(clock);
    assert.equal(t.taken, true, "chosen");
    assert.equal(t.endedAt, late(50), "when the late answer came");
    assert.deepEqual(t.asked, ["seen", "shown", "seen"], "the fill's rules are asked again at the late answer");
    assert.equal(t.watches, 1, "one watch, kept open past the first look's limit");
    assert.equal(t.open, 0, "and closed at the end");
    assert.deepEqual(words, ["unknown", "shown"], "that no answer came in time is still noted at the first look's limit");
  } finally {
    noteTakeWith(null);
  }
});

test("a late answer that the field shows chooses it at any time before the cap, focus held", async () => {
  const cap = choice.LATE_VIEW_LIMIT_MS;
  assert.equal(typeof cap, "number", "the late look has a cap");
  for (const at of [late(1), late(1000), cap - 1]) {
    const clock = new Clock();
    const t = begin(clock, [[at, "shown"]]);
    await runOut(clock);
    assert.equal(t.taken, true, `shown ${at} ms after the take began`);
    assert.equal(t.endedAt, at);
    assert.equal(t.watches, 1);
    assert.equal(t.open, 0);
  }
});

// ---- bounded ----

test("a late look ends at its cap, at most five seconds after the take began, its one watch closed", async () => {
  const cap = choice.LATE_VIEW_LIMIT_MS;
  assert.equal(typeof cap, "number", "the late look has a cap");
  assert.ok(cap > FIRST_VIEW_LIMIT_MS && cap <= CAP_BOUND_MS, `the cap is ${cap} ms`);
  const clock = new Clock();
  const t = begin(clock, []);
  await runOut(clock);
  assert.equal(t.taken, false);
  assert.equal(t.endedAt, cap, "ended by the cap");
  assert.equal(t.watches, 1, "one watch only");
  assert.equal(t.open, 0, "closed at the cap");
});

test("the cap counts from the take's start: a first look's timer that runs late leaves the late look only what is left", async () => {
  // On a busy page, the very case the late look is for, the first look's timer runs late. The late look then gets only
  // what is left of the cap since the take began, none when nothing is (the take ends there, not taken), and an answer
  // heard once the cap has passed does not choose the field, even before the cap's own timer has run (it can run late
  // too). An answer in what is left still chooses it, every rule asked again.
  const cap = choice.LATE_VIEW_LIMIT_MS;
  assert.equal(typeof cap, "number", "the late look has a cap");
  type Outcome = { name: string; taken: boolean | undefined; endedAt: number; asked: string[]; open: number };
  const cases: { name: string; answers: [number, FieldView][]; busy: number[]; taken: boolean; endedAt: number; asked: string[] }[] = [
    { name: `the first look's timer runs at ${cap - 100} ms, no answer comes`, answers: [], busy: [cap - 100], taken: false, endedAt: cap, asked: ["seen"] },
    {
      name: `the first look's timer runs at ${cap - 100} ms, "shown" comes at ${cap + 50} ms`,
      answers: [[cap + 50, "shown"]],
      busy: [cap - 100],
      taken: false,
      endedAt: cap,
      asked: ["seen"],
    },
    {
      name: `the first look's timer runs at ${cap - 100} ms, "shown" comes at ${cap - 50} ms`,
      answers: [[cap - 50, "shown"]],
      busy: [cap - 100],
      taken: true,
      endedAt: cap - 50,
      asked: ["seen", "shown", "seen"],
    },
    {
      name: `the first look's timer runs at ${cap - 100} ms, "shown" due at ${cap - 10} ms is heard at ${cap + 100} ms, before the cap's own late timer`,
      answers: [[cap - 10, "shown"]],
      busy: [cap - 100, cap + 100],
      taken: false,
      endedAt: cap + 100,
      asked: ["seen", "shown"],
    },
    {
      name: `the first look's timer runs at ${cap + 200} ms, "shown" comes at ${cap + 300} ms`,
      answers: [[cap + 300, "shown"]],
      busy: [cap + 200],
      taken: false,
      endedAt: cap + 200,
      asked: ["seen"],
    },
  ];
  const got: Outcome[] = [];
  const want: Outcome[] = [];
  for (const c of cases) {
    const clock = new Clock();
    const t = begin(clock, c.answers);
    for (const to of c.busy) await busyUntil(clock, to);
    await runOut(clock);
    got.push({ name: c.name, taken: t.taken, endedAt: t.endedAt, asked: t.asked, open: t.open });
    want.push({ name: c.name, taken: c.taken, endedAt: c.endedAt, asked: c.asked, open: 0 });
  }
  assert.deepEqual(got, want);
});

test("each way the person moves on ends a late look at once, its watch closed", async () => {
  for (const [where, types] of [["document", ENDS.document], ["window", ENDS.window]] as const) {
    for (const type of types) {
      const clock = new Clock();
      const t = begin(clock, [[late(300), "shown"]]);
      clock.later(() => page[where].dispatchEvent(new Event(type)), late(100));
      await runOut(clock);
      assert.equal(t.taken, false, `${where} ${type}`);
      assert.equal(t.endedAt, late(100), `${where} ${type}: ended then, not at a later answer or the cap`);
      assert.equal(t.open, 0, `${where} ${type}`);
    }
  }
});

test("a take that begins ends the late look of an earlier one at once", async () => {
  const clock = new Clock();
  const first = begin(clock, [[late(300), "shown"]]);
  clock.later(() => void begin(clock, [[50, "shown"]]), late(100));
  await runOut(clock);
  assert.equal(first.taken, false);
  assert.equal(first.endedAt, late(100), "ended when the next take began");
  assert.equal(first.open, 0);
});

// ---- never chosen ----

test("a late answer after the cap does not choose the field", async () => {
  const clock = new Clock();
  const t = begin(clock, [[CAP_BOUND_MS + 100, "shown"]]);
  await runOut(clock);
  assert.equal(t.taken, false);
  assert.ok(!t.asked.includes("shown"), "not heard: the watch was closed by then");
  assert.equal(t.open, 0);
});

test("a late answer after focus left the field does not choose it, even with focus back by then", async () => {
  const cases: [string, number, number | null][] = [
    ["focus left during the late look", late(20), null],
    ["focus left before the first look's limit and came back", 1000, 1200],
    ["focus left during the late look and came back", late(10), late(30)],
  ];
  for (const [name, leave, back] of cases) {
    const clock = new Clock();
    const f = focus();
    const t = begin(clock, [[late(50), "shown"]], { holds: f.holds });
    clock.later(f.leave, leave);
    if (back !== null) clock.later(f.back, back);
    await runOut(clock);
    assert.equal(t.taken, false, name);
    assert.ok(!t.asked.includes("shown"), `${name}: not heard`);
    assert.equal(t.open, 0, name);
  }
});

test("a late answer that the field is covered or out of view ends the take, not chosen, with no second look", async () => {
  for (const view of ["covered", "away"] as const) {
    const clock = new Clock();
    const t = begin(clock, [[late(50), view], [late(400), "shown"]]);
    await runOut(clock);
    assert.equal(t.taken, false, view);
    assert.ok(!t.asked.includes("shown"), `${view}: nothing heard after it`);
    assert.equal(t.open, 0, view);
  }
});

test("a late answer after another take began does not choose the field; the other field is chosen as before", async () => {
  for (const other of [1000, late(100)]) {
    const clock = new Clock();
    const first = begin(clock, [[late(300), "shown"]]);
    const next: Take[] = [];
    clock.later(() => next.push(begin(clock, [[50, "shown"]])), other);
    await runOut(clock);
    assert.equal(next[0]?.taken, true, `the other field, its take begun at ${other} ms, is chosen`);
    assert.equal(first.taken, false, "the first one is not");
    assert.ok(!first.asked.includes("shown"));
    assert.equal(first.open, 0);
  }
});

test("a late answer after the person typed into the field does not choose it", async () => {
  for (const typed of [1000, late(20)]) {
    const clock = new Clock();
    const t = begin(clock, [[late(50), "shown"]]);
    clock.later(() => page.document.dispatchEvent(new Event("input")), typed);
    await runOut(clock);
    assert.equal(t.taken, false, `typed at ${typed} ms`);
    assert.ok(!t.asked.includes("shown"), `typed at ${typed} ms: not heard`);
    assert.equal(t.open, 0);
  }
});

test("a late answer after the person typed into a field whose page writes the value itself, with no input event, does not choose it", async () => {
  // Such a page cancels what each key the person presses would do (keydown), or each edit (beforeinput: a paste from the
  // menu presses no key), and writes the field's value itself, so no input event comes. Typing there still ends the late
  // look: a late choice would let the person's later Fill write over what they typed.
  type Outcome = { typed: string; taken: boolean | undefined; heard: boolean; prevented: boolean; value: string; open: number };
  const got: Outcome[] = [];
  const want: Outcome[] = [];
  for (const type of ["keydown", "beforeinput"]) {
    for (const at of [1000, late(20)]) {
      const field = { value: "" };
      const writesItself = (e: Event): void => {
        e.preventDefault();
        field.value += "4";
      };
      page.document.addEventListener(type, writesItself);
      try {
        const clock = new Clock();
        const t = begin(clock, [[late(50), "shown"]]);
        let prevented = false;
        clock.later(() => {
          prevented = !page.document.dispatchEvent(new Event(type, { bubbles: true, cancelable: true }));
        }, at);
        await runOut(clock);
        got.push({ typed: `${type} at ${at} ms`, taken: t.taken, heard: t.asked.includes("shown"), prevented, value: field.value, open: t.open });
        want.push({ typed: `${type} at ${at} ms`, taken: false, heard: false, prevented: true, value: "4", open: 0 });
      } finally {
        page.document.removeEventListener(type, writesItself);
      }
    }
  }
  assert.deepEqual(got, want);
});

test("a late answer that the field shows does not choose it when the fill's rules no longer see it, or its frame lost focus", async () => {
  const clock = new Clock();
  const unseen = begin(clock, [[late(50), "shown"]], { seen: [true, false] });
  await runOut(clock);
  assert.equal(unseen.taken, false, "the fill's rules no longer see it");
  assert.equal(unseen.open, 0);
  const other = new Clock();
  const left = begin(other, [[late(50), "shown"]], { holds: () => other.t < late(30) });
  await runOut(other);
  assert.equal(left.taken, false, "its frame lost focus, no event heard");
  assert.equal(left.open, 0);
});

test("a field the viewport gave no answer about in time, that no longer holds focus then, is not looked at again", async () => {
  const clock = new Clock();
  const t = begin(clock, [[late(100), "shown"]], { holds: () => false });
  await runOut(clock);
  assert.equal(t.taken, false);
  assert.equal(t.endedAt, FIRST_VIEW_LIMIT_MS, "the first look's no stands");
  assert.deepEqual(t.asked, ["seen"]);
  assert.equal(t.open, 0);
});

// ---- the roads in time ----

test("the person moving on leaves the answers in time as they were", async () => {
  // Shown at the first answer, focus having left and come back before it: chosen, as before.
  const clock = new Clock();
  const f = focus();
  const shown = begin(clock, [[300, "shown"]], { holds: f.holds });
  clock.later(f.leave, 100);
  clock.later(f.back, 200);
  await runOut(clock);
  assert.equal(shown.taken, true, "shown at the first answer");
  // Out of view at the first answer and shown within the second look's limit, the page's route changing meanwhile:
  // chosen, as before.
  const other = new Clock();
  const away = begin(other, [[50, "away"], [900, "shown"]]);
  other.later(() => page.window.dispatchEvent(new Event("hashchange")), 400);
  await runOut(other);
  assert.equal(away.taken, true, "shown at the second look");
});

// ---- the content script and the worker ----

test("content.ts: the late look ends where the person moves on, at a fill request, when the choice is let go, and when a field is chosen", () => {
  const block = content.match(/if \(__ANDVARI_CARDFILL__\) \{\s*for \(const type of (\[[^\]\n]*\])\) document\.addEventListener\(type, endLateLooks, true\);\s*for \(const type of (\[[^\]\n]*\])\) window\.addEventListener\(type, endLateLooks\);\s*\}/);
  assert.ok(block !== null, "the listeners, under the card fill flag");
  assert.deepEqual(JSON.parse(block[1]!), ENDS.document, "on the document (capture): focus leaving the field, typing");
  assert.deepEqual(JSON.parse(block[2]!), ENDS.window, "on the window: the frame losing focus, the page going, its route changing");
  assert.ok(content.indexOf(block[0]) > content.indexOf("function init(): void {"), "registered when the script starts");
  assert.match(content, /if \(__ANDVARI_CARDFILL__ && msg\.type === "fillCard"\) \{[^}]*?endLateLooks\(\);\s*void fillCardIntoForm\(msg\.itemId, msg\.sig\)\.then\(sendResponse\);/, "a fill request that reaches this frame ends it before anything is filled");
  assert.match(content, /if \(msg\.type === "dropCardChoice"\) \{[^}]*?if \(__ANDVARI_CARDFILL__\) \{\s*endLateLooks\(\);\s*setCardFocus\(null\);\s*\}/, "the worker letting the choice go ends it");
  assert.match(content, /function setCardFocus\(next: FillableControl \| null\): void \{\s*if \(next !== null\) \{\s*chosenSeq\+\+;\s*chosenAt = performance\.now\(\);\s*endLateLooks\(\);/, "a field chosen ends it");
  assert.equal(content.split("endLateLooks").length - 1, 6, "imported, and called from those places only");
});

test("content.ts: the fill's own viewport check, its time limit, and what a choice does are as they were", () => {
  const start = content.indexOf("/**\n * Whether [el] shows in the top-level viewport");
  const end = content.indexOf("/** Watches [el] in the top-level viewport");
  assert.ok(start > 0 && end > start);
  const span = content.slice(start, end);
  // shownInTopViewport, viewInTopViewport and SHOWN_TIMEOUT_MS, byte for byte: no answer in 1500 ms is a no on every
  // road that asks them.
  assert.equal(createHash("sha256").update(span).digest("hex"), "41f7964ec8f7a2d846cf26d5c762cdd7858fda80693bec4db38654f5dfeea21b");
  assert.match(span, /const SHOWN_TIMEOUT_MS = 1500;/);
  // A late choice only does what a choice in time does: the field is chosen, which reports it to the worker.
  const fits = content.slice(content.indexOf("function chooseIfFits("), content.indexOf("/** The innermost element focus is on"));
  assert.match(fits, /void choiceTaken\(userActivated\(\), \{ seen: \(\) => chosenFieldSeen\(t\), observe: \(heard\) => watchInTopViewport\(t, heard\), still \}, choiceTimers\)\.then\(\(taken\) => \{\s*if \(!taken \|\| !still\(\)\) return;\s*setCardFocus\(t\);\s*if \(__ANDVARI_UITEST_PROVIDER__ !== ""\) noteTake\("chosen"\);\s*\}\);/);
});

test("a choice report never starts a fill: the worker records it, and only the popup's Fill sends a fill request", () => {
  const info = background.slice(background.indexOf("async function cardFormInfo("), background.indexOf("function broadcastRescanCardForms("));
  assert.ok(info.length > 0);
  assert.ok(!/fillCard|cardGrants|revealCard/.test(info), "a report records the frame's forms and its choice, nothing more");
  assert.equal(background.split('type: "fillCard"').length - 1, 1, "one place sends a fill request");
  const fill = background.slice(background.indexOf("async function fillCardFromPopup("), background.indexOf("async function revealCardForFill("));
  assert.ok(fill.includes('const msg: TabMsg = { type: "fillCard", itemId, sig: t.kinds.join(",") };'), "the popup's Fill");
  assert.match(fill, /if \(sender\.tab !== undefined\) return \{ ok: false, code: "not_allowed"/, "never a page");
  // One plan per Fill, made before any grant: a report that comes while the fill runs adds no frame to it, a frame
  // without a grant is refused its card, and every grant is void once the fill ends.
  assert.match(fill, /const targets = plan\.targets;\s*const expiresMs = Date\.now\(\) \+ GRANT_TTL_MS;\s*cardGrants\.set\(tabId, new Map\(targets\.map\(/);
  assert.match(fill, /for \(const t of targets\) \{/);
  assert.match(fill, /\} finally \{\s*\/\/[^\n]*\n\s*cardGrants\.delete\(tabId\);/);
  const reveal = background.slice(background.indexOf("async function revealCardForFill("));
  assert.match(reveal, /if \(!mayRedeem\(grant, msg\.itemId, sender, Date\.now\(\)\)\) return \{ ok: false, error: "no card grant" \};/);
});

/** The Safari content script as build.mjs bundles it for the App Store, with or without card fill. */
async function safariContent(cardFill: boolean): Promise<string> {
  const out = await esbuild.build({
    entryPoints: [new URL("./content.ts", import.meta.url).pathname],
    bundle: true,
    format: "iife",
    target: "es2022",
    minify: true,
    write: false,
    logLevel: "silent",
    define: {
      __ANDVARI_TARGET__: JSON.stringify("safari"),
      __ANDVARI_UITEST_PROVIDER__: JSON.stringify(""),
      __ANDVARI_PROVIDER_TEST_HOSTS__: "false",
      __ANDVARI_CARDFILL__: JSON.stringify(cardFill),
    },
  });
  return out.outputFiles[0]!.text;
}

test("the late look is part of in-page card fill: a build without card fill has none of it", async () => {
  // Only the late look's listeners hear "pagehide" in the content script.
  assert.ok(!(await safariContent(false)).includes("pagehide"), "without card fill");
  assert.ok((await safariContent(true)).includes("pagehide"), "with card fill");
});
