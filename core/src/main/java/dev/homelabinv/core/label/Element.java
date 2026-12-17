package dev.homelabinv.core.label;

import java.util.List;

/** One layout element (SPEC 6.4). Coordinates in mm. */
public sealed interface Element {
  /** QR code; {@code size} is the box edge in mm. */
  record Qr(double x, double y, double size, String data, String ecc) implements Element {}

  /** 1D / 2D barcode. */
  record Barcode(double x, double y, double w, double h, String data, String symbology)
      implements Element {}

  /** Text in a box. {@code fit}: shrink, clip or wrap. */
  record Text(
      double x,
      double y,
      double w,
      double h,
      String value,
      String font,
      double sizeMm,
      String align,
      int maxLines,
      String fit,
      boolean invert,
      String ifField)
      implements Element {}

  /** A line. */
  record Line(double x1, double y1, double x2, double y2, double widthMm) implements Element {}

  /** A rectangle. */
  record Rect(double x, double y, double w, double h, double widthMm, boolean fill)
      implements Element {}

  /** An image (only {@code category_icon} so far). */
  record Image(double x, double y, double w, double h, String source) implements Element {}

  /** A group repeated along the tape (DYMO cable wraps). */
  record Repeat(List<Element> elements, double everyMm, int count) implements Element {}
}
