package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.db.Migrator;
import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import net.miginfocom.swing.MigLayout;

/**
 * "Database needs migrating" (SPEC 12.2 step 2, 15.5). Migrating from here needs the migrate
 * account in the config file; otherwise it tells you to run {@code inv db migrate}.
 */
public final class MigrateDialog extends JDialog {
  /** What the user picked. */
  public enum Outcome {
    MIGRATED,
    CONTINUE_READ_ONLY,
    QUIT
  }

  private Outcome outcome = Outcome.QUIT;

  private MigrateDialog(Window owner, AppConfig cfg, SchemaState s) {
    super(owner, "HomelabInv database", ModalityType.APPLICATION_MODAL);
    JPanel p = new JPanel(new MigLayout("insets 16, wrap 1", "[grow,fill]"));
    boolean newer = s.kind() == SchemaState.Kind.NEWER;
    boolean canMigrate = cfg.migrateUser().isPresent();
    p.add(
        new JLabel(
            "<html><body style='width:380px'><b>"
                + (newer ? "Please update HomelabInv" : "Database needs migrating")
                + "</b><br><br>Database schema version: "
                + (s.kind() == SchemaState.Kind.EMPTY ? "none (empty database)" : s.current())
                + "<br>This program needs: "
                + s.expected()
                + "<br><br>"
                + (newer
                    ? "You can continue in read-only mode: nothing can be saved."
                    : canMigrate
                        ? "Migrate now with the migrate account ("
                            + cfg.migrateUser().get()
                            + ")?"
                            + " Other machines running an older HomelabInv will see a warning."
                        : "Ask an admin to run <tt>inv db migrate</tt> with the migrate account"
                            + " (db.migrate_user in the config file).")
                + "</body></html>"));
    JButton quit = new JButton("Quit");
    if (newer) {
      JButton ro = new JButton("Continue read-only");
      ro.addActionListener(a -> close(Outcome.CONTINUE_READ_ONLY));
      p.add(ro, "split 2, growx 0, tag ok");
      getRootPane().setDefaultButton(ro);
    } else if (canMigrate) {
      JButton migrate = new JButton("Migrate now");
      migrate.addActionListener(
          a -> {
            migrate.setEnabled(false);
            Background.run(
                () -> Migrator.migrate(cfg),
                r -> close(Outcome.MIGRATED),
                e -> {
                  migrate.setEnabled(true);
                  ErrorDialog.show(this, e);
                });
          });
      p.add(migrate, "split 2, growx 0, tag ok");
      getRootPane().setDefaultButton(migrate);
    }
    quit.addActionListener(a -> close(Outcome.QUIT));
    p.add(quit, "growx 0, tag cancel");
    setContentPane(p);
    // Nimbus presses the focused button on Enter, so focus the main action, not Quit.
    addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowOpened(java.awt.event.WindowEvent e) {
            javax.swing.JButton main = getRootPane().getDefaultButton();
            (main != null ? main : quit).requestFocusInWindow();
          }
        });
    pack();
    setLocationRelativeTo(owner);
  }

  private void close(Outcome o) {
    outcome = o;
    dispose();
  }

  public static Outcome show(Window owner, AppConfig cfg, SchemaState s) {
    MigrateDialog d = new MigrateDialog(owner, cfg, s);
    d.setVisible(true);
    return d.outcome;
  }
}
