package io.github.ezmanish.trafficcontrol.spring.web.proxy;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Validates and matches IP addresses against configured CIDR blocks (e.g. "10.0.0.0/8",
 * "192.168.1.0/24").
 */
public class CidrMatcher {

  private static final Pattern IPV6_CHARS = Pattern.compile("[0-9a-fA-F:.]+");
  private final List<CidrRange> ranges = new ArrayList<>();

  public CidrMatcher(List<String> cidrs) {
    if (cidrs != null) {
      for (String cidr : cidrs) {
        ranges.add(parseCidr(cidr.trim()));
      }
    }
  }

  public boolean matches(String ip) {
    if (ip == null || ranges.isEmpty()) {
      return false;
    }
    return matchesBytes(parseLiteral(ip.trim()));
  }

  boolean matchesBytes(byte[] address) {
    if (address == null) return false;
    for (CidrRange range : ranges) {
      if (range.matches(address)) return true;
    }
    return false;
  }

  /** Parse a numeric address without DNS or allocating a regex and substrings per octet. */
  static byte[] parseLiteral(String value) {
    if (value == null || value.length() > 45) return null;
    if (value.indexOf(':') >= 0) {
      if (!IPV6_CHARS.matcher(value).matches()) return null;
      try {
        return InetAddress.getByName(value).getAddress();
      } catch (UnknownHostException invalid) {
        return null;
      }
    }
    byte[] bytes = new byte[4];
    int part = 0, number = 0, digits = 0;
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c == '.') {
        if (digits == 0 || part == 3) return null;
        bytes[part++] = (byte) number;
        number = digits = 0;
      } else {
        if (c < '0' || c > '9' || digits == 3 || (digits > 0 && number == 0)) return null;
        number = number * 10 + (c - '0');
        if (number > 255) return null;
        digits++;
      }
    }
    if (part != 3 || digits == 0) return null;
    bytes[3] = (byte) number;
    return bytes;
  }

  public static boolean isValidCidr(String cidr) {
    try {
      parseCidr(cidr);
      return true;
    } catch (Exception e) {
      return false;
    }
  }

  private static CidrRange parseCidr(String cidr) {
    int slashIdx = cidr.indexOf('/');
    byte[] address = parseLiteral(slashIdx < 0 ? cidr : cidr.substring(0, slashIdx));
    if (address == null) throw new IllegalArgumentException("Invalid IP address: " + cidr);
    int maxBits = address.length * 8;
    int prefix = slashIdx < 0 ? maxBits : Integer.parseInt(cidr.substring(slashIdx + 1));
    if (prefix < 0 || prefix > maxBits) {
      throw new IllegalArgumentException("Invalid CIDR prefix length: " + prefix);
    }
    return new CidrRange(address, prefix);
  }

  private static class CidrRange {
    private final byte[] networkBytes;
    private final int prefixLength;

    CidrRange(byte[] networkBytes, int prefixLength) {
      this.networkBytes = networkBytes;
      this.prefixLength = prefixLength;
    }

    boolean matches(byte[] ipBytes) {
      if (ipBytes.length != networkBytes.length) {
        return false;
      }

      int fullBytes = prefixLength / 8;
      for (int i = 0; i < fullBytes; i++) {
        if (ipBytes[i] != networkBytes[i]) {
          return false;
        }
      }

      int remainingBits = prefixLength % 8;
      if (remainingBits > 0) {
        int mask = (0xFF << (8 - remainingBits)) & 0xFF;
        return (ipBytes[fullBytes] & mask) == (networkBytes[fullBytes] & mask);
      }

      return true;
    }
  }
}
