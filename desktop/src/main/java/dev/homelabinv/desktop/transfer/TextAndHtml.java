package dev.homelabinv.desktop.transfer;

import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Plain text and HTML of the same content (SPEC-MENUS 6.1), plus optionally item ids in a JVM-local
 * flavor that never leaves the app (6.3). The receiving application picks a format.
 */
public class TextAndHtml implements Transferable {
  private static final DataFlavor HTML;

  static {
    try {
      HTML = new DataFlavor("text/html;class=java.lang.String");
    } catch (ClassNotFoundException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private final String text;
  private final String html;

  public TextAndHtml(String text, String html) {
    this.text = text;
    this.html = html;
  }

  /** Header line + rows, tab-separated and as a {@code <table>}. */
  public static TextAndHtml table(List<String> header, List<List<String>> rows) {
    StringBuilder t = new StringBuilder(String.join("\t", clean(header))).append('\n');
    StringBuilder h = new StringBuilder("<table><tr>");
    for (String c : header) {
      h.append("<th>").append(esc(c)).append("</th>");
    }
    h.append("</tr>");
    for (List<String> row : rows) {
      t.append(String.join("\t", clean(row))).append('\n');
      h.append("<tr>");
      for (String c : row) {
        h.append("<td>").append(esc(c)).append("</td>");
      }
      h.append("</tr>");
    }
    h.append("</table>");
    return new TextAndHtml(t.toString(), h.toString());
  }

  private static List<String> clean(List<String> cells) {
    List<String> out = new ArrayList<>();
    for (String c : cells) {
      out.add(c == null ? "" : c.replace('\t', ' ').replace('\n', ' ').replace('\r', ' '));
    }
    return out;
  }

  static String esc(String s) {
    return s == null
        ? ""
        : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
  }

  public String text() {
    return text;
  }

  public String html() {
    return html;
  }

  protected List<DataFlavor> extraFlavors() {
    return List.of();
  }

  protected Object extraData(DataFlavor f) {
    return null;
  }

  @Override
  public DataFlavor[] getTransferDataFlavors() {
    List<DataFlavor> out = new ArrayList<>(extraFlavors());
    if (html != null) {
      out.add(HTML);
    }
    out.add(DataFlavor.stringFlavor);
    out.add(DataFlavor.getTextPlainUnicodeFlavor());
    return out.toArray(DataFlavor[]::new);
  }

  @Override
  public boolean isDataFlavorSupported(DataFlavor f) {
    for (DataFlavor d : getTransferDataFlavors()) {
      if (d.equals(f)) {
        return true;
      }
    }
    return false;
  }

  @Override
  public Object getTransferData(DataFlavor f) throws UnsupportedFlavorException {
    if (extraFlavors().contains(f)) {
      return extraData(f);
    }
    if (html != null && f.equals(HTML)) {
      return html;
    }
    if (f.equals(DataFlavor.stringFlavor)) {
      return text;
    }
    if (f.equals(DataFlavor.getTextPlainUnicodeFlavor())) {
      if (f.getRepresentationClass() == java.io.InputStream.class) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_16));
      }
      return new StringReader(text);
    }
    throw new UnsupportedFlavorException(f);
  }
}
