package dev.homelabinv.core.service;

import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.domain.Source;
import java.net.InetAddress;
import java.util.UUID;

/** Who is calling a service, from where. Passed to every write. */
public record Actor(UUID userId, String username, Role role, Source source, String host) {
  public static Actor of(AppUser u, Source source) {
    return new Actor(u.id(), u.username(), u.role(), source, localHost());
  }

  /** The scheduler and migrations: no user, full rights. */
  public static Actor system() {
    return new Actor(null, "system", Role.ADMIN, Source.SYSTEM, localHost());
  }

  public static String localHost() {
    try {
      String h = InetAddress.getLocalHost().getHostName();
      return h.length() > 80 ? h.substring(0, 80) : h;
    } catch (java.net.UnknownHostException e) {
      return "unknown";
    }
  }
}
