import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { captureWhileMounted, endKitCaptures, KitCaptureHold } from "./kitcapture";

/**
 * A kit capture's hold ends at a sign-out and at a lock of this browser, wherever the capture's screen is, and a capture
 * whose screen went away while its first kit was still being made is ended at once instead of being left to the
 * garbage collector.
 */
const ORIGIN = "https://vault.example.org";
const PW = "pw-a1";
const secretOf = (b: number) => new Uint8Array(64).fill(b);
const zeroed = (a: Uint8Array) => a.length === 64 && a.every((x) => x === 0);
const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));

describe("kit capture hold: the browser's sign-out and lock", () => {
  for (const event of ["sign_out", "lock"] as const) {
    it(`${event} zeroes every standing hold and drops its password`, () => {
      const a = secretOf(3);
      const b = secretOf(4);
      const ha = new KitCaptureHold(PW, a, "u1", ORIGIN);
      const hb = new KitCaptureHold(PW, b, "u2", ORIGIN);
      endKitCaptures(event);
      expect(zeroed(a)).toBe(true);
      expect(zeroed(b)).toBe(true);
      expect([ha.ended, hb.ended]).toEqual([event, event]);
      expect([ha.password, hb.password]).toEqual([null, null]);
      expect(() => ha.proverFor(() => "proceed")).toThrow();
    });
  }

  it("a hold that already ended keeps its own event", () => {
    const used = new KitCaptureHold(PW, secretOf(5), "u1", ORIGIN);
    used.end("abandon");
    endKitCaptures("lock");
    expect(used.ended).toBe("abandon");
  });

  it("a hold made after a sign-out stands until its own event", () => {
    endKitCaptures("sign_out");
    const copy = secretOf(6);
    const hold = new KitCaptureHold(PW, copy, "u1", ORIGIN);
    expect(hold.ended).toBeNull();
    expect(zeroed(copy)).toBe(false);
    hold.end("abandon");
  });
});

describe("kit capture hold: the screen went away during the first kit", () => {
  it("the hold is ended (abandon, copy zeroed) and nothing is handed on", async () => {
    const copy = secretOf(7);
    const hold = new KitCaptureHold(PW, copy, "u1", ORIGIN);
    const r = await captureWhileMounted(Promise.resolve({ kit: "k", hold }), () => false);
    expect(r).toBeNull();
    expect(hold.ended).toBe("abandon");
    expect(zeroed(copy)).toBe(true);
    expect(hold.password).toBeNull();
  });

  it("a mounted screen gets the capture with its hold standing", async () => {
    const copy = secretOf(8);
    const hold = new KitCaptureHold(PW, copy, "u1", ORIGIN);
    const got = { kit: "k", hold };
    const r = await captureWhileMounted(Promise.resolve(got), () => true);
    expect(r).toBe(got);
    expect(hold.ended).toBeNull();
    expect(zeroed(copy)).toBe(false);
    hold.end("abandon");
  });

  it("a first kit that fails hands its error on", async () => {
    await expect(captureWhileMounted(Promise.reject(new Error("kit failed")), () => true)).rejects.toThrow("kit failed");
  });
});

describe("kit capture hold: where the app ends it", () => {
  const app = readFileSync(here("../ui/App.tsx"), "utf8");
  const welcome = readFileSync(here("../ui/Welcome.tsx"), "utf8");
  const slice = (src: string, from: string, to: string) => {
    const at = src.indexOf(from);
    expect(at, from).toBeGreaterThan(-1);
    const end = src.indexOf(to, at);
    expect(end, to).toBeGreaterThan(at);
    return src.slice(at, end);
  };

  it("the sign-out ends every capture before anything is awaited", () => {
    const signOut = slice(app, "const signOut = useCallback", "await ");
    expect(signOut).toContain('endKitCaptures("sign_out");');
  });

  it("the lock ends every capture, also on the road that ends the session", () => {
    const lockLocal = slice(app, "const lockLocal = useCallback", "lockPerTab(notice, meta, true)");
    expect(lockLocal).toContain('endKitCaptures("lock");');
  });

  // Every lock road of a browser without the offline copy runs through lockPerTab; its first statement ends the captures,
  // so a hold whose gate stays mounted on the unlock card keeps neither its sign copy nor its password past the lock.
  const perTabHead = "const lockPerTab = useCallback(async (notice: string, meta: Session, revoke: boolean) => {";
  const firstStatementOfLockPerTab = () => {
    const at = app.indexOf(perTabHead);
    expect(at, perTabHead).toBeGreaterThan(-1);
    const body = app.slice(at + perTabHead.length).trimStart();
    return body.slice(0, body.indexOf(";") + 1);
  };

  it("lockPerTab ends every capture before anything else", () => {
    expect(firstStatementOfLockPerTab()).toBe('endKitCaptures("lock");');
  });

  it("the idle lock on an unlock card holding a pair ends the captures (through lockPerTab)", () => {
    const onIdle = slice(app, "const onIdle = useCallback", "}, [");
    expect(onIdle).toMatch(/else if \(p\.kind === "unlock" && p\.session\.tokens\) void lockPerTab\(notice, p\.session, true\);/);
    expect(firstStatementOfLockPerTab()).toBe('endKitCaptures("lock");');
  });

  it("the lock without a revoke (offline copy turned off in another tab) ends the captures (through lockPerTab)", () => {
    const road = slice(app, 'case "lockWithoutRevoke":', "return;");
    expect(road).toMatch(/void lockPerTab\("[^"]*", v\.meta, false\);/);
    expect(firstStatementOfLockPerTab()).toBe('endKitCaptures("lock");');
  });

  it("the sign-in and the unlock take their first kit through the mounted check", () => {
    expect(welcome.split("await captureWhileMounted(captureFor(").length - 1).toBe(2);
    expect(welcome).not.toMatch(/=\s*await captureFor\(/);
  });
});
