package com.example.alphatest;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignalProvider;
import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignals;
import io.github.ezmanish.trafficcontrol.core.api.Algorithm;
import io.github.ezmanish.trafficcontrol.core.api.ConcurrencyRule;
import io.github.ezmanish.trafficcontrol.core.api.RateLimitKey;
import io.github.ezmanish.trafficcontrol.core.spi.Clock;
import io.github.ezmanish.trafficcontrol.core.spi.PlanResolver;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitKeyResolver;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitStore;
import io.github.ezmanish.trafficcontrol.spring.annotation.Limit;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimit;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimitPolicy;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlAutoConfiguration;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.validation.InvalidConfigurationException;
import io.github.ezmanish.trafficcontrol.spring.validation.PolicyConfigValidator;
import io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.DispatcherType;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(
    classes = {
      AlphaTestApplication.class,
      FullFeatureAuditTest.FeatureApp.class,
      TestSecurityConfig.AuditSecurity.class
    },
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "trafficcontrol.trusted-proxies[0]=10.0.0.0/8",
      "trafficcontrol.admin.enabled=true",
      "trafficcontrol.admin.base-path=/trafficcontrol/admin",
      "trafficcontrol.admin.role=TRAFFICCONTROL_ADMIN",
      "trafficcontrol.policies.conc-rate.key=IP",
      "trafficcontrol.policies.conc-rate.rules[0].id=rate",
      "trafficcontrol.policies.conc-rate.rules[0].requests=5",
      "trafficcontrol.policies.conc-rate.rules[0].window=1m",
      "trafficcontrol.policies.conc-rate.concurrency.max=2",
      "trafficcontrol.policies.conc-rate.concurrency.lease-ttl=5s",
      "trafficcontrol.policies.conc-pure.key=IP",
      "trafficcontrol.policies.conc-pure.concurrency.max=2",
      "trafficcontrol.policies.conc-pure.concurrency.lease-ttl=5s",
      "trafficcontrol.policies.conc-wait.key=IP",
      "trafficcontrol.policies.conc-wait.concurrency.max=1",
      "trafficcontrol.policies.conc-wait.concurrency.wait=600ms",
      "trafficcontrol.policies.conc-wait.concurrency.lease-ttl=5s",
      "trafficcontrol.policies.async-conc.key=IP",
      "trafficcontrol.policies.async-conc.concurrency.max=1",
      "trafficcontrol.policies.async-conc.concurrency.lease-ttl=5s",
      "trafficcontrol.policies.key-user.key=USER",
      "trafficcontrol.policies.key-user.on-missing-key=FALLBACK_IP",
      "trafficcontrol.policies.key-user.rules[0].id=r1",
      "trafficcontrol.policies.key-user.rules[0].requests=2",
      "trafficcontrol.policies.key-user.rules[0].window=1m",
      "trafficcontrol.policies.key-ip.key=IP",
      "trafficcontrol.policies.key-ip.rules[0].id=r1",
      "trafficcontrol.policies.key-ip.rules[0].requests=2",
      "trafficcontrol.policies.key-ip.rules[0].window=1m",
      "trafficcontrol.policies.key-apikey-reject.key=API_KEY",
      "trafficcontrol.policies.key-apikey-reject.api-key-header=X-Custom-Key",
      "trafficcontrol.policies.key-apikey-reject.on-missing-key=REJECT",
      "trafficcontrol.policies.key-apikey-reject.rules[0].id=r1",
      "trafficcontrol.policies.key-apikey-reject.rules[0].requests=2",
      "trafficcontrol.policies.key-apikey-reject.rules[0].window=1m",
      "trafficcontrol.policies.key-apikey-anon.key=API_KEY",
      "trafficcontrol.policies.key-apikey-anon.on-missing-key=ANONYMOUS",
      "trafficcontrol.policies.key-apikey-anon.rules[0].id=r1",
      "trafficcontrol.policies.key-apikey-anon.rules[0].requests=1",
      "trafficcontrol.policies.key-apikey-anon.rules[0].window=1m",
      "trafficcontrol.policies.key-apikey-skip.key=API_KEY",
      "trafficcontrol.policies.key-apikey-skip.on-missing-key=SKIP",
      "trafficcontrol.policies.key-apikey-skip.rules[0].id=r1",
      "trafficcontrol.policies.key-apikey-skip.rules[0].requests=1",
      "trafficcontrol.policies.key-apikey-skip.rules[0].window=1m",
      "trafficcontrol.policies.key-jwt-claim.key=JWT_CLAIM",
      "trafficcontrol.policies.key-jwt-claim.claim=org_id",
      "trafficcontrol.policies.key-jwt-claim.on-missing-key=REJECT",
      "trafficcontrol.policies.key-jwt-claim.rules[0].id=r1",
      "trafficcontrol.policies.key-jwt-claim.rules[0].requests=2",
      "trafficcontrol.policies.key-jwt-claim.rules[0].window=1m",
      "trafficcontrol.policies.key-tenant-header.key=TENANT",
      "trafficcontrol.policies.key-tenant-header.tenant.source=HEADER",
      "trafficcontrol.policies.key-tenant-header.tenant.name=X-Tenant-Id",
      "trafficcontrol.policies.key-tenant-header.on-missing-key=REJECT",
      "trafficcontrol.policies.key-tenant-header.rules[0].id=r1",
      "trafficcontrol.policies.key-tenant-header.rules[0].requests=2",
      "trafficcontrol.policies.key-tenant-header.rules[0].window=1m",
      "trafficcontrol.policies.key-tenant-claim.key=TENANT",
      "trafficcontrol.policies.key-tenant-claim.tenant.source=CLAIM",
      "trafficcontrol.policies.key-tenant-claim.tenant.name=tenant_id",
      "trafficcontrol.policies.key-tenant-claim.on-missing-key=REJECT",
      "trafficcontrol.policies.key-tenant-claim.rules[0].id=r1",
      "trafficcontrol.policies.key-tenant-claim.rules[0].requests=2",
      "trafficcontrol.policies.key-tenant-claim.rules[0].window=1m",
      "trafficcontrol.policies.key-endpoint.key=ENDPOINT",
      "trafficcontrol.policies.key-endpoint.rules[0].id=r1",
      "trafficcontrol.policies.key-endpoint.rules[0].requests=1",
      "trafficcontrol.policies.key-endpoint.rules[0].window=1m",
      "trafficcontrol.policies.key-global.key=GLOBAL",
      "trafficcontrol.policies.key-global.rules[0].id=r1",
      "trafficcontrol.policies.key-global.rules[0].requests=2",
      "trafficcontrol.policies.key-global.rules[0].window=1m",
      "trafficcontrol.policies.key-composite.key=COMPOSITE",
      "trafficcontrol.policies.key-composite.components[0]=USER",
      "trafficcontrol.policies.key-composite.components[1]=ENDPOINT",
      "trafficcontrol.policies.key-composite.on-missing-key=REJECT",
      "trafficcontrol.policies.key-composite.rules[0].id=r1",
      "trafficcontrol.policies.key-composite.rules[0].requests=1",
      "trafficcontrol.policies.key-composite.rules[0].window=1m",
      "trafficcontrol.policies.key-custom-bean.key=CUSTOM",
      "trafficcontrol.policies.key-custom-bean.key-resolver=auditRegionKeyResolver",
      "trafficcontrol.policies.key-custom-bean.on-missing-key=REJECT",
      "trafficcontrol.policies.key-custom-bean.rules[0].id=r1",
      "trafficcontrol.policies.key-custom-bean.rules[0].requests=1",
      "trafficcontrol.policies.key-custom-bean.rules[0].window=1m",
      "trafficcontrol.policies.path-wild.key=GLOBAL",
      "trafficcontrol.policies.path-wild.rules[0].id=r1",
      "trafficcontrol.policies.path-wild.rules[0].requests=2",
      "trafficcontrol.policies.path-wild.rules[0].window=1m",
      "trafficcontrol.policies.path-special.key=GLOBAL",
      "trafficcontrol.policies.path-special.rules[0].id=r1",
      "trafficcontrol.policies.path-special.rules[0].requests=4",
      "trafficcontrol.policies.path-special.rules[0].window=1m",
      "trafficcontrol.rules[0].path=/matrix/path/wildcard/**",
      "trafficcontrol.rules[0].method=GET",
      "trafficcontrol.rules[0].policy=path-wild",
      "trafficcontrol.rules[1].path=/matrix/path/wildcard/special",
      "trafficcontrol.rules[1].method=GET",
      "trafficcontrol.rules[1].policy=path-special",
      "trafficcontrol.rules[2].path=/matrix/path/override",
      "trafficcontrol.rules[2].method=GET",
      "trafficcontrol.rules[2].policy=path-wild",
      "trafficcontrol.policies.plan-tiered.key=API_KEY",
      "trafficcontrol.policies.plan-tiered.plan-resolver=auditPlanResolver",
      "trafficcontrol.policies.plan-tiered.rules[0].id=base",
      "trafficcontrol.policies.plan-tiered.rules[0].requests=1",
      "trafficcontrol.policies.plan-tiered.rules[0].window=1m",
      "trafficcontrol.policies.plan-tiered.plans.PRO.requests=3",
      "trafficcontrol.policies.plan-tiered.plans.PRO.window=1m",
      "trafficcontrol.policies.plan-only.key=API_KEY",
      "trafficcontrol.policies.plan-only.plan-resolver=auditPlanResolver",
      "trafficcontrol.policies.plan-only.plans.PRO.requests=1",
      "trafficcontrol.policies.plan-only.plans.PRO.window=1m",
      "trafficcontrol.policies.dynamic-api.key=GLOBAL",
      "trafficcontrol.policies.dynamic-api.rules[0].id=r1",
      "trafficcontrol.policies.dynamic-api.rules[0].requests=5",
      "trafficcontrol.policies.dynamic-api.rules[0].window=1m"
    })
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class FullFeatureAuditTest {

  private static final String REDIS_NS =
      "audit-full-" + UUID.randomUUID().toString().substring(0, 8);

  @DynamicPropertySource
  static void isolateRedisNamespace(DynamicPropertyRegistry registry) {
    registry.add("trafficcontrol.redis.namespace", () -> REDIS_NS);
  }

  @Autowired TestRestTemplate rest;
  @Autowired MeterRegistry meterRegistry;
  @Autowired ObjectMapper mapper;
  @Autowired RateLimitStore rateLimitStore;

  @TestConfiguration(proxyBeanMethods = false)
  static class FeatureApp {

    @Bean("auditRegionKeyResolver")
    RateLimitKeyResolver auditRegionKeyResolver() {
      return ctx -> ctx.header("X-Region").map(String::trim).filter(s -> !s.isEmpty());
    }

    @Bean("auditPlanResolver")
    PlanResolver auditPlanResolver() {
      return ctx -> ctx.header("X-Plan").map(String::trim).filter(s -> !s.isEmpty());
    }

    @RestController
    @RequestMapping("/matrix")
    static class MatrixEndpoints {
      @GetMapping("/algo/tb")
      @RateLimit(requests = 2, burst = 4, window = "1m", algorithm = Algorithm.TOKEN_BUCKET, key = RateLimitKey.IP)
      public String algoTb() { return "ok"; }

      @GetMapping("/algo/gcra")
      @RateLimit(requests = 3, window = "1m", algorithm = Algorithm.GCRA, key = RateLimitKey.IP)
      public String algoGcra() { return "ok"; }

      @GetMapping("/algo/fw")
      @RateLimit(requests = 3, window = "1m", algorithm = Algorithm.FIXED_WINDOW, key = RateLimitKey.IP)
      public String algoFw() { return "ok"; }

      @GetMapping("/algo/swc")
      @RateLimit(requests = 3, window = "1m", algorithm = Algorithm.SLIDING_WINDOW_COUNTER, key = RateLimitKey.IP)
      public String algoSwc() { return "ok"; }

      @GetMapping("/algo/swl")
      @RateLimit(requests = 3, window = "1m", algorithm = Algorithm.SLIDING_WINDOW_LOG, key = RateLimitKey.IP)
      public String algoSwl() { return "ok"; }

      @GetMapping("/multi-atomic")
      @RateLimit(
          key = RateLimitKey.IP,
          rules = {
            @Limit(id = "long-min", requests = 2, window = "1m", algorithm = Algorithm.FIXED_WINDOW),
            @Limit(id = "fast-sec", requests = 1, window = "1s", algorithm = Algorithm.FIXED_WINDOW)
          })
      public String multiAtomic() { return "ok"; }

      @GetMapping("/conc-rate")
      @RateLimitPolicy("conc-rate")
      public String concRate(@RequestParam(defaultValue = "0") long sleepMs)
          throws InterruptedException {
        if (sleepMs > 0) Thread.sleep(sleepMs);
        return "ok";
      }

      @GetMapping("/conc-pure")
      @RateLimitPolicy("conc-pure")
      public String concPure() { return "ok"; }

      @GetMapping("/conc-wait")
      @RateLimitPolicy("conc-wait")
      public String concWait(@RequestParam(defaultValue = "0") long sleepMs)
          throws InterruptedException {
        if (sleepMs > 0) Thread.sleep(sleepMs);
        return "ok";
      }

      @GetMapping("/async")
      @RateLimitPolicy("async-conc")
      public Callable<String> asyncEndpoint(@RequestParam(defaultValue = "250") long sleepMs) {
        return () -> {
          Thread.sleep(sleepMs);
          return "async-ok";
        };
      }

      @GetMapping("/keys/user")
      @RateLimitPolicy("key-user")
      public String keyUser() { return "ok"; }

      @GetMapping("/keys/ip-trusted")
      @RateLimitPolicy("key-ip")
      public String keyIp() { return "ok"; }

      @GetMapping("/keys/apikey")
      @RateLimitPolicy("key-apikey-reject")
      public String keyApiKeyReject() { return "ok"; }

      @GetMapping("/keys/apikey-anon")
      @RateLimitPolicy("key-apikey-anon")
      public String keyApiKeyAnon() { return "ok"; }

      @GetMapping("/keys/apikey-skip")
      @RateLimitPolicy("key-apikey-skip")
      public String keyApiKeySkip() { return "ok"; }

      @GetMapping("/keys/jwt-claim")
      @RateLimitPolicy("key-jwt-claim")
      public String keyJwtClaim() { return "ok"; }

      @GetMapping("/keys/tenant-header")
      @RateLimitPolicy("key-tenant-header")
      public String keyTenantHeader() { return "ok"; }

      @GetMapping("/keys/tenant-claim")
      @RateLimitPolicy("key-tenant-claim")
      public String keyTenantClaim() { return "ok"; }

      @GetMapping("/keys/endpoint-a")
      @RateLimitPolicy("key-endpoint")
      public String keyEndpointA() { return "a"; }

      @PostMapping("/keys/endpoint-a")
      @RateLimitPolicy("key-endpoint")
      public String keyEndpointAPost() { return "a-post"; }

      @GetMapping("/keys/endpoint-b")
      @RateLimitPolicy("key-endpoint")
      public String keyEndpointB() { return "b"; }

      @GetMapping("/keys/global-a")
      @RateLimitPolicy("key-global")
      public String keyGlobalA() { return "a"; }

      @GetMapping("/keys/global-b")
      @RateLimitPolicy("key-global")
      public String keyGlobalB() { return "b"; }

      @GetMapping("/keys/composite-a")
      @RateLimitPolicy("key-composite")
      public String keyCompositeA() { return "a"; }

      @GetMapping("/keys/composite-b")
      @RateLimitPolicy("key-composite")
      public String keyCompositeB() { return "b"; }

      @GetMapping("/keys/custom-bean")
      @RateLimitPolicy("key-custom-bean")
      public String keyCustomBean() { return "ok"; }

      @GetMapping("/keys/spel")
      @RateLimit(requests = 1, window = "1m", key = RateLimitKey.CUSTOM, keyExpression = "#headers['x-region'] + ':' + #httpMethod")
      public String keySpel() { return "ok"; }

      @GetMapping("/brace-key")
      @RateLimit(requests = 2, window = "1m", key = RateLimitKey.CUSTOM, keyExpression = "#headers['x-brace']")
      public String braceKey() { return "ok"; }

      @GetMapping("/path/wildcard/normal")
      public String pathWild() { return "wild"; }

      @GetMapping("/path/wildcard/special")
      public String pathSpecial() { return "special"; }

      @GetMapping("/path/override")
      @RateLimit(requests = 3, window = "1m", key = RateLimitKey.GLOBAL)
      public String pathOverride() { return "override"; }

      @GetMapping("/plans")
      @RateLimitPolicy("plan-tiered")
      public String plans() { return "ok"; }

      @GetMapping("/plan-only")
      @RateLimitPolicy("plan-only")
      public String planOnly() { return "ok"; }

      @GetMapping("/dynamic")
      @RateLimitPolicy("dynamic-api")
      public String dynamic() { return "ok"; }
    }

    @RestController
    @RequestMapping("/matrix/class-ann")
    @RateLimit(requests = 1, window = "1m", key = RateLimitKey.IP)
    static class MatrixClassController {
      @GetMapping("/default")
      public String classDefault() { return "default"; }

      @GetMapping("/override")
      @RateLimit(requests = 3, window = "1m", key = RateLimitKey.IP)
      public String methodOverride() { return "override"; }
    }
  }

  private HttpHeaders basicAuth(String user, String pass) {
    HttpHeaders h = new HttpHeaders();
    String token =
        Base64.getEncoder().encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8));
    h.set(HttpHeaders.AUTHORIZATION, "Basic " + token);
    return h;
  }

  private HttpHeaders fromTrustedIp(String remoteIp, String xff) {
    HttpHeaders h = new HttpHeaders();
    h.set("X-Test-RemoteAddr", remoteIp);
    if (xff != null) {
      h.set("X-Forwarded-For", xff);
    }
    return h;
  }

  @Test
  @Order(1)
  void test01_AllFiveAlgorithmsAndBurstWorkOverHttp() {
    HttpHeaders ipTb = fromTrustedIp("10.0.0.1", "198.51.100.1");
    for (int i = 1; i <= 4; i++) {
      ResponseEntity<String> r =
          rest.exchange("/matrix/algo/tb", HttpMethod.GET, new HttpEntity<>(ipTb), String.class);
      assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
      assertThat(r.getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("4");
      assertThat(r.getHeaders().getFirst("X-RateLimit-Remaining")).isEqualTo(String.valueOf(4 - i));
    }
    assertThat(
            rest.exchange("/matrix/algo/tb", HttpMethod.GET, new HttpEntity<>(ipTb), String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    for (String path :
        List.of("/matrix/algo/gcra", "/matrix/algo/fw", "/matrix/algo/swc", "/matrix/algo/swl")) {
      HttpHeaders h = fromTrustedIp("10.0.0.1", "198.51.100.2");
      for (int i = 1; i <= 3; i++) {
        ResponseEntity<String> r =
            rest.exchange(path, HttpMethod.GET, new HttpEntity<>(h), String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(r.getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("3");
        assertThat(r.getHeaders().getFirst("RateLimit-Limit")).isEqualTo("3");
      }
      ResponseEntity<String> denied =
          rest.exchange(path, HttpMethod.GET, new HttpEntity<>(h), String.class);
      assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
      assertThat(denied.getHeaders().getFirst("Retry-After")).isNotBlank();
      assertThat(denied.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
    }
  }

  @Test
  @Order(2)
  void test02_MultiRuleAtomicDoesNotLeakTokensOnRejection() throws Exception {
    HttpHeaders h = fromTrustedIp("10.0.0.1", "198.51.100.10");
    assertThat(
            rest.exchange("/matrix/multi-atomic", HttpMethod.GET, new HttpEntity<>(h), String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);

    for (int i = 0; i < 4; i++) {
      assertThat(
              rest.exchange("/matrix/multi-atomic", HttpMethod.GET, new HttpEntity<>(h), String.class)
                  .getStatusCode())
          .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    Thread.sleep(1200);
    assertThat(
            rest.exchange("/matrix/multi-atomic", HttpMethod.GET, new HttpEntity<>(h), String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
  }

  @Test
  @Order(3)
  void test03_ConcurrencyCombinedPureWaitAndAsync() throws Exception {
    HttpHeaders hPure = fromTrustedIp("10.0.0.1", "198.51.100.20");
    ResponseEntity<String> pure =
        rest.exchange("/matrix/conc-pure", HttpMethod.GET, new HttpEntity<>(hPure), String.class);
    assertThat(pure.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(pure.getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("2");
    assertThat(pure.getHeaders().getFirst("X-RateLimit-Remaining")).isEqualTo("1");

    HttpHeaders hConc = fromTrustedIp("10.0.0.1", "198.51.100.21");
    ExecutorService pool = Executors.newFixedThreadPool(4);
    List<Future<ResponseEntity<String>>> inflight = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      inflight.add(
          pool.submit(
              () ->
                  rest.exchange(
                      "/matrix/conc-rate?sleepMs=350",
                      HttpMethod.GET,
                      new HttpEntity<>(hConc),
                      String.class)));
    }
    Thread.sleep(100);
    ResponseEntity<String> concDenied =
        rest.exchange("/matrix/conc-rate?sleepMs=0", HttpMethod.GET, new HttpEntity<>(hConc), String.class);
    assertThat(concDenied.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(concDenied.getBody()).contains("concurrency-limit-exceeded");

    for (var f : inflight) {
      assertThat(f.get(5, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
    for (int i = 0; i < 3; i++) {
      assertThat(
              rest.exchange("/matrix/conc-rate?sleepMs=0", HttpMethod.GET, new HttpEntity<>(hConc), String.class)
                  .getStatusCode())
          .isEqualTo(HttpStatus.OK);
    }
    ResponseEntity<String> rateDenied =
        rest.exchange("/matrix/conc-rate?sleepMs=0", HttpMethod.GET, new HttpEntity<>(hConc), String.class);
    assertThat(rateDenied.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(rateDenied.getBody()).contains("rate-limit-exceeded");

    HttpHeaders hWait = fromTrustedIp("10.0.0.1", "198.51.100.22");
    Future<ResponseEntity<String>> fHold =
        pool.submit(
            () ->
                rest.exchange(
                    "/matrix/conc-wait?sleepMs=200",
                    HttpMethod.GET,
                    new HttpEntity<>(hWait),
                    String.class));
    Thread.sleep(40);
    ResponseEntity<String> waited =
        rest.exchange("/matrix/conc-wait?sleepMs=10", HttpMethod.GET, new HttpEntity<>(hWait), String.class);
    assertThat(fHold.get(5, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(waited.getStatusCode()).isEqualTo(HttpStatus.OK);

    HttpHeaders hAsync = fromTrustedIp("10.0.0.1", "198.51.100.23");
    Future<ResponseEntity<String>> asyncHold =
        pool.submit(
            () ->
                rest.exchange(
                    "/matrix/async?sleepMs=300",
                    HttpMethod.GET,
                    new HttpEntity<>(hAsync),
                    String.class));
    Thread.sleep(80);
    ResponseEntity<String> asyncConcDenied =
        rest.exchange("/matrix/async?sleepMs=10", HttpMethod.GET, new HttpEntity<>(hAsync), String.class);
    assertThat(asyncConcDenied.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(asyncConcDenied.getBody()).contains("concurrency-limit-exceeded");
    assertThat(asyncHold.get(5, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(
            rest.exchange("/matrix/async?sleepMs=10", HttpMethod.GET, new HttpEntity<>(hAsync), String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    pool.shutdownNow();
  }

  @Test
  @Order(4)
  void test04_AllNineKeyTypesTrustedProxiesAndMissingKeyStrategies() throws Exception {
    HttpHeaders alice = basicAuth("alice", "pass");
    alice.set("X-User", "bob");
    for (int i = 0; i < 2; i++) {
      assertThat(rest.exchange("/matrix/keys/user", HttpMethod.GET, new HttpEntity<>(alice), String.class).getStatusCode())
          .isEqualTo(HttpStatus.OK);
    }
    assertThat(rest.exchange("/matrix/keys/user", HttpMethod.GET, new HttpEntity<>(alice), String.class).getStatusCode())
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    HttpHeaders bob = basicAuth("bob", "pass");
    assertThat(rest.exchange("/matrix/keys/user", HttpMethod.GET, new HttpEntity<>(bob), String.class).getStatusCode())
        .isEqualTo(HttpStatus.OK);

    HttpHeaders untrustedA = fromTrustedIp("203.0.113.50", "1.1.1.1");
    HttpHeaders untrustedB = fromTrustedIp("203.0.113.50", "2.2.2.2");
    assertThat(rest.exchange("/matrix/keys/ip-trusted", HttpMethod.GET, new HttpEntity<>(untrustedA), String.class).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(rest.exchange("/matrix/keys/ip-trusted", HttpMethod.GET, new HttpEntity<>(untrustedB), String.class).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(rest.exchange("/matrix/keys/ip-trusted", HttpMethod.GET, new HttpEntity<>(untrustedB), String.class).getStatusCode())
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    HttpHeaders trustedA = fromTrustedIp("10.1.2.3", "198.51.100.41, 10.1.2.3");
    HttpHeaders trustedB = fromTrustedIp("10.1.2.3", "198.51.100.42, 10.1.2.3");
    for (int i = 0; i < 2; i++) {
      assertThat(rest.exchange("/matrix/keys/ip-trusted", HttpMethod.GET, new HttpEntity<>(trustedA), String.class).getStatusCode())
          .isEqualTo(HttpStatus.OK);
    }
    assertThat(rest.exchange("/matrix/keys/ip-trusted", HttpMethod.GET, new HttpEntity<>(trustedA), String.class).getStatusCode())
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(rest.exchange("/matrix/keys/ip-trusted", HttpMethod.GET, new HttpEntity<>(trustedB), String.class).getStatusCode())
        .isEqualTo(HttpStatus.OK);

    ResponseEntity<String> missingReject = rest.getForEntity("/matrix/keys/apikey", String.class);
    assertThat(missingReject.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(missingReject.getHeaders().getFirst("Retry-After")).isNull();
    JsonNode rejectJson = mapper.readTree(missingReject.getBody());
    assertThat(rejectJson.path("type").asText()).contains("identity-required");
    assertThat(rejectJson.has("retryAfterSeconds")).isFalse();

    HttpHeaders anon1 = fromTrustedIp("10.0.0.1", "198.51.100.51");
    HttpHeaders anon2 = fromTrustedIp("10.0.0.1", "198.51.100.52");
    assertThat(rest.exchange("/matrix/keys/apikey-anon", HttpMethod.GET, new HttpEntity<>(anon1), String.class).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(rest.exchange("/matrix/keys/apikey-anon", HttpMethod.GET, new HttpEntity<>(anon2), String.class).getStatusCode())
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    for (int i = 0; i < 4; i++) {
      ResponseEntity<String> skip = rest.getForEntity("/matrix/keys/apikey-skip", String.class);
      assertThat(skip.getStatusCode()).isEqualTo(HttpStatus.OK);
      assertThat(skip.getHeaders().getFirst("X-RateLimit-Limit")).isNull();
    }

    HttpHeaders jwtOrgA = new HttpHeaders();
    jwtOrgA.set("X-Test-Sub", "u1");
    jwtOrgA.set("X-Test-Org", "org-alpha");
    for (int i = 0; i < 2; i++) {
      assertThat(rest.exchange("/matrix/keys/jwt-claim", HttpMethod.GET, new HttpEntity<>(jwtOrgA), String.class).getStatusCode())
          .isEqualTo(HttpStatus.OK);
    }
    assertThat(rest.exchange("/matrix/keys/jwt-claim", HttpMethod.GET, new HttpEntity<>(jwtOrgA), String.class).getStatusCode())
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    HttpHeaders attrOrgB = new HttpHeaders();
    attrOrgB.set("X-Test-Attr-Org", "org-beta");
    assertThat(rest.exchange("/matrix/keys/jwt-claim", HttpMethod.GET, new HttpEntity<>(attrOrgB), String.class).getStatusCode())
        .isEqualTo(HttpStatus.OK);

    HttpHeaders tenHdr = new HttpHeaders();
    tenHdr.set("X-Tenant-Id", "t-1");
    for (int i = 0; i < 2; i++) {
      assertThat(rest.exchange("/matrix/keys/tenant-header", HttpMethod.GET, new HttpEntity<>(tenHdr), String.class).getStatusCode())
          .isEqualTo(HttpStatus.OK);
    }
    assertThat(rest.exchange("/matrix/keys/tenant-header", HttpMethod.GET, new HttpEntity<>(tenHdr), String.class).getStatusCode())
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    HttpHeaders tenClaim = new HttpHeaders();
    tenClaim.set("X-Test-Tenant-Claim", "t-claim-1");
    assertThat(rest.exchange("/matrix/keys/tenant-claim", HttpMethod.GET, new HttpEntity<>(tenClaim), String.class).getStatusCode())
        .isEqualTo(HttpStatus.OK);

    assertThat(rest.getForEntity("/matrix/keys/endpoint-a", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.getForEntity("/matrix/keys/endpoint-a", String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(rest.postForEntity("/matrix/keys/endpoint-a", null, String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.getForEntity("/matrix/keys/endpoint-b", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);

    assertThat(rest.getForEntity("/matrix/keys/global-a", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.getForEntity("/matrix/keys/global-b", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.getForEntity("/matrix/keys/global-a", String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    assertThat(rest.exchange("/matrix/keys/composite-a", HttpMethod.GET, new HttpEntity<>(alice), String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.exchange("/matrix/keys/composite-a", HttpMethod.GET, new HttpEntity<>(alice), String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(rest.exchange("/matrix/keys/composite-b", HttpMethod.GET, new HttpEntity<>(alice), String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.exchange("/matrix/keys/composite-a", HttpMethod.GET, new HttpEntity<>(bob), String.class).getStatusCode()).isEqualTo(HttpStatus.OK);

    HttpHeaders regionEu = new HttpHeaders();
    regionEu.set("X-Region", "eu-west");
    assertThat(rest.exchange("/matrix/keys/custom-bean", HttpMethod.GET, new HttpEntity<>(regionEu), String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.exchange("/matrix/keys/custom-bean", HttpMethod.GET, new HttpEntity<>(regionEu), String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(rest.exchange("/matrix/keys/spel", HttpMethod.GET, new HttpEntity<>(regionEu), String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.exchange("/matrix/keys/spel", HttpMethod.GET, new HttpEntity<>(regionEu), String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    HttpHeaders brace = new HttpHeaders();
    brace.set("X-Brace", "tenant{cluster-break}id");
    for (int i = 0; i < 2; i++) {
      assertThat(rest.exchange("/matrix/brace-key", HttpMethod.GET, new HttpEntity<>(brace), String.class).getStatusCode())
          .isEqualTo(HttpStatus.OK);
    }
    assertThat(rest.exchange("/matrix/brace-key", HttpMethod.GET, new HttpEntity<>(brace), String.class).getStatusCode())
        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
  }

  @Test
  @Order(5)
  void test05_AnnotationPrecedencePathSpecificityAndPlans() {
    HttpHeaders hClass = fromTrustedIp("10.0.0.1", "198.51.100.60");
    assertThat(rest.exchange("/matrix/class-ann/default", HttpMethod.GET, new HttpEntity<>(hClass), String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.exchange("/matrix/class-ann/default", HttpMethod.GET, new HttpEntity<>(hClass), String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    for (int i = 0; i < 3; i++) {
      assertThat(rest.exchange("/matrix/class-ann/override", HttpMethod.GET, new HttpEntity<>(hClass), String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
    assertThat(rest.exchange("/matrix/class-ann/override", HttpMethod.GET, new HttpEntity<>(hClass), String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    assertThat(rest.getForEntity("/matrix/path/wildcard/normal", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.getForEntity("/matrix/path/wildcard/normal", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.getForEntity("/matrix/path/wildcard/normal", String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    for (int i = 0; i < 4; i++) {
      assertThat(rest.getForEntity("/matrix/path/wildcard/special", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
    assertThat(rest.getForEntity("/matrix/path/wildcard/special", String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    for (int i = 0; i < 3; i++) {
      assertThat(rest.getForEntity("/matrix/path/override", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
    assertThat(rest.getForEntity("/matrix/path/override", String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    HttpHeaders free = new HttpHeaders();
    free.set("X-API-Key", "free-user");
    assertThat(rest.exchange("/matrix/plans", HttpMethod.GET, new HttpEntity<>(free), String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.exchange("/matrix/plans", HttpMethod.GET, new HttpEntity<>(free), String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    HttpHeaders pro = new HttpHeaders();
    pro.set("X-API-Key", "pro-user");
    pro.set("X-Plan", "PRO");
    for (int i = 0; i < 3; i++) {
      assertThat(rest.exchange("/matrix/plans", HttpMethod.GET, new HttpEntity<>(pro), String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
    assertThat(rest.exchange("/matrix/plans", HttpMethod.GET, new HttpEntity<>(pro), String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    ResponseEntity<String> poUnmatched =
        rest.exchange("/matrix/plan-only", HttpMethod.GET, new HttpEntity<>(free), String.class);
    assertThat(poUnmatched.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(poUnmatched.getHeaders().getFirst("X-RateLimit-Limit")).isNull();

    assertThat(rest.exchange("/matrix/plan-only", HttpMethod.GET, new HttpEntity<>(pro), String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(rest.exchange("/matrix/plan-only", HttpMethod.GET, new HttpEntity<>(pro), String.class).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
  }

  @Test
  @Order(6)
  void test06_AdminLifecycleOptimisticLockIdenticalPutAnd60PerMinActorLimit() throws Exception {
    String base = "/trafficcontrol/admin";
    assertThat(rest.getForEntity(base + "/policies", String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(rest.exchange(base + "/policies", HttpMethod.GET, new HttpEntity<>(basicAuth("alice", "pass")), String.class).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);

    HttpHeaders adminAuth = basicAuth("admin", "secret");
    ResponseEntity<String> initial =
        rest.exchange(base + "/policies", HttpMethod.GET, new HttpEntity<>(adminAuth), String.class);
    assertThat(initial.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(initial.getHeaders().getFirst(HttpHeaders.ETAG)).isEqualTo("\"1\"");

    // Create with LEAKY_BUCKET JSON alias -> 201 (v2)
    HttpHeaders putStar = basicAuth("admin", "secret");
    putStar.setContentType(MediaType.APPLICATION_JSON);
    putStar.set(HttpHeaders.IF_MATCH, "*");
    String createJson = "{\"key\":\"GLOBAL\",\"algorithm\":\"LEAKY_BUCKET\",\"rules\":[{\"id\":\"r1\",\"requests\":7,\"window\":\"1m\"}]}";
    ResponseEntity<String> created =
        rest.exchange(base + "/policies/created-ep", HttpMethod.PUT, new HttpEntity<>(createJson, putStar), String.class);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(mapper.readTree(created.getBody()).path("version").asLong()).isEqualTo(2L);

    // Update dynamic-api -> v3
    HttpHeaders putV2 = basicAuth("admin", "secret");
    putV2.setContentType(MediaType.APPLICATION_JSON);
    putV2.set(HttpHeaders.IF_MATCH, "\"2\"");
    String tightDynamic = "{\"key\":\"GLOBAL\",\"rules\":[{\"id\":\"r1\",\"requests\":2,\"window\":\"1m\"}]}";
    ResponseEntity<String> updated =
        rest.exchange(base + "/policies/dynamic-api", HttpMethod.PUT, new HttpEntity<>(tightDynamic, putV2), String.class);
    assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(mapper.readTree(updated.getBody()).path("version").asLong()).isEqualTo(3L);
    assertThat(rest.getForEntity("/matrix/dynamic", String.class).getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("2");

    // Identical PUT -> 200 OK, version unchanged (still 3!)
    HttpHeaders putV3 = basicAuth("admin", "secret");
    putV3.setContentType(MediaType.APPLICATION_JSON);
    putV3.set(HttpHeaders.IF_MATCH, "\"3\"");
    ResponseEntity<String> identicalPut =
        rest.exchange(base + "/policies/dynamic-api", HttpMethod.PUT, new HttpEntity<>(tightDynamic, putV3), String.class);
    assertThat(identicalPut.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(identicalPut.getHeaders().getFirst(HttpHeaders.ETAG)).isEqualTo("\"3\"");
    assertThat(mapper.readTree(identicalPut.getBody()).path("version").asLong()).isEqualTo(3L);

    // Delete in-use -> 409; unbound -> 204 (v4)
    HttpHeaders delV3 = basicAuth("admin", "secret");
    delV3.set(HttpHeaders.IF_MATCH, "\"3\"");
    assertThat(rest.exchange(base + "/policies/path-wild", HttpMethod.DELETE, new HttpEntity<>(delV3), String.class).getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    assertThat(rest.exchange(base + "/policies/created-ep", HttpMethod.DELETE, new HttpEntity<>(delV3), String.class).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);

    // Rollback to v1 -> v5
    HttpHeaders rbV4 = basicAuth("admin", "secret");
    rbV4.setContentType(MediaType.APPLICATION_JSON);
    rbV4.set(HttpHeaders.IF_MATCH, "\"4\"");
    ResponseEntity<String> rb =
        rest.exchange(base + "/rollback", HttpMethod.POST, new HttpEntity<>("{\"toVersion\":1}", rbV4), String.class);
    assertThat(rb.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(mapper.readTree(rb.getBody()).path("version").asLong()).isEqualTo(5L);
    assertThat(rest.getForEntity("/matrix/dynamic", String.class).getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("5");

    // Admin API 60/min built-in rate limit using admin2 actor
    HttpHeaders admin2 = basicAuth("admin2", "secret");
    for (int i = 0; i < 60; i++) {
      ResponseEntity<String> ok =
          rest.exchange(base + "/policies", HttpMethod.GET, new HttpEntity<>(admin2), String.class);
      assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
    }
    ResponseEntity<String> limited =
        rest.exchange(base + "/policies", HttpMethod.GET, new HttpEntity<>(admin2), String.class);
    assertThat(limited.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

    var auditTags =
        meterRegistry.find("trafficcontrol.requests").counters().stream()
            .flatMap(c -> c.getId().getTags().stream())
            .map(io.micrometer.core.instrument.Tag::getKey)
            .distinct()
            .toList();
    assertThat(auditTags).containsExactlyInAnyOrder("policy", "outcome", "rule", "degraded");
  }

  @Test
  @Order(7)
  void test07_HeaderStylesProblemAdaptiveLeakyBucketYamlAndCleanVCodes() throws Exception {
    new WebApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                ServletWebServerFactoryAutoConfiguration.class,
                DispatcherServletAutoConfiguration.class,
                WebMvcAutoConfiguration.class,
                TrafficControlAutoConfiguration.class))
        .withUserConfiguration(AdaptiveAndProblemController.class)
        .withPropertyValues(
            "trafficcontrol.store=local",
            "trafficcontrol.headers.style=LEGACY",
            "trafficcontrol.problem.base-uri=https://api.example.com/err/",
            "trafficcontrol.problem.expose-details=true",
            "trafficcontrol.problem.include-instance=true",
            "trafficcontrol.policies.lb.key=GLOBAL",
            "trafficcontrol.policies.lb.algorithm=LEAKY_BUCKET",
            "trafficcontrol.policies.lb.rules[0].requests=5",
            "trafficcontrol.policies.lb.rules[0].window=1m",
            "trafficcontrol.policies.adaptive-pol.key=GLOBAL",
            "trafficcontrol.policies.adaptive-pol.adaptive.enabled=true",
            "trafficcontrol.policies.adaptive-pol.adaptive.min-multiplier=0.5",
            "trafficcontrol.policies.adaptive-pol.adaptive.target-p95=100ms",
            "trafficcontrol.policies.adaptive-pol.rules[0].id=ad-r1",
            "trafficcontrol.policies.adaptive-pol.rules[0].requests=10",
            "trafficcontrol.policies.adaptive-pol.rules[0].window=1m")
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              assertThat(ctx.getBean(PolicyRegistry.class).getNamedPolicy("lb").orElseThrow().policy().algorithm())
                  .isEqualTo(Algorithm.GCRA);
              var mvc =
                  org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(ctx)
                      .build();
              var r1 = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/p/adapt")).andReturn().getResponse();
              assertThat(r1.getHeader("X-RateLimit-Limit")).isEqualTo("10");
              assertThat(r1.getHeader("RateLimit-Limit")).isNull();
              ctx.getBean(MutableAuditClock.class).advance(5_000);
              mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/p/adapt"));
              ctx.getBean(MutableAuditClock.class).advance(5_000);
              var r3 = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/p/adapt")).andReturn().getResponse();
              assertThat(r3.getHeader("X-RateLimit-Limit")).isEqualTo("7");
            });

    // Strict V-001..V-029 startup checks ALL throw clean InvalidConfigurationException directly
    assertValidationFails("V-001", "trafficcontrol.policies.BAD_NAME.rules[0].requests=1", "trafficcontrol.policies.BAD_NAME.rules[0].window=1m");
    assertValidationFails("V-002", "trafficcontrol.policies.empty.key=IP");
    assertValidationFails("V-004", "trafficcontrol.policies.r0.rules[0].requests=0", "trafficcontrol.policies.r0.rules[0].window=1m");
    assertValidationFails("V-006", "trafficcontrol.policies.w7d.rules[0].requests=5", "trafficcontrol.policies.w7d.rules[0].window=10d");
    assertValidationFails("V-009", "trafficcontrol.policies.swl.algorithm=SLIDING_WINDOW_LOG", "trafficcontrol.policies.swl.rules[0].requests=20000", "trafficcontrol.policies.swl.rules[0].window=1m");
    assertValidationFails("V-015", "trafficcontrol.fail-closed-status=400");
    assertValidationFails("V-018", "trafficcontrol.rules[0].path=/x", "trafficcontrol.rules[0].policy=missing");
    assertValidationFails("V-023", "trafficcontrol.policies.ad.adaptive.enabled=true", "trafficcontrol.policies.ad.adaptive.min-multiplier=1.5", "trafficcontrol.policies.ad.rules[0].requests=5", "trafficcontrol.policies.ad.rules[0].window=1m");
    assertValidationFails("V-025", "trafficcontrol.trusted-proxies[0]=not-a-cidr");
    assertValidationFails("V-026", "trafficcontrol.headers.style=INVALID");
    assertValidationFails("V-027", "trafficcontrol.admin.enabled=true");
    assertValidationFails("V-029", "trafficcontrol.policies.comp.key=COMPOSITE", "trafficcontrol.policies.comp.components[0]=IP", "trafficcontrol.policies.comp.rules[0].requests=5", "trafficcontrol.policies.comp.rules[0].window=1m");

    int closedPort;
    try (ServerSocket ss = new ServerSocket(0)) {
      closedPort = ss.getLocalPort();
    }
    new WebApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                ServletWebServerFactoryAutoConfiguration.class,
                DispatcherServletAutoConfiguration.class,
                WebMvcAutoConfiguration.class,
                TrafficControlAutoConfiguration.class))
        .withUserConfiguration(PlainController.class)
        .withPropertyValues(
            "trafficcontrol.store=redis",
            "trafficcontrol.fail-mode=FAIL_CLOSED",
            "trafficcontrol.fail-closed-status=503",
            "trafficcontrol.redis.url=redis://127.0.0.1:" + closedPort,
            "trafficcontrol.redis.namespace=audit503")
        .run(
            ctx -> {
              var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(ctx).build();
              var res = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/p/plain")).andReturn().getResponse();
              assertThat(res.getStatus()).isEqualTo(503);
              assertThat(res.getContentAsString()).contains("store-unavailable", "Service Unavailable");
            });

    if ("redis".equalsIgnoreCase(System.getenv("TRAFFICCONTROL_STORE"))) {
      assertThat(meterRegistry.find("trafficcontrol.breaker.state").gauge()).isNotNull();
      var conc = new ConcurrencyRule(1, Duration.ZERO, Duration.ofMillis(350));
      var r1 = rateLimitStore.tryConsume("lease-audit", "lease-pol", List.of(), 1, conc, "p1");
      assertThat(r1.allowed()).isTrue();
      assertThat(rateLimitStore.tryConsume("lease-audit", "lease-pol", List.of(), 1, conc, "p2").allowed()).isFalse();
      Thread.sleep(500);
      var r3 = rateLimitStore.tryConsume("lease-audit", "lease-pol", List.of(), 1, conc, "p3");
      assertThat(r3.allowed()).isTrue();
      rateLimitStore.release("lease-audit", "lease-pol", r3.permitId());
    }
  }

  @Test
  @Order(8)
  void test08_ValidationWarningsAdaptiveFreezeKillSwitchHttpTelemetryAndErrorDispatch() {
    // 1. V-012 warning: concurrency lease-ttl below servlet request-timeout
    var env = new MockEnvironment().withProperty("spring.mvc.async.request-timeout", "5s");
    var validator = new PolicyConfigValidator();
    var propsV12 = new TrafficControlProperties();
    var pConc = new TrafficControlProperties.PolicyConfig();
    var cc = new TrafficControlProperties.ConcurrencyConfig();
    cc.setMax(4);
    cc.setLeaseTtl("2s");
    pConc.setConcurrency(cc);
    propsV12.setPolicies(Map.of("wait-pol", pConc));
    var resV12 = validator.validate(propsV12, false, env);
    assertThat(resV12.hasErrors()).isFalse();
    assertThat(resV12.getWarnings()).anyMatch(w -> w.code().equals("V-012"));

    // 2. V-019 warning: equal-specificity overlapping patterns
    var propsV19 = new TrafficControlProperties();
    var pBasic = new TrafficControlProperties.PolicyConfig();
    var rBasic = new TrafficControlProperties.RuleConfig();
    rBasic.setRequests(5);
    rBasic.setWindow("1m");
    pBasic.setRules(List.of(rBasic));
    propsV19.setPolicies(Map.of("p1", pBasic));
    var pr1 = new TrafficControlProperties.PathRuleConfig();
    pr1.setPath("/api/*/items");
    pr1.setMethod("GET");
    pr1.setPolicy("p1");
    var pr2 = new TrafficControlProperties.PathRuleConfig();
    pr2.setPath("/api/v1/*");
    pr2.setMethod("GET");
    pr2.setPolicy("p1");
    propsV19.setRules(List.of(pr1, pr2));
    var resV19 = validator.validate(propsV19);
    assertThat(resV19.hasErrors()).isFalse();
    assertThat(resV19.getWarnings()).anyMatch(w -> w.code().equals("V-019"));

    // 3. Global adaptive kill switch (trafficcontrol.adaptive.enabled=false) & freeze=true
    for (String flag :
        List.of(
            "trafficcontrol.adaptive.enabled=false",
            "trafficcontrol.policies.adaptive-pol.adaptive.freeze=true")) {
      new WebApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  ServletWebServerFactoryAutoConfiguration.class,
                  DispatcherServletAutoConfiguration.class,
                  WebMvcAutoConfiguration.class,
                  TrafficControlAutoConfiguration.class))
          .withUserConfiguration(AdaptiveAndProblemController.class)
          .withPropertyValues(
              "trafficcontrol.store=local",
              "trafficcontrol.policies.adaptive-pol.key=GLOBAL",
              "trafficcontrol.policies.adaptive-pol.adaptive.enabled=true",
              "trafficcontrol.policies.adaptive-pol.adaptive.min-multiplier=0.5",
              "trafficcontrol.policies.adaptive-pol.adaptive.target-p95=100ms",
              "trafficcontrol.policies.adaptive-pol.rules[0].id=ad-r1",
              "trafficcontrol.policies.adaptive-pol.rules[0].requests=10",
              "trafficcontrol.policies.adaptive-pol.rules[0].window=1m",
              flag)
          .run(
              ctx -> {
                assertThat(ctx).hasNotFailed();
                var mvc =
                    org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(
                            ctx)
                        .build();
                var clock = ctx.getBean(MutableAuditClock.class);
                mvc.perform(
                    org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/p/adapt"));
                clock.advance(5_000);
                mvc.perform(
                    org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/p/adapt"));
                clock.advance(5_000);
                var r3 =
                    mvc.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                "/p/adapt"))
                        .andReturn()
                        .getResponse();
                assertThat(r3.getHeader("X-RateLimit-Limit")).isEqualTo("10");
              });
    }

    // 4. Default HttpAdaptiveTelemetry + Micrometer adaptive gauges/counters + ERROR dispatch skip
    new WebApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                ServletWebServerFactoryAutoConfiguration.class,
                DispatcherServletAutoConfiguration.class,
                WebMvcAutoConfiguration.class,
                TrafficControlAutoConfiguration.class))
        .withBean(SimpleMeterRegistry.class)
        .withUserConfiguration(DefaultTelemetryAndErrorDispatchController.class)
        .withPropertyValues(
            "trafficcontrol.store=local",
            "trafficcontrol.policies.slow-pol.key=GLOBAL",
            "trafficcontrol.policies.slow-pol.adaptive.enabled=true",
            "trafficcontrol.policies.slow-pol.adaptive.min-multiplier=0.5",
            "trafficcontrol.policies.slow-pol.adaptive.target-p95=5ms",
            "trafficcontrol.policies.slow-pol.rules[0].id=slow-r1",
            "trafficcontrol.policies.slow-pol.rules[0].requests=10",
            "trafficcontrol.policies.slow-pol.rules[0].window=1m")
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              var mvc =
                  org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(ctx)
                      .build();
              var clock = ctx.getBean(MutableAuditClock.class);
              var registry = ctx.getBean(MeterRegistry.class);

              mvc.perform(
                  org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                      "/p/slow"));
              clock.advance(5_000);
              mvc.perform(
                  org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                      "/p/slow"));
              clock.advance(5_000);
              var scaled =
                  mvc.perform(
                          org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                              "/p/slow"))
                      .andReturn()
                      .getResponse();
              assertThat(scaled.getHeader("X-RateLimit-Limit")).isEqualTo("7");
              assertThat(
                      registry
                          .find("trafficcontrol.adaptive.factor")
                          .tag("policy", "slow-pol")
                          .gauge())
                  .isNotNull()
                  .satisfies(g -> assertThat(g.value()).isEqualTo(0.7));
              assertThat(
                      registry
                          .find("trafficcontrol.adaptive.decreases")
                          .tag("policy", "slow-pol")
                          .counter())
                  .isNotNull()
                  .satisfies(c -> assertThat(c.count()).isGreaterThanOrEqualTo(1.0));
              assertThat(
                      registry
                          .find("trafficcontrol.adaptive.signal")
                          .tag("name", "p95_ms")
                          .gauge())
                  .isNotNull()
                  .satisfies(g -> assertThat(g.value()).isGreaterThanOrEqualTo(20.0));

              // ERROR dispatch must bypass rate limiting (no double-charging after quota is spent)
              var first =
                  mvc.perform(
                          org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                              "/p/err-once"))
                      .andReturn()
                      .getResponse();
              assertThat(first.getStatus()).isEqualTo(200);
              var errorDispatch =
                  mvc.perform(
                          org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                  "/p/err-once")
                              .with(
                                  req -> {
                                    req.setDispatcherType(DispatcherType.ERROR);
                                    return req;
                                  }))
                      .andReturn()
                      .getResponse();
              assertThat(errorDispatch.getStatus()).isEqualTo(200);
              assertThat(errorDispatch.getHeader("X-RateLimit-Limit")).isNull();
              var nextReq =
                  mvc.perform(
                          org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                              "/p/err-once"))
                      .andReturn()
                      .getResponse();
              assertThat(nextReq.getStatus()).isEqualTo(429);
            });
  }

  private void assertValidationFails(String code, String... props) {
    new WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(TrafficControlAutoConfiguration.class))
        .withPropertyValues("trafficcontrol.store=local")
        .withPropertyValues(props)
        .run(
            ctx -> {
              assertThat(ctx.getStartupFailure())
                  .as("Expected InvalidConfigurationException for %s", code)
                  .isInstanceOf(InvalidConfigurationException.class);
              assertThat(ctx.getStartupFailure().getMessage()).contains(code);
            });
  }

  static class MutableAuditClock implements Clock {
    private final AtomicLong now = new AtomicLong(100_000L);

    @Override
    public long nowMillis() {
      return now.get();
    }

    void advance(long ms) {
      now.addAndGet(ms);
    }
  }

  @RestController
  static class AdaptiveAndProblemController {
    @Bean
    MutableAuditClock mutableAuditClock() {
      return new MutableAuditClock();
    }

    @Bean
    AdaptiveSignalProvider overloadedSignals() {
      return policy -> new AdaptiveSignals(0.95, 0.90, 500.0, 0.10);
    }

    @GetMapping("/p/adapt")
    @RateLimitPolicy("adaptive-pol")
    public String adapt() {
      return "ok";
    }
  }

  @RestController
  static class DefaultTelemetryAndErrorDispatchController {
    @Bean
    MutableAuditClock mutableAuditClock() {
      return new MutableAuditClock();
    }

    @GetMapping("/p/slow")
    @RateLimitPolicy("slow-pol")
    public String slow() throws InterruptedException {
      Thread.sleep(25);
      return "slow";
    }

    @GetMapping("/p/err-once")
    @RateLimit(requests = 1, window = "1m", key = RateLimitKey.GLOBAL)
    public String errOnce() {
      return "ok";
    }
  }

  @RestController
  static class PlainController {
    @GetMapping("/p/plain")
    @RateLimit(requests = 5, window = "1m", key = RateLimitKey.IP)
    public String plain() {
      return "ok";
    }
  }
}
