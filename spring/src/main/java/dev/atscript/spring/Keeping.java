package dev.atscript.spring;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.function.Consumer;
import org.springframework.http.HttpHeaders;

/** Tells a client with an answer whether it may keep the rows in it, and whom they are for. */
final class Keeping implements Consumer<String> {
  static final String ROWS = "Atscript-Offline";
  static final String OWNER = "Atscript-Offline-Owner";

  private final OfflineOwner owner;
  private String rows;

  Keeping(OfflineOwner owner) {
    this.owner = owner;
  }

  /** {@code rows}: {@code "seen"} or {@code "all"}, or null when nothing may be kept. */
  @Override
  public void accept(String rows) {
    this.rows = rows;
  }

  /** The headers of an answer with rows. */
  void rows(HttpHeaders headers) {
    if (rows != null) {
      headers.set(ROWS, rows);
      owner(headers, owner);
    }
  }

  static void owner(HttpHeaders headers, OfflineOwner owner) {
    String name = owner == null ? null : owner.current();
    if (name != null && !name.isEmpty()) {
      headers.set(OWNER, hash(name));
    }
  }

  /** The same on every server, and nothing that somebody can read. */
  private static String hash(String owner) {
    try {
      byte[] all =
          MessageDigest.getInstance("SHA-256")
              .digest(("atscript-offline:" + owner).getBytes(StandardCharsets.UTF_8));
      return Base64.getUrlEncoder().encodeToString(all).substring(0, 22);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
