package io.github.ezmanish.trafficcontrol.store.local;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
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
  private final LeaseRegistry leases;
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
    this.leases = new LeaseRegistry(maxKeys > 0 ? maxKeys : 100_000);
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
    if (cost <= 0) throw new IllegalArgumentException("Cost must be positive");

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
        concKey = identity(clientKey, policyName);
        active = leases.active(concKey, nowMs);
      }

      // 2. Evaluate all rate rules tentatively
      List<EvaluationResult> results = new ArrayList<>(rules.size());
      List<String> stateKeys = new ArrayList<>(rules.size());

      boolean allAllowed = true;
      for (RateRule rule : rules) {
        String stateKey = ruleKey(clientKey, policyName, rule);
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
        if (hasConc && active.size() >= concurrency.max()) {
          long earliest = Collections.min(active.values());
          return new StoreResult(
              false, 0, 2, 0, concurrency.max(), earliest, earliest - nowMs, null);
        }
        String permitId = null;
        if (hasConc) {
          permitId = eventId != null ? eventId : java.util.UUID.randomUUID().toString();
          active.put(permitId, nowMs + concurrency.leaseTtl().toMillis());
          leases.save(concKey, active, nowMs);
        }
        // Commit states to cache
        for (int i = 0; i < rules.size(); i++) {
          persistRuleState(stateKeys.get(i), rules.get(i), results.get(i), nowMs);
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
    String concKey = identity(clientKey, policyName);
    var lock = lockFor(clientKey, policyName);
    lock.lock();
    try {
      long now = clock.nowMillis();
      var permits = leases.active(concKey, now);
      if (permits.remove(permitId) != null) leases.save(concKey, permits, now);
    } finally {
      lock.unlock();
    }
  }

  @Override
  public boolean renew(String clientKey, String policyName, String permitId, long ttlMillis) {
    var lock = lockFor(clientKey, policyName);
    lock.lock();
    try {
      String key = identity(clientKey, policyName);
      long now = clock.nowMillis();
      var active = leases.active(key, now);
      if (ttlMillis <= 0 || active.getOrDefault(permitId, Long.MIN_VALUE) <= now) return false;
      active.put(permitId, now + ttlMillis);
      leases.save(key, active, now);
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
    leases.clear();
  }

  private StoreResult evaluateSingleRule(
      String clientKey, String policyName, RateRule rule, long cost, long nowMs) {
    String stateKey = ruleKey(clientKey, policyName, rule);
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

  // Client keys and standalone policy names may themselves contain separators.
  private static String ruleKey(String clientKey, String policyName, RateRule rule) {
    // Build the length-prefixed key in one concatenation, without a temporary identity string.
    return clientKey.length()
        + ":"
        + clientKey
        + policyName.length()
        + ":"
        + policyName
        + ":"
        + rule.algorithm()
        + ":"
        + rule.id();
  }

  private static String identity(String clientKey, String policyName) {
    return clientKey.length() + ":" + clientKey + policyName.length() + ":" + policyName;
  }

  private ReentrantLock lockFor(String clientKey, String policyName) {
    int hash = 31 * clientKey.hashCode() + policyName.hashCode();
    int stripe = (hash & 0x7FFFFFFF) % STRIPE_COUNT;
    return locks[stripe];
  }

  // Stripe locks serialize changes per identity. Keep one ordered deadline per identity
  // so capacity is reclaimed at the exact lease deadline, independent of cache maintenance.
  private static final class LeaseRegistry {
    private record Deadline(long expires, String key) {}

    private final long capacity;
    private final Map<String, Map<String, Long>> byKey = new HashMap<>();
    private final java.util.TreeSet<Deadline> deadlines =
        new java.util.TreeSet<>(
            java.util.Comparator.comparingLong(Deadline::expires).thenComparing(Deadline::key));

    LeaseRegistry(long capacity) {
      this.capacity = capacity;
    }

    synchronized Map<String, Long> active(String key, long now) {
      var result = new HashMap<>(byKey.getOrDefault(key, Map.of()));
      result.values().removeIf(expiry -> expiry <= now);
      return result;
    }

    synchronized void save(String key, Map<String, Long> permits, long now) {
      while (!deadlines.isEmpty() && deadlines.first().expires() <= now) {
        byKey.remove(deadlines.pollFirst().key());
      }
      var previous = byKey.remove(key);
      if (previous != null) deadlines.remove(new Deadline(Collections.max(previous.values()), key));
      if (permits.isEmpty()) return;
      if (byKey.size() >= capacity)
        throw new IllegalStateException("Local concurrency identity capacity reached");
      byKey.put(key, permits);
      deadlines.add(new Deadline(Collections.max(permits.values()), key));
    }

    synchronized void clear() {
      deadlines.clear();
      byKey.clear();
    }
  }
}
