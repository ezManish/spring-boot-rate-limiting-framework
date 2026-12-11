package com.example.alphatest;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.oauth2.core.ClaimAccessor;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@TestConfiguration(proxyBeanMethods = false)
class TestSecurityConfig {

  @TestConfiguration(proxyBeanMethods = false)
  static class PermitAll {
    @Bean
    SecurityFilterChain testPermitAllChain(HttpSecurity http) throws Exception {
      return http.csrf(csrf -> csrf.disable())
          .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
          .build();
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class AuditSecurity {
    @Bean
    SecurityFilterChain auditSecurityChain(HttpSecurity http) throws Exception {
      return http.csrf(csrf -> csrf.disable())
          .httpBasic(Customizer.withDefaults())
          .addFilterAfter(new TestClaimAndProxyFilter(), BasicAuthenticationFilter.class)
          .authorizeHttpRequests(
              auth ->
                  auth.requestMatchers("/trafficcontrol/admin/**")
                      .authenticated()
                      .anyRequest()
                      .permitAll())
          .build();
    }

    @Bean
    UserDetailsService auditUserDetailsService() {
      return new InMemoryUserDetailsManager(
          User.withUsername("alice").password("{noop}pass").roles("USER").build(),
          User.withUsername("bob").password("{noop}pass").roles("USER").build(),
          User.withUsername("admin")
              .password("{noop}secret")
              .roles("TRAFFICCONTROL_ADMIN", "USER")
              .build(),
          User.withUsername("admin2")
              .password("{noop}secret")
              .roles("TRAFFICCONTROL_ADMIN", "USER")
              .build());
    }
  }

  static class TestClaimAndProxyFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(
        HttpServletRequest req, HttpServletResponse res, FilterChain chain)
        throws ServletException, IOException {
      String jwtOrg = req.getHeader("X-Test-Org");
      String tenantClaim = req.getHeader("X-Test-Tenant-Claim");
      String sub = req.getHeader("X-Test-Sub");
      if (jwtOrg != null || tenantClaim != null || sub != null) {
        Map<String, Object> claims = new LinkedHashMap<>();
        if (sub != null) claims.put("sub", sub);
        if (jwtOrg != null) claims.put("org_id", jwtOrg);
        if (tenantClaim != null) claims.put("tenant_id", tenantClaim);
        var principal = new TestJwtPrincipal(sub != null ? sub : "jwt-user", claims);
        var auth =
            new AbstractAuthenticationToken(List.of(new SimpleGrantedAuthority("ROLE_USER"))) {
              @Override
              public Object getCredentials() {
                return "";
              }

              @Override
              public Object getPrincipal() {
                return principal;
              }
            };
        auth.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(auth);
      }

      String attrClaim = req.getHeader("X-Test-Attr-Org");
      if (attrClaim != null) {
        req.setAttribute("claim.org_id", attrClaim);
      }

      String simRemote = req.getHeader("X-Test-RemoteAddr");
      if (simRemote != null && !simRemote.isBlank()) {
        req =
            new HttpServletRequestWrapper(req) {
              @Override
              public String getRemoteAddr() {
                return simRemote;
              }
            };
      }
      chain.doFilter(req, res);
    }
  }

  record TestJwtPrincipal(String name, Map<String, Object> claims)
      implements Principal, ClaimAccessor {
    @Override
    public String getName() {
      return name;
    }

    @Override
    public Map<String, Object> getClaims() {
      return claims;
    }
  }
}
