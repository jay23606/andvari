import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { brand, brandLabel, cardSubtitle, composeShortExpiry, digitsOnly, maskedLast4, padMonth, yearTo4 } from "../../extension/src/card";
import { isCvvNameOrId } from "../../extension/src/detect";
import type { CardFieldKind } from "../../extension/src/detect";
import { LOGIN_FORMAT_VERSION, MAX_ITEM_FORMAT_VERSION } from "../../extension/src/format";
import { cardFillPlan, chosenCardFrame, mayRedeem, sameFrames, type CardFrameRecord, type CardGrant } from "../../extension/src/cardrelease";
import type { ItemDoc } from "./api/types";
import { WEAK_KDF_MESSAGE } from "./crypto/keys";
import { VAULT_KEYS_DAMAGED } from "./vault/account";
import {
  brand as webBrand,
  cardSubtitle as webCardSubtitle,
  composeShortExpiry as webCompose,
  digitsOnly as webDigitsOnly,
  maskedLast4 as webMaskedLast4,
  padMonth as webPadMonth,
  yearTo4 as webYearTo4,
} from "./vault/card";

/**
 * Cross-suite pins for the browser extension (originally its cards slice, design
 * 2026-07-09-cards-wallet.md; now its cross-cutting contracts generally).
 *
 * The extension DOES have a test harness of its own — `extension/ && npm test`, a node --test
 * suite of 20-odd files and 250+ tests over its chrome-free leaves (card, detect, savetarget,
 * quickunlock, urimatch, totp, the crypto vectors, …). That is where per-function behaviour
 * belongs, and the first place to look. (quality-tests--11: this header used to claim the
 * extension had "no test harness of its own (build/typecheck/package only)", which stopped being
 * true when that suite landed, and to point at noble-extension-poc.test.ts as the anchor of the
 * extension's crypto parity — that file is SKIPPED in every default run; crypto.vectors.test.ts
 * inside the extension is the live anchor.)
 *
 * What lives HERE is what that suite structurally cannot hold: values and code SHAPES that must
 * stay identical across the extension/web seam (chrome-free modules imported directly), plus
 * source-text pins over the chrome-bound modules — background.ts, content.ts, content-ui.ts,
 * popup.ts — which cannot be imported under node at all. Those are read as text and asserted on,
 * so editing a pinned line must break this file first, deliberately.
 */

const extensionSrc = fileURLToPath(new URL("../../extension/src/", import.meta.url));
/** The words of the extension's line [name] in copy.ts, as they stand (named, so a test holds whatever they are). */
function extCopy(name: string): string {
  const m = readFileSync(extensionSrc + "copy.ts", "utf-8").match(new RegExp(`export const ${name} = ("(?:[^"\\\\]|\\\\.)*");`));
  if (!m) throw new Error(`extension copy.ts has no ${name}`);
  return JSON.parse(m[1]!) as string;
}
const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
// eslint-disable-next-line @typescript-eslint/no-explicit-any
const v: any = JSON.parse(readFileSync(vectorsDir + "card.json", "utf-8"));

describe("formatVersion discipline (the safety-critical pins)", () => {
  it("read ceiling is 2 — the extension may read fv2 (cards) but must fail closed above", () => {
    expect(MAX_ITEM_FORMAT_VERSION).toBe(2);
  });

  it("new logins seal at fv 1 — the login doc floor; a gratuitous upgrade would strand the fleet's bit-compat", () => {
    expect(LOGIN_FORMAT_VERSION).toBe(1);
  });

  it("background.ts wires the consts and hardcodes no fv (tripwire over the write path)", () => {
    const src = readFileSync(extensionSrc + "background.ts", "utf-8");
    // POSITIVE structural anchors — usage shapes a comment or a bare import can't satisfy.
    // A rename/refactor of the write path must come back and edit this test deliberately.
    expect(src).toContain("formatVersion > MAX_ITEM_FORMAT_VERSION"); // the read gate, in code
    expect(src).toContain("Math.max(LOGIN_FORMAT_VERSION"); //           the monotonic reseal floor
    expect(src).toContain("adItem(vaultId, itemId, formatVersion)"); //  ONE fv feeds the AD…
    expect(src).toContain("item: { formatVersion,"); //                  …and the SAME fv the wire
    // Exactly two adItem call sites: the decrypt open (wire fv) + the putItem seal. A third
    // seal site would dodge the pins above — count the wire.
    expect(src.match(/adItem\(/g)).toHaveLength(2);
    // Broadened negatives: no literal-digit fv anywhere near a seal or a wire field, in any
    // spacing/naming shape (the pre-0.7.0 hardcodes and their trivial mutations).
    expect(src).not.toMatch(/adItem\([^)]*,\s*\d/);
    expect(src).not.toMatch(/formatVersion\s*:\s*\d/);
  });
});

describe("card display port ≡ web port ≡ card.json (IIN table + masking parity)", () => {
  const doc = (card?: ItemDoc["card"]): ItemDoc => ({ type: "card", name: "x", card });

  it("brand — every vector case, and bit-parity with the web port", () => {
    for (const c of v.brand) {
      expect(brand(c.raw), `brand ${c.raw}`).toBe(c.expected);
      expect(brand(c.raw), `brand parity ${c.raw}`).toBe(webBrand(c.raw));
    }
  });

  it("digitsOnly — every vector case, and parity", () => {
    for (const c of v.digitsOnly) {
      expect(digitsOnly(c.raw), `digitsOnly ${c.raw}`).toBe(c.expected);
      expect(digitsOnly(c.raw)).toBe(webDigitsOnly(c.raw));
    }
  });

  it("composeShortExpiry — every vector case, and parity", () => {
    for (const c of v.composeShortExpiry) {
      expect(composeShortExpiry(c.expMonth, c.expYear), `compose ${c.expMonth}/${c.expYear}`).toBe(c.expected);
      expect(composeShortExpiry(c.expMonth, c.expYear)).toBe(webCompose(c.expMonth, c.expYear));
    }
  });

  // Tier 1 (design 2026-07-23-card-autofill-tier1.md §6/§11): revealCardForFill composes the v2
  // expMonth/expYear2/expYear4 halves through these canonicalizers — a divergence from the web
  // twin would fill a checkout with a different value than the vault itself displays.
  it("padMonth — every vector case, and bit-parity with the web port", () => {
    for (const c of v.padMonth) {
      expect(padMonth(c.raw), `padMonth ${c.raw}`).toBe(c.expected);
      expect(padMonth(c.raw), `padMonth parity ${c.raw}`).toBe(webPadMonth(c.raw));
    }
  });

  it("yearTo4 — every vector case, and bit-parity with the web port", () => {
    for (const c of v.yearTo4) {
      expect(yearTo4(c.raw), `yearTo4 ${c.raw}`).toBe(c.expected);
      expect(yearTo4(c.raw), `yearTo4 parity ${c.raw}`).toBe(webYearTo4(c.raw));
    }
  });

  it("maskedLast4 + cardSubtitle track the web semantics exactly", () => {
    for (const c of v.brand) {
      expect(maskedLast4(c.raw)).toBe(webMaskedLast4(c.raw));
      expect(cardSubtitle(c.raw), `subtitle parity ${c.raw}`).toBe(webCardSubtitle(doc({ number: c.raw })));
    }
    expect(cardSubtitle("4242424242424242")).toBe("Visa ••4242");
    expect(cardSubtitle("378282246310005")).toBe("Amex ••0005");
    expect(cardSubtitle("9792111111111111")).toBe("Card ••1111"); // unknown IIN
    expect(cardSubtitle("")).toBe("card");
    expect(cardSubtitle(undefined)).toBe("card");
    expect(brandLabel("visa")).toBe("Visa");
    expect(brandLabel(null)).toBe(null);
  });
});

describe("CVV-negative rule — whole-token-run verdicts (never substring)", () => {
  it("suppresses the card security codes", () => {
    expect(isCvvNameOrId("cvv")).toBe(true);
    expect(isCvvNameOrId("cvv2")).toBe(true); // token run [cvv] + its own digit token
    expect(isCvvNameOrId("cvc2")).toBe(true);
    expect(isCvvNameOrId("csc")).toBe(true);
    expect(isCvvNameOrId("card-cvc")).toBe(true);
    expect(isCvvNameOrId("cardCvc")).toBe(true); // camelCase boundary (Stripe's field name)
    // [A7] S3 broadened the extension's set to FULL core CSC_DEMOTION parity (securitycode +
    // cardverification). This is the fix for the shipped 0.13.0 bug where a checkout
    // `securityCode` password slipped the save-suppression and could overwrite a stored merchant
    // password with a CVV. The pin below was written to break WHEN this arrived — flipped here.
    expect(isCvvNameOrId("securityCode")).toBe(true); // A7: flipped from false (was the deferred-slice sentinel)
    expect(isCvvNameOrId("cardVerificationValue")).toBe(true); // [card,verification,value] → "cardverification" run
  });

  it("never suppresses a real password (or anything by substring)", () => {
    expect(isCvvNameOrId("password")).toBe(false);
    expect(isCvvNameOrId("card_note")).toBe(false);
    expect(isCvvNameOrId("mycvv")).toBe(false); // substring guard — mirrors the classify vector
    expect(isCvvNameOrId("cv_code")).toBe(false); // a run may not end mid-token
    expect(isCvvNameOrId("securityCodes")).toBe(false); // plural — a run may not end mid-token
    expect(isCvvNameOrId("")).toBe(false);
  });
});

describe("S3 card-fill egress pins ([A9]) — the safety-critical background.ts lines", () => {
  const bg = readFileSync(extensionSrc + "background.ts", "utf-8");
  // Card data goes only to a payment provider's card document. The release rule is the
  // chrome-free leaf cardrelease.ts, pinned here by BEHAVIOUR (imported) and by the background lines that call it.
  const cr = readFileSync(extensionSrc + "cardrelease.ts", "utf-8");

  const spanOf = (src: string, from: string, to: string): string => {
    const a = src.indexOf(from);
    const b = src.indexOf(to);
    expect(a, `span start missing: ${from}`).toBeGreaterThan(-1);
    expect(b, `span end missing/out of order: ${to}`).toBeGreaterThan(a);
    return src.slice(a, b);
  };
  const reveal = (): string => spanOf(bg, "async function revealCardForFill(", "// ---- capture → pending save → resolve ----");

  const STRIPE = "https://js.stripe.com";
  const SHOP = "https://shop.example";
  const NOW = 1_800_000_000_000;
  const grant: CardGrant = { itemId: "card-1", frameId: 3, origin: STRIPE, kinds: ["cardnumber"], sig: "cardnumber", expiresMs: NOW + 30_000 };

  it("redemption binds the granted frameId (fail-closed)", () => {
    // The frame the grant was minted for is the ONLY one that can redeem it: one grant per frame, looked up by the
    // redeeming frame's own browser-set frameId, and that frameId checked against the grant's again in the leaf.
    const r = reveal();
    expect(r).toContain('if (tabId === undefined || typeof frameId !== "number") return { ok: false, error: "not a page sender" };');
    expect(r).toContain("const grant = cardGrants.get(tabId)?.get(frameId);");
    expect(cr).toContain('if (typeof sender.frameId !== "number" || sender.frameId !== grant.frameId) return false;');
    expect(mayRedeem(grant, "card-1", { frameId: 3, origin: STRIPE }, NOW)).toBe(true);
    expect(mayRedeem(grant, "card-1", { frameId: 4, origin: STRIPE }, NOW), "another frame, even of the same provider").toBe(false);
    expect(mayRedeem(grant, "card-1", { origin: STRIPE }, NOW), "no frameId").toBe(false);
    expect(mayRedeem(grant, "card-2", { frameId: 3, origin: STRIPE }, NOW), "another item").toBe(false);
  });

  it("redemption binds the granted origin: the provider origin the browser reports for the redeeming frame", () => {
    expect(reveal()).toContain('if (!mayRedeem(grant, msg.itemId, sender, Date.now())) return { ok: false, error: "no card grant" };');
    // sender.origin, else the TOP frame's own sender.url (Safari promises no origin; a sandboxed sub-frame keeps its URL
    // but has no origin, round-12 review); an opaque "null" is no origin.
    expect(cr).toContain("const origin = frameOriginOf(sender);");
    expect(cr).toContain("return origin !== null && origin === grant.origin && isCardProviderOrigin(origin);");
    expect(cr).toContain("return sender.frameId === 0 ? webOriginOfUrl(sender.url) : null;");
    expect(mayRedeem(grant, "card-1", { frameId: 3, url: "https://js.stripe.com/v3/elements-inner-card-0a.html" }, NOW), "a sub-frame's URL is no origin").toBe(false);
    expect(mayRedeem({ ...grant, frameId: 0, origin: "https://checkout.stripe.com" }, "card-1", { frameId: 0, url: "https://checkout.stripe.com/c/pay/x" }, NOW), "the top frame's own URL").toBe(true);
    expect(mayRedeem(grant, "card-1", { frameId: 3, origin: SHOP }, NOW), "the frame navigated to the shop").toBe(false);
    expect(mayRedeem(grant, "card-1", { frameId: 3, origin: "null", url: "https://js.stripe.com/x" }, NOW), "sandboxed").toBe(false);
    // A grant for a shop's own document is never minted, and could not be redeemed either.
    expect(mayRedeem({ ...grant, frameId: 0, origin: SHOP }, "card-1", { frameId: 0, origin: SHOP }, NOW)).toBe(false);
  });

  it("redemption reads the redeeming frame's LIVE origin, and looks at the grant again after the app answers", () => {
    // Re-scoped (was "re-fetches the live top-level origin"): what is checked at redemption
    // is the origin the browser reports for the frame redeeming NOW, so a frame that navigated since the click
    // redeems nothing. The shop's top-level origin plays no part in a card release: no tab URL is read on this path.
    const r = reveal();
    expect(r).not.toMatch(/\btab\.url|\bt\.url|topOrigin\(/);
    // The app may take a moment (a second Face ID): a navigation (the [A4] handler deletes the tab's grants), a new
    // fill or the grant's expiry in between voids this redemption, before anything is composed.
    const recheck = r.indexOf('if (cardGrants.get(tabId)?.get(frameId) !== grant || grant.expiresMs <= Date.now()) return { ok: false, error: "no card grant" };');
    expect(recheck).toBeGreaterThan(r.indexOf("await appVaultCard("));
    expect(recheck).toBeLessThan(r.indexOf("const declared = new Set(grant.kinds)"));
    expect(mayRedeem(grant, "card-1", { frameId: 3, origin: STRIPE }, NOW + 30_000), "expired").toBe(false);
  });

  it("the card grant is ONE-SHOT (consumed on redemption) and a store SEPARATE from login grants", () => {
    // A distinct store — sharing single-slot `grants` would let card/login grants clobber + cross-redeem.
    expect(bg).toMatch(/const cardGrants = new Map<number, Map<number, CardGrant>>\(\)/);
    // Success consumes the redeeming frame's own grant, after every check above it…
    const r = reveal();
    expect(r).toContain("cardGrants.get(tabId)?.delete(frameId); // one-shot");
    expect(r.indexOf("cardGrants.get(tabId)?.delete(frameId)")).toBeGreaterThan(r.indexOf("const declared = new Set(grant.kinds)"));
    // …and the popup's fill voids every grant not redeemed once its round trip is over.
    expect(spanOf(bg, "async function fillCardFromPopup(", "async function revealCardForFill(")).toMatch(/\} finally \{[\s\S]{0,200}?cardGrants\.delete\(tabId\);/);
  });

  it("the new popup-only card messages refuse tab (page) senders", () => {
    // Both minting an offer and enumerating offers must be popup-only — a page can never invoke them.
    expect(bg).toMatch(/async function cardFillOffers[\s\S]*?sender\.tab !== undefined/);
    expect(bg).toMatch(/async function fillCardFromPopup[\s\S]*?sender\.tab !== undefined/);
  });
});

describe("Tier-1 card autofill pins ([T15]/[T9]/[T11]/§7) — structural anchors", () => {
  const bg = readFileSync(extensionSrc + "background.ts", "utf-8");
  const ct = readFileSync(extensionSrc + "content.ts", "utf-8");

  /** The card-path spans the [A6]/[A4] pins assert over. Both boundary anchors must exist and be
   *  ordered, or a refactor that moved a function would silently shrink the span to nothing and
   *  the negative assertions below would pass vacuously. */
  const spanOf = (src: string, from: string, to: string): string => {
    const a = src.indexOf(from);
    const b = src.indexOf(to);
    expect(a, `span start missing: ${from}`).toBeGreaterThan(-1);
    expect(b, `span end missing/out of order: ${to}`).toBeGreaterThan(a);
    return src.slice(a, b);
  };

  it("[A4] the card-clear onUpdated handler reads ONLY changeInfo.status and clears BOTH stores", () => {
    // Extract THE "loading" handler — its guard is its first statement, so the shipped
    // status==="complete" listener can never anchor the match start. Since the Safari background
    // (2026-11) every load-time listener is registered through atLoad(label, () => …), so a
    // registration that throws is recorded and the rest still run: the handler then ends `}));`,
    // and the extraction accepts both shapes. The registration itself is pinned below.
    const handler =
      bg.match(/onUpdated\.addListener\(\(tabId, changeInfo\) => \{\s*if \(changeInfo\.status !== "loading"\) return;[\s\S]*?\n\}\)\)?;/)?.[0] ?? "";
    expect(handler.length, "the status===loading card-clear handler must exist").toBeGreaterThan(0);
    expect(bg).toContain('atLoad("tabs.onUpdated", () => chrome.tabs.onUpdated.addListener((tabId, changeInfo) => {\n  if (changeInfo.status !== "loading") return;');
    // A top-level navigation must void the recorded forms AND any armed grant — leaving either
    // would offer (or redeem) against the previous document's record.
    expect(handler).toContain("cardGrants.delete(tabId)");
    expect(handler).toContain("delete st.cardForms");
    // Any `.url` read here (changeInfo.url / tab.url) is a `tabs`-permission bump outside the
    // popup-open activeTab window — the handler may consult NOTHING but changeInfo.status.
    expect(handler).not.toMatch(/\.url\b/);
  });

  it("§7 content anchors: NULL sig sentinel, attribute-reveal observer, rescan protocol", () => {
    // NULL (not "") sentinel — the first report after injection must ALWAYS send, even empty,
    // or a stale SW record survives the new document.
    expect(ct).toContain("lastCardSig: string | null = null");
    // CSS-toggle reveals (class/style/hidden flips on pre-rendered checkouts) must re-scan;
    // dropping the filter (or a key from it) makes those checkouts invisible until a DOM mutation.
    expect(ct).toContain('attributeFilter: ["class", "style", "hidden"]');
    // [T4]: the rescan handler resets the sig BEFORE reporting (bfcache restores this script's
    // JS state — an unreset sig swallows the rescan's own report for the document's life), then
    // acks so the SW's 250 ms re-read has something to read.
    expect(ct).toMatch(
      /msg\.type === "rescanCardForms"[\s\S]*?lastCardSig = null;[\s\S]*?reportCardForm\(\);[\s\S]*?sendResponse\(\{ ok: true \}\)/,
    );
    // The message rides the typed wire on all three hops (a rename on one side is a silent no-op).
    expect(readFileSync(extensionSrc + "messages.ts", "utf-8")).toContain('"rescanCardForms"');
    expect(bg).toContain('"rescanCardForms"');
  });

  it("[A6] the card fill path never feeds the capture engine (no snapshots, no save banner)", () => {
    // Scope: the card fill function bodies (cardTargetOf → applyCardFill → fillCardIntoForm), the
    // shared write helpers they drive (setValue/setSelectedIndex), and the pure leaf. The login
    // path's updateSnapshot calls (fillForm, generated-password capture) are LEGITIMATE and live
    // outside these spans — this pin must not widen to the whole file.
    const cardPath = spanOf(ct, "function cardTargetOf(", "function maybeOpen(");
    // The fill bodies must actually live inside the extracted span — a move must come back and
    // re-scope this pin deliberately, not drain it silently.
    expect(cardPath).toContain("function applyCardFill(");
    expect(cardPath).toContain("function fillCardIntoForm(");
    const writeHelpers = spanOf(ct, "const nativeValueSetter", "let filling = false");
    const leaf = readFileSync(extensionSrc + "cardfill.ts", "utf-8");
    for (const [name, span] of [
      ["content card path", cardPath],
      ["write helpers", writeHelpers],
      ["cardfill.ts", leaf],
    ] as const) {
      expect(span, `${name} calls updateSnapshot`).not.toContain("updateSnapshot(");
      expect(span, `${name} references the snapshot store`).not.toMatch(/\bsnapshots\b/);
    }
  });

  it("[T9] brand egress double-gate — the cardnumber check PRECEDES the one brand write", () => {
    // The zero-new-information argument (the same response already carries the PAN the brand
    // derives from) must never depend on a future registry shape: the gate is spelled in code,
    // cardnumber FIRST, and it is the gate of the write itself.
    expect(bg).toMatch(/declared\.has\("cardnumber"\) && declared\.has\("cardtype"\)[\s\S]{0,300}?fields\.brand = b/);
    // Derived from the number at reveal time — NEVER the stored display field (could be stale).
    expect(bg).toContain("brand(c.number");
    // Exactly ONE brand egress site — a second, ungated write would dodge the window above.
    expect(bg.match(/fields\.brand\s*=/g)).toHaveLength(1);
  });

  it('[T11] asCardFillOutcome accepts "partial" — a rejected partial reports unreachable AFTER fields landed', () => {
    expect(bg).toMatch(/function asCardFillOutcome[\s\S]*?f === "card" \|\| f === "partial" \|\| f === "nothing"/);
  });
});

describe("Tier-2 card autofill pins (design 2026-07-23-…-tier2.md §9) — structural + behavioral anchors", () => {
  const bg = readFileSync(extensionSrc + "background.ts", "utf-8");
  const ct = readFileSync(extensionSrc + "content.ts", "utf-8");
  const pp = readFileSync(extensionSrc + "popup.ts", "utf-8");

  const spanOf = (src: string, from: string, to: string): string => {
    const a = src.indexOf(from);
    const b = src.indexOf(to);
    expect(a, `span start missing: ${from}`).toBeGreaterThan(-1);
    expect(b, `span end missing/out of order: ${to}`).toBeGreaterThan(a);
    return src.slice(a, b);
  };

  it("[U11] a fill goes only to PROVIDER frames where the person chose a field — never to a frame for where it sits", () => {
    // Re-scoped (round-11 review; was "frame 0 wins with ANY eligible form", then sibling
    // inference): the shop's own documents never receive a card, so they never compete; a split provider is filled by
    // choosing each of its fields; and no fill happens while two provider card frames offer the same kind. The rule is
    // pure + exported from cardrelease.ts (chrome-free) exactly so this suite can pin the RULE, not just its source shape.
    const SHOP = "https://shop.example";
    const STRIPE = "https://js.stripe.com";
    const BRAINTREE = "https://assets.braintreegateway.com";
    const NOW = 1_800_000_000_000;
    const rec = (origin: string, forms: CardFieldKind[][], anchor: number | null, at = NOW - 1_000, ancestors: string[] = [SHOP]): CardFrameRecord =>
      ({ origin, forms, anchor, ...(anchor !== null ? { anchorAt: at } : {}), ancestors });
    const full: CardFieldKind[] = ["cardnumber", "cardexpiry", "cardcvv", "cardname"];
    // The shop's richer top-frame form, chosen more recently, never out-bids the provider's frame…
    expect(chosenCardFrame({ 0: rec(SHOP, [full], 0, NOW - 10), 3: rec(STRIPE, [["cardnumber"]], 0, NOW - 5_000) }, NOW)).toEqual({ frameId: 3, origin: STRIPE, kinds: ["cardnumber"], ancestors: [SHOP] });
    // …and with no provider frame, nothing is chosen at all, however many forms the shop's frames hold.
    expect(chosenCardFrame({ 0: rec(SHOP, [full], 0), 2: rec(SHOP, [full], 0) }, NOW)).toBe(null);
    // The form is the one holding the chosen field, never the frame's richest; no choice made, none.
    expect(chosenCardFrame({ 3: rec(STRIPE, [full, ["cardcvv"]], 1) }, NOW)).toEqual({ frameId: 3, origin: STRIPE, kinds: ["cardcvv"], ancestors: [SHOP] });
    expect(chosenCardFrame({ 3: rec(STRIPE, [full], null) }, NOW)).toBe(null);
    // A split provider: the frames the person tapped in one quick chain, each with its own form's kinds; an untapped frame
    // gets nothing…
    const split = { 1: rec(BRAINTREE, [["cardnumber"]], 0, NOW - 2_000), 2: rec(BRAINTREE, [["cardexpiry"]], 0, NOW - 1_000), 3: rec(BRAINTREE, [["cardcvv"]], null) };
    expect(cardFillPlan(split, NOW)).toEqual({ ok: true, targets: [{ frameId: 2, origin: BRAINTREE, kinds: ["cardexpiry"], ancestors: [SHOP] }, { frameId: 1, origin: BRAINTREE, kinds: ["cardnumber"], ancestors: [SHOP] }] });
    // …round-12 and round-13 review: a field typed into for something else (a rewards widget's lure, inside another chain
    // of documents) never joins a fill, and no order of taps decides between two payment forms: while the person's
    // choices sit in two forms, nothing is filled (the popup offers Start over).
    const lure = { 1: rec(STRIPE, [["cardcvv"]], 0, NOW - 1_000), 5: rec(STRIPE, [["cardnumber"]], 0, NOW - 90_000, ["https://rewards.example", SHOP]) };
    expect(cardFillPlan(lure, NOW)).toEqual({ ok: false, reason: "mixed_forms" });
    expect(cardFillPlan({ ...lure, 1: rec(STRIPE, [["cardcvv"]], 0, NOW - 90_000), 5: rec(STRIPE, [["cardnumber"]], 0, NOW - 1_000, ["https://rewards.example", SHOP]) }, NOW)).toEqual({ ok: false, reason: "mixed_forms" });
    // …and a provider frame the page shows that has not reported refuses everything (the hint can only refuse).
    expect(cardFillPlan(split, NOW, "https://js.stripe.com")).toEqual({ ok: false, reason: "unreported", origin: "https://js.stripe.com" });
    // …and a frame the page mounts beside or over the provider's (its own merchant account) offering a kind another
    // provider frame offers stops every fill, chosen or not: nothing tells which of the two the person meant.
    expect(cardFillPlan({ ...split, 9: rec(BRAINTREE, [["cardnumber"]], null) }, NOW)).toEqual({ ok: false, reason: "duplicate_kind", kinds: ["cardnumber"] });
    expect(cardFillPlan({ ...split, 9: rec(STRIPE, [["cardcvv"]], null) }, NOW)).toEqual({ ok: false, reason: "duplicate_kind", kinds: ["cardcvv"] });
    // Exactly the frames, origins and card details the popup showed (it names the details, round-12 review).
    const shownTargets = [{ frameId: 2, origin: BRAINTREE, kinds: ["cardexpiry"] as CardFieldKind[] }, { frameId: 1, origin: BRAINTREE, kinds: ["cardnumber"] as CardFieldKind[] }];
    expect(sameFrames([{ frameId: 1, origin: BRAINTREE, kinds: ["cardnumber"] }, { frameId: 2, origin: BRAINTREE, kinds: ["cardexpiry"] }], shownTargets)).toBe(true);
    expect(sameFrames([{ frameId: 1, origin: BRAINTREE, kinds: ["cardnumber"] }], shownTargets)).toBe(false);
    expect(sameFrames([{ frameId: 1, origin: BRAINTREE, kinds: ["cardnumber", "cardcvv"] }, { frameId: 2, origin: BRAINTREE, kinds: ["cardexpiry"] }], shownTargets)).toBe(false);
    // Source anchors: the SW WIRES the plan at grant mint, freezing each target's kinds + sig ([U12]/[U15], never a live
    // registry read at redemption), and refuses a doubled kind, or frames the popup did not show, before minting anything.
    const fill = spanOf(bg, "async function fillCardFromPopup(", "async function revealCardForFill(");
    expect(fill).toContain("let plan = cardFillPlan(records(), Date.now(), providerFrameNotAllowed(tabId));");
    expect(fill).toMatch(/if \(!sameFrames\(shown, plan\.targets\)\) return \{ ok: false, code: "changed",[^\n]*\n\s*const targets = plan\.targets;\n\s*const expiresMs = Date\.now\(\) \+ GRANT_TTL_MS;\n\s*cardGrants\.set\(/);
    expect(bg).toContain('{ itemId, frameId: t.frameId, origin: t.origin, kinds: t.kinds, sig: t.kinds.join(","), expiresMs }');
    // Gated on the build's in-page card fill (cardfillflag.ts): without it the handler is not
    // even bundled.
    expect(bg).toContain("return __ANDVARI_CARDFILL__ ? fillCardFromPopup(msg.itemId, msg.frames, sender) :");
  });

  it("[U12] grant-sig targeting fails CLOSED — sig-match only, never an index fallback", () => {
    // Content side. Round-5 review C1 replaced "the FIRST form with the grant's sig" (a skimmer's
    // invisible twin of the real form could be first) with "the form holding the field the person
    // chose": a fresh scan finds THAT form, and its sig must equal the grant's, before the card is
    // asked for and again before it is written. A non-string sig (mid-update mixed-version SW)
    // refuses rather than guesses.
    const holding = spanOf(ct, "function cardFormHolding(", "function cardSigOf(");
    expect(holding).toContain("forms.find((f) => f.fields.some((x) => x.input === anchor)) ?? null");
    expect(spanOf(ct, "function cardSigOf(", "function cardFieldsSeen(")).toContain('form.fields.map((x) => x.kind).join(",")');
    // End the span at the G2 capture section (G2's own composedPath()[0] lives BELOW this, and is
    // not part of the fill-redemption path this pin guards) — not at maybeOpen far downstream.
    const fillEntry = spanOf(ct, "async function fillCardIntoForm(", "// ---- G2 save-card capture");
    // And only in a payment provider's card document (the worker checks the origin the
    // browser reports before it mints, and again at redemption; this is the content script's own refusal).
    expect(fillEntry).toContain('if (typeof sig !== "string" || !cardBox) return nothing("no_form");');
    // Round-8 review: each check tests the form it names (no "!form || cardSigOf(now)" mix-up), the first before the card
    // is asked for and the second after it came back, before the write.
    const sigChecks = [...fillEntry.matchAll(/if \(!(form|now) \|\| cardSigOf\(\1\) !== sig\) return nothing\("no_form"\);/g)];
    expect(sigChecks.map((m) => m[1]), "sig-matched before the reveal and again before the write").toEqual(["form", "now"]);
    expect(fillEntry.match(/cardSigOf\(/g), "and no other sig test").toHaveLength(2);
    const revealAt = fillEntry.indexOf('await safeSend({ type: "revealCardForFill", itemId })');
    expect(revealAt).toBeGreaterThan(-1);
    expect(sigChecks[0]!.index!).toBeLessThan(revealAt);
    expect(sigChecks[1]!.index!).toBeGreaterThan(revealAt);
    expect(fillEntry.indexOf("const now = cardFormHolding(anchor);")).toBeGreaterThan(revealAt);
    expect(fillEntry).not.toContain("cardFormBySig");
    // Round-11 review: every frame a fill reaches is one where the person chose a field, and it fills the form holding
    // that field; there is no path without the choice (the sibling path is gone).
    expect(fillEntry).toMatch(/const anchor = chosenField\(\);[\s\S]{0,200}?if \(anchor === null\) return nothing\(/);
    // The Tier-1 shape this replaced — any positional pick — must never come back on this path.
    for (const [name, span] of [["cardFormHolding", holding], ["fillCardIntoForm", fillEntry]] as const) {
      expect(span, `${name} has an index fallback`).not.toMatch(/\[0\]|\.at\(|forms\[/);
    }
    // SW side ([U14]/[A3]): a malformed grant (missing kinds/sig) refuses before ANY compose.
    expect(bg).toMatch(/!Array\.isArray\(grant\.kinds\) \|\| typeof grant\.sig !== "string"/);
  });

  it("[U15] reveal composes against the GRANT's frozen kinds — never the live registry, never a frame union", () => {
    expect(bg).toContain("const declared = new Set(grant.kinds)");
    // Exactly ONE declared-set construction — a second (e.g. a registry-fed union) would widen
    // the [T9] brand gate across forms after a mint→redeem rescan.
    expect(bg.match(/const declared = new Set\(/g)).toHaveLength(1);
    expect(spanOf(bg, "async function revealCardForFill(", "const declared = new Set(grant.kinds)")).not.toContain(".cardForms");
  });

  it("[U13] the registry idempotence sig is JSON.stringify(forms) — join would alias [[a,b]] ≡ [[a],[b]]", () => {
    const report = spanOf(ct, "function reportCardForm(", "function cardTargetOf(");
    expect(report).toContain("const sig = JSON.stringify(forms)");
    expect(report).not.toContain(".join(");
    // The GRANT sig stays single-level kinds.join(",") (unambiguous over a flat list) — the two
    // sigs are different beasts and must not converge on one encoding by refactor. One fill mints a grant per target frame: the grant and the fillCard
    // message carry the same per-frame join.
    expect(bg).toContain('sig: t.kinds.join(","), expiresMs');
    expect(bg).toContain('const msg: TabMsg = { type: "fillCard", itemId, sig: t.kinds.join(",") };');
  });

  it("[U17] composedPath()[0] retargets the shadow-blind paths: focusin, input, keydown, click-reopen, focusout (+G2 capture keydown)", () => {
    // The Tier-2 four retarget sites, PLUS one added by G2's card-submit-capture keydown-Enter
    // path (design §G2 [X2-A3]) — a shadow-blind Enter in a card field must retarget the same way.
    // PLUS one added 2026-08-22 by the signup reuse alert's `focusout` listener: a new-password
    // field inside a shadow root blurs shadow-blind exactly like it focuses, so it retargets the
    // same way or the warning silently never fires on those checkouts. PLUS one added 2026-10 by
    // the reuse alert's per-value custody `input` listener (security review, root cause E) — it
    // must see the same shadow-retargeted field the keydown armed. PLUS one added by round-6 review H1:
    // the press listener (pointerdown/touchstart/mousedown) records the innermost element a press landed
    // on, so only a press on the card field itself chooses it. EIGHT total; reverting any to
    // e.target drops the count. The submit listener and the click submit-control probe stay
    // deliberate non-members (submit does not compose; the control probe walks the WHOLE path).
    // The `[=(]` prefix keeps the count over CODE shapes only.
    expect(ct.match(/[=(] ?e\.composedPath\(\)\[0\]/g)).toHaveLength(8);
    // [K15] RE-SCOPED (design 2026-07-26 §Gate+pins, deliberate): the C1 chip adds a SECOND
    // consumer to the focusin listener, and the design's binding resolution is
    // `const t = e.composedPath()[0] ?? null; maybeOpen(t); void maybeCardChip(t);` — ONE retarget
    // site feeding both surfaces, so the count above legitimately stays 5. The literal-argument
    // form `maybeOpen(e.composedPath()[0] ?? null)` is therefore RETIRED: keeping it would have
    // forced a second `composedPath()[0]` (count 6) purely to satisfy a pin — the tripwire firing
    // on a real shape change, not a weakening. The anchor still proves BOTH surfaces are wired to
    // the RETARGETED node (an `e.target` regression re-blinds shadow-DOM checkouts) and that the
    // login dropdown is still driven first.
    expect(ct).toMatch(/"focusin",[\s\S]{0,160}?maybeOpen\(t\)[\s\S]{0,80}?maybeCardChip\(t\)/);
    expect(ct).toMatch(/"input",[\s\S]{0,120}?e\.composedPath\(\)\[0\] \?\? e\.target/);
    expect(ct).toMatch(/"keydown",[\s\S]{0,120}?e\.composedPath\(\)\[0\] \?\? e\.target/);
    expect(ct).toMatch(/"click",[\s\S]{0,200}?e\.composedPath\(\)\[0\]/);
    expect(ct).toMatch(/"focusout",[\s\S]{0,160}?e\.composedPath\(\)\[0\]/);
  });

  it("[U16] the shadow sweep skips our own closed-shadow UI host (no self-observation loop)", () => {
    // chrome.dom.openOrClosedShadowRoot PIERCES closed roots, so the sweep would otherwise
    // discover + observe our own dropdown/banner/toast root — and every UI render would re-enter
    // onMutations, self-sustaining a ~150 ms re-render loop in the multi-step auto-open window.
    // No runtime test can catch this (jsdom has no chrome.dom); the guard is the pin.
    const cu = readFileSync(extensionSrc + "content-ui.ts", "utf-8");
    expect(cu).toMatch(/export function isOwnUiHost\(/);
    // The sweep must consult it BEFORE probing an element's shadow root, and skip on a match.
    expect(ct).toMatch(/if \(isOwnUiHost\(n as Element\)\) continue;[\s\S]{0,120}?shadowRootOf\(/);
  });

  it("[U18] setValue: full event envelope in order, then ONE re-assert gated on an EMPTY read-back", () => {
    const sv = spanOf(ct, "function setValue(", "function setSelectedIndex(");
    // Order is the fidelity contract: focus → keydown → native write → input → keyup → change,
    // and the re-assert guard sits strictly AFTER the envelope.
    expect(sv).toMatch(
      /input\.focus\(\);[\s\S]*?new KeyboardEvent\("keydown"[\s\S]*?nativeValueSetter\.call\(input, value\);[\s\S]*?new InputEvent\("input"[\s\S]*?new KeyboardEvent\("keyup"[\s\S]*?new Event\("change"[\s\S]*?if \(input\.value === ""\)/,
    );
    // Exactly TWO writes: the envelope's + the guarded re-assert. A third (or an unguarded
    // second) is the blind re-assert [U18] forbids — a masker's reformat is SUCCESS, not a miss.
    expect(sv.match(/nativeValueSetter\.call\(input, value\)/g)).toHaveLength(2);
  });

  it("[U21] the copy-instead line: exact neutral copy, one reason at a time, Fill gated on fillable alone", () => {
    // Re-scoped (round-11 review; was crossOriginFormsOnly): with no payment provider's card
    // form to fill, the popup says in one line why its rows copy instead: two provider card frames ask for the same
    // detail, a provider's form the page shows on a site andvari may not run on (named, to allow), the page takes the
    // card in its own fields, or (Safari) andvari is not running on the page at all (allow it on Every Website).
    // Byte-exact, capability-framed sentences.
    // F24 (2026-08-13 audit): lowercase brand — if a sentence-initial capital is ever wanted, rephrase so the brand is
    // not the first word.
    const er = readFileSync(extensionSrc + "errors.ts", "utf-8");
    // Each reason is a named line of errors.ts (its words are not pinned here).
    for (const k of ["CARD_PAGE_FORM", "CARD_PROVIDER_NOT_ALLOWED_SAFARI", "CARD_PROVIDER_NOT_ALLOWED", "CARD_PROVIDER_NOT_ALLOWED_ANY_SAFARI", "CARD_PROVIDER_NOT_ALLOWED_ANY", "CARD_DUPLICATE_FIELDS"]) {
      expect(er).toMatch(new RegExp(`export const ${k} =\\s*"`));
    }
    expect(er, "the brand is lowercase in running copy").not.toContain("Andvari fills a card");
    // The provider's host fills the line's slot(s); with none known, every website.
    expect(er).toContain("return fillApproved(safari ? CARD_PROVIDER_NOT_ALLOWED_SAFARI : CARD_PROVIDER_NOT_ALLOWED, host);");
    expect(er).toContain("if (host === null) return safari ? CARD_PROVIDER_NOT_ALLOWED_ANY_SAFARI : CARD_PROVIDER_NOT_ALLOWED_ANY;");
    // The SW answers ONE of them, in one place: a provider's card form → fillable (with the frames the person chose in),
    // unless two provider frames offer one kind → doubled; else a provider's frame the page shows on a site it has heard
    // nothing from → allowOrigin; else the page's own card form → pageFormOnly; else, in Safari, nothing of the page
    // reported → allowEverywhere. An eligible frame can never also raise a reason, so gating Fill on `fillable` alone
    // renders no Fill button beside the line.
    const offers = spanOf(bg, "async function cardFillOffers(", "function asCardFillOutcome(");
    expect(offers).toContain('const none: Res<"cardFillOffers"> = { fillable: false, origin: null, frames: [], pageFormOnly: false };');
    expect(offers).toContain("if (kindsOfferedTwice(records).length > 0) return { ...none, doubled: true };");
    expect(offers).toContain("const frames = chosenCardFrames(records, Date.now()).map(({ frameId, origin, kinds, ancestors }) => ({ frameId, origin, kinds, ancestors: ancestors ?? null }));");
    // Round-13 review: card fields tapped in two payment forms fill neither; the popup says so and offers Start over.
    expect(offers).toContain("if (choicesSpanForms(records, Date.now())) return { ...none, mixed: true };");
    expect(offers.indexOf("if (kindsOfferedTwice(records).length > 0)")).toBeLessThan(offers.indexOf("if (choicesSpanForms(records, Date.now()))"));
    expect(er).toContain(`export const CARD_MIXED_FORMS = "You tapped card fields in two different payment forms; tap the one you want to pay with, then Fill.";`);
    // Round-12 review: a provider frame the page shows that has not reported refuses before anything is offered.
    expect(offers.indexOf("if (allow !== null) return originless ? { ...none, noFrameOrigin: true } : { ...none, allowOrigin: allow };")).toBeLessThan(offers.indexOf("if (provider.length > 0) {"));
    expect(offers).toContain("return { fillable: true, origin: frames[0]?.origin ?? provider[0]!.origin, frames, pageFormOnly: false };");
    expect(offers).toContain("if (allow !== null) return originless ? { ...none, noFrameOrigin: true } : { ...none, allowOrigin: allow };");
    expect(offers).toContain("if (pageCardFormsOnly(records)) return { ...none, pageFormOnly: true };");
    expect(offers).toMatch(/if \(BUILD_TARGET === "safari" && cardReports\.get\(tabId\)\?\.top !== true[^\n]*\n\s*await delay\(250\);\n\s*if \(cardReports\.get\(tabId\)\?\.top !== true\) return \{ \.\.\.none, allowEverywhere: true \};/);
    // The site named is a HINT from the page's own srcs (its top frame's report): it picks the words, never a frame.
    expect(bg).toContain("return heard?.hints.find((o) => !heard.origins.has(o)) ?? null;");
    expect(pp).toMatch(/if \(cardFill\.fillable\) \{\s*acts\.append\(\s*actBtn\(\s*T\.BTN_FILL/);
    // The Fill names exactly which card details it writes, never a bare count (round-12 review).
    // Round-13 review: and names the documents a provider frame sits in below the top one ("js.stripe.com inside
    // rewards.example"; cardrelease.ts fillDestination).
    expect(pp).toContain("? fillApproved(T.FILL_DESTINATION_DETAILS, fillDestination(cardFill.frames), cardDetailNames(cardFill.frames.flatMap((f) => f.kinds)))");
    expect(pp).toContain(": fillApproved(T.FILL_DESTINATION, String(cardFill.origin));");
    expect(pp).not.toMatch(/fields\)`/);
    const reason = spanOf(pp, "function cardCopyReason(", "function renderCards(");
    expect(reason).toMatch(/if \(cardFill\.fillOff === true\) return cardFillOffLine\(safari\);\s*if \(cardFill\.mixed === true\) return CARD_MIXED_FORMS;\s*if \(cardFill\.fillable\) return null;/);
    // Start over lets every choice in the tab go (the worker, popup-only), then asks again what a Fill would reach; it
    // shows only with the two-forms line, whose remedy it is.
    expect(pp).toMatch(/cardsStartOver\.addEventListener\("click", \(\) => \{[\s\S]{0,120}?await ask\(\{ type: "clearCardChoices" \}\);\s*cardFill = cardFillOf\(await ask\(\{ type: "cardFillOffers" \}\)\);/);
    expect(pp).toContain("cardsStartOver.hidden = items.length === 0 || cardFill.mixed !== true;");
    expect(reason).toMatch(/if \(cardFill\.fillable\) return null;\s*if \(cardFill\.doubled === true\) return CARD_DUPLICATE_FIELDS;\s*if \(cardFill\.noFrameOrigin === true\) return CARD_NO_FRAME_ORIGIN;\s*if \(cardFill\.allowOrigin !== undefined\) return cardProviderNotAllowedCopy\(cardFill\.allowOrigin, safari\);\s*if \(cardFill\.pageFormOnly\) return CARD_PAGE_FORM;\s*if \(cardFill\.allowEverywhere === true\) return cardProviderNotAllowedCopy\(undefined, safari\);\s*return null;/);
    expect(pp).toContain('const why = cardCopyReason(BUILD_TARGET === "safari");');
    // The Fill sends back exactly the frames this popup showed (round-11 review).
    expect(pp).toContain('const r = await ask({ type: "fillCardFromPopup", itemId, frames: cardFill.frames });');
    expect(pp).toContain("cardsPspNote.hidden = items.length === 0 || why === null;");
    // The popup's delayed re-query diffs every field (a late provider-frame report must surface or clear the line),
    // folding a missing field (mixed-version SW) to false.
    expect(pp).toContain("o2.fillable !== cardFill.fillable || o2.origin !== cardFill.origin || JSON.stringify(o2.frames) !== JSON.stringify(cardFill.frames) || o2.pageFormOnly !== cardFill.pageFormOnly || o2.allowOrigin !== cardFill.allowOrigin || o2.allowEverywhere !== cardFill.allowEverywhere || o2.doubled !== cardFill.doubled");
    expect(pp).toContain("pageFormOnly: offer.pageFormOnly === true");
  });
});

describe("Tier-3 card autofill pins (design 2026-07-23-…-tier3.md §7) — V1–V4 structural anchors", () => {
  const bg = readFileSync(extensionSrc + "background.ts", "utf-8");
  const ct = readFileSync(extensionSrc + "content.ts", "utf-8");
  const dt = readFileSync(extensionSrc + "detect.ts", "utf-8");

  const spanOf = (src: string, from: string, to: string): string => {
    const a = src.indexOf(from);
    const b = src.indexOf(to);
    expect(a, `span start missing: ${from}`).toBeGreaterThan(-1);
    expect(b, `span end missing/out of order: ${to}`).toBeGreaterThan(a);
    return src.slice(a, b);
  };

  it("[W9] the radio card-type write commits via .checked and NEVER setValue/the native value setter", () => {
    // A radio's `.value` is its brand token, so a text write + a text verifyLanded would bless an
    // UNSELECTED group as "filled". setRadioChecked is the ONE card write that must stay off the
    // setValue path — select the winner by `.checked`, verify `.checked === true`.
    const radioWrite = spanOf(ct, "function setRadioChecked(", "let filling = false");
    expect(radioWrite).toContain(".checked = true");
    expect(radioWrite, "radio write must not call setValue").not.toContain("setValue(");
    expect(radioWrite, "radio write must not touch the native value setter").not.toContain("nativeValueSetter");
  });

  it("[W9] the radio fill branch routes through radioIndexFor + setRadioChecked, never deriveCardWrite/setValue", () => {
    // The radio arm picks with the pure radioIndexFor and commits with setRadioChecked — it must
    // never fall into the deriveCardWrite → setValue text arm (which would stamp a radio's brand
    // token into `.value` and falsely verify a filled group).
    const radioBranch = spanOf(ct, "for (const ref of form.fields.filter(isRadioRef))", "// §4 card path only");
    expect(radioBranch).toContain("radioIndexFor(");
    expect(radioBranch).toContain("setRadioChecked(");
    expect(radioBranch, "radio branch reaches deriveCardWrite").not.toContain("deriveCardWrite(");
    expect(radioBranch, "radio branch reaches setValue").not.toContain("setValue(");
    // Radios are held OUT of the text/select loop by ref shape (type==="radio") so one can never
    // reach the setValue/setSelectedIndex arm in the first place.
    expect(ct).toMatch(/const isRadioRef = \(f: CardFormFieldRef\): boolean =>[\s\S]{0,80}?\.type === "radio"/);
    expect(ct).toContain("const nonRadio = form.fields.filter((f) => !isRadioRef(f));");
  });

  it("[W11] the radio group fills LAST — after the whole text/select loop, before the closing blur", () => {
    // A synthetic radio click fires PAGE listeners (no isTrusted needed) and may submit/navigate,
    // detaching unfilled PAN/expiry inputs — so every text/select field is written first, and the
    // closing blur/focusout still lands on the last DATA field, not the radio.
    const textLoop = ct.indexOf("for (const { kind, input } of [...nonRadio");
    const radioLoop = ct.indexOf("for (const ref of form.fields.filter(isRadioRef))");
    const closingBlur = ct.indexOf('lastWritten.dispatchEvent(new FocusEvent("blur"');
    expect(textLoop, "text/select loop present").toBeGreaterThan(-1);
    expect(radioLoop, "radio loop present").toBeGreaterThan(-1);
    expect(radioLoop, "radio loop must run AFTER the text/select loop").toBeGreaterThan(textLoop);
    expect(closingBlur, "closing blur must run AFTER the radio loop").toBeGreaterThan(radioLoop);
  });

  it("[W7] formlessGroups' inert remainder is EXACTLY selects + cardtype radios (review-fold predicate)", () => {
    // [T1] re-scoped to "login-inert-control-blind": a cardtype RADIO is an input but login-inert
    // (excluded by its TYPE) and a select is input-inert — both ride the inert remainder or a
    // brand-radio/expiry-<select> row beside a password CVV would satisfy the early-stop a level too
    // low and split the PAN off the cluster. Review-fold: every OTHER card-classified input
    // (tel/number PANs, negative-name CVVs — kind "none"/!textLike but cardKind non-null) must STAY
    // in the pool via the cardKind clause, or the shipped password-CVV↔PAN clustering splits and
    // the [A7] save-suppression loses its anchor. The pin is the FULL predicate. G3 [X3-A3] adds
    // `cardpostal` to the inert set (login-inert, attaches post-formation) alongside radios.
    const fg = spanOf(dt, "export function formlessGroups(", "const remaining = new Set(inputs)");
    expect(fg).toContain(
      'f.input instanceof HTMLInputElement &&\n    (f.kind !== "none" || f.textLike || (f.cardKind !== null && f.cardKind !== "cardpostal" && f.input.type !== "radio"))',
    );
    expect(fg).toContain("const inputs = loose.filter(loginEligible);");
    expect(fg).toContain("const inert = loose.filter((f) => !loginEligible(f));");
  });

  it("[W4] the ASCII-fold lives at the cardKindFromTokens chokepoint, NEVER inside tokens()", () => {
    // tokens() also feeds isCvvNameOrId → buildLoginForm.suppressSave, a login-capture verdict that
    // MUST stay byte-identical; folding there would move a login verdict. The card path folds ONE
    // level up (tokens(fold(raw)) at cardKindFromTokens) so only card classification sees the folded
    // alphabet. Reverting to tokens(raw) — or sliding fold into tokens() — must red this pin.
    const cardKind = spanOf(dt, "function cardKindFromTokens(", "/** [U6] label-source bounds");
    expect(cardKind).toContain("tokens(fold(raw))");
    const toks = spanOf(dt, "function tokens(raw: string)", "function tokenMatch(");
    expect(toks, "tokens() must not fold — it feeds the login suppressSave verdict").not.toContain("fold(");
  });

  it("[V4] the discovery badge paints CARD_BADGE_TEXT only when a card form is eligible AND there is no login count", () => {
    // refreshTabBadge is the tab's SINGLE badge authority so the login count and the card dot never
    // clobber each other: login count takes precedence; the dot paints ONLY when loginCount === 0
    // and a payment provider's card frame is in the tab (the only
    // frames a card can go to).
    expect(bg).toContain('const CARD_BADGE_TEXT = "•"');
    // Review-fold: refreshTabBadge went SYNC — its origin now comes from the recorded top-frame
    // sender.origin (st.topOrigin), never a tab.url read; no await, no lock interleave.
    const badge = spanOf(bg, "function refreshTabBadge(", "/** Popup ONLY:");
    // The [A4] discipline extends to the badge: no tab.url / topOrigin(tabId) read in its body.
    expect(badge).not.toContain("await topOrigin(");
    expect(badge).not.toMatch(/tab\.url/);
    expect(badge).toContain("const loginCount = host !== \"\" ? matchesFor(host).length : 0;");
    expect(badge).toContain("loginCount > 0 ? String(loginCount) : top !== null && eligibleCardFrames(tabId).length > 0 ? CARD_BADGE_TEXT : \"\"");
    expect(badge).toContain("chrome.action.setBadgeText({ tabId, text })");
    // …and "eligible" is the release rule's own answer, nothing looser.
    expect(bg).toContain("function eligibleCardFrames(tabId: number): { frameId: number; origin: string }[] {\n  return providerCardFrames(tabs.get(tabId)?.cardForms ?? {});\n}");
  });

  it("[V4] a top-level navigation clears the card dot in the [A4] loading handler, beside the cardForms delete", () => {
    // The dot must not outlive the form: the same loading handler that voids the card registry
    // clears the badge — but ONLY when the badge IS the dot (getBadgeText === CARD_BADGE_TEXT), so a
    // live login count is left for the destination's own pageInfo to repaint. No `.url` read (that
    // would be a `tabs`-permission bump — already pinned by [A4] above).
    const handler =
      bg.match(/onUpdated\.addListener\(\(tabId, changeInfo\) => \{\s*if \(changeInfo\.status !== "loading"\) return;[\s\S]*?\n\}\)\)?;/)?.[0] ?? "";
    expect(handler.length, "the status===loading card-clear handler must exist").toBeGreaterThan(0);
    expect(handler).toContain("getBadgeText({ tabId })");
    // (2026-10: the reuse warning's "!" is nav-lifetime too — it was about the page the user left.)
    expect(handler).toContain('cur === CARD_BADGE_TEXT || cur === REUSE_BADGE_TEXT ? chrome.action.setBadgeText({ tabId, text: "" })');
    expect(handler).toContain("delete st.cardForms");
  });
});

describe("C1 in-page card chip pins (design 2026-07-26 §Gate + pins) — zero-data, [A4]/[A5] anchors", () => {
  const bg = readFileSync(extensionSrc + "background.ts", "utf-8");
  const cu = readFileSync(extensionSrc + "content-ui.ts", "utf-8");
  const ms = readFileSync(extensionSrc + "messages.ts", "utf-8");

  const spanOf = (src: string, from: string, to: string): string => {
    const a = src.indexOf(from);
    const b = src.indexOf(to);
    expect(a, `span start missing: ${from}`).toBeGreaterThan(-1);
    expect(b, `span end missing/out of order: ${to}`).toBeGreaterThan(a);
    return src.slice(a, b);
  };

  it("[S7] the two chip messages carry NO VALUES — exact request literals, boolean-only responses", () => {
    // [A2]: a page-controlled member (host/kinds/frameId) is the shape already struck once. The
    // request literals must stay MEMBERLESS, so adding one is a contract edit a reviewer sees.
    expect(ms).toContain('{ type: "cardChipOffer" }');
    expect(ms).toContain('{ type: "openPopupForCards" }');
    // The Res branches admit no `string` type — no origin echo, no item name, no masked identity.
    expect(ms).toMatch(/T extends "cardChipOffer"\s*\?\s*\{ fillable: boolean; locked: boolean \}/);
    expect(ms).toMatch(/T extends "openPopupForCards"\s*\?\s*\{ opened: boolean \}/);
    // [S4b] the repair nudge rides the typed wire (a rename on one side is a silent no-op). The chip needs only the asking frame's own record, so the nudge is that frame's card rescan.
    expect(ms).toContain('| { type: "rescanCardForms" }');
    expect(bg).toContain('const rescan: TabMsg = { type: "rescanCardForms" };');
  });

  it("[C2] cardChipOffer is PASSIVE (a focus loop must not defer the idle autolock); the click is NOT", () => {
    // [K13]: page script can fire *trusted* focus at frame rate, so the offer stream is page-driven
    // traffic, not user activity. `openPopupForCards` rides a real isTrusted click and stays out.
    const set = bg.match(/const PASSIVE_MSGS = new Set<Req\["type"\]>\(\[([^\]]*)\]\)/)?.[1] ?? "";
    expect(set.length, "PASSIVE_MSGS literal must exist").toBeGreaterThan(0);
    expect(set).toContain('"cardChipOffer"');
    // 2026-07-27 audit (bug-ext-gating--0): `matches` rides the SAME trusted focusin (the login
    // dropdown's open-query, one line above the chip's in the focusin listener) and `pendingSave`
    // fires on every top-frame load — both page-driven, so both must stay passive or a two-field
    // focus loop / an auto-refreshing tab holds the vault unlocked indefinitely.
    expect(set).toContain('"matches"');
    expect(set).toContain('"pendingSave"');
    expect(set).not.toContain("openPopupForCards");
    // 2026-08-13 audit (F01): `capturedCredential` was pinned OUT of this set on the reasoning
    // that "a submit is a real user activity" — and that reasoning was the defect. A submit is
    // page-DRIVEABLE (`form.requestSubmit()` fires one with isTrusted TRUE and no user gesture),
    // so a scripted loop in any frame re-armed the idle alarm forever, silently: a username-only
    // capture sends password:"" and the SW answers with no `pending`, so no banner is ever drawn.
    // Driveability is the whole test here, so it is passive; the user's save signal is the banner
    // click (`resolvePendingSave`), which stays out.
    expect(set, "capturedCredential is page-driveable (requestSubmit) ⇒ it must NOT re-arm the autolock").toContain('"capturedCredential"');
    // 2026-09-13 audit (H01, recheck R02): `passwordReuse` rides a value-set plus a TRUSTED
    // focusout a page can drive on its own signup field at will — the same driveability test as
    // capturedCredential — so it is passive too; the H02 typed-gesture gate bounds the ORACLE,
    // not the arm. Out of this set, a blur loop re-arms the idle alarm forever.
    expect(set, "passwordReuse is page-driveable (value-set + trusted blur) ⇒ it must NOT re-arm the autolock").toContain('"passwordReuse"');
    // …while genuine user activity keeps re-arming: none of these may ever join the passive set
    // (each rides an isTrusted gesture in our closed-shadow UI, the popup, or a banner click).
    for (const active of ["reveal", "allItems", "resolvePendingSave", "generate", "linkUri"]) {
      expect(set, `${active} must re-arm the autolock (real user activity)`).not.toContain(`"${active}"`);
    }
  });

  it("[S4a] the pageInfo topOrigin write PERSISTS (regression pin for the shipped V4 badge bug)", () => {
    // Shipped defect: the write lived only in SW memory, so it died with the ~30 s MV3 idle-death —
    // and `pageInfo` fires ONCE at content init, so nothing rewrote it and the card discovery dot
    // silently stopped appearing. Every other TabState mutation persists; so must this one.
    const pageInfo = spanOf(bg, 'case "pageInfo": {', 'case "updateStatus":');
    const write = pageInfo.indexOf("st.topOrigin = sender.origin;");
    const persist = pageInfo.indexOf("persistTabs();");
    expect(write, "the pageInfo topOrigin write must exist").toBeGreaterThan(-1);
    expect(persist, "the topOrigin write must be followed by persistTabs()").toBeGreaterThan(write);
    // The badge repaint stays — the record and the paint are one unit.
    expect(pageInfo).toContain("void refreshTabBadge(tabId);");
  });

  it("[S2] a top-level nav marks the tab stale SYNCHRONOUSLY — before the async topOrigin erase", () => {
    // The erase can only run after `await ensureLoaded()`; between navigation-start and that
    // microtask the map still holds the PREVIOUS document's top origin and card records, which
    // are exactly what the badge and the chip gate read. The marker is added beside `cardGrants.delete`
    // (pre-await) and released in a `finally` so a failed hydrate can't blind the tab forever.
    expect(bg).toContain("const topOriginPendingClear = new Set<number>();");
    const handler =
      bg.match(/onUpdated\.addListener\(\(tabId, changeInfo\) => \{\s*if \(changeInfo\.status !== "loading"\) return;[\s\S]*?\n\}\)\)?;/)?.[0] ?? "";
    expect(handler.length, "the status===loading card-clear handler must exist").toBeGreaterThan(0);
    expect(handler).toMatch(/cardGrants\.delete\(tabId\);[\s\S]{0,400}?topOriginPendingClear\.add\(tabId\);[\s\S]*?await ensureLoaded\(\)/);
    expect(handler).toMatch(/finally \{[\s\S]{0,400}?topOriginPendingClear\.delete\(tabId\);/);
    // 2026-07-27 audit (quality-secdrift--1): the nav must ALSO drop the [S-rate]/[S4b] throttle
    // caches — leaving them let the replay branch answer the NEW document with the PREVIOUS
    // document's cached `fillable`, skipping the [S2] check for up to 250 ms.
    expect(handler).toContain("chipOfferLast.delete(tabId)");
    expect(handler).toContain("chipRepairLast.delete(tabId)");
  });

  it("[S8]/[S1]/[S3] the cardChipOffer gate: no tab URL, no topOrigin() read, a provider's frame only, no vault condition", () => {
    // PLACEMENT: the handler lives inside the refreshTabBadge → "Popup ONLY" span so the shipped
    // [V4] negatives cover it too; these are the gate's OWN pins (the [A4] pin is scoped to the
    // onUpdated handler and [V4] to refreshTabBadge — neither would catch a brand-new handler, and
    // a tab-URL read is the exact defect class the Tier-3 review-fold caught in the badge: it works
    // on broad-grant installs and silently fails on per-site grants).
    const gate = spanOf(bg, "async function cardChipOffer(", "/** C1 §C4");
    expect(gate).not.toMatch(/tab\.url/);
    expect(gate).not.toContain("topOrigin("); // `topOriginPendingClear` has no paren — the real read does
    // [S1] re-scoped (was "strictly frameId 0"): the chip shows only where a card can go —
    // a payment provider's card document, usually a sub-frame — so ANY frame may ask, and its browser-reported origin
    // decides. The frameId must still be a number: the badge's `frameId === undefined ||` disjunct is a fail-OPEN
    // admission, never acceptable for a per-frame render decision. Reproducing it here must red this pin.
    expect(gate).toContain('if (tabId === undefined || typeof frameId !== "number") return no;');
    expect(gate, "the gate must not inherit the badge's fail-open frameId disjunct").not.toContain("frameId === undefined ||");
    // The origin is browser-set on BOTH sides: this message's own (frameOriginOf: sender.origin, else the frame's own
    // sender.url), a provider's card-entry origin, and the frame's record, filed from the same browser report.
    expect(gate).toContain("const origin = frameOriginOf(sender);");
    expect(gate).toContain("if (!isCardProviderOrigin(origin)) return no;");
    expect(gate).toContain("if (rec.origin !== origin || !mayReceiveCard(rec)) return no; // a refusal, NOT a repair case");
    expect(gate.indexOf("if (!isCardProviderOrigin(origin)) return no;"), "a shop's document is refused before anything else is looked up").toBeLessThan(gate.indexOf("CHIP_OFFER_MIN_GAP_MS"));
    expect(spanOf(bg, "async function cardFormInfo(", "function broadcastRescanCardForms(")).toMatch(/const origin = frameOriginOf\(sender\);[\s\S]*?reg\[frameId\] = \{\s*origin, forms: msg\.forms, anchor,/);
    // [S2] mid-nav tabs are refused — and (2026-07-27 audit, quality-secdrift--1) the stale check
    // PRECEDES the [S-rate] replay branch, so an [S2]-marked tab can never be served from cache
    // (belt to the loading handler's chipOfferLast delete — braces).
    expect(gate).toContain("topOriginPendingClear.has(tabId)");
    expect(gate.indexOf("topOriginPendingClear.has(tabId)")).toBeLessThan(gate.indexOf("CHIP_OFFER_MIN_GAP_MS"));
    // [S3] NO vault condition on `fillable` — a chip whose presence tracked "vault holds ≥1 card"
    // (or unlock state) would turn an elementFromPoint hit-test into a live vault-state monitor.
    // `locked` is reported separately as the copy selector, never as a presence gate.
    expect(gate, "fillable must carry no vault condition").not.toContain("session.items");
    // The Safari build has no session of its own: `locked` there is the app's vault (2026-11). It
    // stays the copy selector only — the gate reads the app's vault nowhere else.
    expect(gate).toContain("const locked = APP_VAULT !== null ? !APP_VAULT.unlocked : session === null;");
    expect(gate.match(/APP_VAULT\.unlocked/g), "the app's vault state feeds the copy selector only").toHaveLength(1);
    expect(gate, "fillable must carry no app-vault condition either").not.toMatch(/APP_VAULT\.(cards?|items?|cardFields|secret)\(/);
    // [S-rate] + [S4b]: the gate is throttled, and a MISSING record repairs (never a refusal —
    // a hostile frame must not be able to retry a "no" into a "yes").
    expect(gate).toContain("CHIP_OFFER_MIN_GAP_MS");
    expect(gate).toMatch(/if \(rec === undefined\) \{[\s\S]{0,200}?repairCardRecord\(tabId, frameId, now\);[\s\S]{0,200}?return no;/);
    expect(gate.match(/repairCardRecord\(/g), "the refusal branches never repair").toHaveLength(1);
    // Re-scoped (review #7): the repair's rescan goes to the ONE frame whose record
    // is missing — a provider's frame, past the origin check above — never the tab-wide broadcast. The wide form
    // messaged every frame incl. cross-origin ones, each doing a full document + shadow-root scan: a frame that deletes
    // its own registry entry could drive that as a cross-origin CPU amplifier.
    const repair = spanOf(bg, "function repairCardRecord(", "async function cardChipOffer(");
    expect(repair).toContain("CHIP_REPAIR_MIN_GAP_MS");
    expect(repair).toContain("void chrome.tabs.sendMessage(tabId, rescan, { frameId }).catch(() => {});");
    expect(repair, "the repair must not tab-broadcast the rescan").not.toContain("broadcastRescanCardForms(");
  });

  it("[C4] openPopupForCards ATTEMPTS the one API and answers honestly — never tabs.create, never a pre-mint", () => {
    const act = spanOf(bg, "async function openPopupForCards(", "/** Popup ONLY:");
    // FORBIDDEN: opening popup.html as a tab/window — the popup computes offers against the ACTIVE
    // tab and would see itself.
    expect(act).not.toMatch(/tabs\.create|windows\.create/);
    expect(act).toContain("openPopup");
    // [K14]: an honest `{opened}` needs the RESULT, so G4's fire-and-forget shape is not reusable.
    expect(act).toMatch(/return \{ opened: false \}/);
    expect(act).toMatch(/return \{ opened: true \}/);
    // [S9]: openPopup targets the FOCUSED window's active tab — a click from a tab that is no
    // longer that tab would open trusted chrome pointed at a different origin than the user clicked.
    expect(act).toContain("sender.tab?.active !== true");
    expect(act).toContain("chrome.tabs.query({ active: true, currentWindow: true })");
    // [A5]: the click mints nothing, pre-selects nothing, enumerates nothing — the card grant stays
    // a popup-only mint, and no tab URL is read ([A4]).
    expect(act, "the chip click must not touch the grant store").not.toContain("cardGrants");
    expect(act, "the chip click must not enumerate the vault").not.toContain("session.items");
    expect(act, "the chip click must not reach an item doc").not.toMatch(/\bdoc\b/);
    expect(act).not.toMatch(/tab\.url/);
  });

  it("[K6] exactly ONE attachShadow call site in content-ui.ts — isOwnUiHost is an IDENTITY test", () => {
    // The chip renders into ui()'s EXISTING closed root. A SECOND host would be pierced by
    // chrome.dom.openOrClosedShadowRoot, join `shadowRoots`, get an observer, and — since
    // OBSERVE_OPTS filters class/style/hidden — turn every re-anchor `style` write into an observed
    // mutation: the [U16] self-observation loop, worse. If a second host is ever required,
    // isOwnUiHost becomes a Set test IN THE SAME COMMIT and this pin moves with it.
    expect(cu.match(/attachShadow\(/g)).toHaveLength(1);
  });

  it("[S10] no andvari in-page surface may EVER contain a password input, in any state or path", () => {
    // The structural bound on every habituation argument: the chip may teach "in-page andvari UI
    // exists"; it must never be able to teach "andvari asks for the master password in-page".
    // Any quoting form (attribute or property literal); `type === "password"` comparisons are not
    // matched (no assignment/colon), so field-skipping logic stays legal.
    expect(cu, "content-ui.ts must contain no password input").not.toMatch(/type\s*[=:]\s*["'`]?password/i);
  });

  it("[C1] the chip surface is ZERO-DATA — one boolean in, string literals out", () => {
    // The chip's render input is `{ locked: boolean }` and NOTHING else: no card identity, no item
    // name, no count, no origin. The span is the whole surface (show → close).
    expect(cu).toMatch(/function showCardChip\([\s\S]{0,200}?state: \{ locked: boolean \}/);
    const chip = spanOf(cu, "function showCardChip(", "function closeCardChip(");
    for (const bad of ["MatchItem", "CardItem", "subtitle", "cvv", "expiry", "postal", "brand"]) {
      expect(chip, `chip surface references ${bad}`).not.toMatch(new RegExp(bad, "i"));
    }
    // `number` is BOTH a card field and a TS primitive: strip TYPE positions first so the pin fires
    // on `values.number` / `card.number` and never on the [K11] geometry's arithmetic signatures.
    const chipData = chip.replace(/:\s*number\b/g, ": <t>").replace(/\bas number\b/g, "as <t>").replace(/<number\b/g, "<t");
    expect(chipData, "chip surface references a card number").not.toMatch(/\bnumber\b/i);
    // …and it reads no state member other than `locked` (the copy selector).
    expect(chip.match(/state\.(\w+)/g) ?? [], "chip reads a state member other than locked").toEqual(
      (chip.match(/state\.(\w+)/g) ?? []).filter((m) => m === "state.locked"),
    );
    // Review #4: the labels must be STRING LITERALS. A template literal in this span is the one
    // shape that could interpolate a value into page-adjacent UI without tripping any pin above.
    expect(chip, "chip surface builds text with a template literal").not.toMatch(/`/);
  });

  it("[S3] the chip box is state-INDEPENDENT — a fixed width/height, no intrinsic sizing", () => {
    // Review #2: the fixed box IS the hit-test defence. `document.elementFromPoint` retargets to
    // our closed-shadow host, so a page can probe the chip's rect; if the locked and unlocked
    // copies produced different boxes, that rect would encode LIVE VAULT LOCK STATE — and a page
    // can force trusted focus at frame rate, turning it into a continuous monitor. Deleting the
    // `width` line alone would restore content-sizing (flex default) with every other pin green.
    // 2026-07-27 audit re-anchor: a bare ".chip {" start latched onto the shared
    // `.dropdown, .banner, .toast, .chip {` token block, so every match below could read ANOTHER
    // surface's declaration (the height check was passing off `.anv-sr`'s 1px). The newline
    // prefix pins the span to the .chip rule itself.
    const rule = spanOf(cu, "\n.chip {", ".chip:hover");
    expect(rule, "the .chip box must declare an explicit width").toMatch(/width:\s*\d+px/);
    expect(rule, "the .chip box must declare an explicit height (the locked copy wraps)").toMatch(/height:\s*\d+px/);
    expect(rule, "intrinsic sizing re-opens the locked/unlocked width oracle").not.toMatch(
      /(?:max|min|fit)-content|width:\s*auto/,
    );
    // 2026-07-27 audit (quality-secdrift--3): the fixed box must actually HOLD the two lines it
    // promises. border-box arithmetic over the rule's own declarations: height − vertical padding
    // − borders ≥ 2 × (font-size × line-height) — the shipped 46px left a 30px content box for
    // 35px of text, spilling the locked anti-phishing sentence outside the pill. And overflow
    // must clip: elementFromPoint retargets every shadow descendant to the host, so un-clipped
    // spill (a user minimum font size, a wide font fallback) makes the page-observable painted
    // region state-dependent again — the exact oracle [S3] closes.
    expect(rule, "the .chip box must clip its own text").toMatch(/overflow:\s*hidden/);
    expect(rule).toMatch(/border:\s*1px/); // the 2px border term below assumes a 1px border
    const h = Number(rule.match(/height:\s*(\d+(?:\.\d+)?)px/)![1]);
    const pad = Number(rule.match(/padding:\s*(\d+(?:\.\d+)?)px/)![1]); // first value = vertical
    const [, fs, lh] = rule.match(/font:\s*(\d+(?:\.\d+)?)px\/(\d+(?:\.\d+)?)/)!;
    expect(h - 2 * pad - 2, "two lines at the declared font must fit the border-box height").toBeGreaterThanOrEqual(
      2 * Number(fs) * Number(lh),
    );
  });

  it("[S6]/[K-label] the chip copy is verbatim: the locked line names the TOOLBAR, and neither reads as a submit", () => {
    // Review #3: the locked sentence teaches "unlocking happens in browser chrome, never in-page".
    // Reverting it to "Unlock to fill card" would invert that teaching silently — the page controls
    // the anchor position and could seat the REAL chip against a page-drawn master-password box.
    const chip = spanOf(cu, "function showCardChip(", "function closeCardChip(");
    expect(chip).toContain("const text = state.locked ? T.CARD_CHIP_LOCKED : T.CARD_CHIP;");
    // [K-label] neither label may match detect.ts's SUBMIT_TEXT_RX, or our own chip would read as
    // a submit control to the G2 capture gesture path (read from the lines themselves, whatever their words).
    const submitRx = /sign.?in|log.?in|continue|next|submit|anmelden|einloggen/i;
    for (const label of [extCopy("CARD_CHIP"), extCopy("CARD_CHIP_LOCKED")]) {
      expect(submitRx.test(label), `chip label "${label}" reads as a submit control`).toBe(false);
    }
  });

  it("[S3-lock] a lock retains ONLY page-known facts — never `pending` (plaintext password)", () => {
    // Review #1: a bare tabs.clear() made chip presence an EDGE-TRIGGER for "the vault just
    // locked" — the moment a fake in-page unlock prompt is most credible. The retention is an
    // ALLOW-LIST of fresh objects so a future TabState field is dropped by default.
    const lock = spanOf(bg, "[S3-lock] Retain ONLY", "grants.clear()");
    expect(lock).toMatch(/tabs\.set\(tabId, \{ topOrigin: st\.topOrigin, cardForms: st\.cardForms \}\)/);
    // Strip comment lines before the negative: the rationale comment must be free to NAME the
    // fields it forbids (that is the whole point of writing it down). The pin's subject is the
    // CODE — a retention that actually copies `pending`/`lastUsername` across a lock.
    const lockCode = lock
      .split("\n")
      .filter((l) => !l.trim().startsWith("//"))
      .join("\n");
    for (const secret of ["pending", "lastUsername", "password"]) {
      expect(lockCode, `the lock retention copies ${secret}`).not.toContain(secret);
    }
  });
});

describe("2026-07-27 polish-release audit pins (extension lane) — checkout gating, frame gating, sign-out revoke", () => {
  const bg = readFileSync(extensionSrc + "background.ts", "utf-8");
  const ct = readFileSync(extensionSrc + "content.ts", "utf-8");

  const spanOf = (src: string, from: string, to: string): string => {
    const a = src.indexOf(from);
    const b = src.indexOf(to);
    expect(a, `span start missing: ${from}`).toBeGreaterThan(-1);
    expect(b, `span end missing/out of order: ${to}`).toBeGreaterThan(a);
    return src.slice(a, b);
  };

  it("bug-autofill-ux--0: maybeOpen cedes a suppressSave form's card fields (incl. the demoted CVV) — no login dropdown on a checkout card box", () => {
    // The real-checkout failure of 2026-07-26: a hintless <input type=password
    // name=cvv> built a bogus login form ({password:<cvv>, username:<expiry/PAN/name>}) and a
    // dropdown pick filled vault credentials into the payment fields. The fix is FIELD-LOCAL at
    // the surface (core FieldClassifier CSC-demotion parity) — classify() itself stays byte-frozen
    // with web, so the gate must live in maybeOpen, never in the classifier.
    const open = spanOf(ct, "function maybeOpen(", "async function openFor(");
    expect(open).toContain("cardMisreadAsLogin(f) || (f.suppressSave && cardFormForInput(target) !== null)");
    // ANCHOR-LOCAL IS NOT ENOUGH (the shipped first cut): fillForm writes the FORM's slots, so a
    // dropdown opened on a cardholder-name field misread as the username — neither f.password nor
    // a card-form member — still wrote the vault password into the CVV box. The destination leg
    // must carry the gate; the anchor equality must not come back as the whole rule.
    expect(open, "the anchor-local password-equality leg cannot close the parity gap").not.toContain("f.password === target");
  });

  it("bug-autofill-ux--0: the checkout gate is DESTINATION-local — a genuine password beside card fields still fills", () => {
    // suppressSave is a UNION (detect.ts buildLoginForm): `isCardForm` ∨ lone-CVV, and [A7]
    // isCardForm fires for ANY form carrying a card-NUMBER field. A create-account-at-checkout
    // form is therefore suppressSave for SAVE reasons while its real password field is a
    // legitimate FILL target — so the gate keys on whether the form's password DESTINATION is
    // itself a card field, never on the blunt form-level flag.
    const fn = spanOf(ct, "function cardMisreadAsLogin(", "/** The FIELD-local half");
    expect(fn).toContain("if (!f.suppressSave) return false;"); //        not suppressSave ⇒ never blocked
    expect(fn).toContain("if (p === null) return true;"); //              password-less (username-step) on a card form stays blocked
    expect(fn).toContain("return isCardField(p);"); //                    …else the password DESTINATION decides
    // The two ways to BE a card field: card-form membership (which includes the demoted CVV ref),
    // or — on a lone-CVV form no card form claims (no PAN anchor ⇒ no card form exists) — the
    // masked-code rule the CSC demotion starts from (a document's code box, which the demotion
    // refuses, is still never a credential slot: core gives it no kind at all). ONE resolver:
    // the form-level gate and the per-slot gate below must never drift into two spellings of it.
    const field = spanOf(ct, "function isCardField(", "/** The card form a submit-like control");
    expect(field).toContain("cardFormForInput(el) !== null || isMaskedCode(el.type, el.name, el.id)");
    expect(ct.match(/isMaskedCode\(/g), "the field-local masked-code rule has exactly one call site").toHaveLength(1);
  });

  it("2026-07-27 residual: fillForm re-asks the destination question PER SLOT — an account email can never land in a card box", () => {
    // The shipped fix gated on the form's PASSWORD destination, which is the right question for
    // "may this form fill at all" and leaves the USERNAME slot unexamined. On a legitimate
    // create-account-at-checkout form (suppressSave for [A7] reasons, genuine password field),
    // detect.ts resolves the username by "nearest text field above the password" — routinely a PAN
    // or expiry input that classified as `none`. So the entry-point gate passed the form and
    // fillForm wrote the user's email into a card box. It is also the ONLY gate that survives
    // liveForm's re-resolve, which can hand back a DIFFERENT form than the one that was gated.
    const fill = spanOf(ct, "function fillForm(", "async function copyTotp(");
    expect(fill).toContain("const guard = live.suppressSave;"); // same cheap pre-check as the form gate
    expect(fill).toContain("live.username && s.username && !(guard && isCardField(live.username))");
    expect(fill).toContain("live.password && s.password && !(guard && isCardField(live.password))");
    // The FillOutcome union already carries a partial honestly, and must keep doing so: a skipped
    // username slot answers "password" (not "both"), and both slots skipped falls through to the
    // existing no_fields verdict — which is what makes `fillFromPopup`'s ok:true mean "something
    // really landed" rather than "the message was delivered" (Cut M) on a checkout too.
    expect(fill).toContain('if (!wroteUser && !wrotePass) return { filled: "nothing", code: "no_fields" };');
    expect(fill).toContain('return { filled: wroteUser && wrotePass ? "both" : wroteUser ? "username" : "password" };');
    // The TOTP side-copy still rides on a real write — a fill reduced to nothing must not leave a
    // 2FA code in the clipboard.
    expect(fill.indexOf("if (!wroteUser && !wrotePass)")).toBeLessThan(fill.indexOf("copyTotp(s.totpCode)"));
  });

  it("bug-autofill-ux--0: the chip's [K1] login precedence exempts suppressSave claims — the ceded fields get the chip, one surface per anchor", () => {
    const chip = spanOf(ct, "async function maybeCardChip(", "// ---- dropdown ----");
    expect(chip).toMatch(/lf !== null && !lf\.suppressSave/);
  });

  it("bug-autofill-ux--0: the popup-driven fill applies the SAME destination gate (both entry points agree)", () => {
    // The popup path used the blunt !x.suppressSave, which over-rejected the create-account-at-
    // checkout form the dropdown now fills — two entry points, one rule.
    expect(ct).toContain('all.find((x) => x.kind === "login" && !cardMisreadAsLogin(x)) ?? all.find((x) => !cardMisreadAsLogin(x))');
  });

  it("bug-autofill-ux--2: the focusout listener dismisses the dropdown too, behind the isOwnUiHost exemption", () => {
    // A script-driven focus move (section-expand autofocus, SPA hydration — no mousedown, no Tab)
    // must not leave a stale dropdown whose capture-phase arrow/Enter keys still act on the old
    // form, or co-render it with the chip. The isOwnUiHost exemption keeps the search-box focus
    // handoff into our closed root alive.
    expect(ct).toMatch(
      /addEventListener\(\s*"focusout",[\s\S]{0,900}?isOwnUiHost\(e\.relatedTarget\)[\s\S]{0,900}?dismissCardChip\(\);[\s\S]{0,700}?closeDropdown\(\);/,
    );
  });

  it("bug-ext-gating--2 / quality-secdrift--2: pending saves are FRAME-owned — read is top-frame, resolve is capturer-only", () => {
    // The capture side always defended its frame (background capturedCredential/captureCard);
    // these close the read/resolve half so a cross-origin sub-frame can neither read the top
    // frame's captured metadata nor commit / silently dismiss its pending — login and card twins
    // alike, matching the [S1]/revealCardForFill precedents. The popup (no tab) passes.
    const read = spanOf(bg, 'case "pendingSave": {', 'case "resolvePendingSave"');
    expect(read).toContain("sender.frameId !== undefined && sender.frameId !== 0");
    const login = spanOf(bg, "async function resolvePendingSave(", "// ---- G2 save-card capture");
    expect(login).toContain("sender.tab !== undefined && sender.frameId !== pending.frameId");
    const card = spanOf(bg, "async function resolvePendingCardSave(", "// ---- writes");
    expect(card).toContain("sender.tab !== undefined && sender.frameId !== rec.frameId");
    expect(card, "the card twin stays capturer-only — its banner never crosses frames").not.toContain("frameId !== 0");
    // …and every offerPendingSave send targets frame 0: the metadata never rides into sub-frames
    // (the render was always isTop-gated content-side; the delivery now matches it). Since the
    // offer number (each offer of a pending under a new number, so a press on an older banner is
    // told apart) the offer is built in ONE place, offerOf, and each of its five senders (the
    // onUpdated re-offer, reofferPendingSaves, aimAndOffer, commitApprovedSave's failure fallback,
    // the re-aim after a settle) sends what it built to frame 0.
    expect(bg.match(/\{ type: "offerPendingSave"/g) ?? []).toHaveLength(1);
    const offers = bg.match(/= offerOf\(/g) ?? [];
    expect(offers).toHaveLength(5);
    expect(bg.match(/= offerOf\([^)]*\);[\s\S]{0,600}?sendMessage\(tabId, (?:msg|m), \{ frameId: 0 \}\)/g) ?? []).toHaveLength(offers.length);
  });

  it("bug-ext-gating--2 (regression half): the LOGIN resolve admits frame 0 — capture and offer live in different frames", () => {
    // Capturer-ONLY deadlocked every sub-frame login: content runs with allFrames, so a sub-frame
    // login records pending.frameId = N, but the re-offer surface is top-frame only
    // (offerPendingSave is sent { frameId: 0 }; the post-nav poll renders only when isTop). The
    // user's Save click therefore always arrives from frame 0 ≠ N → "nothing pending" forever, and
    // because capturedCredential refuses a cross-frame overwrite of a live pending, that stale
    // pending then SQUATS the tab's single slot for the tab's life (persisted through SW death),
    // silently dropping every later capture in the tab — top-frame ones included.
    const login = spanOf(bg, "async function resolvePendingSave(", "// ---- G2 save-card capture");
    // Sub-frame capture → resolved from frame 0 → passes the gate…
    expect(login).toContain("sender.frameId !== pending.frameId && sender.frameId !== 0");
    // …while a hostile non-zero, non-owning frame is still refused (the disjunction stays an AND
    // chain: any relaxation to `||` would admit every frame in the tab).
    expect(login, "the frame gate must stay a conjunction").not.toMatch(/sender\.frameId !== pending\.frameId \|\|/);
    // Dismiss must be reachable from frame 0 too, or the squat survives the user closing the
    // banner: the guard sits ABOVE the dismiss branch, so admitting frame 0 clears the slot.
    expect(login.indexOf("sender.frameId !== 0")).toBeLessThan(login.indexOf('if (action === "dismiss")'));
    // No new exposure: frame 0 could already READ any frame's pending (password stripped).
    const read = spanOf(bg, 'case "pendingSave": {', 'case "resolvePendingSave"');
    expect(read).toContain("sender.frameId !== undefined && sender.frameId !== 0");
  });

  it("bug-web--0 (extension half): doSignOut revokes the server session — bounded, best-effort, and NEVER from doLock", () => {
    // Android/desktop both AWAIT a bounded logout on sign-out; without it "Sign out" leaves the
    // refresh token valid server-side for ~30 days. logout() never throws and the race caps the
    // wait. Since the A16 review (2026-10, R4) the local erase comes FIRST: doLock("signout")
    // erases and reports the pair it saw, and the revoke rides on that pair afterwards, on an api
    // of its own (the worker's has forgotten it). doLock stays revoke-free: a lock KEEPS the
    // session (quick-unlock re-arm).
    const so = spanOf(bg, "async function doSignOut(", "/** Re-arm the policy idle lock");
    expect(so).toMatch(/Promise\.race\(\[revoker\.logout\(\), delay\(5000\)\]\)/);
    expect(so.indexOf('await doLock("signout", seen, sayLost);')).toBeGreaterThan(-1);
    expect(so.indexOf('await doLock("signout", seen, sayLost);')).toBeLessThan(so.indexOf("revoker.logout()"));
    const lock = spanOf(bg, "async function doLock(", "async function doSignOut(");
    expect(lock).not.toContain("logout(");
  });
});

describe("2026-07-27 polish-release audit pins (extension lane) — in-page a11y, chip dismissal, list order", () => {
  const bg = readFileSync(extensionSrc + "background.ts", "utf-8");
  const ct = readFileSync(extensionSrc + "content.ts", "utf-8");
  const cu = readFileSync(extensionSrc + "content-ui.ts", "utf-8");
  const pu = readFileSync(extensionSrc + "popup.ts", "utf-8");

  const spanOf = (src: string, from: string, to: string): string => {
    const a = src.indexOf(from);
    const b = src.indexOf(to);
    expect(a, `span start missing: ${from}`).toBeGreaterThan(-1);
    expect(b, `span end missing/out of order: ${to}`).toBeGreaterThan(a);
    return src.slice(a, b);
  };

  it("a11y-webext--1: dropdown rows activate on CLICK as well as mousedown — AT virtual-cursor picks work", () => {
    // NVDA/JAWS browse-mode Enter, VoiceOver VO+Space and touch double-tap all dispatch a trusted
    // CLICK, never a mousedown — so a mousedown-only row is announced as a listbox option that a
    // screen-reader user then cannot pick, on the extension's core fill surface. The chip fixed
    // this exact bug for itself (Review #4) and the rows were left out. ONE binder for both rows,
    // so they cannot drift apart again.
    const bind = spanOf(cu, "function bindRowActivation(", "function matchRow(");
    expect(bind).toContain('row.addEventListener("mousedown", activate)');
    expect(bind).toContain('row.addEventListener("click", activate)');
    expect(bind).toContain("if (!e.isTrusted) return;"); // anti-spoof: a page-synthesized event cannot fill
    expect(bind).toContain("e.preventDefault()"); //         focus stays on the page field, so it stays fillable
    for (const [fn, arg] of [["matchRow", "pick"], ["actionRow", "act"]] as const) {
      const at = cu.indexOf(`function ${fn}(`);
      expect(at, `${fn} missing`).toBeGreaterThan(-1);
      const body = cu.slice(at, cu.indexOf("\n}", at));
      expect(body, `${fn} must bind activation through the shared binder`).toContain(`bindRowActivation(row, ${arg});`);
      expect(body, `${fn} must not grow a second, drifting listener`).not.toContain("addEventListener");
    }
  });

  it("a11y-webext--12: the chip has a keyboard activation path, and it is announced", () => {
    // [K10] forbids a tabindex (real focus must stay in the page's card field), so a pure-keyboard
    // user could SEE the chip and had no way to trigger the one thing it does. The document-capture
    // handler already sees trusted keydowns while a chip is live; one low-collision chord there is
    // the only shape available. It must stay chip-scoped and dropdown-free ([K4]).
    const key = spanOf(cu, "a11y-webext--12: the chip's keyboard activation", "if (!dropdownEl) return; // a lone chip");
    expect(key).toContain("chipEl && !dropdownEl && e.altKey && e.key === \"ArrowDown\"");
    expect(key).toContain("dismissChipSurface()"); // [K9] the surface goes before the action
    // Strip comments before the negative: the rationale is free to NAME what it forbids.
    const keyCode = key
      .split("\n")
      .filter((l) => !l.trim().startsWith("//"))
      .join("\n");
    expect(keyCode, "[K4]: the chip must never touch the dropdown's reopen suppression").not.toContain("suppressOpenUntil");
    // Discoverability: an untabbable surface that does not say its key does not have one.
    const chip = spanOf(cu, "function showCardChip(", "function closeCardChip(");
    expect(chip).toContain("const spoken = state.locked ? T.CARD_CHIP_LOCKED_LABEL : T.CARD_CHIP_LABEL;");
    expect(chip, "the SPOKEN form must not alter the [S6] visible sentences").toContain("const text = state.locked ? T.CARD_CHIP_LOCKED : T.CARD_CHIP;");
    // The spoken lines are lines of their own, not the visible ones.
    expect(extCopy("CARD_CHIP_LABEL")).not.toBe(extCopy("CARD_CHIP"));
    expect(extCopy("CARD_CHIP_LOCKED_LABEL")).not.toBe(extCopy("CARD_CHIP_LOCKED"));
  });

  it("a11y-webext--0: the banners answer Escape, carry a labelled role, and never drop focus to <body>", () => {
    // The banner host is appended to documentElement, so its buttons sit at the very END of the
    // page's tab order — inside a 30 s idle close. Escape was the only realistic keyboard
    // dismissal and the keydown gate did not even consult bannerEl.
    const keys = spanOf(cu, "document.addEventListener(\n    \"keydown\"", "const reanchor =");
    expect(keys).toContain("!dropdownEl && !chipEl && !bannerEl");
    expect(keys).toContain("bannerDecline?.();");
    // …but NOT consumed, for Review #2's reason (a banner sits over the site's own modal).
    expect(keys.indexOf("bannerDecline?.()")).toBeLessThan(keys.indexOf("if (!dropdownEl) return;"));
    const shell = spanOf(cu, "function bannerShell(", "function closeBanner(");
    expect(shell).toContain('bar.setAttribute("role", "group")');
    expect(shell).toContain('bar.setAttribute("aria-label", "andvari")');
    expect(shell).toContain("bar.tabIndex = -1;"); // script-focusable only — never a new tab stop
    const offer = spanOf(cu, "function offerBanner(", "export function showSaveBanner(");
    // The verdict removes the focused button; focus must land somewhere real, not on <body>.
    expect(offer.indexOf("actions.remove()")).toBeLessThan(offer.indexOf("bar.focus()"));
    // Escape runs the GHOST path (close + onDismiss), and only while the offer is unanswered.
    expect(offer).toContain("bannerDecline = decline;");
    expect(offer).toContain("bannerDecline = null; // answered");
  });

  it("quality-deadcode--2: ONE banner builder — the offers differ only by spec", () => {
    // They were ~95% identical, so every a11y contract had to be restated three times and
    // a11y-webext--0 is exactly the one that was not. The shared body must keep the pinned
    // ordering (announce the offer, then the verdict) and the isTrusted gates.
    const offer = spanOf(cu, "function offerBanner(", "export function showSaveBanner(");
    expect(offer.indexOf("announceLive(`andvari:")).toBeLessThan(offer.indexOf("announceLive(r.text)"));
    expect(offer.match(/if \(!e\.isTrusted\) return;/g), "both buttons stay isTrusted-gated").toHaveLength(2);
    // …and the exports are thin: no second copy of the shell may reappear.
    expect(cu.match(/bannerShell\(\)/g), "bannerShell has exactly one caller").toHaveLength(2); // decl + call
    // (showLinkOffer left with the in-page search-all fill — security review 2026-10, root cause B.)
    for (const fn of ["export function showSaveBanner(", "export function showCardSaveBanner("]) {
      const at = cu.indexOf(fn);
      expect(at, `${fn} missing`).toBeGreaterThan(-1);
      const wrap = cu.slice(at, cu.indexOf("\n}", at));
      expect(wrap, `${fn} must delegate to offerBanner`).toContain("offerBanner({");
      expect(wrap, `${fn} must not rebuild the shell itself`).not.toContain("bannerShell()");
    }
  });

  it("quality-secdrift--5: [K8] really IS one dismissal path — every content-ui close tells content.ts", () => {
    // content-ui closed the chip directly from four places content.ts cannot observe: the
    // outside-mousedown handler, the Escape branch and positionChip's two auto-closes. Each left
    // `chipAnchor` set and `chipGen` un-bumped, so an offer still in flight could repaint the chip
    // the user had just dismissed — reachable on any site whose widget preventDefault()s mousedown
    // (custom menus, date pickers): no blur, no focusout, nothing told content.ts.
    expect(cu).toContain("function dismissChipSurface(): void {");
    const dismiss = spanOf(cu, "function dismissChipSurface(", "function ui(): ShadowRoot");
    expect(dismiss).toContain("const onDismiss = chipDismissed;");
    expect(dismiss).toContain("closeCardChip();");
    expect(dismiss).toContain("onDismiss?.();");
    // closeCardChip stays the callback-FREE primitive, or content.ts's own dismissal recurses.
    const close = spanOf(cu, "export function closeCardChip(", "/** [K8] every close that ORIGINATES");
    expect(close).toContain("chipDismissed = null;");
    expect(close, "the primitive must not call back").not.toContain("onDismiss");
    // All four origin sites route through it, and content.ts supplies the handler.
    // The declaration + the FIVE origin sites: outside-mousedown, Escape, the a11y-webext--12
    // chord, and positionChip's disconnected/off-screen auto-closes.
    expect(cu.match(/dismissChipSurface\(\)/g) ?? []).toHaveLength(6);
    expect(ct).toContain("onDismiss: dismissCardChip");
  });

  it("quality-secdrift--4: the chip's SW-wake mitigation exists CONTENT-side, per the design's [K13]", () => {
    // What shipped was a per-tab SW-side throttle plus a per-INPUT content dedupe; neither reduces
    // wakes, because the SW's cache is consulted only after handle()'s await ensureLoaded(). A page
    // that focus-loops N distinct card fields therefore bought N wakes. The design asked for a
    // per-document cache — this is it, on the SW's own window so there is one number, not two.
    const chip = spanOf(ct, "async function maybeCardChip(", "// ---- dropdown ----");
    expect(chip).toContain("const cached = chipOffer !== null && now - chipOffer.t < CHIP_OFFER_CACHE_MS");
    expect(chip).toContain('const r = cached ?? (await safeSend({ type: "cardChipOffer" }));');
    // Every [K12]/[K5] re-check must still run on the replay path — the cache skips the MESSAGE,
    // never the gate.
    expect(chip.indexOf("const r = cached")).toBeLessThan(chip.indexOf("if (gen !== chipGen) return;"));
    expect(chip).toContain("if (filling) return;");
    // Invalidated where the registry it answers about changes.
    expect(spanOf(ct, "function reportCardForm(", "function cardTargetOf(")).toContain("chipOffer = null;");
    expect(ct).toContain("const CHIP_OFFER_CACHE_MS = 250;");
    expect(bg).toContain("CHIP_OFFER_MIN_GAP_MS = 250");
  });

  it("bug-ext-gating--1 / F01: the login submit capture needs a fresh GESTURE (isTrusted alone is not one), and the top frame outranks a sub-frame", () => {
    // requestSubmit() fires `submit` with isTrusted TRUE (it is a UA "fire an event"), so the
    // isTrusted gate costs the documented case nothing — while dispatchEvent(new SubmitEvent(...))
    // arrives FALSE and reached the handler, letting any frame forge a capture. It stays as the
    // cheap first refusal…
    const submit = spanOf(ct, "bug-ext-gating--1: this listener WAS ungated", 'document.addEventListener(\n    "click"');
    expect(submit).toContain("if (!e.isTrusted) return;");
    // …but 2026-08-13 audit F01: it is NOT the gate. The very case the comment above names —
    // requestSubmit() — needs no user gesture at all, so a 1 px form ticking `requestSubmit()`
    // captured on every tick (and, before capturedCredential became passive, re-armed the idle
    // autolock forever with nothing on screen). A fresh unconsumed click/Enter is now the gate,
    // the card lane's shape: form first, THEN consume, so a foreign submit cannot burn the
    // gesture the real login form is about to need.
    expect(submit).toContain("if (f && consumeLoginGesture()) captureNow(f);");
    // The gesture is recorded by the login lane's OWN trusted listeners — any click (a JS "Sign in"
    // element that calls requestSubmit() is an ordinary login shape) and Enter in a field.
    expect(ct).toMatch(/"click",\s*\(e\) => \{\s*if \(!e\.isTrusted\) return;\s*recordLoginGesture\(\);/);
    // …recorded BEFORE the dropdown's Enter check (a row pick is user activity too — the page
    // routinely auto-submits behind it), which also anchors this to the login keydown listener.
    expect(ct).toMatch(/e\.key !== "Enter"[\s\S]{0,600}?recordLoginGesture\(\);[\s\S]{0,600}?dropdownWillConsumeEnter\(\)/);
    // Its slot is PRIVATE to the login lane: recording into the card lane's one-shot would hand
    // the card capture the free 1 s window [X2-A3] forbids.
    const gesture = spanOf(ct, "function consumeLoginGesture(", "function captureNow(");
    expect(gesture).toContain("loginGesture.consumed = true;");
    expect(gesture, "the login gate must not reach into the card lane's slot").not.toContain("trustedGesture");
    // Slot ownership: a top-frame capture may EVICT a sub-frame's pending; every other pairing is
    // still refused, so the squat (which silently suppressed the real Save banner) is closed.
    const cap = spanOf(bg, "async function capturedCredential(", "const username = msg.username ||");
    expect(cap).toContain("st.pending.frameId !== frameId && frameId !== 0");
    // …and the sticky per-tab lastUsername is top-frame only (it steers saveTargetFor).
    expect(cap).toContain("if (msg.username && frameId === 0)");
  });

  it("F01 follow-up: the SW's own popup fill ARMS the login gesture, so an auto-submitting site still banners", () => {
    // The gesture gate closed a scripted-capture hole and opened a silent one: a popup fill IS a
    // real user click, but it lands in the popup's document, so a site that submits itself the
    // moment its fields change (fill → the page's change handler → requestSubmit()) found no
    // gesture in THIS document, captured nothing, and the Save banner simply never appeared.
    const branch = spanOf(ct, 'if (msg.type === "fillItem") {', 'if (__ANDVARI_CARDFILL__ && msg.type === "fillCard")');
    expect(branch).toContain("recordLoginGesture();");
    // Armed BEFORE the fill: fillForm's input/change events can drive the page's requestSubmit()
    // synchronously, so an arm placed after the round-trip is an arm after the submit it exists for.
    expect(branch.indexOf("recordLoginGesture();")).toBeGreaterThan(-1);
    expect(branch.indexOf("void fillItem(")).toBeGreaterThan(-1);
    expect(branch.indexOf("recordLoginGesture();")).toBeLessThan(branch.indexOf("void fillItem("));
    // …and only when there IS a form to fill: the no_form early return must not leave a window armed
    // on a page we never touched.
    expect(branch.indexOf('code: "no_form"')).toBeLessThan(branch.indexOf("recordLoginGesture();"));

    // The recorders are an AUTHORITY LIST, not a gate — the opposite of senderHost, where a new
    // caller is the outcome the pin wants. Every recordLoginGesture() call site widens what counts
    // as the user's submit gesture, so exactly three, each argued in the source: the trusted click,
    // Enter in a field, and this SW-delivered fill. A fourth SHOULD red this pin.
    expect(ct.match(/recordLoginGesture\(\);/g) ?? [], "each recorder is a vetted user-gesture source").toHaveLength(3);
    // The property F01 bought is unchanged: nothing else admits a submit, so a scripted
    // requestSubmit() loop with no gesture anywhere still consumes nothing and captures nothing.
    const gate = spanOf(ct, "function consumeLoginGesture(", "function captureNow(");
    expect(gate).toContain("if (loginGesture && !loginGesture.consumed && Date.now() - loginGesture.t < LOGIN_GESTURE_MS)");
    // One-shot, and wide enough for a sign-in that round-trips before it submits (the reason the
    // login window is not the card lane's 1 s).
    expect(gate).toContain("loginGesture.consumed = true;");
    expect(ct).toContain("const LOGIN_GESTURE_MS = 10_000;");
  });

  it("ux-parity--2: extension lists sort by name, transliterating CORE's comparator", () => {
    // Web sorts (localeCompare) and core sorts (sortedBy name.lowercase); the extension listed in
    // server change-feed order, so the popup's hoard reshuffled as items were edited. Sorted at the
    // ONE projection every login surface reads through, and at the card twin.
    expect(bg).toContain("function loginItems(): DecryptedItem[] {\n  return session ? session.items.filter((i) => i.doc.type === \"login\").sort(byName) : [];");
    expect(bg).toContain('.filter((i) => i.doc.type === "card").sort(byName)');
    const cmp = spanOf(bg, "const byName = (a: DecryptedItem", "function loginItems(");
    expect(cmp).toContain("a.doc.name.toLowerCase()");
    expect(cmp, "a locale collator would be a THIRD order, not core's").not.toContain("localeCompare");
  });

  it("bug-ext-gating--4: the designed RP host-permission probe exists, and the popup hides what cannot work", () => {
    // A runtime-withheld host permission breaks the RP-ID claim with SecurityError, which the
    // engine maps to bio_cancelled → "Setup was cancelled — try again when you're ready.", forever.
    // The probe routes it to the honest bio_unsupported line (which names the PIN) instead.
    expect(bg).toContain("async function bioRpPermissionHeld(): Promise<boolean> {");
    // Design 2026-11-15 §15: no build has a default server; the RP origin is the public instance's.
    expect(bg).toContain("const BIO_RP_ORIGIN_PATTERN = `${PUBLIC_INSTANCE.origin}/*`;");
    const enroll = spanOf(bg, "const biometricDep: QuBiometric = {", "async evalPrf(");
    expect(enroll).toContain("if (!(await bioRpPermissionHeld())) return { credentialId: \"\", prfEnabled: false, prfSalt };");
    // The popup's capability probe must ask the same question — a button that can only fail is the
    // bug, not the ceremony.
    const probe = spanOf(pu, "async function probeBioCapable(", "const label = bioLabel();");
    expect(probe).toContain("await bioRpPermissionHeld()");
    expect(probe).toContain("typeof navigator.credentials?.create === \"function\"");
    // One spelling of the RP origin, derived — connector.ts claims it, the SW probes it.
    const cx = readFileSync(extensionSrc + "connector.ts", "utf-8");
    expect(cx).toContain("const RP_ID = new URL(PUBLIC_INSTANCE.origin).hostname;");
    expect(cx, "the public host must not be re-spelled as a literal").not.toContain('"vault.andvaripass.com"');
  });

  it("ux-parity--1 (extension half): sign-out is a two-step arm-confirm, disarmed on blur", () => {
    // Every other surface confirms; here one click on a footer button adjacent to "Lock" wiped the
    // quick-unlock enrollment (PIN/biometric re-setup required). The popup has no dialog surface,
    // so this is the options page's own inline idiom.
    // Design §4.4: the first click also says how many captures not saved the sign-out deletes;
    // the step (unsavedarm.ts unsavedArmStep, tested in the extension) asks a sign-out once always.
    const so = spanOf(pu, "let signOutArmed: number | null = null;", "/* ---- footer ---- */");
    expect(so).toContain("const step = unsavedArmStep(signOutArmed, now.count, true);");
    expect(so).toContain("signOutArmed = step.armed;");
    expect(so.indexOf("signOutArmed = step.armed;")).toBeLessThan(so.indexOf('ask({ type: "signOut" })'));
    expect(so).toContain('el("sign-out").addEventListener("blur", disarmSignOut)');
  });
});

describe("TOTP-add lane pins (design 2026-08-12) — add-only contract, popup-only sender gate", () => {
  const bg = readFileSync(extensionSrc + "background.ts", "utf-8");
  const ct = readFileSync(extensionSrc + "content.ts", "utf-8");

  const spanOf = (src: string, from: string, to: string): string => {
    const a = src.indexOf(from);
    const b = src.indexOf(to);
    expect(a, `span start missing: ${from}`).toBeGreaterThan(-1);
    expect(b, `span end missing/out of order: ${to}`).toBeGreaterThan(a);
    return src.slice(a, b);
  };

  it("writeTotp is ADD-ONLY and SW-validated: the exists refusal and the parse gate both precede the put", () => {
    const w = spanOf(bg, "async function writeTotp(", "async function setTotp(");
    // The one contract line: an item that already carries a code refuses, whatever the surface.
    expect(w).toContain('code: "exists"');
    expect(w.indexOf('code: "exists"')).toBeLessThan(w.indexOf("putExisting("));
    // The SW normalizes + parse-gates ITSELF — a surface's validation is never the gate.
    expect(w).toContain("normalizeTotp(rawTotp)");
    expect(w).toContain("isValidTotp(totp)");
    expect(w.indexOf("isValidTotp(totp)")).toBeLessThan(w.indexOf("putExisting("));
  });

  it("setTotp is popup-only, and the page otpauth lane is retired (security review 2026-10, root cause E)", () => {
    const s = bg.slice(bg.indexOf("async function setTotp("), bg.indexOf("return writeTotp(target, msg.totp);"));
    expect(s).toContain("if (sender.tab !== undefined) return"); // a page never reaches a TOTP write
    // The page lane scraped any otpauth:// link out of the DOM (hidden or planted) — gone, both halves.
    for (const gone of ["function pageTotpTarget(", "function totpOffer(", "async function addTotpFromPage("]) expect(bg).not.toContain(gone);
    expect(ct).not.toContain("maybeOfferTotp");
    const m = /const PASSIVE_MSGS = new Set<Req\["type"\]>\(\[([^\]]*)\]\)/.exec(bg);
    expect(m).not.toBeNull();
    expect(m![1], "a real popup add is user activity — it must re-arm the idle lock").not.toContain('"setTotp"');
  });
});

describe("2026-08-13 audit pins (extension lane) — F18 caller binding on the three unbound handlers", () => {
  const bg = readFileSync(extensionSrc + "background.ts", "utf-8");
  const ct = readFileSync(extensionSrc + "content.ts", "utf-8");
  const msgs = readFileSync(extensionSrc + "messages.ts", "utf-8");

  const spanOf = (src: string, from: string, to: string): string => {
    const a = src.indexOf(from);
    const b = src.indexOf(to);
    expect(a, `span start missing: ${from}`).toBeGreaterThan(-1);
    expect(b, `span end missing/out of order: ${to}`).toBeGreaterThan(a);
    return src.slice(a, b);
  };

  it("the dispatch hands `sender` to BOTH newly-bound handlers (a dropped argument is the whole defect)", () => {
    // `fillFromPopup(msg.itemId)` and `linkUri(msg.itemId, msg.host)` were the only two effectful
    // cases in the switch that never saw who was calling.
    // (2026-11: the popup's confirmed other-site fill rides a third argument; the sender is still the second.)
    expect(bg).toContain('return fillFromPopup(msg.itemId, sender, typeof msg.confirmedOtherSite === "string" ? msg.confirmedOtherSite : null, typeof msg.page === "string" ? msg.page : null);');
    expect(bg).toContain("return linkUri(msg, sender);");
  });

  it("every build: a login saved for another site fills only after the person confirmed it, for THIS login on THIS page (confirmedOtherSite)", () => {
    const f = spanOf(bg, "async function fillFromPopup(", "// ---- S3 in-page card fill");
    // The confirmation is the token of the question asked: it holds for that login, on that top-level origin only.
    expect(f).toContain("const confirmed = confirmedOtherSite !== null && confirmedOtherSite === otherSiteConfirmation(itemId, top);");
    expect(f).toContain('if (!confirmed && (page === null || !matchLogins(uris, { webHost: page, packageName: "" }, pslResolve))) {');
    expect(f).toContain('return { ok: false, code: "not_allowed", error: "confirm other site", needsConfirm: otherSiteQuestion(itemId, saved, top, pslResolve) };');
    const q = readFileSync(extensionSrc + "othersite.ts", "utf-8");
    expect(q).toContain("return `${top} ${itemId}`;");
    expect(q).toContain("confirm: otherSiteConfirmation(itemId, top)");
    // Decided before any grant exists for the tab.
    expect(f.indexOf("const confirmed =")).toBeGreaterThan(-1);
    expect(f.indexOf("const confirmed =")).toBeLessThan(f.indexOf("grants.set(tab.id,"));
    // The popup sends it only from the confirmation's own Fill button, with the token the worker handed over.
    const popup = readFileSync(extensionSrc + "popup.ts", "utf-8");
    expect(popup).toContain('const r =\n    confirmedOtherSite === undefined\n      ? await ask({ type: "fillFromPopup", itemId, page })\n      : await askedFor(ask({ type: "fillFromPopup", itemId, confirmedOtherSite, page }));');
    expect(popup).toContain("confirmOtherSite(itemId, r.needsConfirm);");
    expect(popup.match(/void fillItem\(itemId, q\.confirm\);/g), "one caller passes a confirmation").toHaveLength(1);
    expect(spanOf(popup, "function confirmOtherSite(", "/** The list payload already carries the username")).toContain("void fillItem(itemId, q.confirm);");
  });

  it("fillFromPopup is POPUP ONLY, refused before anything else runs (its card twin's guard, verbatim)", () => {
    const f = spanOf(bg, "async function fillFromPopup(", "// ---- S3 in-page card fill");
    expect(f).toContain('if (sender.tab !== undefined) return { ok: false, code: "not_allowed", error: "not allowed from a page" };');
    // It mints a grant for whatever tab is ACTIVE — which need not be the sender's tab or origin —
    // so the refusal must precede the tab query, not merely exist somewhere in the body. (Both
    // indices are asserted present: a missing guard is -1, which would "pass" an ordering test.)
    expect(f.indexOf("sender.tab !== undefined")).toBeGreaterThan(-1);
    expect(f.indexOf("sender.tab !== undefined")).toBeLessThan(f.indexOf("chrome.tabs.query"));
    // The sibling that already did this must not regress alongside it.
    const c = spanOf(bg, "async function fillCardFromPopup(", "/** Content (S3 redemption)");
    expect(c).toContain("if (sender.tab !== undefined) return");
  });

  it("linkUri binds a TAB sender to ITS OWN host — a page cannot make an item match a site it never visited", () => {
    // linkUri closes the file, so this span runs to EOF rather than to the next section header.
    const l = bg.slice(bg.indexOf("async function linkUri("));
    expect(l.length, "linkUri must exist").toBeGreaterThan(0);
    expect(l).toContain("if (sender.tab !== undefined && senderHost(sender) !== webHost) return");
    // The refusal must sit ahead of the write: this handler persists to the server, so a late
    // check would still have appended the uri locally. (-1 must never satisfy the ordering.)
    expect(l.indexOf("senderHost(sender) !== webHost")).toBeGreaterThan(-1);
    expect(l.indexOf("senderHost(sender) !== webHost")).toBeLessThan(l.indexOf("putExisting("));
    // The popup keeps its freedom (its host comes from activeTabHost() under activeTab), which is
    // exactly what the `sender.tab !== undefined` conjunct buys.
    expect(l, "the guard must stay tab-scoped, not blanket").toContain("sender.tab !== undefined &&");
  });

  it("reveal's host gate reads the BROWSER-SET origin for tab senders, never the page-supplied msg.host", () => {
    // The span is reveal() alone: since 2026-11 the Safari app-vault lane (appVaultHandle,
    // appVaultReveal) sits between reveal() and the card-copy comment, and is pinned on its own below.
    const r = spanOf(bg, "function reveal(msg: Extract<", "/** Card copy egress");
    const own = r.slice(0, r.indexOf("\n}\n") + 3);
    expect(own).toContain("const webHost = sender.tab !== undefined ? senderHost(sender) : normalizeHost(msg.host);");
    // The old unconditional read is the defect: a sandboxed frame has an opaque `sender.origin`
    // but a perfectly real `location.hostname`, so the two can disagree.
    expect(own, "msg.host must never be the tab sender's identity").not.toContain("const webHost = normalizeHost(msg.host);");
    // The app-vault twin: msg.host is read only for the popup, which is this extension's own page
    // judged from the browser-set sender (never the mere absence of a tab); a sender with no tab
    // that is not that page is refused; a tab sender is released nothing by a host match at all,
    // only by redeeming the popup's one-shot grant at its origin.
    const app = spanOf(bg, "async function appVaultReveal(", "async function appVaultCode(");
    expect(app).toContain('const ask = appVaultAsk(sender, isExtensionPageSender(sender, EXTENSION_BASE) ? "show" : "fill");');
    expect(app).toMatch(/if \(ask\.asker === "popup"\) \{[\s\S]{0,200}?const webHost = normalizeHost\(msg\.host\);[\s\S]{0,400}?\} else if \(tabId === undefined\) \{\s*allowed = false;\s*\} else \{[\s\S]{0,400}?loginGrantRedeemable\(grants\.get\(tabId\), msg\.itemId, sender\.origin, Date\.now\(\)\)/);
    expect(app.match(/normalizeHost\(msg\.host\)/g), "the popup branch is the only reader of msg.host").toHaveLength(1);
  });

  it("[A2]/[A3] senderHost is the ONE spelling of caller identity, and fails closed", () => {
    const s = spanOf(bg, "function senderHost(", "/** Contract reveal rules");
    expect(s).toContain('typeof sender.origin !== "string" || sender.origin === "" || sender.origin === "null"');
    expect(s).toContain("return hostOfUrl(sender.origin);");
    // ONE spelling means every gate reads it — reveal's host and linkUri's own-host rule are each
    // pinned to their own span above, which is what actually proves the seam is CONNECTED. This
    // count is only the floor: an exactly-2 pin would red the gate on a THIRD handler correctly
    // adopting the host gate, i.e. it would punish the outcome the pin exists to encourage.
    expect(
      (bg.match(/senderHost\(sender\)/g) ?? []).length,
      "the F18 host gates must route through the one spelling",
    ).toBeGreaterThanOrEqual(2);
  });

  it("reveal's `explicit` is popup-only — a page frame never bypasses the host gate (security review 2026-10)", () => {
    // `msg.explicit === true` used to short-circuit AHEAD of the host gate for every sender, on the
    // theory that only a trusted click in our closed-shadow dropdown set it. The page owns that
    // shadow root's HOST element, so it could make the dropdown transparent and steer the click:
    // root cause B. A tab sender's flag is now ignored (extension/src/revealgate.ts) and a
    // cross-site fill into a page needs the popup's one-shot grant.
    const c = spanOf(msgs, "/** Secret for a fill.", '| { type: "fillFromPopup"');
    expect(c).toContain("`explicit` from a TAB sender is IGNORED");
    expect(c).not.toContain("deliberate BYPASS");
    const r = spanOf(bg, "function reveal(msg: Extract<", "/** Card copy egress");
    expect(r).toContain("revealGate({");
    expect(r).toContain("fromTab: sender.tab !== undefined,");
    expect(r).not.toContain("msg.explicit === true ||");
    // …and the page side never asks for it at all.
    expect(ct).not.toMatch(/explicit:\s*true/);
    expect(ct.match(/fill(?:Item|FromDropdown)\([^)]*, true\)/g) ?? []).toHaveLength(0);
  });
});

/**
 * 2026-08-30 audit pins (G19) — the 0.23.0–0.25.0 invariants whose WIRING lives in the
 * chrome-bound modules this repo's extension suite structurally cannot import
 * (locksequence.test.ts states the constraint). The leaves are tested where they live
 * (knownlogins.test.ts, reusealert.test.ts) but the leaves never touch storage or the send —
 * moving KLKEY to storage.local, dropping its sign-out wipe, bypassing reofferDecision, or
 * reordering the reuse-alert egress ahead of its gate would pass every leaf test. Same charter
 * as every block above: editing a pinned line must break this file first, deliberately.
 */
describe("2026-08-30 audit pins (extension lane) — KLKEY residency/wipe, pending-TTL routing, reuse-alert egress gate", () => {
  const bg = readFileSync(extensionSrc + "background.ts", "utf-8");
  const ct = readFileSync(extensionSrc + "content.ts", "utf-8");

  const spanOf = (src: string, from: string, to: string): string => {
    const a = src.indexOf(from);
    const b = src.indexOf(to, a);
    expect(a, `span start missing: ${from}`).toBeGreaterThan(-1);
    expect(b, `span end missing/out of order: ${to}`).toBeGreaterThan(a);
    return src.slice(a, b);
  };

  it("the known-logins digest record (KLKEY) lives in storage.session ONLY — sealed, and every touch goes through the seal", () => {
    // storage.local would survive a browser exit with the (site, username) digests AND the HMAC
    // key beside them. Since A16 (security review 2026-10) the record is also SEALED in
    // storage.session (sessionseal.ts: AES-GCM under a non-extractable key in the extension
    // origin's IndexedDB), so every touch goes through the seal's "knownLogins" kind — the seal
    // owns the slot key, and the storagefence test holds every storage.session write to it.
    const touches = [...bg.matchAll(/sessionSeal\.(?:get|set|remove)\("knownLogins"/g)];
    expect(touches.length, "the KLKEY read/rebuild/wipe sites must exist").toBeGreaterThanOrEqual(4);
    expect(bg).not.toMatch(/chrome\.storage\.\w+\.(?:get|set|remove)\([^)]*KLKEY/);
    // The rebuild writes the whole record (key + digests), typed.
    expect(bg).toContain('await sessionSeal.set("knownLogins", ok, { key: toB64(knownLoginsKey), digests } satisfies KnownLoginsRecord);');

    // H91 (2026-09-13 audit): count EVERY mention, not regex matches — a helper or an alias
    // (`const area = chrome.storage.local; await area.set({ [nsk(KLKEY)]: … })`) adds a touch the
    // sweep above never sees. Strip the prose (the routes.test.ts code() idiom — the comments
    // legitimately name the key to state the rule) and require each remaining line that names the
    // record, by its constant or by its seal kind, to be one of the shapes deliberately approved.
    const code = bg
      .replace(/\/\*[\s\S]*?\*\//g, "")
      .split("\n")
      .filter((l) => !l.trim().startsWith("//") && !l.trim().startsWith("*"));
    const klLines = code.filter((l) => l.includes("KLKEY") || l.includes('"knownLogins"'));
    expect(klLines.length, "the constant plus its touches").toBeGreaterThanOrEqual(touches.length + 1);
    for (const l of klLines) {
      const approved =
        /^const KLKEY = /.test(l.trim()) || // the constant itself
        /sessionSeal\.(?:get|set|remove)\("knownLogins", /.test(l) || // a touch through the seal
        l.includes("const keys = [QKEY, KLKEY,"); // purgeOriginNamespace's single key list, below
      expect(approved, `KLKEY reached code this pin has not approved: ${l.trim()}`).toBe(true);
      expect(l, `KLKEY must never touch a chrome.storage area by name: ${l.trim()}`).not.toMatch(/chrome\.storage\./);
    }
    // R07: the second half of the H91 sweep — the RAW KEY, not just the record's name. A
    // `chrome.storage.local.set({ k: toB64(knownLoginsKey) })` names no KLKEY and passed the loop
    // above. Every code line that names the key must be one of the approved shapes, and none may
    // touch a chrome.storage area.
    const keyLines = code.filter((l) => l.includes("knownLoginsKey"));
    expect(keyLines.length, "the declaration, the guard, the mint, the digest build, the sealed set and the two wipes").toBeGreaterThanOrEqual(7);
    for (const l of keyLines) {
      const t = l.trim();
      const approvedKey =
        t === "let knownLoginsKey: Uint8Array | null = null;" || // the memory-only declaration
        t === "knownLoginsKey = null;" || // the sign-out / untrusted-compartment wipe
        t === "if (originKey === currentOriginKey) knownLoginsKey = null;" || // the per-origin purge wipe
        t === "if (!knownLoginsKey) {" || // the rebuild's reuse-or-mint guard
        t === "knownLoginsKey = rec?.key ? fromB64(rec.key) : crypto.getRandomValues(new Uint8Array(16));" || // the mint, from a SEALED get
        t === "const digests = buildKnownLoginDigests(knownLoginsKey, s.items, pslResolve);" || // the digest build
        t.startsWith('await sessionSeal.set("knownLogins", ok, { key: toB64(knownLoginsKey), digests }'); // the single persist, sealed
      expect(approvedKey, `knownLoginsKey reached code this pin has not approved: ${t}`).toBe(true);
      expect(l, `knownLoginsKey must never be near a chrome.storage area: ${t}`).not.toMatch(/chrome\.storage\./);
    }
    // The one line beside other areas is the purge list, and it is safe only because that path
    // REMOVES (through the seal for storage.session, and from storage.local's pre-A15 leftovers).
    const purge = spanOf(bg, "export async function purgeOriginNamespace(", "// Removing the record is only half the wipe");
    expect(purge).toContain("await chrome.storage.local.remove(keys);");
    expect(purge).toContain("await sessionSeal.removeKeys(keys);");
    expect(purge).not.toMatch(/chrome\.storage\.(?:local|sync|session)\.(?:get|set)\(/);
  });

  /**
   * H90 (2026-09-13 audit): the pins above hold for what they name, but they pin STORAGE LINES,
   * not call sites — every one of them is satisfied by the definition of a helper. Deleting the
   * single invocation that wires a helper into the session lifecycle leaves every definition,
   * every constant and every storage literal in place, so the suite stays green while the
   * control stops running. Both live wirings and one deliberate ABSENCE are pinned here, the way
   * the reuse-alert block below pins its call site and its ordering rather than its helper.
   */
  it("the digest rebuild is WIRED: persistSession invokes refreshKnownLogins on every persist", () => {
    // Fail-open-to-nothing if dropped: the pre-digest nag simply returns silently, so no screen
    // ever says the known-logins record went stale. Nothing but this line rebuilds it.
    const persist = spanOf(bg, "function persistSession(", "let knownLoginsKey");
    expect(persist).toContain("void refreshKnownLogins();");
  });

  it("the digest is CONSULTED: capturedCredential asks isKnownLoginWhileLocked before offering a save", () => {
    const captured = spanOf(bg, "async function capturedCredential(", "async function resolvePendingSave(");
    expect(captured).toContain("await isKnownLoginWhileLocked(host, username)");
  });

  it("the TOTP challenge NEVER reaches the session snapshot — its keys are memory-only by construction", () => {
    // pendingTotp holds an authKey and a wrapKey (B1: key material, not a token). It is correctly
    // absent from the SessionSnapshot today and nothing asserted that, so a future "persist the
    // challenge so a popup reopen survives SW death" change would put wrapKey into storage.session
    // with no tripwire — exactly what the declaration's comment argues against. Pin the absence.
    const snap = spanOf(bg, "function persistSession(", 'return sessionSeal.set("session", currentOriginKey, snap)');
    for (const secret of ["pendingTotp", "authKey", "wrapKey"]) {
      expect(snap, `${secret} must never be written into the session snapshot`).not.toContain(secret);
    }
  });

  it("the KLKEY wipe pair: sign-out AND an untrusted compartment erase the record and null the cached key", () => {
    // The record deliberately SURVIVES an idle/manual lock (that survival is its whole function),
    // which makes this conditional the ONE wipe choke point — dropping it leaves the digest set
    // and its key standing after sign-out, for the next account on this profile.
    const wipe = spanOf(bg, 'if (reason === "signout" || !quCompartmentTrusted) {', "if (tabs.size > 0) persistTabs();");
    expect(wipe).toContain("knownLoginsKey = null;");
    expect(wipe).toContain('await sessionSeal.remove("knownLogins", currentOriginKey);');
  });

  it("every locked re-offer routes through reofferDecision, and an expired pending is DROPPED, not offered", () => {
    const gate = spanOf(bg, "function gateReoffer(", "function persistTabs(");
    expect(gate).toContain("const verdict = reofferDecision(p, Date.now(), session !== null);");
    expect(gate).toContain('if (verdict === "expired") {');
    expect(gate).toContain("st.pending = undefined;");
  });

  it("the unlock moment enforces LOCKED_PENDING_TTL_MS BEFORE honoring a pre-approved save — plaintext never outlives its bound", () => {
    const r = spanOf(bg, "function reofferPendingSaves(", "async function commitApprovedSave(");
    expect(r).toContain("if (st.pending.lockedAt !== undefined && Date.now() - st.pending.lockedAt > LOCKED_PENDING_TTL_MS) {");
    // The TTL drop must sit AHEAD of the approved-save fast path: the bound on plaintext-at-rest
    // outranks the offer. (Both indices asserted present — a missing line is -1, which would
    // "pass" a bare ordering test.)
    expect(r.indexOf("LOCKED_PENDING_TTL_MS")).toBeGreaterThan(-1);
    expect(r.indexOf("approvedAt")).toBeGreaterThan(-1);
    expect(r.indexOf("LOCKED_PENDING_TTL_MS")).toBeLessThan(r.indexOf("approvedAt"));
  });

  it("checkPasswordReuse gates BEFORE the send, and the password egresses at exactly one call site", () => {
    const fn = spanOf(ct, "async function checkPasswordReuse(", "// ---- capture engine ----");
    expect(fn).toContain("!shouldAskReuse({");
    expect(fn).toContain('await safeSend({ type: "passwordReuse", password: value });');
    // Gate ahead of egress — reordering the send above shouldAskReuse trips this, not just review.
    expect(fn.indexOf("!shouldAskReuse({")).toBeGreaterThan(-1);
    expect(fn.indexOf("!shouldAskReuse({")).toBeLessThan(fn.indexOf('safeSend({ type: "passwordReuse"'));
    expect(fn).toContain("reuseAsked.set(input, value);");
    // ONE egress: no second path may ship a typed password to the SW under this message type.
    expect(ct.match(/type: "passwordReuse"/g), "exactly one passwordReuse egress").toHaveLength(1);
  });

  it("the reuse check fires from the blur (focusout) listener only — never per keystroke", () => {
    const listener = spanOf(ct, "// Signup reuse alert (2026-08-22)", "// [K3] the Escape sentinel");
    expect(listener).toContain('"focusout",');
    expect(listener).toContain("if (!e.isTrusted) return;");
    expect(listener).toContain("if (t) void checkPasswordReuse(t);");
    // Definition + that one call site and nothing else — a keystroke-path caller would add a third.
    expect(ct.match(/checkPasswordReuse\(/g), "one definition + one (blur-only) call site").toHaveLength(2);
  });
});

/**
 * H122 (audit 2026-09-13): the weakened-KDF security sentence is declared a byte-twin across the
 * three canons — web's WEAK_KDF_MESSAGE, core HouseholdCopy, extension/src/errors.ts — and it had
 * drifted: two canons said "contact your administrator." and the extension said "contact your
 * admin.", which is also what the identity-mismatch sentence directly beside it says in ALL three
 * files. Cosmetic on the day, but this is a sentence the house rules say must never soften, and
 * three hand-maintained copies with no cross-leg pin is exactly how the next reword lands on two
 * clients and not the third. The pin reads the Kotlin and the extension source as text (the
 * enroll-errors/vault-copy idiom) so a one-sided edit breaks here, deliberately, first.
 */
describe("H122 — the weakened-KDF sentence is one sentence in all three canons", () => {
  const errorsTs = readFileSync(extensionSrc + "errors.ts", "utf-8");
  const householdKt = readFileSync(
    fileURLToPath(new URL("../../core/src/commonMain/kotlin/io/silencelen/andvari/core/client/HouseholdCopy.kt", import.meta.url)),
    "utf-8",
  );
  const kotlinConst = (name: string): string => {
    const m = householdKt.match(new RegExp(`const val ${name} = "([^"]+)"`));
    expect(m, `HouseholdCopy.${name} moved — update the pin`).not.toBeNull();
    return m![1]!;
  };

  it("web's WEAK_KDF_MESSAGE is byte-equal to core's WEAK_KDF_ACTION", () => {
    expect(WEAK_KDF_MESSAGE).toBe(kotlinConst("WEAK_KDF_ACTION"));
  });

  it("the extension's sign-in row is byte-equal to core's WEAK_KDF_SIGN_IN, at every one of its copies", () => {
    const signIn = kotlinConst("WEAK_KDF_SIGN_IN");
    // One named line, which every error surface returns.
    const line = errorsTs.match(/export const KDF_POLICY_BLOCKED = ("[^"]*");/);
    expect(line, "errors.ts KDF_POLICY_BLOCKED").not.toBeNull();
    expect(JSON.parse(line![1]!)).toBe(signIn);
    expect((errorsTs.match(/return KDF_POLICY_BLOCKED;/g) ?? []).length, "the sign-in, the PIN and the device unlock").toBeGreaterThanOrEqual(3);
  });

  it("all three canons end on the house word — 'admin', the identity-mismatch twin's word", () => {
    for (const s of [WEAK_KDF_MESSAGE, kotlinConst("WEAK_KDF_ACTION"), kotlinConst("WEAK_KDF_SIGN_IN"), kotlinConst("IDENTITY_MISMATCH")]) {
      expect(s.endsWith("contact your admin."), s).toBe(true);
    }
    expect(errorsTs).not.toContain("contact your administrator");
  });

  /**
   * R40 — the SAME hole, one row later. H67's damaged-keys sentence is declared three times
   * (core HouseholdCopy.ACCOUNT_KEYS_DAMAGED, web VAULT_KEYS_DAMAGED, extension errors.ts) and
   * was pinned three times, each canon against its OWN copy of the literal. Nothing compared
   * them, so a reword done the natural way — edit the Kotlin plus the assertEquals two files
   * away, both of which say "TWIN: web … + extension …" — would leave web and the extension
   * saying the old sentence with every suite green. Two lines, the same two H122 already uses.
   */
  it("H67 — the damaged-account-keys sentence is byte-equal across all three canons", () => {
    const canon = kotlinConst("ACCOUNT_KEYS_DAMAGED");
    expect(VAULT_KEYS_DAMAGED, "web's copy has drifted from core's").toBe(canon);
    expect(errorsTs, "the extension's copy has drifted from core's").toContain(JSON.stringify(canon));
  });
});

describe("H03 / R37 — the push MutationResult union is one union on every push client", () => {
  // Three copies of the wire's per-mutation status: web/src/api/types.ts, extension/src/api.ts,
  // and core's MutationResult. The extension IS a push client (background.ts putItem → POST
  // /api/v1/sync/push with attachmentIds) and shipped H03 without the `rejected` status the server
  // now answers — a permanent refusal rendered as the retryable "Could not save — try again."
  const webTypes = readFileSync(fileURLToPath(new URL("./api/types.ts", import.meta.url)), "utf-8");
  const extApi = readFileSync(extensionSrc + "api.ts", "utf-8");
  const statusUnion = (src: string, what: string): string => {
    const m = src.match(/status: ("applied"(?: \| "[a-z_]+")+);/);
    expect(m, `${what}: MutationResult.status union not found`).not.toBeNull();
    return m![1]!;
  };
  it("extension/src/api.ts carries the same status union as web/src/api/types.ts, `rejected` included", () => {
    const web = statusUnion(webTypes, "web");
    expect(web).toContain('"rejected"');
    expect(statusUnion(extApi, "extension")).toBe(web);
    expect(extApi, "the refusal reason rides beside the status on both").toContain("reason?: string;");
  });
  it("the extension's SaveErrorCode carries the permanent `rejected` rung in both twins", () => {
    for (const f of ["messages.ts", "errors.ts"]) {
      // A9 review MEDIUM-1 added `no_personal_vault` (a served wrap the browser never confirmed is no capture destination).
      // 2026-11: the Safari build saves through the app, so its two outcomes of that hand-off joined the union.
      // Design 2026-11-15 §12.2 rule 4: `shared_vault`, a login in a shared vault is never written by the extension.
      // Design 2026-11-15 §4.4: `server_fork`, nothing is written while a fork stops the server.
      // Design 2026-11-15 §4.4 (a session the server ends): `server_ended`, nothing is saved once the server ended the session.
      // A new item's save whose answer was lost: `cannot_tell`, never "could not save" (a second try sends the same ids).
      // The Safari app's own refusal of a capture handed to it: `app_refused`, never the server's `rejected`.
      expect(readFileSync(extensionSrc + f, "utf-8"), f).toMatch(
        /type SaveErrorCode = "locked" \| "no_personal_vault" \| "conflict" \| "rejected" \| "failed" \| "app_no_account" \| "app_unavailable" \| "shared_vault" \| "server_fork" \| "server_ended" \| "cannot_tell" \| "app_refused";/,
      );
    }
  });
});
