package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.ConditionDef;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** conditions (FIXES F-03). */
@RegisterConstructorMapper(ConditionDef.class)
public interface ConditionDao {
  String COLS =
      "id, code, label, color, sort_order AS sortOrder, counts_as_faulty AS faulty,"
          + " is_default AS isDefault, active, legacy_code AS legacyCode";

  /**
   * The effective condition code of {@code items i} (or loans): condition_id while its legacy code
   * still matches the older ENUM column, else that column (an older client changed it).
   */
  static String effective(String idCol, String enumCol) {
    return "COALESCE((SELECT cx.code FROM conditions cx WHERE cx.id = "
        + idCol
        + " AND cx.legacy_code = "
        + enumCol
        + "), "
        + enumCol
        + ")";
  }

  @SqlQuery("SELECT " + COLS + " FROM conditions ORDER BY sort_order, label")
  List<ConditionDef> list();

  @SqlQuery("SELECT " + COLS + " FROM conditions WHERE code = :c")
  Optional<ConditionDef> byCode(@Bind("c") String code);

  @SqlQuery("SELECT " + COLS + " FROM conditions WHERE id = :id")
  Optional<ConditionDef> byId(@Bind("id") UUID id);

  @SqlUpdate(
      "INSERT INTO conditions (id, code, label, color, sort_order, counts_as_faulty, is_default,"
          + " active, legacy_code) VALUES (:id, :code, :label, :color, :sortOrder, :faulty,"
          + " :isDefault, :active, :legacyCode)")
  void insert(
      @Bind("id") UUID id,
      @Bind("code") String code,
      @Bind("label") String label,
      @Bind("color") String color,
      @Bind("sortOrder") int sortOrder,
      @Bind("faulty") boolean faulty,
      @Bind("isDefault") boolean isDefault,
      @Bind("active") boolean active,
      @Bind("legacyCode") String legacyCode);

  @SqlUpdate(
      "UPDATE conditions SET label = :label, color = :color, sort_order = :sortOrder,"
          + " counts_as_faulty = :faulty, active = :active WHERE id = :id")
  int update(
      @Bind("id") UUID id,
      @Bind("label") String label,
      @Bind("color") String color,
      @Bind("sortOrder") int sortOrder,
      @Bind("faulty") boolean faulty,
      @Bind("active") boolean active);

  @SqlUpdate("UPDATE conditions SET is_default = (id = :id)")
  int makeDefault(@Bind("id") UUID id);

  @SqlQuery(
      "SELECT (SELECT COUNT(*) FROM items i WHERE i.deleted_at IS NULL AND "
          + "COALESCE((SELECT cx.code FROM conditions cx WHERE cx.id = i.condition_id"
          + " AND cx.legacy_code = i.item_condition), i.item_condition) = :c)"
          + " + (SELECT COUNT(*) FROM loans WHERE condition_out_id = :id OR condition_in_id = :id)")
  int useCount(@Bind("id") UUID id, @Bind("c") String code);

  @SqlUpdate("DELETE FROM conditions WHERE id = :id")
  int delete(@Bind("id") UUID id);
}
