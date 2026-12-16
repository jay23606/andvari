#!/usr/bin/env bash
# gen-codeowners.sh - writes .github/CODEOWNERS from the security-path list in docs/REVIEWING.md.
#
# docs/REVIEWING.md is the one source. The list between its two marker lines names the security paths, and
# .github/CODEOWNERS is made from that list, so the two never say different things. scripts/ci/codeowners-match.sh
# runs this into a temporary file and fails when the committed .github/CODEOWNERS differs from it.
#
#   Usage: scripts/ci/gen-codeowners.sh [<out-file>]      (default: .github/CODEOWNERS in this repository)
#   Exit:  0 = written
#          2 = an error: a marker missing or there twice, an empty list, a line that is not a glob, a git failure,
#              or a list entry that leaves a tracked file it matches without a CODEOWNERS line (see CASE below)
#
# Plain bash and git; no other tool.
#
# HOW THE LIST IS READ: the same way as the check that reads it for every pull request. The lines between
#   <!-- andvari-security-paths:begin -->   and   <!-- andvari-security-paths:end -->
# are trimmed. Blank lines, lines starting with # and ``` fence lines are skipped, and a leading "- " and enclosing
# backticks are dropped. Every other line must be one glob from the repository root, made of letters, digits and
# . _ - * ? / only, with no leading or trailing /, no //, and ** only as a whole folder name. ** is any depth; * and
# ? stay inside one folder or file name. Anything else stops this with exit 2.
#
# HOW AN ENTRY BECOMES CODEOWNERS LINES ("<pattern> @silencelen", the one owner):
# - An entry with no / (gradlew, .gitmodules) gets a leading /. In CODEOWNERS a pattern without a slash matches at
#   any depth, while the list means the file at the root. Every other entry is written as it is.
# - CASE. The list is matched ignoring case, while GitHub reads CODEOWNERS case-sensitively. So for each entry,
#   git ls-files with the icase glob finds every tracked file the entry matches in any spelling. For every such
#   file the entry's own spelling misses, the entry's last part (the file-name glob, such as *keystore*) is
#   respelled with the letters that file uses (*KeyStore*), and that spelling gets a line of its own. Each spelling
#   is written once, the entry as written first. Then every file found ignoring case must be matched by one of the
#   entry's lines. If one is not (a folder spelled differently from the list, or a last part that is ** or holds
#   a ?), this stops with exit 2 and names the file, so the list is fixed rather than a file left without an owner.
# - A new file whose name uses a spelling no tracked file used before changes the output, so codeowners-match.sh
#   fails until this script is run again and the new .github/CODEOWNERS is committed with the file.
set -euo pipefail
trap 'echo "gen-codeowners: unexpected failure at line $LINENO" >&2; exit 2' ERR

LIST_FILE="docs/REVIEWING.md"
LIST_BEGIN="<!-- andvari-security-paths:begin -->"
LIST_END="<!-- andvari-security-paths:end -->"
OWNER="@silencelen"
HEADER="# generated from docs/REVIEWING.md by scripts/ci/gen-codeowners.sh; do not edit
# Every path on the security-path list in docs/REVIEWING.md has one owner. The list is matched ignoring case and
# this file is read case-sensitively, so an entry appears once for each spelling a tracked file uses."

die() {
  echo "gen-codeowners: $*" >&2
  exit 2
}

script_dir="."
case "${BASH_SOURCE[0]}" in */*) script_dir="${BASH_SOURCE[0]%/*}" ;; esac
REPO_DIR=$(git -C "$script_dir" rev-parse --show-toplevel) || die "not inside a git work tree"
OUT="${1:-$REPO_DIR/.github/CODEOWNERS}"

[ -f "$REPO_DIR/$LIST_FILE" ] || die "$LIST_FILE is missing"

trim() {
  local s="$1"
  s="${s#"${s%%[![:space:]]*}"}"
  s="${s%"${s##*[![:space:]]}"}"
  printf '%s' "$s"
}

# ---- read the list --------------------------------------------------------------------------------------------
mapfile -t doc_lines < "$REPO_DIR/$LIST_FILE" || die "cannot read $LIST_FILE"
begin=-1 end=-1 nbegin=0 nend=0
for i in "${!doc_lines[@]}"; do
  t=$(trim "${doc_lines[$i]}")
  if [ "$t" = "$LIST_BEGIN" ]; then begin=$i; nbegin=$((nbegin + 1)); fi
  if [ "$t" = "$LIST_END" ]; then end=$i; nend=$((nend + 1)); fi
done
[ "$nbegin" -eq 1 ] || die "$LIST_FILE must hold the line $LIST_BEGIN exactly once (found $nbegin)"
[ "$nend" -eq 1 ] || die "$LIST_FILE must hold the line $LIST_END exactly once (found $nend)"
[ "$end" -gt "$begin" ] || die "the end marker in $LIST_FILE comes before the begin marker"

entries=()
for ((i = begin + 1; i < end; i++)); do
  s=$(trim "${doc_lines[$i]}")
  case "$s" in "" | "#"* | '```'*) continue ;; esac
  case "$s" in "- "*) s=$(trim "${s#- }") ;; esac
  if [ "${#s}" -ge 2 ] && [ "${s:0:1}" = '`' ] && [ "${s: -1}" = '`' ]; then s="${s:1:${#s}-2}"; fi
  [[ "$s" =~ ^[A-Za-z0-9._*?/-]+$ ]] || die "list line $((i + 1)) is not a glob: $s"
  case "$s" in /* | */ | *//*) die "list line $((i + 1)) has a leading, trailing or double /: $s" ;; esac
  IFS=/ read -r -a segs <<< "$s"
  for seg in "${segs[@]}"; do
    if [[ "$seg" == *'**'* && "$seg" != '**' ]] || [ "$seg" = "." ] || [ "$seg" = ".." ]; then
      die "list line $((i + 1)) uses ** inside a name, or . or ..: $s"
    fi
  done
  entries+=("$s")
done
[ "${#entries[@]}" -gt 0 ] || die "the list between the markers in $LIST_FILE is empty"

# ---- matching through git ----------------------------------------------------------------------------------------
# ls_files <magic> <glob>: the tracked paths the glob matches, one per line. core.quotePath=false keeps every name
# as it is except names with control characters, quotes or backslashes, which git quotes: those stop the run.
ls_files() {
  git -c core.quotePath=false -C "$REPO_DIR" ls-files -- ":($1)$2"
}

# respell <glob-part> <file-name>: the glob part with its letters spelled as in the file name. Only * is handled:
# the first piece is the start of the name, the last piece its end, and each piece between is found leftmost.
respell() {
  local seg="$1" name="$2" lname="${2,,}" rest="$1" piece lpiece sub pre out="" pos=0 last_start n k
  local -a pieces=()
  case "$seg" in *'?'* | '**') return 1 ;; esac
  while [[ "$rest" == *'*'* ]]; do
    pieces+=("${rest%%\**}")
    rest="${rest#*\*}"
  done
  pieces+=("$rest")
  n=${#pieces[@]}
  if [ "$n" -eq 1 ]; then
    [ "$lname" = "${seg,,}" ] || return 1
    printf '%s' "$name"
    return 0
  fi
  piece="${pieces[0]}"
  lpiece="${piece,,}"
  [ "${lname:0:${#piece}}" = "$lpiece" ] || return 1
  out="${name:0:${#piece}}"
  pos=${#piece}
  piece="${pieces[n - 1]}"
  lpiece="${piece,,}"
  last_start=$((${#name} - ${#piece}))
  [ "$last_start" -ge "$pos" ] || return 1
  [ "${lname:last_start}" = "$lpiece" ] || return 1
  for ((k = 1; k < n - 1; k++)); do
    piece="${pieces[k]}"
    lpiece="${piece,,}"
    sub="${lname:pos:last_start-pos}"
    [[ "$sub" == *"$lpiece"* ]] || return 1
    pre="${sub%%"$lpiece"*}"
    pos=$((pos + ${#pre}))
    out+="*${name:pos:${#piece}}"
    pos=$((pos + ${#piece}))
  done
  out+="*${name:last_start}"
  printf '%s' "$out"
}

# ---- build the file --------------------------------------------------------------------------------------------
declare -A written=()
body=""
for entry in "${entries[@]}"; do
  found=$(ls_files "glob,icase" "$entry") || die "git ls-files failed for $entry"
  files=()
  if [ -n "$found" ]; then mapfile -t files <<< "$found"; fi
  for f in "${files[@]}"; do
    case "$f" in '"'*) die "a tracked file name git had to quote, matched by $entry: $f" ;; esac
  done

  globs=("$entry")
  exact=$(ls_files "glob" "$entry") || die "git ls-files failed for $entry"
  declare -A owned=()
  if [ -n "$exact" ]; then
    mapfile -t exact_files <<< "$exact"
    for f in "${exact_files[@]}"; do owned["$f"]=1; done
  fi
  head="" last="$entry"
  case "$entry" in */*) head="${entry%/*}/" last="${entry##*/}" ;; esac
  for f in "${files[@]}"; do
    [ -n "${owned[$f]+x}" ] && continue
    spelled=$(respell "$last" "${f##*/}") || die "$f matches $entry ignoring case, but its name cannot be respelled from that entry; spell the entry as the file does"
    g="$head$spelled"
    globs+=("$g")
    more=$(ls_files "glob" "$g") || die "git ls-files failed for $g"
    if [ -n "$more" ]; then
      mapfile -t exact_files <<< "$more"
      for m in "${exact_files[@]}"; do owned["$m"]=1; done
    fi
    [ -n "${owned[$f]+x}" ] || die "$f matches $entry ignoring case, but no spelling of its file name owns it (a folder is spelled differently); spell the entry as the file does"
  done
  unset owned

  for g in "${globs[@]}"; do
    case "$g" in */*) line="$g" ;; *) line="/$g" ;; esac
    [ -n "${written[$line]+x}" ] && continue
    written["$line"]=1
    body+="$line $OWNER"$'\n'
  done
done

printf '%s\n\n%s' "$HEADER" "$body" > "$OUT" || die "cannot write $OUT"
