-- FIXES F-03: condition states users can extend. Expand now, contract later (SPEC-UPDATE 6.2).
-- items.item_condition and loans.condition_out/_in stay for schema-3..5 clients. New code writes
-- both: the ENUM gets the condition's legacy_code (its own code for the six seeded ones; for a
-- custom one "faulty" or "good", fixed when it is created). Readers take condition_id only while
-- its legacy_code still equals the ENUM; otherwise an older client changed the ENUM, and the
-- seeded condition with that code wins. So no trigger is needed and old writes are never lost.
CREATE TABLE conditions (
  id BINARY(16) PRIMARY KEY,
  code VARCHAR(40) NOT NULL UNIQUE,
  label VARCHAR(60) NOT NULL,
  color CHAR(7) NOT NULL DEFAULT '#6b7280',
  sort_order INT NOT NULL DEFAULT 0,
  counts_as_faulty BOOLEAN NOT NULL DEFAULT FALSE,
  is_default BOOLEAN NOT NULL DEFAULT FALSE,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  legacy_code ENUM('new','like_new','good','worn','faulty','for_parts') NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
  updated_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)) ON UPDATE CURRENT_TIMESTAMP(6)
);

INSERT INTO conditions (id, code, label, color, sort_order, counts_as_faulty, is_default, legacy_code) VALUES
  (UNHEX('01a2438030017000800000000000c001'), 'new',       'New',       '#16a34a', 10, FALSE, FALSE, 'new'),
  (UNHEX('01a2438030017000800000000000c002'), 'like_new',  'Like new',  '#22c55e', 20, FALSE, FALSE, 'like_new'),
  (UNHEX('01a2438030017000800000000000c003'), 'good',      'Good',      '#2563eb', 30, FALSE, TRUE,  'good'),
  (UNHEX('01a2438030017000800000000000c004'), 'worn',      'Worn',      '#b45309', 40, FALSE, FALSE, 'worn'),
  (UNHEX('01a2438030017000800000000000c005'), 'faulty',    'Faulty',    '#b91c1c', 50, TRUE,  FALSE, 'faulty'),
  (UNHEX('01a2438030017000800000000000c006'), 'for_parts', 'For parts', '#7f1d1d', 60, TRUE,  FALSE, 'for_parts');

ALTER TABLE items
  ADD COLUMN condition_id BINARY(16) NULL,
  ADD CONSTRAINT fk_items_condition FOREIGN KEY (condition_id) REFERENCES conditions(id);
UPDATE items i JOIN conditions c ON c.code = i.item_condition SET i.condition_id = c.id;

ALTER TABLE loans
  ADD COLUMN condition_out_id BINARY(16) NULL,
  ADD COLUMN condition_in_id BINARY(16) NULL,
  ADD CONSTRAINT fk_loans_cond_out FOREIGN KEY (condition_out_id) REFERENCES conditions(id),
  ADD CONSTRAINT fk_loans_cond_in FOREIGN KEY (condition_in_id) REFERENCES conditions(id);
UPDATE loans l JOIN conditions c ON c.code = l.condition_out SET l.condition_out_id = c.id;
UPDATE loans l JOIN conditions c ON c.code = l.condition_in SET l.condition_in_id = c.id;
