package dev.homelabinv.core.db;

import com.zaxxer.hikari.HikariDataSource;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.DataSourceFactory;
import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import dev.homelabinv.core.repo.mapper.UuidColumnMapper;
import org.jdbi.v3.core.HandleCallback;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;

/** One open pool plus its Jdbi instance. Close it when the program exits. */
public final class Database implements AutoCloseable {
  private final HikariDataSource dataSource;
  private final Jdbi jdbi;
  private final String host;
  private final int port;
  private final String name;

  public Database(HikariDataSource dataSource, String host, int port, String name) {
    this.dataSource = dataSource;
    this.jdbi =
        Jdbi.create(dataSource)
            .installPlugin(new SqlObjectPlugin())
            .registerArgument(new UuidArgumentFactory())
            .registerColumnMapper(java.util.UUID.class, new UuidColumnMapper())
            .addCustomizer(QueryCancel.CUSTOMIZER); // FILTERS 8.6: cancellable list queries
    this.host = host;
    this.port = port;
    this.name = name;
  }

  public static Database open(AppConfig cfg, PoolPurpose purpose) {
    return open(cfg, purpose, cfg.dbName());
  }

  public static Database open(AppConfig cfg, PoolPurpose purpose, String database) {
    HikariDataSource ds =
        DataSourceFactory.create(cfg, purpose, DataSourceFactory.Account.APP, database);
    return new Database(ds, cfg.dbHost(), cfg.dbPort(), database);
  }

  public Jdbi jdbi() {
    return jdbi;
  }

  /** One service call = one READ COMMITTED transaction (SPEC 3, Java rules). */
  public <R, X extends Exception> R tx(HandleCallback<R, X> work) throws X {
    return jdbi.inTransaction(TransactionIsolationLevel.READ_COMMITTED, work);
  }

  /** {@link #tx} without a result. */
  public <X extends Exception> void useTransaction(org.jdbi.v3.core.HandleConsumer<X> work)
      throws X {
    jdbi.useTransaction(TransactionIsolationLevel.READ_COMMITTED, work);
  }

  public HikariDataSource dataSource() {
    return dataSource;
  }

  public String host() {
    return host;
  }

  public int port() {
    return port;
  }

  public String name() {
    return name;
  }

  @Override
  public void close() {
    dataSource.close();
  }
}
