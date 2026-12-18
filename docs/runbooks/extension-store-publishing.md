# Extension store publishing (H2, item 1) — submission package

Goal: get **genuine store-signed auto-updates** for the browser extension (the real H2 fix for the
extension — self-hosted zips have no integrity). Chrome: *unlisted* before 1.0.0, *public* from 1.0.0's
release day; Firefox: *self-distribution*. Safe for andvari because it's zero-knowledge: no secrets in
the code, the only host permission is the andvari server URL the user configures, and it
collects/transmits nothing to anyone but that server.

> **Which part of this runbook do you want?**
>
> - **Publishing a release, today** → skip to **§E. Automated publishing**. One command,
>   both stores. That is the living procedure.
> - **Sections A and B below are a point-in-time record of the FIRST submission (2026-07-14)**:
>   account setup, the form-by-form field kit, and the privacy answers, captured with the artifact
>   versions that happened to be current that day (0.13.0/0.14.0). The *steps* are still the
>   steps if you ever re-do a listing from scratch; the **version numbers are frozen history —
>   substitute the version you are actually shipping**, which §E reads from
>   `extension/manifest.json` for you.
> - **The paste-ready listing copy in §B was rewritten** for the shipped endpoint-agnostic model
>   (`hygiene-docs--8`, polish audit 2026-07-27): it had been written before the 2026-07-15 pivot
>   and still sold the extension as Tailscale-bound, which is what seeds the live listings. The text
>   below is now correct; what it can't tell you is whether the **live** listings have caught up —
>   Google and Mozilla are still serving the pre-pivot text until someone re-submits these fields.

**Artifacts uploaded for that first submission** (built and byte-verified at the time, version 0.14.0):
- Chrome: `extension/artifacts/andvari-extension-chrome-0.14.0.zip`
- Firefox: `extension/artifacts/andvari-extension-firefox-0.14.0.zip`

Every version number in §A/§B is that day's. Nothing here is the current track: the version being
shipped is whatever `extension/manifest.json` says, which is what `scripts/publish-extension.sh`
(§E) reads and uploads — never a number copied out of this file.

---

## A. Firefox — AMO self-distribution (do this first: free, unlisted, signs in seconds)

Firefox refuses to install unsigned extensions on release builds, so AMO signing is required anyway.
Self-distribution signs your XPI **without any public listing**.

1. Sign in at **https://addons.mozilla.org/developers/** (create an account if needed).
2. **Submit a New Add-on** → distribution choice **"On your own site"** (this is self-distribution / unlisted).
3. Upload `extension/artifacts/andvari-extension-firefox-<version>.zip` (0.13.0 was the one uploaded on the day). Automated validation runs; on pass, AMO **signs it in seconds**.
4. Download the **signed `.xpi`** and host it in the server's `ANDVARI_DOWNLOADS_DIR` (same place the deb/MSI live), which is where the extension's update check points. Users install the *signed* XPI; Firefox verifies Mozilla's signature.
5. (optional) For future releases you can automate this with `web-ext sign` + AMO API credentials.

---

## B. Chrome — Web Store ($5 one-time; unlisted before 1.0.0, public from 1.0.0) — FIELD KIT (2026-07-14)

Account is registered + fee paid; the 0.14.0 chrome zip is uploaded as the draft package. The
dashboard has four tabs to complete before **Submit for review**: **Package · Store listing ·
Privacy · Distribution** (plus one-time Account items). Everything below is paste-ready.

### One-time Account items (dashboard → Account)
- **Contact email:** set + **verify** (publish is blocked until verified).
- **Trader declaration (EU DSA):** declare **Non-trader** — household/hobby distribution, no
  commerce. (Moot if distribution is US-only, but set it anyway; the field is account-level.)

### Package tab
- Draft package = `andvari-extension-chrome-store-<version>.<n>.zip`, the store's own package (on the day, before
  there was one, the plain `andvari-extension-chrome-0.14.0.zip`). The **Summary** ("description" in
  `manifest.json`) and the item name come from the package, not the form — read the live value out of
  `extension/manifest.json` rather than trusting this file; since 21 November 2026 it is
  *"Fill and save passwords from your andvari vault. Free and open source, with our server or your
  own."* (99 characters). **The cap is 132 characters** and the store rejects the package for
  exceeding it — a past release was bounced for exactly that, so count before you edit the manifest.
  Nothing to do on this tab unless a newer version ships before submission.

### Store listing tab
- **Title (from package):** andvari
- **Summary (from package):** see above — edit `manifest.json` + repackage if it ever needs changing.
- **Category:** **Privacy & Security** (what 1Password/Bitwarden use; the old "Productivity" draft
  predates the CWS category rework).
- **Language:** English (United States)
- **Detailed description:** the block below is the 0.x listing as it was submitted, kept as a record. Don't paste it for 1.0: its account and privacy lines are out of date. 1.0's text is in the store kit, outside this repository.

```
andvari is the browser companion for the andvari password manager — a zero-knowledge vault for one household. The extension connects ONLY to the andvari server you point it at: the public reference instance by default, or your own self-hosted one, set in Options. There is no account to create here and no cloud service behind it: without an andvari server, the extension does nothing.

WHAT IT DOES
• Fills logins — detects username/password fields (multi-step sign-ins, iframes, and single-page apps included) and offers the matching entries from your vault.
• Saves and updates — after you sign in on a site, offers to save the new login or update a changed password.
• Popup vault — search your entries, copy usernames/passwords, live two-factor (TOTP) codes, and copy card details (shown masked; full numbers are never rendered in the UI).
• Strong password generator.
• Auto-lock, clipboard auto-clear, and a session that survives browser restarts of the extension's service worker — secrets live in memory only, never on disk.

HOW YOUR DATA IS HANDLED
• End-to-end encrypted: entries are encrypted and decrypted only on your devices. Your master password and keys never leave your browser.
• Your server, your data: the extension talks exclusively to the one andvari server you have configured — nothing else. No third-party servers, no analytics, no telemetry.
• The content script reads only form structure to detect login fields; page content is never collected or transmitted.

REQUIREMENTS
• An andvari server you have an account on: the public reference instance, or your own self-hosted one. Accounts are created by a household admin's invite — there is no signup in the extension. It is a companion client, not a standalone product, and does nothing without a server.

Privacy policy: https://monahanhosting.com/andvari/privacy/
```

- **Store icon (128×128):** upload `extension/icons/icon128.png` — the **dark-background ᛅ brand
  mark**, the same one the desktop, phone and web surfaces carry, rendered from
  `assets/brand/andvari-mark-gilded.svg` by `scripts/gen-brand-icons.sh` (the sources of every icon
  are under `assets/brand/`; `app-desktop/icons/andvari.svg` is a copy of the small tile, not a source,
  and no icon in the tree is hand-edited — re-run the script instead). (0.26.3 replaced the older treasury-coin artwork this line
  used to describe; a maintainer who uploads what the doc *says* rather than the file it names
  puts a different mark on the store listing than the one in the browser toolbar — audit H120.
  Look at the PNG before you upload it; the path is the authority, not this sentence.)
- **Screenshots (≥1 required, up to 5, 1280×800 PNG):** use the three from the store
  submission kit (kept outside this repository; see section D). Must show the item
  in actual use — no pure marketing frames.
- **Small promo tile (440×280) and marquee (1400×560):** from the same submission kit.
- **Additional fields:** Homepage URL `https://andvaripass.com` · Support URL `https://andvaripass.com/help/` ·
  Official URL `andvaripass.com`, after verifying it in Google Search Console with the developer account · Mature content: **No**
  · no Google Analytics ID.

### Privacy tab (this is what review actually reads — answer exactly)
- **Single purpose** (paste):

```
andvari is a password manager. Its single purpose is giving the user access to their own encrypted credential vault — filling and saving logins on websites, and showing/copying vault entries (passwords, two-factor codes, payment cards) from the andvari server the user configures (the project's reference instance, or a server they host themselves). Every permission requested serves that one purpose.
```

- **Permission justifications** (one field per permission):
  - **storage** — `Holds the unlocked session in chrome.storage.session (memory-backed, cleared when the browser closes) so the vault survives Manifest V3 service-worker restarts, plus non-secret bookkeeping (update-check state, UI preferences). Secrets are never written to persistent storage.`
  - **activeTab** — `Lets the popup read the URL of the tab it was opened on so it can list the vault entries that match the current site, without requesting broad tabs access.`
  - **alarms** — `Schedules the vault auto-lock timeout, the clipboard auto-clear, and the periodic background sync/update check. No user data is involved.`
  - **offscreen** — `Creates a minimal offscreen document for exactly one job: clearing the system clipboard after the auto-clear timeout (an MV3 service worker cannot access the clipboard directly).`
  - **scripting** — `Registers and injects the autofill content script on the page the user is working on, so login fields can be detected and filled. It is injected only into origins the user has granted, and it reads form structure only.`
  - **contextMenus** — `Adds a single right-click entry ("andvari") on editable fields whose only action is to open the extension's own popup, so the user can reach their vault from the field they are typing in. It reads nothing from the page and sends no traffic.`
  - **Host permission justification** (mind the current manifest: the only *install-time* host is the
    public andvari server `https://vault.andvaripass.com/*`; the extension picks no server by itself, and the broad `https://*/*` for autofill,
    the person's own server, and `http://localhost/*` / `http://127.0.0.1/*` for a server on their own machine sit in
    `optional_host_permissions`, granted at runtime by the user's own gesture) —
    `vault.andvaripass.com is the public andvari server, used to sign in and sync the encrypted vault. The other hosts are optional and asked for only when the user acts: https://*/* to fill on any site, the user's own server, and localhost/127.0.0.1 for a server on their own machine. Nothing from a page is sent anywhere except a login the user chooses to save, encrypted first.`
- **Remote code:** **"No, I am not using remote code."** (Everything is bundled by esbuild; no
  eval, no WASM, extension-page CSP is `script-src 'self'`.)
- **Data usage — check exactly two** (Bitwarden-precedent, accurate for us):
  - ☑ **Personally identifiable information** (usernames are typically email addresses)
  - ☑ **Authentication information** (passwords, TOTP seeds — the product's purpose)
  - Everything else unchecked. Cards are NOT "collected" by the extension (it only downloads +
    decrypts them locally and copies to clipboard; it never creates/edits/transmits card data).
- **Certifications — check all three:** not sold to third parties; not used/transferred for
  purposes unrelated to the single purpose; not used/transferred to determine creditworthiness or
  for lending.
- **Privacy policy URL:** `https://andvaripass.com/privacy/` (the product site's privacy page; see C).

### Test instructions tab (fill it — credentials NO, instructions YES)

Do **not** provide test credentials: a vault is one household's real credentials, and there is no
signup surface in the extension to hand a reviewer either — accounts exist only by a household
admin's invite. The default server IS reachable from a review environment (the public reference
instance), so the honest framing is "no account to give you", not "no server to reach". Paste this:

```
andvari is the companion client to the andvari password manager. It talks to exactly one server: the andvari server configured in its options, which defaults to the project's public reference instance and can be changed to a server the user hosts themselves. There is no signup in the extension — accounts on any andvari server are created by that household's admin sending an invite — so we cannot supply a test account without handing over a real household's vault. Everything below is verifiable without one.

What you can verify without an account:
1. Install and open the popup — the locked screen renders (email + master password + "Test server connection").
2. Click "Test server connection" — it reaches the configured server and reports the result. Signing in with anything else fails with an authentication error; no other traffic is sent.
3. Open the options page — the server URL is a user setting. Point it at any host and the extension talks only to that one.
4. Visit any login page (for example https://fill.dev) — autofill needs a broad host permission that is OPTIONAL and not granted on install, so with the vault locked and no grant the extension injects nothing, fills nothing and transmits nothing. Grant it from the extension's own prompt and the content script reads form structure only.
5. Observe network traffic: every request goes to the configured server origin and nowhere else. There are no analytics and no third-party endpoints anywhere in the code.

The listing screenshots show the unlocked experience.
```

### Distribution tab
- **Payments:** Free of charge.
- **Visibility:** **Public** from the 1.0.0 submission (before it: **Unlisted**, installable by link, absent from
  search/browse).
- **Regions:** **United States only** (household use; also sidesteps the EU-DSA trader-labeling
  surface entirely). All-regions would also be fine as a declared non-trader.

### Submit + expectations
- A broad web host pattern — even the **optional** one this manifest ships — still draws the in-depth
  review track (typically 1–7 days for a first submission; the justifications above are exactly what
  reviewers check). Unlisted items get the same review as public ones.
- After approval, Chrome installs/auto-updates it **store-signed** — that's the H2 fix for Chrome.
  Record the **item ID + store URL here** when granted.
- **Future releases:** bump the 3 lockstep version files → `npm run package` → Package tab →
  upload the new `andvari-extension-chrome-store-<version>.<n>.zip` → Submit. Each upload must have a strictly
  higher `version`.

---

## C. Privacy policy — **LIVE** at `https://andvaripass.com/privacy/`

From 1.0, the extension's Chrome and Edge listings link to the product site's privacy page. It covers the browser extension in Chrome and Edge and carries the Chrome Web Store's Limited Use statement. Its source is the site's own page, kept with the site outside this repository, so a change to the policy is made there. `docs/legal/privacy-extension.md` held the extension-only policy the 0.x listings linked to; it now points to the site's page.

## D. Store assets (outside this repository)

The store pictures (3× 1280×800 screenshots, the 440×280 promo tile and the 1400×560 marquee) are upload
material for the store dashboards, not part of the extension: they are kept with the store submission kit outside
this repository, which is their one source, and are uploaded from there. The kit, with every field paste-ready,
is kept there too.

---

## After publishing
- Point the extension's update surface at the store/signed artifact (Chrome auto-updates from CWS; Firefox installs the AMO-signed XPI). The self-hosted `/downloads` zip then becomes a fallback only.
- Record the CWS item id + the AMO listing in this runbook for future releases.
  - **CWS item id:** `ndhkgfgkbnfieehncjgegcjhfdbhmmbn` (unlisted) — https://chromewebstore.google.com/detail/andvari/ndhkgfgkbnfieehncjgegcjhfdbhmmbn
  - **CWS visibility:** unlisted before 1.0.0, public from the 1.0.0 submission.
  - **AMO addon id:** `andvari@andvaripass.com` (self-distribution / unlisted), from 1.0 on. The 0.30.0 add-on keeps its old id; 1.0's first signing upload creates the new add-on in the same AMO account.

---

## E. Automated publishing (both stores) — `scripts/publish-extension.sh`

Once the sections above are done manually the *first* time, every subsequent release is one command
from the build host: **`scripts/publish-extension.sh`** (no args → both browsers, version from
`extension/manifest.json`). It uploads + submits to Chrome (Publish API) and signs on AMO
(`web-ext sign`, unlisted). **Local-publish only — never CI** (GitHub Actions cannot run release
builds on this account), matching `scripts/publish-image.sh`.

**Honest caveat:** both stores still *review* every update (even unlisted) — Chrome minutes-to-days,
AMO usually seconds-to-minutes. The script automates the upload + submit, not the review wait.

### One-time credential setup (owner-gated — needs your Google / Mozilla accounts)
Fill these into `~/.andvari/store-publish.env` (chmod 600 — **outside the repo**; template at
`scripts/store-publish.env.template`):

**Chrome (OAuth2 refresh token):**
1. Google Cloud Console → new project → **APIs & Services → Enable APIs → "Chrome Web Store API"**.
2. **OAuth consent screen** (External; add yourself as a test user) → **Credentials → Create OAuth client → Desktop app** → copy the **client id + secret**.
3. Mint a refresh token on a machine with a browser (the loopback OAuth flow — the old copy/paste
   `oob` flow is deprecated). Easiest: `npx --yes chrome-webstore-upload-keys@2.0.1` → paste the client id/secret →
   it opens the consent page → outputs `CWS_CLIENT_ID` / `CWS_CLIENT_SECRET` / `CWS_REFRESH_TOKEN`.
   The version is **pinned on purpose** (audit H63): this tool is handed the store's client secret and
   mints the refresh token that can publish to the household's listing, so it is the one place an
   unpinned `npx <latest>` would hand a fresh, unreviewed npm tree exactly the credential the signed
   manifest exists to protect. Bump the pin deliberately (read the diff) rather than dropping it.
   The publish script itself never puts a store secret on a command line — `/proc/*/cmdline` is
   world-readable — it feeds curl a config block on stdin and hands web-ext the AMO pair through
   `WEB_EXT_API_KEY`/`WEB_EXT_API_SECRET` scoped to that one child (`scripts/publish-extension.sh`).

**Firefox (AMO API key):**
- addons.mozilla.org → **Developer Hub → Manage API Keys → Generate new credentials** → copy the
  **JWT issuer** (`user:…:…`) into `AMO_JWT_ISSUER` and the secret into `AMO_JWT_SECRET`. No browser dance.

### Run
```
cd extension && node package.mjs && cd ..    # build the versioned zips first
scripts/publish-extension.sh --dry-run       # confirm creds + zips resolve, no upload
scripts/publish-extension.sh                 # push BOTH stores at the manifest version
# scripts/publish-extension.sh --chrome --version 0.16.0   # one browser / pinned version
```
Chrome auto-updates installed users once review passes. For Firefox, host the resulting signed
`.xpi` (printed by the script) at the instance's `ANDVARI_DOWNLOADS_DIR` — along with the
`firefox-updates.json` the script emits — so release-Firefox installs the Mozilla-signed build and
auto-updates via the baked `update_url`.

**Then RE-SIGN the downloads manifest (H2 — armed 2026-07-18).** Any release that changes
`/downloads/manifest.json` (new ext version/urls, new deb/msi) must bump `seq` to max(published)+1,
refresh `signedAt` (ISO-8601 UTC), and sign the EXACT final bytes with the ceremony key on the owner
workstation. **Since 2026-08-20 that is one command — `signandvari <version> -Commit <sha>` (the pin
is required since the 2026-10 security review; from 1.0, `ANDVARI_BASE_URL` must also be set, to the
public download origin) — which mints the manifest at the next `seq`, signs it, and delivers the
bundle in the only order the build host tolerates;** see `docs/runbooks/release-signing-keys.md` §0,
with the key locations in its §1. Publish `manifest.json` + `manifest.json.sig` together,
byte-identical to what was signed. Skipping this leaves armed (0.18+) reference-origin installs
showing the muted "update listing couldn't be verified" line — fielded sentinel builds (≤0.17.0 ext
/ ≤0.19.0 desktop) never fetch and don't care. It also leaves the channel **behind** rather than
broken: clients keep reporting the last signed version as latest, which is exactly the state the
reference instance is in at 0.25.0 (seq 7).

### Releases faster than Chrome reviews — the push queue (standard process 2026-07-17)

Chrome refuses a new upload while a prior version is still in review (`ITEM_NOT_UPDATABLE`), and
reviews can take days. When that happens the script does NOT fail: it writes the version to
`~/.andvari/cws-push-queue` (single line, **newest wins** — releasing again before the store frees
up simply overwrites the queue, and the superseded version is never pushed). An operator-side cron
watcher drains the queue by re-running `publish-extension.sh --chrome --version <queued>` until the
store accepts it; on the reference deployment that's `andvari-cws-watch.sh` (every 6 h, notifies on
success or on a non-review failure, silent while waiting). Firefox never queues — AMO signs
unlisted submissions in seconds.

**BATCH releases — Chrome review is per-submission time-to-live (limitation, 2026-07-18).** Every
Chrome Web Store submission is independently reviewed (minutes → days) before it reaches users, and a
new version can't even upload while the prior one is still pending. So each version you push adds a
full review cycle of latency. When several fixes are landing close together, **hold them and ship one
combined version** rather than a rapid 0.16.x drip — one review, not N. (Firefox has no such tax —
AMO signs in seconds and auto-updates immediately, so the asymmetry is worth remembering: a fix can be
live on Firefox the same minute while its Chrome twin waits in review.) Example: the 0.16.4 unlocked-
list layout fix was deliberately held and folded into the 0.17.0 biometric release for this reason.
