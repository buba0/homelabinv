package dev.homelabinv.core.print;

import dev.homelabinv.core.service.Actor;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds and opens a DYMO over whichever USB route the OS gives it: HID (hid4java) or, on Windows,
 * the built-in USB printer driver ({@link UsbPrintTransport}). The LabelManager 280 on Windows only
 * has the second.
 */
public final class DymoUsb {
  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(DymoUsb.class);

  private DymoUsb() {}

  /** HID devices plus Windows USB printers. One route failing doesn't hide the other. */
  public static List<DymoDeviceFinder.HidInfo> list() {
    List<DymoDeviceFinder.HidInfo> out = new ArrayList<>();
    RuntimeException hidError = null;
    try {
      out.addAll(Hid4javaTransport.list());
    } catch (RuntimeException | LinkageError e) {
      log.warn("Can't list HID devices: {}", e.toString());
      hidError = e instanceof RuntimeException r ? r : new IllegalStateException(e);
    }
    try {
      out.addAll(UsbPrintTransport.list());
    } catch (RuntimeException | LinkageError e) {
      log.warn("Can't list USB printers: {}", e.toString());
    }
    if (out.isEmpty() && hidError != null) {
      throw hidError;
    }
    return out;
  }

  /** Opens the DYMO that {@code connection} selects ({@link DymoDeviceFinder}). */
  public static HidTransport open(String connection) {
    List<DymoDeviceFinder.HidInfo> infos = list();
    var picked = DymoDeviceFinder.pick(infos, connection);
    if (picked.isEmpty()) {
      throw new DymoNotFoundException(infos, connection, Actor.localHost());
    }
    DymoDeviceFinder.HidInfo want = picked.get();
    if (!want.knownDymo()) {
      log.warn("Trying a DYMO with an unknown product id: {}", want);
    }
    if (UsbPrintTransport.handles(want.path())) {
      log.debug("Opening DYMO as USB printer: {}", want);
      return UsbPrintTransport.open(want.path(), want.displayName());
    }
    return Hid4javaTransport.open(want.pathConnection());
  }
}
