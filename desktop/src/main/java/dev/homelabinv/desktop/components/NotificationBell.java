package dev.homelabinv.desktop.components;

import dev.homelabinv.core.notify.NotificationService;
import dev.homelabinv.core.notify.NotificationService.Notification;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.util.Background;
import java.awt.Cursor;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.Timer;
import net.miginfocom.swing.MigLayout;

/**
 * Status bar bell (SPEC 13.1 "Desktop" channel): unread count, a list panel, a tray message for new
 * notifications. Polls every 60 s.
 */
public final class NotificationBell {
  static DateTimeFormatter fmt() {
    return dev.homelabinv.desktop.ui.DisplayZone.fmt("MM-dd HH:mm");
  }

  private NotificationBell() {}

  public static JComponent create(MainFrame frame) {
    NotificationService ns = new NotificationService(frame.ctx().db());
    JLabel bell = new JLabel("Alerts");
    bell.setName("notificationBell");
    bell.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    int[] lastUnread = {-1};
    Runnable poll =
        () ->
            Background.run(
                () -> ns.unreadCount(frame.ctx().actor()),
                n -> {
                  bell.setText(n == 0 ? "Alerts" : "Alerts (" + n + ")");
                  bell.setForeground(
                      n == 0
                          ? javax.swing.UIManager.getColor("Label.foreground")
                          : new java.awt.Color(0xb91c1c));
                  if (lastUnread[0] >= 0 && n > lastUnread[0]) {
                    tray(frame, ns);
                  }
                  lastUnread[0] = n;
                },
                e -> {});
    Timer t =
        new Timer(
            60_000,
            e -> {
              if (bell.isShowing()) { // a hidden window doesn't poll the database
                poll.run();
              }
            });
    t.setInitialDelay(2000);
    t.start();
    bell.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent e) {
            show(frame, ns, poll);
          }
        });
    return bell;
  }

  static void tray(MainFrame frame, NotificationService ns) {
    if (!java.awt.SystemTray.isSupported()) {
      return;
    }
    Background.run(
        () -> ns.recent(frame.ctx().actor(), 1),
        list -> {
          if (list.isEmpty()) {
            return;
          }
          try {
            java.awt.SystemTray st = java.awt.SystemTray.getSystemTray();
            java.awt.TrayIcon icon;
            if (st.getTrayIcons().length > 0) {
              icon = st.getTrayIcons()[0];
            } else {
              java.awt.Image img =
                  frame.getIconImage() != null
                      ? frame.getIconImage()
                      : new java.awt.image.BufferedImage(
                          16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
              icon = new java.awt.TrayIcon(img, "HomelabInv");
              icon.setImageAutoSize(true);
              st.add(icon);
            }
            icon.displayMessage(
                "HomelabInv", list.get(0).title(), java.awt.TrayIcon.MessageType.INFO);
          } catch (java.awt.AWTException | RuntimeException ex) {
            // no tray on this desktop
          }
        },
        e -> {});
  }

  /** PENDING-LABELS 9.2: the label reminders open Pending Labels. */
  static boolean isLabels(Notification n) {
    return "labels".equals(n.entityType()) || "tag_batch".equals(n.entityType());
  }

  /**
   * Running low opens Print New Labels ("Print more"); the others open the Pending Labels screen,
   * or Labels and Printing where that screen isn't registered.
   */
  static void openLabels(MainFrame frame, Notification n) {
    if ("labels_low".equals(n.kind())
        && frame.ctx().can(dev.homelabinv.core.domain.Action.EDIT_ITEMS)) {
      dev.homelabinv.desktop.labels.PrintNewLabelsDialog.open(frame, frame.ctx());
      return;
    }
    String screen =
        MainFrame.SCREENS.keySet().stream()
            .filter(k -> k.toLowerCase(java.util.Locale.ROOT).contains("pending"))
            .findFirst()
            .orElse("labels");
    frame.nav().go(screen, null);
  }

  /** FILTERS 7.2: a Notify-me view's notice opens Items with that view. */
  static boolean isView(Notification n) {
    return "saved_view".equals(n.entityType()) && n.entityId() != null;
  }

  static void openView(MainFrame frame, Notification n) {
    Background.run(
        () ->
            new dev.homelabinv.core.filter.ViewService(frame.ctx().db())
                .find(frame.ctx().actor(), n.entityId()),
        v -> {
          if (v.isPresent()) {
            frame.nav().go("items", v.get());
          } else {
            javax.swing.JOptionPane.showMessageDialog(
                frame, "That view was deleted or is no longer shared with you.");
          }
        },
        e -> dev.homelabinv.desktop.util.ErrorDialog.show(frame, e));
  }

  static void show(MainFrame frame, NotificationService ns, Runnable poll) {

    Background.run(
        () -> ns.recent(frame.ctx().actor(), 100),
        list -> {
          JDialog d = new JDialog(frame, "Notifications", JDialog.ModalityType.MODELESS);
          DefaultListModel<Notification> m = new DefaultListModel<>();
          list.forEach(m::addElement);
          JList<Notification> jl = new dev.homelabinv.desktop.components.HList<>(m);
          jl.setName("notificationList");
          jl.setCellRenderer(
              new javax.swing.DefaultListCellRenderer() {
                @Override
                public java.awt.Component getListCellRendererComponent(
                    JList<?> l, Object v, int i, boolean s, boolean f) {
                  super.getListCellRendererComponent(l, v, i, s, f);
                  if (v instanceof Notification n) {
                    setText(
                        (n.read() ? "" : "● ") + fmt().format(n.createdAt()) + "  " + n.title());
                    setFont(
                        getFont().deriveFont(n.read() ? java.awt.Font.PLAIN : java.awt.Font.BOLD));
                  }
                  return this;
                }
              });
          jl.addMouseListener(
              new java.awt.event.MouseAdapter() {
                @Override
                public void mouseClicked(java.awt.event.MouseEvent e) {
                  Notification n = jl.getSelectedValue();
                  if (e.getClickCount() == 2 && n != null) {
                    ns.markRead(frame.ctx().actor(), List.of(n.id()));
                    if ("item".equals(n.entityType()) && n.entityId() != null) {
                      UUID id = n.entityId();
                      frame.nav().go("item", id);
                    } else if (isLabels(n)) {
                      openLabels(frame, n);
                    } else if (isView(n)) {
                      openView(frame, n);
                    }
                    poll.run();
                  }
                }
              });
          // SPEC-MENUS 7.6: Open, Mark as Read, Mark All as Read
          Popups.install(
              jl,
              () -> {
                Notification n = jl.getSelectedValue();
                if (n == null) {
                  return null;
                }
                javax.swing.JPopupMenu pm = new javax.swing.JPopupMenu();
                pm.setName("notificationPopup");
                pm.add(
                    Popups.item(
                        "Open",
                        ("item".equals(n.entityType()) && n.entityId() != null)
                            || isLabels(n)
                            || isView(n),
                        () -> {
                          ns.markRead(frame.ctx().actor(), List.of(n.id()));
                          if (isLabels(n)) {
                            openLabels(frame, n);
                          } else if (isView(n)) {
                            openView(frame, n);
                          } else {
                            frame.nav().go("item", n.entityId());
                          }
                          poll.run();
                        }));
                if ("labels_low".equals(n.kind())) {
                  pm.add(
                      Popups.item(
                          "Print More…",
                          frame.ctx().can(dev.homelabinv.core.domain.Action.EDIT_ITEMS),
                          () ->
                              dev.homelabinv.desktop.labels.PrintNewLabelsDialog.open(
                                  frame, frame.ctx())));
                }
                pm.add(
                    Popups.item(
                        "Mark as Read",
                        !n.read(),
                        () -> {
                          ns.markRead(frame.ctx().actor(), List.of(n.id()));
                          d.dispose();
                          poll.run();
                        }));
                pm.add(
                    Popups.item(
                        "Mark All as Read",
                        true,
                        () -> {
                          ns.markAllRead(frame.ctx().actor());
                          d.dispose();
                          poll.run();
                        }));
                return pm;
              });
          JPanel p =
              new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill,560]", "[grow,fill,360][]"));
          p.add(new JScrollPane(jl));
          JButton all = new JButton("Mark all read");
          all.addActionListener(
              a -> {
                ns.markAllRead(frame.ctx().actor());
                d.dispose();
                poll.run();
              });
          JButton close = new JButton("Close");
          close.addActionListener(a -> d.dispose());
          p.add(all, "split 2, growx 0");
          p.add(close, "growx 0, gapleft push");
          d.setContentPane(p);
          d.pack();
          d.setLocationRelativeTo(frame);
          d.setVisible(true);
        },
        e -> dev.homelabinv.desktop.util.ErrorDialog.show(frame, e));
  }
}
