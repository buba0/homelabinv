package dev.homelabinv.core.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.pool.HikariPool;
import dev.homelabinv.core.error.DatabaseUnavailableException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/** Builds the JDBC URL and the Hikari pool from the config (SPEC 14.4). */
public final class DataSourceFactory {
  private DataSourceFactory() {}

  /** Which MySQL account to log in with. */
  public enum Account {
    APP,
    MIGRATE
  }

  public static String jdbcUrl(AppConfig cfg, String database) {
    StringBuilder url =
        new StringBuilder("jdbc:mysql://")
            .append(cfg.dbHost())
            .append(':')
            .append(cfg.dbPort())
            .append('/')
            .append(database)
            .append("?sslMode=")
            .append(cfg.sslMode())
            .append("&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true")
            .append("&characterEncoding=UTF-8&useUnicode=true")
            .append("&rewriteBatchedStatements=true&cachePrepStmts=true&useServerPrepStmts=true")
            .append("&tcpKeepAlive=true&connectTimeout=5000&socketTimeout=30000");
    cfg.sslCa()
        .ifPresent(
            ca ->
                url.append("&trustCertificateKeyStoreUrl=")
                    .append(enc(Path.of(ca).toUri().toString()))
                    .append("&trustCertificateKeyStoreType=PEM"));
    return url.toString();
  }

  public static HikariDataSource create(AppConfig cfg, PoolPurpose purpose) {
    return create(cfg, purpose, Account.APP, cfg.dbName());
  }

  public static HikariDataSource create(
      AppConfig cfg, PoolPurpose purpose, Account account, String database) {
    HikariConfig hc = new HikariConfig();
    hc.setPoolName("homelabinv-" + purpose.name().toLowerCase(java.util.Locale.ROOT));
    hc.setJdbcUrl(jdbcUrl(cfg, database));
    if (account == Account.MIGRATE && cfg.migrateUser().isPresent()) {
      hc.setUsername(cfg.migrateUser().get());
      hc.setPassword(cfg.migratePassword());
    } else {
      hc.setUsername(cfg.dbUser());
      hc.setPassword(cfg.dbPassword());
    }
    hc.setMaximumPoolSize(purpose.poolSize());
    hc.setMinimumIdle(1);
    hc.setConnectionTimeout(5000);
    hc.setKeepaliveTime(120_000);
    hc.setMaxLifetime(1_700_000);
    hc.setValidationTimeout(3000);
    hc.setInitializationFailTimeout(1); // fail fast instead of retrying in the background
    try {
      return new HikariDataSource(hc);
    } catch (HikariPool.PoolInitializationException e) {
      Throwable root = e;
      while (root.getCause() != null) {
        root = root.getCause();
      }
      throw new DatabaseUnavailableException(
          "Cannot connect to MySQL at "
              + cfg.dbHost()
              + ":"
              + cfg.dbPort()
              + "/"
              + database
              + ": "
              + root.getMessage(),
          e);
    }
  }

  private static String enc(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }
}
