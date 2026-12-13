# The ML-KEM-768 calls of the device-link vectors, answered by the pure-Python FIPS 203 of
# tools/hybrid-vectors/python (no package, no andvari engine). The oracle runs this file by its path,
# once per question, with that folder as its only argument and one JSON question on standard input:
#
#   {"op": "keygen", "seed": hex}        -> {"ek": hex, "dk": hex}      (seed is d || z, 64 bytes)
#   {"op": "encaps", "ek": hex, "m": hex} -> {"ss": hex, "ct": hex}     (Encaps_internal, m fixed)
#   {"op": "decaps", "dk": hex, "ct": hex} -> {"ss": hex}               (implicit rejection included)
#   {"op": "ekcheck", "ek": hex}          -> {"ok": true or false}     (FIPS 203 section 7.2)
#
# It writes one JSON line and nothing else; any other question ends it with a non-zero status.

import json
import sys


def main():
    if len(sys.argv) != 2:
        raise SystemExit("usage: mlkem_bridge.py <folder of mlkem768.py>")
    sys.path.insert(0, sys.argv[1])
    import mlkem768

    q = json.loads(sys.stdin.read())
    op = q.get("op")
    if op == "keygen":
        ek, dk = mlkem768.keygen_from_seed(bytes.fromhex(q["seed"]))
        out = {"ek": ek.hex(), "dk": dk.hex()}
    elif op == "encaps":
        k, c = mlkem768.encaps_internal(bytes.fromhex(q["ek"]), bytes.fromhex(q["m"]))
        out = {"ss": k.hex(), "ct": c.hex()}
    elif op == "decaps":
        k = mlkem768.decaps_internal(bytes.fromhex(q["dk"]), bytes.fromhex(q["ct"]))
        out = {"ss": k.hex()}
    elif op == "ekcheck":
        out = {"ok": bool(mlkem768.ek_passes_checks(bytes.fromhex(q["ek"])))}
    else:
        raise SystemExit("unknown op")
    sys.stdout.write(json.dumps(out) + "\n")


if __name__ == "__main__":
    main()
