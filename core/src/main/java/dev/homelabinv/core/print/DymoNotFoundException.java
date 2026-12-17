package dev.homelabinv.core.print;

import dev.homelabinv.core.error.PrinterException;
import java.util.List;

/** No DYMO matched the printer's connection (FIXES B-01); carries what the OS listed. */
public final class DymoNotFoundException extends PrinterException {
  private static final long serialVersionUID = 1L;
  private final transient List<DymoDeviceFinder.HidInfo> devices;
  private final String connection;

  public DymoNotFoundException(
      List<DymoDeviceFinder.HidInfo> devices, String connection, String machine) {
    super(DymoDeviceFinder.explain(devices, connection, machine));
    this.devices = List.copyOf(devices);
    this.connection = connection;
  }

  public List<DymoDeviceFinder.HidInfo> devices() {
    return devices;
  }

  public String connection() {
    return connection;
  }
}
