package io.github.ezmanish.trafficcontrol.spring.web.response;

import io.github.ezmanish.trafficcontrol.core.api.Decision;
import io.github.ezmanish.trafficcontrol.core.spi.Clock;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.HeadersConfig;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Locale;
import java.util.Objects;

/** Emits standard rate limit headers according to the configured style (LEGACY, IETF, BOTH). */
public class RateLimitHeaderWriter {

  private final Clock clock;

  public RateLimitHeaderWriter() {
    this(Clock.system());
  }

  public RateLimitHeaderWriter(Clock clock) {
    this.clock = Objects.requireNonNull(clock, "Clock cannot be null");
  }

  public void writeHeaders(
      HttpServletResponse response, Decision decision, HeadersConfig headersConfig) {
    if (headersConfig == null || !headersConfig.isEnabled()) {
      return;
    }

    // RFC / Spec: Not sent when the decision is degraded (fail-open or store-unavailable)
    // or when an unmatched plan-only policy bypassed evaluation without an active rule.
    if (decision.degraded() || (decision.limit() <= 0 && decision.ruleId() == null)) {
      return;
    }

    String style =
        headersConfig.getStyle() != null
            ? headersConfig.getStyle().toUpperCase(Locale.ROOT)
            : "LEGACY";

    String limit = Long.toString(decision.limit());
    String remaining = Long.toString(Math.max(0, decision.remaining()));
    long resetMillis = decision.resetAt().toEpochMilli();

    if ("LEGACY".equals(style) || "BOTH".equals(style)) {
      response.setHeader("X-RateLimit-Limit", limit);
      response.setHeader("X-RateLimit-Remaining", remaining);
      response.setHeader("X-RateLimit-Reset", Long.toString((resetMillis + 999) / 1000));
    }

    if ("IETF".equals(style) || "BOTH".equals(style)) {
      response.setHeader("RateLimit-Limit", limit);
      response.setHeader("RateLimit-Remaining", remaining);
      long resetDeltaSeconds = Math.max(0, (resetMillis - clock.nowMillis() + 999) / 1000);
      response.setHeader("RateLimit-Reset", String.valueOf(resetDeltaSeconds));
    }
  }
}
