"""The oracle's bridge to the pure-Python FIPS 203 ML-KEM-768 and the hybrid seal in
tools/hybrid-vectors/python (no package, no andvari code), for the recovery copies' vectors.

Run by path, never inline:  python3 -I recoveryhybrid_kem.py <python dir> <command> <hex args...>

  keygen <kemSeed64>                                    -> "<ek hex> <dk hex>"
  seal <purpose> <pkX> <ek> <plaintext> <ephPriv> <m>   -> "<blob hex>"   (the anchor is SHA-256(ek))
  open <purpose> <skX> <pkX> <dk> <ek> <blob>           -> "opens <plaintext hex>" or "<verdict> -"
  ekok <ek>                                             -> "yes" or "no"  (FIPS 203 section 7.2)

Every argument after the command is lowercase hex; an empty blob is the single argument "-".
"""
import hashlib
import sys


def unhex(s):
    return b"" if s == "-" else bytes.fromhex(s)


def main(argv):
    sys.path.insert(0, argv[1])
    import hybridseal
    import mlkem768

    cmd, args = argv[2], argv[3:]
    if cmd == "keygen":
        ek, dk = mlkem768.keygen_from_seed(unhex(args[0]))
        print(ek.hex() + " " + dk.hex())
    elif cmd == "seal":
        purpose = args[0]
        pk_x, ek, plaintext, eph, m = (unhex(a) for a in args[1:6])
        d = hybridseal.seal_detail(purpose, pk_x, ek, hashlib.sha256(ek).digest(), plaintext, eph, m)
        print(d["blob"].hex())
    elif cmd == "open":
        purpose = args[0]
        sk_x, pk_x, dk, ek, blob = (unhex(a) for a in args[1:6])
        verdict, plaintext = hybridseal.open_blob(purpose, sk_x, pk_x, dk, ek, blob)
        print(verdict + " " + (plaintext.hex() if plaintext is not None else "-"))
    elif cmd == "ekok":
        print("yes" if mlkem768.ek_passes_checks(unhex(args[0])) else "no")
    else:
        raise SystemExit("unknown command")


if __name__ == "__main__":
    main(sys.argv)
