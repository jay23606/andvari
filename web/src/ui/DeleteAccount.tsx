import { useMemo, useState } from "react";
import type { ApiClient } from "../api/client";
import type { AccountDeletePreview } from "../api/types";
import type { Account } from "../vault/account";
import type { VaultStore } from "../vault/store";
import { deleteAccount, type SettingsSession } from "../vault/settingsflow";
import type { SharedLogSession } from "../vault/sharedlogs";
import {
  cardOutcomeOf,
  type DeletionOutcome,
  previewOfV2,
  afterCheck,
  afterOutcome,
  BLOCKED_UNEXPLAINED,
  blockerLines,
  type BlockerLine,
  type BlockerLink,
  checkDeletion,
  checkedResult,
  type DeleteFlowState,
  type DeletionCardEvent,
  DELETION_MOST_LIKELY_DONE,
  deletionSummary,
  emailConfirmed,
  initialFlow,
  OUTCOME_UNKNOWN,
  previewErrorText,
  deletionWithoutSession,
  settledOutcome,
  totpDigits,
} from "./account-delete";
import { Busy } from "./Busy";
import { Field } from "./Field";
import { Announcer, Msg } from "./Msg";

/**
 * Settings → Delete account (spec 03 §13; design docs/design/2026-11-10-account-deletion.md §11). Closed, the card is one
 * paragraph and a button. Opened, it fetches the preview and says what goes for good and which vaults the member leaves;
 * blockers, when there are any, are listed with a link to where each is resolved and the form is not offered; otherwise
 * the member types their address, the master password and (when enrolled, or when the server asks) the code. A confirmed
 * deletion hands off to App, which wipes this browser's state for the account and lands on the sign-in card. An answer
 * that does not say what happened is an UNKNOWN outcome: the card says so and offers a check, never a "not deleted" it
 * cannot know. A session that ends is App's to handle (stepDeletionWatch): the card reports what happened and words it.
 */

/** How a deletion left this browser: `confirmed` by the server's own answer, or `forgotten` by the member on App's
 *  DeletionOutcomeUnknownCard. App wipes the same state either way; the notice differs. */
export type DeletionEnd = "confirmed" | "forgotten";

/** What the card reports to App about its request and its check (account-delete.ts stepDeletionWatch; App adds the
 *  account the card is for). */
export type DeletionTrack = DeletionCardEvent;

export interface DeleteAccountView {
  open: boolean;
  loading: boolean;
  previewError: string;
  summary: { deletes: string[]; leaves: string[] } | null;
  /** null: none known. An empty array: the server refused without naming anything (still blocked). */
  blockers: BlockerLine[] | null;
  totpRequired: boolean;
  typedEmail: string;
  password: string;
  totp: string;
  canSubmit: boolean;
  busy: boolean;
  err: string;
  info: string;
  unknownOutcome: boolean;
  checking: boolean;
}

/** The card body — a pure function of the view (the node-env static-render posture; see account-delete.test.ts). */
export function DeleteAccountBody({
  view,
  onOpen,
  onCancel,
  onTypedEmail,
  onPassword,
  onTotp,
  onSubmit,
  onLink,
  onCheck,
  onBackup,
}: {
  view: DeleteAccountView;
  onOpen: () => void;
  onCancel: () => void;
  onTypedEmail: (v: string) => void;
  onPassword: (v: string) => void;
  onTotp: (v: string) => void;
  onSubmit: () => void;
  onLink: (link: BlockerLink) => void;
  onCheck: () => void;
  onBackup?: () => void;
}) {
  const v = view;
  const blocked = v.blockers !== null;
  return (
    <div className="sheet">
      <h2>Delete account</h2>
      <p className="muted" style={{ marginTop: 0 }}>
        Permanently delete your andvari account and everything only you hold on this server. Vaults you share with other
        people stay with them.
      </p>
      <Announcer text={v.err || v.info || (v.unknownOutcome ? OUTCOME_UNKNOWN : "")} />
      {!v.open ? (
        <div className="actions">
          <button type="button" className="ghost" style={{ color: "var(--danger)" }} onClick={onOpen}>Delete my account…</button>
        </div>
      ) : v.loading ? (
        <p className="muted"><Busy>Checking what would be deleted…</Busy></p>
      ) : v.previewError ? (
        <>
          <Msg kind="err">{v.previewError}</Msg>
          <div className="actions">
            <button type="button" className="ghost" onClick={onCancel}>Close</button>
          </div>
        </>
      ) : (
        <>
          {v.summary && (
            <>
              <p style={{ marginBottom: 4 }}><strong>Deleting your account removes, for good:</strong></p>
              <ul>{v.summary.deletes.map((line) => <li key={line}>{line}</li>)}</ul>
              {v.summary.leaves.map((line) => <p key={line}>{line}</p>)}
              <p>
                This can't be undone.
                {onBackup && (
                  <>
                    {" "}
                    <button type="button" className="link" onClick={onBackup}>Back up your vault first</button>
                  </>
                )}
              </p>
            </>
          )}
          {blocked ? (
            <>
              <Msg kind="err">Your account can't be deleted yet:</Msg>
              <ul>
                {(v.blockers!.length > 0 ? v.blockers! : [{ text: BLOCKED_UNEXPLAINED, link: null, linkLabel: "" }]).map((b) => (
                  <li key={b.text}>
                    {b.text}
                    {b.link && (
                      <>
                        {" "}
                        <button type="button" className="link" onClick={() => onLink(b.link!)}>{b.linkLabel}</button>
                      </>
                    )}
                  </li>
                ))}
              </ul>
              <div className="actions">
                <button type="button" className="ghost" onClick={onCancel}>Close</button>
              </div>
            </>
          ) : (
            <form
              onSubmit={(e) => {
                e.preventDefault();
                if (v.canSubmit && !v.busy) onSubmit();
              }}
            >
              {v.unknownOutcome && (
                <>
                  <Msg kind="err">{OUTCOME_UNKNOWN}</Msg>
                  <div className="actions">
                    <button type="button" className="ghost" disabled={v.checking || v.busy} onClick={onCheck}>
                      {v.checking ? <Busy>Checking…</Busy> : "Check whether it went through"}
                    </button>
                  </div>
                </>
              )}
              {v.info && <Msg kind="info">{v.info}</Msg>}
              <Field label="Type your email address to confirm" prompt>
                <input type="email" autoComplete="off" spellCheck={false} value={v.typedEmail} disabled={v.busy} onChange={(e) => onTypedEmail(e.target.value)} />
              </Field>
              <Field label="Master password">
                <input type="password" autoComplete="current-password" value={v.password} disabled={v.busy} onChange={(e) => onPassword(e.target.value)} />
              </Field>
              {v.totpRequired && (
                <Field label="Code from your authenticator app">
                  <input className="mono" inputMode="numeric" autoComplete="one-time-code" placeholder="123 456" value={v.totp} disabled={v.busy} onChange={(e) => onTotp(e.target.value)} />
                </Field>
              )}
              {v.err && <Msg kind="err">{v.err}</Msg>}
              <div className="actions wrap">
                <button type="submit" className="ghost" style={{ color: "var(--danger)" }} disabled={!v.canSubmit || v.busy}>
                  {v.busy ? <Busy>Deleting…</Busy> : "Delete my account permanently"}
                </button>
                <button type="button" className="ghost" disabled={v.busy} onClick={onCancel}>Keep my account</button>
              </div>
            </form>
          )}
        </>
      )}
    </div>
  );
}

/**
 * The submit on the post-cut-over flow (spec 03 §13, design §3.11): a fresh preview, each membership's log brought
 * up to its served head, one leave per membership from this browser's verified state, the password proof through
 * the password rule, then the one request. `onSend` fires before the flow starts, so a session end App sees at any
 * point of it is held for this request. Without a shared-vault layer no log is verified here: each leave is placed
 * from the served head under the flow's one-day bound.
 */
export async function deleteThroughFlow(
  settings: SettingsSession,
  shared: SharedLogSession | null,
  input: { typedEmail: string; password: string; totp: string; totpRequired: boolean },
  onSend?: () => void,
  clock: () => number = Date.now,
): Promise<DeletionOutcome> {
  onSend?.();
  const code = totpDigits(input.totp);
  const o = await deleteAccount(settings, {
    typedEmail: input.typedEmail,
    password: input.password,
    ...(code.length > 0 ? { totp: code } : {}),
    verifiedState: (id) => shared?.logs.verifiedState(id) ?? null,
    nowMs: clock(),
    ...(shared ? { refreshLogs: (ms: Parameters<SharedLogSession["refreshForDeletion"]>[0]) => shared.refreshForDeletion(ms) } : {}),
  });
  return cardOutcomeOf(o);
}

type RecentlyDeleted = { readonly vaultId: string; readonly name: string | null; readonly purgeAt: number };

/**
 * Spec 03 §13 (2026-11-16): the caller's `GET /vaults/deleted`, for the preview's wording. A list that cannot be read
 * leaves the wording as it was (such vaults then count among those only the person holds): the preview still names
 * what is deleted, and the deletion itself re-checks everything.
 */
export async function recentlyDeletedOf(store: Partial<Pick<VaultStore, "listDeleted">>): Promise<RecentlyDeleted[]> {
  if (!store.listDeleted) return [];
  try {
    return (await store.listDeleted()).map((d) => ({ vaultId: d.vaultId, name: d.name === "(vault)" ? null : d.name, purgeAt: d.purgeAt }));
  } catch {
    return [];
  }
}

/** Whether the form may be submitted: the address matches, a password is typed, and the code has its six digits. */
export function deleteFormReady(f: { typedEmail: string; accountEmail: string; password: string; totp: string; totpRequired: boolean }): boolean {
  return emailConfirmed(f.typedEmail, f.accountEmail) && f.password.length > 0 && (!f.totpRequired || totpDigits(f.totp).length >= 6);
}

export function DeleteAccountCard({
  client,
  account,
  store,
  settings,
  shared,
  email,
  onDeleted,
  onTrack,
  onOpenVaultSettings,
  onOpenAdmin,
  onBackup,
}: {
  client: ApiClient;
  account: Account;
  store: Pick<VaultStore, "vaults"> & Partial<Pick<VaultStore, "listDeleted">>;
  /**
   * The post-cut-over Settings session (vault/settingsflow.ts). With it the card previews and deletes through
   * `deleteAccount`, whose leaves are placed from the session's verified vault logs ([shared]) after each membership's
   * log is brought up to the preview's head (design §3.11). Absent only in old callers.
   */
  settings?: SettingsSession;
  shared?: SharedLogSession | null;
  /** The signed-in address the typed confirmation must match ("" when the session predates it: the server decides). */
  email: string;
  /** This browser should forget the account (App wipes its state and lands signed out). */
  onDeleted: (end: DeletionEnd) => void;
  /** The request's lifecycle and the check's result, so App can hold a session end that lands while the request is in
   *  flight and act on it when it settles (never dropped), and tell a deletion's own session end from any other. */
  onTrack?: (event: DeletionTrack) => void;
  onOpenVaultSettings: (vaultId: string) => void;
  onOpenAdmin?: () => void;
  onBackup?: () => void;
}) {
  const [open, setOpen] = useState(false);
  const [loading, setLoading] = useState(false);
  const [preview, setPreview] = useState<AccountDeletePreview | null>(null);
  const [previewError, setPreviewError] = useState("");
  const [flow, setFlow] = useState<DeleteFlowState>(initialFlow());
  const [typedEmail, setTypedEmail] = useState("");
  const [password, setPassword] = useState("");
  const [totp, setTotp] = useState("");
  const [busy, setBusy] = useState(false);
  const [checking, setChecking] = useState(false);

  // Spec 03 §13 (2026-11-16): the vaults the person already deleted, still restorable, named from their own metaBlob.
  const [recentlyDeleted, setRecentlyDeleted] = useState<RecentlyDeleted[]>([]);
  // Names decrypt locally (the server knows vaults only as ids); once per preview, not per keystroke.
  const names = useMemo(() => new Map(store.vaults().map((v) => [v.vaultId, v.name] as const)), [store, preview]);
  const vaultName = (id: string): string | null => names.get(id) ?? null;

  const reset = () => {
    setOpen(false);
    setPreview(null);
    setPreviewError("");
    setFlow(initialFlow());
    setTypedEmail("");
    setPassword("");
    setTotp("");
  };

  const openCard = async () => {
    setOpen(true);
    setLoading(true);
    setPreviewError("");
    setFlow(initialFlow());
    try {
      const [p, deleted] = await Promise.all([settings ? settings.wire.deletePreview().then(previewOfV2) : client.accountDeletePreview(), recentlyDeletedOf(store)]);
      setRecentlyDeleted(deleted);
      setPreview(p);
    } catch (e) {
      setPreviewError(previewErrorText(e));
    } finally {
      setLoading(false);
    }
  };

  const totpRequired = flow.totpRequired || (preview?.totpRequired ?? false);

  const submit = async () => {
    if (!preview) return;
    const before = flow;
    setBusy(true);
    let started = false;
    let settled = false;
    try {
      const outcome = settings
        ? await deleteThroughFlow(settings, shared ?? null, { typedEmail, password, totp, totpRequired }, () => {
            started = true;
            onTrack?.({ kind: "started" });
          })
        : deletionWithoutSession();
      settled = true;
      // A press with no Settings session told App of nothing and sent nothing: there is no request to settle, and an
      // unknown outcome App holds from an earlier request stays unknown.
      if (settings) onTrack?.({ kind: "settled", outcome: settledOutcome(outcome) });
      if (outcome.kind === "deleted") {
        onDeleted("confirmed");
        return;
      }
      setFlow(afterOutcome(before, outcome));
    } finally {
      // A request App was told about always reports its end, so a session end App holds for it is acted on.
      if (started && !settled) onTrack?.({ kind: "settled", outcome: "unknown" });
      setPassword("");
      setTotp("");
      setBusy(false);
    }
  };

  const check = async () => {
    setChecking(true);
    try {
      const c = await checkDeletion(settings ? { accountDeletePreview: async () => previewOfV2(await settings.wire.deletePreview()) } : client);
      if (c.kind === "still_here") setPreview(c.preview);
      setFlow((f) => afterCheck(f, c));
      onTrack?.({ kind: "checked", result: checkedResult(c) });
    } finally {
      setChecking(false);
    }
  };

  const blockers = flow.refused ?? (preview && preview.blockers.length > 0 ? preview.blockers : null);
  const view: DeleteAccountView = {
    open,
    loading,
    previewError,
    summary: preview ? deletionSummary(preview, vaultName, account.personalVaultId || null, recentlyDeleted) : null, // "" = no personal vault
    blockers: blockers === null ? null : blockerLines(blockers, vaultName),
    totpRequired,
    typedEmail,
    password,
    totp,
    canSubmit: preview !== null && deleteFormReady({ typedEmail, accountEmail: email, password, totp, totpRequired }),
    busy,
    err: flow.err,
    info: flow.info,
    unknownOutcome: flow.unknown,
    checking,
  };

  return (
    <DeleteAccountBody
      view={view}
      onOpen={() => void openCard()}
      onCancel={reset}
      onTypedEmail={setTypedEmail}
      onPassword={setPassword}
      onTotp={setTotp}
      onSubmit={() => void submit()}
      onLink={(link) => (link.kind === "vault" ? onOpenVaultSettings(link.vaultId) : onOpenAdmin?.())}
      onCheck={() => void check()}
      onBackup={onBackup}
    />
  );
}

/**
 * App's landing when the session ended WHILE the deletion request was in flight and the request's answer never came
 * (stepDeletionWatch's `offer_forget`): that end was, most likely, the deletion's own revocation. The vault is already
 * closed and this browser's session wiped, as at any sign-out; forgetting also drops the userId-scoped state but keeps the
 * spec 01 §5 records of which account the address is and of its identity key, as a sign-out does, since the account may
 * still exist (only a deletion the server confirmed removes them). Signing in instead is the way to check, since an
 * account that still exists signs in.
 */
export function DeletionOutcomeUnknownCard({ notice, onForget, onSignIn }: { notice?: string; onForget: () => void; onSignIn: () => void }) {
  return (
    <div className="auth-shell">
      <div className="card">
        <h2>Deleting your account</h2>
        <Msg kind="info">{DELETION_MOST_LIKELY_DONE}</Msg>
        {notice && <Msg kind="info">{notice}</Msg>}
        <div className="actions">
          <button type="button" className="ghost" style={{ color: "var(--danger)" }} onClick={onForget}>Forget this account on this browser</button>
          <button type="button" className="ghost" onClick={onSignIn}>Sign in to check</button>
        </div>
      </div>
    </div>
  );
}
