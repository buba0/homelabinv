package dev.homelabinv.core.repo;

import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** sequences: MySQL has none, so a row locked with FOR UPDATE (SPEC 3 rule 6). */
public interface SequenceDao {
  @SqlQuery("SELECT next_val FROM sequences WHERE name = :n FOR UPDATE")
  long lockNext(@Bind("n") String name);

  @SqlUpdate("UPDATE sequences SET next_val = :v WHERE name = :n")
  void set(@Bind("n") String name, @Bind("v") long nextVal);
}
