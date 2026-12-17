package dev.homelabinv.core.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.filter.ItemFields;
import dev.homelabinv.core.filter.ListQuery;
import org.junit.jupiter.api.Test;

/**
 * RELEASE-PREP 5.4/5.5 "SQL": sort columns come from an allow-list; anything else is refused, never
 * pasted into ORDER BY.
 */
class SortInjectionTest {
  static final String[] EVIL = {
    "name;DROP TABLE items",
    "name; DROP TABLE items--",
    "name)",
    "(SELECT 1)",
    "1",
    "name`",
    "i.name",
    "name, (SELECT password_hash FROM auth.users LIMIT 1)",
    "-name;--"
  };

  @Test
  void itemSearchSortRefusesAnythingNotInTheList() {
    assertThat(ItemSearchDao.Sort.parse("name desc").column()).isEqualTo("name");
    assertThat(ItemSearchDao.Sort.parse("-updated").descending()).isTrue();
    for (String s : EVIL) {
      assertThatThrownBy(() -> ItemSearchDao.Sort.parse(s))
          .as(s)
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("Can't sort by");
    }
  }

  @Test
  void filterListSortRefusesAnythingNotInTheRegistry() {
    var reg = ItemFields.builtInRegistry();
    assertThat(ListQuery.sortable(reg, "name")).isTrue();
    assertThat(ListQuery.sortable(reg, "-name")).isTrue();
    for (String s : EVIL) {
      assertThat(ListQuery.sortable(reg, s)).as(s).isFalse();
    }
  }
}
