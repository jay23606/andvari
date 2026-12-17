import { useCallback, useEffect, useMemo, useState } from "react";
import { ApiClient } from "../api/client";
import { hibpCountInRange, hibpPrefix, hibpSha1UpperHex } from "../crypto/hibp";
import { type ItemMarks, hasTotp } from "../vault/itemclosed";
import type { VaultItem, VaultStore } from "../vault/store";
import { boundVault } from "../vault/itemhome";
import { duplicateClusters, planDismiss, planKeep, type DuplicateCluster, type RoleFor } from "./duplicates";
import { Announcer, Msg } from "./Msg";
import { ago } from "./format";
import { clampClipboardClearSeconds } from "./policyclamp";
import { safeSiteHref } from "./safeurl";
import { Staleness, useListedNow } from "./Staleness";
import { stalenessRows, stalenessSummary } from "./staleness";
import { Empty } from "./Empty";
import { STRENGTH_LABELS, estimateStrength } from "./strength";
import { ViewHeader } from "./ViewHeader";

/**
 * The breach-scan verdict sentences, exported so health-rows.test.ts can pin them byte-equal
 * against the Android twin (AndvariViewModel.scanBreaches).
 *
 * H74: the failure sentence used to name "the HIBP relay" — an internal the household cannot
 * act on and that the copy canon's no-internals rule forbids. The phone has said "the service"
 * since its twin was written; web is the reference client and was the one carrying the jargon.
 * H73: the incomplete sentence is the phone's, word for word, including the curly quotes around
 * the em dash the skipped rows render.
 */
export const BREACH_SCAN_FAILED = "Breach scan failed — the service is unavailable. Partial results were discarded.";
export const BREACH_SCAN_INCOMPLETE = "Breach scan incomplete — some passwords couldn't be checked and show “—”. Rescan to cover them.";

interface Props {
  /** Vault's live items state (refreshed after every sync/pull) — NOT a store snapshot. */
  items: VaultItem[];
  client: ApiClient;
  /** CR-08: keys the in-session breach cache per-account so a shared browser never cross-contaminates. */
  userId: string;
  /** Jump to an item; `generate` (H117) opens its editor with a fresh password — the Staleness
   *  run's post-"Wrong password" offer, threaded through to Vault.goToItem. */
  onOpenItem: (itemId: string, opts?: { generate?: boolean }) => void;
  /** Duplicate merge (2026-08-12): the guided merge writes through the store… */
  store: VaultStore;
  /** …and this is Vault's refresh() — re-derives `items` after the merge lands (TrashView's
   *  onRestored convention), which is what makes the merged cluster disappear from the list. */
  onChanged: () => void;
  /** The server-declared clipboard window, passed to the verification run's copy buttons. The
   *  CLAMP lives in useCopy (§2.3 B1-1), so an out-of-range policy value cannot pin a secret —
   *  and it is applied again at the pass-through below, so the flash's displayed "clears in Ns"
   *  can never promise a window the timer will not honor. */
  clipboardClearSeconds?: number;
  /** Usage lookup (spec 02 §8.2); absent renders "—", which is NOT "never used". */
  lastUsedAt?: (itemId: string) => number | undefined;
  /** Report that the user actually used a login (a copied password, a site opened to sign in). */
  onUsed?: (itemId: string) => void;
  /** The login whose writes are held now (the generate offer saves its new password), for the greyed buttons; null: none. */
  writesWaitOn?: string | null;
  /** Whether the writes of [itemId] are held now, read at the press: its Merge, Keep and Move to Deleted items do nothing. */
  writesHeld?: (itemId: string) => boolean;
}

/** No writes held: the default where the page gives none. */
const NONE_HELD = (): boolean => false;

interface Row {
  itemId: string;
  name: string;
  password: string;
  strength: number;
  reused: number; // other items sharing this password
  hasTotp: boolean;
  /** The item's rev at derivation — the breach cache's staleness key (see breachVerdict). */
  rev: number;
}

/** A breach-scan verdict: the count the scan found for the password the item held at `rev`. */
export interface BreachEntry {
  count: number;
  rev: number;
}

/**
 * H26 (audit 2026-09-13; G35's other half): the breach cache is keyed by the stable itemId while
 * the thing it describes is the PASSWORD. G35 closed the added-since-scan case (absent key → "—",
 * never a false "none"); this closes the changed-since-scan case, which had no guard because the
 * key is present. Each entry now carries the item's rev at scan time, and a verdict is only
 * reported while the live item still sits at that rev: a rotated Netflix password no longer keeps
 * showing the old red count (first hypothesis: "my change didn't save"), and — worse — a green
 * "none" no longer survives an edit to a breached password typed by hand. Any edit bumps rev, so
 * a rename also blanks the verdict; that is the conservative side (an unscanned "—", never a
 * false "none"), exactly the rule G35 applied to absent keys. Returns undefined for "unscanned".
 * Pure so health-rows.test.ts pins it; the Android twin applies the same rev rule.
 */
export function breachVerdict(byItem: Map<string, BreachEntry> | null, row: { itemId: string; rev: number }): number | undefined {
  const e = byItem?.get(row.itemId);
  if (!e || e.rev !== row.rev) return undefined;
  return e.count;
}

/** The "Unchecked" tile's tone: a login not yet checked is not at fault, so a count above nought
 *  carries no tone (the tile's quiet default), and nought is good. */
export function uncheckedTileTone(unchecked: number): "good" | undefined {
  return unchecked > 0 ? undefined : "good";
}

/** bug-web--1: rows derive from Vault's `items` prop, whose identity changes on every applied
 *  sync — the old `store` prop never changed identity, so a memo keyed on it computed once per
 *  mount and the WS dirty-bell's live updates froze the whole view until a navigate-away.
 *  Exported pure so health-rows.test.ts pins the strength/reuse/TOTP derivation. */
export function healthRows(items: VaultItem[], marks?: ReadonlyMap<string, ItemMarks>): Row[] {
  // With [marks] (the store's closed items) a password is compared by its keyed mark and scored by the strength worked
  // out while its item was open; without them, from whole documents.
  const pwOf = (it: VaultItem): string => (marks ? (marks.get(it.itemId)?.pw ?? "") : (it.doc.login?.password ?? ""));
  const logins = items.filter((it) => it.doc.type === "login" && pwOf(it) !== "");
  const byPassword = new Map<string, number>();
  for (const it of logins) {
    const pw = pwOf(it);
    byPassword.set(pw, (byPassword.get(pw) ?? 0) + 1);
  }
  return logins.map((it) => {
    const pw = pwOf(it);
    return {
      itemId: it.itemId,
      name: it.doc.name || "(untitled)",
      password: pw,
      strength: marks ? (marks.get(it.itemId)?.strength ?? 0) : estimateStrength(pw),
      reused: (byPassword.get(pw) ?? 1) - 1,
      hasTotp: hasTotp(it.doc),
      rev: it.rev,
    };
  });
}

/** The duplicate check grew past a screenful and buried the per-item
 *  table below it, so the view is split in two — the tiles stay as the always-visible summary and
 *  everything below them belongs to one switchable half (Admin's tabs idiom). */
type HealthTab = "passwords" | "duplicates" | "staleness";

/** Vault-wide password health: strength, reuse, duplicates, and (on demand) HIBP breach exposure. */
export function Health({ items: given, client, userId, onOpenItem, store, onChanged, clipboardClearSeconds, lastUsedAt, onUsed, writesWaitOn = null, writesHeld = NONE_HELD }: Props) {
  // Read through the store's guarded reader at each render (useListedNow), whatever re-renders this view.
  const items = useListedNow(store, given);
  const [tab, setTab] = useState<HealthTab>("passwords");
  // The store keeps items closed: reuse, strength and duplicates are read from its keyed marks, made after each change.
  // The first render starts from the marks the store has already made (the vault screen makes them after each change).
  const [marks, setMarks] = useState<ReadonlyMap<string, ItemMarks>>(() => store.itemMarksMade());
  useEffect(() => {
    let live = true;
    store.itemMarks().then(
      (m) => { if (live) setMarks(m); },
      () => {},
    );
    return () => {
      live = false;
    };
  }, [store, items]);
  const rows = useMemo<Row[]>(() => healthRows(items, marks), [items, marks]);
  // audit F03: duplicates cluster ACROSS vaults (the app mints cross-vault twins itself), so the
  // checker needs vault identity — names for the row badges and the confirm sentence, and the
  // role that decides whether a merge may write at all. Same source as Vault's row badge
  // (store.vaults()), recomputed with `items` per that view's memo idiom.
  // bug-web--1 (kept): keyed on `items` ONLY — the store's identity never changes for the mount,
  // so listing it would be the identity-stable dependency that froze this view once already.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const vaultsInfo = useMemo(() => store.vaults(), [items]);
  const vaultNameById = useMemo(() => new Map(vaultsInfo.map((v) => [v.vaultId, v.name])), [vaultsInfo]);
  const roleFor = useCallback(
    (vaultId: string) => vaultsInfo.find((v) => v.vaultId === vaultId)?.role ?? null,
    [vaultsInfo],
  );
  const dupes = useMemo<DuplicateCluster[]>(() => duplicateClusters(items, roleFor, marks), [items, roleFor, marks]);
  // Tiles derive from the SAME rows the Staleness tab shows (snoozed excluded, as there), so a
  // tile can never disagree with the list under it.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const staleRows = useMemo(() => stalenessRows(items, { lastUsedAt }), [items, lastUsedAt]);
  const staleSummary = stalenessSummary(staleRows);

  // itemId → {breach count, rev at scan}, filled by a scan and cached ON-DEVICE (by itemId — never
  // the plaintext password, which is only the scan's lookup key) so it survives navigating away
  // from Health. Loaded from the cache on mount → the button reads "Rescan" and the column shows
  // last results — for items still at the rev the scan saw (breachVerdict, H26).
  const [breachByItem, setBreachByItem] = useState<Map<string, BreachEntry> | null>(() => loadBreachCache(userId));
  const [scanning, setScanning] = useState(false);
  const [progress, setProgress] = useState({ done: 0, total: 0 });
  const [scanErr, setScanErr] = useState("");
  const [scanMsg, setScanMsg] = useState("");
  // H73: some ranges failed, so the verdicts we DO have are real but the zero is not a clean
  // bill — the Breached tile goes neutral rather than green. Session-scoped like the Android
  // twin's UiState flag: a reload that re-reads the cache is back to "as far as we know".
  const [scanIncomplete, setScanIncomplete] = useState(false);

  const scan = async () => {
    setScanning(true);
    setScanErr("");
    setScanMsg("");
    try {
      // k-anonymity (spec 03 §8): hash every UNIQUE password, fetch each 5-hex
      // prefix range once, then map suffix counts back — sequential, gentle on the relay.
      // Rows carry a password's keyed mark: each is opened once, through the store's opening point, to be hashed.
      const unique = [...new Set(rows.map((r) => r.password))];
      const hashes = new Map<string, string>(); // password mark → sha1 upper hex
      for (const pw of unique) {
        const plain = rows.flatMap((r) => (r.password === pw ? [store.openItem(r.itemId)?.doc.login?.password ?? ""] : [])).find((p) => p !== "");
        if (plain !== undefined) hashes.set(pw, await hibpSha1UpperHex(plain));
      }
      const byPrefix = new Map<string, string[]>(); // prefix → passwords
      for (const [pw, hash] of hashes) {
        const p = hibpPrefix(hash);
        byPrefix.set(p, [...(byPrefix.get(p) ?? []), pw]);
      }
      setProgress({ done: 0, total: byPrefix.size });
      const result = new Map<string, number>();
      let done = 0;
      let failedRanges = 0;
      // A removal can land while the scan runs: a range is asked for only while one of its passwords belongs to an item
      // the store's guarded reader still hands out, and the verdicts kept are only those of such items.
      const itemsOf = new Map<string, string[]>(); // password → item ids
      for (const r of rows) itemsOf.set(r.password, [...(itemsOf.get(r.password) ?? []), r.itemId]);
      const handedOut = (pw: string) => (itemsOf.get(pw) ?? []).some((id) => store.get(id) !== undefined);
      for (const [prefix, all] of byPrefix) {
        const passwords = all.filter(handedOut);
        if (passwords.length === 0) {
          setProgress({ done: ++done, total: byPrefix.size });
          continue;
        }
        // H73: FAIL OPEN, PER RANGE — the Android twin's rule (AndvariViewModel.scanBreaches).
        // A vault of a few hundred distinct passwords is a few hundred sequential relay round
        // trips, so one transient failure late in the run used to throw away every verdict the
        // scan had already earned; on a flaky relay a large vault could never finish a scan on
        // web while the phone finished it, and the two clients then disagreed about the same
        // vault. A failed range now leaves ITS passwords out of the map, which the column
        // already renders as "—" (unscanned), rather than scoring them 0 — "couldn't check" and
        // "clean" are different statements and only one of them would be true.
        let body: string | null = null;
        try {
          body = await client.hibpRange(prefix);
        } catch {
          body = null;
        }
        if (body === null) failedRanges++;
        else for (const pw of passwords) result.set(pw, hibpCountInRange(body, hashes.get(pw)!));
        setProgress({ done: ++done, total: byPrefix.size });
      }
      if (failedRanges === byPrefix.size) {
        // EVERY range failed — that is no scan at all, not an empty result. Keep the previous
        // breachByItem exactly as it was (publishing an empty non-null map would flip the tile
        // to a good-tone "Breached 0" while fully offline) and say so. Android's twin branch.
        setScanErr(BREACH_SCAN_FAILED);
        return;
      }
      // Persist + display keyed by itemId — never the plaintext password (the scan's lookup key)
      // — with the rev the verdict was computed against (H26: a later edit invalidates it).
      // Rows whose range failed are ABSENT (not 0), so breachVerdict returns undefined for them
      // and the cell renders the same "—" an added-since-scan item gets.
      const byItem = new Map<string, BreachEntry>(
        rows.filter((r) => result.has(r.password)).filter((r) => store.get(r.itemId) !== undefined).map((r) => [r.itemId, { count: result.get(r.password)!, rev: r.rev }]),
      );
      setBreachByItem(byItem);
      setScanIncomplete(failedRanges > 0);
      saveBreachCache(userId, byItem);
      const found = [...byItem.values()].filter((e) => e.count > 0).length;
      setScanMsg(
        failedRanges > 0
          ? BREACH_SCAN_INCOMPLETE
          : `Breach scan finished — ${found} login${found === 1 ? "" : "s"} found in known breaches.`,
      );
    } catch {
      setScanErr(BREACH_SCAN_FAILED);
    } finally {
      setScanning(false);
    }
  };

  const weak = rows.filter((r) => r.strength <= 1).length;
  const reused = rows.filter((r) => r.reused > 0).length;
  // The tile counts only CURRENT verdicts (H26): an item edited since the scan is unscanned, so
  // it can neither hold the tile red on a rotated password nor hide behind a stale green.
  const breached = breachByItem ? rows.filter((r) => (breachVerdict(breachByItem, r) ?? 0) > 0).length : null;
  // Highest breach count first, then alphabetical; unscanned/no-breach items tie at 0.
  const sorted = useMemo(() => {
    const n = (r: Row) => breachVerdict(breachByItem, r) ?? 0;
    return [...rows].sort((a, b) => n(b) - n(a) || a.name.localeCompare(b.name));
  }, [rows, breachByItem]);

  return (
    <div>
      <ViewHeader
        title="Vault health"
        actions={
          <button className="ghost" onClick={scan} disabled={scanning || rows.length === 0}>
            {scanning ? `Scanning… ${progress.done}/${progress.total}` : breachByItem ? "Rescan for breaches" : "Scan for breaches"}
          </button>
        }
      />
      {scanErr && <Msg kind="err">{scanErr}</Msg>}
      {/* BL-1 (audit F12 class): scan completion is ASYNC info — the button label flip and the
          Breached tile are silent to AT. Unconditional persistent region, the merge-outcome
          contract below; failures already speak through role="alert" above. */}
      <Announcer text={scanMsg} />

      <div className="tiles">
        <Tile label="Logins" value={String(rows.length)} />
        <Tile label="Weak" value={String(weak)} tone={weak > 0 ? "bad" : "good"} />
        <Tile label="Reused" value={String(reused)} tone={reused > 0 ? "bad" : "good"} />
        {/* H73: an INCOMPLETE scan's findings are real (bad tone), but its zero is "no verdict"
            (neutral) — the same statement the skipped rows' "—" makes, never a good-tone clean
            bill. Android's HealthTiles makes exactly this distinction. */}
        <Tile label="Breached" value={breached === null ? "—" : String(breached)} tone={breached === null || (breached === 0 && scanIncomplete) ? undefined : breached > 0 ? "bad" : "good"} hint={breached === null ? "run a scan" : undefined} />
        {/* Active clusters only — an acknowledged "not duplicates" must not keep the tile red. */}
        <Tile label="Duplicates" value={String(dupes.filter((d) => !d.dismissed).length)} tone={dupes.some((d) => !d.dismissed) ? "bad" : "good"} />
        <Tile label="Unchecked" value={String(staleSummary.unchecked)} tone={uncheckedTileTone(staleSummary.unchecked)} />
        <Tile label="Failing" value={String(staleSummary.failing)} tone={staleSummary.failing > 0 ? "bad" : "good"} />
      </div>

      <div className="tabs" role="group" aria-label="Health view">
        <button type="button" className={tab === "passwords" ? "active" : ""} aria-pressed={tab === "passwords"} onClick={() => setTab("passwords")}>
          Passwords
        </button>
        <button type="button" className={tab === "duplicates" ? "active" : ""} aria-pressed={tab === "duplicates"} onClick={() => setTab("duplicates")}>
          Duplicates
        </button>
        <button type="button" className={tab === "staleness" ? "active" : ""} aria-pressed={tab === "staleness"} onClick={() => setTab("staleness")}>
          Staleness
        </button>
      </div>

      {tab === "staleness" ? (
        <Staleness
          items={items}
          roleFor={roleFor}
          store={store}
          onOpenItem={onOpenItem}
          onChanged={onChanged}
          clearSeconds={clampClipboardClearSeconds(clipboardClearSeconds ?? 30)}
          lastUsedAt={lastUsedAt}
          onUsed={onUsed}
          writesWaitOn={writesWaitOn}
          writesHeld={writesHeld}
        />
      ) : tab === "duplicates" ? (
        dupes.length > 0 ? (
          <Duplicates clusters={dupes} items={items} roleFor={roleFor} store={store} vaultNameById={vaultNameById} onOpenItem={onOpenItem} onChanged={onChanged} writesWaitOn={writesWaitOn} writesHeld={writesHeld} />
        ) : (
          <Empty>
            <p>No duplicate entries — every account is saved exactly once.</p>
          </Empty>
        )
      ) : rows.length === 0 ? (
        <Empty>
          <p>No logins with passwords yet — nothing to assess.</p>
        </Empty>
      ) : (
        <div className="table-scroll">
          <table className="table health-table">
            <thead>
              <tr>
                <th>Item</th>
                <th>Strength</th>
                <th>Reused</th>
                <th>TOTP</th>
                <th>Breaches</th>
              </tr>
            </thead>
            <tbody>
              {sorted.map((r) => {
                const count = breachVerdict(breachByItem, r);
                const breachKnown = breachByItem !== null && count !== undefined;
                return (
                  // F80: the whole row stays a click target for pointer users.
                  // a11y-webext--2: the keyboard/AT affordance is the real <button> in the
                  // first cell, NOT role="button" + aria-label on the <tr>. That pair replaced
                  // the row role (orphaning every <td>) and, being Children-Presentational,
                  // reduced the row to "Open <name>, button" — hiding the strength/reuse/TOTP/
                  // breach payload this whole view exists to convey. Row semantics restored;
                  // .rowlink:focus-within keeps the visual (styles.css).
                  <tr key={r.itemId} className="rowlink" onClick={() => onOpenItem(r.itemId)}>
                    <td>
                      <button type="button" className="link" onClick={(e) => { e.stopPropagation(); onOpenItem(r.itemId); }}>
                        {r.name}
                      </button>
                    </td>
                    {/* data-label carries the column's header word, which a stacked entry at phone width shows
                        before each value (styles.css) when the header row is not drawn. A stacked entry leaves out
                        (phone-omit) the reuse part where nothing is reused and the breach part where none is known;
                        the wide table still says "no" and "—" in their columns. */}
                    <td data-label="Strength"><StrengthTag score={r.strength} /></td>
                    <td data-label="Reused" className={r.reused > 0 ? undefined : "phone-omit"}>{r.reused > 0 ? <span className="tone-bad">{r.reused} other{r.reused > 1 ? "s" : ""}</span> : <span className="muted">no</span>}</td>
                    <td className="totp-cell">{r.hasTotp ? "yes" : <span className="muted">no</span>}</td>
                    <td data-label="Breaches" className={breachKnown ? undefined : "phone-omit"}>
                      {!breachKnown ? (
                        // Absent from the map after a scan (added/restored since, or the range
                        // failed) OR present at a different rev (edited since — H26) means
                        // UNSCANNED, not clean — "—" either way, never a false "none" (the
                        // Android twin's rule).
                        <span className="muted">—</span>
                      ) : count > 0 ? (
                        <span className="tone-bad">{count.toLocaleString()}</span>
                      ) : (
                        <span className="tone-good">none</span>
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}

// In-session breach cache — itemId → count only (no password material). CR-08 (compliance
// 2026-07-15): this used to persist to a GLOBAL localStorage key ("andvari:breach-cache:v1"),
// where a map derived from decrypted passwords (a >10M count fingerprints a top-100 password)
// survived sign-out/revocation, landed on the public break-glass origin, and cross-contaminated
// accounts on a shared browser — a client-at-rest artifact outside the spec 02 §5 table and every
// WC-13 wipe gate. Fix: keep it in MEMORY only, keyed PER-ACCOUNT, matching the wipe table —
// retained across a lock and Health unmount/remount (module scope survives a phase change), GONE
// on sign-out (clearBreachCache, called from App.signOut, the one wipe choke point) and on reload.
// Nothing is written at rest, so there is no residue, no public-origin leak, and no gate to bypass.
const breachCacheByUser = new Map<string, Map<string, BreachEntry>>();
/** CR-08: the retired global localStorage key. Proactively purged (below) so the pre-fix at-rest
 *  residue — item count + a password-popularity fingerprint on the public break-glass origin — is
 *  removed from devices that ran the old build, not merely left un-updated. */
const LEGACY_BREACH_CACHE_KEY = "andvari:breach-cache:v1";
function purgeLegacyBreachResidue(): void {
  try {
    localStorage.removeItem(LEGACY_BREACH_CACHE_KEY);
  } catch {
    /* storage unreachable (privacy mode / non-window) — nothing to purge */
  }
}
function loadBreachCache(userId: string): Map<string, BreachEntry> | null {
  purgeLegacyBreachResidue(); // opening Health scrubs any old at-rest map first
  const m = breachCacheByUser.get(userId);
  return m ? new Map(m) : null; // a copy — callers own their snapshot; never share the stored ref
}
function saveBreachCache(userId: string, byItem: Map<string, BreachEntry>): void {
  breachCacheByUser.set(userId, new Map(byItem));
}
/** CR-08 / WC-13 §E.4: drop every account's in-memory breach map. Called from App.signOut (the
 *  declared wipe choke point) so the map is GONE on sign-out / revocation / definitive-401 — never
 *  outliving the session the way the old localStorage key did. A lock does NOT call this (retained). */
export function clearBreachCache(): void {
  breachCacheByUser.clear();
  purgeLegacyBreachResidue(); // and scrub the legacy at-rest residue at the wipe choke point
}

/** The duplicate-entry check (clustering + the merge PLAN live in
 *  duplicates.ts — this renders and writes, nothing more). Exact clusters may offer a guided
 *  merge: save the composed survivor doc, then remove the losers — removal is the ordinary
 *  delete, so the copies land in Deleted items (30-day Trash) rather than oblivion, and the
 *  confirm line says so. The confirm is the purge idiom (two-step, per-cluster). "differs"
 *  clusters (same account, diverging passwords — one is stale) are report-only BY DESIGN: only
 *  the human knows which password the site currently accepts.
 *
 *  audit F03: every member row names its VAULT (the gold tag Vault's list rows already use) and
 *  the confirm names both the vault kept and the vault emptied — a merge moves real items out of
 *  a real place, and this screen used to name neither. Cross-vault and view-only clusters carry
 *  a refusal from planMerge instead of a Merge button. */
function Duplicates({ clusters: givenClusters, items: given, roleFor, store, vaultNameById, onOpenItem, onChanged, writesWaitOn, writesHeld }: { clusters: DuplicateCluster[]; items: VaultItem[]; roleFor: RoleFor; store: VaultStore; vaultNameById: Map<string, string>; onOpenItem: (itemId: string, opts?: { generate?: boolean }) => void; onChanged: () => void; writesWaitOn: string | null; writesHeld: (itemId: string) => boolean }) {
  // Read through the store's guarded reader at each render, whatever re-renders this view: a cluster with a member of a
  // vault no longer listed is not drawn (Health derives the clusters again from the list it reads).
  const items = useListedNow(store, given);
  const shownIds = new Set(items.map((it) => it.itemId));
  const clusters = givenClusters.filter((c) => c.members.every((m) => shownIds.has(m.itemId)));
  const [confirmId, setConfirmId] = useState<string | null>(null); // survivorId of the open confirm
  const [mergingId, setMergingId] = useState<string | null>(null);
  // The differs-resolution confirm: which cluster (by signature) and which member the user
  // picked as survivor. One at a time, the merge-confirm idiom.
  const [keepConfirm, setKeepConfirm] = useState<{ sig: string; keepId: string } | null>(null);
  const [msg, setMsg] = useState<{ kind: "err" | "info"; text: string } | null>(null);
  // H131: one clock for every row's "updated …", read once per render — Staleness's idiom
  // (`const now = Date.now()` there), so two rows can never straddle a midnight.
  const now = Date.now();

  const active = clusters.filter((c) => !c.dismissed);
  const dismissed = clusters.filter((c) => c.dismissed);

  // Refusal-preview at the first click (retiredAt 0 — the probe never writes), so a cluster
  // that can't be cleaned up says why IMMEDIATELY instead of after a confirm.
  // The store keeps items closed: a clean-up plans and writes from the members opened through its opening point.
  const openedMembers = (c: DuplicateCluster): VaultItem[] => c.members.flatMap((m) => store.openItem(m.itemId) ?? []);

  // A merge or a keep writes every copy of the cluster: while the writes of any copy are held (the generate offer saves
  // its new password), the action does nothing, and its buttons are greyed.
  const held = (c: DuplicateCluster): boolean => c.members.some((m) => writesHeld(m.itemId));
  const waits = (c: DuplicateCluster): boolean => writesWaitOn !== null && c.members.some((m) => m.itemId === writesWaitOn);

  const startKeep = (c: DuplicateCluster, keepId: string) => {
    if (held(c)) return;
    const probe = planKeep(openedMembers(c), c.members.map((m) => m.itemId), keepId, roleFor, 0);
    if (!probe.keep) {
      setMsg({ kind: "err", text: probe.keepRefusal ?? "This cluster can't be cleaned up automatically." });
      return;
    }
    setMsg(null);
    setKeepConfirm({ sig: c.signature, keepId });
  };

  const runKeep = async (c: DuplicateCluster, keepId: string) => {
    if (mergingId !== null || held(c)) return;
    const { keep, keepRefusal } = planKeep(openedMembers(c), c.members.map((m) => m.itemId), keepId, roleFor, Date.now());
    if (!keep) {
      setMsg({ kind: "err", text: keepRefusal ?? "This cluster can't be cleaned up automatically." });
      setKeepConfirm(null);
      return;
    }
    setMergingId(keepId);
    setMsg(null);
    try {
      // Survivor first (the runMerge rule): nothing is deleted before the history landed.
      await store.save(keep.survivorId, keep.doc, [], undefined, boundVault(items, keep.survivorId));
      for (const id of keep.loserIds) await store.remove(id);
      const n = keep.loserIds.length;
      setMsg({
        kind: "info",
        text: `Kept one copy — ${n === 1 ? "the other copy" : `${n} other copies`} moved to Deleted items (kept 30 days); the passwords they carried stay in the kept item's password history.`,
      });
    } catch {
      setMsg({ kind: "err", text: "The clean-up didn't finish — any removed copy is in Deleted items. Check the cluster and try again." });
    } finally {
      setMergingId(null);
      setKeepConfirm(null);
      onChanged();
    }
  };

  // restore=false stamps the acknowledgment; restore=true clears it. Single click both ways —
  // nothing is destroyed, and each direction is the other's undo.
  const runDismiss = async (c: DuplicateCluster, restore: boolean) => {
    if (mergingId !== null) return;
    const { writes, dismissRefusal } = planDismiss(openedMembers(c), c.members.map((m) => m.itemId), restore ? "" : c.signature, roleFor);
    if (!writes) {
      setMsg({ kind: "err", text: dismissRefusal ?? "These copies can't be updated." });
      return;
    }
    setMergingId(c.signature);
    setMsg(null);
    try {
      for (const w of writes) await store.save(w.itemId, w.doc, [], undefined, boundVault(items, w.itemId));
      setMsg(
        restore
          ? { kind: "info", text: "Back on the list." }
          : { kind: "info", text: "Marked as not duplicates — this group stays quiet unless its copies change." },
      );
    } catch {
      setMsg({ kind: "err", text: "Couldn't update every copy — the group may reappear until a retry lands. Try again." });
    } finally {
      setMergingId(null);
      onChanged();
    }
  };

  const runMerge = async (c: DuplicateCluster) => {
    if (!c.merge || mergingId !== null || held(c)) return;
    // The shown plan was made from keyed marks; the written one is made again from the opened members.
    const plan = duplicateClusters(openedMembers(c), roleFor).find((o) => o.merge?.survivorId === c.merge!.survivorId)?.merge;
    if (!plan) return;
    setMergingId(plan.survivorId);
    setMsg(null);
    try {
      // Survivor first: if anything fails, no copy has been deleted before the union landed.
      await store.save(plan.survivorId, plan.doc, [], undefined, boundVault(items, plan.survivorId));
      for (const id of plan.loserIds) await store.remove(id);
      const n = plan.loserIds.length;
      setMsg({ kind: "info", text: `Merged — ${n === 1 ? "the duplicate copy" : `${n} duplicate copies`} moved to Deleted items (kept 30 days).` });
    } catch {
      // Partial outcomes are honest ones: whatever was removed is in Deleted items, and the
      // re-derive below shows exactly what is still duplicated.
      setMsg({ kind: "err", text: "The merge didn't finish — any removed copy is in Deleted items. Check the cluster and try again." });
    } finally {
      setMergingId(null);
      setConfirmId(null);
      onChanged();
    }
  };

  return (
    <div className="dupes">
      <h3 className="dupes-title">Duplicate entries</h3>
      <div className="muted" style={{ marginBottom: 10 }}>
        The same account saved more than once — usually a save that landed while the vault was locked, or an import.
        Merging keeps one copy (its saved sites combined) and moves the rest to Deleted items, where they stay restorable for 30 days.
        {" "}Copies sitting in different vaults are listed but never merged — removing one would take it away from everyone who shares that vault.
        {" "}When passwords differ, test by signing in (“open site”), then “Keep this one” — the passwords it replaces stay in the kept item's password history.
        {" "}And a group that's correct as it stands — two services on one host, a deliberate cross-vault twin — can be marked “not duplicates” and stops nagging.
      </div>
      {msg && <Msg kind={msg.kind}>{msg.text}</Msg>}
      {/* BL-1 (audit F12): the merge outcome is ASYNC info — the cluster and its Merge button
          unmount as it lands, and a `.msg info` mounting already-populated is not announced
          (Msg.tsx). Unconditional persistent region, per that contract; failures already speak
          for themselves through role="alert". */}
      <Announcer text={msg && msg.kind === "info" ? msg.text : ""} />
      {active.map((c) => {
        const survivor = c.merge ? c.members.find((m) => m.itemId === c.merge!.survivorId) : undefined;
        const survivorName = survivor?.name ?? "";
        // The vault kept and the vault(s) emptied. planMerge refuses cross-vault clusters, so
        // these are the same place today — naming both is what makes that visible, and keeps
        // the sentence honest if the refusal is ever relaxed.
        const vaultLabel = (vaultId: string) => vaultNameById.get(vaultId) ?? "shared";
        const survivorVault = survivor ? vaultLabel(survivor.vaultId) : "";
        const loserVaults = c.merge
          ? [...new Set(c.merge.loserIds.map((id) => vaultLabel(c.members.find((m) => m.itemId === id)?.vaultId ?? "")))].join(" · ")
          : "";
        return (
          <div className="dupe" key={c.members[0]!.itemId}>
            <div className="dupe-head">
              <span className="dupe-site">{c.sites.join(" · ")}</span>
              {c.kind === "exact" ? (
                <span className="muted">identical copies</span>
              ) : (
                <span className="tone-mid">passwords differ — one is likely stale; the newest is listed first</span>
              )}
            </div>
            {c.members.map((m) => (
              <div className="dupe-member" key={m.itemId}>
                <button type="button" className="link" onClick={() => onOpenItem(m.itemId)}>
                  {m.name}
                </button>
                {/* The vault tag Vault's list rows carry (audit F03) — on EVERY row here,
                    personal included: which vault a copy is in is the one thing that decides
                    whether removing it touches anybody else. */}
                <span className="tag vault-name" style={{ color: "var(--gold-text)" }}>{vaultLabel(m.vaultId)}</span>
                <span className="muted">
                  {/* H131: the same relative form the Staleness tab beside it uses. This row used
                      to print a raw numeric locale date, so one Health view spoke three time
                      dialects on adjacent tabs ("updated 9/12/2026" next to "yesterday"). */}
                  {m.username.trim() || "(no username)"} · updated {ago(m.updatedAt, now)}
                  {m.hasTotp ? " · has a one-time code" : ""}
                </span>
                {/* The honest password test: open the site and sign
                    in — the client never probes a site with candidate credentials itself.
                    safeSiteHref, not an inline regex: in a SHARED vault this uri was authored by
                    another member, which is what makes a javascript: value a real vector. */}
                {c.kind === "differs" &&
                  (() => {
                    const href = safeSiteHref(m.firstUri);
                    return href ? (
                      <a className="link" href={href} target="_blank" rel="noreferrer">
                        open site
                      </a>
                    ) : null;
                  })()}
                {c.kind === "differs" && (
                  <button type="button" className="ghost" onClick={() => startKeep(c, m.itemId)} disabled={mergingId !== null || waits(c)}>
                    Keep this one…
                  </button>
                )}
              </div>
            ))}
            {c.kind === "differs" && keepConfirm && keepConfirm.sig === c.signature && (
              <div className="dupe-actions">
                <span className="muted">
                  Keep “{c.members.find((m) => m.itemId === keepConfirm.keepId)?.name ?? ""}” and move{" "}
                  {c.members.length === 2 ? "the other copy" : `the ${c.members.length - 1} other copies`} to Deleted items (kept 30 days)?
                  The passwords they carry stay in the kept item's password history.
                </span>
                <button type="button" className="ghost" onClick={() => void runKeep(c, keepConfirm.keepId)} disabled={mergingId !== null || waits(c)}>
                  {mergingId === keepConfirm.keepId ? "Keeping…" : "Keep"}
                </button>
                <button type="button" className="ghost" onClick={() => setKeepConfirm(null)} disabled={mergingId !== null}>
                  Cancel
                </button>
              </div>
            )}
            {c.kind === "exact" &&
              (c.merge ? (
                confirmId === c.merge.survivorId ? (
                  <div className="dupe-actions">
                    <span className="muted">
                      Keep “{survivorName}” in “{survivorVault}” and move {c.merge.loserIds.length === 1 ? "the other copy" : `the ${c.merge.loserIds.length} other copies`} in “{loserVaults}” to Deleted items (kept 30 days)?
                    </span>
                    <button type="button" className="ghost" onClick={() => void runMerge(c)} disabled={mergingId !== null || waits(c)}>
                      {mergingId === c.merge.survivorId ? "Merging…" : "Merge"}
                    </button>
                    <button type="button" className="ghost" onClick={() => setConfirmId(null)} disabled={mergingId !== null}>
                      Cancel
                    </button>
                  </div>
                ) : (
                  <div className="dupe-actions">
                    <button type="button" className="ghost" onClick={() => { if (!held(c)) setConfirmId(c.merge!.survivorId); }} disabled={waits(c)}>
                      Merge…
                    </button>
                  </div>
                )
              ) : (
                <div className="dupe-actions">
                  <span className="muted">{c.mergeRefusal}</span>
                </div>
              ))}
            <div className="dupe-actions">
              <button type="button" className="ghost" onClick={() => void runDismiss(c, false)} disabled={mergingId !== null}>
                {c.members.length === 2 ? "Not duplicates — keep both" : "Not duplicates — keep all"}
              </button>
            </div>
          </div>
        );
      })}
      {dismissed.length > 0 && (
        <>
          <h3 className="dupes-title" style={{ marginTop: 14 }}>Marked not duplicates</h3>
          {dismissed.map((c) => (
            <div className="dupe dupe-dismissed" key={c.signature}>
              <span className="dupe-site">{c.sites.join(" · ")}</span>
              <span className="muted">
                {c.members.length} copies · {c.members[0]!.username.trim() || "(no username)"}
              </span>
              <button type="button" className="ghost" onClick={() => void runDismiss(c, true)} disabled={mergingId !== null}>
                Restore
              </button>
            </div>
          ))}
        </>
      )}
    </div>
  );
}

function Tile({ label, value, tone, hint }: { label: string; value: string; tone?: "good" | "bad"; hint?: string }) {
  return (
    <div className="tile">
      <div className={`tile-value ${tone === "bad" ? "tone-bad" : tone === "good" ? "tone-good" : ""}`}>{value}</div>
      <div className="tile-label">{label}{hint ? <span className="muted"> · {hint}</span> : null}</div>
    </div>
  );
}

function StrengthTag({ score }: { score: number }) {
  const cls = score <= 1 ? "tone-bad" : score === 2 ? "tone-mid" : "tone-good";
  return <span className={cls}>{STRENGTH_LABELS[score] ?? "?"}</span>;
}
