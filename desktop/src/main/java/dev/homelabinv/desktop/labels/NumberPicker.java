package dev.homelabinv.desktop.labels;

import dev.homelabinv.core.service.LabelPoolService.Match;
import dev.homelabinv.desktop.ui.Buttons;
import dev.homelabinv.desktop.ui.Ui;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import net.miginfocom.swing.MigLayout;

/**
 * 7.2: a typed number matches the same number under several prefixes. A small list of the codes
 * with what each one is ("HL-000612 · waiting to be filled · draft: switch", "CBL-000612 · item:
 * Patch cable 2 m"); arrow keys and Enter pick one, Esc cancels.
 */
public final class NumberPicker {
  private NumberPicker() {}

  /** The picked code, or null. {@code preselect}: the only waiting one, if any. */
  public static String pick(Window owner, String typed, List<Match> matches, String preselect) {
    JDialog d = new JDialog(owner, "Which " + typed + "?", JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("numberPicker");
    DefaultListModel<Match> m = new DefaultListModel<>();
    matches.forEach(m::addElement);
    JList<Match> list = new JList<>(m);
    list.setName("numberPickerList");
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setCellRenderer(
        new javax.swing.DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(
                l, v instanceof Match x ? x.what() : v, i, s, f);
          }
        });
    int sel = 0;
    for (int i = 0; i < matches.size(); i++) {
      if (matches.get(i).code().equals(preselect)) {
        sel = i;
      }
    }
    list.setSelectedIndex(sel);
    String[] out = {null};
    Runnable ok =
        () -> {
          Match x = list.getSelectedValue();
          if (x != null) {
            out[0] = x.code();
            d.dispose();
          }
        };
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() == 2) {
              ok.run();
            }
          }
        });
    list.getInputMap(JComponent.WHEN_FOCUSED)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "pick");
    list.getActionMap()
        .put(
            "pick",
            new javax.swing.AbstractAction() {
              private static final long serialVersionUID = 1L;

              @Override
              public void actionPerformed(java.awt.event.ActionEvent e) {
                ok.run();
              }
            });
    JButton open = Buttons.primary("Open");
    open.setName("numberPickerOpen");
    open.addActionListener(e -> ok.run());
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(e -> d.dispose());
    JPanel p = new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 1", "[grow,fill]"));
    p.add(new JLabel(typed + " is the number of more than one code. Which one?"));
    p.add(new JScrollPane(list), "w 380:460, h 80:160");
    p.add(Buttons.bar(d.getRootPane(), open, cancel));
    d.getRootPane()
        .registerKeyboardAction(
            e -> d.dispose(),
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW);
    d.addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowOpened(java.awt.event.WindowEvent e) {
            list.requestFocusInWindow();
          }
        });
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
    return out[0];
  }
}
