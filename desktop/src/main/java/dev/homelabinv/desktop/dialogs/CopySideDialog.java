package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import net.miginfocom.swing.MigLayout;

/**
 * FIXES F-15: Copy Front to Rear… (and Rear to Front…). The items of one face with checkboxes, and
 * a choice: the same item becomes full depth (default), or new matching items on the other face.
 * Items whose other side is taken are listed with the item in the way and skipped.
 */
public final class CopySideDialog {
  private CopySideDialog() {}

  public static void open(
      Window owner,
      AppContext ctx,
      Location rack,
      List<Item> occupants,
      RackFace from,
      Runnable after) {
    RackFace to = from == RackFace.FRONT ? RackFace.REAR : RackFace.FRONT;
    String fromName = from == RackFace.FRONT ? "Front" : "Rear";
    String toName = to == RackFace.FRONT ? "Front" : "Rear";
    JDialog d =
        new JDialog(
            owner, "Copy " + fromName + " to " + toName, JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("copySideDialog");
    JPanel p = new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 1", "[grow,fill]"));
    JPanel rows = new JPanel(new MigLayout("insets 0, wrap 1, gap 2"));
    Map<JCheckBox, Item> boxes = new LinkedHashMap<>();
    List<Item> side =
        occupants.stream()
            .filter(i -> i.racked() && i.rackFace() == from)
            .sorted((a, b) -> Integer.compare(b.rackUStart(), a.rackUStart()))
            .toList();
    for (Item i : side) {
      Item blocker = null;
      for (Item o : occupants) {
        if (o.id().equals(i.id()) || !o.racked()) {
          continue;
        }
        boolean face = o.rackFace() == RackFace.BOTH || o.rackFace() == to;
        if (face
            && o.rackUStart() <= i.rackUStart() + i.rackUHeight() - 1
            && o.rackUStart() + o.rackUHeight() - 1 >= i.rackUStart()) {
          blocker = o;
        }
      }
      String u =
          "U"
              + i.rackUStart()
              + (i.rackUHeight() > 1 ? "–U" + (i.rackUStart() + i.rackUHeight() - 1) : "");
      if (blocker != null) {
        JLabel l =
            new JLabel(
                "✕ "
                    + u
                    + "  "
                    + i.name()
                    + "  —  "
                    + toName.toLowerCase(java.util.Locale.ROOT)
                    + " taken by "
                    + blocker.assetTag()
                    + " "
                    + blocker.name());
        l.setEnabled(false);
        rows.add(l);
        continue;
      }
      JCheckBox b = new JCheckBox(u + "  " + i.name() + "  " + i.assetTag(), true);
      b.setName("copySide." + i.assetTag());
      boxes.put(b, i);
      rows.add(b);
    }
    if (side.isEmpty()) {
      rows.add(
          new JLabel("Nothing on the " + fromName.toLowerCase(java.util.Locale.ROOT) + " yet."));
    }
    p.add(new JLabel(fromName + " items:"));
    p.add(new JScrollPane(rows), "h 80:240:400");
    JRadioButton full =
        new JRadioButton(
            "Same item, full depth (servers, UPSes: anything that runs front to back)", true);
    full.setName("copySideFull");
    JRadioButton copies =
        new JRadioButton(
            "New matching items on the "
                + toName.toLowerCase(java.util.Locale.ROOT)
                + " (blanking panels, cable managers)");
    copies.setName("copySideNew");
    ButtonGroup g = new ButtonGroup();
    g.add(full);
    g.add(copies);
    p.add(full);
    p.add(copies);
    JButton ok = new JButton("Copy");
    ok.setName("copySideOk");
    ok.setEnabled(!boxes.isEmpty());
    JButton cancel = new JButton("Cancel");
    p.add(
        Ui.secondaryLabel(
            "Items whose "
                + toName.toLowerCase(java.util.Locale.ROOT)
                + " position is taken are skipped."));
    p.add(dev.homelabinv.desktop.ui.Buttons.bar(d.getRootPane(), ok, cancel), "gaptop 8");
    cancel.addActionListener(e -> d.dispose());
    ok.addActionListener(
        e -> {
          List<java.util.UUID> ids = new ArrayList<>();
          boxes.forEach(
              (b, i) -> {
                if (b.isSelected()) {
                  ids.add(i.id());
                }
              });
          if (ids.isEmpty()) {
            return;
          }
          ok.setEnabled(false);
          boolean fullDepth = full.isSelected();
          Background.run(
              () -> new ItemService(ctx.db()).copySide(ctx.actor(), rack.id(), ids, to, fullDepth),
              r -> {
                d.dispose();
                after.run();
                if (!r.skipped().isEmpty()) {
                  StringBuilder sb = new StringBuilder("Skipped:\n");
                  r.skipped()
                      .forEach(
                          (i, why) ->
                              sb.append("• ")
                                  .append(i.assetTag())
                                  .append(" ")
                                  .append(i.name())
                                  .append(": ")
                                  .append(why)
                                  .append('\n'));
                  JOptionPane.showMessageDialog(
                      owner,
                      sb.toString().strip(),
                      "Copy " + fromName + " to " + toName,
                      JOptionPane.INFORMATION_MESSAGE);
                }
              },
              x -> {
                ok.setEnabled(true);
                ErrorDialog.show(d, x);
              });
        });
    d.setContentPane(p);
    d.pack();
    Ui.centre(d, owner);
    d.setVisible(true);
  }
}
