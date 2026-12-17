package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Note;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.NoteDao;
import dev.homelabinv.core.util.AssetTags;
import dev.homelabinv.core.util.Markdown;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/**
 * Markdown notes on items and locations (SPEC 9.1). Edits keep the old body in the history event,
 * so the "edited" label can show a diff.
 */
public final class NoteService {
  public static final List<String> KINDS = List.of("note", "issue", "fix", "config");

  private final Database db;

  public NoteService(Database db) {
    this.db = db;
  }

  public List<Note> forItem(UUID itemId) {
    return db.jdbi().withExtension(NoteDao.class, d -> d.forItem(itemId));
  }

  public List<Note> forLocation(UUID locationId) {
    return db.jdbi().withExtension(NoteDao.class, d -> d.forLocation(locationId));
  }

  /**
   * Notes mentioning the item that has {@code #TAG} now (the "Mentioned in" backlinks). Mentions
   * are stored by item (LABEL-REASSIGN 6.1), so this resolves the tag and asks by item id.
   */
  public List<Note> mentioning(String assetTag) {
    return db.jdbi()
        .withHandle(
            h -> {
              var item = ItemService.find(h, assetTag == null ? "" : assetTag);
              return item.isEmpty()
                  ? List.<Note>of()
                  : h.attach(NoteDao.class).mentioningItem(item.get().id());
            });
  }

  /** Notes whose stored mentions point at {@code itemId} (LABEL-REASSIGN 6.1). */
  public List<Note> mentioning(UUID itemId) {
    return db.jdbi().withExtension(NoteDao.class, d -> d.mentioningItem(itemId));
  }

  /** A note's stored mentions, keyed by the code as saved, for {@link Markdown#toHtml}. */
  public record StoredMentions(Map<String, Markdown.Mention> byCode, int digits)
      implements Markdown.Mentions {
    public static final StoredMentions EMPTY = new StoredMentions(Map.of(), 6);

    @Override
    public Markdown.Mention lookup(String rawCode) {
      return AssetTags.normalise(rawCode, digits).map(byCode::get).orElse(null);
    }
  }

  /** The stored mentions of one note (empty when it has none). */
  public StoredMentions mentionsOf(UUID noteId) {
    return mentionsFor(List.of(noteId)).getOrDefault(noteId, StoredMentions.EMPTY);
  }

  /** The stored mentions of several notes, by note id; each linked to its item's current code. */
  public Map<UUID, StoredMentions> mentionsFor(Collection<UUID> noteIds) {
    if (noteIds == null || noteIds.isEmpty()) {
      return Map.of();
    }
    return db.jdbi()
        .withHandle(
            h -> {
              int digits = ItemService.tagDigits(h);
              Map<UUID, Map<String, Markdown.Mention>> by = new HashMap<>();
              h.createQuery(
                      "SELECT nm.note_id, nm.item_id, nm.code_at_save, i.asset_tag"
                          + " FROM note_mentions nm JOIN items i ON i.id = nm.item_id"
                          + " WHERE nm.note_id IN (<ids>)")
                  .bindList("ids", List.copyOf(noteIds))
                  .map(
                      (rs, c) -> {
                        UUID note =
                            dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                                rs.getBytes("note_id"));
                        String at = rs.getString("code_at_save");
                        by.computeIfAbsent(note, k -> new HashMap<>())
                            .put(
                                at,
                                new Markdown.Mention(
                                    dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                                        rs.getBytes("item_id")),
                                    rs.getString("asset_tag"),
                                    at));
                        return 1;
                      })
                  .list();
              Map<UUID, StoredMentions> out = new HashMap<>();
              by.forEach((k, v) -> out.put(k, new StoredMentions(Map.copyOf(v), digits)));
              return out;
            });
  }

  /** The note rendered as HTML with its stored mentions (LABEL-REASSIGN 6.1). */
  public String html(Note n) {
    return Markdown.toHtml(n.body(), mentionsOf(n.id()));
  }

  /**
   * LABEL-REASSIGN 6.1: stores each {@code #CODE} of {@code body} by the item owning it now. Codes
   * the note already had keep their stored item (so fixing a typo after a reassignment doesn't move
   * the mention to the new owner); codes no longer in the text are dropped; new codes are resolved.
   */
  static void saveMentions(Handle h, UUID noteId, String body) {
    int digits = ItemService.tagDigits(h);
    Set<String> codes = new LinkedHashSet<>();
    for (String raw : Markdown.mentions(body)) {
      AssetTags.normalise(raw, digits).ifPresent(codes::add);
    }
    List<String> have =
        h.createQuery("SELECT DISTINCT code_at_save FROM note_mentions WHERE note_id = :n")
            .bind("n", noteId)
            .mapTo(String.class)
            .list();
    List<String> gone = new ArrayList<>(have);
    gone.removeAll(codes);
    if (!gone.isEmpty()) {
      h.createUpdate("DELETE FROM note_mentions WHERE note_id = :n AND code_at_save IN (<c>)")
          .bind("n", noteId)
          .bindList("c", gone)
          .execute();
    }
    for (String code : codes) {
      if (have.contains(code)) {
        continue;
      }
      h.createQuery("SELECT id FROM items WHERE asset_tag = :t")
          .bind("t", code)
          .mapTo(UUID.class)
          .findOne()
          .ifPresent(
              item ->
                  h.createUpdate(
                          "INSERT IGNORE INTO note_mentions (note_id, item_id, code_at_save)"
                              + " VALUES (:n, :i, :c)")
                      .bind("n", noteId)
                      .bind("i", item)
                      .bind("c", code)
                      .execute());
    }
  }

  public Note get(UUID id) {
    return db.jdbi()
        .withExtension(NoteDao.class, d -> d.findById(id))
        .orElseThrow(() -> new NotFoundException("Note not found."));
  }

  /** Exactly one of {@code itemId} / {@code locationId}. */
  public Note add(
      Actor actor, UUID itemId, UUID locationId, String kind, String body, boolean pinned) {
    Permissions.require(actor, Action.EDIT_NOTES);
    if ((itemId == null) == (locationId == null)) {
      throw new ValidationException(
          "note_owner", "item_id", "A note belongs to one item or one location.");
    }
    String k = check(kind, body);
    return db.tx(
        h -> {
          UUID id = Ids.newId();
          h.attach(NoteDao.class).insert(id, itemId, locationId, k, body, pinned, actor.userId());
          saveMentions(h, id, body);
          Map<String, Object> ch = new LinkedHashMap<>();
          ch.put("kind", k);
          ch.put("body", Arrays.asList(null, body));
          HistoryRecorder.record(h, actor, "note", id, "create", ch);
          if (itemId != null) {
            HistoryRecorder.record(
                h, actor, "item", itemId, "update", Map.of("note", firstLine(body)));
          }
          return h.attach(NoteDao.class).findById(id).orElseThrow();
        });
  }

  public Note update(Actor actor, UUID id, int version, String kind, String body, boolean pinned) {
    Permissions.require(actor, Action.EDIT_NOTES);
    String k = check(kind, body);
    return db.tx(
        h -> {
          NoteDao d = h.attach(NoteDao.class);
          Note old = d.findById(id).orElseThrow(() -> new NotFoundException("Note not found."));
          if (d.update(id, version, k, body, pinned, actor.userId()) == 0) {
            throw new StaleDataException("Someone else changed this note. Reload and try again.");
          }
          saveMentions(h, id, body);
          Map<String, Object> ch = new LinkedHashMap<>();
          if (!old.body().equals(body)) {
            ch.put("body", Arrays.asList(old.body(), body));
          }
          if (!old.kind().equals(k)) {
            ch.put("kind", Arrays.asList(old.kind(), k));
          }
          if (old.pinned() != pinned) {
            ch.put("pinned", Arrays.asList(old.pinned(), pinned));
          }
          HistoryRecorder.record(h, actor, "note", id, "update", ch);
          return d.findById(id).orElseThrow();
        });
  }

  public void delete(Actor actor, UUID id, int version) {
    Permissions.require(actor, Action.EDIT_NOTES);
    db.useTransaction(
        h -> {
          if (h.attach(NoteDao.class).softDelete(id, version, actor.userId()) == 0) {
            throw new StaleDataException("Someone else changed this note. Reload and try again.");
          }
          HistoryRecorder.record(h, actor, "note", id, "delete", Map.of());
        });
  }

  /**
   * The previous body of a note (from its last edit event), for the line diff; null if never
   * edited.
   */
  public String previousBody(UUID noteId) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT JSON_UNQUOTE(JSON_EXTRACT(changes, '$.body[0]')) FROM history_events"
                            + " WHERE entity_type = 'note' AND entity_id = :id AND action = 'update' AND JSON_EXTRACT(changes, '$.body') IS NOT NULL"
                            + " ORDER BY occurred_at DESC LIMIT 1")
                    .bind("id", noteId)
                    .mapTo(String.class)
                    .findOne()
                    .orElse(null));
  }

  static String check(String kind, String body) {
    String k = kind == null || kind.isBlank() ? "note" : kind;
    if (!KINDS.contains(k)) {
      throw new ValidationException("kind_invalid", "kind", "Kind: note, issue, fix or config.");
    }
    if (body == null || body.isBlank()) {
      throw new ValidationException("body_required", "body", "The note is empty.");
    }
    return k;
  }

  static String firstLine(String body) {
    String l = body.strip().lines().findFirst().orElse("");
    return l.length() > 80 ? l.substring(0, 79) + "…" : l;
  }
}
