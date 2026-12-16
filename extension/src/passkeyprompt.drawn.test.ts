// node --test. andvari's own passkey prompt window, drawn against a stand-in DOM and driven as a person drives it
// (testing/pkxpromptkit.ts). It pins what the relay tests cannot see, the prompt's look and words: the states and their
// words, the too-soon guard on the consent presses (it covers EXCLUDED's OK, any new call restarts its clock, and
// EXCLUDED's allow carries no master password), the focus, the site's account name as one safe line, and the unlock in
// place with the two-step code, cancelled on every way out of it.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import * as esbuild from "esbuild";
import * as copy from "./copy.ts";
import { TOO_MANY_WRONG_CODES } from "./copy.ts";
import { shownName } from "./itemtext.ts";
import { FORGET_SECOND_STEP_AFTER_MS, pressTooSoon } from "./unsavedarm.ts";
import type { PasskeyPromptAnswer } from "./passkeyprompt.ts";
import { ACCOUNT, call, kit, type FakeElement, type Kit } from "./testing/pkxpromptkit.ts";

const GUARD = FORGET_SECOND_STEP_AFTER_MS;
const SITE = "login.example.com";
const VAULT = "lee@example.com on https://vault.example.com";
const FIELD_LABEL = "Master password for lee@example.com on https://vault.example.com";

/** The question line (or the last state's line) as drawn. */
const question = (k: Kit): FakeElement => k.one("pk-q");
const yes = (k: Kit): FakeElement => k.one("pk-yes");
const other = (k: Kit): FakeElement => k.one("pk-other");
const texts = (k: Kit, c: string): string[] => k.each(c).map((e) => e.textContent);

/** A consent press is dimmed with aria-disabled, stays focusable, and never takes the disabled attribute. */
function dimmed(b: FakeElement): boolean {
  assert.equal(b.hasAttribute("disabled"), false, "never the disabled attribute");
  return b.getAttribute("aria-disabled") === "true";
}

test("pressTooSoon: a key repeat, and any press begun under FORGET_SECOND_STEP_AFTER_MS after the ask stood, is too soon", async () => {
  assert.equal(GUARD, 1000);
  assert.equal(pressTooSoon("repeat", 0), true, "a key repeat never counts");
  assert.equal(pressTooSoon(-1, 0), true, "a press begun before the ask stood never counts");
  assert.equal(pressTooSoon(GUARD - 1, 0), true, "under the guard");
  assert.equal(pressTooSoon(GUARD, 0), false, "at the guard");
  assert.equal(pressTooSoon(GUARD + 5000, 0), false, "after it");
});

test("create: the question's words, the site's account name apart as its own line, focus on the question, never on the yes press", async () => {
  const k = kit();
  void k.ask(call());
  assert.equal(question(k).textContent, `Create a passkey for ${SITE}?`);
  assert.equal(question(k).tabIndex, -1, "the question's first line takes the focus (tabindex -1)");
  assert.equal(k.doc.activeElement, question(k), "focus on the question");
  assert.deepEqual(texts(k, "pk-line"), ["Account on the site: lee", `Will be saved in your personal vault: ${VAULT}`]);
  assert.deepEqual(texts(k, "pk-site-words"), ["lee"], "the site's words in their own element");
  assert.equal(k.each("pk-site-words")[0]!.hasClass("pk-label"), false);
  assert.equal(yes(k).textContent, "Create passkey");
  assert.equal(other(k).textContent, "Other options");
  assert.equal(other(k).hasClass("ghost"), true, "Other options is a second press");
  assert.ok(!/danger|err|failed/.test(other(k).className), "Other options is never red");
  const order = k.one("pk-presses").children;
  assert.deepEqual([order[0], order[1]], [yes(k), other(k)], "the main press first (on top when stacked)");
  assert.notEqual(k.doc.activeElement, yes(k));
  assert.equal(k.each("pk-pw").length, 0, "no master-password field when the call does not ask for it");
});

test("the guard: a press begun under 1000 ms after the question stood answers nothing, and draws nothing", async () => {
  const k = kit();
  void k.ask(call());
  assert.equal(dimmed(yes(k)), true, "dimmed while the guard runs");
  k.advance(GUARD - 1);
  const before = k.root.textContent;
  await k.press(yes(k));
  assert.deepEqual(k.answers.length, 0);
  assert.equal(k.root.textContent, before, "an early click draws nothing");
  assert.equal(dimmed(yes(k)), true);
});

test("the guard: a key repeat answers nothing, even long after the question stood", async () => {
  const k = kit();
  void k.ask(call());
  k.advance(GUARD * 3);
  await k.enter(yes(k), true);
  assert.equal(k.answers.length, 0);
});

test("the guard: a press that began under 1000 ms after the question stood never counts, even if it ends after", async () => {
  const k = kit();
  void k.ask(call());
  k.advance(GUARD / 2);
  yes(k).fire("pointerdown");
  k.advance(GUARD);
  await k.click(yes(k));
  assert.equal(k.answers.length, 0);
});

test("the guard: a press at 1000 ms or later answers allow; a click with no press after 1000 ms counts", async () => {
  const k = kit();
  const p = k.ask(call());
  k.advance(GUARD);
  assert.equal(dimmed(yes(k)), false, "live once the guard has passed");
  await k.press(yes(k));
  assert.deepEqual(await p, { kind: "allow", choice: null });
  assert.equal(dimmed(yes(k)), true, "dimmed again while the create waits for its last state");
  await k.press(yes(k));
  assert.equal(k.answers.length, 1, "one answer only");

  const k2 = kit();
  const p2 = k2.ask(call({ kind: "signIn", accountName: null, candidates: [{ ref: "r1", accountName: "sam" }] }));
  k2.advance(GUARD + 200);
  yes(k2).click();
  assert.deepEqual(await p2, { kind: "allow", choice: "r1" });
});

test("sign-in, one passkey fits: the question's words, its stored user name as the account line, and the allow names it", async () => {
  const k = kit();
  const ref = { token: 7 };
  const p = k.ask(call({ kind: "signIn", accountName: null, candidates: [{ ref, accountName: "sam@example.com" }] }));
  assert.equal(question(k).textContent, `Sign in to ${SITE} with a passkey?`);
  assert.deepEqual(texts(k, "pk-line"), ["Account on the site: sam@example.com", `From your personal vault: ${VAULT}`]);
  assert.equal(yes(k).textContent, "Sign in");
  k.advance(GUARD);
  await k.press(yes(k));
  const a = await p;
  assert.equal(a.kind, "allow");
  assert.equal((a as { choice: unknown }).choice, ref, "the worker's own token, unchanged");
});

test("sign-in, several fit: the question's words and a list; Sign in is live only once a row is chosen and the guard has passed", async () => {
  const k = kit();
  const p = k.ask(call({ kind: "signIn", accountName: null, candidates: [{ ref: "a", accountName: "sam" }, { ref: "b", accountName: "kim" }] }));
  assert.equal(question(k).textContent, `Sign in to ${SITE} with a passkey?`);
  assert.equal(k.one("pk-choose").textContent, "Choose an account on the site");
  assert.deepEqual(texts(k, "pk-row"), ["sam", "kim"]);
  assert.equal(k.one("pk-rows").getAttribute("role"), "radiogroup");
  assert.deepEqual(texts(k, "pk-vault"), [`From your personal vault: ${VAULT}`]);
  k.advance(GUARD);
  assert.equal(dimmed(yes(k)), true, "no row chosen: still dimmed");
  await k.press(yes(k));
  assert.equal(k.answers.length, 0, "nothing answered without a row");
  k.each("pk-row")[1]!.click();
  assert.equal(k.each("pk-row")[1]!.getAttribute("aria-checked"), "true");
  assert.equal(dimmed(yes(k)), false);
  await k.press(yes(k));
  assert.deepEqual(await p, { kind: "allow", choice: "b" });
});

test("a row chosen before the guard has passed leaves Sign in dimmed until it has", async () => {
  const k = kit();
  void k.ask(call({ kind: "signIn", accountName: null, candidates: [{ ref: "a", accountName: "sam" }, { ref: "b", accountName: "kim" }] }));
  k.advance(100);
  k.each("pk-row")[0]!.click();
  assert.equal(dimmed(yes(k)), true);
  await k.press(yes(k));
  assert.equal(k.answers.length, 0);
  k.advance(GUARD);
  assert.equal(dimmed(yes(k)), false);
});

test("the site's account name is one safe line: shownName of its NFKC fold, no line break, control or bidi character", async () => {
  const raw = `${String.fromCharCode(0x202e)}lee${String.fromCharCode(0x0a)}admin${String.fromCharCode(0x07)}${String.fromCharCode(0xff21)}${"x".repeat(300)}`;
  const k = kit();
  void k.ask(call({ accountName: raw }));
  const shown = k.one("pk-site-words").textContent;
  assert.equal(shown, shownName(raw.normalize("NFKC")));
  const bad = [...shown].map((ch) => ch.codePointAt(0)!).filter((c) => c < 0x20 || c === 0x7f || (c >= 0x202a && c <= 0x202e) || (c >= 0x2066 && c <= 0x2069));
  assert.deepEqual(bad, [], "no control, line-break or bidi character");
  assert.ok(shown.length < raw.length, "capped in length");
  assert.ok(shown.includes("A"), "the NFKC fold (full-width A to A)");
  const k2 = kit();
  void k2.ask(call({ kind: "signIn", accountName: null, candidates: [{ ref: 1, accountName: raw }, { ref: 2, accountName: "kim" }] }));
  assert.equal(k2.each("pk-site-words")[0]!.textContent, shownName(raw.normalize("NFKC")), "a row's name too");
});

test("a create with no account name from the site draws no account line", async () => {
  const k = kit();
  void k.ask(call({ accountName: null }));
  assert.deepEqual(texts(k, "pk-line"), [`Will be saved in your personal vault: ${VAULT}`]);
});

test("verify: the confirm line above the master-password field; the allow carries what was typed, and only with something typed", async () => {
  const k = kit();
  const p = k.ask(call({ verify: true }));
  assert.equal(k.one("pk-verify").textContent, `Confirm it's you to create a passkey for ${SITE}`);
  assert.equal(k.one("pk-field-label").textContent, FIELD_LABEL);
  assert.equal(k.doc.activeElement, question(k), "focus on the question, not the field, when unlocked");
  k.advance(GUARD);
  assert.equal(dimmed(yes(k)), true, "dimmed with an empty field");
  await k.press(yes(k));
  assert.equal(k.answers.length, 0);
  const pw = k.one("pk-pw");
  pw.value = "hunter2";
  pw.fire("input");
  assert.equal(dimmed(yes(k)), false);
  await k.press(yes(k));
  assert.deepEqual(await p, { kind: "allow", choice: null, masterPassword: "hunter2" });
  assert.equal(pw.value, "", "the field is emptied once answered");

  const k2 = kit();
  const p2 = k2.ask(call({ kind: "signIn", accountName: null, verify: true, candidates: [{ ref: "r", accountName: "sam" }] }));
  assert.equal(k2.one("pk-verify").textContent, `Confirm it's you to sign in to ${SITE}`);
  k2.one("pk-pw").value = "pw";
  k2.one("pk-pw").fire("input");
  k2.advance(100);
  await k2.key(k2.one("pk-pw"), { key: "Enter", repeat: false });
  assert.equal(k2.answers.length, 0, "Enter in the field too soon answers nothing");
  k2.advance(GUARD);
  await k2.key(k2.one("pk-pw"), { key: "Enter", repeat: true });
  assert.equal(k2.answers.length, 0, "a held Enter's repeat answers nothing");
  await k2.key(k2.one("pk-pw"), { key: "Enter", repeat: false });
  assert.deepEqual(await p2, { kind: "allow", choice: "r", masterPassword: "pw" });
});

test("asked again after a wrong master password: the wrong-password line in red under the field, outlined red, emptied and focused; the guard's clock starts again", async () => {
  const k = kit();
  const first = call({ verify: true });
  const p1 = k.ask(first);
  k.advance(GUARD);
  k.one("pk-pw").value = "wrong";
  k.one("pk-pw").fire("input");
  await k.press(yes(k));
  await p1;
  assert.equal(k.each("pk-msg").length, 0, "no wrong line on the first ask");
  const p2 = k.ask({ ...first });
  assert.deepEqual(texts(k, "pk-msg"), ["That master password isn't right. Try again."]);
  assert.equal(k.one("pk-msg").getAttribute("role"), "alert");
  assert.equal(k.one("pk-verify").textContent, `Confirm it's you to create a passkey for ${SITE}`);
  // As the unlock in place draws a wrong password: the line under the field, in red; the field outlined red
  // (aria-invalid), empty, and holding the focus.
  const shownOrder = k.root.all().filter((e) => e.shownUnder(k.root));
  const field = k.one("pk-pw");
  assert.ok(shownOrder.indexOf(k.one("pk-msg")) > shownOrder.indexOf(field), "the line stands under the field");
  assert.ok(shownOrder.indexOf(k.one("pk-msg")) > shownOrder.indexOf(k.one("pk-field-label")), "not above its label");
  assert.equal(k.one("pk-msg").hasClass("err"), true, "in red");
  assert.equal(field.getAttribute("aria-invalid"), "true", "the field is outlined red");
  assert.equal(field.getAttribute("aria-describedby"), k.one("pk-msg").id, "the field names the line");
  assert.equal(field.value, "", "emptied");
  assert.equal(k.doc.activeElement, field, "the focus goes back into the field");
  assert.equal(dimmed(yes(k)), true, "the re-ask is a new question: dimmed again");
  k.one("pk-pw").value = "right";
  k.one("pk-pw").fire("input");
  k.advance(GUARD - 1);
  await k.press(yes(k));
  assert.equal(k.answers.length, 1, "a press under 1000 ms after the re-ask answers nothing");
  k.advance(1);
  await k.press(yes(k));
  assert.deepEqual(await p2, { kind: "allow", choice: null, masterPassword: "right" });
  const p3 = k.ask(call({ verify: false }));
  assert.equal(k.each("pk-msg").length, 0, "a call that asks for no master password says nothing about a wrong one");
  void p3;
  const p4 = k.ask(call({ verify: true }));
  assert.equal(k.one("pk-pw").getAttribute("aria-invalid"), null, "a first ask's field is not outlined red");
  assert.equal(k.doc.activeElement, question(k), "and the question takes the focus");
  void p4;
});

test("the lines focused by code (the question line, the last-state line) draw no ring; presses and fields keep theirs", async () => {
  // A line focused by code (tabindex -1) is not a control, so it draws no focus ring; every press
  // and field keeps the ring popup.css gives it.
  const html = readFileSync(new URL("../passkey-prompt.html", import.meta.url), "utf8");
  const css = html.slice(html.indexOf("<style>") + "<style>".length, html.indexOf("</style>")).replace(/\/\*[\s\S]*?\*\//g, "");
  const rules = [...css.matchAll(/([^{}]+)\{([^}]*)\}/g)].map((m) => ({ sel: m[1]!.trim(), body: m[2]! }));
  const noRing = rules.filter((r) => /outline\s*:\s*(none|0)\b/.test(r.body));
  assert.ok(noRing.length > 0, "a rule takes the ring away");
  const selectors = noRing.flatMap((r) => r.sel.split(",").map((s) => s.trim()));
  for (const s of [".pk-q:focus", ".pk-q:focus-visible"]) assert.ok(selectors.includes(s), `${s} draws no ring`);
  for (const s of selectors) assert.match(s, /^\.pk-q(\.[a-z-]+)?:focus(-visible)?$/, `only the code-focused lines lose the ring, not ${s}`);
  const ringed = rules.filter((r) => /\.pk-q[^,{]*:focus-visible/.test(r.sel) && /outline\s*:\s*[0-9]/.test(r.body));
  assert.deepEqual(ringed, [], "no ring drawn on the question line by this page");
  // Every line focused by code is a .pk-q line: the question and every last state.
  const k = kit();
  void k.ask(call());
  assert.equal(k.doc.activeElement!.hasClass("pk-q"), true);
  k.prompt.end("notSaved", SITE);
  assert.equal(k.doc.activeElement!.hasClass("pk-q"), true);
  assert.equal(k.doc.activeElement!.tabIndex, -1);
});

test("any new call restarts the guard's clock, the same fields or not", async () => {
  const k = kit();
  const c = call({ kind: "signIn", accountName: null, candidates: [{ ref: "a", accountName: "sam" }] });
  void k.ask(c);
  k.advance(GUARD - 10);
  void k.ask({ ...c });
  k.advance(20);
  await k.press(yes(k));
  assert.equal(k.answers.filter((a) => a.kind === "allow").length, 0, "1010 ms after the first question, 20 ms after the second: too soon");
  k.advance(GUARD);
  await k.press(yes(k));
  assert.equal(k.answers.filter((a) => a.kind === "allow").length, 1);
});

test("locked: the unlock question's words, focus on the master-password field, Unlock unguarded, and the answer is unlocked", async () => {
  const k = kit();
  const p = k.ask(call({ locked: true, accountName: "lee" }));
  assert.equal(question(k).textContent, `Unlock andvari to create a passkey for ${SITE}.`);
  assert.equal(k.one("pk-field-label").textContent, FIELD_LABEL);
  assert.equal(k.doc.activeElement, k.one("pk-pw"), "focus on the field");
  assert.equal(k.one("pk-unlock").textContent, "Unlock");
  assert.equal(other(k).textContent, "Other options");
  assert.equal(k.each("pk-yes").length, 0, "no consent press on a locked call");
  k.one("pk-pw").value = "hunter2";
  await k.press(k.one("pk-unlock"));
  await k.settle();
  assert.deepEqual(k.unlocks, [{ email: "lee@example.com", password: "hunter2" }]);
  assert.deepEqual(await p, { kind: "unlocked" });

  const k2 = kit();
  void k2.ask(call({ kind: "signIn", accountName: null, locked: true }));
  assert.equal(question(k2).textContent, `Unlock andvari to sign in to ${SITE} with a passkey.`);
});

test("locked: a wrong master password takes the extension's own unlock line and stays", async () => {
  const k = kit();
  void k.ask(call({ locked: true }));
  k.unlockReply.push({ ok: false, code: "bad_credentials" });
  k.one("pk-pw").value = "nope";
  k.one("pk-pw").fire("keydown", { key: "Enter", repeat: false });
  await k.settle();
  assert.deepEqual(texts(k, "pk-msg"), ["Wrong email or master password."]);
  assert.equal(k.one("pk-msg").getAttribute("role"), "alert");
  assert.equal(k.answers.length, 0);
  assert.equal(k.one("pk-pw").selected, 1, "the field selected for another try");
});

test("after an unlock in place, the next question takes the focus, and a held Enter or a press too soon answers nothing", async () => {
  const k = kit();
  const p = k.ask(call({ locked: true }));
  k.one("pk-pw").value = "hunter2";
  k.one("pk-pw").fire("keydown", { key: "Enter", repeat: false });
  await k.settle();
  assert.deepEqual(await p, { kind: "unlocked" });
  k.advance(GUARD * 5);
  const p2 = k.ask(call());
  assert.equal(k.doc.activeElement, question(k), "the question takes the focus");
  k.doc.activeElement!.fire("keydown", { key: "Enter", repeat: true });
  await k.enter(yes(k), true);
  assert.equal(k.answers.length, 1, "a held Enter never answers the new question");
  k.advance(GUARD - 1);
  await k.enter(yes(k));
  assert.equal(k.answers.length, 1, "a fresh Enter under 1000 ms after the new question answers nothing");
  k.advance(1);
  await k.enter(yes(k));
  assert.deepEqual(await p2, { kind: "allow", choice: null });
});

test("two-step: the unlock's code step in the window, with the popup's own words; three bad codes end it", async () => {
  const k = kit();
  const p = k.ask(call({ locked: true }));
  k.unlockReply.push({ ok: false, code: "totp_required" });
  k.one("pk-pw").value = "hunter2";
  await k.press(k.one("pk-unlock"));
  await k.settle();
  assert.deepEqual(texts(k, "pk-msg"), ["Enter the 6-digit code from your authenticator app."]);
  assert.equal(k.one("pk-msg").getAttribute("role"), "status", "the instruction is polite, not an error");
  assert.equal(k.one("pk-field-label").textContent, "One-time code");
  assert.equal(k.each("pk-pw").length, 0, "the password field is put away");
  assert.equal(k.doc.activeElement, k.one("pk-code"));
  assert.equal(k.one("pk-verify-code").textContent, "Verify");
  k.one("pk-code").value = "12";
  await k.press(k.one("pk-verify-code"));
  await k.settle();
  assert.deepEqual(texts(k, "pk-msg"), ["Enter all 6 digits of the code."]);
  assert.deepEqual(k.codes, []);
  k.codeReply.push({ ok: false, code: "totp_bad_code" }, { ok: false, code: "totp_bad_code" });
  for (let i = 0; i < 2; i++) {
    k.one("pk-code").value = "123 456";
    await k.press(k.one("pk-verify-code"));
    await k.settle();
  }
  assert.deepEqual(k.codes, ["123456", "123456"]);
  assert.equal(k.one("pk-msg").textContent.startsWith("That code didn"), true, "the popup's bad-code line");
  k.one("pk-code").value = "654321";
  await k.press(k.one("pk-verify-code"));
  await k.settle();
  assert.deepEqual(await p, { kind: "unlocked" });

  const k2 = kit();
  void k2.ask(call({ locked: true }));
  k2.unlockReply.push({ ok: false, code: "totp_required" });
  k2.one("pk-pw").value = "hunter2";
  await k2.press(k2.one("pk-unlock"));
  await k2.settle();
  k2.codeReply.push({ ok: false, code: "totp_bad_code" }, { ok: false, code: "totp_bad_code" }, { ok: false, code: "totp_bad_code" });
  for (let i = 0; i < 3; i++) {
    k2.one("pk-code").value = "000000";
    await k2.press(k2.one("pk-verify-code"));
    await k2.settle();
  }
  assert.equal(k2.cancels, 1, "the code step is ended in the worker");
  assert.deepEqual(texts(k2, "pk-msg"), [TOO_MANY_WRONG_CODES]);
  assert.equal(k2.doc.activeElement, k2.one("pk-pw"), "back to the master password");
  assert.equal(k2.answers.length, 0);
});

/** A locked call whose unlock answered totp_required: the window is in the code step. */
async function inCodeStep(): Promise<{ k: Kit; p: Promise<PasskeyPromptAnswer> }> {
  const k = kit();
  const p = k.ask(call({ locked: true }));
  k.unlockReply.push({ ok: false, code: "totp_required" });
  k.one("pk-pw").value = "hunter2";
  await k.press(k.one("pk-unlock"));
  await k.settle();
  assert.equal(k.doc.activeElement, k.one("pk-code"), "in the code step");
  assert.equal(k.cancels, 0, "nothing cancelled yet");
  return { k, p };
}

test("two-step: Escape during the code step ends it in the worker, and answers timeout", async () => {
  const { k, p } = await inCodeStep();
  await k.key(k.one("pk-code"), { key: "Escape" });
  assert.equal(k.cancels, 1, "the started code step is cancelled");
  assert.deepEqual(await p, { kind: "timeout" });
  assert.equal(k.closes, 1);
});

test("two-step: every other leave of a started code step ends it too: Other options, the window closing, a new call, a last state", async () => {
  {
    const { k, p } = await inCodeStep();
    await k.press(k.one("pk-other"));
    assert.equal(k.cancels, 1, "Other options");
    assert.deepEqual(await p, { kind: "deny" });
  }
  {
    const { k, p } = await inCodeStep();
    k.prompt.windowClosing();
    await k.settle();
    assert.equal(k.cancels, 1, "the window closing");
    assert.deepEqual(await p, { kind: "timeout" });
  }
  {
    const { k, p } = await inCodeStep();
    void k.ask(call());
    await k.settle();
    assert.equal(k.cancels, 1, "a new call");
    assert.deepEqual(await p, { kind: "timeout" });
  }
  {
    const { k, p } = await inCodeStep();
    k.prompt.end("siteGone", SITE);
    await k.settle();
    assert.equal(k.cancels, 1, "a last state");
    assert.deepEqual(await p, { kind: "timeout" });
    k.prompt.windowClosing();
    await k.settle();
    assert.equal(k.cancels, 1, "a code step is cancelled once");
  }
  {
    // A code step that ended well, or was never started, has nothing to cancel.
    const { k, p } = await inCodeStep();
    k.one("pk-code").value = "123456";
    await k.press(k.one("pk-verify-code"));
    await k.settle();
    assert.deepEqual(await p, { kind: "unlocked" });
    k.prompt.windowClosing();
    await k.settle();
    const k2 = kit();
    void k2.ask(call({ locked: true }));
    await k2.key(k2.one("pk-pw"), { key: "Escape" });
    assert.equal(k.cancels + k2.cancels, 0, "nothing to cancel");
  }
});

test("EXCLUDED: the line names the site, OK guarded, and its allow carries no master password even when the call asks for one", async () => {
  const k = kit();
  const p = k.ask(call({ excluded: true, verify: true }));
  assert.equal(question(k).textContent, `andvari already has a passkey for your account on ${SITE}, so no new one was created.`);
  const k2 = kit();
  void k2.ask(call({ excluded: true, site: "shop.example.org" }));
  assert.equal(question(k2).textContent, "andvari already has a passkey for your account on shop.example.org, so no new one was created.", "the site is the call's own");
  assert.equal(k.doc.activeElement, question(k));
  assert.equal(yes(k).textContent, "OK");
  assert.equal(other(k).textContent, "Other options");
  assert.equal(k.each("pk-pw").length, 0, "no master-password field");
  assert.equal(dimmed(yes(k)), true);
  k.advance(GUARD - 1);
  await k.press(yes(k));
  assert.equal(k.answers.length, 0, "too soon: nothing");
  k.advance(1);
  await k.press(yes(k));
  assert.deepEqual(await p, { kind: "allow", choice: null });
});

test("Other options hands the request on at once, unguarded, in every state", async () => {
  for (const c of [call(), call({ verify: true }), call({ locked: true }), call({ excluded: true }), call({ kind: "signIn", accountName: null, candidates: [{ ref: 1, accountName: "a" }, { ref: 2, accountName: "b" }] })]) {
    const k = kit();
    const p = k.ask(c);
    assert.equal(other(k).getAttribute("aria-disabled"), null, "never dimmed");
    await k.press(other(k));
    assert.deepEqual(await p, { kind: "deny" });
  }
});

test("Escape does what closing the window does: the refusal (timeout), never the hand-on", async () => {
  const k = kit();
  const p = k.ask(call());
  question(k).fire("keydown", { key: "Escape" });
  assert.deepEqual(await p, { kind: "timeout" });
  assert.equal(k.closes, 1);
  assert.equal(k.cancels, 0, "no code step was started, so none is cancelled");
});

test("the last states: saved, replaced, not kept, site gone and locked after wrong passwords, each with OK that closes the window", async () => {
  const cases: [Parameters<Kit["prompt"]["end"]>[0], string, boolean][] = [
    ["saved", `Passkey for ${SITE} saved in your personal vault.`, false],
    ["replaced", `Passkey for ${SITE} saved in your personal vault, replacing the earlier one.`, false],
    ["notSaved", `andvari couldn't make sure the passkey for ${SITE} was saved, so the site wasn't given one. Try again from the page.`, true],
    ["siteGone", `${SITE} stopped waiting, so andvari didn't answer it. Try again from the page.`, true],
    ["lockedAfterWrong", "andvari locked because the master password was wrong 5 times. Unlock with your master password to carry on.", true],
  ];
  for (const [end, words, red] of cases) {
    const k = kit();
    void k.ask(call());
    k.prompt.end(end, SITE);
    assert.equal(question(k).textContent, words, end);
    assert.equal(question(k).hasClass("pk-failed"), red, `${end}: red words only for a failed answer`);
    assert.equal(k.doc.activeElement, question(k), `${end}: the line takes the focus`);
    assert.equal(k.prompt.ended, true);
    assert.deepEqual(texts(k, "primary"), ["OK"], `${end}: OK is the one press`);
    assert.equal(k.each("pk-other").length, 0);
    await k.press(k.one("pk-ok"));
    assert.equal(k.closes, 1, `${end}: OK closes the window`);
  }
});

test("the site stops waiting while a question waits: the site-gone line stands where the question stood, and the question is over", async () => {
  const k = kit();
  const p = k.ask(call({ verify: true }));
  k.one("pk-pw").value = "half-typed";
  k.prompt.end("siteGone", SITE);
  assert.equal((await p).kind, "timeout");
  assert.equal(k.each("pk-pw").length, 0);
  assert.equal(question(k).textContent, `${SITE} stopped waiting, so andvari didn't answer it. Try again from the page.`);
});

/** The two last states for a site that left while its new passkey was being saved, and their words for [site]. */
const SAVED_SITE_GONE = (site: string): [Parameters<Kit["prompt"]["end"]>[0], string][] => [
  [
    "savedSiteGone",
    `andvari saved a passkey for ${site} in a new login in your personal vault, but the site stopped waiting before it got it. The passkey most likely isn't set up on the site, so you can delete that login.`,
  ],
  [
    "replacedSiteGone",
    `andvari replaced your passkey for ${site}, but the site stopped waiting before it got the new one, so signing in there with a passkey may not work. The earlier passkey is in the login's history, which keeps its last 10 versions until the vault's key is changed. You can restore it from there.`,
  ],
];

test("the site left while its passkey was being saved: saved, or replacing an earlier one, each draws its line with the site, in red, focused, and OK closes the window", async () => {
  for (const site of [SITE, "shop.example.org"]) {
    for (const [end, words] of SAVED_SITE_GONE(site)) {
      const k = kit();
      const p = k.ask(call({ site }));
      k.advance(GUARD);
      await k.press(yes(k));
      assert.deepEqual(await p, { kind: "allow", choice: null }, `${end}: the create was allowed`);
      k.prompt.end(end, site);
      assert.equal(question(k).textContent, words, `${end} for ${site}`);
      assert.equal(question(k).hasClass("pk-failed"), true, `${end}: red words, as the site-gone line`);
      assert.equal(question(k).tabIndex, -1, `${end}: the line is focused by code`);
      assert.equal(k.doc.activeElement, question(k), `${end}: the line takes the focus`);
      assert.equal(k.prompt.ended, true);
      assert.deepEqual(texts(k, "primary"), ["OK"], `${end}: OK is the one press`);
      assert.equal(k.each("pk-other").length, 0);
      assert.equal(k.each("pk-yes").length, 0, `${end}: the question's press is gone`);
      assert.equal(k.closes, 0, `${end}: the window stays until OK`);
      await k.press(k.one("pk-ok"));
      assert.equal(k.closes, 1, `${end}: OK closes the window`);
      assert.equal(k.answers.length, 1, `${end}: nothing answered after the allow`);
    }
  }
});

test("the two saved-but-site-gone lines are copy.ts's approved rows, each with its plain comment", async () => {
  const [[, saved], [, replaced]] = SAVED_SITE_GONE("{0}");
  assert.equal(copy.PASSKEY_PROMPT_SAVED_SITE_GONE, saved);
  assert.equal(copy.PASSKEY_PROMPT_REPLACED_SITE_GONE, replaced);
  const lines = readFileSync(new URL("./copy.ts", import.meta.url), "utf8").split("\n");
  for (const name of ["PASSKEY_PROMPT_SAVED_SITE_GONE", "PASSKEY_PROMPT_REPLACED_SITE_GONE"]) {
    const at = lines.findIndex((l) => l.startsWith(`export const ${name} = `));
    assert.ok(at > 0, `${name} is a copy.ts row`);
    assert.match(lines[at - 1]!, /^\/\*\* Approved wording: .*\bstopped waiting\b.*\{0\} the site\. \*\/$/, `${name}: says when it shows`);
  }
});

/** The last state when the answer to the save was lost, so andvari can't tell whether it saved; its words for [site]. */
const CANNOT_TELL = (site: string): string =>
  `andvari couldn't tell whether it saved your passkey for ${site}, so the site wasn't given one. Check your personal vault: a new login may hold it, or it may have replaced your earlier passkey. If it did, the earlier one is in the login's history, which keeps its last 10 versions until the vault's key is changed.`;

test("the answer to the save was lost: the cannot-tell line with the site, in red, focused, and OK closes the window", async () => {
  for (const site of [SITE, "shop.example.org"]) {
    const k = kit();
    const p = k.ask(call({ site }));
    k.advance(GUARD);
    await k.press(yes(k));
    assert.deepEqual(await p, { kind: "allow", choice: null }, "the create was allowed");
    k.prompt.end("cannotTell", site);
    assert.equal(question(k).textContent, CANNOT_TELL(site), `cannotTell for ${site}`);
    assert.equal(question(k).hasClass("pk-failed"), true, "red words: the site was refused");
    assert.equal(question(k).tabIndex, -1, "the line is focused by code");
    assert.equal(k.doc.activeElement, question(k), "the line takes the focus");
    assert.equal(k.prompt.ended, true);
    assert.deepEqual(texts(k, "primary"), ["OK"], "OK is the one press");
    assert.equal(k.each("pk-other").length, 0);
    assert.equal(k.each("pk-yes").length, 0, "the question's press is gone");
    assert.equal(k.closes, 0, "the window stays until OK");
    await k.press(k.one("pk-ok"));
    assert.equal(k.closes, 1, "OK closes the window");
    assert.equal(k.answers.length, 1, "nothing answered after the allow");
  }
});

test("the cannot-tell line is copy.ts's approved row, with its plain comment", async () => {
  assert.equal(copy.PASSKEY_PROMPT_CANNOT_TELL, CANNOT_TELL("{0}"));
  const lines = readFileSync(new URL("./copy.ts", import.meta.url), "utf8").split("\n");
  const at = lines.findIndex((l) => l.startsWith("export const PASSKEY_PROMPT_CANNOT_TELL = "));
  assert.ok(at > 0, "PASSKEY_PROMPT_CANNOT_TELL is a copy.ts row");
  assert.match(lines[at - 1]!, /^\/\*\* Approved wording: .*\banswer\b.*\blost\b.*\{0\} the site\. \*\/$/, "says when it shows");
});

test("the window's sources are ASCII, and its entry bundles as build.mjs bundles it", async () => {
  for (const f of ["passkeyprompt.ts", "passkeypromptwindow.ts", "passkeyprompt.drawn.test.ts", "testing/pkxpromptkit.ts", "../passkey-prompt.html"]) {
    const text = readFileSync(new URL(f, import.meta.url), "utf8");
    let wide = -1;
    for (let i = 0; i < text.length && wide < 0; i++) if (text.charCodeAt(i) >= 128) wide = i;
    assert.equal(wide, -1, `${f} is ASCII`);
  }
  const out = await esbuild.build({
    entryPoints: [new URL("./passkeypromptwindow.ts", import.meta.url).pathname],
    bundle: true,
    write: false,
    format: "esm",
    target: "es2022",
    logLevel: "silent",
    define: { __ANDVARI_TARGET__: '"chrome"', __ANDVARI_PASSKEYS_ENABLED__: "true", __ANDVARI_CARDFILL__: "true", __ANDVARI_UITEST_PROVIDER__: '""', __ANDVARI_PROVIDER_TEST_HOSTS__: "false", __ANDVARI_TEST_SERVER__: "null", __ANDVARI_CHROME_STORE__: "false" },
  });
  const js = out.outputFiles[0]!.text;
  assert.ok(js.includes("andvari-passkey-prompt"), "the window's port");
  assert.ok(js.includes("Create passkey"), "the prompt's words are in the bundle");
  const html = readFileSync(new URL("../passkey-prompt.html", import.meta.url), "utf8");
  assert.ok(html.includes('<script type="module" src="passkey-prompt.js"></script>'), "the page loads the bundle build.mjs names passkey-prompt");
  assert.ok(html.includes('<script src="theme-boot.js"></script>'), "the pre-paint theme stamp");
  assert.ok(!/<script>/.test(html), "no inline script (the extension pages' CSP)");
  void ACCOUNT;
});

test("the andvari account's form, \"{email} on {server}\", is copy.ts's line, never words written in the prompt's code", async () => {
  assert.equal(copy.PASSKEY_PROMPT_ACCOUNT_ON, "{0} on {1}");
  const src = readFileSync(new URL("./passkeyprompt.ts", import.meta.url), "utf8");
  assert.ok(!src.includes('"{0} on {1}"'), "no inline form");
  assert.ok(src.includes("T.PASSKEY_PROMPT_ACCOUNT_ON"), "the prompt takes the copy line");
  const k = kit();
  void k.ask(call(), { email: "lee@example.com", serverName: "Home", serverOrigin: "https://vault.example.com" });
  assert.deepEqual(texts(k, "pk-vault"), ["Will be saved in your personal vault: lee@example.com on Home (https://vault.example.com)"]);
});

/** Words that mark a comment as a note between the people who built it: a date, an internal id or a team name. */
const NOTE_MARKS = [
  /\b\d{1,2} (?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\b/,
  /\bPK-X\b/,
  /\bpq\b/,
  /\bbatch-\d/,
  /\b1\d\d-\d+[a-z]?\b/,
  /\brule \d/i,
  /\bbrand\b/i,
  /\bvoice\b/i,
  /\(security\b/i,
  /\bsecurity's\b/i,
];

test("the prompt's comments say what the code does, with no dates, ids or names of who asked", async () => {
  const marked = (where: string, text: string): string[] => NOTE_MARKS.filter((m) => m.test(text)).map((m) => `${where}: ${m}`);
  const found: string[] = [];
  for (const f of ["passkeyprompt.ts", "passkeypromptwindow.ts", "../passkey-prompt.html"]) {
    for (const [i, line] of readFileSync(new URL(f, import.meta.url), "utf8").split("\n").entries()) found.push(...marked(`${f}:${i + 1}`, line));
  }
  const lines = readFileSync(new URL("./copy.ts", import.meta.url), "utf8").split("\n");
  const header = lines.findIndex((l) => l.startsWith("/* ---- The passkey prompt"));
  assert.ok(header > 0, "copy.ts's section of the prompt's lines");
  found.push(...marked(`copy.ts:${header + 1}`, lines[header]!));
  let rows = 0;
  for (const [i, line] of lines.entries()) {
    if (!line.startsWith("export const PASSKEY_PROMPT_")) continue;
    rows++;
    const doc = lines[i - 1]!;
    assert.match(doc, /^\/\*\* Approved wording\b.*\*\/$/, `${line.slice(13, 60)}: a one-line doc comment, marked`);
    found.push(...marked(`copy.ts:${i}`, doc));
    // The wrong-password line is drawn under the field, and its comment says so.
    if (line.startsWith("export const PASSKEY_PROMPT_WRONG_PASSWORD ") && !(doc.includes("under the field") && !doc.includes("above"))) {
      found.push(`copy.ts:${i}: PASSKEY_PROMPT_WRONG_PASSWORD's comment does not say "under the field"`);
    }
  }
  assert.ok(rows >= 20, `the prompt's lines in copy.ts, found ${rows}`);
  assert.deepEqual(found, []);
});
