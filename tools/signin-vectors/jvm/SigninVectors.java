import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.params.HKDFParameters;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;

/**
 * Writes spec/test-vectors/auth-proof.json: the signing sign-in of spec 01 §2, §2.1, §3, §5.1
 * (0x0C) and spec 03 §2.1, §2.2, outside the product build.
 *
 * Compiled with plain javac against the Bouncy Castle provider jar, bcprov-jdk18on 1.87:
 *
 *   javac -cp bcprov.jar -d out tools/signin-vectors/jvm/SigninVectors.java
 *   java -cp out:bcprov.jar SigninVectors emit spec/test-vectors/auth-proof.json
 *
 * Every value is computed here by Bouncy Castle (Argon2id, HKDF-SHA-256, SHA-256, SHA-512,
 * Ed25519, X25519); nothing is typed in except the inputs and the RFC 8032 anchor, which the
 * program checks Bouncy Castle against before it writes anything. The Argon2id row must also give
 * the mk that kdf.json pins for the same inputs. tools/signin-vectors/node/check.mjs then
 * recomputes every key and signature row with libsodium.js and must get the same bytes.
 */
public final class SigninVectors {

    static final String ORIGIN = "https://vault.example.org";
    static final String EMAIL_NORM = "person@example.org";
    static final String USER_ID = "3f1c2b4a-5d6e-4f70-8a91-b2c3d4e5f607";
    static final String DEVICE_ID = "0b9e8d7c-6f5a-4b3c-9d2e-1f0a9b8c7d6e";
    static final long ISSUED_AT = 1765200000000L;

    /** kdf.json, argon2id row 3 (the production parameters): its inputs and its outB64. */
    static final String CHAIN_PW = "production default params";
    static final String CHAIN_SALT = "LDM6QUhPVl1ka3J5gIeOlQ";
    static final int CHAIN_OPS = 3;
    static final int CHAIN_MEM = 67108864;
    static final String KDF_JSON_MK = "w1iuj89NXkicFv8FX5ZC2ifV0UWtqVaVfdoleXJjaos";
    /** kdf.json, the ikm of its hkdf rows. */
    static final String KDF_JSON_IKM = "OUBHTlVcY2pxeH-GjZSboqmwt77FzNPa4ejv9v0ECxI";

    /** RFC 8032 section 7.1, TEST 1. */
    static final String RFC_SEED = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60";
    static final String RFC_PUB = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a";
    static final String RFC_SIG = "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b";

    static final BigInteger L = BigInteger.TWO.pow(252).add(new BigInteger("27742317777372353535851937790883648493"));
    static final byte[] IDENTITY_POINT = identityPoint();

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[0].equals("emit")) {
            System.err.println("usage: SigninVectors emit FILE");
            System.exit(2);
        }
        emit(Path.of(args[1]));
    }

    // ----- primitives (Bouncy Castle) -----

    static byte[] argon2id(byte[] pw, byte[] salt, int ops, int memBytes) {
        Argon2Parameters p = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(ops).withMemoryAsKB(memBytes / 1024).withParallelism(1).withSalt(salt).build();
        Argon2BytesGenerator g = new Argon2BytesGenerator();
        g.init(p);
        byte[] out = new byte[32];
        g.generateBytes(pw, out);
        return out;
    }

    /** HKDF-SHA-256, RFC 5869, empty salt (HashLen zero bytes). */
    static byte[] hkdf(byte[] ikm, String info, int len) {
        HKDFBytesGenerator g = new HKDFBytesGenerator(new SHA256Digest());
        g.init(new HKDFParameters(ikm, null, info.getBytes(StandardCharsets.US_ASCII)));
        byte[] out = new byte[len];
        g.generateBytes(out, 0, len);
        return out;
    }

    static byte[] sha256(byte[]... parts) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        for (byte[] p : parts) d.update(p);
        return d.digest();
    }

    static byte[] sha512(byte[]... parts) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-512");
        for (byte[] p : parts) d.update(p);
        return d.digest();
    }

    static byte[] edPub(byte[] seed) {
        return new Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().getEncoded();
    }

    static byte[] edSign(byte[] seed, byte[] msg) {
        Ed25519Signer s = new Ed25519Signer();
        s.init(true, new Ed25519PrivateKeyParameters(seed, 0));
        s.update(msg, 0, msg.length);
        return s.generateSignature();
    }

    /** Bouncy Castle's own verify; reported, never written into the file. */
    static boolean bcVerify(byte[] pub, byte[] msg, byte[] sig) {
        try {
            if (pub.length != 32 || sig.length != 64) return false;
            Ed25519Signer s = new Ed25519Signer();
            s.init(false, new Ed25519PublicKeyParameters(pub, 0));
            s.update(msg, 0, msg.length);
            return s.verifySignature(sig);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** crypto_box_seed_keypair: X25519 public key of the clamped low half of SHA-512(seed). */
    static byte[] boxPub(byte[] seed) throws Exception {
        byte[] sk = Arrays.copyOf(sha512(seed), 32);
        return new X25519PrivateKeyParameters(sk, 0).generatePublicKey().getEncoded();
    }

    static byte[] identityPoint() {
        byte[] p = new byte[32];
        p[0] = 1;
        return p;
    }

    static BigInteger le(byte[] b) {
        byte[] r = new byte[b.length];
        for (int i = 0; i < b.length; i++) r[i] = b[b.length - 1 - i];
        return new BigInteger(1, r);
    }

    static byte[] le32(BigInteger v) {
        byte[] be = v.toByteArray();
        byte[] out = new byte[32];
        for (int i = 0; i < be.length && i < 32; i++) out[i] = be[be.length - 1 - i];
        if (be.length > 33 || (be.length == 33 && be[0] != 0)) throw new IllegalStateException("scalar too long");
        return out;
    }

    static byte[] cat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int at = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
        return out;
    }

    static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static byte[] unb64(String s) {
        return Base64.getUrlDecoder().decode(s);
    }

    static String hex(byte[] b) {
        return HexFormat.of().formatHex(b);
    }

    static byte[] unhex(String s) {
        return HexFormat.of().parseHex(s);
    }

    static byte[] fixed(String label, int len) throws Exception {
        return Arrays.copyOf(sha256(ascii("andvari test vector|" + label)), len);
    }

    static byte[] range(int from, int len) {
        byte[] b = new byte[len];
        for (int i = 0; i < len; i++) b[i] = (byte) (from + i);
        return b;
    }

    // ----- the proof message of spec 03 §2.1 -----

    static byte[] proofMessage(String purpose, String origin, String subject, byte[] nonce, byte[] bodyHash) {
        byte[] z = {0};
        return cat(ascii("andvari/v2|auth-proof"), z, ascii(purpose), z, ascii(origin), z, ascii(subject), z, nonce, bodyHash);
    }

    /** A spec 01 §5.1 frame: magic, purpose code, signer, signature, statement. */
    static byte[] frame(int code, byte[] signerSeed, String statement) {
        byte[] head = {0x61, 0x76, 0x73, 0x02, (byte) code};
        byte[] pub = edPub(signerSeed);
        byte[] st = ascii(statement);
        byte[] m = cat(ascii("andvari/v2|signed-statement"), new byte[] {0}, head, pub, st);
        return cat(head, pub, edSign(signerSeed, m), st);
    }

    static String upgradeStatement(String userId, String origin, byte[] newAuthPub, byte[] nonce) {
        return "{\"v\":2,\"purpose\":\"auth-key-upgrade\",\"userId\":\"" + userId + "\",\"origin\":\"" + origin
            + "\",\"newAuthPub\":\"" + b64(newAuthPub) + "\",\"nonce\":\"" + b64(nonce) + "\",\"issuedAt\":" + ISSUED_AT + "}";
    }

    // ----- a small ordered JSON writer -----

    static Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    static String json(Object v, String indent) {
        StringBuilder b = new StringBuilder();
        write(b, v, indent, "");
        return b.toString();
    }

    @SuppressWarnings("unchecked")
    static void write(StringBuilder b, Object v, String step, String at) {
        String nl = step == null ? "" : "\n";
        String inner = step == null ? "" : at + step;
        String sep = step == null ? ":" : ": ";
        if (v instanceof Map<?, ?> m) {
            if (m.isEmpty()) {
                b.append("{}");
                return;
            }
            b.append('{').append(nl);
            int i = 0;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                b.append(inner).append(quote((String) e.getKey())).append(sep);
                write(b, e.getValue(), step, inner);
                b.append(++i < m.size() ? "," : "").append(nl);
            }
            b.append(step == null ? "" : at).append('}');
        } else if (v instanceof List<?> l) {
            if (l.isEmpty()) {
                b.append("[]");
                return;
            }
            b.append('[').append(nl);
            for (int i = 0; i < l.size(); i++) {
                b.append(inner);
                write(b, l.get(i), step, inner);
                b.append(i + 1 < l.size() ? "," : "").append(nl);
            }
            b.append(step == null ? "" : at).append(']');
        } else if (v instanceof String s) {
            b.append(quote(s));
        } else {
            b.append(String.valueOf(v));
        }
    }

    static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20 || c > 0x7e) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    static byte[] compact(Object v) {
        return ascii(json(v, null));
    }

    // ----- emit -----

    static int bcChecks = 0;

    static void must(boolean ok, String what) {
        bcChecks++;
        if (!ok) {
            System.err.println("Bouncy Castle check failed: " + what);
            System.exit(1);
        }
    }

    static Map<String, Object> proof(String name, String key, byte[] seed, String purpose, String subject, byte[] nonce, byte[] body)
            throws Exception {
        byte[] h = sha256(body);
        byte[] m = proofMessage(purpose, ORIGIN, subject, nonce, h);
        byte[] sig = edSign(seed, m);
        must(bcVerify(edPub(seed), m, sig), "proof " + name + " verifies");
        return obj("name", name, "key", key, "purpose", purpose, "origin", ORIGIN, "subject", subject,
            "nonceB64", b64(nonce), "bodyB64", b64(body), "bodySha256B64", b64(h), "messageB64", b64(m), "signatureB64", b64(sig));
    }

    static void emit(Path file) throws Exception {
        // The anchor first: nothing is written from an engine that misses RFC 8032.
        byte[] rfcSeed = unhex(RFC_SEED);
        must(hex(edPub(rfcSeed)).equals(RFC_PUB), "RFC 8032 TEST 1 public key");
        must(hex(edSign(rfcSeed, new byte[0])).equals(RFC_SIG), "RFC 8032 TEST 1 signature");

        // keys
        byte[] mk = argon2id(ascii(CHAIN_PW), unb64(CHAIN_SALT), CHAIN_OPS, CHAIN_MEM);
        must(b64(mk).equals(KDF_JSON_MK), "Argon2id gives kdf.json's mk");
        byte[] signSeed = hkdf(mk, "andvari/v2|auth-sign", 32);
        byte[] signPub = edPub(signSeed);

        byte[] mkA = range(0x00, 32);
        byte[] mkB = unb64(KDF_JSON_IKM);
        byte[] seedA = hkdf(mkA, "andvari/v2|auth-sign", 32);
        byte[] seedB = hkdf(mkB, "andvari/v2|auth-sign", 32);
        byte[] pubA = edPub(seedA);
        byte[] pubB = edPub(seedB);

        byte[] kitSecret = range(0x20, 32);
        byte[] kitSeed = hkdf(kitSecret, "andvari/v2|recovery-sign", 32);
        byte[] kitPub = edPub(kitSeed);
        byte[] kitLegacy = hkdf(kitSecret, "andvari/v1/recovery-auth", 32);

        byte[] idSeed = range(0x40, 32);
        byte[] idSignPub = edPub(idSeed);
        byte[] idBoxPub = boxPub(idSeed);

        Map<String, Object> kdfParams = obj("v", 1, "alg", "argon2id13", "ops", CHAIN_OPS, "memBytes", CHAIN_MEM);
        Map<String, Object> keys = obj(
            "chain", obj("passwordUtf8", CHAIN_PW, "saltB64", CHAIN_SALT, "kdfParams", kdfParams, "mkB64", b64(mk),
                "authSignSeedB64", b64(signSeed), "authSignPubB64", b64(signPub),
                "authKeyB64", b64(hkdf(mk, "andvari/v1/auth", 32))),
            "mk", List.of(
                obj("name", "mk-a", "mkB64", b64(mkA), "authSignSeedB64", b64(seedA), "authSignPubB64", b64(pubA),
                    "authKeyB64", b64(hkdf(mkA, "andvari/v1/auth", 32))),
                obj("name", "mk-b", "mkB64", b64(mkB), "authSignSeedB64", b64(seedB), "authSignPubB64", b64(pubB),
                    "authKeyB64", b64(hkdf(mkB, "andvari/v1/auth", 32)))),
            "kit", obj("recoverySecretB64", b64(kitSecret), "recoverySignSeedB64", b64(kitSeed), "recoverySignPubB64", b64(kitPub),
                "recoveryAuthKeyB64", b64(kitLegacy)),
            "identity", obj("identitySeedB64", b64(idSeed), "signPubB64", b64(idSignPub), "identityPubB64", b64(idBoxPub)));

        // bodies, as a client serialises them once
        byte[] linkId = fixed("link id", 16);
        String deviceKey = "deviceSecret";
        Map<String, Object> knownDevice = obj("platform", "web", "name", "Laptop", deviceKey, b64(fixed("device a", 32)), "deviceId", DEVICE_ID);
        Map<String, Object> newDevice = obj("platform", "android", "name", "Phone", deviceKey, b64(fixed("device b", 32)));
        Map<String, Object> newParams = obj("v", 1, "alg", "argon2id13", "ops", 3, "memBytes", 67108864);
        byte[] nLogin = fixed("nonce login", 32);
        byte[] nPickup = fixed("nonce pickup", 32);
        byte[] nPassword = fixed("nonce password", 32);
        byte[] nRevoke = fixed("nonce revoke", 32);
        byte[] nKitVerify = fixed("nonce kit verify", 32);
        byte[] kitTicket = fixed("recovery ticket", 32);
        byte[] upTicket = fixed("upgrade ticket", 32);

        byte[] goodFrame = frame(0x0C, idSeed, upgradeStatement(USER_ID, ORIGIN, pubA, upTicket));

        byte[] loginBody = compact(obj("email", EMAIL_NORM, "device", knownDevice, "totp", "123456"));
        byte[] pickupBody = compact(obj("proof", b64(fixed("link proof", 32)), "totp", "123456", "device", newDevice));
        byte[] passwordBody = compact(obj("newAuthPub", b64(pubB), "newKdfSalt", b64(fixed("new salt", 16)), "newKdfParams", newParams,
            "newWrappedUvk", b64(fixed("wrapped uvk", 32))));
        byte[] kitVerifyBody = compact(obj("email", EMAIL_NORM));
        byte[] kitCommitBody = compact(obj("recoveryTicket", b64(kitTicket), "newAuthPub", b64(pubB), "newKdfSalt", b64(fixed("new salt", 16)),
            "newKdfParams", newParams, "newWrappedUvk", b64(fixed("wrapped uvk", 32)),
            "newMemberRecovery", obj("recoveryWrappedUvk", b64(fixed("recovery wrapped uvk", 32)), "recoverySignPub", b64(kitPub)),
            "device", newDevice));
        byte[] upgradeBody = compact(obj("upgradeTicket", b64(upTicket), "newAuthPub", b64(pubA), "statement", b64(goodFrame), "device", newDevice));

        String revokePurpose = "reauth|POST|/api/v1/admin/devices/" + DEVICE_ID + "/revoke";
        List<Map<String, Object>> proofs = new ArrayList<>();
        proofs.add(proof("login", "chain", signSeed, "login", EMAIL_NORM, nLogin, loginBody));
        proofs.add(proof("device-link-pickup", "chain", signSeed, "device-link-pickup|" + b64(linkId), EMAIL_NORM, nPickup, pickupBody));
        proofs.add(proof("reauth-password", "chain", signSeed, "reauth|PUT|/api/v1/account/password", USER_ID, nPassword, passwordBody));
        proofs.add(proof("reauth-admin-revoke-empty-body", "chain", signSeed, revokePurpose, USER_ID, nRevoke, new byte[0]));
        proofs.add(proof("recovery-verify", "kit", kitSeed, "recovery-verify", EMAIL_NORM, nKitVerify, kitVerifyBody));
        proofs.add(proof("recovery-commit", "kit", kitSeed, "recovery-commit", EMAIL_NORM, kitTicket, kitCommitBody));
        proofs.add(proof("auth-key-upgrade", "mk-a", seedA, "auth-key-upgrade", EMAIL_NORM, upTicket, upgradeBody));
        must(b64(sha256(new byte[0])).equals(proofs.get(3).get("bodySha256B64")), "empty body hashes as SHA-256 of nothing");

        // upgrade (spec 03 §2.2): the 0x0C frames
        byte[] goodStatementM = cat(ascii("andvari/v2|signed-statement"), new byte[] {0}, Arrays.copyOf(goodFrame, 5), idSignPub,
            Arrays.copyOfRange(goodFrame, 101, goodFrame.length));
        must(bcVerify(idSignPub, goodStatementM, Arrays.copyOfRange(goodFrame, 37, 101)), "0x0C frame verifies under the joint key");
        String authKeyA = b64(hkdf(mkA, "andvari/v1/auth", 32));
        List<Map<String, Object>> upRows = new ArrayList<>();
        upRows.add(obj("name", "good", "authKeyB64", authKeyA, "statementFrameB64", b64(goodFrame), "expect", "accepted"));
        upRows.add(obj("name", "no_statement", "authKeyB64", authKeyA, "expect", "refused"));
        upRows.add(obj("name", "statement_by_auth_sign_key", "authKeyB64", authKeyA,
            "statementFrameB64", b64(frame(0x0C, seedA, upgradeStatement(USER_ID, ORIGIN, pubA, upTicket))), "expect", "refused"));
        upRows.add(obj("name", "statement_other_userId", "authKeyB64", authKeyA,
            "statementFrameB64", b64(frame(0x0C, idSeed, upgradeStatement("3f1c2b4a-5d6e-4f70-8a91-b2c3d4e5f608", ORIGIN, pubA, upTicket))),
            "expect", "refused"));
        upRows.add(obj("name", "statement_other_origin", "authKeyB64", authKeyA,
            "statementFrameB64", b64(frame(0x0C, idSeed, upgradeStatement(USER_ID, "https://other.example.org", pubA, upTicket))),
            "expect", "refused"));
        upRows.add(obj("name", "statement_other_newAuthPub", "authKeyB64", authKeyA,
            "statementFrameB64", b64(frame(0x0C, idSeed, upgradeStatement(USER_ID, ORIGIN, pubB, upTicket))), "expect", "refused"));
        upRows.add(obj("name", "statement_other_nonce", "authKeyB64", authKeyA,
            "statementFrameB64", b64(frame(0x0C, idSeed, upgradeStatement(USER_ID, ORIGIN, pubA, fixed("other ticket", 32)))),
            "expect", "refused"));
        Map<String, Object> upgrade = obj(
            "about", "The operator's upgrade of a legacy account (spec 03 §2.2). The joint key is crypto_sign_seed_keypair(identitySeed) of keys.identity; its X25519 image is identityPub, the key the server stores. The account's userId is " + USER_ID + ", the canonical origin is " + ORIGIN + ", newAuthPub is the authSignPub of the keys.mk row named mk-a and the ticket is the nonce of the proofs row auth-key-upgrade. Each row is phase 2 with that proof and the row's statement (no statementFrameB64: none sent); authKeyB64 is the legacy authKey phase 1 accepted. Every refused row writes nothing.",
            "userId", USER_ID,
            "issuedAt", ISSUED_AT,
            "statementUtf8", upgradeStatement(USER_ID, ORIGIN, pubA, upTicket),
            "signedMessageB64", b64(goodStatementM),
            "proof", "auth-key-upgrade",
            "rows", upRows);

        // canonical (spec 03 §2.1, origin and path)
        String uuidUpper = DEVICE_ID.toUpperCase();
        Map<String, Object> canonical = obj(
            "origins", List.of(
                obj("origin", ORIGIN, "expect", "ok"),
                obj("origin", ORIGIN + "/", "expect", "refused"),
                obj("origin", "https://Vault.example.org", "expect", "refused"),
                obj("origin", ORIGIN + ":443", "expect", "refused")),
            "purposes", List.of(
                obj("method", "POST", "template", "/api/v1/admin/devices/{deviceId}/revoke", "params", obj("deviceId", DEVICE_ID),
                    "purpose", revokePurpose),
                obj("method", "PUT", "template", "/api/v1/account/password", "params", obj(), "purpose", "reauth|PUT|/api/v1/account/password"),
                obj("method", "POST", "template", "/api/v1/device-links/{linkId}/pickup", "params", obj("linkId", b64(linkId)),
                    "purpose", "device-link-pickup|" + b64(linkId))),
            "rawPaths", List.of(
                obj("method", "POST", "path", "/api/v1/admin/devices/" + DEVICE_ID.replace("-", "%2D") + "/revoke", "expect", "refused"),
                obj("method", "POST", "path", "/api/v1/admin/devices/" + uuidUpper + "/revoke", "expect", "refused"),
                obj("method", "POST", "path", "/api/v1/admin//devices/" + DEVICE_ID + "/revoke", "expect", "refused"),
                obj("method", "POST", "path", "/api/v1/admin/devices/" + DEVICE_ID + "/revoke/", "expect", "refused")));

        // refuse: each row changes one input of a base proofs row
        List<Map<String, Object>> refuse = new ArrayList<>();
        Map<String, Object> login = proofs.get(0);
        byte[] loginSig = unb64((String) login.get("signatureB64"));
        byte[] loginHash = sha256(loginBody);
        refuse.add(changed("other purpose", "login", signPub, proofMessage("recovery-verify", ORIGIN, EMAIL_NORM, nLogin, loginHash), loginSig, "all"));
        refuse.add(changed("other origin", "login", signPub, proofMessage("login", "https://other.example.org", EMAIL_NORM, nLogin, loginHash), loginSig, "all"));
        refuse.add(changed("other subject", "login", signPub, proofMessage("login", ORIGIN, "other@example.org", nLogin, loginHash), loginSig, "all"));
        refuse.add(changed("other nonce", "login", signPub, proofMessage("login", ORIGIN, EMAIL_NORM, nPickup, loginHash), loginSig, "all"));
        byte[] bodyChanged = loginBody.clone();
        bodyChanged[bodyChanged.length - 3] ^= 0x01;
        Map<String, Object> bodyRow = changed("one body byte changed", "login", signPub,
            proofMessage("login", ORIGIN, EMAIL_NORM, nLogin, sha256(bodyChanged)), loginSig, "all");
        bodyRow.put("bodyB64", b64(bodyChanged));
        refuse.add(bodyRow);
        byte[] zerosM = proofMessage(revokePurpose, ORIGIN, USER_ID, nRevoke, new byte[32]);
        Map<String, Object> zeros = changed("empty body hashed as 32 zero bytes", "reauth-admin-revoke-empty-body", signPub,
            proofMessage(revokePurpose, ORIGIN, USER_ID, nRevoke, sha256(new byte[0])), edSign(signSeed, zerosM), "all");
        zeros.put("signedMessageB64", b64(zerosM));
        zeros.put("signedBy", "chain");
        refuse.add(zeros);
        byte[] flipped = loginSig.clone();
        flipped[10] ^= 0x04;
        byte[] loginM = unb64((String) login.get("messageB64"));
        refuse.add(changed("flipped signature bit", "login", signPub, loginM, flipped, "all"));
        refuse.add(changed("public key of 31 bytes", "login", Arrays.copyOf(signPub, 31), loginM, loginSig, "all"));
        refuse.add(changed("public key of 33 bytes", "login", Arrays.copyOf(signPub, 33), loginM, loginSig, "all"));
        refuse.add(changed("signature of 63 bytes", "login", signPub, loginM, Arrays.copyOf(loginSig, 63), "all"));
        byte[] kitOnLogin = proofMessage("login", ORIGIN, EMAIL_NORM, nLogin, loginHash);
        Map<String, Object> kitRow = changed("kit key signs the sign-in purpose", "login", signPub, kitOnLogin, edSign(kitSeed, kitOnLogin), "all");
        kitRow.put("signedBy", "kit");
        refuse.add(kitRow);
        Map<String, Object> idRow = changed("identity joint key on login", "login", signPub, kitOnLogin, edSign(idSeed, kitOnLogin), "all");
        idRow.put("signedBy", "identity");
        refuse.add(idRow);
        // Server only: each verifies under the cofactorless equation by construction, and strict libsodium refuses it.
        byte[] sPlusL = cat(Arrays.copyOf(loginSig, 32), le32(le(Arrays.copyOfRange(loginSig, 32, 64)).add(L)));
        refuse.add(changed("non-canonical S (S + L)", "login", signPub, loginM, sPlusL, "server"));
        byte[] a = Arrays.copyOf(sha512(signSeed), 32);
        a[0] &= (byte) 248;
        a[31] &= 127;
        a[31] |= 64;
        BigInteger k = le(sha512(IDENTITY_POINT, signPub, loginM)).mod(L);
        byte[] smallR = cat(IDENTITY_POINT, le32(k.multiply(le(a)).mod(L)));
        refuse.add(changed("small-order R (the neutral point)", "login", signPub, loginM, smallR, "server"));
        refuse.add(changed("small-order public key (the neutral point)", "login", IDENTITY_POINT, loginM, cat(IDENTITY_POINT, new byte[32]), "server"));
        for (Map<String, Object> r : refuse) {
            boolean v = bcVerify(unb64((String) r.get("publicKeyB64")), unb64((String) r.get("messageB64")), unb64((String) r.get("signatureB64")));
            System.out.println("Bouncy Castle verify, refuse row " + r.get("name") + ": " + (v ? "ACCEPTS" : "refuses"));
        }

        // verifierForm
        byte[] legacySalt = fixed("legacy salt", 16);
        byte[] authKeyChain = hkdf(mk, "andvari/v1/auth", 32);
        byte[] legacyHash = argon2id(authKeyChain, legacySalt, 2, 67108864);
        Base64.Encoder std = Base64.getEncoder().withoutPadding();
        String encoded = "$argon2id$v=19$m=65536,t=2,p=1$" + std.encodeToString(legacySalt) + "$" + std.encodeToString(legacyHash);
        String legacyUpper = hex(Arrays.copyOf(ascii(encoded), 128)).toUpperCase();
        String signing = "ed25519:v1:" + b64(signPub);
        must(signing.length() == 54, "signing form is 54 characters");
        Map<String, Object> verifierForm = obj(
            "about", "Stored users.verifier (and member_recovery.recoveryVerifier) strings and the form the server reads (spec 01 §3). legacy rows are the uppercase hex of the 128-byte crypto_pwhash_str buffer of keys.chain's authKey (Argon2id, ops 2, 64 MiB, NUL padded), as lazysodium writes it; hex is read case-insensitively. A 43-character key must also decode to 32 bytes, re-encode identically and be a valid point.",
            "rows", List.of(
                obj("name", "signing", "verifier", signing, "expect", "signing"),
                obj("name", "legacy uppercase hex", "verifier", legacyUpper, "authKeyB64", b64(authKeyChain), "expect", "legacy"),
                obj("name", "legacy lowercase hex", "verifier", legacyUpper.toLowerCase(), "authKeyB64", b64(authKeyChain), "expect", "legacy"),
                obj("name", "42 characters", "verifier", signing.substring(0, 53), "expect", "never"),
                obj("name", "44 characters", "verifier", signing + "A", "expect", "never"),
                obj("name", "uppercase prefix", "verifier", "ED25519:V1:" + b64(signPub), "expect", "never"),
                obj("name", "version 2 prefix", "verifier", "ed25519:v2:" + b64(signPub), "expect", "never"),
                obj("name", "key not a valid point (the neutral point)", "verifier", "ed25519:v1:" + b64(IDENTITY_POINT), "expect", "never")));

        Map<String, Object> nonceStore = obj(
            "about", "Symbolic, server only, on the test clock (ms). Nonces of spec 03 §2.1: single use, removed at the first check whatever its outcome, valid while now < issuedAt + 120000, at most 8 live per (account, purpose).",
            "rows", List.of(
                obj("name", "issue then use passes", "steps", List.of("t=0 issue n1 (A, login)", "t=1000 use n1 (A, login): pass")),
                obj("name", "a second use fails", "steps", List.of("t=0 issue n1 (A, login)", "t=1000 use n1 (A, login): pass", "t=2000 use n1 (A, login): fail")),
                obj("name", "use at 119999 passes", "steps", List.of("t=0 issue n1 (A, login)", "t=119999 use n1 (A, login): pass")),
                obj("name", "use at 120000 fails", "steps", List.of("t=0 issue n1 (A, login)", "t=120000 use n1 (A, login): fail")),
                obj("name", "a failed check consumes it", "steps", List.of("t=0 issue n1 (A, login)", "t=1000 use n1 (A, login) with a wrong signature: fail", "t=2000 use n1 (A, login): fail")),
                obj("name", "another purpose fails", "steps", List.of("t=0 issue n1 (A, login)", "t=1000 use n1 (A, recovery-verify): fail")),
                obj("name", "another account fails", "steps", List.of("t=0 issue n1 (A, login)", "t=1000 use n1 (B, login): fail")),
                obj("name", "another device fails (row 94)", "steps", List.of("t=0 issue n1 (A, reauth|PUT|/api/v1/account/password, device D1)", "t=1000 use n1 (A, the same purpose, device D2): fail")),
                obj("name", "an unknown email's nonce is not stored", "steps", List.of("t=0 prelogin for an unknown email answers n1; the store is unchanged", "t=1000 use n1 for that email: fail, the same refusal as a wrong signature")),
                obj("name", "the 9th live issue drops the 1st", "steps", List.of("t=0..8 issue n1..n9 (A, login)", "t=10 use n1 (A, login): fail", "t=11 use n2..n9 (A, login): each passes")),
                obj("name", "issues for one account never touch another's", "steps", List.of("t=0 issue m1 (B, login)", "t=1..9 issue n1..n9 (A, login)", "t=10 use m1 (B, login): pass")),
                obj("name", "after the upgrade the replayed phase 1 fails", "steps", List.of("upgrade rows good: commit passes", "replay phase 1 (email, the same authKey): fail")),
                obj("name", "after the upgrade the replayed phase 2 fails", "steps", List.of("upgrade rows good: commit passes", "replay the same phase 2 body and proof: fail")),
                obj("name", "after the upgrade the legacy kit fails", "steps", List.of("upgrade rows good: commit passes", "row 32 with the legacy kit's recoveryAuthKey: fail"))));

        Map<String, Object> root = obj(
            "about", "The signing sign-in (spec 01 §2, §2.1, §3, §5.1 0x0C; spec 03 §2.1, §2.2). Unpadded base64url throughout (names ending B64), hex where named. M = ASCII(\"andvari/v2|auth-proof\") || 0x00 || purpose || 0x00 || origin || 0x00 || subject || 0x00 || nonce (32) || SHA-256(body) (32), signed with Ed25519.",
            "sources", List.of(
                "anchor: RFC 8032 section 7.1, TEST 1, copied from the RFC.",
                "keys, proofs, upgrade, refuse, verifierForm: computed by Bouncy Castle " + bcVersion() + " (tools/signin-vectors/jvm/SigninVectors.java) after it met the anchor and gave kdf.json's mk for keys.chain; every key and signature recomputed byte for byte by libsodium.js (tools/signin-vectors/node/check.mjs).",
                "nonces, tickets, link ids and other fixed bytes are SHA-256 of an ASCII label, fixed for these vectors; the mk of the keys.mk row named mk-b is kdf.json's hkdf ikm.",
                "nonceStore and canonical: written from the spec text."),
            "graders", obj(
                "clients", "core commonTest on the JVM, Android and iOS: anchor, keys, proofs, canonical and refuse rows whose graders is all (the message side: rebuild M and the signature from the row's inputs and assert both are not the base row's; never a client verify). upgrade (signing side): the CLI only, the one 0x0C signer; it signs through core AuthKeyUpgrade.sign, which core AuthProofVectorTest grades on the JVM. The web (vitest, web/src/crypto/authproof.vectors.test.ts): anchor, keys (chain, mk, kit, identity), the verifierForm row named signing (the stored form), proofs, canonical and the refuse rows whose graders is all, by the message side as core. The extension (node --test, extension/src/authproof.vectors.test.ts): anchor, keys.chain, keys.mk, proofs, canonical and the refuse rows whose graders is all, the same way. Neither grades upgrade or verifies a 0x0C statement: their purpose tables end at 0x0A.",
                "server", "libsodium crypto_sign_verify_detached, strict: refuse (every row, expect refused), upgrade (verify side), verifierForm, nonceStore, canonical."),
            "anchor", obj("seedHex", RFC_SEED, "publicKeyHex", RFC_PUB, "messageHex", "", "signatureHex", RFC_SIG),
            "keys", keys,
            "proofs", proofs,
            "upgrade", upgrade,
            "canonical", canonical,
            "refuse", obj(
                "about", "Each row is one presented (publicKeyB64, messageB64, signatureB64) where messageB64 is M as the server builds it from the row's inputs; base names the proofs row it changes. The server verifies each and must refuse it. Rows with graders server are refused by strict verification only: each satisfies the cofactorless equation by construction. The 32-zero-bytes row's signature was made over signedMessageB64, a client's wrong hash of the empty body.",
                "rows", refuse),
            "verifierForm", verifierForm,
            "nonceStore", nonceStore);
        Files.writeString(file, json(root, "  ") + "\n", StandardCharsets.UTF_8);
        System.out.println("Bouncy Castle " + bcVersion() + ": " + bcChecks + "/" + bcChecks + " own checks pass; wrote " + file);
    }

    static Map<String, Object> changed(String name, String base, byte[] pub, byte[] m, byte[] sig, String graders) {
        return obj("name", name, "base", base, "publicKeyB64", b64(pub), "messageB64", b64(m), "signatureB64", b64(sig),
            "graders", graders, "expect", "refused");
    }

    static String bcVersion() {
        String v = Ed25519Signer.class.getPackage().getImplementationVersion();
        if (v != null) return v;
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(
                Path.of(Ed25519Signer.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toFile())) {
            v = jar.getManifest().getMainAttributes().getValue("Bundle-Version");
        } catch (Exception e) {
            v = null;
        }
        return v != null ? v : "unknown";
    }
}
