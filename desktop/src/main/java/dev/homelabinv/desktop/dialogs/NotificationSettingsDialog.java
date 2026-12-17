package dev.homelabinv.desktop.dialogs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.homelabinv.core.notify.Channels;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import net.miginfocom.swing.MigLayout;

/**
 * Settings → Notifications (SPEC 13.1): channel configs, the event × channel matrix, Send test per
 * channel, and the daily digest. Secrets are stored in the settings table (readable by anyone with
 * database access, as 14.6 says).
 */
public final class NotificationSettingsDialog extends JDialog {
  static final ObjectMapper M = new ObjectMapper();

  private NotificationSettingsDialog(Window owner, AppContext ctx, Map<String, JsonNode> current) {
    super(owner, "Notifications", ModalityType.APPLICATION_MODAL);
    Map<String, JTextField> cfg = new LinkedHashMap<>();
    JPanel p = new JPanel(new MigLayout("insets 12, wrap 2", "[right][grow,fill,520]"));
    Map<String, String> hints =
        Map.of(
            "ntfy",
                "{\"url\": \"http://192.168.1.20:8080\", \"topic\": \"homelab\", \"token\": \"…\"}",
            "email",
                "{\"host\": \"smtp.example\", \"port\": 587, \"security\": \"starttls\", \"user\": \"…\", \"password\": \"…\", \"from\": \"…\", \"to\": \"…\"}",
            "discord", "{\"webhook\": \"https://discord.com/api/webhooks/…\"}");
    for (String c : Channels.ALL) {
      JsonNode n = current.get("notify." + c);
      JTextField f = new JTextField(n == null || n.isNull() ? "" : n.toString());
      f.setName("notify." + c);
      f.setToolTipText(hints.get(c));
      cfg.put(c, f);
      JButton test = new JButton("Send test");
      test.addActionListener(
          a -> {
            try {
              JsonNode node = M.readTree(f.getText());
              Background.run(
                  () -> {
                    Channels.send(
                        c,
                        node,
                        new Channels.Message(
                            "test",
                            "HomelabInv test",
                            "Test message from " + ctx.actor().username()));
                    return true;
                  },
                  ok -> JOptionPane.showMessageDialog(this, "Sent via " + c + "."),
                  e -> ErrorDialog.show(this, e));
            } catch (Exception ex) {
              JOptionPane.showMessageDialog(this, "Not valid JSON: " + ex.getMessage());
            }
          });
      p.add(new JLabel(c));
      p.add(f, "split 2");
      p.add(test, "growx 0");
      p.add(new JLabel(""));
      p.add(new JLabel("<html><small>" + hints.get(c).replace("<", "&lt;") + "</small></html>"));
    }
    // matrix
    JsonNode matrix = current.get("notify.matrix");
    JPanel mx = new JPanel(new MigLayout("insets 0, wrap " + (Channels.ALL.size() + 1)));
    mx.add(new JLabel(""));
    Channels.ALL.forEach(c -> mx.add(new JLabel(c)));
    Map<String, JCheckBox> boxes = new LinkedHashMap<>();
    for (String k : Channels.KINDS) {
      mx.add(new JLabel(k));
      for (String c : Channels.ALL) {
        JsonNode row = matrix == null ? null : matrix.get(k);
        boolean on = row == null || !row.has(c) || row.get(c).asBoolean(true);
        JCheckBox b = new JCheckBox("", on);
        boxes.put(k + "|" + c, b);
        mx.add(b, "center");
      }
    }
    p.add(new JLabel("Send"), "top");
    p.add(mx);
    JsonNode de = current.get("digest.enabled");
    JCheckBox digest =
        new JCheckBox(
            "Daily digest instead of separate warranty / maintenance messages",
            de == null || de.asBoolean(true));
    JsonNode dt = current.get("digest.time");
    JTextField time = new JTextField(dt == null ? "08:00" : dt.asText(), 5);
    p.add(new JLabel("Digest"));
    p.add(digest, "split 3");
    p.add(new JLabel("at"), "growx 0");
    p.add(time, "growx 0");
    JButton save = new JButton("Save");
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(a -> dispose());
    save.addActionListener(
        a -> {
          try {
            Map<String, JsonNode> out = new LinkedHashMap<>();
            for (var e : cfg.entrySet()) {
              String txt = e.getValue().getText().trim();
              out.put("notify." + e.getKey(), txt.isEmpty() ? M.nullNode() : M.readTree(txt));
            }
            ObjectNode mtx = M.createObjectNode();
            for (String k : Channels.KINDS) {
              ObjectNode row = mtx.putObject(k);
              for (String c : Channels.ALL) {
                row.put(c, boxes.get(k + "|" + c).isSelected());
              }
            }
            out.put("notify.matrix", mtx);
            out.put("digest.enabled", M.getNodeFactory().booleanNode(digest.isSelected()));
            java.time.LocalTime.parse(time.getText().trim());
            out.put("digest.time", M.getNodeFactory().textNode(time.getText().trim()));
            ctx.db()
                .useTransaction(
                    h -> out.forEach((k, v) -> SettingsService.put(h, ctx.actor(), k, v)));
            dispose();
          } catch (java.time.format.DateTimeParseException ex) {
            JOptionPane.showMessageDialog(this, "Digest time: HH:MM");
          } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            JOptionPane.showMessageDialog(this, "Not valid JSON: " + ex.getOriginalMessage());
          } catch (RuntimeException ex) {
            ErrorDialog.show(this, ex);
          }
        });
    p.add(save, "span 2, split 2, tag ok");
    p.add(cancel, "tag cancel");
    setContentPane(p);
    pack();
    setLocationRelativeTo(owner);
  }

  public static void open(Window owner, AppContext ctx) {
    Background.run(
        () ->
            ctx.db()
                .jdbi()
                .withHandle(
                    h -> {
                      Map<String, JsonNode> m = new LinkedHashMap<>();
                      for (String k :
                          List.of(
                              "notify.ntfy",
                              "notify.email",
                              "notify.discord",
                              "notify.matrix",
                              "digest.enabled",
                              "digest.time")) {
                        SettingsService.get(h, k).ifPresent(v -> m.put(k, v));
                      }
                      return m;
                    }),
        m -> new NotificationSettingsDialog(owner, ctx, m).setVisible(true),
        e -> ErrorDialog.show(owner, e));
  }
}
