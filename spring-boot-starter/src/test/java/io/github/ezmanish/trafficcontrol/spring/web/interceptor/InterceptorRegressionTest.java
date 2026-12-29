package io.github.ezmanish.trafficcontrol.spring.web.interceptor;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ezmanish.trafficcontrol.core.api.FailMode;
import io.github.ezmanish.trafficcontrol.core.api.RateLimitKey;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitContext;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyCompiler;
import io.github.ezmanish.trafficcontrol.spring.web.proxy.ClientIpResolver;
import io.github.ezmanish.trafficcontrol.spring.web.resolver.CompositeKeyResolverService;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class InterceptorRegressionTest {
  @Test
  void simpleIpLookupSkipsEnumerationButPreservesPlanAndResolverInputs() {
    var policy = new TrafficControlProperties.PolicyConfig();
    policy.setKey(RateLimitKey.IP);
    var ip = PolicyCompiler.compile("api", policy, FailMode.FAIL_OPEN);
    try (var interceptor =
        new RateLimitInterceptor(
            new TrafficControlProperties(),
            null,
            null,
            null,
            new ClientIpResolver(),
            new CompositeKeyResolverService(),
            null,
            null,
            Map.of("custom", ctx -> ctx.header("x-tier")))) {
      var plain =
          new MockHttpServletRequest() {
            @Override
            public java.util.Enumeration<String> getHeaderNames() {
              throw new AssertionError("unnecessary header enumeration");
            }

            @Override
            public java.util.Enumeration<String> getAttributeNames() {
              throw new AssertionError("unnecessary attribute enumeration");
            }
          };
      assertThat(interceptor.buildRateLimitContext(plain, ip).clientIp())
          .isEqualTo(plain.getRemoteAddr());
      for (String name : java.util.List.of("claim.plan", "jwt.plan")) {
        var req = new MockHttpServletRequest();
        req.setAttribute(name, "PRO");
        req.addHeader("X-Tier", "CUSTOM");
        assertThat(interceptor.resolvePlan(ip, interceptor.buildRateLimitContext(req, ip)))
            .isEqualTo("PRO");
        policy.setPlanResolver("custom");
        var custom = PolicyCompiler.compile("api", policy, FailMode.FAIL_OPEN);
        assertThat(interceptor.resolvePlan(custom, interceptor.buildRateLimitContext(req, custom)))
            .isEqualTo("CUSTOM");
      }
    }
  }

  @Test
  void singleResolverRequiresExplicitPolicyBinding() {
    var policy = new TrafficControlProperties.PolicyConfig();
    var ctx = RateLimitContext.builder().claims(Map.of("plan", "FREE")).build();
    try (var interceptor =
        new RateLimitInterceptor(
            new TrafficControlProperties(),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            Map.of("custom", ignored -> Optional.of("PRO")))) {
      assertThat(
              interceptor.resolvePlan(
                  PolicyCompiler.compile("api", policy, FailMode.FAIL_OPEN), ctx))
          .isEqualTo("FREE");
      policy.setPlanResolver("custom");
      assertThat(
              interceptor.resolvePlan(
                  PolicyCompiler.compile("api", policy, FailMode.FAIL_OPEN), ctx))
          .isEqualTo("PRO");
    }
  }

  @Test
  void latencySamplesRepresentBothHalvesOfBusyInterval() {
    var telemetry = new HttpAdaptiveTelemetry(100);
    for (int i = 0; i < 4096; i++) {
      telemetry.onRequestStart();
      telemetry.onRequestComplete(200, (i < 2048 ? 500L : 5L) * 1_000_000);
    }
    assertThat(telemetry.sample("api").p95Ms()).isEqualTo(500);
    assertThat(telemetry.sample("api").p95Ms()).isZero();
  }
}
