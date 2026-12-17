package dev.homelabinv.core.print;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Picks the DYMO printer interface from the attached HID devices (FIXES B-01). Pure logic over a
 * device list, so it is tested without hardware.
 *
 * <p>Connection forms: {@code hid:auto} (any DYMO), {@code hid:0922:<pid>} (one model) and {@code
 * hid:path:<os device path>} (one exact device, for two identical printers).
 */
public final class DymoDeviceFinder {
  public static final int DYMO_VENDOR = 0x0922;

  /**
   * DYMO label makers by USB product id, after labelle's device list. Both product ids of a model
   * are listed: some come up as a USB drive first and switch to the printer id.
   */
  public static final Map<Integer, String> KNOWN_DYMO_PIDS =
      Map.ofEntries(
          Map.entry(0x0011, "LabelManager PC"),
          Map.entry(0x0015, "LabelPoint 350"),
          Map.entry(0x1001, "LabelManager PnP"),
          Map.entry(0x1002, "LabelManager PnP"),
          Map.entry(0x1003, "LabelManager 420P"),
          Map.entry(0x1004, "LabelManager 420P"),
          Map.entry(0x1005, "LabelManager 280"),
          Map.entry(0x1006, "LabelManager 280"),
          Map.entry(0x1007, "LabelManager Wireless PnP"),
          Map.entry(0x1008, "LabelManager Wireless PnP"),
          Map.entry(0x1009, "MobileLabeler"));

  /** One HID interface as the OS reports it. */
  public record HidInfo(
      int vendorId,
      int productId,
      String product,
      String manufacturer,
      String path,
      int usagePage,
      int usage,
      int interfaceNumber) {
    public boolean dymo() {
      return vendorId == DYMO_VENDOR;
    }

    public boolean knownDymo() {
      return dymo() && KNOWN_DYMO_PIDS.containsKey(productId);
    }

    /** "LabelManager 280" for known DYMOs, else the product string the device reports. */
    public String displayName() {
      if (knownDymo()) {
        return "DYMO " + KNOWN_DYMO_PIDS.get(productId);
      }
      return product == null || product.isBlank() ? "(no name)" : product;
    }

    /** The connection string that selects exactly this model ({@code hid:0922:1005}). */
    public String modelConnection() {
      return String.format(Locale.ROOT, "hid:%04x:%04x", vendorId, productId);
    }

    public String pathConnection() {
      return "hid:path:" + path;
    }

    @Override
    public String toString() {
      return String.format(
          Locale.ROOT,
          "%04x:%04x %s (%s) usage %04x:%04x if %d %s",
          vendorId,
          productId,
          displayName(),
          manufacturer == null ? "" : manufacturer,
          usagePage,
          usage,
          interfaceNumber,
          path);
    }
  }

  /** What a connection string asks for. */
  record Wanted(Integer productId, String path) {
    static Wanted parse(String connection) {
      String c = connection == null ? "hid:auto" : connection.trim();
      if (c.isEmpty() || c.equalsIgnoreCase("hid:auto") || c.equalsIgnoreCase("hid")) {
        return new Wanted(null, null);
      }
      if (c.startsWith("hid:path:")) {
        return new Wanted(null, c.substring("hid:path:".length()));
      }
      String[] p = c.split(":");
      if (p.length == 3 && p[0].equals("hid")) {
        try {
          if (Integer.parseInt(p[1], 16) != DYMO_VENDOR) {
            throw new IllegalArgumentException("Not a DYMO vendor id in " + c);
          }
          return new Wanted(Integer.parseInt(p[2], 16), null);
        } catch (NumberFormatException e) {
          throw new IllegalArgumentException("Bad HID connection " + c, e);
        }
      }
      throw new IllegalArgumentException(
          "Bad HID connection " + c + " (use hid:auto, hid:0922:<pid> or hid:path:<path>)");
    }
  }

  private DymoDeviceFinder() {}

  /**
   * The interface to print on, or empty. Among the DYMO interfaces matching {@code connection}:
   * known label makers before unknown DYMO products, a vendor-defined usage page (the printer
   * channel) before others, generic desktop usages (keyboard/mouse style) last, then the lowest
   * interface number.
   */
  public static Optional<HidInfo> pick(List<HidInfo> devices, String connection) {
    Wanted w = Wanted.parse(connection);
    return devices.stream()
        .filter(HidInfo::dymo)
        .filter(d -> w.productId() == null || d.productId() == w.productId())
        .filter(d -> w.path() == null || w.path().equals(d.path()))
        .min(
            Comparator.comparingInt((HidInfo d) -> d.knownDymo() ? 0 : 1)
                .thenComparingInt(DymoDeviceFinder::usageRank)
                .thenComparingInt(d -> d.interfaceNumber() < 0 ? 99 : d.interfaceNumber()));
  }

  static int usageRank(HidInfo d) {
    if (d.usagePage() >= 0xFF00) {
      return 0; // vendor-defined: the printer channel
    }
    if (d.usagePage() == 0x01) {
      return 2; // generic desktop (keyboard, mouse)
    }
    return 1;
  }

  /**
   * The message shown when no DYMO matches (FIXES B-01): what was found and what to check, without
   * a stack trace.
   */
  public static String explain(List<HidInfo> devices, String connection, String machine) {
    List<HidInfo> dymos = devices.stream().filter(HidInfo::dymo).toList();
    StringBuilder b = new StringBuilder();
    b.append("No DYMO label maker found on this computer");
    if (machine != null && !machine.isBlank()) {
      b.append(" (").append(machine).append(')');
    }
    b.append(".\n");
    if (dymos.isEmpty()) {
      b.append("Found ")
          .append(devices.size())
          .append(" USB HID device")
          .append(devices.size() == 1 ? "" : "s")
          .append(", none from DYMO (vendor 0922).\n");
    } else {
      List<String> names = new ArrayList<>();
      for (HidInfo d : dymos) {
        names.add(d.displayName() + " (" + d.modelConnection() + ")");
      }
      b.append("DYMO devices found, but none matches \"")
          .append(connection)
          .append("\": ")
          .append(String.join(", ", names))
          .append(".\n");
    }
    b.append("Check that:\n");
    b.append("  • the label maker is switched on and connected with a data USB cable\n");
    b.append("  • DYMO Connect is not running (it can lock the printer)\n");
    b.append("  • it doesn't show up as a USB drive (some models need a mode switch first)\n");
    b.append(
        "  • if the printer is plugged into another computer, set \"Agent\" for this printer to"
            + " that computer");
    return b.toString();
  }
}
