package dev.homelabinv.desktop.components;

import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.service.LocationService.Node;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import net.miginfocom.swing.MigLayout;

/** A location tree with a filter field (SPEC 12.4 Move dialog). Data is passed in (no DB here). */
public final class LocationTreePicker extends JPanel {
  private final JTextField filter = new JTextField();
  private final JTree tree = new dev.homelabinv.desktop.components.HTree();
  private List<Node> nodes = List.of();
  private Consumer<Location> onSelect = l -> {};

  public LocationTreePicker() {
    super(new MigLayout("insets 0, wrap 1", "[grow,fill]", "[][grow,fill]"));
    filter.putClientProperty("JTextField.placeholderText", "Filter by name or code");
    filter.setName("locationFilter");
    filter.putClientProperty(dev.homelabinv.desktop.scan.ScanDispatcher.SCAN_TARGET, true);
    tree.setName("locationTree");
    tree.setRootVisible(false);
    tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
    tree.addTreeSelectionListener(e -> onSelect.accept(selected()));
    add(filter);
    add(new JScrollPane(tree), "w 360:420, h 260:340");
    filter
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                rebuild();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                rebuild();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                rebuild();
              }
            });
  }

  public void onSelect(Consumer<Location> c) {
    onSelect = c;
  }

  public void setNodes(List<Node> n) {
    nodes = n;
    rebuild();
  }

  public JTextField filterField() {
    return filter;
  }

  public Location selected() {
    TreePath p = tree.getSelectionPath();
    if (p == null) {
      return null;
    }
    Object u = ((DefaultMutableTreeNode) p.getLastPathComponent()).getUserObject();
    return u instanceof Entry en ? en.node().location() : null;
  }

  public void select(UUID id) {
    DefaultMutableTreeNode root = (DefaultMutableTreeNode) tree.getModel().getRoot();
    var e = root.depthFirstEnumeration();
    while (e.hasMoreElements()) {
      DefaultMutableTreeNode n = (DefaultMutableTreeNode) e.nextElement();
      if (n.getUserObject() instanceof Entry en && en.node().location().id().equals(id)) {
        TreePath path = new TreePath(n.getPath());
        tree.setSelectionPath(path);
        tree.scrollPathToVisible(path);
        return;
      }
    }
  }

  /**
   * Enter in the filter (FIXES B-02): a scanned or typed code that is exactly a location's code or
   * short code picks it; otherwise the one location the filter matches, if only one does. Returns
   * true when something is selected.
   */
  public boolean pickTyped() {
    String f = filter.getText().trim();
    if (f.isEmpty()) {
      return selected() != null;
    }
    for (Node n : nodes) {
      Location l = n.location();
      if (l.code().equalsIgnoreCase(f)
          || (l.shortCode() != null && l.shortCode().equalsIgnoreCase(f))) {
        select(l.id());
        return true;
      }
    }
    String low = f.toLowerCase(Locale.ROOT);
    List<Node> hits =
        nodes.stream()
            .filter(
                n ->
                    n.location().name().toLowerCase(Locale.ROOT).contains(low)
                        || n.location().code().toLowerCase(Locale.ROOT).contains(low))
            .toList();
    if (hits.size() == 1) {
      select(hits.get(0).location().id());
      return true;
    }
    return false;
  }

  /** Tree label: name, code and item count. */
  record Entry(Node node) {
    @Override
    public String toString() {
      Location l = node.location();
      return l.name()
          + "   "
          + l.code()
          + (node.totalItems() > 0 ? "  (" + node.totalItems() + ")" : "");
    }
  }

  private void rebuild() {
    String f = filter.getText().trim().toLowerCase(Locale.ROOT);
    UUID keep = selected() == null ? null : selected().id();
    DefaultMutableTreeNode root = new DefaultMutableTreeNode("Locations");
    Map<UUID, DefaultMutableTreeNode> byId = new HashMap<>();
    // nodes come ordered by code, so parents come before children
    for (Node n : nodes) {
      Location l = n.location();
      boolean match =
          f.isEmpty()
              || l.name().toLowerCase(Locale.ROOT).contains(f)
              || l.code().toLowerCase(Locale.ROOT).contains(f);
      boolean descendantMatches =
          !f.isEmpty()
              && nodes.stream()
                  .anyMatch(
                      o ->
                          o.location().path().startsWith(l.path())
                              && (o.location().name().toLowerCase(Locale.ROOT).contains(f)
                                  || o.location().code().toLowerCase(Locale.ROOT).contains(f)));
      if (!match && !descendantMatches) {
        continue;
      }
      DefaultMutableTreeNode tn = new DefaultMutableTreeNode(new Entry(n));
      DefaultMutableTreeNode parent =
          l.parentId() == null ? root : byId.getOrDefault(l.parentId(), root);
      parent.add(tn);
      byId.put(l.id(), tn);
    }
    tree.setModel(new DefaultTreeModel(root));
    for (int i = 0; i < tree.getRowCount(); i++) {
      tree.expandRow(i);
    }
    if (keep != null) {
      select(keep);
    }
  }
}
