package dev.homelabinv.core.repo;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** tag_pool: pre-printed blank tags (SPEC 6.6). */
public interface TagPoolDao {
  /** One pool entry. */
  record Entry(
      String assetTag,
      UUID batchId,
      Instant printedAt,
      UUID claimedItemId,
      Instant claimedAt,
      boolean voided) {}

  /** A batch summary. */
  record Batch(UUID batchId, int total, int claimed, int voided, Instant printedAt) {}

  @SqlUpdate("INSERT INTO tag_pool (asset_tag, batch_id) VALUES (:t, :b)")
  void insert(@Bind("t") String assetTag, @Bind("b") UUID batchId);

  @SqlQuery(
      "SELECT asset_tag, batch_id, printed_at, claimed_item_id, claimed_at, voided FROM tag_pool WHERE asset_tag = :t")
  @RegisterRowMapper(EntryMapper.class)
  Optional<Entry> find(@Bind("t") String assetTag);

  @SqlQuery(
      "SELECT asset_tag, batch_id, printed_at, claimed_item_id, claimed_at, voided FROM tag_pool WHERE asset_tag = :t FOR UPDATE")
  @RegisterRowMapper(EntryMapper.class)
  Optional<Entry> lock(@Bind("t") String assetTag);

  @SqlQuery(
      "SELECT asset_tag, batch_id, printed_at, claimed_item_id, claimed_at, voided FROM tag_pool WHERE batch_id = :b ORDER BY asset_tag")
  @RegisterRowMapper(EntryMapper.class)
  List<Entry> batch(@Bind("b") UUID batchId);

  @SqlQuery(
      "SELECT batch_id, COUNT(*) AS total, SUM(claimed_item_id IS NOT NULL) AS claimed, SUM(voided) AS voided, MAX(printed_at) AS printed_at"
          + " FROM tag_pool GROUP BY batch_id ORDER BY MIN(asset_tag) DESC")
  @RegisterRowMapper(BatchMapper.class)
  List<Batch> batches();

  @SqlUpdate("UPDATE tag_pool SET printed_at = UTC_TIMESTAMP(6) WHERE batch_id = :b")
  int markPrinted(@Bind("b") UUID batchId);

  @SqlUpdate(
      "UPDATE tag_pool SET claimed_item_id = :i, claimed_at = UTC_TIMESTAMP(6) WHERE asset_tag = :t AND claimed_item_id IS NULL AND voided = FALSE")
  int claim(@Bind("t") String assetTag, @Bind("i") UUID itemId);

  @SqlUpdate("UPDATE tag_pool SET voided = TRUE WHERE asset_tag = :t AND claimed_item_id IS NULL")
  int voidTag(@Bind("t") String assetTag);

  /** Maps an {@link Entry}. */
  final class EntryMapper implements RowMapper<Entry> {
    @Override
    public Entry map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new Entry(
          rs.getString("asset_tag"),
          Rs.uuid(rs, "batch_id"),
          Rs.instant(rs, "printed_at"),
          Rs.uuid(rs, "claimed_item_id"),
          Rs.instant(rs, "claimed_at"),
          rs.getBoolean("voided"));
    }
  }

  /** Maps a {@link Batch}. */
  final class BatchMapper implements RowMapper<Batch> {
    @Override
    public Batch map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new Batch(
          Rs.uuid(rs, "batch_id"),
          rs.getInt("total"),
          rs.getInt("claimed"),
          rs.getInt("voided"),
          Rs.instant(rs, "printed_at"));
    }
  }
}
