// node --test. Grades spec/test-vectors/next/card-document-id-prefix.json in the extension. A Django checkout gives
// each field the id id_ followed by its name: its card fields (card_number, card_expiry, card_cvc) still fill and save
// as the card, while a real ID card field gets nothing, whether its name or only its label says so. A masked field
// named like a card code that also names a document never becomes the card code. Every mismatch is listed.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { demoteCsc, isMaskedCode } from "./detect.ts";
import { capture, cardFormKinds, cardName, cardWrites, stubControl, type HtmlDecl } from "./testing/carddocumentseam.ts";

interface Field {
  key: string;
  html: HtmlDecl;
  value: string;
  card: string;
  save: boolean;
}
interface Case {
  case: string;
  platform: string;
  fields: Field[];
  capture: { number: string | null; expMonth: string | null; expYear: string | null; csc: string | null };
}

const file = fileURLToPath(new URL("../../spec/test-vectors/next/card-document-id-prefix.json", import.meta.url));
const v = JSON.parse(readFileSync(file, "utf-8")) as { card: { number: string; expMonth: string; expYear: string; csc: string; name: string }; cases: Case[] };
// The parts a save reads from a field: number and expiry (the extension never reads a card code).
const SAVED = new Set(["cc-number", "cc-exp", "cc-exp-month", "cc-exp-year"]);
const controlsOf = (c: Case) => c.fields.map((f) => stubControl(f.html, f.value));
const values = {
  number: v.card.number,
  name: v.card.name,
  cvv: v.card.csc,
  expMonth: v.card.expMonth,
  expYear2: v.card.expYear.slice(2),
  expYear4: v.card.expYear,
};

test("the vector file holds the Django card fields, the three ID card fields and the masked document codes", () => {
  assert.ok(v.cases.every((c) => c.platform === "html"));
  const fields = v.cases.flatMap((c) => c.fields.map((f) => f.html));
  for (const id of ["id_card_number", "id_card_expiry", "id_card_cvc", "id_id_card"]) assert.ok(fields.some((h) => h.id === id), id);
  assert.ok(fields.some((h) => h.name === "idcard"));
  assert.ok(fields.some((h) => h.label === "ID card number" && h.name === "doc_no"));
  assert.ok(fields.some((h) => h.type === "password" && h.name === "passport_cvc"));
  assert.ok(fields.some((h) => h.name === "number" && h.id === "id_card_number" && h.label === null));
  assert.ok(fields.some((h) => h.name === "card-number" && h.id === "id-card-number" && h.label === null));
});

test("fill: each field gets its card kind, and none for a document field", () => {
  const wrong: string[] = [];
  for (const c of v.cases) {
    const kinds = cardFormKinds(controlsOf(c)).map(cardName);
    c.fields.forEach((f, i) => {
      if (kinds[i] !== f.card) wrong.push(`${c.case}/${f.key}: card kind wanted ${f.card}, got ${kinds[i]}`);
    });
  }
  assert.deepEqual(wrong, []);
});

test("fill: a picked card writes only the card's own fields", () => {
  const wrong: string[] = [];
  for (const c of v.cases) {
    const written = new Set(cardWrites(controlsOf(c), values));
    c.fields.forEach((f, i) => {
      const wanted = f.card !== "none";
      if (written.has(i) !== wanted) wrong.push(`${c.case}/${f.key}: written wanted ${wanted}, got ${written.has(i)}`);
    });
  }
  assert.deepEqual(wrong, []);
});

test("save: no document field is read as the card, and the capture is the real card", () => {
  const wrong: string[] = [];
  for (const c of v.cases) {
    const kinds = cardFormKinds(controlsOf(c)).map(cardName);
    c.fields.forEach((f, i) => {
      if (!f.save && SAVED.has(kinds[i]!)) wrong.push(`${c.case}/${f.key}: a save reads it as ${kinds[i]}`);
    });
    const got = capture(controlsOf(c));
    const parts = { number: got?.number || null, expMonth: got?.expMonth || null, expYear: got?.expYear || null };
    const want = { number: c.capture.number, expMonth: c.capture.expMonth, expYear: c.capture.expYear };
    if (JSON.stringify(parts) !== JSON.stringify(want)) wrong.push(`${c.case}: capture wanted ${JSON.stringify(want)}, got ${JSON.stringify(parts)}`);
  }
  assert.deepEqual(wrong, []);
});

const masked = (over: Partial<HtmlDecl>) =>
  stubControl({ tag: "input", type: "password", name: "cvc", id: null, label: null, ariaLabel: null, placeholder: null, autocomplete: null, maxlength: 4, inputmode: "numeric", options: null, ...over });

test("a masked code box that names a document by its label or autocomplete never becomes the card code", () => {
  const cases: [string, Partial<HtmlDecl>, string | null][] = [
    ["label Passport security code", { label: "Passport security code" }, null],
    ["aria-label Visa security code", { ariaLabel: "Visa security code" }, null],
    ["autocomplete section-passport", { autocomplete: "section-passport" }, null],
    ["control: label Card security code", { label: "Card security code" }, "cardcvv"],
    ["control: id id_cvc repeating the name", { id: "id_cvc" }, "cardcvv"],
  ];
  const wrong: string[] = [];
  for (const [what, over, want] of cases) {
    const el = masked(over);
    const got = demoteCsc(null, el.type, el.name, el.id, el as never);
    if (got !== want) wrong.push(`${what}: wanted ${want}, got ${got}`);
  }
  assert.deepEqual(wrong, []);
});

test("a masked document code box is not the card code, and still never a slot for a stored password", () => {
  // content.ts keeps a stored password out of any masked box named like a code (isMaskedCode), as Android gives it no kind.
  for (const name of ["passport_cvc", "visa_security_code"]) {
    assert.equal(demoteCsc(null, "password", name, ""), null, name);
    assert.equal(isMaskedCode("password", name, ""), true, name);
  }
  assert.equal(isMaskedCode("password", "password", ""), false);
  assert.equal(isMaskedCode("text", "cvc", ""), false);
});
