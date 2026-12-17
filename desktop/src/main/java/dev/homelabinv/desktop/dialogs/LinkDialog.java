package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.LinkType;
import dev.homelabinv.core.service.LinkService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Picker;
import dev.homelabinv.desktop.components.Pickers;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextField;
import net.miginfocom.swing.MigLayout;

/**
 * FIXES F-04: Item → Link to… (Mod+K). The link type (default Paired with), the other item (a
 * picker that also takes a scan) and an optional note. <b>Create linked item…</b> opens Add Item
 * with the location copied, then links the new item: the fast way to log a mouse and its dongle.
 */
public final class LinkDialog extends JDialog {
  private static final long serialVersionUID = 1L;
  private final transient AppContext ctx;
  private final transient Item item;
  private final transient Runnable after;
  private final JComboBox<LinkType> type = new JComboBox<>();
  private final Picker<Item> other;
  private final JTextField note = new JTextField(28);
  private final JLabel error = new JLabel(" ");

  private LinkDialog(
      Window owner, AppContext ctx, Item item, List<LinkType> types, Runnable after) {
    super(owner, "Link " + item.assetTag() + " to…", ModalityType.APPLICATION_MODAL);
    this.ctx = ctx;
    this.item = item;
    this.after = after;
    setName("linkDialog");
    types.forEach(type::addItem);
    type.setName("linkType");
    type.setRenderer(
        new javax.swing.DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(
                l, v instanceof LinkType t ? t.nameForward() : v, i, s, f);
          }
        });
    other = Pickers.linkTarget(ctx, "linkOther", item);
    other.setEnterSubmits(true);
    note.setName("linkNote");
    error.setName("linkError");
    error.setForeground(dev.homelabinv.desktop.ui.Tokens.DANGER.color());
    JButton link = new JButton("Link");
    link.setName("linkOk");
    JButton create = new JButton("Create linked item…");
    create.setName("linkCreate");
    JButton cancel = new JButton("Cancel");
    JPanel p = new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 2", "[right][grow,fill]"));
    p.add(new JLabel(item.assetTag() + " " + item.name()), "span 2");
    p.add(new JLabel("Link type"));
    p.add(type);
    p.add(new JLabel("Other item"));
    p.add(other, "w 360:420");
    p.add(new JLabel("Note"));
    p.add(note);
    p.add(error, "span 2");
    p.add(
        dev.homelabinv.desktop.ui.Buttons.bar(getRootPane(), link, create, cancel),
        "span 2, gaptop 8");
    link.addActionListener(e -> link());
    create.addActionListener(e -> createLinked());
    cancel.addActionListener(e -> dispose());
    getRootPane()
        .registerKeyboardAction(
            e -> dispose(),
            javax.swing.KeyStroke.getKeyStroke("ESCAPE"),
            javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW);
    setContentPane(p);
    pack();
    setLocationRelativeTo(owner);
  }

  public static void open(Window owner, AppContext ctx, Item item, Runnable after) {
    Background.run(
        () -> new LinkService(ctx.db()).types(),
        types -> {
          LinkDialog d = new LinkDialog(owner, ctx, item, types, after);
          d.addWindowListener(
              new java.awt.event.WindowAdapter() {
                @Override
                public void windowOpened(java.awt.event.WindowEvent e) {
                  d.other.field().requestFocusInWindow();
                }
              });
          d.setVisible(true);
        },
        e -> ErrorDialog.show(owner, e));
  }

  private LinkType selectedType() {
    return (LinkType) type.getSelectedItem();
  }

  private void link() {
    if (!other.resolveTyped() || other.value() == null) {
      error.setText("Pick or scan the other item.");
      return;
    }
    Item o = other.value();
    LinkType t = selectedType();
    String n = note.getText();
    Background.run(
        () -> new LinkService(ctx.db()).link(ctx.actor(), item.id(), o.id(), t.code(), n),
        l -> {
          dispose();
          after.run();
        },
        e -> error.setText(e.getMessage()));
  }

  private void createLinked() {
    LinkType t = selectedType();
    String n = note.getText();
    Window owner = getOwner();
    dispose();
    Background.run(
        () ->
            item.locationId() == null ? null : new LocationService(ctx.db()).get(item.locationId()),
        loc ->
            ItemFormDialog.open(
                owner,
                ctx,
                null,
                loc,
                made ->
                    Background.run(
                        () ->
                            new LinkService(ctx.db())
                                .link(ctx.actor(), made.id(), item.id(), t.code(), n),
                        l -> after.run(),
                        e -> ErrorDialog.show(owner, e))),
        e -> ErrorDialog.show(owner, e));
  }
}
