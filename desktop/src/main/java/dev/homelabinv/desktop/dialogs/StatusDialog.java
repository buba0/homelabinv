package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.domain.Vendor;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.VendorDao;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.Node;
import dev.homelabinv.core.service.StatusService;
import dev.homelabinv.core.service.StatusService.ChildChoice;
import dev.homelabinv.core.service.StatusService.ChildMode;
import dev.homelabinv.core.service.StatusService.FieldSpec;
import dev.homelabinv.core.service.StatusService.Requirements;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.FieldErrors;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import net.miginfocom.swing.MigLayout;

/**
 * Status change (SPEC 12.4): only allowed targets in the combo (admins also see the rest, marked
 * "override"), then the required fields from 5.3, then the children cascade table (5.4).
 */
public final class StatusDialog extends JDialog {
  private final AppContext ctx;
  private final List<Item> items;
  private final List<Vendor> vendors;
  private final List<Node> locations;
  private final JComboBox<Status> target = new JComboBox<>();
  private final JPanel fieldsPanel =
      new JPanel(new MigLayout("insets 0, wrap 2, hidemode 3", "[right]rel[grow,fill]"));
  private final JPanel childrenPanel = new JPanel(new MigLayout("insets 0, wrap 3", "[grow][][]"));
  // FIXES F-04: linked items offered with lending, returning, selling, disposing, retiring
  private final JPanel linkedPanel =
      new JPanel(new MigLayout("insets 0, wrap 1, gap 0, hidemode 3"));
  private final Map<javax.swing.JCheckBox, Item> linkedBoxes = new LinkedHashMap<>();
  private final JTextField reason = new JTextField();
  private final JLabel reasonLabel = new JLabel("Override reason *");
  private final JLabel info = new JLabel(" ");
  private final JButton save = new JButton("Change status");
  private final Map<String, Supplier<String>> inputs = new LinkedHashMap<>();
  private final Map<UUID, Supplier<ChildChoice>> childInputs = new LinkedHashMap<>();
  private FieldErrors errors = new FieldErrors();
  private Requirements current;
  private boolean changed;

  private StatusDialog(
      Window owner,
      AppContext ctx,
      List<Item> items,
      Set<Status> targets,
      List<Vendor> vendors,
      List<Node> locations) {
    super(
        owner,
        items.size() == 1
            ? "Change status – " + items.get(0).assetTag()
            : "Change status – " + items.size() + " items",
        ModalityType.APPLICATION_MODAL);
    this.ctx = ctx;
    this.items = items;
    this.vendors = vendors;
    this.locations = locations;
    target.setName("statusTarget");
    save.setName("statusSave");
    Item first = items.get(0);
    for (Status s : targets) {
      target.addItem(s);
    }
    target.setRenderer(
        new DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            String text =
                v == null ? "" : String.valueOf(dev.homelabinv.desktop.theme.Codes.text(null, v));
            if (v instanceof Status st
                && items.stream()
                    .anyMatch(
                        it ->
                            !dev.homelabinv.core.domain.StatusTransitions.isAllowed(
                                it.status(), st))) {
              text += "   (admin override)";
            }
            return super.getListCellRendererComponent(l, text, i, s, f);
          }
        });
    JPanel p = new JPanel(new MigLayout("insets 12, wrap 1, hidemode 3", "[grow,fill]"));
    p.add(
        new JLabel(
            items.size() == 1
                ? first.assetTag() + "  " + first.name() + "  ·  now " + first.status()
                : items.size() + " items"));
    p.add(new JLabel("New status"), "split 2, growx 0");
    p.add(target);
    p.add(fieldsPanel);
    p.add(reasonLabel, "split 2, growx 0");
    p.add(reason);
    p.add(childrenPanel);
    linkedPanel.setName("linkedItems");
    linkedPanel.setVisible(false);
    p.add(linkedPanel, "hidemode 3");
    p.add(info);
    JButton cancel = new JButton("Cancel");
    p.add(save, "split 2, tag ok, growx 0");
    p.add(cancel, "tag cancel, growx 0");
    getRootPane().setDefaultButton(save);
    cancel.addActionListener(e -> dispose());
    save.addActionListener(e -> save());
    target.addActionListener(e -> loadRequirements());
    getRootPane()
        .registerKeyboardAction(
            e -> dispose(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
    setContentPane(p);
    loadLinked();
    if (targets.isEmpty()) {
      info.setText(
          "No status change is allowed from " + first.status() + " (admin override only).");
      save.setEnabled(false);
      reasonLabel.setVisible(false);
      reason.setVisible(false);
    } else {
      target.setSelectedIndex(0);
    }
    pack();
    setMinimumSize(new java.awt.Dimension(460, 200));
    setLocationRelativeTo(owner);
  }

  /** Opens the dialog for one or more items; {@code after} runs when the status changed. */
  public static void open(Window owner, AppContext ctx, List<Item> items, Runnable after) {
    open(owner, ctx, items, null, after);
  }

  /** As {@link #open}, with a target already picked (scan modes: Status, Check out). */
  public static void open(
      Window owner, AppContext ctx, List<Item> items, Status preselect, Runnable after) {
    if (items.isEmpty()) {
      return;
    }
    Background.run(
        () -> {
          Set<Status> targets = null;
          for (Item i : items) {
            Set<Status> t = StatusService.targets(ctx.actor(), i);
            if (targets == null) {
              targets = new LinkedHashSet<>(t);
            } else {
              targets.retainAll(t); // only transitions valid for all selected (SPEC 10.3)
            }
          }
          // allowed targets first, override ones after
          List<Status> ordered = new ArrayList<>();
          for (Status s : Status.values()) {
            if (targets.contains(s)
                && items.stream()
                    .allMatch(
                        i ->
                            dev.homelabinv.core.domain.StatusTransitions.isAllowed(
                                i.status(), s))) {
              ordered.add(s);
            }
          }
          for (Status s : Status.values()) {
            if (targets.contains(s) && !ordered.contains(s)) {
              ordered.add(s);
            }
          }
          List<Vendor> vendors = ctx.db().jdbi().withExtension(VendorDao.class, VendorDao::list);
          return new Object[] {
            new LinkedHashSet<>(ordered), vendors, new LocationService(ctx.db()).tree()
          };
        },
        r -> {
          @SuppressWarnings("unchecked")
          Set<Status> t = (Set<Status>) r[0];
          @SuppressWarnings("unchecked")
          List<Vendor> v = (List<Vendor>) r[1];
          @SuppressWarnings("unchecked")
          List<Node> l = (List<Node>) r[2];
          StatusDialog d = new StatusDialog(owner, ctx, items, t, v, l);
          if (preselect != null && t.contains(preselect)) {
            d.target.setSelectedItem(preselect);
          }
          d.setVisible(true);
          if (d.changed) {
            after.run();
          }
        },
        e -> ErrorDialog.show(owner, e));
  }

  /** The targets in the combo (for the GUI test). */
  public List<Status> targets() {
    List<Status> out = new ArrayList<>();
    for (int i = 0; i < target.getItemCount(); i++) {
      out.add(target.getItemAt(i));
    }
    return out;
  }

  private void loadRequirements() {
    Status s = (Status) target.getSelectedItem();
    if (s == null) {
      return;
    }
    Item first = items.get(0);
    save.setEnabled(false);
    Background.run(
        () -> new StatusService(ctx.db()).requirements(ctx.actor(), first.id(), s),
        r -> {
          if (s == target.getSelectedItem()) {
            show(r);
          }
        },
        e -> ErrorDialog.show(this, e));
  }

  private void show(Requirements r) {
    current = r;
    fieldsPanel.removeAll();
    inputs.clear();
    errors = new FieldErrors();
    for (FieldSpec f : r.fields()) {
      JComponent input;
      Supplier<String> get;
      switch (f.kind()) {
        case LONG_TEXT -> {
          JTextArea a = new JTextArea(3, 28);
          a.setLineWrap(true);
          input = new JScrollPane(a);
          get = a::getText;
        }
        case BOOL -> {
          JCheckBox b = new JCheckBox(f.hint() == null ? "" : f.hint());
          input = b;
          get = () -> b.isSelected() ? "yes" : "";
        }
        case CHOICE, CONDITION -> {
          JComboBox<String> c = new JComboBox<>();
          if (!f.required() || f.defaultValue() == null) {
            c.addItem("");
          }
          f.options().forEach(c::addItem);
          if (f.defaultValue() != null) {
            c.setSelectedItem(f.defaultValue());
          }
          if (f.kind() == dev.homelabinv.core.service.StatusService.FieldKind.CONDITION) {
            dev.homelabinv.desktop.theme.Codes.labels(c, "condition"); // FIXES F-03
          }
          input = c;
          get = () -> (String) c.getSelectedItem();
        }
        case VENDOR -> {
          JComboBox<String> c = new JComboBox<>();
          c.setEditable(true);
          c.addItem("");
          vendors.forEach(v -> c.addItem(v.name()));
          input = c;
          get = () -> c.getEditor().getItem() == null ? "" : c.getEditor().getItem().toString();
        }
        default -> {
          JTextField t =
              f.key().equals("borrower")
                  ? new dev.homelabinv.desktop.components.CompletionField(
                      "borrowers", // FIXES F-07: past borrowers
                      () -> new dev.homelabinv.core.service.SuggestionService(ctx.db()).borrowers())
                  : new JTextField(24);
          t.setColumns(24);
          t.setText(f.defaultValue() == null ? "" : f.defaultValue());
          if (f.hint() != null) {
            t.setToolTipText(f.hint());
          }
          input = t;
          get = t::getText;
        }
      }
      input.setName("field." + f.key());
      String tip = dev.homelabinv.desktop.ui.FieldHelp.status(f.label(), f.hint(), f.kind().name());
      input.setToolTipText(tip);
      if (input instanceof JScrollPane sp && sp.getViewport().getView() instanceof JComponent v) {
        v.setToolTipText(tip);
      }
      fieldsPanel.add(new JLabel(f.label() + (f.required() ? " *" : "")));
      fieldsPanel.add(input);
      fieldsPanel.add(errors.register(f.key(), input), "skip 1");
      inputs.put(f.key(), get);
    }
    errors.register("reason", reason);
    boolean override =
        items.stream()
            .anyMatch(
                i ->
                    !dev.homelabinv.core.domain.StatusTransitions.isAllowed(
                        i.status(), r.target()));
    reasonLabel.setVisible(override);
    reason.setVisible(override);
    childrenPanel.removeAll();
    childInputs.clear();
    if (r.cascades() && items.size() == 1) {
      childrenPanel.add(
          new JLabel("Items inside it: follow (same status) or detach (move out, keep status)"),
          "span 3");
      Item parent = items.get(0);
      for (Item k : r.children()) {
        JComboBox<ChildMode> mode = new JComboBox<>(ChildMode.values());
        mode.setSelectedItem(r.defaultChildMode());
        JComboBox<Object> where = new JComboBox<>();
        Node parentLoc = null;
        for (Node n : locations) {
          where.addItem(n.location().code());
          if (n.location().id().equals(parent.locationId())) {
            parentLoc = n;
          }
        }
        if (parentLoc != null) {
          where.setSelectedItem(parentLoc.location().code());
        }
        where.setEnabled(r.defaultChildMode() == ChildMode.DETACH);
        mode.addActionListener(e -> where.setEnabled(mode.getSelectedItem() == ChildMode.DETACH));
        childrenPanel.add(new JLabel(k.assetTag() + "  " + k.name()));
        childrenPanel.add(mode);
        childrenPanel.add(where);
        childInputs.put(
            k.id(),
            () -> {
              String code = (String) where.getSelectedItem();
              UUID loc =
                  locations.stream()
                      .filter(n -> n.location().code().equals(code))
                      .map(n -> n.location().id())
                      .findFirst()
                      .orElse(null);
              return new ChildChoice((ChildMode) mode.getSelectedItem(), loc);
            });
      }
    }
    linkedPanel.setVisible(!linkedBoxes.isEmpty() && offersLinked(r.target()));
    info.setText(r.fields().isEmpty() && !r.cascades() ? "No extra fields needed." : " ");
    save.setEnabled(true);
    pack();
  }

  /** Lending, returning, selling, disposing or retiring offers the linked items (FIXES F-04). */
  private boolean offersLinked(Status to) {
    return to == Status.LENT_OUT
        || to == Status.SOLD
        || to == Status.DISPOSED
        || to == Status.RETIRED
        || items.stream().anyMatch(i -> i.status() == Status.LENT_OUT);
  }

  private void loadLinked() {
    List<UUID> ids = items.stream().map(Item::id).toList();
    Background.run(
        () -> new dev.homelabinv.core.service.LinkService(ctx.db()).offers(ids, false),
        offers -> {
          if (offers.isEmpty()) {
            return;
          }
          linkedPanel.add(new JLabel("Linked items: change them too"));
          for (var o : offers) {
            javax.swing.JCheckBox b =
                new javax.swing.JCheckBox(
                    o.link().other().assetTag()
                        + "  "
                        + o.link().other().name()
                        + "  ("
                        + o.link().label().toLowerCase(java.util.Locale.ROOT)
                        + ")",
                    o.ticked());
            b.setName("statusLinked." + o.link().other().assetTag());
            b.setEnabled(!o.always());
            linkedBoxes.put(b, o.link().other());
            linkedPanel.add(b);
          }
          linkedPanel.setVisible(current != null && offersLinked(current.target()));
          pack();
        },
        e -> {});
  }

  private void save() {
    if (current == null) {
      return;
    }
    List<Item> linked = new ArrayList<>();
    if (linkedPanel.isVisible()) {
      linkedBoxes.forEach(
          (b, it) -> {
            if (b.isSelected()) {
              linked.add(it);
            }
          });
    }
    errors.clear();
    Map<String, String> f = new LinkedHashMap<>();
    inputs.forEach(
        (k, s) -> {
          String v = s.get();
          if (v != null && !v.isBlank()) {
            f.put(k, v.trim());
          }
        });
    boolean override = reason.isVisible();
    Map<UUID, ChildChoice> kids = new LinkedHashMap<>();
    childInputs.forEach((id, s) -> kids.put(id, s.get()));
    Status to = current.target();
    save.setEnabled(false);
    StatusService service = new StatusService(ctx.db());
    Background.run(
        () -> {
          if (items.size() == 1) {
            Item i = items.get(0);
            List<StatusService.Result> out = new ArrayList<>();
            out.add(
                service.change(
                    ctx.actor(),
                    new StatusService.Change(
                        i.id(), i.version(), to, f, override, reason.getText(), kids)));
            if (!linked.isEmpty()) {
              out.addAll(linkedChange(service, linked, to, f));
            }
            return out;
          }
          if (!linked.isEmpty()) {
            List<StatusService.Result> out =
                new ArrayList<>(
                    service.changeMany(ctx.actor(), items, to, f, override, reason.getText()));
            out.addAll(linkedChange(service, linked, to, f));
            return out;
          }
          List<StatusService.Result> out =
              new ArrayList<>(
                  service.changeMany(ctx.actor(), items, to, f, override, reason.getText()));
          return out;
        },
        results -> {
          changed = true;
          List<String> warnings = new ArrayList<>();
          for (StatusService.Result r : results) {
            warnings.addAll(r.warnings());
            if (r.replacement() != null) {
              warnings.add(
                  "Created "
                      + r.replacement().assetTag()
                      + " for the replacement; "
                      + r.item().assetTag()
                      + " is now disposed.");
            }
          }
          dispose();
          if (!warnings.isEmpty()) {
            JOptionPane.showMessageDialog(
                getOwner(),
                String.join("\n", warnings),
                "Status changed",
                JOptionPane.WARNING_MESSAGE);
          }
        },
        e -> {
          save.setEnabled(true);
          if (!(e instanceof ValidationException v && errors.show(v))) {
            ErrorDialog.show(this, e);
          }
        });
  }

  /**
   * The linked items take the same status with the same fields (one loan for a mouse and its
   * dongle); one that can't is reported as a warning instead of failing the whole change.
   */
  private List<StatusService.Result> linkedChange(
      StatusService service, List<Item> linked, Status to, Map<String, String> f) {
    List<StatusService.Result> out = new ArrayList<>();
    for (Item l : linked) {
      try {
        Item fresh = new dev.homelabinv.core.service.ItemService(ctx.db()).get(l.id());
        out.add(
            service.change(
                ctx.actor(),
                new StatusService.Change(
                    fresh.id(), fresh.version(), to, f, false, null, Map.of())));
      } catch (RuntimeException e) {
        out.add(
            new StatusService.Result(
                l, List.of(l.assetTag() + " was not changed: " + e.getMessage()), null));
      }
    }
    return out;
  }
}
