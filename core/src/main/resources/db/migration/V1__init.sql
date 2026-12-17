-- V1__init.sql: initial schema. Reference: SPEC.md section 3.
-- Never edit after release; add a new V<n> migration instead.
-- Tables use the database defaults: InnoDB, utf8mb4, utf8mb4_0900_ai_ci.
SET NAMES utf8mb4;

-- ---------- users ----------
-- Logins live in the separate database `auth`, table `users` (section 14).
-- HomelabInv never writes to auth.users. app_users links an auth user to a role here.
CREATE TABLE app_users (
  id BINARY(16) PRIMARY KEY,               -- used in created_by, actor_id, etc.
  auth_user_id BIGINT UNSIGNED NOT NULL UNIQUE, -- auth.users.id
  username VARCHAR(80) NOT NULL,           -- copied from auth.users at each login
  display_name VARCHAR(80) NULL,
  role ENUM('admin','editor','viewer') NOT NULL DEFAULT 'viewer',
  active BOOLEAN NOT NULL DEFAULT TRUE,    -- HomelabInv-level switch
  last_login_at DATETIME(6) NULL,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0
);

-- ---------- reference data ----------
CREATE TABLE manufacturers (
  id BINARY(16) PRIMARY KEY,
  name VARCHAR(80) NOT NULL UNIQUE,
  website VARCHAR(300), support_url VARCHAR(300), support_phone VARCHAR(40), notes TEXT,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0
);
CREATE TABLE vendors (
  id BINARY(16) PRIMARY KEY,
  name VARCHAR(80) NOT NULL UNIQUE,
  website VARCHAR(300),
  kind ENUM('shop','marketplace','private_seller','employer_surplus','other') NOT NULL DEFAULT 'shop',
  contact VARCHAR(200), notes TEXT,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0
);
CREATE TABLE tags (
  id BINARY(16) PRIMARY KEY,
  name VARCHAR(40) NOT NULL UNIQUE,
  color CHAR(7),
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  CONSTRAINT tag_name_fmt CHECK (REGEXP_LIKE(name, '^[a-z0-9][a-z0-9:_-]{0,39}$', 'c'))
);

CREATE TABLE label_templates (
  id BINARY(16) PRIMARY KEY,
  name VARCHAR(80) NOT NULL UNIQUE,
  target ENUM('item','location','connection','blank_tag') NOT NULL DEFAULT 'item',
  printer_family ENUM('dymo_d1','zebra','sheet') NOT NULL,
  media VARCHAR(20) NOT NULL,              -- e.g. d1_12, d1_9, 40x25
  width_mm DECIMAL(6,2) NULL,              -- NULL = continuous tape, length from layout
  height_mm DECIMAL(6,2) NOT NULL,
  layout JSON NOT NULL,                    -- section 6.4
  is_builtin BOOLEAN NOT NULL DEFAULT FALSE,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0
);

CREATE TABLE categories (
  id BINARY(16) PRIMARY KEY,
  name VARCHAR(80) NOT NULL UNIQUE,
  parent_id BINARY(16) NULL,
  icon VARCHAR(40), color CHAR(7), tag_prefix VARCHAR(6),
  is_consumable BOOLEAN NOT NULL DEFAULT FALSE,
  requires_serial BOOLEAN NOT NULL DEFAULT FALSE,
  default_template_dymo_id BINARY(16) NULL,
  default_template_zebra_id BINARY(16) NULL,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  FOREIGN KEY (parent_id) REFERENCES categories(id),
  FOREIGN KEY (default_template_dymo_id) REFERENCES label_templates(id),
  FOREIGN KEY (default_template_zebra_id) REFERENCES label_templates(id)
);

CREATE TABLE custom_field_defs (
  id BINARY(16) PRIMARY KEY,
  category_id BINARY(16) NOT NULL,
  field_key VARCHAR(40) NOT NULL,
  label VARCHAR(80) NOT NULL,
  type ENUM('text','long_text','int','decimal','bool','date','select','multi_select','url','bytes','item_ref') NOT NULL,
  unit VARCHAR(10), options JSON,
  required BOOLEAN NOT NULL DEFAULT FALSE,
  show_on_label BOOLEAN NOT NULL DEFAULT FALSE,
  show_in_list BOOLEAN NOT NULL DEFAULT FALSE,
  sort_order INT NOT NULL DEFAULT 0,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  UNIQUE KEY uq_cat_key (category_id, field_key),
  FOREIGN KEY (category_id) REFERENCES categories(id) ON DELETE CASCADE
);

-- ---------- locations ----------
CREATE TABLE locations (
  id BINARY(16) PRIMARY KEY,
  name VARCHAR(80) NOT NULL,
  short_code VARCHAR(8) NOT NULL,
  code VARCHAR(120) NOT NULL UNIQUE,
  type ENUM('site','building','room','rack','shelf','cabinet','drawer','container','vehicle','other') NOT NULL,
  parent_id BINARY(16) NULL,
  path VARCHAR(400) NOT NULL,
  depth TINYINT NOT NULL DEFAULT 0,
  rack_units TINYINT UNSIGNED NULL,
  rack_numbering ENUM('bottom_up','top_down') NOT NULL DEFAULT 'bottom_up',
  address VARCHAR(300), is_offsite BOOLEAN NOT NULL DEFAULT FALSE,
  photo_id BINARY(16) NULL, notes TEXT,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  alive TINYINT GENERATED ALWAYS AS (IF(deleted_at IS NULL, 1, NULL)) STORED,
  UNIQUE KEY uq_sibling_name (parent_id, name, alive),
  KEY ix_path (path),
  FOREIGN KEY (parent_id) REFERENCES locations(id),
  CONSTRAINT loc_short_code CHECK (REGEXP_LIKE(short_code, '^[A-Z0-9]{2,8}$', 'c')),
  CONSTRAINT loc_rack_units CHECK (rack_units IS NULL OR (type = 'rack' AND rack_units BETWEEN 1 AND 60))
);

-- ---------- id sequences ----------
CREATE TABLE sequences (
  name VARCHAR(40) PRIMARY KEY,
  next_val BIGINT NOT NULL
);
INSERT INTO sequences VALUES ('asset_tag', 1);

-- ---------- items ----------
CREATE TABLE items (
  id BINARY(16) PRIMARY KEY,
  asset_tag VARCHAR(20) NOT NULL UNIQUE,
  name VARCHAR(120) NOT NULL,
  category_id BINARY(16) NOT NULL,
  manufacturer_id BINARY(16) NULL,
  model VARCHAR(120), part_number VARCHAR(80), serial_number VARCHAR(80),
  status ENUM('ordered','received','in_stock','deployed','spare','testing','in_repair','rma',
              'lent_out','retired','for_sale','sold','disposed','lost') NOT NULL DEFAULT 'in_stock',
  item_condition ENUM('new','like_new','good','worn','faulty','for_parts') NOT NULL DEFAULT 'good',
  location_id BINARY(16) NULL,
  rack_u_start TINYINT UNSIGNED NULL,
  rack_u_height TINYINT UNSIGNED NULL,
  rack_face ENUM('front','rear','both') NOT NULL DEFAULT 'front',
  parent_id BINARY(16) NULL,
  slot VARCHAR(40),
  quantity DECIMAL(12,3) NOT NULL DEFAULT 1,
  unit VARCHAR(10) NOT NULL DEFAULT 'pcs',
  is_consumable BOOLEAN NOT NULL DEFAULT FALSE,
  min_quantity DECIMAL(12,3) NULL,
  hostname VARCHAR(63), primary_ip VARCHAR(45), os VARCHAR(80), firmware VARCHAR(120),
  power_draw_w SMALLINT UNSIGNED NULL,
  custom JSON NOT NULL DEFAULT (JSON_OBJECT()),
  description TEXT,
  photo_id BINARY(16) NULL,
  external_url VARCHAR(500),
  sold_date DATE, sold_price DECIMAL(12,2), sold_currency CHAR(3), sold_to VARCHAR(120),
  sold_via BINARY(16) NULL,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  archived BOOLEAN GENERATED ALWAYS AS (status IN ('sold','disposed','lost')) STORED,
  KEY ix_status (status, archived),
  KEY ix_location (location_id),
  KEY ix_parent (parent_id),
  KEY ix_category (category_id),
  KEY ix_serial (serial_number),
  KEY ix_hostname (hostname),
  KEY ix_rack (location_id, rack_u_start),
  FULLTEXT KEY ft_items (asset_tag, name, model, part_number, serial_number, hostname, description),
  FOREIGN KEY (category_id) REFERENCES categories(id),
  FOREIGN KEY (manufacturer_id) REFERENCES manufacturers(id),
  FOREIGN KEY (location_id) REFERENCES locations(id),
  FOREIGN KEY (parent_id) REFERENCES items(id),
  FOREIGN KEY (sold_via) REFERENCES vendors(id),
  CONSTRAINT item_has_place CHECK (parent_id IS NOT NULL OR location_id IS NOT NULL),
  CONSTRAINT item_qty CHECK (quantity >= 0 AND (is_consumable OR quantity = 1)),
  CONSTRAINT item_rack CHECK ((rack_u_start IS NULL) = (rack_u_height IS NULL)),
  CONSTRAINT item_name_len CHECK (CHAR_LENGTH(name) >= 1)
);

CREATE TABLE item_tags (
  item_id BINARY(16) NOT NULL,
  tag_id BINARY(16) NOT NULL,
  PRIMARY KEY (item_id, tag_id),
  KEY ix_tag (tag_id),
  FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE,
  FOREIGN KEY (tag_id) REFERENCES tags(id) ON DELETE CASCADE
);

-- ---------- interfaces & connections ----------
CREATE TABLE interfaces (
  id BINARY(16) PRIMARY KEY,
  item_id BINARY(16) NOT NULL,
  name VARCHAR(40) NOT NULL,
  kind ENUM('ethernet','sfp','qsfp','fiber','power_in','power_out','usb','serial','hdmi','other') NOT NULL DEFAULT 'ethernet',
  speed_mbps INT NULL, mac CHAR(17) NULL UNIQUE, ip VARCHAR(45), vlan VARCHAR(80),
  poe BOOLEAN NOT NULL DEFAULT FALSE,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  UNIQUE KEY uq_item_iface (item_id, name),
  FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE
);
CREATE TABLE connections (
  id BINARY(16) PRIMARY KEY,
  a_interface_id BINARY(16) NOT NULL UNIQUE,
  b_interface_id BINARY(16) NOT NULL UNIQUE,
  cable_item_id BINARY(16) NULL,
  label_text VARCHAR(60), notes TEXT,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  FOREIGN KEY (a_interface_id) REFERENCES interfaces(id) ON DELETE CASCADE,
  FOREIGN KEY (b_interface_id) REFERENCES interfaces(id) ON DELETE CASCADE,
  FOREIGN KEY (cable_item_id) REFERENCES items(id)
  -- A <> B and "not used on the other side" are checked in Java
);

-- ---------- purchases ----------
CREATE TABLE purchases (
  id BINARY(16) PRIMARY KEY,
  vendor_id BINARY(16) NULL,
  order_number VARCHAR(80), order_date DATE, received_date DATE,
  currency CHAR(3) NOT NULL,
  shipping_cost DECIMAL(12,2) NOT NULL DEFAULT 0,
  tax_included BOOLEAN NOT NULL DEFAULT TRUE,
  invoice_attachment_id BINARY(16) NULL, url VARCHAR(500), notes TEXT,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  KEY ix_order_date (order_date),
  FOREIGN KEY (vendor_id) REFERENCES vendors(id)
);
CREATE TABLE purchase_lines (
  id BINARY(16) PRIMARY KEY,
  purchase_id BINARY(16) NOT NULL,
  item_id BINARY(16) NOT NULL,
  unit_price DECIMAL(12,2) NOT NULL DEFAULT 0,
  quantity DECIMAL(12,3) NOT NULL DEFAULT 1,
  warranty_months SMALLINT NULL, warranty_end DATE NULL,
  warranty_type ENUM('manufacturer','seller','extended','none') NOT NULL DEFAULT 'seller',
  condition_at_purchase ENUM('new','refurbished','used') NOT NULL DEFAULT 'new',
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  KEY ix_item (item_id),
  KEY ix_warranty (warranty_end),
  FOREIGN KEY (purchase_id) REFERENCES purchases(id) ON DELETE CASCADE,
  FOREIGN KEY (item_id) REFERENCES items(id)
);

-- ---------- RMA ----------
CREATE TABLE rma_cases (
  id BINARY(16) PRIMARY KEY,
  item_id BINARY(16) NOT NULL,
  vendor_id BINARY(16) NULL,
  case_number VARCHAR(80) NOT NULL, sent_on DATE NOT NULL,
  tracking_out VARCHAR(80), received_back_on DATE, tracking_back VARCHAR(80),
  outcome ENUM('repaired','replaced','refunded','rejected') NULL,
  replacement_serial VARCHAR(80), notes TEXT,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  FOREIGN KEY (item_id) REFERENCES items(id),
  FOREIGN KEY (vendor_id) REFERENCES vendors(id)
);

-- ---------- maintenance, loans, stock ----------
CREATE TABLE maintenance_plans (
  id BINARY(16) PRIMARY KEY,
  item_id BINARY(16) NULL,
  category_id BINARY(16) NULL,
  title VARCHAR(120) NOT NULL,
  interval_days INT NOT NULL,
  next_due DATE NOT NULL,
  remind_days_before INT NOT NULL DEFAULT 7,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  KEY ix_due (active, next_due),
  FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE,
  FOREIGN KEY (category_id) REFERENCES categories(id),
  CONSTRAINT plan_interval CHECK (interval_days > 0)
  -- exactly one of item_id / category_id: checked in Java (CASCADE column)
);
CREATE TABLE maintenance_logs (
  id BINARY(16) PRIMARY KEY,
  item_id BINARY(16) NOT NULL,
  plan_id BINARY(16) NULL,
  performed_on DATE NOT NULL,
  action ENUM('firmware_update','cleaning','part_replaced','battery_replaced','repair','inspection','test','other') NOT NULL,
  summary VARCHAR(300) NOT NULL,
  cost DECIMAL(12,2) NULL, currency CHAR(3) NULL,
  parts_used JSON NOT NULL DEFAULT (JSON_ARRAY()),
  notes TEXT,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  KEY ix_item_date (item_id, performed_on),
  FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE,
  FOREIGN KEY (plan_id) REFERENCES maintenance_plans(id) ON DELETE SET NULL
);
CREATE TABLE loans (
  id BINARY(16) PRIMARY KEY,
  item_id BINARY(16) NOT NULL,
  borrower_name VARCHAR(80) NOT NULL, borrower_contact VARCHAR(120),
  loaned_on DATE NOT NULL, due_on DATE NULL, returned_on DATE NULL,
  condition_out ENUM('new','like_new','good','worn','faulty','for_parts') NULL,
  condition_in  ENUM('new','like_new','good','worn','faulty','for_parts') NULL,
  previous_status VARCHAR(20) NOT NULL,
  notes TEXT,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  open_item_id BINARY(16) GENERATED ALWAYS AS (IF(returned_on IS NULL, item_id, NULL)) STORED,
  UNIQUE KEY uq_one_open_loan (open_item_id),
  FOREIGN KEY (item_id) REFERENCES items(id)
);
CREATE TABLE stock_movements (
  id BINARY(16) PRIMARY KEY,
  item_id BINARY(16) NOT NULL,
  delta DECIMAL(12,3) NOT NULL,
  reason ENUM('purchase','used','adjustment','audit','transfer','lost') NOT NULL,
  location_id BINARY(16) NULL,
  note VARCHAR(300), actor_id BINARY(16) NULL,
  occurred_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY ix_item_time (item_id, occurred_at),
  FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE,
  FOREIGN KEY (location_id) REFERENCES locations(id),
  CONSTRAINT mv_nonzero CHECK (delta <> 0)
);

-- ---------- notes, attachments, history ----------
CREATE TABLE notes (
  id BINARY(16) PRIMARY KEY,
  item_id BINARY(16) NULL,
  location_id BINARY(16) NULL,
  kind ENUM('note','issue','fix','config') NOT NULL DEFAULT 'note',
  body MEDIUMTEXT NOT NULL,
  pinned BOOLEAN NOT NULL DEFAULT FALSE,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  KEY ix_item (item_id), KEY ix_loc (location_id),
  FULLTEXT KEY ft_body (body),
  FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE,
  FOREIGN KEY (location_id) REFERENCES locations(id) ON DELETE CASCADE
  -- exactly one of item_id / location_id: checked in Java
);
CREATE TABLE attachment_blobs (
  sha256 CHAR(64) PRIMARY KEY,
  data LONGBLOB NOT NULL,
  size_bytes BIGINT NOT NULL
);
CREATE TABLE attachments (
  id BINARY(16) PRIMARY KEY,
  owner_type ENUM('item','location','purchase','note','maintenance_log','model') NOT NULL,
  owner_id BINARY(16) NOT NULL,
  filename VARCHAR(255) NOT NULL, mime VARCHAR(100) NOT NULL,
  size_bytes BIGINT NOT NULL, sha256 CHAR(64) NOT NULL,
  kind ENUM('photo','invoice','manual','datasheet','config_backup','other') NOT NULL DEFAULT 'other',
  caption VARCHAR(300),
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  KEY ix_owner (owner_type, owner_id),
  FOREIGN KEY (sha256) REFERENCES attachment_blobs(sha256)
);
CREATE TABLE attachment_thumbs (
  attachment_id BINARY(16) NOT NULL,
  size_px SMALLINT NOT NULL,              -- 256 or 1024
  jpeg MEDIUMBLOB NOT NULL,
  PRIMARY KEY (attachment_id, size_px),
  FOREIGN KEY (attachment_id) REFERENCES attachments(id) ON DELETE CASCADE
);
CREATE TABLE history_events (
  id BINARY(16) PRIMARY KEY,
  entity_type VARCHAR(30) NOT NULL,
  entity_id BINARY(16) NOT NULL,
  action VARCHAR(20) NOT NULL,
  changes JSON NOT NULL,
  actor_id BINARY(16) NULL,
  source ENUM('desktop','cli','agent','import','system') NOT NULL,
  request_id BINARY(16) NULL,
  host VARCHAR(80) NULL,
  occurred_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY ix_entity (entity_type, entity_id, occurred_at),
  KEY ix_time (occurred_at),
  KEY ix_actor (actor_id, occurred_at)
);

-- ---------- printing ----------
CREATE TABLE agents (
  id BINARY(16) PRIMARY KEY,
  name VARCHAR(80) NOT NULL UNIQUE,
  os VARCHAR(80), version VARCHAR(20),
  last_seen_at DATETIME(6) NULL,
  holds_scheduler BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE TABLE printers (
  id BINARY(16) PRIMARY KEY,
  name VARCHAR(80) NOT NULL UNIQUE,
  driver ENUM('dymo_lm','zpl','javaprint','pdf') NOT NULL,
  connection VARCHAR(200) NOT NULL,
  model VARCHAR(80), media VARCHAR(20) NOT NULL,
  dpi SMALLINT NOT NULL,
  agent_name VARCHAR(80) NULL,
  is_default BOOLEAN NOT NULL DEFAULT FALSE,
  settings JSON NOT NULL DEFAULT (JSON_OBJECT()),   -- darkness, speed, offsets
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0
);
CREATE TABLE label_jobs (
  id BINARY(16) PRIMARY KEY,
  printer_id BINARY(16) NOT NULL,
  template_id BINARY(16) NOT NULL,
  target_ids JSON NOT NULL,
  copies TINYINT UNSIGNED NOT NULL DEFAULT 1,
  payload LONGBLOB NOT NULL,
  payload_kind ENUM('zpl','dymo_raster','png') NOT NULL,
  status ENUM('queued','claimed','printed','failed','cancelled') NOT NULL DEFAULT 'queued',
  claimed_by VARCHAR(80) NULL,
  error VARCHAR(500) NULL,
  created_by BINARY(16) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  finished_at DATETIME(6) NULL,
  KEY ix_queue (printer_id, status, created_at),
  FOREIGN KEY (printer_id) REFERENCES printers(id),
  FOREIGN KEY (template_id) REFERENCES label_templates(id)
);
CREATE TABLE tag_pool (
  asset_tag VARCHAR(20) PRIMARY KEY,
  batch_id BINARY(16) NOT NULL,
  printed_at DATETIME(6) NULL,
  claimed_item_id BINARY(16) NULL UNIQUE,
  claimed_at DATETIME(6) NULL,
  voided BOOLEAN NOT NULL DEFAULT FALSE,
  FOREIGN KEY (claimed_item_id) REFERENCES items(id)
);

-- ---------- views, webhooks, audits, settings ----------
CREATE TABLE saved_views (
  id BINARY(16) PRIMARY KEY,
  user_id BINARY(16) NULL,
  name VARCHAR(80) NOT NULL,
  query VARCHAR(1000) NOT NULL DEFAULT '',
  columns JSON NULL, sort VARCHAR(80) NULL,
  is_pinned BOOLEAN NOT NULL DEFAULT FALSE,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0,
  FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE
);
CREATE TABLE webhooks (
  id BINARY(16) PRIMARY KEY,
  url VARCHAR(500) NOT NULL, secret VARCHAR(100) NOT NULL,
  events JSON NOT NULL, active BOOLEAN NOT NULL DEFAULT TRUE,
  last_status SMALLINT NULL, last_called_at DATETIME(6) NULL,
  -- audit cols
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0
);
CREATE TABLE audit_sessions (
  id BINARY(16) PRIMARY KEY,
  location_id BINARY(16) NOT NULL,
  include_children BOOLEAN NOT NULL DEFAULT TRUE,
  started_by BINARY(16) NULL,
  started_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  finished_at DATETIME(6) NULL,
  status ENUM('open','finished','cancelled') NOT NULL DEFAULT 'open',
  FOREIGN KEY (location_id) REFERENCES locations(id)
);
CREATE TABLE audit_scans (
  id BINARY(16) PRIMARY KEY,
  session_id BINARY(16) NOT NULL,
  item_id BINARY(16) NULL,
  raw_code VARCHAR(120) NOT NULL,
  result ENUM('found','misplaced','unknown','duplicate') NOT NULL,
  scanned_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  FOREIGN KEY (session_id) REFERENCES audit_sessions(id) ON DELETE CASCADE
);
CREATE TABLE user_sessions (
  id BINARY(16) PRIMARY KEY,
  user_id BINARY(16) NOT NULL,
  token_hash CHAR(64) NOT NULL UNIQUE,
  host VARCHAR(80),
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  last_used_at DATETIME(6) NULL,
  expires_at DATETIME(6) NOT NULL,
  FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE
);
CREATE TABLE login_attempts (
  id BINARY(16) PRIMARY KEY,
  username VARCHAR(80) NOT NULL,
  host VARCHAR(80) NULL,
  success BOOLEAN NOT NULL,
  at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY ix_user_time (username, at)
);
CREATE TABLE notifications (
  id BINARY(16) PRIMARY KEY,
  kind VARCHAR(40) NOT NULL,             -- warranty_expiring, maintenance_due, ...
  dedupe_key VARCHAR(120) NOT NULL UNIQUE,
  title VARCHAR(200) NOT NULL,
  body TEXT,
  entity_type VARCHAR(30) NULL, entity_id BINARY(16) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  sent_channels JSON NOT NULL DEFAULT (JSON_ARRAY()),
  KEY ix_created (created_at)
);
CREATE TABLE notification_reads (
  notification_id BINARY(16) NOT NULL,
  user_id BINARY(16) NOT NULL,
  read_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (notification_id, user_id),
  FOREIGN KEY (notification_id) REFERENCES notifications(id) ON DELETE CASCADE,
  FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE
);
CREATE TABLE settings (
  setting_key VARCHAR(80) PRIMARY KEY,
  value JSON NOT NULL
);
