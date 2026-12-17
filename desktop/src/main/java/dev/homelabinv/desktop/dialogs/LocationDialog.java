package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.RackNumbering;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.LocationService.Node;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.FieldErrors;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SpinnerNumberModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.miginfocom.swing.MigLayout;

/** New / edit location (SPEC 4): short code suggested from the name, rack fields for racks. */
public final class LocationDialog extends JDialog {
  private final AppContext ctx;
  private final Location existing;
  private final List<Node> nodes;
  private final FieldErrors errors = new FieldErrors();
  private final JTextField name = new JTextField(24);
  private final JTextField shortCode = new JTextField(8);
  private final JComboBox<LocationType> type =
      dev.homelabinv.desktop.theme.Codes.combo(LocationType.values());
  private final dev.homelabinv.desktop.components.Picker<Location> parentPick;
  private final JSpinner units = new JSpinner(new SpinnerNumberModel(42, 1, 60, 1));
  private final JComboBox<RackNumbering> numbering =
      dev.homelabinv.desktop.theme.Codes.combo(RackNumbering.values());
  private final JTextField address = new JTextField();
  private final JCheckBox offsite = new JCheckBox("Off-site (e.g. a backup box at another house)");
  private final JTextArea notes = new JTextArea(3, 24);
  private final JButton save = new JButton("Save");
  private Location parent;
  private boolean codeTouched;
  private Consumer<Location> onSaved = l -> {};

  private LocationDialog(
      Window owner, AppContext ctx, Location existing, Location parent, List<Node> nodes) {
    super(
        owner,
        existing == null ? "New location" : "Edit " + existing.code(),
        ModalityType.APPLICATION_MODAL);
    this.ctx = ctx;
    this.existing = existing;
    this.parent = parent;
    this.nodes = nodes;
    // FIXES F-05: a location picker for the parent; empty means top level (a street or a site).
    // Not itself or below it.
    parentPick =
        dev.homelabinv.desktop.components.Pickers.location(
            ctx,
            "parentLocation",
            nodes,
            l -> existing == null || !l.path().startsWith(existing.path()),
            "not this location or anything inside it");
    parentPick
        .field()
        .putClientProperty("JTextField.placeholderText", "Empty: top level (street or site)");
    parentPick.noCreate(); // creating from inside this dialog would nest it
    parentPick.onChange(
        l -> {
          this.parent = l;
          offerTypes(); // FIXES F-06: only types that may sit under this parent
        });
    name.setName("locName");
    JPanel p = new JPanel(new MigLayout("insets 12, wrap 2, hidemode 3", "[right]rel[grow,fill]"));
    row(p, "Name *", name, "name");
    row(p, "Short code", shortCode, "short_code");
    row(p, "Type *", type, "type");
    row(p, "Parent", parentPick, "parent");
    JLabel ul = new JLabel("Rack units");
    JLabel nl = new JLabel("Numbering");
    p.add(ul);
    p.add(units);
    p.add(nl);
    p.add(numbering);
    p.add(errors.register("rack_units", units), "skip 1");
    JLabel al = new JLabel("Address");
    p.add(al);
    p.add(address);
    p.add(new JLabel());
    p.add(offsite);
    p.add(new JLabel("Notes"), "top");
    p.add(new JScrollPane(notes));
    JButton cancel = new JButton("Cancel");
    p.add(save, "span 2, split 2, tag ok, growx 0");
    p.add(cancel, "tag cancel, growx 0");
    getRootPane().setDefaultButton(save);
    save.addActionListener(a -> save());
    cancel.addActionListener(a -> dispose());
    Runnable typeChanged =
        () -> {
          boolean rack = type.getSelectedItem() == LocationType.RACK;
          ul.setVisible(rack);
          units.setVisible(rack);
          nl.setVisible(rack);
          numbering.setVisible(rack);
          boolean site = type.getSelectedItem() instanceof LocationType lt && lt.hasAddress();
          al.setVisible(site);
          address.setVisible(site);
          pack();
        };
    type.addActionListener(a -> typeChanged.run());
    this.typeChanged = typeChanged;
    name.getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                suggest();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                suggest();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                suggest();
              }
            });
    shortCode.addKeyListener(
        new java.awt.event.KeyAdapter() {
          @Override
          public void keyTyped(java.awt.event.KeyEvent e) {
            codeTouched = true;
          }
        });
    if (existing != null) {
      codeTouched = true;
      name.setText(existing.name());
      shortCode.setText(existing.shortCode());
      type.setSelectedItem(existing.type());
      if (existing.rackUnits() != null) {
        units.setValue(existing.rackUnits());
      }
      numbering.setSelectedItem(existing.rackNumbering());
      address.setText(existing.address() == null ? "" : existing.address());
      offsite.setSelected(existing.offsite());
      notes.setText(existing.notes() == null ? "" : existing.notes());
      this.parent =
          nodes.stream()
              .map(Node::location)
              .filter(l -> l.id().equals(existing.parentId()))
              .findFirst()
              .orElse(null);
    } else {
      type.setSelectedItem(parent == null ? LocationType.SITE : guessType(parent.type()));
    }
    parentPick.setValue(this.parent);
    offerTypes();
    typeChanged.run();
    getRootPane()
        .registerKeyboardAction(
            e -> dispose(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
    setContentPane(p); // the form was never added: the dialog opened empty
    pack();
    setLocationRelativeTo(owner);
  }

  private Runnable typeChanged = () -> {};

  /** FIXES F-06: under a street → site, under a room → shelf, under a rack or shelf → container. */
  static LocationType guessType(LocationType parentType) {
    if (parentType == null) {
      return LocationType.SITE;
    }
    return switch (parentType) {
      case STREET -> LocationType.SITE;
      case SITE, BUILDING -> LocationType.ROOM;
      case ROOM, CABINET -> LocationType.SHELF;
      default -> LocationType.CONTAINER;
    };
  }

  /** Types allowed under {@code parent} (SPEC 4.1), the guess first. */
  static List<LocationType> typesFor(Location parent) {
    LocationType pt = parent == null ? null : parent.type();
    List<LocationType> out = new java.util.ArrayList<>();
    for (LocationType t : LocationType.values()) {
      if (t.allowsParent(pt) || (t == LocationType.OTHER && pt != null)) {
        out.add(t);
      }
    }
    return out;
  }

  /** Refills the type combo with the valid types, keeping the choice when it still fits. */
  private void offerTypes() {
    if (existing != null) {
      return; // editing keeps every type; the service still checks the rule
    }
    Object cur = type.getSelectedItem();
    List<LocationType> ok = typesFor(parent);
    type.removeAllItems();
    ok.forEach(type::addItem);
    LocationType guess = guessType(parent == null ? null : parent.type());
    type.setSelectedItem(ok.contains(cur) ? cur : ok.contains(guess) ? guess : ok.get(0));
    typeChanged.run();
  }

  /**
   * FIXES F-06: the compact New Location dialog from a picker. {@code name} prefills the name; the
   * parent is {@code parent}, else the last one used. Returns the new location, or null.
   */
  public static Location ask(
      Window owner, AppContext ctx, String name, Location parent, List<Node> nodes) {
    Location p = parent;
    if (p == null) {
      String last = dev.homelabinv.desktop.util.UiState.getString("location.lastParent", "");
      p =
          nodes.stream()
              .map(Node::location)
              .filter(l -> l.id().toString().equals(last))
              .findFirst()
              .orElse(null);
    }
    LocationDialog d = new LocationDialog(owner, ctx, null, p, nodes);
    d.setName("newLocationDialog");
    d.name.setText(name == null ? "" : name);
    Location[] out = {null};
    d.onSaved =
        l -> {
          out[0] = l;
          if (l.parentId() != null) {
            dev.homelabinv.desktop.util.UiState.putString(
                "location.lastParent", l.parentId().toString());
            dev.homelabinv.desktop.util.UiState.save();
          }
        };
    d.setVisible(true);
    return out[0];
  }

  public static void open(
      Window owner,
      AppContext ctx,
      Location existing,
      Location parent,
      Consumer<Location> onSaved) {
    Background.run(
        () -> new LocationService(ctx.db()).tree(),
        nodes -> {
          LocationDialog d = new LocationDialog(owner, ctx, existing, parent, nodes);
          d.onSaved = onSaved;
          d.setVisible(true);
        },
        e -> ErrorDialog.show(owner, e));
  }

  private void row(JPanel p, String label, JComponent field, String key) {
    p.add(new JLabel(label));
    p.add(field);
    p.add(errors.register(key, field), "skip 1");
  }

  private void suggest() {
    if (!codeTouched) {
      shortCode.setText(LocationService.suggestShortCode(name.getText()));
    }
  }

  private void save() {
    errors.clear();
    if (!parentPick.resolveTyped()) {
      return;
    }
    LocationType t = (LocationType) type.getSelectedItem();
    LocationInput in =
        new LocationInput(
            name.getText(),
            shortCode.getText().isBlank() ? null : shortCode.getText(),
            t,
            parent == null ? null : parent.id(),
            t == LocationType.RACK ? (Integer) units.getValue() : null,
            (RackNumbering) numbering.getSelectedItem(),
            address.getText(),
            offsite.isSelected(),
            notes.getText());
    save.setEnabled(false);
    LocationService s = new LocationService(ctx.db());
    Background.run(
        () ->
            existing == null
                ? s.create(ctx.actor(), in)
                : s.update(ctx.actor(), existing.id(), existing.version(), in),
        l -> {
          dispose();
          onSaved.accept(l);
        },
        e -> {
          save.setEnabled(true);
          if (!(e instanceof ValidationException v && errors.show(v))) {
            ErrorDialog.show(this, e);
          }
        });
  }
}
