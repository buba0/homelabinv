package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.util.Json;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.util.Map;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import net.miginfocom.swing.MigLayout;

/** Add or edit a printer row (admin; SPEC 6.3 "Printer rows", editable in Labels → Printers). */
public final class PrinterDialog extends JDialog {
  private boolean saved;

  private PrinterDialog(Window owner, AppContext ctx, Printer p) {
    super(
        owner,
        p == null ? "Add printer" : "Edit printer – " + p.name(),
        ModalityType.APPLICATION_MODAL);
    JTextField name = new JTextField(p == null ? "" : p.name());
    JComboBox<String> driver = new JComboBox<>(new String[] {"dymo_lm", "zpl", "javaprint", "pdf"});
    JTextField conn = new JTextField(p == null ? "tcp://192.168.1.50:9100" : p.connection());
    JTextField model = new JTextField(p == null || p.model() == null ? "" : p.model());
    JComboBox<String> media =
        new JComboBox<>(new String[] {"d1_12", "d1_9", "d1_6", "40x25", "a4_l7651"});
    media.setEditable(true);
    JSpinner dpi = new JSpinner(new SpinnerNumberModel(p == null ? 203 : p.dpi(), 72, 1200, 1));
    JTextField agent = new JTextField(p == null || p.agentName() == null ? "" : p.agentName());
    JCheckBox def = new JCheckBox("Default printer", p != null && p.isDefault());
    JTextField settings = new JTextField(p == null ? "{}" : Json.write(p.settings()));
    if (p != null) {
      driver.setSelectedItem(p.driver());
      media.setSelectedItem(p.media());
    }
    JLabel err = new JLabel(" ");
    err.setForeground(new java.awt.Color(0xB91C1C));
    JPanel f = new JPanel(new MigLayout("insets 12, wrap 2", "[right][grow,fill,360]"));
    f.add(new JLabel("Name"));
    f.add(name);
    f.add(new JLabel("Driver"));
    f.add(driver);
    f.add(new JLabel("Connection"));
    JButton detect = new JButton("Detect…");
    detect.setName("detectPrinter");
    detect.setToolTipText("List the USB label makers this computer can see (FIXES B-01)");
    detect.addActionListener(
        a ->
            UsbDevices.show(
                this,
                c -> {
                  conn.setText(c);
                  driver.setSelectedItem("dymo_lm");
                  agent.setText("");
                }));
    f.add(conn, "split 2");
    f.add(detect, "growx 0");
    f.add(new JLabel(""));
    f.add(
        new JLabel(
            "<html><small>tcp://ip:9100 · raw:&lt;OS queue&gt; · file:/dev/usb/lp0 · hid:auto ·"
                + " hid:0922:&lt;pid&gt; · hid:path:&lt;path&gt; · file (PDF)</small></html>"));
    f.add(new JLabel("Model"));
    f.add(model);
    f.add(new JLabel("Media"));
    f.add(media);
    f.add(new JLabel("DPI"));
    f.add(dpi, "growx 0, " + Ui.w(90));
    f.add(new JLabel("Agent"));
    f.add(agent);
    f.add(new JLabel(""));
    f.add(
        new JLabel(
            "<html><small>The computer the USB cable is plugged into (its agent name, normally the"
                + " hostname). Blank = whichever computer prints.</small></html>"));
    f.add(new JLabel("Settings"));
    f.add(settings);
    f.add(new JLabel(""));
    f.add(def);
    f.add(err, "span 2");
    JButton save = new JButton("Save");
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(a -> dispose());
    save.addActionListener(
        a -> {
          try {
            Map<String, Object> s =
                Json.readMap(settings.getText().isBlank() ? "{}" : settings.getText());
            Printer np =
                new Printer(
                    p == null ? null : p.id(),
                    name.getText(),
                    (String) driver.getSelectedItem(),
                    conn.getText(),
                    model.getText().isBlank() ? null : model.getText().trim(),
                    String.valueOf(media.getSelectedItem()),
                    (Integer) dpi.getValue(),
                    agent.getText(),
                    def.isSelected(),
                    s,
                    p == null ? 0 : p.version());
            new PrintService(ctx.db()).savePrinter(ctx.actor(), np);
            saved = true;
            dispose();
          } catch (IllegalArgumentException ex) {
            err.setText("Settings must be a JSON object, e.g. {\"darkness\": 10}");
          } catch (RuntimeException ex) {
            ErrorDialog.show(this, ex);
          }
        });
    f.add(save, "span 2, split 2, tag ok");
    f.add(cancel, "tag cancel");
    setContentPane(f);
    getRootPane().setDefaultButton(save);
    pack();
    setLocationRelativeTo(owner);
  }

  /** Returns true when saved. */
  public static boolean edit(Window owner, AppContext ctx, Printer p) {
    PrinterDialog d = new PrinterDialog(owner, ctx, p);
    d.setVisible(true);
    return d.saved;
  }
}
