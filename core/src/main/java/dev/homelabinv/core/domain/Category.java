package dev.homelabinv.core.domain;

import java.util.Map;
import java.util.UUID;

/** Item category (SPEC 2.2). */
public record Category(
    UUID id,
    String name,
    UUID parentId,
    String icon,
    String color,
    String tagPrefix,
    boolean consumable,
    boolean requiresSerial,
    UUID defaultTemplateDymoId,
    UUID defaultTemplateZebraId,
    int version,
    Map<String, String> builtinFields,
    boolean typesRequired,
    boolean typesMultiple) {

  /** Built-in field choices made on this category itself (FIXES F-01); never null. */
  public Category {
    builtinFields = builtinFields == null ? Map.of() : Map.copyOf(builtinFields);
  }

  /** Without built-in field choices: everything inherits (FIXES F-01). */
  public Category(
      UUID id,
      String name,
      UUID parentId,
      String icon,
      String color,
      String tagPrefix,
      boolean consumable,
      boolean requiresSerial,
      UUID defaultTemplateDymoId,
      UUID defaultTemplateZebraId,
      int version) {
    this(
        id,
        name,
        parentId,
        icon,
        color,
        tagPrefix,
        consumable,
        requiresSerial,
        defaultTemplateDymoId,
        defaultTemplateZebraId,
        version,
        Map.of(),
        false,
        false);
  }

  /** With built-in field choices, without types (FIXES F-01). */
  public Category(
      UUID id,
      String name,
      UUID parentId,
      String icon,
      String color,
      String tagPrefix,
      boolean consumable,
      boolean requiresSerial,
      UUID defaultTemplateDymoId,
      UUID defaultTemplateZebraId,
      int version,
      Map<String, String> builtinFields) {
    this(
        id,
        name,
        parentId,
        icon,
        color,
        tagPrefix,
        consumable,
        requiresSerial,
        defaultTemplateDymoId,
        defaultTemplateZebraId,
        version,
        builtinFields,
        false,
        false);
  }

  /** A copy with other type settings (FIXES F-02). */
  public Category withTypeSettings(boolean required, boolean multiple) {
    return new Category(
        id,
        name,
        parentId,
        icon,
        color,
        tagPrefix,
        consumable,
        requiresSerial,
        defaultTemplateDymoId,
        defaultTemplateZebraId,
        version,
        builtinFields,
        required,
        multiple);
  }

  /**
   * This category's own choice for {@code f}, or null to inherit. The serial number follows {@code
   * requires_serial}, which older clients still write: when it is set the field is Required, and a
   * stored "required" without it means an older client turned it off (Shown).
   */
  public FieldMode ownMode(BuiltinField f) {
    FieldMode m = FieldMode.fromDb(builtinFields.get(f.key()));
    if (f == BuiltinField.SERIAL_NUMBER) {
      if (requiresSerial) {
        return FieldMode.REQUIRED;
      }
      return m == FieldMode.REQUIRED ? FieldMode.SHOWN : m;
    }
    return m;
  }

  /** A copy with other default label templates. */
  public Category withDefaultTemplates(UUID dymo, UUID zebra) {
    return new Category(
        id,
        name,
        parentId,
        icon,
        color,
        tagPrefix,
        consumable,
        requiresSerial,
        dymo,
        zebra,
        version,
        builtinFields,
        typesRequired,
        typesMultiple);
  }

  /** A copy with other built-in field choices. */
  public Category withBuiltinFields(Map<String, String> b) {
    return new Category(
        id,
        name,
        parentId,
        icon,
        color,
        tagPrefix,
        consumable,
        requiresSerial,
        defaultTemplateDymoId,
        defaultTemplateZebraId,
        version,
        b,
        typesRequired,
        typesMultiple);
  }
}
