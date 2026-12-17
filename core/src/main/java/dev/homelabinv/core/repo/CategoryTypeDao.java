package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.CategoryType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** category_types and item_types (FIXES F-02). */
public interface CategoryTypeDao {
  String COLS = "id, category_id AS categoryId, name, sort_order AS sortOrder";

  @SqlQuery(
      "SELECT " + COLS + " FROM category_types WHERE category_id = :c ORDER BY sort_order, name")
  @RegisterConstructorMapper(CategoryType.class)
  List<CategoryType> forCategory(@Bind("c") UUID categoryId);

  @SqlQuery("SELECT " + COLS + " FROM category_types WHERE id = :id")
  @RegisterConstructorMapper(CategoryType.class)
  Optional<CategoryType> findById(@Bind("id") UUID id);

  @SqlUpdate(
      "INSERT INTO category_types (id, category_id, name, sort_order) VALUES (:id, :c, :n, :s)")
  void insert(
      @Bind("id") UUID id, @Bind("c") UUID categoryId, @Bind("n") String name, @Bind("s") int sort);

  @SqlUpdate("UPDATE category_types SET name = :n WHERE id = :id")
  int rename(@Bind("id") UUID id, @Bind("n") String name);

  @SqlUpdate("DELETE FROM category_types WHERE id = :id")
  int delete(@Bind("id") UUID id);

  @SqlQuery("SELECT COUNT(*) FROM item_types WHERE type_id = :id")
  int itemCount(@Bind("id") UUID id);

  /** Merge into: items with both keep one row, the rest move over. */
  @SqlUpdate("UPDATE IGNORE item_types SET type_id = :to WHERE type_id = :from")
  int moveItems(@Bind("from") UUID from, @Bind("to") UUID to);

  @SqlUpdate("DELETE FROM item_types WHERE type_id = :from")
  int dropItems(@Bind("from") UUID from);

  /** The item's types that belong to its current category (older clients leave stale rows). */
  @SqlQuery(
      "SELECT ct.id, ct.category_id AS categoryId, ct.name, ct.sort_order AS sortOrder"
          + " FROM item_types it JOIN category_types ct ON ct.id = it.type_id"
          + " JOIN items i ON i.id = it.item_id AND i.category_id = ct.category_id"
          + " WHERE it.item_id = :i ORDER BY ct.sort_order, ct.name")
  @RegisterConstructorMapper(CategoryType.class)
  List<CategoryType> ofItem(@Bind("i") UUID itemId);

  @SqlUpdate("DELETE FROM item_types WHERE item_id = :i")
  int clearItem(@Bind("i") UUID itemId);

  @SqlUpdate("INSERT INTO item_types (item_id, type_id) VALUES (:i, :t)")
  void link(@Bind("i") UUID itemId, @Bind("t") UUID typeId);

  /** Type ids per name, for the search filter. */
  @SqlQuery("SELECT id FROM category_types WHERE name IN (<names>)")
  List<UUID> idsNamed(@BindList("names") List<String> names);
}
