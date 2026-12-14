import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import type { AccountDeletePreview } from "../api/types";
import { ReauthFailedError, ReauthStaleSessionError } from "../vault/account";
import {
  ACCOUNT_DELETED_NOTICE,
  ACCOUNT_FORGOTTEN_NOTICE,
  afterCheck,
  afterOutcome,
  BLOCKED_UNEXPLAINED,
  cardOutcomeOf,
  blockerLines,
  checkDeletion,
  checkedResult,
  deleteErrorText,
  DELETION_MOST_LIKELY_DONE,
  deletionSummary,
  type DeletionWatch,
  type DeletionWatchEvent,
  emailConfirmed,
  IDLE_DELETION_WATCH,
  initialFlow,
  NOT_DELETED_AFTER_CHECK,
  OUTCOME_UNKNOWN,
  DELETE_NO_SESSION,
  deletionWithoutSession,
  SESSION_ENDED,
  SESSION_ENDED_OUTCOME_UNKNOWN,
  settledOutcome,
  stepDeletionWatch,
} from "./account-delete";
import { DeleteAccountBody, deleteFormReady, DeletionOutcomeUnknownCard, type DeleteAccountView, recentlyDeletedOf } from "./DeleteAccount";
import { DELETE_ALREADY_DELETED, DELETE_ALREADY_DELETED_UNNAMED, fill, SERVER_REFUSED_PROOF, SIGNIN_BACKOFF } from "./copy";
import { UNREACHABLE } from "./errors";
import { fmtDay } from "./format";

/**
 * Settings → Delete account (spec 03 §13; design 2026-11-10 §11): the flow's pure half — the typed-address check, the
 * blocker and consequence sentences, one error sentence per refusal, the submit's order (the password is proved LOCALLY
 * before anything is sent; the code rides only when the account needs one; a lost answer is "unknown", never a failure) —
 * and the card body as a static render (the repository's node-env UI posture: renderToStaticMarkup runs no effects).
 */

const V_FAMILY = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const V_TRIPS = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const V_PERSONAL = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const V_KIDS = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
const names: Record<string, string> = { [V_FAMILY]: "Family", [V_TRIPS]: "Trips", [V_PERSONAL]: "Personal", [V_KIDS]: "Kids" };
const vaultName = (id: string): string | null => names[id] ?? null;

describe("emailConfirmed — the typed address, compared the way the server compares it", () => {
  it("matches trimmed and case-folded", () => {
    expect(emailConfirmed("  Me@Example.COM ", "me@example.com")).toBe(true);
    expect(emailConfirmed("me@example.org", "me@example.com")).toBe(false);
    expect(emailConfirmed("   ", "me@example.com")).toBe(false);
  });

  it("with no known address (an old session), any entry passes here and the server decides", () => {
    expect(emailConfirmed("whoever@x.example", "")).toBe(true);
    expect(emailConfirmed("", "")).toBe(false);
  });
});

describe("blockerLines — one sentence per blocker, with where to resolve it", () => {
  it("names an owned vault and links to its settings", () => {
    const [line] = blockerLines([{ kind: "shared_vault", vaultId: V_FAMILY, others: 2 }], vaultName);
    expect(line!.text).toBe("You own “Family”, and 2 other people still use it. Delete it, or make one of them its owner, first.");
    expect(line!.link).toEqual({ kind: "vault", vaultId: V_FAMILY });
    expect(line!.linkLabel).toBe("Open “Family” settings →");
  });

  it("still lists a vault this browser cannot name (no link to nowhere)", () => {
    const [line] = blockerLines([{ kind: "shared_vault", vaultId: "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee", others: 1 }], vaultName);
    expect(line!.text).toContain("You own a shared vault that 1 other person still uses");
    expect(line!.link).toBeNull();
  });

  it("explains the last-admin role and links to Administration", () => {
    const [line] = blockerLines([{ kind: "last_admin", others: 3 }], vaultName);
    expect(line!.text).toContain("You're the only admin of this andvari server, and 3 other people have accounts on it.");
    expect(line!.link).toEqual({ kind: "admin" });
  });

  it("says exactly that no existing account can be made an admin — only a new one invited as an admin resolves it", () => {
    const [line] = blockerLines([{ kind: "last_admin", others: 1 }], vaultName);
    expect(line!.text).toContain("1 other person has an account on it.");
    expect(line!.text).toContain("andvari can't make an existing account an admin — an account is an admin only if it was invited as one.");
    expect(line!.text).toContain("Invite a new admin first (Administration → Users → Invite a user, with “Admin” ticked, for an address that has no account yet)");
    expect(line!.text).not.toMatch(/make (another|one of them|someone|a member) (account )?an admin/i);
  });

  it("an unknown kind is a blocker it cannot explain — listed, never dropped, in the server's order", () => {
    const lines = blockerLines([{ kind: "future_rule", others: 0 }, { kind: "shared_vault", vaultId: V_FAMILY, others: 1 }], vaultName);
    expect(lines).toHaveLength(2);
    expect(lines[0]!.text).toContain("can't explain");
    expect(lines[0]!.link).toBeNull();
    expect(lines[1]!.text).toContain("“Family”, and 1 other person still uses it");
  });
});

describe("deletionSummary — what goes for good, and what the member leaves", () => {
  const preview = (over: Partial<AccountDeletePreview> = {}): AccountDeletePreview => ({
    blockers: [],
    deletedVaults: [V_PERSONAL, V_TRIPS],
    leftVaults: [V_FAMILY],
    totpRequired: false,
    ...over,
  });

  it("names the personal vault and the solely held ones, and the vaults left behind", () => {
    const s = deletionSummary(preview(), vaultName, V_PERSONAL);
    expect(s.deletes[0]).toBe("Your account, and its sign-in on every device.");
    expect(s.deletes[1]).toBe("Your Personal vault and the vault only you use, “Trips” — every item, attachment and earlier version in them.");
    expect(s.deletes.some((l) => l.includes("recovery phrase") && l.includes("nobody, an admin included"))).toBe(true);
    expect(s.leaves).toEqual(["You'll leave “Family”. What you saved there stays for the people who still use it."]);
  });

  it("counts vaults it cannot name rather than hiding them", () => {
    const s = deletionSummary(preview({ deletedVaults: [V_PERSONAL, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"], leftVaults: [V_FAMILY, V_KIDS, "ffffffff-ffff-4fff-8fff-ffffffffffff"] }), vaultName, V_PERSONAL);
    expect(s.deletes[1]).toContain("1 other vault only you hold");
    expect(s.leaves[0]).toBe("You'll leave “Family” and “Kids” and 1 other shared vault. What you saved there stays for the people who still use them.");
  });

  it("says nothing about leaving when there is nothing to leave", () => {
    expect(deletionSummary(preview({ leftVaults: [] }), vaultName, V_PERSONAL).leaves).toEqual([]);
  });

  it("spec 03 §13 (2026-11-16): a vault already deleted and still restorable is named from the deleted list, not counted as only-you-hold, and said apart", () => {
    const OLD = "12121212-1212-4212-8212-121212121212";
    const DIM = "13131313-1313-4313-8313-131313131313";
    const LOST = "14141414-1414-4414-8414-141414141414";
    const purgeAt = Date.UTC(2026, 10, 23, 12);
    const p = preview({ deletedVaults: [V_PERSONAL, V_TRIPS, OLD, DIM, LOST] });
    // Before: the two deleted vaults (no longer in the live list) were counted with the unknown one.
    expect(deletionSummary(p, vaultName, V_PERSONAL).deletes[1]).toContain("3 other vaults only you hold");
    const s = deletionSummary(p, vaultName, V_PERSONAL, [
      { vaultId: OLD, name: "Old stuff", purgeAt },
      { vaultId: DIM, name: null, purgeAt },
      { vaultId: "abababab-abab-4bab-8bab-abababababab", name: "Not in this preview", purgeAt },
    ]);
    expect(s.deletes[1]).toBe("Your Personal vault, the vault only you use, “Trips” and 1 other vault only you hold — every item, attachment and earlier version in them.");
    expect(s.deletes[2]).toBe(fill(DELETE_ALREADY_DELETED, "Old stuff", fmtDay(purgeAt)));
    expect(s.deletes[3]).toBe(fill(DELETE_ALREADY_DELETED_UNNAMED, fmtDay(purgeAt)));
    expect(s.deletes.join(" ")).not.toContain("Not in this preview");
    expect(s.deletes[2]).toContain("goes for good with your account now");
  });

  it("the card reads the deleted list beside the preview; a list that cannot be read changes nothing", async () => {
    expect(await recentlyDeletedOf({})).toEqual([]);
    expect(await recentlyDeletedOf({ listDeleted: async () => { throw new TypeError("fetch failed"); } })).toEqual([]);
    const listed = await recentlyDeletedOf({ listDeleted: async () => [{ vaultId: "v1", name: "Old", deletedAt: 1, purgeAt: 2, deleteId: "d" }, { vaultId: "v2", name: "(vault)", deletedAt: 1, purgeAt: 3, deleteId: "d" }] });
    expect(listed).toEqual([{ vaultId: "v1", name: "Old", purgeAt: 2 }, { vaultId: "v2", name: null, purgeAt: 3 }]);
    const src = readFileSync(fileURLToPath(new URL("./DeleteAccount.tsx", import.meta.url)), "utf8");
    expect(src).toContain("deletionSummary(preview, vaultName, account.personalVaultId || null, recentlyDeleted)");
    expect(src).toMatch(/Promise\.all\(\[settings \? settings\.wire\.deletePreview\(\)\.then\(previewOfV2\) : client\.accountDeletePreview\(\), recentlyDeletedOf\(store\)\]\)/);
  });
});

describe("deleteErrorText — one sentence per refusal, none of them claiming a deletion", () => {
  const api = (status: number, code: string) => new ApiError(status, code, "m");

  it("maps every refusal the route answers", () => {
    expect(deleteErrorText(new ReauthFailedError())).toBe("That master password isn't right.");
    // The server's refusal of a proof made here is never a wrong password (spec 01 §7).
    expect(deleteErrorText(api(403, "reauth_failed"))).toBe(SERVER_REFUSED_PROOF);
    expect(deleteErrorText(new ReauthStaleSessionError())).toBe("Lock and unlock andvari, then try again.");
    expect(deleteErrorText(api(400, "totp_code_required"))).toBe("Enter the code from your authenticator app.");
    expect(deleteErrorText(api(400, "bad_totp_code"))).toContain("wrong or was already used");
    expect(deleteErrorText(api(400, "confirm_email_mismatch"))).toBe("That isn't this account's email address.");
    expect(deleteErrorText(api(403, "account_delete_public_disabled"))).toContain("emergency address");
    expect(deleteErrorText(api(401, "credential_changed"))).toContain("nothing was deleted");
    expect(deleteErrorText(api(429, "rate_limited"))).toBe(SIGNIN_BACKOFF); // the sign-in back-off's own sentence (server 2026-11-16)
    expect(deleteErrorText(api(401, "invalid_credentials"))).toContain("nothing was deleted");
    expect(deleteErrorText(new TypeError("Failed to fetch"))).toBe(UNREACHABLE);
    expect(deleteErrorText(api(500, "internal"))).toBe("Something went wrong and your account was not deleted — try again.");
  });
});

describe("the submit with no Settings session: nothing is proved, derived or sent; the proved delete is the one road", () => {
  const card = readFileSync(fileURLToPath(new URL("./DeleteAccount.tsx", import.meta.url)), "utf8");
  const flow = readFileSync(fileURLToPath(new URL("./account-delete.ts", import.meta.url)), "utf8");
  // The card line after the press, byte for byte.
  const AFTER_PRESS = "Nothing was deleted. Lock and unlock andvari, then try again.";
  const noSession = { kind: "error", message: AFTER_PRESS, code: "no_session_wrap" } as const;

  it("says to lock and unlock first (the sign-in step), with the no-session code, and nothing else", () => {
    expect(deletionWithoutSession()).toEqual(noSession);
  });

  it("after the press the card shows the no-session line, byte for byte, and it says nothing was deleted", () => {
    expect(DELETE_NO_SESSION).toBe(AFTER_PRESS);
    const shown = afterOutcome(initialFlow(), deletionWithoutSession());
    expect(shown.err).toBe(AFTER_PRESS);
    expect(shown.err.startsWith("Nothing was deleted. ")).toBe(true);
  });

  it("the line is no standing note: before a press the card shows no no-session line, only the flow's own error after one", () => {
    expect(initialFlow().err).toBe("");
    expect(card).not.toContain("DELETE_NO_SESSION");
    expect(card).not.toContain("Lock and unlock");
    expect(card).not.toContain("ReauthStaleSessionError");
    expect(card).toContain("err: flow.err,");
  });

  it("is the Settings flow's own no-session refusal, said as the card says it", () => {
    expect(deletionWithoutSession()).toEqual(cardOutcomeOf({ kind: "refused", code: "no_session_wrap" }));
  });

  it("takes no password, no code and no client: there is nothing it could send", () => {
    expect(deletionWithoutSession.length).toBe(0);
  });

  it("the card deletes only through the proved delete when it holds a Settings session, else refuses with no request", () => {
    expect(card).toContain("? await deleteThroughFlow(settings, shared ?? null, { typedEmail, password, totp, totpRequired }, () => {");
    expect(card).toContain(": deletionWithoutSession();");
  });

  it("no old road is left in the card or its flow: no reauth of the old form, no old deletion request", () => {
    for (const src of [card, flow]) {
      expect(src).not.toContain("reauthAuthKey(");
      expect(src).not.toContain("client.deleteAccount(");
      expect(src).not.toContain("runAccountDeletion");
    }
  });

  it("is an answer that sent nothing: never unknown, never a session end, and the card's flow takes it as an error", () => {
    const o = deletionWithoutSession();
    expect(o.kind).toBe("error");
    expect(settledOutcome(o)).toBe("refused");
    const next = afterOutcome(initialFlow(), o);
    expect(next.unknown).toBe(false);
    expect(next.err).toBe(AFTER_PRESS);
  });

  it("after an unknown outcome the refusal sent nothing, so the unknown mark stays and the no-session line is not shown", () => {
    const next = afterOutcome(afterOutcome(initialFlow(), { kind: "unknown" }), deletionWithoutSession());
    expect(next.unknown).toBe(true);
    expect(next.err).toBe("");
    expect(next.info).toBe("");
    // A second press with no session sends nothing either: the earlier request is still the one that may have gone through.
    expect(afterOutcome(next, deletionWithoutSession())).toEqual(next);
  });

  it("App is told of no request: the refusal is not handed the started hook", () => {
    expect(card).not.toMatch(/deletionWithoutSession\([^)]/);
  });

  it("App is told of no settle either, so an unknown outcome App holds from an earlier request stays unknown", () => {
    expect(card).toContain('if (settings) onTrack?.({ kind: "settled", outcome: settledOutcome(outcome) });');
    expect(card.match(/kind: "settled", outcome: settledOutcome\(/g)?.length).toBe(1);
  });

  it("carries the no-session code, so the card can tell it from a code the server asks for", () => {
    const o = deletionWithoutSession();
    expect(o.kind === "error" ? o.code : null).toBe("no_session_wrap");
    expect(afterOutcome(initialFlow(), o).totpRequired).toBe(false);
  });
});

describe("TOTP enrolled after the preview — the server asks for a code the card did not know about", () => {
  const start = initialFlow();
  const needCode = { kind: "error", message: "Enter the code from your authenticator app.", code: "totp_code_required" } as const;

  it("totp_code_required turns the code field on, with the sentence that asks for it", () => {
    expect(start.totpRequired).toBe(false);
    const s = afterOutcome(start, needCode);
    expect(s.totpRequired).toBe(true);
    expect(s.err).toBe("Enter the code from your authenticator app.");
  });

  it("no other refusal does, and once on it stays on (a wrong code next must not hide the field)", () => {
    for (const code of ["reauth_failed", "bad_totp_code", "confirm_email_mismatch", "rate_limited"]) {
      expect(afterOutcome(start, { kind: "error", message: "x", code }).totpRequired, code).toBe(false);
    }
    expect(afterOutcome(start, { kind: "error", message: "x" }).totpRequired).toBe(false);
    const on = afterOutcome(start, needCode);
    expect(afterOutcome(on, { kind: "error", message: "That code is wrong", code: "bad_totp_code" }).totpRequired).toBe(true);
    expect(afterOutcome(on, { kind: "unknown" }).totpRequired).toBe(true);
  });

  it("a check's fresh preview turns it on too", () => {
    const preview = { blockers: [], deletedVaults: [], leftVaults: [], totpRequired: true };
    expect(afterCheck(afterOutcome(start, { kind: "unknown" }), { kind: "still_here", preview }).totpRequired).toBe(true);
  });

  it("the card asks for the code when either the preview or the flow says so, and sends it on submit", () => {
    const card = readFileSync(fileURLToPath(new URL("./DeleteAccount.tsx", import.meta.url)), "utf8");
    expect(card).toContain("const totpRequired = flow.totpRequired || (preview?.totpRequired ?? false);");
    expect(card).toContain("deleteThroughFlow(settings, shared ?? null, { typedEmail, password, totp, totpRequired },");
    expect(card).toContain("deleteFormReady({ typedEmail, accountEmail: email, password, totp, totpRequired })");
  });
});

describe("the card's flow after an answer — unknown is never \"not deleted\", and a 401 never says the account is gone", () => {
  const start = initialFlow();

  it("unknown is sticky, and a 401 after it says the account may still exist (App signs out, nothing is forgotten)", () => {
    const unknown = afterOutcome(start, { kind: "unknown" });
    expect(unknown.unknown).toBe(true);
    expect(unknown.err).toBe("");
    expect(afterOutcome(unknown, { kind: "session_gone" }).err).toBe(SESSION_ENDED_OUTCOME_UNKNOWN);
    expect(SESSION_ENDED_OUTCOME_UNKNOWN).toContain("can't tell whether your account was deleted");
  });

  it("a 401 with no unknown before it is the ordinary 'session ended' (refused before anything was deleted)", () => {
    expect(afterOutcome(start, { kind: "session_gone" }).err).toBe(SESSION_ENDED);
  });

  it("a definitive answer clears unknown; a failure that never reached the server does not", () => {
    const unknown = afterOutcome(start, { kind: "unknown" });
    expect(afterOutcome(unknown, { kind: "blocked", blockers: [{ kind: "last_admin", vaultId: null, others: 1 }] })).toMatchObject({ unknown: false, refused: [{ kind: "last_admin", vaultId: null, others: 1 }] });
    expect(afterOutcome(unknown, { kind: "error", message: "That master password isn't right.", code: "reauth_failed" })).toMatchObject({ unknown: false, err: "That master password isn't right." });
    expect(afterOutcome(unknown, { kind: "error", message: UNREACHABLE, unanswered: true })).toMatchObject({ unknown: true, err: UNREACHABLE });
  });

  it("the check: still here settles it; a 401 only ends the session; no answer changes nothing", () => {
    const unknown = afterOutcome(start, { kind: "unknown" });
    const preview = { blockers: [], deletedVaults: [], leftVaults: [], totpRequired: false };
    expect(afterCheck(unknown, { kind: "still_here", preview })).toMatchObject({ unknown: false, info: NOT_DELETED_AFTER_CHECK });
    expect(afterCheck(unknown, { kind: "session_ended" })).toMatchObject({ unknown: true, err: SESSION_ENDED_OUTCOME_UNKNOWN });
    expect(afterCheck(unknown, { kind: "unknown" })).toMatchObject({ unknown: true, err: UNREACHABLE });
  });
});

describe("checkDeletion — the preview answers 200 only while the account exists", () => {
  it("200 → still here; 401 → the session ended (NOT 'deleted'); anything else → still unknown", async () => {
    const preview = { blockers: [], deletedVaults: [], leftVaults: [], totpRequired: true };
    expect(await checkDeletion({ accountDeletePreview: async () => preview })).toEqual({ kind: "still_here", preview });
    expect(await checkDeletion({ accountDeletePreview: async () => { throw new ApiError(401, "invalid_credentials", "m"); } })).toEqual({ kind: "session_ended" });
    expect(await checkDeletion({ accountDeletePreview: async () => { throw new TypeError("Failed to fetch"); } })).toEqual({ kind: "unknown" });
    expect(await checkDeletion({ accountDeletePreview: async () => { throw new ApiError(502, "http_502", "m"); } })).toEqual({ kind: "unknown" });
  });
});

/**
 * App's side of the request (stepDeletionWatch): a session end that lands while the request is in flight is held, and
 * always acted on when it settles — never dropped; only such an end, with the answer lost, offers to forget the account.
 */
describe("stepDeletionWatch — a held session end is acted on, never dropped; Forget only for the deletion's own", () => {
  const A = "aaaaaaaa-0000-4000-8000-00000000000a"; // the account deleting itself
  const B = "bbbbbbbb-0000-4000-8000-00000000000b"; // another account signed in later in the same tab
  const run = (events: DeletionWatchEvent[], from: DeletionWatch = IDLE_DELETION_WATCH) => {
    let w = from;
    const actions = events.map((e) => {
      const r = stepDeletionWatch(w, e);
      w = r.watch;
      return r.action;
    });
    return { watch: w, actions, last: actions[actions.length - 1]! };
  };
  const revoked = (userId: string | null = A) => ({ kind: "session_end", end: "revoked", userId }) as const;
  const started = (userId = A) => ({ kind: "started", userId }) as const;
  const settled = (outcome: "deleted" | "refused" | "unsent" | "unknown" | "session_gone", userId = A) => ({ kind: "settled", outcome, userId }) as const;
  const checked = (result: "still_here" | "session_ended" | "unreachable", userId = A) => ({ kind: "checked", result, userId }) as const;
  const sessionStart = { kind: "session_start" } as const;

  it("idle, a session end is the ordinary sign-out", () => {
    expect(run([revoked()]).last).toEqual({ kind: "end_session", userId: A, end: "revoked" });
  });

  it("in flight it is held; the answer lost → the deletion's own revocation, most likely: offer to forget", () => {
    const r = run([started(), revoked(), settled("unknown")]);
    expect(r.actions[1], "held, not acted on yet").toEqual({ kind: "none" });
    expect(r.last).toEqual({ kind: "offer_forget", userId: A, end: "revoked" });
    expect(r.watch).toEqual(IDLE_DELETION_WATCH);
  });

  it("a revocation during an unknown outcome still ends the session — whichever comes first", () => {
    // The answer is lost first, then the revocation lands: it cannot be tied to the deletion → sign out, keep the records.
    expect(run([started(), settled("unknown"), revoked()]).last).toEqual({ kind: "end_session", userId: A, end: "revoked", notice: SESSION_ENDED_OUTCOME_UNKNOWN });
    // The revocation lands first and the request then times out (unknown): it is acted on, not dropped.
    expect(run([started(), revoked(), settled("unknown")]).last.kind).toBe("offer_forget");
  });

  it("the server refused (nothing deleted): a held end was real → the ordinary sign-out; no end → nothing", () => {
    expect(run([started(), revoked(), settled("refused")]).last).toEqual({ kind: "end_session", userId: A, end: "revoked" });
    expect(run([started(), settled("refused")]).last).toEqual({ kind: "none" });
    // …and the refusal proves the account exists, so a later end is ordinary again.
    expect(run([started(), settled("unknown"), started(), settled("refused"), revoked()]).last).toEqual({ kind: "end_session", userId: A, end: "revoked" });
  });

  it("a 401 on the request ends the session: 'nothing was deleted', or — after an unknown outcome — 'can't tell'", () => {
    expect(run([started(), settled("session_gone")]).last).toEqual({ kind: "end_session", userId: A, end: "expired", notice: SESSION_ENDED });
    expect(run([started(), settled("unknown"), started(), settled("session_gone")]).last).toEqual({ kind: "end_session", userId: A, end: "expired", notice: SESSION_ENDED_OUTCOME_UNKNOWN });
    expect(run([started(), revoked(), settled("session_gone")]).last).toEqual({ kind: "end_session", userId: A, end: "revoked" });
  });

  it("after an unknown outcome, a 401 on the check never offers to forget — the account may still exist", () => {
    const r = run([started(), settled("unknown"), checked("session_ended")]);
    expect(r.last).toEqual({ kind: "end_session", userId: A, end: "expired", notice: SESSION_ENDED_OUTCOME_UNKNOWN });
    expect(r.actions.some((a) => a.kind === "offer_forget")).toBe(false);
    expect(run([started(), settled("unknown"), started(), settled("session_gone")]).actions.some((a) => a.kind === "offer_forget")).toBe(false);
  });

  it("the check finding the account still here settles the unknown; an unreachable check changes nothing", () => {
    expect(run([started(), settled("unknown"), checked("still_here"), revoked()]).last).toEqual({ kind: "end_session", userId: A, end: "revoked" });
    expect(run([started(), settled("unknown"), checked("unreachable")]).watch.unknown).toBe(true);
  });

  it("a request that never reached the server learns nothing: an earlier unknown stands", () => {
    expect(run([started(), settled("unknown"), settled("unsent")]).watch.unknown).toBe(true);
  });

  it("a session end during the challenge, before the delete request goes out: an ordinary sign-out, never the offer to forget", () => {
    // The flow answers a failure before the send as unreachable: the card settles it as never sent.
    const outcome = settledOutcome(cardOutcomeOf({ kind: "unreachable" }));
    expect(outcome).toBe("unsent");
    const r = run([started(), revoked(), settled(outcome)]);
    expect(r.last).toEqual({ kind: "end_session", userId: A, end: "revoked" });
    expect(r.actions.some((a) => a.kind === "offer_forget")).toBe(false);
  });

  it("the hold expires if no settle ever arrives: a held end is then acted on like a lost answer", () => {
    expect(run([started(), revoked(), { kind: "hold_expired" }]).last).toEqual({ kind: "offer_forget", userId: A, end: "revoked" });
    const none = run([started(), { kind: "hold_expired" }]);
    expect(none.last).toEqual({ kind: "none" });
    expect(none.watch).toEqual({ userId: A, inFlight: false, held: null, unknown: true });
    expect(run([{ kind: "hold_expired" }]).last, "nothing in flight: nothing to expire").toEqual({ kind: "none" });
  });

  it("the deletion confirmed: nothing for the watch to do (App's wipe takes over)", () => {
    expect(run([started(), revoked(), settled("deleted")])).toMatchObject({ last: { kind: "none" }, watch: IDLE_DELETION_WATCH });
  });

  it("a new session clears an outcome nothing settled — the next session's ordinary end never says 'can't tell'", () => {
    // Unknown, then the tab locks or signs out, and a session begins again — the same account or another.
    expect(run([started(), settled("unknown"), sessionStart, revoked(A)]).last).toEqual({ kind: "end_session", userId: A, end: "revoked" });
    expect(run([started(), settled("unknown"), sessionStart, revoked(B)]).last).toEqual({ kind: "end_session", userId: B, end: "revoked" });
    expect(run([started(), settled("unknown"), sessionStart]).watch).toEqual(IDLE_DELETION_WATCH);
    // A request still in flight keeps its watch (its own settle consumes it).
    expect(run([started(), sessionStart]).watch).toEqual({ userId: A, inFlight: true, held: null, unknown: false });
  });

  it("an end of another account is never held, never 'can't tell', never routed to the old account's Forget", () => {
    // A's request is in flight (the tab locked meanwhile, say); B signs in and B's session ends.
    const r = run([started(A), sessionStart, revoked(B)]);
    expect(r.last, "B's end is B's ordinary sign-out, at once").toEqual({ kind: "end_session", userId: B, end: "revoked" });
    expect(r.watch.held, "nothing held for A").toBeNull();
    // A's request then ends without an answer: nothing of B's is carried into A's Forget.
    expect(stepDeletionWatch(r.watch, settled("unknown", A)).action).toEqual({ kind: "none" });
    // After A's unknown outcome, B's end is never worded "can't tell"; nor is an end of a session this tab cannot name.
    expect(run([started(A), settled("unknown", A), revoked(B)]).last).toEqual({ kind: "end_session", userId: B, end: "revoked" });
    expect(run([started(A), revoked(null), settled("unknown", A)]).actions).toEqual([
      { kind: "none" },
      { kind: "end_session", userId: null, end: "revoked" },
      { kind: "none" },
    ]);
  });

  it("a stale watch of another account gives way to this account's request", () => {
    const r = run([started(A), settled("unknown", A), started(B), revoked(B), settled("unknown", B)]);
    expect(r.last, "B's own held end, B's own Forget").toEqual({ kind: "offer_forget", userId: B, end: "revoked" });
  });

  it("maps the card's outcomes and checks onto settles", () => {
    expect(settledOutcome({ kind: "deleted", deletedAt: 1 })).toBe("deleted");
    expect(settledOutcome({ kind: "blocked", blockers: [] })).toBe("refused");
    expect(settledOutcome({ kind: "error", message: "x", code: "reauth_failed" })).toBe("refused");
    expect(settledOutcome({ kind: "error", message: "x" }), "a local refusal after the keys fetch answered").toBe("refused");
    expect(settledOutcome({ kind: "error", message: UNREACHABLE, unanswered: true })).toBe("unsent");
    expect(settledOutcome({ kind: "unknown" })).toBe("unknown");
    expect(settledOutcome({ kind: "session_gone" })).toBe("session_gone");
    expect(checkedResult({ kind: "unknown" })).toBe("unreachable");
    expect(checkedResult({ kind: "session_ended" })).toBe("session_ended");
  });
});

describe("deleteFormReady", () => {
  const base = { typedEmail: "me@x.example", accountEmail: "me@x.example", password: "pw", totp: "", totpRequired: false };
  it("needs the matching address, a password, and six digits when a code is required", () => {
    expect(deleteFormReady(base)).toBe(true);
    expect(deleteFormReady({ ...base, typedEmail: "you@x.example" })).toBe(false);
    expect(deleteFormReady({ ...base, password: "" })).toBe(false);
    expect(deleteFormReady({ ...base, totpRequired: true, totp: "12 34" })).toBe(false);
    expect(deleteFormReady({ ...base, totpRequired: true, totp: "123 456" })).toBe(true);
  });
});

describe("DeleteAccountBody — static render", () => {
  const view = (over: Partial<DeleteAccountView> = {}): DeleteAccountView => ({
    open: true,
    loading: false,
    previewError: "",
    summary: { deletes: ["Your account, and its sign-in on every device."], leaves: ["You'll leave “Family”."] },
    blockers: null,
    totpRequired: false,
    typedEmail: "",
    password: "",
    totp: "",
    canSubmit: false,
    busy: false,
    err: "",
    info: "",
    unknownOutcome: false,
    checking: false,
    ...over,
  });
  const noop = () => {};
  const render = (v: DeleteAccountView, withBackup = true) =>
    renderToStaticMarkup(
      createElement(DeleteAccountBody, {
        view: v, onOpen: noop, onCancel: noop, onTypedEmail: noop, onPassword: noop, onTotp: noop, onSubmit: noop, onLink: noop,
        onCheck: noop, onBackup: withBackup ? noop : undefined,
      }),
    );

  it("closed: one paragraph and one button, no form", () => {
    const html = render(view({ open: false }));
    expect(html).toContain("Delete my account…");
    expect(html).not.toContain('type="password"');
  });

  it("open: says what goes, what is left, that it can't be undone, and offers a backup first", () => {
    const html = render(view());
    expect(html).toContain("Deleting your account removes, for good:");
    expect(html).toContain("You&#x27;ll leave “Family”.");
    expect(html).toContain("This can&#x27;t be undone.");
    expect(html).toContain("Back up your vault first");
    expect(html).toContain("Type your email address to confirm");
    expect(html).toContain('type="password"');
    expect(html, "no code field when the account has none").not.toContain("authenticator");
    expect(html).toMatch(/<button type="submit"[^>]*disabled=""[^>]*>Delete my account permanently/);
  });

  it("asks for the code when the account has TOTP, and enables the button only when ready", () => {
    const html = render(view({ totpRequired: true, canSubmit: true }));
    expect(html).toContain("Code from your authenticator app");
    expect(html).toMatch(/<button type="submit"[^>]*>Delete my account permanently/);
    expect(html).not.toMatch(/<button type="submit"[^>]*disabled/);
  });

  it("with blockers: lists each with its link and offers NO form", () => {
    const lines = blockerLines([{ kind: "shared_vault", vaultId: V_FAMILY, others: 2 }, { kind: "last_admin", others: 1 }], vaultName);
    const html = render(view({ blockers: lines }));
    expect(html).toContain("Your account can&#x27;t be deleted yet:");
    expect(html).toContain("Open “Family” settings →");
    expect(html).toContain("Open Administration →");
    expect(html).not.toContain('type="password"');
    expect(html).not.toContain("Delete my account permanently");
  });

  it("a refusal that named nothing still renders as blocked", () => {
    const html = render(view({ blockers: [] }));
    expect(html).toContain(BLOCKED_UNEXPLAINED.replace(/'/g, "&#x27;"));
    expect(html).not.toContain('type="password"');
  });

  it("an unknown outcome says so, offers the check, and keeps the form for a retry — it never says \"not deleted\"", () => {
    const html = render(view({ unknownOutcome: true }));
    expect(html).toContain("didn&#x27;t answer in a way that says whether your account was deleted");
    expect(html).toContain("Check whether it went through");
    expect(html).toContain('type="password"');
    expect(html).not.toContain("not deleted");
    expect(render(view({ previewError: "Couldn't check" }))).toContain("Couldn&#x27;t check");
    expect(OUTCOME_UNKNOWN).toContain("reload andvari and sign in");
  });

  it("a press with no Settings session after an unknown outcome: the card shows the unknown-outcome line, never \"Nothing was deleted.\"", () => {
    const flow = afterOutcome(afterOutcome(initialFlow(), { kind: "unknown" }), deletionWithoutSession());
    const html = render(view({ unknownOutcome: flow.unknown, err: flow.err, info: flow.info }));
    expect(html).toContain("didn&#x27;t answer in a way that says whether your account was deleted");
    expect(html).toContain("Check whether it went through");
    expect(html).not.toContain("Nothing was deleted.");
    expect(html).not.toContain("Lock and unlock andvari");
  });

  it("the card itself never offers to forget the account (only App's card does, for the deletion's own session end)", () => {
    for (const v of [view({ unknownOutcome: true }), view({ unknownOutcome: true, err: SESSION_ENDED_OUTCOME_UNKNOWN })]) {
      expect(render(v)).not.toContain("Forget this account");
    }
  });

  it("App's outcome-unknown card: the deletion most likely went through — forget it here, or sign in to check", () => {
    const html = renderToStaticMarkup(createElement(DeletionOutcomeUnknownCard, { notice: "2 offline changes could not be synced.", onForget: noop, onSignIn: noop }));
    expect(html).toContain(DELETION_MOST_LIKELY_DONE.replace(/'/g, "&#x27;"));
    expect(DELETION_MOST_LIKELY_DONE).toContain("most likely went through");
    expect(html).toContain("Forget this account on this browser");
    expect(html).toContain("Sign in to check");
    expect(html).toContain("2 offline changes could not be synced.");
    expect(html, "no decrypted vault, no form").not.toContain('type="password"');
  });

  it("the check's 'still here' is said as information", () => {
    expect(render(view({ info: NOT_DELETED_AFTER_CHECK }))).toContain("Your account is still here");
  });
});

/**
 * The hand-offs, pinned on the source (the signout-revoke idiom: these are closures inside large views with no seam to
 * render in this node env). The card submits only through deleteThroughFlow (the proved delete), else sends nothing;
 * App's handler wipes through wipeLocalAccountState and lands on the deletion notice; Vault hands Settings the handler.
 */
describe("wiring", () => {
  const read = (p: string) => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf8");

  it("the card never calls client.deleteAccount itself: only deleteThroughFlow sends, and with no Settings session the no-session result sends nothing", () => {
    const card = read("./DeleteAccount.tsx");
    expect(card).toContain("deleteThroughFlow(settings, shared ?? null,");
    expect(card).toContain(": deletionWithoutSession();");
    expect(card).not.toContain("client.deleteAccount(");
  });

  it("App wipes this browser's state for the account and lands signed out with the deletion notice", () => {
    const app = read("./App.tsx");
    const start = app.indexOf("const onAccountDeleted = useCallback(");
    expect(start, "App.onAccountDeleted moved — update the pin").toBeGreaterThan(-1);
    const body = app.slice(start, app.indexOf("}, []);", start));
    expect(body).toContain('wipeLocalAccountState(userId, email, end === "confirmed" ? "confirmed" : "unconfirmed")');
    expect(body).toContain("setTokens(null)");
    expect(body).toContain("clearBreachCache()");
    expect(body).toContain('notice: end === "confirmed" ? ACCOUNT_DELETED_NOTICE : ACCOUNT_FORGOTTEN_NOTICE');
    expect(body.indexOf("wipeLocalAccountState"), "the session is cleared before the pair is dropped").toBeLessThan(body.indexOf("setTokens(null)"));
    expect(body).toContain("deletedAccountRef.current = userId");
    expect(app).toContain("onAccountDeleted={(end) => onAccountDeleted(deletingUserId, vaultEmail, end)}");
    expect(ACCOUNT_DELETED_NOTICE).toContain("account was deleted");
    expect(ACCOUNT_FORGOTTEN_NOTICE, "a forgotten account may, rarely, still exist — the notice says so").toContain("if it still exists");
  });

  it("every session end goes through the deletion watch; its actions sign out or offer to forget; the hold is bounded", () => {
    const app = read("./App.tsx");
    const revoked = app.slice(app.indexOf("const onRevoked = useCallback("), app.indexOf("onRefreshRefusedRef.current = (why) =>"));
    expect(revoked).toContain('(kind: SessionEndKind) => {\n      endKitCaptures("sign_out");\n      stepDeletion({ kind: "session_end", end: kind, userId: liveUserId() });\n    },\n    [stepDeletion],');
    const step = app.slice(app.indexOf("const stepDeletion = useCallback("), app.indexOf("const onRevoked = useCallback("));
    expect(step).toContain("stepDeletionWatch(deletionWatchRef.current, e)");
    expect(step).toContain("if (!watch.inFlight) clearDeletionHold();");
    const act = app.slice(app.indexOf("const applyDeletionAction = useCallback("), app.indexOf("const stepDeletion = useCallback("));
    expect(act, "an action applies only to the account whose session this tab holds now").toContain('if (a.kind === "none" || a.userId === null || a.userId !== liveUserId()) return;');
    expect(act).toContain("endSession(a.end, a.notice);");
    expect(act, "offer_forget: the session is wiped and App lands on the outcome-unknown card").toContain("void signOut(undefined, a.end, { userId: a.userId,");
    const live = app.slice(app.indexOf("const liveUserId = (): string | null => {"), app.indexOf("const applyDeletionAction = useCallback("));
    expect(live).toContain('return p.kind === "vault" ? p.account.userId : p.kind === "unlock" ? p.session.userId : null;');
    const track = app.slice(app.indexOf("const onDeletionTrack = useCallback("));
    expect(track).toContain('stepDeletion({ kind: "hold_expired" });');
    expect(track).toContain("}, DELETION_HOLD_LIMIT_MS);");
    expect(track, "the card's events carry the account they are for").toContain("stepDeletion({ ...event, userId: who.userId });");
    const unlocked = app.slice(app.indexOf("const onUnlocked = (account: Account"), app.indexOf("setPhase({ kind: \"vault\", account, store, meta });"));
    expect(unlocked, "a new session clears the watch unless a request is in flight").toContain('stepDeletion({ kind: "session_start" });');
    expect(app).toContain("onDeletionTrack={(event) => onDeletionTrack(event, { userId: deletingUserId, email: vaultEmail })}");
    expect(app).toContain('onForget={() => onAccountDeleted(p.userId, p.email, "forgotten")}');
    const card = read("./DeleteAccount.tsx");
    expect(card, "the card reports the request's start just before the POST").toContain('onTrack?.({ kind: "started" });');
    expect(card).toContain('onTrack?.({ kind: "settled", outcome: settledOutcome(outcome) });');
    expect(card, "a request App was told about always reports its end").toContain('if (started && !settled) onTrack?.({ kind: "settled", outcome: "unknown" });');
    expect(card).toContain('onTrack?.({ kind: "checked", result: checkedResult(c) });');
  });

  it("a sign-out the server's revoked frame started concurrently leaves the landing to the deletion", () => {
    const app = read("./App.tsx");
    const start = app.indexOf("const signOut = useCallback(");
    const body = app.slice(start, app.indexOf("}, []);", start));
    const guard = body.indexOf("if (uid !== null && deletedAccountRef.current === uid) return;");
    expect(guard, "signOut's deletion guard moved — update the pin").toBeGreaterThan(-1);
    expect(guard, "…and it sits before the sign-out's own landing").toBeLessThan(body.lastIndexOf("setPhase("));
  });

  it("Vault hands Settings the deletion handler and the blocker links", () => {
    const vault = read("./Vault.tsx");
    expect(vault).toContain("onAccountDeleted={onAccountDeleted}");
    expect(vault).toContain("onDeletionTrack={onDeletionTrack}");
    expect(vault).toContain("setSharingSettingsVaultId(vaultId)");
    expect(read("./Settings.tsx")).toContain("<DeleteAccountCard");
  });
});
