// node --test. Asking before showing or copying, second set, the sender check in the extension (these cases pin required behaviour; change one
// only with a written security review). The ask's messages (askagain.ts ASK_REQ_TYPES: askState, requestSecret, answerAsk, cancelAsk,
// setAskAgain) are accepted only from this extension's own pages: `sender.origin` must be this extension's own origin
// (or, where the browser sets none, the origin of `sender.url`) and `sender.url` one of its pages. `sender.id` alone is
// never enough: a content script carries the extension's own id. Pinned twice: the verdict itself (through the seam),
// and the real background.ts driven through testing/bgharness.ts, where an untrusted sender's right password, cancel or
// setting change does nothing to an ask on show.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { ASK_REQ_TYPES } from "./askagain.ts";
import { SENDER_CLASS } from "./sendergate.ts";
import { askSenderAccepted } from "./testing/askSeam.ts";
import { signedInWorld, settle } from "./testing/bgharness.ts";

const RUNTIME_ID = "abcdefghijklmnopabcdefghijklmnop";
const CHROME_BASE = `chrome-extension://${RUNTIME_ID}/`;
const CHROME_ORIGIN = `chrome-extension://${RUNTIME_ID}`;
const FIREFOX_BASE = "moz-extension://6b3f2c1e-0d4a-4e8b-9c7d-1a2b3c4d5e6f/";
const OTHER_ID = "ponmlkjihgfedcbaponmlkjihgfedcba";

/** Our own pages, as the browser describes them: they must be accepted. */
const OWN = {
  "the popup (Chrome)": { base: CHROME_BASE, sender: { id: RUNTIME_ID, url: `${CHROME_BASE}popup.html`, origin: CHROME_ORIGIN } },
  "the options page, opened in a tab (Chrome)": { base: CHROME_BASE, sender: { id: RUNTIME_ID, url: `${CHROME_BASE}options.html`, origin: CHROME_ORIGIN, tab: { id: 3 }, frameId: 0 } },
  "the popup (Firefox, which sets no sender.origin)": { base: FIREFOX_BASE, sender: { id: "andvari@example.com", url: `${FIREFOX_BASE}popup.html` } },
};

/** Untrusted senders, each as the browser would describe it: every one must be refused. */
const UNTRUSTED = {
  "a content script in a web page's top frame (it carries our own id)": { id: RUNTIME_ID, url: "https://bank.example/login", origin: "https://bank.example", tab: { id: 7 }, frameId: 0 },
  "a content script in a web page's sub-frame": { id: RUNTIME_ID, url: "https://evil.example/frame", origin: "https://evil.example", tab: { id: 7 }, frameId: 3 },
  "a sandboxed frame (opaque origin) that kept a web URL": { id: RUNTIME_ID, url: "https://bank.example/x", origin: "null", tab: { id: 7 }, frameId: 2 },
  "another extension's popup": { id: OTHER_ID, url: `chrome-extension://${OTHER_ID}/popup.html`, origin: `chrome-extension://${OTHER_ID}` },
  "another extension naming our page as its URL": { id: OTHER_ID, url: `${CHROME_BASE}popup.html`, origin: `chrome-extension://${OTHER_ID}` },
  "our page's URL with a web page's origin": { id: RUNTIME_ID, url: `${CHROME_BASE}popup.html`, origin: "https://evil.example" },
  "our page's URL with an opaque origin": { id: RUNTIME_ID, url: `${CHROME_BASE}popup.html`, origin: "null" },
  "our own origin with a web page's URL": { id: RUNTIME_ID, url: "https://evil.example/", origin: CHROME_ORIGIN, tab: { id: 7 }, frameId: 0 },
  "our own id and nothing else": { id: RUNTIME_ID },
  "an empty sender": {},
};

test("every message of the ask is an extension-page-only message in the worker's sender table", () => {
  for (const type of ASK_REQ_TYPES) {
    assert.equal((SENDER_CLASS as Record<string, string>)[type], "extension", `${type} must be listed as extension-page-only (sendergate.ts SENDER_CLASS)`);
  }
});

test("our own pages are accepted for every message of the ask", () => {
  for (const type of ASK_REQ_TYPES) {
    for (const [what, { base, sender }] of Object.entries(OWN)) {
      assert.equal(askSenderAccepted(type, sender, base, RUNTIME_ID), true, `${type} from ${what}`);
    }
  }
});

test("every untrusted sender is refused for every message of the ask, the missing sender included", () => {
  for (const type of ASK_REQ_TYPES) {
    for (const [what, sender] of Object.entries(UNTRUSTED)) {
      assert.equal(askSenderAccepted(type, sender, CHROME_BASE, RUNTIME_ID), false, `${type} from ${what} must be refused`);
    }
    assert.equal(askSenderAccepted(type, undefined, CHROME_BASE, RUNTIME_ID), false, `${type} with no sender must be refused`);
  }
});

// ---- the real worker ----

const ORIGIN = "https://vault.smith.example";
const BANK = "https://bank.example";
const BANK_PW = "a2-ext-bank-pw-Wq7Tz";

async function world() {
  return signedInWorld({
    origin: ORIGIN,
    setup: ({ acct }) => void acct.addItem(acct.personalVaultId, { type: "login", name: "bank", login: { username: "alice", password: BANK_PW, uris: [BANK] } }),
  });
}

/** The senders the harness can play that are not our pages; `w.page` is a content script of tab 7 with our own id. */
function untrustedSends(w: { send: (m: unknown, s: unknown) => Promise<unknown>; page: (m: unknown, tab: number, origin: string, frameId?: number) => Promise<unknown> }) {
  return {
    "a content script of the bank's page": (m: unknown) => w.page(m, 7, BANK),
    "a content script of another site's sub-frame": (m: unknown) => w.page(m, 7, "https://evil.example", 3),
    "another extension's popup": (m: unknown) => w.send(m, { id: OTHER_ID, url: `chrome-extension://${OTHER_ID}/popup.html`, origin: `chrome-extension://${OTHER_ID}` }),
    "our page's URL with a web page's origin": (m: unknown) => w.send(m, { id: "harness", url: "chrome-extension://harness/popup.html", origin: "https://evil.example" }),
    "an empty sender": (m: unknown) => w.send(m, {}),
    "no sender at all": (m: unknown) => w.send(m, undefined).catch(() => "threw"),
  };
}

/** The popup's view of the ask, failing by name when the worker does not answer it (today it routes no ask message). */
async function askState(w: { popup: (m: unknown) => Promise<unknown> }) {
  const st = (await w.popup({ type: "askState" })) as { ask: { use: string; itemId: string | null; wrongTries: number } | null; askAgainOn: boolean } | undefined;
  assert.ok(st && "ask" in st, "the worker does not answer askState: the ask is not wired in the worker (asking before showing or copying)");
  return st;
}

test("in the worker: an untrusted sender's RIGHT password, cancel or setting change does nothing to the ask on show", async () => {
  const { world: wd, w, acct } = await world();
  wd.tabs.set(7, { id: 7, url: `${BANK}/login`, active: true });
  const itemId = (await w.page({ type: "matches", host: "bank.example" }, 7, BANK)).matches[0].itemId;
  let value: unknown = "pending";
  const req = (w.popup({ type: "requestSecret", itemId, field: "password", use: "show" }) as Promise<{ value: string | null } | undefined>).then((r) => {
    value = r?.value;
  });
  await settle();
  const before = await askState(w);
  assert.ok(before.ask, "the popup's show outside the grace puts the ask on show");
  for (const [what, send] of Object.entries(untrustedSends(w))) {
    for (const msg of [{ type: "answerAsk", password: acct.password }, { type: "cancelAsk" }, { type: "setAskAgain", on: false }]) {
      const r = await send(msg);
      await settle();
      const now = await askState(w);
      assert.deepEqual(now.ask, before.ask, `${msg.type} from ${what} changed the ask on show (answer: ${JSON.stringify(r)})`);
      assert.equal(now.askAgainOn, true, `${msg.type} from ${what} turned the setting off`);
      assert.equal(value, "pending", `${msg.type} from ${what} ended the popup's request`);
    }
    // An untrusted request for a value is answered with none and puts no ask of its own on show.
    const got = (await send({ type: "requestSecret", itemId, field: "password", use: "copy" })) as { value?: unknown } | undefined;
    assert.ok(!JSON.stringify(got ?? null).includes(BANK_PW), `requestSecret from ${what} handed the password over`);
    assert.deepEqual((await askState(w)).ask, before.ask, `requestSecret from ${what} replaced the popup's ask`);
    // An untrusted askState reads nothing.
    const peek = await send({ type: "askState" });
    assert.ok(!JSON.stringify(peek ?? null).includes(itemId), `askState from ${what} read the ask on show`);
  }
  // The popup's own yes still works, and the value goes to the popup only.
  const ok = (await w.popup({ type: "answerAsk", password: acct.password })) as { answer?: string } | undefined;
  assert.equal(ok?.answer, "ok");
  await req;
  assert.equal(value, BANK_PW);
});
