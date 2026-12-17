package dev.homelabinv.desktop.components;

import dev.homelabinv.core.util.Markdown;
import java.util.function.Consumer;
import javax.swing.JEditorPane;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.StyleSheet;

/**
 * Read-only Markdown (SPEC 9.1): a {@link JEditorPane} with an HTML style sheet; {@code
 * inv://item/TAG} links open the item.
 */
public final class MarkdownView extends JEditorPane {
  public MarkdownView(Consumer<String> openTag) {
    setEditable(false);
    javax.swing.ToolTipManager.sharedInstance().registerComponent(this);
    HTMLEditorKit kit = new HTMLEditorKit();
    StyleSheet ss = new StyleSheet();
    ss.addRule("body { font-family: sans-serif; font-size: 11pt; margin: 4px; }");
    ss.addRule("code { font-family: monospace; background: #eeeeee; }");
    ss.addRule("pre { font-family: monospace; background: #eeeeee; padding: 6px; }");
    ss.addRule(
        "table { border-collapse: collapse; } td, th { border: 1px solid #cccccc; padding: 2px 6px; }");
    ss.addRule("h1 { font-size: 15pt; } h2 { font-size: 13pt; } h3 { font-size: 12pt; }");
    kit.setStyleSheet(ss);
    setEditorKit(kit);
    addHyperlinkListener(
        e -> {
          if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED
              && e.getDescription() != null) {
            String d = e.getDescription();
            if (d.startsWith("inv://item/")) {
              openTag.accept(d.substring("inv://item/".length()));
            } else if (e.getURL() != null && java.awt.Desktop.isDesktopSupported()) {
              try {
                java.awt.Desktop.getDesktop().browse(e.getURL().toURI());
              } catch (Exception ex) {
                // no browser
              }
            }
          }
        });
  }

  public void setMarkdown(String md) {
    setMarkdown(md, Markdown.Mentions.NONE);
  }

  /**
   * LABEL-REASSIGN 6.1: stored note mentions link their item and show its current code; the link's
   * tooltip says "Written as HL-000123" when the code has changed since the note was saved.
   */
  public void setMarkdown(String md, Markdown.Mentions mentions) {
    setText("<html><body>" + Markdown.toHtml(md, mentions) + "</body></html>");
    setCaretPosition(0);
  }

  /** The {@code title} of the link under the mouse ("Written as HL-000123"), if any. */
  @Override
  public String getToolTipText(java.awt.event.MouseEvent e) {
    int pos = viewToModel2D(e.getPoint());
    if (pos >= 0 && getDocument() instanceof javax.swing.text.html.HTMLDocument doc) {
      javax.swing.text.Element el = doc.getCharacterElement(pos);
      Object a = el.getAttributes().getAttribute(javax.swing.text.html.HTML.Tag.A);
      if (a instanceof javax.swing.text.AttributeSet as) {
        Object title = as.getAttribute(javax.swing.text.html.HTML.Attribute.TITLE);
        if (title != null) {
          return title.toString();
        }
      }
    }
    return super.getToolTipText(e);
  }
}
