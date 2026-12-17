package dev.homelabinv.core.db;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.service.AttachmentService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.NoteService;
import dev.homelabinv.core.testing.TestDb;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.utility.MountableFile;

/**
 * Phase 10: the Java dump restores with the mysql client into an identical database (SPEC 15.4).
 */
class BackupIT {
  @TempDir Path dir;

  @Test
  void javaDumpRestoresIntoATestDatabase() throws Exception {
    try (TestDb t = TestDb.fresh("backup")) {
      LocationService locs = new LocationService(t.db);
      Location home =
          locs.create(
              t.editor,
              new LocationInput(
                  "Dom – piwnica", "HOME", LocationType.SITE, null, null, null, null, false, null));
      ItemService items = new ItemService(t.db);
      Item i =
          items.create(
              t.editor,
              Map.of(
                  "category_id", "Hard drive (HDD)",
                  "name", "Dysk 'zażółć' \\ \"8TB\"\nline two",
                  "serial_number", "BK-1",
                  "location_id", home.id()),
              Map.of("capacity_bytes", 8_000_000_000_000L),
              List.of("backup", "zfs"));
      new NoteService(t.db).add(t.editor, i.id(), null, "note", "Ünïcödé 🚀 note", true);
      byte[] blob = new byte[300_000];
      new java.util.Random(7).nextBytes(blob);
      blob[0] = 0;
      blob[1] = '\'';
      new AttachmentService(t.db).add(t.editor, "item", i.id(), "raw.txt", blob, null, null);

      BackupService.Result r = new BackupService(t.cfg, t.db).backup(dir, false, true);
      assertThat(r.method()).isEqualTo("java");
      assertThat(r.tables()).isGreaterThan(30);
      String sql = Files.readString(r.file());
      assertThat(sql).contains("CREATE TABLE `items`").contains("INSERT INTO `attachment_blobs`");

      String target = t.name + "_restore";
      TestDb.root("CREATE DATABASE `" + target + "` CHARACTER SET utf8mb4");
      var c = TestDb.container();
      c.copyFileToContainer(MountableFile.forHostPath(r.file()), "/tmp/restore.sql");
      var res =
          c.execInContainer(
              "sh",
              "-c",
              "mysql -uroot -p\"$MYSQL_ROOT_PASSWORD\" --default-character-set=utf8mb4 "
                  + target
                  + " < /tmp/restore.sql");
      assertThat(res.getExitCode()).as(res.getStderr()).isZero();

      Map<String, Long> src = counts(t, t.name);
      Map<String, Long> dst = counts(t, target);
      assertThat(dst).isEqualTo(src);
      assertThat(src.get("items")).isPositive();
      for (String q :
          List.of(
              "SELECT HEX(SHA2(GROUP_CONCAT(name, '|', HEX(id), '|', CAST(custom AS CHAR), '|', updated_at ORDER BY id), 256)) FROM %s.items",
              "SELECT HEX(SHA2(GROUP_CONCAT(body ORDER BY id), 256)) FROM %s.notes",
              "SELECT GROUP_CONCAT(SHA2(data, 256) ORDER BY sha256) FROM %s.attachment_blobs",
              "SELECT GROUP_CONCAT(name ORDER BY name) FROM %s.locations")) {
        assertThat(one(t, q.formatted("`" + target + "`")))
            .as(q)
            .isEqualTo(one(t, q.formatted("`" + t.name + "`")));
      }
      TestDb.root("DROP DATABASE `" + target + "`");
    }
  }

  static String one(TestDb t, String sql) {
    return t.db.jdbi().withHandle(h -> h.createQuery(sql).mapTo(String.class).one());
  }

  static Map<String, Long> counts(TestDb t, String schema) {
    Map<String, Long> m = new LinkedHashMap<>();
    List<String> tables =
        t.db
            .jdbi()
            .withHandle(
                h ->
                    h.createQuery(
                            "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = :s"
                                + " AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_NAME")
                        .bind("s", schema)
                        .mapTo(String.class)
                        .list());
    for (String tb : tables) {
      m.put(
          tb,
          t.db
              .jdbi()
              .withHandle(
                  h ->
                      h.createQuery("SELECT COUNT(*) FROM `" + schema + "`.`" + tb + "`")
                          .mapTo(Long.class)
                          .one()));
    }
    return m;
  }
}
