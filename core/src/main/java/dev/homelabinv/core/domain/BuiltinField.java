package dev.homelabinv.core.domain;

/**
 * The standard item fields a category can show, require or hide (FIXES F-01). Name, category,
 * status, condition and location are always shown, so they are not listed. {@code column} is the
 * items column checked for Required (null: the field can be shown or hidden, not required).
 */
public enum BuiltinField {
  MANUFACTURER("manufacturer", "Manufacturer", "manufacturer_id"),
  MODEL("model", "Model", "model"),
  PART_NUMBER("part_number", "Part number", "part_number"),
  SERIAL_NUMBER("serial_number", "Serial number", "serial_number"),
  HOSTNAME("hostname", "Hostname", "hostname"),
  PRIMARY_IP("primary_ip", "Primary IP", "primary_ip"),
  OS("os", "OS", "os"),
  FIRMWARE("firmware", "Firmware", "firmware"),
  POWER_DRAW("power_draw", "Power draw", "power_draw_w"),
  RACK_POSITION("rack_position", "Rack position", null),
  INTERFACES("interfaces", "Interfaces / MACs", null),
  QUANTITY("quantity", "Quantity + unit", null);

  private final String key;
  private final String label;
  private final String column;

  BuiltinField(String key, String label, String column) {
    this.key = key;
    this.label = label;
    this.column = column;
  }

  /** The key in {@code categories.builtin_fields}. */
  public String key() {
    return key;
  }

  public String label() {
    return label;
  }

  /** The items column, or null when the field can't be required. */
  public String column() {
    return column;
  }

  public boolean requirable() {
    return column != null;
  }

  public static BuiltinField byKey(String key) {
    for (BuiltinField f : values()) {
      if (f.key.equals(key)) {
        return f;
      }
    }
    return null;
  }
}
