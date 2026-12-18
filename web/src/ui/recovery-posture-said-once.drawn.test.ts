// The recovery card (Settings, and at unlock) says a failed save once: its error strip is an alert, which a screen
// reader says when it appears, so the card's polite status region does not say the same line a second time. One speaker
// per line. A saved answer, which has no alert, is still said by the status region.
import { createElement } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import type { SettingsSession } from "../vault/settingsflow";
import type { SharedLogSession } from "../vault/sharedlogs";
import { POSTURE_SAVED } from "./copy";
import { click, closePage, draw, type Drawn, openPage, settle, type } from "./dom.testkit";
import { passwordChangeText } from "./reauthtext";
import { RecoveryPostureCard } from "./RecoveryPostureCard";

let answer: { kind: string } = { kind: "wrong_password" };
vi.mock("../vault/settingsflow", async (orig) => ({
  ...(await orig<typeof import("../vault/settingsflow")>()),
  operatorOffer: async () => ({ kind: "unavailable", reason: "not_offered" }),
  setRecoveryPosture: async () => answer,
}));

const shared = { accountState: { read: async () => ({ kind: "ok", document: {} }) } } as unknown as SharedLogSession;

let screen: Drawn | null = null;
beforeEach(() => {
  openPage();
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  await closePage();
});

async function saveOnlyMe(page: HTMLElement): Promise<void> {
  const onlyMe = page.querySelector('input[type="radio"][name="recovery"]') as HTMLInputElement;
  expect(onlyMe).not.toBeNull();
  await click(onlyMe);
  await type(page.querySelector('input[type="password"]') as HTMLInputElement, "pw-1");
  const form = page.querySelector("form")!;
  await click(form.querySelector("button.primary")!);
  await settle();
}

const statusText = (page: HTMLElement): string => [...page.querySelectorAll('[role="status"]')].map((e) => e.textContent ?? "").join("|");
const alertText = (page: HTMLElement): string => [...page.querySelectorAll('[role="alert"]')].map((e) => e.textContent ?? "").join("|");

describe("the recovery card's failed save", () => {
  it("is said by its alert only, never also by the status region", async () => {
    answer = { kind: "wrong_password" };
    screen = await draw(createElement(RecoveryPostureCard, { settings: {} as SettingsSession, shared, storage: memoryStorage() }));
    await settle();
    await saveOnlyMe(screen.page);
    const line = passwordChangeText({ kind: "wrong_password" } as Parameters<typeof passwordChangeText>[0]);
    expect(line.length).toBeGreaterThan(0);
    expect(alertText(screen.page)).toContain(line);
    expect(statusText(screen.page)).not.toContain(line);
  });

  it("a saved answer is still said by the status region", async () => {
    answer = { kind: "done", value: { posture: "private", fp: "", at: 1 } } as unknown as { kind: string };
    screen = await draw(createElement(RecoveryPostureCard, { settings: {} as SettingsSession, shared, storage: memoryStorage() }));
    await settle();
    await saveOnlyMe(screen.page);
    expect(statusText(screen.page)).toContain(POSTURE_SAVED);
  });
});
