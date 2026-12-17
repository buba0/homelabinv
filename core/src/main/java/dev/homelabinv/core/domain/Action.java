package dev.homelabinv.core.domain;

/** Everything a role may or may not do (SPEC 14.3). Checked in services by Permissions. */
public enum Action {
  // viewer and up
  VIEW,
  EXPORT_CSV,
  PRINT_LABELS,
  // editor and up
  EDIT_ITEMS,
  EDIT_LOCATIONS,
  CHANGE_STATUS,
  EDIT_NOTES,
  EDIT_FILES,
  EDIT_LOANS,
  EDIT_STOCK,
  RUN_AUDITS,
  EDIT_PURCHASES,
  EDIT_MAINTENANCE,
  SOFT_DELETE,
  /** Add a field to a category (FIXES B-04, SPEC-MENUS 9.5); changing or deleting stays admin. */
  ADD_CUSTOM_FIELDS,
  /**
   * Create categories, edit their names and defaults, hide them (SPEC-MENUS 9.5). Moving, merging,
   * deleting and changing field types stay admin (MANAGE_CATEGORIES / MANAGE_CUSTOM_FIELDS).
   */
  EDIT_CATEGORIES,
  /**
   * Reassign, swap or claim printed labels, mark labels printed or missing, undo one's own
   * reassignment within 24 hours (LABEL-REASSIGN 9.2).
   */
  REASSIGN_LABELS,
  // admin only
  /**
   * Adopt a never-issued code, reuse a retired one, bring back a voided pool tag, undo any
   * reassignment (LABEL-REASSIGN 9.2).
   */
  ADMIN_LABELS,
  RESTORE_OR_PURGE,
  STATUS_OVERRIDE,
  MANAGE_CATEGORIES,
  MANAGE_CUSTOM_FIELDS,
  MANAGE_LABEL_TEMPLATES,
  MANAGE_PRINTERS,
  MANAGE_AGENTS,
  MANAGE_USERS,
  MANAGE_SETTINGS,
  MANAGE_NOTIFICATIONS,
  MANAGE_WEBHOOKS,
  IMPORT_CSV;

  /** Lowest role that may perform this action. */
  public Role minimumRole() {
    return switch (this) {
      case VIEW, EXPORT_CSV, PRINT_LABELS -> Role.VIEWER;
      case EDIT_ITEMS,
          EDIT_LOCATIONS,
          CHANGE_STATUS,
          EDIT_NOTES,
          EDIT_FILES,
          EDIT_LOANS,
          EDIT_STOCK,
          RUN_AUDITS,
          EDIT_PURCHASES,
          EDIT_MAINTENANCE,
          SOFT_DELETE,
          ADD_CUSTOM_FIELDS,
          EDIT_CATEGORIES,
          REASSIGN_LABELS ->
          Role.EDITOR;
      default -> Role.ADMIN;
    };
  }
}
