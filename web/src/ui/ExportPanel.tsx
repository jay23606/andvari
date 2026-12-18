import { useEffect, useMemo, useRef, useState } from "react";
import type { KdfParams as WireKdfParams } from "../api/types";
import type { ClientPolicyV2 as ClientPolicy } from "../api/wire";
import { concat, ctEquals, toB64, utf8 } from "../crypto/bytes";
import { DEFAULT_KDF_PARAMS, type KdfParams } from "../crypto/keys";
import { randomBytes, sha256 } from "../crypto/provider";
import {
  type AttachmentSection,
  type BackupAttachmentEntry,
  type BackupPayload,
  CSV_FORMULA_ACK,
  CSV_FORMULA_WARNING,
  type FormulaCell,
  MAX_KDF_MEM_BYTES,
  MAX_KDF_OPS,
  buildBackup,
  csvDownloadAllowed,
  csvWarnings,
  formulaAckSatisfied,
  formulaCellLabel,
  openBackup,
  writeCsv,
} from "../export/export";
import {
  buildPreflight,
  exportFilename,
  orderForExport,
  arrangementProblem,
  planAttachments,
  writeLastExportAt,
} from "../export/plan";
import { answerExportAsk, EXPORT_ASK_LOCK_REASON, type ExportYes, type LockReason } from "../export/exportask";
import type { Account } from "../vault/account";
import { webAskGateOf } from "../vault/askgate";
import type { AskAnswer, VaultItem, VaultStore } from "../vault/store";
import { AskDialog } from "./AskAgain";
import { ASK_TITLE_EXPORT, EXPORT_ASK_UNCHECKED, BACKUP_FILES_NOT_ATTACHED, BACKUP_NOT_MADE_CHANGED, BACKUP_UNOPENED, BACKUP_UNOPENED_ONE, fill, VAULT_OPTION_SHARED } from "./copy";
import { vaultLabel } from "./vaultlabel";
import { ownerLine, ownerOf } from "./vaultowner";
import { Field } from "./Field";
import { answerLimitText } from "./errors";
import { fmtDate, humanSize } from "./format";
import { BackLink } from "./BackLink";
import { Busy } from "./Busy";
import { Announcer, Msg } from "./Msg";
import { PasswordCautions, passwordAdvice } from "./passwordadvice";
import { BACKUP_FLOOR, estimateStrength } from "./strength";

export type ExportMode = "backup" | "csv";

interface Props {
  mode: ExportMode;
  account: Account;
  store: VaultStore;
  policy: ClientPolicy | null;
  onClose: () => void;
  /** Locks the vault, with the reason: called when the ask before an export has had too many wrong answers in this unlocked session. */
  onLock: (reason: LockReason) => void;
}

// libsodium crypto_pwhash minima — mirrors export.ts's private MIN_KDF_* (argon2id
// cannot even run below these; not a policy floor).
const MIN_KDF_OPS = 1;
const MIN_KDF_MEM_BYTES = 8 * 1024;

/**
 * spec 07 §2.3 pins backup derivation to "spec 01 §1 params" — the LIVE org policy's
 * kdfParams when known, NOT the compiled default (a raised org KDF cost must harden
 * backups too). Policy params are accepted only inside the §2.2 open() window —
 * ceilings memBytes ≤ 256 MiB / opsLimit ≤ 16 AND the libsodium minima — so the file
 * we produce is always one our own openBackup (and argon2id itself) accepts; anything
 * outside, a foreign alg/v, or an absent policy falls back to DEFAULT_KDF_PARAMS.
 * Mirrors AndvariViewModel/DesktopState's ceiling-or-default guard (web additionally
 * closes the bottom of the window: wire params here are structurally unvalidated).
 * Exported for tests.
 */
export function backupKdfParams(policy: { kdfParams: WireKdfParams } | null): KdfParams {
  const p = policy?.kdfParams;
  const usable =
    p !== undefined &&
    p.v === 1 &&
    p.alg === "argon2id13" &&
    p.ops >= MIN_KDF_OPS &&
    p.ops <= MAX_KDF_OPS &&
    p.memBytes >= MIN_KDF_MEM_BYTES &&
    p.memBytes <= MAX_KDF_MEM_BYTES;
  return usable ? p : DEFAULT_KDF_PARAMS;
}

/** An attachment file named on the panel, with the item it belongs to. */
type NamedFile = { readonly itemId: string; readonly name: string };

/** The done page's line for attached files left out over the size cap, [names] as the page lists them. */
export function overCapLine(names: readonly string[]): string {
  return `Skipped (over the ${humanSize(64 * 1024 * 1024)} attachment cap): ${names.join(", ")}.`;
}

/** A file's name between the curly double quotes the page's lines name files in. */
const quotedName = (name: string): string => String.fromCharCode(0x201c) + name + String.fromCharCode(0x201d);

/** The done page's line for attached files that are not in the backup, [names] as the page lists them. */
function notAttachedLine(names: readonly string[]): string {
  return fill(BACKUP_FILES_NOT_ATTACHED, names.map(quotedName).join(", "));
}

/**
 * What the done page's polite region says, once, when the file is written: the saved line, then (in the page's order) the
 * line for items this browser can't open, the over-cap line and the not-attached line, each where the page draws it. The
 * page's own words.
 */
export function backupDoneAnnouncement(
  mode: ExportMode,
  done: { readonly filename: string; readonly overCap: readonly NamedFile[]; readonly notAttached: readonly NamedFile[]; readonly unopened?: number },
): string {
  if (mode !== "backup") return `Exported ${done.filename}.`;
  const lines = [`Backup saved as ${done.filename}.`];
  const unopened = done.unopened ?? 0;
  if (unopened > 0) lines.push(unopened === 1 ? BACKUP_UNOPENED_ONE : fill(BACKUP_UNOPENED, String(unopened)));
  if (done.overCap.length > 0) lines.push(overCapLine(done.overCap.map((f) => f.name)));
  if (done.notAttached.length > 0) lines.push(notAttachedLine(done.notAttached.map((f) => f.name)));
  return lines.join(" ");
}

/** How many times a backup is sealed at most, where what may be handed out changed while it was sealed. */
const MAX_SEALS = 3;

/**
 * Export panel (spec 07) — both artifacts are built 100% client-side:
 * - "backup": the encrypted `.andvari` container (§2) — sync first, moment-of-truth
 *   preflight, passphrase with a strength floor, optional attachments under the 64 MiB
 *   cap, verify-before-success, then a Blob download.
 * - "csv": the plaintext migration escape hatch (§1) — by-name loss enumeration and a
 *   plaintext warning gate before the download button enables.
 * Either file is built only after the master password is confirmed for it on this device (export/exportask.ts): each
 * build road starts by spending the ask's yes, which lets one file be built, so every export asks again.
 */
export function ExportPanel({ mode, account, store, policy, onClose, onLock }: Props) {
  // A copy stopped after a jump of the server's counter (vault/restorestop.ts) asks the server nothing: its backup holds
  // the items, never their attached files, which would have to be fetched from the server. Its store syncs nothing (the
  // sync below returns at once), so the panel starts as synced and never says it is syncing.
  const restoredCopy = store.readOnlyCopyReason() === "restored";
  // spec 07: clients MUST sync before snapshotting; offline → proceed with a visible
  // "vault as of last sync <time>" banner (store.lastSyncAt).
  const [syncDone, setSyncDone] = useState(restoredCopy);
  const [syncFailed, setSyncFailed] = useState(false);
  useEffect(() => {
    let cancelled = false;
    (async () => {
      try {
        await store.sync();
      } catch {
        if (!cancelled) setSyncFailed(true);
      } finally {
        if (!cancelled) setSyncDone(true);
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [store]);

  // Advisory identity fingerprint for the §2.4 payload (restore preview).
  const [fingerprint, setFingerprint] = useState("");
  useEffect(() => {
    account.accountId().then(setFingerprint).catch(() => {});
  }, [account]);

  // Per-vault opt-out (shared vaults only; the personal vault always exports).
  const [excluded, setExcluded] = useState<Set<string>>(new Set());
  const [includeAttachments, setIncludeAttachments] = useState(false);
  const withFiles = includeAttachments && !restoredCopy;

  // Recompute the preview whenever the sync lands or toggles change, and whenever the vaults the store's guarded reader
  // lists change (read at each render): a vault the person was removed from while the panel is open (by a sync, or by
  // another tab of this browser) leaves the preview and the file at once.
  const vaultsNow = syncDone ? store.vaults() : [];
  const vaultsKey = JSON.stringify(vaultsNow);
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const allVaults = useMemo(() => vaultsNow, [vaultsKey]);
  const vaultById = useMemo(() => new Map(allVaults.map((v) => [v.vaultId, v] as const)), [allVaults]);
  // The panel lists the items closed; the file is written from items opened through the store's opening point at the
  // moment it is written (wholeItems below), and nothing opened is kept while the panel stays open.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const allItems = useMemo(() => (syncDone ? store.list() : []), [store, syncDone, vaultsKey]);
  const preflight = useMemo(() => buildPreflight(allVaults, allItems), [allVaults, allItems]);
  const includedVaults = useMemo(
    () => allVaults.filter((v) => v.type === "personal" || !excluded.has(v.vaultId)),
    [allVaults, excluded],
  );
  const orderedItems = useMemo(() => orderForExport(allItems, includedVaults), [allItems, includedVaults]);
  // A file goes in only under an item the server binds it to (the item's served list of file ids), each once.
  // Only a file list the server served (or took with this device's own save) binds a file; an unmarked one binds none.
  const attachmentPlan = useMemo(() => planAttachments(orderedItems, undefined, (it) => (it.listServed === true ? (it.attachmentIds ?? []) : [])), [orderedItems]);

  /** What a file may hold at the moment it is written: the chosen items and vaults that the store's guarded reader still
   *  hands out now (a removal can land while a backup fetches its attachments or seals). */
  const handedOutNow = () => {
    const listed = new Set(store.vaults().map((v) => v.vaultId));
    return {
      vaults: includedVaults.filter((v) => listed.has(v.vaultId)),
      items: orderedItems.filter((it) => listed.has(it.vaultId) && store.get(it.itemId) !== undefined),
    };
  };
  /** The whole items of [items] (each still handed out), each opened through the store's opening point for this one
   *  write. An item the store refuses to open (the account's ask locked, or the store closed, during the build) fails
   *  the build: a file is never written without an item it planned. */
  const wholeItems = (items: readonly VaultItem[], yes?: ExportYes): VaultItem[] =>
    items.map((it) => {
      const whole = store.openItem(it.itemId, yes);
      if (whole === undefined) throw new Error("an item planned for the file was not opened");
      return whole;
    });
  /** Whether the account's ask locked since the build began: the build then stops and writes no file. */
  const askLocked = (): boolean => webAskGateOf(store)?.refusing === true;

  const toggleVault = (vaultId: string) =>
    setExcluded((old) => {
      const next = new Set(old);
      if (next.has(vaultId)) next.delete(vaultId);
      else next.add(vaultId);
      return next;
    });

  const [busy, setBusy] = useState(false);
  const [progress, setProgress] = useState("");
  const [err, setErr] = useState("");
  /** The card after a file was written. The files it names are kept with their items, and drawn only while the store's
   *  guarded reader still hands the item out (read at each render): a removal carried out later takes them off. */
  const [done, setDone] = useState<{ filename: string; overCap: NamedFile[]; fetchFailed: NamedFile[]; notAttached: NamedFile[]; fetchLimit: string | null; unopened: number } | null>(null);
  const stillNamed = (files: readonly NamedFile[]): string[] => files.filter((f) => store.get(f.itemId) !== undefined).map((f) => f.name);
  // A lock unmounts this panel: a backup still sealing when it does writes no file.
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  // ---- backup passphrase (spec 07 §2.3) ----
  const [pw, setPw] = useState("");
  const [confirm, setConfirm] = useState("");
  const strength = estimateStrength(pw);
  const nonAscii = /[^\x20-\x7e]/.test(pw);
  // No breach check on this passphrase (security review 2026-10, root cause C): its SHA-1 prefix
  // would go to the vault server, and the tip below suggests the master password for it. The
  // pattern caution is advisory: `passOk` is unchanged, so a pattern-weak passphrase still
  // produces a backup if it clears the floor.
  const advice = passwordAdvice(pw, "backup");
  const passOk = pw.length > 0 && strength >= BACKUP_FLOOR && pw === confirm;

  const runBackup = async (yes: ExportYes) => {
    if (!yes.spend()) return; // leave for this one file, given by the ask
    setBusy(true);
    setErr("");
    // Every file's plain bytes fetched for this run. Each seal is handed its own copy (the sealer zeroes what it seals),
    // and these are zeroed once the run ends, however it ends.
    const fetchedFiles: Uint8Array[] = [];
    try {
      keepAutoLockAlive();
      // 1. Fetch + section attachments one at a time (opt-in; §2.5). A fetch failure
      //    is retried once, then skipped BY NAME — never silently, never fatal.
      const fetchFailed: NamedFile[] = [];
      let fetchLimit: string | null = null;
      const sections: AttachmentSection[] = [];
      const manifest: BackupAttachmentEntry[] = [];
      // The SHA-256 of each file as fetched, beside its manifest entry: the check compares every written part with it.
      const fetchedDigests: Uint8Array[] = [];
      // The files over the cap, with their items.
      const overCap: NamedFile[] = withFiles ? attachmentPlan.overCapEntries.map((e) => ({ itemId: e.item.itemId, name: e.ref.name })) : [];
      // The files the plan left out as another vault's (named on an item the server binds them to no item of): never fetched.
      const notAttached: NamedFile[] = withFiles
        ? attachmentPlan.leftOut.filter((l) => l.reason === "other_vault").map((l) => ({ itemId: l.itemId, name: l.name }))
        : [];
      if (withFiles) {
        for (const planned of attachmentPlan.included) {
          // The item is opened for this one fetch: the file's key is in the whole item only.
          const item = store.openItem(planned.item.itemId, yes);
          if (item === undefined) {
            // Refused while still listed (the ask locked, the store closed): no file is written without it.
            if (store.get(planned.item.itemId) !== undefined || askLocked()) throw new Error("an item planned for the file was not opened");
            continue; // no longer handed out: neither fetched nor written
          }
          const ref = item.doc.attachments?.find((a) => a.id === planned.ref.id) ?? planned.ref;
          setProgress(`Fetching attachment “${ref.name}”…`);
          keepAutoLockAlive();
          let data: Uint8Array | null = null;
          try {
            data = await store.downloadAttachment(item, ref, yes);
          } catch {
            try {
              data = await store.downloadAttachment(item, ref, yes); // retry once
            } catch (e) {
              fetchFailed.push({ itemId: item.itemId, name: ref.name });
              fetchLimit = answerLimitText(e) ?? fetchLimit; // the server stopped answering: said beside the list
            }
          }
          if (!data) continue;
          fetchedFiles.push(data);
          const digest = await sha256(data);
          const fileKey = randomBytes(32); // FRESH key for this file's own section
          manifest.push({
            section: manifest.length + 1,
            attachmentId: ref.id,
            itemId: item.itemId,
            name: ref.name,
            size: data.length,
            fileKey: toB64(fileKey),
          });
          const plain = data;
          // A copy at each call: a second seal must never read the buffer the first one zeroed.
          sections.push({ fileKey, plaintext: () => plain.slice() });
          fetchedDigests.push(digest);
        }
      }

      // 2. §2.4 payload. `undecryptable` = the store's retained sync-time failures
      //    (VK held, decrypt failed — newer formatVersion or corrupt blob), minus any
      //    vault the user deselected above (the Kotlin call sites apply the same
      //    filter) — enumerated so a restore can see what the backup is missing,
      //    never silently omitted. Item formatVersion is informational (spec 07 §3;
      //    restore reseals at its own floor): recorded as the item's ACTUAL stored fv
      //    (VaultItem.formatVersion, captured from the wire at decrypt / the upload at
      //    save) — Kotlin-twin parity with Android's stored-fv recording, correct even
      //    on the fv1 legacy-restore edge where the floor and the stored fv diverge.
      //    What the file holds is what the store's guarded reader hands out at the moment it is sealed, and it is read
      //    again after the seal and its check (a removal can be carried out while either runs): a read that lost a vault
      //    or an item is sealed again from the new read, at most MAX_SEALS times in all. If the last read still differs,
      //    or nothing is left to back up, no file is written and the panel says so.
      let now = handedOutNow();
      let bytes: Uint8Array | null = null;
      let named = { overCap, fetchFailed, notAttached };
      // How many items of the chosen vaults the sealed file lists as not opened here: the done screen says so.
      let unopened = 0;
      for (let seal = 1; bytes === null; seal++) {
        const kept = new Set(now.items.map((it) => it.itemId));
        const keptSections = manifest.map((m, i) => ({ m, s: sections[i]!, digest: fetchedDigests[i]! })).filter((x) => kept.has(x.m.itemId));
        named = {
          overCap: overCap.filter((f) => kept.has(f.itemId)),
          fetchFailed: fetchFailed.filter((f) => kept.has(f.itemId)),
          notAttached: notAttached.filter((f) => kept.has(f.itemId)),
        };
        const payload: BackupPayload = {
          v: 1,
          exportedAt: Date.now(),
          origin: typeof window !== "undefined" ? window.location.origin : "",
          userId: account.userId,
          identityFingerprint: fingerprint,
          vaults: now.vaults.map((v) => ({ vaultId: v.vaultId, type: v.type, name: v.name, role: v.role ?? "" })),
          items: wholeItems(now.items, yes).map((it) => ({
            itemId: it.itemId,
            vaultId: it.vaultId,
            formatVersion: it.formatVersion,
            updatedAt: it.updatedAt,
            doc: it.doc,
          })),
          attachments: keptSections.map((x, i) => ({ ...x.m, section: i + 1 })),
          skipped: {
            undecryptable: store.undecryptable().filter((u) => !excluded.has(u.vaultId)),
            attachmentsOverCap: named.overCap.map((f) => f.name),
            attachmentFetchFailed: named.fetchFailed.map((f) => f.name),
          },
        };
        unopened = payload.skipped.undecryptable.length;

        // 3. Build (spec 01 §1 production KDF params — the live policy's, window-checked
        //    by backupKdfParams — fresh salt + fileId).
        setProgress("Sealing backup…");
        keepAutoLockAlive();
        const parts = await buildBackup(pw, crypto.randomUUID(), randomBytes(16), backupKdfParams(policy), payload, keptSections.map((x) => x.s));
        const sealed = concat(...parts);

        // 4. Verify BEFORE declaring success (§2.6): re-open the exact output bytes and
        //    check every attachment section's final tag, single pass.
        setProgress("Verifying…");
        keepAutoLockAlive();
        const opened = await openBackup(pw, sealed);
        // Every file part must be the file as it was fetched, by its length and its SHA-256: a part that is not (zeros, a
        // changed byte, one short or one more) fails the check, and no file is written and no seal follows.
        if (opened.payload.attachments.length !== keptSections.length) throw new Error("the backup does not hold every file it was handed");
        for (const [i, entry] of opened.payload.attachments.entries()) {
          const want = keptSections[i]!;
          const part = opened.readAttachment(entry);
          try {
            const same = entry.attachmentId === want.m.attachmentId && part.length === want.m.size && ctEquals(await sha256(part), want.digest);
            if (!same) throw new Error("a file part of the backup is not the file that was fetched");
          } finally {
            part.fill(0);
          }
        }
        // The restore's own check of how the files are laid out: a file a restore would not take is never said saved.
        if (arrangementProblem(opened.payload, opened.attachmentSectionCount) !== null) throw new Error("the backup's files are not laid out as a restore takes them");

        // A lock during the seal or the check (the panel unmounted, the store closed) writes no file.
        if (!mounted.current || store.isClosed()) return;
        if (askLocked()) throw new Error("the account's ask locked during the build");
        const again = handedOutNow();
        const stillThere = new Set(again.items.map((it) => it.itemId));
        const vaultsThere = new Set(again.vaults.map((v) => v.vaultId));
        const lost = now.items.some((it) => !stillThere.has(it.itemId)) || now.vaults.some((v) => !vaultsThere.has(v.vaultId));
        if (!lost) bytes = sealed;
        else if (seal >= MAX_SEALS || again.items.length === 0) {
          setErr(BACKUP_NOT_MADE_CHANGED);
          return;
        } else now = again;
      }

      // 5. Only now hand the file to the browser (a lock anywhere above aborts with
      //    no partial file — nothing has left memory yet).
      const filename = exportFilename("backup");
      downloadBlob([bytes as BlobPart], "application/octet-stream", filename);
      writeLastExportAt(account.userId, Date.now());
      setDone({ filename, overCap: named.overCap, fetchFailed: named.fetchFailed, notAttached: named.notAttached, fetchLimit, unopened });
      setPw("");
      setConfirm("");
    } catch {
      setErr("Backup failed — no file was saved. Nothing about your vault changed; try again.");
    } finally {
      yes.end(); // the store opens nothing more for this build
      for (const b of fetchedFiles) b.fill(0);
      setBusy(false);
      setProgress("");
    }
  };

  // ---- CSV (spec 07 §1) ----
  // The warnings read every written cell inside the store, before the export's ask: only the names, the columns and
  // the counts the warnings list come back, never a cell's text.
  const warnings = useMemo(() => (mode === "csv" ? store.csvFormulaCheck(orderedItems.map((it) => it.itemId)) : csvWarnings([])), [store, mode, orderedItems]);
  const [plaintextAck, setPlaintextAck] = useState(false);
  // A14 (F6): the cells the user acknowledged, exactly as shown. A vault re-included afterwards
  // brings new cells, and formulaAckSatisfied then asks again.
  const [formulaAcked, setFormulaAcked] = useState<FormulaCell[] | null>(null);
  const loginCount = orderedItems.filter((it) => it.doc.type === "login").length;
  const downloadAllowed = csvDownloadAllowed({ plaintextAck, loginCount, cells: warnings.formulaCells, formulaAcked });

  const runCsv = (yes: ExportYes) => {
    if (!yes.spend()) return; // leave for this one file, given by the ask
    try {
      if (!downloadAllowed) return; // the button's gate, re-checked where the file is written
      setErr("");
      keepAutoLockAlive();
      // Every cell is written verbatim, formula characters included. A CSV export is input for
      // another password manager, and a ' prefix would corrupt a real password that starts with
      // = + - or @ there; the acknowledged warning above is the control instead.
      const docs = wholeItems(handedOutNow().items, yes).map((it) => it.doc);
      // The vault may have changed since the warnings were drawn: the gate is checked again on the cells written, and a
      // file it refuses is not built.
      if (!csvDownloadAllowed({ plaintextAck, loginCount, cells: csvWarnings(docs).formulaCells, formulaAcked })) throw new Error("the written cells were not acknowledged");
      const csv = writeCsv(docs);
      const filename = exportFilename("csv");
      // UTF-8, no BOM (spec 07 §1) — encode explicitly rather than trusting Blob string handling.
      downloadBlob([utf8(csv) as BlobPart], "text/csv", filename);
      writeLastExportAt(account.userId, Date.now());
      setDone({ filename, overCap: [], fetchFailed: [], notAttached: [], fetchLimit: null, unopened: 0 });
    } catch {
      setErr("Export failed — no file was saved.");
    } finally {
      yes.end(); // the store opens nothing more for this build
    }
  };

  // ---- the ask before the file is built ----
  // A press asks; only a correct master password, checked on this device, builds the file, and each yes builds one. A
  // cancel or a wrong answer builds nothing. The wrong answers are counted per unlocked session, beside its store.
  const [asking, setAsking] = useState<ExportMode | null>(null);
  const builds = useRef<Record<ExportMode, (yes: ExportYes) => unknown>>({ backup: runBackup, csv: runCsv });
  builds.current = { backup: runBackup, csv: runCsv };
  const answerAsk = async (given: string): Promise<AskAnswer | "unchecked"> => {
    const which = asking;
    const out = await answerExportAsk(account, store, given, () => onLock(EXPORT_ASK_LOCK_REASON));
    if (out.kind === "yes") {
      setAsking(null);
      if (which !== null && mounted.current) void builds.current[which](out.yes);
      return "ok";
    }
    // A session that cannot check a password builds nothing and counts nothing: the ask stays, and says so.
    if (out.kind === "unchecked") return "unchecked";
    return "wrong";
  };

  const title = mode === "backup" ? "Back up vault" : "Export for another password manager";
  // Read from the result as it was written, so a later removal on the page never makes the region say it again.
  const announced = done ? backupDoneAnnouncement(mode, done) : "";

  return (
    <div className="sheet">
      {/* BL-1: the export result replaces the whole form, so its "saved" info would mount
          already-populated (silent) — announce it from this persistent region instead. */}
      <Announcer text={announced} />
      <BackLink label="Back to vault" onClick={onClose} disabled={busy} />
      <h2 style={{ marginTop: 12 }}>{title}</h2>
      <div className="muted" style={{ marginBottom: 18 }}>
        {mode === "backup"
          ? "An encrypted file holding every item you can read · built entirely on this device"
          : "A plaintext CSV other password managers can import · built entirely on this device"}
      </div>

      {!syncDone ? (
        <p className="muted"><Busy>Syncing your vault…</Busy></p>
      ) : done ? (
        <>
          <div className="msg info" style={{ display: "block" }}>
            {mode === "backup" ? (
              <>
                <strong>Backup saved as “{done.filename}”.</strong> It opens only with the passphrase
                you just chose — if you later change your master password, this file still uses
                today's passphrase. Store it somewhere safe (and separate from the passphrase).
              </>
            ) : (
              <>
                <strong>Exported “{done.filename}”.</strong> That file holds every password in
                plaintext — after the other password manager imports it, delete it and empty
                your trash.
              </>
            )}
          </div>
          {done.unopened > 0 && (
            <div className="msg info" style={{ display: "block" }}>
              {done.unopened === 1 ? BACKUP_UNOPENED_ONE : fill(BACKUP_UNOPENED, String(done.unopened))}
            </div>
          )}
          {stillNamed(done.overCap).length > 0 && (
            <div className="msg info" style={{ display: "block" }}>
              {overCapLine(stillNamed(done.overCap))}
            </div>
          )}
          {stillNamed(done.fetchFailed).length > 0 && (
            <div className="msg err" style={{ display: "block" }} role="alert">
              Could not fetch (skipped after a retry): {stillNamed(done.fetchFailed).join(", ")}. The items
              themselves are in the backup; only these attachment files are missing.
              {done.fetchLimit !== null && <> {done.fetchLimit}</>}
            </div>
          )}
          {stillNamed(done.notAttached).length > 0 && (
            <div className="msg info" style={{ display: "block" }}>
              {notAttachedLine(stillNamed(done.notAttached))}
            </div>
          )}
          <div className="actions">
            <button type="button" className="primary" onClick={onClose}>Done</button>
          </div>
        </>
      ) : (
        <>
          {syncFailed && (
            <div className="msg info" style={{ display: "block" }}>
              You appear to be offline — this file will reflect your vault as of the last sync
              ({store.lastSyncAt ? fmtDate(store.lastSyncAt) : "unknown"}).
            </div>
          )}

          {/* Moment-of-truth preflight: per-vault counts, shared vaults on by default. */}
          <div className="field">
            {/* Audit F10: heads the per-vault checkbox rows below — a heading, not a label
                for any one of them (each row carries its own). */}
            <div className="field-head">What gets exported</div>
            {preflight.map((v) => (
              <div className="attach-row" key={v.vaultId}>
                {v.type === "personal" ? (
                  <span className="attach-name two-line export-vault">
                    <span className="attach-title">{vaultLabel(vaultById.get(v.vaultId) ?? v, allVaults)}</span>
                    <span className="attach-sub muted">{ownerLine(ownerOf(store, v))}</span>
                  </span>
                ) : (
                  <label className="check attach-name" style={{ margin: 0, alignItems: "center" }}>
                    <input type="checkbox" checked={!excluded.has(v.vaultId)} onChange={() => toggleVault(v.vaultId)} disabled={busy} />
                    {/* The marker first and the name cleaned and told apart from look-alikes, as in the vault pickers:
                        a look-alike could otherwise leave the real vault out of the backup unseen. Its owner goes on the
                        line under it, never cut short (the verified log and this browser's contacts only). */}
                    <span className="attach-name two-line export-vault">
                      <span className="attach-title"><span className="muted">{VAULT_OPTION_SHARED}</span> {vaultLabel(vaultById.get(v.vaultId) ?? v, allVaults)}</span>
                      <span className="attach-sub muted">{ownerLine(ownerOf(store, v))}</span>
                    </span>
                  </label>
                )}
                <span className="muted">{v.itemCount} {v.itemCount === 1 ? "item" : "items"}</span>
              </div>
            ))}
            {preflight.some((v) => v.type !== "personal") && (
              <p className="muted" style={{ marginBottom: 0 }}>
                Exporting is private — other members and the server are not notified.
              </p>
            )}
          </div>

          {mode === "backup" ? (
            <>
              {!restoredCopy && (
                <div className="field">
                  <label className="check" style={{ margin: 0 }}>
                    <input type="checkbox" checked={includeAttachments} onChange={(e) => setIncludeAttachments(e.target.checked)} disabled={busy} />
                    Include attachment files ({attachmentPlan.included.length}, {humanSize(attachmentPlan.totalBytes)})
                  </label>
                  {includeAttachments && attachmentPlan.overCap.length > 0 && (
                    <p className="muted" style={{ marginBottom: 0 }}>
                      Over the {humanSize(64 * 1024 * 1024)} total cap, skipped: {attachmentPlan.overCap.join(", ")}.
                    </p>
                  )}
                </div>
              )}

              <Field
                label="Backup passphrase"
                hint={
                  <>
                    {/* F31: the bar is the affirmative treatment on this surface, so it drops out
                        of green whenever there is a caution to read — a green bar over the
                        pattern warning is the contradiction the pattern split introduced. Only
                        for a passphrase that CLEARS the floor: below it the bar is already red,
                        and gold would be a promotion. */}
                    {pw && <StrengthBar password={pw} caution={advice.meetsFloor && !advice.affirmed} />}
                    {pw && strength < BACKUP_FLOOR && <span className="muted" style={{ color: "var(--danger)" }}>too weak — this passphrase is all that protects the file</span>}
                    {pw && <PasswordCautions advice={advice} />}
                    {nonAscii && (
                      <span className="muted">
                        Contains non-ASCII characters — they are taken exactly as typed, so make sure you
                        can retype them on a future keyboard.
                      </span>
                    )}
                  </>
                }
              >
                <input type="password" className="mono" autoComplete="new-password" value={pw} onChange={(e) => setPw(e.target.value)} disabled={busy} />
              </Field>
              <Field
                label="Confirm passphrase"
                hint={confirm && confirm !== pw ? <span className="muted" style={{ color: "var(--danger)" }}>passphrases don't match</span> : undefined}
              >
                <input type="password" className="mono" autoComplete="new-password" value={confirm} onChange={(e) => setConfirm(e.target.value)} disabled={busy} />
              </Field>
              <p className="muted">
                Tip: your master password is a fine choice — the backup is then exactly as protected
                as your vault. A different passphrase belongs on your printed recovery sheet.
              </p>

              {err && <Msg kind="err">{err}</Msg>}
              {busy && progress && <p className="muted">{progress}</p>}
              <div className="actions">
                <button type="button" className="primary" disabled={busy || !passOk} onClick={() => setAsking("backup")}>
                  {busy ? "Working…" : "Create encrypted backup"}
                </button>
                <div className="spacer" />
                <button type="button" className="ghost" onClick={onClose} disabled={busy}>Cancel</button>
              </div>
            </>
          ) : (
            <>
              {/* §1 loss enumeration — by item NAME, never by count. */}
              {warnings.noteItems.length > 0 && (
                <div className="msg info" style={{ display: "block" }}>
                  Secure notes are not part of the CSV format and will be left out: {warnings.noteItems.join(", ")}.
                </div>
              )}
              {warnings.cardItems.length > 0 && (
                <div className="msg info" style={{ display: "block" }}>
                  Cards can't be represented in a CSV and will be left out: {warnings.cardItems.join(", ")}.
                  Back up the vault (.andvari) to include them.
                </div>
              )}
              {warnings.withAttachments.length > 0 && (
                <div className="msg info" style={{ display: "block" }}>
                  Attachments cannot be represented in a CSV — these items export without their files: {warnings.withAttachments.join(", ")}.
                </div>
              )}
              {warnings.extraUris.length > 0 && (
                <div className="msg info" style={{ display: "block" }}>
                  Only the first website is kept — extra websites are dropped from: {warnings.extraUris.join(", ")}.
                </div>
              )}
              {warnings.emptyUsernameAndPassword.length > 0 && (
                <div className="msg info" style={{ display: "block" }}>
                  These have no username or password — they are written, but most importers (including
                  andvari's) skip them: {warnings.emptyUsernameAndPassword.join(", ")}.
                </div>
              )}
              {/* Audit F08, the sixth bucket: the writer deliberately does NOT mangle a leading
                  =+-@ (that would corrupt real secrets, in any column), and this warning is the
                  compensating control that bargain assumes exists. A14 (F6): it names each CELL
                  ("Password of “…”" — our field label first, the attacker-chosen item name quoted
                  on one line after it) and it is a required acknowledgement, like the plaintext
                  checkbox: Download stays disabled until it is ticked for exactly these cells. */}
              {warnings.formulaCells.length > 0 && (
                <div className="msg info" style={{ display: "block" }}>
                  {CSV_FORMULA_WARNING}
                  <ul>
                    {warnings.formulaCells.map((cell, i) => <li key={i}>{formulaCellLabel(cell)}</li>)}
                  </ul>
                  <label className="check" style={{ margin: 0 }}>
                    <input
                      type="checkbox"
                      checked={formulaAckSatisfied(warnings.formulaCells, formulaAcked) && warnings.formulaCells.length > 0}
                      onChange={(e) => setFormulaAcked(e.target.checked ? warnings.formulaCells : null)}
                    />
                    {CSV_FORMULA_ACK}
                  </label>
                </div>
              )}
              <div className="msg info" style={{ display: "block" }}>
                Re-importing this file later collapses exact duplicates into one login.
              </div>

              {/* The spec 06 plaintext warning gates the download button. */}
              <div className="msg info" style={{ display: "block" }}>
                <strong>⚠ This file will hold every password in plaintext.</strong> Nothing about it
                is uploaded — it is written here in your browser. Import it into the other password
                manager right away, then delete it and empty your trash.
              </div>
              <div className="field">
                <label className="check" style={{ margin: 0 }}>
                  <input type="checkbox" checked={plaintextAck} onChange={(e) => setPlaintextAck(e.target.checked)} />
                  I understand this file is unencrypted
                </label>
              </div>

              {err && <Msg kind="err">{err}</Msg>}
              <div className="actions">
                <button type="button" className="primary" disabled={!downloadAllowed} onClick={() => setAsking("csv")}>
                  Download {loginCount} {loginCount === 1 ? "login" : "logins"} as CSV
                </button>
                <div className="spacer" />
                <button type="button" className="ghost" onClick={onClose}>Cancel</button>
              </div>
            </>
          )}
        </>
      )}
      {asking !== null && (
        <AskDialog
          key={asking}
          title={ASK_TITLE_EXPORT}
          line={null}
          waitUntil={null}
          answer={answerAsk}
          uncheckedLine={EXPORT_ASK_UNCHECKED}
          waitAfter={() => null}
          cancel={() => setAsking(null)}
          onAnswered={() => {}}
        />
      )}
    </div>
  );
}

/**
 * Export must count as user activity for the spec 01 §8 auto-lock (spec 07 §2.6).
 * useAutoLock exposes no imperative handle — its ONLY activity signal is a
 * capture-phase pointerdown/keydown/touchstart listener on window — so the hands-off
 * phases here (Argon2id, attachment fetches, verify) dispatch a synthetic pointerdown
 * through that same listener (script-created events are untrusted, isTrusted=false,
 * but DOM listeners still run). Independently, the flow is abort-safe: everything is
 * assembled in memory and the Blob download is the LAST step, so a lock mid-export
 * unmounts the panel and leaves no partial file (§2.6's other allowed behavior).
 */
function keepAutoLockAlive(): void {
  if (typeof window !== "undefined") window.dispatchEvent(new Event("pointerdown"));
}

/** One-shot object-URL download — the AttachmentList pattern. */
function downloadBlob(parts: BlobPart[], type: string, filename: string): void {
  const url = URL.createObjectURL(new Blob(parts, { type }));
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}

/** Mirror of Vault.tsx's StrengthBar (kept local — importing it back from Vault.tsx
 *  would create a Vault ⇄ ExportPanel import cycle).
 *
 *  `caution` (F31) holds the fill back from the affirmative green while an advisory is showing:
 *  the score can legitimately reach 3–4 on a passphrase the panel is simultaneously cautioning
 *  about, and the bar is what a user reads first. Width still tracks the honest score. */
function StrengthBar({ password, caution = false }: { password: string; caution?: boolean }) {
  const score = estimateStrength(password);
  const colors = ["var(--danger)", "var(--danger)", "var(--gold)", "var(--ok)", "var(--ok)"];
  return (
    <div className="strength">
      <span style={{ width: `${(score + 1) * 20}%`, background: caution ? "var(--gold)" : colors[score] }} />
    </div>
  );
}
