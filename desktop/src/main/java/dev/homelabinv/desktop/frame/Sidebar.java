package dev.homelabinv.desktop.frame;

import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.filter.ViewService.View;
import dev.homelabinv.core.service.LocationService.Node;
import dev.homelabinv.desktop.ui.Icons;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import java.awt.BorderLayout;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.miginfocom.swing.MigLayout;

/**
 * Left side of the main window (SPEC 12.3, FIXES F-09): {@link SidebarNav} on top (where you can
 * go), the location tree below (what you have) with a filter field and a "+" for a new location.
 * Mod+B switches to a 48 px icon rail.
 */
public final class Sidebar extends JPanel {
  private static final long serialVersionUID = 1L;
  public static final String ITEMS_FLAVOR = "hlinv-items:";
  public static final String LOCATION_FLAVOR = "hlinv-location:";

  private final SidebarNav nav;
  private final LocationTree tree;
  private final JPanel locations;
  private final JTextField filter = named(new JTextField(), "locationFilter");

  public Sidebar(
      List<SidebarNav.Entry> entries,
      BiConsumer<String, Object> go,
      BiConsumer<List<UUID>, Location> dropItems,
      BiConsumer<Location, Location> dropLocation,
      BiConsumer<Location, MouseEvent> popup,
      Runnable newLocation) {
    super(new BorderLayout());
    setName("sidebar");
    nav = new SidebarNav(entries, go);
    tree = new LocationTree(l -> go.accept("location", l.id()), dropItems, dropLocation, popup);
    filter.putClientProperty("JTextField.placeholderText", "Filter locations…");
    filter.setToolTipText("Filter locations…");
    filter
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                tree.setFilter(filter.getText());
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                tree.setFilter(filter.getText());
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                tree.setFilter(filter.getText());
              }
            });
    JButton add = named(new JButton(Icons.get("plus", 16)), "newLocationButton");
    add.setToolTipText("New location…");
    add.addActionListener(e -> newLocation.run());
    add.setFocusable(false);
    JLabel title = new JLabel("LOCATIONS");
    title.setFont(Ui.body().deriveFont(java.awt.Font.BOLD, (float) Ui.px(11)));
    title.setForeground(Tokens.MUTED_TEXT.color());
    JPanel head = new JPanel(new MigLayout("insets 6 10 4 6, fillx, gap 4", "[grow][]"));
    head.setOpaque(false);
    head.add(title);
    head.add(add, Ui.w(24) + ", " + Ui.h(24) + ", wrap");
    JButton clearFilter =
        named(
            dev.homelabinv.desktop.components.ClearFilters.icon(
                "clearLocationFilter", () -> filter.setText("")),
            "clearLocationFilter");
    dev.homelabinv.desktop.components.ClearFilters.showWhen(
        clearFilter, () -> !filter.getText().isBlank(), filter);
    head.add(filter, "span, split 2, growx");
    head.add(clearFilter, Ui.w(24) + ", " + Ui.h(24) + ", hidemode 3");
    locations = new JPanel(new BorderLayout());
    locations.add(head, BorderLayout.NORTH);
    JScrollPane ts = new JScrollPane(tree);
    ts.setBorder(BorderFactory.createEmptyBorder());
    locations.add(ts, BorderLayout.CENTER);
    locations.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Tokens.BORDER.color()));
    add(nav, BorderLayout.NORTH);
    add(locations, BorderLayout.CENTER);
  }

  public SidebarNav nav() {
    return nav;
  }

  public LocationTree tree() {
    return tree;
  }

  public JTextField filterField() {
    return filter;
  }

  /**
   * FIXES B-03/F-09: marks the screen in the nav and the location in the tree, however navigation
   * happened. Never navigates itself. Item screens are revealed by {@link #reveal}.
   */
  public void follow(Navigator.Place place) {
    nav.follow(place);
    if (place != null && place.screen().equals("location")) {
      tree.select(place.arg() instanceof Location l ? l.id() : (UUID) place.arg());
    } else if (place == null || !place.screen().equals("item")) {
      tree.reveal(null);
    }
  }

  /** Shows an item's location in the tree without selecting it or taking focus. */
  public void reveal(UUID locationId) {
    tree.reveal(locationId);
  }

  /** Pinned views for the VIEWS group (FILTERS.md 5.3), in the user's order. */
  public void setViews(List<View> list) {
    nav.setViews(list);
  }

  public void setLocations(List<Node> nodes) {
    tree.setLocations(nodes);
  }

  public Location selectedLocation() {
    return tree.selectedLocation();
  }

  public void setRail(boolean on) {
    nav.setRail(on);
    locations.setVisible(!on);
    revalidate();
  }

  public boolean rail() {
    return nav.rail();
  }

  private static <T extends javax.swing.JComponent> T named(T c, String name) {
    c.setName(name);
    return c;
  }
}
