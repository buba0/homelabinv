package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.auth.AuthService;
import dev.homelabinv.core.auth.HashVerifier;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Source;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.desktop.util.Background;
import java.awt.Window;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.miginfocom.swing.MigLayout;

/** Login (SPEC 12.2 step 3): username (remembered), password, "Remember me". */
public final class LoginDialog extends JDialog {
  /** What the user entered and got. */
  public record Result(AppUser user, boolean remember) {}

  private final JTextField username = new JTextField(18);
  private final JPasswordField password = new JPasswordField(18);
  private final JCheckBox remember = new JCheckBox("Remember me on this computer");
  private final JLabel warning = new JLabel(" ");
  private final JLabel error = new JLabel(" ");
  private final JButton login = new JButton("Log in");

  {
    username.setName("username");
    password.setName("password");
    login.setName("loginButton");
  }

  private Result result;

  private LoginDialog(Window owner, AuthService auth, String host, String lastUser) {
    super(owner, "Log in to HomelabInv", ModalityType.APPLICATION_MODAL);
    username.setText(lastUser == null ? "" : lastUser);
    JPanel p = new JPanel(new MigLayout("insets 16, wrap 2", "[right][grow,fill]"));
    // FIXES F-19: the 128 px app icon above the form
    JLabel brand =
        new JLabel(
            "<html><b>HomelabInv</b><br>" + host.replace("<", "&lt;") + "</html>",
            dev.homelabinv.desktop.ui.AppIcon.icon(128),
            javax.swing.SwingConstants.LEADING);
    brand.setIconTextGap(16);
    p.add(brand, "span 2, align left, gapbottom 12");
    p.add(new JLabel("Username"));
    p.add(username);
    p.add(new JLabel("Password"));
    p.add(password);
    p.add(remember, "skip");
    warning.setForeground(dev.homelabinv.desktop.ui.Tokens.WARNING.color());
    error.setForeground(dev.homelabinv.desktop.ui.Tokens.DANGER.color());
    p.add(warning, "span 2, align left");
    p.add(error, "span 2, align left");
    JButton cancel = new JButton("Quit");
    p.add(login, "span 2, split 2, tag ok, growx 0");
    p.add(cancel, "tag cancel, growx 0");
    setContentPane(p);
    getRootPane().setDefaultButton(login);

    password
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              void update() {
                warning.setText(
                    HashVerifier.exceedsBcryptLimit(new String(password.getPassword()))
                        ? "Only the first 72 bytes of this password count (bcrypt)."
                        : " ");
              }

              @Override
              public void insertUpdate(DocumentEvent e) {
                update();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                update();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                update();
              }
            });
    login.addActionListener(a -> doLogin(auth));
    cancel.addActionListener(a -> dispose());
    pack();
    setLocationRelativeTo(owner);
    SwingUtilities.invokeLater(
        () -> (username.getText().isEmpty() ? username : password).requestFocusInWindow());
  }

  private void doLogin(AuthService auth) {
    String u = username.getText();
    String pw = new String(password.getPassword());
    boolean rem = remember.isSelected();
    login.setEnabled(false);
    error.setText("Checking…");
    Background.run(
        () -> auth.login(u, pw, Actor.localHost(), Source.DESKTOP),
        user -> {
          result = new Result(user, rem);
          dispose();
        },
        e -> {
          login.setEnabled(true);
          error.setText(e.getMessage());
          password.selectAll();
          password.requestFocusInWindow();
          pack();
        });
  }

  /** Shows the dialog; null when the user quit. */
  public static Result show(Window owner, AuthService auth, String host, String lastUser) {
    LoginDialog d = new LoginDialog(owner, auth, host, lastUser);
    d.setVisible(true);
    return d.result;
  }
}
