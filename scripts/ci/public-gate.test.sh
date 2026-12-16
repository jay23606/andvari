#!/usr/bin/env bash
# Self-test for scripts/ci/public-gate.py, the hosted public gate's scanner.
#
# Every rule is proved both ways on throwaway git repositories: a fixture that must trip it and a near miss that
# must not. The scope is proved too (only ADDED lines, the doc-scope rules only in Markdown and messages, a bare
# @login only in messages), and so is the part that makes the gate worth having on an outside pull request: a pull
# request that rewrites the scanner to pass itself is still judged by the base branch's copy.
#
# No fixture is written literally. Private addresses, secret shapes and invisible characters are put together at
# run time (the invisible ones from octal byte escapes), so this file itself trips no scanner, this one included.
# No network: the "remote" of the base-copy test is a local repository.
#
# Usage: scripts/ci/public-gate.test.sh
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCAN="$HERE/public-gate.py"

T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null
export GIT_AUTHOR_NAME=fixture GIT_COMMITTER_NAME=fixture
export GIT_AUTHOR_EMAIL=fixture@example.com GIT_COMMITTER_EMAIL=fixture@example.com

# ---- fixture parts -----------------------------------------------------------------------------------------------
ip4() { local IFS=.; printf '%s' "$*"; }
rep() { local s; s=$(printf "%${2}s" ''); printf '%s' "${s// /$1}"; }
at='@'
sl='/'
bs='\'
ts='ts'
RLO=$'\342\200\256'    # U+202E right-to-left override
LRI=$'\342\201\246'    # U+2066 left-to-right isolate
ZWSP=$'\342\200\213'   # U+200B zero-width space
LSEP=$'\342\200\250'   # U+2028 line separator
BOM=$'\357\273\277'    # U+FEFF
SHY=$'\302\255'        # U+00AD soft hyphen
EACUTE=$'\303\251'     # U+00E9, ordinary non-ASCII
ARROW=$'\342\206\222'  # U+2192, ordinary non-ASCII
SEC_ADDR="report${at}vendor-security.test"

# ---- the base repository -----------------------------------------------------------------------------------------
R="$T/repo"
git init -q -b main "$R"
mkdir -p "$R/docs" "$R/src"
printf 'Report a problem: <%s>.\n' "$SEC_ADDR" > "$R/SECURITY.md"
printf 'one\nlegacy %s here\nthree\n' "$(ip4 10 1 2 3)" > "$R/docs/legacy.md"
printf 'old notes: %s\n' "$(ip4 192 168 7 7)" > "$R/notes.txt"
printf 'fun main() {}\n' > "$R/src/Main.kt"
git -C "$R" add -A
git -C "$R" commit -q -m "Base"
BASE=$(git -C "$R" rev-parse HEAD)

fails=0 ran=0
HEAD_SHA=

reset_to_base() { git -C "$R" checkout -q -f --detach "$BASE"; git -C "$R" clean -q -fdx; }

# write_file <path> <content>: the content plus a final newline, in the work tree of $R.
write_file() { mkdir -p "$(dirname "$R/$1")"; printf '%s\n' "$2" > "$R/$1"; }

commit_all() { git -C "$R" add -A; git -C "$R" commit -q --allow-empty -m "${1:-Add a file}"; HEAD_SHA=$(git -C "$R" rev-parse HEAD); }

# expect <want-exit> <label> [<must-show> [<must-not-show>]]: run the scanner on BASE..HEAD_SHA, with the pull
# request's title and body files when PR_ARGS names them.
PR_ARGS=()
expect() {
  local want="$1" label="$2" show="${3:-}" hide="${4:-}" out rc ok=1
  out=$(python3 -I "$SCAN" "${PR_ARGS[@]}" "$R" "$BASE" "$HEAD_SHA" 2>&1); rc=$?
  ran=$((ran + 1))
  [ "$rc" = "$want" ] || ok=0
  if [ -n "$show" ] && ! grep -qF -- "$show" <<<"$out"; then ok=0; fi
  if [ -n "$hide" ] && grep -qF -- "$hide" <<<"$out"; then ok=0; fi
  if [ "$ok" = 1 ]; then
    echo "  ok   $label (exit $rc)"
  else
    echo "  FAIL $label: wanted exit $want${show:+, showing [$show]}${hide:+, never [$hide]}; got exit $rc" >&2
    printf '%s\n' "$out" | sed 's/^/       /' >&2
    fails=$((fails + 1))
  fi
}

# file_case <want-exit> <label> <path> <content> [<must-show> [<must-not-show>]]
file_case() {
  reset_to_base
  write_file "$3" "$4"
  commit_all
  expect "$1" "$2" "${5:-}" "${6:-}"
}

# msg_case <want-exit> <label> <message> [<must-show> [<must-not-show>]]: an empty commit carrying the message.
msg_case() {
  reset_to_base
  commit_all "$3"
  expect "$1" "$2" "${4:-}" "${5:-}"
}

# hit <label> <path> <token> <rule>: the token trips the rule, and the log shows its first 4 characters, never 8.
hit() { file_case 1 "$1" "$2" "text before $3 text after" "HIT $4 $2:1 ${3:0:4}***" "${3:0:8}"; }
miss() { file_case 0 "$1" "$2" "text before $3 text after"; }

echo "==> public gate scanner self-test"

echo "--- private-ip (doc scope)"
hit  "IPv4 10/8 in a doc"            docs/guide.md "$(ip4 10 20 30 40)" private-ip
hit  "IPv4 172.16/12 in a doc"       docs/guide.md "$(ip4 172 31 0 9)" private-ip
hit  "IPv4 192.168/16 in a doc"      docs/guide.md "$(ip4 192 168 1 20)" private-ip
hit  "IPv4 100.64/10 (CGNAT) in a doc" docs/guide.md "$(ip4 100 101 5 6)" private-ip
hit  "IPv4 169.254/16 in a doc"      docs/guide.md "$(ip4 169 254 0 1)" private-ip
hit  "IPv6 ULA fd00::/8 in a doc"    docs/guide.md "fd12:3456:789a::1" private-ip
hit  "IPv6 ULA fc00::/8 in a doc"    README.md "fc00::/7" private-ip
hit  "IPv6 link-local in a doc"      docs/guide.md "fe80::1ff:fe23:4567:890a" private-ip
miss "near miss: 172.32.x is public"         docs/guide.md "$(ip4 172 32 0 1)"
miss "near miss: 100.128.x is outside CGNAT" docs/guide.md "$(ip4 100 128 0 1)"
miss "near miss: TEST-NET-3 address"         docs/guide.md "$(ip4 203 0 113 7)"
miss "near miss: IPv6 documentation prefix"  docs/guide.md "2001:db8::1"
miss "near miss: a four-part version number" docs/guide.md "v1.$(ip4 10 0 1)"
miss "near miss: a lone hex word fd00"       docs/guide.md "colour fd00 and fe80 alone"
miss "scope: a private address in code"      src/Emulator.kt "val host = \"$(ip4 10 0 2 2)\""

echo "--- private-name (doc scope)"
hit  "a .local name in a doc"     docs/guide.md "printer.local" private-name
hit  "a .lan name in a doc"       docs/guide.md "nas.lan" private-name
hit  "an .internal name in a doc" docs/guide.md "db.internal" private-name
hit  "a .home.arpa name in a doc" docs/guide.md "router.home.arpa" private-name
hit  "a tailnet name in a doc"    docs/guide.md "tail0000.${ts}.net" private-name
miss "near miss: localhost"                docs/guide.md "http://localhost:8080"
miss "near miss: /usr/local/bin"           docs/guide.md "/usr/local/bin/tool"
miss "near miss: the bare suffix named"    docs/guide.md "names under the .local suffix"
miss "near miss: a longer label (.lanes)"  docs/guide.md "traffic.lanes and data.localdomain.example.com"
miss "scope: a .local name in code"        src/Mdns.kt "val n = \"printer.local\""

echo "--- personal-path (doc scope)"
hit  "the root home path in a doc" docs/guide.md "${sl}root${sl}andvari/data" personal-path
hit  "/home/<name>/ in a doc"     docs/guide.md "${sl}home${sl}alice${sl}vault" personal-path
hit  "/Users/<name>/ in a doc"    docs/guide.md "${sl}Users${sl}alice${sl}Library" personal-path
hit  "C:\\Users\\<name>\\ in a doc" docs/guide.md "C:${bs}Users${bs}alice${bs}AppData" personal-path
miss "near miss: a placeholder name"       docs/guide.md "${sl}home${sl}<you>${sl}vault"
miss "near miss: \$HOME and ~"             docs/guide.md "\$HOME/.config and ~/.config"
miss "near miss: C:\\Users\\Public\\"      docs/guide.md "C:${bs}Users${bs}Public${bs}Desktop"
miss "near miss: a root folder in a chroot" docs/guide.md "${sl}srv${sl}chroot${sl}root${sl}x"
miss "scope: a personal path in a script"  tools/run.sh "cd ${sl}root${sl}build"

echo "--- email (doc scope)"
hit  "a personal address in a doc"   docs/guide.md "jane.doe${at}mail-provider.test" email
miss "near miss: a noreply address"  docs/guide.md "12345+someone${at}users.noreply.github.com"
miss "near miss: example.com"        docs/guide.md "someone${at}example.com and x${at}mail.example.org"
miss "near miss: example.net"        docs/guide.md "admin${at}example.net"
miss "near miss: SECURITY.md's own address" docs/guide.md "$SEC_ADDR"
miss "near miss: an @2x image name"  docs/guide.md "icon${at}2x.png"
miss "scope: an address in code"     src/Mail.kt "val to = \"jane.doe${at}mail-provider.test\""

echo "--- secret shapes (every file)"
hit  "PEM private key header"   src/Key.kt "-----BEGIN ""RSA PRIVATE KEY-----" secret-private-key
hit  "PEM private key (plain)"  docs/guide.md "-----BEGIN ""PRIVATE KEY-----" secret-private-key
hit  "GitHub ghp_ token"        src/Config.kt "ghp_""$(rep a 36)" secret-github-token
hit  "GitHub ghs_ token"        scripts/x.sh "ghs_""$(rep Z 36)" secret-github-token
hit  "GitHub github_pat_ token" src/Config.kt "github_""pat_$(rep B 30)" secret-github-token
hit  "AWS access key id"        src/Config.kt "AKIA""IOSFODNN7EXAMPLE" secret-aws-key
hit  "Slack token"              src/Config.kt "xox""b-1234567890-abcdefghij" secret-slack-token
hit  "Google API key"           src/Config.kt "AI""za$(rep C 35)" secret-google-api-key
hit  "JWT shape"                web/token.ts "ey""JhbGciOiJIUzI1NiJ9.ey""JzdWIiOiIxIn0.c2lnbmF0dXJl" secret-jwt
miss "near miss: PEM public key"      src/Key.kt "-----BEGIN PUBLIC KEY-----"
miss "near miss: token prefixes alone" src/Config.kt "ghp_ github_pat_ xoxb- AIza AKIA1234 prefixes"
miss "near miss: a JWT header alone"  web/token.ts "ey""JhbGciOiJIUzI1NiJ9"
miss "near miss: long hex and base64 (no entropy rule)" spec/vectors.json "\"$(rep f 64)\" \"$(rep Q 88)==\""

echo "--- invisible-char (every file)"
file_case 1 "U+202E right-to-left override in code" src/Evil.kt "val ok = true // ${RLO} } if (admin) {" "HIT invisible-char src/Evil.kt:1 U+202E" "$RLO"
file_case 1 "U+200B zero-width space in code"       web/a.ts "const a${ZWSP}b = 1" "HIT invisible-char web/a.ts:1 U+200B"
file_case 1 "U+2066 isolate in code"                web/b.js "x = '${LRI}'" "U+2066"
file_case 1 "U+2028 line separator in data"         web/c.json "{\"k\": \"a${LSEP}b\"}" "U+2028"
file_case 1 "U+FEFF byte-order mark in a doc"       docs/bom.md "${BOM}# Title" "U+FEFF"
file_case 1 "U+00AD soft hyphen in text"            extension/INSTALL.txt "in${SHY}stall" "U+00AD"
miss "near miss: ordinary non-ASCII (e-acute, arrow)" docs/guide.md "caf${EACUTE} ${ARROW} next"

echo "--- at-mention and the other message rules"
msg_case 1 "a bare @login in a message" $'Fix the parser\n\nThanks @octocat for the report.' "HIT at-mention" "@octocat"
msg_case 0 "near miss: @login in backticks" $'Fix the parser\n\nThe `@octocat` handle and ``@types/node`` stay quoted.'
msg_case 0 "near miss: inside a fenced block" $'Fix the parser\n\n```\nnpm i @types/node\n```'
msg_case 0 "near miss: a noreply sign-off" "Fix the parser

Signed-off-by: Someone <12345+someone${at}users.noreply.github.com>"
msg_case 1 "an e-mail address in a message"  "Fix the parser (jane.doe${at}mail-provider.test)" "HIT email"
msg_case 1 "a private address in a message"  "Point at $(ip4 192 168 1 20)" "HIT private-ip"
msg_case 1 "an IPv6 ULA in a message"        "Point at fd00::1" "HIT private-ip"
msg_case 1 "a private name in a message"     "Point at nas.lan" "HIT private-name"
msg_case 1 "a personal path in a message"    "Built in ${sl}home${sl}alice${sl}src" "HIT personal-path"
msg_case 0 "a clean message"                 "Fix the parser for long lines"
reset_to_base
commit_all "First, thanks @someone"
commit_all "Second, clean"
expect 1 "a hit in an earlier commit of the pull request" "message line 1"
msg_case 1 "a secret shape in a message"       "Use key AKIA""IOSFODNN7EXAMPLE now" "HIT secret-aws-key commit" "AKIAIOSF"
msg_case 1 "an invisible character in a message" "Fix the ${RLO}parser" "HIT invisible-char commit" "$RLO"
msg_case 0 "near miss: npm @scope/name forms" "Move @noble/hashes and @noble/ciphers to 2.4.0 (@types/node too)"
msg_case 0 "near miss: the add-on id, exactly" "The add-on id is andvari${at}andvaripass.com"
msg_case 1 "another address at the add-on's domain" "Write to help${at}andvaripass.com" "HIT email"

echo "--- trailers: an address passes only as that commit's own author or committer"
# commit_as <author-email> <committer-email> <message>
commit_as() {
  reset_to_base
  GIT_AUTHOR_EMAIL="$1" GIT_COMMITTER_EMAIL="$2" git -C "$R" commit -q --allow-empty -m "$3"
  HEAD_SHA=$(git -C "$R" rev-parse HEAD)
}
DEV="dev${at}mail-provider.test" OTHER="other${at}mail-provider.test" COMMITTER="ci${at}mail-provider.test"
commit_as "$DEV" "$COMMITTER" "Fix the parser

Signed-off-by: Dev <$DEV>"
expect 0 "Signed-off-by: the commit's own author address passes"
commit_as "$DEV" "$COMMITTER" "Fix the parser

Co-authored-by: Bot <$COMMITTER>"
expect 0 "Co-authored-by: the commit's own committer address passes"
commit_as "$DEV" "$COMMITTER" "Fix the parser

Signed-off-by: Dev <$DEV>
Co-authored-by: Other <$OTHER>"
expect 1 "Co-authored-by: any other address fails" "HIT email commit" "$OTHER"
commit_as "$DEV" "$COMMITTER" "Fix the parser, says $DEV"
expect 1 "the author's address outside a trailer still fails" "HIT email commit"

echo "--- the pull request's title and body (message rules, from files)"
reset_to_base
commit_all "Fix the parser"
printf '%s' "Fix the parser for @octocat" > "$T/title.txt"
printf '%s' $'Clean body\r\nwith nothing private' > "$T/body.txt"
PR_ARGS=(--title-file "$T/title.txt" --body-file "$T/body.txt")
expect 1 "a bare @login in the title" "HIT at-mention pull request title line 1" "@octocat"
printf '%s' "Fix the parser" > "$T/title.txt"
expect 0 "a clean title and body"
printf '%s' $'Details\r\nreach it at '"$(ip4 192 168 1 20)"$'\r\nand key ghp_'"$(rep a 36)" > "$T/body.txt"
expect 1 "the body: a private address and a secret shape" "HIT private-ip pull request body line 2" "ghp_aaaa"
expect 1 "the body: the secret is reported too" "HIT secret-github-token pull request body line 3"
printf 'body with %s an override\n' "$RLO" > "$T/body.txt"
expect 1 "the body: an invisible character" "HIT invisible-char pull request body line 1 U+202E"
PR_ARGS=(--title-file "$T/no-such-file")
expect 2 "a missing title file refuses"
PR_ARGS=()

echo "--- scope: added lines only, read whole and without trusting the head"
reset_to_base
printf 'one\nlegacy %s here\nthree changed\n' "$(ip4 10 1 2 3)" > "$R/docs/legacy.md"
commit_all
expect 0 "a hit already on the base is not the pull request's"
reset_to_base
printf 'one\nthree\n' > "$R/docs/legacy.md"
commit_all
expect 0 "a deleted line is not scanned"
reset_to_base
printf 'line one\nline two\nnas.lan on line three\n' > "$R/docs/lines.md"
commit_all
expect 1 "the hit is reported at its line number" "HIT private-name docs/lines.md:3"
reset_to_base
git -C "$R" mv notes.txt notes.md
commit_all
expect 1 "a file renamed into the doc scope is read whole" "HIT private-ip notes.md:1"
reset_to_base
write_file .gitattributes "*.kt -diff"
write_file src/Hidden.kt "val x = 1 // ${RLO}"
commit_all
expect 1 "a .gitattributes in the head cannot mark a file binary" "HIT invisible-char src/Hidden.kt:1"
reset_to_base
printf 'bad byte \377 then %s\n' "$RLO" > "$R/src/Latin.kt"
commit_all
expect 1 "a file that is not valid UTF-8 is still read" "U+202E"
file_case 1 "a non-ASCII file name is printed escaped" "docs/na${EACUTE}ve.md" "nas.lan" 'docs/na\xe9ve.md:1' "na${EACUTE}ve"

echo "--- binary files: only known types pass; key stores fail always"
binary_case() {  # binary_case <want-exit> <label> <path> [<must-show>]: a file with a NUL byte (and an override)
  reset_to_base
  mkdir -p "$(dirname "$R/$3")"
  printf 'BIN\000\001 %s\n' "$RLO" > "$R/$3"
  commit_all
  expect "$1" "$2" "${4:-}"
}
binary_case 1 "a binary file of an unknown type fails"    assets.bin "HIT binary-file assets.bin"
binary_case 1 "a NUL byte cannot hide a source file"      src/Hidden2.kt "HIT binary-file src/Hidden2.kt"
binary_case 0 "an allowed binary type passes, named"      assets/icon.png "NOTE binary file of an allowed type, not line-scanned: assets/icon.png"
binary_case 0 "an allowed type, upper case extension"     assets/Font.WOFF2 "NOTE binary file"
binary_case 1 "a binary key store fails"                  app/release.jks "HIT key-store app/release.jks"
binary_case 1 "a binary PKCS#12 fails"                    certs/client.p12 "HIT key-store certs/client.p12"
file_case 1 "a text key file fails too"                   deploy/server.key "not a real key" "HIT key-store deploy/server.key"
file_case 1 "a text keystore file fails too"              app/debug.keystore "text" "HIT key-store app/debug.keystore"

echo "--- SECURITY.md: an address the head adds passes only inside SECURITY.md"
reset_to_base
NEWSEC="security${at}vendor-new.test"
printf 'Report a problem: <%s> or <%s>.\n' "$SEC_ADDR" "$NEWSEC" > "$R/SECURITY.md"
commit_all
expect 0 "SECURITY.md may add an address to itself"
reset_to_base
printf 'Report a problem: <%s> or <%s>.\n' "$SEC_ADDR" "$NEWSEC" > "$R/SECURITY.md"
write_file docs/contact.md "Write to $NEWSEC"
commit_all
expect 1 "the head's new SECURITY.md address fails anywhere else" "HIT email docs/contact.md:1" "HIT email SECURITY.md"
file_case 0 "the base's SECURITY.md address passes anywhere" docs/contact.md "Write to $SEC_ADDR"
miss "near miss: the add-on id in a doc, exactly"   docs/guide.md "\`andvari${at}andvaripass.com\`"
hit  "another address at the add-on's domain"       docs/guide.md "help${at}andvaripass.com" email

echo "--- bad input refuses (exit 2)"
reset_to_base
HEAD_SHA=HEAD
expect 2 "a head that is not a full commit id"
HEAD_SHA=$(rep 0 40)
expect 2 "a head commit that does not exist"

echo "--- the base branch's copy judges a pull request that edits the scanner"
O="$T/origin" W="$T/base-checkout"
git init -q -b main "$O"
mkdir -p "$O/scripts/ci"
cp "$SCAN" "$O/scripts/ci/public-gate.py"
printf 'Report a problem: <%s>.\n' "$SEC_ADDR" > "$O/SECURITY.md"
git -C "$O" add -A
git -C "$O" commit -q -m "Base with the scanner"
OB=$(git -C "$O" rev-parse HEAD)
git -C "$O" checkout -q -b pr
printf 'import sys\nsys.exit(0)\n' > "$O/scripts/ci/public-gate.py"
printf 'key = "%s"\n' "AKIA""IOSFODNN7EXAMPLE" > "$O/settings.py"
git -C "$O" add -A
git -C "$O" commit -q -m "Make the scanner pass everything, and add a key"
OH=$(git -C "$O" rev-parse HEAD)
# The head lives only under a pull-request ref, as on GitHub, so a plain clone of the base does not have it.
git -C "$O" update-ref refs/pull/1/head "$OH"
git -C "$O" checkout -q main
git -C "$O" branch -q -D pr
git -C "$O" config uploadpack.allowAnySHA1InWant true
git clone -q --no-local "file://$O" "$W"
git -C "$W" checkout -q --detach "$OB"
ran=$((ran + 1))
if git -C "$W" cat-file -e "$OH^{commit}" 2>/dev/null; then
  echo "  FAIL the base checkout already holds the head; the test would prove nothing" >&2; fails=$((fails + 1))
else
  echo "  ok   the base checkout does not hold the head before the scan"
fi
out=$(python3 -I "$W/scripts/ci/public-gate.py" --fetch origin "$W" "$OB" "$OH" 2>&1); rc=$?
ran=$((ran + 1))
if [ "$rc" = 1 ] && grep -qF "HIT secret-aws-key settings.py:1 AKIA***" <<<"$out"; then
  echo "  ok   the base copy, run as the workflow runs it, fails the pull request (exit $rc)"
else
  echo "  FAIL the base copy did not fail the pull request (exit $rc)" >&2
  printf '%s\n' "$out" | sed 's/^/       /' >&2; fails=$((fails + 1))
fi
git -C "$W" show "$OH:scripts/ci/public-gate.py" > "$T/head-copy.py"
python3 -I "$T/head-copy.py" --fetch origin "$W" "$OB" "$OH" >/dev/null 2>&1; rc=$?
ran=$((ran + 1))
if [ "$rc" = 0 ]; then
  echo "  ok   the pull request's own copy would have passed it (exit 0), so the base copy is what held"
else
  echo "  FAIL the tampered copy did not pass (exit $rc); the test is not testing what it says" >&2; fails=$((fails + 1))
fi
ran=$((ran + 1))
if [ -z "$(git -C "$W" status --porcelain)" ] && [ "$(git -C "$W" rev-parse HEAD)" = "$OB" ]; then
  echo "  ok   the scan left the base checkout as it was (nothing of the head checked out)"
else
  echo "  FAIL the base checkout changed during the scan" >&2; fails=$((fails + 1))
fi

# A floor, so a deleted case cannot silently shrink what this test claims.
if [ "$ran" -lt 85 ]; then
  echo "  FAIL case floor: $ran checks ran, expected at least 85 - did a case get deleted?" >&2
  fails=$((fails + 1))
fi

if [ "$fails" -ne 0 ]; then
  echo "==> public gate scanner self-test: $fails of $ran checks FAILED" >&2
  exit 1
fi
echo "==> public gate scanner self-test: $ran checks pass"
