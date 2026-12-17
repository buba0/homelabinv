package dev.homelabinv.core.domain;

import java.util.List;
import java.util.UUID;

/** A category's custom field (SPEC 2.3). {@code options} is empty unless select/multi_select. */
public record CustomFieldDef(
    UUID id,
    UUID categoryId,
    String key,
    String label,
    FieldType type,
    String unit,
    List<String> options,
    boolean required,
    boolean showOnLabel,
    boolean showInList,
    int sortOrder,
    int version,
    Object defaultValue,
    String groupName,
    String helpText,
    boolean showOnCreate,
    UUID typeId) {

  /** Without the FIXES F-01 extras: no default, group or help, shown in Add Item. */
  public CustomFieldDef(
      UUID id,
      UUID categoryId,
      String key,
      String label,
      FieldType type,
      String unit,
      List<String> options,
      boolean required,
      boolean showOnLabel,
      boolean showInList,
      int sortOrder,
      int version) {
    this(
        id,
        categoryId,
        key,
        label,
        type,
        unit,
        options,
        required,
        showOnLabel,
        showInList,
        sortOrder,
        version,
        null,
        null,
        null,
        true,
        null);
  }

  /** Without a type restriction (FIXES F-01 shape). */
  public CustomFieldDef(
      UUID id,
      UUID categoryId,
      String key,
      String label,
      FieldType type,
      String unit,
      List<String> options,
      boolean required,
      boolean showOnLabel,
      boolean showInList,
      int sortOrder,
      int version,
      Object defaultValue,
      String groupName,
      String helpText,
      boolean showOnCreate) {
    this(
        id,
        categoryId,
        key,
        label,
        type,
        unit,
        options,
        required,
        showOnLabel,
        showInList,
        sortOrder,
        version,
        defaultValue,
        groupName,
        helpText,
        showOnCreate,
        null);
  }

  /** A copy for another category (Copy fields from…, overriding an inherited field). */
  public CustomFieldDef forCategory(UUID otherCategory) {
    return new CustomFieldDef(
        null,
        otherCategory,
        key,
        label,
        type,
        unit,
        options,
        required,
        showOnLabel,
        showInList,
        sortOrder,
        0,
        defaultValue,
        groupName,
        helpText,
        showOnCreate,
        null); // a type belongs to one category, so a copy is for every type
  }
}
