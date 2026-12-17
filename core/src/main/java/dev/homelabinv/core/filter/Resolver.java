package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.util.AssetTags;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/**
 * Turns names typed in the text syntax into ids (locations by code or name, categories by name,
 * items by tag code, users by username, templates by name) and back for printing (FILTERS 8.1:
 * stored by id, so renaming a location doesn't break a view).
 */
public interface Resolver {
  Optional<UUID> id(Field.Ref ref, String typed);

  Optional<String> name(Field.Ref ref, UUID id);

  List<Choice> choices(Field f);

  /** Whether {@code id} still exists (not deleted). Without a database: always. FILTERS 8.5. */
  default boolean exists(Field.Ref ref, UUID id) {
    return true;
  }

  /**
   * Parses a filter typed for another screen (Activity's "item matches", FILTERS 7.1). Without a
   * database it can't be done.
   */
  default FilterSpec parse(String screen, String text) {
    throw new FilterException("A sub-filter needs the database.");
  }

  /** Another screen's fields (with custom fields when there is a database). */
  default Optional<FieldRegistry> registry(String screen) {
    return Optional.empty();
  }

  /** No database: refs can't be resolved, choices are only the fixed ones. For syntax checks. */
  Resolver NONE =
      new Resolver() {
        @Override
        public Optional<UUID> id(Field.Ref ref, String typed) {
          try {
            return Optional.of(UUID.fromString(typed));
          } catch (IllegalArgumentException e) {
            return Optional.empty();
          }
        }

        @Override
        public Optional<String> name(Field.Ref ref, UUID id) {
          return Optional.empty();
        }

        @Override
        public List<Choice> choices(Field f) {
          if (f.choices() == null) {
            return List.of();
          }
          try {
            return f.choices().apply(null);
          } catch (RuntimeException e) {
            return List.of();
          }
        }
      };

  /** Resolves against the database on {@code h}. */
  static Resolver of(Handle h) {
    return new Resolver() {
      @Override
      public Optional<UUID> id(Field.Ref ref, String typed) {
        String t = typed.trim();
        try {
          return Optional.of(UUID.fromString(t));
        } catch (IllegalArgumentException e) {
          // a name or a code
        }
        return switch (ref) {
          case LOCATION ->
              first(
                      h,
                      "SELECT id FROM locations WHERE deleted_at IS NULL AND (code = :t OR name = :t)"
                          + " ORDER BY code = :t DESC, depth LIMIT 1",
                      t,
                      t)
                  .or(
                      () -> {
                        // a short code ("RACKA") when only one location has it
                        List<UUID> ids =
                            h.createQuery(
                                    "SELECT id FROM locations WHERE deleted_at IS NULL AND short_code = :t")
                                .bind("t", t)
                                .mapTo(UUID.class)
                                .list();
                        return ids.size() == 1 ? Optional.of(ids.get(0)) : Optional.empty();
                      });
          case CATEGORY ->
              first(
                      h,
                      "SELECT id FROM categories WHERE deleted_at IS NULL AND name = :t LIMIT 1",
                      t,
                      t)
                  .or(
                      () ->
                          first(
                              h,
                              "SELECT id FROM categories WHERE deleted_at IS NULL AND name LIKE :t"
                                  + " ORDER BY name LIMIT 1",
                              t.replace("%", "\\%").replace("_", "\\_") + "%",
                              t));
          case ITEM -> {
            int digits = dev.homelabinv.core.service.ItemService.tagDigits(h);
            String code = AssetTags.normalise(t, digits).orElse(t.toUpperCase(Locale.ROOT));
            yield first(
                h, "SELECT id FROM items WHERE asset_tag = :t AND deleted_at IS NULL", code, t);
          }
          case USER ->
              first(
                  h,
                  "SELECT id FROM app_users WHERE username = :t OR display_name = :t LIMIT 1",
                  t,
                  t);
          case TEMPLATE -> first(h, "SELECT id FROM label_templates WHERE name = :t LIMIT 1", t, t);
          case NONE -> Optional.empty();
        };
      }

      @Override
      public boolean exists(Field.Ref ref, UUID id) {
        String table =
            switch (ref) {
              case LOCATION -> "locations";
              case CATEGORY -> "categories";
              case ITEM -> "items";
              case USER -> "app_users";
              case TEMPLATE -> "label_templates";
              case NONE -> null;
            };
        return table == null
            || h.createQuery(
                        "SELECT COUNT(*) FROM " + table + " WHERE id = :i AND deleted_at IS NULL")
                    .bind("i", id)
                    .mapTo(Integer.class)
                    .one()
                > 0;
      }

      @Override
      public Optional<String> name(Field.Ref ref, UUID id) {
        String sql =
            switch (ref) {
              case LOCATION -> "SELECT code FROM locations WHERE id = :i";
              case CATEGORY -> "SELECT name FROM categories WHERE id = :i";
              case ITEM -> "SELECT asset_tag FROM items WHERE id = :i";
              case USER -> "SELECT username FROM app_users WHERE id = :i";
              case TEMPLATE -> "SELECT name FROM label_templates WHERE id = :i";
              case NONE -> null;
            };
        return sql == null
            ? Optional.empty()
            : h.createQuery(sql).bind("i", id).mapTo(String.class).findOne();
      }

      @Override
      public List<Choice> choices(Field f) {
        return f.choices() == null ? List.of() : f.choices().apply(h);
      }

      @Override
      public Optional<FieldRegistry> registry(String screen) {
        return Optional.of(Screens.registry(h, screen));
      }

      @Override
      public FilterSpec parse(String screen, String text) {
        return ListFilterService.parse(h, screen, text);
      }
    };
  }

  private static Optional<UUID> first(Handle h, String sql, String bind, String unused) {
    return h.createQuery(sql).bind("t", bind).mapTo(UUID.class).findFirst();
  }
}
