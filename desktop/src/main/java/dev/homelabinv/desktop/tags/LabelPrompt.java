package dev.homelabinv.desktop.tags;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.core.service.TagService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import dev.homelabinv.desktop.util.UiState;
import java.awt.Window;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import net.miginfocom.swing.MigLayout;

/**
 * The one-time prompt for admins after the upgrade (LABEL-REASSIGN.md 7.2): "212 active items have
 * no recorded label print. Mark them all as labelled?" · Mark all · Review the list · Later. Mark
 * all and Review are remembered for everyone (settings table); Later only on this computer.
 * Non-modal, so it never blocks the main window.
 */
public final class LabelPrompt {
  /** Settings key: someone answered Mark all or Review. */
  public static final String SETTING = "labels.unlabelled_prompt_done";

  /** ui-state.json key: Later was chosen on this computer. */
  static final String LATER = "labels.unlabelledPromptLater";

  private LabelPrompt() {}

  /** Called once after the main window opens. */
  public static void check(MainFrame f) {
    check(f, f.ctx(), () -> ReassignLabelWindow.refreshScreens(f), q -> f.nav().go("items", q));
  }

  /**
   * Shows the prompt when the user is an admin, nobody answered yet and some active item has no
   * recorded label print. {@code review}: opens the items list with a saved view (ViewService.View)
   * or a query.
   */
  public static void check(
      Window owner, AppContext ctx, Runnable onChanged, Consumer<Object> review) {
    if (!ctx.can(Action.ADMIN_LABELS) || !ctx.can(Action.MANAGE_SETTINGS)) {
      return;
    }
    if (UiState.getBool(LATER, false)) {
      return;
    }
    Background.run(
        () -> {
          boolean done =
              ctx.db().jdbi().withHandle(h -> SettingsService.getBool(h, SETTING, false));
          return done ? 0 : new TagService(ctx.db()).unlabelledActive();
        },
        n -> {
          if (n > 0) {
            show(owner, ctx, n, onChanged, review);
          }
        },
        e -> {});
  }

  static JDialog show(
      Window owner, AppContext ctx, int n, Runnable onChanged, Consumer<Object> review) {
    JDialog d = new JDialog(owner, "Labels", JDialog.ModalityType.MODELESS);
    d.setName("labelPrompt");
    JPanel p = new JPanel(new MigLayout("insets 16, wrap 1, gap 12", "[grow,fill,380]"));
    JLabel text =
        new JLabel(
            "<html>"
                + n
                + (n == 1 ? " active item has" : " active items have")
                + " no recorded label print. Mark them all as labelled?</html>");
    text.setName("labelPromptText");
    p.add(text);
    JButton all = new JButton("Mark all");
    all.setName("markAll");
    JButton list = new JButton("Review the list");
    list.setName("reviewList");
    JButton later = new JButton("Later");
    later.setName("later");
    all.addActionListener(
        e -> {
          d.dispose();
          Background.run(
              () -> {
                int marked = new TagService(ctx.db()).markAllActiveLabelled(ctx.actor());
                remember(ctx);
                return marked;
              },
              marked -> {
                dev.homelabinv.desktop.ui.Toast.show(
                    owner, "Marked " + marked + " item(s) as labelled");
                onChanged.run();
              },
              err -> ErrorDialog.show(owner, err));
        });
    list.addActionListener(
        e -> {
          d.dispose();
          Background.run(
              () -> {
                remember(ctx);
                return new dev.homelabinv.core.filter.ViewService(ctx.db())
                    .list(ctx.actor(), "items").stream()
                        .filter(v -> "label:needed".equals(v.query()))
                        .findFirst()
                        .<Object>map(v -> v)
                        .orElse("label:needed");
              },
              review::accept,
              err -> review.accept("label:needed"));
        });
    later.addActionListener(
        e -> {
          d.dispose();
          UiState.putBool(LATER, true);
          UiState.save();
        });
    p.add(list, "split 3, tag help, growx 0");
    p.add(later, "tag cancel, growx 0");
    p.add(all, "tag ok, growx 0");
    d.setContentPane(p);
    d.getRootPane().setDefaultButton(all);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
    return d;
  }

  private static void remember(AppContext ctx) {
    ctx.db()
        .useTransaction(
            h ->
                SettingsService.put(
                    h, ctx.actor(), SETTING, com.fasterxml.jackson.databind.node.BooleanNode.TRUE));
  }
}
