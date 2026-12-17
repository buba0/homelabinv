package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Note;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.core.util.Markdown;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** LABEL-REASSIGN.md 10.2 side effects: note mentions, audits, CSV, webhooks (section 6). */
class LabelSideEffectsIT {
  static TestDb t;
  static ItemService items;
  static TagService tags;
  static NoteService notes;
  static Location home;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("effects");
    items = new ItemService(t.db);
    tags = new TagService(t.db);
    notes = new NoteService(t.db);
    home =
        new LocationService(t.db)
            .create(
                t.editor,
                new LocationInput(
                    "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static Item item(String name) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", "Tool");
    f.put("location_id", home.id());
    return items.create(t.editor, f, Map.of(), List.of());
  }

  static Item reload(Item i) {
    return t.db
        .jdbi()
        .withHandle(h -> new dev.homelabinv.core.repo.ItemDao(h).findAnyById(i.id()).orElseThrow());
  }

  /** "HL-000123" → "HL-123", the short form people type. */
  static String shortForm(String tag) {
    int dash = tag.indexOf('-');
    return tag.substring(0, dash + 1) + Long.parseLong(tag.substring(dash + 1));
  }

  // ------------------------------------------------------------------ 6.1 note mentions

  @Test
  void aNoteStillLinksTheOldOwnerAfterItsCodeMovesAndShowsItsNewCode() {
    Item a = item("Mouse A");
    Item b = item("Mouse B");
    Item desk = item("Desk");
    String x = a.assetTag();
    Note n =
        notes.add(
            t.editor, desk.id(), null, "note", "Mouse is #" + shortForm(x) + ", fine.", false);
    assertThat(notes.mentioning(a.id())).extracting(Note::id).containsExactly(n.id());

    TagService.ReassignResult r = tags.reassign(t.editor, ReassignRequest.move(x, b.id()));
    String aNew = r.from().assetTag();
    assertThat(aNew).isNotEqualTo(x);

    // the stored mention still points at A and shows A's new code
    String html = notes.html(notes.get(n.id()));
    assertThat(html)
        .contains("href=\"inv://item/" + a.id() + "\"")
        .contains("#" + aNew)
        .contains("title=\"Written as " + x + "\"")
        .doesNotContain("inv://item/" + b.id());
    // the note text is left as typed
    assertThat(notes.get(n.id()).body()).contains("#" + shortForm(x));
    // backlinks follow the item, not the code text
    assertThat(notes.mentioning(a.id())).extracting(Note::id).containsExactly(n.id());
    assertThat(notes.mentioning(b.id())).isEmpty();
    assertThat(notes.mentioning(aNew)).extracting(Note::id).containsExactly(n.id());
    assertThat(notes.mentioning(x)).as("x is B's code now").isEmpty();

    // editing the note (typo fix) keeps the stored mention on A
    Note e =
        notes.update(
            t.editor,
            n.id(),
            n.version(),
            "note",
            "Mouse is #" + shortForm(x) + ", fine. Cable too.",
            false);
    assertThat(notes.html(e)).contains("inv://item/" + a.id()).contains("#" + aNew);

    // a mention typed after the move resolves to the owner at save time (B)
    Note later = notes.add(t.editor, desk.id(), null, "note", "Now #" + x + " is B.", false);
    assertThat(notes.html(later))
        .contains("inv://item/" + b.id())
        .contains("#" + x)
        .doesNotContain("Written as");
    assertThat(notes.mentioning(b.id())).extracting(Note::id).containsExactly(later.id());

    // removing the mention from the text drops its row; codes nobody owns stay text links
    notes.update(t.editor, n.id(), e.version(), "note", "No mention. #ZZ-999", false);
    assertThat(notes.mentioning(a.id())).isEmpty();
    assertThat(notes.html(notes.get(n.id()))).contains("href=\"inv://item/ZZ-999\"");
  }

  // ------------------------------------------------------------------ 6.4 audits

  @Test
  void anAuditListsAndCountsAnOldLabel() {
    Item a = item("Audit mouse A");
    Item b = item("Audit mouse B");
    String y = b.assetTag();
    tags.reassign(t.editor, ReassignRequest.move(a.assetTag(), b.id()));
    assertThat(tags.stateOf(y)).isInstanceOf(TagService.Retired.class);

    dev.homelabinv.core.scan.AuditService audits = new dev.homelabinv.core.scan.AuditService(t.db);
    dev.homelabinv.core.scan.AuditService.Session s = audits.start(t.editor, home.id(), true);
    dev.homelabinv.core.scan.ScanProcessor p =
        new dev.homelabinv.core.scan.ScanProcessor(t.db, t.editor);
    p.mode(dev.homelabinv.core.scan.ScanProcessor.Mode.AUDIT);
    p.auditSession(s.id());
    dev.homelabinv.core.scan.ScanProcessor.Outcome o = p.handle(y);
    assertThat(o.ok()).isFalse();
    assertThat(o.next()).isEqualTo(dev.homelabinv.core.scan.ScanProcessor.Next.RETIRED);
    assertThat(o.message()).startsWith("Old label found").contains(y).contains("Audit mouse B");
    assertThat(p.handle("XYZ-NOPE").next())
        .isEqualTo(dev.homelabinv.core.scan.ScanProcessor.Next.UNKNOWN);
    assertThat(p.handle(reload(b).assetTag()).ok()).isTrue();

    var st = audits.state(s.id());
    assertThat(st.problems())
        .extracting(dev.homelabinv.core.scan.AuditService.ScanOutcome::result)
        .containsExactlyInAnyOrder("old_label", "unknown");
    assertThat(st.problems())
        .filteredOn(x -> x.result().equals("old_label"))
        .singleElement()
        .satisfies(x -> assertThat(x.oldLabel()).contains("Peel this label off"));
    var sum = audits.finish(t.editor, s.id());
    assertThat(sum.oldLabels()).isEqualTo(1);
    assertThat(sum.unknown()).isEqualTo(1);
  }

  // ------------------------------------------------------------------ 6.7 CSV

  @Test
  void aCsvExportedBeforeAReassignmentFlagsTheMovedCode() {
    CsvService csv = new CsvService(t.db);
    Item a = item("Csv mouse A");
    Item b = item("Csv mouse B");
    Item c = item("Csv keyboard C");
    String x = a.assetTag();
    CsvService.ExportOptions both = new CsvService.ExportOptions(true, true);
    String before = csv.exportItems(t.editor, List.of(a, b, c), both);
    String beforeAc = csv.exportItems(t.editor, List.of(a, c), both);
    assertThat(before.lines().findFirst().orElseThrow()).endsWith("previous_codes,exported_at");
    // an untouched export with the extra columns imports cleanly (nothing to change)
    CsvService.Report clean = csv.importCsv(t.admin, before, null, false, true);
    assertThat(clean.errors()).isEmpty();
    assertThat(clean.unchanged()).isEqualTo(3);

    tags.reassign(t.editor, ReassignRequest.move(x, b.id()));
    String edited = before.replace("Csv mouse A", "Csv mouse A (edited)");
    CsvService.Report dry = csv.importCsv(t.admin, edited, null, false, true);
    // A's row (code moved to B) and B's row (B's old code was retired) are both flagged
    assertThat(dry.errors()).hasSize(2);
    assertThat(dry.errors())
        .filteredOn(e -> e.message().startsWith(x))
        .singleElement()
        .satisfies(
            e -> {
              assertThat(e.column()).isEqualTo("asset_tag");
              assertThat(e.message())
                  .matches(
                      java.util.regex.Pattern.quote(x)
                          + " changed owner on \\d{4}-\\d{2}-\\d{2}, after this file was"
                          + " exported\\.");
            });
    assertThat(dry.ownerChanged()).containsExactly(x, b.assetTag());
    // "Match the current owner": the row updates B, who has the code now
    String editedAc = beforeAc.replace("Csv mouse A", "Csv mouse A (edited)");
    CsvService.Report matched =
        csv.importCsv(
            t.admin,
            editedAc,
            null,
            Map.of(),
            false,
            false,
            new CsvService.ImportCheck(null, true));
    assertThat(matched.errors()).isEmpty();
    assertThat(reload(b).name()).isEqualTo("Csv mouse A (edited)");
    assertThat(reload(a).name()).isEqualTo("Csv mouse A");

    // a file exported after the move has nothing to flag; previous codes are listed
    String after = csv.exportItems(t.editor, List.of(reload(a), reload(b)), both);
    assertThat(after).contains(b.assetTag()); // B's old code under previous_codes
    assertThat(csv.importCsv(t.admin, after, null, false, true).errors()).isEmpty();

    // without exported_at, the date entered in the wizard decides
    String plain = csv.exportItems(t.editor, List.of(c), CsvService.ExportOptions.NONE);
    String old = plain.replace(c.assetTag(), x);
    CsvService.Report byDate =
        csv.importCsv(
            t.admin,
            old,
            null,
            Map.of(),
            false,
            true,
            new CsvService.ImportCheck(java.time.Instant.parse("2020-01-01T00:00:00Z"), false));
    assertThat(byDate.errors()).singleElement().satisfies(e -> assertThat(e.message()).contains(x));
  }

  // ------------------------------------------------------------------ 6.8 webhooks

  @Test
  void aReassignmentSendsOneCodeReassignedWebhook() throws Exception {
    java.util.List<String> bodies = new java.util.concurrent.CopyOnWriteArrayList<>();
    com.sun.net.httpserver.HttpServer http =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    http.createContext(
        "/hook",
        ex -> {
          bodies.add(
              new String(
                  ex.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
          ex.sendResponseHeaders(204, -1);
          ex.close();
        });
    http.start();
    try {
      dev.homelabinv.core.notify.WebhookService ws =
          new dev.homelabinv.core.notify.WebhookService(t.db);
      assertThat(dev.homelabinv.core.notify.WebhookService.EVENTS).contains("item.code_reassigned");
      ws.save(
          t.admin,
          null,
          "http://127.0.0.1:" + http.getAddress().getPort() + "/hook",
          "s3cret-key",
          List.of("item.code_reassigned"),
          true);
      ws.dispatch(); // catch up on older history
      bodies.clear();
      Item a = item("Hook mouse A");
      Item b = item("Hook mouse B");
      String x = a.assetTag();
      String y = b.assetTag();
      TagService.ReassignResult r =
          tags.reassign(t.editor, ReassignRequest.move(x, b.id()).withReason("sold A"));
      assertThat(ws.dispatch()).isEqualTo(1);
      assertThat(bodies).hasSize(1);
      com.fasterxml.jackson.databind.JsonNode j =
          new com.fasterxml.jackson.databind.ObjectMapper().readTree(bodies.get(0));
      assertThat(j.path("event").asText()).isEqualTo("item.code_reassigned");
      assertThat(j.path("code").asText()).isEqualTo(x);
      assertThat(j.path("mode").asText()).isEqualTo("move");
      assertThat(j.path("from_item").path("id").asText()).isEqualTo(a.id().toString());
      assertThat(j.path("from_item").path("name").asText()).isEqualTo("Hook mouse A");
      assertThat(j.path("from_item").path("new_code").asText()).isEqualTo(r.from().assetTag());
      assertThat(j.path("to_item").path("id").asText()).isEqualTo(b.id().toString());
      assertThat(j.path("to_item").path("name").asText()).isEqualTo("Hook mouse B");
      assertThat(j.path("to_item").path("old_code").asText()).isEqualTo(y);
      assertThat(j.path("old_code_fate").asText()).isEqualTo("retired");
      assertThat(j.path("actor").asText()).isNotBlank();
      assertThat(j.path("reason").asText()).isEqualTo("sold A");
      assertThat(ws.dispatch()).isZero();
    } finally {
      http.stop(0);
    }
  }

  @Test
  void markdownFallsBackToTextLinksWithoutStoredMentions() {
    assertThat(Markdown.toHtml("see #HL-000001")).contains("href=\"inv://item/HL-000001\"");
    java.util.UUID id = java.util.UUID.randomUUID();
    String html =
        Markdown.toHtml(
            "see #HL-1 and #HL-2",
            raw -> raw.equals("HL-1") ? new Markdown.Mention(id, "HL-000777", "HL-000001") : null);
    assertThat(html)
        .contains("href=\"inv://item/" + id + "\" title=\"Written as HL-000001\">#HL-000777</a>")
        .contains("href=\"inv://item/HL-2\"");
  }
}
