# andvari spec 07 — export & backup formats

Export is **100 % client-side**: decrypt → build the file → hand it to the OS. The
server is never involved, never notified, and never learns an export happened (the
only server-visible trace is ordinary attachment blob reads). Two artifacts:

- **Backup** (`.andvari`, §2) — encrypted, full-fidelity, the default. UI verb:
  **"Back up vault…"**.
- **CSV export** (`.csv`, §1) — plaintext, lossy, for migrating to another manager.
  UI verb: **"Export for another password manager…"**, warning-gated.

Clients MUST sync before snapshotting (offline → proceed with a visible "vault as of
last sync <time>" banner). Items from **every vault whose VK is held** are included —
shared vaults by default with a visible per-vault line and an opt-out toggle (a member
who can read a vault already holds its ciphertext + VK on-device; export grants no new
capability — spec 05 R7). Export renders **whenever the vault is unlocked**: a page that is
unlocked already holds the decrypted vault, so suppressing the button withholds nothing from an
attacker who is already inside T6. Clients MUST NOT introduce an origin-conditional export gate.
Copying items **out** of a frozen or failed shared vault, and exporting it, stay allowed (spec 02
§10.4): that is the way out of a vault whose history no longer checks out.

## 1. CSV (plaintext, lossy — the migration escape hatch)

Dialect = **Chrome superset**: header exactly `name,url,username,password,note,totp`
(lowercase). Chrome/Edge/Bitwarden importers ignore the extra `totp` column;
andvari's own importer maps it (spec 06 §1 — the mapping ships in the same change as
this writer, so an andvari→andvari CSV round-trip preserves TOTP).

Writer rules (both impls, byte-identical output — vector-pinned):

- UTF-8, **no BOM**. Record terminator **CRLF**. Header row first.
- A field is quoted **iff** it contains `,` `"` CR or LF; `"` escapes as `""`.
  Fields are never trimmed or otherwise altered — with one exception:
- **CR-normalization**: inside field *values*, CRLF and lone CR are normalized to LF
  before writing (the spec 06 §4 parser, step 3, does this on read; normalizing on write
  makes round-trips exact by construction).
- Login items only, in vault order then `updatedAt` order (pinned so output is
  deterministic). `url` = `login.uris[0]` (may be empty), `note` = `notes`,
  `totp` = `login.totp` verbatim (otpauth URI or bare base32).
- A login's passkey (`login.passkey`, spec 02 §3.3) is never written; the `.andvari` backup
  (§2) carries it with its item (spec 08 §9).
- **No formula-injection mangling** (leading `=+-@` written verbatim — mangling would
  corrupt real secrets; Chrome/Bitwarden/KeePass behave the same). Warn instead — and the
  warning covers **every written cell, password and totp included** (2026-10, security
  review): a shared vault's co-member authors those cells, and a formula in one reads the
  other rows of the file.

The export UI MUST enumerate, **by item name** (not by count): note-type items
(skipped), card-type items (skipped — enumerated separately, pointing the user at a
`.andvari` backup, which carries them), items with attachments (attachments not
representable), items with extra
URIs (tail dropped), items with empty username AND password (a reimport would skip
them, spec 06 §1), and remind that reimporting collapses exact duplicates.
Plus the spec 06 plaintext warning, shown before the file is saved and acknowledged with a required tick, on every platform, with: "If you save it to a folder that syncs, such as a cloud drive, it's copied there too." The tick is asked for each export and never carries over.

## 2. Backup container (`.andvari`) — binary-framed, encrypted

Backup files live for years and must be restorable with nothing but this document,
libsodium, and the passphrase. The framing is binary so no client ever holds more
than one attachment in memory (monolithic JSON dies on Android heaps and V8 string
limits — measured, not theoretical).

### 2.1 Layout

```
bytes 0..7    magic  = ASCII "ANDVBK01" (container framing v1; restore sniffs
              magic, never the file extension)
bytes 8..11   u32 LE = headerLen
              headerLen bytes of UTF-8 JSON — the PLAINTEXT header (§2.2)
then, repeated per section:
              u64 LE sectionLen ‖ sectionLen bytes
section 0     the items envelope (§2.4) — always present
section 1..N  one attachment stream each (§2.5), in manifest order
```

Framing carries no integrity of its own — every section is independently
authenticated (AEAD / secretstream final tag), a tampered length either fails parse
or fails a tag, and swapped sections fail their per-attachment fileKeys. Section
sizes are visible, matching the server's own plaintext-size posture (spec 02 §5).

### 2.2 Plaintext header

```jsonc
{
  "format": "andvari-backup",
  "v": 1,
  "fileId": "<uuidv4, fresh per export>",
  "kdfSalt": "<base64url, 16 B fresh random>",
  "kdfParams": { "v": 1, "alg": "argon2id13", "opsLimit": …, "memBytes": … }
}
```

Everything the key derivation needs, nothing else. There is deliberately **no
`createdAt`** in the header: an unauthenticated timestamp invites trusting it. The
authenticated `payload.exportedAt` (§2.4) is the only creation time restore may
display. Restore validation, in order, **before running Argon2**:

1. magic == `ANDVBK01`, else `unknown_format`.
2. `format` == `andvari-backup` else `unknown_format`; `v` == 1 else
   `unknown_version` (fail closed — never downgrade-parse).
3. `kdfParams.v == 1 && alg == "argon2id13"` else `unsupported_kdf`; **ceilings**
   `memBytes ≤ 256 MiB && opsLimit ≤ 16` else `unsupported_kdf` (an attacker-supplied
   file must not be able to OOM the client; there is NO floor — weakening a header
   only breaks that file's own tag).
4. headerLen at most 64 KiB. Every section is framed from its 8 length bytes before any key is
   derived, and each bound is checked from that length before a byte of the section is read:
   the items part (section 0) at most 256 MiB and each file's part at most 2,147,450,751 bytes
   (a file of just under 2 GiB), else `too_large`; at most 65,536 sections; each file's part at least
   41 bytes (its 24-byte header and one 17-byte tag); a length that runs past the end, and
   bytes after the last part that are not a whole part, are `truncated`. So the parts cover
   the file exactly. There is no bound on the whole file: a reader reads it part by part. A
   reader that holds the whole file in memory (the iPhone today) refuses a file over 256 MiB
   as `too_large` before it reads it.

AEAD failure downstream is reported as **"wrong passphrase or corrupted file"** —
indistinguishable by design; no Bitwarden-style validation value (a passphrase-check
oracle of marginal worth).

### 2.3 Key derivation

```
MKx       = Argon2id(passphrase as typed, kdfSalt, kdfParams)     // spec 01 §1 params
exportKey = HKDF-SHA-256(ikm = MKx, salt = empty, info = "andvari/v1/export", L = 32)
```

Same shape as spec 01 §2's auth/wrap split; `andvari/v1/export` collides with no
existing info string. The passphrase is taken **as typed** (no Unicode
normalization, spec 01 §1; warn on non-ASCII). It is user-chosen with a strength
floor (`estimateStrength ≥ 3`, both impls' shared estimator: `bits = effectiveLength
× {≤1 class:2.0, 2:3.5, 3:5.0, 4:6.0}` over lower/upper/digit/other classes, scored
0..4 at 40/60/80/110-bit thresholds, lengths in UTF-16 units; vector-pinned in
`spec/test-vectors/strength.json`) and a mandatory confirm
field.

**`effectiveLength` (0.21.0, audit F31).** The length term is the raw UTF-16 length
with repetition collapsed, because the pre-0.21.0 `bits = length × classes` scored a
doubled password as twice the entropy — `Password1!Password1!` read "strong" (4) and
40 characters of one letter cleared both floors. Walking left to right from index 0,
each position is charged, first rule that applies:

1. a block of `period` characters (`period ≤ 12`) repeated back to back, spanning
   ≥ 4 characters in total, costs `period + 1` **whatever the repeat count** — the
   choice is the block plus the decision to repeat it. The **smallest** qualifying
   period wins, so `abababab` collapses as `ab` (cost 3), not `abab`. `period = 1`
   is a run of one character;
2. otherwise an ascending or descending run of ≥ 4 adjacent UTF-16 code units
   (`abcdef`, `9876`) costs 2 — the run is fixed by its first unit and its direction;
3. otherwise the character itself costs 1.

Consumed characters are not re-charged; both implementations MUST agree on this walk
character-for-character, which is what the vector file pins (its `score` column is
`estimateStrength`, i.e. post-collapse).

**The master-password floor deliberately does NOT use it.** Enrollment and
change-password (spec 01 §1, spec 05 T8) score the **pre-collapse** `length × classes`
proxy (`entropyProxyScore ≥ 3`), so the pattern penalty can only *warn*, never refuse:
tightening a floor that gates a password *change* could otherwise lock a household
member out of fixing a weak password. The backup floor here is the other way round on
purpose — a backup passphrase is chosen fresh at export time, and opening an existing
`.andvari` never consults strength at all (§3), so a stricter estimate can only steer
that one choice and can never cost anyone a backup they already hold. The sharper
number is still what the user is shown: the strength meter scores `estimateStrength`,
so a repeated block reads weak on screen even where it is not refused.

UI guidance (not enforceable — the client retains neither the master password
nor MK after unlock): *"Tip: your master password is a fine choice — the backup is
then exactly as protected as your vault (spec 05 T8). A different passphrase belongs
on your printed recovery sheet."* After a later master-password change, old backups
keep their old passphrase — the post-export screen says so. MKx, exportKey, and the
plaintext payload buffer are zeroed (`fill(0)`) after seal/open on all platforms;
passphrase strings are explicitly out of scope (immutable on both platforms — house
practice).

### 2.4 Section 0 — items envelope

A spec 02 §2 AEAD envelope: key = exportKey, AD = `andvari/v1|export|1|{fileId}`
(the `1` is the header `v`, so a future v2 file can never be downgrade-opened under
v1 rules). Plaintext = UTF-8 JSON:

```jsonc
{
  "v": 1,
  "exportedAt": 1751850000000,          // unix ms — the AUTHENTICATED creation time
  "origin": "https://andvari.example.com",        // advisory
  "userId": "…", "identityFingerprint": "…",      // advisory (restore preview)
  "vaults": [ { "vaultId": "…", "type": "personal|shared", "name": "…", "role": "…" } ],
  "items": [ { "itemId": "…", "vaultId": "…", "formatVersion": 1,
               "updatedAt": 1751840000000,        // informational only (§3)
               "doc": { /* ItemDoc, spec 02 §3-preserving */ } } ],
  "attachments": [ { "section": 1, "attachmentId": "…", "itemId": "…",
                     "name": "…", "size": 12345, "fileKey": "<base64url 32B fresh>" } ],
  "skipped": { "undecryptable": [ { "itemId": "…", "vaultId": "…", "formatVersion": 2 } ],
               "attachmentsOverCap": [ "tax-archive.zip" ],
               "attachmentFetchFailed": [ "scan.pdf" ] }
}
```

- Docs are **spec 02 §3-preserving, not byte-verbatim** (decode → re-encode through
  the unknown-field overlay; the JS >2^53 number caveat of spec 02 §3 applies).
  Serialized with the standard item Json config (`ignoreUnknownKeys=true,
  encodeDefaults=true`); restore likewise tolerates unknown payload-level fields.
- Docs keep their `attachments[]` refs verbatim, **including original fileKeys** —
  the container is uniformly secret (it already holds every password in plaintext);
  stripping keys would break §3 preservation for zero posture gain. The manifest's
  `fileKey`s are **fresh** keys for this file's own sections, mirroring how vault
  docs carry fileKeys for server blobs.
- Items that cannot be decrypted (newer `formatVersion` — spec 02 §3 fail-closed —
  or a missing VK) are **skipped and enumerated**, never silently omitted and never
  fatal. Tombstones are naturally excluded; conflict-flagged items export as-is.
- `items` are the items as this device holds them: its changes waiting to be sent
  laid over them, and the saves it keeps to finish (a save whose new files the server
  is not known to hold) included, each as the item it would be finished as.

### 2.5 Sections 1..N — attachments (opt-in)

Byte-format **identical to spec 02 §6 server blobs**: secretstream, same chunking,
keyed by the manifest's fresh per-attachment `fileKey`. Producers fetch + decrypt
each attachment via the normal client path, or read and decrypt the device's own
set-aside copy of a file a kept save names (no download), then re-encrypt to its section
one-at-a-time (bounded memory); consumers verify/extract with the standard
attachment decrypt. The desktop and Android apps put **every** attached file in: each
file is sealed once, right after it is fetched, into a file of the app's own, and the
backup is written from there, so only one file is held in memory at a time and there is
no total. The iPhone app and the web app still make the backup in memory, so they keep a
**total of 64 MiB of file plaintext**: files over it are skipped **by name**
(`attachmentsOverCap`), until they stream too.
A fetch failure is retried once, then skipped by name (`attachmentFetchFailed`),
never silently and never fatal. AttachmentRefs stay in the docs either way, so an
items-only backup still records what existed.

### 2.6 Write discipline

Write fully, then **verify before declaring success**: re-open the items envelope
and check every attachment section's final tag from the written bytes (or an
in-memory equivalent), single pass. A writer that streams writes the backup into a
file of its own first (a random name, created new, owner-only where the system allows,
holding only ciphertext), checks it there, every file's part against the length and
SHA-256 of the file as fetched, and only then moves or copies it to the place chosen;
its own files are deleted at every end, done or not, and what a run left behind is
deleted at the next run. Export counts as user activity for the spec 01
§8 auto-lock, or must abort cleanly — a lock mid-export MUST NOT leave a partial
file. Filename: `andvari-backup-YYYY-MM-DD.andvari`; Android uses SAF
`CreateDocument("application/octet-stream")` (a JSON MIME makes SAF mangle the
extension). Clients record `lastExportAt` locally (never server-side) and surface
"Last backup: N days ago" in Settings.

## 3. Restore (normative)

A restore rebuilds vaults from a backup into an account that already exists. It serves three cases:
**total-loss disaster recovery** (the server and its backups are gone); **moving to another
instance** (accounts never move between instances, so a person makes a new account there and
restores into it); and **the onboarding-and-trust cut-over**, which is a clean break (below). In
Settings it is plainly labeled: *"Only for rebuilding after total server loss or moving to another
server — if your server is alive, your data syncs by itself."* A restore on a living vault duplicates
everything. **Not kept yet (2026-11-21):** no app has a restore entry in its Settings yet, so no app
shows that label; the one restore is `andvari-cli restore` (Implementations, below).

- Preflight: after open, show the **authenticated** `exportedAt`, per-vault item counts, the
  attachment manifest incl. named skips, and what a backup cannot carry (attachments a writer with
  the 64 MiB total left out, `attachmentsOverCap`, to re-attach by hand; server TOTP sign-in, which is re-enrolled; item
  version history and trash, which are server-side) — the ImportPanel preview discipline — before
  touching the vault.
- **Quota first.** The new instance's default quotas (spec 03 §14.4: 100 MiB, 5,000 items, 50 owned
  shared vaults) can refuse a large restore. The preview sizes it, and the operator raises that
  account's limits first (`andvari admin quota`, or `PUT /admin/accounts/{id}/quota`).
- Targeting: per source-vault choice. The personal vault's items go into the account's personal vault
  (the one its genesis names, spec 01 §5.4). A **shared** vault is recreated as a new shared vault the
  restoring account owns: the client signs a fresh `genesis` for it (spec 02 §10, spec 03 §10.3) and
  posts its items there; no log, membership or key of the old vault is carried, and members are
  re-added afterwards through links (spec 03 §15). Shared-vault creation is limited to 10 an hour
  (`vault_create`), so a restore **paces itself on `429` with `Retry-After`**. The preview skips shared
  vaults unless the person chooses them, and says that restoring a shared vault someone else owns
  would duplicate it; when a family moves instances, only each shared vault's owner restores it.
- Restored items mint **fresh itemIds once** at plan time; `mutationId = itemId`; batches of ≤200;
  resume from the **first unacknowledged batch** on retry, never a full-plan replay (the spec 03 §5
  dedup window is only guaranteed for 1000 mutations). A recreated vault's id is minted once at plan
  time too, so a retried `genesis` is the byte-identical frame the server answers `200` (spec 03 §10.3).
- Attachments: docs' `attachments[]` are **rewritten at plan time** — attachments not in the file ⇒
  ref stripped + reported; attachments present ⇒ fresh `attachmentId` + `fileKey` minted once, ref
  rewritten via copy (preserving unknown fields on the ref), blob uploaded before the item put (spec
  02 §6 order). On a plan retry, `400 attachment_id_taken` counts as **success** (the plan pinned
  fileKey + plaintext, so any stored copy under that id decrypts; ids are fresh UUIDs). Without this
  rewrite every such put comes back `rejected` (`unknown_attachment` / `attachment_mismatch`, spec 03
  §5) and is dropped.
- A doc's `logHead` (spec 02 §3) names the old vault's log and is dropped at plan time; a writer puts
  the new vault's head in when it next writes.
- Exported `updatedAt` / `origin` / `userId` are informational (preview only); restored items get
  fresh server revisions and timestamps; client-observed times inside docs
  (`passwordHistory[].retiredAt`) survive verbatim.
- Passkeys: a restore keeps every passkey with its item, with one exception: a passkey the file's
  personal vault brings whose `credentialId` the personal vault already holds is not restored (a
  passkey of a shared vault of the file stays with its item). Its item is restored without it,
  and the vault's own passkey stays as it is (spec 08 §8). The preview and the end name each such
  passkey, with its item and its site id, in one line of its own, whatever account the file names.
  When the file's `origin` and `userId` are not this account's, or the file leaves either empty, the
  preview and the end name each other passkey the file brings in, with its item and its site id,
  because whoever made the file may still hold it; so `origin` and `userId` are more than
  informational here. A file of this account names no other.
- **Implementations.** `andvari-cli restore --backup <file> --account <email> [--vaults personal]`
  implements this section headlessly (it is the cut-over tool); clients' own restore follows the same
  rules. **`tools/backup-cli`** (offline, no HTTP — same discipline as recovery-cli) is the reader of
  record: `verify` (open + check every section), `dump` (items JSON to stdout), `extract`
  (attachments to a directory). The backup drill uses it.

### 3.1 The cut-over (clean break)

The onboarding-and-trust release reads, migrates and tolerates **no** pre-cut-over format: a new
server creates a fresh baseline schema and refuses to start on an old database (spec 02 §5), and the
first launch of a new-format build on a platform that upgrades in place (desktop, the extensions)
deletes every pre-cut-over local store once, keyed by a format marker, before anything else runs: the
offline cache, saved sessions and keychain or keystore items, device-local trust records, the
personal-wrap cache, quick-unlock keys, and the extension's IndexedDB records. Android installs under
a new application id and iOS as a new app under a new bundle id: each starts empty, and the new iPhone
app cannot read or clear what the old one stored. The `.andvari`
backup format of §2 is **not** part of that break: it carries item documents, not trust records, and a
file written before the cut-over restores into a new account under this section. The owner's
cut-over runbook (drain the old devices, back up and `backup-cli verify`, set up the new instance,
enrol the operator and the everyday account, raise the quota, `andvari-cli restore`, link the other
devices, keep one old device and the old server as the rollback for a week) is
`docs/design/2026-11-15-onboarding-trust.md` §14.1.

## 4. Vectors (`test-vectors/export.json`)

- **CSV-writer cases**: docs in → exact output bytes (quoting, embedded CR/LF
  normalization, totp column, empty url) — fully deterministic, byte-compared.
- **Container cases**: FAST-class kdfParams (the vector-gen pattern — never
  production cost), fixed kdfSalt + envelope nonce (`sealWithNonce` hooks), pinned
  `payloadUtf8` → byte-exact container both impls must **produce and open**. Fully
  deterministic — a regenerate that changes these bytes is a behaviour change, not
  noise. The third case (`schema-v9-check-and-dupeack`, 2026-09-13, audit H95) pins a
  payload whose docs carry `check` (both the okAt carry-forward and the snooze shape)
  and `dupeAck` populated, so the round-trip is graded with the spec 02 §3 v9 fields
  present and not only tolerated as nulls.
  Cross-impl payload serialization is NOT byte-compared (key order differs);
  own-impl round-trip is a per-impl property test. Attachment sections are
  covered by round-trip + truncation-rejection tests (secretstream is
  nondeterministic — same posture as the existing attachment vectors).
- **Reject cases**: bad magic, unknown `format`/`v`, foreign `kdfParams.alg`/`v`
  (raw-JSON-built — the typed KdfParams can't even construct them), oversized
  `memBytes`, truncated section, AD/fileId mismatch, wrong passphrase.
