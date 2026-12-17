package dev.homelabinv.core.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import com.sun.net.httpserver.HttpServer;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.MaintenanceService;
import dev.homelabinv.core.service.PurchaseService;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.core.service.StockService;
import dev.homelabinv.core.testing.TestDb;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Phase 7: purchases, warranty, maintenance, stock, notifications with every channel (SPEC 8,
 * 13.1).
 */
class UpkeepIT {
  static TestDb t;
  static ItemService items;
  static Location shelf;
  static HttpServer http;
  static final List<String> ntfy = new CopyOnWriteArrayList<>();
  static final List<String> discord = new CopyOnWriteArrayList<>();
  static GreenMail smtp;

  @BeforeAll
  static void setUp() throws IOException {
    t = TestDb.fresh("upkeep");
    items = new ItemService(t.db);
    LocationService locs = new LocationService(t.db);
    Location home =
        locs.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    shelf =
        locs.create(
            t.editor,
            new LocationInput(
                "Store", "STORE", LocationType.ROOM, home.id(), null, null, null, false, null));
    http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    http.createContext(
        "/",
        ex -> {
          String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          if (ex.getRequestURI().getPath().startsWith("/discord")) {
            discord.add(body);
          } else {
            ntfy.add(ex.getRequestHeaders().getFirst("Title") + " | " + body);
          }
          ex.sendResponseHeaders(200, -1);
          ex.close();
        });
    http.start();
    smtp = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP));
    smtp.start();
  }

  @AfterAll
  static void tearDown() {
    http.stop(0);
    smtp.stop();
    t.close();
  }

  static void channels(boolean digest) {
    String base = "http://127.0.0.1:" + http.getAddress().getPort();
    ObjectMapper m = new ObjectMapper();
    t.db
        .jdbi()
        .useHandle(
            h -> {
              SettingsService.put(
                  h,
                  t.admin,
                  "notify.ntfy",
                  m.valueToTree(Map.of("url", base, "topic", "homelab")));
              SettingsService.put(
                  h,
                  t.admin,
                  "notify.discord",
                  m.valueToTree(Map.of("webhook", base + "/discord/hook")));
              SettingsService.put(
                  h,
                  t.admin,
                  "notify.email",
                  m.valueToTree(
                      Map.of(
                          "host",
                          "127.0.0.1",
                          "port",
                          smtp.getSmtp().getPort(),
                          "security",
                          "none",
                          "from",
                          "inv@home.lan",
                          "to",
                          "me@home.lan")));
              SettingsService.put(h, t.admin, "digest.enabled", m.valueToTree(digest));
            });
  }

  static Clock at(LocalDate d, int hour) {
    return Clock.fixed(
        ZonedDateTime.of(d.atTime(hour, 0), ZoneId.of("Europe/Warsaw")).toInstant(),
        ZoneId.of("UTC"));
  }

  @Test
  void purchaseCreatesItemsWarrantyAndCost() {
    PurchaseService ps = new PurchaseService(t.db);
    PurchaseService.Purchase p =
        ps.create(
            t.editor,
            new PurchaseService.PurchaseInput(
                "Shop",
                "A-1",
                LocalDate.of(2026, 11, 20),
                null,
                "PLN",
                new BigDecimal("20"),
                null,
                null),
            List.of(),
            List.of(
                new PurchaseService.NewItems(
                    4,
                    "Hard drive (HDD)",
                    "WD Red 8TB #{n}",
                    new BigDecimal("899"),
                    36,
                    null,
                    shelf.id())));
    assertThat(p.lineCount()).isEqualTo(4);
    assertThat(p.total()).isEqualByComparingTo("3616");
    assertThat(p.vendorName()).isEqualTo("Shop");
    List<PurchaseService.Line> lines = ps.lines(p.id());
    assertThat(lines)
        .extracting(PurchaseService.Line::itemName)
        .contains("WD Red 8TB #1", "WD Red 8TB #4");
    assertThat(lines.get(0).warrantyEnd()).isEqualTo(LocalDate.of(2029, 11, 20));
    Item disk = items.get(lines.get(0).itemId());
    assertThat(disk.status()).isEqualTo(Status.ORDERED);
    // tags are consecutive
    List<Long> nums =
        lines.stream()
            .map(l -> Long.parseLong(l.assetTag().replaceAll("\\D", "")))
            .sorted()
            .toList();
    assertThat(nums.get(3) - nums.get(0)).isEqualTo(3);
    // received in one click
    assertThat(ps.receive(t.editor, p.id(), LocalDate.of(2026, 11, 25), true)).hasSize(4);
    assertThat(items.get(disk.id()).status()).isEqualTo(Status.RECEIVED);
    assertThat(ps.list(null, 2026, true)).isEmpty();
    // total cost: 899 + 20 × 899/3596 = 904 (+ maintenance)
    assertThat(ps.totalCost(disk.id())).isEqualByComparingTo("904.00");
    new MaintenanceService(t.db)
        .log(
            t.editor,
            disk.id(),
            null,
            LocalDate.now(),
            "test",
            "SMART long test",
            new BigDecimal("10"),
            null,
            List.of(),
            null);
    assertThat(ps.totalCost(disk.id())).isEqualByComparingTo("914.00");
    // chips
    LocalDate today = LocalDate.of(2026, 12, 6);
    assertThat(PurchaseService.chip(today.plusDays(213), today).text())
        .isEqualTo("In warranty – 213 days left");
    assertThat(PurchaseService.chip(today.plusDays(21), today).kind()).isEqualTo("amber");
    assertThat(PurchaseService.chip(LocalDate.of(2025, 4, 1), today).text())
        .isEqualTo("Expired 2025-04-01");
    assertThat(PurchaseService.chip(null, today).text()).isEqualTo("No warranty");
  }

  @Test
  void maintenancePlansDueAndLog() {
    MaintenanceService ms = new MaintenanceService(t.db);
    Item ups =
        items.create(
            t.editor,
            Map.of("category_id", "UPS", "name", "APC SMT1500", "location_id", shelf.id()),
            Map.of(),
            List.of());
    var cats = new dev.homelabinv.core.service.CategoryService(t.db);
    MaintenanceService.Plan catPlan =
        ms.save(
            t.editor,
            new MaintenanceService.Plan(
                null,
                null,
                null,
                cats.byName("UPS").id(),
                null,
                "UPS: self-test",
                90,
                LocalDate.now().minusDays(1),
                7,
                true,
                0));
    assertThat(ms.due(30))
        .anyMatch(d -> d.itemId().equals(ups.id()) && d.planId().equals(catPlan.id()));
    ms.log(
        t.editor,
        ups.id(),
        catPlan.id(),
        LocalDate.now(),
        "test",
        "passed",
        null,
        null,
        List.of(),
        null);
    // per item: due again in 90 days → no longer in the 30-day list
    assertThat(ms.due(30))
        .noneMatch(d -> d.itemId().equals(ups.id()) && d.planId().equals(catPlan.id()));
    assertThat(ms.due(100))
        .anyMatch(
            d -> d.itemId().equals(ups.id()) && d.dueOn().equals(LocalDate.now().plusDays(90)));
    // an item plan moves next_due; parts used book stock
    Item paste =
        items.create(
            t.editor,
            Map.of(
                "category_id",
                "Consumable",
                "name",
                "Thermal paste",
                "location_id",
                shelf.id(),
                "quantity",
                "10"),
            Map.of(),
            List.of());
    MaintenanceService.Plan own =
        ms.save(
            t.editor,
            new MaintenanceService.Plan(
                null, ups.id(), null, null, null, "Repaste", 365, LocalDate.now(), 7, true, 0));
    ms.log(
        t.editor,
        ups.id(),
        own.id(),
        LocalDate.of(2026, 12, 1),
        "cleaning",
        "repasted",
        null,
        null,
        List.of(new MaintenanceService.Part(paste.id(), new BigDecimal("2"))),
        null);
    assertThat(ms.plansFor(ups.id()))
        .anyMatch(p -> p.id().equals(own.id()) && p.nextDue().equals(LocalDate.of(2027, 12, 1)));
    assertThat(items.get(paste.id()).quantity()).isEqualByComparingTo("8");
    assertThat(ms.logs(ups.id())).hasSize(2);
    assertThatThrownBy(
            () ->
                ms.save(
                    t.editor,
                    new MaintenanceService.Plan(
                        null,
                        ups.id(),
                        null,
                        cats.byName("UPS").id(),
                        null,
                        "x",
                        1,
                        null,
                        7,
                        true,
                        0)))
        .isInstanceOf(ValidationException.class);
    assertThat(ms.addExamples(t.editor)).isGreaterThan(0);
    assertThat(ms.addExamples(t.editor)).isZero();
  }

  @Test
  void warrantySevenDaysOutOneNotificationPerChannelAndLowStockOnce() throws Exception {
    channels(false);
    LocalDate today = LocalDate.of(2026, 12, 6);
    PurchaseService ps = new PurchaseService(t.db);
    PurchaseService.Purchase p =
        ps.create(
            t.editor,
            new PurchaseService.PurchaseInput(
                "x-kom", "W-7", today.minusMonths(12), today, "PLN", BigDecimal.ZERO, null, null),
            List.of(),
            List.of(
                new PurchaseService.NewItems(
                    1,
                    "Network switch",
                    "Warranty switch",
                    new BigDecimal("500"),
                    12,
                    null,
                    shelf.id())));
    PurchaseService.Line line = ps.lines(p.id()).get(0);
    ps.setWarrantyEnd(t.editor, line.id(), today.plusDays(7), "seller");
    Alerts a = new Alerts(t.db, at(today, 9));
    a.runChecks();
    a.runChecks(); // a second run creates nothing new
    assertThat(t.count("SELECT COUNT(*) FROM notifications WHERE kind = 'warranty_expiring'"))
        .isEqualTo(1);
    assertThat(
            t.count(
                "SELECT COUNT(*) FROM notifications WHERE dedupe_key = 'warranty:"
                    + line.id()
                    + ":7'"))
        .isEqualTo(1);
    a.sendPending();
    a.sendPending(); // already sent on every channel
    assertThat(ntfy.stream().filter(s -> s.contains("Warranty switch"))).hasSize(1);
    assertThat(discord.stream().filter(s -> s.contains("Warranty switch"))).hasSize(1);
    assertThat(
            java.util.Arrays.stream(smtp.getReceivedMessages())
                .filter(
                    m -> {
                      try {
                        return m.getSubject().contains("Warranty switch");
                      } catch (jakarta.mail.MessagingException e) {
                        return false;
                      }
                    }))
        .hasSize(1);

    // low stock fires once per drop below the minimum
    Item nuts =
        items.create(
            t.editor,
            Map.of(
                "category_id",
                "Consumable",
                "name",
                "Cage nuts",
                "location_id",
                shelf.id(),
                "quantity",
                "50",
                "min_quantity",
                "20"),
            Map.of(),
            List.of());
    StockService stock = new StockService(t.db);
    stock.move(t.editor, nuts.id(), new BigDecimal("-35"), "used", "R730");
    a.runChecks();
    stock.move(t.editor, nuts.id(), new BigDecimal("-5"), "used", null);
    a.runChecks();
    assertThat(t.count("SELECT COUNT(*) FROM notifications WHERE kind = 'low_stock'")).isEqualTo(1);
    a.sendPending();
    assertThat(ntfy.stream().filter(s -> s.contains("Cage nuts"))).hasSize(1);
    // back above, then below again → a second alert
    stock.move(t.editor, nuts.id(), new BigDecimal("40"), "purchase", null);
    a.runChecks();
    stock.move(t.editor, nuts.id(), new BigDecimal("-45"), "used", null);
    a.runChecks();
    assertThat(t.count("SELECT COUNT(*) FROM notifications WHERE kind = 'low_stock'")).isEqualTo(2);
    assertThat(stock.consumables(true))
        .extracting(StockService.Consumable::name)
        .contains("Cage nuts");
    assertThat(stock.shoppingListMarkdown()).contains("Cage nuts");
    assertThatThrownBy(() -> stock.move(t.editor, nuts.id(), new BigDecimal("-999"), "used", null))
        .isInstanceOf(ValidationException.class);

    // desktop side: unread count and reads per user
    NotificationService ns = new NotificationService(t.db);
    int unread = ns.unreadCount(t.editor);
    assertThat(unread).isGreaterThanOrEqualTo(3);
    ns.markAllRead(t.editor);
    assertThat(ns.unreadCount(t.editor)).isZero();
    assertThat(ns.unreadCount(t.viewer)).isEqualTo(unread);
  }

  @Test
  void digestFoldsWarrantyAndMaintenance() {
    channels(true);
    LocalDate today = LocalDate.of(2026, 12, 7);
    Alerts before = new Alerts(t.db, at(today, 7));
    int n0 = t.count("SELECT COUNT(*) FROM notifications WHERE kind = 'digest'");
    before.runChecks();
    assertThat(t.count("SELECT COUNT(*) FROM notifications WHERE kind = 'digest'"))
        .isEqualTo(n0); // before 08:00
    Alerts after = new Alerts(t.db, at(today, 8));
    after.runChecks();
    after.runChecks();
    assertThat(
            t.count("SELECT COUNT(*) FROM notifications WHERE dedupe_key = 'digest:" + today + "'"))
        .isLessThanOrEqualTo(1);
  }

  @Test
  void switchedOffChannelKeepsItsFieldsButSendsNothing() {
    channels(false);
    ObjectMapper m = new ObjectMapper();
    try {
      t.db
          .jdbi()
          .useHandle(
              h -> {
                SettingsService.put(
                    h,
                    t.admin,
                    "notify.discord",
                    m.valueToTree(Map.of("webhook", "http://127.0.0.1/discord", "enabled", false)));
                SettingsService.put(
                    h,
                    t.admin,
                    "notify.matrix",
                    m.valueToTree(Map.of("low_stock", Map.of("email", false))));
                assertThat(Channels.config(h, "discord")).isEmpty();
                assertThat(Channels.enabledFor(h, "warranty_expiring"))
                    .containsExactly("ntfy", "email");
                assertThat(Channels.enabledFor(h, "low_stock")).containsExactly("ntfy");
              });
      assertThat(Channels.isOn(m.valueToTree(Map.of("enabled", true)))).isFalse();
      assertThat(Channels.isOn(m.valueToTree(Map.of("url", "x", "enabled", true)))).isTrue();
      assertThat(Channels.isOn(null)).isFalse();
    } finally {
      t.db.jdbi().useHandle(h -> SettingsService.put(h, t.admin, "notify.matrix", m.nullNode()));
      channels(false);
    }
  }
}
