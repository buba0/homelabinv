package dev.homelabinv.cli;

import static dev.homelabinv.cli.CliRun.inv;
import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.testing.TestDb;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** inv ls --filter/--view, inv filter explain/fields, inv views (FILTERS.md 6.3). */
class CliFiltersIT {
  @TempDir static Path dir;
  static TestDb t;
  static Path ed;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("clifilters");
    ed = t.configFile(dir, "editor");
    CliRun.login(ed, "editor");
    assertThat(inv(ed, "loc", "add", "--name", "Lab", "--short", "LAB", "--type", "site").code())
        .isZero();
    assertThat(
            inv(ed, "add", "--cat", "Hard drive (HDD)", "--name", "Disk one", "--loc", "LAB")
                .code())
        .isZero();
    assertThat(
            inv(ed, "add", "--cat", "Hard drive (HDD)", "--name", "Disk two", "--loc", "LAB")
                .code())
        .isZero();
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  @Test
  void lsWithFilterAndView() {
    assertThat(inv(ed, "ls", "--filter", "name:one").out())
        .contains("Disk one")
        .doesNotContain("Disk two");
    assertThat(inv(ed, "ls", "disk", "--filter", "-name:one").out())
        .contains("Disk two")
        .doesNotContain("Disk one");
    CliRun bad = inv(ed, "ls", "--filter", "colour:red");
    assertThat(bad.code()).isNotZero();
    assertThat(bad.err()).contains("colour");
    // a built-in view, narrowed by --filter
    assertThat(inv(ed, "ls", "--view", "No location").code()).isZero();
    assertThat(inv(ed, "ls", "--view", "Recently added", "--filter", "name:two").out())
        .contains("Disk two")
        .doesNotContain("Disk one");
    assertThat(inv(ed, "ls", "--view", "No such view").code()).isEqualTo(Inv.NOT_FOUND);
    String csv = inv(ed, "ls", "--view", "Recently added", "--csv").out();
    assertThat(csv.lines().toList())
        .first()
        .isEqualTo("asset_tag,name,category,status,location,serial_number");
    assertThat(csv).contains("Disk one").contains("Disk two");
  }

  @Test
  void explainAndFields() {
    CliRun ex = inv(ed, "filter", "explain", "--", "loc:LAB", "-name:one");
    assertThat(ex.code()).isZero();
    assertThat(ex.out()).contains("Reads:").contains("Items: 1").contains("Tree:");
    assertThat(inv(ed, "--json", "filter", "explain", "name:disk").out()).contains("\"count\":2");
    CliRun fields = inv(ed, "filter", "fields");
    assertThat(fields.out()).contains("warranty").contains("loc").contains("cf.capacity_bytes");
    assertThat(inv(ed, "--json", "filter", "fields").out()).contains("\"operators\"");
  }

  @Test
  void otherScreens() {
    CliRun f = inv(ed, "filter", "fields", "--screen", "locations");
    assertThat(f.code()).isZero();
    assertThat(f.out()).contains("free").contains("parent").doesNotContain("warranty");
    assertThat(inv(ed, "filter", "fields", "--screen", "pending-labels").out())
        .contains("draft")
        .contains("waiting");
    CliRun ex = inv(ed, "filter", "explain", "--screen", "locations", "--", "type:site", "-name:x");
    assertThat(ex.code()).isZero();
    assertThat(ex.out()).contains("Reads:").contains("Locations: 1");
    assertThat(inv(ed, "filter", "fields", "--screen", "nope").code()).isEqualTo(2);
    // inv labels ls --filter
    var pool = new dev.homelabinv.core.service.LabelPoolService(t.db);
    var codes =
        pool.reserve(
                t.editor,
                new dev.homelabinv.core.service.LabelPoolService.BatchRequest(
                    2, "HL", 1, null, null, null, "cli", true))
            .codes();
    pool.saveDraft(
        t.editor,
        codes.get(1),
        dev.homelabinv.core.service.LabelDraft.empty()
            .with(dev.homelabinv.core.service.LabelDraft.NOTE, "spare PSU"),
        null);
    CliRun ls = inv(ed, "labels", "ls", "--filter", "has:draft");
    assertThat(ls.code()).isZero();
    assertThat(ls.out()).contains(codes.get(1)).doesNotContain(codes.get(0));
    assertThat(inv(ed, "labels", "ls", "--filter", "psu", "--state", "reserved").out())
        .doesNotContain(codes.get(1));
    assertThat(inv(ed, "labels", "ls", "--sort", "-asset_tag").out().indexOf(codes.get(1)))
        .isLessThan(inv(ed, "labels", "ls", "--sort", "-asset_tag").out().indexOf(codes.get(0)));
    assertThat(inv(ed, "labels", "ls", "--filter", "colour:red").code()).isNotZero();
  }

  @Test
  void viewsListExportImport() throws Exception {
    assertThat(inv(ed, "views").out()).contains("Warranty ending soon").contains("builtin");
    Path f = dir.resolve("lw.homelabinv-view.json");
    assertThat(inv(ed, "views", "export", "Lost track", "-o", f.toString()).code()).isZero();
    assertThat(Files.readString(f)).contains("\"format\" : \"homelabinv-view\"");
    CliRun imp = inv(ed, "views", "import", f.toString(), "--name", "My lost track");
    assertThat(imp.code()).isZero();
    assertThat(inv(ed, "--json", "views").out())
        .contains("My lost track")
        .contains("\"kind\":\"mine\"");
  }

  /** FILTERS 7.2: inv export csv / inv report with --filter and --view. */
  @Test
  void exportAndReportTakeAFilterOrAView() {
    CliRun all = inv(ed, "export", "csv");
    assertThat(all.code()).isZero();
    assertThat(all.out()).contains("Disk one").contains("Disk two");
    // the positional filter still works
    assertThat(inv(ed, "export", "csv", "name:one").out()).doesNotContain("Disk two");
    CliRun sorted = inv(ed, "export", "csv", "--view", "Recently added", "--sort", "-name");
    assertThat(sorted.code()).isZero();
    List<String> lines = sorted.out().lines().toList();
    assertThat(lines).hasSize(3);
    assertThat(lines.get(1)).contains("Disk two");
    assertThat(lines.get(2)).contains("Disk one");
    assertThat(inv(ed, "export", "csv", "--filter", "name:two").out())
        .contains("Disk two")
        .doesNotContain("Disk one");
    assertThat(inv(ed, "export", "csv", "--view", "No such view").code()).isEqualTo(Inv.NOT_FOUND);
    CliRun rep = inv(ed, "report", "insurance", "--filter", "name:one");
    assertThat(rep.code()).isZero();
    assertThat(rep.out())
        .contains("limited to: name:one")
        .contains("Disk one")
        .doesNotContain("Disk two");
    assertThat(inv(ed, "report", "insurance", "--view", "Recently added").out())
        .contains("limited to: Recently added")
        .contains("Disk two");
  }

  /** FILTERS 7.2: inv audit start --filter / --view (expected items = the filter result). */
  @Test
  void auditStartFromAFilter() {
    CliRun start = inv(ed, "audit", "start", "--filter", "name:one", "--name", "Disk check");
    assertThat(start.code()).isZero();
    assertThat(start.out()).contains("Audit Disk check: 0 / 1 found");
    CliRun show = inv(ed, "audit", "show");
    assertThat(show.out()).contains("Disk one").doesNotContain("Disk two");
    assertThat(inv(ed, "audit", "finish").out()).contains("0 found, 1 missing");
    CliRun none = inv(ed, "audit", "start", "--filter", "name:nothing-like-this");
    assertThat(none.code()).isEqualTo(Inv.VALIDATION);
    assertThat(none.err()).contains("No items match");
    assertThat(inv(ed, "audit", "start").code()).isEqualTo(Inv.VALIDATION);
    CliRun byView = inv(ed, "audit", "start", "--view", "Recently added");
    assertThat(byView.out()).contains("Audit Recently added: 0 / 2 found");
    assertThat(inv(ed, "audit", "finish").code()).isZero();
  }
}
