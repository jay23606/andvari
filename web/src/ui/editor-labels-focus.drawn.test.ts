// The item editor's Password and Security code labels name their fields: each label points at its input (htmlFor), so
// a click on the label puts the focus in the field, as every other label of the editor does.
import { createElement } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import { closePage, draw, type Drawn, openPage } from "./dom.testkit";
import { Editor } from "./Vault";

const noop = (): void => {};
const login: ItemDoc = { type: "login", name: "", login: { username: "", password: "" } };
const card: ItemDoc = { type: "card", name: "", card: {} };

let screen: Drawn | null = null;
beforeEach(() => {
  openPage();
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  await closePage();
});

/** The label whose own words begin with [words]. */
function labelStarting(page: HTMLElement, words: string): HTMLLabelElement {
  const found = [...page.querySelectorAll("label")].filter((l) => (l.textContent ?? "").trim().startsWith(words));
  expect(found.length, `one label begins "${words}"`).toBe(1);
  return found[0] as HTMLLabelElement;
}

async function expectLabelFocuses(page: HTMLElement, words: string, field: string): Promise<void> {
  const label = labelStarting(page, words);
  const input = page.querySelector(`input[aria-label="${field}"]`) as HTMLInputElement;
  expect(input).not.toBeNull();
  expect(label.htmlFor, `the ${words} label points at its field`).toBe(input.id);
  expect(input.id.length).toBeGreaterThan(0);
  // The id is the field's alone, so the label names that one field.
  expect([...page.querySelectorAll(`[id]`)].filter((e) => e.id === input.id)).toEqual([input]);
}

describe("the editor's labels", () => {
  it("Password names the password field", async () => {
    screen = await draw(createElement(Editor, { initial: login, policy: null, ownsTarget: () => true, onSave: async () => {}, onCancel: noop }));
    await expectLabelFocuses(screen.page, "Password", "Password");
  });

  it("Security code names the security code field", async () => {
    screen = await draw(createElement(Editor, { initial: card, policy: null, ownsTarget: () => true, onSave: async () => {}, onCancel: noop }));
    await expectLabelFocuses(screen.page, "Security code", "Security code");
  });
});
