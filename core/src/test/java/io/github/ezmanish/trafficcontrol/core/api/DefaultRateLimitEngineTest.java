package io.github.ezmanish.trafficcontrol.core.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.ezmanish.trafficcontrol.core.spi.DecisionListener;
import io.github.ezmanish.trafficcontrol.core.spi.FakeClock;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitStore;
import io.github.ezmanish.trafficcontrol.core.spi.StoreResult;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DefaultRateLimitEngineTest {
  @Test
  void adaptiveSamplesReachTheAdmissionStore() {
    var store = mock(RateLimitStore.class);
    when(store.tryConsume(anyString(), anyString(), any(), anyLong(), any(), anyString()))
        .thenAnswer(
            call -> {
              List<RateRule> rules = call.getArgument(2);
              return StoreResult.allow(1, 0, rules.getFirst().requests(), 0, null);
            });
    var clock = new FakeClock();
    var engine =
        new DefaultRateLimitEngine(
            store,
            clock,
            null,
            List.of(),
            name ->
                new io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignals(1, 1, 1000, 0));
    var policy =
        Policy.builder("adaptive")
            .rules(List.of(RateRule.of(100, Duration.ofSeconds(1))))
            .adaptive(new AdaptiveConfig(true, 0.25, Duration.ofMillis(100)))
            .build();
    assertThat(engine.evaluate(RequestContext.of("u", "adaptive"), policy).limit()).isEqualTo(100);
    clock.advance(5000);
    assertThat(engine.evaluate(RequestContext.of("u", "adaptive"), policy).limit()).isEqualTo(70);
  }

  @Test
  void globalAdaptiveKillSwitchAndFreezeHaltAdaptiveScaling() {
    var store = mock(RateLimitStore.class);
    when(store.tryConsume(anyString(), anyString(), any(), anyLong(), any(), anyString()))
        .thenAnswer(
            call -> {
              List<RateRule> rules = call.getArgument(2);
              return StoreResult.allow(1, 0, rules.getFirst().requests(), 0, null);
            });
    var clock = new FakeClock();
    var overloadedSignals =
        (io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignalProvider)
            name ->
                new io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignals(
                    0.95, 0.90, 500, 0.1);

    // Global kill switch off -> never scales
    var disabledEngine =
        new DefaultRateLimitEngine(
            store, clock, null, List.of(), overloadedSignals, false, List.of());
    var policy =
        Policy.builder("adaptive-kill")
            .rules(List.of(RateRule.of(100, Duration.ofSeconds(1))))
            .adaptive(new AdaptiveConfig(true, 0.25, Duration.ofMillis(100), false))
            .build();
    disabledEngine.evaluate(RequestContext.of("u", "adaptive-kill"), policy);
    clock.advance(5000);
    assertThat(disabledEngine.evaluate(RequestContext.of("u", "adaptive-kill"), policy).limit())
        .isEqualTo(100);

    // Freeze enabled + listener notification verification
    var frozenPolicy =
        Policy.builder("adaptive-freeze")
            .rules(List.of(RateRule.of(100, Duration.ofSeconds(1))))
            .adaptive(new AdaptiveConfig(true, 0.25, Duration.ofMillis(100), true))
            .build();
    var listenerErrors = new java.util.concurrent.atomic.AtomicInteger();
    var badSignals =
        (io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignalProvider)
            name ->
                new io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignals(
                    Double.NaN, 0.0, 0.0, 0.0);
    var errEngine =
        new DefaultRateLimitEngine(
            store,
            clock,
            null,
            List.of(),
            badSignals,
            true,
            List.of(
                new io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveEventListener() {
                  @Override
                  public void onSignalError(String policyName, String reason) {
                    listenerErrors.incrementAndGet();
                  }
                }));
    errEngine.evaluate(RequestContext.of("u", "adaptive-kill"), policy);
    clock.advance(5000);
    assertThat(errEngine.evaluate(RequestContext.of("u", "adaptive-freeze"), frozenPolicy).limit())
        .isEqualTo(100);
    assertThat(listenerErrors.get()).isEqualTo(1);
  }

  @Test
  void waitingRetriesOnlyConcurrencyDenials() {
    var store = mock(RateLimitStore.class);
    when(store.tryConsume(anyString(), anyString(), any(), anyLong(), any(), anyString()))
        .thenReturn(StoreResult.denyConcurrency(1, 1, 100), StoreResult.allow(0, 0, 1, 0, "lease"));
    var policy =
        Policy.builder("wait")
            .concurrency(new ConcurrencyRule(1, Duration.ofSeconds(1), Duration.ofSeconds(30)))
            .build();
    assertThat(
            new DefaultRateLimitEngine(store)
                .evaluate(RequestContext.of("u", "wait"), policy)
                .permitId())
        .isEqualTo("lease");
  }

  @Test
  @DisplayName("Engine evaluates store and notifies decision listeners")
  void testEngineEvaluationAndListener() {
    RateLimitStore mockStore = mock(RateLimitStore.class);
    when(mockStore.tryConsume(anyString(), anyString(), any(), anyLong(), any(), anyString()))
        .thenReturn(StoreResult.allow(1, 4L, 5L, 2000L, null));

    AtomicBoolean listenerInvoked = new AtomicBoolean(false);
    DecisionListener listener =
        (decision, context) -> {
          listenerInvoked.set(true);
          assertThat(decision.allowed()).isTrue();
          assertThat(decision.remaining()).isEqualTo(4L);
        };

    RateRule rule = new RateRule("r1", Algorithm.TOKEN_BUCKET, 5, Duration.ofSeconds(1), 5);
    Policy policy = Policy.builder("test-policy").rules(List.of(rule)).build();

    DefaultRateLimitEngine engine =
        new DefaultRateLimitEngine(mockStore, new FakeClock(1000L), null, List.of(listener));

    RequestContext ctx = RequestContext.of("user-1", "test-policy");
    Decision decision = engine.evaluate(ctx, policy);

    assertThat(decision.allowed()).isTrue();
    assertThat(decision.remaining()).isEqualTo(4L);
    assertThat(decision.ruleId()).isEqualTo("r1");
    assertThat(listenerInvoked.get()).isTrue();
  }

  @Test
  @DisplayName("Engine respects plan overrides from RequestContext")
  void testPlanOverrideSelection() {
    RateLimitStore mockStore = mock(RateLimitStore.class);
    RateRule freeRule =
        new RateRule("free-rule", Algorithm.TOKEN_BUCKET, 10, Duration.ofMinutes(1), 10);
    RateRule proRule =
        new RateRule("pro-rule", Algorithm.TOKEN_BUCKET, 100, Duration.ofMinutes(1), 100);

    Policy policy =
        Policy.builder("tiered-policy")
            .rules(List.of(freeRule))
            .plans(Map.of("PRO", new PlanOverride(List.of(proRule))))
            .build();

    when(mockStore.tryConsume(
            eq("user-pro"), eq("tiered-policy"), eq(List.of(proRule)), eq(1L), any(), anyString()))
        .thenReturn(StoreResult.allow(1, 99L, 100L, 2000L, null));

    DefaultRateLimitEngine engine = new DefaultRateLimitEngine(mockStore);
    RequestContext proCtx = new RequestContext("user-pro", "tiered-policy", "PRO", 1L);

    Decision decision = engine.evaluate(proCtx, policy);
    assertThat(decision.allowed()).isTrue();
    assertThat(decision.ruleId()).isEqualTo("pro-rule");
  }

  @Test
  @DisplayName("Engine invokes FailureStrategy when store throws exception")
  void testFailureStrategyOnException() {
    RateLimitStore faultyStore = mock(RateLimitStore.class);
    when(faultyStore.tryConsume(any(), any(), any(), anyLong(), any(), any()))
        .thenThrow(new RuntimeException("Redis connection timed out"));

    Policy failOpenPolicy = Policy.builder("read-policy").failMode(FailMode.FAIL_OPEN).build();
    Policy failClosedPolicy = Policy.builder("login-policy").failMode(FailMode.FAIL_CLOSED).build();

    DefaultRateLimitEngine engine = new DefaultRateLimitEngine(faultyStore);

    Decision openDecision = engine.evaluate(RequestContext.of("u1", "read-policy"), failOpenPolicy);
    assertThat(openDecision.allowed()).isTrue();
    assertThat(openDecision.degraded()).isTrue();

    Decision closedDecision =
        engine.evaluate(RequestContext.of("u1", "login-policy"), failClosedPolicy);
    assertThat(closedDecision.allowed()).isFalse();
    assertThat(closedDecision.degraded()).isTrue();
    assertThat(closedDecision.retryAfter()).isEqualTo(Duration.ofSeconds(10));
  }

  @Test
  @DisplayName("Plan-only policy with no matching plan and no concurrency bypasses store cleanly")
  void planOnlyUnmatchedBypassesStoreCleanly() {
    RateLimitStore store = mock(RateLimitStore.class);
    RateRule proRule = RateRule.of(100, Duration.ofMinutes(1));
    Policy policy =
        Policy.builder("tiered").plans(Map.of("PRO", new PlanOverride(List.of(proRule)))).build();

    DefaultRateLimitEngine engine = new DefaultRateLimitEngine(store);
    Decision decision = engine.evaluate(RequestContext.of("u1", "tiered"), policy);

    assertThat(decision.allowed()).isTrue();
    assertThat(decision.degraded()).isFalse();
    assertThat(decision.limit()).isZero();
    assertThat(decision.ruleId()).isNull();
    verifyNoInteractions(store);
  }

  @Test
  @DisplayName("Pure concurrency policy sets ruleId to concurrency on allow")
  void pureConcurrencySetsRuleIdOnAllow() {
    RateLimitStore store = mock(RateLimitStore.class);
    when(store.tryConsume(anyString(), anyString(), any(), anyLong(), any(), anyString()))
        .thenReturn(StoreResult.allow(0, 2L, 3L, 5000L, "lease-1"));

    Policy policy = Policy.builder("conc").concurrency(ConcurrencyRule.of(3)).build();
    DefaultRateLimitEngine engine = new DefaultRateLimitEngine(store);

    Decision decision = engine.evaluate(RequestContext.of("u1", "conc"), policy);
    assertThat(decision.allowed()).isTrue();
    assertThat(decision.ruleId()).isEqualTo("concurrency");
    assertThat(decision.remaining()).isEqualTo(2L);
    assertThat(decision.limit()).isEqualTo(3L);
  }

  @Test
  void freezePreservesTheCurrentFactorAndRecoverySurvivesRecompilation() {
    var store = mock(RateLimitStore.class);
    when(store.tryConsume(anyString(), anyString(), any(), anyLong(), any(), anyString()))
        .thenAnswer(
            call -> {
              List<RateRule> rules = call.getArgument(2);
              return StoreResult.allow(1, 0, rules.getFirst().requests(), 0, null);
            });
    var clock = new FakeClock();
    var healthy = new java.util.concurrent.atomic.AtomicBoolean();
    var engine =
        new DefaultRateLimitEngine(
            store,
            clock,
            null,
            List.of(),
            name ->
                new io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignals(
                    healthy.get() ? 0.2 : 1, 0, 10, 0));
    var ctx = RequestContext.of("u", "busy");
    var policy = Policy.builder("busy").rules(List.of(RateRule.of(100, Duration.ofSeconds(1))));
    var tuning = new AdaptiveConfig(true, 0.25, Duration.ofMillis(100));
    var active = policy.adaptive(tuning).build();
    engine.synchronizeAdaptivePolicies(List.of(active));
    for (int i = 0; i < 15; i++) {
      clock.advance(5000);
      engine.evaluate(ctx, active);
    }
    assertThat(engine.evaluate(ctx, active).limit()).isEqualTo(25);
    var frozen =
        policy.adaptive(new AdaptiveConfig(true, 0.25, Duration.ofMillis(100), true)).build();
    engine.synchronizeAdaptivePolicies(List.of(frozen));
    healthy.set(true);
    for (int i = 0; i < 7; i++) {
      clock.advance(5000);
      assertThat(engine.evaluate(ctx, frozen).limit()).isEqualTo(25);
    }
    for (int i = 0; i < 90; i++) {
      clock.advance(5000);
      var rebuilt = policy.adaptive(tuning).build();
      engine.synchronizeAdaptivePolicies(List.of(rebuilt));
      engine.evaluate(ctx, rebuilt);
    }
    assertThat(engine.evaluate(ctx, active).limit()).isEqualTo(100);
  }
}
