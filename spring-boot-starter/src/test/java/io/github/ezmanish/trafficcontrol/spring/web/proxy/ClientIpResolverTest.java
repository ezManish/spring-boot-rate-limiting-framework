package io.github.ezmanish.trafficcontrol.spring.web.proxy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientIpResolverTest {

  @Test
  @DisplayName("Direct client without proxy uses remoteAddr")
  void testDirectClient() {
    ClientIpResolver resolver = new ClientIpResolver(List.of());
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setRemoteAddr("203.0.113.195");

    String ip = resolver.resolveClientIp(request);
    assertThat(ip).isEqualTo("203.0.113.195");
  }

  @Test
  @DisplayName("SEC-01: Untrusted remote address ignores X-Forwarded-For header")
  void testUntrustedRemoteAddressIgnoresXForwardedFor() {
    ClientIpResolver resolver = new ClientIpResolver(List.of("10.0.0.0/8"));
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setRemoteAddr("198.51.100.1"); // Not in 10.0.0.0/8!
    request.addHeader("X-Forwarded-For", "203.0.113.50, 10.0.0.1");

    String ip = resolver.resolveClientIp(request);
    // Untrusted caller cannot spoof client IP via XFF
    assertThat(ip).isEqualTo("198.51.100.1");
  }

  @Test
  @DisplayName("Trusted proxy correctly extracts rightmost untrusted hop from X-Forwarded-For")
  void testTrustedProxyExtractsClientIp() {
    ClientIpResolver resolver = new ClientIpResolver(List.of("10.0.0.0/8", "172.16.0.0/12"));
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setRemoteAddr("10.0.0.2"); // Trusted proxy
    request.addHeader("X-Forwarded-For", "198.51.100.5, 172.16.5.10");

    // 172.16.5.10 is trusted, 198.51.100.5 is the rightmost untrusted client IP
    String ip = resolver.resolveClientIp(request);
    assertThat(ip).isEqualTo("198.51.100.5");
  }

  @Test
  void repeatedLinesAndCommaListsHaveSameTrustBoundary() {
    var resolver = new ClientIpResolver(List.of("10.0.0.0/8"));
    var request = new MockHttpServletRequest();
    request.setRemoteAddr("10.0.0.2");
    request.addHeader("X-Forwarded-For", "198.51.100.22");
    request.addHeader("X-Forwarded-For", "203.0.113.99, 10.0.0.1");
    assertThat(resolver.resolveClientIp(request)).isEqualTo("203.0.113.99");
    request.addHeader("Forwarded", "for=198.51.100.22");
    assertThat(resolver.resolveClientIp(request)).isEqualTo("10.0.0.2");
  }

  @Test
  void forwardedSupportsQuotedPortsAndRejectsAmbiguousHops() {
    var resolver = new ClientIpResolver(List.of("10.0.0.0/8"));
    var request = new MockHttpServletRequest();
    request.setRemoteAddr("10.0.0.2");
    request.addHeader("Forwarded", "for=198.51.100.22");
    request.addHeader("Forwarded", "by=\"a,b;c\";For=\"[2001:db8::1]:443\",for=10.0.0.1");
    assertThat(resolver.resolveClientIp(request)).isEqualTo("2001:db8::1");
    request.addHeader("Forwarded", "for=\"203.0.113.99:1234\"");
    assertThat(resolver.resolveClientIp(request)).isEqualTo("203.0.113.99");
    request.addHeader("Forwarded", "for=unknown");
    assertThat(resolver.resolveClientIp(request)).isEqualTo("10.0.0.2");
    request.setRemoteAddr("192.0.2.3");
    assertThat(resolver.resolveClientIp(request)).isEqualTo("192.0.2.3");
  }

  @Test
  void literalParserPreservesStrictTrustBoundaries() {
    for (String invalid :
        List.of(
            "",
            "01.2.3.4",
            "0.0.00.0",
            "256.0.0.0",
            "1..2.3",
            "1.2.3",
            "1.2.3.4.",
            "1.2.3.4.5",
            "1.2.3.",
            "+1.2.3.4",
            "１.2.3.4",
            "example.com",
            "fe80::1%eth0",
            "1:2:3")) {
      assertThat(CidrMatcher.parseLiteral(invalid)).as(invalid).isNull();
    }
    var matcher = new CidrMatcher(List.of("192.0.2.128/25", "2001:db8::/32", "0.0.0.0"));
    assertThat(matcher.matches("192.0.2.127")).isFalse();
    assertThat(matcher.matches("192.0.2.255")).isTrue();
    assertThat(matcher.matches("0.0.0.0")).isTrue();
    assertThat(matcher.matches("2001:db8::1")).isTrue();
    assertThat(matcher.matches("2001:db9::1")).isFalse();
  }

  @Test
  void equivalentForwardingAddressesAgreeWithoutChangingTheSelectedKey() {
    var resolver = new ClientIpResolver(List.of("10.0.0.0/8"));
    var request = new MockHttpServletRequest();
    request.setRemoteAddr("10.0.0.1");
    request.addHeader("X-Forwarded-For", "2001:db8::1");
    request.addHeader("Forwarded", "for=\"[2001:DB8:0:0::1]:443\"");
    assertThat(resolver.resolveClientIp(request)).isEqualTo("2001:db8::1");
    request.removeHeader("Forwarded");
    request.addHeader("Forwarded", "for=\"[2001:db8::2]\"");
    assertThat(resolver.resolveClientIp(request)).isEqualTo("10.0.0.1");
  }

  @Test
  void forwardedPortMustBeInRangeOrObfuscated() {
    var resolver = new ClientIpResolver(List.of("10.0.0.0/8"));
    for (String port : List.of("0", "65535", "_node", "65536", "99999")) {
      var request = new MockHttpServletRequest();
      request.setRemoteAddr("10.0.0.1");
      request.addHeader("Forwarded", "for=\"198.51.100.9:" + port + "\"");
      assertThat(resolver.resolveClientIp(request))
          .as(port)
          .isEqualTo(List.of("65536", "99999").contains(port) ? "10.0.0.1" : "198.51.100.9");
    }
  }
}
