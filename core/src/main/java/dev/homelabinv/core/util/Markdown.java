package dev.homelabinv.core.util;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.Node;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

/**
 * Notes Markdown (SPEC 9.1): GFM tables and task lists, raw HTML escaped, {@code #HL-000045}
 * mentions turned into {@code inv://item/HL-000045} links. LABEL-REASSIGN 6.1: a mention stored in
 * {@code note_mentions} links the stored item by id ({@code inv://item/<uuid>}) and shows its
 * current code, with the title "Written as HL-000123" when the code has changed since.
 */
public final class Markdown {
  /** A stored mention: the item it was saved for, its code now, and the code as written. */
  public record Mention(java.util.UUID itemId, String codeNow, String codeAtSave) {}

  /** Finds the stored mention for a code as typed ({@code HL-123}); null = resolve the text. */
  @FunctionalInterface
  public interface Mentions {
    Mention lookup(String rawCode);

    Mentions NONE = raw -> null;
  }

  public static final Pattern MENTION = Pattern.compile("(?<![\\w/#])#([A-Z]{1,6}-\\d{1,12})\\b");
  private static final List<Extension> EXT =
      List.of(TablesExtension.create(), TaskListItemsExtension.create());
  private static final Parser PARSER = Parser.builder().extensions(EXT).build();
  private static final HtmlRenderer HTML =
      HtmlRenderer.builder().extensions(EXT).escapeHtml(true).build();

  private Markdown() {}

  public static String toHtml(String md) {
    return toHtml(md, Mentions.NONE);
  }

  /** As {@link #toHtml(String)}, linking stored mentions to their item (LABEL-REASSIGN 6.1). */
  public static String toHtml(String md, Mentions mentions) {
    Node doc = PARSER.parse(md == null ? "" : md);
    linkMentions(doc, mentions == null ? Mentions.NONE : mentions);
    return HTML.render(doc);
  }

  /** Replaces #TAG in text nodes with links (code spans and blocks are left alone). */
  static void linkMentions(Node doc) {
    linkMentions(doc, Mentions.NONE);
  }

  static void linkMentions(Node doc, Mentions mentions) {
    java.util.ArrayList<Text> texts = new java.util.ArrayList<>();
    doc.accept(
        new org.commonmark.node.AbstractVisitor() {
          @Override
          public void visit(Text t) {
            texts.add(t);
          }
        });
    for (Text t : texts) {
      String s = t.getLiteral();
      Matcher m = MENTION.matcher(s);
      if (!m.find()) {
        continue;
      }
      m.reset();
      int last = 0;
      Node anchor = t;
      while (m.find()) {
        if (m.start() > last) {
          Text before = new Text(s.substring(last, m.start()));
          anchor.insertAfter(before);
          anchor = before;
        }
        Mention stored = mentions.lookup(m.group(1));
        org.commonmark.node.Link link;
        if (stored != null && stored.itemId() != null && stored.codeNow() != null) {
          String title =
              stored.codeNow().equals(stored.codeAtSave())
                  ? null
                  : "Written as " + stored.codeAtSave();
          link = new org.commonmark.node.Link("inv://item/" + stored.itemId(), title);
          link.appendChild(new Text("#" + stored.codeNow()));
        } else {
          link = new org.commonmark.node.Link("inv://item/" + m.group(1), null);
          link.appendChild(new Text("#" + m.group(1)));
        }
        anchor.insertAfter(link);
        anchor = link;
        last = m.end();
      }
      if (last < s.length()) {
        anchor.insertAfter(new Text(s.substring(last)));
      }
      t.unlink();
    }
  }

  /** Asset tags mentioned in a note body. */
  public static List<String> mentions(String md) {
    java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
    Matcher m = MENTION.matcher(md == null ? "" : md);
    while (m.find()) {
      out.add(m.group(1));
    }
    return List.copyOf(out);
  }
}
