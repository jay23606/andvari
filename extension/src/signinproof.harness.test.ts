// node --test. The extension signs in with a proof (spec 03 §2.1): every login carries `X-Andvari-Proof` over the exact
// bytes it sends and no old sign-in key, a two-step code's login is a fresh prelogin and a fresh proof with no second
// derivation, and the held sign-in seed is filled with zeros at every way the two-step wait ends.
// The real background.ts, driven through testing/bgharness.ts, whose server verifies each proof.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import nacl from "tweetnacl";
import { hkdf } from "@noble/hashes/hkdf.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { Chain, connect, signedInWorld } from "./testing/bgharness.ts";

type Logged = { origin: string; method: string; path: string; body?: unknown; headers: Record<string, string>; raw?: string };
const OLD = new Set(["authKey", "newAuthKey", "recoveryAuthKey", "currentAuthKey"]);
const utf8 = (s: string) => new TextEncoder().encode(s);
const b64 = (s: string) => Uint8Array.from(atob(s.replace(/-/g, "+").replace(/_/g, "/")), (c) => c.charCodeAt(0));
const CODE = "246810";

/** Whether [v] names an old sign-in key at any depth. */
const namesOldKey = (v: unknown): boolean => v !== null && typeof v === "object" && Object.entries(v as object).some(([k, x]) => OLD.has(k) || namesOldKey(x));

const sent = (log: Logged[], path: string) => log.filter((l) => l.method === "POST" && l.path === path);

/** Verifies a login's proof here, on its own: M over the logged bytes, the account's sign-in key. */
function verifies(l: Logged, origin: string, email: string, pub: Uint8Array): boolean {
  const m = /^([A-Za-z0-9_-]{43})\.([A-Za-z0-9_-]{86})$/.exec(l.headers["X-Andvari-Proof"] ?? "");
  if (!m || typeof l.raw !== "string") return false;
  const msg = new Uint8Array([...utf8(`andvari/v2|auth-proof\u0000login\u0000${origin}\u0000${email}\u0000`), ...b64(m[1]!), ...sha256(utf8(l.raw))]);
  return nacl.sign.detached.verify(msg, b64(m[2]!), pub);
}

test("login carries a proof over the bytes it sends, and no old sign-in key", async () => {
  const { world, server, acct } = await signedInWorld();
  const logins = sent(world.log, "/api/v1/auth/login");
  assert.equal(logins.length, 1);
  const l = logins[0]!;
  assert.equal(typeof l.headers["X-Andvari-Proof"], "string", "the login carries the proof header");
  assert.ok(verifies(l, server.origin, acct.email, acct.authSignPub), "the proof verifies over the exact bytes sent");
  assert.equal(l.headers["X-Andvari-Proof"]!.split(".")[0], server.issued.at(-1), "signed over the prelogin's nonce");
  assert.deepEqual(server.proofs.map((p: { ok: boolean }) => p.ok), [true], "the stand-in server verified it");
  assert.ok(world.log.every((x: Logged) => !namesOldKey(x.body)), "no request names an old sign-in key at any depth");
});

test("a login without a live nonce of its own is refused, and the sign-in says so", async () => {
  const { world, server, acct, w } = await signedInWorld({ signIn: false });
  // The prelogin's nonce is spent before the login comes: the proof then names a nonce the server no longer holds.
  server.override = (method: string, path: string) => {
    if (method === "POST" && path === "/api/v1/auth/login") server.nonces.clear();
    return undefined;
  };
  const r = await w.popup({ type: "unlock", email: acct.email, password: acct.password });
  assert.equal(r.ok, false);
  assert.equal(r.code, "bad_credentials");
  assert.equal(sent(world.log, "/api/v1/auth/login").length, 1, "one login, not re-sent");
});

/** A world whose account asks for a two-step code, with every seed the worker passes to the key maker recorded. */
async function twoStepWorld(account: { operator?: boolean } = {}) {
  const made: Uint8Array[] = [];
  const keyPair = nacl.sign.keyPair as { fromSeed: (s: Uint8Array) => nacl.SignKeyPair };
  const real = keyPair.fromSeed;
  const ctx = await signedInWorld({ signIn: false, account: { totp: CODE, ...account } });
  const seed = hkdf(sha256, ctx.acct.mk, new Uint8Array(0), utf8("andvari/v2|auth-sign"), 32);
  // The wrap key the wait holds beside the seed, derived here on its own (spec 01 §2).
  const wrap = hkdf(sha256, ctx.acct.mk, new Uint8Array(0), utf8("andvari/v1/wrap"), 32);
  keyPair.fromSeed = (s: Uint8Array) => {
    // Each seed array once: the code's login signs with the same held array the first login made.
    if (s !== ctx.acct.authSignSeed && !made.includes(s) && s.length === 32 && s.every((b, i) => b === seed[i])) made.push(s);
    return real(s);
  };
  let derivations = 0;
  ctx.world.kdfHook = async () => {
    derivations++;
  };
  const first = await ctx.w.popup({ type: "unlock", email: ctx.acct.email, password: ctx.acct.password });
  assert.equal(first.code, "totp_required");
  const held = () => made.filter((s) => s.some((b) => b !== 0));
  return { ...ctx, made, held, wrap, derivations: () => derivations, restore: () => (keyPair.fromSeed = real) };
}

test("two-step: the code's login is a fresh prelogin and a fresh proof, with no second derivation", async () => {
  const t = await twoStepWorld();
  try {
    assert.equal(t.held().length, 1, "the seed is held while the code is asked for");
    const wrong = await t.w.popup({ type: "unlockTotp", code: "000000" });
    assert.equal(wrong.code, "totp_bad_code");
    assert.equal(t.held().length, 1, "a wrong code leaves the held seed for the next try");
    const r = await t.w.popup({ type: "unlockTotp", code: CODE });
    assert.equal(r.ok, true);
    const prelogins = sent(t.world.log, "/api/v1/auth/prelogin");
    const logins = sent(t.world.log, "/api/v1/auth/login");
    assert.equal(prelogins.length, 3, "each login has a prelogin of its own");
    assert.equal(logins.length, 3);
    const nonces = logins.map((l: Logged) => l.headers["X-Andvari-Proof"]!.split(".")[0]);
    assert.deepEqual(nonces, t.server.issued, "each login is signed over the nonce issued just before it");
    assert.equal(new Set(nonces).size, 3, "no nonce is used twice");
    for (const l of logins) assert.ok(verifies(l, t.server.origin, t.acct.email, t.acct.authSignPub), "every login's proof verifies");
    assert.equal((logins[2]!.body as { totp?: string }).totp, CODE);
    assert.equal(t.derivations(), 1, "the password is derived once");
    assert.ok(t.world.log.every((x: Logged) => !namesOldKey(x.body)), "no request names an old sign-in key at any depth");
    assert.equal(t.made.length, 1, "one seed array served every login of the sign-in");
    assert.equal(t.held().length, 0, "the seed is zeros once the vault is open");
  } finally {
    t.restore();
  }
});

test("the held seed is filled with zeros when the person starts over", async () => {
  const t = await twoStepWorld();
  try {
    assert.equal(t.held().length, 1);
    await t.w.popup({ type: "cancelTotp" });
    assert.equal(t.held().length, 0);
    assert.ok(t.made.length >= 1);
  } finally {
    t.restore();
  }
});

test("the held seed is filled with zeros when the wait runs out", async () => {
  const t = await twoStepWorld();
  const realNow = Date.now;
  try {
    assert.equal(t.held().length, 1);
    Date.now = () => realNow() + 6 * 60 * 1000;
    const st = await t.w.popup({ type: "status" });
    Date.now = realNow;
    assert.equal(st.totpPending, null, "the wait is over");
    assert.equal(t.held().length, 0);
  } finally {
    Date.now = realNow;
    t.restore();
  }
});

/**
 * Fake timers for the worker's 5-minute timer only: a timer of [ms] is kept here, never run by the clock, and fired by
 * the test; every other timer (the harness's own waits) runs as before.
 */
function fakeTimersOf(ms: number) {
  const realSet = globalThis.setTimeout;
  const realClear = globalThis.clearTimeout;
  const armed: { fn: () => void; cleared: boolean }[] = [];
  globalThis.setTimeout = ((fn: () => void, d?: number, ...rest: unknown[]) => {
    if (d !== ms) return realSet(fn, d, ...rest);
    const t = { fn, cleared: false };
    armed.push(t);
    return t;
  }) as unknown as typeof setTimeout;
  globalThis.clearTimeout = ((h: unknown) => {
    const t = armed.find((x) => x === h);
    if (t !== undefined) t.cleared = true;
    else realClear(h as Parameters<typeof clearTimeout>[0]);
  }) as typeof clearTimeout;
  const live = () => armed.filter((t) => !t.cleared);
  return {
    live,
    fire: () => {
      for (const t of live()) {
        t.cleared = true;
        t.fn();
      }
    },
    restore: () => {
      globalThis.setTimeout = realSet;
      globalThis.clearTimeout = realClear;
    },
  };
}
const LIMIT_MS = 5 * 60 * 1000;

test("a timer fills the held seed with zeros at the limit, with nothing read", async () => {
  const timers = fakeTimersOf(LIMIT_MS);
  try {
    const t = await twoStepWorld();
    try {
      assert.equal(t.held().length, 1);
      assert.equal(timers.live().length, 1, "the wait has one 5-minute timer");
      timers.fire();
      assert.equal(t.held().length, 0, "zeros at the limit, before anything reads the wait");
      const st = await t.w.popup({ type: "status" });
      assert.equal(st.totpPending, null, "the wait is over");
      const r = await t.w.popup({ type: "unlockTotp", code: CODE });
      assert.equal(r.code, "totp_expired");
      assert.equal(sent(t.world.log, "/api/v1/auth/login").length, 1, "no login after the limit");
    } finally {
      t.restore();
    }
  } finally {
    timers.restore();
  }
});

test("the wait's timer ends with the wait: a cancel, and the code's sign-in", async () => {
  const timers = fakeTimersOf(LIMIT_MS);
  try {
    const a = await twoStepWorld();
    try {
      assert.equal(timers.live().length, 1);
      await a.w.popup({ type: "cancelTotp" });
      assert.equal(timers.live().length, 0, "a cancel stops the timer");
    } finally {
      a.restore();
    }
    const b = await twoStepWorld();
    try {
      assert.equal(timers.live().length, 1);
      assert.equal((await b.w.popup({ type: "unlockTotp", code: CODE })).ok, true);
      assert.equal(timers.live().length, 0, "the open vault stops the timer");
    } finally {
      b.restore();
    }
  } finally {
    timers.restore();
  }
});

test("the held seed is filled with zeros when the server is switched", async () => {
  const t = await twoStepWorld();
  try {
    assert.equal(t.held().length, 1);
    const B = "https://other.example";
    t.world.serve(B, new Chain({ origin: B }));
    await connect(t.w, B);
    assert.equal(t.held().length, 0);
  } finally {
    t.restore();
  }
});

test("the held seed is filled with zeros at sign-out", async () => {
  const t = await twoStepWorld();
  try {
    assert.equal(t.held().length, 1);
    await t.w.popup({ type: "signOut" });
    assert.equal(t.held().length, 0);
  } finally {
    t.restore();
  }
});

test("without a second step the seed is zeros as soon as the login is answered", async () => {
  const made: Uint8Array[] = [];
  const keyPair = nacl.sign.keyPair as { fromSeed: (s: Uint8Array) => nacl.SignKeyPair };
  const real = keyPair.fromSeed;
  try {
    const { acct, w } = await signedInWorld({ signIn: false });
    const seed = hkdf(sha256, acct.mk, new Uint8Array(0), utf8("andvari/v2|auth-sign"), 32);
    keyPair.fromSeed = (s: Uint8Array) => {
      if (s !== acct.authSignSeed && s.length === 32 && s.every((b, i) => b === seed[i])) made.push(s);
      return real(s);
    };
    assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).ok, true);
    assert.equal(made.length, 1, "the worker made the sign-in key once");
    assert.ok(made.every((s) => s.every((b) => b === 0)), "and left no seed behind");
  } finally {
    keyPair.fromSeed = real;
  }
});

// The wait holds two secrets: the seed and the wrap key. Every way the wait ends fills BOTH with zeros (spec 01 §2).
type TwoStep = Awaited<ReturnType<typeof twoStepWorld>>;

/**
 * Runs [road] on a fresh two-step wait and checks the worker filled the array holding the wrap key with zeros during it
 * (every array the worker fills while the road runs is watched: one that carried the wrap key's bytes must be among
 * them, and be zeros after), and the held seed is zeros too.
 */
async function wrapZeroedBy(road: (t: TwoStep) => Promise<void>, account: { operator?: boolean } = {}): Promise<void> {
  const t = await twoStepWorld(account);
  const zeroed: Uint8Array[] = [];
  const realFill = Uint8Array.prototype.fill;
  const watchFill = function (this: Uint8Array, value: number, start?: number, end?: number): Uint8Array {
    if (this.length === 32 && !zeroed.includes(this) && this.every((b, i) => b === t.wrap[i])) zeroed.push(this);
    return realFill.call(this, value, start, end);
  };
  try {
    assert.equal(t.held().length, 1, "the seed is held while the code is asked for");
    const seedArray = t.made[0]!;
    Object.defineProperty(Uint8Array.prototype, "fill", { value: watchFill, configurable: true, writable: true });
    try {
      await road(t);
    } finally {
      delete (Uint8Array.prototype as { fill?: unknown }).fill; // back to the inherited one
    }
    assert.equal(zeroed.length, 1, "the array holding the wrap key was filled once the wait ended");
    assert.ok(zeroed[0]!.every((b) => b === 0), "and it is zeros");
    assert.ok(seedArray.every((b) => b === 0), "the held seed is zeros once the wait ends");
  } finally {
    await t.w.popup({ type: "cancelTotp" }); // a wait the road started (a new sign-in's) ends here, its timer with it
    t.restore();
  }
}

test("the held wrap key is filled with zeros at the limit, by the timer", async () => {
  const timers = fakeTimersOf(LIMIT_MS);
  try {
    await wrapZeroedBy(async () => {
      assert.equal(timers.live().length, 1);
      timers.fire();
    });
  } finally {
    timers.restore();
  }
});

test("the held wrap key is filled with zeros when the code's sign-in opens the vault", async () => {
  await wrapZeroedBy(async (t) => {
    assert.equal((await t.w.popup({ type: "unlockTotp", code: CODE })).ok, true);
  });
});

test("the held wrap key is filled with zeros when the code's sign-in is refused and the wait ends", async () => {
  await wrapZeroedBy(
    async (t) => {
      const r = await t.w.popup({ type: "unlockTotp", code: CODE });
      assert.equal(r.code, "operator_account");
      const st = await t.w.popup({ type: "status" });
      assert.equal(st.totpPending, null, "the refusal ended the wait");
    },
    { operator: true },
  );
});

test("the held wrap key is filled with zeros when the person starts over", async () => {
  await wrapZeroedBy(async (t) => {
    await t.w.popup({ type: "cancelTotp" });
  });
});

test("the held wrap key is filled with zeros at sign-out", async () => {
  await wrapZeroedBy(async (t) => {
    await t.w.popup({ type: "signOut" });
  });
});

test("the held wrap key is filled with zeros at a lock", async () => {
  await wrapZeroedBy(async (t) => {
    await t.w.popup({ type: "lock" });
  });
});

test("the held wrap key is filled with zeros when a new sign-in replaces the wait", async () => {
  await wrapZeroedBy(async (t) => {
    const again = await t.w.popup({ type: "unlock", email: t.acct.email, password: t.acct.password });
    assert.equal(again.code, "totp_required", "the new sign-in holds a wait of its own");
  });
});

test("the held wrap key is filled with zeros when the server is switched", async () => {
  await wrapZeroedBy(async (t) => {
    const B = "https://other.example";
    t.world.serve(B, new Chain({ origin: B }));
    await connect(t.w, B);
  });
});

// The full sign-in without a second step: the wrap key it derived (wk) is filled with zeros at every exit of unlock(),
// once hydrateSession has used it, at a refusal and at a throw (spec 01 §2 Zeroization).
type Plain = Awaited<ReturnType<typeof signedInWorld>>;

/**
 * A full sign-in on a fresh world whose server answers through `setup`, with every array the worker fills watched: the one
 * carrying the wrap key's bytes must be filled once, and be zeros after. `check` sees the sign-in's answer.
 */
async function signInWrapZeroed(account: { operator?: boolean }, setup: (c: Plain) => void, check: (r: { ok: boolean; code?: string }) => void): Promise<void> {
  const c = await signedInWorld({ signIn: false, account });
  const wrap = hkdf(sha256, c.acct.mk, new Uint8Array(0), utf8("andvari/v1/wrap"), 32);
  setup(c);
  const zeroed: Uint8Array[] = [];
  const realFill = Uint8Array.prototype.fill;
  const watchFill = function (this: Uint8Array, value: number, start?: number, end?: number): Uint8Array {
    if (this.length === 32 && !zeroed.includes(this) && this.every((b, i) => b === wrap[i])) zeroed.push(this);
    return realFill.call(this, value, start, end);
  };
  Object.defineProperty(Uint8Array.prototype, "fill", { value: watchFill, configurable: true, writable: true });
  let r: { ok: boolean; code?: string };
  try {
    r = await c.w.popup({ type: "unlock", email: c.acct.email, password: c.acct.password });
  } finally {
    delete (Uint8Array.prototype as { fill?: unknown }).fill; // back to the inherited one
  }
  check(r);
  assert.equal(zeroed.length, 1, "the array holding the wrap key was filled when the sign-in ended");
  assert.ok(zeroed[0]!.every((b) => b === 0), "and it is zeros");
}

test("full sign-in: the wrap key is filled with zeros once the vault is open", async () => {
  await signInWrapZeroed({}, () => {}, (r) => assert.equal(r.ok, true));
});

test("full sign-in: the wrap key is filled with zeros when the account is refused (operator)", async () => {
  await signInWrapZeroed({ operator: true }, () => {}, (r) => assert.equal(r.code, "operator_account"));
});

test("full sign-in: the wrap key is filled with zeros when the login throws", async () => {
  await signInWrapZeroed(
    {},
    (c) => {
      c.server.override = (method: string, path: string) =>
        method === "POST" && path === "/api/v1/auth/login" ? new Response(JSON.stringify({ error: "bad_credentials", message: "bad_credentials" }), { status: 401, headers: { "content-type": "application/json" } }) : undefined;
    },
    (r) => assert.equal(r.code, "bad_credentials"),
  );
});

test("full sign-in: the wrap key is filled with zeros when opening the vault throws (a damaged account row)", async () => {
  await signInWrapZeroed(
    {},
    (c) => {
      c.server.override = (method: string, path: string) => {
        if (method !== "POST" || path !== "/api/v1/auth/login") return undefined;
        const a = c.acct;
        const body = { userId: a.userId, deviceId: crypto.randomUUID(), accessToken: `at-${a.userId}`, refreshToken: `rt-${a.userId}`, accountKeys: { ...a.accountKeys(), wrappedUvk: "AAAA" }, role: "member" };
        return new Response(JSON.stringify(body), { status: 200, headers: { "content-type": "application/json" } });
      };
    },
    (r) => assert.equal(r.ok, false),
  );
});

// A throw while the wrap key is being derived (the step right after the seed) still fills the seed and the master key
// with zeros: both are made before that step, and the end of unlock() owns them from the moment they exist.
test("full sign-in: the seed and the master key are filled with zeros when deriving the wrap key throws", async () => {
  const c = await signedInWorld({ signIn: false });
  const mk = Uint8Array.from(c.acct.mk);
  const seed = hkdf(sha256, c.acct.mk, new Uint8Array(0), utf8("andvari/v2|auth-sign"), 32);
  const wrapLabel = utf8("andvari/v1/wrap");
  const same = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);
  const filled: { mk: Uint8Array[]; seed: Uint8Array[] } = { mk: [], seed: [] };
  let thrown = 0;
  const realFill = Uint8Array.prototype.fill;
  const realSet = Uint8Array.prototype.set;
  const watchFill = function (this: Uint8Array, value: number, start?: number, end?: number): Uint8Array {
    if (same(this, mk) && !filled.mk.includes(this)) filled.mk.push(this);
    if (same(this, seed) && !filled.seed.includes(this)) filled.seed.push(this);
    return realFill.call(this, value, start, end);
  };
  // The hash reads its label into its block with set(): the wrap key's label makes that step throw, once.
  const throwingSet = function (this: Uint8Array, src: ArrayLike<number>, offset?: number): void {
    if (thrown === 0 && src instanceof Uint8Array && same(src, wrapLabel)) {
      thrown++;
      throw new Error("the wrap key step failed");
    }
    realSet.call(this, src, offset);
  };
  Object.defineProperty(Uint8Array.prototype, "fill", { value: watchFill, configurable: true, writable: true });
  Object.defineProperty(Uint8Array.prototype, "set", { value: throwingSet, configurable: true, writable: true });
  let r: { ok: boolean; code?: string } | undefined;
  try {
    r = await c.w.popup({ type: "unlock", email: c.acct.email, password: c.acct.password });
  } catch {
    r = undefined;
  } finally {
    delete (Uint8Array.prototype as { fill?: unknown }).fill; // back to the inherited ones
    delete (Uint8Array.prototype as { set?: unknown }).set;
  }
  assert.equal(thrown, 1, "the wrap key step threw");
  assert.notEqual(r?.ok, true, "the sign-in did not open the vault");
  assert.equal(filled.seed.length, 1, "the array holding the seed was filled");
  assert.ok(filled.seed[0]!.every((b) => b === 0), "and it is zeros");
  assert.equal(filled.mk.length, 1, "the array holding the master key was filled");
  assert.ok(filled.mk[0]!.every((b) => b === 0), "and it is zeros");
});
