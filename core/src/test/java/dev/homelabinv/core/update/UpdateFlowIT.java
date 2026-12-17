package dev.homelabinv.core.update;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.repo.AgentDao;
import dev.homelabinv.core.testing.TestDb;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Phase 11 end to end against a local fake GitHub and MySQL: check → shared cache → offer →
 * download → jar switch; agent "Update now" → exit 75 → health report; bad signature; migration
 * lock and backup (SPEC-UPDATE 3, 5, 6.3, 7).
 */
class UpdateFlowIT {
  @TempDir static Path dir;
  static TestDb t;
  static FakeGitHub gh;
  static KeyPair key;
  static final AtomicInteger apiCalls = new AtomicInteger();
  static byte[] jar;
  static volatile byte[] manifest;
  static volatile byte[] sig;

  @BeforeAll
  static void setUp() throws Exception {
    t = TestDb.fresh("update");
    gh = new FakeGitHub(dir);
    key = FakeGitHub.keyPair();
    jar =
        Files.readAllBytes(
            FakeJars.make(dir.resolve("built"), "homelabinv-cli-1.4.2.jar", "1.4.2", 0));
    publish("1.4.2", true);
  }

  @AfterAll
  static void tearDown() {
    gh.close();
    t.close();
  }

  static void publish(String version, boolean goodSignature) throws Exception {
    String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar));
    manifest =
        ("{\"format\":1,\"version\":\""
                + version
                + "\",\"channel\":\"stable\",\"released_at\":\"2026-11-01T00:00:00Z\","
                + "\"schema_version\":"
                + dev.homelabinv.core.db.Schema.EXPECTED_VERSION
                + ",\"min_schema_version\":"
                + dev.homelabinv.core.db.Schema.MIN_VERSION
                + ",\"min_update_from\":\"1.0.0\",\"critical\":false,"
                + "\"agent_auto_update\":true,\"notes_markdown\":\"- fixes\",\"assets\":[{\"name\":\"homelabinv-cli-"
                + version
                + ".jar\",\"kind\":\"cli_jar\",\"os\":\"any\",\"arch\":\"any\",\"size\":"
                + jar.length
                + ",\"sha256\":\""
                + sha
                + "\"}]}")
            .getBytes(StandardCharsets.UTF_8);
    sig =
        FakeGitHub.sign(
            goodSignature ? key.getPrivate() : FakeGitHub.keyPair().getPrivate(), manifest);
    String a = gh.otherBase() + "/dl/";
    String release =
        "{\"tag_name\":\"v"
            + version
            + "\",\"draft\":false,\"prerelease\":false,\"html_url\":\""
            + gh.base()
            + "/rel\","
            + "\"assets\":["
            + asset(1, "update-manifest.json", manifest.length, a + "m")
            + ","
            + asset(2, "update-manifest.json.sig", sig.length, a + "s")
            + ","
            + asset(3, "homelabinv-cli-" + version + ".jar", jar.length, a + "j")
            + "]}";
    gh.routes.put(
        "/repos/o/r/releases/latest",
        ex -> {
          apiCalls.incrementAndGet();
          FakeGitHub.send(
              ex,
              200,
              release.getBytes(StandardCharsets.UTF_8),
              Map.of("ETag", "\"" + version + "\""));
        });
    gh.routes.put("/dl/m", ex -> FakeGitHub.send(ex, 200, manifest, Map.of()));
    gh.routes.put("/dl/s", ex -> FakeGitHub.send(ex, 200, sig, Map.of()));
    gh.routes.put("/dl/j", (HttpExchange ex) -> FakeGitHub.send(ex, 200, jar, Map.of()));
  }

  static String asset(long id, String name, long size, String url) {
    return "{\"id\":"
        + id
        + ",\"name\":\""
        + name
        + "\",\"size\":"
        + size
        + ",\"browser_download_url\":\""
        + url
        + "\",\"url\":\""
        + url
        + "\"}";
  }

  static UpdateChecker checker(UpdateChecker.Program p, String running) {
    return new UpdateChecker(
        t.db,
        new AppVersion(running, "c", "t", 3, 3),
        p,
        Platform.of("Linux", "amd64"),
        s -> new GitHubReleases(gh.http(s.token()), gh.base(), s.repo()),
        new ManifestVerifier(List.of(key.getPublic())),
        Clock.systemUTC());
  }

  @Test
  void checkSharesTheResultAndInstallsTheJar() throws Exception {
    t.sql(
        "INSERT INTO settings (setting_key, value) VALUES ('update.repo', CAST('\"o/r\"' AS JSON))"
            + " ON DUPLICATE KEY UPDATE value = VALUES(value)");
    publish("1.4.2", true);
    t.sql("DELETE FROM settings WHERE setting_key = 'update.cache'");
    apiCalls.set(0);
    UpdateChecker a = checker(UpdateChecker.Program.CLI, "1.4.1");
    UpdateChecker.Cache c = a.check(false, null);
    assertThat(c.error()).isNull();
    assertThat(c.latestVersion()).isEqualTo("1.4.2");
    // a second machine reads the shared row; nobody asks GitHub again within 6 h
    UpdateChecker b = checker(UpdateChecker.Program.AGENT, "1.4.1");
    assertThat(b.check(false, null).latestVersion()).isEqualTo("1.4.2");
    assertThat(apiCalls.get()).isEqualTo(1);
    // forced: asks again (ETag sent)
    a.check(true, null);
    assertThat(apiCalls.get()).isEqualTo(2);
    UpdateChecker.Offer o = a.offer(c, Set.of());
    assertThat(o.available()).isTrue();
    assertThat(o.asset().name()).isEqualTo("homelabinv-cli-1.4.2.jar");
    assertThat(checker(UpdateChecker.Program.CLI, "1.4.2").offer(c, Set.of()).available())
        .isFalse();
    assertThat(checker(UpdateChecker.Program.CLI, "0.9.0").offer(c, Set.of()).tooOld()).isTrue();
    assertThat(checker(UpdateChecker.Program.DESKTOP, "1.4.1").offer(c, Set.of()).available())
        .isFalse(); // no desktop image
    assertThat(checker(UpdateChecker.Program.CLI, "0.0.0-dev+abc").offer(c, Set.of()).available())
        .isFalse();
    // tampering with the shared row is caught on read
    String row =
        t.db
            .jdbi()
            .withHandle(
                h ->
                    h.createQuery(
                            "SELECT CAST(value AS CHAR) FROM settings WHERE setting_key='update.cache'")
                        .mapTo(String.class)
                        .one());
    String tampered = row.replace("- fixes", "- evil");
    t.db.useTransaction(
        h ->
            h.createUpdate(
                    "UPDATE settings SET value = CAST(:v AS JSON) WHERE setting_key='update.cache'")
                .bind("v", tampered)
                .execute());
    assertThat(a.offer(a.cache(), Set.of()).available()).isFalse();
    c = a.check(true, null);

    // download + jar switch
    Path base = dir.resolve("cli");
    FakeJars.make(base.resolve("lib"), "homelabinv-cli-1.4.1.jar", "1.4.1", 0);
    Files.writeString(base.resolve("current.txt"), "homelabinv-cli-1.4.1.jar\n");
    JarInstaller.Layout l = new JarInstaller.Layout(base);
    a.download(c, o.asset(), l.lib(), null);
    JarInstaller.install(l, "1.4.2", JarInstaller.javaExe());
    assertThat(l.currentJar()).isEqualTo("homelabinv-cli-1.4.2.jar");
    assertThat(l.previousJar()).isEqualTo("homelabinv-cli-1.4.1.jar");
  }

  @Test
  void agentUpdateNowRestartsAndReportsHealth() throws Exception {
    t.sql(
        "INSERT INTO settings (setting_key, value) VALUES ('update.repo', CAST('\"o/r\"' AS JSON))"
            + " ON DUPLICATE KEY UPDATE value = VALUES(value)");
    publish("1.4.2", true);
    UpdateChecker uc = checker(UpdateChecker.Program.AGENT, "1.4.1");
    uc.check(true, null);
    t.db
        .jdbi()
        .useExtension(
            AgentDao.class,
            d -> d.register(dev.homelabinv.core.repo.Ids.newId(), "pi-test", "Linux", "1.4.1"));
    Path base = dir.resolve("agent");
    FakeJars.make(base.resolve("lib"), "homelabinv-cli-1.4.1.jar", "1.4.1", 0);
    Files.writeString(base.resolve("current.txt"), "homelabinv-cli-1.4.1.jar\n");
    // noon UTC: outside the 03:00–05:00 window, so only "Update now" installs
    Clock noon = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);
    AgentUpdater up =
        new AgentUpdater(
            t.db,
            t.cfg,
            "pi-test",
            uc,
            Optional.of(new JarInstaller.Layout(base)),
            noon,
            JarInstaller.javaExe());
    assertThat(up.tick(false, false)).isFalse();
    assertThat(state("pi-test")).isEqualTo("waiting for window");
    t.db.jdbi().useExtension(AgentDao.class, d -> d.setUpdateRequested("pi-test", true));
    assertThat(up.tick(false, false)).isTrue();
    assertThat(state("pi-test")).isEqualTo("restarting");
    assertThat(Files.readString(base.resolve("current.txt")).trim())
        .isEqualTo("homelabinv-cli-1.4.2.jar");
    assertThat(UpdateStatus.read(base).orElseThrow().phase()).isEqualTo("switched");
    // the new version starts and reports
    AgentUpdater after =
        new AgentUpdater(
            t.db,
            t.cfg,
            "pi-test",
            checker(UpdateChecker.Program.AGENT, "1.4.2"),
            Optional.of(new JarInstaller.Layout(base)),
            noon,
            JarInstaller.javaExe());
    after.afterStart(base);
    assertThat(UpdateStatus.read(base).orElseThrow().phase()).isEqualTo("ok");
    assertThat(state("pi-test")).isNull();
    assertThat(t.count("SELECT COUNT(*) FROM notifications WHERE kind = 'agent_updated'"))
        .isEqualTo(1);
    assertThat(
            t.count(
                "SELECT COUNT(*) FROM history_events WHERE entity_type = 'system' AND action = 'update'"))
        .isPositive();
    // a rollback by the launcher guard is reported once, and 1.4.2 isn't retried unattended
    new UpdateStatus("rolled_back", "1.4.1", "1.4.2", 4, null, "x").write(base);
    up.afterStart(base);
    assertThat(state("pi-test")).isEqualTo("failed:1.4.2");
    assertThat(t.count("SELECT COUNT(*) FROM notifications WHERE kind = 'agent_update_failed'"))
        .isEqualTo(1);
  }

  @Test
  void badSignatureIsRefusedAndReported() throws Exception {
    t.sql(
        "INSERT INTO settings (setting_key, value) VALUES ('update.repo', CAST('\"o/r\"' AS JSON))"
            + " ON DUPLICATE KEY UPDATE value = VALUES(value)");
    publish("1.4.3", false);
    try {
      UpdateChecker uc = checker(UpdateChecker.Program.CLI, "1.4.1");
      UpdateChecker.Cache c = uc.check(true, null);
      assertThat(c.error()).contains("not a valid signed release");
      assertThat(uc.offer(c, Set.of()).available()).isFalse();
      assertThat(t.count("SELECT COUNT(*) FROM notifications WHERE kind = 'update_bad_signature'"))
          .isEqualTo(1);
    } finally {
      publish("1.4.2", true);
    }
  }

  @Test
  void migrationRunnerTakesTheLockAndBacksUpFirst() throws Exception {
    AppConfig noMigrate = t.cfg;
    var none = MigrationRunner.run(noMigrate, t.db, dir.resolve("bk0"), 2, 3, "1.5.0");
    assertThat(none.migrated()).isFalse();
    assertThat(none.error()).contains("migrate account");
    AppConfig withMigrate =
        AppConfig.load(
            null,
            Map.of(
                "HLINV_DB_HOST",
                t.cfg.dbHost(),
                "HLINV_DB_PORT",
                String.valueOf(t.cfg.dbPort()),
                "HLINV_DB_NAME",
                t.cfg.dbName(),
                "HLINV_DB_USER",
                t.cfg.dbUser(),
                "HLINV_DB_PASSWORD",
                t.cfg.dbPassword(),
                "HLINV_DB_MIGRATE_USER",
                "root",
                "HLINV_DB_MIGRATE_PASSWORD",
                TestDb.container().getPassword()));
    // someone else holds the lock: busy
    try (var h = t.db.jdbi().open()) {
      h.createQuery("SELECT GET_LOCK('homelabinv_migrate', 0)").mapTo(Integer.class).one();
      var busy = MigrationRunner.run(withMigrate, t.db, dir.resolve("bk1"), 2, 3, "1.5.0");
      assertThat(busy.busy()).isTrue();
      h.createQuery("SELECT RELEASE_LOCK('homelabinv_migrate')").mapTo(Integer.class).one();
    }
    // a backup that can't be written blocks the migration
    Path notADir = Files.writeString(dir.resolve("file"), "x");
    var failed = MigrationRunner.run(withMigrate, t.db, notADir.resolve("sub"), 2, 3, "1.5.0");
    assertThat(failed.migrated()).isFalse();
    assertThat(failed.error()).startsWith("Backup failed");
    assertThat(t.count("SELECT COUNT(*) FROM notifications WHERE kind = 'update_migration_failed'"))
        .isEqualTo(1);
    // the real thing: backup, then Flyway (nothing pending here), then the notification
    var ok = MigrationRunner.run(withMigrate, t.db, dir.resolve("bk2"), 2, 3, "1.5.0");
    assertThat(ok.migrated()).as(String.valueOf(ok.error())).isTrue();
    assertThat(ok.backup().getFileName().toString())
        .startsWith("pre-migrate-2-to-3-")
        .endsWith(".sql.gz");
    assertThat(Files.size(ok.backup())).isPositive();
    assertThat(t.count("SELECT COUNT(*) FROM notifications WHERE kind = 'update_migrated'"))
        .isEqualTo(1);
  }

  static String state(String agent) {
    return t.db
        .jdbi()
        .withExtension(AgentDao.class, d -> d.findByName(agent))
        .orElseThrow()
        .updateState();
  }
}
