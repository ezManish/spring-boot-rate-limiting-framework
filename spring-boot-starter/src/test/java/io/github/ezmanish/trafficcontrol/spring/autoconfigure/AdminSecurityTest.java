package io.github.ezmanish.trafficcontrol.spring.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.servletapi.SecurityContextHolderAwareRequestFilter;

class AdminSecurityTest {
  @Test
  void unrelatedChainCannotSatisfyAdminValidation() {
    try (var context = new GenericApplicationContext()) {
      context.registerBean(
          DefaultSecurityFilterChain.class,
          () ->
              new DefaultSecurityFilterChain(
                  request -> request.getServletPath().startsWith("/internal/"),
                  new SecurityContextHolderAwareRequestFilter()));
      context.refresh();
      assertThat(TrafficControlAutoConfiguration.AdminSecurity.covers(context, "/admin")).isFalse();
      assertThat(TrafficControlAutoConfiguration.AdminSecurity.covers(context, "/internal"))
          .isTrue();
    }
  }

  @Test
  void coverageNormalizesBaseAndChecksRollback() {
    for (boolean rollback : new boolean[] {true, false}) {
      try (var context = new GenericApplicationContext()) {
        context.registerBean(
            DefaultSecurityFilterChain.class,
            () ->
                new DefaultSecurityFilterChain(
                    r ->
                        java.util.List.of(
                                    "/admin/policies", "/admin/policies/example", "/admin/audit")
                                .contains(r.getServletPath())
                            || (rollback && "/admin/rollback".equals(r.getServletPath())),
                    new SecurityContextHolderAwareRequestFilter()));
        context.refresh();
        assertThat(TrafficControlAutoConfiguration.AdminSecurity.covers(context, "/admin/"))
            .isEqualTo(rollback);
        assertThat(TrafficControlAutoConfiguration.AdminSecurity.covers(context, "/admin"))
            .isEqualTo(rollback);
      }
    }
  }
}
