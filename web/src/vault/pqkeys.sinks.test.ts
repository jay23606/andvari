import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { utf8 } from "../crypto/bytes";
import { Oracle } from "../crypto/pqrows.testkit";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import * as S from "./pqmirror.seam.testkit";
import {
  A, B, NOW, PV_A, PV_B, Server, b64, bytesHold, label, person, recordingStorage, secretsIn, webProductSources, withContacts, withoutComments,
} from "./pqmirror.rig.testkit";

/**
 * The secrets the hybrid seal's uses bring to the web stay in memory: the account's ML-KEM private key and the 64-byte
 * seed it is made from are never written to this browser's storage, never sent to the server and never logged; the vault
 * key, the identity seed and the UVK met on the new paths (a grant sealed and opened with the hybrid seal) are never
 * logged. Only the new paths are pinned: what the earlier code writes is not re-judged here.
 *
 * - Behaviour: a whole share (the owner seals a grant to a current contact, the member opens it, accepts, and reloads
 *   from the kept copy) runs with a storage that records every write, a server that keeps every request, and the
 *   console recorded; no write, request or console line holds any of the secrets in any text form or as bytes.
 * - Source: no web worker touches the account's ML-KEM key, the hybrid seal, grants or recovery copies; no product line
 *   that names the account's ML-KEM private key hands it to storage, a log, a message or a text encoding.
 *
 * Every detector is first shown to find a planted secret.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const KEM_INFO = utf8("andvari/v2|account-mlkem768");
const CONSOLE = ["log", "info", "warn", "error", "debug", "trace"] as const;

let a: S.Person;
let b: S.Person;

beforeAll(async () => {
  await initSodium();
  a = await person(A);
  b = await person(B);
});

afterEach(() => {
  vi.restoreAllMocks();
});

/** The account's 64-byte ML-KEM seed, as spec 01 section 5.6 derives it from the identity seed (independently of the product). */
const kemSeedOf = (p: S.Person): Uint8Array => Oracle.hkdf(p.seed, KEM_INFO, 64);

/** The new secrets: never stored, sent or logged. */
const kemSecrets = (): Array<[string, Uint8Array]> => [
  ["owner's ML-KEM private key", a.kem.dk],
  ["member's ML-KEM private key", b.kem.dk],
  ["owner's ML-KEM seed", kemSeedOf(a)],
  ["member's ML-KEM seed", kemSeedOf(b)],
];

/** Records every console call's arguments as text, and the byte arrays among them. */
function recordConsole(): { text: string[]; bytes: Uint8Array[] } {
  const seen = { text: [] as string[], bytes: [] as Uint8Array[] };
  for (const m of CONSOLE) {
    vi.spyOn(console, m).mockImplementation((...args: unknown[]) => {
      for (const x of args) {
        if (x instanceof Uint8Array) seen.bytes.push(x);
        else {
          try {
            seen.text.push(typeof x === "string" ? x : JSON.stringify(x, (_k, v) => (v instanceof Uint8Array ? Array.from(v).join(",") : v)) ?? String(x));
          } catch {
            seen.text.push(String(x));
          }
        }
      }
    });
  }
  return seen;
}

describe("the secrets of the hybrid seal's uses on the web stay in memory", () => {
  it("theDetectorFindsAPlantedSecretInEveryFormItLooksFor", () => {
    const s = randomBytes(2400);
    const planted = [["planted", s]] as const;
    const longer = new Uint8Array(3000);
    longer.set(s, 1);
    for (const text of [
      JSON.stringify({ k: b64(s) }),
      Buffer.from(s).toString("base64"),
      Buffer.from(longer).toString("base64url"),
      Buffer.from(longer.subarray(2)).toString("base64"),
      Buffer.from(s).toString("hex"),
      Buffer.from(s).toString("hex").toUpperCase(),
      JSON.stringify(Array.from(s)),
    ]) expect(secretsIn(text, planted), text.slice(0, 40)).toEqual(["planted"]);
    expect(secretsIn(JSON.stringify({ k: b64(randomBytes(2400)) }), planted), "another value is not taken for it").toEqual([]);
    expect(bytesHold(longer, s), "as bytes inside a longer array").toBe(true);
  });

  it("aWholeShareWritesSendsAndLogsNoneOfTheSecrets", async () => {
    const logged = recordConsole();
    const server = new Server();
    const aStore = recordingStorage();
    const bStore = recordingStorage();

    server.seedState(A, a.uvk, withContacts(S.keyedRecord(b, b64(b.identity.publicKey), label("Bob"), b64(b.kem.ek), S.PQ_SIG_UNUSED)));
    const aAcct = await S.accountOf(a, PV_A, randomBytes(32));
    const aSide = S.newSession(a, server.wireFor(A), aStore, aAcct.logKeyRing(), NOW);
    await aSide.refreshState();
    expect(S.markWithKem(aSide.currency, B, b64(b.identity.publicKey), b64(b.kem.ek))).toBe(true);
    const created = await aSide.logs.append(null, { kind: "create", name: "Family" });
    if (created.kind !== "appended") throw new Error(`test: create: ${created.kind}`);
    const v = created.vaultId;
    expect(S.appended(await aSide.logs.append(v, { kind: "add", contactUserId: B, role: "writer", releaseUncompared: false })), "shared").toBe(true);
    const vk = aAcct.logKeyRing().get(v);

    server.seedState(B, b.uvk, withContacts(S.keyedRecord(a, b64(a.identity.publicKey), label("Alice"), b64(a.kem.ek), S.PQ_SIG_UNUSED)));
    const bAcct = await S.accountOf(b, PV_B, randomBytes(32));
    const bSide = S.newSession(b, server.wireFor(B), bStore, bAcct.logKeyRing(), NOW);
    await bSide.refreshState();
    expect(S.markWithKem(bSide.currency, A, b64(a.identity.publicKey), b64(a.kem.ek))).toBe(true);
    const row = { wrappedVk: "", signedGrant: server.grantOf(v, B) };
    bSide.noteGrantRow(v, row);
    bSide.noteVaultMeta(v, server.metas.get(v)!);
    expect((await bSide.onSharedVault(v, null))?.kind, "asked").toBe("ask");
    expect((await bSide.answer(bSide.pendingAsks()[0]!, true)).kind, "adopted").toBe("adopted");

    const reloaded = await S.accountOf(b, PV_B, randomBytes(32));
    const again = S.newSession(b, server.wireFor(B), bStore, reloaded.logKeyRing(), NOW);
    again.noteGrantRow(v, server.grants.get(v)!.get(B)!);
    expect((await again.onCachedVault(v))?.kind, "adopted again from the kept copy").toBe("adopted");

    // Positive signals: the run wrote, sent and held what a share writes, sends and holds.
    expect(aStore.writes.length + bStore.writes.length, "the browsers stored state").toBeGreaterThan(0);
    expect(server.posted.length, "requests were sent").toBeGreaterThan(1);
    expect(vk, "the owner holds the vault key").toBeDefined();

    const stored = [...aStore.writes, ...bStore.writes].map(([k, x]) => `${k}=${x}`).join("\n");
    expect(secretsIn(stored, kemSecrets()), "written to this browser's storage").toEqual([]);
    const sent = JSON.stringify([server.posted, server.selfWraps, [...server.states.values()]]);
    expect(secretsIn(sent, kemSecrets()), "sent to the server").toEqual([]);
    const allSecrets: Array<[string, Uint8Array]> = [
      ...kemSecrets(), ["vault key", vk!], ["owner's identity seed", a.seed], ["member's identity seed", b.seed], ["owner's UVK", a.uvk], ["member's UVK", b.uvk],
    ];
    expect(secretsIn(logged.text.join("\n"), allSecrets.filter(([, x]) => x.length >= 27)), "logged as text").toEqual([]);
    for (const bytes of logged.bytes) {
      expect(allSecrets.filter(([, x]) => bytesHold(bytes, x)).map(([n]) => n), "logged as bytes").toEqual([]);
    }
  });

  it("theLineScannersFindWhatTheyLookFor_onPlantedText", () => {
    const names = S.KEM_PRIVATE_NAMES;
    expect(names.length, "the seam names how the product holds the key").toBeGreaterThan(0);
    const n = names[0]!;
    for (const hit of [`storage.set(key, toB64(${n}))`, `console.log(${n})`, `localStorage.setItem("k", String(${n}))`, `worker.postMessage({ k: ${n} })`, `JSON.stringify({ k: ${n} })`]) {
      expect(handsOver(hit), hit).toBe(true);
    }
    for (const miss of [`const k = ${n};`, `// storage.set(key, toB64(${n}))`, `await HybridSeal.open("grant", sk, pk, ${n}, ek, blob)`]) {
      expect(handsOver(miss), miss).toBe(false);
    }
  });

  it("noProductLineHandsTheAccountsKemPrivateKeyToStorageALogAMessageOrAnEncoding", () => {
    let named = 0;
    const offending: string[] = [];
    for (const [p, text] of webProductSources()) {
      withoutComments(text).split("\n").forEach((line, i) => {
        if (!S.KEM_PRIVATE_NAMES.some((n) => line.includes(n))) return;
        named++;
        if (handsOver(line)) offending.push(`${p}:${i + 1}: ${line.trim()}`);
      });
    }
    expect(named, "the session holds the key under the name the seam gives").toBeGreaterThan(0);
    expect(offending).toEqual([]);
  });

  it("noWebWorkerTouchesTheAccountsKemKeyTheHybridSealGrantsOrRecoveryCopies", () => {
    const workers = [...webProductSources()].filter(([p]) => /worker/i.test(p.split("/").pop()!));
    expect(workers.length, "the web's workers are read").toBeGreaterThan(0);
    for (const [p, text] of workers) {
      const c = withoutComments(text);
      for (const mod of ["mlkem", "identityf3", "hybridseal", "trust/grant", "escrow", "trust/recovery"]) {
        expect(new RegExp(`from\\s+["'][^"']*${mod.replace("/", "\\/")}["']`).test(c), `${p} imports ${mod}`).toBe(false);
      }
      expect(S.KEM_PRIVATE_NAMES.some((n) => c.includes(n)), `${p} names the ML-KEM private key`).toBe(false);
    }
  });
});

/** True when [line] passes something to storage, a log, a message or a text encoding. */
function handsOver(line: string): boolean {
  const c = withoutComments(line);
  return /\b(localStorage|sessionStorage|indexedDB|postMessage|btoa|toB64|toHex|toHexLower|JSON\.stringify)\b|\bconsole\s*\.|\.(set|setItem|put|add)\s*\(/.test(c);
}
