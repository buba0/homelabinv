package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.db.BackupService;
import dev.homelabinv.core.db.Database;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv backup --out /mnt/backup/homelabinv} (SPEC 15.4). Uses the database account from the
 * config file; no login needed, so it runs from cron.
 */
@Command(
    name = "backup",
    mixinStandardHelpOptions = true,
    description =
        "Dump the database to <out>/homelabinv-<date>.sql (mysqldump if installed, else a Java"
            + " dump). Restore: mysql homelabinv < file.sql")
public final class BackupCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Option(names = "--out", required = true, description = "Folder for the dump file")
  Path out;

  @Option(names = "--gzip", description = "Write .sql.gz")
  boolean gzip;

  @Option(names = "--java", description = "Always use the Java dump, even if mysqldump exists")
  boolean javaOnly;

  @Override
  public Integer call() throws Exception {
    AppConfig cfg = root.config();
    try (Database db = Database.open(cfg, PoolPurpose.CLI)) {
      BackupService.Result r = new BackupService(cfg, db).backup(out, gzip, javaOnly);
      var o = spec.commandLine().getOut();
      if (root.json()) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("file", r.file().toString());
        m.put("method", r.method());
        m.put("tables", r.tables());
        m.put("rows", r.rows());
        o.println(Out.json(m));
      } else {
        o.println(
            r.file()
                + "  ("
                + r.method()
                + (r.tables() >= 0 ? ", " + r.tables() + " tables, " + r.rows() + " rows" : "")
                + ")");
      }
      return Inv.OK;
    }
  }
}
