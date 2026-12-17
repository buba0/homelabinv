package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.domain.Source;
import dev.homelabinv.core.error.PermissionDeniedException;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The role table in SPEC 14.3. */
class PermissionsTest {
  static final Set<Action> VIEWER = EnumSet.of(Action.VIEW, Action.EXPORT_CSV, Action.PRINT_LABELS);
  static final Set<Action> EDITOR_ONLY =
      EnumSet.of(
          Action.EDIT_ITEMS,
          Action.EDIT_LOCATIONS,
          Action.CHANGE_STATUS,
          Action.EDIT_NOTES,
          Action.EDIT_FILES,
          Action.EDIT_LOANS,
          Action.EDIT_STOCK,
          Action.RUN_AUDITS,
          Action.EDIT_PURCHASES,
          Action.EDIT_MAINTENANCE,
          Action.SOFT_DELETE,
          Action.ADD_CUSTOM_FIELDS,
          Action.EDIT_CATEGORIES,
          Action.REASSIGN_LABELS);

  @Test
  void matrix() {
    for (Action a : Action.values()) {
      assertThat(Permissions.allowed(Role.ADMIN, a)).as("admin %s", a).isTrue();
      assertThat(Permissions.allowed(Role.EDITOR, a))
          .as("editor %s", a)
          .isEqualTo(VIEWER.contains(a) || EDITOR_ONLY.contains(a));
      assertThat(Permissions.allowed(Role.VIEWER, a))
          .as("viewer %s", a)
          .isEqualTo(VIEWER.contains(a));
    }
  }

  @Test
  void viewerCannotSaveAnything() {
    Actor viewer = new Actor(UUID.randomUUID(), "v", Role.VIEWER, Source.CLI, "h");
    for (Action a : Action.values()) {
      if (!VIEWER.contains(a)) {
        assertThatThrownBy(() -> Permissions.require(viewer, a))
            .isInstanceOf(PermissionDeniedException.class)
            .hasMessageContaining("viewer");
      }
    }
    assertThatThrownBy(() -> Permissions.require(null, Action.VIEW))
        .isInstanceOf(PermissionDeniedException.class);
  }
}
