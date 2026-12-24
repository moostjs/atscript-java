package dev.atscript.workflow;

import dev.atscript.AtJson;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Keeps the state in the token, encrypted: nothing is stored, and the client cannot read or change it.
 *
 * <p>A token can be used again until it is over, by anyone who has a copy. So this is for steps that
 * may well be done twice, as asking for something; before one that changes something, have {@link
 * HeldStates} keep it.
 *
 * <p>Two of these in one app have a secret each.
 */
public final class SealedStates implements StateStrategy {
  private static final String CIPHER = "AES/GCM/NoPadding";
  private static final int IV = 12;
  private static final int TAG = 16;
  private static final int BLOCK = 256;
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

  private final SecureRandom random = new SecureRandom();
  private final SecretKeySpec key;
  private final Expiry expiry;

  /**
   * @param secret 32 bytes, the same for all servers of an app
   * @param time how long a token is good, or null for ever
   */
  public SealedStates(byte[] secret, Duration time) {
    if (secret.length != 32) {
      throw new IllegalArgumentException("The secret of workflow states must be 32 bytes");
    }
    this.key = new SecretKeySpec(secret, "AES");
    this.expiry = new Expiry(time);
  }

  /** @param secret 64 hexadecimal digits, as {@code openssl rand -hex 32} makes them */
  public SealedStates(String secret, Duration time) {
    this(bytes(secret), time);
  }

  private static byte[] bytes(String secret) {
    try {
      return HexFormat.of().parseHex(secret);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "The secret of workflow states must be 64 hexadecimal digits: openssl rand -hex 32");
    }
  }

  @Override
  public String keep(StoredState state, long expiresAt, String token) {
    Map<String, Object> value = new LinkedHashMap<>();
    value.put("s", state.toMap());
    value.put("e", over(expiresAt));
    byte[] json = AtJson.write(value).getBytes(StandardCharsets.UTF_8);
    // (the length of a token does not tell what is in it: JSON may end with spaces)
    byte[] text = Arrays.copyOf(json, (json.length / BLOCK + 1) * BLOCK);
    Arrays.fill(text, json.length, text.length, (byte) ' ');
    byte[] iv = new byte[IV];
    random.nextBytes(iv);
    try {
      Cipher cipher = Cipher.getInstance(CIPHER);
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG * 8, iv));
      byte[] sealed = cipher.doFinal(text);
      // (the tag before the text, as the TypeScript library has it)
      int length = sealed.length - TAG;
      ByteBuffer out = ByteBuffer.allocate(IV + sealed.length);
      out.put(iv).put(sealed, length, TAG).put(sealed, 0, length);
      return ENCODER.encodeToString(out.array());
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public boolean once() {
    return false;
  }

  @Override
  public long over(long expiresAt) {
    return expiry.over(expiresAt);
  }

  @Override
  public Kept look(String token) {
    try {
      byte[] all = Base64.getUrlDecoder().decode(token);
      if (all.length < IV + TAG) {
        return null;
      }
      Cipher cipher = Cipher.getInstance(CIPHER);
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG * 8, all, 0, IV));
      byte[] text = Arrays.copyOf(all, all.length - IV);
      System.arraycopy(all, IV + TAG, text, 0, text.length - TAG);
      System.arraycopy(all, IV, text, text.length - TAG, TAG);
      Map<?, ?> value =
          (Map<?, ?>) AtJson.parse(new String(cipher.doFinal(text), StandardCharsets.UTF_8));
      long expiresAt = ((Number) value.get("e")).longValue();
      StoredState state = StoredState.of(value.get("s"));
      return state == null || expiresAt > 0 && System.currentTimeMillis() > expiresAt
          ? null
          : new Kept(state, Math.max(0, expiresAt));
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      // (not one of ours, or changed)
      return null;
    }
  }

  @Override
  public Kept take(String token) {
    return look(token);
  }
}
