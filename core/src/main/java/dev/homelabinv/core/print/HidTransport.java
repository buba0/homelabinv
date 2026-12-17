package dev.homelabinv.core.print;

import java.io.IOException;

/** A HID device as the DYMO driver needs it (real: hid4java; tests: a fake recording bytes). */
public interface HidTransport extends AutoCloseable {
  /** Sends bytes; implementations split them into reports as needed. */
  void write(byte[] data) throws IOException;

  /** Reads one status reply (may be empty on timeout). */
  byte[] read(int timeoutMs) throws IOException;

  @Override
  void close() throws IOException;
}
