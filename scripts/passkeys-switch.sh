#!/bin/sh
# Reads the passkey provider's switch out of a built Android APK or app bundle (AAB) with the Android SDK's own aapt2,
# and answers yes only when the provider is on. Every build has it on (app-android/build.gradle.kts); an APK or bundle
# people install must have it on, with the provider following it, and carry no closed-test mark.
#
#   sh scripts/passkeys-switch.sh <file.apk|file.aab>      (or bash; under any name, as a copy or a link too)
#   PASSKEYS_SWITCH_LIB_ONLY=1
#   . scripts/passkeys-switch.sh; passkeys_switch_on <file.apk|file.aab> || <refuse>
#
# The file checks its arguments, run or sourced and whatever its name, unless the caller set the shell variable
# PASSKEYS_SWITCH_LIB_ONLY=1 before sourcing it, which only defines the functions. Set it on a line of its own and
# do not export it: a variable in the environment would reach a command run of this file as well, so it is not
# honoured. Checking, the file needs exactly one file argument; anything else, or a file not proved on, is a
# refusal that exits non-zero, and when sourced that ends the caller too.
#
# The closed-test form answers the other way, for the release app bundle made for Google Play's closed test with
# -Pandvari.closedTestPasskeys=true (app-android/build.gradle.kts), which has the provider on and carries the mark
# bool/closed_test_build = true beside the switch:
#
#   sh scripts/passkeys-switch.sh --expect-closed-test <file.aab>
#   PASSKEYS_SWITCH_LIB_ONLY=1
#   . scripts/passkeys-switch.sh; passkeys_switch_closed_test <file.aab> || <refuse>
#
# It exits (or returns) 0 only for a bundle (never an APK) in which, in every configuration of every module, bool/
# passkeys_switch is true, bool/closed_test_build is true and no other type carries that name, bool/passkeys_enabled is
# as the check below requires (off below Android 14, the switch from 14 on), and each passkey provider service has one
# android:enabled, which names bool/passkeys_enabled; with the same plain-zip, name, tool, conversion and manifest
# rules as the check below. Its command line is exactly the flag, then one file.
#
# The plain check (and passkeys_switch_on) exits (or returns) 0 only when all of these hold, in every configuration of
# every module:
#   - no resource of any type is named closed_test_build, with any value: that mark is the closed-test bundle's alone,
#     and a file that carries it never goes out as a release or to production;
#   - resource bool/passkeys_switch is true;
#   - resource bool/passkeys_enabled, which the manifest reads, has a value in the default configuration, and each of
#     its values, read with its own configuration, is false, or @bool/passkeys_switch where that configuration is for
#     Android 14 or later (its last qualifier is vNN with NN 34 or more: v34, night-v34, ...); and it is
#     @bool/passkeys_switch in at least one configuration. So the provider follows the switch from Android 14 on and
#     stays off below it;
#   - the manifest holds a passkey provider service (the credential provider permission or intent action), and each one
#     has one android:enabled, which names bool/passkeys_enabled;
#   - no value in the manifest spans lines. aapt2 prints a value's newline as it is, and offers no form of the
#     manifest's tree in which it cannot, so a crafted value could print lines that look like attributes or elements.
#     The manifest's string pool (aapt2 dump xmlstrings) must therefore print exactly one line per string it counts,
#     every quoted attribute value must close on its own line, and no service may show android:enabled twice.
# A bundle's manifest keeps each reference's name beside its id, and aapt2 prints that stored name, which is not in the
# string pool, so a rewritten name could print such lines too. A bundle is therefore never judged in its own form: each
# module (each top folder with a resources.pb or a manifest/AndroidManifest.xml) is converted, with its manifest, its
# resource table and its res/ files, to a binary APK by aapt2 convert, which keeps only the ids, and every module must
# pass the APK's checks on its own. A module that does not convert (a file its table names is missing, say) is refused.
# What it guards against: an APK or bundle staged by mistake that is not as this app's build now makes it, such as an
# older build with the switch off, or the closed-test bundle. It is no defence against a file crafted to fool zip
# readers. A plain Gradle-made APK or bundle has
# none of the tricks that make two zip readers see different files, so anything that is not such a plain zip is refused
# before it is read: unzip must list it (unzip -Zv) with exit status 0, and no entry may have a Unicode Path (0x7075) or
# Unicode Comment (0x6375) extra field, which unzip reads in place of the header's name where aapt2, bundletool and Play
# take the header's; no name may be listed twice, hold a byte outside printable ASCII (a NUL or control byte among
# them), differ in length from what its header says, hold a backslash or a `..` segment, or start with `/`; and the
# file and its entries carry no comment. Every unzip that unpacks a part of a bundle must exit 0 as well. A signed APK
# is such a plain zip: unzip lists its entries and says nothing of the signing block before the central directory, and
# a v1 signature's entries written with a data descriptor show as "There are an extra <n> bytes preceding this file."
# The file's own name must not start with - or hold [ ] * ? or a backslash, which unzip reads as a pattern (a file
# named b[1].aab beside b1.aab would be read as b1.aab), and the tools get it as a path that starts with / or ./.
# Anything it cannot prove on is refused with one line on stderr that says why: a value off anywhere, a resource or the
# service missing, a reference it cannot follow, a file aapt2 cannot read or convert, a file that is not a plain zip, a
# bundle module named outside [A-Za-z0-9_], no aapt2, a tool that fails. The comparison is made in awk, whose verdict
# must be exactly "on"; a missing or failing awk, unzip or aapt2 is a refusal, and so is zip for a bundle. The function never ends the script
# that sourced it, under sh or bash, with or without errexit; it answers by its return code. It reads the file and
# changes nothing; it writes aapt2's dumps and the converted modules into a temporary folder of its own, in a subshell
# whose trap removes that folder when it ends, on an interrupt or a TERM signal too, and never touches the caller's traps.
# aapt2: the newest build-tools/*/aapt2 of $ANDROID_HOME, $ANDROID_SDK_ROOT, /opt/android-sdk or ~/Android/Sdk.

passkeys_switch_refuse() {
  printf '%s\n' "[passkeys_switch] refusing: $*" >&2
  return 1
}

passkeys_switch_aapt2() {
  for passkeys_switch_d in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" /opt/android-sdk "${HOME:-}/Android/Sdk"; do
    [ -n "$passkeys_switch_d" ] || continue
    passkeys_switch_found="$(ls -1d "$passkeys_switch_d"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1)" || continue
    if [ -n "$passkeys_switch_found" ] && [ -x "$passkeys_switch_found" ]; then
      printf '%s\n' "$passkeys_switch_found"
      return 0
    fi
  done
  return 1
}

# The verdict, from aapt2's resource dump ($1), manifest dump ($2) and manifest string pool dump ($3), for the check
# $4 (closed: the closed-test form; anything else: the plain check): prints exactly "on" (the plain check) or "closed"
# (the closed-test form), or why not, one line each.
passkeys_switch_verdict() {
  awk -v resfile="$1" -v strfile="$3" -v mode="$4" '
    function value(line,   v) { v = line; sub(/^ *\([^)]*\) */, "", v); sub(/ .*/, "", v); return v }
    # The configuration of a value line, as aapt2 prints it in parentheses (empty for the default configuration), and
    # the Android API level a configuration carries: its last qualifier when that is vNN, else 0.
    function conf(line,   c) { c = line; sub(/^ *\(/, "", c); sub(/\).*/, "", c); return c }
    function api(c,   n, q) { n = split(c, q, "-"); return (n > 0 && q[n] ~ /^v[0-9]+$/) ? substr(q[n], 2) + 0 : 0 }
    # The type/name a reference v names, by id or by type/name; empty when v is no reference this file resolves.
    function refname(v,   n) {
      if (v ~ /^@0x[0-9a-fA-F]+$/) { n = tolower(substr(v, 2)); return (n in idname) ? idname[n] : "" }
      if (v ~ /^@[A-Za-z0-9_.]+\/[A-Za-z0-9_.]+$/) return substr(v, 2)
      return ""
    }
    function attr(line,   v) { v = line; sub(/^[^)]*\)=/, "", v); sub(/ .*/, "", v); return v }
    function endservice() {
      if (insvc && provider) {
        providers++
        if (nenabled > 1) why[++nwhy] = "passkey provider service " svcname " shows android:enabled " nenabled " times"
        else if (!hasenabled) why[++nwhy] = "passkey provider service " svcname " has no android:enabled, so it is on"
        else if (refname(enabled) != "bool/passkeys_enabled") why[++nwhy] = "passkey provider service " svcname " android:enabled is " enabled ", not @bool/passkeys_enabled, so it does not follow the switch"
      }
      insvc = 0
    }
    FILENAME == resfile {
      if ($1 == "resource") {
        cur = $3; id = tolower($2)
        if ((id in idname) && idname[id] != $3) idname[id] = ""; else idname[id] = $3
        # The closed-test mark, under any type.
        n = $3; sub(/^.*\//, "", n)
        if (n == "closed_test_build") marks[$3] = 1
        next
      }
      if ($1 == "type" || $1 == "Package") { cur = ""; next }
      if (cur != "" && $0 ~ /^ *\(/) { count[cur]++; vals[cur, count[cur]] = value($0); confs[cur, count[cur]] = conf($0) }
      next
    }
    # The string pool: a header that counts its strings, then "String #<i> : " for each i in turn and nothing else.
    # A string with a newline in it prints a line more than the header counts.
    FILENAME == strfile {
      if ($1 == "String" && $2 == "pool" && $3 == "of") {
        if (pools > 0 && got != want) spans = 1
        pools++; got = 0; want = -1
        for (i = 4; i <= NF; i++) if ($i == "entries" && $(i - 1) ~ /^[0-9]+$/) want = $(i - 1) + 0
        if (want < 0) spans = 1
      } else if (pools > 0 && got < want && index($0, "String #" got " : ") == 1) got++
      else spans = 1
      next
    }
    /^ *A: / {
      # A quoted value must close on its own line: "v", or "v" (Raw: "v").
      v = substr($0, index($0, "=") + 1)
      if (v ~ /^"/ && v !~ /^".*"$/ && v !~ /^".*" \(Raw: ".*"\)$/) unclosed = 1
    }
    /^ *E: / {
      ind = index($0, "E:")
      if (insvc && ind <= svcind) endservice()
      el = $2
      if (el == "service" && !insvc) { insvc = 1; svcind = ind; provider = 0; hasenabled = 0; nenabled = 0; enabled = ""; svcname = "(no name)" }
      next
    }
    /^ *A: / && insvc {
      if (el == "service" && index($0, ":permission(0x01010006)=\"android.permission.BIND_CREDENTIAL_PROVIDER_SERVICE\"")) provider = 1
      if (el == "service" && index($0, ":enabled(0x0101000e)=")) { hasenabled = 1; nenabled++; enabled = attr($0) }
      if (el == "service" && index($0, ":name(0x01010003)=")) svcname = attr($0)
      if (el == "action" && index($0, ":name(0x01010003)=\"android.service.credentials.CredentialProviderService\"")) provider = 1
    }
    END {
      endservice()
      s = "bool/passkeys_switch"; e = "bool/passkeys_enabled"; m = "bool/closed_test_build"
      if (mode == "closed") {
        for (k in marks) if (k != m) why[++nwhy] = k " is the closed-test mark under a type other than bool"
        if (count[m] < 1) why[++nwhy] = m " is not in the file"
        for (i = 1; i <= count[m]; i++) if (vals[m, i] != "true") why[++nwhy] = m " is " vals[m, i] ", not true"
        if (count[s] < 1) why[++nwhy] = s " is not in the file"
        for (i = 1; i <= count[s]; i++) if (vals[s, i] != "true") why[++nwhy] = s " is " vals[s, i] ", not true"
        if (count[e] < 1) why[++nwhy] = e " is not in the file"
        follows = 0; deflt = 0
        for (i = 1; i <= count[e]; i++) {
          if (confs[e, i] == "") deflt = 1
          if (vals[e, i] != "false" && api(confs[e, i]) < 34) why[++nwhy] = e " is " vals[e, i] " in configuration (" confs[e, i] "), which is not v34 or later, so the provider may be on below Android 14"
          if (vals[e, i] == "@bool/passkeys_switch") follows = 1
          else if (vals[e, i] != "false") why[++nwhy] = e " is " vals[e, i] ", neither false nor @bool/passkeys_switch"
        }
        if (count[e] >= 1 && !deflt) why[++nwhy] = e " has no value in the default configuration, so nothing keeps the provider off below Android 14"
        if (count[e] >= 1 && !follows) why[++nwhy] = e " is never @bool/passkeys_switch, so the provider never follows the switch"
        if (providers < 1) why[++nwhy] = "no passkey provider service in the manifest"
        if (pools < 1 || got != want) spans = 1
        if (spans) why[++nwhy] = "a string of the manifest spans lines, or its string pool is not as counted"
        if (unclosed) why[++nwhy] = "a quoted value of the manifest does not close on its own line"
        if (nwhy == 0) { print "closed"; exit 0 }
        for (i = 1; i <= nwhy; i++) print why[i]
        exit 1
      }
      for (k in marks) why[++nwhy] = k " is in the file: the closed-test mark, which only the closed-test bundle carries, never a release"
      if (count[s] < 1) why[++nwhy] = s " is not in the file"
      for (i = 1; i <= count[s]; i++) if (vals[s, i] != "true") why[++nwhy] = s " is " vals[s, i] ", not true"
      if (count[e] < 1) why[++nwhy] = e " is not in the file"
      follows = 0; deflt = 0
      for (i = 1; i <= count[e]; i++) {
        if (confs[e, i] == "") deflt = 1
        if (vals[e, i] != "false" && api(confs[e, i]) < 34) why[++nwhy] = e " is " vals[e, i] " in configuration (" confs[e, i] "), which is not v34 or later, so the provider may be on below Android 14"
        if (vals[e, i] == "@bool/passkeys_switch") follows = 1
        else if (vals[e, i] != "false") why[++nwhy] = e " is " vals[e, i] ", neither false nor @bool/passkeys_switch"
      }
      if (count[e] >= 1 && !deflt) why[++nwhy] = e " has no value in the default configuration, so nothing keeps the provider off below Android 14"
      if (count[e] >= 1 && !follows) why[++nwhy] = e " is never @bool/passkeys_switch, so the provider never follows the switch"
      if (providers < 1) why[++nwhy] = "no passkey provider service in the manifest"
      if (pools < 1 || got != want) spans = 1
      if (spans) why[++nwhy] = "a string of the manifest spans lines, or its string pool is not as counted"
      if (unclosed) why[++nwhy] = "a quoted value of the manifest does not close on its own line"
      if (nwhy == 0) { print "on"; exit 0 }
      for (i = 1; i <= nwhy; i++) print why[i]
      exit 1
    }' "$1" "$2" "$3"
}

# Dumps the binary APK $1 with aapt2 at $2 into the folder $3 and prints the verdict of the check $4 (see
# passkeys_switch_verdict): "on" or "closed", or why not, one line each.
passkeys_switch_judge() {
  "$2" dump resources "$1" >"$3/resources.txt" 2>/dev/null || { echo "aapt2 cannot read its resources"; return 1; }
  "$2" dump xmltree --file AndroidManifest.xml "$1" >"$3/manifest.txt" 2>/dev/null || { echo "aapt2 cannot read its manifest"; return 1; }
  "$2" dump xmlstrings --file AndroidManifest.xml "$1" >"$3/strings.txt" 2>/dev/null || { echo "aapt2 cannot read its manifest's strings"; return 1; }
  passkeys_switch_verdict "$3/resources.txt" "$3/manifest.txt" "$3/strings.txt" "$4"
}

# Judges the binary APK $1 with aapt2 at $2 in the folder $3, by the check passkeys_switch_mode names (closed: the
# closed-test form; anything else: the plain check); a refusal names it as $4.
passkeys_switch_check_apk() {
  case "${passkeys_switch_mode:-}" in
    closed) passkeys_switch_want=closed ;;
    *) passkeys_switch_want=on ;;
  esac
  passkeys_switch_said="$(passkeys_switch_judge "$1" "$2" "$3" "$passkeys_switch_want")"
  passkeys_switch_rc=$?
  if [ "$passkeys_switch_rc" -ne 0 ] || [ "$passkeys_switch_said" != "$passkeys_switch_want" ]; then
    if [ "$passkeys_switch_want" = closed ]; then
      passkeys_switch_refuse "$4 is not proved a closed-test bundle (switch on and closed_test_build true everywhere, the provider following the switch):" \
        "$(printf '%s\n' "${passkeys_switch_said:-awk gave no verdict (exit $passkeys_switch_rc)}" | tr '\n' ';')"
    else
      passkeys_switch_refuse "the passkey provider is not proved on in $4 (an older build or the closed-test bundle, never for people to install):" \
        "$(printf '%s\n' "${passkeys_switch_said:-awk gave no verdict (exit $passkeys_switch_rc)}" | tr '\n' ';')"
    fi
    return 1
  fi
}

# Converts the module $4 of the bundle $1 (its manifest, resources.pb and res/ files; $5 is the bundle's file list) to
# a binary APK with aapt2 at $2, in the temporary folder $3, and judges that APK.
passkeys_switch_module() {
  passkeys_switch_has="$(printf '%s\n' "$5" | awk -v m="$4" '
    $0 == m "/resources.pb" { pb = 1 }
    index($0, m "/res/") == 1 && length($0) > length(m "/res/") { res = 1 }
    END { print (pb ? "pb" : "-") " " (res ? "res" : "-") }')" || { passkeys_switch_refuse "awk failed on the file list of $1"; return 1; }
  passkeys_switch_into="$3/modules"
  # No -q: it can turn a warning's non-zero exit status into 0. Any status but 0 is a refusal.
  if ! unzip -o -d "$passkeys_switch_into" -- "$1" "$4/manifest/AndroidManifest.xml" >/dev/null 2>&1; then
    passkeys_switch_refuse "module '$4' of $1 has no manifest that unzip can read"
    return 1
  fi
  case "$passkeys_switch_has" in
    pb*) unzip -o -d "$passkeys_switch_into" -- "$1" "$4/resources.pb" >/dev/null 2>&1 \
      || { passkeys_switch_refuse "unzip cannot read the resource table of module '$4' of $1"; return 1; } ;;
  esac
  case "$passkeys_switch_has" in
    *res) unzip -o -d "$passkeys_switch_into" -- "$1" "$4/res/*" >/dev/null 2>&1 \
      || { passkeys_switch_refuse "unzip cannot read the res/ files of module '$4' of $1"; return 1; } ;;
  esac
  # The module's own layout, as aapt2 convert reads it: AndroidManifest.xml, resources.pb and res/ at the top. Links
  # are kept as links (-y), so a file is never read from outside the bundle.
  if ! (
    cd "$passkeys_switch_into/$4" || exit 1
    zip -q -j -y "../../$4.zip" -- manifest/AndroidManifest.xml || exit 1
    if [ -e resources.pb ]; then zip -q -y "../../$4.zip" -- resources.pb || exit 1; fi
    if [ -e res ]; then zip -q -r -y "../../$4.zip" -- res || exit 1; fi
  ) >/dev/null 2>&1; then
    passkeys_switch_refuse "zip cannot gather module '$4' of $1"
    return 1
  fi
  if ! "$2" convert --output-format binary -o "$3/$4.apk" "$3/$4.zip" >/dev/null 2>&1; then
    passkeys_switch_refuse "module '$4' of $1 does not convert to a binary APK with aapt2 (its resource table, or a file" \
      "under res/ that the table names, is missing or unreadable), so it cannot be proved on"
    return 1
  fi
  mkdir "$3/$4.dump" || { passkeys_switch_refuse "cannot write in $3"; return 1; }
  passkeys_switch_check_apk "$3/$4.apk" "$2" "$3/$4.dump" "module '$4' of $1"
}

# Checks every module of the bundle $1 with aapt2 at $2 in the temporary folder $3; each must convert and pass the check.
passkeys_switch_bundle() {
  command -v zip >/dev/null 2>&1 || { passkeys_switch_refuse "zip is needed to read the modules of $1"; return 1; }
  passkeys_switch_list="$(unzip -Z1 -- "$1" 2>/dev/null)" || { passkeys_switch_refuse "unzip cannot list $1"; return 1; }
  # unzip makes a stored link a real link, and a later entry under it could be written outside the temporary folder;
  # a bundle holds no links, so one that does is refused before anything is unpacked.
  passkeys_switch_long="$(unzip -Z -- "$1" 2>/dev/null)" || { passkeys_switch_refuse "unzip cannot list $1"; return 1; }
  printf '%s\n' "$passkeys_switch_long" | awk '/^l/ { link = 1 } END { exit link ? 3 : 0 }' \
    || { passkeys_switch_refuse "$1 holds a link, which no bundle does, or awk failed"; return 1; }
  passkeys_switch_mods="$(printf '%s\n' "$passkeys_switch_list" | awk '
    /^[^\/]+\/(resources\.pb|manifest\/AndroidManifest\.xml)$/ {
      m = $0; sub(/\/.*/, "", m); if (m !~ /^[A-Za-z0-9_]+$/) bad = 1; if (!(m in seen)) { seen[m] = 1; print m }
    }
    END { if (bad) exit 3 }')" || { passkeys_switch_refuse "a module of $1 is named outside [A-Za-z0-9_], or awk failed"; return 1; }
  [ -n "$passkeys_switch_mods" ] || { passkeys_switch_refuse "no module (<module>/resources.pb or <module>/manifest/AndroidManifest.xml) in $1"; return 1; }
  while IFS= read -r passkeys_switch_m; do
    passkeys_switch_module "$1" "$2" "$3" "$passkeys_switch_m" "$passkeys_switch_list" || return 1
  done <<EOF
$passkeys_switch_mods
EOF
}

# Refuses $1 unless it is a plain zip (see the top of this file). For each entry of the central directory, unzip -Zv
# prints a line "Central directory entry #<n>:", a line of dashes, an empty line, the name after two spaces, and later
# the length of the name as the header gives it and a line for each extra field, with its id.
passkeys_switch_plain() {
  passkeys_switch_zv="$(LC_ALL=C unzip -Zv -- "$1" 2>&1)" \
    || { passkeys_switch_refuse "$1 is not a plain zip: unzip does not list it with exit status 0"; return 1; }
  passkeys_switch_said="$(printf '%s\n' "$passkeys_switch_zv" | LC_ALL=C awk '
    function no(why) { bad = 1; if (!(why in told)) { told[why] = 1; print why } }
    /^  central directory contains [0-9]+ entr/ { listed = $4 + 0 }
    /^Central directory entry #[0-9]+:$/ { entries++; step = 1; next }
    step == 1 { step = 0; if ($0 ~ /^-+$/) step = 2; else no("unzip lists an entry in an unknown form"); next }
    step == 2 { step = 0; if ($0 == "") step = 3; else no("unzip lists an entry in an unknown form"); next }
    # Bytes between entries, such as the data descriptor that a streaming writer puts after an entry, come before the
    # name on a line of their own, then an empty line.
    step == 3 && /^  There are an extra [0-9]+ bytes preceding this file\.$/ { step = 2; next }
    step == 3 {
      step = 0; names++; name = substr($0, 3)
      if (substr($0, 1, 2) != "  ") no("unzip lists an entry in an unknown form")
      if (name in seen) no("a name is listed twice")
      seen[name] = 1
      if (name !~ /^[ -~]+$/) no("a name holds a byte outside printable ASCII")
      if (index(name, "\\")) no("a name holds a backslash")
      if (name ~ /(^|\/)\.\.(\/|$)/) no("a name has a .. segment")
      if (name ~ /^\//) no("a name starts with /")
      next
    }
    /^  length of filename: +[0-9]+ characters$/ {
      lengths++
      if ($4 + 0 != length(name)) no("a name differs in length from its header (a NUL or control byte, or a Unicode name)")
    }
    tolower($0) ~ /subfield with id 0x(7075|6375)[^0-9a-f]/ { no("an entry has a Unicode Path or Unicode Comment extra field") }
    # A comment could print lines that look like entries; a build writes none.
    $0 == "There is no zipfile comment." { nozipcomment++ }
    $0 == "  There is no file comment." { nocomments++ }
    END {
      if (nozipcomment != 1 || nocomments != entries) no("it has a comment")
      if (entries < 1 || listed != entries || names != entries || lengths != entries) no("unzip does not list each entry once")
      if (!bad) print "plain"
    }')"
  [ "$passkeys_switch_said" = plain ] && return 0
  passkeys_switch_refuse "$1 is not a plain zip, as a build writes one:" \
    "$(printf '%s\n' "${passkeys_switch_said:-awk gave no verdict}" | tr '\n' ';')"
  return 1
}

# Reads $1 with aapt2 at $2 in the temporary folder $3 and judges it: an APK as it is, a bundle module by module.
passkeys_switch_read() {
  case "$1" in
    *.apk|*.aab) ;;
    *) passkeys_switch_refuse "not an .apk or .aab: $1"; return 1 ;;
  esac
  if [ "${passkeys_switch_mode:-}" = closed ]; then
    case "$1" in
      *.aab) ;;
      *) passkeys_switch_refuse "the closed-test form takes an app bundle (.aab) only, which is all the closed test takes: $1"; return 1 ;;
    esac
  fi
  command -v unzip >/dev/null 2>&1 || { passkeys_switch_refuse "unzip is needed to read $1"; return 1; }
  passkeys_switch_plain "$1" || return 1
  case "$1" in
    *.apk) passkeys_switch_check_apk "$1" "$2" "$3" "$1" || return 1 ;;
    *) passkeys_switch_bundle "$1" "$2" "$3" || return 1 ;;
  esac
  if [ "${passkeys_switch_mode:-}" = closed ]; then
    echo "[passkeys_switch] the closed-test bundle: switch on and closed_test_build true in every configuration of $1"
  else
    echo "[passkeys_switch] on in every configuration of $1"
  fi
}

# The plain check: 0 only when the file is proved on and carries no closed-test mark (see the top of this file).
passkeys_switch_on() {
  passkeys_switch_mode=on
  passkeys_switch_check_file "$@"
}

# The closed-test form: 0 only for a closed-test bundle (see the top of this file).
passkeys_switch_closed_test() {
  passkeys_switch_mode=closed
  passkeys_switch_check_file "$@"
}

# Checks the one file $1 by the check passkeys_switch_mode names.
passkeys_switch_check_file() {
  # unzip reads the name of the file it is given as a pattern, and reads it as it is only when nothing matches, so a
  # file named b[1].aab beside b1.aab would be read as b1.aab; a name that starts with - is an option to unzip and
  # aapt2. Such a name is refused before any tool sees it.
  case "${1:-}" in
    -* | *[][*?\\]*)
      passkeys_switch_refuse "a file name that starts with - or holds [ ] * ? or a backslash, which unzip or aapt2 would" \
        "read as an option or a pattern: '$1'"
      return 1 ;;
  esac
  [ -n "${1:-}" ] && [ -f "$1" ] || { passkeys_switch_refuse "no such file: '${1:-}'"; return 1; }
  # No tool's -- is relied on: unzip does not take -- as the end of its options (in its -Z mode a name such as -x.apk
  # after it is still read as options), and aapt2 takes no --. What keeps the name from being read as an option is the
  # refusal above of a name that starts with -, and the / or ./ put in front of it here, so every tool is given a name
  # that starts with / or ./.
  case "$1" in
    /*) passkeys_switch_file="$1" ;;
    *) passkeys_switch_file="./$1" ;;
  esac
  passkeys_switch_tool="$(passkeys_switch_aapt2)" || { passkeys_switch_refuse "aapt2 not found in the Android SDK (set ANDROID_HOME): cannot read the switch in $passkeys_switch_file"; return 1; }
  # A subshell of its own, so that its traps never replace the caller's: the temporary folder is removed when it ends,
  # however that is, on an interrupt or a TERM signal too.
  (
    passkeys_switch_tmp=
    trap '[ -z "$passkeys_switch_tmp" ] || rm -rf -- "$passkeys_switch_tmp"' EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM
    passkeys_switch_tmp="$(mktemp -d)" && [ -d "$passkeys_switch_tmp" ] || { passkeys_switch_refuse "no temporary folder to read $passkeys_switch_file in"; exit 1; }
    passkeys_switch_read "$passkeys_switch_file" "$passkeys_switch_tool" "$passkeys_switch_tmp" || exit 1
    exit 0
  )
}

# 0 only when the caller set PASSKEYS_SWITCH_LIB_ONLY=1 as a shell variable that is not in the environment (awk's
# ENVIRON holds only what was exported); a missing or failing awk counts as not set.
passkeys_switch_lib_only() {
  [ "${PASSKEYS_SWITCH_LIB_ONLY:-}" = 1 ] || return 1
  awk 'BEGIN { exit (("PASSKEYS_SWITCH_LIB_ONLY" in ENVIRON) ? 1 : 0) }' </dev/null
}

passkeys_switch_main() {
  if [ $# -eq 2 ] && [ "$1" = "--expect-closed-test" ]; then
    passkeys_switch_closed_test "$2"
    return
  fi
  if [ $# -ne 1 ] || [ "$1" = "--expect-closed-test" ]; then
    echo "usage: passkeys-switch.sh <file.apk|file.aab>, or passkeys-switch.sh --expect-closed-test <file.aab>" >&2
    passkeys_switch_refuse "exactly one file to check is needed, $# given (after --expect-closed-test, exactly one bundle)"
    return 2
  fi
  passkeys_switch_on "$1"
}

# Whatever this file's name and however it is reached, it checks its arguments unless the caller asked only for the
# functions; a refusal exits, which ends a sourcing caller too.
if ! passkeys_switch_lib_only; then
  passkeys_switch_main "$@" || exit "$?"
fi
