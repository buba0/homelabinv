package dev.homelabinv.desktop.scan;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.scan.ScanProcessor.Mode;
import dev.homelabinv.desktop.frame.MainFrame;
import java.awt.Color;
import java.awt.event.KeyEvent;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.Timer;
import net.miginfocom.swing.MigLayout;

/**
 * Toolbar part of scanning (SPEC 7.1/7.2): mode selector, scan field (SPEC-MENUS 3.6: Mod+L, F2 on
 * Windows/Linux), target banner and Undo for Move mode. Esc returns to View mode.
 */
public final class ScanBar extends JPanel {
  static final Color GREEN = new Color(0xbbf7d0);
  static final Color RED = new Color(0xfecaca);
  static final Color YELLOW = new Color(0xfef08a);

  private final ScanController sc;
  private final JComboBox<Mode> mode = new JComboBox<>();
  private final javax.swing.JButton alsoMove = new javax.swing.JButton();
  private final JComboBox<dev.homelabinv.core.domain.LinkType> linkType = new JComboBox<>();
  private final JComboBox<Status> status =
      dev.homelabinv.desktop.theme.Codes.combo(Status.values());
  private final dev.homelabinv.desktop.components.Picker<
          dev.homelabinv.desktop.components.Pickers.Found>
      picker;
  private final JTextField field;
  private final JLabel banner = new JLabel();
  private final JButton undo = new JButton("Undo");
  private boolean updating;

  public ScanBar(MainFrame frame) {
    // hidemode 3: hidden parts (status, link type, banner, undo) take no space (FIXES F-18b)
    super(new MigLayout("insets 0 4 0 4, gap 4, hidemode 3", "[][][][][]"));
    setOpaque(false);
    sc = ScanController.of(frame);
    // FIXES F-05: typing shows matching items and locations; a pick sends its code, Enter on
    // anything else (a scan, an unknown tag to claim) sends the raw text as before
    picker =
        dev.homelabinv.desktop.components.Pickers.itemOrLocation(
            frame.ctx(),
            "scan",
            code -> {
              clearPicker();
              sc.handle(code);
            });
    picker.onChange(
        v -> {
          if (v != null) {
            String code = v.code();
            javax.swing.SwingUtilities.invokeLater(
                () -> {
                  clearPicker();
                  sc.handle(code);
                });
          }
        });
    field = picker.field();
    field.setColumns(16);
    for (Mode m : Mode.values()) {
      if (m != Mode.AUDIT) {
        mode.addItem(m);
      }
    }
    mode.setName("scanMode");
    mode.setRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              javax.swing.JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof Mode m) {
              setText(m.label());
            }
            return this;
          }
        });
    mode.setToolTipText("Scan mode (Esc = View)");
    field.setName("scanField");
    // SPEC-MENUS 6.2: one code per line pasted into the scan field = one scan per line
    javax.swing.Action plainPaste =
        field.getActionMap().get(javax.swing.text.DefaultEditorKit.pasteAction);
    field
        .getActionMap()
        .put(
            javax.swing.text.DefaultEditorKit.pasteAction,
            new javax.swing.AbstractAction(javax.swing.text.DefaultEditorKit.pasteAction) {
              private static final long serialVersionUID = 1L;

              @Override
              public void actionPerformed(java.awt.event.ActionEvent e) {
                String text = null;
                try {
                  text =
                      (String)
                          java.awt.Toolkit.getDefaultToolkit()
                              .getSystemClipboard()
                              .getData(java.awt.datatransfer.DataFlavor.stringFlavor);
                } catch (Exception ex) {
                  // not text: the normal paste
                }
                java.util.List<String> lines =
                    text == null
                        ? java.util.List.of()
                        : text.lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
                if (lines.size() < 2) {
                  if (plainPaste != null) {
                    plainPaste.actionPerformed(e);
                  }
                  return;
                }
                pasteLines(lines);
              }
            });
    field.putClientProperty(ScanDispatcher.SCAN_TARGET, true);
    field.setToolTipText(
        dev.homelabinv.desktop.actions.Shortcuts.tip(
            "Scan or type a tag, location code, serial or MAC", "scan.focus"));
    field.putClientProperty("JTextField.placeholderText", "Scan…");
    status.setName("scanStatus");
    status.setVisible(false);
    banner.setName("scanBanner");
    banner.setOpaque(true);
    undo.setName("scanUndo");
    undo.setVisible(false);
    add(mode);
    add(status);
    // SPEC-MENUS 9.2 Link mode: the link type, then scan the first item and what it links to
    linkType.setName("scanLinkType");
    linkType.setVisible(false);
    linkType.setRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              javax.swing.JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof dev.homelabinv.core.domain.LinkType t) {
              setText(t.nameForward());
            }
            return this;
          }
        });
    linkType.addActionListener(
        e -> {
          if (!updating) {
            sc.linkType((dev.homelabinv.core.domain.LinkType) linkType.getSelectedItem());
            field.requestFocusInWindow();
          }
        });
    add(linkType);
    add(picker, "w 200:260");
    add(banner);
    add(undo);
    add(alsoMove);
    mode.addActionListener(
        e -> {
          if (!updating) {
            sc.mode((Mode) mode.getSelectedItem());
            field.requestFocusInWindow();
          }
        });
    status.addActionListener(
        e -> {
          if (!updating) {
            sc.statusTarget((Status) status.getSelectedItem());
          }
        });
    undo.addActionListener(e -> sc.undo());
    alsoMove.setName("scanAlsoMove");
    alsoMove.setVisible(false);
    alsoMove.addActionListener(e -> sc.acceptAlsoMove());
    // Enter in the empty scan field accepts the "Also move" offer (a scanner always sends text)
    field.addKeyListener(
        new java.awt.event.KeyAdapter() {
          @Override
          public void keyPressed(java.awt.event.KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.VK_ENTER
                && field.getText().isBlank()
                && !sc.processor().alsoMove().isEmpty()) {
              e.consume();
              sc.acceptAlsoMove();
            }
          }
        });
    sc.onChange(c -> update());
    JComponent rp = frame.getRootPane();
    // Mod+L / F2 is the Scan → Go to Scan Field action (SPEC-MENUS 3.6)
    MainFrame.bind(
        rp,
        KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
        "scanView",
        () -> {
          if (sc.processor().mode() == Mode.LINK && sc.processor().linkFirst() != null) {
            sc.endLinkGroup();
          } else if (sc.processor().mode() != Mode.VIEW && sc.processor().mode() != Mode.AUDIT) {
            sc.mode(Mode.VIEW);
          }
        });
    boolean canWrite = frame.ctx().can(Action.EDIT_ITEMS);
    mode.setEnabled(canWrite || frame.ctx().can(Action.PRINT_LABELS));
    sc.installDispatcher(c -> c == field);
    frame.addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowClosing(java.awt.event.WindowEvent e) {
            sc.uninstall();
          }

          @Override
          public void windowClosed(java.awt.event.WindowEvent e) {
            sc.uninstall();
          }

          @Override
          public void windowOpened(java.awt.event.WindowEvent e) {
            javax.swing.SwingUtilities.invokeLater(sc::offerPending);
          }
        });
    update();
  }

  /** Never wider than needed: the toolbar's BoxLayout would stretch it (FIXES F-18b). */
  @Override
  public java.awt.Dimension getMaximumSize() {
    return getPreferredSize();
  }

  private void clearPicker() {
    picker.setValue(null);
  }

  public void focusField() {
    field.requestFocusInWindow();
    field.selectAll();
  }

  /** Processes each pasted line as a scan in the current mode; asks first above 20 lines. */
  void pasteLines(java.util.List<String> lines) {
    if (lines.size() > 20
        && javax.swing.JOptionPane.showConfirmDialog(
                this,
                "Process " + lines.size() + " pasted lines as scans?",
                "Paste into scan field",
                javax.swing.JOptionPane.YES_NO_OPTION)
            != javax.swing.JOptionPane.YES_OPTION) {
      return;
    }
    clearPicker();
    for (String code : lines) {
      sc.handle(code);
    }
  }

  public JTextField field() {
    return field;
  }

  private void update() {
    updating = true;
    try {
      Mode m = sc.processor().mode();
      if (m != Mode.AUDIT) {
        mode.setSelectedItem(m);
      }
      status.setVisible(m == Mode.STATUS);
      if (m == Mode.STATUS && sc.processor().statusTarget() != null) {
        status.setSelectedItem(sc.processor().statusTarget());
      } else if (m == Mode.STATUS) {
        status.setSelectedIndex(-1);
      }
      undo.setVisible(m == Mode.MOVE && sc.processor().canUndo());
      var offered = sc.processor().alsoMove();
      alsoMove.setVisible(m == Mode.MOVE && !offered.isEmpty());
      alsoMove.setText(
          "Also move "
              + String.join(
                  ", ", offered.stream().map(dev.homelabinv.core.domain.Item::assetTag).toList())
              + " (Enter)");
      boolean wasLink = linkType.isVisible();
      linkType.setVisible(m == Mode.LINK);
      if (m == Mode.LINK && !wasLink) {
        loadLinkTypes();
      }
      boolean showBanner = m != Mode.VIEW;
      banner.setVisible(showBanner);
      banner.setText(" " + sc.processor().banner() + " ");
      banner.setBackground(YELLOW);
      banner.setForeground(new Color(0x111827));
      flash(sc.lastOk());
      revalidate();
    } finally {
      updating = false;
    }
  }

  private void loadLinkTypes() {
    dev.homelabinv.desktop.util.Background.run(
        () -> new dev.homelabinv.core.service.LinkService(sc.ctx().db()).types(),
        list -> {
          updating = true;
          try {
            linkType.removeAllItems();
            list.forEach(linkType::addItem);
            var cur = sc.processor().linkType();
            linkType.setSelectedIndex(-1);
            for (var t : list) {
              if (cur != null && t.id().equals(cur.id())) {
                linkType.setSelectedItem(t);
              }
            }
          } finally {
            updating = false;
          }
          if (sc.processor().linkType() == null && !list.isEmpty()) {
            linkType.setSelectedIndex(0);
            sc.linkType(list.get(0));
          }
        },
        e -> {});
  }

  private void flash(boolean ok) {
    Color base = javax.swing.UIManager.getColor("TextField.background");
    field.setBackground(ok ? GREEN : RED);
    Timer t = new Timer(400, e -> field.setBackground(base));
    t.setRepeats(false);
    t.start();
  }

  /** Status bar badge: the current mode in colour, the last scan line and waiting scans. */
  public static JComponent statusBadge(MainFrame frame) {
    ScanController sc = ScanController.of(frame);
    JPanel p = new JPanel(new MigLayout("insets 0, gap 6", "[][]"));
    p.setOpaque(false);
    JLabel badge = new JLabel();
    badge.setName("scanBadge");
    badge.setOpaque(true);
    JLabel line = new JLabel();
    line.setName("scanLine");
    p.add(badge);
    p.add(line);
    Runnable upd =
        () -> {
          Mode m = sc.processor().mode();
          badge.setText(" " + m.label().toUpperCase(java.util.Locale.ROOT) + " ");
          // FIXES F-18b: View uses theme colours; the coloured modes keep dark text in both
          if (m == Mode.VIEW) {
            badge.setBackground(dev.homelabinv.desktop.ui.Tokens.HOVER.color());
            badge.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
          } else {
            badge.setBackground(
                switch (m) {
                  case MOVE -> new Color(0xfde047);
                  case AUDIT -> new Color(0xc4b5fd);
                  case PRINT -> new Color(0x93c5fd);
                  case LINK -> new Color(0x86efac);
                  default -> new Color(0xfdba74);
                });
            badge.setForeground(new Color(0x111827));
          }
          String msg = sc.lastMessage();
          if (sc.waiting() > 0) {
            msg = sc.waiting() + " scan(s) waiting · " + msg;
          }
          line.setText(msg);
          line.setForeground(
              sc.lastOk()
                  ? javax.swing.UIManager.getColor("Label.foreground")
                  : new Color(0xb91c1c));
        };
    sc.onChange(c -> upd.run());
    upd.run();
    return p;
  }
}
