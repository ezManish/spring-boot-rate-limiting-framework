package io.github.ezmanish.trafficcontrol.store.redis;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

/**
 * Formats Redis keys with cluster hash tags ({clientHash}) ensuring all keys for a client-policy
 * pair map to the identical Redis Cluster hash slot, preventing CROSSSLOT errors.
 */
public final class RedisKeyFormatter {

  private static final String PREFIX = "tc";

  private RedisKeyFormatter() {}

  /** Builds key for a rate limit rule: tc:{<clientHash>}:<policyName>:<ruleId> */
  public static String formatRuleKey(String clientHash, String policyName, String ruleId) {
    Objects.requireNonNull(clientHash, "clientHash cannot be null");
    Objects.requireNonNull(policyName, "policyName cannot be null");
    Objects.requireNonNull(ruleId, "ruleId cannot be null");
    return PREFIX + ":{" + safeHashTag(clientHash) + "}:" + policyName + ":" + ruleId;
  }

  /** Builds key for concurrency permit tracking: tc:{<clientHash>}:<policyName>:conc */
  public static String formatConcurrencyKey(String clientHash, String policyName) {
    Objects.requireNonNull(clientHash, "clientHash cannot be null");
    Objects.requireNonNull(policyName, "policyName cannot be null");
    return PREFIX + ":{" + safeHashTag(clientHash) + "}:" + policyName + ":conc";
  }

  /**
   * Ensures a caller-supplied key cannot break Redis Cluster hash-tag boundaries if it is empty or
   * contains braces; pre-hashed hex keys pass through unchanged.
   */
  public static String safeHashTag(String rawTag) {
    if (!rawTag.isEmpty() && rawTag.indexOf('{') < 0 && rawTag.indexOf('}') < 0) {
      return rawTag;
    }
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] digest = md.digest(rawTag.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder(16);
      for (int i = 0; i < 8; i++) {
        String b = Integer.toHexString(0xff & digest[i]);
        if (b.length() == 1) {
          hex.append('0');
        }
        hex.append(b);
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
