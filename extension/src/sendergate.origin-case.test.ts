// node --test. The sender gate's origin check with Safari-shaped senders.
//
// Safari's extension base is `safari-web-extension://<UUID>/` with the UUID in upper case, and an
// engine may serialize the host of `sender.origin` in another letter case than that base, or keep
// the base's trailing slash. The gate accepts our own origin in any A-Z letter case, with or without
// that one slash, and nothing else: another extension, an opaque or web origin, a longer origin that
// starts with ours, a non-string origin, and a character that only a full Unicode case fold would
// turn into an ASCII letter are all refused. Chrome (exact origin) and Firefox (no origin) keep their
// verdicts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { EXTENSION_ONLY, type GateSender, isExtensionPageSender, senderGate, senderMaySend } from "./sendergate.ts";

/** The answer a refused message gets, or the PASS marker when the gate lets it through. */
const PASS = Symbol("pass");
function answerFor(type: string, sender: unknown, base: string): unknown {
  const v = senderGate(type, sender as GateSender, base);
  return v.refused ? v.answer : PASS;
}

/** Every extension-page-only type passes from [sender]. */
function assertOurs(sender: unknown, base: string, what: string): void {
  assert.equal(isExtensionPageSender(sender as GateSender, base), true, what);
  for (const type of EXTENSION_ONLY) {
    assert.equal(answerFor(type, sender, base), PASS, `${type}: ${what}`);
    assert.equal(senderMaySend(type, sender as GateSender, base), true, `${type}: ${what}`);
  }
}

/** Every extension-page-only type is refused from [sender]. */
function assertRefused(sender: unknown, base: string, what: string): void {
  assert.equal(isExtensionPageSender(sender as GateSender, base), false, what);
  for (const type of EXTENSION_ONLY) {
    assert.notEqual(answerFor(type, sender, base), PASS, `${type}: ${what}`);
    assert.equal(senderMaySend(type, sender as GateSender, base), false, `${type}: ${what}`);
  }
}

/** Swaps the case of every ASCII letter. */
function flipCase(s: string): string {
  let out = "";
  for (const ch of s) {
    if (ch >= "a" && ch <= "z") out += ch.toUpperCase();
    else if (ch >= "A" && ch <= "Z") out += ch.toLowerCase();
    else out += ch;
  }
  return out;
}

const UUID = "6B3F2C1E-0D4A-4E8B-9C7D-1A2B3C4D5E6F";
const OTHER_UUID = "9E8D7C6B-5A4F-4E3D-8C2B-1A0F9E8D7C6B";
const SAFARI_BASE = `safari-web-extension://${UUID}/`;
const SAFARI_BASE_LOWER = `safari-web-extension://${UUID.toLowerCase()}/`;
const SAFARI_ORIGIN = SAFARI_BASE.slice(0, -1);
const SAFARI_ORIGIN_LOWER = SAFARI_BASE_LOWER.slice(0, -1);
const POPUP = `${SAFARI_BASE}popup.html`;
const POPUP_LOWER_BASE = `${SAFARI_BASE_LOWER}popup.html`;

const CHROME_BASE = "chrome-extension://abcdefghijklmnopabcdefghijklmnop/";
const FIREFOX_BASE = "moz-extension://6b3f2c1e-0d4a-4e8b-9c7d-1a2b3c4d5e6f/";

/** A content script in a web page: the web page's URL, a tab, a frame and the page's origin. */
const contentSender = { url: "https://bank.example/login", tab: { id: 7 }, frameId: 0, origin: "https://bank.example" };

test("Safari popup: a lower-case origin against an upper-case base is ours", () => {
  assertOurs({ url: POPUP, origin: SAFARI_ORIGIN_LOWER }, SAFARI_BASE, "lower-case origin, upper-case base");
});

test("Safari popup: an upper-case origin against a lower-case base is ours", () => {
  assertOurs({ url: POPUP_LOWER_BASE, origin: SAFARI_ORIGIN }, SAFARI_BASE_LOWER, "upper-case origin, lower-case base");
});

test("Safari popup: an origin equal to the base with its trailing slash is ours", () => {
  assertOurs({ url: POPUP, origin: SAFARI_BASE }, SAFARI_BASE, "origin with the trailing slash");
});

test("Safari popup: the exact origin and no origin stay ours", () => {
  assertOurs({ url: POPUP, origin: SAFARI_ORIGIN }, SAFARI_BASE, "exact origin");
  assertOurs({ url: POPUP }, SAFARI_BASE, "no origin");
});

test("Safari: another extension's UUID is refused in any letter case", () => {
  const others = [OTHER_UUID, OTHER_UUID.toLowerCase(), flipCase(OTHER_UUID), flipCase(OTHER_UUID.toLowerCase())];
  for (const id of others) {
    const origin = `safari-web-extension://${id}`;
    for (const base of [SAFARI_BASE, SAFARI_BASE_LOWER]) {
      const ourPage = `${base}popup.html`;
      assertRefused({ url: ourPage, origin }, base, `our page, origin ${origin}`);
      assertRefused({ url: ourPage, origin: `${origin}/` }, base, `our page, origin ${origin}/`);
      assertRefused({ url: `${origin}/popup.html`, origin }, base, `the other extension's own page ${origin}`);
    }
  }
});

test("Safari: an opaque, empty or non-string origin is refused", () => {
  const origins: unknown[] = ["null", "", null, 0, 42, {}, { toString: () => SAFARI_ORIGIN }, [SAFARI_ORIGIN], true];
  for (const origin of origins) {
    assertRefused({ url: POPUP, origin }, SAFARI_BASE, `origin ${String(origin)} (${typeof origin})`);
  }
});

test("Safari: a web origin with our page's URL is refused", () => {
  for (const origin of ["https://evil.example", "http://localhost:8080", "https://bank.example"]) {
    assertRefused({ url: POPUP, origin }, SAFARI_BASE, `web origin ${origin}`);
    assertRefused({ url: POPUP, origin: flipCase(origin) }, SAFARI_BASE, `web origin ${flipCase(origin)}`);
  }
});

test("Safari: a longer origin that starts with our base is refused", () => {
  const longer = [
    `${SAFARI_ORIGIN}.evil`,
    `${SAFARI_ORIGIN_LOWER}.evil`,
    `${SAFARI_ORIGIN}x`,
    `${SAFARI_ORIGIN_LOWER}x`,
    `${SAFARI_BASE}x`,
    `${SAFARI_BASE_LOWER}x`,
    `${SAFARI_BASE}/`,
    `${SAFARI_BASE}popup.html`,
    ` ${SAFARI_ORIGIN}`,
    `${SAFARI_ORIGIN} `,
  ];
  for (const origin of longer) {
    assertRefused({ url: POPUP, origin }, SAFARI_BASE, `longer origin ${JSON.stringify(origin)}`);
  }
});

test("Safari: a KELVIN SIGN in the origin does not stand for the letter k", () => {
  // String.prototype.toLowerCase maps the KELVIN SIGN to "k"; the gate's fold must not.
  for (const host of ["k0d4a-4e8b", "K0D4A-4E8B"]) {
    const base = `safari-web-extension://${host}/`;
    const kelvinOrigin = `safari-web-extension://\u212A0d4a-4e8b`;
    assert.equal(kelvinOrigin.toLowerCase(), `safari-web-extension://k0d4a-4e8b`, "the trap is real");
    assertRefused({ url: `${base}popup.html`, origin: kelvinOrigin }, base, `kelvin origin against ${base}`);
    assertRefused({ url: `${base}popup.html`, origin: `${kelvinOrigin}/` }, base, `kelvin origin with slash against ${base}`);
  }
});

test("Safari: a content script in a web page is refused", () => {
  for (const base of [SAFARI_BASE, SAFARI_BASE_LOWER]) {
    assertRefused(contentSender, base, "content script");
    assertRefused({ ...contentSender, origin: undefined }, base, "content script with no origin");
  }
});

test("Chrome: the popup with its exact origin passes; its hostile forms are refused", () => {
  const chromeOrigin = CHROME_BASE.slice(0, -1);
  assertOurs({ url: `${CHROME_BASE}popup.html`, origin: chromeOrigin }, CHROME_BASE, "chrome popup");
  const hostile = [
    { url: `${CHROME_BASE}popup.html`, origin: "chrome-extension://otherextensionidotherextensionid" },
    { url: "chrome-extension://otherextensionidotherextensionid/popup.html", origin: "chrome-extension://otherextensionidotherextensionid" },
    { url: `${CHROME_BASE}popup.html`, origin: "null" },
    { url: `${CHROME_BASE}popup.html`, origin: "" },
    { url: `${CHROME_BASE}popup.html`, origin: "https://evil.example" },
    { url: `${CHROME_BASE}popup.html`, origin: `${chromeOrigin}x` },
    { url: `${CHROME_BASE}popup.html`, origin: `${chromeOrigin}.evil` },
    { url: `${CHROME_BASE.slice(0, -1)}x/popup.html`, origin: `${chromeOrigin}x` },
    contentSender,
  ];
  for (const sender of hostile) assertRefused(sender, CHROME_BASE, `chrome ${JSON.stringify(sender)}`);
});

test("Firefox: the popup with no origin passes; its hostile forms are refused", () => {
  assertOurs({ url: `${FIREFOX_BASE}popup.html` }, FIREFOX_BASE, "firefox popup");
  const hostile = [
    { url: "moz-extension://00000000-1111-4222-8333-444444444444/popup.html" },
    { url: `${FIREFOX_BASE.slice(0, -1)}x/popup.html` },
    { url: `${FIREFOX_BASE}popup.html`, origin: "null" },
    { url: `${FIREFOX_BASE}popup.html`, origin: "https://evil.example" },
    { url: `${CHROME_BASE}popup.html` },
    contentSender,
  ];
  for (const sender of hostile) assertRefused(sender, FIREFOX_BASE, `firefox ${JSON.stringify(sender)}`);
});
