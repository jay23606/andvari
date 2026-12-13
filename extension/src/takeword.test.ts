// node --test. The UI-test build writes, on a payment provider frame's <html>, one word for the step a card field's
// choice reached (data-andvari-take), so a UI test can tell why a tap did or did not choose a field. Only that build:
// no release build's content script holds the attribute or the code that writes it. The value is a word of a fixed
// list, never anything of the page, the card or the field.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import * as esbuild from "esbuild";
import { ChoiceReport, TAKE_WORDS, choiceTaken, fieldHolds, noteTakeWith, type FieldLook, type FieldView, type TakeWord } from "./choicereport.ts";
import { Clock, settle } from "./testing/choiceframe.ts";

const read = (f: string): string => readFileSync(new URL(f, import.meta.url), "utf8");

const WORDS = ["noactivation", "nofocus", "unknown", "covered", "away", "shown", "unseen", "chosen", "reported", "unanswered"];
const ATTRIBUTE = "data-andvari-take";

/** The content script as build.mjs bundles it: minified, with the defines build.mjs gives that build. */
async function content(o: { target: "chrome" | "firefox" | "safari"; cardFill: boolean; uitest?: boolean; chromeStore?: boolean }): Promise<string> {
  const uitest = o.uitest === true;
  const out = await esbuild.build({
    entryPoints: [new URL("./content.ts", import.meta.url).pathname],
    bundle: true,
    format: o.target === "safari" ? "iife" : "esm",
    target: "es2022",
    minify: true,
    write: false,
    logLevel: "silent",
    define: {
      __ANDVARI_TARGET__: JSON.stringify(o.target),
      __ANDVARI_UITEST_PROVIDER__: JSON.stringify(uitest ? "https://pay.andvari-uitest.test:8443" : ""),
      __ANDVARI_PROVIDER_TEST_HOSTS__: JSON.stringify(uitest),
      __ANDVARI_CARDFILL__: JSON.stringify(o.cardFill),
      __ANDVARI_TEST_SERVER__: "null",
      __ANDVARI_CHROME_STORE__: JSON.stringify(o.chromeStore === true),
      __ANDVARI_PASSKEYS_ENABLED__: "false",
    },
  });
  return out.outputFiles[0]!.text;
}

test("no release build's content script holds the take attribute or its writer", async () => {
  const builds = {
    chrome: await content({ target: "chrome", cardFill: true }),
    "chrome store": await content({ target: "chrome", cardFill: true, chromeStore: true }),
    firefox: await content({ target: "firefox", cardFill: true }),
    safari: await content({ target: "safari", cardFill: false }),
    "safari with card fill": await content({ target: "safari", cardFill: true }),
  };
  for (const [name, js] of Object.entries(builds)) {
    assert.ok(!js.includes(ATTRIBUTE), `${name}: the attribute's name is in content.js`);
    assert.ok(!js.includes("andvari-take") && !js.includes("andvariTake"), `${name}: the attribute is in content.js`);
  }
  // The builds with card fill do make choices: the attribute is left out, not the choice.
  for (const name of ["chrome", "chrome store", "firefox", "safari with card fill"]) {
    assert.ok(builds[name as keyof typeof builds].includes("choseNow"), `${name}: the choice is in content.js`);
  }
});

test("the UI-test Safari build's content script writes the take attribute", async () => {
  const js = await content({ target: "safari", cardFill: true, uitest: true });
  assert.ok(js.includes(`"${ATTRIBUTE}"`), "the UI-test build writes the attribute");
});

test("content.ts: the writer is set only in the UI-test build, and writes the word alone on the frame's <html>", () => {
  const src = read("./content.ts");
  assert.equal(src.split(ATTRIBUTE).length - 1, 1, "the attribute is named once");
  assert.match(src, /if \(__ANDVARI_UITEST_PROVIDER__ !== ""\) noteTakeWith\(\(word\) => document\.documentElement\.setAttribute\("data-andvari-take", word\)\);/);
  assert.match(read("../build.mjs"), /if \(uitest && target !== "safari"\) throw new Error/, "only a Safari build is a UI-test build");
  // Every word noted, here and in choicereport.ts, is a literal of the list.
  for (const file of ["./content.ts", "./choicereport.ts"]) {
    const noted = [...read(file).matchAll(/noteTake\(([^)]*)\)/g)].map((m) => m[1]!);
    for (const arg of noted) {
      if (arg === "view" || arg === "word: TakeWord") continue; // a viewport answer (a FieldView), the function itself
      assert.ok(WORDS.includes(JSON.parse(arg) as string), `${file}: noteTake(${arg})`);
    }
  }
  assert.deepEqual([...TAKE_WORDS].sort(), [...WORDS].sort());
});

/** Runs [fn] with every word noted recorded, and the writer taken off after. */
async function noting(fn: (words: TakeWord[]) => Promise<void>): Promise<void> {
  const words: TakeWord[] = [];
  noteTakeWith((w) => words.push(w));
  try {
    await fn(words);
  } finally {
    noteTakeWith(null);
  }
}

/** A field whose viewport answers come at the given times; [still] and [seen] answer in turn (the last one stays). */
function look(clock: Clock, answers: [number, FieldView][], opts: { seen?: boolean[]; frameFocused?: boolean[] } = {}): FieldLook {
  const seen = opts.seen ?? [true];
  const focused = opts.frameFocused ?? [true];
  let s = 0;
  let f = 0;
  return {
    seen: () => seen[Math.min(s++, seen.length - 1)]!,
    observe: (heard) => {
      let closed = false;
      for (const [at, view] of answers) clock.later(() => (closed ? undefined : heard(view)), at);
      return () => {
        closed = true;
      };
    },
    still: () => fieldHolds({ filling: false, connected: true, frameFocused: focused[Math.min(f++, focused.length - 1)]!, focused: true }),
  };
}

async function take(clock: Clock, l: FieldLook, activated = true): Promise<boolean | undefined> {
  let taken: boolean | undefined;
  void choiceTaken(activated, l, clock).then((t) => {
    taken = t;
  });
  await clock.pass(10_000);
  return taken;
}

test("each step of a take notes its word, from the list, and the last one stands", async () => {
  const cases: { name: string; activated?: boolean; answers: [number, FieldView][]; seen?: boolean[]; frameFocused?: boolean[]; taken: boolean; words: TakeWord[] }[] = [
    { name: "no activation", activated: false, answers: [[50, "shown"]], taken: false, words: ["noactivation"] },
    { name: "not seen at the tap", answers: [[50, "shown"]], seen: [false], taken: false, words: ["unseen"] },
    { name: "shown", answers: [[50, "shown"]], taken: true, words: ["shown"] },
    { name: "shown, the frame lost focus", answers: [[50, "shown"]], frameFocused: [false], taken: false, words: ["shown", "nofocus"] },
    { name: "no answer in time", answers: [], taken: false, words: ["unknown"] },
    { name: "covered", answers: [[50, "covered"]], taken: false, words: ["covered"] },
    { name: "away, then shown", answers: [[50, "away"], [900, "shown"]], taken: true, words: ["away", "shown"] },
    { name: "away, then shown, not seen then", answers: [[50, "away"], [900, "shown"]], seen: [true, false], taken: false, words: ["away", "shown", "unseen"] },
    { name: "away, the frame lost focus", answers: [[50, "away"]], frameFocused: [false], taken: false, words: ["away", "nofocus"] },
    { name: "away, never shown", answers: [[50, "away"]], taken: false, words: ["away"] },
  ];
  for (const c of cases) {
    await noting(async (words) => {
      const clock = new Clock();
      const taken = await take(clock, look(clock, c.answers, c), c.activated ?? true);
      assert.equal(taken, c.taken, c.name);
      assert.deepEqual(words, c.words, c.name);
      for (const w of words) assert.ok(WORDS.includes(w), `${c.name}: ${w}`);
    });
  }
});

test("a choice's report notes reported at the worker's ok, and unanswered at a failed send", async () => {
  for (const [answer, word] of [[{ ok: true }, "reported"], [{ ok: false }, "unanswered"], [undefined, "unanswered"]] as const) {
    await noting(async (words) => {
      const clock = new Clock();
      const report = new ChoiceReport({ now: clock.now, later: clock.later, resend: () => undefined });
      assert.equal(report.carry(1, 0), true);
      report.answered(1, answer);
      await settle();
      assert.deepEqual(words, [word]);
    });
  }
  await noting(async (words) => {
    const clock = new Clock();
    const report = new ChoiceReport({ now: clock.now, later: clock.later, resend: () => undefined });
    assert.equal(report.carry(1, 0), true);
    await clock.pass(2500); // no answer within the wait
    assert.deepEqual(words, ["unanswered"]);
  });
});

test("with no writer set, a take and a report note nothing and behave as before", async () => {
  const clock = new Clock();
  assert.equal(await take(clock, look(clock, [[50, "away"], [900, "shown"]])), true);
  const report = new ChoiceReport({ now: clock.now, later: clock.later, resend: () => undefined });
  assert.equal(report.carry(1, clock.now()), true);
  report.answered(1, { ok: true });
  assert.equal(report.carry(1, clock.now()), false, "told once");
});
