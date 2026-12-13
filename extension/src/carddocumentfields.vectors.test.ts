// node --test. Grades spec/test-vectors/next/card-document-fields.json in the extension: card fill never writes the
// card's number, expiry or card code into a field whose name, id, label, placeholder or autocomplete says
// passport, travel document, ID card, visa, driving licence or national id, in any input type, and a save from such
// a field never changes the stored card. A real card form still fills, also beside passport fields on one checkout.
// Android (app) cases are not the extension's and are skipped. Every mismatch is listed, not only the first.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { capture, cardFormKinds, cardName, cardWrites, stubControl, type HtmlDecl } from "./testing/carddocumentseam.ts";

interface Field {
  key: string;
  html?: HtmlDecl;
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
interface Card {
  number: string;
  expMonth: string;
  expYear: string;
  csc: string;
  name: string;
}

const file = fileURLToPath(new URL("../../spec/test-vectors/next/card-document-fields.json", import.meta.url));
const v = JSON.parse(readFileSync(file, "utf-8")) as { card: Card; cases: Case[] };
const htmlCases = v.cases.filter((c) => c.platform === "html");
// The parts a save reads from a field: number and expiry (the extension never reads a card code).
const SAVED = new Set(["cc-number", "cc-exp", "cc-exp-month", "cc-exp-year"]);

const controlsOf = (c: Case) => c.fields.map((f) => stubControl(f.html!, f.value));
const values = {
  number: v.card.number,
  name: v.card.name,
  cvv: v.card.csc,
  expMonth: v.card.expMonth,
  expYear2: v.card.expYear.slice(2),
  expYear4: v.card.expYear,
  brand: "visa", // what the service worker composes for this number when the form declares a card type
};

test("the vector file has what it promises for the extension", () => {
  assert.ok(htmlCases.length >= 30, `html cases: ${htmlCases.length}`);
  for (const c of htmlCases) {
    assert.ok(c.fields.every((f) => f.html !== undefined), c.case);
    assert.ok(c.fields.some((f) => f.card === "cc-number" && f.value === v.card.number), `${c.case}: a real card number`);
  }
  assert.ok(htmlCases.some((c) => c.case.startsWith("control:")));
  assert.ok(htmlCases.some((c) => c.fields.some((f) => f.html!.tag === "select" && f.card === "none")), "a document list");
});

test("fill: each field gets its card kind, and none for a document field", () => {
  const wrong: string[] = [];
  for (const c of htmlCases) {
    const kinds = cardFormKinds(controlsOf(c)).map(cardName);
    c.fields.forEach((f, i) => {
      if (kinds[i] !== f.card) wrong.push(`${c.case}/${f.key}: card kind wanted ${f.card}, got ${kinds[i]}`);
    });
  }
  assert.deepEqual(wrong, []);
});

test("fill: a picked card writes only the card's own fields", () => {
  const wrong: string[] = [];
  for (const c of htmlCases) {
    const written = new Set(cardWrites(controlsOf(c), values));
    c.fields.forEach((f, i) => {
      const wanted = f.card !== "none";
      if (written.has(i) !== wanted) wrong.push(`${c.case}/${f.key}: written wanted ${wanted}, got ${written.has(i)}`);
    });
  }
  assert.deepEqual(wrong, []);
});

test("save: no document field is read as the card", () => {
  const wrong: string[] = [];
  for (const c of htmlCases) {
    const kinds = cardFormKinds(controlsOf(c)).map(cardName);
    c.fields.forEach((f, i) => {
      const read = SAVED.has(kinds[i]!);
      if (!f.save && read) wrong.push(`${c.case}/${f.key}: a save reads it as ${kinds[i]}`);
    });
  }
  assert.deepEqual(wrong, []);
});

test("save: the capture is the real card, never a document's value", () => {
  const wrong: string[] = [];
  for (const c of htmlCases) {
    const got = capture(controlsOf(c));
    const parts = { number: got?.number || null, expMonth: got?.expMonth || null, expYear: got?.expYear || null };
    const want = { number: c.capture.number, expMonth: c.capture.expMonth, expYear: c.capture.expYear };
    if (JSON.stringify(parts) !== JSON.stringify(want)) wrong.push(`${c.case}: capture wanted ${JSON.stringify(want)}, got ${JSON.stringify(parts)}`);
  }
  assert.deepEqual(wrong, []);
});

test("control: a real card form still fills every field and is captured whole", () => {
  const controls = htmlCases.filter((c) => c.case.startsWith("control:"));
  assert.ok(controls.length >= 7, `controls: ${controls.length}`);
  for (const c of controls) {
    const form = controlsOf(c);
    assert.deepEqual(cardWrites(form, values), c.fields.map((_, i) => i), `${c.case}: every field fills`);
    assert.deepEqual(capture(form), { number: v.card.number, expMonth: v.card.expMonth, expYear: v.card.expYear }, c.case);
  }
});
