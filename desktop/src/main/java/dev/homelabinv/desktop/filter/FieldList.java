package dev.homelabinv.desktop.filter;

import dev.homelabinv.core.filter.Field;
import dev.homelabinv.core.filter.FieldRegistry;
import java.awt.Component;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.miginfocom.swing.MigLayout;

/**
 * The searchable field list (FILTERS.md 2.2): fields grouped as in section 3, typing narrows it
 * ("warr" → Warranty end…), Enter or double-click picks, ★ pins a field as a quick chip (2.4).
 */
public final class FieldList extends JPanel {
  private static final long serialVersionUID = 1L;

  private final transient FieldRegistry registry;
  private final transient Predicate<String> pinned;
  private final transient Consumer<Field> togglePin;
  private final JTextField search = new JTextField(18);
  private final DefaultListModel<Object> model = new DefaultListModel<>();
  private final JList<Object> list = new JList<>(model);
  private transient Consumer<Field> onPick = f -> {};

  /** A group header row. */
  private record Header(String name) {}

  public FieldList(FieldRegistry registry, Predicate<String> pinned, Consumer<Field> togglePin) {
    super(new MigLayout("insets 0, wrap 1, gap 4", "[grow,fill]", "[][grow,fill][]"));
    this.registry = registry;
    this.pinned = pinned;
    this.togglePin = togglePin;
    setOpaque(false);
    search.setName("fieldSearch");
    search.putClientProperty("JTextField.placeholderText", "Find a field…");
    list.setName("fieldList");
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setVisibleRowCount(14);
    list.setCellRenderer(
        new DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            if (v instanceof Header h) {
              JLabel g = new JLabel(h.name().toUpperCase(Locale.ROOT));
              g.setFont(g.getFont().deriveFont(java.awt.Font.BOLD, g.getFont().getSize2D() - 1f));
              g.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
              g.setBorder(javax.swing.BorderFactory.createEmptyBorder(6, 4, 2, 4));
              return g;
            }
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof Field fl) {
              setText(
                  (FieldList.this.pinned.test(fl.key()) ? "★ " : "    ")
                      + fl.label()
                      + "   "
                      + fl.shortName()
                      + ":");
            }
            return this;
          }
        });
    add(search);
    add(new JScrollPane(list), "h 160:260");
    JButton pin = new JButton("★ Quick chip");
    pin.setName("pinField");
    pin.setToolTipText("Show or hide the selected field as a quick chip above the list");
    pin.addActionListener(
        e -> {
          if (list.getSelectedValue() instanceof Field f) {
            togglePin.accept(f);
            list.repaint();
          }
        });
    add(pin, "growx 0, split 2");
    JLabel hint = new JLabel("Enter picks the field");
    hint.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
    add(hint);
    search
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                fill();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                fill();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {}
            });
    search.addKeyListener(
        new KeyAdapter() {
          @Override
          public void keyPressed(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.VK_DOWN) {
              move(1);
              e.consume();
            } else if (e.getKeyCode() == KeyEvent.VK_UP) {
              move(-1);
              e.consume();
            } else if (e.getKeyCode() == KeyEvent.VK_ENTER) {
              pickSelected();
              e.consume();
            }
          }
        });
    list.addKeyListener(
        new KeyAdapter() {
          @Override
          public void keyPressed(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.VK_ENTER) {
              pickSelected();
              e.consume();
            }
          }
        });
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() == 2) {
              pickSelected();
            }
          }
        });
    list.addListSelectionListener(
        e -> {
          if (list.getSelectedValue() instanceof Header) {
            int i = list.getSelectedIndex();
            if (i + 1 < model.size()) {
              list.setSelectedIndex(i + 1);
            }
          }
        });
    fill();
  }

  public void onPick(Consumer<Field> c) {
    onPick = c;
  }

  public JTextField searchField() {
    return search;
  }

  public JList<Object> fieldsList() {
    return list;
  }

  /** The fields shown now (tests). */
  public List<Field> shown() {
    java.util.List<Field> out = new java.util.ArrayList<>();
    for (int i = 0; i < model.size(); i++) {
      if (model.get(i) instanceof Field f) {
        out.add(f);
      }
    }
    return out;
  }

  private void fill() {
    String q = search.getText().trim().toLowerCase(Locale.ROOT);
    model.clear();
    for (Map.Entry<String, List<Field>> g : registry.grouped().entrySet()) {
      boolean header = false;
      for (Field f : g.getValue()) {
        if (!q.isEmpty() && !matches(f, q)) {
          continue;
        }
        if (!header) {
          model.addElement(new Header(g.getKey()));
          header = true;
        }
        model.addElement(f);
      }
    }
    for (int i = 0; i < model.size(); i++) {
      if (model.get(i) instanceof Field) {
        list.setSelectedIndex(i);
        list.ensureIndexIsVisible(i);
        break;
      }
    }
  }

  private static boolean matches(Field f, String q) {
    if (f.label().toLowerCase(Locale.ROOT).contains(q)) {
      return true;
    }
    for (String n : f.names()) {
      if (n.toLowerCase(Locale.ROOT).startsWith(q)) {
        return true;
      }
    }
    return false;
  }

  private void move(int d) {
    int i = list.getSelectedIndex();
    for (int j = i + d; j >= 0 && j < model.size(); j += d) {
      if (model.get(j) instanceof Field) {
        list.setSelectedIndex(j);
        list.ensureIndexIsVisible(j);
        return;
      }
    }
  }

  private void pickSelected() {
    if (list.getSelectedValue() instanceof Field f) {
      onPick.accept(f);
    }
  }
}
