package dev.homelabinv.core.service;

import dev.homelabinv.core.domain.BuiltinField;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.FieldMode;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What a category puts on the item form (FIXES F-01): each built-in field's mode and the custom
 * fields, both with inheritance resolved. {@code inheritedModes} lists built-in fields whose mode
 * comes from a parent (or the default); {@code owner} says which category defines each custom field
 * key, so the editor can mark inherited ones and offer Reset to parent.
 */
public record CategoryForm(
    Category category,
    Map<BuiltinField, FieldMode> modes,
    Set<BuiltinField> inheritedModes,
    List<CustomFieldDef> fields,
    Map<String, UUID> owner) {

  public FieldMode mode(BuiltinField f) {
    return modes.getOrDefault(f, FieldMode.SHOWN);
  }

  public boolean shown(BuiltinField f) {
    return mode(f) != FieldMode.HIDDEN;
  }

  public boolean inherited(String fieldKey) {
    UUID o = owner.get(fieldKey);
    return o != null && !o.equals(category.id());
  }

  /**
   * Resolves built-in modes along {@code chain}, self first: the nearest own choice wins; with
   * none, Shown, except Quantity, which follows the category's consumable flag.
   */
  public static Map<BuiltinField, FieldMode> resolve(
      List<Category> chain, Set<BuiltinField> inheritedOut) {
    Map<BuiltinField, FieldMode> out = new EnumMap<>(BuiltinField.class);
    Category self = chain.get(0);
    for (BuiltinField f : BuiltinField.values()) {
      FieldMode m = null;
      for (int i = 0; i < chain.size() && m == null; i++) {
        m = chain.get(i).ownMode(f);
        if (m != null && i > 0 && inheritedOut != null) {
          inheritedOut.add(f);
        }
      }
      if (m == null) {
        if (inheritedOut != null) {
          inheritedOut.add(f);
        }
        m =
            f == BuiltinField.QUANTITY
                ? (self.consumable() ? FieldMode.SHOWN : FieldMode.HIDDEN)
                : FieldMode.SHOWN;
      }
      out.put(f, m);
    }
    return out;
  }

  /** Custom fields along {@code chain} (self first) with a child's key overriding a parent's. */
  static List<CustomFieldDef> merge(
      List<List<CustomFieldDef>> ownFieldsSelfFirst, Map<String, UUID> ownerOut) {
    Map<String, CustomFieldDef> byKey = new LinkedHashMap<>();
    for (int i = ownFieldsSelfFirst.size() - 1; i >= 0; i--) {
      for (CustomFieldDef d : ownFieldsSelfFirst.get(i)) {
        byKey.put(d.key(), d);
        if (ownerOut != null) {
          ownerOut.put(d.key(), d.categoryId());
        }
      }
    }
    List<CustomFieldDef> out = new ArrayList<>(byKey.values());
    out.sort(
        java.util.Comparator.comparingInt(CustomFieldDef::sortOrder)
            .thenComparing(CustomFieldDef::key));
    return out;
  }
}
