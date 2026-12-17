package dev.homelabinv.core.print;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import dev.homelabinv.core.error.PrinterException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DYMO transport for Windows when the label maker is bound to the built-in USB printer driver
 * ({@code usbprint.sys}) instead of HID. That is how the LabelManager 280 / PnP / 420P come up once
 * DYMO Connect (or Windows Update) has installed it: USB class 07 (printer), no HID interface, so
 * hid4java never sees it. labelle talks to the same bulk endpoints through libusb; here we open the
 * usbprint device interface ({@code GUID_DEVINTERFACE_USBPRINT}) and read/write raw bytes.
 *
 * <p>Devices found here are reported as {@link DymoDeviceFinder.HidInfo} whose path is the usbprint
 * device interface path (it contains {@code vid_0922&pid_...}), so the finder, Detect… and the
 * connection forms work unchanged.
 */
public final class UsbPrintTransport implements HidTransport {
  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(UsbPrintTransport.class);

  /** Write timeout: a long label is a few KB, the printer takes it in well under this. */
  static final int WRITE_TIMEOUT_MS = 15_000;

  private static final Pattern VID_PID =
      Pattern.compile("vid_([0-9a-f]{4})&pid_([0-9a-f]{4})", Pattern.CASE_INSENSITIVE);

  /** GUID_DEVINTERFACE_USBPRINT {28d78fad-5a12-11d1-ae5b-0000f803a8c2}, in memory layout. */
  private static final byte[] USBPRINT_GUID = {
    (byte) 0xad,
    (byte) 0x8f,
    (byte) 0xd7,
    0x28,
    0x12,
    0x5a,
    (byte) 0xd1,
    0x11,
    (byte) 0xae,
    0x5b,
    0x00,
    0x00,
    (byte) 0xf8,
    0x03,
    (byte) 0xa8,
    (byte) 0xc2
  };

  private static final int DIGCF_PRESENT = 0x02;
  private static final int DIGCF_DEVICEINTERFACE = 0x10;
  private static final int GENERIC_READ = 0x80000000;
  private static final int GENERIC_WRITE = 0x40000000;
  private static final int FILE_SHARE_READ_WRITE = 0x3;
  private static final int OPEN_EXISTING = 3;
  private static final int FILE_FLAG_OVERLAPPED = 0x40000000;
  private static final int ERROR_IO_PENDING = 997;
  private static final int WAIT_OBJECT_0 = 0;
  private static final Pointer INVALID_HANDLE = Pointer.createConstant(-1L);

  interface SetupApi extends StdCallLibrary {
    Pointer SetupDiGetClassDevsW(Pointer guid, Pointer enumerator, Pointer hwnd, int flags);

    boolean SetupDiEnumDeviceInterfaces(
        Pointer set, Pointer devInfo, Pointer guid, int index, Pointer ifData);

    boolean SetupDiGetDeviceInterfaceDetailW(
        Pointer set,
        Pointer ifData,
        Pointer detail,
        int size,
        IntByReference required,
        Pointer devInfo);

    boolean SetupDiDestroyDeviceInfoList(Pointer set);
  }

  interface Kernel32 extends StdCallLibrary {
    Pointer CreateFileW(
        WString path, int access, int share, Pointer sa, int disposition, int flags, Pointer tpl);

    Pointer CreateEventW(Pointer sa, boolean manualReset, boolean initial, Pointer name);

    boolean WriteFile(Pointer h, Pointer buf, int len, IntByReference written, Pointer ov);

    boolean ReadFile(Pointer h, Pointer buf, int len, IntByReference read, Pointer ov);

    int WaitForSingleObject(Pointer h, int ms);

    boolean GetOverlappedResult(Pointer h, Pointer ov, IntByReference n, boolean wait);

    boolean CancelIo(Pointer h);

    boolean CloseHandle(Pointer h);
  }

  private static final class Libs {
    static final SetupApi SETUP = Native.load("setupapi", SetupApi.class);
    static final Kernel32 K32 = Native.load("kernel32", Kernel32.class);
  }

  private final Pointer handle;
  private final Pointer event;
  private final String path;

  private UsbPrintTransport(Pointer handle, Pointer event, String path) {
    this.handle = handle;
    this.event = event;
    this.path = path;
  }

  public static boolean supported() {
    return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
  }

  /** True for paths this transport lists (a usbprint device interface). */
  public static boolean handles(String path) {
    return path != null && path.toLowerCase(Locale.ROOT).contains("{28d78fad-5a12-11d1-ae5b");
  }

  /** Every USB printer-class interface Windows knows; empty on other systems. */
  public static List<DymoDeviceFinder.HidInfo> list() {
    if (!supported()) {
      return List.of();
    }
    List<DymoDeviceFinder.HidInfo> out = new ArrayList<>();
    for (String p : devicePaths()) {
      Matcher m = VID_PID.matcher(p);
      if (!m.find()) {
        continue;
      }
      int vid = Integer.parseInt(m.group(1), 16);
      int pid = Integer.parseInt(m.group(2), 16);
      DymoDeviceFinder.HidInfo i =
          new DymoDeviceFinder.HidInfo(
              vid,
              pid,
              "USB printer",
              vid == DymoDeviceFinder.DYMO_VENDOR ? "DYMO" : "",
              p,
              // rank like a vendor-defined HID page: this is the printer channel
              0xFF00,
              0,
              -1);
      log.debug("USB printer {}", i);
      out.add(i);
    }
    return out;
  }

  private static List<String> devicePaths() {
    SetupApi s = Libs.SETUP;
    Memory guid = new Memory(16);
    guid.write(0, USBPRINT_GUID, 0, 16);
    Pointer set = s.SetupDiGetClassDevsW(guid, null, null, DIGCF_PRESENT | DIGCF_DEVICEINTERFACE);
    if (set == null || INVALID_HANDLE.equals(set)) {
      return List.of();
    }
    List<String> paths = new ArrayList<>();
    try {
      // SP_DEVICE_INTERFACE_DATA: DWORD cbSize; GUID; DWORD Flags; ULONG_PTR Reserved
      int ifSize = Native.POINTER_SIZE == 8 ? 32 : 28;
      for (int i = 0; ; i++) {
        Memory ifData = new Memory(ifSize);
        ifData.clear();
        ifData.setInt(0, ifSize);
        if (!s.SetupDiEnumDeviceInterfaces(set, null, guid, i, ifData)) {
          break;
        }
        IntByReference req = new IntByReference();
        s.SetupDiGetDeviceInterfaceDetailW(set, ifData, null, 0, req, null);
        if (req.getValue() <= 4) {
          continue;
        }
        Memory detail = new Memory(req.getValue() + 2L);
        detail.clear();
        // SP_DEVICE_INTERFACE_DETAIL_DATA_W.cbSize: 8 on 64-bit, 6 on 32-bit
        detail.setInt(0, Native.POINTER_SIZE == 8 ? 8 : 6);
        if (s.SetupDiGetDeviceInterfaceDetailW(set, ifData, detail, req.getValue(), req, null)) {
          paths.add(detail.getWideString(4));
        }
      }
    } finally {
      s.SetupDiDestroyDeviceInfoList(set);
    }
    return paths;
  }

  /** Opens the usbprint device at {@code path} (from {@link #list()}). */
  public static UsbPrintTransport open(String path, String displayName) {
    Kernel32 k = Libs.K32;
    Pointer h =
        k.CreateFileW(
            new WString(path),
            GENERIC_READ | GENERIC_WRITE,
            FILE_SHARE_READ_WRITE,
            null,
            OPEN_EXISTING,
            FILE_FLAG_OVERLAPPED,
            null);
    if (h == null || INVALID_HANDLE.equals(h)) {
      int err = Native.getLastError();
      throw new PrinterException(
          displayName
              + " found but it can't be opened (Windows error "
              + err
              + "). Close DYMO Connect if it is printing, or unplug and replug the label maker.");
    }
    Pointer ev = k.CreateEventW(null, true, false, null);
    if (ev == null) {
      k.CloseHandle(h);
      throw new PrinterException(
          "Can't create an I/O event (Windows error " + Native.getLastError() + ")");
    }
    return new UsbPrintTransport(h, ev, path);
  }

  /** OVERLAPPED: Internal, InternalHigh (ULONG_PTR), Offset, OffsetHigh (DWORD), hEvent. */
  private Memory overlapped() {
    int p = Native.POINTER_SIZE;
    Memory ov = new Memory(2L * p + 8 + p);
    ov.clear();
    ov.setPointer(2L * p + 8, event);
    return ov;
  }

  @Override
  public void write(byte[] data) throws IOException {
    if (data.length == 0) {
      return;
    }
    Memory buf = new Memory(data.length);
    buf.write(0, data, 0, data.length);
    int n = transfer(true, buf, data.length, WRITE_TIMEOUT_MS);
    if (n < 0) {
      throw new IOException("USB write to the DYMO timed out (" + path + ")");
    }
    if (n != data.length) {
      throw new IOException("USB write to the DYMO sent " + n + " of " + data.length + " bytes");
    }
  }

  @Override
  public byte[] read(int timeoutMs) throws IOException {
    Memory buf = new Memory(64);
    int n = transfer(false, buf, 64, timeoutMs);
    return n <= 0 ? new byte[0] : buf.getByteArray(0, n);
  }

  /** One overlapped transfer; the byte count, or -1 on timeout (the I/O is cancelled). */
  private int transfer(boolean write, Memory buf, int len, int timeoutMs) throws IOException {
    Kernel32 k = Libs.K32;
    Memory ov = overlapped();
    IntByReference n = new IntByReference();
    boolean done =
        write ? k.WriteFile(handle, buf, len, n, ov) : k.ReadFile(handle, buf, len, n, ov);
    if (!done) {
      int err = Native.getLastError();
      if (err != ERROR_IO_PENDING) {
        throw new IOException(
            "USB "
                + (write ? "write to" : "read from")
                + " the DYMO failed (Windows error "
                + err
                + ")");
      }
      if (k.WaitForSingleObject(event, timeoutMs) != WAIT_OBJECT_0) {
        k.CancelIo(handle);
        // wait for the cancel to finish so the buffers can be freed safely
        k.GetOverlappedResult(handle, ov, n, true);
        return -1;
      }
    }
    if (!k.GetOverlappedResult(handle, ov, n, true)) {
      int err = Native.getLastError();
      throw new IOException(
          "USB "
              + (write ? "write to" : "read from")
              + " the DYMO failed (Windows error "
              + err
              + ")");
    }
    return n.getValue();
  }

  @Override
  public void close() {
    Libs.K32.CloseHandle(handle);
    Libs.K32.CloseHandle(event);
  }
}
