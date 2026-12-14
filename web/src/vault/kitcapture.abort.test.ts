import { afterEach, describe, expect, it, vi } from "vitest";
import type { Prover } from "../api/wireclient";
import { adUvk } from "../crypto/ad";
import { toB64 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { allZero } from "../crypto/keyfloor";
import { masterKey, wrapKey } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { endKitCaptures, KitCaptureHold } from "./kitcapture";
import { quietReKey } from "./rekey";
import { SessionWrap } from "./sessionwrap";
import type { CopyKeeper, SessionKeys, SettingsSession, SettingsWire } from "./settingsflow";

/**
 * Spec 01 §2, the kit capture hold: any end before the hand-over stops the entry in flight at its next safe point. The
 * hold hands its entry a signal; every end kind (a lock, a sign-out, the capture abandoned: Back or the screen going)
 * aborts it while the keys are not given yet, and none does after. The quiet re-key reads it only where stopping leaves
 * the account whole: before the policy is fetched and before anything is derived from the typed password. A re-key the
 * server is already taking runs to its end (the session and the copy take the new wrap), and the entry stops after it.
 */
const ORIGIN = "https://vault.example.org";

/**
 * Every change the quiet re-key starts is counted. While [real] is false it answers "done" without running anything (the
 * cases that prove nothing is sent); while [real] is true the REAL change runs, on the wire its session carries.
 */
const sent = vi.hoisted(() => ({ changes: 0, real: false }));
vi.mock("./settingsflow", async (real) => {
  const actual = await real<typeof import("./settingsflow")>();
  return {
    ...actual,
    changePassword: async (...a: Parameters<typeof actual.changePassword>) => {
      sent.changes += 1;
      if (sent.real) return actual.changePassword(...a);
      return { kind: "done", value: { keys: {}, copy: "none" } };
    },
  };
});
// The password rule is not what these cases look at: it says proceed (the pin store has its own tests).
vi.mock("./kitflow", async (real) => ({ ...(await real<typeof import("./kitflow")>()), reauthDecision: () => "proceed" }));

afterEach(() => {
  sent.changes = 0;
  sent.real = false;
});

describe("kit capture hold: the entry's signal", () => {
  for (const end of ["lock", "sign_out", "abandon"] as const) {
    it(`${end} while the entry runs aborts it; the keys are not given and the hold ends at ${end}`, async () => {
      const hold = new KitCaptureHold("pw-a1", new Uint8Array(64).fill(5), "u-1", ORIGIN);
      const seen: { before?: boolean; after?: boolean; handed?: boolean } = {};
      await hold.enter(async (_pw, handOver, signal) => {
        seen.before = signal.aborted;
        if (end === "abandon") hold.end("abandon");
        else endKitCaptures(end);
        seen.after = signal.aborted;
        seen.handed = handOver();
      });
      expect(seen).toEqual({ before: false, after: true, handed: false });
      expect({ ended: hold.ended, password: hold.password }).toEqual({ ended: end, password: null });
    });
  }

  it("after the hand-over no end aborts the entry: the keys are the session's", async () => {
    const hold = new KitCaptureHold("pw-a1", new Uint8Array(64).fill(5), "u-1", ORIGIN);
    let aborted: boolean | null = null;
    await hold.enter(async (_pw, handOver, signal) => {
      expect(handOver()).toBe(true);
      hold.end("abandon");
      endKitCaptures("lock");
      aborted = signal.aborted;
    });
    expect(aborted).toBe(false);
    expect(hold.ended).toBe("used");
  });
});

/** A session whose wrap is below the policy's cost: an upgrade is due. */
function due(): { settings: SettingsSession; policyCalls: () => number; policy: () => Promise<{ kdfParams: { v: number; alg: string; ops: number; memBytes: number } }>; holdPolicy: () => () => void } {
  let calls = 0;
  let wait: Promise<void> | null = null;
  const settings = { wrap: { current: { kdfSalt: "c2FsdA", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 }, wrappedUvk: "d3JhcA" } } } as unknown as SettingsSession;
  return {
    settings,
    policyCalls: () => calls,
    policy: async () => {
      calls += 1;
      if (wait !== null) await wait;
      return { kdfParams: { v: 1, alg: "argon2id13", ops: 4, memBytes: 67_108_864 } };
    },
    holdPolicy: () => {
      let release: () => void = () => {};
      wait = new Promise<void>((r) => (release = r));
      return release;
    },
  };
}

describe("quiet re-key: the entry's signal", () => {
  it("an end before the re-key: nothing is fetched, derived or sent", async () => {
    const w = due();
    const stop = new AbortController();
    stop.abort();
    const r = await quietReKey({ settings: w.settings, password: "pw-a1", unlock: "full_password_online", policy: w.policy, signal: stop.signal });
    expect({ r, policy: w.policyCalls(), changes: sent.changes }).toEqual({ r: "stopped", policy: 0, changes: 0 });
  });

  it("an end while the policy is fetched: nothing is derived from the password and nothing is sent", async () => {
    const w = due();
    const release = w.holdPolicy();
    const stop = new AbortController();
    const running = quietReKey({ settings: w.settings, password: "pw-a1", unlock: "full_password_online", policy: w.policy, signal: stop.signal });
    await Promise.resolve();
    stop.abort();
    release();
    expect({ r: await running, policy: w.policyCalls(), changes: sent.changes }).toEqual({ r: "stopped", policy: 1, changes: 0 });
  });

  // This one derives with Argon2id at 64 MiB for real: it took 33 s in a whole web run at a load of about 50 on a busy machine,
  // past the suite's 30 s, so it has a limit of its own.
  it("a lock after the server took the real change, its answer on the way: the change runs to its end (session wrap and copy take the new keys), nothing more is sent, then the keys are not given and the hold is wiped", async () => {
    await initSodium();
    sent.real = true;
    const w = due();
    // A real session: its wrap opens with the typed password at the present cost, below the policy's.
    const userId = crypto.randomUUID();
    const uvk = randomBytes(32);
    const salt = randomBytes(16);
    const present = w.settings.wrap.current!.kdfParams;
    const wrap = new SessionWrap({ kdfSalt: toB64(salt), kdfParams: present, wrappedUvk: toB64(seal(await wrapKey(masterKey("pw-a1", salt, present)), uvk, adUvk(userId))) });
    let entrySignal: AbortSignal | null = null;
    const calls: string[] = [];
    const took: { keys?: SessionKeys; proof?: Prover; stoppedAtAnswer?: boolean } = {};
    // The wire under the change: the server takes the request, then the lock lands while its answer is on the way back.
    const wire = new Proxy({} as SettingsWire, {
      get: (_t, name) => {
        if (typeof name !== "string" || name === "then") return undefined;
        return async (...a: unknown[]) => {
          calls.push(name);
          if (name !== "changePassword") throw new Error(`nothing else may be sent: ${name}`);
          const [body, proof] = a as Parameters<SettingsWire["changePassword"]>;
          took.keys = { kdfSalt: body.newKdfSalt, kdfParams: body.newKdfParams, wrappedUvk: body.newWrappedUvk };
          took.proof = proof;
          endKitCaptures("lock");
          took.stoppedAtAnswer = entrySignal?.aborted;
        };
      },
    });
    const settled: SessionKeys[] = [];
    const copy: CopyKeeper = {
      keepPending: async () => "written",
      settle: async (own) => {
        settled.push(own);
        return "written";
      },
    };
    const settings = { wire, pins: {} as never, origin: ORIGIN, account: "a@example.com", opened: { userId, uvk } as never, wrap, copy } as SettingsSession;
    const signCopy = new Uint8Array(64).fill(5);
    const hold = new KitCaptureHold("pw-a1", signCopy, userId, ORIGIN);
    const seen: { r?: string; handed?: boolean } = {};
    await hold.enter(async (pw, handOver, signal) => {
      entrySignal = signal;
      seen.r = await quietReKey({ settings, password: pw!, unlock: "full_password_online", policy: w.policy, signal });
      seen.handed = handOver();
    });
    expect(took.keys).toBeDefined();
    expect({
      stoppedAtAnswer: took.stoppedAtAnswer, r: seen.r, calls, policy: w.policyCalls(), changes: sent.changes,
      wrapNow: wrap.current, pending: wrap.pendingAll, settled, proofZeroed: allZero(took.proof!.signSecret),
      handed: seen.handed, ended: hold.ended, password: hold.password, signCopyZeroed: allZero(signCopy),
    }).toEqual({
      stoppedAtAnswer: true, r: "rekeyed", calls: ["changePassword"], policy: 1, changes: 1,
      wrapNow: took.keys, pending: [], settled: [took.keys], proofZeroed: true,
      handed: false, ended: "lock", password: null, signCopyZeroed: true,
    });
  }, 120_000);

  it("no signal, as every caller but a kit capture's entry: the re-key runs as before", async () => {
    const w = due();
    expect(await quietReKey({ settings: w.settings, password: "pw-a1", unlock: "full_password_online", policy: w.policy })).toBe("rekeyed");
  });
});
