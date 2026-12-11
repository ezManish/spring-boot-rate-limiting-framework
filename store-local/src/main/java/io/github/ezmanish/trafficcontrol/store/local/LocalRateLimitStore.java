package io.github.ezmanish.trafficcontrol.store.local;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.RemovalCause;
import com.github.benmanes.caffeine.cache.Scheduler;
import io.github.ezmanish.trafficcontrol.core.algorithm.AlgorithmState;
import io.github.ezmanish.trafficcontrol.core.algorithm.EvaluationResult;
import io.github.ezmanish.trafficcontrol.core.algorithm.RateLimitAlgorithm;
import io.github.ezmanish.trafficcontrol.core.algorithm.RateLimitAlgorithmRegistry;
import io.github.ezmanish.trafficcontrol.core.api.ConcurrencyRule;
import io.github.ezmanish.trafficcontrol.core.api.RateRule;
import io.github.ezmanish.trafficcontrol.core.spi.Clock;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitStore;
import io.github.ezmanish.trafficcontrol.core.spi.StoreResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * In-memory thread-safe implementation of RateLimitStore backed by Caffeine. Provides atomic,
 * all-or-nothing multi-rule evaluation and local concurrency tracking.
 */
public class LocalRateLimitStore implements RateLimitStore {

  private static final int STRIPE_COUNT = 256;
  private final ReentrantLock[] locks = new ReentrantLock[STRIPE_COUNT];

  private final Cache<String, StateEntry> stateCache;
  private final Cache<String, Map<String, Long>> concurrencyPermits;
  private final Semaphore leaseKeys;
  private final long idleTtlMs;

  private record StateEntry(AlgorithmState state, long ttlNanos) {}

  private final RateLimitAlgorithmRegistry algorithmRegistry;
  private final Clock clock;

  public LocalRateLimitStore(
      long maxKeys, Duration idleTtl, RateLimitAlgorithmRegistry registry, Clock clock) {
    for (int i = 0; i < STRIPE_COUNT; i++) {
      locks[i] = new ReentrantLock();
    }
    this.clock = clock != null ? clock : Clock.system();
    this.idleTtlMs = idleTtl != null ? idleTtl.toMillis() : TimeUnit.HOURS.toMillis(1);
    this.stateCache =
        Caffeine.newBuilder()
            .maximumSize(maxKeys > 0 ? maxKeys : 100_000)
            .ticker(() -> TimeUnit.MILLISECONDS.toNanos(this.clock.nowMillis()))
            .expireAfter(
                new Expiry<String, StateEntry>() {
                  public long expireAfterCreate(String key, StateEntry value, long now) {
                    return value.ttlNanos();
                  }

                  public long expireAfterUpdate(
                      String key, StateEntry value, long now, long current) {
                    return value.ttlNanos();
                  }

                  public long expireAfterRead(
                      String key, StateEntry value, long now, long current) {
                    return current;
                  }
                })
            .build();
    this.leaseKeys =
        new Semaphore((int) Math.min(Integer.MAX_VALUE, maxKeys > 0 ? maxKeys : 100000));
    this.concurrencyPermits =
        Caffeine.newBuilder()
            .ticker(() -> TimeUnit.MILLISECONDS.toNanos(this.clock.nowMillis()))
            .expireAfter(
                new Expiry<String, Map<String, Long>>() {
                  public long expireAfterCreate(String key, Map<String, Long> leases, long time) {
                    return TimeUnit.MILLISECONDS.toNanos(
                        Math.max(
                            1,
                            Collections.max(leases.values())
                                - LocalRateLimitStore.this.clock.nowMillis()));
                  }

                  public long expireAfterUpdate(
                      String key, Map<String, Long> leases, long time, long duration) {
                    return expireAfterCreate(key, leases, time);
                  }

                  public long expireAfterRead(
                      String key, Map<String, Long> leases, long time, long duration) {
                    return duration;
                  }
                })
            .executor(Runnable::run)
            .removalListener(
                (key, value, cause) -> {
                  if (cause != RemovalCause.REPLACED) leaseKeys.release();
                })
            .scheduler(Scheduler.systemScheduler())
            .build();
    this.algorithmRegistry = registry != null ? registry : new RateLimitAlgorithmRegistry();
  }

  public LocalRateLimitStore() {
    this(100_000, Duration.ofMinutes(10), new RateLimitAlgorithmRegistry(), Clock.system());
  }

  public LocalRateLimitStore(Clock clock) {
    this(100_000, Duration.ofMinutes(10), new RateLimitAlgorithmRegistry(), clock);
  }

  @Override
  public StoreResult tryConsume(
      String clientKey,
      String policyName,
      List<RateRule> rules,
      long cost,
      ConcurrencyRule concurrency,
      String eventId) {

    Objects.requireNonNull(clientKey, "Client key cannot be null");
    Objects.requireNonNull(policyName, "Policy name cannot be null");
    if (rules == null) {
      rules = List.of();
    }

    ReentrantLock lock = lockFor(clientKey, policyName);
    lock.lock();
    try {
      long nowMs = clock.nowMillis();
      boolean hasConc = concurrency != null && concurrency.max() > 0;

      // Fast path for the common single-rule case without concurrency tracking
      if (!hasConc && rules.size() == 1) {
        return evaluateSingleRule(clientKey, policyName, rules.get(0), cost, nowMs);
      }

      // 1. Check Concurrency Rule if configured
      String concKey = null;
      Map<String, Long> active = null;
      if (hasConc) {
        concKey = clientKey + ":" + policyName + ":conc";
        active = concurrencyPermits.getIfPresent(concKey);
        if (active != null) active.values().removeIf(expiry -> expiry <= nowMs);
      }

      // 2. Evaluate all rate rules tentatively
      List<EvaluationResult> results = new ArrayList<>(rules.size());
      List<String> stateKeys = new ArrayList<>(rules.size());

      boolean allAllowed = true;
      for (RateRule rule : rules) {
        String stateKey = clientKey + ":" + policyName + ":" + rule.id();
        stateKeys.add(stateKey);

        StateEntry entry = stateCache.getIfPresent(stateKey);
        AlgorithmState currentState = entry == null ? null : entry.state();
        RateLimitAlgorithm algo = algorithmRegistry.get(rule.algorithm());
        EvaluationResult eval = algo.evaluate(nowMs, rule, cost, currentState);
        results.add(eval);

        if (!eval.allowed()) {
          allAllowed = false;
        }
      }

      // 3. Commit only if all rules passed
      if (allAllowed) {
        if (hasConc && active != null && active.size() >= concurrency.max()) {
          long earliest = Collections.min(active.values());
          return new StoreResult(
              false, 0, 2, 0, concurrency.max(), earliest, earliest - nowMs, null);
        }
        if (hasConc && active == null) {
          if (!leaseKeys.tryAcquire()) {
            concurrencyPermits.cleanUp();
            if (!leaseKeys.tryAcquire())
              throw new IllegalStateException("Local concurrency identity capacity reached");
          }
          active = new HashMap<>();
        }
        // Commit states to cache
        for (int i = 0; i < rules.size(); i++) {
          persistRuleState(stateKeys.get(i), rules.get(i), results.get(i), nowMs);
        }

        // Acquire concurrency permit
        String permitId = null;
        if (hasConc) {
          permitId = eventId != null ? eventId : java.util.UUID.randomUUID().toString();
          active.put(permitId, nowMs + concurrency.leaseTtl().toMillis());
          concurrencyPermits.put(concKey, active);
        }

        // Identify binding rule on allow: lowest remaining / limit ratio (earliest on tie)
        int bindingIndex = 1;
        long bindingRemaining = 0;
        long bindingLimit = 0;
        long bindingResetAt = nowMs;

        if (!rules.isEmpty()) {
          double minRatio = Double.MAX_VALUE;
          for (int i = 0; i < rules.size(); i++) {
            EvaluationResult eval = results.get(i);
            double ratio = eval.limit() > 0 ? (double) eval.remaining() / eval.limit() : 0.0;
            if (ratio < minRatio) {
              minRatio = ratio;
              bindingIndex = i + 1;
              bindingRemaining = eval.remaining();
              bindingLimit = eval.limit();
              bindingResetAt = eval.resetAtMs();
            }
          }
        }

        if (rules.isEmpty() && concurrency != null) {
          long concRemaining = Math.max(0L, concurrency.max() - active.size());
          return StoreResult.allow(
              0,
              concRemaining,
              concurrency.max(),
              nowMs + concurrency.leaseTtl().toMillis(),
              permitId);
        }
        return StoreResult.allow(
            bindingIndex, bindingRemaining, bindingLimit, bindingResetAt, permitId);
      } else {
        // Denied: write NOTHING! Find binding rule: failing rule with largest retryAfterMs
        int bindingIndex = 1;
        long maxRetryAfter = -1;
        long bindingRemaining = 0;
        long bindingLimit = 0;
        long bindingResetAt = nowMs;

        for (int i = 0; i < rules.size(); i++) {
          EvaluationResult eval = results.get(i);
          if (!eval.allowed() && eval.retryAfterMs() > maxRetryAfter) {
            maxRetryAfter = eval.retryAfterMs();
            bindingIndex = i + 1;
            bindingRemaining = eval.remaining();
            bindingLimit = eval.limit();
            bindingResetAt = eval.resetAtMs();
          }
        }

        return StoreResult.denyRate(
            bindingIndex, bindingRemaining, bindingLimit, bindingResetAt, maxRetryAfter);
      }
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void release(String clientKey, String policyName, String permitId) {
    if (clientKey == null || policyName == null || permitId == null) {
      return;
    }
    String concKey = clientKey + ":" + policyName + ":conc";
    var lock = lockFor(clientKey, policyName);
    lock.lock();
    try {
      var permits = concurrencyPermits.getIfPresent(concKey);
      if (permits != null) {
        permits.remove(permitId);
        if (permits.isEmpty()) concurrencyPermits.invalidate(concKey);
      }
    } finally {
      lock.unlock();
    }
  }

  @Override
  public boolean renew(String clientKey, String policyName, String permitId, long ttlMillis) {
    var lock = lockFor(clientKey, policyName);
    lock.lock();
    try {
      var active = concurrencyPermits.getIfPresent(clientKey + ":" + policyName + ":conc");
      long now = clock.nowMillis();
      if (active == null || active.getOrDefault(permitId, Long.MIN_VALUE) <= now) return false;
      active.put(permitId, now + ttlMillis);
      concurrencyPermits.put(clientKey + ":" + policyName + ":conc", active);
      return true;
    } finally {
      lock.unlock();
    }
  }

  public long keyCount() {
    return stateCache.estimatedSize();
  }

  public void clear() {
    stateCache.invalidateAll();
    concurrencyPermits.invalidateAll();
  }

  private StoreResult evaluateSingleRule(
      String clientKey, String policyName, RateRule rule, long cost, long nowMs) {
    String stateKey = clientKey + ":" + policyName + ":" + rule.id();
    StateEntry entry = stateCache.getIfPresent(stateKey);
    AlgorithmState currentState = entry == null ? null : entry.state();
    EvaluationResult eval =
        algorithmRegistry.get(rule.algorithm()).evaluate(nowMs, rule, cost, currentState);
    if (eval.allowed()) {
      persistRuleState(stateKey, rule, eval, nowMs);
      return StoreResult.allow(1, eval.remaining(), eval.limit(), eval.resetAtMs(), null);
    }
    return StoreResult.denyRate(
        1, eval.remaining(), eval.limit(), eval.resetAtMs(), eval.retryAfterMs());
  }

  private void persistRuleState(String stateKey, RateRule rule, EvaluationResult eval, long nowMs) {
    if (eval.newState() != null) {
      long ttl =
          Math.max(
              idleTtlMs,
              Math.max(eval.resetAtMs() - nowMs, Math.multiplyExact(2, rule.window().toMillis())));
      stateCache.put(stateKey, new StateEntry(eval.newState(), TimeUnit.MILLISECONDS.toNanos(ttl)));
    }
  }

  private ReentrantLock lockFor(String clientKey, String policyName) {
    int hash = 31 * clientKey.hashCode() + policyName.hashCode();
    int stripe = (hash & 0x7FFFFFFF) % STRIPE_COUNT;
    return locks[stripe];
  }
}
