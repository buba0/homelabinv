package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.FieldErrors;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import dev.homelabinv.desktop.util.UiState;
import java.awt.Window;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import net.miginfocom.swing.MigLayout;

/**
 * "Claim tag" (SPEC 6.6 step 4) and "Create item with this serial" (7.1 step 8): category, name,
 * location, serial. Everything else can be added later.
 */
public final class ClaimDialog extends JDialog {
  private ClaimDialog(
      Window owner,
      AppContext ctx,
      String tag,
      String serial,
      List<Category> cats,
      List<LocationService.Node> locs,
      Consumer<Item> done,
      java.util.function.Function<Map<String, Object>, Item> creator) {
    super(
        owner,
        creator != null
            ? "New item from label " + tag
            : tag != null ? "Claim tag " + tag : "New item",
        ModalityType.APPLICATION_MODAL);
    // FIXES F-05: category and location pickers, as in Add Item
    // SPEC-MENUS 9.1: hidden categories left out; editors can create one here too
    List<Category> all = new java.util.ArrayList<>(cats);
    var cat =
        dev.homelabinv.desktop.components.Pickers.categoryForItems(
            ctx,
            "claimCategory",
            all,
            new dev.homelabinv.core.service.CategoryService(ctx.db()).hidden(),
            null,
            made -> all.add(made.category()));
    JTextField name = new JTextField();
    name.setName("claimName");
    JTextField ser = new JTextField(serial == null ? "" : serial);
    var loc =
        dev.homelabinv.desktop.components.Pickers.location(
            ctx, "claimLocation", locs, x -> true, null);
    String last = UiState.getString("claim.location", null);
    if (last != null) {
      locs.stream()
          .map(LocationService.Node::location)
          .filter(x -> x.id().toString().equals(last))
          .findFirst()
          .ifPresent(loc::setValue);
    }
    FieldErrors errors = new FieldErrors();
    JPanel p = new JPanel(new MigLayout("insets 12, wrap 2", "[right][grow,fill,340]"));
    if (tag != null) {
      JLabel t = new JLabel(tag);
      t.setFont(t.getFont().deriveFont(java.awt.Font.BOLD, t.getFont().getSize2D() * 1.6f));
      p.add(new JLabel("Tag"));
      p.add(t);
      if (creator != null) {
        // LABEL-REASSIGN 3.2: the code is locked; saving moves it onto the new item
        t.setName("claimLockedTag");
        p.add(new JLabel("<html><small>From label " + tag + " (locked)</small></html>"), "skip 1");
      }
    }
    p.add(new JLabel("Category"));
    p.add(cat);
    p.add(new JLabel("Name"));
    p.add(name);
    p.add(errors.register("name", name), "skip 1");
    p.add(new JLabel("Serial"));
    p.add(ser);
    p.add(new JLabel("Location"));
    p.add(loc);
    p.add(errors.register("location_id", loc.field()), "skip 1");
    JButton save = new JButton("Save");
    save.setName("claimSave");
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(a -> dispose());
    save.addActionListener(
        a -> {
          errors.clear();
          if (!cat.resolveTyped() | !loc.resolveTyped()) {
            return;
          }
          Map<String, Object> f = new LinkedHashMap<>();
          Category c = cat.value();
          f.put("category_id", c == null ? null : c.id());
          f.put("name", name.getText().isBlank() ? null : name.getText().trim());
          if (!ser.getText().isBlank()) {
            f.put("serial_number", ser.getText().trim());
          }
          if (tag != null && creator == null) {
            f.put("asset_tag", tag);
          }
          Location l = loc.value();
          if (l == null) {
            errors.show(
                new dev.homelabinv.core.error.ValidationException(
                    "location_required", "location_id", "Pick a location."));
            return;
          }
          f.put("location_id", l.id());
          UiState.putString("claim.location", l.id().toString());
          save.setEnabled(false);
          Background.run(
              () ->
                  creator != null
                      ? creator.apply(f)
                      : new ItemService(ctx.db()).create(ctx.actor(), f, Map.of(), List.of()),
              item -> {
                dispose();
                done.accept(item);
              },
              e -> {
                save.setEnabled(true);
                if (!(e instanceof dev.homelabinv.core.error.ValidationException v
                    && errors.show(v))) {
                  ErrorDialog.show(this, e);
                }
              });
        });
    p.add(save, "span 2, split 2, tag ok");
    p.add(cancel, "tag cancel");
    setContentPane(p);
    getRootPane().setDefaultButton(save);
    pack();
    setLocationRelativeTo(owner);
    addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowOpened(java.awt.event.WindowEvent e) {
            name.requestFocusInWindow();
          }
        });
  }

  /** {@code tag} null = a plain new item (e.g. with a scanned serial). */
  public static void open(
      Window owner, AppContext ctx, String tag, String serial, Consumer<Item> done) {
    open(owner, ctx, tag, serial, done, null);
  }

  /**
   * Add Item with {@code tag} locked (LABEL-REASSIGN 3.2, 5.3 Mod+N): Save hands the fields
   * (without the tag) to {@code creator}, which moves the code onto the new item. Runs off the EDT.
   */
  public static void fromLabel(
      Window owner,
      AppContext ctx,
      String tag,
      java.util.function.Function<Map<String, Object>, Item> creator,
      Consumer<Item> done) {
    open(owner, ctx, tag, null, done, creator);
  }

  private static void open(
      Window owner,
      AppContext ctx,
      String tag,
      String serial,
      Consumer<Item> done,
      java.util.function.Function<Map<String, Object>, Item> creator) {
    Background.run(
        () ->
            new Object[] {
              new CategoryService(ctx.db()).list(), new LocationService(ctx.db()).tree()
            },
        r -> {
          @SuppressWarnings("unchecked")
          List<Category> cats = (List<Category>) r[0];
          @SuppressWarnings("unchecked")
          List<LocationService.Node> locs = (List<LocationService.Node>) r[1];
          new ClaimDialog(owner, ctx, tag, serial, cats, locs, done, creator).setVisible(true);
        },
        e -> ErrorDialog.show(owner, e));
  }
}
