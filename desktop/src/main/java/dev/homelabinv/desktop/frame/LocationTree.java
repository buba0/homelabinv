package dev.homelabinv.desktop.frame;

import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.service.LocationService.Node;
import dev.homelabinv.desktop.components.HTree;
import dev.homelabinv.desktop.ui.Icons;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.util.UiState;
import java.awt.Component;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.event.MouseEvent;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.TransferHandler;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeExpansionListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;

/**
 * FIXES F-09: the "what you have" half of the sidebar. Sites → rooms → racks → shelves → bins with
 * a type icon and item count. Opens one level at a time and remembers what was expanded; a filter
 * narrows it to matches and their parents. Items dropped on a node move there; a location dropped
 * on another is re-parented (after a confirm, done by the caller).
 */
public final class LocationTree extends HTree {
  private static final long serialVersionUID = 1L;
  private static final String EXPANDED = "sidebar.expanded";

  /** A location node. */
  record LocNode(Node node) {
    @Override
    public String toString() {
      Location l = node.location();
      return l.name() + (node.totalItems() > 0 ? "  (" + node.totalItems() + ")" : "");
    }
  }

  private final DefaultMutableTreeNode root = new DefaultMutableTreeNode("Locations");
  private List<Node> nodes = List.of();
  private final Map<UUID, DefaultMutableTreeNode> byId = new HashMap<>();
  private final Set<String> expanded = new LinkedHashSet<>(UiState.getList(EXPANDED));
  private String filter = "";
  private UUID revealed;
  private boolean updating;

  public LocationTree(
      Consumer<Location> open,
      BiConsumer<List<UUID>, Location> dropItems,
      BiConsumer<Location, Location> dropLocation,
      BiConsumer<Location, MouseEvent> popup) {
    setModel(new DefaultTreeModel(root));
    setRootVisible(false);
    setShowsRootHandles(true);
    setName("locationTree");
    setRowHeight(dev.homelabinv.desktop.ui.Ui.px(24));
    getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
    setCellRenderer(new Renderer());
    addTreeExpansionListener(
        new TreeExpansionListener() {
          @Override
          public void treeExpanded(TreeExpansionEvent e) {
            remember(e.getPath(), true);
          }

          @Override
          public void treeCollapsed(TreeExpansionEvent e) {
            remember(e.getPath(), false);
          }
        });
    // FIXES B-03: navigate on mouse release and Enter, not on selection change
    java.awt.Point[] pressedAt = {null};
    addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent e) {
            pressedAt[0] = e.getPoint();
            maybePopup(e);
          }

          @Override
          public void mouseReleased(MouseEvent e) {
            if (maybePopup(e)) {
              return;
            }
            java.awt.Point p = pressedAt[0];
            pressedAt[0] = null;
            if (p == null || !SwingUtilities.isLeftMouseButton(e) || p.distance(e.getPoint()) > 5) {
              return;
            }
            Location l = at(getPathForLocation(e.getX(), e.getY()));
            if (l != null) {
              open.accept(l);
            }
          }

          private boolean maybePopup(MouseEvent e) {
            if (!e.isPopupTrigger()) {
              return false;
            }
            TreePath p = getPathForLocation(e.getX(), e.getY());
            if (p != null) {
              setSelectionPath(p);
            }
            popup.accept(at(p), e);
            return true;
          }
        });
    getInputMap(WHEN_FOCUSED)
        .put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0), "hlinv.go");
    getActionMap()
        .put(
            "hlinv.go",
            new javax.swing.AbstractAction() {
              private static final long serialVersionUID = 1L;

              @Override
              public void actionPerformed(java.awt.event.ActionEvent e) {
                Location l = selectedLocation();
                if (l != null) {
                  open.accept(l);
                }
              }
            });
    setDragEnabled(true);
    setTransferHandler(new Transfer(dropItems, dropLocation));
    setDropMode(javax.swing.DropMode.ON);
  }

  private void remember(TreePath p, boolean open) {
    if (updating || !filter.isEmpty()) {
      return;
    }
    Location l = at(p);
    if (l == null) {
      return;
    }
    if (open) {
      expanded.add(l.id().toString());
    } else {
      expanded.remove(l.id().toString());
    }
    UiState.putList(EXPANDED, List.copyOf(expanded));
  }

  private static Location at(TreePath p) {
    if (p == null) {
      return null;
    }
    return ((DefaultMutableTreeNode) p.getLastPathComponent()).getUserObject() instanceof LocNode ln
        ? ln.node().location()
        : null;
  }

  public Location selectedLocation() {
    return at(getSelectionPath());
  }

  Location find(UUID id) {
    DefaultMutableTreeNode n = byId.get(id);
    return n == null ? null : ((LocNode) n.getUserObject()).node().location();
  }

  public void setLocations(List<Node> list) {
    nodes = List.copyOf(list);
    rebuild();
  }

  /** Narrows the tree to locations whose name or code contains the text, plus their parents. */
  public void setFilter(String text) {
    filter = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
    rebuild();
  }

  public String filter() {
    return filter;
  }

  private boolean matches(Location l) {
    return l.name().toLowerCase(Locale.ROOT).contains(filter)
        || l.code().toLowerCase(Locale.ROOT).contains(filter);
  }

  private void rebuild() {
    updating = true;
    try {
      UUID selected = selectedLocation() == null ? null : selectedLocation().id();
      Map<UUID, Node> all = new HashMap<>();
      for (Node n : nodes) {
        all.put(n.location().id(), n);
      }
      Set<UUID> keep = null;
      if (!filter.isEmpty()) {
        keep = new java.util.HashSet<>();
        for (Node n : nodes) {
          if (matches(n.location())) {
            for (Location l = n.location(); l != null; ) {
              if (!keep.add(l.id())) {
                break;
              }
              Node p = l.parentId() == null ? null : all.get(l.parentId());
              l = p == null ? null : p.location();
            }
          }
        }
      }
      root.removeAllChildren();
      byId.clear();
      for (Node n : nodes) {
        if (keep != null && !keep.contains(n.location().id())) {
          continue;
        }
        DefaultMutableTreeNode tn = new DefaultMutableTreeNode(new LocNode(n));
        DefaultMutableTreeNode parent =
            n.location().parentId() == null
                ? root
                : byId.getOrDefault(n.location().parentId(), root);
        parent.add(tn);
        byId.put(n.location().id(), tn);
      }
      ((DefaultTreeModel) getModel()).reload();
      if (keep != null) {
        for (int i = 0; i < getRowCount(); i++) {
          expandRow(i);
        }
      } else {
        for (String id : expanded) {
          DefaultMutableTreeNode n = byId.get(UUID.fromString(id));
          if (n != null) {
            expandPath(new TreePath(n.getPath()));
          }
        }
      }
      if (selected != null && byId.containsKey(selected)) {
        setSelectionPath(new TreePath(byId.get(selected).getPath()));
      }
    } finally {
      updating = false;
    }
  }

  /** Selects the location (the location screen is open). */
  public void select(UUID id) {
    revealed = null;
    DefaultMutableTreeNode n = id == null ? null : byId.get(id);
    if (n == null) {
      clearSelection();
      repaint();
      return;
    }
    TreePath p = new TreePath(n.getPath());
    updating = true;
    try {
      expandPath(p.getParentPath());
      setSelectionPath(p);
      scrollPathToVisible(p);
    } finally {
      updating = false;
    }
  }

  /**
   * Shows where an item lives: parents expanded and the row lightly marked, without selecting it or
   * taking focus. Null clears the mark.
   */
  public void reveal(UUID id) {
    clearSelection();
    revealed = id;
    DefaultMutableTreeNode n = id == null ? null : byId.get(id);
    if (n != null) {
      TreePath p = new TreePath(n.getPath());
      updating = true;
      try {
        expandPath(p.getParentPath());
      } finally {
        updating = false;
      }
      scrollPathToVisible(p);
    }
    repaint();
  }

  public UUID revealed() {
    return revealed;
  }

  /** True when the location's row can be seen (parents expanded). */
  public boolean isShown(UUID id) {
    DefaultMutableTreeNode n = byId.get(id);
    return n != null && isVisible(new TreePath(n.getPath()));
  }

  private static String icon(dev.homelabinv.core.domain.LocationType t) {
    return switch (t) {
      case STREET -> "street";
      case SITE, BUILDING -> "site";
      case ROOM -> "room";
      case RACK -> "rack";
      case SHELF, CABINET, DRAWER -> "shelf";
      default -> "location";
    };
  }

  private final class Renderer extends DefaultTreeCellRenderer {
    private static final long serialVersionUID = 1L;

    @Override
    public Component getTreeCellRendererComponent(
        JTree tree, Object value, boolean sel, boolean exp, boolean leaf, int row, boolean focus) {
      JLabel c =
          (JLabel) super.getTreeCellRendererComponent(tree, value, sel, exp, leaf, row, focus);
      Object u = ((DefaultMutableTreeNode) value).getUserObject();
      if (u instanceof LocNode ln) {
        Location l = ln.node().location();
        c.setIcon(Icons.get(icon(l.type()), 16, c.getForeground()));
        int count = ln.node().totalItems();
        String name = esc(l.name());
        if (!filter.isEmpty()) {
          int at = l.name().toLowerCase(Locale.ROOT).indexOf(filter);
          if (at >= 0) {
            name =
                esc(l.name().substring(0, at))
                    + "<b><u>"
                    + esc(l.name().substring(at, at + filter.length()))
                    + "</u></b>"
                    + esc(l.name().substring(at + filter.length()));
          }
        }
        c.setText(
            "<html>"
                + name
                + (count > 0 ? "  <font color='#888888'>" + count + "</font>" : "")
                + "</html>");
        boolean mark = !sel && l.id().equals(revealed);
        c.setOpaque(mark);
        if (mark) {
          c.setBackground(Tokens.ACCENT_TINT.color());
        }
      }
      return c;
    }

    private static String esc(String s) {
      return s.replace("&", "&amp;").replace("<", "&lt;");
    }
  }

  private final class Transfer extends TransferHandler {
    private static final long serialVersionUID = 1L;
    private final BiConsumer<List<UUID>, Location> dropItems;
    private final BiConsumer<Location, Location> dropLocation;

    Transfer(BiConsumer<List<UUID>, Location> dropItems, BiConsumer<Location, Location> drop) {
      this.dropItems = dropItems;
      this.dropLocation = drop;
    }

    @Override
    public int getSourceActions(JComponent c) {
      return COPY_OR_MOVE;
    }

    @Override
    protected Transferable createTransferable(JComponent c) {
      Location l = selectedLocation();
      // SPEC-MENUS 6.1: "HOME-LAB-RACKA\tRack A" for other apps; the id for drops here
      return l == null
          ? null
          : new LocationSelection(l.code() + "\t" + l.name(), Sidebar.LOCATION_FLAVOR + l.id());
    }

    @Override
    public boolean canImport(TransferSupport s) {
      if (s.isDataFlavorSupported(dev.homelabinv.desktop.transfer.ItemSelection.FLAVOR)) {
        return s.isDrop()
            ? at(((JTree.DropLocation) s.getDropLocation()).getPath()) != null
            : selectedLocation() != null;
      }
      if (!s.isDrop() || !s.isDataFlavorSupported(LocationSelection.FLAVOR)) {
        return false;
      }
      return at(((JTree.DropLocation) s.getDropLocation()).getPath()) != null;
    }

    @Override
    public boolean importData(TransferSupport s) {
      if (!canImport(s)) {
        return false;
      }
      Location target =
          s.isDrop()
              ? at(((JTree.DropLocation) s.getDropLocation()).getPath())
              : selectedLocation();
      List<UUID> ids = dev.homelabinv.desktop.transfer.ItemSelection.idsOf(s.getTransferable());
      if (!ids.isEmpty()) {
        if (s.isDrop()) {
          dropItems.accept(ids, target);
        } else { // SPEC-MENUS 6.3: paste; after Copy (not Cut) it asks first
          ItemMoves.moveTo(
              LocationTree.this, ids, target, !dev.homelabinv.desktop.transfer.ItemClipboard.cut());
        }
        return true;
      }
      try {
        String data = (String) s.getTransferable().getTransferData(LocationSelection.FLAVOR);
        if (data.startsWith(Sidebar.LOCATION_FLAVOR)) {
          Location moved = find(UUID.fromString(data.substring(Sidebar.LOCATION_FLAVOR.length())));
          if (moved != null && !moved.id().equals(target.id())) {
            dropLocation.accept(moved, target);
            return true;
          }
        }
      } catch (java.awt.datatransfer.UnsupportedFlavorException
          | java.io.IOException
          | IllegalArgumentException e) {
        return false;
      }
      return false;
    }
  }

  /** A location as text for other apps, plus its id in a JVM-local flavor for drops. */
  static final class LocationSelection implements Transferable {
    static final DataFlavor FLAVOR;

    static {
      try {
        FLAVOR = new DataFlavor(DataFlavor.javaJVMLocalObjectMimeType + ";class=java.lang.String");
      } catch (ClassNotFoundException e) {
        throw new IllegalStateException(e);
      }
    }

    private final String text;
    private final String id;

    LocationSelection(String text, String id) {
      this.text = text;
      this.id = id;
    }

    @Override
    public DataFlavor[] getTransferDataFlavors() {
      return new DataFlavor[] {FLAVOR, DataFlavor.stringFlavor};
    }

    @Override
    public boolean isDataFlavorSupported(DataFlavor f) {
      return FLAVOR.equals(f) || DataFlavor.stringFlavor.equals(f);
    }

    @Override
    public Object getTransferData(DataFlavor f)
        throws java.awt.datatransfer.UnsupportedFlavorException {
      if (FLAVOR.equals(f)) {
        return id;
      }
      if (DataFlavor.stringFlavor.equals(f)) {
        return text;
      }
      throw new java.awt.datatransfer.UnsupportedFlavorException(f);
    }
  }
}
