package io.github.ezmanish.trafficcontrol.core.api;

import java.time.Duration;
import java.util.Objects;

/**
 * A single rate rule within a policy.
 *
 * @param id unique identifier within the policy
 * @param algorithm algorithm to evaluate this rule
 * @param requests number of allowed requests/permits per window
 * @param window duration of the rate limit window
 * @param burst maximum burst capacity (for Token Bucket and GCRA; defaults to requests)
 */
public record RateRule(String id, Algorithm algorithm, long requests, Duration window, long burst) {

  public static final long MAX_PRODUCT = 4_000_000_000_000_000L;

  public static boolean exceedsProductBound(long quantity, long windowMillis) {
    return windowMillis > 0 && quantity > MAX_PRODUCT / windowMillis;
  }

  public static boolean exceedsGcraBound(long requests, long burst, long windowMs) {
    return requests > 0
        && windowMs > 0
        && windowMs <= Duration.ofDays(7).toMillis()
        && exceedsProductBound(burst, Math.ceilDiv(windowMs * 1000, requests));
  }

  public RateRule {
    Objects.requireNonNull(id, "Rule id cannot be null");
    Objects.requireNonNull(algorithm, "Algorithm cannot be null");
    Objects.requireNonNull(window, "Window cannot be null");
    if (window.compareTo(Duration.ofDays(7)) > 0)
      throw new IllegalArgumentException("Window exceeds seven days");
    if (window.isNegative() || window.isZero() || window.toMillis() < 1) {
      throw new IllegalArgumentException("Window must span at least one millisecond");
    }
    if (exceedsProductBound(requests, window.toMillis())
        || exceedsProductBound(burst, window.toMillis())) {
      throw new IllegalArgumentException("Rule quantity exceeds safe arithmetic bound for window");
    }
    if (algorithm == Algorithm.GCRA && exceedsGcraBound(requests, burst, window.toMillis()))
      throw new IllegalArgumentException("GCRA burst tolerance exceeds safe microsecond bound");
    if (algorithm == Algorithm.SLIDING_WINDOW_LOG && requests > 10_000)
      throw new IllegalArgumentException("Sliding window log exceeds 10000 entries");
    if (requests <= 0) {
      throw new IllegalArgumentException("Requests must be > 0, got: " + requests);
    }
    if (burst <= 0) {
      throw new IllegalArgumentException("Burst must be > 0, got: " + burst);
    }
  }

  public static RateRule of(String id, Algorithm algorithm, long requests, Duration window) {
    return new RateRule(id, algorithm, requests, window, requests);
  }

  public static RateRule of(long requests, Duration window) {
    return new RateRule("r1", Algorithm.TOKEN_BUCKET, requests, window, requests);
  }
}
