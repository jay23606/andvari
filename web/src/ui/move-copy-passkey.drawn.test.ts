// The item's move-or-copy control, for a login of the personal vault that holds a passkey: the press is refused with a
// line that stays, nothing is sent, and the button keeps its own name (a refusal that pressing again cannot change is no
// "Retry").
import { afterAll, afterEach, beforeAll, describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { BOB, family, freshDb } from "../vault/fakesyncserver.testkit";
import * as copy from "./copy";
import { buttonNamed, buttonsNamed, click, closePage } from "./dom.testkit";
import { byText, drawVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

// A test cut off by its limit keeps running: its body is awaited after it, before the next one resets the storage or
// draws on the same page. It may take as long again as the suite's limit of 30 s.
const SETTLE_LIMIT_MS = 60_000;

/** The body of the test now running, until it settles: a late body acts on whatever storage and page are current. */
let inFlight: Promise<unknown> | null = null;

/** [body], recorded as the test in flight, so that nothing of the next test starts before it has settled. */
const owned =
  (body: () => Promise<void>): (() => Promise<void>) =>
  () => {
    const p = body();
    inFlight = p;
    return p;
  };

afterEach(async () => {
  const late = inFlight;
  inFlight = null;
  if (late !== null) await late.catch(() => undefined);
}, SETTLE_LIMIT_MS);

const PASSKEY = {
  credentialId: "X1yz3kOC7zdKePj0iIWgVA",
  rpId: "example.com",
  userHandle: "UsDL98hOkjE",
  userName: "sam",
  alg: -7,
  privateKey: "AA",
  createdAt: 1764979200000,
};
const MINE = { type: "login", name: "Garden shed", login: { username: "sam", passkey: PASSKEY } } as unknown as ItemDoc;
const line = (k: string): string => {
  const v = (copy as Record<string, unknown>)[k];
  expect(v, k).toEqual(expect.any(String));
  return v as string;
};

describe("move or copy of a personal login that holds a passkey", () => {
  for (const [press, title, key] of [
    ["Move", "Move to vault…", "PASSKEY_STAYS_MOVE"],
    ["Copy", "Copy to vault…", "PASSKEY_STAYS_COPY"],
  ] as const) {
    it(`${press}: the refusal line stays, nothing is sent, and the button is not Retry`, owned(async () => {
      freshDb();
      const { server, bob, old } = await family();
      const pv = bob.account.personalVaultId!;
      await bob.store.save(null, MINE, [], undefined, pv);
      server.tamper = (r, _since, userId) =>
        userId === BOB ? { ...r, vaults: [...r.vaults, { vaultId: pv, type: "personal", rev: r.rev, metaBlob: "", createdAt: 0 } as (typeof r.vaults)[number]] } : r;
      const screen = await drawVault(bob);
      await screen.bell();
      const row = [...screen.page.querySelectorAll("button.item")].find((b) => b.querySelector(".name")?.textContent === "Garden shed");
      expect(row, screen.text()).toBeDefined();
      await click(row!);
      await click(buttonNamed(screen.page, title));
      // The control's own press (an item's field may have a Copy button of its own).
      const controlPress = (): HTMLButtonElement[] => [...screen.page.querySelectorAll<HTMLButtonElement>("button.primary")].filter((b) => b.textContent === press);
      expect(controlPress()).toHaveLength(1);
      const before = server.writes.length;
      await click(controlPress()[0]!);
      await screen.bell();
      expect({
        shown: screen.text().includes(line(key)),
        retry: buttonsNamed(screen.page, "Retry").length,
        button: controlPress().length,
        sent: server.writes.slice(before).filter((w) => w.includes(old)),
        inOld: bob.store.list().filter((i) => i.vaultId === old).map((i) => i.doc.name),
      }).toEqual({ shown: true, retry: 0, button: 1, sent: [], inOld: ["bank"] });
      expect(byText(screen.page, line(key))).toBeDefined();
      await screen.unmount();
    }));
  }
});
