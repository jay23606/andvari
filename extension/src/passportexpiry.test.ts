// A plain text field named passport_expiry on a checkout that also asks for a card: neither card fill nor login fill
// writes into it. Its name is not a password signal, and its expiry token does not make it the card's expiry box.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { classifyCardField, fieldSignalOf } from "./detect.ts";
import { captureField, fillTarget, isPasswordField, stubInput, type HtmlRow } from "./testing/passwordsseam.ts";

const row = (name: string, autocomplete: string | null = null): HtmlRow => ({
  type: "text",
  name,
  id: null,
  autocomplete,
  ariaLabel: null,
  placeholder: null,
});

test("a passport expiry beside a card is neither a card field nor a password field", () => {
  const card = stubInput(row("cardnumber", "cc-number"), "4111111111111111");
  const exp = stubInput(row("cc_exp", "cc-exp"), "12/30");
  const passport = stubInput(row("passport_expiry"), "2031-05-01");
  const form = [card, exp, passport];

  assert.equal(classifyCardField(fieldSignalOf(card as never), card.id), "cardnumber", "the card number stays a card field");
  assert.equal(classifyCardField(fieldSignalOf(passport as never), passport.id), null, "card fill must not write into the passport expiry");
  assert.equal(isPasswordField(passport), false, "the passport expiry is not a password field");
  assert.equal(fillTarget(form), null, "login fill must not write the password into it");
  assert.equal(captureField(form), null, "its value is never captured as a password");
});
