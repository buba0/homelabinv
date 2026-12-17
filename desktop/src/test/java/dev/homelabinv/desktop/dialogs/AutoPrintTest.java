package dev.homelabinv.desktop.dialogs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.node.BooleanNode;
import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.AppContext;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** "Print when an item is created" works in the desktop app (labels.auto_print). */
class AutoPrintTest {
  @TempDir Path dir;

  @Test
  void aNewItemsLabelGoesToTheDefaultPrinterOnlyWhenTheSettingIsOn() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display");
    try (TestDb t = TestDb.fresh("autoprint")) {
      Path out = dir.resolve("label.zpl");
      new PrintService(t.db)
          .savePrinter(
              t.admin,
              new Printer(
                  null,
                  "File Zebra",
                  "zpl",
                  "file:" + out,
                  null,
                  "40x25",
                  203,
                  "",
                  true,
                  Map.of(),
                  0));
      Location site =
          new LocationService(t.db)
              .create(
                  t.editor,
                  new LocationInput(
                      "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
      Map<String, Object> f = new HashMap<>();
      f.put("name", "Auto drill");
      f.put("category", "Tool");
      f.put("location_id", site.id());
      Item item = new ItemService(t.db).create(t.editor, f, Map.of(), List.of());
      AppContext ctx = ctx(t, t.editor);
      javax.swing.JFrame frame = new javax.swing.JFrame();

      ItemFormDialog.autoPrint(frame, ctx, item); // setting off (default)
      Thread.sleep(1500);
      assertThat(Files.exists(out)).isFalse();

      t.db.useTransaction(
          h -> SettingsService.put(h, t.admin, "labels.auto_print", BooleanNode.TRUE));
      ItemFormDialog.autoPrint(frame, ctx, item);
      long end = System.currentTimeMillis() + 15_000;
      while (!Files.exists(out) && System.currentTimeMillis() < end) {
        Thread.sleep(100);
      }
      assertThat(Files.exists(out)).isTrue();
      assertThat(Files.readString(out)).contains(item.assetTag());
      frame.dispose();
    }
  }

  static AppContext ctx(TestDb t, Actor a) {
    return new AppContext(
        t.cfg,
        t.db,
        null,
        null,
        new AppUser(a.userId(), 0, a.username(), a.username(), a.role(), true, null, 0),
        new SchemaState(1, 1));
  }
}
