import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { utf8 } from "../crypto/bytes";
import { ImportError, type ImportPlan, type ImportProjections, MAX_BYTES, parseCsvImport, planImport, rowOrdinalsByLine } from "./csv";
import { doneStep, REASONS, type Skip, skipped } from "./importsKeepAndNameSeam";

/**
 * The web twin of core ImportsKeepAndNameTest (spec 06): a row is skipped only when every field the import carries is
 * blank after the pinned trim; every row not imported as an item of its own is named in the result by line and
 * reason; the finished step advises deleting the file only with those rows shown; a file that is not valid UTF-8
 * (after one optional BOM) is refused whole with `not_utf8`. Reads the SAME spec/test-vectors/import-foreign.json.
 */

const vectorsDir = fileURLToPath(new URL("../../../spec/test-vectors/", import.meta.url));
// eslint-disable-next-line @typescript-eslint/no-explicit-any
const v: any = JSON.parse(readFileSync(vectorsDir + "import-foreign.json", "utf-8"));

const BW = "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp\n";
const NO_VAULT: ImportProjections = { logins: [], notes: [], names: [] };

function hex(s: string): Uint8Array {
  if (s.length % 2 !== 0) throw new Error("odd hex");
  const out = new Uint8Array(s.length / 2);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(s.slice(2 * i, 2 * i + 2), 16);
  return out;
}

function bytesOf(...parts: (string | number[])[]): Uint8Array {
  const chunks = parts.map((p) => (typeof p === "string" ? utf8(p) : Uint8Array.from(p)));
  const out = new Uint8Array(chunks.reduce((n, c) => n + c.length, 0));
  let at = 0;
  for (const c of chunks) {
    out.set(c, at);
    at += c.length;
  }
  return out;
}

// eslint-disable-next-line @typescript-eslint/no-explicit-any
function projectionsOf(existing: any): ImportProjections {
  if (!existing) return NO_VAULT;
  return {
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    logins: (existing.logins ?? []).map((l: any) => ({ name: l.name ?? "", uris: l.uris ?? [], username: l.username ?? "", password: l.password ?? "", totp: l.totp ?? null })),
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    notes: (existing.notes ?? []).map((n: any) => ({ name: n.name ?? "", notes: n.notes ?? "" })),
    names: existing.names ?? [],
  };
}

function planOf(bytes: Uint8Array, existing: ImportProjections = NO_VAULT): ImportPlan {
  let seq = 0;
  return planImport(parseCsvImport(bytes), existing, () => `id-${seq++}`);
}

// eslint-disable-next-line @typescript-eslint/no-explicit-any
function expectItems(label: string, items: any[], plan: ImportPlan): void {
  expect(plan.items.length, `${label}: item count`).toBe(items.length);
  items.forEach((ei, i) => {
    const doc = plan.items[i]!.doc;
    expect(doc.type, `${label} item${i} type`).toBe(ei.type);
    expect(doc.name, `${label} item${i} name`).toBe(ei.name);
    expect(doc.notes ?? null, `${label} item${i} notes`).toBe(ei.notes);
    expect(doc.favorite ?? false, `${label} item${i} favorite`).toBe(ei.favorite);
    if (ei.login) {
      expect(doc.login?.username ?? "", `${label} item${i} username`).toBe(ei.login.username);
      expect(doc.login?.password ?? "", `${label} item${i} password`).toBe(ei.login.password);
      expect(doc.login?.uris ?? [], `${label} item${i} uris`).toEqual(ei.login.uris);
      expect(doc.login?.totp ?? null, `${label} item${i} totp`).toBe(ei.login.totp);
    } else {
      expect(doc.login, `${label} item${i} login`).toBeUndefined();
    }
  });
}

const byLine = (a: Skip, b: Skip) => a.line - b.line || a.reason.localeCompare(b.reason);

function refusedCode(bytes: Uint8Array): string | null {
  try {
    parseCsvImport(bytes);
  } catch (e) {
    if (e instanceof ImportError) return e.code;
    throw e;
  }
  return null;
}

describe("every row that holds data is kept, every row not imported is named", () => {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const withSkipped = (v.cases as any[]).filter((c) => c.expect.skipped !== undefined);
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const keep = (v.cases as any[]).filter((c) => String(c.name).startsWith("keep-"));

  it("the bed: the keep-and-name cases are in the vector file", () => {
    expect(withSkipped.length).toBeGreaterThanOrEqual(15);
    expect(keep.length).toBeGreaterThanOrEqual(12);
  });

  for (const c of withSkipped) {
    it(`names every row not imported, by line and reason: ${c.name}`, () => {
      const bytes = utf8(c.csv);
      const plan = planOf(bytes, projectionsOf(c.existing));
      const got = skipped(plan);
      expect(got, `${c.name}: the result names the rows it did not import`).not.toBeNull();
      for (const s of got!) expect(REASONS, `${c.name}: reason ${s.reason}`).toContain(s.reason);
      const want = (c.expect.skipped as Skip[]).map((s) => ({ line: s.line, reason: s.reason })).sort(byLine);
      expect([...got!].map((s) => ({ line: s.line, reason: s.reason })).sort(byLine)).toEqual(want);
      expect(new Set(got!.map((s) => s.line)).size, `${c.name}: each row named once`).toBe(got!.length);
      expect(plan.items.length + got!.length, `${c.name}: every data row is imported or named`).toBe(rowOrdinalsByLine(bytes).size);
    });
  }

  for (const c of keep) {
    it(`imports the row with exactly the data it holds: ${c.name}`, () => {
      expectItems(c.name, c.expect.items, planOf(utf8(c.csv)));
    });
  }

  it("control: a fully blank row is still skipped in every format, and ordinary rows import as before", () => {
    const files: [string, string][] = [
      ["chrome", "name,url,username,password,note\nShop,https://shop.example,ana,pw1,hi\n,,,,\n"],
      ["firefox", "url,username,password,httpRealm,formActionOrigin,guid,timeCreated,timeLastUsed,timePasswordChanged\nhttps://shop.example,ana,pw1,,https://shop.example,{g1},1,1,1\n,,,,,,,,\n"],
      ["bitwarden login", BW + ",,login,Shop,hi,,0,https://shop.example,ana,pw1,\n,,login,,,,0,,,,\n"],
      ["bitwarden note", BW + ",,login,Shop,hi,,0,https://shop.example,ana,pw1,\n,,note,,,,0,,,,\n"],
      ["lastpass login", "url,username,password,totp,extra,name,grouping,fav\nhttps://shop.example,ana,pw1,,hi,Shop,,0\n,,,,,,,0\n"],
      ["lastpass secure note", "url,username,password,totp,extra,name,grouping,fav\nhttps://shop.example,ana,pw1,,hi,Shop,,0\nhttp://sn,,,,,,,0\n"],
      ["1password", "title,url,username,password,otpauth,favorite,archived,tags,notes\nShop,https://shop.example,ana,pw1,,,,,hi\n,,,,,,,,\n"],
    ];
    for (const [label, csv] of files) {
      const plan = planOf(utf8(csv));
      expect(plan.items.length, label).toBe(1);
      expect(plan.report.skippedEmpty, label).toBe(1);
      const d = plan.items[0]!.doc;
      expect(d.name, label).toBe(label === "firefox" ? "shop.example" : "Shop");
      expect(d.login?.username, label).toBe("ana");
      expect(d.login?.password, label).toBe("pw1");
      expect(d.login?.uris, label).toEqual(["https://shop.example"]);
      expect(d.notes ?? null, label).toBe(label === "firefox" ? null : "hi");
    }
  });
});

describe("the finished step lists every row not imported, and advises deleting the file only when none of them held anything", () => {
  it("a file with a row that held something: every skipped row listed, no delete advice", () => {
    const plan = planOf(utf8(BW + ",,login,Shop,,,0,https://shop.example,ana,pw1,\n,,card,Visa,,,0,,,,\n,,login,,,,0,,,,\n"));
    const step = doneStep(plan, []);
    expect([...step.shown].sort(byLine), "the finished step lists every skipped row by line and reason").toEqual([
      { line: 3, reason: "unknown_type" },
      { line: 4, reason: "empty" },
    ]);
    expect(step.advisesDelete, "a row that held something was not imported: no advice to delete the file").toBe(false);
  });

  it("a file whose only skipped row is empty: listed, and the delete advice stays", () => {
    const plan = planOf(utf8(BW + ",,login,Shop,,,0,https://shop.example,ana,pw1,\n,,login,,,,0,,,,\n"));
    const step = doneStep(plan, []);
    expect([...step.shown].sort(byLine)).toEqual([{ line: 3, reason: "empty" }]);
    expect(step.advisesDelete).toBe(true);
  });

  it("control: with nothing skipped, the finished step still advises deleting the file", () => {
    const step = doneStep(planOf(utf8("name,url,username,password,note\nShop,https://shop.example,ana,pw1,\n")), []);
    expect(step.advisesDelete).toBe(true);
    expect(step.shown).toEqual([]);
  });
});

describe("a file that is not valid UTF-8 is refused whole", () => {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  for (const r of v.rejectBytes as any[]) {
    it(`refused, nothing planned: ${r.name}`, () => {
      expect(refusedCode(hex(r.csvHex))).toBe(r.error);
    });
  }

  it("a Windows-1252 file with an accented password is refused", () => {
    const bytes = bytesOf("name,url,username,password,note\nMail,https://mail.example,bo,plain-ascii,\nBank,https://bank.example,anna,Gr", [0xfc, 0xdf], "e-2024,\n");
    expect(refusedCode(bytes)).toBe("not_utf8");
  });

  it("one bad byte deep in the file refuses the whole file", () => {
    let csv = "name,url,username,password,note\n";
    for (let i = 1; i <= 500; i++) csv += `Site ${i},https://s${i}.example,user${i},pw${i},\n`;
    expect(refusedCode(bytesOf(csv, "Last,https://last.example,me,caf", [0xe9], ",\n"))).toBe("not_utf8");
  });

  it("the UTF-8 check comes before header detection", () => {
    expect(refusedCode(Uint8Array.from([0xff, 0xfe, 0x6e, 0x00]))).toBe("not_utf8");
  });

  it("control: the size limit still comes first", () => {
    expect(refusedCode(new Uint8Array(MAX_BYTES + 1).fill(0xff))).toBe("too_large");
  });

  it("control: valid UTF-8, with or without a BOM, imports unchanged", () => {
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    const accepts = v.acceptBytes as any[];
    expect(accepts.length).toBeGreaterThanOrEqual(3);
    for (const a of accepts) {
      const bytes = hex(a.csvHex);
      expect(parseCsvImport(bytes).format, a.name).toBe(a.expect.format);
      expectItems(a.name, a.expect.items, planOf(bytes));
    }
    const pw = "Gr\u00fc\u00dfe-2024";
    const d = planOf(bytesOf([0xef, 0xbb, 0xbf], `name,url,username,password,note\nBank,https://bank.example,anna,${pw},\n`)).items[0]!.doc;
    expect(d.name).toBe("Bank");
    expect(d.login?.password).toBe(pw);
    expect(d.login?.password?.includes("\ufffd")).toBe(false);
  });
});

describe("the seam holds no stand-in from before the change", () => {
  it("no placeholder or today mirror is left in importsKeepAndNameSeam.ts", () => {
    const text = readFileSync(fileURLToPath(new URL("./importsKeepAndNameSeam.ts", import.meta.url)), "utf-8");
    expect(text.includes("// PLACEHOLDER"), "an entry is still a placeholder").toBe(false);
    expect(text.includes("// TODAY MIRROR"), "an entry still mirrors today's code").toBe(false);
  });
});
