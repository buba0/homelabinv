package dev.homelabinv.core.label;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.datamatrix.DataMatrixWriter;
import com.google.zxing.oned.Code128Writer;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.util.Map;

/** ZXing matrices for QR (ECC M, alphanumeric for tags and codes), Code128 and DataMatrix. */
public final class Codes {
  private Codes() {}

  /** The bare QR module matrix, no quiet zone (the label is white around it anyway). */
  public static BitMatrix qr(String data, String ecc) {
    try {
      ErrorCorrectionLevel level =
          switch (ecc == null ? "M" : ecc.toUpperCase(java.util.Locale.ROOT)) {
            case "L" -> ErrorCorrectionLevel.L;
            case "Q" -> ErrorCorrectionLevel.Q;
            case "H" -> ErrorCorrectionLevel.H;
            default -> ErrorCorrectionLevel.M;
          };
      // width/height 0 → one pixel per module
      return new QRCodeWriter()
          .encode(
              data,
              BarcodeFormat.QR_CODE,
              0,
              0,
              Map.of(EncodeHintType.ERROR_CORRECTION, level, EncodeHintType.MARGIN, 0));
    } catch (WriterException e) {
      throw new IllegalArgumentException(
          "Can't make a QR code for '" + data + "': " + e.getMessage(), e);
    }
  }

  /** Whole-dot module size that fits {@code boxDots} (SPEC 6.4 magnification), at least 1. */
  public static int moduleDots(int modules, int boxDots) {
    return Math.max(1, boxDots / modules);
  }

  /** Code128 modules (1 px per module), no quiet zone. */
  public static BitMatrix code128(String data) {
    return new Code128Writer()
        .encode(data, BarcodeFormat.CODE_128, 0, 1, Map.of(EncodeHintType.MARGIN, 0));
  }

  public static BitMatrix dataMatrix(String data) {
    return new DataMatrixWriter().encode(data, BarcodeFormat.DATA_MATRIX, 0, 0);
  }
}
