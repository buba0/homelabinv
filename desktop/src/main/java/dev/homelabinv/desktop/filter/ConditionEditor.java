package dev.homelabinv.desktop.filter;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.filter.Cmp;
import dev.homelabinv.core.filter.DateValue;
import dev.homelabinv.core.filter.Field;
import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import dev.homelabinv.core.filter.FieldRegistry;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Picker;
import dev.homelabinv.desktop.components.Pickers;
import dev.homelabinv.desktop.util.Background;
import java.awt.Component;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.miginfocom.swing.MigLayout;

/**
 * One condition: field (optional combo, for the builder), operator (only the type's operators,
 * FILTERS.md 3.1) and a value editor matching the type: pickers for locations, categories and items
 * (F-05), a checklist for choices, relative or absolute dates, numbers, text. {@link #cond()} is
 * null while the condition isn't finished (4.2).
 */
public final class ConditionEditor extends JPanel {
  private static final long serialVersionUID = 1L;

  private final transient AppContext ctx;
  private final transient FieldRegistry registry;
  private final String name;
  private final JComboBox<Field> fieldCombo;
  private final JComboBox<Cmp> opCombo = new JComboBox<>();
  private final JPanel valueHolder = new JPanel(new MigLayout("insets 0, gap 4", "[grow,fill]"));
  private final JCheckBox inside = new JCheckBox("including inside", true);
  private final transient List<Runnable> listeners = new ArrayList<>();
  private transient Field field;
  private transient Value value;
  private boolean quiet;

  public ConditionEditor(AppContext ctx, FieldRegistry registry, boolean withField, String name) {
    super(new MigLayout("insets 0, gap 4, hidemode 3", "[][][grow,fill][]"));
    this.ctx = ctx;
    this.registry = registry;
    this.name = name;
    setName(name);
    setOpaque(false);
    valueHolder.setOpaque(false);
    if (withField) {
      DefaultComboBoxModel<Field> m = new DefaultComboBoxModel<>();
      registry.grouped().values().forEach(l -> l.forEach(m::addElement));
      fieldCombo = new JComboBox<>(m);
      fieldCombo.setName(name + "Field");
      fieldCombo.setMaximumRowCount(20);
      fieldCombo.setRenderer(
          new DefaultListCellRenderer() {
            private static final long serialVersionUID = 1L;

            @Override
            public Component getListCellRendererComponent(
                JList<?> l, Object v, int i, boolean s, boolean f) {
              super.getListCellRendererComponent(l, v, i, s, f);
              if (v instanceof Field fl) {
                setText(i < 0 ? fl.label() : fl.group() + " › " + fl.label());
              }
              return this;
            }
          });
      fieldCombo.setSelectedIndex(-1);
      fieldCombo.addActionListener(
          e -> {
            if (!quiet && fieldCombo.getSelectedItem() instanceof Field f && f != field) {
              setField(f);
            }
          });
      add(fieldCombo, "w 150:190");
    } else {
      fieldCombo = null;
    }
    opCombo.setName(name + "Op");
    opCombo.setRenderer(
        new DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof Cmp c) {
              setText(c.label());
            }
            return this;
          }
        });
    opCombo.addActionListener(
        e -> {
          if (!quiet) {
            opChanged();
          }
        });
    inside.setName(name + "Inside");
    inside.setOpaque(false);
    inside.addActionListener(e -> fire());
    add(opCombo, "w 110:140");
    add(valueHolder, "growx, w 200:320");
    add(inside);
    inside.setVisible(false);
  }

  public void onChange(Runnable r) {
    listeners.add(r);
  }

  private transient Supplier<dev.homelabinv.core.filter.FilterSpec> facets;

  /**
   * Shows value counts in checklists ("In stock (412)", FILTERS 2.2, 8.6) for the list's filter
   * {@code current} (read on the EDT when the checklist is built) without this field's own
   * condition. Call before {@link #setField}. Null: no counts.
   */
  public void setFacets(Supplier<dev.homelabinv.core.filter.FilterSpec> current) {
    facets = current;
  }

  private void fire() {
    if (!quiet) {
      listeners.forEach(Runnable::run);
    }
  }

  public Field field() {
    return field;
  }

  /** Sets the field; keeps the operator when valid, else the field's default (4.2). */
  public void setField(Field f) {
    Cmp keep = (Cmp) opCombo.getSelectedItem();
    Object keepValue = value == null ? null : value.get();
    Field old = field;
    field = f;
    quiet = true;
    try {
      if (fieldCombo != null) {
        fieldCombo.setSelectedItem(f);
      }
      DefaultComboBoxModel<Cmp> m = new DefaultComboBoxModel<>();
      for (Cmp c : Cmp.values()) {
        if (f.accepts(c)) {
          m.addElement(c);
        }
      }
      opCombo.setModel(m);
      Cmp op = keep != null && f.accepts(keep) ? keep : f.type().dflt;
      opCombo.setSelectedItem(op);
    } finally {
      quiet = false;
    }
    boolean tree = f.type() == Type.REF && (f.ref() == Ref.LOCATION || f.ref() == Ref.CATEGORY);
    inside.setVisible(tree);
    buildValue();
    if (old != null && old.type() == f.type() && old.ref() == f.ref() && keepValue != null) {
      value.set(keepValue);
    }
    fire();
  }

  private void opChanged() {
    Object keep = value == null ? null : value.get();
    String before = value == null ? "" : value.kind();
    buildValue();
    if (keep != null && before.equals(value.kind())) {
      value.set(keep);
    }
    fire();
  }

  /** Shows {@code c} (field, operator, value, NOT is the caller's). */
  public void setCond(Cond c) {
    Field f = registry.byKey(c.field()).orElse(null);
    if (f == null) {
      return;
    }
    quiet = true;
    try {
      opCombo.setSelectedItem(null);
    } finally {
      quiet = false;
    }
    field = null;
    setField(f);
    quiet = true;
    try {
      opCombo.setSelectedItem(c.cmp());
    } finally {
      quiet = false;
    }
    buildValue();
    if (c.value() != null) {
      value.set(c.value());
    }
    inside.setSelected(!c.opts().containsKey("inside") || c.opt("inside"));
    fire();
  }

  public Cmp op() {
    return (Cmp) opCombo.getSelectedItem();
  }

  public void setOp(Cmp c) {
    opCombo.setSelectedItem(c);
  }

  /** The finished condition, or null while something is missing. */
  public Cond cond() {
    if (field == null || op() == null) {
      return null;
    }
    Cmp op = op();
    Object v = op.unary() ? null : value.get();
    if (!op.unary() && v == null) {
      return null;
    }
    Map<String, Object> opts = new LinkedHashMap<>();
    if (inside.isVisible()) {
      opts.put("inside", inside.isSelected());
    }
    return new Cond(field.key(), op, v, opts, false);
  }

  public boolean complete() {
    return cond() != null;
  }

  /** The component to focus first: the value, else the operator. */
  public JComponent focusTarget() {
    if (field == null && fieldCombo != null) {
      return fieldCombo;
    }
    JComponent t = value == null ? null : value.focus();
    return t != null ? t : opCombo;
  }

  public JComboBox<Field> fieldCombo() {
    return fieldCombo;
  }

  public JComboBox<Cmp> opCombo() {
    return opCombo;
  }

  // ---------------------------------------------------------------- value editors

  /** A value editor: its component, its value (null = not finished) and a setter. */
  private interface Value {
    JComponent comp();

    Object get();

    void set(Object v);

    String kind();

    default JComponent focus() {
      return comp();
    }
  }

  private void buildValue() {
    valueHolder.removeAll();
    value = valueFor(field, op());
    valueHolder.add(value.comp(), "growx");
    valueHolder.revalidate();
    valueHolder.repaint();
    revalidate();
    repaint();
  }

  private Value valueFor(Field f, Cmp op) {
    if (f == null || op == null || op.unary()) {
      return none();
    }
    return switch (f.type()) {
      case TEXT, WORDS -> op == Cmp.ANY_OF || f.type() == Type.WORDS ? textList() : text();
      case NUMBER, MONEY, COUNT -> op == Cmp.BETWEEN ? range("number") : number();
      case DATE ->
          switch (op) {
            case LAST, NEXT, AGO, AHEAD -> rel();
            case THIS -> thisPeriod();
            case BETWEEN -> range("date");
            default -> date();
          };
      case CHOICE -> checklist(f);
      case TAGS -> f.choices() != null ? checklist(f) : textList();
      case REF -> op == Cmp.ANY_OF || op == Cmp.NONE_OF ? refMany(f) : refOne(f);
      case YESNO, EXISTS -> none();
    };
  }

  private Value none() {
    JLabel l = new JLabel("");
    return new Value() {
      public JComponent comp() {
        return l;
      }

      public Object get() {
        return null;
      }

      public void set(Object v) {}

      public String kind() {
        return "none";
      }

      public JComponent focus() {
        return null;
      }
    };
  }

  private JTextField field(String suffix) {
    JTextField t = new JTextField(14);
    t.setName(name + suffix);
    t.getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                fire();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                fire();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {}
            });
    return t;
  }

  private Value text() {
    JTextField t = field("Value");
    return new Value() {
      public JComponent comp() {
        return t;
      }

      public Object get() {
        String s = t.getText().trim();
        return s.isEmpty() ? null : s;
      }

      public void set(Object v) {
        List<String> vs = ChipText.values(v);
        t.setText(String.join(", ", vs));
      }

      public String kind() {
        return "text";
      }
    };
  }

  private Value textList() {
    JTextField t = field("Value");
    t.setToolTipText("Several values: separate with commas");
    return new Value() {
      public JComponent comp() {
        return t;
      }

      public Object get() {
        List<String> out = new ArrayList<>();
        for (String s : t.getText().split("[,\\n]")) {
          if (!s.isBlank()) {
            out.add(s.trim());
          }
        }
        return out.isEmpty() ? null : out;
      }

      public void set(Object v) {
        t.setText(String.join(", ", ChipText.values(v)));
      }

      public String kind() {
        return "text";
      }
    };
  }

  private static boolean isNumber(String s) {
    try {
      new BigDecimal(s.trim().replace(',', '.'));
      return true;
    } catch (NumberFormatException e) {
      return false;
    }
  }

  private Value number() {
    JTextField t = field("Value");
    t.setColumns(8);
    return new Value() {
      public JComponent comp() {
        return t;
      }

      public Object get() {
        String s = t.getText().trim();
        return s.isEmpty() || !isNumber(s) ? null : s.replace(',', '.');
      }

      public void set(Object v) {
        List<String> vs = ChipText.values(v);
        t.setText(vs.isEmpty() ? "" : vs.get(0));
      }

      public String kind() {
        return "number";
      }
    };
  }

  private Value date() {
    JTextField t = field("Value");
    t.setColumns(10);
    t.setToolTipText("A date (2025-03-01), a month (2025-03) or a year (2025)");
    t.putClientProperty("JTextField.placeholderText", "2025-03-01");
    return new Value() {
      public JComponent comp() {
        return t;
      }

      public Object get() {
        String s = t.getText().trim();
        return s.isEmpty() || !(DateValue.isDate(s) || s.equalsIgnoreCase("today")) ? null : s;
      }

      public void set(Object v) {
        List<String> vs = ChipText.values(v);
        t.setText(vs.isEmpty() ? "" : vs.get(0));
      }

      public String kind() {
        return "date";
      }
    };
  }

  private Value range(String what) {
    JTextField a = field("From");
    JTextField b = field("To");
    a.setColumns(8);
    b.setColumns(8);
    JPanel p = new JPanel(new MigLayout("insets 0, gap 4", "[grow,fill][][grow,fill]"));
    p.setOpaque(false);
    p.add(a);
    p.add(new JLabel("and"));
    p.add(b);
    java.util.function.Predicate<String> ok =
        what.equals("date") ? DateValue::isDate : ConditionEditor::isNumber;
    return new Value() {
      public JComponent comp() {
        return p;
      }

      public Object get() {
        String x = a.getText().trim();
        String y = b.getText().trim();
        return x.isEmpty() || y.isEmpty() || !ok.test(x) || !ok.test(y) ? null : List.of(x, y);
      }

      public void set(Object v) {
        List<String> vs = ChipText.values(v);
        a.setText(vs.isEmpty() ? "" : vs.get(0));
        b.setText(vs.size() < 2 ? "" : vs.get(1));
      }

      public String kind() {
        return "range-" + what;
      }

      public JComponent focus() {
        return a;
      }
    };
  }

  private static final String[] UNITS = {"days", "weeks", "months", "years"};

  private Value rel() {
    JSpinner n = new JSpinner(new SpinnerNumberModel(30, 1, 99_999, 1));
    n.setName(name + "Amount");
    JComboBox<String> unit = new JComboBox<>(UNITS);
    unit.setName(name + "Unit");
    n.addChangeListener(e -> fire());
    unit.addActionListener(e -> fire());
    JPanel p = new JPanel(new MigLayout("insets 0, gap 4", "[60!][]"));
    p.setOpaque(false);
    p.add(n);
    p.add(unit);
    return new Value() {
      public JComponent comp() {
        return p;
      }

      public Object get() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("n", ((Number) n.getValue()).intValue());
        m.put("unit", String.valueOf(((String) unit.getSelectedItem()).charAt(0)));
        return m;
      }

      public void set(Object v) {
        DateValue.Rel r = null;
        if (v instanceof Map<?, ?> m && m.get("n") != null && m.get("unit") != null) {
          try {
            r =
                new DateValue.Rel(
                    Integer.parseInt(String.valueOf(m.get("n"))),
                    String.valueOf(m.get("unit")).charAt(0));
          } catch (RuntimeException e) {
            r = null;
          }
        } else if (v != null) {
          r = DateValue.parseRel(String.valueOf(v));
        }
        if (r != null) {
          n.setValue(r.n());
          for (String u : UNITS) {
            if (u.charAt(0) == r.unit()) {
              unit.setSelectedItem(u);
            }
          }
        }
      }

      public String kind() {
        return "rel";
      }

      public JComponent focus() {
        return ((JSpinner.DefaultEditor) n.getEditor()).getTextField();
      }
    };
  }

  private Value thisPeriod() {
    JComboBox<String> c = new JComboBox<>(new String[] {"week", "month", "year"});
    c.setName(name + "Period");
    c.setSelectedItem("month");
    c.addActionListener(e -> fire());
    return new Value() {
      public JComponent comp() {
        return c;
      }

      public Object get() {
        return c.getSelectedItem();
      }

      public void set(Object v) {
        List<String> vs = ChipText.values(v);
        if (!vs.isEmpty()) {
          c.setSelectedItem(vs.get(0));
        }
      }

      public String kind() {
        return "this";
      }
    };
  }

  /** Choice values (FILTERS 2.2): a checklist, loaded off the EDT. */
  private Value checklist(Field f) {
    JPanel boxes = new JPanel(new MigLayout("insets 2, gap 0, wrap 1"));
    boxes.setName(name + "Checklist");
    boxes.setOpaque(false);
    JScrollPane sp = new JScrollPane(boxes);
    sp.setBorder(javax.swing.BorderFactory.createEmptyBorder());
    sp.setPreferredSize(new java.awt.Dimension(220, 130));
    Map<String, JCheckBox> byKey = new LinkedHashMap<>();
    List<String> pending = new ArrayList<>();
    boxes.add(new JLabel("Loading…"));
    Background.run(
        () -> FilterWork.with(ctx.db(), registry, t -> t.resolver().choices(f)),
        list -> {
          boxes.removeAll();
          for (Choice c : list) {
            JCheckBox b = new JCheckBox(c.label());
            b.setName(name + "Choice:" + c.key());
            b.setOpaque(false);
            b.setSelected(pending.stream().anyMatch(p -> p.equalsIgnoreCase(c.key())));
            b.addActionListener(e -> fire());
            byKey.put(c.key(), b);
            boxes.add(b);
          }
          if (list.isEmpty()) {
            boxes.add(new JLabel("No values yet"));
          }
          boxes.revalidate();
          boxes.repaint();
          fire();
          counts(f, list, byKey);
        },
        e -> {
          boxes.removeAll();
          boxes.add(new JLabel("Couldn't load the values"));
          boxes.revalidate();
        });
    return new Value() {
      public JComponent comp() {
        return sp;
      }

      public Object get() {
        if (byKey.isEmpty()) {
          return pending.isEmpty() ? null : List.copyOf(pending);
        }
        List<String> out = new ArrayList<>();
        byKey.forEach(
            (k, b) -> {
              if (b.isSelected()) {
                out.add(k);
              }
            });
        return out.isEmpty() ? null : out;
      }

      public void set(Object v) {
        pending.clear();
        pending.addAll(ChipText.values(v));
        byKey.forEach(
            (k, b) -> b.setSelected(pending.stream().anyMatch(p -> p.equalsIgnoreCase(k))));
      }

      public String kind() {
        return "choice";
      }

      public JComponent focus() {
        return byKey.isEmpty() ? sp : byKey.values().iterator().next();
      }
    };
  }

  /**
   * Facet counts next to each choice, off the EDT; the boxes stay the same (only their text
   * changes), so a box picked meanwhile stays picked.
   */
  private void counts(Field f, List<Choice> list, Map<String, JCheckBox> byKey) {
    if (facets == null
        || list.isEmpty()
        || list.size() > dev.homelabinv.core.filter.ListFilterService.MAX_FACETS) {
      return;
    }
    dev.homelabinv.core.filter.FilterSpec current = facets.get();
    if (current == null) {
      return;
    }
    List<String> keys = list.stream().map(Choice::key).toList();
    String screen = registry.screen();
    Background.run(
        () ->
            new dev.homelabinv.core.filter.ListFilterService(ctx.db())
                .facets(screen, current, f.key(), keys),
        n -> {
          for (Choice c : list) {
            JCheckBox b = byKey.get(c.key());
            Integer k = n.get(c.key());
            if (b != null && k != null) {
              b.setText(c.label() + " (" + ChipText.number(k) + ")");
            }
          }
        },
        e -> {}); // counts are a hint: none when they fail
  }

  /** A picked reference: id plus what to show. */
  private record Picked(String id, String label) {
    @Override
    public String toString() {
      return label;
    }
  }

  /**
   * One reference picker for a field: location / category / item pickers (F-05), a combo of names
   * for users and label templates. Calls {@code onPick} with the picked value.
   */
  private JComponent picker(Field f, String suffix, Consumer<Picked> onPick, Supplier<Picked> now) {
    String pn = name + suffix;
    switch (f.ref()) {
      case LOCATION -> {
        Picker<Location> p = Pickers.location(ctx, pn);
        p.onChange(l -> onPick.accept(l == null ? null : new Picked(l.id().toString(), l.code())));
        return p;
      }
      case ITEM -> {
        Picker<Item> p = Pickers.item(ctx, pn);
        p.onChange(
            i -> onPick.accept(i == null ? null : new Picked(i.id().toString(), i.assetTag())));
        return p;
      }
      case CATEGORY -> {
        JPanel holder = new JPanel(new MigLayout("insets 0", "[grow,fill]"));
        holder.setOpaque(false);
        holder.add(new JLabel("Loading…"));
        Background.run(
            () -> {
              CategoryService cs = new CategoryService(ctx.db());
              java.util.Set<UUID> hidden = cs.hidden();
              return cs.list().stream().filter(c -> !hidden.contains(c.id())).toList();
            },
            cats -> {
              Picker<Category> p = Pickers.category(ctx, pn, cats);
              p.onChange(
                  c -> onPick.accept(c == null ? null : new Picked(c.id().toString(), c.name())));
              Picked cur = now.get();
              if (cur != null) {
                cats.stream()
                    .filter(c -> c.id().toString().equals(cur.id()))
                    .findFirst()
                    .ifPresent(p::setValue);
              }
              holder.removeAll();
              holder.add(p);
              holder.revalidate();
              holder.repaint();
            },
            e -> {});
        return holder;
      }
      default -> {
        JComboBox<Picked> c = new JComboBox<>();
        c.setName(pn);
        String sql =
            f.ref() == Ref.USER
                ? "SELECT id, username AS n FROM app_users ORDER BY username"
                : "SELECT id, name AS n FROM label_templates ORDER BY name";
        Background.run(
            () ->
                ctx.db()
                    .jdbi()
                    .withHandle(
                        h ->
                            h.createQuery(sql)
                                .map(
                                    (rs, x) ->
                                        new Picked(
                                            dev.homelabinv.core.repo.mapper.UuidArgumentFactory
                                                .fromBytes(rs.getBytes("id"))
                                                .toString(),
                                            rs.getString("n")))
                                .list()),
            list -> {
              Picked cur = now.get();
              list.forEach(c::addItem);
              c.setSelectedIndex(-1);
              if (cur != null) {
                list.stream()
                    .filter(p -> p.id().equals(cur.id()))
                    .findFirst()
                    .ifPresent(c::setSelectedItem);
              }
              c.addActionListener(e -> onPick.accept((Picked) c.getSelectedItem()));
            },
            e -> {});
        return c;
      }
    }
  }

  /** Loads the names of picked ids (editing an existing condition). */
  private void names(Field f, List<String> ids, Consumer<List<Picked>> then) {
    Background.run(
        () -> {
          List<Picked> out = new ArrayList<>();
          for (String id : ids) {
            UUID u;
            try {
              u = UUID.fromString(id);
            } catch (IllegalArgumentException e) {
              continue;
            }
            String label =
                FilterWork.with(ctx.db(), registry, t -> t.resolver().name(f.ref(), u))
                    .orElse("(deleted)");
            out.add(new Picked(id, label));
          }
          return out;
        },
        then,
        e -> {});
  }

  private Value refOne(Field f) {
    Picked[] cur = {null};
    JComponent[] holder = {null};
    JPanel p = new JPanel(new MigLayout("insets 0", "[grow,fill]"));
    p.setOpaque(false);
    Consumer<Picked> pick =
        v -> {
          cur[0] = v;
          fire();
        };
    holder[0] = picker(f, "Value", pick, () -> cur[0]);
    p.add(holder[0]);
    return new Value() {
      public JComponent comp() {
        return p;
      }

      public Object get() {
        return cur[0] == null ? null : cur[0].id();
      }

      @SuppressWarnings("unchecked")
      public void set(Object v) {
        List<String> ids = ChipText.values(v);
        if (ids.isEmpty()) {
          return;
        }
        cur[0] = new Picked(ids.get(0), "…");
        // show it in the picker
        Background.run(
            () -> {
              UUID id = UUID.fromString(ids.get(0));
              return switch (f.ref()) {
                case LOCATION -> new LocationService(ctx.db()).get(id);
                case ITEM -> new ItemService(ctx.db()).get(id);
                default -> null;
              };
            },
            o -> {
              if (o != null && holder[0] instanceof Picker<?> pk) {
                ((Picker<Object>) pk).setValue(o);
              }
            },
            e -> {});
      }

      public String kind() {
        return "ref";
      }

      public JComponent focus() {
        return holder[0] instanceof Picker<?> pk ? pk.field() : holder[0];
      }
    };
  }

  private Value refMany(Field f) {
    DefaultListModel<Picked> picked = new DefaultListModel<>();
    JList<Picked> list = new JList<>(picked);
    list.setName(name + "Picked");
    list.setVisibleRowCount(3);
    JButton remove = new JButton("Remove");
    remove.setName(name + "RemovePicked");
    remove.addActionListener(
        e -> {
          for (Picked p : list.getSelectedValuesList()) {
            picked.removeElement(p);
          }
          fire();
        });
    JComponent pk =
        picker(
            f,
            "Value",
            v -> {
              if (v != null) {
                boolean dup = false;
                for (int i = 0; i < picked.size(); i++) {
                  dup |= picked.get(i).id().equals(v.id());
                }
                if (!dup) {
                  picked.addElement(v);
                }
                fire();
              }
            },
            () -> null);
    JPanel p = new JPanel(new MigLayout("insets 0, gap 2, wrap 1", "[grow,fill]"));
    p.setOpaque(false);
    p.add(pk);
    p.add(new JScrollPane(list), "h 50:60");
    p.add(remove, "growx 0");
    return new Value() {
      public JComponent comp() {
        return p;
      }

      public Object get() {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < picked.size(); i++) {
          out.add(picked.get(i).id());
        }
        return out.isEmpty() ? null : out;
      }

      public void set(Object v) {
        picked.clear();
        List<String> ids = ChipText.values(v);
        ids.forEach(id -> picked.addElement(new Picked(id, "…")));
        names(
            f,
            ids,
            l -> {
              picked.clear();
              l.forEach(picked::addElement);
            });
      }

      public String kind() {
        return "refs";
      }

      public JComponent focus() {
        return pk instanceof Picker<?> pp ? pp.field() : pk;
      }
    };
  }
}
