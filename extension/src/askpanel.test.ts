// node --test. The ask's panel (askpanel.ts) on its own, as any page would draw it: its inputs (the state to draw, the
// clock) and its outputs (Confirm with what was typed, Cancel), on a stand-in document. Then the refused state of the
// Safari road: the one line it is given, nothing shown or copied, and OK as the way back; and the rule for which refusal
// draws which line, pinned both ways. The words are pinned byte for byte.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { AskWorker } from "./askagain.ts";

/** The approved rows, byte for byte. */
const WORDS = {
  titleShow: "Confirm it's you to show this",
  titleCopy: "Confirm it's you to copy this",
  titleFill: "Confirm it's you to fill this login here",
  titleSettingOff: "Confirm it's you to turn this off",
  line: "You won't be asked again for 30 seconds.",
  field: "Master password",
  confirm: "Confirm",
  cancel: "Cancel",
  ok: "OK",
  wrong: "That master password isn't right. Try again.",
  wait: "Too many wrong tries. Try again in {0} seconds.",
  waitOne: "Too many wrong tries. Try again in 1 second.",
  locked: "andvari locked because the master password was wrong 5 times. Unlock with your master password to carry on.",
  safariOnly: "andvari asks for your master password before it shows or copies this, and can't ask for it in Safari. Open the andvari app to show or copy it there.",
  safariFillOnly: "andvari asks for your master password before it fills this login here, and can't ask for it in Safari. Open the andvari app to copy the password there.",
};
/** A line this test hands the refused state: the state draws whatever line it is given. */
const HANDED = "A line this test hands in.";
const TYPED = "typed-master-Rz81qVw";

type Mod = typeof import("./askpanel.ts");
const load = async (): Promise<Mod> => (await import("./askpanel.ts")) as Mod;

/** A stand-in element: it keeps what is set on it, its children, attributes and listeners, and fires its listeners. */
type Fake = {
  id: string;
  className: string;
  textContent: string;
  hidden: boolean;
  type: string;
  value: string;
  htmlFor: string;
  disabled: boolean;
  autocomplete: string;
  children: Fake[];
  [k: string]: unknown;
};
function fakeDocument() {
  const page = { active: null as Fake | null };
  const make = (): Fake => {
    const listeners: Record<string, ((e: unknown) => void)[]> = {};
    const attrs = new Map<string, string>();
    const el: Fake = {
      id: "",
      className: "",
      textContent: "",
      hidden: false,
      type: "",
      value: "",
      htmlFor: "",
      disabled: false,
      autocomplete: "",
      children: [],
      append: (...n: Fake[]) => void el.children.push(...n),
      setAttribute: (n: string, v: unknown) => void attrs.set(n, String(v)),
      getAttribute: (n: string) => attrs.get(n) ?? null,
      removeAttribute: (n: string) => void attrs.delete(n),
      addEventListener: (t: string, fn: (e: unknown) => void) => void (listeners[t] ??= []).push(fn),
      focus: () => void (page.active = el),
      remove: () => undefined,
      scrollIntoView: () => undefined,
      fire: (t: string, props: Record<string, unknown> = {}) => {
        const said = { prevented: false };
        for (const fn of listeners[t] ?? []) fn({ target: el, preventDefault: () => void (said.prevented = true), stopPropagation: () => undefined, ...props });
        return said;
      },
    };
    return el;
  };
  return {
    page,
    document: {
      createElement: make,
      get activeElement() {
        return page.active;
      },
    },
  };
}

const all = (e: Fake): Fake[] => e.children.flatMap((k) => [k, ...all(k)]);
const textOf = (e: Fake): string => [e.textContent, ...e.children.map(textOf)].filter(Boolean).join(" ");
const shown = (e: Fake | undefined): boolean => e !== undefined && e.hidden !== true;
const attr = (e: Fake, n: string) => (e.getAttribute as (n: string) => string | null)(n);
const fire = (e: Fake, t: string, props: Record<string, unknown> = {}) => (e.fire as (t: string, p: Record<string, unknown>) => { prevented: boolean })(t, props);
const pause = (ms: number) => new Promise((r) => setTimeout(r, ms));
/** The next stop of Tab after [from] in the panel's order: the first shown press or field after it that Tab can reach. */
const nextStop = (root: Fake, from: Fake): Fake | undefined => {
  const order = all(root);
  return order.slice(order.indexOf(from) + 1).find((e) => shown(e) && (e.type === "button" || e.type === "password") && e.tabIndex !== -1);
};

async function drawn(clock = () => 1_000) {
  const m = await load();
  const { page, document } = fakeDocument();
  /** What Confirm handed over, what the field held at that moment, and how often Cancel was given. */
  const out = { confirmed: [] as string[], fieldAtHandOver: [] as string[], cancelled: 0 };
  const by = (id: string) => all(root).find((e) => e.id === id);
  const confirm = (pw: string): void => {
    out.confirmed.push(pw);
    out.fieldAtHandOver.push(by("ask-field")?.value ?? "(no field)");
  };
  const panel = m.createAskPanel(document as unknown as Document, { confirm, cancel: () => void out.cancelled++ }, clock);
  const root = panel.root as unknown as Fake;
  const presses = () => all(root).filter((e) => e.type === "button");
  const press = (words: string) => presses().find((b) => b.textContent === words)!;
  /** The live region a screen reader hears after an answer. */
  const live = () => all(root).find((e) => attr(e, "aria-live") !== null)!;
  return { m, page, panel, root, by, presses, press, live, out };
}

async function type(field: Fake, text: string): Promise<void> {
  field.value = text;
  fire(field, "input");
}

test("an ask for each use: its title, the 30-second line (none when turning the setting off), the field under its label, Cancel then Confirm; the focus in the field", async () => {
  for (const [use, title, line] of [
    ["show", WORDS.titleShow, true],
    ["copy", WORDS.titleCopy, true],
    ["fill", WORDS.titleFill, true],
    ["setting-off", WORDS.titleSettingOff, false],
  ] as const) {
    const d = await drawn();
    try {
      d.panel.draw({ kind: "ask", use, wrong: false, waitUntil: null });
      d.panel.focus();
      assert.equal(d.by("ask-title")?.textContent, title, use);
      assert.equal(shown(d.by("ask-line")), line, `${use}: the 30-second line ${line ? "stands" : "is not there"}`);
      if (line) assert.equal(d.by("ask-line")!.textContent, WORDS.line);
      const label = all(d.root).find((e) => e.htmlFor === "ask-field");
      assert.equal(label?.textContent, WORDS.field, "the field's label");
      const field = d.by("ask-field")!;
      assert.equal(field.type, "password");
      assert.ok(d.root.children.indexOf(label!) < d.root.children.indexOf(field), "the label above the field");
      assert.deepEqual(d.presses().filter(shown).map((b) => b.textContent), [WORDS.cancel, WORDS.confirm], "Cancel, then Confirm");
      assert.equal(d.page.active, field, "the focus goes to the field");
      assert.equal(attr(d.root, "role"), "dialog");
      assert.equal(attr(d.root, "aria-labelledby"), "ask-title");
      assert.equal(shown(d.by("ask-refused")), false, "no refusal line");
      assert.equal(shown(d.by("ask-err")), false, "no wrong line before an answer");
    } finally {
      d.panel.dispose();
    }
  }
});

test("the ask's field asks the browser to fill and keep nothing: autocomplete is off, as on the popup's own master password field", async () => {
  const d = await drawn();
  try {
    d.panel.draw({ kind: "ask", use: "show", wrong: false, waitUntil: null });
    assert.equal(d.by("ask-field")!.autocomplete, "off");
  } finally {
    d.panel.dispose();
  }
});

test("Confirm hands over what was typed with the field already emptied; Enter in the field is Confirm", async () => {
  const d = await drawn();
  try {
    d.panel.draw({ kind: "ask", use: "show", wrong: false, waitUntil: null });
    const field = d.by("ask-field")!;
    await type(field, TYPED);
    fire(d.press(WORDS.confirm), "click");
    assert.deepEqual(d.out.confirmed, [TYPED]);
    assert.equal(field.value, "", "emptied");
    await type(field, `${TYPED}-2`);
    const enter = fire(field, "keydown", { key: "Enter" });
    assert.deepEqual(d.out.confirmed, [TYPED, `${TYPED}-2`], "Enter in the field is Confirm");
    assert.equal(enter.prevented, true);
    assert.equal(field.value, "");
    assert.deepEqual(d.out.fieldAtHandOver, ["", ""], "the field was already empty each time the password was handed over");
  } finally {
    d.panel.dispose();
  }
});

test("Confirm can't act while the field is empty, while an answer is checked, or during the wait: dimmed with aria-disabled, never disabled, and a press does nothing", async () => {
  const d = await drawn(() => 1_000);
  try {
    d.panel.draw({ kind: "ask", use: "show", wrong: false, waitUntil: null });
    const field = d.by("ask-field")!;
    const confirm = d.press(WORDS.confirm);
    assert.equal(attr(confirm, "aria-disabled"), "true", "empty field");
    assert.equal(confirm.disabled, false, "still focusable while the field is empty");
    fire(confirm, "click");
    fire(field, "keydown", { key: "Enter" });
    assert.deepEqual(d.out.confirmed, [], "nothing goes out");
    await type(field, TYPED);
    assert.equal(attr(confirm, "aria-disabled"), null, "acts once something is typed");
    d.panel.setBusy(true);
    assert.equal(attr(confirm, "aria-disabled"), "true", "while the answer is checked");
    assert.equal(confirm.disabled, false, "still focusable while the answer is checked");
    fire(confirm, "click");
    assert.deepEqual(d.out.confirmed, []);
    d.panel.setBusy(false);
    d.panel.draw({ kind: "ask", use: "show", wrong: false, waitUntil: 1_000 + 5_000 });
    assert.equal(field.value, TYPED, "a redraw of the same ask keeps what is typed");
    assert.equal(attr(confirm, "aria-disabled"), "true", "during the wait");
    assert.equal(confirm.disabled, false, "still focusable during the wait");
    fire(confirm, "click");
    assert.deepEqual(d.out.confirmed, []);
    assert.equal(attr(d.press(WORDS.cancel), "aria-disabled"), null, "Cancel always acts");
  } finally {
    d.panel.dispose();
  }
});

test("the wrong line, and the wait's line in its place while the wait lasts, stand under the field in the error style", async () => {
  const d = await drawn(() => 1_000);
  try {
    d.panel.draw({ kind: "ask", use: "show", wrong: true, waitUntil: null });
    const err = d.by("ask-err")!;
    assert.equal(shown(err), true);
    assert.equal(err.textContent, WORDS.wrong);
    assert.ok(err.className.split(" ").includes("msg") && err.className.split(" ").includes("err"), "the error style");
    assert.equal(attr(d.by("ask-field")!, "aria-invalid"), "true");
    assert.equal(attr(d.by("ask-field")!, "aria-describedby"), "ask-err");
    assert.ok(d.root.children.indexOf(err) > d.root.children.indexOf(d.by("ask-field")!), "under the field");
    d.panel.draw({ kind: "ask", use: "show", wrong: true, waitUntil: 1_000 + 2_500 });
    assert.equal(err.textContent, WORDS.wait.replace("{0}", "3"), "the wait's line, rounded up, in place of the wrong line");
    d.panel.draw({ kind: "ask", use: "show", wrong: true, waitUntil: 1_000 + 900 });
    assert.equal(err.textContent, WORDS.waitOne, "the one-second line");
    d.panel.draw({ kind: "ask", use: "show", wrong: false, waitUntil: 1_000 });
    assert.equal(shown(err), false, "a wait that has ended draws nothing");
    assert.equal(attr(d.by("ask-field")!, "aria-invalid"), null);
  } finally {
    d.panel.dispose();
  }
});

test("the worker's own wait (askagain.ts): an answer it can't check now sets waitUntil, and the panel draws the wait's line from it", async () => {
  const kept = new Map<string, unknown>();
  let mono = 1_000;
  const worker = new AskWorker({
    store: { read: async (k) => kept.get(k), write: async (k, v) => void kept.set(k, v) },
    monoNow: () => mono,
    check: async () => "unavailable",
    lockVault: async () => undefined,
  });
  const ACCOUNT = "account-1";
  const waiting = worker.pass(ACCOUNT, "show", "item-1");
  let st = await worker.state(ACCOUNT);
  for (let i = 0; i < 50 && st.ask === null; i++) {
    await pause(2);
    st = await worker.state(ACCOUNT);
  }
  assert.ok(st.ask, "the ask is on show");
  assert.equal(st.ask!.waitUntil, null, "no wait before an answer");
  assert.equal(await worker.answer(ACCOUNT, TYPED), "wait");
  st = await worker.state(ACCOUNT);
  const until = st.ask?.waitUntil ?? null;
  assert.ok(until !== null && until > Date.now(), "the wait's end, ahead on the wall clock");
  const d = await drawn(() => Date.now());
  try {
    d.panel.draw({ kind: "ask", use: st.ask!.use === "copy" ? "copy" : "show", wrong: false, waitUntil: until });
    assert.equal(d.by("ask-err")!.textContent, WORDS.waitOne, "its line, with the time the worker set");
    assert.equal(attr(d.press(WORDS.confirm), "aria-disabled"), "true", "Confirm waits with it");
  } finally {
    d.panel.dispose();
    mono += 60_000;
    worker.cancel();
    assert.equal(await waiting, false);
  }
});

test("Cancel and Escape are the way back, with the field emptied; nothing typed goes out", async () => {
  for (const how of ["Cancel", "Escape on the field", "Escape on Confirm"] as const) {
    const d = await drawn();
    try {
      d.panel.draw({ kind: "ask", use: "copy", wrong: false, waitUntil: null });
      const field = d.by("ask-field")!;
      await type(field, TYPED);
      if (how === "Cancel") fire(d.press(WORDS.cancel), "click");
      else if (how === "Escape on the field") assert.equal(fire(field, "keydown", { key: "Escape" }).prevented, true);
      else fire(d.press(WORDS.confirm), "keydown", { key: "Escape" });
      assert.equal(d.out.cancelled, 1, how);
      assert.deepEqual(d.out.confirmed, [], `${how}: nothing goes out`);
      assert.equal(field.value, "", `${how}: the field is emptied`);
    } finally {
      d.panel.dispose();
    }
  }
});

test("Tab is not held in the panel, which is not modal: Tab goes on from Confirm and Shift+Tab from the field, in the page's own order", async () => {
  const d = await drawn();
  try {
    d.panel.draw({ kind: "ask", use: "show", wrong: false, waitUntil: null });
    const field = d.by("ask-field")!;
    const confirm = d.press(WORDS.confirm);
    assert.equal(fire(confirm, "keydown", { key: "Tab", shiftKey: false }).prevented, false, "Tab from Confirm goes on");
    assert.equal(fire(field, "keydown", { key: "Tab", shiftKey: true }).prevented, false, "Shift+Tab from the field goes on");
    assert.equal(fire(d.press(WORDS.cancel), "keydown", { key: "Tab", shiftKey: false }).prevented, false);
  } finally {
    d.panel.dispose();
  }
});

test("after an answer the line under the field is said once: a press on Confirm moves the focus to the field, whose description reads it, and the live region stays quiet; with the focus already in the field (Enter), the live region says it", async () => {
  const d = await drawn();
  try {
    d.panel.draw({ kind: "ask", use: "show", wrong: false, waitUntil: null });
    const field = d.by("ask-field")!;
    const confirm = d.press(WORDS.confirm);
    // A press on Confirm: the focus is on Confirm when the answer comes back.
    (confirm.focus as () => void)();
    d.panel.draw({ kind: "ask", use: "show", wrong: true, waitUntil: null });
    d.panel.answered();
    assert.equal(d.page.active, field, "the focus goes to the field");
    assert.equal(attr(field, "aria-describedby"), "ask-err", "whose description is the wrong line");
    await pause(120);
    assert.equal(d.live().textContent, "", "the live region says nothing: the line is read once, with the field");
    // Enter in the field: the focus is already there.
    d.panel.answered();
    assert.equal(d.page.active, field);
    await pause(120);
    assert.equal(d.live().textContent, WORDS.wrong, "the live region says the line once");
  } finally {
    d.panel.dispose();
  }
});

test("the refused state draws only the one line it is given, and OK as the way back: no title, no field, no Confirm; the line has the focus", async () => {
  const d = await drawn();
  try {
    d.panel.draw({ kind: "refused", line: HANDED });
    d.panel.focus();
    const line = d.by("ask-refused")!;
    assert.equal(shown(line), true);
    assert.equal(line.textContent, HANDED, "the line it was given, as given");
    assert.equal(attr(d.root, "aria-labelledby"), "ask-refused", "the panel is named by its line");
    for (const id of ["ask-title", "ask-line", "ask-field", "ask-err"]) assert.equal(shown(d.by(id)), false, `${id} is not drawn`);
    assert.equal(shown(all(d.root).find((e) => e.htmlFor === "ask-field")), false, "no field label");
    assert.deepEqual(d.presses().filter(shown).map((b) => b.textContent), [WORDS.ok], "the way back alone, OK");
    assert.equal(d.page.active, line, "the focus on the line, which names the panel and is read first");
    assert.deepEqual(
      all(d.root).filter(shown).map((e) => e.textContent).filter(Boolean),
      [HANDED, WORDS.ok],
      "nothing else is drawn",
    );
  } finally {
    d.panel.dispose();
  }
});

test("the refused state shows and copies nothing: Enter and a press of the hidden Confirm hand nothing over; OK and Escape go back; an ask drawn again has Cancel", async () => {
  const d = await drawn();
  try {
    d.panel.draw({ kind: "ask", use: "show", wrong: false, waitUntil: null });
    const field = d.by("ask-field")!;
    await type(field, TYPED);
    d.panel.draw({ kind: "refused", line: HANDED });
    assert.equal(field.value, "", "what was typed does not stay behind");
    fire(field, "keydown", { key: "Enter" });
    fire(d.press(WORDS.confirm), "click");
    assert.deepEqual(d.out.confirmed, [], "nothing is handed over");
    assert.ok(!textOf(d.root).includes(TYPED));
    const back = d.press(WORDS.ok);
    fire(back, "keydown", { key: "Escape" });
    fire(back, "click");
    assert.equal(d.out.cancelled, 2, "Escape and OK both go back");
    d.panel.draw({ kind: "ask", use: "show", wrong: false, waitUntil: null });
    assert.deepEqual(d.presses().filter(shown).map((b) => b.textContent), [WORDS.cancel, WORDS.confirm], "the ask keeps its Cancel");
  } finally {
    d.panel.dispose();
  }
});

test("the refused state brings the panel's top into view as the focus goes to its line: the line's own focus scrolls nothing, so the line reads from its first word", async () => {
  const d = await drawn();
  try {
    d.panel.draw({ kind: "refused", line: HANDED });
    const line = d.by("ask-refused")!;
    /** What the panel did, in order: each focus of the line (and whether it may scroll), and each scroll of the panel. */
    const seen: string[] = [];
    const focusLine = line.focus as () => void;
    line.focus = (how?: { preventScroll?: boolean }) => {
      seen.push(`the line focused, preventScroll ${String(how?.preventScroll === true)}`);
      focusLine();
    };
    d.root.scrollIntoView = (how: unknown) => void seen.push(`the panel scrolled ${JSON.stringify(how)}`);
    d.panel.focus();
    assert.equal(d.page.active, line, "the focus on the line");
    assert.deepEqual(seen, ["the line focused, preventScroll true", 'the panel scrolled {"block":"start"}'], "the panel's top is brought into view, after the focus");
  } finally {
    d.panel.dispose();
  }
});

test("Tab from the refused line reaches OK: the line is out of the Tab order, OK is the next stop after it, and the panel holds no Tab", async () => {
  const d = await drawn();
  try {
    d.panel.draw({ kind: "refused", line: HANDED });
    d.panel.focus();
    const line = d.by("ask-refused")!;
    assert.equal(d.page.active, line, "the focus starts on the line");
    assert.equal(line.tabIndex, -1, "the line takes the focus from the panel only, never from Tab");
    assert.equal(nextStop(d.root, line), d.press(WORDS.ok), "the next stop after the line is OK");
    assert.equal(fire(line, "keydown", { key: "Tab" }).prevented, false, "Tab from the line goes on");
    assert.equal(fire(d.root, "keydown", { key: "Tab", target: line }).prevented, false, "the panel holds no Tab");
    assert.equal(d.out.cancelled, 0, "Tab goes nowhere back");
  } finally {
    d.panel.dispose();
  }
});

test("Escape anywhere in the refused panel goes back as OK does: the line has no key handler, so the panel's own keydown takes it", async () => {
  const d = await drawn();
  try {
    d.panel.draw({ kind: "refused", line: HANDED });
    d.panel.focus();
    const line = d.by("ask-refused")!;
    assert.equal(fire(d.root, "keydown", { key: "Enter", target: line }).prevented, false, "Enter on the line does nothing");
    assert.equal(d.out.cancelled, 0);
    assert.equal(fire(d.root, "keydown", { key: "Escape", target: line }).prevented, true, "Escape on the line is the panel's");
    assert.equal(d.out.cancelled, 1, "back, as OK goes");
    assert.deepEqual(d.out.confirmed, [], "nothing is handed over");
  } finally {
    d.panel.dispose();
  }
});

test("the Safari road: a show or a copy refused with master_password_only draws the refused state with its line, and a confirmed fill outside the login's sites with the fill's line", async () => {
  const m = await load();
  for (const act of ["show", "copy"] as const) {
    assert.deepEqual(m.safariRefusal(act, "master_password_only"), { draw: "refused", line: WORDS.safariOnly }, act);
  }
  assert.deepEqual(m.safariRefusal("other-site-fill", "master_password_only"), { draw: "refused", line: WORDS.safariFillOnly });
});

test("the Safari road, the other way: the show-or-copy line never for a fill, the fill's line never for a show, a copy or a fill within the login's sites, and neither for a failed or cancelled Face ID, an ask turned off, a vault that can't open, or any other code", async () => {
  const m = await load();
  const codes = ["master_password_only", "not_confirmed", "locked", "not_allowed", "ask_off", "ask_needed", "no_secret", "unreachable", "", undefined, null, 0];
  for (const act of ["show", "copy", "fill", "other-site-fill"] as const) {
    for (const code of codes) {
      const r = m.safariRefusal(act, code);
      const said = JSON.stringify(r);
      const showOrCopy = act === "show" || act === "copy";
      assert.equal(said.includes(WORDS.safariOnly), showOrCopy && code === "master_password_only", `${act} ${String(code)}: the show-or-copy line`);
      assert.equal(said.includes(WORDS.safariFillOnly), act === "other-site-fill" && code === "master_password_only", `${act} ${String(code)}: the fill's line`);
      if (act === "fill") assert.deepEqual(r, { draw: "today" }, `a fill within the login's sites keeps its own handling (${String(code)})`);
      else if (act === "other-site-fill" && code !== "master_password_only") assert.deepEqual(r, { draw: "today" }, `other-site-fill ${String(code)}: its own handling`);
      else if (showOrCopy && code === "not_confirmed") assert.deepEqual(r, { draw: "nothing" }, `${act}: Face ID's own sheet spoke, the popup says nothing`);
      else if (showOrCopy && code !== "master_password_only") assert.deepEqual(r, { draw: "today" }, `${act} ${String(code)}: today's handling`);
    }
  }
});

test("the extension's copy holds the rows this test pins, byte for byte", async () => {
  const T = await import("./copy.ts");
  const want: Record<string, string> = {
    ASK_TITLE_SHOW: WORDS.titleShow,
    ASK_TITLE_COPY: WORDS.titleCopy,
    ASK_TITLE_FILL: WORDS.titleFill,
    ASK_TITLE_SETTING_OFF: WORDS.titleSettingOff,
    ASK_LINE: WORDS.line,
    ASK_PASSWORD_FIELD: WORDS.field,
    ASK_CONFIRM: WORDS.confirm,
    ASK_CANCEL: WORDS.cancel,
    OK: WORDS.ok,
    ASK_WRONG_PASSWORD: WORDS.wrong,
    ASK_WAIT: WORDS.wait,
    ASK_WAIT_ONE: WORDS.waitOne,
    ASK_LOCKED_WRONG: WORDS.locked,
    ASK_SAFARI_MASTER_PASSWORD_ONLY: WORDS.safariOnly,
    ASK_SAFARI_FILL_MASTER_PASSWORD_ONLY: WORDS.safariFillOnly,
  };
  const have = T as unknown as Record<string, unknown>;
  assert.deepEqual(Object.fromEntries(Object.keys(want).map((k) => [k, have[k]])), want);
});
