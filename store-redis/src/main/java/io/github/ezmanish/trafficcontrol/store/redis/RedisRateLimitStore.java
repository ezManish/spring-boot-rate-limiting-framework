package io.github.ezmanish.trafficcontrol.store.redis;

import io.github.ezmanish.trafficcontrol.core.api.Algorithm;
import io.github.ezmanish.trafficcontrol.core.api.ConcurrencyRule;
import io.github.ezmanish.trafficcontrol.core.api.RateRule;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitStore;
import io.github.ezmanish.trafficcontrol.core.spi.StoreResult;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.cluster.api.sync.RedisClusterCommands;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Distributed Redis implementation of RateLimitStore using atomic Lua scripting (tc_decide).
 * Guarantees all-or-nothing multi-rule atomicity across Redis Cluster nodes using hash tags.
 */
public class RedisRateLimitStore implements RateLimitStore {

  private static final Logger log = LoggerFactory.getLogger(RedisRateLimitStore.class);

  private final String namespace;
  private final RedisClusterCommands<String, String> commands;
  private final RedisScriptManager scriptManager;
  private final CircuitBreaker circuitBreaker;

  public RedisRateLimitStore(
      RedisCommands<String, String> commands,
      RedisScriptManager scriptManager,
      CircuitBreaker circuitBreaker) {
    this(commands, scriptManager, circuitBreaker, "tc");
  }

  public RedisRateLimitStore(
      RedisClusterCommands<String, String> commands,
      RedisScriptManager scriptManager,
      CircuitBreaker circuitBreaker,
      String namespace) {
    String effectiveNs = (namespace == null || namespace.isBlank()) ? "tc" : namespace;
    if (effectiveNs.indexOf('{') >= 0 || effectiveNs.indexOf('}') >= 0) {
      throw new IllegalArgumentException("Redis namespace must not contain '{' or '}' characters");
    }
    this.namespace = effectiveNs;
    this.commands = Objects.requireNonNull(commands, "RedisCommands cannot be null");
    this.scriptManager = scriptManager != null ? scriptManager : new RedisScriptManager();
    this.circuitBreaker = circuitBreaker != null ? circuitBreaker : new CircuitBreaker();
  }

  public RedisRateLimitStore(RedisCommands<String, String> commands) {
    this(commands, new RedisScriptManager(), new CircuitBreaker());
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

    List<RateRule> safeRules = rules != null ? rules : List.of();
    boolean hasConc = concurrency != null && concurrency.max() > 0;
    int n = safeRules.size();
    if (n == 0 && !hasConc) {
      return StoreResult.allow(0, 0L, 0L, 0L, null);
    }

    // Lua expects five fixed arguments, five per rule and three for an optional lease.
    String[] keys = new String[n + (hasConc ? 1 : 0)];
    String[] args = new String[5 + 5 * n + (hasConc ? 3 : 0)];
    args[0] = "1";
    args[1] = Integer.toString(n);
    args[2] = hasConc ? "1" : "0";
    args[3] = Long.toString(cost);
    boolean needsEventId = hasConc;
    int keyIndex = 0;
    int arg = 5;
    for (RateRule rule : safeRules) {
      keys[keyIndex++] =
          namespace
              + ":"
              + RedisKeyFormatter.formatRuleKey(
                  clientKey, policyName, "rule:" + rule.algorithm().name() + ":" + rule.id());
      needsEventId |= rule.algorithm() == Algorithm.SLIDING_WINDOW_LOG;
      args[arg++] = Integer.toString(toAlgoId(rule.algorithm()));
      args[arg++] = Long.toString(rule.requests());
      args[arg++] = Long.toString(rule.window().toMillis());
      args[arg++] = Long.toString(rule.burst());
      args[arg++] = "0"; // reserved
    }
    if (hasConc) {
      keys[n] = namespace + ":" + RedisKeyFormatter.formatConcurrencyKey(clientKey, policyName);
      long leaseTtlMs = concurrency.leaseTtl().toMillis();
      args[arg++] = Integer.toString(concurrency.max());
      args[arg++] = Long.toString(leaseTtlMs);
      args[arg] = Long.toString(leaseTtlMs + 10000);
    }
    // Lua requires a nonempty argument but only stores IDs for log entries and leases.
    String effectiveEventId = eventId;
    if (effectiveEventId == null || effectiveEventId.isBlank()) {
      effectiveEventId = needsEventId ? java.util.UUID.randomUUID().toString() : "-";
    }
    args[4] = effectiveEventId;

    long ticket = circuitBreaker.acquire();
    if (ticket == -1) {
      throw new RedisStoreUnavailableException(
          "Redis circuit breaker is open", circuitBreaker.getRemainingWaitMs());
    }

    try {
      List<Long> result = scriptManager.evalDecide(commands, keys, args);
      // Output format: [allowed, binding_rule, reason, remaining, limit, reset_at_ms,
      // retry_after_ms, now_ms]
      boolean allowed = result.get(0) == 1L;
      int bindingRuleIndex = result.get(1).intValue();
      int reason = result.get(2).intValue();
      long remaining = result.get(3);
      long limit = result.get(4);
      long resetAtMs = result.get(5);
      long retryAfterMs = result.get(6);
      String permitId = (allowed && hasConc) ? effectiveEventId : null;

      circuitBreaker.recordSuccess(ticket);
      return new StoreResult(
          allowed, bindingRuleIndex, reason, remaining, limit, resetAtMs, retryAfterMs, permitId);
    } catch (Exception t) {
      restoreInterrupt(t);
      if (isDeterministicScriptError(t)) {
        circuitBreaker.recordSuccess(ticket);
        log.error(
            "Redis script or slot contract error for key {} (not tripping circuit breaker): {}",
            clientKey,
            t.getMessage());
        throw new RedisStoreUnavailableException(
            "Redis script contract error: " + t.getMessage(), 0);
      }
      circuitBreaker.recordFailure(ticket);
      log.error(
          "Failed to execute rate limit decision script against Redis for key: {}", clientKey, t);
      throw new RedisStoreUnavailableException(
          "Redis store error: " + t.getMessage(), circuitBreaker.getRemainingWaitMs());
    }
  }

  @Override
  public void release(String clientKey, String policyName, String permitId) {
    if (permitId == null || permitId.isBlank()) {
      return;
    }
    try {
      String concKey =
          namespace + ":" + RedisKeyFormatter.formatConcurrencyKey(clientKey, policyName);
      commands.zrem(concKey, permitId);
    } catch (Exception t) {
      restoreInterrupt(t);
      // TC-055: Release failure is logged, permit will be reclaimed by lease TTL
      log.warn(
          "Failed to release concurrency permit in Redis (key={}, permit={}): {}",
          clientKey,
          permitId,
          t.getMessage());
    }
  }

  @Override
  public boolean renew(String clientKey, String policyName, String permitId, long ttlMillis) {
    if (permitId == null || permitId.isBlank() || ttlMillis <= 0) return false;
    long ticket = circuitBreaker.acquire();
    if (ticket == -1) {
      return false;
    }
    try {
      String key = namespace + ":" + RedisKeyFormatter.formatConcurrencyKey(clientKey, policyName);
      boolean extended =
          Long.valueOf(1)
              .equals(
                  scriptManager.evalLeaseExtend(
                      commands,
                      new String[] {key},
                      new String[] {permitId, Long.toString(ttlMillis)}));
      circuitBreaker.recordSuccess(ticket);
      return extended;
    } catch (Exception t) {
      restoreInterrupt(t);
      if (isDeterministicScriptError(t)) circuitBreaker.recordSuccess(ticket);
      else circuitBreaker.recordFailure(ticket);
      log.warn(
          "Failed to renew concurrency permit in Redis (key={}, permit={}): {}",
          clientKey,
          permitId,
          t.getMessage());
      return false;
    }
  }

  @Override
  public java.util.Optional<java.util.function.IntSupplier> breakerGauge() {
    return java.util.Optional.of(
        () ->
            switch (circuitBreaker.getState()) {
              case CLOSED -> 0;
              case HALF_OPEN -> 1;
              case OPEN -> 2;
            });
  }

  public CircuitBreaker getCircuitBreaker() {
    return circuitBreaker;
  }

  private static boolean isDeterministicScriptError(Throwable t) {
    if (!(t instanceof RedisCommandExecutionException) || t.getMessage() == null) {
      return false;
    }
    String msg = t.getMessage().toUpperCase(Locale.ROOT);
    return msg.contains("TC_ERR_ARGS")
        || msg.contains("TC_ERR_VERSION")
        || msg.contains("CROSSSLOT")
        || msg.startsWith("ERR USER_SCRIPT:")
        || msg.startsWith("ERR ERROR COMPILING SCRIPT");
  }

  private int toAlgoId(Algorithm algo) {
    if (algo == null) {
      return 1;
    }
    return switch (algo) {
      case TOKEN_BUCKET -> 1;
      case GCRA -> 2;
      case FIXED_WINDOW -> 3;
      case SLIDING_WINDOW_COUNTER -> 4;
      case SLIDING_WINDOW_LOG -> 5;
    };
  }

  private static void restoreInterrupt(Exception error) {
    if (error instanceof InterruptedException
        || error instanceof io.lettuce.core.RedisCommandInterruptedException
        || error.getCause() instanceof InterruptedException) Thread.currentThread().interrupt();
  }
}
