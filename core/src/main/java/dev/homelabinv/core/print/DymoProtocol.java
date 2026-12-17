package dev.homelabinv.core.print;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * DYMO LabelManager PnP / 280 / 420P protocol (SPEC 6.3), ported from labelle 1.5.0 ({@code
 * labelle/lib/devices/dymo_labeler.py}, PyPI release 1.5.0; the golden byte streams in
 * src/test/resources/golden/dymo-*.bin come from that code via tools/gen_dymo_golden.py).
 *
 * <p>A label is sent column by column: each column is one vertical line of dots across the tape (8
 * bytes for 12 mm), prefixed by SYN. Before the columns: tape colour; bytes-per-line is sent
 * whenever it changes. Every 64 lines the host asks for the status first (labelle's "synwait"), and
 * labels longer than 200 lines are split like labelle does.
 */
public final class DymoProtocol {
  static final int ESC = 0x1b;
  static final int SYN = 0x16;

  /** ESC A: status request. */
  static final int CMD_STATUS = 'A';

  /** ESC B n: dot tab (bias), unused by labelle's print path. */
  static final int CMD_DOT_TAB = 'B';

  /** ESC C n: tape colour (labelle always sends 0). */
  static final int CMD_TAPE_COLOR = 'C';

  /** ESC D n: bytes per following line. */
  static final int CMD_BYTES_PER_LINE = 'D';

  /** ESC E: cut. */
  static final int CMD_CUT = 'E';

  static final int SYNWAIT = 64;
  static final int MAX_LINES = 200;

  private DymoProtocol() {}

  /** Bytes per line for a tape width: labelle's {@code int(8 * tape_mm / 12)}. */
  public static int bytesPerLine(int tapeMm) {
    return 8 * tapeMm / 12;
  }

  /**
   * The columns of a 1-bit image (black = burn), first column = left edge of the label. Each column
   * is ceil(height / 8) bytes, MSB = top dot (labelle rotates 270° and takes rows).
   */
  public static List<byte[]> columns(BufferedImage img) {
    int h = img.getHeight();
    int bytes = (h + 7) / 8;
    List<byte[]> out = new ArrayList<>(img.getWidth());
    for (int x = 0; x < img.getWidth(); x++) {
      byte[] col = new byte[bytes];
      // ROTATE_270 maps the image's bottom row to the first bit of each output row
      for (int i = 0; i < h; i++) {
        int y = h - 1 - i;
        if ((img.getRGB(x, y) & 0xFFFFFF) == 0) {
          col[i / 8] |= (byte) (0x80 >> (i % 8));
        }
      }
      out.add(col);
    }
    return out;
  }

  /**
   * Distance from the print head to the cutter (labelle's {@code
   * LABELER_DISTANCE_BETWEEN_PRINT_HEAD_AND_CUTTER_MM}). The printer cuts as soon as the data ends,
   * so the last 8.1 mm of a label would still be behind the blade and end up on the next label; and
   * every label starts with 8.1 mm of blank tape that was between the head and the blade.
   */
  public static final double HEAD_TO_CUTTER_MM = 8.1;

  /** {@link #HEAD_TO_CUTTER_MM} in columns at {@code dpi}. */
  public static int cutterColumns(int dpi) {
    return (int) Math.round(HEAD_TO_CUTTER_MM * dpi / 25.4);
  }

  /**
   * Fits label columns to the head-to-cutter gap so the cut piece looks like the rendered label:
   * drops up to {@code cutter} leading blank columns (the printer adds that blank by itself) and
   * feeds {@code cutter} blank columns at the end so the cut lands after the content. With {@code
   * symmetric} (auto-length labels) the right margin is made at least as wide as the left one,
   * which is never narrower than the gap.
   */
  public static List<byte[]> fitToCutter(List<byte[]> cols, int cutter, boolean symmetric) {
    if (cols.isEmpty()) {
      return cols;
    }
    int bytes = cols.get(0).length;
    int lead = 0;
    while (lead < cols.size() && blank(cols.get(lead))) {
      lead++;
    }
    if (lead == cols.size()) {
      List<byte[]> out = new ArrayList<>(cols);
      for (int i = 0; i < cutter; i++) {
        out.add(new byte[bytes]);
      }
      return out;
    }
    int trail = 0;
    while (blank(cols.get(cols.size() - 1 - trail))) {
      trail++;
    }
    int drop = Math.min(lead, cutter);
    int left = lead - drop + cutter; // blank on the cut piece before the content
    int right = symmetric ? Math.max(trail, left) : trail;
    List<byte[]> out = new ArrayList<>(cols.subList(drop, cols.size()));
    for (int i = 0; i < right - trail + cutter; i++) {
      out.add(new byte[bytes]);
    }
    return out;
  }

  private static boolean blank(byte[] col) {
    for (byte b : col) {
      if (b != 0) {
        return false;
      }
    }
    return true;
  }

  /** Sends a label through the transport exactly as labelle does; returns the last status. */
  public static byte[] print(HidTransport t, List<byte[]> lines) throws IOException {
    List<byte[]> rest = new ArrayList<>(lines);
    // labelle keeps the bytes-per-line state across the split parts of one label
    int[] bpl = {-1};
    while (rest.size() > MAX_LINES + 1) {
      rawPrint(t, rest.subList(0, MAX_LINES), bpl);
      rest = new ArrayList<>(rest.subList(MAX_LINES, rest.size()));
    }
    return rawPrint(t, rest, bpl);
  }

  private static byte[] rawPrint(HidTransport t, List<byte[]> lines, int[] state)
      throws IOException {
    ByteArrayOutputStream cmd = new ByteArrayOutputStream();
    cmd.write(ESC);
    cmd.write(CMD_TAPE_COLOR);
    cmd.write(0);
    for (byte[] line : lines) {
      if (line.length != state[0]) {
        cmd.write(ESC);
        cmd.write(CMD_BYTES_PER_LINE);
        cmd.write(line.length);
        state[0] = line.length;
      }
      cmd.write(SYN);
      cmd.write(line);
    }
    // labelle: _status_request() appends ESC A, then _get_status() appends another and sends
    cmd.write(ESC);
    cmd.write(CMD_STATUS);
    cmd.write(ESC);
    cmd.write(CMD_STATUS);
    send(t, cmd.toByteArray());
    return t.read(2000);
  }

  /**
   * labelle's {@code _send_command} with synwait: a status request before each chunk of ≤ 64 SYN.
   */
  static void send(HidTransport t, byte[] cmd) throws IOException {
    int pos = 0;
    while (pos < cmd.length) {
      t.write(new byte[] {ESC, CMD_STATUS});
      t.read(2000);
      int syn = 0;
      int end = pos - 1;
      while (syn < SYNWAIT) {
        int next = indexOf(cmd, SYN, end + 1);
        if (next < 0) {
          end = cmd.length;
          break;
        }
        end = next;
        syn++;
      }
      // labelle sends up to (not including) the SYN that would start chunk 65
      int stop = syn < SYNWAIT ? cmd.length : end;
      if (stop <= pos) {
        stop = cmd.length;
      }
      byte[] chunk = java.util.Arrays.copyOfRange(cmd, pos, stop);
      t.write(chunk);
      pos = stop;
    }
  }

  private static int indexOf(byte[] a, int v, int from) {
    for (int i = Math.max(0, from); i < a.length; i++) {
      if ((a[i] & 0xFF) == v) {
        return i;
      }
    }
    return -1;
  }

  /**
   * Interprets the status byte: true when the printer reports no tape (bit 0x04, per labelle docs).
   */
  public static boolean noTape(byte[] status) {
    return status != null && status.length > 0 && (status[0] & 0x04) != 0;
  }
}
