package dev.homelabinv.core.util;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** IP literal checks without DNS lookups (SPEC 2.1 primary_ip). */
public final class IpAddresses {
  private IpAddresses() {}

  public static boolean valid(String s) {
    if (s == null || s.isBlank() || s.length() > 45) {
      return false;
    }
    String t = s.trim();
    boolean v4 = t.matches("\\d{1,3}(\\.\\d{1,3}){3}");
    boolean v6 = t.contains(":") && t.matches("[0-9A-Fa-f:.]+");
    if (!v4 && !v6) {
      return false; // never let InetAddress resolve a host name
    }
    if (v4) {
      for (String part : t.split("\\.")) {
        if (Integer.parseInt(part) > 255) {
          return false;
        }
      }
    }
    try {
      InetAddress.getByName(t);
      return true;
    } catch (UnknownHostException e) {
      return false;
    }
  }
}
