import { createElement } from "react";
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { buttonNamed, click, closePage, draw, type Drawn, openPage } from "./dom.testkit";
import { SIGN_OUT_ARMED_LABEL, SIGN_OUT_LABEL, SignOutLink } from "./SignOutLink";

/**
 * Signing out removes this browser's copy of the vault, so the armed "Sign out? Click again to confirm" press is drawn in
 * red words, as every press that gives something up is; the unarmed press keeps the link's own colour.
 */
// One change made here and not sent, read at the click: the sign-out asks first. Nothing else of the copy is there.
vi.mock("./session", async (real) => ({
  ...(await real<typeof import("./session")>()),
  unsentChangeCount: async () => 1,
  offlineCopyStamp: async () => null,
  heldCopiesKeptApart: async () => false,
  offlineCopyStopped: async () => false,
}));

let drawn: Drawn | null = null;

beforeAll(async () => {
  openPage();
  await import("react-dom/client");
});
afterEach(async () => {
  if (drawn) await drawn.unmount();
  drawn = null;
});
afterAll(async () => {
  await closePage();
});

describe("the sign-out press", () => {
  it("armed, it is in red words; before that, in the link's colour", async () => {
    let signedOut = false;
    drawn = await draw(createElement(SignOutLink, { userId: "u-red", onSignOut: () => (signedOut = true) }));
    const first = buttonNamed(drawn.page, SIGN_OUT_LABEL);
    expect(first.style.color).toBe("");
    await click(first);
    await vi.waitFor(() => buttonNamed(drawn!.page, SIGN_OUT_ARMED_LABEL), { timeout: 10_000, interval: 10 });
    expect(buttonNamed(drawn.page, SIGN_OUT_ARMED_LABEL).style.color).toBe("var(--danger)");
    expect(signedOut, "the first click only asks").toBe(false);
  });
});
