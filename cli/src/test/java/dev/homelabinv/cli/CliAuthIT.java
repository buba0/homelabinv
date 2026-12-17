package dev.homelabinv.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.password4j.Password;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.db.Migrator;
import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/** inv login / whoami / users / logout end to end, with SPEC 11.1 exit codes. */
@Testcontainers
class CliAuthIT {
  @Container
  static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4").withDatabaseName("scratch");

  @TempDir static Path dir;

  record Run(int code, String out, String err) {}

  static Run inv(String stdin, String... args) {
    picocli.CommandLine cl =
        Inv.commandLine(new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)));
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out));
    cl.setErr(new PrintWriter(err));
    return new Run(cl.execute(args), out.toString(), err.toString());
  }

  static Path config(String name, String dbName) throws Exception {
    Path f = dir.resolve(name + ".properties");
    Files.writeString(
        f,
        "db.host="
            + MYSQL.getHost()
            + "\ndb.port="
            + MYSQL.getMappedPort(3306)
            + "\ndb.name="
            + dbName
            + "\ndb.user=homelabinv_app\ndb.password=app-pw\n"
            + "auth.mode=external-table\nauth.db=auth\nauth.table=users\n");
    return f;
  }

  @BeforeAll
  static void setUp() throws Exception {
    String url =
        "jdbc:mysql://"
            + MYSQL.getHost()
            + ":"
            + MYSQL.getMappedPort(3306)
            + "/?sslMode=REQUIRED&allowMultiQueries=true";
    try (Connection c = DriverManager.getConnection(url, "root", MYSQL.getPassword());
        Statement st = c.createStatement()) {
      st.execute(
          "CREATE DATABASE auth; CREATE TABLE auth.users ("
              + " id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,"
              + " username VARCHAR(48) NOT NULL UNIQUE, password_hash VARCHAR(255) NOT NULL,"
              + " created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP);"
              + "CREATE DATABASE homelabinv;"
              + "CREATE USER 'homelabinv_app'@'%' IDENTIFIED BY 'app-pw' REQUIRE SSL;"
              + "GRANT SELECT, INSERT, UPDATE, DELETE ON homelabinv.* TO 'homelabinv_app'@'%';"
              + "GRANT SELECT ON scratch.* TO 'homelabinv_app'@'%';"
              + "GRANT SELECT (id, username, password_hash) ON auth.users"
              + " TO 'homelabinv_app'@'%';");
      for (String u : new String[] {"marek", "anna", "piotr"}) {
        st.execute(
            "INSERT INTO auth.users (username, password_hash) VALUES ('"
                + u
                + "', '"
                + Password.hash(u + "-pw").withBcrypt().getResult()
                + "')");
      }
    }
    Migrator.migrate(
        AppConfig.load(
            null,
            Map.of(
                "HLINV_DB_HOST", MYSQL.getHost(),
                "HLINV_DB_PORT", String.valueOf(MYSQL.getMappedPort(3306)),
                "HLINV_DB_USER", "root",
                "HLINV_DB_PASSWORD", MYSQL.getPassword())));
  }

  @Test
  void fullFlow() throws Exception {
    Path marek = config("marek", "homelabinv");
    Path anna = config("anna", "homelabinv");

    Run r = inv("marek-pw\n", "--config", marek.toString(), "login", "marek", "--password-stdin");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("Logged in as marek (Admin)");
    String saved = Files.readString(marek);
    assertThat(saved).contains("cli.user=marek").contains("session.token=");

    assertThat(inv("", "--config", marek.toString(), "whoami").out()).contains("marek (Admin)");

    // wrong password: exit 2, same message as unknown user
    r = inv("nope\n", "--config", anna.toString(), "login", "anna", "--password-stdin");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("Wrong username or password.");
    r = inv("nope\n", "--config", anna.toString(), "login", "ghost", "--password-stdin");
    assertThat(r.err()).contains("Wrong username or password.");

    r = inv("anna-pw\n", "--config", anna.toString(), "login", "anna", "--password-stdin");
    assertThat(r.out()).contains("anna (Viewer)");

    // a viewer can't grant roles
    r = inv("", "--config", anna.toString(), "users", "grant", "piotr", "editor");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("viewer");

    r = inv("", "--config", marek.toString(), "users", "grant", "piotr", "editor");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("piotr is editor");

    r = inv("", "--config", marek.toString(), "users", "grant", "nobody", "editor");
    assertThat(r.code()).isEqualTo(Inv.NOT_FOUND);

    r = inv("", "--config", marek.toString(), "users", "grant", "piotr", "boss");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);

    r = inv("", "--config", marek.toString(), "--json", "users", "ls");
    assertThat(r.out()).contains("\"username\" : \"piotr\"").contains("\"role\" : \"editor\"");

    // disabling anna kills her saved login
    assertThat(inv("", "--config", marek.toString(), "users", "disable", "anna").code()).isZero();
    r = inv("", "--config", anna.toString(), "whoami");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("no longer valid");

    // the last admin can't demote themself
    r = inv("", "--config", marek.toString(), "users", "grant", "marek", "viewer");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("last active admin");

    assertThat(inv("", "--config", marek.toString(), "logout").code()).isZero();
    assertThat(Files.readString(marek)).doesNotContain("session.token");
    r = inv("", "--config", marek.toString(), "whoami");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("inv login");
  }

  @Test
  void emptySchemaExits4WithHint() throws Exception {
    Run r = inv("", "--config", config("scratch", "scratch").toString(), "whoami");
    assertThat(r.code()).isEqualTo(Inv.DB_UNREACHABLE);
    assertThat(r.err()).contains("inv db migrate");
  }
}
