package io.github.ezmanish.trafficcontrol.spring.web.resolver;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Hashes client identity strings to avoid leaking raw identifiers/PII into Redis keys or logs. */
public final class KeyHashUtil {

  // Only clone the untouched prototype. Never share digest state between requests.
  private static final MessageDigest PROTOTYPE = newDigest();

  private KeyHashUtil() {}

  private static MessageDigest newDigest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
    }
  }

  private static MessageDigest requestDigest() {
    try {
      return (MessageDigest) PROTOTYPE.clone();
    } catch (CloneNotSupportedException unsupported) {
      return newDigest();
    }
  }

  public static String hash(String rawKey) {
    if (rawKey == null) {
      return "anon";
    }
    byte[] digest = requestDigest().digest(rawKey.getBytes(StandardCharsets.UTF_8));
    return java.util.HexFormat.of().formatHex(digest, 0, 8);
  }
}
