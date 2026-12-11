package com.example.alphatest;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignalProvider;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlAutoConfiguration;
import io.github.ezmanish.trafficcontrol.spring.validation.InvalidConfigurationException;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(
    classes = {
      AlphaTestApplication.class,
      ContextPathAndAdminAuditTest.PrefixController.class,
      TestSecurityConfig.PermitAll.class
    },
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "server.servlet.context-path=/v1",
      "trafficcontrol.policies.prefixed.key=GLOBAL",
      "trafficcontrol.policies.prefixed.rules[0].id=r1",
      "trafficcontrol.policies.prefixed.rules[0].requests=1",
      "trafficcontrol.policies.prefixed.rules[0].window=1m",
      "trafficcontrol.rules[0].path=/items",
      "trafficcontrol.rules[0].method=GET",
      "trafficcontrol.rules[0].policy=prefixed"
    })
class ContextPathAndAdminAuditTest {

    private static final String REDIS_NS =
        "audit-ctx-" + UUID.randomUUID().toString().substring(0, 8);

    @DynamicPropertySource
    static void isolateRedisNamespace(DynamicPropertyRegistry registry) {
        registry.add("trafficcontrol.redis.namespace", () -> REDIS_NS);
    }

    @Autowired TestRestTemplate rest;

    @Configuration
    @RestController
    static class PrefixController {
        @GetMapping("/items")
        public String items() { return "ok"; }
    }

    @Test
    void yamlPathRuleWorksUnderServletContextPath() {
        ResponseEntity<String> r1 = rest.getForEntity("/items", String.class);
        assertThat(r1.getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<String> r2 = rest.getForEntity("/items", String.class);
        assertThat(r2.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void storeTypoFailsWithV022InvalidConfigurationException() {
        new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TrafficControlAutoConfiguration.class))
            .withPropertyValues("trafficcontrol.store=inmemory")
            .run(ctx -> {
                assertThat(ctx.getStartupFailure())
                    .hasRootCauseInstanceOf(InvalidConfigurationException.class);
                assertThat(ctx.getStartupFailure().getMessage()).contains("V-022");
            });
    }

    @Test
    void adaptiveEnabledBootsCleanlyWithDefaultSignalProvider() {
        new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TrafficControlAutoConfiguration.class))
            .withPropertyValues(
                "trafficcontrol.store=local",
                "trafficcontrol.policies.adapt.key=IP",
                "trafficcontrol.policies.adapt.adaptive.enabled=true",
                "trafficcontrol.policies.adapt.rules[0].requests=5",
                "trafficcontrol.policies.adapt.rules[0].window=1m")
            .run(ctx -> {
                assertThat(ctx).hasNotFailed();
                assertThat(ctx).hasSingleBean(AdaptiveSignalProvider.class);
            });
    }
}
