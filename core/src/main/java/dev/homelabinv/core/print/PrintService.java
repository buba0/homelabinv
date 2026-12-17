package dev.homelabinv.core.print;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Agent;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.LabelJob;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.PrinterException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.label.LabelData;
import dev.homelabinv.core.label.Layout;
import dev.homelabinv.core.label.RasterRenderer;
import dev.homelabinv.core.label.ZplRenderer;
import dev.homelabinv.core.repo.AgentDao;
import dev.homelabinv.core.repo.CategoryDao;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.LabelJobDao;
import dev.homelabinv.core.repo.LabelTemplateDao;
import dev.homelabinv.core.repo.PrinterDao;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.HistoryRecorder;
import dev.homelabinv.core.service.Permissions;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.core.util.Json;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/**
 * Label printing (SPEC 6.7): render targets with a template for a printer, then send directly (TCP
 * / local USB), save a PDF, or queue a job for the agent named on the printer.
 */
public final class PrintService {
  /** One thing to print a label for. {@code kind}: item, location, blank, test. */
  public record Target(
      String kind, UUID id, String code, UUID categoryId, Map<String, Object> data) {}

  /** A finished render. {@code zpl} is set for Zebra printers. */
  public record Rendered(
      String kind, byte[] payload, List<BufferedImage> previews, String zpl, LabelTemplate first) {}

  /** What happened. {@code mode}: sent, queued, pdf. */
  public record Outcome(String mode, UUID jobId, Path pdf, String warning) {}

  private final Database db;

  public PrintService(Database db) {
    this.db = db;
  }

  // ---------- lookups ----------

  public List<Printer> printers() {
    return db.jdbi().withExtension(PrinterDao.class, PrinterDao::list);
  }

  public List<LabelTemplate> templates() {
    return db.jdbi().withExtension(LabelTemplateDao.class, LabelTemplateDao::list);
  }

  public Printer printer(String nameOrNull) {
    List<Printer> all = printers();
    if (nameOrNull == null || nameOrNull.isBlank()) {
      // setting labels.default_printer (an id) wins over the is_default flag (SPEC 14.6)
      String def =
          db.jdbi().withHandle(h -> SettingsService.getString(h, "labels.default_printer", ""));
      for (Printer p : all) {
        if (!def.isBlank() && p.id().toString().equals(def)) {
          return p;
        }
      }
      return all.stream()
          .filter(Printer::isDefault)
          .findFirst()
          .or(() -> all.stream().findFirst())
          .orElseThrow(() -> new NotFoundException("No printers set up."));
    }
    return all.stream()
        .filter(p -> p.name().equalsIgnoreCase(nameOrNull) || p.id().toString().equals(nameOrNull))
        .findFirst()
        .orElseThrow(() -> new NotFoundException("Printer not found: " + nameOrNull));
  }

  public Printer printer(UUID id) {
    return db.jdbi()
        .withExtension(PrinterDao.class, d -> d.findById(id))
        .orElseThrow(() -> new NotFoundException("Printer not found."));
  }

  public LabelTemplate template(String nameOrId) {
    return templates().stream()
        .filter(
            t ->
                t.name().equalsIgnoreCase(nameOrId)
                    || t.name().replace('–', '-').equalsIgnoreCase(nameOrId.replace('–', '-'))
                    || t.id().toString().equals(nameOrId))
        .findFirst()
        .orElseThrow(() -> new NotFoundException("Template not found: " + nameOrId));
  }

  /** Templates usable on a printer for a target kind. The PDF sheet takes any Zebra template. */
  public List<LabelTemplate> templatesFor(Printer p, String targetKind) {
    String fam = p.family().equals("sheet") ? "zebra" : p.family();
    return templates().stream()
        .filter(t -> t.printerFamily().equals(fam) || t.printerFamily().equals(p.family()))
        .filter(t -> targetKind == null || fits(t.target(), targetKind))
        .toList();
  }

  private static boolean fits(String templateTarget, String kind) {
    return templateTarget.equals(kind)
        || ("blank".equals(kind)
            && ("blank_tag".equals(templateTarget) || "item".equals(templateTarget)));
  }

  /** The template a target gets by default on a printer: category default, else the first fit. */
  public LabelTemplate defaultTemplate(Handle h, Printer p, Target t) {
    List<LabelTemplate> fit = templatesFor(p, t.kind());
    if (t.categoryId() != null) {
      Category c = h.attach(CategoryDao.class).findById(t.categoryId()).orElse(null);
      if (c != null) {
        UUID want =
            p.family().equals("dymo_d1") ? c.defaultTemplateDymoId() : c.defaultTemplateZebraId();
        for (LabelTemplate lt : fit) {
          if (lt.id().equals(want)) {
            return lt;
          }
        }
      }
    }
    if ("blank".equals(t.kind())) {
      for (LabelTemplate lt : fit) {
        if ("blank_tag".equals(lt.target()) || lt.name().contains("tag only")) {
          return lt;
        }
      }
    }
    // prefer a template matching the printer's media (e.g. 12 mm tape)
    return fit.stream()
        .filter(lt -> p.media() == null || p.media().equals(lt.media()))
        .findFirst()
        .or(() -> fit.stream().findFirst())
        .orElseThrow(
            () ->
                new ValidationException(
                    "no_template", "template", "No template fits " + p.name() + "."));
  }

  // ---------- targets ----------

  public Target itemTarget(Handle h, Item i) {
    return new Target("item", i.id(), i.assetTag(), i.categoryId(), LabelData.item(h, i));
  }

  public Target locationTarget(Handle h, Location l) {
    return new Target("location", l.id(), l.code(), null, LabelData.location(h, l));
  }

  public static Target blankTarget(String tag) {
    return new Target("blank", null, tag, null, LabelData.blank(tag));
  }

  public List<Target> itemTargets(List<Item> items) {
    return db.jdbi().withHandle(h -> items.stream().map(i -> itemTarget(h, i)).toList());
  }

  public Target locationTarget(Location l) {
    return db.jdbi().withHandle(h -> locationTarget(h, l));
  }

  // ---------- rendering ----------

  public Rendered render(Printer p, LabelTemplate override, List<Target> targets, int copies) {
    if (targets.isEmpty()) {
      throw new ValidationException("nothing_to_print", "targets", "Nothing to print.");
    }
    if (copies < 1 || copies > 20) {
      throw new ValidationException("copies_invalid", "copies", "Copies: 1–20.");
    }
    return db.jdbi()
        .withHandle(
            h -> {
              List<LabelTemplate> chosen = new ArrayList<>();
              for (Target t : targets) {
                chosen.add(override != null ? override : defaultTemplate(h, p, t));
              }
              return renderEach(p, chosen, targets, copies);
            });
  }

  /** Renders with one template per target (no database access). */
  public static Rendered renderEach(
      Printer p, List<LabelTemplate> templates, List<Target> targets, int copies) {
    List<BufferedImage> previews = new ArrayList<>();
    StringBuilder zpl = new StringBuilder();
    List<List<byte[]>> dymo = new ArrayList<>();
    for (int n = 0; n < targets.size(); n++) {
      LabelTemplate t = templates.get(n);
      Layout layout = Layout.parse(t.layoutJson());
      Map<String, Object> data = targets.get(n).data();
      Double w = t.widthMm() == null ? null : t.widthMm().doubleValue();
      double hmm = t.heightMm().doubleValue();
      switch (p.family()) {
        case "dymo_d1" -> {
          RasterRenderer.Scale s = RasterRenderer.Scale.dymo(p.dpi(), hmm, p.headDots(t.media()));
          BufferedImage img = RasterRenderer.render(layout, w, hmm, s, data);
          previews.add(img);
          boolean autoLength = w == null && layout.lengthMm() == null;
          List<byte[]> cols =
              DymoProtocol.fitToCutter(
                  DymoProtocol.columns(img), DymoProtocol.cutterColumns(p.dpi()), autoLength);
          for (int c = 0; c < copies; c++) {
            dymo.add(cols);
          }
        }
        case "zebra" -> {
          zpl.append(ZplRenderer.render(layout, w == null ? 40 : w, hmm, p, data, copies));
          previews.add(
              RasterRenderer.render(layout, w, hmm, RasterRenderer.Scale.uniform(p.dpi()), data));
        }
        default -> {
          BufferedImage img =
              RasterRenderer.render(layout, w, hmm, RasterRenderer.Scale.uniform(p.dpi()), data);
          for (int c = 0; c < copies; c++) {
            previews.add(img);
          }
        }
      }
    }
    LabelTemplate first = templates.get(0);
    return switch (p.family()) {
      case "dymo_d1" ->
          "javaprint".equals(p.driver())
              ? new Rendered("png", Payloads.png(previews), previews, null, first)
              : new Rendered("dymo_raster", Payloads.dymo(dymo), previews, null, first);
      case "zebra" ->
          new Rendered(
              "zpl",
              zpl.toString().getBytes(StandardCharsets.UTF_8),
              previews,
              zpl.toString(),
              first);
      case "sheet" -> new Rendered("pdf", PdfSheet.render(previews, 0), previews, null, first);
      default -> new Rendered("png", Payloads.png(previews), previews, null, first);
    };
  }

  // ---------- printing ----------

  /** Prints labels and records a "print" history event per item (SPEC 6.6 rule 6). */
  public Outcome print(
      Actor actor, Printer p, LabelTemplate override, List<Target> targets, int copies) {
    Permissions.require(actor, Action.PRINT_LABELS);
    Rendered r = render(p, override, targets, copies);
    Outcome out = deliver(actor, p, r, targets, copies);
    db.useTransaction(
        h -> {
          UUID req = Ids.newId();
          for (Target t : targets) {
            if (t.id() != null && ("item".equals(t.kind()) || "location".equals(t.kind()))) {
              Map<String, Object> ch = new LinkedHashMap<>();
              ch.put("printer", p.name());
              ch.put("template", r.first().name());
              ch.put("copies", copies);
              if (out.jobId() != null) {
                ch.put("job", out.jobId().toString());
              }
              HistoryRecorder.record(h, actor, req, t.kind(), t.id(), "print", ch);
            }
          }
        });
    return out;
  }

  private static volatile String localAgentName = Actor.localHost();

  /** This machine's agent name (config {@code agent.name}, default the hostname). */
  public static void localAgentName(String name) {
    localAgentName = name == null || name.isBlank() ? Actor.localHost() : name.trim();
  }

  public static String localAgentName() {
    return localAgentName;
  }

  /**
   * The one routing rule (FIXES B-01) for Print, Test Print, batch and auto-print: a PDF, a printer
   * without an agent, or one whose agent is this machine prints here; a printer that belongs to
   * another machine's agent gets a queued job for that agent (SPEC 6.7).
   */
  public static boolean printsHere(Printer p) {
    return !p.viaAgent() || p.agentName().trim().equalsIgnoreCase(localAgentName);
  }

  Outcome deliver(Actor actor, Printer p, Rendered r, List<Target> targets, int copies) {
    if ("pdf".equals(r.kind())) {
      try {
        Path f = Files.createTempFile("homelabinv-labels-", ".pdf");
        Files.write(f, r.payload());
        return new Outcome("pdf", null, f, null);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    if (printsHere(p)) {
      PrinterIo.send(p, r.kind(), r.payload());
      List<UUID> printed =
          targets.stream().map(Target::id).filter(java.util.Objects::nonNull).toList();
      List<String> blanks =
          targets.stream().filter(t -> "blank".equals(t.kind())).map(Target::code).toList();
      db.jdbi()
          .useHandle(
              h -> {
                dev.homelabinv.core.service.TagService.itemsPrinted(h, printed, r.first().id());
                if (!blanks.isEmpty()) { // PENDING-LABELS 3.3 step 3
                  dev.homelabinv.core.service.LabelPoolService.printed(
                      h, blanks, r.first().id(), p.id());
                }
              });
      return new Outcome("sent", null, null, null);
    }
    UUID id = Ids.newId();
    List<String> ids =
        targets.stream().map(t -> t.id() != null ? t.id().toString() : t.code()).toList();
    db.jdbi()
        .useExtension(
            LabelJobDao.class,
            d ->
                d.insert(
                    id,
                    p.id(),
                    r.first().id(),
                    Json.write(ids),
                    copies,
                    r.payload(),
                    r.kind(),
                    actor.userId()));
    String warn = null;
    Optional<Agent> a = db.jdbi().withExtension(AgentDao.class, d -> d.findByName(p.agentName()));
    if (a.isEmpty() || !a.get().online(Instant.now())) {
      warn = "Agent " + p.agentName() + " is offline: the job waits in the queue.";
    }
    return new Outcome("queued", id, null, warn);
  }

  /** Calibration / test label (SPEC 6.3 step 7): 1-dot border, 10 mm ruler, head height text. */
  public Outcome test(Actor actor, Printer p) {
    Permissions.require(actor, Action.PRINT_LABELS);
    boolean dymo = p.family().equals("dymo_d1");
    double h = dymo ? tapeMm(p.media()) : 25;
    double w = dymo ? 30 : 40;
    int dots = dymo ? p.headDots(p.media()) : (int) Math.round(h * p.dpi() / 25.4);
    StringBuilder els = new StringBuilder();
    els.append(
        String.format(
            java.util.Locale.ROOT,
            "{\"type\":\"rect\",\"x\":0,\"y\":0,\"w\":%.2f,\"h\":%.2f,\"width_mm\":0.15},",
            w,
            h));
    for (int mm = 0; mm <= 10; mm++) {
      double len = mm % 5 == 0 ? h * 0.35 : h * 0.18;
      els.append(
          String.format(
              java.util.Locale.ROOT,
              "{\"type\":\"line\",\"x1\":%d,\"y1\":0,\"x2\":%d,\"y2\":%.2f,\"width_mm\":0.15},",
              mm + 2,
              mm + 2,
              len));
    }
    els.append(
        String.format(
            java.util.Locale.ROOT,
            "{\"type\":\"text\",\"x\":14,\"y\":%.2f,\"w\":%.2f,\"h\":%.2f,\"value\":\"%d dots\",\"font\":\"sans-bold\",\"size_mm\":%.2f,\"fit\":\"shrink\"}",
            h * 0.3,
            w - 15,
            h * 0.5,
            dots,
            h * 0.3));
    String layout = "{\"length_mm\":" + w + ",\"padding_mm\":0,\"elements\":[" + els + "]}";
    LabelTemplate base = templatesFor(p, null).stream().findFirst().orElse(null);
    LabelTemplate t =
        new LabelTemplate(
            base == null ? null : base.id(),
            "Test label",
            "item",
            p.family(),
            p.media(),
            dymo ? null : java.math.BigDecimal.valueOf(w),
            java.math.BigDecimal.valueOf(h),
            layout,
            true,
            0);
    Target tg = new Target("test", null, "TEST", null, Map.of());
    Rendered r = renderEach(p, List.of(t), List.of(tg), 1);
    if (base == null && p.viaAgent()) {
      throw new PrinterException("No template for " + p.name() + " to attach the test job to.");
    }
    return deliver(actor, p, r, List.of(tg), 1);
  }

  static double tapeMm(String media) {
    return switch (media == null ? "" : media) {
      case "d1_9" -> 9;
      case "d1_6" -> 6;
      default -> 12;
    };
  }

  /** Zebra media calibration {@code ~JC} (SPEC 6.3). */
  public Outcome calibrate(Actor actor, Printer p) {
    Permissions.require(actor, Action.PRINT_LABELS);
    if (!"zpl".equals(p.driver())) {
      throw new ValidationException("not_zebra", "printer", "Calibrate is for Zebra printers.");
    }
    LabelTemplate base = templatesFor(p, null).get(0);
    Rendered r =
        new Rendered("zpl", "~JC\n".getBytes(StandardCharsets.US_ASCII), List.of(), "~JC\n", base);
    return deliver(actor, p, r, List.of(new Target("test", null, "CALIBRATE", null, Map.of())), 1);
  }

  // ---------- queue ----------

  public List<LabelJob> jobs(String status, int limit) {
    return db.jdbi().withExtension(LabelJobDao.class, d -> d.list(status, limit));
  }

  public LabelJob job(UUID id) {
    return db.jdbi()
        .withExtension(LabelJobDao.class, d -> d.findById(id))
        .orElseThrow(() -> new NotFoundException("Print job not found."));
  }

  public LabelJob job(String idOrPrefix) {
    try {
      return job(UUID.fromString(idOrPrefix));
    } catch (IllegalArgumentException e) {
      return jobs(null, 500).stream()
          .filter(j -> j.id().toString().replace("-", "").startsWith(idOrPrefix.replace("-", "")))
          .findFirst()
          .orElseThrow(() -> new NotFoundException("Print job not found: " + idOrPrefix));
    }
  }

  public void retry(Actor actor, UUID id) {
    Permissions.require(actor, Action.PRINT_LABELS);
    LabelJob j = job(id);
    Printer p = printer(j.printerId());
    if (!p.viaAgent()) {
      // a direct printer: send now
      byte[] payload = db.jdbi().withExtension(LabelJobDao.class, d -> d.payload(id));
      try {
        PrinterIo.send(p, j.payloadKind(), payload);
        db.jdbi()
            .useTransaction(
                h -> {
                  h.attach(LabelJobDao.class).finish(id, "printed", null);
                  dev.homelabinv.core.service.TagService.jobPrinted(h, id); // LABEL-REASSIGN 2.3
                });
      } catch (PrinterException e) {
        db.jdbi()
            .useExtension(LabelJobDao.class, d -> d.finish(id, "failed", trim(e.getMessage())));
        throw e;
      }
      return;
    }
    int n = db.jdbi().withExtension(LabelJobDao.class, d -> d.retry(id));
    if (n == 0) {
      throw new ValidationException(
          "not_retryable", "job", "Only failed or cancelled jobs can be retried.");
    }
  }

  public void cancel(Actor actor, UUID id) {
    Permissions.require(actor, Action.PRINT_LABELS);
    int n = db.jdbi().withExtension(LabelJobDao.class, d -> d.cancel(id));
    if (n == 0) {
      throw new ValidationException(
          "not_cancellable", "job", "Only queued or failed jobs can be cancelled.");
    }
  }

  public List<Agent> agents() {
    return db.jdbi().withExtension(AgentDao.class, AgentDao::list);
  }

  // ---------- admin ----------

  /** Saves a printer (admin, SPEC 9.1 MANAGE_PRINTERS). {@code id} null = new. */
  public Printer savePrinter(Actor actor, Printer p) {
    Permissions.require(actor, Action.MANAGE_PRINTERS);
    if (p.name() == null || p.name().isBlank()) {
      throw new ValidationException("name_required", "name", "Name is required.");
    }
    if (p.connection() == null || p.connection().isBlank()) {
      throw new ValidationException("connection_required", "connection", "Connection is required.");
    }
    if (!List.of("dymo_lm", "zpl", "javaprint", "pdf").contains(p.driver())) {
      throw new ValidationException(
          "driver_invalid", "driver", "Driver: dymo_lm, zpl, javaprint or pdf.");
    }
    String agent = p.agentName() == null || p.agentName().isBlank() ? null : p.agentName().trim();
    String settings = Json.write(p.settings() == null ? Map.of() : p.settings());
    return db.tx(
        h -> {
          PrinterDao d = h.attach(PrinterDao.class);
          UUID id = p.id();
          Map<String, Object> ch = new LinkedHashMap<>();
          if (id == null) {
            id = Ids.newId();
            d.insert(
                id,
                p.name().trim(),
                p.driver(),
                p.connection().trim(),
                p.model(),
                p.media(),
                p.dpi(),
                agent,
                p.isDefault(),
                settings,
                actor.userId());
            ch.put("name", java.util.Arrays.asList(null, p.name()));
            HistoryRecorder.record(h, actor, "printer", id, "create", ch);
          } else {
            Printer old =
                d.findById(id).orElseThrow(() -> new NotFoundException("Printer not found."));
            int n =
                d.update(
                    id,
                    p.version(),
                    p.name().trim(),
                    p.driver(),
                    p.connection().trim(),
                    p.model(),
                    p.media(),
                    p.dpi(),
                    agent,
                    p.isDefault(),
                    settings,
                    actor.userId());
            if (n == 0) {
              throw new dev.homelabinv.core.error.StaleDataException(
                  "Someone else changed this printer. Reload and try again.");
            }
            diff(ch, "connection", old.connection(), p.connection());
            diff(ch, "agent_name", old.agentName(), agent);
            diff(ch, "is_default", old.isDefault(), p.isDefault());
            diff(ch, "settings", old.settings(), p.settings());
            diff(ch, "name", old.name(), p.name());
            HistoryRecorder.record(h, actor, "printer", id, "update", ch);
          }
          if (p.isDefault()) {
            d.clearDefaultExcept(id);
          }
          return d.findById(id).orElseThrow();
        });
  }

  private static void diff(Map<String, Object> ch, String k, Object a, Object b) {
    if (!java.util.Objects.equals(a, b)) {
      ch.put(k, java.util.Arrays.asList(a, b));
    }
  }

  static String trim(String s) {
    if (s == null) {
      return null;
    }
    return s.length() > 500 ? s.substring(0, 499) + "…" : s;
  }
}
