package dev.homelabinv.desktop.labels;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LabelDraft;
import dev.homelabinv.core.service.LabelPoolService.Label;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.ReassignRequest;
import dev.homelabinv.core.service.TagService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Picker;
import dev.homelabinv.desktop.components.Pickers;
import dev.homelabinv.desktop.ui.Buttons;
import dev.homelabinv.desktop.ui.Toast;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import net.miginfocom.swing.MigLayout;

/**
 * Fill Into Existing Item… (PENDING-LABELS.md 5.6): a label stuck on a device that is already in
 * the inventory under another code. The item takes the label's code (LABEL-REASSIGN.md "claim
 * existing", its 5.2); its old code is retired or kept as a blank tag; ticked draft values are
 * copied onto the item.
 */
public final class FillIntoExisting {
  private FillIntoExisting() {}

  /** One draft value that can be copied (5.6): the item's value next to the draft's. */
  public record Row(String key, String label, String itemValue, String draftValue, boolean tick) {}

  /** Opens the window for {@code label}; {@code onDone} runs on the EDT after it worked. */
  public static void open(Window owner, AppContext ctx, Label label, Runnable onDone) {
    String code = label.code();
    JDialog d =
        new JDialog(
            owner, "Fill " + code + " into an existing item", JDialog.ModalityType.MODELESS);
    d.setName("fillIntoExisting");
    Picker<Item> item = Pickers.item(ctx, "intoItem");
    JPanel copy = new JPanel(new MigLayout("insets 0, wrap 4", "[][][grow,fill][grow,fill]"));
    copy.setName("intoCopy");
    List<JCheckBox> ticks = new ArrayList<>();
    List<Row> rows = new ArrayList<>();
    JRadioButton retire = new JRadioButton("Retire it", true);
    retire.setName("intoRetire");
    JRadioButton keep = new JRadioButton("Keep the sticker as a blank tag");
    keep.setName("intoKeep");
    ButtonGroup g = new ButtonGroup();
    g.add(retire);
    g.add(keep);
    JLabel oldCode = new JLabel("The item's old code:");
    JButton go = Buttons.primary("Fill Into Item");
    go.setName("intoGo");
    go.setEnabled(false);
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(e -> d.dispose());
    JPanel p = new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 1, hidemode 3", "[grow,fill]"));
    p.add(
        new JLabel(
            "<html>The item takes <b>"
                + code
                + "</b>. Pick the item the label is stuck on.</html>"));
    p.add(item, "w 420:");
    p.add(oldCode, "gaptop 8");
    p.add(retire, "split 2");
    p.add(keep);
    JLabel copyTitle = new JLabel("Copy from the label's draft (ticked values replace the item's)");
    copyTitle.setVisible(false);
    copy.setVisible(false);
    p.add(copyTitle, "gaptop 8");
    p.add(copy);
    p.add(Buttons.bar(d.getRootPane(), go, cancel));
    item.onChange(
        it -> {
          go.setEnabled(it != null);
          copy.removeAll();
          ticks.clear();
          rows.clear();
          if (it == null) {
            copy.setVisible(false);
            copyTitle.setVisible(false);
            d.pack();
            return;
          }
          oldCode.setText("The item's old code " + it.assetTag() + ":");
          Background.run(
              () -> rows(ctx, it, label.draft()),
              list -> {
                rows.addAll(list);
                copy.add(new JLabel(""));
                copy.add(header("Field"));
                copy.add(header("Item now"));
                copy.add(header("Draft"));
                for (Row r : list) {
                  JCheckBox cb = new JCheckBox("", r.tick());
                  cb.setName("intoCopy." + r.key());
                  ticks.add(cb);
                  copy.add(cb);
                  copy.add(new JLabel(r.label()));
                  copy.add(new JLabel(r.itemValue().isEmpty() ? "–" : r.itemValue()));
                  copy.add(new JLabel(r.draftValue()));
                }
                copy.setVisible(!list.isEmpty());
                copyTitle.setVisible(!list.isEmpty());
                d.pack();
              },
              e -> ErrorDialog.show(d, e));
        });
    go.addActionListener(
        e -> {
          Item it = item.value();
          if (it == null) {
            return;
          }
          List<String> picked = new ArrayList<>();
          for (int i = 0; i < rows.size(); i++) {
            if (ticks.get(i).isSelected()) {
              picked.add(rows.get(i).key());
            }
          }
          go.setEnabled(false);
          run(d, ctx, label, it, keep.isSelected(), picked, false, onDone);
        });
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
  }

  private static JLabel header(String s) {
    JLabel l = new JLabel(s);
    l.setForeground(Tokens.MUTED_TEXT.color());
    return l;
  }

  private static void run(
      JDialog d,
      AppContext ctx,
      Label label,
      Item it,
      boolean keepOld,
      List<String> copyKeys,
      boolean acceptWarnings,
      Runnable onDone) {
    Background.run(
        () -> apply(ctx, label, it.id(), keepOld, copyKeys, acceptWarnings),
        done -> {
          Toast.show(
              d.getOwner() != null ? d.getOwner() : d,
              label.code()
                  + " is now on "
                  + done.name()
                  + " ("
                  + it.assetTag()
                  + " "
                  + (keepOld ? "kept as a blank tag" : "retired")
                  + ")");
          d.dispose();
          onDone.run();
        },
        e -> {
          if (e instanceof ValidationException v && "accept_warnings".equals(v.code())) {
            if (JOptionPane.showConfirmDialog(
                    d,
                    v.getMessage() + "\n\nFill into " + it.assetTag() + " anyway?",
                    d.getTitle(),
                    JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE)
                == JOptionPane.OK_OPTION) {
              run(d, ctx, label, it, keepOld, copyKeys, true, onDone);
              return;
            }
          } else {
            ErrorDialog.show(d, e);
          }
          for (var c : d.getContentPane().getComponents()) {
            c.setEnabled(true);
          }
        });
  }

  /**
   * The claim-existing reassignment, then the ticked draft values onto the item. Off the EDT.
   * Returns the item as it is afterwards.
   */
  public static Item apply(
      AppContext ctx,
      Label label,
      UUID itemId,
      boolean keepOld,
      List<String> copyKeys,
      boolean acceptWarnings) {
    ReassignRequest r =
        new ReassignRequest(
            label.code(),
            itemId,
            null,
            ReassignRequest.OldOwner.NEW_CODE,
            keepOld ? ReassignRequest.OldCodeFate.POOL : ReassignRequest.OldCodeFate.RETIRE,
            "Filled from a pending label",
            acceptWarnings,
            null,
            null,
            null,
            true);
    new TagService(ctx.db()).reassign(ctx.actor(), r);
    ItemService items = new ItemService(ctx.db());
    Item now = items.get(itemId);
    LabelDraft d = label.draft();
    if (d == null || copyKeys.isEmpty()) {
      return now;
    }
    Map<String, Object> f = new LinkedHashMap<>();
    Map<String, Object> custom = new LinkedHashMap<>();
    for (String k : copyKeys) {
      switch (k) {
        case LabelDraft.NAME -> f.put("name", d.text(LabelDraft.NAME));
        case LabelDraft.MANUFACTURER -> f.put("manufacturer_id", d.text(LabelDraft.MANUFACTURER));
        case LabelDraft.MODEL -> f.put("model", d.text(LabelDraft.MODEL));
        case LabelDraft.SERIAL -> f.put("serial_number", d.text(LabelDraft.SERIAL));
        case LabelDraft.LOCATION -> {}
        default -> {
          if (k.startsWith("custom.")) {
            String key = k.substring("custom.".length());
            custom.put(key, d.custom().get(key));
          }
        }
      }
    }
    if (!f.isEmpty() || !custom.isEmpty()) {
      now = items.update(ctx.actor(), itemId, now.version(), f, custom);
    }
    if (copyKeys.contains(LabelDraft.LOCATION) && d.id(LabelDraft.LOCATION) != null) {
      Integer u = d.integer(LabelDraft.RACK_U);
      ItemService.RackPos pos =
          u == null
              ? null
              : new ItemService.RackPos(
                  u,
                  now.rackUHeight() == null ? 1 : now.rackUHeight(),
                  d.text(LabelDraft.RACK_FACE) == null
                      ? dev.homelabinv.core.domain.RackFace.FRONT
                      : dev.homelabinv.core.domain.RackFace.valueOf(
                          d.text(LabelDraft.RACK_FACE).toUpperCase(java.util.Locale.ROOT)));
      items.move(ctx.actor(), List.of(itemId), d.id(LabelDraft.LOCATION), pos);
      now = items.get(itemId);
    }
    return now;
  }

  /**
   * The draft values that can be copied, each with the item's current value. All unticked except
   * the location when the item has none (5.6).
   */
  public static List<Row> rows(AppContext ctx, Item it, LabelDraft d) {
    List<Row> out = new ArrayList<>();
    if (d == null || d.isEmpty()) {
      return out;
    }
    add(out, LabelDraft.NAME, "Name", it.name(), d.text(LabelDraft.NAME));
    String mfr = "";
    if (it.manufacturerId() != null) {
      mfr =
          ctx.db()
              .jdbi()
              .withHandle(
                  h ->
                      h.createQuery("SELECT name FROM manufacturers WHERE id = :i")
                          .bind("i", it.manufacturerId())
                          .mapTo(String.class)
                          .findOne()
                          .orElse(""));
    }
    add(out, LabelDraft.MANUFACTURER, "Manufacturer", mfr, d.text(LabelDraft.MANUFACTURER));
    add(out, LabelDraft.MODEL, "Model", it.model(), d.text(LabelDraft.MODEL));
    add(out, LabelDraft.SERIAL, "Serial", it.serialNumber(), d.text(LabelDraft.SERIAL));
    UUID loc = d.id(LabelDraft.LOCATION);
    if (loc != null) {
      LocationService ls = new LocationService(ctx.db());
      Location draftLoc = ls.get(loc);
      String now = "";
      if (it.locationId() != null) {
        now = ls.get(it.locationId()).code();
      }
      Integer u = d.integer(LabelDraft.RACK_U);
      out.add(
          new Row(
              LabelDraft.LOCATION,
              "Location",
              now,
              draftLoc.code() + (u == null ? "" : " U" + u),
              it.locationId() == null && it.parentId() == null));
    }
    d.custom()
        .forEach(
            (k, v) -> {
              Object cur = it.custom().get(k);
              out.add(
                  new Row(
                      "custom." + k,
                      k,
                      cur == null ? "" : String.valueOf(cur),
                      String.valueOf(v),
                      false));
            });
    return out;
  }

  private static void add(List<Row> out, String key, String label, String now, String draft) {
    if (draft != null && !Objects.equals(draft, now)) {
      out.add(new Row(key, label, now == null ? "" : now, draft, false));
    }
  }
}
