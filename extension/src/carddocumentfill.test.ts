// node --test. One checkout asks for the traveller's passport and for the card. A picked card writes into the card's
// own fields only: nothing into the passport number, the passport expiry lists or a field labelled "Passport expiry",
// and a save of the submitted page reads the card's expiry, never the passport's. Control: the same checkout without
// its passport fields fills and captures exactly the same card fields.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { capture, cardFormKinds, cardName, cardWrites, stubControl, type HtmlDecl } from "./testing/carddocumentseam.ts";

interface Field {
  key: string;
  html: HtmlDecl;
  value: string;
  card: string;
}
interface Case {
  case: string;
  fields: Field[];
}

const file = fileURLToPath(new URL("../../spec/test-vectors/next/card-document-fields.json", import.meta.url));
const v = JSON.parse(readFileSync(file, "utf-8")) as { card: { number: string; expMonth: string; expYear: string; csc: string; name: string }; cases: Case[] };
const caseNamed = (name: string): Case => {
  const c = v.cases.find((x) => x.case === name);
  assert.ok(c, `no case named '${name}' in the vectors`);
  return c;
};
const values = {
  number: v.card.number,
  name: v.card.name,
  cvv: v.card.csc,
  expMonth: v.card.expMonth,
  expYear2: v.card.expYear.slice(2),
  expYear4: v.card.expYear,
};
const realCard = { number: v.card.number, expMonth: v.card.expMonth, expYear: v.card.expYear };

function writtenKeys(fields: readonly Field[]): string[] {
  const form = fields.map((f) => stubControl(f.html, f.value));
  return cardWrites(form, values).map((i) => fields[i]!.key);
}

for (const name of ["airline checkout: passenger and passport, then the card", "airline checkout known by labels only"]) {
  test(`${name}: the card fills only the card's fields`, () => {
    const c = caseNamed(name);
    const documentKeys = c.fields.filter((f) => f.card === "none").map((f) => f.key);
    const cardKeys = c.fields.filter((f) => f.card !== "none").map((f) => f.key);
    assert.ok(documentKeys.length >= 2 && cardKeys.length >= 3, "the checkout has both halves");
    const written = writtenKeys(c.fields);
    assert.deepEqual(written.filter((k) => documentKeys.includes(k)), [], "nothing is written into a passport field");
    assert.deepEqual(written, cardKeys, "every card field is written");
    const kinds = cardFormKinds(c.fields.map((f) => stubControl(f.html, f.value))).map(cardName);
    assert.deepEqual(kinds, c.fields.map((f) => f.card), "each field has its own card kind");
  });

  test(`${name}: a save reads the card, not the passport`, () => {
    const c = caseNamed(name);
    assert.deepEqual(capture(c.fields.map((f) => stubControl(f.html, f.value))), realCard);
  });

  test(`control, ${name}: without the passport fields the same card fields fill`, () => {
    const c = caseNamed(name);
    const cardOnly = c.fields.filter((f) => f.card !== "none");
    assert.deepEqual(writtenKeys(cardOnly), cardOnly.map((f) => f.key));
    assert.deepEqual(capture(cardOnly.map((f) => stubControl(f.html, f.value))), realCard);
  });
}
