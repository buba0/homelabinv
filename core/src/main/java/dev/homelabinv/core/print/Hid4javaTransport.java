package dev.homelabinv.core.print;

import dev.homelabinv.core.error.PrinterException;
import dev.homelabinv.core.service.Actor;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.hid4java.HidDevice;
import org.hid4java.HidManager;
import org.hid4java.HidServices;

/**
 * The real DYMO transport over hid4java (SPEC 6.3). {@code connection}: {@code hid:auto}, {@code
 * hid:0922:<pid>} or {@code hid:path:<path>}, matched by {@link DymoDeviceFinder}. Writes are split
 * into 64-byte reports.
 */
public final class Hid4javaTransport implements HidTransport {
  public static final int DYMO_VENDOR = DymoDeviceFinder.DYMO_VENDOR;
  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(Hid4javaTransport.class);
  static final int REPORT = 64;

  private final HidServices services;
  private final HidDevice dev;

  private Hid4javaTransport(HidServices services, HidDevice dev) {
    this.services = services;
    this.dev = dev;
  }

  /** Every attached HID interface; each is logged at DEBUG (FIXES B-01). */
  public static List<DymoDeviceFinder.HidInfo> list() {
    HidServices s = HidManager.getHidServices();
    try {
      return describe(s.getAttachedHidDevices());
    } finally {
      s.shutdown();
    }
  }

  static List<DymoDeviceFinder.HidInfo> describe(List<HidDevice> devices) {
    List<DymoDeviceFinder.HidInfo> out = new ArrayList<>();
    for (HidDevice d : devices) {
      DymoDeviceFinder.HidInfo i =
          new DymoDeviceFinder.HidInfo(
              d.getVendorId(),
              d.getProductId(),
              d.getProduct(),
              d.getManufacturer(),
              d.getPath(),
              d.getUsagePage() & 0xffff,
              d.getUsage() & 0xffff,
              d.getInterfaceNumber());
      log.debug("HID device {}", i);
      out.add(i);
    }
    return out;
  }

  /** Opens the DYMO that {@code connection} selects ({@link DymoDeviceFinder}). */
  public static Hid4javaTransport open(String connection) {
    HidServices s = HidManager.getHidServices();
    List<HidDevice> devices = s.getAttachedHidDevices();
    List<DymoDeviceFinder.HidInfo> infos = describe(devices);
    var picked = DymoDeviceFinder.pick(infos, connection);
    if (picked.isEmpty()) {
      s.shutdown();
      throw new DymoNotFoundException(infos, connection, Actor.localHost());
    }
    DymoDeviceFinder.HidInfo want = picked.get();
    if (!want.knownDymo()) {
      log.warn("Trying a DYMO with an unknown product id: {}", want);
    }
    for (HidDevice d : devices) {
      if (want.path() != null
          ? want.path().equals(d.getPath())
          : d.getVendorId() == want.vendorId() && d.getProductId() == want.productId()) {
        if (!d.open()) {
          s.shutdown();
          throw new PrinterException(
              want.displayName()
                  + " found but it can't be opened. Close DYMO Connect if it is running; on Linux"
                  + " install the udev rule and replug it.");
        }
        return new Hid4javaTransport(s, d);
      }
    }
    s.shutdown();
    throw new DymoNotFoundException(infos, connection, Actor.localHost());
  }

  @Override
  public void write(byte[] data) throws IOException {
    for (int pos = 0; pos < data.length; pos += REPORT) {
      byte[] chunk = java.util.Arrays.copyOfRange(data, pos, Math.min(data.length, pos + REPORT));
      if (dev.write(chunk, chunk.length, (byte) 0) < 0) {
        throw new IOException("HID write failed: " + dev.getLastErrorMessage());
      }
    }
  }

  @Override
  public byte[] read(int timeoutMs) throws IOException {
    byte[] buf = new byte[REPORT];
    int n = dev.read(buf, timeoutMs);
    if (n < 0) {
      throw new IOException("HID read failed: " + dev.getLastErrorMessage());
    }
    return java.util.Arrays.copyOf(buf, n);
  }

  @Override
  public void close() {
    dev.close();
    services.shutdown();
  }
}
