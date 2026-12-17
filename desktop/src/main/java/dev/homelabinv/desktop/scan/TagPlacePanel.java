package dev.homelabinv.desktop.scan;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.scan.TagPlaceScan;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.util.Background;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.Timer;
import net.miginfocom.swing.MigLayout;

/**
 * Tag &amp; Place mode (PENDING-LABELS.md 6.2): the current place shown big, a U field for racks,
 * an optional sticky category, a one-line note for 3 seconds after each label, and the log. It
 * never creates items. Scans arrive through {@link #handle}.
 */
public final class TagPlacePanel extends JPanel {
  private static final long serialVersionUID = 1L;

  /** What the panel asks of its window. */
  public interface Hooks {
    /** "HL-000400 is an item. Move it here?" → true moves it. */
    boolean askMove(Item item, Location here);

    /** Stop: "14 labels tagged in 3 places", with Fill Them Now for {@code tagged}. */
    void stopped(String summary, List<String> tagged);
  }

  private final transient AppContext ctx;
  private final transient TagPlaceScan session;
  private final transient Hooks hooks;
  private final JLabel place = new JLabel("Scan a location");
  private final JTextField rackU = new JTextField(3);
  private final JComboBox<String> face = new JComboBox<>(new String[] {"front", "rear", "both"});
  private final JComboBox<Object> category = new JComboBox<>();
  private final JLabel message = new JLabel(" ");
  private final JTextField note = new JTextField(30);
  private final JLabel noteFor = new JLabel();
  private final JPanel log = new JPanel(new MigLayout("insets 0, gap 2, wrap 1", "[grow,fill]"));
  private final Timer noteTimer;
  private transient String noteCode;
  private boolean noteTyped;
  private boolean updating;
  private boolean stopped;

  public TagPlacePanel(AppContext ctx, TagPlaceScan session, Hooks hooks) {
    super(new MigLayout("insets 6 8 6 8, gap 6, wrap 1, hidemode 3", "[grow,fill]"));
    this.ctx = ctx;
    this.session = session;
    this.hooks = hooks;
    setName("tagPlacePanel");
    setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Color.GRAY));
    JPanel top = new JPanel(new MigLayout("insets 0, gap 6", "[][][][][][]push[]"));
    top.setOpaque(false);
    JLabel title = new JLabel("Tag & Place");
    title.setFont(title.getFont().deriveFont(Font.BOLD));
    top.add(title);
    place.setName("tagPlacePlace");
    place.setFont(place.getFont().deriveFont(Font.BOLD, place.getFont().getSize2D() * 1.8f));
    top.add(place, "gapleft 12");
    rackU.setName("tagPlaceU");
    rackU.putClientProperty("JTextField.placeholderText", "U");
    rackU.setToolTipText("Rack U for the next label (cleared after each label)");
    face.setName("tagPlaceFace");
    top.add(rackU);
    top.add(face);
    category.setName("tagPlaceCategory");
    category.setRenderer(
        new javax.swing.DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public Component getListCellRendererComponent(
              javax.swing.JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            setText(v instanceof Category c ? c.name() : v == null ? " " : v.toString());
            return this;
          }
        });
    category.addActionListener(
        e -> {
          if (!updating) {
            session.category(category.getSelectedItem() instanceof Category c ? c.id() : null);
          }
        });
    top.add(new JLabel("Category"), "gapleft 12");
    top.add(category, "wmin 120");
    // 6.2 "Add Photo" needs a webcam; the JDK has no camera API, so it stays hidden (DECISIONS)
    JButton stop = new JButton("Stop");
    stop.setName("tagPlaceStop");
    stop.setToolTipText("Stop Tag & Place (Esc)");
    stop.addActionListener(e -> stop());
    top.add(stop);
    add(top);
    JPanel noteRow = new JPanel(new MigLayout("insets 0, gap 6", "[][grow,fill]"));
    noteRow.setOpaque(false);
    noteRow.setName("tagPlaceNoteRow");
    noteFor.setName("tagPlaceNoteFor");
    note.setName("tagPlaceNote");
    note.putClientProperty("JTextField.placeholderText", "Note, e.g. Dell box, left");
    noteRow.add(noteFor);
    noteRow.add(note);
    noteRow.setVisible(false);
    add(noteRow);
    message.setName("tagPlaceMessage");
    add(message);
    log.setName("tagPlaceLog");
    JScrollPane sp = new JScrollPane(log);
    sp.setPreferredSize(new java.awt.Dimension(600, 140));
    add(sp);
    noteTimer =
        new Timer(
            3000,
            e -> {
              if (!noteTyped) {
                saveNote();
              }
            });
    noteTimer.setRepeats(false);
    note.getDocument()
        .addDocumentListener(
            new javax.swing.event.DocumentListener() {
              @Override
              public void insertUpdate(javax.swing.event.DocumentEvent e) {
                noteTyped = true;
              }

              @Override
              public void removeUpdate(javax.swing.event.DocumentEvent e) {
                noteTyped = true;
              }

              @Override
              public void changedUpdate(javax.swing.event.DocumentEvent e) {}
            });
    note.addActionListener(e -> saveNote());
    rackU.setVisible(false);
    face.setVisible(false);
    loadCategories();
  }

  private void loadCategories() {
    Background.run(
        () -> new CategoryService(ctx.db()).list(),
        list -> {
          updating = true;
          try {
            category.addItem("(none)");
            list.forEach(category::addItem);
          } finally {
            updating = false;
          }
        },
        e -> {});
  }

  /** One scan. A new scan saves the open note first (6.2). */
  public void handle(String raw) {
    if (stopped) {
      return;
    }
    saveNote();
    Integer u = null;
    try {
      u = rackU.getText().isBlank() ? null : Integer.valueOf(rackU.getText().trim());
    } catch (NumberFormatException e) {
      say(false, "U: a number");
      return;
    }
    session.rackU(u);
    session.face((String) face.getSelectedItem());
    Background.run(
        () -> session.scan(raw),
        o -> {
          switch (o.kind()) {
            case PLACE -> {
              Beeper.ok();
              Location l = session.place();
              place.setText(l.code() + "  " + l.name());
              rackU.setVisible(l.isRack());
              face.setVisible(l.isRack());
              rackU.setText("");
              say(true, o.message());
            }
            case TAGGED -> {
              Beeper.ok();
              rackU.setText("");
              say(true, o.message());
              addLog(o.message(), true);
              openNote(o.code());
            }
            case ITEM -> {
              if (!o.ok()) {
                Beeper.error();
                say(false, o.message());
                return;
              }
              Beeper.ok();
              Location here = session.place();
              if (hooks.askMove(o.item(), here)) {
                Background.run(
                    () -> session.moveHere(o.item()),
                    i -> {
                      String m = i.assetTag() + " moved to " + here.code();
                      say(true, m);
                      addLog(m, true);
                    },
                    e -> say(false, e.getMessage()));
              } else {
                say(true, o.item().assetTag() + " left where it is");
              }
            }
            case ERROR -> {
              Beeper.error();
              say(false, o.message());
              addLog(o.message(), false);
            }
          }
          revalidate();
        },
        e -> {
          Beeper.error();
          say(false, e.getMessage());
        });
  }

  /** The one-line note field, focused for 3 s; typing keeps it open. */
  private void openNote(String code) {
    noteCode = code;
    noteTyped = false;
    note.setText("");
    noteFor.setText("Note for " + code + ":");
    note.getParent().setVisible(true);
    note.requestFocusInWindow();
    noteTimer.restart();
    revalidate();
  }

  /** Saves the note (if any) and closes the field. */
  void saveNote() {
    noteTimer.stop();
    String code = noteCode;
    String text = note.getText();
    noteCode = null;
    note.getParent().setVisible(false);
    revalidate();
    if (code == null || text.isBlank()) {
      return;
    }
    Background.run(
        () -> {
          session.note(code, text);
          return code;
        },
        c -> addLog(c + " note: " + text.strip(), true),
        e -> say(false, e.getMessage()));
  }

  private void addLog(String text, boolean ok) {
    JLabel l = new JLabel(text);
    l.setName("tagPlaceLogRow");
    if (!ok) {
      l.setForeground(new Color(0xb91c1c));
    }
    log.add(l, 0);
    log.revalidate();
    log.repaint();
  }

  private void say(boolean ok, String text) {
    message.setText(text);
    message.setForeground(
        ok ? javax.swing.UIManager.getColor("Label.foreground") : new Color(0xb91c1c));
  }

  /** Stop (Esc): the summary with Fill Them Now. Called once. */
  public void stop() {
    if (stopped) {
      return;
    }
    saveNote();
    stopped = true;
    hooks.stopped(session.summary(), session.tagged());
  }

  public TagPlaceScan session() {
    return session;
  }

  String messageText() {
    return message.getText();
  }

  List<String> logRows() {
    List<String> out = new ArrayList<>();
    for (Component c : log.getComponents()) {
      if (c instanceof JLabel l) {
        out.add(l.getText());
      }
    }
    return out;
  }
}
