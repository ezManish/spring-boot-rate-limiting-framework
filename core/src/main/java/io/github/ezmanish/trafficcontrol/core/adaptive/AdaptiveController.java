package io.github.ezmanish.trafficcontrol.core.adaptive;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Local AIMD Adaptive Rate Limiting Controller matching docs/21_ADAPTIVE_SPECIFICATION.md. Scales
 * rate limits dynamically based on CPU, concurrency in-flight ratio, p95 latency, and 5xx errors.
 */
public class AdaptiveController {

  private final double minMultiplier;
  private final double targetP95Ms;
  private final AtomicBoolean enabled = new AtomicBoolean(true);
  private final AtomicBoolean frozen = new AtomicBoolean(false);

  private double multiplier = 1.0;
  private int consecutiveOverloaded = 0;
  private int consecutiveHealthy = 0;
  private long cooldownUntilMs = 0L;

  public AdaptiveController(double minMultiplier, double targetP95Ms, boolean enabled) {
    if (!Double.isFinite(minMultiplier))
      throw new IllegalArgumentException("minMultiplier must be finite");
    this.minMultiplier = Math.max(0.01, Math.min(1.0, minMultiplier));
    this.targetP95Ms = targetP95Ms > 0 ? targetP95Ms : 100.0;
    this.enabled.set(enabled);
  }

  public AdaptiveController(double targetP95Ms) {
    this(0.25, targetP95Ms, true);
  }

  public record IntervalResult(
      double previousMultiplier, double newMultiplier, String trigger, boolean signalError) {}

  /** Evaluates telemetry signals for the sampling interval (T = 5s). */
  public synchronized void evaluateInterval(AdaptiveSignals signals, long nowMs) {
    evaluateIntervalAndDescribe(signals, nowMs);
  }

  /** Evaluates telemetry signals and returns transition metadata for observability. */
  public synchronized IntervalResult evaluateIntervalAndDescribe(
      AdaptiveSignals signals, long nowMs) {
    double prev = multiplier;
    if (!enabled.get() || frozen.get()) {
      consecutiveOverloaded = 0;
      consecutiveHealthy = 0;
      return new IntervalResult(prev, prev, null, false);
    }
    if (signals == null) {
      consecutiveOverloaded = 0;
      consecutiveHealthy = 0;
      return new IntervalResult(prev, prev, "missing", true);
    }
    if (signals.hasInvalidSignals()) {
      consecutiveOverloaded = 0;
      consecutiveHealthy = 0;
      return new IntervalResult(prev, prev, "invalid", true);
    }

    // 1. Overload definition: any signal crosses critical threshold
    boolean cpuOver = signals.cpu() > 0.85;
    boolean inflightOver = signals.inflightRatio() > 0.80;
    boolean p95Over = signals.p95Ms() > targetP95Ms;
    boolean errOver = signals.err5xx() > 0.05;
    boolean isOverloaded = cpuOver || inflightOver || p95Over || errOver;

    // 2. Healthy definition: all signals strictly within healthy bounds
    boolean isHealthy =
        signals.cpu() < 0.70
            && signals.inflightRatio() < 0.60
            && signals.p95Ms() < 0.8 * targetP95Ms
            && signals.err5xx() < 0.01;

    String trigger = null;
    if (isOverloaded) {
      consecutiveOverloaded++;
      consecutiveHealthy = 0;

      // Multiplicative Decrease: 2 consecutive overloaded intervals + cooldown elapsed
      if (consecutiveOverloaded >= 2 && nowMs >= cooldownUntilMs) {
        multiplier = Math.max(minMultiplier, multiplier * 0.7);
        consecutiveOverloaded = 0;
        cooldownUntilMs = nowMs + 15_000L; // 15s cooldown
        if (p95Over) trigger = "p95_ms";
        else if (errOver) trigger = "err5xx";
        else if (cpuOver) trigger = "cpu";
        else if (inflightOver) trigger = "inflight_ratio";
      }
    } else if (isHealthy) {
      consecutiveHealthy++;
      consecutiveOverloaded = 0;

      // Additive Increase: 6 consecutive healthy intervals (30s)
      if (consecutiveHealthy >= 6) {
        multiplier = Math.min(1.0, multiplier + 0.05);
        consecutiveHealthy = 0;
        trigger = "healthy";
      }
    } else {
      // Neutral interval
      consecutiveOverloaded = 0;
      consecutiveHealthy = 0;
    }
    return new IntervalResult(prev, multiplier, trigger, false);
  }

  public long scaleRequests(long requests) {
    if (!enabled.get()) {
      return requests;
    }
    return Math.max(1L, (long) Math.floor(requests * getMultiplier()));
  }

  public long scaleBurst(long burst) {
    if (!enabled.get()) {
      return burst;
    }
    return Math.max(1L, (long) Math.floor(burst * getMultiplier()));
  }

  public synchronized double getMultiplier() {
    return multiplier;
  }

  public synchronized void setMultiplier(double m) {
    if (!Double.isFinite(m)) throw new IllegalArgumentException("Multiplier must be finite");
    this.multiplier = Math.max(minMultiplier, Math.min(1.0, m));
  }

  public boolean isEnabled() {
    return enabled.get();
  }

  public void setEnabled(boolean enabled) {
    this.enabled.set(enabled);
  }

  public boolean isFrozen() {
    return frozen.get();
  }

  public void setFrozen(boolean frozen) {
    this.frozen.set(frozen);
  }

  public double getMinMultiplier() {
    return minMultiplier;
  }

  public double getTargetP95Ms() {
    return targetP95Ms;
  }
}
