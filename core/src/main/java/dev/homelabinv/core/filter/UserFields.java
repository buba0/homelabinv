package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Users (admin) fields (FILTERS.md 7.1): name, role, last login. Quick chips only. */
public final class UserFields {
  private UserFields() {}

  public static final String FROM = "app_users u";

  private static final List<Field> FIELDS = build();

  public static final ListScreen SCREEN =
      new ListScreen(
          "users",
          null,
          "Users",
          "users",
          FROM,
          "u.deleted_at IS NULL",
          null,
          Set.of(),
          "u.id",
          "name",
          List.of("role", "active", "last_login"),
          h -> FIELDS);

  private static List<Field> build() {
    List<Field> f = new ArrayList<>();
    f.add(
        Field.of("words", "words", Type.WORDS, "Text")
            .custom((c, ctx) -> ctx.wordsIn(c, List.of("u.username", "u.display_name")))
            .filterOnly()
            .build());
    f.add(
        Field.of("name", "name", Type.TEXT, "Name")
            .aliases("username", "user")
            .expr("u.username")
            .build());
    f.add(
        Field.of("display_name", "shown", Type.TEXT, "Display name")
            .expr("u.display_name")
            .sort("COALESCE(u.display_name, '')")
            .build());
    f.add(
        Field.of("role", "role", Type.CHOICE, "Role")
            .expr("CAST(u.role AS CHAR)")
            .choices(
                List.of(
                    new Choice("admin", "Admin"),
                    new Choice("editor", "Editor"),
                    new Choice("viewer", "Viewer")))
            .build());
    f.add(Field.of("active", "active", Type.YESNO, "Active").expr("u.active").build());
    f.add(
        Field.of("last_login", "login", Type.DATE, "Last login")
            .aliases("lastlogin", "seen")
            .expr("u.last_login_at")
            .build());
    f.add(Field.of("created", "created", Type.DATE, "Created").expr("u.created_at").build());
    return f;
  }
}
