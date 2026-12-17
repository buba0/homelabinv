-- FIXES F-02: optional types inside a category (Printer -> Label, Laser, Inkjet).
-- Expand-only (SPEC-UPDATE 6.2): schema-3/4 clients ignore types. An older client that changes an
-- item's category leaves its item_types rows behind; readers only count types that belong to the
-- item's current category, so those rows are harmless.
CREATE TABLE category_types (
  id BINARY(16) PRIMARY KEY,
  category_id BINARY(16) NOT NULL,
  name VARCHAR(60) NOT NULL,
  sort_order INT NOT NULL DEFAULT 0,
  UNIQUE KEY uq_cat_type (category_id, name),
  FOREIGN KEY (category_id) REFERENCES categories(id) ON DELETE CASCADE
);

CREATE TABLE item_types (
  item_id BINARY(16) NOT NULL,
  type_id BINARY(16) NOT NULL,
  PRIMARY KEY (item_id, type_id),
  KEY ix_item_types_type (type_id),
  FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE,
  FOREIGN KEY (type_id) REFERENCES category_types(id)
);

ALTER TABLE categories
  ADD COLUMN types_required BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN types_multiple BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE custom_field_defs
  ADD COLUMN type_id BINARY(16) NULL,
  ADD CONSTRAINT fk_field_type FOREIGN KEY (type_id) REFERENCES category_types(id) ON DELETE CASCADE;
