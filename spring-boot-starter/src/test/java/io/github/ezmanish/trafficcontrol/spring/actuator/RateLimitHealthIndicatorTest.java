package io.github.ezmanish.trafficcontrol.spring.actuator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.ezmanish.trafficcontrol.core.api.FailMode;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitStore;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.PolicyConfig;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.RuleConfig;
import io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyRegistry;
import io.github.ezmanish.trafficcontrol.store.redis.CircuitBreaker;
import io.github.ezmanish.trafficcontrol.store.redis.RedisRateLimitStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

class RateLimitHealthIndicatorTest {

  private TrafficControlProperties properties;
  private PolicyRegistry policyRegistry;
  private RateLimitHealthIndicator healthIndicator;

  @BeforeEach
  void setUp() {
    properties = new TrafficControlProperties();
    properties.setStore("local");
    policyRegistry = new PolicyRegistry(properties);
  }

  @Test
  @DisplayName("Health is UP for local store with active policy version")
  void testLocalStoreHealthUp() {
    RateLimitStore localStore = mock(RateLimitStore.class);
    healthIndicator = new RateLimitHealthIndicator(properties, policyRegistry, localStore);

    Health health = healthIndicator.health();

    assertThat(health.getStatus()).isEqualTo(Status.UP);
    assertThat(health.getDetails()).containsEntry("store", "local");
    assertThat(health.getDetails()).containsEntry("policyVersion", 1L);
  }

  @Test
  @DisplayName("Health is UP (degraded) when Redis breaker is OPEN and all policies are FAIL_OPEN")
  void testRedisStoreHealthUpDegradedWhenBreakerOpenAndFailOpen() {
    properties.setStore("redis");
    properties.setFailMode(FailMode.FAIL_OPEN);
    policyRegistry = new PolicyRegistry(properties);
    RedisRateLimitStore redisStore = mock(RedisRateLimitStore.class);
    CircuitBreaker breaker = mock(CircuitBreaker.class);
    when(breaker.getState()).thenReturn(CircuitBreaker.State.OPEN);
    when(redisStore.getCircuitBreaker()).thenReturn(breaker);

    healthIndicator = new RateLimitHealthIndicator(properties, policyRegistry, redisStore);

    Health health = healthIndicator.health();

    assertThat(health.getStatus()).isEqualTo(Status.UP);
    assertThat(health.getDetails()).containsEntry("circuitBreaker", "OPEN");
    assertThat(health.getDetails()).containsEntry("degraded", true);
    assertThat(health.getDetails().get("reason").toString()).contains("FAIL_OPEN");
  }

  @Test
  @DisplayName("Health is DOWN when Redis store circuit breaker is OPEN and FAIL_CLOSED is active")
  void testRedisStoreHealthDownWhenBreakerOpenAndFailClosed() {
    properties.setStore("redis");
    PolicyConfig loginPolicy = new PolicyConfig();
    loginPolicy.setFailMode(FailMode.FAIL_CLOSED);
    RuleConfig r = new RuleConfig();
    r.setRequests(5);
    r.setWindow("1m");
    loginPolicy.setRules(List.of(r));
    properties.setPolicies(Map.of("login", loginPolicy));
    policyRegistry = new PolicyRegistry(properties);

    RedisRateLimitStore redisStore = mock(RedisRateLimitStore.class);
    CircuitBreaker breaker = mock(CircuitBreaker.class);
    when(breaker.getState()).thenReturn(CircuitBreaker.State.OPEN);
    when(redisStore.getCircuitBreaker()).thenReturn(breaker);

    healthIndicator = new RateLimitHealthIndicator(properties, policyRegistry, redisStore);

    Health health = healthIndicator.health();

    assertThat(health.getStatus()).isEqualTo(Status.DOWN);
    assertThat(health.getDetails()).containsEntry("circuitBreaker", "OPEN");
    assertThat(health.getDetails().get("reason").toString()).contains("circuit breaker is OPEN");
  }
}
