package dev.homelabinv.core.db;

import dev.homelabinv.core.config.AppConfig;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code inv backup} (SPEC 15.4): runs {@code mysqldump} when it is on the PATH, otherwise writes a
 * Java-made dump (SHOW CREATE TABLE + INSERT batches of 500 rows, blobs as hex) from one consistent
 * snapshot. Either file restores with {@code mysql homelabinv < file.sql}.
 */
public final class BackupService {
  private static final Logger LOG = LoggerFactory.getLogger(BackupService.class);
  static final int BATCH = 500;

  /** What was written and how. */
  public record Result(Path file, String method, int tables, long rows) {}

  private final AppConfig cfg;
  private final Database db;

  public BackupService(AppConfig cfg, Database db) {
    this.cfg = cfg;
    this.db = db;
  }

  /** Writes {@code <dir>/homelabinv-<date-time>.sql[.gz]}. */
  public Result backup(Path dir, boolean gzip, boolean javaOnly) throws IOException {
    return backup(dir, gzip, javaOnly, db.name());
  }

  /** Writes {@code <dir>/<prefix>-<date-time>.sql[.gz]}. */
  public Result backup(Path dir, boolean gzip, boolean javaOnly, String prefix) throws IOException {
    Files.createDirectories(dir);
    String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss"));
    Path file = dir.resolve(prefix + "-" + stamp + ".sql" + (gzip ? ".gz" : ""));
    if (!javaOnly) {
      Path dump = findOnPath(isWindows() ? "mysqldump.exe" : "mysqldump");
      if (dump != null) {
        try {
          mysqldump(dump, file, gzip);
          return new Result(file, "mysqldump", -1, -1);
        } catch (IOException e) {
          LOG.warn("mysqldump failed ({}); writing a Java dump instead", e.getMessage());
          Files.deleteIfExists(file);
        }
      }
    }
    try (OutputStream raw = Files.newOutputStream(file);
        OutputStream os = gzip ? new GZIPOutputStream(raw) : raw;
        Writer w = new BufferedWriter(new OutputStreamWriter(os, StandardCharsets.UTF_8))) {
      long[] counts = javaDump(w);
      return new Result(file, "java", (int) counts[0], counts[1]);
    }
  }

  static boolean isWindows() {
    return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
  }

  static Path findOnPath(String exe) {
    String path = System.getenv("PATH");
    if (path == null) {
      return null;
    }
    for (String d : path.split(java.io.File.pathSeparator)) {
      Path p = Path.of(d, exe);
      if (Files.isExecutable(p)) {
        return p;
      }
    }
    return null;
  }

  /** The password goes in a 0600 defaults file, never on the command line. */
  void mysqldump(Path exe, Path file, boolean gzip) throws IOException {
    Path defaults = Files.createTempFile("hlinv-dump", ".cnf");
    try {
      try {
        Files.setPosixFilePermissions(defaults, PosixFilePermissions.fromString("rw-------"));
      } catch (UnsupportedOperationException e) {
        // Windows: the temp folder is already per-user
      }
      StringBuilder cnf = new StringBuilder("[client]\n");
      cnf.append("host=").append(cfg.dbHost()).append('\n');
      cnf.append("port=").append(cfg.dbPort()).append('\n');
      cnf.append("user=").append(cfg.dbUser()).append('\n');
      cnf.append("password=\"")
          .append(cfg.dbPassword().replace("\\", "\\\\").replace("\"", "\\\""))
          .append("\"\n");
      cfg.sslCa().ifPresent(ca -> cnf.append("ssl-ca=").append(ca).append('\n'));
      Files.writeString(defaults, cnf.toString());
      List<String> cmd =
          List.of(
              exe.toString(),
              "--defaults-extra-file=" + defaults,
              "--single-transaction",
              "--hex-blob",
              "--no-tablespaces",
              "--skip-triggers",
              "--default-character-set=utf8mb4",
              db.name());
      Path tmp = Files.createTempFile(file.getParent(), "dump", ".tmp");
      Process p =
          new ProcessBuilder(cmd)
              .redirectOutput(tmp.toFile())
              .redirectError(ProcessBuilder.Redirect.PIPE)
              .start();
      String err;
      try {
        err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(6, TimeUnit.HOURS)) {
          p.destroyForcibly();
          throw new IOException("mysqldump timed out");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        p.destroyForcibly();
        throw new IOException("interrupted", e);
      }
      if (p.exitValue() != 0) {
        Files.deleteIfExists(tmp);
        throw new IOException("mysqldump exit " + p.exitValue() + ": " + err.strip());
      }
      if (gzip) {
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
          Files.copy(tmp, out);
        }
        Files.delete(tmp);
      } else {
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(defaults);
    }
  }

  /** Returns {tables, rows}. */
  long[] javaDump(Writer w) throws IOException {
    try {
      return dump(w);
    } catch (IOException | RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new IOException(e);
    }
  }

  private long[] dump(Writer w) throws Exception {
    return db.jdbi()
        .withHandle(
            h -> {
              Connection c = h.getConnection();
              long tables = 0;
              long rows = 0;
              boolean auto = c.getAutoCommit();
              try (Statement st = c.createStatement()) {
                st.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ");
                c.setAutoCommit(false);
                st.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
                w.write(
                    "-- HomelabInv Java dump of `"
                        + db.name()
                        + "`, "
                        + java.time.Instant.now()
                        + "\n");
                w.write(
                    "/*!40101 SET NAMES utf8mb4 */;\nSET FOREIGN_KEY_CHECKS=0;\nSET UNIQUE_CHECKS=0;\nSET time_zone='+00:00';\n\n");
                List<String> names = new ArrayList<>();
                try (ResultSet rs =
                    st.executeQuery("SHOW FULL TABLES WHERE Table_type = 'BASE TABLE'")) {
                  while (rs.next()) {
                    names.add(rs.getString(1));
                  }
                }
                for (String t : names) {
                  tables++;
                  rows += table(c, t, w);
                }
                w.write("SET FOREIGN_KEY_CHECKS=1;\nSET UNIQUE_CHECKS=1;\n");
                c.commit();
              } catch (java.sql.SQLException e) {
                throw new IOException(e);
              } finally {
                try {
                  c.setAutoCommit(auto);
                } catch (java.sql.SQLException e) {
                  LOG.debug("autocommit reset", e);
                }
              }
              return new long[] {tables, rows};
            });
  }

  static String q(String ident) {
    return "`" + ident.replace("`", "``") + "`";
  }

  long table(Connection c, String t, Writer w) throws java.sql.SQLException, IOException {
    try (Statement st = c.createStatement()) {
      st.execute("SET time_zone='+00:00'");
      try (ResultSet rs = st.executeQuery("SHOW CREATE TABLE " + q(t))) {
        rs.next();
        w.write("DROP TABLE IF EXISTS " + q(t) + ";\n" + rs.getString(2) + ";\n\n");
      }
      Set<String> generated = new java.util.HashSet<>();
      try (var ps =
          c.prepareStatement(
              "SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE()"
                  + " AND TABLE_NAME = ? AND (EXTRA LIKE '%VIRTUAL GENERATED%'"
                  + " OR EXTRA LIKE '%STORED GENERATED%')")) {
        ps.setString(1, t);
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            generated.add(rs.getString(1));
          }
        }
      }
      long n = 0;
      try (ResultSet rs = st.executeQuery("SELECT * FROM " + q(t))) {
        ResultSetMetaData md = rs.getMetaData();
        List<Integer> cols = new ArrayList<>();
        StringBuilder head = new StringBuilder("INSERT INTO " + q(t) + " (");
        for (int i = 1; i <= md.getColumnCount(); i++) {
          if (generated.contains(md.getColumnName(i))) {
            continue;
          }
          head.append(cols.isEmpty() ? "" : ", ").append(q(md.getColumnName(i)));
          cols.add(i);
        }
        head.append(") VALUES\n");
        int inBatch = 0;
        while (rs.next()) {
          w.write(inBatch == 0 ? head.toString() : ",\n");
          w.write('(');
          for (int k = 0; k < cols.size(); k++) {
            if (k > 0) {
              w.write(',');
            }
            w.write(literal(rs, cols.get(k), md.getColumnType(cols.get(k))));
          }
          w.write(')');
          n++;
          if (++inBatch == BATCH) {
            w.write(";\n");
            inBatch = 0;
          }
        }
        if (inBatch > 0) {
          w.write(";\n");
        }
      }
      w.write('\n');
      return n;
    }
  }

  static String literal(ResultSet rs, int i, int type) throws java.sql.SQLException {
    switch (type) {
      case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> {
        byte[] b = rs.getBytes(i);
        return b == null ? "NULL" : b.length == 0 ? "''" : "0x" + HexFormat.of().formatHex(b);
      }
      case Types.BIT, Types.BOOLEAN -> {
        boolean v = rs.getBoolean(i);
        return rs.wasNull() ? "NULL" : v ? "1" : "0";
      }
      case Types.TINYINT,
          Types.SMALLINT,
          Types.INTEGER,
          Types.BIGINT,
          Types.DECIMAL,
          Types.NUMERIC,
          Types.REAL,
          Types.FLOAT,
          Types.DOUBLE -> {
        String s = rs.getString(i);
        return s == null ? "NULL" : s;
      }
      default -> {
        String s = rs.getString(i);
        return s == null ? "NULL" : str(s);
      }
    }
  }

  static String str(String s) {
    StringBuilder sb = new StringBuilder(s.length() + 2).append('\'');
    for (int k = 0; k < s.length(); k++) {
      char ch = s.charAt(k);
      switch (ch) {
        case '\\' -> sb.append("\\\\");
        case '\'' -> sb.append("\\'");
        case '\0' -> sb.append("\\0");
        case '\n' -> sb.append("\\n");
        case '\r' -> sb.append("\\r");
        case 26 -> sb.append("\\Z");
        default -> sb.append(ch);
      }
    }
    return sb.append('\'').toString();
  }
}
