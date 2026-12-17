package dev.homelabinv.core.repo;

import java.util.Optional;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** Writes to {@code local_users}, the built-in logins (V18). Reads go through AuthUserDao. */
public interface LocalUserDao {
  @SqlUpdate("INSERT INTO local_users (username, password_hash) VALUES (:u, :h)")
  @GetGeneratedKeys("id")
  long insert(@Bind("u") String username, @Bind("h") String passwordHash);

  @SqlUpdate("UPDATE local_users SET password_hash = :h WHERE id = :id")
  int setHash(@Bind("id") long id, @Bind("h") String passwordHash);

  @SqlQuery("SELECT id FROM local_users WHERE username = :u")
  Optional<Long> idOf(@Bind("u") String username);
}
