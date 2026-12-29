package com.example.consumer;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ezmanish.trafficcontrol.core.api.Algorithm;
import io.github.ezmanish.trafficcontrol.core.api.RateLimitKey;
import io.github.ezmanish.trafficcontrol.core.api.RateRule;
import io.github.ezmanish.trafficcontrol.core.spi.PlanResolver;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitStore;
import io.github.ezmanish.trafficcontrol.spring.actuator.RateLimitHealthIndicator;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimit;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimitPolicy;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlAutoConfiguration;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.validation.InvalidConfigurationException;
import io.github.ezmanish.trafficcontrol.spring.validation.PolicyConfigValidator;
import io.github.ezmanish.trafficcontrol.spring.validation.ValidationResult;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(
    classes = {
      ConsumerApplication.class,
      ConsumerAuditTest.AuditEndpoints.class,
      TestSecurityConfig.PermitAll.class
    },
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "trafficcontrol.headers.style=BOTH",
      "trafficcontrol.trusted-proxies[0]=10.0.0.0/8",
      "trafficcontrol.policies.tb-policy.key=IP",
      "trafficcontrol.policies.tb-policy.algorithm=TOKEN_BUCKET",
      "trafficcontrol.policies.tb-policy.rules[0].id=r1",
      "trafficcontrol.policies.tb-policy.rules[0].requests=3",
      "trafficcontrol.policies.tb-policy.rules[0].window=1m",
      "trafficcontrol.policies.gcra-policy.key=IP",
      "trafficcontrol.policies.gcra-policy.algorithm=GCRA",
      "trafficcontrol.policies.gcra-policy.rules[0].id=r1",
      "trafficcontrol.policies.gcra-policy.rules[0].requests=3",
      "trafficcontrol.policies.gcra-policy.rules[0].window=1m",
      "trafficcontrol.policies.fw-policy.key=IP",
      "trafficcontrol.policies.fw-policy.algorithm=FIXED_WINDOW",
      "trafficcontrol.policies.fw-policy.rules[0].id=r1",
      "trafficcontrol.policies.fw-policy.rules[0].requests=3",
      "trafficcontrol.policies.fw-policy.rules[0].window=1m",
      "trafficcontrol.policies.swc-policy.key=IP",
      "trafficcontrol.policies.swc-policy.algorithm=SLIDING_WINDOW_COUNTER",
      "trafficcontrol.policies.swc-policy.rules[0].id=r1",
      "trafficcontrol.policies.swc-policy.rules[0].requests=3",
      "trafficcontrol.policies.swc-policy.rules[0].window=1m",
      "trafficcontrol.policies.swl-policy.key=IP",
      "trafficcontrol.policies.swl-policy.algorithm=SLIDING_WINDOW_LOG",
      "trafficcontrol.policies.swl-policy.rules[0].id=r1",
      "trafficcontrol.policies.swl-policy.rules[0].requests=3",
      "trafficcontrol.policies.swl-policy.rules[0].window=1m",
      "trafficcontrol.policies.conc-policy.key=IP",
      "trafficcontrol.policies.conc-policy.rules[0].id=rate",
      "trafficcontrol.policies.conc-policy.rules[0].requests=5",
      "trafficcontrol.policies.conc-policy.rules[0].window=1m",
      "trafficcontrol.policies.conc-policy.concurrency.max=2",
      "trafficcontrol.policies.conc-policy.concurrency.lease-ttl=5s",
      "trafficcontrol.policies.apikey-reject.key=API_KEY",
      "trafficcontrol.policies.apikey-reject.on-missing-key=REJECT",
      "trafficcontrol.policies.apikey-reject.rules[0].id=r1",
      "trafficcontrol.policies.apikey-reject.rules[0].requests=2",
      "trafficcontrol.policies.apikey-reject.rules[0].window=1m",
      "trafficcontrol.policies.path-only.key=GLOBAL",
      "trafficcontrol.policies.path-only.rules[0].id=r1",
      "trafficcontrol.policies.path-only.rules[0].requests=2",
      "trafficcontrol.policies.path-only.rules[0].window=1m",
      "trafficcontrol.rules[0].path=/audit/path-guarded",
      "trafficcontrol.rules[0].method=GET",
      "trafficcontrol.rules[0].policy=path-only",
      "trafficcontrol.policies.burst-stress.key=GLOBAL",
      "trafficcontrol.policies.burst-stress.rules[0].id=r1",
      "trafficcontrol.policies.burst-stress.rules[0].requests=10",
      "trafficcontrol.policies.burst-stress.rules[0].window=1m",
      "trafficcontrol.policies.burst-stress.concurrency.max=3",
      "trafficcontrol.policies.burst-stress.concurrency.lease-ttl=5s",
      "trafficcontrol.policies.metrics-only.key=IP",
      "trafficcontrol.policies.metrics-only.rules[0].id=r1",
      "trafficcontrol.policies.metrics-only.rules[0].requests=5",
      "trafficcontrol.policies.metrics-only.rules[0].window=1m",
      "trafficcontrol.policies.plan-only.key=IP",
      "trafficcontrol.policies.plan-only.plan-resolver=headerPlanResolver",
      "trafficcontrol.policies.plan-only.plans.pro.requests=1",
      "trafficcontrol.policies.plan-only.plans.pro.window=1m",
      "trafficcontrol.policies.pure-conc.key=IP",
      "trafficcontrol.policies.pure-conc.concurrency.max=2",
      "trafficcontrol.policies.pure-conc.concurrency.lease-ttl=5s"
    })
class ConsumerAuditTest {

    private static final String REDIS_NS =
        "audit-con-" + UUID.randomUUID().toString().substring(0, 8);

    @DynamicPropertySource
    static void isolateRedisNamespace(DynamicPropertyRegistry registry) {
        registry.add("trafficcontrol.redis.namespace", () -> REDIS_NS);
    }

    @Autowired TestRestTemplate rest;
    @Autowired MeterRegistry meterRegistry;

    static final AtomicInteger activeInFlight = new AtomicInteger(0);
    static final AtomicInteger maxObservedInFlight = new AtomicInteger(0);
    static volatile CountDownLatch holdLatch = new CountDownLatch(0);

    static volatile CountDownLatch burstEntered = new CountDownLatch(0);
    static volatile CountDownLatch releaseBurst = new CountDownLatch(0);

    @Configuration
    @RestController
    static class AuditEndpoints {
        @GetMapping("/audit/tb")
        @RateLimitPolicy("tb-policy")
        public String tb() { return "ok"; }

        @GetMapping("/audit/gcra")
        @RateLimitPolicy("gcra-policy")
        public String gcra() { return "ok"; }

        @GetMapping("/audit/fw")
        @RateLimitPolicy("fw-policy")
        public String fw() { return "ok"; }

        @GetMapping("/audit/swc")
        @RateLimitPolicy("swc-policy")
        public String swc() { return "ok"; }

        @GetMapping("/audit/swl")
        @RateLimitPolicy("swl-policy")
        public String swl() { return "ok"; }

        @GetMapping("/audit/conc")
        @RateLimitPolicy("conc-policy")
        public String conc() throws InterruptedException {
            int cur = activeInFlight.incrementAndGet();
            maxObservedInFlight.accumulateAndGet(cur, Math::max);
            try {
                holdLatch.await(3, TimeUnit.SECONDS);
                return "ok";
            } finally {
                activeInFlight.decrementAndGet();
            }
        }

        @GetMapping("/audit/apikey")
        @RateLimitPolicy("apikey-reject")
        public String apikey() { return "ok"; }

        @GetMapping("/audit/path-guarded")
        public String pathGuarded() { return "ok"; }

        @GetMapping("/audit/keyexpr")
        @RateLimit(requests = 1, window = "1m", burst = 1, key = RateLimitKey.CUSTOM, keyExpression = "#headers['x-user']")
        public String keyExpr() { return "ok"; }

        @GetMapping("/audit/metrics-only")
        @RateLimitPolicy("metrics-only")
        public String metricsOnly() { return "ok"; }

        @GetMapping("/audit/burst-stress")
        @RateLimitPolicy("burst-stress")
        public String burstStress() throws InterruptedException {
            burstEntered.countDown();
            if (!releaseBurst.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for the burst to finish");
            }
            return "ok";
        }

        @Bean("headerPlanResolver")
        PlanResolver headerPlanResolver() {
            return ctx -> ctx.header("X-Plan").map(String::trim).filter(s -> !s.isEmpty());
        }

        @GetMapping("/audit/plan-only")
        @RateLimitPolicy("plan-only")
        public String planOnly() {
            return "ok";
        }

        @GetMapping("/audit/pure-conc")
        @RateLimitPolicy("pure-conc")
        public String pureConc() {
            return "ok";
        }
    }

    @Test
    void allFiveAlgorithmsWorkOverRealHttpWithBothHeaders() {
        for (String path : List.of("/audit/tb", "/audit/gcra", "/audit/fw", "/audit/swc", "/audit/swl")) {
            for (int i = 1; i <= 3; i++) {
                ResponseEntity<String> r = rest.getForEntity(path, String.class);
                assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
                assertThat(r.getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("3");
                assertThat(r.getHeaders().getFirst("RateLimit-Limit")).isEqualTo("3");
                assertThat(r.getHeaders().getFirst("X-RateLimit-Remaining")).isEqualTo(String.valueOf(3 - i));
            }
            ResponseEntity<String> denied = rest.getForEntity(path, String.class);
            assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertThat(denied.getHeaders().getContentType().toString()).contains("application/problem+json");
            assertThat(denied.getHeaders().getFirst("Retry-After")).isNotBlank();
            assertThat(denied.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        }
    }

    @Test
    void concurrencyEnforcedAtomicallyAndReleasesWithoutLeakingRateTokens() throws Exception {
        activeInFlight.set(0);
        maxObservedInFlight.set(0);
        holdLatch = new CountDownLatch(1);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<ResponseEntity<String>>> futs = new ArrayList<>();
        // Fire 2 requests that block inside controller
        for (int i = 0; i < 2; i++) {
            futs.add(pool.submit(() -> rest.getForEntity("/audit/conc", String.class)));
        }
        // Wait briefly until both are inside controller
        long deadline = System.currentTimeMillis() + 3000;
        while (activeInFlight.get() < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertThat(activeInFlight.get()).isEqualTo(2);

        // 3rd request must be rejected by concurrency (NOT rate!)
        ResponseEntity<String> concRejected = rest.getForEntity("/audit/conc", String.class);
        assertThat(concRejected.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(concRejected.getBody()).contains("concurrency-limit-exceeded");

        // Release the 2 in-flight requests
        holdLatch.countDown();
        for (var f : futs) {
            assertThat(f.get(5, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(maxObservedInFlight.get()).isLessThanOrEqualTo(2);

        // Rate limit was 5, only 2 requests succeeded (3rd failed concurrency).
        // Therefore 3 MORE requests must succeed before rate limit hits 429!
        for (int i = 0; i < 3; i++) {
            ResponseEntity<String> r = rest.getForEntity("/audit/conc", String.class);
            assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        ResponseEntity<String> rateRejected = rest.getForEntity("/audit/conc", String.class);
        assertThat(rateRejected.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(rateRejected.getBody()).contains("rate-limit-exceeded");
        pool.shutdownNow();
    }

    @Test
    void securitySpoofingMissingIdentityAndPathRuleWork() {
        // Missing API key -> 429 identity-required
        ResponseEntity<String> missingKey = rest.getForEntity("/audit/apikey", String.class);
        assertThat(missingKey.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(missingKey.getBody()).contains("identity-required");

        // Valid API key -> 200
        HttpHeaders h = new HttpHeaders();
        h.set("X-API-Key", "client-alpha");
        assertThat(rest.exchange("/audit/apikey", HttpMethod.GET, new HttpEntity<>(h), String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // Path rule (GLOBAL, 2/min)
        assertThat(rest.getForEntity("/audit/path-guarded", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rest.getForEntity("/audit/path-guarded", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rest.getForEntity("/audit/path-guarded", String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void metricsRecordedWithoutPiiTags() {
        rest.getForEntity("/audit/metrics-only", String.class);
        var counter = meterRegistry.find("trafficcontrol.requests").tag("policy", "metrics-only").counter();
        assertThat(counter).isNotNull();
        assertThat(counter.count()).isGreaterThanOrEqualTo(1.0);
        var tagKeys = counter.getId().getTags().stream().map(io.micrometer.core.instrument.Tag::getKey).toList();
        assertThat(tagKeys).containsExactlyInAnyOrder("policy", "outcome", "rule", "degraded");
        assertThat(meterRegistry.find("trafficcontrol.decision.latency").tag("policy", "metrics-only").timer()).isNotNull();
        assertThat(meterRegistry.find("trafficcontrol.policy.version").gauge()).isNotNull();
    }

    @Test
    void concurrentBurstStressRespectsRateAndReleasesAllPermits() throws Exception {
        // Keep admitted requests in flight until every other request has been rejected.
        // A fixed sleep can release slots before the slowest clients even reach the server.
        try (var pool = Executors.newFixedThreadPool(25)) {
            verifyBurst(pool, 25);
            verifyBurst(pool, 3); // All three slots must be reusable before lease expiry.
        }
        // The 22 concurrency rejections must not spend any of the ten rate tokens.
        for (int i = 0; i < 4; i++) {
            assertThat(rest.getForEntity("/audit/burst-stress", String.class).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
        }
        var denied = rest.getForEntity("/audit/burst-stress", String.class);
        assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(denied.getBody()).contains("rate-limit-exceeded");
    }

    private void verifyBurst(ExecutorService pool, int clients) throws Exception {
        burstEntered = new CountDownLatch(3);
        releaseBurst = new CountDownLatch(1);
        var start = new CountDownLatch(1);
        var results = new ExecutorCompletionService<ResponseEntity<String>>(pool);
        try {
            for (int i = 0; i < clients; i++) {
                results.submit(() -> {
                    start.await();
                    return rest.getForEntity("/audit/burst-stress", String.class);
                });
            }
            start.countDown();
            assertThat(burstEntered.await(4, TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < clients - 3; i++) {
                var result = results.poll(4, TimeUnit.SECONDS);
                assertThat(result).isNotNull();
                var denied = result.get();
                assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                assertThat(denied.getBody()).contains("concurrency-limit-exceeded");
            }
        } finally {
            start.countDown();
            releaseBurst.countDown();
        }
        for (int i = 0; i < 3; i++) {
            var result = results.poll(5, TimeUnit.SECONDS);
            assertThat(result).isNotNull();
            assertThat(result.get().getStatusCode()).isEqualTo(HttpStatus.OK);
        }
    }

    @RestController
    static class InvalidAnnotationController {
        @GetMapping("/invalid-ann")
        @RateLimit(requests = 0, window = "invalid", key = RateLimitKey.IP)
        public String bad() { return "ok"; }
    }

    @Test
    void fix1_BadRateLimitAnnotationRejectedAtStartupInsteadOfRuntime500() {
        new WebApplicationContextRunner()
            .withConfiguration(
                AutoConfigurations.of(
                    ServletWebServerFactoryAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    TrafficControlAutoConfiguration.class))
            .withUserConfiguration(InvalidAnnotationController.class)
            .withPropertyValues("trafficcontrol.store=local")
            .run(ctx -> {
                assertThat(ctx.getStartupFailure())
                    .isInstanceOf(InvalidConfigurationException.class);
                assertThat(ctx.getStartupFailure().getMessage()).contains("V-004").contains("V-005");
            });
    }

    @Test
    void fix2_RateLimitKeyExpressionIsolatesUsers() {
        HttpHeaders h1 = new HttpHeaders();
        h1.set("X-User", "alice");
        assertThat(rest.exchange("/audit/keyexpr", HttpMethod.GET, new HttpEntity<>(h1), String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(rest.exchange("/audit/keyexpr", HttpMethod.GET, new HttpEntity<>(h1), String.class).getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        // Bob gets his own isolated bucket and succeeds!
        HttpHeaders h2 = new HttpHeaders();
        h2.set("X-User", "bob");
        ResponseEntity<String> r2 = rest.exchange("/audit/keyexpr", HttpMethod.GET, new HttpEntity<>(h2), String.class);
        assertThat(r2.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void fix3_MillisecondWindowAndPlanOnlyPolicyPassValidation() {
        PolicyConfigValidator validator = new PolicyConfigValidator();
        TrafficControlProperties props = new TrafficControlProperties();

        var msPolicy = new TrafficControlProperties.PolicyConfig();
        var r = new TrafficControlProperties.RuleConfig();
        r.setId("subsec");
        r.setRequests(5);
        r.setWindow("500ms");
        msPolicy.setRules(List.of(r));
        props.setPolicies(Map.of("ms-policy", msPolicy));
        assertThat(validator.validate(props).hasErrors()).isFalse();

        var planPolicy = new TrafficControlProperties.PolicyConfig();
        var freePlan = new TrafficControlProperties.PlanConfig();
        freePlan.setRequests(10);
        freePlan.setWindow("1m");
        planPolicy.setPlans(Map.of("free", freePlan));
        props.setPolicies(Map.of("plan-only", planPolicy));
        assertThat(validator.validate(props).hasErrors()).isFalse();
    }

    @Test
    void fix4_RedisDownAtStartupBootsCleanlyWithFailOpen() throws Exception {
        int closedPort;
        try (ServerSocket ss = new ServerSocket(0)) {
            closedPort = ss.getLocalPort();
        }
        new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TrafficControlAutoConfiguration.class))
            .withPropertyValues(
                "trafficcontrol.store=redis",
                "trafficcontrol.fail-mode=FAIL_OPEN",
                "trafficcontrol.redis.url=redis://127.0.0.1:" + closedPort,
                "trafficcontrol.redis.namespace=audit")
            .run(ctx -> assertThat(ctx).hasNotFailed());
    }

    @Test
    void fix5_RedisMissingNamespaceFailsWithV022ValidationException() {
        new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TrafficControlAutoConfiguration.class))
            .withPropertyValues(
                "trafficcontrol.store=redis",
                "trafficcontrol.redis.url=redis://127.0.0.1:6379")
            .run(ctx -> {
                assertThat(ctx.getStartupFailure())
                    .hasRootCauseInstanceOf(InvalidConfigurationException.class);
                assertThat(ctx.getStartupFailure().getMessage()).contains("V-022");
            });
    }

    @Test
    void beta3_V024RejectsUnknownKeysStrictlyAndAllowsWhenOptedOut() {
        new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TrafficControlAutoConfiguration.class))
            .withPropertyValues(
                "trafficcontrol.store=local",
                "trafficcontrol.policies.bad.key=IP",
                "trafficcontrol.policies.bad.on-failure=FAIL_CLOSED",
                "trafficcontrol.policies.bad.rules[0].requests=5",
                "trafficcontrol.policies.bad.rules[0].window=1m")
            .run(ctx -> {
                assertThat(ctx.getStartupFailure())
                    .isInstanceOf(InvalidConfigurationException.class);
                assertThat(ctx.getStartupFailure().getMessage())
                    .contains("V-024")
                    .contains("fail-mode");
            });

        new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TrafficControlAutoConfiguration.class))
            .withPropertyValues(
                "trafficcontrol.store=local",
                "trafficcontrol.strict=false",
                "trafficcontrol.policies.bad.key=IP",
                "trafficcontrol.policies.bad.on-failure=FAIL_CLOSED",
                "trafficcontrol.policies.bad.rules[0].requests=5",
                "trafficcontrol.policies.bad.rules[0].window=1m")
            .run(ctx -> assertThat(ctx).hasNotFailed());
    }

    @Test
    void beta3_PlanOnlyUnmatchedBypassesStoreCleanlyAndMatchedEnforcesLimit() {
        ResponseEntity<String> unmatched1 = rest.getForEntity("/audit/plan-only", String.class);
        assertThat(unmatched1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(unmatched1.getHeaders().getFirst("X-RateLimit-Limit")).isNull();

        ResponseEntity<String> unmatched2 = rest.getForEntity("/audit/plan-only", String.class);
        assertThat(unmatched2.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(unmatched2.getHeaders().getFirst("X-RateLimit-Limit")).isNull();

        HttpHeaders pro = new HttpHeaders();
        pro.set("X-Plan", "pro");
        ResponseEntity<String> matchedAllow =
            rest.exchange("/audit/plan-only", HttpMethod.GET, new HttpEntity<>(pro), String.class);
        assertThat(matchedAllow.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(matchedAllow.getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("1");
        assertThat(matchedAllow.getHeaders().getFirst("X-RateLimit-Remaining")).isEqualTo("0");

        ResponseEntity<String> matchedDeny =
            rest.exchange("/audit/plan-only", HttpMethod.GET, new HttpEntity<>(pro), String.class);
        assertThat(matchedDeny.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void beta3_PureConcurrencyReportsRemainingPermits() {
        ResponseEntity<String> r = rest.getForEntity("/audit/pure-conc", String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(r.getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("2");
        assertThat(r.getHeaders().getFirst("X-RateLimit-Remaining")).isEqualTo("1");
    }

    @Test
    void beta3_HealthIndicatorReportsUpDegradedForFailOpenAndDownForFailClosed() throws Exception {
        int closedPort;
        try (ServerSocket ss = new ServerSocket(0)) {
            closedPort = ss.getLocalPort();
        }

        new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TrafficControlAutoConfiguration.class))
            .withPropertyValues(
                "trafficcontrol.store=redis",
                "trafficcontrol.fail-mode=FAIL_OPEN",
                "trafficcontrol.redis.url=redis://127.0.0.1:" + closedPort,
                "trafficcontrol.redis.namespace=health-audit",
                "trafficcontrol.redis.circuit-breaker.failure-threshold=1",
                "trafficcontrol.policies.open.key=IP",
                "trafficcontrol.policies.open.fail-mode=FAIL_OPEN",
                "trafficcontrol.policies.open.rules[0].requests=5",
                "trafficcontrol.policies.open.rules[0].window=1m")
            .run(ctx -> {
                assertThat(ctx).hasNotFailed();
                RateLimitStore store = ctx.getBean(RateLimitStore.class);
                try {
                    store.tryConsume(
                        "k1",
                        "open",
                        List.of(RateRule.of(5, Duration.ofMinutes(1))),
                        1,
                        null,
                        "ev-1");
                } catch (RuntimeException ignored) {
                }
                var health = ctx.getBean(RateLimitHealthIndicator.class).health();
                assertThat(health.getStatus()).isEqualTo(Status.UP);
                assertThat(health.getDetails())
                    .containsEntry("circuitBreaker", "OPEN")
                    .containsEntry("degraded", true);
            });

        new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TrafficControlAutoConfiguration.class))
            .withPropertyValues(
                "trafficcontrol.store=redis",
                "trafficcontrol.fail-mode=FAIL_OPEN",
                "trafficcontrol.redis.url=redis://127.0.0.1:" + closedPort,
                "trafficcontrol.redis.namespace=health-audit",
                "trafficcontrol.redis.circuit-breaker.failure-threshold=1",
                "trafficcontrol.policies.closed.key=IP",
                "trafficcontrol.policies.closed.fail-mode=FAIL_CLOSED",
                "trafficcontrol.policies.closed.rules[0].requests=5",
                "trafficcontrol.policies.closed.rules[0].window=1m")
            .run(ctx -> {
                assertThat(ctx).hasNotFailed();
                RateLimitStore store = ctx.getBean(RateLimitStore.class);
                try {
                    store.tryConsume(
                        "k1",
                        "closed",
                        List.of(RateRule.of(5, Duration.ofMinutes(1))),
                        1,
                        null,
                        "ev-1");
                } catch (RuntimeException ignored) {
                }
                var health = ctx.getBean(RateLimitHealthIndicator.class).health();
                assertThat(health.getStatus()).isEqualTo(Status.DOWN);
                assertThat(health.getDetails()).containsEntry("circuitBreaker", "OPEN");
            });
    }
}
