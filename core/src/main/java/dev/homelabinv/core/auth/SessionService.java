package dev.homelabinv.core.auth;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.error.AuthException;
import dev.homelabinv.core.error.AuthException.Reason;
import dev.homelabinv.core.repo.AppUserDao;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.UserSessionDao;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * "Remember me" and CLI identity (SPEC 12.2, 14.2 step 5): a random 32-byte token lives in the
 * config file, its SHA-256 in user_sessions. A session is valid only while the auth user still
 * exists and the app user is active; that is re-checked every time it is resumed.
 */
public final class SessionService {
  public static final Duration LIFETIME = Duration.ofDays(90);
  private static final SecureRandom RANDOM = new SecureRandom();

  private final Database db;
  private final AuthService auth;

  public SessionService(Database db, AuthService auth) {
    this.db = db;
    this.auth = auth;
  }

  /** Creates a session and returns the plain token (store it in the config file). */
  public String create(AppUser user, String host) {
    byte[] raw = new byte[32];
    RANDOM.nextBytes(raw);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    db.tx(
        h -> {
          h.attach(UserSessionDao.class).deleteExpired();
          h.attach(UserSessionDao.class)
              .insert(
                  Ids.newId(),
                  user.id(),
                  hash(token),
                  host,
                  Timestamp.from(Instant.now().plus(LIFETIME)));
          return null;
        });
    return token;
  }

  /** The user behind a token, or an AuthException(SESSION_INVALID) if it no longer counts. */
  public AppUser resume(String token) {
    if (token == null || token.isBlank()) {
      throw new AuthException(Reason.NOT_LOGGED_IN, "Not logged in. Run: inv login");
    }
    String hash = hash(token.trim());
    return db.tx(
        h -> {
          UserSessionDao sessions = h.attach(UserSessionDao.class);
          Optional<UUID> userId = sessions.findUser(hash);
          Optional<AppUser> user = userId.flatMap(id -> h.attach(AppUserDao.class).findById(id));
          boolean authUserExists =
              user.isPresent()
                  && h.attach(AppUserDao.class)
                      .authSource(user.get().id())
                      .filter(auth.config().mode().source()::equals)
                      .isPresent()
                  && auth.users(h)
                      .findById(user.get().authUserId())
                      .filter(AuthUser::active)
                      .isPresent();
          if (user.isEmpty() || !user.get().active() || !authUserExists) {
            sessions.delete(hash);
            throw new AuthException(
                Reason.SESSION_INVALID, "Your saved login is no longer valid. Log in again.");
          }
          sessions.touch(hash);
          return user.get();
        });
  }

  public void revoke(String token) {
    if (token != null && !token.isBlank()) {
      db.jdbi().useExtension(UserSessionDao.class, d -> d.delete(hash(token.trim())));
    }
  }

  static String hash(String token) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
