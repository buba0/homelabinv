package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.service.UserService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.table.AbstractTableModel;
import net.miginfocom.swing.MigLayout;

/**
 * Admin → Users (SPEC 12.4): roles, display names, enable/disable, grant access; with built-in
 * logins also add users and set passwords (RELEASE-PREP 4.2).
 */
public final class UsersDialog extends JDialog {
  static DateTimeFormatter time() {
    return dev.homelabinv.desktop.ui.DisplayZone.fmt("yyyy-MM-dd HH:mm");
  }

  private static final String[] COLS = {"Username", "Display name", "Role", "Active", "Last login"};

  private final AppContext ctx;
  private final UserService service;
  private final Model model = new Model();
  private final JLabel status = new JLabel(" ");
  private final JTable table;

  private UsersDialog(Window owner, AppContext ctx) {
    super(owner, "Users", ModalityType.APPLICATION_MODAL);
    this.ctx = ctx;
    this.service = new UserService(ctx.db(), ctx.auth());
    table = new dev.homelabinv.desktop.components.HTable(model);
    table.setRowHeight(Math.max(table.getRowHeight(), Ui.px(24)));
    table
        .getColumnModel()
        .getColumn(2)
        .setCellEditor(
            new DefaultCellEditor(dev.homelabinv.desktop.theme.Codes.combo(Role.values())));
    boolean builtin = service.builtin();
    // RELEASE-PREP 4.2: built-in logins are added here with a password; an external table's
    // people already have one, so they are only given a role
    JButton grant = new JButton(builtin ? "Add user…" : "Grant access…");
    grant.setName("users.add");
    JButton password = new JButton("Set password…");
    password.setName("users.password");
    password.setVisible(builtin);
    JButton close = new JButton("Close");
    grant.addActionListener(a -> grantDialog(builtin));
    password.addActionListener(
        a -> {
          int r = table.getSelectedRow();
          passwordDialog(r < 0 ? null : model.rows.get(table.convertRowIndexToModel(r)).username());
        });
    close.addActionListener(a -> dispose());
    JPanel p = new JPanel(new MigLayout("insets 12, wrap 1", "[grow,fill]", "[][][grow,fill][]"));
    p.add(
        new JLabel(
            builtin
                ? "<html>Built-in logins: add people here and set their passwords. Edit a cell to"
                    + " change a role.</html>"
                : "<html>Logins and passwords live in <tt>"
                    + ctx.auth().config().schema()
                    + "."
                    + ctx.auth().config().table()
                    + "</tt>. Here you only set the HomelabInv role. Edit a cell to change"
                    + " it.</html>"));
    // FILTERS.md 7.1: a simple list, quick chips and typed filters, no saved views
    filter =
        new dev.homelabinv.desktop.filter.ListFilter(
            ctx, "users", "role:admin login:>90d", this::reload);
    filter.bar().quickOnly();
    p.add(filter.bar(), "growx");
    p.add(new JScrollPane(table), "grow, push, " + Ui.minW(640) + ", " + Ui.minH(320));
    p.add(status, "split 4, growx");
    p.add(password, "growx 0, hidemode 3");
    p.add(grant, "growx 0");
    p.add(close, "growx 0");
    setContentPane(p);
    pack();
    setLocationRelativeTo(owner);
    filter.open(null);
  }

  private final dev.homelabinv.desktop.filter.ListFilter filter;

  /** The users filter bar (tests). */
  public dev.homelabinv.desktop.filter.FilterBar filterBar() {
    return filter.bar();
  }

  private void reload() {
    run(() -> service.list(ctx.actor()), "Loaded");
  }

  private void run(Callable<List<AppUser>> task, String done) {
    status.setText("Working…");
    dev.homelabinv.core.filter.FilterSpec spec = filter.spec();
    String sort = filter.sort();
    Background.run(
        () -> {
          List<AppUser> all = task.call();
          java.util.Map<Object, AppUser> byId = new java.util.HashMap<>();
          all.forEach(u -> byId.put(u.id(), u));
          List<AppUser> out = new java.util.ArrayList<>();
          for (Object k :
              dev.homelabinv.desktop.filter.ListFilter.keys(ctx, "users", spec, sort, 10_000)) {
            if (byId.containsKey(k)) {
              out.add(byId.get(k));
            }
          }
          return java.util.Map.entry(out, all.size());
        },
        r -> {
          List<AppUser> list = r.getKey();
          model.set(list);
          filter.loaded(list.size(), r.getValue());
          status.setText(done + " · " + list.size() + " users");
        },
        e -> {
          status.setText(" ");
          if (e instanceof dev.homelabinv.core.filter.FilterException) {
            filter.failed(e);
            return;
          }
          ErrorDialog.show(this, e);
          reload();
        });
  }

  private void passwordDialog(String username) {
    JTextField name = new JTextField(username == null ? "" : username, 16);
    javax.swing.JPasswordField pw = new javax.swing.JPasswordField(16);
    JPanel p = new JPanel(new MigLayout("wrap 2", "[right][grow,fill]"));
    p.add(new JLabel("Username"));
    p.add(name);
    p.add(new JLabel("New password"));
    p.add(pw);
    if (JOptionPane.showConfirmDialog(this, p, "Set password", JOptionPane.OK_CANCEL_OPTION)
        == JOptionPane.OK_OPTION) {
      String n = name.getText();
      String w = new String(pw.getPassword());
      run(
          () -> {
            service.setPassword(ctx.actor(), n, w);
            return service.list(ctx.actor());
          },
          "Password set for " + n);
    }
  }

  private void grantDialog(boolean builtin) {
    javax.swing.JPasswordField pw = new javax.swing.JPasswordField(16);
    pw.setName("users.new.password");
    JTextField name = new JTextField(16);
    name.setName("users.new.name");
    JComboBox<Role> role = dev.homelabinv.desktop.theme.Codes.combo(Role.values());
    role.setSelectedItem(Role.VIEWER);
    JPanel p = new JPanel(new MigLayout("wrap 2", "[right][grow,fill]"));
    p.add(new JLabel(builtin ? "Username" : "Username in the users table"));
    p.add(name);
    if (builtin) {
      p.add(new JLabel("Password"));
      p.add(pw);
    }
    p.add(new JLabel("Role"));
    p.add(role);
    name.addAncestorListener(
        new javax.swing.event.AncestorListener() {
          @Override
          public void ancestorAdded(javax.swing.event.AncestorEvent e) {
            javax.swing.SwingUtilities.invokeLater(name::requestFocusInWindow);
          }

          @Override
          public void ancestorRemoved(javax.swing.event.AncestorEvent e) {}

          @Override
          public void ancestorMoved(javax.swing.event.AncestorEvent e) {}
        });
    if (JOptionPane.showConfirmDialog(
            this, p, builtin ? "Add user" : "Grant access", JOptionPane.OK_CANCEL_OPTION)
        == JOptionPane.OK_OPTION) {
      String n = name.getText();
      String w = new String(pw.getPassword());
      Role r = (Role) role.getSelectedItem();
      run(
          () -> {
            if (builtin) {
              service.addLocal(ctx.actor(), n, w, r);
            } else {
              service.grant(ctx.actor(), n, r);
            }
            return service.list(ctx.actor());
          },
          (builtin ? "Added " : "Granted ") + n);
    }
  }

  private final class Model extends AbstractTableModel {
    private List<AppUser> rows = new ArrayList<>();

    void set(List<AppUser> list) {
      rows = list;
      fireTableDataChanged();
    }

    @Override
    public int getRowCount() {
      return rows.size();
    }

    @Override
    public int getColumnCount() {
      return COLS.length;
    }

    @Override
    public String getColumnName(int c) {
      return COLS[c];
    }

    @Override
    public Class<?> getColumnClass(int c) {
      return switch (c) {
        case 2 -> Role.class;
        case 3 -> Boolean.class;
        default -> String.class;
      };
    }

    @Override
    public boolean isCellEditable(int r, int c) {
      return c >= 1 && c <= 3 && ctx.can(Action.MANAGE_USERS);
    }

    @Override
    public Object getValueAt(int r, int c) {
      AppUser u = rows.get(r);
      return switch (c) {
        case 0 -> u.username();
        case 1 -> u.displayName();
        case 2 -> u.role();
        case 3 -> u.active();
        default -> u.lastLoginAt() == null ? "never" : time().format(u.lastLoginAt());
      };
    }

    @Override
    public void setValueAt(Object v, int r, int c) {
      AppUser u = rows.get(r);
      String name = u.username();
      switch (c) {
        case 1 -> {
          String dn = (String) v;
          run(
              () -> {
                service.setDisplayName(ctx.actor(), name, dn);
                return service.list(ctx.actor());
              },
              "Saved");
        }
        case 2 -> {
          Role role = (Role) v;
          if (role == u.role()) {
            return;
          }
          run(
              () -> {
                service.setRole(ctx.actor(), name, role);
                return service.list(ctx.actor());
              },
              "Saved");
        }
        case 3 -> {
          boolean active = (Boolean) v;
          run(
              () -> {
                service.setActive(ctx.actor(), name, active);
                return service.list(ctx.actor());
              },
              "Saved");
        }
        default -> {}
      }
    }
  }

  public static void open(Window owner, AppContext ctx) {
    new UsersDialog(owner, ctx).setVisible(true);
  }
}
