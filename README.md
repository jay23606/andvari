<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/brand/lockup-horizontal-dark.svg">
  <img src="assets/brand/lockup-horizontal-light.svg" alt="andvari" width="340">
</picture>

<!-- Take this line out at the cut-over to 1.0.0. -->
_This is the development branch for andvari 1.0.0, which is not released yet. The apps, the public server and the store listings named below arrive with it. The released version is 0.30.0: see Releases, or the `main` branch for its code._

**the keeper of the hoard**

A free, open-source password manager. Use our server or run your own.

[![Release](https://img.shields.io/github/v/release/silencelen/andvari?label=release)](https://github.com/silencelen/andvari/releases)
![Apps: GPL-3.0-or-later](https://img.shields.io/badge/apps-GPL--3.0--or--later-555)
![Server: AGPL-3.0-or-later](https://img.shields.io/badge/server-AGPL--3.0--or--later-555)
![Android | Windows | Linux | Chrome | Edge | Firefox | web](https://img.shields.io/badge/runs%20on-Android%20%7C%20Windows%20%7C%20Linux%20%7C%20Chrome%20%7C%20Edge%20%7C%20Firefox%20%7C%20web-555)

[Website](https://andvaripass.com) · [Get the apps](https://andvaripass.com/apps/) · [Run your own server](docs/self-hosting.md) · [How the security works](https://andvaripass.com/security/) · [Releases](https://github.com/silencelen/andvari/releases)

</div>

<p align="center">
  <img src="https://andvaripass.com/assets/img/readme-hero.webp" alt="andvari on a computer and on a phone" width="880">
</p>

<!-- The iPhone lines say "coming" until the iPhone app is in the App Store; then add iPhone to the
     "runs on" badge, the table under "Get it" and the paths table. -->

**Releases and branches.** The tagged versions of andvari are released ones, and the branch
`main` holds the newest of them. Any other branch of this repository, `public-next` among them,
is a line of work and not a release: parts of it can be unfinished, its documents can describe
the released version where its code has moved on, and it is not meant for a server or a vault
that you depend on.

## What it is

andvari is a free, open-source password manager for you and the people you share with. It keeps your
logins, notes and payment cards, with their attachments. Authenticator codes (TOTP) for your logins
are built in.

In the andvari apps, your vault is synced to all your devices and unlocked only on them, with your
master password. Whichever andvari server you use has no key to open it, unless you turn on account
recovery by the person who runs a private server; that person then holds a key that can open your
vault, to recover it for you.

- **Shared vaults.** The people you've connected with on the same server share logins, notes and
  cards. Changes show up within seconds on the others' open, unlocked devices, and on the rest the
  next time they unlock.
- **Autofill.** On Android, in your other apps, and in Chrome once you turn on andvari in Android's and
  Chrome's autofill settings. In Chrome, Edge and Firefox, the extension fills logins, fills payment cards in
  the card fields of supported payment providers, and copies a login's one-time code.
- **Password health.** Weak and reused passwords, logins you haven't checked in a while, and, when
  you ask, which are in known breaches.
- **Yours to take.** Export every item, whenever you like, as a backup file or a spreadsheet.
- **No ads.** The apps send no analytics, tracking or crash reports.

## Get it

| Where | How |
|---|---|
| Android | the APK from [Releases](https://github.com/silencelen/andvari/releases); Google Play follows later |
| Windows | the `.msi` from Releases |
| Linux | the `.deb` (Debian, Ubuntu) or the Arch package from Releases |
| Chrome, Edge | the Chrome Web Store |
| Firefox | the signed add-on from [vault.andvaripass.com](https://vault.andvaripass.com/downloads/andvari-extension-firefox-1.0.0.xpi) (Firefox 140 or later) |
| The web | [vault.andvaripass.com](https://vault.andvaripass.com), or your own server's address |
| iPhone | coming |

Every release on GitHub since 0.27.0 lists SHA-256 checksums in `SHA256SUMS-<version>.txt`, signed with our [release key](release-key.asc) in `SHA256SUMS-<version>.txt.asc`, so you can check a file before you install it. Download both and the release key next to your file, then run:

```
gpg --import release-key.asc
gpg --verify SHA256SUMS-<version>.txt.asc SHA256SUMS-<version>.txt
sha256sum -c --ignore-missing SHA256SUMS-<version>.txt
```

`gpg --verify` should say "Good signature from andvari releases" and show the fingerprint `741C F143 A5E1 EDF3 B9CB  E923 D1CC 699A 5984 17FC`. Compare it with this one: if it matches, a warning that the key isn't certified is normal. On Windows, install [Gpg4win](https://gpg4win.org) to run the two `gpg` commands, then `Get-FileHash <file> -Algorithm SHA256` gives the checksum to compare with the list.

## Our server, or your own

**The public andvari server** at `vault.andvaripass.com` is free and best effort, with daily off-site
backups, for people in the United States aged 13 or older; keep your own exports too. Sign up in any
app with your email address and save your recovery kit.

**Your own server** is the same software, for you and anyone you choose, on a computer that stays on:
a Linux machine with Docker, a domain name and a certificate your phones trust. Everyone joins by
invitation. [`docs/self-hosting.md`](docs/self-hosting.md) walks through it.

## Honest limits

- **Nobody can reset your master password for you on the public server.** You keep a recovery kit; lose
  both, and your vault can't be recovered by anyone.
- **Keep your own exports.** The public server is best effort.

More: [what andvari can and can't protect you from](https://andvaripass.com/security/#limits), and
the threat model in [`spec/05-threat-model.md`](spec/05-threat-model.md).

## For developers

| Path | What |
|---|---|
| `spec/` | the protocol and crypto specification (start with [`00-overview.md`](spec/00-overview.md)), and the shared test vectors |
| `core/` | Kotlin Multiplatform: crypto, models, sync engine |
| `server/` | the server |
| `app-android/`, `app-desktop/` | the Android and desktop apps |
| `web/` | the web version, a second implementation of the spec, in TypeScript |
| `extension/` | the browser extension for Chrome, Edge and Firefox |
| `app-ios/` | the iPhone app (coming) |
| `deploy/` | the self-hosting bundle |
| `tools/` | andvari-cli (the command-line client), offline recovery and backup tools, the vector generator, the update signer |
| `scripts/` | the test gate (`verify.sh`) and the build and release scripts |

The protocol is implemented twice, in Kotlin and in TypeScript, and both are checked against the
shared test vectors in `spec/test-vectors/`. [`CONTRIBUTING.md`](CONTRIBUTING.md) walks from a clone
to a passing test run, and [`CHANGELOG.md`](CHANGELOG.md) lists what changed in each release.
Screen-reader support differs by app: [`docs/accessibility.md`](docs/accessibility.md). Report
security problems privately, as [`SECURITY.md`](SECURITY.md) describes.

## License

The server is under the GNU Affero GPL v3.0 or later. The apps, the web version, the browser
extension, the shared core, the tools, the specification and the documents are under the GNU GPL
v3.0 or later; the iPhone app also carries one additional permission, for Apple's App Store. [`LICENSING.md`](LICENSING.md) gives the full terms
and why the split is deliberate.

The name andvari, the rune mark and the drawn wordmark identify this project. The code's licenses do
not cover them; [`assets/brand/BRAND.md`](assets/brand/BRAND.md) says how you may use them.
