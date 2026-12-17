-- SPEC-MENUS 9.5: hide categories you never use (left out of the New Item picker and filters).
ALTER TABLE categories ADD COLUMN hidden BOOLEAN NOT NULL DEFAULT FALSE;

-- FIXES F-04: linked items. Expand-only: older clients ignore these tables.
CREATE TABLE link_types (
  id BINARY(16) PRIMARY KEY,
  code VARCHAR(40) NOT NULL UNIQUE,
  name_forward VARCHAR(60) NOT NULL,
  name_reverse VARCHAR(60) NOT NULL,
  symmetric BOOLEAN NOT NULL,
  move_together ENUM('never','ask_on','ask_off','always') NOT NULL DEFAULT 'ask_off',
  status_together ENUM('never','ask_on','ask_off','always') NOT NULL DEFAULT 'ask_off',
  print_together BOOLEAN NOT NULL DEFAULT FALSE,
  sort_order INT NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version INT NOT NULL DEFAULT 0
);

CREATE TABLE item_links (
  id BINARY(16) PRIMARY KEY,
  type_id BINARY(16) NOT NULL,
  a_item_id BINARY(16) NOT NULL,
  b_item_id BINARY(16) NOT NULL,
  note VARCHAR(200) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version INT NOT NULL DEFAULT 0,
  alive TINYINT GENERATED ALWAYS AS (IF(deleted_at IS NULL, 1, NULL)) STORED,
  UNIQUE KEY uq_link (type_id, a_item_id, b_item_id, alive),
  KEY ix_b (b_item_id),
  FOREIGN KEY (type_id) REFERENCES link_types(id),
  FOREIGN KEY (a_item_id) REFERENCES items(id) ON DELETE CASCADE,
  FOREIGN KEY (b_item_id) REFERENCES items(id) ON DELETE CASCADE
);

INSERT INTO link_types (id, code, name_forward, name_reverse, symmetric, move_together, status_together, print_together, sort_order) VALUES
  (UNHEX('01a2438030017000800000000000d001'), 'paired_with',  'Paired with',  'Paired with',  TRUE,  'ask_on',  'ask_on',  TRUE,  10),
  (UNHEX('01a2438030017000800000000000d002'), 'accessory_of', 'Accessory of', 'Accessories',  FALSE, 'ask_on',  'ask_on',  FALSE, 20),
  (UNHEX('01a2438030017000800000000000d003'), 'belongs_with', 'Belongs with', 'Belongs with', TRUE,  'ask_off', 'ask_off', FALSE, 30),
  (UNHEX('01a2438030017000800000000000d004'), 'spare_for',    'Spare for',    'Spares',       FALSE, 'never',   'never',   FALSE, 40),
  (UNHEX('01a2438030017000800000000000d005'), 'replaces',     'Replaces',     'Replaced by',  FALSE, 'never',   'never',   FALSE, 50);

INSERT INTO saved_views (id, user_id, name, query, columns, sort, is_pinned) VALUES
  (UNHEX('01a2438030017000800000000000e001'), NULL, 'Separated pairs', 'separated:true',
   '["photo","asset_tag","name","category","status","location","serial_number","updated_at"]', 'asset_tag', FALSE);

-- FIXES F-04: a 12 mm pair tag for a dongle: "HL-000231 ↔ HL-000230" with a small QR.
INSERT INTO label_templates (id, name, target, printer_family, media, width_mm, height_mm, layout, is_builtin) VALUES
  (UNHEX('01a2438030017000800000000000f001'), 'DYMO – pair tag', 'item', 'dymo_d1', 'd1_12', NULL, 12,
   '{"length_mm":"auto","padding_mm":1.0,"elements":[{"type":"qr","x":1,"y":2.0,"size":8.0,"data":"{{ qr }}"},{"type":"text","x":10.5,"y":3.4,"w":46,"h":5.0,"value":"{{ asset_tag }}{% if links.paired_with %} ↔ {{ links.paired_with[0].asset_tag }}{% endif %}","font":"mono-bold","size_mm":3.6,"fit":"shrink"}]}',
   TRUE);
