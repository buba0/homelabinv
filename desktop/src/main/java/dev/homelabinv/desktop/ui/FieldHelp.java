package dev.homelabinv.desktop.ui;

import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.core.service.SettingDefs;
import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Container;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.ContainerEvent;
import java.awt.event.WindowEvent;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.swing.AbstractButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JRadioButton;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;

/**
 * Every input field gets a tooltip that says what the field is for and gives example values. The
 * text is looked up by the field's name or its label (the {@link JLabel} next to it), so screens
 * get help without wiring each field. Settings, custom fields and status fields build theirs from
 * their definitions ({@link #setting}, {@link #custom}, {@link #status}).
 */
public final class FieldHelp {
  /** What a field is for, and example values ({@code null} when examples make no sense). */
  public record Help(String what, String example) {}

  static final String MARK = "hlinv.fieldHelp";
  private static final Map<String, Help> BY_LABEL = new HashMap<>();
  private static final Map<String, Help> BY_NAME = new HashMap<>();
  private static final Set<Window> PENDING =
      java.util.Collections.newSetFromMap(new IdentityHashMap<>());

  private FieldHelp() {}

  private static void label(String label, String what, String example) {
    BY_LABEL.put(norm(label), new Help(what, example));
  }

  private static void name(String name, String what, String example) {
    BY_NAME.put(name, new Help(what, example));
  }

  static {
    // ---- items (item form, quick add, item screen)
    label(
        "Category",
        "What kind of thing this is. It decides the fields, icon and label template.",
        "Server, NAS, Hard drive (HDD), Tool");
    label(
        "Name",
        "A short name you recognise the item by.",
        "Dell R730, Synology DS920+, WD Red 8TB");
    label("Manufacturer", "Who made it.", "Dell, Ubiquiti, Western Digital");
    label(
        "Model", "The model as printed on the device or box.", "PowerEdge R730, U6-Lite, WD80EFZZ");
    label(
        "Part number",
        "The manufacturer's part or SKU number, for ordering the same again.",
        "0WCJNT, U6-LITE-EU, WD80EFZZ-68BTXN0");
    label(
        "Serial",
        "The serial number from the sticker. Used to find the item by scanning it.",
        "CN0WCJNT7826, 2045K123456");
    label(
        "Serial number",
        "The serial number from the sticker. Used to find the item by scanning it.",
        "CN0WCJNT7826, 2045K123456");
    label("Condition", "The physical state of the item.", "New, Good, Worn, Faulty");
    label(
        "Status",
        "Where the item is in its life: in stock, deployed, lent out, sold…",
        "In stock, Deployed, Spare");
    label(
        "Location",
        "Where the item is kept: a site, room, rack or shelf. Type to search or scan a location label.",
        "HOME-LAB-RACKA, Shelf 2");
    label(
        "or inside item",
        "Instead of a location: the item this one is fitted in (a disk in a NAS). Type a tag, name or serial, or scan it.",
        "HL-000002, Synology DS920+");
    label(
        "Parent item",
        "The item this one is fitted in. Type a tag, name or serial, or scan it.",
        "HL-000002, Synology DS920+");
    label("Slot", "Where inside the parent item it sits.", "Bay 1, DIMM A2, PCIe 3");
    label("Slot (optional)", "Where inside the parent item it sits.", "Bay 1, DIMM A2, PCIe 3");
    label(
        "Tags",
        "Free keywords to group and search items, separated by commas. Lower case, digits, - _ :.",
        "lab, prod, vlan:30");
    label(
        "Hostname",
        "The device's network name. Shown on labels and the rack view.",
        "pve02, nas, core-sw1");
    label("IP", "The main IP address (IPv4 or IPv6).", "192.168.1.15, 192.168.1.2, fd00::15");
    label(
        "Primary IP", "The main IP address (IPv4 or IPv6).", "192.168.1.15, 192.168.1.2, fd00::15");
    label("OS", "The operating system it runs.", "Proxmox VE 8.3, DSM 7.2, Ubuntu 24.04");
    label(
        "Firmware", "The firmware or BIOS version installed.", "2.19.0, BIOS 2.17.1, UniFi 6.6.77");
    label(
        "Power (W)",
        "Typical power draw in watts. Used in the power report and dashboard.",
        "120, 35, 8");
    label(
        "Power draw",
        "Typical power draw in watts. Used in the power report and dashboard.",
        "120, 35, 8");
    label(
        "Rack position",
        "The lowest rack unit the item occupies, its height in U and which side it is mounted on.",
        "lowest U 10, height 2, Front");
    label(
        "lowest U",
        "The lowest rack unit the item occupies (1 = the bottom of the rack).",
        "1, 10, 24");
    label(
        "Lowest U",
        "The lowest rack unit the item occupies (1 = the bottom of the rack).",
        "1, 10, 24");
    label("Height (U)", "How many rack units tall it is.", "1, 2, 4");
    label("Height", "How many rack units tall it is.", "1, 2, 4");
    label("Depth", "Which side of the rack it is mounted on, or full depth.", "Front, Rear, Full");
    label("Face", "Which side of the rack it is mounted on.", "Front, Rear");
    label(
        "Link",
        "A web address for the item: product page, admin page, manual.",
        "https://192.168.1.2:5001, https://www.dell.com/support");
    label(
        "Description",
        "Anything else worth knowing, in your own words.",
        "Bought used, PSU 2 replaced in 2025");
    label("Quantity", "How many you have (consumables and stock items).", "1, 25, 100");
    label("Short code", "A few letters used in location codes and labels.", "LAB, RACKA, SH2");
    label("Type", "The kind of thing within its category.", "Label, Laser, Inkjet");
    label(
        "Asset tag",
        "The item's own tag. It is printed on the label and found by scanning.",
        "HL-000124");
    label("Tag", "The item's asset tag, printed on its label.", "HL-000124");
    label("Rack units", "How many units the rack has.", "12, 24, 42");
    label("Count", "How many to create or print.", "1, 5, 20");
    label("Copies", "How many copies of each label to print.", "1, 2");
    label(
        "Template",
        "Which label layout to print. Category default uses the category's label.",
        "DYMO – item, Zebra – server");
    label("Printer", "Which label printer to use.", "DYMO LM280, Zebra GK420d");
    // ---- locations
    label("Parent", "The location this one is inside.", "Home › Lab");
    label("Where", "The location to look at or move to.", "HOME-LAB-SH2");
    label(
        "Move to",
        "The location or item to move the selection into. Type, pick or scan.",
        "HOME-LAB-RACKA, HL-000002");
    label(
        "Sub-locations",
        "Locations to create inside this one, one per line.",
        "Shelf 1, Shelf 2, Drawer");
    // ---- purchases
    label(
        "Vendor",
        "The shop or seller. Pick one you used before or type a new name.",
        "Amazon, Shop, eBay seller xyz");
    label(
        "Order no.",
        "The order or invoice number from the shop.",
        "302-1234567-8901234, FV/2026/123");
    label("Order", "The order or invoice number from the shop.", "302-1234567-8901234");
    label("Order date", "The day you ordered (YYYY-MM-DD).", "2026-12-07");
    label("Received", "The day it arrived (YYYY-MM-DD).", "2026-12-10");
    label("Price each", "What one unit cost, in the purchase currency.", "249.99, 1200");
    label("Shipping", "Delivery cost for the whole order.", "0, 15.99");
    label("Cost", "What it cost, in the default currency.", "49.90, 120");
    label("Currency", "Three-letter currency code.", "PLN, EUR, USD");
    label(
        "Warranty (months)",
        "How long the warranty lasts from the purchase date. Reminders are sent before it ends.",
        "12, 24, 36");
    // ---- loans, status, maintenance
    label(
        "Borrower",
        "Who has the item. Names you used before are suggested.",
        "Jan Kowalski, Office");
    label(
        "Borrower name",
        "Who has the item. Names you used before are suggested.",
        "Jan Kowalski, Office");
    label("Returned", "The day it came back (YYYY-MM-DD).", "2026-12-07");
    label(
        "Note",
        "A short note saved in the item's history.",
        "Swapped the fan, replaced thermal paste");
    label("Notes", "Free notes for this record.", "Called support, ticket 4471");
    label("Reason", "Why this is being done. Saved in the history.", "Upgrade to 10G, failed disk");
    label(
        "Override reason *",
        "Why the rule is being overridden. Required and saved in the history.",
        "Approved by admin, test only");
    label("New status", "The status to change to.", "Deployed, Spare, In repair");
    label("Every (days)", "How often the task repeats, in days.", "30, 90, 365");
    label("Next due", "When the task is next due (YYYY-MM-DD).", "2027-01-15");
    label("Title", "A short name for the task or note.", "Clean dust filters, Replace UPS battery");
    label("Summary", "A one-line description.", "Fan noise at idle");
    label("Parts used", "Parts used, as tags or names.", "HL-000210, 2× Noctua NF-A8");
    label("Remind (days before)", "How many days before it is due to send a reminder.", "7, 14");
    label(
        "Change (− uses, + adds)",
        "How much the stock changes: negative when you use some, positive when you add.",
        "-2, +10");
    label("min", "Warn when stock falls to this many or below.", "2, 10");
    label("Unit", "The unit the value or stock is counted in.", "pcs, m, GB");
    // ---- status changes
    label("Condition on return", "The state the item came back in.", "Good, Worn, Faulty");
    label("RMA outcome", "What the vendor did with it.", "Repaired, Replaced, Refunded, Rejected");
    label(
        "Replacement serial",
        "The serial number of the unit you got back, if it is a new one.",
        "2045K654321");
    label(
        "If replaced",
        "Keep the record and change its serial, or create a new item for the replacement.",
        "Same item, New item");
    label("Received date", "The day it came back (YYYY-MM-DD).", "2026-12-07");
    label(
        "Role note",
        "What it does in this deployment, in a few words.",
        "Proxmox node 2, backup target");
    label(
        "Spare for (asset tag)",
        "The item this one is a spare for. Type a tag or scan it.",
        "HL-000001");
    label(
        "Issue summary",
        "What is wrong with it. Saved as an issue note on the item.",
        "Won't power on, PSU 1 amber");
    label(
        "RMA / case number",
        "The case or RMA number the vendor gave you.",
        "RMA-1234567, CASE 00991");
    label("Date sent", "The day you sent it to the vendor (YYYY-MM-DD).", "2026-12-07");
    label(
        "Tracking number",
        "The parcel tracking number.",
        "1Z999AA10123456784, 00340434161234567890");
    label("Expected return", "When you expect it back (YYYY-MM-DD).", "2027-01-10");
    label("Due date", "When it should come back (YYYY-MM-DD).", "2026-12-21");
    label("Contact", "How to reach the borrower.", "+48 600 100 200, jan@example.com");
    label("Asking price", "The price you are asking, in the default currency.", "150, 899.99");
    label(
        "Listing URL",
        "Where the item is listed for sale.",
        "https://shop.example.com/offer/123, https://ebay.com/itm/123");
    label("Sold date", "The day it was sold (YYYY-MM-DD).", "2026-12-07");
    label("Sold price", "What the buyer paid, in the default currency.", "150, 899.99");
    label("Buyer", "Who bought it.", "Jan Kowalski, eBay user abc123");
    label("Sold via", "Where it was sold.", "Shop, OLX, eBay");
    label("Date", "The day this happened (YYYY-MM-DD).", "2026-12-07");
    label("Method", "How it was disposed of.", "Recycled, E-waste, Shredded, Binned");
    label(
        "Data wiped / destroyed",
        "Confirm the disk's data was wiped or the disk destroyed. Required for disks.",
        null);
    label("Date last seen", "The last day you know where it was (YYYY-MM-DD).", "2026-11-30");

    // ---- categories and fields
    label(
        "Icon",
        "The icon shown for the category. Choose a built-in one or your own.",
        "server, wifi, custom:my-switch");
    label(
        "Colour", "The category colour as #RRGGBB, used for chips and charts.", "#0d9488, #2563eb");
    label(
        "Tag prefix",
        "Letters in front of new asset tags for this category; empty uses the global prefix.",
        "SRV, NET, HDD");
    label("Prefix", "Letters in front of new asset tags.", "HL, SRV");
    label("Asset tag prefix", "Letters in front of every new asset tag.", "HL, LAB");
    label(
        "Default label (DYMO)",
        "The DYMO label template items of this category print with.",
        "DYMO – item");
    label(
        "Default label (Zebra)",
        "The Zebra label template items of this category print with.",
        "Zebra – server");
    label(
        "Parent category",
        "The category this one belongs to; its fields are inherited.",
        "Storage › Hard drive (HDD)");
    label(
        "Key (snake_case)",
        "The field's internal name. Lower case letters, digits and _ only; it can't change later.",
        "ram_gb, bmc_ip, drive_bays");
    label("Label", "The name people see for this field or option.", "RAM, BMC IP, Drive bays");
    label(
        "Help text", "A hint shown under the field and in its tooltip.", "Total installed memory");
    label("Default value", "Value filled in for new items.", "16, yes, 1U");
    label("Options (select)", "The choices, one per line.", "1U, 2U, 4U");
    label("Only for type", "Show this field only for items of this type.", "Laser");
    label("Code", "The internal value stored; lower case, no spaces.", "good, worn, faulty");
    label("Name (A → B)", "How the link reads from the first item.", "powers, connects to");
    label(
        "Name (B → A)",
        "How the link reads from the second item.",
        "is powered by, is connected to");
    label("Link type", "How the two items relate.", "Power, Network, Contains");
    label(
        "Other item",
        "The item on the other end of the link. Type a tag or name, or scan.",
        "HL-000005");
    // ---- users, connection, sign-in
    label("Username", "The name used to sign in.", "alice, admin");
    label("Password", "Your password. It is never shown or stored in plain text.", null);
    label(
        "Role",
        "What the user may do: viewer reads, editor changes items, admin manages everything.",
        "viewer, editor, admin");
    label("Host", "The database server's name or address.", "db.example.lan, 192.168.1.10");
    label("Port", "The database server's port.", "3306");
    label("Database", "The database name on the server.", "homelabinv");
    label("TLS", "Encrypt the connection to the database.", "Required, Preferred");
    label("URL", "A full web address.", "https://ntfy.sh/my-topic");
    label("Secret", "A token or key from the other service; paste it as given.", null);
    label("Address", "The address of the printer or service.", "tcp://192.168.1.30:9100, usb:auto");
    label("Driver", "How HomelabInv talks to the printer.", "dymo_lm, zebra_zpl");
    label("Media", "The label size loaded in the printer.", "d1_12, 57x32");
    label("DPI", "The printer's resolution in dots per inch.", "180, 203, 300");
    label(
        "Agent", "The computer whose print agent sends jobs to this printer.", "office-pc, pve02");
    label("Event", "What happened.", "item.created, loan.overdue");
    label("Year", "The year to report on.", "2026");
    label("Group", "How rows are grouped.", "Category, Location, Month");
    label("Text size", "The size of text in the app; windows grow with it.", "13 (default), 16");
    label("UI scale", "Makes the whole app bigger. Applies at once.", "100 %, 150 %");
    label("Theme", "Light or dark colours. Applies at once.", "Light, Dark");
    label("Copy the fields of", "Start from another item's values.", "HL-000001");

    // ---- check boxes (their own text is the label)
    label(
        "Consumable (stock movements, no status)",
        "Items of this category are counted by quantity (cables, screws) instead of tracked one by one with a status.",
        "Network cable, Screws");
    label(
        "Consumable (tracked by quantity)",
        "Items of this category are counted by quantity (cables, screws) instead of tracked one by one with a status.",
        "Network cable, Screws");
    label(
        "Serial number required",
        "New items of this category can't be saved without a serial number.",
        null);
    label("Show hidden", "Also list categories that are hidden from pickers.", null);
    label("Allow more than one type", "An item may have several types at once.", "Label + Laser");
    label("Type required", "Items of this category must have a type.", null);
    label(
        "Also print linked items",
        "Print labels for the items linked to this one as well.",
        "the server and its PSUs");
    label(
        "Show all settings as a table",
        "List every setting with its key and value in one table.",
        null);
    label(
        "Off-site (e.g. a backup box at another house)",
        "This location is somewhere else; audits and reports show it apart.",
        "Parents' house, office");
    label("Pinned", "Keep this note at the top of the item's notes.", null);
    label("PoE", "The port supplies or takes Power over Ethernet.", null);
    label(
        "Copy fields from",
        "Start the new category with the fields of an existing one.",
        "Server, NAS");
    label(
        "Existing items",
        "Items you already have that this purchase is for. Type a tag or name, or scan.",
        "HL-000001, Dell R730");
    label(
        "Low stock only (shopping list)", "Show only items at or below their minimum stock.", null);
    label("Not received", "Show only purchases that haven't arrived yet.", null);
    label("Action", "Show only events of this kind.", "created, moved, status changed");
    label("User", "Show only what this user did.", "alice, admin");
    // ---- network interfaces
    label("Kind", "The kind of port.", "ethernet, sfp+, wifi, bmc");
    label("Speed (Mb/s)", "The link speed in megabits per second.", "1000, 2500, 10000");
    label("MAC", "The port's hardware address.", "a4:bb:6d:12:34:56");
    label("VLAN", "The VLAN the port is in (1–4094).", "1, 30, 70");

    // ---- fields without a label next to them
    name(
        "noteText",
        "The note, in Markdown. The preview on the right shows how it will look.",
        "## Fan swap, - [ ] order paste, **important**");
    name("noteKind", "What kind of note this is.", "Note, Issue, Fix, Config");
    name(
        "paletteField",
        "Type part of a command or setting name and press Enter.",
        "print, dark, new item");
    name("settingsSearch", "Find a setting by name, help text or key.", "currency, scan, backup");
    name(
        "scanField",
        "Scan a barcode or type a tag, serial or location code and press Enter.",
        "HL-000124, CN0WCJNT7826, HOME-LAB-SH2");
    name(
        "globalSearch",
        "Search everything: items, locations, purchases. Supports field:value.",
        "dell, status:deployed, tag:lab");
    name(
        "search",
        "Search everything: items, locations, purchases. Supports field:value.",
        "dell, status:deployed, tag:lab");
    name("categoryBrowseFilter", "Filter the categories by name.", "drive, net");
    name("shortcutsFilter", "Filter the shortcuts by action or key.", "print, Ctrl+P");
    name("locationFilter", "Filter the location tree by name or code.", "rack, LAB");
    name(
        "activityFrom",
        "Show events from this day on (YYYY-MM-DD). Empty = from the start.",
        "2026-12-01");
    name(
        "activityTo",
        "Show events up to and including this day (YYYY-MM-DD). Empty = until now.",
        "2026-12-07");
    name(
        "itemsQuery",
        "Filter the list. Words match tag, name, model, serial; field:value narrows it.",
        "r730, status:deployed, category:nas, tag:lab");
    name(
        "viewMode",
        "Show the items as a flat table, a tree by location, or cards.",
        "Table, Tree, Cards");
    name("reportPicker", "Which report to show.", "Value, Power, Warranty");
  }

  /** Lower case, without marks like •, *, : and "(optional)". */
  static String norm(String label) {
    return label
        .replace("(optional)", "")
        .replaceAll("<[^>]+>", "")
        .replaceAll("[•*:…]", "")
        .trim()
        .toLowerCase(Locale.ROOT);
  }

  /** The help for a label, or {@code null}. */
  public static Help forLabel(String label) {
    return label == null ? null : BY_LABEL.get(norm(label));
  }

  /** Tooltip HTML: bold title, what it is for, examples. */
  public static String tip(String title, String what, String example) {
    StringBuilder b = new StringBuilder("<html><div style='width:280px'>");
    if (title != null && !title.isBlank()) {
      b.append("<b>").append(esc(title.replaceAll("[•*:]", "").trim())).append("</b><br>");
    }
    if (what != null && !what.isBlank()) {
      b.append(esc(what));
    }
    if (example != null && !example.isBlank()) {
      b.append("<br><i>Examples:</i> ").append(esc(example));
    }
    return b.append("</div></html>").toString();
  }

  static String esc(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }

  // ------------------------------------------------------------------ from definitions

  /** A setting's tooltip: its help line and examples from its type, range and default. */
  public static String setting(SettingDefs.Def d) {
    return tip(d.label(), d.help(), settingExample(d));
  }

  static String settingExample(SettingDefs.Def d) {
    String def =
        d.defaultValue() == null || d.defaultValue().isNull() ? null : d.text(d.defaultValue());
    String unit = d.unit() == null ? "" : " " + d.unit();
    return switch (d.type()) {
      case BOOL, DIALOG, PRINTER, SECRET -> null;
      case INT, DECIMAL -> {
        String range =
            d.min() != null && d.max() != null ? d.min() + " to " + d.max() + unit : null;
        yield (def == null ? "" : def + unit + " (default)")
            + (range == null ? "" : (def == null ? "" : "; ") + "allowed " + range);
      }
      case CHOICE ->
          String.join(
              ", ",
              d.choices().stream()
                  .map(c -> c.contains("=") ? c.substring(c.indexOf('=') + 1) : c)
                  .toList());
      case TIME -> (def == null ? "08:00" : def) + ", 22:30 (24-hour HH:MM)";
      case TIME_RANGE -> (def == null ? "03:00-05:00" : def) + ", 01:00-06:30";
      case INT_LIST -> (def == null ? "30, 7" : def) + " (numbers separated by commas)";
      case TIMEZONE -> "Europe/Warsaw, Europe/London, America/New_York, UTC";
      case CURRENCY -> "PLN, EUR, USD, GBP";
      case TEXT ->
          d.patternHelp() != null && d.patternHelp().contains("e.g.")
              ? d.patternHelp().substring(d.patternHelp().indexOf("e.g.") + 4).trim()
              : def;
    };
  }

  /** A custom field's tooltip: its help text (or a generic line) and examples for its type. */
  public static String custom(
      String label, String helpText, FieldType type, String unit, List<String> options) {
    String what = helpText != null && !helpText.isBlank() ? helpText : "A field of this category.";
    String u = unit == null || unit.isBlank() ? "" : " (" + unit + ")";
    String example =
        switch (type) {
          case BYTES -> "8TB, 960 GB, 512GiB";
          case DATE -> "2026-12-07 (YYYY-MM-DD)";
          case ITEM_REF -> "HL-000124 (an asset tag)";
          case URL -> "https://example.com/manual.pdf";
          case BOOL -> "yes, no";
          case SELECT, MULTI_SELECT -> options == null ? null : String.join(", ", options);
          case INT -> "4, 16, 128" + u;
          case DECIMAL -> "2.5, 120, 0.75" + u;
          case TEXT, LONG_TEXT -> null;
        };
    return tip(label + u, what, example);
  }

  /** A status-change field's tooltip. */
  public static String status(String label, String hint, String kind) {
    Help h = forLabel(label);
    String what = hint != null && !hint.isBlank() ? hint : h == null ? null : h.what();
    String example =
        h != null && h.example() != null
            ? h.example()
            : switch (kind) {
              case "DATE" -> "2026-12-07 (YYYY-MM-DD)";
              case "DECIMAL" -> "150, 249.99";
              default -> null;
            };
    return tip(label, what, example);
  }

  // ------------------------------------------------------------------ automatic

  /** Gives fields in every window their tooltip as windows open and as fields are added. */
  public static void install() {
    Toolkit.getDefaultToolkit()
        .addAWTEventListener(
            e -> {
              Window w = null;
              if (e.getID() == WindowEvent.WINDOW_OPENED && e.getSource() instanceof Window x) {
                w = x;
              } else if (e instanceof ContainerEvent ce
                  && ce.getID() == ContainerEvent.COMPONENT_ADDED) {
                w = SwingUtilities.getWindowAncestor(ce.getContainer());
              }
              if (w != null && PENDING.add(w)) {
                Window win = w;
                SwingUtilities.invokeLater(
                    () -> {
                      PENDING.remove(win);
                      apply(win);
                    });
              }
            },
            AWTEvent.WINDOW_EVENT_MASK | AWTEvent.CONTAINER_EVENT_MASK);
  }

  /** Adds tooltips to the fields under {@code root} that don't have one. */
  public static void apply(Component root) {
    if (root instanceof JComponent c && isField(c)) {
      help(c);
    }
    if (root instanceof JTable) {
      return;
    }
    if (root instanceof Container k
        && !(root instanceof JComboBox)
        && !(root instanceof JSpinner)) {
      for (Component child : k.getComponents()) {
        apply(child);
      }
    }
  }

  static boolean isField(JComponent c) {
    if (c instanceof JTextComponent t) {
      return t.isEditable()
          && SwingUtilities.getAncestorOfClass(JComboBox.class, c) == null
          && SwingUtilities.getAncestorOfClass(JSpinner.class, c) == null
          && SwingUtilities.getAncestorOfClass(JTable.class, c) == null;
    }
    return c instanceof JComboBox
        || c instanceof JSpinner
        || c instanceof JSlider
        || c instanceof JCheckBox
        || c instanceof JRadioButton;
  }

  static void help(JComponent c) {
    String existing = c.getToolTipText();
    if (existing != null && !existing.isBlank()) {
      return;
    }
    String title;
    Help h = c.getName() == null ? null : BY_NAME.get(c.getName());
    if (h != null) {
      title = null;
    } else {
      title = labelOf(c);
      h = forLabel(title);
    }
    if (h == null) {
      // a wrapper that already has our tooltip (a setting's control panel): share it
      Component p = c.getParent();
      for (int i = 0; i < 3 && p instanceof JComponent pj; i++, p = p.getParent()) {
        String t = pj.getToolTipText();
        if (t != null && t.startsWith("<html><div style='width:280px'>")) {
          c.setToolTipText(t);
          if (c instanceof JSpinner s && s.getEditor() instanceof JSpinner.DefaultEditor ed) {
            ed.getTextField().setToolTipText(t);
          }
          return;
        }
      }
      return;
    }
    String tip = tip(title, h.what(), h.example());
    c.setToolTipText(tip);
    c.putClientProperty(MARK, Boolean.TRUE);
    if (c instanceof JSpinner s && s.getEditor() instanceof JSpinner.DefaultEditor ed) {
      ed.getTextField().setToolTipText(tip);
    }
  }

  /** The text of the label for {@code c}: labelFor, its own text, or the label before it. */
  static String labelOf(JComponent c) {
    Window w = SwingUtilities.getWindowAncestor(c);
    if (w != null) {
      JLabel l = labelFor(w, c);
      if (l != null) {
        return l.getText();
      }
    }
    if (c instanceof AbstractButton b && b.getText() != null && !b.getText().isBlank()) {
      return b.getText();
    }
    Component cur = c;
    for (int depth = 0; depth < 3 && cur.getParent() != null; depth++) {
      Container p = cur.getParent();
      Component[] kids = p.getComponents();
      int i = java.util.Arrays.asList(kids).indexOf(cur);
      for (int j = i - 1; j >= 0; j--) {
        if (kids[j] instanceof JLabel l && l.getText() != null && !l.getText().isBlank()) {
          return l.getText();
        }
        if (kids[j] instanceof JComponent jc && isField(jc)) {
          break; // that label belongs to the field before
        }
      }
      cur = p;
    }
    return null;
  }

  private static JLabel labelFor(Container root, Component target) {
    for (Component k : root.getComponents()) {
      if (k instanceof JLabel l && l.getLabelFor() == target) {
        return l;
      }
      if (k instanceof Container c) {
        JLabel r = labelFor(c, target);
        if (r != null) {
          return r;
        }
      }
    }
    return null;
  }
}
