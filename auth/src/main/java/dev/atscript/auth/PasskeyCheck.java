package dev.atscript.auth;

import dev.atscript.AtJson;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The checks of what a browser answers about a passkey (W3C WebAuthn Level 3, 7.1 and 7.2). The make of the
 * device is neither asked for nor looked at. All refusals are {@code PASSKEY_INVALID}, with the {@code
 * reason} in the details.
 */
final class PasskeyCheck {
  private static final long ES256 = -7;
  private static final long ED25519 = -8;
  private static final long RS256 = -257;

  /** What we offer, best first. Every browser and device has one of them. */
  static final List<Long> ALGORITHMS = List.of(ED25519, ES256, RS256);

  /** The characters of one field. Real ones are far below. */
  private static final int MAX_FIELD = 32_768;

  private static final Pattern TRANSPORT = Pattern.compile("[a-z-]{1,32}");

  private static final int PRESENT = 0x01;
  private static final int VERIFIED = 0x04;
  private static final int CAN_BE_SYNCED = 0x08;
  private static final int SYNCED = 0x10;
  private static final int CREDENTIAL = 0x40;
  private static final int EXTENSIONS = 0x80;

  private static final byte[] EC_KEY =
      HexFormat.of().parseHex("3059301306072a8648ce3d020106082a8648ce3d03010703420004");
  private static final byte[] ED_KEY = HexFormat.of().parseHex("302a300506032b6570032100");

  // The curve P-256: y² = x³ - 3x + b, modulo P, with N points.
  private static final BigInteger P =
      new BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16);
  private static final BigInteger B =
      new BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16);
  private static final BigInteger N =
      new BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16);

  /** An answer to a sign-in. All of it is a claim until {@link #signature} has passed. */
  record Answer(
      String id, String userId, long counter, boolean synced, boolean verified, byte[] signed, byte[] signature) {}

  private record Fields(String id, Map<String, Object> map) {
    byte[] bytes(String name) {
      return PasskeyCheck.bytes(map.get(name));
    }
  }

  /** @param key the new key as COSE has it, or null */
  private record Device(long counter, boolean synced, boolean verified, String id, Object key) {}

  private PasskeyCheck() {}

  /** The error of a refused answer: one text for all, and the reason for the log of the server. */
  static UserException refused(String reason) {
    return new UserException(UserException.Type.PASSKEY_INVALID, Map.of("reason", reason));
  }

  /** Checks a new passkey, and returns what is stored of it. */
  static Map<String, Object> added(Object response, String challenge, PasskeySite site) {
    Fields fields = fields(response);
    client(fields.bytes("clientDataJSON"), "webauthn.create", challenge, site);
    // (a statement about the device may come unasked)
    if (!(Cbor.read(fields.bytes("attestationObject")) instanceof Map<?, ?> object)
        || object.size() != 3
        || !object.containsKey("fmt")
        || !object.containsKey("attStmt")
        || !(object.get("authData") instanceof byte[] data)) {
      throw refused("format");
    }
    Device device = device(data, site);
    if (device.id == null) {
      throw refused("format");
    }
    if (!device.id.equals(fields.id)) {
      throw refused("credential-id");
    }
    if (!(device.key instanceof Map<?, ?> cose)) {
      throw refused("format");
    }
    byte[] key = key(cose);
    if (!device.verified) {
      throw refused("user-verified");
    }
    Map<String, Object> out =
        Values.of(
            "id", device.id,
            "publicKey", text(key),
            "alg", cose.get(3L),
            "signCount", device.counter,
            "backedUp", device.synced);
    if (fields.map.get("transports") instanceof List<?> list) {
      List<?> transports =
          list.stream()
              .filter(one -> one instanceof String name && TRANSPORT.matcher(name).matches())
              .limit(10)
              .toList();
      if (!transports.isEmpty()) {
        out.put("transports", transports);
      }
    }
    return out;
  }

  /** Checks all of a sign-in that needs no key. */
  static Answer answer(Object response, String challenge, PasskeySite site) {
    Fields fields = fields(response);
    byte[] client = fields.bytes("clientDataJSON");
    client(client, "webauthn.get", challenge, site);
    byte[] data = fields.bytes("authenticatorData");
    Device device = device(data, site);
    String userId = null;
    if (fields.map.get("userHandle") != null) {
      byte[] handle = fields.bytes("userHandle");
      // (some databases fail on a NUL)
      if (handle.length > 64 || indexOf(handle, (byte) 0) >= 0) {
        throw refused("format");
      }
      userId = Cbor.text(handle);
    }
    return new Answer(
        fields.id, userId, device.counter, device.synced, device.verified,
        join(data, sha256(client)), fields.bytes("signature"));
  }

  /** Checks that the answer was signed with a stored passkey, by a device that has verified its user. */
  static void signature(Map<String, Object> passkey, Answer answer) {
    long alg = Values.number(passkey.get("alg"));
    PublicKey key;
    try {
      key =
          KeyFactory.getInstance(alg == ES256 ? "EC" : alg == ED25519 ? "Ed25519" : "RSA")
              .generatePublic(
                  new X509EncodedKeySpec(Base64.getUrlDecoder().decode((String) passkey.get("publicKey"))));
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw refused("key");
    }
    boolean right = false;
    try {
      Signature check =
          Signature.getInstance(
              alg == ES256 ? "SHA256withECDSA" : alg == ED25519 ? "Ed25519" : "SHA256withRSA");
      check.initVerify(key);
      check.update(answer.signed);
      right = (alg != ES256 || inRange(answer.signature)) && check.verify(answer.signature);
    } catch (GeneralSecurityException | RuntimeException e) {
      // (one that cannot be read)
    }
    if (!right) {
      throw refused("signature");
    }
    // (last, so that this reason says that all the rest was right)
    if (!answer.verified) {
      throw refused("user-verified");
    }
  }

  private static Fields fields(Object response) {
    Object json = response instanceof String text ? json(text) : response;
    if (!(json instanceof Map<?, ?> map)
        || !"public-key".equals(map.get("type"))
        || !(map.get("response") instanceof Map<?, ?> fields)) {
      throw refused("format");
    }
    bytes(map.get("id"));
    return new Fields((String) map.get("id"), Values.map(fields));
  }

  private static void client(byte[] bytes, String type, String challenge, PasskeySite site) {
    if (!(json(Cbor.text(bytes)) instanceof Map<?, ?> client)) {
      throw refused("format");
    }
    if (!type.equals(client.get("type"))) {
      throw refused("type");
    }
    if (!challenge.equals(client.get("challenge"))) {
      throw refused("challenge");
    }
    if (!(client.get("origin") instanceof String origin) || !site.origins().contains(origin)) {
      throw refused("origin");
    }
    Object foreign = client.get("crossOrigin");
    if (foreign != null && !Boolean.FALSE.equals(foreign) || client.containsKey("topOrigin")) {
      throw refused("cross-origin");
    }
  }

  /** What the device says (W3C, 6.1). */
  private static Device device(byte[] bytes, PasskeySite site) {
    if (bytes.length < 37) {
      throw refused("format");
    }
    if (!Arrays.equals(bytes, 0, 32, sha256(PasswordHashes.utf8(site.rpId())), 0, 32)) {
      throw refused("rp-id");
    }
    int flags = bytes[32];
    if ((flags & PRESENT) == 0) {
      throw refused("user-present");
    }
    boolean synced = (flags & SYNCED) != 0;
    if (synced && (flags & CAN_BE_SYNCED) == 0) {
      throw refused("backup-state");
    }
    int end = 37;
    String id = null;
    Object key = null;
    if ((flags & CREDENTIAL) != 0) {
      // 16 bytes for the make of the device, 2 for the length, the id, the key
      if (bytes.length < 55) {
        throw refused("format");
      }
      int length = (bytes[53] & 0xff) << 8 | bytes[54] & 0xff;
      if (length == 0 || length > 1023 || 55 + length > bytes.length) {
        throw refused("format");
      }
      id = text(Arrays.copyOfRange(bytes, 55, 55 + length));
      Cbor reader = new Cbor(bytes, 55 + length);
      key = reader.next();
      end = reader.end();
    }
    if ((flags & EXTENSIONS) != 0) {
      // (we ask for none, and a device may add some)
      Cbor reader = new Cbor(bytes, end);
      if (!(reader.next() instanceof Map)) {
        throw refused("format");
      }
      end = reader.end();
    }
    if (end != bytes.length) {
      throw refused("format");
    }
    long counter = new BigInteger(1, bytes, 33, 4).longValue();
    return new Device(counter, synced, (flags & VERIFIED) != 0, id, key);
  }

  /** The key as Java and Node read it (SPKI), of exactly the members its kind has. */
  private static byte[] key(Map<?, ?> cose) {
    Object alg = cose.get(3L);
    byte[] out = null;
    if (alg instanceof Long number && number == ES256) {
      byte[] x = bytes(cose, -2, 32, 32);
      byte[] y = bytes(cose, -3, 32, 32);
      if (cose.size() == 5 && is(cose, 1, 2) && is(cose, -1, 1) && x != null && y != null && onCurve(x, y)) {
        out = join(EC_KEY, x, y);
      }
    } else if (alg instanceof Long number && number == ED25519) {
      byte[] x = bytes(cose, -2, 32, 32);
      if (cose.size() == 4 && is(cose, 1, 1) && is(cose, -1, 6) && x != null) {
        out = join(ED_KEY, x);
      }
    } else if (alg instanceof Long number && number == RS256) {
      // (the exponent is that of every device)
      byte[] n = bytes(cose, -1, 256, 1024);
      byte[] e = bytes(cose, -2, 3, 3);
      if (cose.size() == 4 && is(cose, 1, 3) && n != null && n[0] != 0 && Arrays.equals(e, new byte[] {1, 0, 1})) {
        out = rsa(n, e);
      }
    } else {
      throw refused("algorithm");
    }
    if (out == null) {
      throw refused("key");
    }
    return out;
  }

  private static byte[] rsa(byte[] n, byte[] e) {
    try {
      return KeyFactory.getInstance("RSA")
          .generatePublic(new RSAPublicKeySpec(new BigInteger(1, n), new BigInteger(1, e)))
          .getEncoded();
    } catch (GeneralSecurityException wrong) {
      return null;
    }
  }

  private static boolean is(Map<?, ?> map, long label, long value) {
    return Long.valueOf(value).equals(map.get(label));
  }

  private static byte[] bytes(Map<?, ?> map, long label, int min, int max) {
    return map.get(label) instanceof byte[] value && value.length >= min && value.length <= max ? value : null;
  }

  private static boolean onCurve(byte[] left, byte[] right) {
    BigInteger x = new BigInteger(1, left);
    BigInteger y = new BigInteger(1, right);
    return x.compareTo(P) < 0
        && y.compareTo(P) < 0
        && y.multiply(y).mod(P).equals(x.pow(3).subtract(x.multiply(BigInteger.valueOf(3))).add(B).mod(P));
  }

  /**
   * Whether both numbers of an ECDSA signature are possible ones. Java before 17.0.3 takes one of zeros as
   * right for every key (CVE-2022-21449).
   */
  private static boolean inRange(byte[] signature) {
    // 30 length 02 length r 02 length s
    if (signature.length < 8 || signature[0] != 0x30 || signature[1] != signature.length - 2) {
      return false;
    }
    int at = 2;
    for (int i = 0; i < 2; i++) {
      if (at + 2 > signature.length || signature[at] != 2) {
        return false;
      }
      int length = signature[at + 1];
      if (length < 1 || at + 2 + length > signature.length) {
        return false;
      }
      BigInteger number = new BigInteger(signature, at + 2, length);
      if (number.signum() <= 0 || number.compareTo(N) >= 0 || number.toByteArray().length != length) {
        return false;
      }
      at += 2 + length;
    }
    return at == signature.length;
  }

  // ── Bytes and texts ───────────────────────────────────────────────────────

  /** The bytes of a base64url text in its one normal form: without padding, not empty, not too long. */
  private static byte[] bytes(Object value) {
    if (value instanceof String text && !text.isEmpty() && text.length() <= MAX_FIELD) {
      try {
        byte[] out = Base64.getUrlDecoder().decode(text);
        if (text(out).equals(text)) {
          return out;
        }
      } catch (IllegalArgumentException e) {
        // (not one)
      }
    }
    throw refused("format");
  }

  static String text(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private static Object json(String text) {
    try {
      return AtJson.parse(text);
    } catch (IllegalArgumentException e) {
      throw refused("format");
    }
  }

  private static int indexOf(byte[] bytes, byte one) {
    for (int i = 0; i < bytes.length; i++) {
      if (bytes[i] == one) {
        return i;
      }
    }
    return -1;
  }

  private static byte[] join(byte[]... parts) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (byte[] part : parts) {
      out.writeBytes(part);
    }
    return out.toByteArray();
  }

  static byte[] sha256(byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
