package dev.homelabinv.core.notify;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LabelPoolService.BatchRequest;
import dev.homelabinv.core.testing.TestDb;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.function.ToIntFunction;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** PENDING-LABELS.md 7.8 / 9.2: the label reminders and who sees them. */
class LabelRemindersIT {
  static TestDb t;
  static LabelPoolService pool;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("labelremind");
    pool = new LabelPoolService(t.db);
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static List<String> batch(int n, boolean printed, String note) {
    return pool.reserve(t.editor, new BatchRequest(n, null, 1, null, null, null, note, printed))
        .codes();
  }

  static int run(Alerts a, ToIntFunction<Handle> check) {
    return t.db.jdbi().withHandle(check::applyAsInt);
  }

  static List<String> titles(dev.homelabinv.core.service.Actor who) {
    return new NotificationService(t.db)
        .recent(who, 200).stream().map(NotificationService.Notification::title).toList();
  }

  @Test
  void remindersAndTheirAudience() {
    t.sql(
        "INSERT INTO settings (setting_key, value) VALUES ('labels.low_count', CAST('5' AS JSON))");
    List<String> waiting = batch(3, true, null);
    batch(2, false, "Order 1234");
    Alerts later = new Alerts(t.db, Clock.offset(Clock.systemUTC(), Duration.ofDays(40)));
    // weekly stale: once a week
    assertThat(run(later, later::labelsStale)).isEqualTo(1);
    assertThat(run(later, later::labelsStale)).isZero();
    // running low: 3 blank labels < 5, once until it's back above
    assertThat(run(later, later::labelsLow)).isEqualTo(1);
    assertThat(run(later, later::labelsLow)).isZero();
    batch(5, true, null);
    assertThat(run(later, later::labelsLow)).isZero(); // back above: re-armed
    pool.voidLabels(
        t.editor,
        pool.list(LabelPoolService.Filter.waiting()).stream().map(l -> l.code()).limit(4).toList(),
        LabelPoolService.VoidReason.LOST,
        null);
    assertThat(run(later, later::labelsLow)).isEqualTo(1);
    // reserved for more than a day
    assertThat(run(later, later::labelsNotPrinted)).isEqualTo(1);
    assertThat(run(later, later::labelsNotPrinted)).isZero();
    // a batch whose queued job failed
    t.sql("UPDATE printers SET agent_name = 'pi-zebra' WHERE name = 'Zebra 40x25'");
    List<String> queued = batch(2, false, "Failing batch");
    PrintService ps = new PrintService(t.db);
    var o =
        ps.print(
            t.editor,
            ps.printer("Zebra 40x25"),
            null,
            queued.stream().map(PrintService::blankTarget).toList(),
            1);
    assertThat(o.jobId()).isNotNull();
    t.sql(
        "UPDATE label_jobs SET status = 'failed', error = 'Zebra offline',"
            + " finished_at = UTC_TIMESTAMP(6) WHERE status = 'queued'");
    Alerts now = new Alerts(t.db);
    assertThat(run(now, now::labelsBatchFailed)).isEqualTo(1);
    assertThat(run(now, now::labelsBatchFailed)).isZero();

    List<String> editor = titles(t.editor);
    assertThat(editor)
        .anyMatch(s -> s.startsWith("3 labels waiting more than 30 days (oldest " + waiting.get(0)))
        .anyMatch(s -> s.startsWith("Only 3 blank labels left"))
        .anyMatch(s -> s.equals("2 labels never printed (batch Order 1234)"))
        .contains("Batch Failing batch: 0 of 2 printed (Zebra offline)");
    // viewers get none of them; admins see the batch notices too
    assertThat(titles(t.viewer)).noneMatch(s -> s.contains("label"));
    assertThat(titles(t.admin)).anyMatch(s -> s.startsWith("Batch Failing batch"));
    assertThat(new NotificationService(t.db).unreadCount(t.viewer))
        .isLessThan(new NotificationService(t.db).unreadCount(t.editor));
  }
}
