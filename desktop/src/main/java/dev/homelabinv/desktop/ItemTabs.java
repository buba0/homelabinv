package dev.homelabinv.desktop;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Note;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.AttachmentService;
import dev.homelabinv.core.service.AttachmentService.Attachment;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.NetworkService;
import dev.homelabinv.core.service.NoteService;
import dev.homelabinv.desktop.components.MarkdownView;
import dev.homelabinv.desktop.components.Rows;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Image;
import java.awt.datatransfer.DataFlavor;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.DefaultListModel;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.TransferHandler;
import net.miginfocom.swing.MigLayout;

/** Phase 8 item tabs: Interfaces, Notes, Files (SPEC 12.4 item screen). */
public final class ItemTabs {
  private ItemTabs() {}

  static Consumer<String> opener(Component c, AppContext ctx) {
    return tag ->
        Background.run(
            () -> new ItemService(ctx.db()).resolve(tag),
            i -> {
              if (SwingUtilities.getWindowAncestor(c) instanceof MainFrame f) {
                f.openItem(i);
              }
            },
            e -> ErrorDialog.show(c, e));
  }

  // ---------- Notes ----------

  public static JComponent notes(AppContext ctx, Item item, Runnable reload) {
    NoteService ns = new NoteService(ctx.db());
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][grow,fill][]"));
    p.setName("notesTab");
    JComboBox<String> filter =
        new JComboBox<>(new String[] {"all", "note", "issue", "fix", "config"});
    dev.homelabinv.desktop.theme.Codes.labels(filter, "note_kind");
    DefaultListModel<Note> m = new DefaultListModel<>();
    JList<Note> list = new dev.homelabinv.desktop.components.HList<>(m);
    list.setName("notesList");
    list.setCellRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof Note n) {
              String first = n.body().strip().lines().findFirst().orElse("");
              setText(
                  (n.pinned() ? "📌 " : "")
                      + "["
                      + dev.homelabinv.core.i18n.Labels.of("note_kind", n.kind())
                      + "] "
                      + (first.length() > 70 ? first.substring(0, 69) + "…" : first)
                      + "  · "
                      + (n.author() == null ? "" : n.author())
                      + (n.edited() ? " · edited" : ""));
              setForeground(
                  s
                      ? getForeground()
                      : switch (n.kind()) {
                        case "issue" -> new java.awt.Color(0xb91c1c);
                        case "fix" -> new java.awt.Color(0x15803d);
                        default -> l.getForeground();
                      });
            }
            return this;
          }
        });
    MarkdownView view = new MarkdownView(opener(p, ctx));
    view.setName("noteView");
    JSplitPane split =
        new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(list), new JScrollPane(view));
    split.setResizeWeight(0.35);
    JLabel backlinks = new JLabel(" ");
    // LABEL-REASSIGN 6.1: stored mentions per note, so links follow the item, not the code
    java.util.Map<java.util.UUID, NoteService.StoredMentions> mentions =
        new java.util.concurrent.ConcurrentHashMap<>();
    Runnable load =
        () ->
            Background.run(
                () -> {
                  List<Note> all = ns.forItem(item.id());
                  return new Object[] {
                    all,
                    ns.mentioning(item.id()),
                    ns.mentionsFor(all.stream().map(Note::id).toList())
                  };
                },
                r -> {
                  @SuppressWarnings("unchecked")
                  List<Note> notes = (List<Note>) r[0];
                  @SuppressWarnings("unchecked")
                  List<Note> back = (List<Note>) r[1];
                  @SuppressWarnings("unchecked")
                  java.util.Map<java.util.UUID, NoteService.StoredMentions> ment =
                      (java.util.Map<java.util.UUID, NoteService.StoredMentions>) r[2];
                  mentions.clear();
                  mentions.putAll(ment);
                  m.clear();
                  String k = (String) filter.getSelectedItem();
                  notes.stream()
                      .filter(n -> "all".equals(k) || n.kind().equals(k))
                      .forEach(m::addElement);
                  back = back.stream().filter(n -> !item.id().equals(n.itemId())).toList();
                  backlinks.setText(
                      back.isEmpty()
                          ? " "
                          : "Mentioned in " + back.size() + " note(s) on other items");
                  if (!m.isEmpty()) {
                    list.setSelectedIndex(0);
                  } else {
                    view.setMarkdown("_No notes yet._");
                  }
                },
                e -> ErrorDialog.show(p, e));
    list.addListSelectionListener(
        e -> {
          Note n = list.getSelectedValue();
          if (n != null) {
            view.setMarkdown(
                n.body(), mentions.getOrDefault(n.id(), NoteService.StoredMentions.EMPTY));
          }
        });
    filter.addActionListener(e -> load.run());
    JButton add =
        new JButton(dev.homelabinv.desktop.actions.Shortcuts.tip("New note", "item.note"));
    add.setName("newNote");
    JButton edit = new JButton("Edit…");
    JButton diff = new JButton("Show changes");
    JButton del = new JButton("Delete");
    boolean can = ctx.can(Action.EDIT_NOTES);
    add.setEnabled(can);
    edit.setEnabled(can);
    del.setEnabled(can);
    add.addActionListener(e -> editNote(p, ctx, item, null, load));
    edit.addActionListener(
        e -> {
          if (list.getSelectedValue() != null) {
            editNote(p, ctx, item, list.getSelectedValue(), load);
          }
        });
    diff.addActionListener(
        e -> {
          Note n = list.getSelectedValue();
          if (n == null) {
            return;
          }
          Background.run(
              () -> ns.previousBody(n.id()),
              prev -> {
                if (prev == null) {
                  JOptionPane.showMessageDialog(p, "This note was never edited.");
                  return;
                }
                var patch =
                    com.github.difflib.DiffUtils.diff(
                        prev.lines().toList(), n.body().lines().toList());
                List<String> u =
                    com.github.difflib.UnifiedDiffUtils.generateUnifiedDiff(
                        "before", "after", prev.lines().toList(), patch, 2);
                JTextArea ta = new JTextArea(String.join("\n", u), 20, 70);
                ta.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, 12));
                ta.setEditable(false);
                JOptionPane.showMessageDialog(
                    p, new JScrollPane(ta), "Changes", JOptionPane.PLAIN_MESSAGE);
              },
              ex -> ErrorDialog.show(p, ex));
        });
    del.addActionListener(
        e -> {
          Note n = list.getSelectedValue();
          if (n != null
              && JOptionPane.showConfirmDialog(
                      p, "Delete this note?", "Delete", JOptionPane.OK_CANCEL_OPTION)
                  == JOptionPane.OK_OPTION) {
            Background.run(
                () -> {
                  ns.delete(ctx.actor(), n.id(), n.version());
                  return true;
                },
                ok -> load.run(),
                ex -> ErrorDialog.show(p, ex));
          }
        });
    // SPEC-MENUS 7.6: Edit…, Pin / Unpin, Copy, Delete…
    dev.homelabinv.desktop.components.Popups.install(
        list,
        () -> {
          Note n = list.getSelectedValue();
          if (n == null) {
            return null;
          }
          JPopupMenu pm = new JPopupMenu();
          pm.setName("notePopup");
          pm.add(dev.homelabinv.desktop.components.Popups.item("Edit…", can, edit::doClick));
          pm.add(
              dev.homelabinv.desktop.components.Popups.item(
                  n.pinned() ? "Unpin" : "Pin",
                  can,
                  () ->
                      Background.run(
                          () ->
                              ns.update(
                                  ctx.actor(),
                                  n.id(),
                                  n.version(),
                                  n.kind(),
                                  n.body(),
                                  !n.pinned()),
                          ok -> load.run(),
                          ex -> ErrorDialog.show(p, ex))));
          pm.add(
              dev.homelabinv.desktop.components.Popups.item(
                  "Copy", true, () -> dev.homelabinv.desktop.components.Popups.copy(n.body())));
          pm.addSeparator();
          pm.add(dev.homelabinv.desktop.components.Popups.item("Delete…", can, del::doClick));
          return pm;
        });
    // Mod+J (Add Note) is the Item menu action (SPEC-MENUS 3.5)
    p.add(filter, "split 2, growx 0");
    p.add(backlinks);
    p.add(split);
    p.add(add, "split 4, growx 0");
    p.add(edit, "growx 0");
    p.add(diff, "growx 0");
    p.add(del, "growx 0");
    load.run();
    return p;
  }

  /** Split editor: monospace text on the left, live preview 300 ms after typing stops (9.1). */
  public static void editNote(Component owner, AppContext ctx, Item item, Note n, Runnable after) {
    JDialog d =
        new JDialog(
            SwingUtilities.getWindowAncestor(owner),
            n == null ? "New note" : "Edit note",
            JDialog.ModalityType.APPLICATION_MODAL);
    JTextArea text = new JTextArea(n == null ? "" : n.body(), 20, 50);
    text.setName("noteText");
    text.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, 13));
    text.setLineWrap(true);
    MarkdownView preview = new MarkdownView(t -> {});
    Timer t = new Timer(300, e -> preview.setMarkdown(text.getText()));
    t.setRepeats(false);
    text.getDocument()
        .addDocumentListener(
            new javax.swing.event.DocumentListener() {
              @Override
              public void insertUpdate(javax.swing.event.DocumentEvent e) {
                t.restart();
              }

              @Override
              public void removeUpdate(javax.swing.event.DocumentEvent e) {
                t.restart();
              }

              @Override
              public void changedUpdate(javax.swing.event.DocumentEvent e) {
                t.restart();
              }
            });
    preview.setMarkdown(text.getText());
    JComboBox<String> kind = new JComboBox<>(NoteService.KINDS.toArray(new String[0]));
    kind.setSelectedItem(n == null ? "note" : n.kind());
    dev.homelabinv.desktop.theme.Codes.labels(kind, "note_kind");
    kind.setName("noteKind");
    JCheckBox pinned = new JCheckBox("Pinned", n != null && n.pinned());
    JSplitPane split =
        new JSplitPane(
            JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(text), new JScrollPane(preview));
    split.setResizeWeight(0.5);
    split.setPreferredSize(new Dimension(1000, 480));
    JButton save = new JButton(dev.homelabinv.desktop.actions.Shortcuts.tip("Save", "form.submit"));
    save.setName("noteSave");
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(e -> d.dispose());
    Runnable doSave =
        () ->
            Background.run(
                () -> {
                  NoteService ns = new NoteService(ctx.db());
                  return n == null
                      ? ns.add(
                          ctx.actor(),
                          item.id(),
                          null,
                          (String) kind.getSelectedItem(),
                          text.getText(),
                          pinned.isSelected())
                      : ns.update(
                          ctx.actor(),
                          n.id(),
                          n.version(),
                          (String) kind.getSelectedItem(),
                          text.getText(),
                          pinned.isSelected());
                },
                saved -> {
                  d.dispose();
                  after.run();
                },
                e -> ErrorDialog.show(d, e));
    save.addActionListener(e -> doSave.run());
    MainFrame.bind(
        d.getRootPane(),
        dev.homelabinv.desktop.actions.Shortcuts.key("form.submit"),
        "save",
        doSave);
    text.getInputMap().put(dev.homelabinv.desktop.actions.Shortcuts.key("form.submit"), "none");
    JPanel p = new JPanel(new MigLayout("insets 10, wrap 1", "[grow,fill]", "[][grow,fill][]"));
    p.add(kind, "split 2, growx 0");
    p.add(pinned, "growx 0");
    p.add(split);
    p.add(save, "split 2, tag ok");
    p.add(cancel, "tag cancel");
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
  }

  // ---------- Files ----------

  /** Item → Attach File… (SPEC-MENUS 3.5): pick files and upload them to {@code item}. */
  public static void attachFiles(Component owner, AppContext ctx, Item item, Runnable after) {
    JFileChooser fc = new JFileChooser();
    fc.setMultiSelectionEnabled(true);
    if (fc.showOpenDialog(owner) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    List<File> files = List.of(fc.getSelectedFiles());
    AttachmentService as = new AttachmentService(ctx.db());
    Background.run(
        () -> {
          for (File f : files) {
            as.add(
                ctx.actor(),
                "item",
                item.id(),
                f.getName(),
                Files.readAllBytes(f.toPath()),
                null,
                null);
          }
          return null;
        },
        r -> after.run(),
        e -> ErrorDialog.show(owner, e));
  }

  /**
   * FIXES F-04: the Links tab: links grouped by type (tag, name, status, location, note) with Link
   * to…, Unlink and Open.
   */
  public static JComponent links(AppContext ctx, Item item, Runnable reload) {
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[grow,fill][]"));
    p.setName("linksTab");
    List<dev.homelabinv.core.service.LinkService.LinkView> rows = new java.util.ArrayList<>();
    javax.swing.table.AbstractTableModel m =
        new javax.swing.table.AbstractTableModel() {
          private static final long serialVersionUID = 1L;
          private final String[] cols = {"Link", "Tag", "Name", "Status", "Location", "Note"};

          @Override
          public int getRowCount() {
            return rows.size();
          }

          @Override
          public int getColumnCount() {
            return cols.length;
          }

          @Override
          public String getColumnName(int c) {
            return cols[c];
          }

          @Override
          public Object getValueAt(int r, int c) {
            var l = rows.get(r);
            return switch (c) {
              case 0 -> l.label();
              case 1 -> l.other().assetTag();
              case 2 -> l.other().name();
              case 3 -> dev.homelabinv.core.i18n.Labels.of(l.other().status());
              case 4 -> l.otherLocation() + (l.separated() ? "  (elsewhere)" : "");
              default -> l.note() == null ? "" : l.note();
            };
          }
        };
    var t = new dev.homelabinv.desktop.components.HTable(m);
    t.setName("linksTable");
    p.add(new JScrollPane(t));
    boolean can = ctx.can(Action.EDIT_ITEMS);
    JButton linkTo =
        new JButton(dev.homelabinv.desktop.actions.Shortcuts.tip("Link to…", "item.link"));
    linkTo.setName("linkToButton");
    linkTo.setEnabled(can);
    JButton unlink = new JButton("Unlink");
    unlink.setName("unlinkButton");
    unlink.setEnabled(can);
    JButton open = new JButton("Open");
    p.add(linkTo, "split 3, growx 0");
    p.add(unlink, "growx 0");
    p.add(open, "growx 0");
    var ls = new dev.homelabinv.core.service.LinkService(ctx.db());
    Runnable load =
        () ->
            Background.run(
                () -> ls.links(item.id()),
                list -> {
                  rows.clear();
                  rows.addAll(list);
                  m.fireTableDataChanged();
                },
                e -> ErrorDialog.show(p, e));
    linkTo.addActionListener(
        e ->
            dev.homelabinv.desktop.dialogs.LinkDialog.open(
                javax.swing.SwingUtilities.getWindowAncestor(p), ctx, item, reload));
    unlink.addActionListener(
        e -> {
          int r = t.selectedModelRow();
          if (r < 0) {
            return;
          }
          var l = rows.get(r);
          if (JOptionPane.showConfirmDialog(
                  p,
                  "Unlink " + l.other().assetTag() + " (" + l.label() + ")?",
                  "Unlink",
                  JOptionPane.YES_NO_OPTION)
              != JOptionPane.YES_OPTION) {
            return;
          }
          Background.run(
              () -> {
                ls.unlink(ctx.actor(), l.linkId());
                return null;
              },
              x -> reload.run(),
              ex -> ErrorDialog.show(p, ex));
        });
    Runnable openSel =
        () -> {
          int r = t.selectedModelRow();
          if (r >= 0
              && javax.swing.SwingUtilities.getWindowAncestor(p)
                  instanceof dev.homelabinv.desktop.frame.MainFrame f) {
            f.openItem(rows.get(r).other());
          }
        };
    open.addActionListener(e -> openSel.run());
    t.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent e) {
            if (e.getClickCount() == 2) {
              openSel.run();
            }
          }
        });
    load.run();
    return p;
  }

  public static JComponent files(AppContext ctx, Item item, Runnable reload) {
    AttachmentService as = new AttachmentService(ctx.db());
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[grow,fill][]"));
    p.setName("filesTab");
    DefaultListModel<Attachment> m = new DefaultListModel<>();
    JList<Attachment> grid = new dev.homelabinv.desktop.components.HList<>(m);
    grid.setName("filesGrid");
    grid.setLayoutOrientation(JList.HORIZONTAL_WRAP);
    grid.setVisibleRowCount(-1);
    grid.setFixedCellWidth(150);
    grid.setFixedCellHeight(150);
    java.util.Map<java.util.UUID, ImageIcon> thumbs =
        new java.util.concurrent.ConcurrentHashMap<>();
    grid.setCellRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof Attachment a) {
              setVerticalTextPosition(BOTTOM);
              setHorizontalTextPosition(CENTER);
              setHorizontalAlignment(CENTER);
              String name =
                  a.filename().length() > 20 ? a.filename().substring(0, 19) + "…" : a.filename();
              setText(
                  "<html><center>"
                      + name.replace("<", "&lt;")
                      + "<br><small>"
                      + dev.homelabinv.core.i18n.Labels.of("attachment_kind", a.kind())
                      + (a.id().equals(item.photoId()) ? " · main" : "")
                      + "</small></center></html>");
              setIcon(thumbs.get(a.id()));
            }
            return this;
          }
        });
    Runnable load =
        () ->
            Background.run(
                () -> {
                  List<Attachment> list = as.list("item", item.id());
                  for (Attachment a : list) {
                    if (!thumbs.containsKey(a.id())) {
                      byte[] t = as.thumb(a.id(), 256);
                      if (t != null) {
                        BufferedImage img = ImageIO.read(new ByteArrayInputStream(t));
                        if (img != null) {
                          double k = Math.min(110.0 / img.getWidth(), 100.0 / img.getHeight());
                          thumbs.put(
                              a.id(),
                              new ImageIcon(
                                  img.getScaledInstance(
                                      (int) (img.getWidth() * k),
                                      (int) (img.getHeight() * k),
                                      Image.SCALE_SMOOTH)));
                        }
                      }
                    }
                  }
                  return list;
                },
                list -> {
                  m.clear();
                  list.forEach(m::addElement);
                },
                e -> ErrorDialog.show(p, e));
    boolean can = ctx.can(Action.EDIT_FILES);
    Consumer<List<File>> upload =
        files ->
            Background.run(
                () -> {
                  for (File f : files) {
                    as.add(
                        ctx.actor(),
                        "item",
                        item.id(),
                        f.getName(),
                        Files.readAllBytes(f.toPath()),
                        null,
                        null);
                  }
                  return files.size();
                },
                n -> load.run(),
                e -> ErrorDialog.show(p, e));
    grid.setTransferHandler(
        new TransferHandler() {
          @Override
          public boolean canImport(TransferSupport s) {
            return can
                && (s.isDataFlavorSupported(DataFlavor.javaFileListFlavor)
                    || s.isDataFlavorSupported(DataFlavor.imageFlavor));
          }

          @Override
          @SuppressWarnings("unchecked")
          public boolean importData(TransferSupport s) {
            try {
              if (s.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                upload.accept(
                    (List<File>)
                        s.getTransferable().getTransferData(DataFlavor.javaFileListFlavor));
                return true;
              }
              Image img = (Image) s.getTransferable().getTransferData(DataFlavor.imageFlavor);
              pasteImage(ctx, item, img, as, load, p);
              return true;
            } catch (Exception e) {
              ErrorDialog.show(p, e);
              return false;
            }
          }
        });
    // The grid's own "paste" action (Mod+V when it has focus, and Edit → Paste routed to it,
    // SPEC-MENUS 5.2) pastes a screenshot.
    grid.getActionMap()
        .put(
            javax.swing.TransferHandler.getPasteAction().getValue(javax.swing.Action.NAME),
            new javax.swing.AbstractAction() {
              private static final long serialVersionUID = 1L;

              @Override
              public void actionPerformed(java.awt.event.ActionEvent ev) {
                try {
                  var cb = java.awt.Toolkit.getDefaultToolkit().getSystemClipboard();
                  if (can && cb.isDataFlavorAvailable(DataFlavor.imageFlavor)) {
                    pasteImage(ctx, item, (Image) cb.getData(DataFlavor.imageFlavor), as, load, p);
                  }
                } catch (Exception e) {
                  ErrorDialog.show(p, e);
                }
              }
            });
    // SPEC-MENUS 7.6: Open, Save As…, Set as Main Photo, Copy, Delete…
    JPopupMenu menu = new JPopupMenu();
    menu.setName("attachmentPopup");
    JMenuItem open = new JMenuItem("Open");
    JMenuItem saveAs = new JMenuItem("Save As…");
    JMenuItem main = new JMenuItem("Set as Main Photo");
    JMenuItem copy = new JMenuItem("Copy");
    JMenuItem del = new JMenuItem("Delete…");
    main.setEnabled(ctx.can(Action.EDIT_ITEMS));
    del.setEnabled(can);
    menu.add(open);
    menu.add(saveAs);
    menu.add(main);
    menu.add(copy);
    menu.addSeparator();
    menu.add(del);
    dev.homelabinv.desktop.components.Popups.install(
        grid, () -> grid.getSelectedValue() == null ? null : menu);
    copy.addActionListener(
        e -> {
          Attachment a = grid.getSelectedValue();
          if (a == null) {
            return;
          }
          if (!a.image()) {
            dev.homelabinv.desktop.components.Popups.copy(a.filename());
            return;
          }
          Background.run(
              () -> javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(as.data(a.id()))),
              img -> {
                if (img == null) {
                  dev.homelabinv.desktop.components.Popups.copy(a.filename());
                  return;
                }
                java.awt.Toolkit.getDefaultToolkit()
                    .getSystemClipboard()
                    .setContents(new ImageSelection(img), null);
              },
              ex -> ErrorDialog.show(p, ex));
        });
    open.addActionListener(e -> openFile(p, as, grid.getSelectedValue()));
    grid.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent e) {
            if (e.getClickCount() == 2 && grid.getSelectedValue() != null) {
              Attachment a = grid.getSelectedValue();
              if (a.image()) {
                viewer(p, as, a);
              } else {
                openFile(p, as, a);
              }
            }
          }
        });
    saveAs.addActionListener(
        e -> {
          Attachment a = grid.getSelectedValue();
          if (a == null) {
            return;
          }
          JFileChooser fc = new JFileChooser();
          fc.setSelectedFile(new File(a.filename()));
          if (fc.showSaveDialog(p) == JFileChooser.APPROVE_OPTION) {
            File to = fc.getSelectedFile();
            Background.run(
                () -> {
                  Files.write(to.toPath(), as.data(a.id()));
                  return true;
                },
                ok -> {},
                ex -> ErrorDialog.show(p, ex));
          }
        });
    main.addActionListener(
        e -> {
          Attachment a = grid.getSelectedValue();
          if (a != null) {
            Background.run(
                () -> {
                  as.setMainPhoto(ctx.actor(), item.id(), a.id());
                  return true;
                },
                ok -> reload.run(),
                ex -> ErrorDialog.show(p, ex));
          }
        });
    del.addActionListener(
        e -> {
          Attachment a = grid.getSelectedValue();
          if (a != null
              && JOptionPane.showConfirmDialog(
                      p, "Delete " + a.filename() + "?", "Delete", JOptionPane.OK_CANCEL_OPTION)
                  == JOptionPane.OK_OPTION) {
            Background.run(
                () -> {
                  as.delete(ctx.actor(), a.id());
                  return true;
                },
                ok -> load.run(),
                ex -> ErrorDialog.show(p, ex));
          }
        });
    JButton add = new JButton("Add file…");
    add.setName("addFile");
    add.setEnabled(can);
    add.addActionListener(
        e -> {
          JFileChooser fc = new JFileChooser();
          fc.setMultiSelectionEnabled(true);
          if (fc.showOpenDialog(p) == JFileChooser.APPROVE_OPTION) {
            upload.accept(List.of(fc.getSelectedFiles()));
          }
        });
    p.add(new JScrollPane(grid));
    p.add(add, "split 2, growx 0");
    p.add(
        new JLabel(
            "Drop files here, or paste a screenshot with "
                + dev.homelabinv.desktop.actions.Shortcuts.text("edit.paste")
                + "."));
    load.run();
    return p;
  }

  static void pasteImage(
      AppContext ctx, Item item, Image img, AttachmentService as, Runnable load, Component p) {
    BufferedImage bi =
        new BufferedImage(img.getWidth(null), img.getHeight(null), BufferedImage.TYPE_INT_RGB);
    var g = bi.createGraphics();
    g.drawImage(img, 0, 0, null);
    g.dispose();
    Background.run(
        () -> {
          java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
          ImageIO.write(bi, "png", bo);
          return as.add(
              ctx.actor(),
              "item",
              item.id(),
              "pasted-"
                  + java.time.LocalDateTime.now().withNano(0).toString().replace(':', '-')
                  + ".png",
              bo.toByteArray(),
              "photo",
              null);
        },
        a -> load.run(),
        e -> ErrorDialog.show(p, e));
  }

  /** "Open": a temp copy opened with the desktop's app. */
  static void openFile(Component p, AttachmentService as, Attachment a) {
    if (a == null) {
      return;
    }
    Background.run(
        () -> {
          File dir = Files.createTempDirectory("homelabinv").toFile();
          File f = new File(dir, a.filename().replaceAll("[\\\\/:*?\"<>|]", "_"));
          Files.write(f.toPath(), as.data(a.id()));
          f.deleteOnExit();
          dir.deleteOnExit();
          return f;
        },
        f -> {
          try {
            java.awt.Desktop.getDesktop().open(f);
          } catch (Exception e) {
            JOptionPane.showMessageDialog(
                p, "Saved to " + f + " (no app to open it: " + e.getMessage() + ")");
          }
        },
        e -> ErrorDialog.show(p, e));
  }

  /**
   * Image viewer with zoom (mouse wheel / +, −) — the 1024 px thumbnail, or the original on 1:1.
   */
  static void viewer(Component owner, AttachmentService as, Attachment a) {
    Background.run(
        () -> ImageIO.read(new ByteArrayInputStream(as.data(a.id()))),
        img -> {
          if (img == null) {
            openFile(owner, as, a);
            return;
          }
          JDialog d =
              new JDialog(
                  SwingUtilities.getWindowAncestor(owner),
                  a.filename(),
                  JDialog.ModalityType.MODELESS);
          double[] zoom = {
            Math.min(1.0, Math.min(1000.0 / img.getWidth(), 700.0 / img.getHeight()))
          };
          JLabel l = new JLabel();
          Runnable apply =
              () ->
                  l.setIcon(
                      new ImageIcon(
                          img.getScaledInstance(
                              Math.max(1, (int) (img.getWidth() * zoom[0])),
                              Math.max(1, (int) (img.getHeight() * zoom[0])),
                              Image.SCALE_SMOOTH)));
          apply.run();
          JScrollPane sp = new JScrollPane(l);
          l.addMouseWheelListener(
              e -> {
                zoom[0] =
                    Math.max(
                        0.05, Math.min(8, zoom[0] * (e.getWheelRotation() < 0 ? 1.15 : 1 / 1.15)));
                apply.run();
              });
          MainFrame.bind(
              d.getRootPane(),
              KeyStroke.getKeyStroke("PLUS"),
              "in",
              () -> {
                zoom[0] = Math.min(8, zoom[0] * 1.25);
                apply.run();
              });
          MainFrame.bind(
              d.getRootPane(),
              KeyStroke.getKeyStroke("MINUS"),
              "out",
              () -> {
                zoom[0] = Math.max(0.05, zoom[0] / 1.25);
                apply.run();
              });
          d.setContentPane(sp);
          d.setSize(1040, 760);
          d.setLocationRelativeTo(owner);
          d.setVisible(true);
        },
        e -> ErrorDialog.show(owner, e));
  }

  // ---------- Interfaces ----------

  public static JComponent interfaces(AppContext ctx, Item item, Runnable reload) {
    NetworkService net = new NetworkService(ctx.db());
    JPanel p =
        new JPanel(
            new MigLayout("insets 8, wrap 1", "[grow,fill]", "[grow 50,fill][][grow 50,fill][]"));
    p.setName("interfacesTab");
    Rows<NetworkService.Iface> ports =
        new Rows<>(
            List.of("Port", "Kind", "Speed", "MAC", "IP", "VLAN", "PoE"),
            i ->
                new Object[] {
                  i.name(),
                  dev.homelabinv.core.i18n.Labels.of("interface_kind", i.kind()),
                  i.speedMbps() == null ? "" : i.speedMbps() + " Mb/s",
                  nz(i.mac()),
                  nz(i.ip()),
                  nz(i.vlan()),
                  i.poe() ? "yes" : ""
                });
    JTable pt = ports.table("portsTable", false);
    Rows<NetworkService.Connection> conns =
        new Rows<>(
            List.of("Label", "A", "B", "Cable"),
            c ->
                new Object[] {
                  nz(c.labelText()),
                  c.aItemTag() + " " + c.aPort(),
                  c.bItemTag() + " " + c.bPort(),
                  nz(c.cableTag())
                });
    JTable ct = conns.table("connectionsTable", false);
    Runnable load =
        () ->
            Background.run(
                () -> new Object[] {net.interfaces(item.id()), net.connections(item.id())},
                r -> {
                  @SuppressWarnings("unchecked")
                  List<NetworkService.Iface> a = (List<NetworkService.Iface>) r[0];
                  @SuppressWarnings("unchecked")
                  List<NetworkService.Connection> b = (List<NetworkService.Connection>) r[1];
                  ports.set(a);
                  conns.set(b);
                },
                e -> ErrorDialog.show(p, e));
    boolean can = ctx.can(Action.EDIT_ITEMS);
    JButton add = new JButton("Add port…");
    add.setName("addPort");
    JButton edit = new JButton("Edit…");
    JButton del = new JButton("Remove port");
    JButton connect = new JButton("Connect to…");
    connect.setName("connectTo");
    JButton disconnect = new JButton("Disconnect");
    JButton label = new JButton("Print cable label");
    for (JButton b : List.of(add, edit, del, connect, disconnect)) {
      b.setEnabled(can);
    }
    label.setEnabled(ctx.can(Action.PRINT_LABELS));
    add.addActionListener(e -> editPort(p, ctx, item, null, load));
    edit.addActionListener(
        e -> {
          if (ports.at(pt) != null) {
            editPort(p, ctx, item, ports.at(pt), load);
          }
        });
    del.addActionListener(
        e -> {
          NetworkService.Iface i = ports.at(pt);
          if (i != null) {
            Background.run(
                () -> {
                  net.deleteInterface(ctx.actor(), i.id());
                  return true;
                },
                ok -> load.run(),
                ex -> ErrorDialog.show(p, ex));
          }
        });
    connect.addActionListener(
        e -> {
          NetworkService.Iface i = ports.at(pt);
          if (i == null) {
            JOptionPane.showMessageDialog(p, "Pick a port first.");
            return;
          }
          connectDialog(p, ctx, i, load);
        });
    disconnect.addActionListener(
        e -> {
          NetworkService.Connection c = conns.at(ct);
          if (c != null) {
            Background.run(
                () -> {
                  net.disconnect(ctx.actor(), c.id());
                  return true;
                },
                ok -> load.run(),
                ex -> ErrorDialog.show(p, ex));
          }
        });
    label.addActionListener(
        e -> {
          NetworkService.Connection c = conns.at(ct);
          if (c != null) {
            dev.homelabinv.desktop.dialogs.PrintDialog.forTargets(
                SwingUtilities.getWindowAncestor(p),
                ctx,
                c.labelText(),
                List.of(
                    new PrintService.Target(
                        "connection", c.id(), c.qr(), null, NetworkService.labelData(c))));
          }
        });
    p.add(new JScrollPane(pt));
    p.add(add, "split 3, growx 0");
    p.add(edit, "growx 0");
    p.add(del, "growx 0");
    p.add(new JScrollPane(ct));
    p.add(connect, "split 3, growx 0");
    p.add(disconnect, "growx 0");
    p.add(label, "growx 0");
    load.run();
    return p;
  }

  static String nz(String s) {
    return s == null ? "" : s;
  }

  static void editPort(
      Component owner, AppContext ctx, Item item, NetworkService.Iface in, Runnable after) {
    javax.swing.JTextField name = new javax.swing.JTextField(in == null ? "" : in.name());
    JComboBox<String> kind = new JComboBox<>(NetworkService.KINDS.toArray(new String[0]));
    kind.setSelectedItem(in == null ? "ethernet" : in.kind());
    dev.homelabinv.desktop.theme.Codes.labels(kind, "interface_kind");
    javax.swing.JTextField speed =
        new javax.swing.JTextField(
            in == null || in.speedMbps() == null ? "" : String.valueOf(in.speedMbps()));
    javax.swing.JTextField mac = new javax.swing.JTextField(in == null ? "" : nz(in.mac()));
    javax.swing.JTextField ip = new javax.swing.JTextField(in == null ? "" : nz(in.ip()));
    javax.swing.JTextField vlan = new javax.swing.JTextField(in == null ? "" : nz(in.vlan()));
    JCheckBox poe = new JCheckBox("PoE", in != null && in.poe());
    JPanel f = new JPanel(new MigLayout("wrap 2", "[right][grow,fill,240]"));
    f.add(new JLabel("Name"));
    f.add(name);
    f.add(new JLabel("Kind"));
    f.add(kind);
    f.add(new JLabel("Speed (Mb/s)"));
    f.add(speed);
    f.add(new JLabel("MAC"));
    f.add(mac);
    f.add(new JLabel("IP"));
    f.add(ip);
    f.add(new JLabel("VLAN"));
    f.add(vlan);
    f.add(new JLabel(""));
    f.add(poe);
    while (JOptionPane.showConfirmDialog(
            owner,
            f,
            in == null ? "Add port" : "Edit port",
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE)
        == JOptionPane.OK_OPTION) {
      try {
        Integer sp = speed.getText().isBlank() ? null : Integer.valueOf(speed.getText().trim());
        new NetworkService(ctx.db())
            .save(
                ctx.actor(),
                new NetworkService.Iface(
                    in == null ? null : in.id(),
                    item.id(),
                    name.getText(),
                    (String) kind.getSelectedItem(),
                    sp,
                    mac.getText(),
                    ip.getText(),
                    vlan.getText(),
                    poe.isSelected(),
                    in == null ? 0 : in.version()));
        after.run();
        return;
      } catch (NumberFormatException e) {
        JOptionPane.showMessageDialog(owner, "Speed: a whole number.");
      } catch (dev.homelabinv.core.error.HomelabInvException e) {
        JOptionPane.showMessageDialog(owner, e.getMessage());
      }
    }
  }

  /**
   * "Connect to…" (FIXES F-05): an item picker offering items with interfaces, then that item's
   * free interfaces in a second combo; optionally a cable item and a label.
   */
  static void connectDialog(
      Component owner, AppContext ctx, NetworkService.Iface a, Runnable after) {
    NetworkService net = new NetworkService(ctx.db());
    var other =
        dev.homelabinv.desktop.components.Pickers.item(
            ctx,
            "connectOther",
            i -> !i.id().equals(a.itemId()) && !net.interfaces(i.id()).isEmpty(),
            "items without interfaces");
    JComboBox<NetworkService.Iface> port = new JComboBox<>();
    port.setName("connectPort");
    port.setRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof NetworkService.Iface x) {
              setText(
                  x.name()
                      + " ("
                      + dev.homelabinv.core.i18n.Labels.of("interface_kind", x.kind())
                      + ")");
            }
            return this;
          }
        });
    other.onChange(
        o -> {
          port.removeAllItems();
          if (o == null) {
            return;
          }
          java.util.Set<java.util.UUID> busy = new java.util.HashSet<>();
          for (NetworkService.Connection c : net.connections(o.id())) {
            busy.add(c.aInterfaceId());
            busy.add(c.bInterfaceId());
          }
          net.interfaces(o.id()).stream()
              .filter(x -> !busy.contains(x.id()))
              .forEach(port::addItem);
        });
    var cable = dev.homelabinv.desktop.components.Pickers.item(ctx, "connectCable");
    javax.swing.JTextField label = new javax.swing.JTextField();
    JPanel f = new JPanel(new MigLayout("wrap 2", "[right][grow,fill,260]"));
    f.add(new JLabel("From"));
    f.add(new JLabel(a.name()));
    f.add(new JLabel("Other item"));
    f.add(other);
    f.add(new JLabel("Its free port"));
    f.add(port);
    f.add(new JLabel("Cable (optional)"));
    f.add(cable);
    f.add(new JLabel("Label (blank = auto)"));
    f.add(label);
    while (JOptionPane.showConfirmDialog(
            owner,
            f,
            "Connect " + a.name(),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE)
        == JOptionPane.OK_OPTION) {
      if (!other.resolveTyped() || !cable.resolveTyped()) {
        continue;
      }
      try {
        NetworkService.Iface b = (NetworkService.Iface) port.getSelectedItem();
        if (b == null) {
          JOptionPane.showMessageDialog(owner, "Pick the other item and one of its free ports.");
          continue;
        }
        java.util.UUID cableId = cable.valueId();
        net.connect(ctx.actor(), a.id(), b.id(), cableId, label.getText(), null);
        after.run();
        return;
      } catch (dev.homelabinv.core.error.HomelabInvException ex) {
        JOptionPane.showMessageDialog(owner, ex.getMessage());
      }
    }
  }

  /** An image on the clipboard (Copy on a photo, SPEC-MENUS 7.6). */
  static final class ImageSelection implements java.awt.datatransfer.Transferable {
    private final Image image;

    ImageSelection(Image image) {
      this.image = image;
    }

    @Override
    public DataFlavor[] getTransferDataFlavors() {
      return new DataFlavor[] {DataFlavor.imageFlavor};
    }

    @Override
    public boolean isDataFlavorSupported(DataFlavor f) {
      return DataFlavor.imageFlavor.equals(f);
    }

    @Override
    public Object getTransferData(DataFlavor f)
        throws java.awt.datatransfer.UnsupportedFlavorException {
      if (!isDataFlavorSupported(f)) {
        throw new java.awt.datatransfer.UnsupportedFlavorException(f);
      }
      return image;
    }
  }
}
