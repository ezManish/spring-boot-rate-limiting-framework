package io.github.ezmanish.trafficcontrol.spring.web.proxy;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;

/**
 * Extracts client IP address honoring trusted proxies to prevent X-Forwarded-For spoofing (SEC-01).
 */
public class ClientIpResolver {

  private final CidrMatcher trustedProxiesMatcher;

  public ClientIpResolver(List<String> trustedProxies) {
    this.trustedProxiesMatcher = new CidrMatcher(trustedProxies);
  }

  public ClientIpResolver() {
    this(List.of());
  }

  public String resolveClientIp(HttpServletRequest request) {
    String remoteAddr = request.getRemoteAddr();
    if (remoteAddr == null) {
      return "127.0.0.1";
    }

    // If the immediate connection does not come from a trusted proxy, do NOT trust X-Forwarded-For
    if (!trustedProxiesMatcher.matches(remoteAddr)) {
      return remoteAddr;
    }

    var xff = request.getHeaders("X-Forwarded-For");
    var forwarded = request.getHeaders("Forwarded");
    boolean hasXff = xff != null && xff.hasMoreElements();
    boolean hasForwarded = forwarded != null && forwarded.hasMoreElements();
    if (!hasXff && !hasForwarded) return remoteAddr;
    String client = walk(hasXff ? xff : forwarded, !hasXff, remoteAddr);
    // Never let a client-supplied second header family override the proxy's chain.
    if (hasXff
        && hasForwarded
        && !java.util.Arrays.equals(
            CidrMatcher.parseLiteral(client),
            CidrMatcher.parseLiteral(walk(forwarded, true, remoteAddr)))) {
      return remoteAddr;
    }
    return client;
  }

  private String walk(java.util.Enumeration<String> lines, boolean standard, String remote) {
    List<String> hops = new ArrayList<>();
    while (lines.hasMoreElements()) {
      String line = lines.nextElement();
      if (standard) {
        List<String> elements = splitOutsideQuotes(line, ',');
        if (elements.isEmpty()) return remote;
        hops.addAll(elements);
      } else if (line.indexOf(',') < 0) {
        hops.add(line);
      } else {
        java.util.Collections.addAll(hops, line.split(",", -1));
      }
    }
    String hop = remote;
    for (int i = hops.size() - 1; i >= 0; i--) {
      hop = standard ? forwardedFor(hops.get(i)) : hops.get(i).trim();
      byte[] address = CidrMatcher.parseLiteral(hop);
      if (address == null) return remote;
      if (!trustedProxiesMatcher.matchesBytes(address)) return hop;
    }
    return hop;
  }

  private static List<String> splitOutsideQuotes(String value, char separator) {
    List<String> parts = new ArrayList<>();
    boolean quoted = false;
    int start = 0;
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (quoted && c == '\\') i++;
      else if (c == '"') quoted = !quoted;
      else if (!quoted && c == separator) {
        parts.add(value.substring(start, i));
        start = i + 1;
      }
    }
    if (quoted) return List.of();
    parts.add(value.substring(start));
    return parts;
  }

  private static final java.util.regex.Pattern NODE =
      java.util.regex.Pattern.compile(
          "(?:\\[([0-9a-fA-F.]*:[0-9a-fA-F:.]*)\\]|([0-9.]+))(?::([0-9]{1,5}|_[\\w.-]+))?");

  private static String forwardedFor(String element) {
    String ip = null;
    for (String pair : splitOutsideQuotes(element, ';')) {
      int equals = pair.indexOf('=');
      if (equals < 1) return null;
      if (!pair.substring(0, equals).trim().equalsIgnoreCase("for")) continue;
      if (ip != null) return null;
      String value = pair.substring(equals + 1).trim();
      if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
        value = value.substring(1, value.length() - 1);
      }
      var node = NODE.matcher(value);
      if (!node.matches()) return null;
      String port = node.group(3);
      if (port != null && !port.startsWith("_") && Integer.parseInt(port) > 65535) return null;
      ip = node.group(1) != null ? node.group(1) : node.group(2);
    }
    return ip;
  }
}
