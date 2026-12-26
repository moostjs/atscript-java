package dev.atscript.auth.spring;

import dev.atscript.AtJson;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A device with one passkey: what the browser returns for it, as JSON text. */
final class Device {
  static final int PRESENT = 1;
  static final int VERIFIED = 4;
  private static final int SYNCED = 8 | 16;

  private final byte[] id;
  private final PrivateKey key;
  private final byte[] cose;
  String rpId = "app.example";
  String origin = "https://app.example";
  int flags = PRESENT | VERIFIED | SYNCED;

  private Device(byte[] id, PrivateKey key, byte[] cose) {
    this.id = id;
    this.key = key;
    this.cose = cose;
  }

  /** A new one, with a key of the curve P-256. */
  static Device make(int number) {
    try {
      KeyPairGenerator keys = KeyPairGenerator.getInstance("EC");
      keys.initialize(256);
      var pair = keys.generateKeyPair();
      byte[] id = sha256(("device " + number).getBytes(StandardCharsets.UTF_8));
      return new Device(id, pair.getPrivate(), ec(pair.getPublic().getEncoded()));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** One that the TypeScript side has made; its passkeys are there already, or its public key is given. */
  static Device of(Map<String, Object> made) {
    try {
      boolean ec = ((Number) made.get("alg")).intValue() == -7;
      byte[] publicKey = Base64.getUrlDecoder().decode((String) made.get("publicKey"));
      return new Device(
          Base64.getUrlDecoder().decode((String) made.get("id")),
          KeyFactory.getInstance(ec ? "EC" : "Ed25519")
              .generatePrivate(
                  new PKCS8EncodedKeySpec(Base64.getUrlDecoder().decode((String) made.get("privateKey")))),
          ec ? ec(publicKey) : ed(publicKey));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  // {1: 2, 3: -7, -1: 1, -2: x, -3: y}, of the last 64 bytes of the public key
  private static byte[] ec(byte[] spki) {
    int x = spki.length - 64;
    return join(
        bytes(0xa5, 1, 2, 3, 0x26, 0x20, 1, 0x21, 0x58, 32), part(spki, x, 32), bytes(0x22, 0x58, 32),
        part(spki, x + 32, 32));
  }

  // {1: 1, 3: -8, -1: 6, -2: x}
  private static byte[] ed(byte[] spki) {
    return join(bytes(0xa4, 1, 1, 3, 0x27, 0x20, 6, 0x21, 0x58, 32), part(spki, spki.length - 32, 32));
  }

  String id() {
    return text(id);
  }

  /** {@code navigator.credentials.create()} */
  String create(String challenge) {
    byte[] data =
        join(data(flags | 0x40), new byte[16], bytes(id.length >> 8, id.length), id, cose);
    byte[] object =
        join(
            bytes(0xa3, 0x63), utf8("fmt"), bytes(0x64), utf8("none"), bytes(0x67), utf8("attStmt"), bytes(0xa0, 0x68),
            utf8("authData"), bytes(0x59, data.length >> 8, data.length), data);
    return answer(
        Map.of(
            "clientDataJSON", text(client("webauthn.create", challenge)),
            "attestationObject", text(object),
            "transports", List.of("internal", "hybrid")));
  }

  /** {@code navigator.credentials.get()}. @param userId whose passkey the device says it is, or null */
  String get(String challenge, String userId) {
    byte[] data = data(flags);
    byte[] client = client("webauthn.get", challenge);
    try {
      Signature sign = Signature.getInstance(key.getAlgorithm().equals("EC") ? "SHA256withECDSA" : "Ed25519");
      sign.initSign(key);
      sign.update(join(data, sha256(client)));
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("clientDataJSON", text(client));
      out.put("authenticatorData", text(data));
      out.put("signature", text(sign.sign()));
      if (userId != null) {
        out.put("userHandle", text(utf8(userId)));
      }
      return answer(out);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private String answer(Map<String, Object> response) {
    return AtJson.write(Map.of("id", id(), "rawId", id(), "type", "public-key", "response", response));
  }

  private byte[] data(int flags) {
    return join(sha256(utf8(rpId)), bytes(flags, 0, 0, 0, 0));
  }

  private byte[] client(String type, String challenge) {
    return utf8(AtJson.write(Map.of("type", type, "challenge", challenge, "origin", origin, "crossOrigin", false)));
  }

  static String text(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] bytes(int... values) {
    byte[] out = new byte[values.length];
    for (int i = 0; i < out.length; i++) {
      out[i] = (byte) values[i];
    }
    return out;
  }

  private static byte[] part(byte[] bytes, int from, int length) {
    return java.util.Arrays.copyOfRange(bytes, from, from + length);
  }

  private static byte[] join(byte[]... parts) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (byte[] part : parts) {
      out.writeBytes(part);
    }
    return out.toByteArray();
  }

  private static byte[] sha256(byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
