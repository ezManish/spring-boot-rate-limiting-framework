package io.github.ezmanish.trafficcontrol.metrics;

import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignals;
import io.github.ezmanish.trafficcontrol.core.api.Decision;
import io.github.ezmanish.trafficcontrol.core.api.RequestContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Micrometer metrics collector for the TrafficControl rate limiting framework (docs/11). Strictly
 * forbids PII (user, IP, identity) in metric tags to avoid cardinality explosion (TC-084).
 */
public class TrafficControlMetrics {

  private static final Logger log = LoggerFactory.getLogger(TrafficControlMetrics.class);

  private final MeterRegistry registry;
  private final ConcurrentMap<String, Counter> requestCounters = new ConcurrentHashMap<>();
  private final ConcurrentMap<String, Counter> degradedCounters = new ConcurrentHashMap<>();
  private final ConcurrentMap<String, Timer> latencyTimers = new ConcurrentHashMap<>();
  private final ConcurrentMap<String, AtomicReference<Double>> adaptiveFactors =
      new ConcurrentHashMap<>();

  private record SignalKey(String policy, String name) {}

  private final ConcurrentMap<SignalKey, AtomicReference<Double>> adaptiveSignals =
      new ConcurrentHashMap<>();
  private final ConcurrentMap<String, Counter> adaptiveDecreases = new ConcurrentHashMap<>();
  private final ConcurrentMap<String, Counter> adaptiveIncreases = new ConcurrentHashMap<>();
  private final ConcurrentMap<String, Counter> adaptiveSignalErrors = new ConcurrentHashMap<>();
  private final AtomicLong activePolicyVersion = new AtomicLong(1L);

  public TrafficControlMetrics(MeterRegistry registry) {
    this(registry, null);
  }

  public TrafficControlMetrics(
      MeterRegistry registry, java.util.function.LongSupplier liveVersion) {
    this.registry = Objects.requireNonNull(registry, "MeterRegistry cannot be null");
    io.micrometer.core.instrument.Gauge.builder(
            "trafficcontrol.policy.version",
            liveVersion == null
                ? (java.util.function.LongSupplier) activePolicyVersion::get
                : liveVersion,
            java.util.function.LongSupplier::getAsLong)
        .strongReference(true)
        .register(registry);
  }

  public void recordDecision(Decision decision, RequestContext context, long latencyNanos) {
    if (decision == null) {
      return;
    }

    String policy = decision.policyName() != null ? decision.policyName() : "unknown";
    String outcome = decision.allowed() ? "allow" : "reject";
    String rule = decision.ruleId() != null ? decision.ruleId() : "none";
    String degraded = String.valueOf(decision.degraded());

    // 1. trafficcontrol.requests counter (TC-080)
    String counterKey = policy + ":" + outcome + ":" + rule + ":" + degraded;
    requestCounters
        .computeIfAbsent(
            counterKey,
            k ->
                Counter.builder("trafficcontrol.requests")
                    .description("Rate limit decisions")
                    .tags(
                        Tags.of(
                            Tag.of("policy", policy),
                            Tag.of("outcome", outcome),
                            Tag.of("rule", rule),
                            Tag.of("degraded", degraded)))
                    .register(registry))
        .increment();

    // 2. trafficcontrol.degraded counter (TC-082)
    if (decision.degraded()) {
      String mode = decision.allowed() ? "fail_open" : "fail_closed";
      String degradedKey = policy + ":" + mode;
      degradedCounters
          .computeIfAbsent(
              degradedKey,
              k ->
                  Counter.builder("trafficcontrol.degraded")
                      .description("Degraded decisions when store is unavailable")
                      .tags(Tags.of(Tag.of("policy", policy), Tag.of("mode", mode)))
                      .register(registry))
          .increment();
    }

    // 3. trafficcontrol.decision.latency timer (TC-081)
    if (latencyNanos > 0) {
      latencyTimers
          .computeIfAbsent(
              policy,
              k ->
                  Timer.builder("trafficcontrol.decision.latency")
                      .description("Rate limit decision evaluation latency")
                      .tag("policy", policy)
                      .publishPercentileHistogram()
                      .register(registry))
          .record(latencyNanos, TimeUnit.NANOSECONDS);
    }
  }

  public void registerCircuitBreakerGauge(
      String store, java.util.function.Supplier<Number> stateSupplier) {
    io.micrometer.core.instrument.Gauge.builder(
            "trafficcontrol.breaker.state", stateSupplier, s -> s.get().doubleValue())
        .tag("store", store)
        .strongReference(true)
        .register(registry);
  }

  public void updatePolicyVersion(long version) {
    activePolicyVersion.set(version);
  }

  public void recordAdaptiveSample(String policy, AdaptiveSignals signals, double multiplier) {
    String safePolicy = policy != null ? policy : "unknown";
    adaptiveFactors
        .computeIfAbsent(
            safePolicy,
            p -> {
              var ref = new AtomicReference<>(multiplier);
              Gauge.builder("trafficcontrol.adaptive.factor", ref, AtomicReference::get)
                  .tag("policy", p)
                  .strongReference(true)
                  .register(registry);
              return ref;
            })
        .set(multiplier);

    if (signals != null) {
      updateSignalGauge(safePolicy, "cpu", signals.cpu());
      updateSignalGauge(safePolicy, "inflight_ratio", signals.inflightRatio());
      updateSignalGauge(safePolicy, "p95_ms", signals.p95Ms());
      updateSignalGauge(safePolicy, "err5xx", signals.err5xx());
    }
  }

  public void recordAdaptiveMultiplierChange(
      String policy, double previousMultiplier, double newMultiplier, String trigger) {
    String safePolicy = policy != null ? policy : "unknown";
    if (newMultiplier < previousMultiplier) {
      adaptiveDecreases
          .computeIfAbsent(
              safePolicy,
              p ->
                  Counter.builder("trafficcontrol.adaptive.decreases")
                      .description("Adaptive rate multiplier decreases")
                      .tag("policy", p)
                      .register(registry))
          .increment();
    } else if (newMultiplier > previousMultiplier) {
      adaptiveIncreases
          .computeIfAbsent(
              safePolicy,
              p ->
                  Counter.builder("trafficcontrol.adaptive.increases")
                      .description("Adaptive rate multiplier increases")
                      .tag("policy", p)
                      .register(registry))
          .increment();
    }
    log.info(
        "Adaptive multiplier changed for policy '{}': {} -> {} (trigger={})",
        safePolicy,
        previousMultiplier,
        newMultiplier,
        trigger != null ? trigger : "unknown");
  }

  public void recordAdaptiveSignalError(String reason) {
    String safeReason = reason != null && !reason.isBlank() ? reason : "unknown";
    adaptiveSignalErrors
        .computeIfAbsent(
            safeReason,
            r ->
                Counter.builder("trafficcontrol.adaptive.signal_errors")
                    .description("Invalid or missing adaptive telemetry signals")
                    .tag("signal", r)
                    .register(registry))
        .increment();
  }

  private void updateSignalGauge(String policy, String name, double value) {
    adaptiveSignals
        .computeIfAbsent(
            new SignalKey(policy, name),
            key -> {
              var ref = new AtomicReference<>(value);
              Gauge.builder("trafficcontrol.adaptive.signal", ref, AtomicReference::get)
                  .tag("policy", key.policy())
                  .tag("name", key.name())
                  .strongReference(true)
                  .register(registry);
              return ref;
            })
        .set(value);
  }

  public MeterRegistry getRegistry() {
    return registry;
  }
}
