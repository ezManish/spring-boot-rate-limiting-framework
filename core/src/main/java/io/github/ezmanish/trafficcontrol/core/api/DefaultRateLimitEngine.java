package io.github.ezmanish.trafficcontrol.core.api;

import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveController;
import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveEventListener;
import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignalProvider;
import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignals;
import io.github.ezmanish.trafficcontrol.core.spi.Clock;
import io.github.ezmanish.trafficcontrol.core.spi.DecisionListener;
import io.github.ezmanish.trafficcontrol.core.spi.FailureStrategy;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitStore;
import io.github.ezmanish.trafficcontrol.core.spi.StoreResult;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** Default implementation of RateLimitEngine. */
public class DefaultRateLimitEngine implements RateLimitEngine {

  private final AdaptiveSignalProvider signalProvider;

  // A freeze pins the current factor. Only the controller's tuning defines its identity.
  private record AdaptiveKey(String name, double minimum, Duration target) {
    AdaptiveKey(Policy p) {
      this(p.name(), p.adaptive().minMultiplier(), p.adaptive().targetP95());
    }
  }

  private final Map<AdaptiveKey, AdaptiveState> activeStates = new HashMap<>();
  // Standalone callers can supply arbitrary policies without a registry lifecycle.
  private static final int MAX_UNMANAGED_STATES = 4096;
  private final LinkedHashMap<AdaptiveKey, AdaptiveState> unmanagedStates =
      new LinkedHashMap<>(16, 0.75f, true);

  /** Reconcile named adaptive controllers with the current snapshot, including removals. */
  public void synchronizeAdaptivePolicies(Collection<Policy> policies) {
    if (!globalAdaptiveEnabled || signalProvider == null) return;
    synchronized (activeStates) {
      var next = new HashMap<AdaptiveKey, AdaptiveState>();
      for (Policy policy : policies) {
        if (!policy.adaptive().enabled()) continue;
        var key = new AdaptiveKey(policy);
        var state = activeStates.get(key);
        next.put(key, state != null ? state : new AdaptiveState(policy.adaptive()));
        unmanagedStates.remove(key);
      }
      activeStates.clear();
      activeStates.putAll(next);
    }
  }

  private AdaptiveState adaptiveState(Policy policy) {
    var key = new AdaptiveKey(policy);
    synchronized (activeStates) {
      var active = activeStates.get(key);
      if (active != null) return active;
      var state = unmanagedStates.computeIfAbsent(key, k -> new AdaptiveState(policy.adaptive()));
      if (unmanagedStates.size() > MAX_UNMANAGED_STATES) unmanagedStates.pollFirstEntry();
      return state;
    }
  }

  private static final class AdaptiveState {
    final AdaptiveController controller;
    long nextSample = Long.MIN_VALUE;

    AdaptiveState(AdaptiveConfig config) {
      controller =
          new AdaptiveController(config.minMultiplier(), config.targetP95().toMillis(), true);
    }
  }

  private final RateLimitStore store;
  private final Clock clock;
  private final FailureStrategy failureStrategy;
  private final List<DecisionListener> decisionListeners;
  private final boolean globalAdaptiveEnabled;
  private final List<AdaptiveEventListener> adaptiveListeners;

  public DefaultRateLimitEngine(
      RateLimitStore store,
      Clock clock,
      FailureStrategy failureStrategy,
      List<DecisionListener> decisionListeners) {
    this(store, clock, failureStrategy, decisionListeners, null);
  }

  public DefaultRateLimitEngine(
      RateLimitStore store,
      Clock clock,
      FailureStrategy failureStrategy,
      List<DecisionListener> decisionListeners,
      AdaptiveSignalProvider signalProvider) {
    this(store, clock, failureStrategy, decisionListeners, signalProvider, true, List.of());
  }

  public DefaultRateLimitEngine(
      RateLimitStore store,
      Clock clock,
      FailureStrategy failureStrategy,
      List<DecisionListener> decisionListeners,
      AdaptiveSignalProvider signalProvider,
      boolean globalAdaptiveEnabled,
      List<AdaptiveEventListener> adaptiveListeners) {
    this.signalProvider = signalProvider;
    this.store = Objects.requireNonNull(store, "RateLimitStore cannot be null");
    this.clock = clock != null ? clock : Clock.system();
    this.failureStrategy =
        failureStrategy != null ? failureStrategy : FailureStrategy.defaultStrategy();
    this.decisionListeners = decisionListeners != null ? List.copyOf(decisionListeners) : List.of();
    this.globalAdaptiveEnabled = globalAdaptiveEnabled;
    this.adaptiveListeners = adaptiveListeners != null ? List.copyOf(adaptiveListeners) : List.of();
  }

  public DefaultRateLimitEngine(RateLimitStore store) {
    this(store, Clock.system(), FailureStrategy.defaultStrategy(), List.of());
  }

  @Override
  public Decision evaluate(RequestContext ctx, Policy policy) {
    Objects.requireNonNull(ctx, "RequestContext cannot be null");
    Objects.requireNonNull(policy, "Policy cannot be null");

    long start = System.nanoTime();
    List<RateRule> effectiveRules = adapt(policy, resolveRules(ctx, policy));
    boolean hasConc = policy.concurrency() != null && policy.concurrency().max() > 0;

    Decision decision;
    if (!policy.plans().isEmpty() && effectiveRules.isEmpty() && !hasConc) {
      // Plan-only policy with no matching plan and no fallback rule: bypass store cleanly.
      decision = Decision.allow(0, 0, Instant.EPOCH, policy.name(), null, null);
    } else {
      String eventId = needsEventId(policy, effectiveRules) ? UUID.randomUUID().toString() : "";
      try {
        long waitNanos =
            policy.concurrency() == null ? 0 : policy.concurrency().waitDuration().toNanos();
        long deadline = System.nanoTime() + waitNanos;
        long backoff = 5;
        StoreResult result;
        while (true) {
          result =
              store.tryConsume(
                  ctx.clientKey(),
                  policy.name(),
                  effectiveRules,
                  ctx.cost(),
                  policy.concurrency(),
                  eventId);
          long left = deadline - System.nanoTime();
          if (result.reason() != 2 || left <= 0 || Thread.currentThread().isInterrupted()) break;
          LockSupport.parkNanos(Math.min(left, TimeUnit.MILLISECONDS.toNanos(backoff)));
          if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted()) break;
          backoff = Math.min(50, backoff * 2);
        }

        decision = mapStoreResult(result, policy, effectiveRules);
      } catch (Exception t) {
        if (t instanceof InterruptedException) Thread.currentThread().interrupt();
        decision = failureStrategy.onStoreFailure(policy, ctx, t);
      }
    }

    long elapsed = System.nanoTime() - start;
    for (DecisionListener listener : decisionListeners) {
      try {
        listener.onDecision(decision, ctx, elapsed);
      } catch (Throwable ignored) {
        // Decision listeners must never fail request processing
      }
    }

    return decision;
  }

  private static boolean needsEventId(Policy policy, List<RateRule> rules) {
    if (policy.concurrency() != null && policy.concurrency().max() > 0) {
      return true;
    }
    for (int i = 0, size = rules.size(); i < size; i++) {
      if (rules.get(i).algorithm() == Algorithm.SLIDING_WINDOW_LOG) {
        return true;
      }
    }
    return false;
  }

  private List<RateRule> adapt(Policy policy, List<RateRule> rules) {
    if (!globalAdaptiveEnabled || !policy.adaptive().enabled()) return rules;
    if (signalProvider == null)
      throw new IllegalStateException("Adaptive policy requires an AdaptiveSignalProvider");
    AdaptiveState state = adaptiveState(policy);
    synchronized (state) {
      state.controller.setFrozen(policy.adaptive().freeze());
      long now = clock.nowMillis();
      if (now >= state.nextSample) {
        state.nextSample = now + 5000;
        AdaptiveSignals signals = null;
        boolean providerFailed = false;
        try {
          signals = signalProvider.sample(policy.name());
        } catch (RuntimeException missing) {
          providerFailed = true;
        }
        var outcome = state.controller.evaluateIntervalAndDescribe(signals, now);
        notifyAdaptiveListeners(policy.name(), signals, outcome, providerFailed);
      }
      if (state.controller.getMultiplier() == 1) return rules;
      return rules.stream()
          .map(
              r -> {
                long requests = state.controller.scaleRequests(r.requests());
                long burst = state.controller.scaleBurst(r.burst());
                // Rounding the scaled rate down can increase the GCRA emission interval.
                if (r.algorithm() == Algorithm.GCRA) {
                  long intervalUs = Math.ceilDiv(r.window().toMillis() * 1000, requests);
                  burst = Math.min(burst, RateRule.MAX_PRODUCT / intervalUs);
                }
                return new RateRule(r.id(), r.algorithm(), requests, r.window(), burst);
              })
          .toList();
    }
  }

  private void notifyAdaptiveListeners(
      String policyName,
      AdaptiveSignals signals,
      AdaptiveController.IntervalResult outcome,
      boolean providerFailed) {
    if (adaptiveListeners.isEmpty()) {
      return;
    }
    for (AdaptiveEventListener listener : adaptiveListeners) {
      try {
        if (outcome.signalError()) {
          listener.onSignalError(
              policyName, providerFailed ? "provider_exception" : outcome.trigger());
        } else if (signals != null) {
          listener.onSample(policyName, signals, outcome.newMultiplier());
        }
        if (Double.compare(outcome.previousMultiplier(), outcome.newMultiplier()) != 0) {
          listener.onMultiplierChange(
              policyName, outcome.previousMultiplier(), outcome.newMultiplier(), outcome.trigger());
        }
      } catch (Throwable ignored) {
        // Telemetry listeners must never fail request admission
      }
    }
  }

  private List<RateRule> resolveRules(RequestContext ctx, Policy policy) {
    if (ctx.plan() != null && policy.plans().containsKey(ctx.plan())) {
      PlanOverride override = policy.plans().get(ctx.plan());
      if (override != null && !override.rules().isEmpty()) {
        return override.rules();
      }
    }
    return policy.rules();
  }

  private Decision mapStoreResult(StoreResult result, Policy policy, List<RateRule> rules) {
    String ruleId = null;
    if (result.bindingRuleIndex() > 0 && result.bindingRuleIndex() <= rules.size()) {
      ruleId = rules.get(result.bindingRuleIndex() - 1).id();
    } else if (result.reason() == 2
        || (rules.isEmpty() && policy.concurrency() != null && policy.concurrency().max() > 0)) {
      ruleId = "concurrency";
    }

    Instant resetAt =
        result.resetAtMs() > 0 ? Instant.ofEpochMilli(result.resetAtMs()) : Instant.EPOCH;

    Duration retryAfter =
        result.retryAfterMs() > 0 ? Duration.ofMillis(result.retryAfterMs()) : Duration.ZERO;

    if (result.allowed()) {
      return Decision.allow(
          result.limit(), result.remaining(), resetAt, policy.name(), ruleId, result.permitId());
    } else {
      return Decision.reject(
          result.limit(), result.remaining(), resetAt, retryAfter, policy.name(), ruleId);
    }
  }
}
