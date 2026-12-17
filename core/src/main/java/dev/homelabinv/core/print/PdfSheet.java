package dev.homelabinv.core.print;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

/**
 * The "PDF sheet" printer: A4 Avery L7651 (5 × 13 labels of 38.1 × 21.2 mm). Each label image is
 * scaled to fit its cell, keeping the aspect ratio, and centred.
 */
public final class PdfSheet {
  static final float MM = 72f / 25.4f;
  static final int COLS = 5;
  static final int ROWS = 13;
  static final float LABEL_W = 38.1f;
  static final float LABEL_H = 21.2f;
  static final float PITCH_X = 40.6f;
  static final float LEFT = 4.75f;
  static final float TOP = 10.7f;

  private PdfSheet() {}

  /** {@code skip} = cells already used on a part-used sheet. */
  public static byte[] render(List<BufferedImage> labels, int skip) {
    try (PDDocument doc = new PDDocument()) {
      PDPage page = null;
      PDPageContentStream cs = null;
      int perPage = COLS * ROWS;
      for (int n = 0; n < labels.size(); n++) {
        int cell = (n + skip) % perPage;
        if (page == null || cell == 0) {
          if (cs != null) {
            cs.close();
          }
          page = new PDPage(PDRectangle.A4);
          doc.addPage(page);
          cs = new PDPageContentStream(doc, page);
        }
        BufferedImage img = labels.get(n);
        PDImageXObject x = LosslessFactory.createFromImage(doc, img);
        float cw = LABEL_W * MM - 4;
        float ch = LABEL_H * MM - 4;
        float k = Math.min(cw / img.getWidth(), ch / img.getHeight());
        float w = img.getWidth() * k;
        float h = img.getHeight() * k;
        int col = cell % COLS;
        int row = cell / COLS;
        float cx = (LEFT + col * PITCH_X) * MM + (LABEL_W * MM - w) / 2;
        float cyTop = (TOP + row * LABEL_H) * MM + (LABEL_H * MM - h) / 2;
        cs.drawImage(x, cx, PDRectangle.A4.getHeight() - cyTop - h, w, h);
      }
      if (cs != null) {
        cs.close();
      }
      ByteArrayOutputStream bo = new ByteArrayOutputStream();
      doc.save(bo);
      return bo.toByteArray();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
