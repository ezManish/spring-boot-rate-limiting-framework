package io.github.ezmanish.trafficcontrol.metrics;

import io.github.ezmanish.trafficcontrol.core.api.Decision;
import io.github.ezmanish.trafficcontrol.core.api.RequestContext;
import io.github.ezmanish.trafficcontrol.core.spi.DecisionListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Structured JSON logging for rate limit decisions (docs/11 §2, TC-083). Always uses client key
 * hashes and never outputs raw PII or user identity (TC-084).
 */
public class DecisionLoggerListener implements DecisionListener {

  private static final Logger log = LoggerFactory.getLogger(DecisionLoggerListener.class);

  @Override
  public void onDecision(Decision decision, RequestContext context) {
    if (decision == null) {
      return;
    }

    boolean info = !decision.allowed() || decision.degraded();
    if (info ? !log.isInfoEnabled() : !log.isDebugEnabled()) return;

    String policy = decision.policyName() != null ? decision.policyName() : "unknown";
    String outcome = decision.allowed() ? "allow" : "reject";
    String rule = decision.ruleId() != null ? decision.ruleId() : "none";
    String keyHash =
        context != null && context.clientKey() != null ? context.clientKey() : "unknown";
    long remaining = decision.remaining();
    long retryAfterMs = decision.retryAfter() != null ? decision.retryAfter().toMillis() : 0L;
    boolean degraded = decision.degraded();

    String json =
        String.format(
            java.util.Locale.ROOT,
            "{\"event\":\"rate_limit\",\"policy\":\"%s\",\"outcome\":\"%s\",\"rule\":\"%s\","
                + "\"key_hash\":\"%s\",\"remaining\":%d,\"retry_after_ms\":%d,\"degraded\":%s}",
            escapeJson(policy),
            escapeJson(outcome),
            escapeJson(rule),
            escapeJson(keyHash),
            remaining,
            retryAfterMs,
            degraded);

    if (info) {
      log.info(json);
    } else {
      log.debug(json);
    }
  }

  private static String escapeJson(String value) {
    StringBuilder sb = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '"' -> sb.append("\\\"");
        case '\\' -> sb.append("\\\\");
        case '\b' -> sb.append("\\b");
        case '\f' -> sb.append("\\f");
        case '\n' -> sb.append("\\n");
        case '\r' -> sb.append("\\r");
        case '\t' -> sb.append("\\t");
        default -> {
          if (c < 0x20) {
            sb.append(String.format("\\u%04x", (int) c));
          } else {
            sb.append(c);
          }
        }
      }
    }
    return sb.toString();
  }
}
