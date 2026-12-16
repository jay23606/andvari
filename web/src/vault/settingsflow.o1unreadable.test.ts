import { createElement } from "react";
import { beforeAll, describe, expect, it } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { NONE } from "../crypto/trust/grammar";
import { POSTURE_SAVED, RECOVERY_ONLY_ME, RECOVERY_QUESTION } from "../ui/copy";
import { closePage, draw, type Drawn, openPage, settle } from "../ui/dom.testkit";
import { RecoveryPostureCard } from "../ui/RecoveryPostureCard";
import { AccountStateStore } from "./accountdocstore";
import { docText, openText, pinnedSession, recoveryKeys, SessionWire, SHAPES, sealText, U } from "./o1unreadable.testkit";
import { readMirror, writeMirror } from "./recoverymirror";
import { escrowAtUnlock, readEscrowSeen, readOwedRecord, writeOwedRecord } from "./settingsflow";
import type { SharedLogSession } from "./sharedlogs";

/**
 * A recovery record this browser cannot read, at the unlock and in Settings (design §4.5, §7.7): it is present, not
 * missing, so the unlock never asks the recovery question for it, never seals or decides an escrow from it, and the
 * sign-up's stash never writes over it. The Settings posture card shows no answer chosen for it, and says nothing
 * new: the same card a missing record draws.
 */
const NOW = 1_763_164_800_000;

async function rig(raw: string | null) {
  const wire = new SessionWire();
  const uvk = randomBytes(32);
  if (raw !== null) {
    wire.sealedState = sealText(uvk, docText(raw, 1));
    wire.seq = 1;
  }
  const storage = memoryStorage();
  const { s } = await pinnedSession(wire, storage);
  const state = new AccountStateStore(U, uvk, wire, storage);
  wire.calls = [];
  return { wire, uvk, storage, s, state };
}
const writes = (calls: readonly string[]) => calls.filter((c) => c.startsWith("put"));

describe("an unreadable recovery record at the unlock (rules 2 and 3)", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it.each(SHAPES)("%s: the unlock does not ask the recovery question, and seals and writes nothing", async (_name, raw) => {
    const t = await rig(raw);
    const r = await escrowAtUnlock(t.s, t.state, t.storage, NOW + 10);
    expect({ r, writes: writes(t.wire.calls), seen: readEscrowSeen(t.storage, U), mirror: readMirror(t.storage, U) }).toEqual({
      r: { kind: "settled", resealed: false }, writes: [], seen: null, mirror: null,
    });
  });

  it.each(SHAPES)("%s: with this browser's own mirror saying operator, still nothing is sealed or asked", async (_name, raw) => {
    const t = await rig(raw);
    writeMirror(t.storage, U, { posture: "operator", fp: "ab".repeat(32), at: 5 });
    const r = await escrowAtUnlock(t.s, t.state, t.storage, NOW + 10);
    expect({ kind: r.kind, writes: writes(t.wire.calls) }).toEqual({ kind: "settled", writes: [] });
  });

  it.each(SHAPES)("%s: the sign-up's stash finds the record there: nothing written, the stash dropped, the record kept", async (_name, raw) => {
    for (const owed of [{ posture: "private", fp: NONE }, { posture: "operator", fp: "ab".repeat(32) }] as const) {
      const t = await rig(raw);
      writeOwedRecord(t.storage, U, owed);
      await escrowAtUnlock(t.s, t.state, t.storage, NOW + 10);
      const text = openText(t.uvk, t.wire.sealedState);
      expect({ writes: writes(t.wire.calls), owed: readOwedRecord(t.storage, U), kept: text.includes(`"recovery":${raw}`), keys: recoveryKeys(text), mirror: readMirror(t.storage, U), seen: readEscrowSeen(t.storage, U) }).toEqual({
        writes: [], owed: null, kept: true, keys: 1, mirror: null, seen: null,
      });
    }
  });

  it("control: a document with no recovery record still asks", async () => {
    const t = await rig(null);
    t.wire.sealedState = sealText(t.uvk, docText(null, 1));
    t.wire.seq = 1;
    expect(await escrowAtUnlock(t.s, t.state, t.storage, NOW + 10)).toEqual({ kind: "choose" });
  });
});

describe("an unreadable recovery record on the Settings posture card (rule 5)", () => {
  beforeAll(async () => {
    await initSodium();
  });

  const radios = (page: HTMLElement) => [...page.querySelectorAll("input[type=radio]")] as HTMLInputElement[];
  /** What the card says: the question, which answer is chosen (none, Only me, the operator), and the saved line. */
  const card = (page: HTMLElement) => ({
    question: (page.textContent ?? "").includes(RECOVERY_QUESTION),
    chosen: radios(page).filter((r) => r.checked).map((r) => ((r.closest("label")?.textContent ?? "").includes(RECOVERY_ONLY_ME) ? "only me" : "operator")),
    saved: (page.textContent ?? "").includes(POSTURE_SAVED),
  });
  async function until(holds: () => boolean, tries = 3000): Promise<void> {
    for (let i = 0; i < tries && !holds(); i++) {
      await settle(1);
      await new Promise((r) => setTimeout(r, 10));
    }
  }
  /** The card drawn over [raw] (null: a document with no recovery record), its state and its whole text once it is ready. */
  async function drawn(raw: string | null): Promise<{ said: ReturnType<typeof card>; text: string }> {
    const t = await rig(raw);
    if (raw === null) {
      t.wire.sealedState = sealText(t.uvk, docText(null, 1));
      t.wire.seq = 1;
    }
    let d: Drawn | null = null;
    try {
      d = await draw(createElement(RecoveryPostureCard, { settings: t.s, shared: { accountState: t.state } as unknown as SharedLogSession, storage: t.storage }));
      await until(() => d!.page.querySelector("input[type=password]") !== null);
      return { said: card(d.page), text: d.page.textContent ?? "" };
    } finally {
      await d?.unmount();
    }
  }

  it.each(SHAPES)("%s: the question with no answer chosen, and the very text a missing record draws", async (_name, raw) => {
    openPage();
    try {
      const missing = await drawn(null);
      const unreadable = await drawn(raw);
      expect({ said: unreadable.said, sameText: unreadable.text === missing.text }).toEqual({
        said: { question: true, chosen: [], saved: false }, sameText: true,
      });
    } finally {
      await closePage();
    }
  }, 120_000);
});
