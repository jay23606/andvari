# andvari — changelog

<sub>Older entries occasionally cite paths under `ops/` or `docs/{assess,pentest,recon,drills}/`.
Those were never in this repository — they are the reference instance's private, out-of-tree
operational area. Read them as "recorded elsewhere", not as broken links.</sub>

<sub>Every review these notes mention is our own; none of them is an outside audit.</sub>

## 0.30.0 (2026-11-14) — account deletion, and a card goes only where the card belongs · fleet 0.30.0, extension 0.30.0

*This release adds account deletion on the web, Android and desktop, changes where the browser extension fills a
payment card, and moves the Android app's sign-in, unlock and session handling onto shared code that the coming iPhone
app also uses. It also closes weaknesses our own reviews found, four in the server, two in the Android app's autofill
and seven in the browser extension, and stops a lost answer from signing a device out. Nothing in it lets the server
read your passwords. The changes you will see are listed first.*

**What you will notice**
- **Browser extension (Chrome, Firefox): a card is filled only into a payment provider's own card form, and only after
  you tap the card field.** The providers are Stripe, Braintree, Adyen, Checkout.com, Square, Worldpay, Cybersource,
  Authorize.net and Recurly. A shop page that takes the card number in its own form is no longer filled: the popup says
  so, and the copy buttons still work there. When a provider splits the number, expiry and code into separate boxes, tap
  each box once. Firefox fills a card into a provider's frame from version 126 on; older Firefox versions say so and
  offer the copy buttons. Saving a card you type into any page works as before.
- **Browser extension: fields a page hides are no longer treated as sign-in fields.** A field that is invisible,
  transparent, a few pixels wide or placed off the page is not offered for fill or save. If a sign-in page you use stops
  offering your login, please report it.
- **Web app: you can delete your account** (Settings → Delete account). It first shows what will go: the vaults only you
  hold are deleted, and you leave the shared vaults you are a member of. It refuses while you own a vault other people
  still use, or while you are the only admin of an instance that has other accounts; it says which, with a link to fix
  it. To delete, type your email address, your master password and, if you use two-step sign-in, a code. Back up your
  vault first: deletion cannot be undone. Afterwards the browser forgets the account and you are signed out.
- **Android and desktop: you can delete your account from Settings too**, with the same preview, the same checks (the
  account's email address, your master password, checked on the device first, and a two-step code if you use one) and
  the same refusals as the web. An answer that is lost on the way is never taken for "deleted" or "not deleted": the
  app offers to check.
- **After an account is deleted, the device is left as a fresh install** (web, Android, desktop): the app forgets the
  account and its server (the address, the vault copy, quick unlock, the session) and starts at the server screen. When
  the account is deleted from another device, the Android app signs out at its next contact with the server ("Your
  session ended — sign in again."), and the desktop app at its next unlock.
- **Android: when the server ends your session, the app signs out at once.** If the server refuses to renew the
  session (the device was signed out from another device, or the account was deleted), the app now locks, removes this
  device's copy of the vault and returns to the sign-in screen straight away instead of at the next unlock. Changes
  made on that device while offline and not yet synced are lost in that case.
- **Android: a payment card goes into an app only after you confirm it in andvari.** In an app that is not a browser
  andvari trusts, tapping a card in the autofill list opens andvari's own window. It names the app (its name, package,
  where it was installed from and its signer) and the card (its name, brand and last four digits), and fills that one
  card when you tap Fill. It asks every time; no app is remembered for cards. In Chrome and the other browsers andvari
  trusts, one tap on a card still fills it.
- **Android: cards are offered only when you tap a card field**, in apps and in browsers. Tapping a user-name or
  password field shows your logins only.
- **Android: a login saved for an app is no longer offered on a web page shown inside that app** (for example a page
  opened in the app's own browser), unless the page belongs to one of the same login's own web addresses. The app's own
  sign-in screen fills as before.
- **A device is no longer signed out because an answer was lost.** When an app asks the server to renew its sign-in and
  the answer does not arrive (a dropped connection, a timeout, two requests at the same moment), the server now gives
  the same answer again for 60 seconds instead of treating the repeat as a stolen token. Before, the device was signed
  out, and the Android app then removed its copy of the vault, with any offline changes not yet synced.
- **Android: moving and copying items between vaults.** An item in a vault you can only read now offers "Copy to
  vault…". A vault whose key this device has not verified is no longer offered as a destination. A move cut short by a
  lock or a lost connection is finished later, and only once a sync shows the copy is in the destination vault; the
  messages now say when an item ended up in both vaults.
- **Android: actions that wait for the server give up after about a minute** instead of waiting indefinitely. A first
  sync that times out shows "Offline — showing cached data".
- **Android and desktop: attachment names are cleaned before they are shown or offered as a file name to save.** Folder
  parts, control characters and the invisible characters that can reverse how a name reads are removed, `:` becomes
  `-`, and a name is cut to 120 characters, keeping its extension. The stored file and your backups keep the original
  name.
- **Android and desktop: the personal-vault notice tells one vault from two of the same name.** On a device's first
  sign-in, when the account's record and the server name the same vault, the notice asks you to confirm that one vault
  on this device (it no longer reads "Your account's personal vault is Personal, but the server sent Personal."). When
  they name two vaults it says so, and every vault offered shows its item count, when it was created and last changed,
  and the end of its id. Devices that already confirmed their personal vault see nothing new.
- **Browser extension: the save prompt reads the password you typed**, not a hidden trap field a page places next to it.
- **Browser extension: a card is filled into one payment form only.** If you tapped card fields in two different payment
  forms on one page, nothing is filled until you choose again; the popup says so and offers "Start over".
- **Sharing: a vault handover is shown as verified only for an offer your account made.** If the server reports that a
  vault you own passed to someone else without such an offer, the apps keep your ownership record and warn you. "Make
  owner" is offered only for a member you verified on that device.
- **Browser extension: the popup fills a login only into the page it showed.** If the tab moves to another address
  while the popup is open (a redirect, or a switch from http to https), a click on a login fills nothing and the popup
  says "andvari wouldn't release this login for this page — try again from the popup." Reopening the popup on the new
  page works. In normal use nothing changes.
- **Browser extension: setting up quick unlock stops if the vault locks meanwhile.** If you press Lock or Sign out, or
  the vault locks by itself, during the second or two a PIN setup takes or while the Windows Hello / Touch ID prompt
  is up, the setup does not finish and the popup says "Unlock andvari first to set up quick unlock."

**Security fixes**
- **Card fill:** a saved card could be filled into a shop page's own form, where every script on that page, including a
  compromised third-party script, could read it, and into card fields the person could not see. Cards now go only into
  a payment provider's own frame, only into fields you can see, and only after you choose the field.
- **Attachment names:** a name could use invisible direction characters to make a file look like a different type (a
  program shown as a document). Those characters are no longer shown, and are not used in the suggested save name.
- **Android:** the account's keys are wiped from memory when the vault locks or the account is replaced, and a sign-in
  that the app never stores is ended at the server instead of being left open until it expires.
- **Android autofill, found by our own security review on 2026-11-15:**
  - **Payment cards:** any app that is not a browser could receive every saved card (number, expiry, security code,
    cardholder name and postal code) after one unlock, without the person picking one. An app could show card fields
    nobody sees on a sign-in screen, and could later ask andvari again for the same answer, without a prompt while the
    vault was open. Now no answer to such an app carries a card's details: each card goes only through andvari's own
    confirm, one card at a time; the unlock's answer carries only what the app may fill without a confirm (its own
    logins, for an app andvari vets); and an unlock answer can be used once only.
  - **An app's login on a web page:** a login saved for an app was offered to any web page that app showed, so a link
    opened in the app's own browser could collect it. It is now offered there only for a page of the same login's own
    web addresses.
- **Browser extension, found by two of our own reviews on 2026-11-16.** Three were found first (1 to 3); the other four are in
  quick unlock (4 to 7). Fixes 1, 2 and 4 to 7 were in 0.29.1 too, in Chrome and Firefox. Fix 3 is in the Safari build
  only, which is new since 0.29.1 and is not among this release's downloads. None of the four quick-unlock faults lets
  a web page or an outside attacker read a password.
  1. **A login could be filled into a page the popup never showed (Chrome, Firefox).** A web page you clicked on could
     open a site's sign-in page in a new tab, and then move that tab to an address of its own while the andvari popup
     was open on it. The login you then picked in the popup was filled into the moved page, which could read it. It
     needed you to visit that page and click on it, open the popup on the tab it opened, and pick the login just after
     the move. Fixed: the popup fills a login only while the tab is still on the page it showed.
  2. **A save or a sync answered after a sign-out could land in the next account (Chrome, Firefox).** With two andvari
     accounts in one browser: if the first account saved a new login and, while the save was on its way to the server,
     signed out and the second signed in, the new login and its password were added to the second account's list and
     offered on that site. A sync on its way at that moment emptied the second account's list until the next sync. It
     needed the second sign-in to happen before the server answered: normally well under a second, but a server can
     hold its answer back as long as it likes. Fixed: an answer that arrives after its session ended adds nothing; the
     save itself still lands in the first account, which shows it at its next unlock.
  3. **Safari: Lock did not cancel a fill or a copy waiting for Face ID.** If you pressed Lock while Face ID was up for
     a fill or a copy, the login or card details were still filled or copied after the vault had closed. Nobody else
     could cause it. Fixed: a Lock pressed during the prompt cancels the fill or the copy.
  4. **Quick unlock kept an old sign-in after a master-password sign-in.** When you chose the master password instead
     of the PIN, the quick-unlock storage kept the previous sign-in's tokens until the next lock. Nothing used them, and
     only code running inside the extension can read that storage. It happened every time; nobody needed to do
     anything. Fixed: they are removed at the sign-in.
  5. **A late answer to a PIN unlock could replace a newer sign-in.** If the server answered a PIN unlock slowly and
     you meanwhile used "Use your master password instead" and signed in, the late answer replaced the new sign-in's
     tokens. The open vault then talked to the server as the earlier sign-in; if that was another account, the open
     account's list emptied at the next sync and its saves failed until it signed in again. It needed the server's
     answer to take longer than a whole master-password sign-in (a few seconds); a server that delays on purpose can
     make that as long as it likes. Nothing of either account was disclosed. Fixed: the late answer is ignored.
  6. **Setting up quick unlock went on after a lock or a sign-out.** A lock, a sign-out or the automatic lock during
     the second or two a PIN setup takes, or while the Windows Hello / Touch ID prompt was up, did not stop the setup.
     After a sign-out, which should remove all quick-unlock data, a new quick-unlock record for that account stayed in
     the browser, and the next master-password sign-in to that account turned quick unlock back on without you
     finishing its setup. It needed nothing from anyone else. Fixed: the setup writes nothing once the vault has
     locked or signed out.
  7. **A PIN unlock and a master-password sign-in at the same moment could mix two sign-ins.** One account's open vault
     could run on another account's tokens (its list emptied at the next sync and its saves failed), or the sign-in
     could open the vault with no connection to the server (nothing synced or saved until you signed in again, and
     quick unlock switched off at the next lock). It needed both to be started in the same few seconds in one browser,
     for example typing the PIN and then using "Use your master password instead" while the PIN unlock was slow; a
     slow server widens that window. Nothing was disclosed. Fixed: the unlock that finishes last stays open, on its
     own sign-in.
- **Server, found by our own security review on 2026-11-15** (none of these lets anyone read a vault; they are about keeping the
  server up and the guessing limits real):
  - A sync request could make the server build a very large answer in memory, and store copies of an item's encrypted
    content in its sync journal for 180 days outside every quota. An answer now carries each stored item at most once
    and at most 8 MiB of them; the journal keeps outcomes and ids only, and at most 1,000 rows per device.
  - Requests to addresses that do not exist could each add a permanent entry to the server's metrics, slowly using up
    its memory. They now share one entry.
  - Sign-in attempts for one email address sent at the same moment from many addresses all got a password check before
    the lock counted them. Each attempt is now counted before the check, so the lock after five failures holds.
  - Every per-address request limit counted each IPv6 address on its own, though one home connection usually has
    millions of them. The limits now count an IPv6 address by its /64 network.

**For self-hosters**
- **Schema v16 and v17, applied automatically at the first start, forward only.** v16 adds `retired_ids` (a deleted
  account's id and audit pseudonym can never be registered again); v17 adds `mutations.userId` with an index and fills
  it from the journal once. Back up `./data` before upgrading: going back to 0.29.1 means restoring that backup.
- **New endpoints:** `GET /api/v1/account/delete/preview` and `POST /api/v1/account/delete` (spec 03 §13). Deletion is
  rate-limited to 5 per hour per account and refused on the emergency (break-glass) origin.
- **What deletion keeps:** the account's data is removed in one transaction. Security audit rows about it are kept under
  a random pseudonym, with its devices under fresh random ids, and the janitor deletes them 90 days later.
- **An instance whose last account is deleted opens for bootstrap again.** Every invite is cleared, and a start with no
  account re-creates the bootstrap invite from `ANDVARI_BOOTSTRAP_TOKEN` (72 hours). Without that variable no invite
  exists. An instance that has accounts is not affected.
- **Per-IP rate limits key an IPv6 client on its /64** (an IPv4-mapped address on its IPv4 address). Audit rows keep
  the full address.
- **The push journal (`mutations`) keeps no vault content.** Rows written from 0.30.0 on hold the outcome and, for a
  conflict, the stored item's ids and revs; a replayed conflict reads the item back from the live row or its history.
  Rows written before the upgrade keep their item until they age out. Each device keeps its newest 1,000 rows (the
  180-day limit still applies), and a delete of an item that never existed is not journaled.
- **Request metrics:** a request that matches no route is tagged `route="n/a"`, and an unknown method `method="OTHER"`.
- **Refresh grace (spec 03 §2):** a repeat of the same `POST /auth/refresh` within 60 seconds of the rotation gets the
  identical reply, audited `refresh_grace`, while the pair it minted is untouched (its access token unused, its session
  neither revoked nor refreshed). Anything else is reuse and revokes the device, as before. Held in memory only: a
  restart forgets it. The reply's shape is unchanged.
- No new settings, and the minimum client version is not raised: 0.29.1 apps and extensions keep working against this
  server. Update the server first; the web app's delete page needs it.

**Under the hood, for readers**
- The session layer (sign-in, unlock, quick unlock, token refresh, the purge on a definitive refusal, the server switch)
  is now one implementation in the shared core (`core/client/session`), which Android uses and the iPhone app will.
  Vault move and copy rules (`VaultMoves`) and attachment-name cleaning are shared the same way.
- Card fill's rule is written down as a threat model (`docs/design/2026-11-09-ios-app.md`), and a build flag
  (`CARDFILL`) decides per target whether the card path is bundled at all; the Chrome and Firefox builds keep it.
- The iPhone app (`app-ios/`) and its Safari extension build are in testing and are not part of this release's
  downloads.
- Built with Kotlin 2.4.21 (from 2.1.0).

## 0.29.1 (2026-10-26) — the server keeps its own bounds · fleet 0.29.1, extension 0.29.1

*Our own security review 2026-10 continued with a scan of the server alone, at 0.28.1, and an adversarial
review of every fix. Nothing in it changes what the server can read: it still holds only ciphertext.
What it found is a set of places where the server trusted a well-behaved client to stay within
bounds it never enforced, two places where a correct answer said more than it should, and one where
deleted key material lingered on disk. No shipped client is affected by the new limits; you should
notice nothing, except the two items listed first.*

**What you will notice**
- **Emergency (break-glass) origin: repeatedly signing in with an account that has no one-time code
  enrolled now counts toward the same temporary email lockout as repeated wrong passwords.** Before,
  that refusal was exempt, so a correct password could be confirmed from any number of addresses
  without ever presenting a code. Enroll a code before relying on the emergency origin.
- **Changing your password, replacing your recovery phrase and re-designating your personal vault
  take effect only if your password was not changed by another device, a recovery or an admin in the
  meantime.** Otherwise the request is refused with `credential_changed` and nothing is written; sign
  in again and retry.

**Also fixed**
- The server refuses an item whose attachment list is longer than 256 entries, repeats an id, or
  names an id in a non-canonical form, and a push whose mutation id is empty or longer than 64
  characters, before storing anything. No shipped client sends either shape.
- An attachment id that belongs to another vault is answered the same way as an unknown one on a
  push; an upload under such an id is refused and recorded in the audit log.
- A sign-in or pre-login with an email address longer than 254 characters is refused up front.
- The web app and the browser extension restart their live-update reconnect delay only once the
  server has actually answered on the new connection. A connection that kept dying right after
  opening used to reconnect every second and could run into the server's per-account limit.

**For self-hosters**
- **Deleted key material is zeroed on disk.** The database runs with `secure_delete` on, and every
  path that destroys or replaces key material (an org-key rotation's purge of retired escrow blobs,
  a re-seal, a password change, a recovery, a vault purge) flushes and truncates the write-ahead log
  afterwards. Backups taken before a rotation still contain the retired-key blobs: rotate them out
  as part of a stolen-sheet response.
- The server reads the client address from the LAST `X-Forwarded-For` line a trusted proxy sends,
  so a front that appends its own header line (HAProxy `option forwardfor`) is handled like one
  that merges. `docs/self-hosting.md` says what a front must do.
- `PUT /usage`, `PUT /escrow/self` and `POST /events/ticket` are rate-limited per account
  (60, 10 and 60 per minute).
- The schema stays at v15 and the minimum client version is not raised: the compatibility window
  stays open.

**Under the hood, for readers**
- *Credential epoch (spec 03 §5):* every password-set path writes a fresh salted verifier, so the
  verifier string is the epoch. The password-gated writes compare-and-swap on it and on a live
  session inside the one write transaction; a lost race is audited as `credential_changed`.
- *Accepted residuals (spec 05 T11, R4):* for an enrolled account, a correct password without a code
  still answers `totp_required` before the uniform 401, because every client renders the code field
  off that signal; always asking for a code is a wire change deferred to the next format-changing
  release. Attachment ids are one global namespace, so a former member can still learn whether an id
  it once knew still exists; closing that needs vault-scoped ids.

## 0.29.0 (2026-10-23) — what a web page can reach · fleet 0.29.0, extension 0.29.0

*Our own security review 2026-10 scanned the whole repository at 0.28.1, then reviewed every fix adversarially
until the reviews came back clean. Most of what it found is about one question: what can a hostile or
compromised web page reach inside the browser extension? Before this release, a compromised page
could write the extension's ordinary storage, which held the chosen server and the update offer. The
extension now keeps everything it trusts where pages cannot reach, and seals what it keeps between
restarts. Nothing in this release lets the server read your passwords. The changes you will see are
listed first.*

**What you will notice**
- **Browser extension: if you use your own server, the extension asks you to confirm it once after
  this update.** Until you confirm it in Options (or choose "Not mine" to use the default server),
  the extension signs in nowhere and contacts no server, the default included. Extensions that use
  the default server see nothing new.
- **Browser extension: you unlock once more after the update.** Unlocked state from 0.28.x is not
  carried over.
- **Browser extension in Firefox with "Never remember history":** the extension cannot keep a server
  choice there, so it uses the default server, and quick unlock (PIN or device) is not offered. The
  vault locks when Firefox suspends the extension after a short idle period.
- **Web vault: on a browser where the offline copy is off, locking ends your session with the
  server.** Unlocking again is a full sign-in: your password, and your 2FA code if you use one. A
  browser with the offline copy on behaves as before. A new tab signs in on its own.
- **CSV export: a cell that a spreadsheet would run as a formula now has to be acknowledged before
  the download starts,** on web, desktop and Android. The warning names each cell by item and field
  ("Password of …"). The exported values stay exactly as stored, so the file still imports into
  another password manager.
- **Android: filling a login into an app that was not installed by the Play Store asks you once.**
  The prompt shows the app's package, its installer and its signing certificate, and names the login
  it would fill. Once you confirm, that app (with that signer) fills without asking again on this
  device. Apps from the Play Store and system apps fill as before.
- **Desktop: copied passwords, card numbers, codes and the recovery phrase are kept out of clipboard
  history,** including Windows clipboard history, Windows cloud clipboard and KDE's Klipper. The
  30-second clear stays.
- **Desktop and Android: cancelling an invite link while a new vault is being created can no longer
  leave that server's sign-in saved under your old server.** The Cancel button and the invite field
  are disabled while the vault is created.

**Also fixed**
- The browser extension only accepts unlock, PIN, quick-unlock, lock, sign-out and card-list
  requests from its own popup and pages, never from a page's content script.
- The browser extension's update link only ever points at the default server's `/downloads/`, and
  it is checked again each time it is shown.
- Android: the item editor no longer puts notes, attachment keys, passwords, codes or card numbers
  into the state Android saves when it pauses an app. The Autofill-status screen's screenshot
  exemption no longer uncovers the notices above it.
- Desktop and the browser extension cap the size of the update manifest and signature they read.
- An offline edit is no longer lost when saving it is refused after other queued edits were folded
  into it (core, used by desktop and Android, and web).
- Removing a contact pin, or pinning again, now wins over an older copy from another device even when
  the devices' clocks disagree.
- `backup-cli verify` and `recovery-cli verify` print names from a backup with every control
  character escaped, so a shared item's name cannot rewrite your terminal. `backup-cli extract`
  refuses two attachment names that would be one file on a case-insensitive filesystem, instead of
  writing over the first.

**For self-hosters**
- **`deploy/bringup.sh` no longer lets Docker log the org recovery seed.** The keygen runs with
  `--log-driver none`. If you generated your org recovery key with an earlier `bringup.sh` on a host
  whose Docker logs are kept (journald, syslog or a log shipper), treat that seed as exposed to
  whoever can read those logs or their backups, and remove it from them.
- **The data directory is owner-only.** The container entrypoint sets `/data` to 0700 and the
  database files to 0600, with umask 077, and `bringup.sh` creates `./data` with mode 700. Run
  host-side backups of `./data` as root (or, under rootless Docker, as the mapped uid).
- Purging a vault also clears its stored signed grants.
- The schema stays at v15 and the minimum client version is not raised: the compatibility window
  stays open.

**For maintainers: the release signing ceremony**
- `signandvari` takes a required `-Commit <sha>`, fetches only the release tag and never forces it.
  It refuses a release that does not descend from the last commit this workstation signed.
- Before it checks anything out, it shows what changed since that commit: a stat, the commits, then
  the full diff, all escaped and paged. Only trees that never run on the signing workstation are
  left out, and they are counted. The checkout runs with no hooks and no LFS filters, and every
  reviewed file is checked byte for byte before you type the version to continue.
- It is installed outside the repository, so the first run needs a one-time install of the new
  script. See docs/runbooks/release-signing-keys.md §0. It needs Git 2.42 or later on the signing
  workstation.

**Under the hood, for readers**
- *Extension trust state (spec 05 A15):* the server choice, item homes, the personal-vault wrap, the
  update offer and its anti-rollback sequence live in the extension origin's IndexedDB, written only by
  the service worker. `storage.local` is locked to extension pages on Chrome 140+. A value found in
  `storage.local` at the upgrade from 0.28.1 or older is migrated once, and a non-default server is
  never adopted from it: it is only offered for confirmation.
- *Sealed session custody (spec 05 A16):* every secret-bearing `storage.session` record (the unlocked
  session, tab state, the quick-unlock record and known logins) is sealed with AES-GCM under a
  non-extractable key held in IndexedDB. The additional data binds the record's kind, server origin
  and a custody epoch that every lock advances. The key is replaced when the browser reports a new
  session. A record that does not open is treated as absent. Without IndexedDB nothing secret is
  kept between restarts.
- *Sender gate (spec 05 A14):* every message type is classified at compile time as one a content
  script may send or one only extension pages may send.
- *Web tokens (spec 05 A14):* without the offline copy, tokens live in sessionStorage for the tab and
  are revoked and dropped at lock. A refresh in flight cannot restore a dropped pair. A sign-in binds
  the server's userId only after unlock succeeds.
- *Android app fills (spec 05 A14):* "Play" means the installer `com.android.vending` is itself a
  system app. The app's identity always comes from the package manager on the service side. The app
  needs a launcher-intent `<queries>` entry to see the app it fills, and HIDE_OVERLAY_WINDOWS to hide
  overlays while the prompt is shown.
- *Removal proofs (spec 01, spec 05 A13):* a consumed removal nonce keeps the earliest time any
  device recorded. A replayed v1 removal proof gets the same window treatment as v2.

## 0.28.1 (2026-10-19) — who you add is who you verified · fleet 0.28.1, extension 0.28.1

*A follow-up pass of our own security review 2026-10 went over the 0.28.0 fixes, again assuming the vault
server is hostile. It found no way for the server to read your passwords. It found a few places
where the server could still steer a decision you make: whom you add to a vault, which vault the
browser extension saves into, and which server the desktop and Android apps go back to after an
invite link. All of it is fixed. The changes you will see are listed first.*

**What you will notice**
- **Adding someone to a vault confirms them by the email you typed when you verified them.** It
  never uses the name the server shows. If the account the server finds does not match the person
  you verified, the add is refused, and no confirmation can override it.
- **A person you verified before 0.28.1 must be verified again, once, before you can add them.**
  Older verifications did not record the email you typed, so the app asks you to verify that person
  again, with the email already filled in. After that, adding works as before. Lists of members now
  show the stored label as "the name shown when you verified them".
- **The browser extension names the vault it will save or update into.** Before updating a login in
  a shared vault, it warns that everyone who holds that vault can read the change. It never saves
  into a personal vault you have not confirmed on this browser profile.
- **Desktop: after a restart you sign in again until you answer the storage prompt with yes.** The
  app keeps your sign-in only in memory until then. If you or your organisation declined, it always
  stays in memory and you sign in after each restart.
- **Cancelling a pasted invite link always returns to the server you last signed in to,** on desktop
  and Android, even when you pasted a second link before cancelling. Sign-in and account recovery are
  refused while the app is pointed at a server you have not confirmed yet.
- **Android: quick unlock asks for your password if the device clock moves backwards.**

**Also fixed**
- Your app now ties its own identity to your account's email. If an account is deleted and a new one
  is registered with the same email on the same server, a device that unlocked the old account
  refuses the new one instead of treating it as you.
- When the server withholds your personal vault's key, or sends one that does not open, the app no
  longer puts its cached copy in force on its own. A change of personal vault made on another device
  is always shown to you for one tap.
- Upgrading old device-local trust records no longer wipes them when the old text happens to look
  like JSON.
- Desktop and Android ignore a security-policy reply that arrives after you switched servers, and a
  policy check that hangs gives up after 15 seconds.
- Copying everything to your personal vault (the vault-delete rescue) refuses cleanly when no
  personal vault is in force, and a very large copy stops with "run it again" instead of running
  without limit. Progress is kept.
- The browser extension shows a refused, malformed id at sign-in as a tampering warning, not as
  "try again". The web app recovers from a malformed cached row instead of stopping every sync.

**For self-hosters**
- Nothing new beyond the 0.28.0 notes. The server is unchanged in this release, the schema stays at
  v15 and the minimum client version is not raised: the compatibility window stays open.

**Under the hood, for readers**
- *Add-member identity (spec 01 §6, spec 05 R14):* a contact pin records `email`, the normalised
  address the person typed to look the contact up when the ceremony ran. It is never taken from a
  server value, so enrol-link, members-list and invitation pins carry none, and pre-0.28.1 account
  state stays byte-identical. `addIdentity` returns `match`, `mismatch` (the looked-up account's pin
  records another email, or another pin records the typed one), `legacy` (a pin with no email:
  refused, re-verify) or `unpinned`, and the check is repeated at signing on both engines. The
  self-identity pin is bound to the account email too.
- *Personal designation (spec 05 R14(e)):* an absent or unreadable served wrap, with a cached wrap that
  differs from the designation, is PROPOSED with nothing in force. The silent "designation equals
  served" arm is gone, and applying a wrap preserves PROPOSED. A 17-row decision table in
  `personalwrap.json` runs on core, web and the extension. A rollback to an intermediate state above
  the high-water mark is not detectable, and the spec now says so.
- *Extension:* a served personal wrap's key is installed only on the in-force branch; a write with no
  role entry fails closed; the save banner's named vault is the only one a commit honours, and it is
  kept in the worker.
- *Origin and session (spec 05 T3, R10):* the restore point of an invite-link switch is captured
  once; a new core `OriginProbeFence` tags every policy reply with its origin and a generation; desktop
  tokens persist only when `orgAllowed && consent == true`. No DPAPI-backed store exists yet; spec 05
  T3 records it.
- *Android quick unlock (spec 01 §8.1):* freshness is decided by `BOOT_COUNT` when both sides know it,
  the 5-minute clock-skew allowance is removed, and a belt fails closed after 30 days of uptime past
  the stamp. Two residuals are recorded in spec 05: a stamp without a boot count falls back to the
  clock-derived reference, and a long power-off with the clock stepped back before boot is not caught.
- *Trust records:* a JSON array is decoded strictly, a JSON object is refused whole, and anything else
  falls back to the legacy line parser. Malformed vault meta is refused and a rename writes a clean one.
- *Release tooling:* the signing workstation's preflight now proves the update-signing key is openable
  by the account that runs the ceremony.

## 0.28.0 (2026-10-15) — the server is no longer trusted with your keys · fleet 0.28.0, extension 0.28.0

*Our own security review 2026-10 checked every platform again, this time assuming the vault server itself
is hostile. It still found no way for the server to read your passwords. But it found several
places where a hostile server could hand your app a key or a label and have it believed: a shared
vault's key, the recovery copy of your account, which vault counts as "personal", and the notice
that someone left. In the browser extension it also found a way for a web page to trick the
login dropdown into filling a saved password. On Android, another app could ask for logins under a
false name. All of it is fixed. Shared keys and recovery copies now carry the sender's signature,
and your devices remember what they have already checked. A few one-time prompts come with that.
They are listed first.*

**What you will notice, once, after you update**
- **Some shared vaults may show as read-only for a while.** A shared vault in the older format
  shows read-only on a device until you accept it or the vault's owner re-issues it. Until then it
  is missing from the browser extension. Nothing has been lost. Owners: verify each member once
  (one tap per member) and re-share. Each re-share is one confirmation per member.
- **A "re-seal your recovery copy" card.** Everyone sees it once. It moves your account's recovery
  copy to the new signed format.
- **Every new device and browser profile confirms its personal vault once.** The browser extension
  cannot save new logins until you do this.
- **Contact verification is per device.** Verifying a household member on your phone does not count
  for your laptop. Each device asks once per contact.
- **Leave and removal notices.** If someone leaves a shared vault from an app that is not updated
  yet, your updated devices show "Didn't do this? Tell your admin". If that person really left, you
  can ignore it. If you are still on 0.27.0, you may see a warning when someone is genuinely
  removed. Updating clears it.
- **A vault that reports a key mismatch** recovers when you leave it and the owner adds you back.
  This can also show up once if a device trusted a bad key before the upgrade. In that case the
  owner's genuine re-share is what shows the mismatch.

**The serious ones**
- **Browser extension:** a web page can no longer cover or overlay the login dropdown to trigger a
  fill. Fills from a page are tied to the page's own site. On Firefox, where the browser cannot
  report whether the dropdown is covered, in-page fills point you to the toolbar button.
- **Android autofill:** the app that asks for a fill is checked when the fill request is created,
  so another app cannot claim to be your browser. Card fills go only into the field you are in.
- **Shared vaults and recovery:** the server can no longer slip in a vault key, a recovery copy, a
  "personal" label or a "left the vault" notice that your app accepts. Each one is now signed by
  the person it comes from, bound to who it is for, and checked against what your device already
  remembers.
- **Master password breach check:** it no longer sends anything derived from your master password
  or backup passphrase to the server. The check for item passwords stays. The server's stored
  check results are deleted.

**Autofill, sharing and polish**
- Autofill matching is stricter: a browser's own package name never matches as an app, and the
  extension no longer reads one-time codes from page text.
- Data from other household members is checked before it is shown: malformed items are set aside
  instead of breaking the list, the CSV formula warning covers every column, and a bad attachment
  size is refused.
- Fingerprints you compare by eye are now 128 bits (32 hex characters), and the recovery key is
  compared in full.
- **Desktop, Arch Linux:** a native pacman package, `andvari-<ver>-x86_64.pkg.tar.zst`, ships beside
  the `.deb`, signed with the same release key. Install it with `sudo pacman -U <file>`, as
  `dpkg -i` is for the deb. The desktop app checks for updates against it on Arch-family systems.

**For self-hosters: read before you upgrade**
- **Ship the server and every client together.** The schema moves to **v15**. The compatibility
  window stays open in this release: older clients keep working and the server minimum client
  version is unchanged. The next release closes the window.
- **The server refuses to start** if `ANDVARI_RECOVERY_FINGERPRINT` is not
  `sha256(ANDVARI_RECOVERY_PUBKEY)`. The error prints the expected value. Fix the environment
  before you deploy. Do not relax the check.
- **The device-local trust-record migration is one-way.** The first unlock after the upgrade
  rewrites every trust record on the device as JSON. A pre-0.28.0 build reads them as empty, and its
  shared vaults look unaccepted until they are accepted again.
- **Retire every `recovery-cli` jar built before 0.28.0.** Older jars open recovery copies without
  the identity check. From this release on, the CLI and the app are version-coupled. Run a recovery drill with
  the new jar.

**Under the hood, for readers**
- *Grants and escrow (spec 01, 04):* vault-key grants and escrow blobs are sign-then-seal, using
  Ed25519 over a strict `SignedStatement` codec with recipient id, vault id and a purpose tag inside
  the signature. Escrow v2 is bound to the user being recovered. v1 grants are accepted read-only
  ("Accept anyway") during the window. v1 escrow stays openable only under the identity check.
  Re-issue is never automatic: owner-only signing needs a UVK-authenticated owned-vaults record, and
  each re-share is a per-row owner confirmation. The issued-grants record is display only.
- *Key precedence and item homes (spec 02 §7.2):* the UVK-wrapped vault key is canonical and a
  server-delivered key never outranks it. A v1-seal-only key is never self-wrapped. Each device
  records an item's first vault, quarantines a later row under another vault, and seals item
  plaintext only through one provenance-bearing helper.
- *Account state and personal vault (spec 05 R14):* "personal" is a signed, client-held property of
  the account state, with a high-water mark and a sealed copy in device state, never a server label.
  Re-designation needs a fenced in-session password proof. Contact pins are pairwise and per device.
  The admin pin needs a typed code plus an in-person affirmation.
- *Removal proofs v2 (spec 05 R16):* single-use nonces and a freshness window, required for every
  removal including "left". No v1 dual-send. A proof-less "left" is shown with the "Didn't do this?"
  qualifier.
- *Untrusted ids:* server-supplied ids are UUID-validated at the wire on every client, path segments
  are refuse-then-encode, and device-local trust records are strict JSON (see the one-way migration
  above). Retired-key `escrow_legacy` rows are purged at startup and no longer served.
- *Server hardening:* WebSocket frame and upgrade-body caps; a blank bootstrap token counts as unset
  and a short one refuses start; first TOTP enrolment needs the current auth key or a fresh password
  login; login re-checks the verifier inside the session-mint transaction; every recovery-verify
  failure is audited; a 2 MiB item cap, a 128 MiB per-user live-item quota and a push rate limit;
  the breach relay is stateless (the schema drops `hibp_cache` under `secure_delete`). Web sign-out
  refreshes then revokes, and says so when it cannot confirm the revocation.
- *Residuals carried into the next release:* the grant-to-vault-authority binding (spec 05 R15(f)),
  a fresh device's first-verified-key trust, and the offline-across-replay wording (R16). The next
  release closes the compatibility window and raises the minimum client version once no legacy
  grants remain.
- *Packaging:* `scripts/build-linux.sh` builds the deb and the Arch package from one Gradle run and
  proves they carry the same application jar. The deb's `Depends:` are translated to Arch names
  (an unknown name stops the build), and both packages are detach-signed as armored `.asc` (never
  `.sig`, which pacman would check against its own keyring). The signed update manifest gains an
  additive `linuxArch` entry (`version`, `url`, `sha256`). `release-spec.sh`, `prestige-release.ps1`,
  `signandvari.ps1`, `gh-release.sh` and `prune-artifacts.sh` carry it. Every existing manifest key
  is unchanged. The web "your other devices" card gains an Arch Linux row.

## 0.27.0 (2026-09-14) — the third audit, closed on every platform · fleet 0.27.0, extension 0.27.0

*A full audit of every platform — the third — found no crypto defect and a long list of the same
shape as last time: a fix that shipped its first leg and not its last. The serious ones: a browser
page could keep the extension unlocked and quietly test passwords against your vault; one bad
attachment reference could stop a device syncing until you signed out; a change-password form saved
the old password instead of the new one; and a change made in the same instant a device reconnected
could go unnoticed until the next one. All fixed, on every client, with a test for each — and the
twenty-five decisions the audit left to the household are decided and shipped too.*

**The serious ones**
- **Browser extension:** a web page can no longer hold the vault unlocked or test guessed passwords
  against it — the password-reuse check now needs you to actually type, from the page you are on, at
  most once a second. A card update that conflicts with another device keeps both versions.
- **Sync:** a stale attachment reference is refused for that one item instead of blocking every save
  behind it; large imports go up in bounded batches; a change made while a device was reconnecting is
  caught up on every client; and editing the same item twice offline is one save, not a junk
  "(conflict)" copy of your own draft.
- **Autofill:** change-password forms now save the *new* password on the phone and in the extension;
  the phone no longer fills the old password into the new-password box; sites with international
  names match the way browsers spell them; and a box named "otp" or "2fa" is never treated as a
  password field even without a hint.

**Honest copy, and polish across all four clients**
- An offline save on the phone or desktop appears in the list immediately, and the message is true
  for the kind of vault you have. A damaged or newer-version account row now says so instead of
  "wrong password". The desktop app stops at start if its encryption library will not load and tells
  you — instead of "Sign-in failed" at the password field. The "last used" ledger never overwrites the
  household's copy with one device's guess and is trimmed after every sync.
- The verification run offers "open the item" or "generate a new password" after a wrong-password
  verdict; admin device counts distinguish signed-out from live; the breach column stops asserting a
  verdict about a password that no longer exists; screen-reader announcements, contrast, focus and
  copy fixed in dozens of places; one loading/empty idiom, one back link, inline two-step confirms
  instead of browser dialogs; printing hides secrets; an Appearance setting in the extension; the
  brand mark in one geometry everywhere plus a web app manifest for "Add to Home screen"; auth
  screens capped for foldables and tablets; real package metadata on the Linux and Windows installers.
- Diagnostics: the desktop writes `~/.andvari-desktop/diagnostic.log` (owner-only, bounded, no vault
  material; safe to delete) and About names it.

**Sharing, recovery and the household**
- Removing a member now sends the proof every client checks, so the removed device sees a plain
  "you were removed" instead of a "server may be misbehaving" warning. A vault that reached you by
  invitation can never become your personal vault. A pasted invite link's fingerprint is ignored on
  every client until it arrives by app link or QR — the only channels that prove a handover.

**Under the hood, for self-hosters and readers**
- Master-key material is wiped after use on web as it was on the natives. The server heals a
  mis-sized KDF policy, bounds every registration field, rate-limits and audits the admin recovery
  path, and writes with `synchronous=FULL`. Reverse proxies are trusted only from
  `ANDVARI_TRUSTED_PROXY_CIDRS` (default loopback). The KDF re-key routine is one implementation.
- The web and extension suites now run in GitHub Actions; the doc-leak, PowerShell and lockfile gates
  have fixtures; the GitHub release is assembled by `scripts/gh-release.sh`; the signing ceremony
  reads the published channel back; installers are bound to their tag; 0.26.2's fixes got the
  regression tests they shipped without. The container image still requires a login until the package
  is made public.
- Full report and the disposition of all 139 findings: `docs/design/2026-09-13-full-surface-audit.md`.

## 0.26.3 (2026-09-03) — Windows desktop sign-in fix · fleet 0.26.3, extension 0.26.0

*The Windows desktop app could not sign in when installed the normal way (under `Program Files`):
every attempt failed with "Sign-in failed. Please try again." even with the right password. The
cause was in how the packaged app loaded its encryption library, not in andvari itself — the same
release worked fine on Linux and when run from a folder without a space in its path. This release
fixes it, and gives the desktop app its icon. Nothing changed for the web, phone, or browser
extension; if you are on those, there is nothing to do.*

- **Windows sign-in fixed.** The bundled installer's minimized Java runtime was missing the
  jar-filesystem module (`jdk.zipfs`), and the crypto library's own loader mis-handles a jar when
  the install path contains a space. The app now unpacks its encryption library itself, the reliable
  way, before signing in — so it works wherever it is installed. (Under the hood: `jdk.zipfs` added
  to the runtime, and libsodium is extracted via the classloader and loaded by absolute path,
  bypassing lazysodium's resource-loader; a startup self-check now logs the crypto load for
  diagnosis. The server is untouched.)
- **Desktop app icon.** The desktop app (and installer, taskbar, and window) now carry the andvari
  brand mark, matching the web and phone. The browser-extension icons were refreshed to the same
  dark-background mark.
- **A desktop diagnostic log.** The desktop app writes `~/.andvari-desktop/diagnostic.log`
  (on Windows, `C:\Users\<you>\.andvari-desktop\diagnostic.log`): the startup self-check, the
  paths and properties the crypto loader used, and the class chain and trace of any failed
  operation — never a password, a vault item, a key, or the text of a server error. It is
  bounded (it rotates at 256 KiB and keeps one older generation, so at most 512 KiB), owner-only,
  and safe to delete at any time; the app's *About* dialog names the exact path. Attach it to a
  bug report.

## 0.26.2 (2026-08-31) — the audit release · fleet 0.26.2, extension 0.26.0

*A full audit of every platform found one serious bug and a long tail of smaller ones, almost all
of the same kind: something the web app did correctly that the phone or desktop did not. The
headline fix is that backing up, exporting, and saving attachments work again on the phone — since
0.26.0 the app locked itself the instant the save dialog opened, so those three never completed.
Everything else is andvari telling you the truth: the breach column no longer says "none" for a
password it never checked, a vault you can only read no longer offers you buttons that can't work,
and the "last used" ranking stops dropping the copy you just made before leaving the app.*

**The serious one**
- The phone's backup, CSV export, and "save attachment" all failed every time since 0.26.0:
  opening the system save dialog counted as leaving the app, so the vault locked mid-save. Fixed —
  those flows now stay unlocked through the dialog, exactly like opening a file already did.

**Health, breaches, and honest copy**
- The breach column no longer shows a reassuring "none" for an item added or changed after the last
  scan; an unchecked item reads "—" on every client. The breach tile stops claiming "0 breached"
  after a scan that couldn't reach the breach service at all.
- A duplicate-merge confirmation on the phone now names the vault the copies leave, matching the
  web app — so a merge inside a shared household vault can't happen without you seeing it.
- A refused check verdict (on a vault you can only read) now shows why instead of silently skipping.
- The "last used" ranking stopped losing the copy you made just before switching apps, and stops
  showing a login you use daily as stale; the underlying record no longer grows without bound.
- Screen-reader users now hear breach-scan and verification-run results, the "remove this?" prompt,
  and per-item breach verdicts that were previously silent.

**Sharing and reader vaults**
- A household member with read-only access is no longer offered Restore, Delete-forever, Update, or
  merge on shared items — actions the server always refused with a misleading "try again". They are
  now shown honestly as view-only, on every client and in the browser extension.
- An offline save no longer claims it failed (and no longer risks a duplicate item if you retry) —
  it is queued and finishes when you reconnect.

**Security and hardening (from the audit)**
- Browser extension: the live 2FA-code handler is now bound to the popup like its siblings; the
  reader-vault write offers are suppressed at the source; a field-classification safety rule
  (never offer a password into a one-time-code box) is now covered by the test gate.
- A crafted backup or shared item can no longer reach native code with a wrong-length key; the
  restore path validates attachment references like every other write; MAC-domain construction
  rejects a separator injected into a server-supplied id.
- Desktop: a stalled or hostile server can no longer hold the vault unlocked through a hung sync or
  attachment download; a detected vault-tamper signal is now surfaced instead of silently dropped;
  export temp files are created owner-only and an export error no longer names a file that gets
  deleted on exit.

**Under the hood**
- The privacy policy, specs, user guide, and release runbook were reconciled with the shipped code.
- CodeQL's Kotlin leg (which had been analysing nothing) is retired with a tripwire; the gradle
  distribution and the release path are pinned; the doc-leak scan reads `spec/` and the
  docs/root prose (with a short, stated exemption list — see `scripts/ci/doc-leak-scan.sh`).
- The Windows installer for this release was re-cut after publication (update manifest seq 10 →
  seq 11) and the new bytes were published under the **same** filename; clients were unaffected
  (they verify the signed manifest's hash), but anyone who recorded the seq-10 digest of
  `andvari-0.26.2.msi` will see a mismatch. Future re-cuts get a new filename
  (`scripts/gh-release.sh` refuses same-name/different-bytes).
- Full report: `docs/design/2026-08-30-full-surface-audit.md`.

## 0.26.1 (2026-08-23) — a nudge toward fingerprint unlock · fleet 0.26.1, extension unchanged at 0.25.0

*0.26.0 made andvari lock when you leave the app, which means it asks for your master password
more often — including when it fills a password for you. That is the right trade, but only if the
faster way in is easy to find, and it wasn't. This release fixes the finding.*

*If your phone can unlock andvari with a fingerprint and you haven't set that up, the screen that
asks for your master password while filling now tells you so. And the "unlock with fingerprint?"
offer, which used to disappear for good the first time you said "not now", comes back — but only
after you have actually typed your master password a few more times, and at most twice ever. It
returns because the cost changed after you first declined, and it says so rather than reappearing
without explanation. Say no three times and andvari stops asking, permanently; the switch stays in
Settings either way.*

*Nothing else changed. Vault health, the verification run and everything else in 0.26.0 are the
same — if you already installed it, this is only about how often you type your password and how
easily you can stop.*

## 0.26.0 (2026-08-23) — vault health on your phone · fleet 0.26.0, extension unchanged at 0.25.0

*Vault health has been a browser-only feature since it shipped. Now it is on the phone too, in
full: which passwords are weak, which you have used in more than one place, which turned up in a
public breach, which accounts you have saved twice, and which logins nobody has confirmed still
work. Everything the web app can do here, the phone can now do — including merging duplicate
entries, resolving two copies with different passwords, and recording that a login still works.*

*The phone had been keeping a record it could never show you. Since the last release andvari has
remembered when you last used each login — every password you copy on your phone feeds it — but
there was no screen on the phone that read it back. Now "last used" appears on each login and in
the ranking of what needs attention. A login with nothing recorded shows a dash rather than "never
used", because those are different statements and only one of them is true.*

*Checking a login is better on a phone than anywhere else. Tap Check and the site opens, andvari
fills it for you, and coming back you say what happened: it worked, the password was refused, the
account is gone, or you could not get through. andvari never tries a password for you — the only
honest test of a password is a person using it, and a client that quietly signed into sites with
your stored credentials would be doing something you never asked for.*

*Your vault now locks when you leave the app. This one is worth reading twice, because it changes
what andvari does rather than what it shows: until now, closing andvari did not lock it and neither
did locking your phone — the vault stayed open in memory for up to fifteen minutes, and the only
way to lock on demand was the padlock button. Now leaving the app locks it, so the padlock button
is gone. Opening a site to check a login, or picking a file to import, deliberately does not count
as leaving. The trade is that andvari will ask for your master password more often when it fills
something for you.*

*The refresh button is gone as well — pull down on your list of logins to sync instead.*

**Under the hood.** The health rules — the ranking, the duplicate grouping, the survivor choice,
every refusal — moved into the shared code the phone, the desktop app and the browser all run, and
a shared set of test fixtures now grades the phone's answers against the browser's. Two clients
that quietly disagreed about which login is most neglected would be the kind of bug nobody reports
and everybody stops trusting the screen over. The desktop app gets the same shared foundation; its
own health screen follows in a later release.

## 0.25.0 (2026-08-23) — knowing which logins have gone stale · fleet 0.25.0, extension 0.25.0

*Vault health can now tell you which logins have gone stale, and walk you through checking them.
A new Staleness view ranks your logins worst first: the ones whose last check failed, then the
ones never checked at all, then whichever has gone longest since anyone confirmed it still works.
"Check" opens the site and then gets out of the way — you sign in yourself and say what happened:
it worked, the password was refused, the account is gone, or you could not get through. andvari
never tries a password for you. The only honest test of a password is a person using it, and a
client that quietly probed sites with your credentials would be doing something you never asked
for. What you record syncs, so confirming a login on one device quiets it on all of them — and in
a shared vault, for everyone who has it.*

*andvari now remembers when you last used a login, and every device contributes. Copying a
password on your phone, filling one in the browser, opening a site from a check — all of it feeds
the "last used" column, so a login you genuinely rely on stops looking neglected just because you
last edited it a year ago. That record is one sealed blob per account: the server holds bytes it
cannot read, and because it is a single blob rather than a row for each login, it cannot learn
which login you used — only that your record changed at all. Nothing is sent as you go, either;
uses are gathered and written occasionally, so the record's own timing is not a log of your day.
A login with nothing recorded shows a dash rather than "never used", because those are different
statements and only one of them is true.*

*Choosing a password you already use elsewhere is now called out while you are signing up. When
andvari offers you a strong password on a registration form, typing your own instead will say so
if that password is already on another login in your vault. It only speaks while your vault is
unlocked: answering the question with the vault locked would mean keeping something behind that
could be used to test guesses against every password you own, which is not a trade worth making
for a convenience. Locked, it stays quiet rather than implying the password is unique — and the
offer of a strong one needs no vault at all.*

*On Android, saving now works on sign-in screens whose username box you leave empty. A device
access code, a PIN-style sign-in, an app that shows a username field it does not really need —
andvari would offer to fill on those screens but never offer to save, which made the feature look
half-finished. It now offers to save the password on its own. Screens that have no username field
at all, or that fill one in for you, behaved correctly before and still do.*

## 0.24.0 (2026-08-20) — the web vault keeps your place · fleet 0.24.0, extension 0.24.0

*Refreshing the web vault no longer sends you back to the beginning. Every page lived at one
address, so a reload — or an ordinary browser Back — dropped you on the item list no matter where
you were. Health, Sharing, Settings, Trash and Administration now have addresses of their own, so
a refresh returns you to the page you were on (after the usual unlock), Back steps where you
expect, and a page you visit often can simply be bookmarked. What is in the address is only which
page you were on: never which item was open, never what you searched for. That is deliberate —
browser history is kept in the clear and often synced between devices, and no part of your vault
belongs there.*

*Deleted vaults are easier to find and no longer listed twice. On the phone, the "recently deleted"
area in Sharing lives behind a small trash icon; the message you get after deleting a vault points
at it, but the icon itself gave no sign there was anything to recover — it now carries a count, and
the message says where to look. On every client, a vault you deleted yourself appeared twice — once
as restorable, once as the sealed copy your own device keeps — which read as two different
problems. The restorable entry now stands alone; members who merely lost access still see theirs.*

*Attachments say what they actually do. The note beside a file read "encrypted on this device",
which sounded like the file stays on that one device. It never did: the encryption happens on your
device, and the sealed file syncs to everyone who shares the vault, like any other item. It now
says so.*

## 0.23.0 (2026-08-18) — the vault gets organized, and the save prompt learns to hold its tongue · fleet 0.23.0, extension 0.23.0

*The extension no longer asks to save a password you already have. The vault is usually locked at
the exact moment a login form is submitted, and a locked extension had nothing to check against —
so every re-login to a saved site raised "unlock to save". The extension now keeps one small
membership check that survives the lock: keyed fingerprints of which site-and-username pairs the
vault holds — no password material in them, wiped at sign-out. A submit that matches records the
capture quietly; if the password turns out unchanged after unlock, no prompt ever appears, and if
it changed you get the Update offer. A genuinely new login still banners immediately, but while
the vault stays locked it re-offers at most once every ten minutes instead of on every page load,
and a capture left unanswered is discarded after thirty minutes — a submitted password should not
wait around indefinitely.*

*The vault list can be sorted and filtered — on the web, on Android, and on desktop. Sort by name
(as always) or by most recently updated; narrow to logins, notes, or cards; and once a second
vault exists, narrow to a single vault. The choices reset at each unlock on purpose: a filter
that silently persisted could read as missing items.*

*Vault health is now two views — Passwords and Duplicates — because the duplicate list had grown
long enough to bury the per-item table beneath it. The summary tiles stay above both, and the
Duplicates count only turns red for groups that still need attention.*

*Duplicate groups the guided merge could not touch now have endings. When copies of the same
account carry different passwords, test which one the site still accepts (each copy links to its
site; signing in is the only honest test — andvari never tries a password against a site itself),
then "Keep this one": the other copies move to Deleted items, and the passwords they carried are
kept in the surviving item's password history, so even a wrong pick outlives the 30-day window.
And a group that is correct as it stands — two services on one host sharing an account name, or a
copy deliberately kept in two vaults — can be marked "not duplicates" and stops nagging on every
device, resurfacing only if the group itself changes.*

*Housekeeping: Health moved into the web vault's main navigation now that it is a real place;
Settings is the gear beside Lock; Import and Export are icons beside Trash, leaving + Login /
+ Note / + Card as the toolbar's only labeled buttons. On Android, the trust gate now says
plainly — before Connect — that http:// addresses are refused. Server logging updated (logback
1.6.1); extension crypto dependencies updated (@noble 2.3.0).*

## 0.22.0 (2026-08-13) — full-surface audit: the locks close, and the copy stops overpromising · fleet 0.22.0, extension 0.22.0

*This release comes out of a tip-to-tail audit of every surface — crypto, server, web, extension,
Android, desktop, specs, docs and the build itself. The crypto core came through clean: no key or
plaintext reaches the server, and the key hierarchy still matches the spec byte for byte. What the
audit found instead was a pattern worth naming, because it shaped everything below: over and over, a
protection had been designed and written down and then not applied at one last seam. Most of this
release is closing those seams.*

*Your vault now locks when it is supposed to. A web page could keep the browser extension unlocked
indefinitely — a hidden form submitting itself on a timer looked exactly like you signing in, and
each fake submit pushed the idle timer back. It never showed on screen. The extension now requires a
real click or keypress from you before a submit can count as activity, so a page that scripts its own
submissions gets nothing and the idle lock lands on time.*

*Your second factor can no longer be guessed at leisure. The one-time-code routes accepted unlimited
attempts and recorded none of them, so anyone holding a stolen session could sit and grind, or quietly
swap your second factor for their own. Those routes are now rate-limited, every failure is written to
the audit log, and attempts against your live code share a single budget so the limit cannot be
sidestepped by alternating routes.*

*Merging duplicates can no longer delete other people's logins. The duplicate finder grouped matching
entries across vault boundaries without ever naming a vault, so merging two copies of "Netflix" could
remove the household's shared one for everyone — and the "Copy to vault" button makes exactly those
pairs. Duplicates that span vaults are now shown but never merged, every row says which vault it lives
in, the confirmation names both vaults, and copies in vaults you can only read are left alone.*

*andvari now tells you if your master password is known to be breached. After you enroll or change it,
and when you set a backup passphrase, andvari checks it against public breach data and says so if it
appears there. It never blocks you and never nags you into a different choice — it is your password
and your call. Only a short fragment of a hash ever leaves your device, never the password, and if the
check cannot run it stays silent rather than guessing. Passwords built from an obvious repeat now score
honestly too, and the strength meter no longer shows a reassuring tick next to a warning that says the
opposite.*

*Several messages stopped being true, so they were rewritten. Restoring from Deleted items never
brought attachments back, but nothing said so before or after — every client now tells you plainly.
"Clears in 30 seconds" was printed even when the clipboard wipe had silently failed. Sign-in and
enrollment failures that could never succeed — a browser that will not run the crypto on an insecure
address, an invite that has already been used — advised you to try again anyway; they now name the
real cause. Signing out of the web vault wiped the offline copy on one unconfirmed click, while both
apps asked first; web now asks too. CSV export warns that spreadsheets can execute a cell that starts
with an equals sign.*

*The web vault is easier to use without a mouse or with a screen reader: real page landmarks and a skip
link, labels on the recovery gates that had none, and spoken confirmation when an action in Health,
Recovery or Sharing finishes. On Android and desktop, one-time-code secrets now leave the clipboard the
way passwords do, exported files are created private rather than fixed up afterwards, large attachments
no longer load entirely into memory before saving, and the emulator's plain-text networking exemption is
gone from release builds. The vault list loads a smaller bundle: the public-suffix data that the
autofill matcher needs is now its own cached chunk instead of being rebuilt into the main one.*

*Under the hood, the safety net itself was repaired. Sixteen security tests in two modules were being
neither compiled nor run, and the extension's test step reported success when it collected no tests at
all — both now fail loudly. The release gate also checks the extension's version and scans the docs, so
the kind of stale claim this release fixed is caught next time. The user guide, which still described
andvari as requiring a private network, was rewritten to match how the product actually works.*

*Known limits, stated plainly. Android still accepts a plain-`http` self-hosted address that its own
network policy then refuses; the misleading "unreachable" message is fixed, but whether to accept such
addresses at all is a deliberate open question pending a test on real hardware. Password history remains
described in the spec as planned rather than shipped, because it is not built.*

## 0.21.0 (2026-07-27, amended through 2026-08-12) — polish release: correctness, accessibility, and the public record · fleet 0.21.0, extension 0.21.0

*Web (2026-08-12) — duplicate-entry checker in Vault health. The Health view now finds the same
account saved more than once — same site (registrable domain, the autofill-matching authority)
and same username — and splits the finding honestly: identical copies (the twins the
locked-vault save path and importers mint by design) get a guided one-click merge that keeps the
best copy (never dropping a one-time code, notes, or attachments — clusters where data diverges
or is split across copies refuse with a reason), combines the saved sites, and moves the rest to
Deleted items (restorable for 30 days); same-account clusters whose passwords differ are
report-only with the newest listed first, because only you know which password the site still
accepts. Web-only view; ships to other clients with their next builds if wanted.*

*Extension 0.21.0 (2026-08-12) — add one-time codes from the extension. A login's 2FA secret can
now be attached right where the enrollment page shows it: the popup's item detail gains an "add"
affordance next to a code-less login (paste the otpauth:// link or the "can't scan?" setup key —
the same accept rule as the web editor), and when a page shows an otpauth:// enrollment link and
exactly one code-less login matches the site, an in-page banner offers to attach it in one click.
Strictly ADD-ONLY: the extension never replaces or removes an existing one-time code (that stays a
web-vault edit), so neither surface — nor a hostile page driving the banner — can rotate a stored
second factor. The banner path sends nothing to the page: the offer answers only the login's name,
and the secret rides only the user's Add click, with the target re-derived server-worker-side from
the browser-set page origin at that moment.*

*Extension patch 0.20.1 (2026-08-12) — a locked save now prompts for the unlock. Clicking Save on
the in-page banner while the vault was locked answered "Could not save — unlock andvari and try
again." and left you to re-raise the whole offer after unlocking. The click now summons the unlock
screen itself (on Firefox, which refuses a script-opened popup, the line names the toolbar as the
way there), and the Save is remembered as approval: unlocking lands it automatically — under the
existing stricter post-unlock save-vs-update rule, so an ambiguous locked capture still becomes a
recoverable new item rather than clobbering an existing login — and a toast confirms. No second
Save click.*

No new features. This release is the result of a full-surface audit of everything already shipped
(`docs/design/2026-07-27-polish-release-audit.md`), and fixes what that audit found.

**Correctness.** Vault ownership transfer never worked on Android or desktop: the durable cache
stored five columns for a record carrying nine, and stripped the four lifecycle fields on every
read — so accepting a transfer failed every time with the consent screen still on screen, the
owner's pending-offer chip never appeared, and a second offer on the same vault silently never
reached its target. Fixed by a cache migration; the cross-impl contract test that should have
caught it now round-trips a fully populated record. A pending offer also survives a restart now,
on web as well.

**Security.** Rotating a two-factor secret no longer skips the current-code check that disabling
demands — the guard was bypassable by rotating instead of disabling. Signing out revokes the
server session on web and in the extension, which both skipped while the native apps did it. A web
page can no longer hold your vault unlocked indefinitely by refocusing a field. Denied writes are
audited even when a later mutation in the same batch fails.

**Autofill.** The login dropdown no longer offers credentials on checkout card fields — picking one
could write your username and password into the CVV and expiry boxes. The destination is now
checked per field, so a create-account-at-checkout form fills its real password and leaves the card
boxes alone.

**Accessibility.** The in-page dropdown and card chip can be operated from the keyboard, so
assistive technology can actually pick a login. Android gained keyboard Done/Next actions
throughout — pressing Done on the master password now signs you in. Desktop gained its first live
regions, so errors and confirmations are no longer silent to screen readers. Health rows in the web
vault no longer hide their own contents from screen readers, and two colour tokens that failed
contrast in both themes were fixed.

**Elsewhere.** Failures explain themselves instead of leaking raw server text; a failed clipboard
copy or permanent delete says so instead of looking like success; the web bundle re-downloads
89 KiB per release instead of 452; and the public documentation — README, specs, store privacy
policy, roadmap — describes the product that actually shipped.

The release gate now compiles and tests the desktop app, and checks the shipped browser crypto
engine against the same vectors as the Kotlin one. Neither had ever been covered.

## extension 0.19.0 (2026-07-26) — the in-page card chip · fleet unchanged at 0.20.0

Extension-only release; the web/desktop/android/server fleet stays at **0.20.0**. Published to
the Chrome Web Store and Firefox AMO on 2026-07-26.

Cards had no in-page prompt at all. Logins have had a field-anchored dropdown since the
extension shipped, but the card path never got one — so at a real checkout nothing at the card
number field said andvari could fill it, and the only way in was to remember to click the
toolbar icon. This release closes that gap with the smallest affordance that can:

- **A chip appears at the card field.** Focus a card number, expiry, or CVV field on a checkout
  and a small "Fill card with andvari" chip anchors to it; clicking it opens the popup, where you
  pick the card as before. When the vault is locked the chip instead reads "andvari is locked —
  click the andvari toolbar icon" — unlocking always happens in browser chrome, never in the
  page, and no andvari in-page surface ever contains a password field.
- **The chip carries no data and fills nothing.** It shows no card names, no counts, no masked
  digits — it is a signpost, not a picker. Every card value still leaves the extension only
  through the one-shot, origin- and frame-bound grant minted by *your click in the popup*. That
  makes it strictly less page-adjacent information than the login dropdown, which does render
  saved usernames in-page. The chip is also drawn identically whether or not you have any cards
  saved, so a hostile page cannot use it to probe your vault's contents or lock state.
- **It stays out of the login dropdown's way.** A field that the login detector claims never
  gets a chip, so a checkout with a `password`-typed CVV shows one surface, not two stacked.
- **Two shipped bugs fixed en route:** the recorded top-frame origin was not being persisted, so
  the card discovery badge died whenever the service worker idled between page load and a later
  dynamically-added card form; and the badge's repair path broadcast a rescan to *every* frame in
  the tab, which was a cross-origin CPU amplifier — it is now top-frame-only.

No new permissions. Design + the two breaker reviews:
`docs/design/2026-07-26-in-page-card-chip.md`.

## 0.20.0 (2026-07-24) — card autofill campaign: audit + Tiers 1–3 + gated items · fleet 0.20.0, extension 0.18.0

The result of an audit-driven campaign that rebuilt payment-card autofill against how the AAA
password managers do it. Extension **0.18.0**; fleet (web/desktop/android/server) **0.20.0**.

**Extension (the card-fill engine):**
- **Selects, card type, and expiry now fill.** The extension collects and fills `<select>`
  dropdowns (expiry month/year, card type), a new card-type kind driven by the derived brand,
  and per-target expiry adaptation (4-digit years, `MMYY` masks, separator sniffing) — the
  classic "expiration and card type left empty" gap is closed. Partial fills are truthful: the
  popup names what didn't land and offers copy buttons.
- **Broader detection:** `<label>`/`aria`/placeholder signals, multi-form pages, shadow-DOM
  checkouts, radio-button card types, and ASCII-folded + localized (de/fr/es/pt/it/nl)
  classification. A per-tab discovery badge marks a fillable card form.
- **Save a card typed at checkout** (never the CVV) — memory-only, never written at rest.
- **Billing ZIP** fills into card-anchored AVS fields (shipping-vs-billing aware, fail-closed
  on ambiguity).
- **Open andvari from the page or a keyboard shortcut** (context menu + assignable command).
  Adds the `contextMenus` permission — both merely open the popup; neither reads page content.
- Cross-origin PSP iframe fill (Stripe Elements et al.) was evaluated and **deliberately not
  built** — no binding can tell a merchant's PSP frame from an attacker's; the copy-fallback
  stays the posture there.

**Fleet (web/desktop/android):** a **billing postal code** field on cards (stored, filled,
copyable), serializer-safe with no format-version bump.

Every lane was design→breaker→build→adversarial-review gated; the shared spec/test-vectors keep
the two engines (Kotlin core + TypeScript) in lockstep.

## 0.19.1 (2026-07-21) — two-factor sign-in messaging catches up with the public model · web/server/apps 0.19.1, extension unchanged

Copy-only release, no wire or behavior change. Server-TOTP has been an *optional, recommended*
second factor since the endpoint-agnostic pivot: an enrolled authenticator is checked on **every**
sign-in (any origin), and an account without one is never gated (unless a self-host instance sets
`ANDVARI_TOTP_REQUIRED=true`, or deliberately arms the opt-in break-glass twin origin). The clients'
copy still described the retired household model ("asks when you sign in from outside your home
network" / "can no longer sign in from outside your home network" / "protects break-glass/public
logins") — every such surface now describes the real model:

- **Web Settings** two-factor card: enable/disable confirmations, status line, and setup pitch now
  say "every sign-in"; the card is policy-aware and notes when the server *requires* two-factor
  (`ClientPolicy.totpRequired`), including that disabling then re-prompts enrollment at next sign-in.
- **Web sign-in**: the one-time-code hint no longer claims "you are connecting via the public
  address" (enrolled accounts are challenged on every origin); the break-glass refusal copy
  (`public_login_requires_totp`, byte-twinned in core `HouseholdCopy`) now explains the address
  policy instead of presuming a home network.
- **Desktop + Android Settings**: card subtitle "protects break-glass/public logins" → "an extra
  one-time code checked at every sign-in — recommended".
- **Web sharing**: the break-glass refusal dropped its "home network" phrasing.

*Post-release refresh (same 0.19.1; web redeployed, natives and the extension pick it up at their
next builds): the shared "can't reach the server" sentence dropped its "check you're on the home
network" advice — now "check your connection (and your VPN, if your server is private), then try
again." Byte-twinned in core `HouseholdCopy`, web `errors.ts`, and extension `errors.ts` (+ pins).*

## 0.19.0 (2026-07-17) — point andvari at any server (endpoint-agnostic pivot) · web/server/apps 0.19.0, extension 0.16.1

*Extension patch 0.16.1: shortened the manifest `description` to fit the Chrome Web Store's 132-char
summary limit (the endpoint-agnostic rewrite had pushed it to 166) — no behavioural change.*

*Extension patch 0.16.4 — one-scroll vault list. The unlocked popup rendered This-site / All-logins
/ Cards as three independently-scrolling boxes (a broken seam once the vault had enough logins); they
now live in a single scroll region — one continuous list, as the store screenshots show.*

*Extension patch 0.16.3 — TOTP sign-in in the popup + header polish. A TOTP-enrolled sign-in used to
dead-end ("sign in from the web vault"); the popup now shows a one-time-code field and finishes the
sign-in in place. The already-derived keys are held in service-worker memory only (never at rest — a
wrapKey at rest would defeat the zero-knowledge model), so entering the code needs no second ~6 s KDF;
the challenge is origin-bound, 5-minute-fused, and single-flighted, and the popup keeps the worker
alive while the code field is up. The "Any browser" address now shows the server-declared canonical
origin, and the popup header is a two-row layout (brand/status over the full-width origin) instead of
a single cramped row. Reminder: a quick-unlock PIN skips both the password and the code for ~24 h.*

*Extension patch 0.16.2 — Firefox auto-updates: the Firefox manifest now bakes
`gecko.update_url` → the reference `/downloads/firefox-updates.json`, so Mozilla-signed installs
self-update like Chrome's store installs (Firefox verifies the signature on every update;
`publish-extension.sh` now emits the updates.json and asserts the signed xpi carries the channel).
Installs of ≤0.16.1 predate the channel and need one manual reinstall from the Devices card.
The card also now advertises the server-declared `canonicalOrigin` to other devices instead of the
session's own front (a tailnet-front session used to show the legacy address), with an honest aside
naming the front you're connected over.*

*Web (post-release refresh): the Devices card's browser-extension row now renders install buttons —
the Chrome Web Store listing (new manifest key `browserExtension.chromeStoreUrl`, auto-updating) and
the Mozilla-signed `.xpi` for Firefox (click-to-install) — instead of the zip + load-unpacked flow,
which remains the self-host fallback. Copy is update-honest per review: the xpi and unpacked copies
state they can't update themselves (no popup-flag promise — the update nag ships un-armed, §M-D3).*

*The 2026-07-15 multi-tenant/self-host design
(`docs/design/2026-07-15-multi-tenant-endpoints.md`). The reference instance
`andvari.monahanhosting.com` is promoted to full service; updating the apps moves them
there and migrates their data (see below). The extension is versioned separately (0.16.0).*

### Heads-up for the household: your authenticator code now counts everywhere

- **If your account has an authenticator (TOTP) set up, andvari will ask for the code on
  every sign-in — including at home over the tailnet**, not just on the public emergency
  address. Until now an enrolled code was only ever checked on the public address; that gap
  is closed. Nothing changes for accounts that never set one up (unless your server turns on
  "require authenticator", in which case you'll be walked through enrolling one at your next
  sign-in before anything else).

### One andvari, any server

- **The apps, extension, and web client no longer assume the household server.** They ship
  preconfigured for `andvari.monahanhosting.com` and can be pointed at ANY andvari server —
  yours, a friend's, or your own self-hosted one — from Settings, or simply by opening an
  invite link, which now carries its server's address.
- **"Is this address safe?" is no longer guessed from how the address looks.** The old rule
  ("home-network-looking addresses are trusted") is gone. Instead every server *declares*
  its policy (sign-up mode, authenticator stance, offline-copy allowance, timers) and your
  client applies it under one hard rule: **a server can make your client safer, never
  laxer.** A hostile server cannot switch off your auto-lock, keep secrets on your
  clipboard, or force an offline copy onto your device.
- **Switching servers shows you the raw address first** — a plain, prominent
  `https://example.org`-style confirmation (with warnings for lookalike international
  characters and plain-http) before your client talks to anywhere new. Keeping an encrypted
  offline copy on web and desktop becomes an explicit per-device choice; Android keeps its
  current behavior.
- **Your existing phone/desktop app moves to the public address on its own, with your data.**
  Once the household server's public address is fully live, updating the app rewrites its
  built-in address from the old home/tailnet default to `andvari.monahanhosting.com` in one
  step — and your offline copy, saved logins, and quick-unlock come with it (same server, new
  front door). An address you set yourself by hand is never touched. The old home address keeps
  working for a while for anyone who hasn't updated yet.
- **Self-hosting becomes a first-class path:** a public container image plus a one-command
  `deploy/bringup.sh` stand up your own instance — see `docs/self-hosting.md` (also served
  by every instance at `/selfhost`).
- **The built-in app/desktop/extension update check is being retired by design** — with many
  independent servers, a single owner-signed update feed no longer makes sense. Updates come
  from the store / OS installer and the `/downloads` page; the check stays silently off
  (no nagging), and per-instance signed updates are future work.
- **Operators upgrading an existing instance:** emailed invite links must now be `https://`
  for any non-local host (they carry a bearer credential). If your invite/canonical origin
  (`ANDVARI_CANONICAL_ORIGIN`, or the deprecated `ANDVARI_INVITE_BASE_URL`) is a plain
  `http://` public address, email invites turn **off** after this upgrade — switch it to
  `https://` (loopback/LAN dev origins are unaffected).

*Web only. No app, server, or protocol change — the web client version stays 0.17.0. Deployed to
the household server 2026-07-15 (byte-verified).*

### Your passwords, even with no connection

- **The web app now keeps an encrypted copy of your vault right in your browser**, so you can unlock
  and read your logins even when you're offline or the server is unreachable. The copy is stored the
  same way everything else is — encrypted end to end. Your passwords never sit on the device in
  readable form (a live end-to-end test seeds a canary and proves it's absent from every stored byte).
- **Edits you make offline are saved and sent when you reconnect.** A save made with no connection is
  held safely and pushed the moment you're back — and only when your browser has granted andvari
  durable storage, so nothing is queued somewhere it could be silently evicted.
- **It's on by default only where it's safe.** On your home network / VPN (tailnet, LAN, localhost)
  the offline copy is on; on the public break-glass web address it's off unless you turn it on. A new
  **Offline copy** card in Settings lets you turn it off and wipe the local copy at any time, and it
  tells you if you still have unsynced edits before you do. Signing out, an account change, or an
  admin turning the feature off wipes the local copy immediately.
- **If the local copy is ever damaged, andvari throws it away and re-fetches — it never trusts a
  half-copy.** A torn or tampered cache is discarded whole and rebuilt from the server.

## 0.17.0 (2026-07-14) — recover on any device · your look · faster sync · quieter, kinder errors (web/server 0.17.0, schema v8; apps 0.17.0; browser extension 0.14.0)

### Forgot your master password? Now you can fix it right on your phone or desktop

- **The "forgot password" recovery flow works on the apps now, not just the web.** Type your email
  and the recovery phrase you saved at signup, choose a new master password, and you're back in — no
  admin, no computer needed. (The web has had this; the phone and desktop apps were catching up.)
- **Setting up your recovery phrase is safe even when two of your devices do it at once.** If you open
  the "save your recovery phrase" step on two devices around the same time, andvari now makes sure the
  phrase you actually saved is the one that counts — you'll never be left holding a phrase that quietly
  stopped working. If a device shows "this phrase was replaced," just save the fresh one it shows you.

### Make andvari look the way you want

- **Light, Dark, or match your device** — a new Appearance setting on the web. Linux desktop users in
  particular are no longer stuck in the light theme.
- **Things that take a moment now show they're working.** Unlocking, syncing, and long saves show a
  gentle spinner instead of a frozen-looking screen — and if you've asked your device to reduce motion,
  andvari honors that.
- **The andvari mark shows up everywhere now.** The little rune in the browser extension and the apps is
  drawn as a shape, so it no longer turns into an empty box on some phones and computers.

### Errors that talk like a person

- **No more "bad request" or raw error codes.** Across the phone and desktop apps, when something goes
  wrong you'll get a plain-language sentence ("Can't reach the server — check you're on the home network
  or VPN") instead of technical jargon or a wall of red text.
- **Imported one-time codes (2FA) display again.** A login you brought in from another password manager
  now shows its rotating code correctly instead of "invalid."
- **Copying shows it worked.** Copying a one-time code now gives the same "copied ✓" confirmation the
  other fields do.

### Faster sharing, live

- **Edit on the web, see it in the extension seconds later.** When someone changes a shared login, the
  browser extension now picks it up almost immediately instead of waiting for its next check.

### Cards are here

- **You can now save credit/debit cards** (create a card item on the web; the apps light up their card
  screens on their next update). Card details are encrypted exactly like your passwords — the server
  never sees them.

*Under the hood: this release closes the whole 2026-07 roadmap sweep — the cross-device recovery
race is fixed with a server-minted piece binding (schema v8); the household error copy is one shared
source the apps map to; the app + desktop update checks now verify a signed release manifest and fail
closed if it can't be verified; the KDF (password-stretching) cost transparently upgrades itself after
a full sign-in as the household raises it; and a batch of server hardening (request-body caps, offline
importer determinism, recovery-tool safety) landed. Your master-password → vault-key chain is
unchanged and the zero-knowledge guarantee holds. Admins: a member whose required admin-backstop key
goes missing is now flagged in the member list instead of looking like an intentional waiver.*

## 0.16.0 (2026-07-12) — per-member recovery + escrow opt-out (web/server 0.16.0, schema v7; browser extension 0.12.0)

### Sign up with just the link — and hold your own recovery key

- **Invited members now enroll from the link alone.** No more typing a recovery fingerprint off a
  printed sheet during signup — that step is gone. When you accept an invite you're handed your **own
  recovery phrase** right there, shown once: save it, type it back to confirm, and you're in. Forget
  your master password later and you can reset it yourself with that phrase — no admin needed.
- **You choose, per person, whether you (the admin) can also recover them.** Each invite is either
  **"admin backstop" (the default)** — the household recovery key can still restore that account, so
  nothing is ever truly lost — or **"private"** — only that member's own phrase can restore them, and
  not even you can read or reset their vault. You pick it when you create the invite.
- **The recovery phrase is a real key — treat it like a spare house key.** It's generated for you
  (never something you type), shown once, and andvari won't let you into your vault until you've
  confirmed you saved it. If you're already set up (the admin account), you'll be prompted to create
  yours the next time you sign in on the web.
- **Emailed invites default to "private"** (no admin backstop), because an emailed link can't carry
  the tamper-proof recovery-key check that an in-person QR can. Use an in-person QR invite if you want
  the admin backstop on someone you're onboarding remotely.
- The phone and desktop apps show + confirm your recovery phrase too; the rest of their recovery
  screens arrive in the next app update — **enroll new members on the web for now.**

*Under the hood: your recovery phrase is a symmetric key you alone hold, so it needs no
server-trusted public-key check — which is exactly why the signup fingerprint step could go away.
Your master-password → vault-key chain is unchanged and the server still never sees your secrets.*

### Email an invite (OFF by default — you turn it on)

- New opt-in **"email it"** checkbox on the admin invite form: andvari can email the invitee their
  enroll link, instead of you handing the token over by hand. **It stays hidden and does nothing
  until you configure email** on the server — a transport (either **Microsoft Graph** app-only
  sendMail via `ANDVARI_GRAPH_*`, the durable path with no mailbox password; or SMTP via
  `ANDVARI_SMTP_*`) plus `ANDVARI_INVITE_BASE_URL` (the private tailnet/LAN origin the link opens on)
  in `andvari.env`. Until then the checkbox is absent and nothing changes.
- An emailed invite is treated as a **one-time key that lands in an inbox**, so it's hardened
  accordingly: its window is forced to **≤ 1 hour** (no matter the "expires in" you picked), it's
  only offered on your private address (never the public break-glass one), the address is strictly
  validated before anything is sent, and the link — not the token in a log — is all that's emailed.
  You still hand over the printed recovery sheet in person; that's unchanged.

### Re-logging in no longer creates a duplicate (browser extension + Android autofill)

- **Fixed:** on a site whose re-login form shows only a password field, filling your saved password
  and submitting used to offer to "save this login" as if it were new — and accepting made a second,
  password-only copy beside the original. Now a password-only submit is matched to the login it came
  from: an unchanged re-login is recognized as a no-op (no prompt, no duplicate), and a changed
  password offers to **update** the existing login instead of creating a twin.
- The "Update the password for …?" prompt now shows the existing login's **username** too, so you can
  tell a password change from the wrong account before you confirm — and andvari will never silently
  overwrite a different account: when it can't tell which saved login you mean, it leaves them alone
  and saves a new one (a duplicate is easy to delete; a clobbered password is not).
- **Android hardening:** offering to update a login now applies the same verified-browser check that
  filling already uses, so a malicious app can't claim to be a website (e.g. "github.com") to make
  andvari update the wrong saved login — an untrusted app is matched only to itself.

### Backups now list what they couldn't include (web)

- An encrypted `.andvari` backup made in the browser now **lists every item it couldn't decrypt and
  include** — including items in a shared vault whose key your account can't currently open — in its
  `skipped.undecryptable` section, instead of silently leaving them out. Silent omission is the one
  thing a backup must never do; the phone and desktop backups already enumerated these, and web now
  matches. (No credential is exposed — only the item's id, its vault id, and its format version, all
  of which the server already sees.)
- Small copy fixes: the Sharing trash-icon now says "Recently deleted **& removed** vaults" (it opens
  both), and the "you lost access to a vault" notice now points you to where the sealed copy lives
  (Sharing → the trash icon), matching the Android wording.

### One "Invite" button, and you choose how long an invite lasts

- The admin invite form's two buttons ("Invite" and "Invite with QR") are now a **single Invite
  action** that shows the enrollment QR *and* the copyable token/link together — hand over whichever
  is convenient.
- New **"Invite expires in"** choice — **1 hour / 1 day / 3 days**, defaulting to **1 hour**. An
  invite is a one-time key: anyone who has it (or photographs its QR) can use it until it expires,
  and it can't be revoked — so the form now says that plainly and keeps the default window short.
  Pick **3 days** when you're handing someone the printed recovery sheet to set up later. (The
  printed-sheet fingerprint they type during enrollment is public server data — it guards against
  the wrong server, not against someone holding the invite — so the expiry is the real containment.)
- On the public family address the invite still shows the token only (a QR there wouldn't work),
  exactly as before.



This release makes andvari usable by family members who navigate with a screen reader, use only a
keyboard, or need larger, higher-contrast text — including our older members.

- **Every field now says its name.** A screen reader used to read the sign-in, item-editor,
  sharing, and settings boxes as blank "edit boxes"; now each speaks its label, and the search
  boxes and the member-role picker are named too.
- **The app speaks up when something happens.** Wrong-password and error messages, "copied ✓",
  import progress, and lock notices are now announced instead of appearing in silence.
- **Buttons that were just icons now have names** — show/hide-password, copy, one-time-code, and
  the password generator — and a one-time code no longer reads out its digits over and over.
- **Tapping a label works** (a checkbox/switch and its text are now one target, and a
  comfortable size for larger fingertips), the active screen and tabs are announced, and
  connectivity is no longer a colour-only dot.
- **Faint helper text and links now meet contrast standards** in both light and dark themes.
- **Desktop:** unlocking now starts with your cursor already in the password box, rename saves on
  Enter and dialogs close on Escape, and the error banners are readable.

Under the hood: zero server, wire, or storage changes — every fix is UI markup, a semantics
hint, a focus cue, or a colour token. Keyboard navigation of a couple of the deepest flows (the
web inline-confirm focus return, the extension's in-page autofill dropdown and its "Save this
login?" prompt) and a dedicated high-contrast mode land in a follow-up.

### browser extension 0.11.0 — the same accessibility pass reaches the popup

- The popup's fields are named, its status/error line and "copied" confirmations are announced,
  its icon buttons (copy, reveal, the generator die) have real names, and its faint text meets
  contrast in both themes. Locking after idle now returns your cursor to the email box, and a
  two-factor code shown after a clipboard hiccup is now announced. (Keyboard navigation of the
  in-page autofill dropdown, and the in-page "Save this login?" prompt, land in a follow-up — the
  popup already covers those flows for keyboard and screen-reader users.)

## 0.14.2 — hardening backports + autofill in more browsers (2026-07-11, cross-platform cut)

The approved hardening batch: the safety fixes the desktop port earned come back to the phone,
and autofill reaches more browsers.

- **Autofill now works in Samsung Internet and Edge** (their suggestions appear as a dropdown
  at the field rather than above the keyboard — a platform limitation of the compatibility
  mode those browsers require). Chrome still needs its one-time setting — and the app now
  tells you: a new **"Browser support" card in Autofill status** lists every recognized
  browser with exactly what it needs ("works out of the box" / the Chrome setting / the
  trust tap).
- **Phone hardening (from the desktop port's review):** background vault-management fetches
  can no longer write a previous account's data into a freshly signed-in session, and the
  "copy items to my Personal vault first" rescue is now properly single-flight — deleting a
  vault mid-rescue (or the idle lock cutting the engine under it) is structurally blocked,
  including from the autofill path.
- **A long-lived web tab now tells you to reload** if the server ever starts requiring a newer
  app version, instead of failing with cryptic errors until someone thinks to refresh.
- **Server truth fix:** purged-vault item remnants were documented as "kept forever" but
  actually aged out in a random 0–30-day window; they now live a full, deliberate 30 days
  from the purge (with the security argument for why that's enough written down and pinned
  by tests). No visible behavior change for any correctly-syncing app.

### browser extension 0.10.0 — hardening round: the fleet's safety canon reaches the extension

- **Copied secrets now clear themselves.** Passwords, one-time codes, and card fields
  copied from the extension wipe from the clipboard after the same org-policy window the
  other apps honor (30 s default) — even after the popup closes.
- **Errors speak human now.** A mistyped master password says "Wrong email or master
  password." instead of raw server JSON; can't-reach-the-server uses the same sentence as
  the web vault; a save attempted while locked explains itself — and after you unlock, the
  save offer comes back on its own instead of silently dying with the page.
- **The extension now identifies itself to the server** (`extension/0.10.0`), so the
  server-side minimum-version safety net can actually reach it, and it tells you when your
  server requires a newer build. It also verifies the server-sent identity key against the
  one your own sealed seed derives — the same tampering tripwire web and the apps run.
- Two-factor codes now compute identically to every other client on edge-case setups
  (the 2026-07-09 determinism fixes, backported); a recovery sign-in now nags you to set a
  new master password; the popup says why it locked ("Locked after 15 minutes of
  inactivity."); a transient server blip no longer signs the extension out; and the unused
  "scripting" permission is gone (the clear-timer adds narrow clipboard permissions in its
  place).

## 0.14.1 — one universal importer (2026-07-11, cross-platform cut)

Importing passwords no longer starts with "which browser?" — there is now ONE import screen on
phone, desktop, and web, because the importer was always universal under the hood (the file's
own headers decide how it's read; picking a browser never changed anything).

- **"Import passwords (CSV)" → Choose file. Done.** The screen says exactly what it accepts —
  exports from Chrome, Edge, Brave, Opera, Firefox, Bitwarden, 1Password 8 or newer, LastPass,
  and Safari — and the per-browser "where is the export button?" instructions now live in a
  small "How do I export from…?" section on that same screen (with the 1Password version note
  and the LastPass download-don't-copy caution kept).
- **Desktop finally gets the "my file is from somewhere else" path** it never had — it used to
  force a browser pick it then ignored.
- The plaintext-CSV caution now shows BEFORE you pick a file on every platform, and the
  after-import advice ("delete the CSV, empty the trash") is unchanged.
- The export instructions were reconciled into one accurate, maintained-once set (they had
  drifted apart across the three apps — different menu paths for the same browser).
- Everything after the pick is identical to before: same detection, same preview with the
  destination-vault choice, same duplicate handling. The parser itself is untouched.

## 0.14.0 — the desktop app learns to manage vaults (2026-07-11, cross-platform cut)

The desktop app now has the full vault-management surface the phone has had — until now it
could only USE shared vaults, not manage them, and ownership offers sent to a desktop-only
member were invisible.

- **A Sharing screen on desktop** (the people icon in the header): your vaults with their
  roles, per-vault settings for shared vaults — rename, transfer ownership, and delete (with
  the same type-the-name confirmation, the "copy items to my Personal vault first" rescue,
  and the same 7-day restore window), leave for vaults you don't own, and the trash icon with
  recently-deleted (restorable) and recently-removed vaults.
- **Desktop now shows what the server has been telling it all along:** ownership-transfer
  offers (accept or decline them right on desktop now), vault lifecycle notices (deleted /
  restored / access-removed and the security-anomaly warnings), and the "some shared vaults
  can't be opened" warning — all in one attention area at the top, on every signed-in screen,
  exactly like the phone. Previously these were silently dropped on desktop.
- **Friendlier errors everywhere on desktop:** operations that fail now explain themselves in
  plain language ("Only the vault's owner can do that", "This vault was deleted — the owner
  can restore it for a few more days") instead of raw error codes.
- Everything runs over the same engine and safety machinery as the phone: verified-only
  transfer offers, typed-name delete confirmation, the rescue copy blocking deletion while it
  runs, and offline edits preserved across restores.

## 0.13.1 — residue hardening (2026-07-10, cross-platform cut)

A hardening batch: seven long-filed small defects closed in one reviewed pass. Nothing new to
learn — the app just lies less and cleans up after itself.

- **Phone and desktop now tell the truth when the server can't be reached.** If the app can't
  load the server's settings, it says so and offers **Retry** — it no longer claims "this server
  has no recovery key configured" (which used to silently disable enrollment with a wrong
  explanation). Changing the server address now also shows a neutral "Checking the server…"
  while the new server is probed, instead of briefly showing the OLD server's recovery ceremony.
- **The lock screen says why it locked.** A quiet line — "Locked." / "Locked after inactivity." /
  "Your session ended — sign in again." — on phone and desktop, matching the web app.
- **Your master password no longer touches Android's saved-state system.** The sign-in and
  enrollment password fields kept their text in the system Bundle (plaintext, and Android may
  persist it to disk around app recreation). They're now memory-only: a mid-form fold/rotation
  re-asks for the password, while the rest of the long enroll form still survives. (The other
  form fields are unchanged.)
- **A proxy or captive portal can no longer brick the app into the "Update required" screen.**
  The update-required signal now requires the server's actual message, not just the HTTP status
  code an intermediary might fabricate.
- **The server now cleans up after itself.** Old session rows, sync journal entries, dedup
  records, year-old audit rows, dead invites, and stale breach-check cache entries are pruned on
  the nightly sweep with conservative retention windows (90/180/365 days) — the database no
  longer grows without bound. A device offline more than 30 days now does one clean full
  re-sync on return (its offline edits are preserved), which also closes a subtle window where
  such a device could keep showing items that had been deleted while it was away.
- **Deleting a shared vault now actually shows the confirmation note** ("…you can restore it
  until <date>") — it was being dismissed by the same screen change it announced. It also
  clears itself if the vault is restored.
- **Invite links reject malformed text instead of silently mangling it** (a parity hardening of
  the QR-invite encoder across web and the apps, pinned by shared test vectors), and the QR
  invite panel in Admin now shows a clear message if a link can't be encoded.
- Under the hood: the enrollment ceremony re-verifies the printed-sheet check against the exact
  server it enrolls into at the moment of submission (closing a one-frame race if the server
  address changes mid-screen), and the wire spec now records that the long-dormant re-sync
  fence is live.

## 0.13.0 — layout regroup, part 2: notices + an Android update screen (2026-07-10, cross-platform cut)

The second, more careful batch of the ratified layout review — Android-focused, because that's
where the notices had actually piled up (a safety pass showed most of the daily warnings genuinely
must stay visible, so this "collapses" far less than it de-clutters).

- **Phone notices no longer double up or bury the vault.** Break-glass notices (a pending
  ownership transfer, an escrow-recovery warning, a "some items need a newer app" note, a
  can't-open-a-shared-vault note, lifecycle messages) used to render on *both* the vault list and
  the Sharing screen; they now render once, in one place, above everything — so a just-arrived
  transfer is visible from any screen and nothing is shown twice. The genuinely-optional two
  ("some items need an update" when it's a minority, and can't-open-a-vault) tuck behind a small
  "N notices — tap to review" toggle; everything consequential (escrow recovery, a transfer
  decision, a security anomaly, and the "your vault looks empty because these need a newer app"
  explanation) stays always-visible. (Web's notices were already tidy and are unchanged.)
- **Android now shows an "Update required" screen** when a server is set to require a newer app —
  instead of today's silent, confusing generic error. It explains the situation and, unlike the
  desktop version, gives you a "Sign out / change server" escape so you can never get stuck (e.g.
  if you use more than one server). Updating from the devstore + reopening is the normal path.

## 0.12.0 — layout regroup, part 1 (2026-07-10, cross-platform cut)

The first batch of the layout review you ratified (docs/design/2026-07-10-ia-regroup.md) —
the structural tidy-ups; the two bigger, more opinionated pieces (a unified notice system and
Android update screens) come next.

- **Web navigation is down to the real places.** Health and Trash left the top menu for small
  icons on the vault toolbar (they're occasional tools, not destinations); the menu is now
  Vault · Sharing · Settings (· Admin).
- **"Get andvari on your devices" is its own page.** The install hub — which had grown to
  dominate the bottom of Settings — is now a page you open from a Settings link, so Settings
  reads cleanly again.
- **You can back up from Settings.** The Backups card used to only tell you to go elsewhere;
  it now has the "Back up vault…" and "Export…" buttons right there (still one backup action,
  just reachable where you'd look for it).
- **The server address is visible in Settings** on phone and desktop — it used to disappear
  after sign-in. Read-only, with a note that you sign out to switch servers.
- **Clearer 2FA label:** the sign-in two-factor card is now "Two-factor sign-in (server)", so
  it isn't confused with the one-time codes stored inside items.
- **Web can see removed vaults too:** the "Recently removed" holding area (a sealed local copy
  of vaults you lost access to, auto-recovered if you're re-added) now appears on Sharing under
  the trash icon, matching the phone.

## 0.11.1 — trash tucks behind icons + layout tidy-up (2026-07-10, cross-platform cut)

Your dev-note pair: trash re-surfacing now, and a full layout review whose bigger proposals
are written up for you to pick from (docs/design/2026-07-10-ia-regroup.md, Tier 2).

- **Web: Trash left the main menu.** It's now a small trash icon on the vault toolbar, next
  to Import/Export — one less top-level nav item. The Trash view itself is unchanged.
- **Web + Android: recently-deleted vaults live behind a trash icon on Sharing** instead of
  always rendering under the vault list (on Android the rarely-needed "recently removed"
  holding area tucks behind the same icon — one icon, both vault-recovery lists).
- **Names untangled:** the deleted-items view is now titled "Trash" everywhere (it shared
  the name "Recently deleted" with the vaults section on Sharing — two different things,
  one label); the Sharing section is now "Recently deleted vaults".
- **Two real bugs from the layout audit:** a notice pointed web users to "Settings →
  Recently removed", a section that doesn't exist (copy fixed); and on Android, a Trash
  screen left open when the autofill gate locked the session underneath didn't kick to the
  lock screen like every other view (it does now).
- **Android finally has an app icon:** the brand rune in the house gold on the app's own
  dark brown-black — the exact wordmark geometry and colors the web app uses, as an
  adaptive icon (with a themed/monochrome variant for Android 13+ icon theming).

## 0.11.0 — vault settings get their own place (2026-07-10, cross-platform cut)

Your dev-note, delivered: vault management no longer stacks every vault's controls under the
vault list. On the **web app** and on **Android**, each shared vault row now has a **Settings**
button that opens that vault's own settings view — rename, members (web), ownership transfer,
leave, and the delete flow all live there, with a "‹ Back to vaults" header and the platform's
Back button closing the settings first. The list itself stays clean: create-vault, recently
deleted, and incoming ownership offers remain on the list (offers stay visible even while a
settings view is open). Personal vaults have no settings button — they have no vault-level
operations.

Nothing about the flows themselves changed: the type-the-vault-name delete confirm, the
copy-items-to-Personal-first rescue, ownership-transfer consent, and member verification are
the same screens, relocated. Two genuine improvements rode along: a rescue copy now keeps
reporting its progress even if you leave and reopen the settings view mid-copy (and the
delete button stays locked until that copy finishes), and on Android a copy's progress note
now names which vault it belongs to.

Desktop is unchanged in this cut — it has no vault-management screens yet (that's a separate,
larger item on the roadmap), and it simply re-reports the new version.

## 0.10.2 — the enrollment ceremony gets real on phone and desktop (2026-07-10, cross-platform cut)

Security hardening of first-time enrollment, bringing both native apps up to the web app's
ceremony ahead of family onboarding. Existing accounts are untouched — this only changes the
"Create vault" screen.

- **You now TYPE the recovery fingerprint instead of ticking a box.** Phone and desktop
  enrollment used to display the fingerprint next to a checkbox — nothing forced an actual
  comparison with the printed sheet, which is the one check a compromised server can't fake.
  Both now ask you to type the sheet's first 16 characters before the fingerprint is shown or
  the confirmation can be ticked — exactly how the web app (and the re-seal prompt) already
  work. Separators and case don't matter; a mismatch says STOP in plain words.
- **The master-password bar on natives now matches the web app.** Phone and desktop accepted
  any 8+ characters ("password1"); all clients now require the same strength floor, with a
  live strength label and honest too-weak message while you type.
- Under the hood, the enroll submit rule is now ONE shared, tested core function across both
  native apps, so the platforms can never quietly drift apart on these checks again.

## 0.10.1 — import crash fix + import robustness (2026-07-10, cross-platform cut)

Phone and desktop pick up everything below with this cut; the web app and server have been
serving the shared parts since their per-cycle deploys and re-report 0.10.1. Separately, the
web app gained **one-scan family onboarding** today (Admin → Invite a user → "Invite with QR"
mints a 60-minute invite QR/link that lands a new member on a prefilled web enrollment) — a
web/server feature with nothing for the natives to pick up. Card creation stays dark on every
client (Option A) until the 0.2.x desktop MSI is retired.

### the import "Choose file" crash is fixed (Android)

- **Tapping "Choose file" to import no longer crashes the app.** The file picker launched
  through a code path that a stale support-library version rejected on some devices
  (`IllegalArgumentException: Can only use lower 16 bits for requestCode`, from the biometric
  library dragging in a years-old `androidx.fragment`); the app now pins a current fragment
  version aligned with the rest of AndroidX, so the picker opens normally. This affected the
  release build specifically — thank you for the crash report.

### import flow, from the same pass

- **"My file is from somewhere else" now lives on the main import list** and opens the file
  picker straight away for any CSV, instead of hiding inside each source's steps and only
  bouncing you back to the list. Header detection is authoritative, so a file from an unlisted
  source still imports as whatever it actually is. Choosing a specific source now shows a
  plain "← Choose a different source" back option.
- **A broken export can no longer freeze the app** (all clients). A file with thousands of
  unreadable rows used to render every problem row at once in the confirm dialog — a
  multi-second hang that looked like a crash. The dialog now shows the first few problem rows
  plus an honest count, and every expandable list in that dialog gained the same ceiling.
- **Oversized files get their honest message again**: a file over 10 MiB now says exactly
  that, instead of a generic "could not read the selected file". And the import pre-check now
  runs inside the same error net as the parse, closing a latent crash path if the vault locks
  mid-import.

### choose where imports land (S2)

- **Imports can now target any vault you can write to.** The import confirm step gains a
  destination picker (shown only when you actually have a choice; readers' vaults are never
  offered). Changing the destination re-checks the file against *that* vault, so the
  "already in your vault" dedupe is honest per destination, and the final summary names the
  vault the rows landed in. Once an import attempt starts — including a failed partial one —
  the destination and file are locked so Retry stays an exact, duplicate-free replay. The
  parsed file (which holds every password in it) is now wiped on lock and sign-out, and an
  import whose destination vault was deleted mid-flight tells you to KEEP the CSV instead of
  falsely reporting success.

## 0.10.0 — smarter matching + vault choice + save integrity (2026-07-10, cross-platform release)

Everything below ships together to phone and desktop with this cut; the web app and browser
extension (0.8.1) have been serving the same features since their per-cycle deploys. This cut
closes the spec 02 §3.1 conformance window — every current client now carries the eTLD+1
matching rules. Card creation stays dark on every client (Option A) until the 0.2.x desktop
MSI is retired.

### web polish + desktop save integrity (cycle 7)

- **Big vaults stay fast.** Past 500 items the web vault list now renders only the rows in
  view (a windowed list with no inner scrollbar — scrolling feels identical), so a
  10,000-item vault costs ~200 DOM nodes instead of ~70,000 rebuilt on every keystroke.
  Smaller vaults render exactly as before.
- **A failed desktop save can no longer lose your edits.** The editor stays open — fields,
  attachments, and error in place — until the save actually succeeds; Cancel is disabled
  while a save is in flight; upload progress shows per attachment. **Retrying after a
  partial failure now works**: an attachment the first attempt already uploaded is
  recognized instead of wedging every retry with a cryptic server error (new items keep
  their draft identity across retries for the same reason). Attachment saves to disk go
  through the same write-then-verify-then-move discipline exports use, and every desktop
  save dialog now asks before overwriting an existing file.
- **Consistency pass across the web app**: one shared view header, keyboard-reachable
  Health rows, inline-SVG sigils (no more font-dependent runes), your email in the app bar
  instead of a raw account id, carded boot screen, and inert rows no longer pretend to be
  clickable. Vault-list rows clip gracefully at large accessibility font sizes.
- Under the hood: the two native export planners (which had already drifted apart) are now
  one shared implementation, and the natives read export data through the sync engine's
  own read surface instead of carrying a private cache reference.

### smarter site matching — eTLD+1 / Public Suffix List (extension 0.8.1 + web; natives ride the next cut)

- **Logins now match the whole site, not just the exact host you saved.** A login saved at
  `login.example.co.uk` fills on `example.co.uk` and `accounts.example.co.uk` — registrable-domain
  (eTLD+1) matching against a vendored Public Suffix List snapshot, the same base-domain behavior
  as Bitwarden/1Password. Two things deliberately got *stricter* at the same time: a saved bare
  public suffix (`github.io`, `co.uk`) no longer fills every site under it, and a match is refused
  whenever the two sides' registrable domains are positively known and **different** — so
  `foo.github.io` can never fill `bar.github.io`, and a saved `compute.amazonaws.com` no longer
  fills every EC2 tenant host. Home-network names (`nas.local`, `pihole.lan`) are untouched: when
  the list doesn't know a domain's TLD, matching stays exactly as before. (One honest caveat,
  same as Bitwarden/1Password: a multi-tenant hosting provider missing from the list's private
  section matches across its tenants until a list refresh — spec 02 §3.1 records it.)
  Snapshot dated 2026-07-09 (10,230 rules, ICANN + private
  sections; refresh procedure in `spec/psl/README.md`); the fill decision never leaves the device.
  Design breaker-passed (1 fatal / 8 serious found *before* build and amended, A1–A12); 40 new
  shared vectors run on all three implementations — including, for the first time, natively in the
  extension — and the 25 original matching vectors are byte-frozen and keep their exact outcomes.
  Web and extension (0.8.1) carry the new rules now; Android/desktop follow at the next native cut
  (spec 02 §3.1 conformance note records the window).

### browser extension 0.8.0 — update-available signal

- **The extension now tells you when a newer build is published.** An unpacked browser extension
  can't update itself, so it checks the published `/downloads/manifest.json` about once a day (and
  on browser start), and when a newer version is out it shows a calm banner in the popup —
  "Update available — andvari X" with a "Download & reload" link to the right zip for your browser.
  No silent reinstall (the browser forbids it for unpacked extensions), no toolbar-badge takeover
  (that badge still shows how many logins match the current site). The check reads only the public
  download manifest — never the vault, never your session, and it works whether locked or not. The
  web app's Devices page now spells out the same self-update posture. *(Extension bumped 0.7.0 →
  0.8.0; the version-compare fails closed on any malformed manifest so a garbled file can't nag.)*

### skipti loose ends (F18, F19 parity, F20, LC-1)

- **Choose the vault when you create an item (F18).** Android and desktop new-item editors now
  offer a vault picker instead of silently filing everything in Personal. Only vaults you can
  write to are offered, and the picker appears only for a genuinely new item with more than one
  choice. Items now carry a vault-name tag in the list and on the detail view. Editing an existing
  item can never move it — core resolves the vault as `existing ?: picked ?: personal`.
- **Move and Copy on desktop (F19 parity).** The same safe gesture the web and Android clients
  use: the copy is created and confirmed in the destination *before* anything is deleted, so a
  failed move never loses the item. A retry reuses the gesture only while the source is unchanged;
  a permission failure ends it rather than blindly replaying.
- **See who else is in a shared vault (F20).** Any member — not just the owner — can now view the
  vault's roster, read-only. You get a calm "you were added to <vault>" notice when someone shares
  a vault with you (never on a first sync of a new device, never for a vault you own or restored),
  and a shared vault this device cannot open now says so plainly instead of silently vanishing.
- **A re-delete during restore no longer eats a parked edit (LC-1).** If a shared vault was
  deleted, restored, and deleted again while you had an unsent offline edit, that edit could be
  dropped. Denials are now staged and judged against the vault's actual state after a fresh sync
  rather than against how the write arrived, so a held vault re-parks the edit instead of
  discarding it.

## 0.9.0 — quick unlock + native robustness (2026-07-10, cross-platform release)

Biometric unlock on Android, plus the two quick-win batches that make the daily-driver clients
behave. Additive: no wire change, no schema change; the fielded 0.8.0 fleet keeps working, and
the web client is unchanged except its version string. Card creation stays dark on every client
(Option A) until the 0.2.x desktop MSI is retired.

- **Quick unlock (F84).** Android can unlock the vault with a fingerprint instead of the master
  password. The account's UVK — never the password, never a derived key — is wrapped under a
  non-exportable, auth-per-use, strong-biometric-gated AES-256-GCM key in the Android Keystore
  (StrongBox where available), bound to the account so a copied blob opens nothing. The server
  learns nothing new; a quick unlock reaches exactly what a password unlock reaches, and runs the
  same identity-key substitution check. Offered on the unlock screen, in the autofill overlay,
  and in Settings.
  Honest limits, by design: the **master password is required every 30 days** (so you don't lose
  it — for a zero-knowledge vault, a forgotten master password is an availability incident) and
  after a device reboot unless the app has since reached the server. A biometric lockout never
  destroys the enrollment; changing your fingerprints invalidates it and asks for the password.
  Windows/desktop quick unlock remains deferred.
- **KDF upgrade (F61), finally implemented.** When the org raises the password-hashing policy, a
  full-password unlock silently re-keys the account to the stronger parameters. Upgrade-only, with
  a client-side floor and ceiling so a compromised server can neither weaken the KDF nor lock you
  out by demanding an absurd cost. It never runs while a recovery temp password is live.
- **Native robustness (QW-3).** A recovery temp password no longer stays silently live on
  Android/desktop — both now show a persistent banner until it's changed. Background sync no
  longer greys out the editor mid-typing (offline stalls used to lock the UI for tens of seconds).
  Desktop gained Enter-to-submit / Escape-to-dismiss everywhere, note creation, and a shared-vault
  badge; its two-factor status stopped spinning forever beside its own error. The autofill process
  now locks on idle like the app does. A password is never offered into a one-time-code box.
- **Web daily-UX (QW-2, already live on the reference server).** Master-password strength floor at enrollment and
  change; search covers notes, every website, and card names; Back steps through screens instead of
  dumping you to the lock screen; masked editor password with a confirm before Generate overwrites;
  session token lifetimes editable in Admin.
- **Security fixes found by review, worth naming.** A device that had been *revoked* kept opening
  its cached vault offline, forever, if it was only ever used through the autofill overlay — the
  overlay process never processed the revocation. It does now. And the autofill save flow could
  have its engine closed mid-save by the new idle-lock timer, failing the save and duplicating the
  item on retry.


## 0.8.0 — guided importers (2026-07-09, cross-platform release)

Queue item 5 (design: `docs/design/2026-07-09-guided-importers.md` — a 2-breaker design
pass amended the contract BEFORE build, 5 workstreams built it, and a 5-lens adversarial
review gated it). Everything client-side and zero-knowledge: import files never leave the
device; the server sees only ordinary encrypted puts.

- **Guided per-source import on all three clients.** The bare "CSV upload" became named
  flows — Chrome / Edge / Brave / Opera (one shared Chromium parser), Firefox, Bitwarden,
  1Password, LastPass — each with real export instructions. The pick tailors instructions
  and hints only; header detection stays authoritative (specificity-ordered required sets,
  so a pre-2023 LastPass file can never misroute into the Chrome parser). **Desktop gains
  the entire import flow** (it had none).
- **Three new format adapters, both impls, vector-pinned** (`import-foreign.json`; the
  original `import.json` byte-frozen and still passing identically): Bitwarden (logins +
  secure notes, custom fields preserved into notes, multi-URI splits, unknown types
  enumerated), LastPass (secure-note rows import as notes; pre-2023 7-column exports
  supported; HTML-mangle heuristic warns on copy-paste exports), 1Password 8 (archived
  items skipped + enumerated; the Apple/Safari CSV header imports through the same
  adapter). Foreign TOTP seeds only land in the TOTP field when they actually parse —
  steam:// and friends are preserved as text and enumerated, never stored as broken 2FA.
- **Vault-aware dedupe (F75).** The plan now checks the personal vault: exact matches are
  skipped ("already in your vault" — URL matching by the same normalizer autofill uses,
  TOTP compared by parsed parameters), same-site-different-secret imports as a renamed NEW
  item with "password differs" / "2FA differs" called out — the existing vault item is
  never touched, and re-importing your own export is a clean no-op. Refuse-not-degrade:
  if the vault can't be checked, the import says so instead of silently skipping the check.
- **Import report, grown up.** Every skip/rename path enumerated by name (notes imported,
  already-in-vault, differs, archived, unsupported types, unsupported TOTP), errors as
  "row N (file line M)" so multi-line notes can't desync the numbers, and one shared TOTP
  normalizer across all editors (core-hoisted).
- **F56 perf pack (measured at 10k items, fixes applied server-side, wire untouched):**
  the sync pull's OR-join lost its index bound and scanned every granted item on every
  pull — rewritten as two disjoint indexed arms (no-op pull query ~150× faster); orphan GC
  no longer holds the DB lock across filesystem work (max request stall 591 ms → ≤16 ms);
  a partial index makes the Trash janitor scan O(tombstones). Pull paging is deliberately
  recommend-only (10.4 MB / ~300 ms at 10k does not justify a wire change yet).

## 0.7.0 — cards & wallet items (2026-07-09, cross-platform release; card-create dark under Option A)

The full cards cycle in one day (design: `docs/design/2026-07-09-cards-wallet.md`,
tournament-settled), built phase-by-phase as parallel workstreams with an
adversarial review gating every slice (4 review workflows, 15 confirmed findings across
them, ALL fixed same-day). Additive end to end: fielded 0.6.0 web/Android, the 0.2.x
desktop MSI, and the 0.6.1 extension keep working untouched. **Card CREATION ships dark on
every client** (`CARD_CREATE_ENABLED` ×2 + the extension's save-flow scope — the Option A
rollout gate; the flip checklist lives in the design doc and fires when the 0.2.x MSI is
retired). Server+web deployed to the reference server; Android APK on devstore; Linux `.deb` + 0.7.0
extension zips on `/downloads`; Windows `.msi` = owner build (`ops/windows-build.md`).

- **Native card UI (Android + desktop).** Thin per-client editor/detail sections over a new
  shared core `CardDisplay` (brand recomputed from the IIN at every render — a stale stored
  brand is never trusted); live Luhn warn-not-block; unparseable-expiry warn on both natives;
  masked CVV with reveal; grouped-number reveal with bare-digit copy on the policy-cleared
  clipboard; expired chip; "Visa ••4242" row + history subtitles; CSV preflight now names
  skipped cards and points at vault backups (core `ExportCsv.Warnings.cardItems`).
- **Android card autofill.** A pure core `CardFill` planner — hostile-iframe zero-fill
  (only frame clusters anchored by their own card-number field receive values), LIST/TEXT
  type-pinning with two-pass option matching (a placeholder row never outranks the real one),
  a fit-guard so a declared maxlength can never truncate a fill into a wrong value, and
  presentations that never contain a full PAN or CVV — consumed by thin service glue with an
  explicit browser-trust gate (untrusted browsers get zero card datasets; cards are
  deliberately not URI-bound). Save side: Luhn-preferring capture (a gift-card code can't
  displace the real PAN), CVV-vs-password precedence, PAN-dedupe driving "Update card?"
  (live) vs "Save card?" (dark until the gate flips). Real-device Fold re-run = owner step.
- **Extension Cards popup (copy-only).** Masked card rows with number/expiry/CVV copy via
  the popup-only reveal route (content scripts have no path to card data); a CVV-negative
  save rule (a lone password-typed cvv/cvc/csc field can't be offered as a login-password
  overwrite); fv discipline done right — read ceiling 2, logins STILL seal at fv1, re-seals
  monotonic — structurally pinned from the web test suite. In-page card fill stays
  deliberately deferred behind the frame-egress contract.

- **formatVersion 2 with a per-doc floor (core + web).** Card-bearing docs seal at fv2;
  logins/notes stay fv1 (bit-compatible with the whole fielded fleet). Reseals are monotonic —
  `encryptItem` seals at `max(docFloor, the fv the item was decrypted at)` via a per-item map,
  and returns its fv so the wire field can never diverge from the AEAD AD. Web's five hardcoded
  `formatVersion: 1` sites now read the upload's own fv; `VaultItem` records the true stored fv
  (backup payloads now Android-parity even on the legacy-restore edge).
- **Server monotonic-fv guard (deployed).** A put/restore whose fv is below the stored row's is
  refused (`denied`, audited `push_denied/fv_downgrade`) with row + history untouched — the
  backstop that turns the 0.2.x desktop's automatic card-stripping conflict rewrite into a
  logged refusal instead of silent ciphertext loss. Provable no-op for all pre-card traffic;
  pinned end-to-end in e2e (forged fv1 downgrade over a real fv2 card row → denied, card intact).
- **Web card items (render/edit dark-launched).** Card editor (live IIN brand badge, Luhn
  warn-not-block, MM/YYYY selects preserving out-of-window stored years, digits-only + zero-pad
  + brand recompute at save — spread-only, unknown keys survive), detail view (brand + ••last4
  identity line, grouped reveal, copy-with-auto-clear, expired chip, masked CVV), list-row
  subtitles ("Visa ••4242"), and a calm fv-generic "N items … newer version" banner off the
  fail-closed undecryptable count (closes the web banner gap for every future format bump).
- **CardNormalize everywhere the same.** Pure TS port of core's CardNormalize (ASCII-only Luhn,
  IIN→brand, expiry adapters) consuming the same frozen `card.json` vectors; both ports now trim
  a pinned ASCII whitespace set (`trimAscii`) because platform `trim()`s disagree at the Unicode
  margins (JS strips U+FEFF, JVM strips U+001C–1F) — divergence vector-pinned in card.json.
- **CSV export honesty.** `CsvWarnings.cardItems` split out of the note catch-all; the export UI
  names skipped cards and points at `.andvari` backups (which carry cards as ordinary items).
  Spec 07 §1 updated; core's matching `cardItems` lands first thing in the Android phase.
- Autofill classifier groundwork (6 card `FieldKind`s, CVV demotion, token-bounded card keyword
  fallback firing only where the legacy verdict was NONE — card-free login verdicts bit-identical,
  204 card vectors) ships in core now; Android/desktop/extension consume it in phases 3–7.
- Adversarial review: phase 1 — 7 confirmed findings, all fixed; phase 2 — 7-lens review, 5 low
  findings confirmed → all fixed same-day, 2 refuted with traces.

## 0.6.0 — item history + undelete (2026-07-08, cross-platform release)

The "fat-finger seatbelt" release — the version bump (0.5.0 → 0.6.0) that gathers this cycle's
user-facing features into a coordinated release across web, Android, and desktop. Additive and
backward-compatible: the server's per-platform `minVersion` gate is unset, so older 0.5.0 clients
keep working. Web + server deployed to the reference server; Android APK on devstore; Linux `.deb` published to
`/downloads`; Windows `.msi` follows (owner build). Every server-side piece was DB-snapshotted,
health-checked, and adversarially reviewed before ship.

- **Item history — roll back a fat-fingered password.** Every item's last 10 ciphertext versions
  (silently archived server-side since v1, previously unreachable — backlog F63) are now exposed
  via a grant-checked `GET /items/{id}/versions` and decrypted client-side under the held vault key.
  A per-item "Version history" panel (all three clients) reveals each past value and restores one
  with a tap. Honest bound: "up to the last 10 saves." Zero-knowledge intact — the server stores and
  learns nothing new. (Item AD binds `(vaultId, itemId, formatVersion)`, not rev, so an old version
  opens under the current key; history resets at a future vault-key rotation, by design.)
- **Undelete — a Trash to recover deleted items.** A grant-scoped `GET /items/deleted` lists
  tombstoned items (each named from its last archived version, since a tombstone carries no
  plaintext), and a dedicated `POST /items/{id}/restore` un-tombstones cleanly — a deliberate design
  choice over a plain put, which would flag an edit-over-tombstone conflict and spawn a spurious
  duplicate. A "Recently deleted" view on all three clients. (Attachments are not restored — their
  blobs are hard-unlinked at delete; passwords/notes/fields return. Trash retention is currently
  unbounded — a windowing decision, F49.)
- **Recovery hardening (earlier in the cycle, additive under 0.5.0).** F57 escrow re-seal across all
  three clients (a hostile server cannot redirect the UVK escrow — the new fingerprint is verified
  from the printed sheet), F59 admin escrow-download, a passed account-recovery drill, and the
  pre-migration integrity batch — together unblocking the real-secrets migration.

## v6-QW1 — TOTP-QR + devices hub + purge gauges (2026-07-08, deployed to the reference server)

Additive to 0.5.0 (no client-version bump — web+server only; Android/desktop unchanged at
0.5.0). Deployed to the reference server and verified (bundle sha matches repo dist, both new gauges live in
`/metrics`); adversarial review 7/7 confirmed → fixed/documented before ship.

- **Two-factor QR + a "get andvari on your devices" hub (v6-QW1, web + server).** Server-TOTP
  enrollment now renders the `otpauth://` URI as a scannable QR so a family member enrolls by
  camera instead of hand-copying a 32-character secret (a dependency-free vendored encoder,
  rendered entirely client-side — nothing new leaves the browser; the copy-URI / copy-secret
  fallbacks stay). A new Settings section points at every real client — this browser, the
  devstore Android install (with its own QR), and the Windows installer once the owner
  publishes it (it reads the `/downloads/manifest.json` the server already serves, showing an
  honest "not published yet" until then) — and hides those pointers on the public break-glass
  origin. Server-side, two additive `/metrics` gauges (`andvari_vaults_deleted_pending`,
  `andvari_vaults_purge_overdue`) expose the Skipti janitor's purge backlog so the
  design-mandated stalled-purge alert has a series to fire on.

## 0.5.0 — shared-vault lifecycle "Skipti" (2026-07-08)

Owner gripe 1 closed fleet-wide: shared vaults are no longer immortal. Server schema v4
(live on the reference server, migrated with a pre-v4 snapshot), web UI deployed, Android APK
vc 16260489 on devstore; the desktop app inherits the client protections through the
shared engine (UI parity rides the future MSI rebuild). All wire changes additive —
fielded 0.4.0/0.2.x clients unaffected, no minVersion pin armed.

- **Delete a shared vault** (owner): type-the-exact-name confirm with an honest
  "what this does and doesn't erase" block, optional "Copy items to my Personal vault
  first…", 7-day grace, then a daily janitor purge that reduces items to permanent
  ciphertext-free tombstones and wipes every grant's key material.
- **Restore within grace** — Sharing → Recently deleted; brings the vault back for every
  member with everything in it, including members' parked offline edits (replayed with
  their original ids).
- **Leave a shared vault** (non-owner); owners are told to transfer or delete instead.
- **Transfer ownership** — two-phase: the owner offers (14-day expiry, one pending max),
  the recipient sees a consent screen that renders only after the offer proof verifies
  against the vault's own key, accepts by re-wrapping the vault key under their own
  account key. The old owner stays on as a writer.
- **Rename a shared vault** (owner) — name stays ciphertext to the server.
- **Move / Copy an item between vaults** — copy-leg-first with a positive server
  confirmation before the source is touched; attachments are re-encrypted under fresh
  file keys so ciphertext can't be linked across vaults.
- **Lifecycle proofs (ZK preserved):** every destructive action carries an HMAC minted
  under a key derived from the vault key, which the server never holds — clients verify
  removals/deletes/transfers as genuine owner actions; anything unverifiable lands in a
  local holding area with a warning instead of being silently dropped. The holding area
  is durable on phones (ciphertext-only at rest).
- Server hardening that rode along: uniform-403 guard order (no vault-existence oracle),
  idempotency by operation identity (a stale delete retry can never undo a restore),
  denied results never cached (parked edits re-apply after restore), removal proofs
  stored durably, the members list refused on the public break-glass origin, split
  destructive/recovery rate buckets so a delete spree can't block its own undo.

## 0.5.0-era refinement batches (v5 cycle, B1–B8 — all deployed)

Polish, fixes, and half-wired features across the shipped stack, landed as eight reviewed
batches over 2026-07-07 and carried to the whole fleet with the 0.5.0 release (the version
constant was pinned once, by batch B4).

- **Vault screen chrome (web).** The toolbar no longer overflows — the two export actions
  fold into an "Export ▾" menu (viewport-clamped, keyboard-navigable) so the search box
  keeps its width; the header survives phone widths with Lock always reachable; light-theme
  buttons and the item monogram are legible in both themes; the connectivity dot is honest
  (green only after a successful sync, grey on a sustained disconnect).
- **Android autofill resurrected.** Fixed the four reasons it produced zero suggestions on
  every browser: missing package-visibility (`<queries>`), a Chrome signing-cert pin
  truncated by one base64 character (now guarded by a core 32-byte-decode test),
  `supportsInlineSuggestions` never declared, and every failure collapsing into silence. New
  in-app **Autofill status** screen (service/vault state, last request with the "why nothing
  filled" reason and the caller's observed cert digest, and a self-expiring debug log that
  records only field types/counts/host names — never values), a **"Open andvari"** fallback
  row so a fill request is never dead-silent, and a post-unlock no-match message. Firefox and
  Samsung pins are captured on-device via the new screen (`docs/autofill-fold-debugging.md`).
- **Backups (ops).** The nightly clean-snapshot job no longer silently failed every night
  after the first (VACUUM INTO refused to overwrite — PBS/B2 had been carrying a frozen
  first-night copy); the snapshot is now `600` from creation and failures escalate to
  journald instead of unwatched cron mail.
- **Errors that tell the truth (web).** A VPN blip no longer reads as "Wrong master
  password"; a transient policy-fetch failure no longer claims the escrow ceremony isn't
  done (Retry with feedback instead); item deletes can't lie in either direction
  (permission vs connectivity vs server error, and a committed delete is never reported
  as "nothing was removed"); sharing errors drop raw wire codes; enrolling can't strand
  you on a consumed invite after a network hiccup.
- **Release & update truth.** One version constant now feeds the server, desktop, and the
  build gate (0.4.0 shipped with two modules still self-reporting 0.3.0); desktop
  identifies itself as `windows`/`linux` on the wire (it said `android`, so a desktop
  update-pin could never reach it); the "update available" banner shows above every
  desktop screen with the download link (it only showed on a screen signed-in users never
  see, and Linux compared itself against the Windows manifest); a 426 minVersion refusal
  is a real blocking "Update required" screen on desktop.
- **Safety rails.** The last active administrator can no longer be disabled (one
  unconfirmed click used to lock the whole instance, recoverable only by DB surgery) —
  refusals are audited; the admin Users list confirms before disabling; the spec's
  server-knowledge table now matches the real schema exactly; the conflict-copy and
  password-strength derivations are vector-pinned across both implementations; the
  annual escrow-drill reminder actually exists now (n8n `wf-escrowdrill-001`).
- **Session & sync integrity (web).** Token refresh is single-flighted per tab and
  coordinated across tabs (two concurrent refreshes used to trip the server's theft
  heuristic and revoke the whole device); a transient 502 during refresh no longer signs
  every tab out with a false "revoked" message; Lock and auto-lock keep the session and
  land on the lighter "Welcome back" unlock with a reason line (locking one tab locks
  them all); plain session expiry says so instead of claiming revocation; with the live
  socket down the vault polls over HTTP and offers a manual "Sync now" (it used to freeze
  silently); the client now enforces the spec's tamper checks (server identity-key
  cross-check at unlock, rollback/replay rejection, and a resync must be a full snapshot
  before local state is replaced).
- **Native data-safety.** Rotating or folding the phone mid-edit no longer wipes typed
  work (and a save finishing mid-fold closes the editor it should); unlock no longer
  freezes the UI for seconds (argon2 off the main thread); screens are excluded from
  Recents thumbnails/recordings (except the Autofill status screen, which stays
  screenshot-able on purpose); clipboard secrets are marked sensitive and cleared without
  ever clobbering something you copied later; sign-out revokes the device server-side
  even from the locked screen; a mispicked huge attachment can't crash the app; TOTP
  secrets can actually be typed by hand on all three clients (the field used to rewrite
  itself on the first keystroke); read-only members no longer see Edit/Delete buttons
  whose work the server would destroy; and items written by a future app version show as
  "N items need an app update" instead of silently vanishing from lists.

## 0.4.0 — backups & export, auto-lock, forward-compat, sync liveness

- **Back up vault** (all clients). One file, encrypted with a passphrase you choose
  (your master password is a fine choice — the backup is then exactly as protected as
  your vault). Full fidelity: every vault you can read, TOTP, password history,
  attachments (opt-in, capped), restorable years from now with nothing but the file,
  the passphrase, and the documented format (spec 07). `tools/backup-cli` verifies,
  dumps, and extracts backups offline. Restore flows in clients come next release —
  the file format is frozen and forward-safe now.
- **Export for another password manager** (all clients). Chrome-compatible CSV with a
  `totp` column (andvari's own importer round-trips it; other managers import the
  Chrome columns). The export screen names exactly what a CSV cannot carry.
- **Auto-lock enforced.** The org policy's `autoLockSeconds` now actually locks all
  three clients after inactivity (including the Android autofill path), and native
  clients honor the clipboard-clear policy instead of a hardcoded 30 s.
- **Forward compatibility fixed.** Editing an item written by a NEWER client version
  no longer silently strips fields it doesn't know (spec 02 §3 is now enforced and
  vector-tested in both implementations). This also fixes three live bugs: Android
  resetting `favorite` on every edit, both native editors wiping password history,
  and native edits truncating multi-URI logins to one URI.
- **Sync liveness.** Web reconnects its live-sync socket after drops (server deploys,
  laptop sleep) with fresh one-shot tickets; native clients sync on foreground and
  every 5 min while open, so revocations and policy changes actually arrive.
- **Safety rails.** Delete now asks for confirmation everywhere; deleting is still
  fleet-wide. New-client-version documents fail closed instead of being downgraded.
- **Ops.** `user_lookup` no longer writes the looked-up email into audit logs;
  escrow uploads are structurally validated; a typed 426 upgrade-path surfaced in the
  client API + an admin drill doc; recovery-cli gained an offline escrow-canary
  `verify` and a portable fat jar; Uptime-Kuma now watches `/healthz` via a
  hypervisor-relayed push monitor (dead-mans if the hypervisor host dies too).
- Fielded 0.3.0 clients keep working; no wire or schema changes require upgrade.

## 0.3.0 — family sharing, offline cache, CSV import, autofill

- **Family sharing.** Create shared vaults and add household members. Each member grant
  seals the vault key to that member's identity key (`crypto_box_seal`); before sending it
  you verify their short **identity code** out of band (in person / by phone) — that code is
  derived from a key the server can't forge. Web has a full Sharing screen (create, add by
  email with the fingerprint check, change role, remove); native apps open shared vaults and
  show your own identity code. Removing a member is revocation-only in v1 (they keep anything
  they already saw; key rotation is a later release).
- **Durable offline cache** (native). Android/desktop keep an encrypted on-device copy of the
  vault, so the app opens instantly and works **offline** (read + queue edits) until it
  reconnects. Only ciphertext is stored; the master password is still required to unlock.
- **CSV import.** Import from Chrome/Edge or Firefox password exports (web + native). Parsing
  is fully on-device; the file never leaves your machine. Handles quoting/dedupe/rename and
  warns that the export holds plaintext — delete it after. An interrupted import resumes
  without creating duplicates.
- **Android autofill** (fill-only). andvari can fill logins in Chrome and other apps. Matching
  is strict (exact host or a true subdomain — never a look-alike or a whole TLD) and honors a
  web domain only from a trusted browser. Locked → tap to unlock in place. Enable it in
  Settings → Passwords & autofill.
- **Security hardening.** Real client IPs behind the proxy for rate-limits/audit; per-user
  upload caps; WebSocket auth via a single-use ticket (no token in URLs); no emails in audit
  logs; tighter CSP. Desktop now defaults to the tailnet URL (auto-migrates once).
- Fielded 0.2.4 (Android) / 0.2.0 (desktop) clients keep working against the upgraded server.

## 0.2.4 — default to the tailnet server

- Default server URL is now https://andvari.<tailnet-domain> (reachable from any
  Tailscale device; the old LAN address isn't, from off its own network segment). Existing installs
  on the old default auto-migrate once. Changing the server now reloads the recovery
  key immediately (no restart).

## 0.2.3 — boot crash FIXED

- Fixed the ClassNotFoundException that crashed the app on launch since v0.1.0: the
  manifest referenced MainActivity/Application by relative name (resolved against the
  `com.silencelen.andvari` namespace) while the classes live in package
  `io.silencelen.andvari.app`. Now fully-qualified. The app launches to the Welcome
  screen (verified on-device). Crash reporter + ProfileInstaller changes from 0.2.1–0.2.2 kept.

## 0.2.2 (Android boot-crash diagnostic)

- Disable ProfileInstaller auto-init (a pre-Application startup step that can crash on
  some Android 15/OEM builds) — perf-only, safe to drop.
- Crash reporter now renders with a plain Android view (no Compose), so a crash in the
  Compose layer itself is still shown on the next launch to screenshot.

## 0.2.1 (Android diagnostic)

- On-screen crash reporter: if the app hits an unhandled error, the next launch shows
  the stack trace to screenshot (no adb needed). Diagnostic aid; no feature changes.

## 0.2.0

- Encrypted file attachments on items: attach from the editor, download+decrypt from
  the detail view. Per-file keys; the server only ever stores ciphertext chunks.
- Server-TOTP (Settings): enroll an authenticator as the second factor that
  break-glass/public logins require. Sign-in now prompts for a code when the server
  asks for one.
- Matches server/web 0.2.0 (admin console, password health, password change live in
  the web app).

## 0.1.0 (first release)

First Android client for the in-house andvari password manager.

- Sign in and enroll (invite + recovery-fingerprint confirmation) against the
  andvari server (by default the reference server's address; configurable in the sign-in
  screen).
- Zero-knowledge: your master password derives all keys on-device; the server only
  ever sees ciphertext. A relaunch re-prompts for the master password (the vault key
  is never stored).
- Vault: search, logins and secure notes, per-item detail with copy-to-clipboard
  (auto-clears after 30s), live rolling TOTP codes, and a strong password generator.

**Note:** enrollment needs the server's escrow recovery key configured first (the
one-time offline ceremony). Until then the server disables new-account creation.
