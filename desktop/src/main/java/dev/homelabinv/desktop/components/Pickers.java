package dev.homelabinv.desktop.components;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.i18n.Labels;
import dev.homelabinv.core.search.GlobalSearch;
import dev.homelabinv.core.search.ItemRow;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.Node;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.Buttons;
import dev.homelabinv.desktop.ui.Ui;
import java.awt.Window;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import net.miginfocom.swing.MigLayout;

/**
 * The item, location and category pickers (FIXES F-05), each with its search, its two-line
 * suggestions and its browse window. Callers add the restriction of their use with {@code
 * restrict}.
 */
public final class Pickers {
  private Pickers() {}

  // ------------------------------------------------------------------ shared lookups

  /** Locations, loaded once per picker on first use (from a background thread). */
  static final class LocationData {
    private final AppContext ctx;
    private volatile List<Node> nodes;
    private volatile Map<UUID, Location> byId = Map.of();

    LocationData(AppContext ctx, List<Node> preset) {
      this.ctx = ctx;
      if (preset != null) {
        set(preset);
      }
    }

    synchronized void set(List<Node> n) {
      nodes = List.copyOf(n);
      Map<UUID, Location> m = new HashMap<>();
      n.forEach(x -> m.put(x.location().id(), x.location()));
      byId = m;
    }

    List<Node> nodes() {
      if (nodes == null) {
        set(new LocationService(ctx.db()).tree());
      }
      return nodes;
    }

    Location get(UUID id) {
      nodes();
      return id == null ? null : byId.get(id);
    }

    /** "Home › Lab › Rack A". */
    String crumb(Location l) {
      List<String> parts = new ArrayList<>();
      Location c = l;
      int guard = 0;
      while (c != null && guard++ < 20) {
        parts.add(0, c.name());
        c = get(c.parentId());
      }
      return String.join(" › ", parts);
    }
  }

  static String icon(Location l) {
    return switch (l.type()) {
      case STREET -> "street";
      case SITE, BUILDING -> "site";
      case ROOM -> "room";
      case RACK -> "rack";
      case SHELF, CABINET, DRAWER -> "shelf";
      case CONTAINER -> "empty";
      default -> "location";
    };
  }

  // ------------------------------------------------------------------ items

  /**
   * An item picker: matches tag, name, serial, hostname, MAC and model (the global search); shows
   * "tag name" and "location code · status".
   */
  public static Picker<Item> item(AppContext ctx, String name) {
    return item(ctx, name, t -> true, null);
  }

  /** An item picker offering only items for which {@code allow} holds. */
  public static Picker<Item> item(
      AppContext ctx, String name, Predicate<Item> allow, String whyNot) {
    LocationData locs = new LocationData(ctx, null);
    GlobalSearch search = new GlobalSearch(ctx.db());
    ItemService items = new ItemService(ctx.db());
    Picker.Spec<Item> spec =
        new Picker.Spec<Item>()
            .noun("item")
            .search(q -> search.search(q).items())
            .exact(
                q -> {
                  try {
                    return items.resolve(q);
                  } catch (NotFoundException e) {
                    return null;
                  }
                })
            .id(Item::id)
            .token(i -> i.assetTag() + "  " + i.name())
            .second(
                i -> {
                  Location l = locs.get(i.locationId());
                  return (l == null ? "no location" : l.code()) + " · " + Labels.of(i.status());
                })
            .icon(i -> "item")
            .code(Item::assetTag)
            .allow(allow, whyNot);
    spec.browse(p -> browseItems(p, p.typedText(), ctx, allow, whyNot));
    return new Picker<>(name, spec);
  }

  /** What the Link dialog (F-04) offers: not the item itself, not consumables (F-05 table). */
  public static Predicate<Item> linkable(Item self) {
    return i -> !i.consumable() && (self == null || !i.id().equals(self.id()));
  }

  /** The Link dialog's item picker (F-04 builds the dialog around it). */
  public static Picker<Item> linkTarget(AppContext ctx, String name, Item self) {
    return item(ctx, name, linkable(self), "not itself or consumables");
  }

  // ------------------------------------------------------------------ item or location

  /** An item or a location: what Open by Tag or Code, the scan bar and the audit field take. */
  public record Found(Item item, Location location) {
    public static Found of(Item i) {
      return new Found(i, null);
    }

    public static Found of(Location l) {
      return new Found(null, l);
    }

    /** The code a scan gives: the asset tag or the location code. */
    public String code() {
      return item != null ? item.assetTag() : location.code();
    }

    public UUID id() {
      return item != null ? item.id() : location.id();
    }
  }

  /**
   * One field for an item or a location (FIXES F-05): asset tag, location code, name, serial, MAC.
   * {@code freeText} (may be null) puts the picker in free-text mode (scan bar, audit): Enter with
   * nothing chosen hands over the raw text, so unknown tags still reach the scan logic.
   */
  public static Picker<Found> itemOrLocation(
      AppContext ctx, String name, Consumer<String> freeText) {
    return itemOrLocation(ctx, name, freeText, List.of());
  }

  /** As above; ↓ in the empty field offers {@code recent} codes (Open by Tag or Code). */
  public static Picker<Found> itemOrLocation(
      AppContext ctx, String name, Consumer<String> freeText, List<String> recent) {
    LocationData locs = new LocationData(ctx, null);
    GlobalSearch search = new GlobalSearch(ctx.db());
    ItemService items = new ItemService(ctx.db());
    Picker.Spec<Found> spec =
        new Picker.Spec<Found>()
            .noun("item or location")
            .search(q -> foundRows(q, search.search(q), locs))
            .exact(q -> exactFound(q, locs, items))
            .id(Found::id)
            .code(Found::code)
            .token(
                f ->
                    f.item() != null
                        ? f.item().assetTag() + "  " + f.item().name()
                        : f.location().code() + "  " + f.location().name())
            .second(
                f -> {
                  if (f.item() == null) {
                    return locs.crumb(f.location());
                  }
                  Location l = locs.get(f.item().locationId());
                  return (l == null ? "no location" : l.code())
                      + " · "
                      + Labels.of(f.item().status());
                })
            .icon(f -> f.item() != null ? "item" : icon(f.location()));
    if (freeText != null) {
      spec.freeText(freeText);
    }
    if (!recent.isEmpty()) {
      List<String> codes = List.copyOf(recent);
      spec.empty(
          () -> {
            List<Found> out = new ArrayList<>();
            for (String c : codes) {
              Found f = exactFound(c, locs, items);
              if (f != null) {
                out.add(f);
              }
            }
            return out;
          });
    }
    spec.browse(
        p -> {
          Item i = browseItems(p, p.typedText(), ctx, x -> true, null);
          return i == null ? null : Found.of(i);
        });
    return new Picker<>(name, spec);
  }

  /** Exact code matches first, then items, then locations. */
  static List<Found> foundRows(String q, GlobalSearch.Results r, LocationData locs) {
    List<Found> exact = new ArrayList<>();
    List<Found> rest = new ArrayList<>();
    for (Item i : r.items()) {
      (i.assetTag().equalsIgnoreCase(q.trim()) ? exact : rest).add(Found.of(i));
    }
    List<Location> ls = new ArrayList<>(r.locations());
    for (Location l : searchLocations(locs, q)) {
      if (ls.stream().noneMatch(x -> x.id().equals(l.id()))) {
        ls.add(l);
      }
    }
    for (Location l : ls) {
      (l.code().equalsIgnoreCase(q.trim()) ? exact : rest).add(Found.of(l));
    }
    exact.addAll(rest);
    return exact;
  }

  /** A location code (or short code) first, then an item by tag, serial or MAC. */
  static Found exactFound(String q, LocationData locs, ItemService items) {
    Location l = exactLocation(locs, q);
    if (l != null) {
      return Found.of(l);
    }
    try {
      return Found.of(items.resolve(q));
    } catch (NotFoundException e) {
      return null;
    }
  }

  /** The item browse window: a filterable, sortable items table. */
  static Item browseItems(
      java.awt.Component anchor,
      String typed,
      AppContext ctx,
      Predicate<Item> allow,
      String whyNot) {
    Window owner = SwingUtilities.getWindowAncestor(anchor);
    JDialog d = new JDialog(owner, "Pick an item", JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("itemBrowse");
    JTextField q = new JTextField(typed, 24);
    q.setName("itemBrowseQuery");
    q.putClientProperty("JTextField.placeholderText", "Search, e.g. dell cat:Server status:spare");
    JComboBox<Object> status = new JComboBox<>();
    status.setName("itemBrowseStatus");
    status.addItem("Any status");
    for (Status s : Status.values()) {
      status.addItem(s);
    }
    dev.homelabinv.desktop.theme.Codes.labels(status);
    Rows<ItemRow> rows =
        new Rows<>(
            List.of("Tag", "Name", "Category", "Location", "Status"),
            r ->
                new Object[] {
                  r.item().assetTag(),
                  r.item().name(),
                  r.categoryName(),
                  r.locationCode(),
                  r.item().status()
                });
    javax.swing.JTable t = rows.table("itemBrowseTable", false);
    t.setDefaultRenderer(Status.class, new dev.homelabinv.desktop.theme.StatusChipRenderer());
    JLabel note = Ui.secondaryLabel(" ");
    JButton ok = Buttons.primary("Pick");
    ok.setName("itemBrowsePick");
    JButton cancel = new JButton("Cancel");
    Item[] out = {null};
    Runnable load =
        () -> {
          String f = q.getText().trim();
          if (status.getSelectedItem() instanceof Status s) {
            f = (f + " status:" + s.db()).trim();
          }
          String filter = f;
          dev.homelabinv.desktop.util.Background.run(
              () ->
                  new SearchService(ctx.db()).page(filter, new Sort("asset_tag", false), null, 200),
              page -> {
                List<ItemRow> ok2 = new ArrayList<>();
                int hidden = 0;
                for (ItemRow r : page.rows()) {
                  if (allow.test(r.item())) {
                    ok2.add(r);
                  } else {
                    hidden++;
                  }
                }
                rows.set(ok2);
                note.setText(hidden > 0 && whyNot != null ? hidden + " not shown: " + whyNot : " ");
              },
              e -> note.setText(e.getMessage()));
        };
    Timer debounce = new Timer(Picker.DELAY_MS, e -> load.run());
    debounce.setRepeats(false);
    q.getDocument().addDocumentListener(restart(debounce));
    status.addActionListener(e -> load.run());
    Runnable pick =
        () -> {
          ItemRow r = rows.at(t);
          if (r != null) {
            out[0] = r.item();
            d.dispose();
          }
        };
    ok.addActionListener(e -> pick.run());
    cancel.addActionListener(e -> d.dispose());
    t.addMouseListener(doubleClick(pick));
    JPanel c =
        new JPanel(
            new MigLayout(Ui.dialogInsets() + ", wrap 2", "[grow,fill][]", "[][grow,fill][][]"));
    c.add(q);
    c.add(status);
    c.add(new JScrollPane(t), "span 2, w 640:720, h 320:420");
    c.add(note, "span 2");
    c.add(Buttons.bar(d.getRootPane(), ok, cancel), "span 2");
    d.setContentPane(c);
    d.pack();
    Ui.centre(d, owner);
    load.run();
    d.setVisible(true);
    return out[0];
  }

  // ------------------------------------------------------------------ locations

  /** A location picker: matches code, name and breadcrumb words; racks show their free U. */
  public static Picker<Location> location(AppContext ctx, String name) {
    return location(ctx, name, null, l -> true, null);
  }

  /**
   * A location picker. {@code preset} (may be null) avoids a second load when the caller already
   * has the tree.
   */
  public static Picker<Location> location(
      AppContext ctx, String name, List<Node> preset, Predicate<Location> allow, String whyNot) {
    LocationData data = new LocationData(ctx, preset);
    Map<UUID, String> free = new java.util.concurrent.ConcurrentHashMap<>();
    ItemService items = new ItemService(ctx.db());
    Picker.Spec<Location> spec =
        new Picker.Spec<Location>()
            .noun("location")
            .search(
                q -> {
                  List<Location> hits = searchLocations(data, q);
                  List<Location> racks =
                      hits.stream().filter(l -> l.isRack() && !free.containsKey(l.id())).toList();
                  if (!racks.isEmpty()) {
                    free.putAll(items.rackFreeText(racks));
                  }
                  return hits;
                })
            .exact(q -> exactLocation(data, q))
            .id(Location::id)
            .token(l -> l.code() + "  " + l.name())
            .second(
                l -> {
                  String f = free.get(l.id());
                  return data.crumb(l) + (f == null ? "" : " · " + f);
                })
            .icon(Pickers::icon)
            .code(Location::code)
            .allow(allow, whyNot);
    spec.browse(p -> browseLocations(p, ctx, data));
    if (ctx.can(dev.homelabinv.core.domain.Action.EDIT_LOCATIONS)) {
      // FIXES F-06: "+ New location…" and "Create location "Shelf 3"…" in the list
      java.util.concurrent.atomic.AtomicReference<Picker<Location>> self =
          new java.util.concurrent.atomic.AtomicReference<>();
      spec.create(
          typed -> {
            Location made =
                dev.homelabinv.desktop.dialogs.LocationDialog.ask(
                    SwingUtilities.getWindowAncestor(self.get()), ctx, typed, null, data.nodes());
            if (made != null) {
              data.set(new LocationService(ctx.db()).tree());
            }
            return made;
          });
      Picker<Location> p = new Picker<>(name, spec);
      self.set(p);
      return p;
    }
    return new Picker<>(name, spec);
  }

  static Location exactLocation(LocationData data, String q) {
    String t = q.trim();
    for (Node n : data.nodes()) {
      Location l = n.location();
      if (l.code().equalsIgnoreCase(t)
          || (l.shortCode() != null && l.shortCode().equalsIgnoreCase(t))) {
        return l;
      }
    }
    return null;
  }

  /** Every word must match the code, the name or a name in the breadcrumb. Code matches first. */
  static List<Location> searchLocations(LocationData data, String q) {
    String[] words = q.trim().toLowerCase(Locale.ROOT).split("\\s+");
    List<Location> first = new ArrayList<>();
    List<Location> rest = new ArrayList<>();
    for (Node n : data.nodes()) {
      Location l = n.location();
      String code = l.code().toLowerCase(Locale.ROOT);
      String hay =
          (code + " " + l.name() + " " + data.crumb(l) + " " + l.type().name().replace('_', ' '))
              .toLowerCase(Locale.ROOT);
      boolean all = true;
      for (String w : words) {
        if (!hay.contains(w)) {
          all = false;
          break;
        }
      }
      if (all) {
        (code.startsWith(words[0]) ? first : rest).add(l);
      }
    }
    first.addAll(rest);
    return first;
  }

  /** The location browse window: the tree with a filter and item counts; New location…. */
  static Location browseLocations(Picker<Location> p, AppContext ctx, LocationData data) {
    Window owner = SwingUtilities.getWindowAncestor(p);
    JDialog d = new JDialog(owner, "Pick a location", JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("locationBrowse");
    LocationTreePicker tree = new LocationTreePicker();
    tree.setNodes(data.nodes());
    if (p.value() != null) {
      tree.select(p.value().id());
    }
    tree.filterField().setText(p.typedText());
    JButton ok = Buttons.primary("Pick");
    ok.setName("locationBrowsePick");
    JButton cancel = new JButton("Cancel");
    JButton add = new JButton("New location…");
    add.setName("locationBrowseNew");
    add.setEnabled(ctx.can(dev.homelabinv.core.domain.Action.EDIT_LOCATIONS));
    Location[] out = {null};
    ok.addActionListener(
        e -> {
          if (tree.selected() != null || tree.pickTyped()) {
            out[0] = tree.selected();
            d.dispose();
          }
        });
    cancel.addActionListener(e -> d.dispose());
    add.addActionListener(
        e ->
            dev.homelabinv.desktop.dialogs.LocationDialog.open(
                d,
                ctx,
                null,
                tree.selected(),
                created -> {
                  data.set(new LocationService(ctx.db()).tree());
                  out[0] = created;
                  d.dispose();
                }));
    JPanel c =
        new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 1", "[grow,fill]", "[grow,fill][]"));
    c.add(tree);
    c.add(Buttons.bar(d.getRootPane(), ok, cancel, add));
    d.setContentPane(c);
    d.pack();
    Ui.centre(d, owner);
    d.setVisible(true);
    return out[0];
  }

  // ------------------------------------------------------------------ categories

  /** A category picker: matches the name and the parent's name. */
  public static Picker<Category> category(AppContext ctx, String name, List<Category> preset) {
    return category(ctx, name, preset, c -> true, null);
  }

  /** A category picker offering only categories for which {@code allow} holds. */
  public static Picker<Category> category(
      AppContext ctx,
      String name,
      List<Category> preset,
      Predicate<Category> allow,
      String whyNot) {
    return categoryOn(
        ctx,
        name,
        new ArrayList<>(preset != null ? preset : new CategoryService(ctx.db()).list()),
        allow,
        whyNot);
  }

  /** A category picker over {@code all} as given (it may grow: a new category, SPEC-MENUS 9.1). */
  static Picker<Category> categoryOn(
      AppContext ctx, String name, List<Category> all, Predicate<Category> allow, String whyNot) {
    Map<UUID, Category> byId = new LinkedHashMap<>();
    all.forEach(c -> byId.put(c.id(), c));
    Picker.Spec<Category> spec =
        new Picker.Spec<Category>()
            .noun("category")
            .search(
                q -> {
                  String w = q.trim().toLowerCase(Locale.ROOT);
                  List<Category> first = new ArrayList<>();
                  List<Category> rest = new ArrayList<>();
                  for (Category c : all) {
                    String n = c.name().toLowerCase(Locale.ROOT);
                    Category par = byId.get(c.parentId());
                    if (n.startsWith(w)) {
                      first.add(c);
                    } else if (n.contains(w)
                        || (par != null && par.name().toLowerCase(Locale.ROOT).contains(w))) {
                      rest.add(c);
                    }
                  }
                  first.addAll(rest);
                  return first;
                })
            .exact(
                q ->
                    all.stream()
                        .filter(c -> c.name().equalsIgnoreCase(q.trim()))
                        .findFirst()
                        .orElse(null))
            .id(Category::id)
            .token(Category::name)
            .second(
                c -> {
                  Category par = byId.get(c.parentId());
                  return (par == null ? "Top level" : "in " + par.name())
                      + (c.consumable() ? " · consumable" : "");
                })
            .icon(c -> c.icon() != null && !c.icon().isBlank() ? c.icon() : "tag")
            .allow(allow, whyNot);
    spec.browse(p -> browseCategories(p, all, byId));
    return new Picker<>(name, spec);
  }

  /**
   * SPEC-MENUS 9.1: the item form's category picker. Hidden categories are left out (unless {@code
   * keep}, the item's current one); editors get "+ New category…" and "Create category "Mini
   * UPS"…", which open the New Category dialog and put the new category straight into the field.
   */
  public static Picker<Category> categoryForItems(
      AppContext ctx,
      String name,
      List<Category> preset,
      java.util.Set<UUID> hidden,
      UUID keep,
      java.util.function.Consumer<dev.homelabinv.desktop.dialogs.NewCategoryDialog.Made> created) {
    java.util.Set<UUID> hid = hidden == null ? java.util.Set.of() : hidden;
    List<Category> shown =
        new ArrayList<>(
            preset.stream().filter(c -> !hid.contains(c.id()) || c.id().equals(keep)).toList());
    return categoryCreating(ctx, name, shown, preset, created);
  }

  /**
   * SPEC-MENUS 9.1: a category picker over {@code shown} as given (callers leave hidden ones out),
   * with the editors' create entries. Pickers sharing one {@code shown} list all offer a category
   * made in any of them; {@code all} feeds the New Category dialog's parent choice.
   */
  public static Picker<Category> categoryCreating(
      AppContext ctx,
      String name,
      List<Category> shown,
      List<Category> all,
      java.util.function.Consumer<dev.homelabinv.desktop.dialogs.NewCategoryDialog.Made> created) {
    Picker<Category> p = categoryOn(ctx, name, shown, c -> true, null);
    if (ctx.can(dev.homelabinv.core.domain.Action.EDIT_CATEGORIES)) {
      p.spec()
          .create(
              typed -> {
                var made =
                    dev.homelabinv.desktop.dialogs.NewCategoryDialog.ask(
                        SwingUtilities.getWindowAncestor(p), ctx, typed, all);
                if (made == null) {
                  return null;
                }
                if (created != null) {
                  created.accept(made);
                }
                shown.add(made.category());
                return made.category();
              });
    }
    return p;
  }

  /** The category browse window: the category tree with a filter. */
  static Category browseCategories(
      Picker<Category> p, List<Category> all, Map<UUID, Category> byId) {
    Window owner = SwingUtilities.getWindowAncestor(p);
    JDialog d = new JDialog(owner, "Pick a category", JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("categoryBrowse");
    JTextField filter = new JTextField(p.typedText(), 20);
    filter.setName("categoryBrowseFilter");
    filter.putClientProperty("JTextField.placeholderText", "Filter");
    JTree tree = new HTree();
    tree.setName("categoryBrowseTree");
    tree.setRootVisible(false);
    tree.getSelectionModel()
        .setSelectionMode(javax.swing.tree.TreeSelectionModel.SINGLE_TREE_SELECTION);
    Runnable rebuild =
        () -> {
          String f = filter.getText().trim().toLowerCase(Locale.ROOT);
          DefaultMutableTreeNode root = new DefaultMutableTreeNode("Categories");
          Map<UUID, DefaultMutableTreeNode> nodes = new HashMap<>();
          List<Category> todo = new ArrayList<>(all);
          // parents first: repeat until every category with a known parent is placed
          for (int pass = 0; pass < 6 && !todo.isEmpty(); pass++) {
            for (var it = todo.iterator(); it.hasNext(); ) {
              Category c = it.next();
              if (c.parentId() != null
                  && byId.containsKey(c.parentId())
                  && !nodes.containsKey(c.parentId())) {
                continue;
              }
              DefaultMutableTreeNode n = new DefaultMutableTreeNode(new CatEntry(c));
              nodes.put(c.id(), n);
              (c.parentId() == null ? root : nodes.getOrDefault(c.parentId(), root)).add(n);
              it.remove();
            }
          }
          if (!f.isEmpty()) {
            prune(root, f);
          }
          tree.setModel(new DefaultTreeModel(root));
          for (int i = 0; i < tree.getRowCount(); i++) {
            tree.expandRow(i);
          }
        };
    rebuild.run();
    Timer refilter = new Timer(80, e -> rebuild.run());
    refilter.setRepeats(false);
    filter.getDocument().addDocumentListener(restart(refilter));
    JButton ok = Buttons.primary("Pick");
    ok.setName("categoryBrowsePick");
    JButton cancel = new JButton("Cancel");
    Category[] out = {null};
    Runnable pick =
        () -> {
          TreePath path = tree.getSelectionPath();
          if (path != null
              && ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject()
                  instanceof CatEntry ce) {
            out[0] = ce.c();
            d.dispose();
          }
        };
    ok.addActionListener(e -> pick.run());
    cancel.addActionListener(e -> d.dispose());
    tree.addMouseListener(doubleClick(pick));
    JPanel c =
        new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 1", "[grow,fill]", "[][grow,fill][]"));
    c.add(filter);
    c.add(new JScrollPane(tree), "w 320:380, h 280:360");
    c.add(Buttons.bar(d.getRootPane(), ok, cancel));
    d.setContentPane(c);
    d.pack();
    Ui.centre(d, owner);
    d.setVisible(true);
    return out[0];
  }

  record CatEntry(Category c) {
    @Override
    public String toString() {
      return c.name();
    }
  }

  /** Removes branches without a match; returns whether {@code n} keeps anything. */
  private static boolean prune(DefaultMutableTreeNode n, String f) {
    boolean self =
        n.getUserObject() instanceof CatEntry ce
            && ce.c().name().toLowerCase(Locale.ROOT).contains(f);
    for (int i = n.getChildCount() - 1; i >= 0; i--) {
      DefaultMutableTreeNode ch = (DefaultMutableTreeNode) n.getChildAt(i);
      if (!prune(ch, f) && !self) {
        n.remove(i);
      }
    }
    return self || n.getChildCount() > 0;
  }

  // ------------------------------------------------------------------ helpers

  static DocumentListener restart(Timer t) {
    return new DocumentListener() {
      @Override
      public void insertUpdate(DocumentEvent e) {
        t.restart();
      }

      @Override
      public void removeUpdate(DocumentEvent e) {
        t.restart();
      }

      @Override
      public void changedUpdate(DocumentEvent e) {}
    };
  }

  static java.awt.event.MouseListener doubleClick(Runnable r) {
    return new java.awt.event.MouseAdapter() {
      @Override
      public void mouseClicked(java.awt.event.MouseEvent e) {
        if (e.getClickCount() == 2) {
          r.run();
        }
      }
    };
  }

  static ListSelectionModel single(javax.swing.JTable t) {
    t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    return t.getSelectionModel();
  }
}
