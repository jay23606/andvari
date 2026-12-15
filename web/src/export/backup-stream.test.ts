// The web reader's framing after the 64 MiB backup limit went (spec 07 §2.2 step 4, twin of core BackupFramingTest and
// BackupStreamTest): at most 65,536 parts, a file part at least its header and one tag, each part's bound checked from its
// length before it is read, the parts covering the file exactly; and the parts writer making the old writer's bytes.
// A case the reader before this change already refused is named "control".
import { beforeAll, describe, expect, it } from "vitest";
import { concat, toB64, utf8 } from "../crypto/bytes";
import type { KdfParams } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import {
  type BackupBlobSource,
  type BackupPayload,
  MAX_FILE_PART_BYTES,
  MAX_ITEMS_PART_BYTES,
  MAX_SECTIONS,
  MIN_FILE_PART_BYTES,
  blobSource,
  buildBackup,
  buildBackupParts,
  openBackup,
  openBackupSource,
  sealFilePart,
} from "./export";

beforeAll(async () => {
  await initSodium();
});

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const PASS = "stream passphrase";
const FILE_ID = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";

const u64le = (v: bigint): Uint8Array => {
  const b = new Uint8Array(8);
  new DataView(b.buffer).setBigUint64(0, v, true);
  return b;
};

/** A valid header (no key can open section 0: it is zeros) then [sections] lengths, each followed by that many zeros. */
function raw(sections: number[], trailing = new Uint8Array(0)): Uint8Array {
  const header = utf8(
    JSON.stringify({
      format: "andvari-backup",
      v: 1,
      fileId: FILE_ID,
      kdfSalt: toB64(new Uint8Array(16)),
      kdfParams: { v: 1, alg: "argon2id13", opsLimit: 1, memBytes: 8192 },
    }),
  );
  const headerLen = new Uint8Array(4);
  new DataView(headerLen.buffer).setUint32(0, header.length, true);
  // Laid out by one loop: a spread of one argument per part overflows the call stack at 65,536 parts.
  const lead = concat(utf8("ANDVBK01"), headerLen, header);
  const out = new Uint8Array(lead.length + sections.reduce((n, len) => n + 8 + len, 0) + trailing.length);
  out.set(lead);
  const dv = new DataView(out.buffer);
  let at = lead.length;
  for (const len of sections) {
    dv.setBigUint64(at, BigInt(len), true);
    at += 8 + len;
  }
  out.set(trailing, at);
  return out;
}

/** Whether [a] and [b] hold the same bytes (a boolean: a deep-equal's diff of a large array is very slow). */
function same(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

async function codeOf(p: Promise<unknown>): Promise<string> {
  try {
    await p;
  } catch (e) {
    return (e as { code?: string }).code ?? String(e);
  }
  return "opened";
}

function payloadOf(entries: { name: string; size: number; key: Uint8Array }[]): BackupPayload {
  return {
    v: 1,
    exportedAt: 1751850000000,
    origin: "https://andvari.example.net",
    userId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
    identityFingerprint: "0123456789abcdef",
    vaults: [{ vaultId: "v-1", type: "personal", name: "Personal", role: "owner" }],
    items: [{ itemId: "i-1", vaultId: "v-1", formatVersion: 1, updatedAt: 1, doc: { type: "note", name: "n" } as never }],
    attachments: entries.map((e, i) => ({ section: i + 1, attachmentId: `at-${i}`, itemId: "i-1", name: e.name, size: e.size, fileKey: toB64(e.key) })),
    skipped: { undecryptable: [], attachmentsOverCap: [], attachmentFetchFailed: [] },
  };
}

/** A source of [head] then [tail] zero bytes never held; every read past [head] is recorded in [past]. */
function lazy(head: Uint8Array, tail: number): BackupBlobSource & { past: [number, number][] } {
  const past: [number, number][] = [];
  return {
    past,
    size: head.length + tail,
    read: async (offset, length) => {
      if (offset < 0 || length < 0 || offset + length > head.length + tail) throw new RangeError("past the end");
      if (offset + length > head.length) past.push([offset, length]);
      const out = new Uint8Array(length);
      if (offset < head.length) out.set(head.subarray(offset, Math.min(head.length, offset + length)));
      return out;
    },
  };
}

describe("the web reader frames a backup of no fixed total", () => {
  it("the bounds are the format's own", () => {
    expect(MAX_SECTIONS).toBe(65_536);
    expect(MIN_FILE_PART_BYTES).toBe(41);
    expect(MAX_FILE_PART_BYTES).toBe(24 + 32_759 * (65_536 + 17));
    expect(MAX_ITEMS_PART_BYTES).toBe(256 * 1024 * 1024);
  });

  it("frames more parts than the old ceiling of 4,096 (red before this change: truncated)", async () => {
    expect(await codeOf(openBackup(PASS, raw([64, ...new Array(4_097).fill(41)])))).toBe("wrong_passphrase_or_corrupt");
  });

  it("frames exactly 65,536 parts", async () => {
    expect(await codeOf(openBackup(PASS, raw([64, ...new Array(65_535).fill(41)])))).toBe("wrong_passphrase_or_corrupt");
  });

  it("control: 65,537 parts are truncated", async () => {
    expect(await codeOf(openBackup(PASS, raw([64, ...new Array(65_536).fill(41)])))).toBe("truncated");
  });

  it("a file part shorter than its header and one tag is truncated (red before this change: it framed)", async () => {
    expect(await codeOf(openBackup(PASS, raw([64, 40])))).toBe("truncated");
    expect(await codeOf(openBackup(PASS, raw([64, 41])))).toBe("wrong_passphrase_or_corrupt");
  });

  it("control: a length past the end is truncated", async () => {
    const f = raw([64, 41]);
    expect(await codeOf(openBackup(PASS, f.subarray(0, f.length - 1)))).toBe("truncated");
  });

  it("control: an offset sum that overflows is truncated", async () => {
    for (const len of [2n ** 64n - 1n, 2n ** 63n, 2n ** 63n - 7n]) {
      const f = concat(raw([64]), u64le(len), new Uint8Array(41));
      expect(await codeOf(openBackup(PASS, f)), String(len)).toBe("truncated");
    }
  });

  it("control: trailing bytes after the last part are truncated", async () => {
    for (let n = 1; n <= 7; n++) expect(await codeOf(openBackup(PASS, raw([64, 41], new Uint8Array(n)))), String(n)).toBe("truncated");
  });

  it("eight zero bytes after the last part are truncated (red before this change: an empty part framed)", async () => {
    expect(await codeOf(openBackup(PASS, raw([64, 41], new Uint8Array(8))))).toBe("truncated");
  });
});

describe("a backup read part by part (openBackupSource)", () => {
  async function head(): Promise<Uint8Array> {
    return concat(...(await buildBackup(PASS, FILE_ID, new Uint8Array(16), KDF, payloadOf([]))));
  }

  it("control: an items part over 256 MiB is too_large, and not read", async () => {
    const h = raw([]);
    const src = lazy(concat(h, u64le(BigInt(MAX_ITEMS_PART_BYTES + 1))), MAX_ITEMS_PART_BYTES + 1);
    let err: unknown;
    try {
      await openBackupSource(PASS, src);
    } catch (e) {
      err = e;
    }
    expect(err).toMatchObject({ code: "too_large", message: "its items part is over 256 MiB, larger than andvari writes" });
    expect(src.past).toEqual([]);
  });

  it("control: a file part over the bound is too_large, and not read", async () => {
    const src = lazy(concat(await head(), u64le(BigInt(MAX_FILE_PART_BYTES + 1))), MAX_FILE_PART_BYTES + 1);
    let err: unknown;
    try {
      await openBackupSource(PASS, src);
    } catch (e) {
      err = e;
    }
    expect(err).toMatchObject({ code: "too_large", message: "one attached file in it is larger than andvari writes (about 2 GiB)" });
    expect(src.past).toEqual([]);
  });

  it("a backup of 300 MiB opens, its part not read to open it (red before this change: no such reader)", async () => {
    const part = 300 * 1024 * 1024;
    const src = lazy(concat(await head(), u64le(BigInt(part))), part);
    const o = await openBackupSource(PASS, src);
    expect(o.attachmentSectionCount).toBe(1);
    expect(src.past).toEqual([]);
  });

  it("a source whose read fails is truncated", async () => {
    const h = await head();
    const failing: BackupBlobSource = {
      size: h.length,
      read: async (offset, length) => {
        if (offset === 0) return h.subarray(0, length);
        throw new Error("gone");
      },
    };
    expect(await codeOf(openBackupSource(PASS, failing))).toBe("truncated");
  });
});

describe("the parts writer", () => {
  it("makes the old writer's bytes, and each part reads back from a Blob", async () => {
    const files = [new Uint8Array(70_000).map((_, i) => i % 251), new Uint8Array(5).fill(9)];
    const keys = files.map(() => randomBytes(32));
    const payload = payloadOf(files.map((f, i) => ({ name: `f${i}`, size: f.length, key: keys[i]! })));
    const salt = new Uint8Array(16).fill(5);
    const nonce = new Uint8Array(24).fill(6);
    const old = concat(...(await buildBackup(PASS, FILE_ID, salt, KDF, payload, files.map((f, i) => ({ fileKey: keys[i]!, plaintext: () => f.slice() })), nonce)));
    const parts = files.map((f, i) => sealFilePart(keys[i]!, f.slice()));
    const sealed = await Promise.all(parts.map(async (p) => new Uint8Array(await p.blob.arrayBuffer())));
    const made = new Uint8Array(await new Blob(await buildBackupParts(PASS, FILE_ID, salt, KDF, payload, parts, nonce)).arrayBuffer());
    // Each part's secretstream header is random, so the parts are compared with their own seal; all before is the old bytes.
    const partsLength = sealed.reduce((n, s) => n + 8 + s.length, 0);
    expect(made.length).toBe(old.length);
    const itemsEnd = made.length - partsLength;
    expect(same(made.subarray(0, itemsEnd), old.subarray(0, itemsEnd)), "the header and the items part").toBe(true);
    expect(same(made.subarray(itemsEnd), concat(...sealed.flatMap((s) => [u64le(BigInt(s.length)), s]))), "each part, as sealed").toBe(true);
    const o = await openBackupSource(PASS, blobSource(new Blob([made as BlobPart])));
    for (const [i, e] of o.payload.attachments.entries()) expect(same(await o.readAttachment(e), files[i]!), e.name).toBe(true);
  });

  it("zeroes the plaintext it seals", () => {
    const plain = new Uint8Array(1000).fill(4);
    sealFilePart(randomBytes(32), plain);
    expect(plain.every((b) => b === 0)).toBe(true);
  });

  it("refuses a part no reader takes", async () => {
    const payload = payloadOf([{ name: "f", size: 1, key: randomBytes(32) }]);
    const part = (length: number, size = length) => ({ length, blob: new Blob([new Uint8Array(size)]) });
    await expect(buildBackupParts(PASS, FILE_ID, new Uint8Array(16), KDF, payload, [part(40)])).rejects.toThrow(/no reader takes/);
    await expect(buildBackupParts(PASS, FILE_ID, new Uint8Array(16), KDF, payload, [part(60, 59)])).rejects.toThrow(/no reader takes/);
    await expect(buildBackupParts(PASS, FILE_ID, new Uint8Array(16), KDF, payload, [])).rejects.toThrow(/manifest lists 1 attachments/);
  });
});
