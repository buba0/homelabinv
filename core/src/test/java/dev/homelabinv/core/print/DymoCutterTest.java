package dev.homelabinv.core.print;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The head-to-cutter gap: label tails must not end up on the next label. */
class DymoCutterTest {
  /** {@code lead} blank columns, {@code ink} black ones, {@code trail} blank ones. */
  static List<byte[]> label(int lead, int ink, int trail) {
    List<byte[]> cols = new ArrayList<>();
    for (int i = 0; i < lead; i++) {
      cols.add(new byte[8]);
    }
    for (int i = 0; i < ink; i++) {
      cols.add(new byte[] {(byte) 0xff, 0, 0, 0, 0, 0, 0, 0});
    }
    for (int i = 0; i < trail; i++) {
      cols.add(new byte[8]);
    }
    return cols;
  }

  static int leadingBlank(List<byte[]> cols) {
    int n = 0;
    while (n < cols.size() && cols.get(n)[0] == 0) {
      n++;
    }
    return n;
  }

  static int trailingBlank(List<byte[]> cols) {
    int n = 0;
    while (n < cols.size() && cols.get(cols.size() - 1 - n)[0] == 0) {
      n++;
    }
    return n;
  }

  @Test
  void cutterIs57ColumnsAt180Dpi() {
    assertThat(DymoProtocol.cutterColumns(180)).isEqualTo(57);
  }

  @Test
  void feedsTheGapAfterTheContent() {
    List<byte[]> out = DymoProtocol.fitToCutter(label(0, 100, 14), 57, false);
    assertThat(trailingBlank(out)).isEqualTo(14 + 57);
    assertThat(leadingBlank(out)).isZero();
  }

  @Test
  void dropsLeadingBlankThePrinterAddsAnyway() {
    // 90 blank columns designed on the left: the printer gives 57, so send only 33
    List<byte[]> out = DymoProtocol.fitToCutter(label(90, 100, 10), 57, false);
    assertThat(leadingBlank(out)).isEqualTo(33);
    assertThat(trailingBlank(out)).isEqualTo(10 + 57);
  }

  @Test
  void autoLengthGetsMatchingMargins() {
    // 14 columns designed on the left become 57 on tape: the right side gets 57 too
    List<byte[]> out = DymoProtocol.fitToCutter(label(14, 100, 14), 57, true);
    assertThat(leadingBlank(out)).isZero();
    assertThat(trailingBlank(out)).isEqualTo(57 + 57);
  }

  @Test
  void blankLabelStillFeedsPastTheCutter() {
    List<byte[]> out = DymoProtocol.fitToCutter(label(20, 0, 0), 57, true);
    assertThat(out).hasSize(20 + 57);
  }
}
