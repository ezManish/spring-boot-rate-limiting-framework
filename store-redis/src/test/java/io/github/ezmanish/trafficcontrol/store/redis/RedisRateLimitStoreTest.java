package io.github.ezmanish.trafficcontrol.store.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import io.github.ezmanish.trafficcontrol.core.api.Algorithm;
import io.github.ezmanish.trafficcontrol.core.api.ConcurrencyRule;
import io.github.ezmanish.trafficcontrol.core.api.RateRule;
import io.github.ezmanish.trafficcontrol.core.spi.StoreResult;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RedisRateLimitStoreTest {

  @Mock private RedisCommands<String, String> commands;

  @Mock private RedisScriptManager scriptManager;

  private CircuitBreaker circuitBreaker;
  private RedisRateLimitStore store;

  @BeforeEach
  void setUp() {
    circuitBreaker = new CircuitBreaker(2, Duration.ofSeconds(5));
    store = new RedisRateLimitStore(commands, scriptManager, circuitBreaker);
  }

  @Test
  void scriptArgumentsUseUniqueIdsOnlyWhenNeeded() {
    var bucket = RateRule.of("b", Algorithm.TOKEN_BUCKET, 5, Duration.ofSeconds(1));
    var logRule = RateRule.of("l", Algorithm.SLIDING_WINDOW_LOG, 5, Duration.ofSeconds(1));
    when(scriptManager.evalDecide(eq(commands), any(), any()))
        .thenReturn(List.of(1L, 1L, 0L, 4L, 5L, 1000L, 0L, 0L));
    store.tryConsume("client", "api", List.of(bucket), 1, null, "");
    store.tryConsume("client", "api", List.of(bucket, logRule), 1, null, null);
    store.tryConsume("client", "api", List.of(bucket, logRule), 1, null, "");
    store.tryConsume("client", "api", List.of(bucket), 1, ConcurrencyRule.of(2), "permit");
    var capture = org.mockito.ArgumentCaptor.forClass(String[].class);
    verify(scriptManager, times(4)).evalDecide(eq(commands), any(), capture.capture());
    var calls = capture.getAllValues();
    assertThat(calls.get(0)).containsExactly("1", "1", "0", "1", "-", "1", "5", "1000", "5", "0");
    assertThat(calls.get(1)[4]).isNotBlank().isNotEqualTo("-").isNotEqualTo(calls.get(2)[4]);
    assertThat(calls.get(2)[4]).isNotBlank().isNotEqualTo("-");
    assertThat(calls.get(3))
        .containsExactly(
            "1", "1", "1", "1", "permit", "1", "5", "1000", "5", "0", "2", "30000", "40000");
  }

  @Test
  @DisplayName("TC-020: Allowed decision maps 8 integers from Lua script into StoreResult")
  void testAllowedDecisionMapping() {
    RateRule rule = new RateRule("r1", Algorithm.TOKEN_BUCKET, 10, Duration.ofSeconds(1), 10);
    // Lua return: [allowed, binding_rule, reason, remaining, limit, reset_at_ms, retry_after_ms,
    // now_ms]
    when(scriptManager.evalDecide(eq(commands), any(), any()))
        .thenReturn(List.of(1L, 1L, 0L, 9L, 10L, 1760000001000L, 0L, 1760000000000L));

    StoreResult result = store.tryConsume("userHash", "api", List.of(rule), 1, null, "evt-1");

    assertThat(result.allowed()).isTrue();
    assertThat(result.bindingRuleIndex()).isEqualTo(1);
    assertThat(result.remaining()).isEqualTo(9);
    assertThat(result.limit()).isEqualTo(10);
    assertThat(result.resetAtMs()).isEqualTo(1760000001000L);
    assertThat(result.retryAfterMs()).isEqualTo(0);
  }

  @Test
  @DisplayName("TC-030: Denied rate rule maps to StoreResult with reason 1")
  void testDeniedRateRuleMapping() {
    RateRule rule = new RateRule("r1", Algorithm.TOKEN_BUCKET, 10, Duration.ofSeconds(1), 10);
    when(scriptManager.evalDecide(eq(commands), any(), any()))
        .thenReturn(List.of(0L, 1L, 1L, 0L, 10L, 1760000001000L, 200L, 1760000000000L));

    StoreResult result = store.tryConsume("userHash", "api", List.of(rule), 1, null, "evt-1");

    assertThat(result.allowed()).isFalse();
    assertThat(result.reason()).isEqualTo(1);
    assertThat(result.retryAfterMs()).isEqualTo(200);
  }

  @Test
  @DisplayName("TC-050: Denied concurrency maps to StoreResult with reason 2")
  void testDeniedConcurrencyMapping() {
    ConcurrencyRule conc = new ConcurrencyRule(2, Duration.ZERO, Duration.ofSeconds(30));
    when(scriptManager.evalDecide(eq(commands), any(), any()))
        .thenReturn(List.of(0L, 0L, 2L, 0L, 2L, 1760000005000L, 5000L, 1760000000000L));

    StoreResult result = store.tryConsume("userHash", "api", List.of(), 1, conc, "evt-1");

    assertThat(result.allowed()).isFalse();
    assertThat(result.reason()).isEqualTo(2);
    assertThat(result.bindingRuleIndex()).isEqualTo(0);
    assertThat(result.retryAfterMs()).isEqualTo(5000);
  }

  @Test
  @DisplayName(
      "TC-061 & TC-062: Circuit breaker open immediately throws RedisStoreUnavailableException")
  void testCircuitBreakerOpenThrows() {
    // Trigger 2 failures to open breaker
    when(scriptManager.evalDecide(eq(commands), any(), any()))
        .thenThrow(new RuntimeException("Redis connection timed out"));

    RateRule rule = new RateRule("r1", Algorithm.TOKEN_BUCKET, 10, Duration.ofSeconds(1), 10);

    assertThatThrownBy(() -> store.tryConsume("userHash", "api", List.of(rule), 1, null, "evt-1"))
        .isInstanceOf(RedisStoreUnavailableException.class);

    assertThatThrownBy(() -> store.tryConsume("userHash", "api", List.of(rule), 1, null, "evt-1"))
        .isInstanceOf(RedisStoreUnavailableException.class);

    assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

    // 3rd request fails fast without calling Redis
    assertThatThrownBy(() -> store.tryConsume("userHash", "api", List.of(rule), 1, null, "evt-1"))
        .isInstanceOf(RedisStoreUnavailableException.class)
        .hasMessageContaining("circuit breaker is open");

    verify(scriptManager, times(2)).evalDecide(any(), any(), any());
  }

  @Test
  @DisplayName("TC-051: release executes ZREM on concurrency key")
  void testReleaseExecutesZrem() {
    store.release("userHash", "api", "permit-123");
    verify(commands).zrem("tc:tc:{userHash}:api:conc", "permit-123");
  }

  @Test
  @DisplayName("TC-052: Concurrency permit ID is generated and returned when eventId is null")
  void testConcurrencyPermitIdGeneratedWhenNull() {
    ConcurrencyRule conc = new ConcurrencyRule(5, Duration.ZERO, Duration.ofSeconds(30));
    when(scriptManager.evalDecide(eq(commands), any(), any()))
        .thenReturn(List.of(1L, 0L, 0L, 0L, 5L, 1760000030000L, 0L, 1760000000000L));

    StoreResult result = store.tryConsume("userHash", "api", List.of(), 1, conc, null);

    assertThat(result.allowed()).isTrue();
    assertThat(result.permitId()).isNotNull();
    assertThat(result.permitId()).isNotBlank();
  }

  @Test
  @DisplayName("TC-053: Concurrency permit ID preserves caller provided eventId")
  void testConcurrencyPermitIdPreservesEventId() {
    ConcurrencyRule conc = new ConcurrencyRule(5, Duration.ZERO, Duration.ofSeconds(30));
    when(scriptManager.evalDecide(eq(commands), any(), any()))
        .thenReturn(List.of(1L, 0L, 0L, 0L, 5L, 1760000030000L, 0L, 1760000000000L));

    StoreResult result = store.tryConsume("userHash", "api", List.of(), 1, conc, "custom-evt-999");

    assertThat(result.allowed()).isTrue();
    assertThat(result.permitId()).isEqualTo("custom-evt-999");
  }

  @Test
  @DisplayName("Zero rules and no concurrency skips Lua eval to avoid keyless Cluster calls")
  void testZeroRulesSkipsRedisEval() {
    StoreResult result = store.tryConsume("userHash", "api", List.of(), 1, null, "evt-empty");

    assertThat(result.allowed()).isTrue();
    assertThat(result.limit()).isZero();
    verifyNoInteractions(scriptManager);
  }

  @Test
  @DisplayName("Deterministic script/slot errors do not trip the circuit breaker")
  void testDeterministicScriptErrorDoesNotTripBreaker() {
    RateRule rule = new RateRule("r1", Algorithm.TOKEN_BUCKET, 10, Duration.ofSeconds(1), 10);
    when(scriptManager.evalDecide(eq(commands), any(), any()))
        .thenThrow(new RedisCommandExecutionException("ERR TC_ERR_ARGS invalid base arguments"));

    for (int i = 0; i < 4; i++) {
      assertThatThrownBy(() -> store.tryConsume("userHash", "api", List.of(rule), 1, null, "e"))
          .isInstanceOf(RedisStoreUnavailableException.class);
    }

    assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
  }

  @Test
  @DisplayName("Namespace containing braces is rejected")
  void testNamespaceRejectsBraces() {
    assertThatThrownBy(
            () -> new RedisRateLimitStore(commands, scriptManager, circuitBreaker, "bad{ns}"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void deterministicErrorsResolveProbeWithoutOpeningBreaker() {
    var breaker = new CircuitBreaker(1, Duration.ZERO);
    var redis = new RedisRateLimitStore(commands, scriptManager, breaker);
    breaker.recordFailure();
    when(scriptManager.evalDecide(any(), any(), any()))
        .thenThrow(new RedisCommandExecutionException("TC_ERR_VERSION"));
    assertThatThrownBy(() -> redis.tryConsume("u", "p", List.of(), 1, ConcurrencyRule.of(1), "id"))
        .isInstanceOf(RedisStoreUnavailableException.class);
    assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    when(scriptManager.evalLeaseExtend(any(), any(), any()))
        .thenThrow(new RedisCommandExecutionException("TC_ERR_ARGS"));
    assertThat(redis.renew("u", "p", "id", 1000)).isFalse();
    assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
  }

  @Test
  void directStoreCallsRejectNonpositiveCost() {
    for (long cost : new long[] {0, -1}) {
      org.assertj.core.api.Assertions.assertThatIllegalArgumentException()
          .isThrownBy(
              () ->
                  store.tryConsume(
                      "u", "p", List.of(RateRule.of(1, Duration.ofSeconds(1))), cost, null, "evt"));
    }
  }
}
