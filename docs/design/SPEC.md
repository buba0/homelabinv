# Homelab Inventory System – Build Spec

Dec 5, 2026

## 1. Overview

**HomelabInv** is a Java desktop app (Swing, Nimbus look and feel) plus a command-line tool. It tracks every physical item in a homelab in a MySQL database at `db.example.lan`. Each item gets a unique asset tag and a printed QR label, from a DYMO LabelManager 280 or a Zebra printer with 40 × 25 mm labels.

**There is no web UI, no Electron, no embedded browser and no HTTP server.** Every program talks straight to MySQL over JDBC.

### How to use this doc with Claude Code

1. Export this doc as Markdown and save it as `SPEC.md` in an empty repo.
2. Tell Claude Code: *"Read SPEC.md. Build the app phase by phase as in section 16. Stop after each phase, run the tests, and show me the result."*
3. Treat every **MUST** as required and every **SHOULD** as wanted but skippable. **MAY** marks optional extras.
4. When the spec and the code disagree, the spec wins. Update the spec first, then the code.
5. Claude Code MUST NOT add a web server, REST API, JavaFX, Electron or a browser component.

### Goals

- Know **what** you own, **where** it is, and **what state** it is in, within 5 seconds of scanning a label.
- Track the money: purchase price, vendor, warranty, resale value.
- Print a correct label with one click or one command, on either printer.
- Work from Linux, Windows and macOS machines at the same time, all sharing one database.
- Be fast with the keyboard and a USB barcode scanner.

### Scope (v1)

- Items, categories, custom fields, tags
- Location tree with rack-unit positions and a drawn rack view
- Status lifecycle with enforced rules
- Parent/child items (server → disks, NICs, PSUs)
- Purchases, warranty, maintenance, loans, consumable stock
- Notes (Markdown), attachments (stored in MySQL), full history log
- Labels: QR, templates, batch print, pre-printed blank tags, DYMO + Zebra drivers
- USB/Bluetooth scanner input with scan modes and stock audits
- Search with a filter language, saved views, dashboard, reports, CSV import/export
- CLI for scripting and quick jobs
- Print agent for printers plugged into other machines
- Notifications: desktop tray, ntfy, email, Discord
- App users with roles, for history ("who did what")

### Non-goals (v1)

- Any web interface or HTTP API
- Network/IPAM management. Store a NetBox link instead.
- Monitoring or metrics
- Accounting, tax or depreciation reports
- Mobile apps. A phone can still act as a scanner through a "scan to PC" keyboard app (section 7.1).

### Architecture

Three programs share one core library and one database:

| Program | What it is | Runs on |
| --- | --- | --- |
| `homelabinv` (desktop) | Swing GUI, Nimbus theme. The main way to use the system. | Any desktop (Linux, Windows, macOS) |
| `inv` (CLI) | picocli commands: add, show, move, status, print, search, import, export, backup | Any machine with Java 21, including servers over SSH |
| `inv agent` (print agent + scheduler) | A headless background service, started from the CLI jar. It prints queued label jobs on locally attached printers and runs the scheduled jobs (warranty alerts, reminders). | Each machine that has a printer plugged in, e.g. a Pi next to the DYMO |
| MySQL 8 | Database `homelabinv` at `db.example.lan:3306` | Existing server |

- Print jobs go through a `label_jobs` table. The desktop app renders the label, stores the printer-ready bytes in the job, and the agent that owns that printer prints it. No direct connection between machines is needed.
- Only one agent runs the scheduler at a time. Each agent tries `SELECT GET_LOCK('homelabinv_scheduler', 0)` every 60 s, and the one that holds the lock runs the jobs.
- Network printers (a Zebra on TCP 9100) can be printed to straight from the desktop app or the CLI. No agent is needed for them.

### Tech stack (MUST, unless changed here first)

| Area | Choice | Notes |
| --- | --- | --- |
| Language | Java 21 (LTS) | Records, sealed types, switch patterns, virtual threads for the agent |
| Build | Gradle 8 (Kotlin DSL), multi-module | `core`, `desktop`, `cli` (section 16) |
| Database | MySQL 8.0.36+ or 8.4 LTS, InnoDB, `utf8mb4_0900_ai_ci` | At `db.example.lan`, database `homelabinv` |
| JDBC driver | MySQL Connector/J (`com.mysql:mysql-connector-j`) |  |
| Pool | HikariCP | Desktop pool size 4, agent 4, CLI 2 |
| Data access | Jdbi 3 (SQL Object + fluent API) | SQL stays visible, no ORM magic |
| Migrations | Flyway (`flyway-mysql`) | `core/src/main/resources/db/migration/V*__*.sql` |
| JSON | Jackson (+ `jackson-datatype-jsr310`) | Custom fields, settings, history changes |
| IDs | UUIDv7 via `com.github.f4b6a3:uuid-creator`, stored as `BINARY(16)` | Sortable by time |
| GUI | Swing, **Nimbus** look and feel, MigLayout (`com.miglayout:miglayout-swing`) | No FlatLaf, no JavaFX |
| Charts | JFreeChart | Dashboard and reports |
| Markdown | `commonmark-java` (+ GFM tables extension) → HTML in a `JEditorPane` |  |
| CLI | picocli | Coloured tables, `--json` output |
| QR / barcodes | ZXing `core` (generation only) |  |
| Label rendering | Java2D into `BufferedImage.TYPE_BYTE_BINARY`; native ZPL for Zebra | Bundled fonts: DejaVu Sans / Sans Mono |
| Templates | Pebble (`io.pebbletemplates:pebble`) | Placeholders and filters on labels |
| DYMO USB | hid4java | Raw HID to the LabelManager 280 |
| Images | ImageIO + TwelveMonkeys (`imageio-webp`, `imageio-jpeg`), Thumbnailator | Photos and thumbnails |
| PDF | Apache PDFBox | Label sheets, insurance export, invoice text |
| CSV | Apache Commons CSV | Import and export |
| Passwords | password4j (Argon2id) | Verifies the password hashes stored in auth.users (bcrypt, Argon2, PBKDF2, scrypt) |
| Email | Jakarta Mail (Angus Mail) | Notifications |
| Logging | SLF4J + Logback | Rolling file in the config folder |
| Tests | JUnit 5, AssertJ, Testcontainers (MySQL), AssertJ-Swing | Per-phase acceptance tests |
| Packaging | Shadow fat jar + `jpackage` (deb, msi, dmg) | Bundled JRE in the installers |

## 2. Domain model

The **Item** is the centre of the model. Everything else either describes an item (category, tags, custom fields), places it (location, parent), or records what happened to it (purchase, notes, history, loans, maintenance). In Java, each table maps to a `record` in `core/.../domain`, with a Jdbi DAO in `core/.../repo`.

**Conventions for every table**

- Primary key `id`: UUIDv7 generated in Java, stored as `BINARY(16)`. Java type `java.util.UUID`, mapped by a Jdbi argument/column mapper.
- `created_at`, `updated_at`: `DATETIME(6)`, always UTC. The JDBC URL sets `connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true`. Java type `Instant`.
- `created_by`, `updated_by`: FK to `users`.
- Soft delete: `deleted_at DATETIME(6) NULL`. Default queries hide deleted rows. Admins can restore them for 30 days, then the scheduler purges them.
- Optimistic locking: `version INT NOT NULL DEFAULT 0`. Every update runs `… WHERE id = ? AND version = ?` and bumps it. 0 rows changed → `StaleDataException` → the GUI says "Changed by someone else. Reload?".
- Money: `DECIMAL(12,2)` plus `currency CHAR(3)` (ISO 4217). Java `BigDecimal`. Default currency from settings (`PLN`).
- Free text: Markdown, `MEDIUMTEXT`, max 50,000 characters (checked in Java).
- Enums: MySQL `ENUM`, mirrored by a Java `enum` with the same lower-case names.

### 2.1 Item

| Field | Type | Rules |
| --- | --- | --- |
| `asset_tag` | VARCHAR(20), unique | Format `{PREFIX}-{NNNNNN}`, e.g. `HL-000123`. Auto-assigned from the sequence, or claimed from a pre-printed blank tag. The sequence never hands out a number twice. A code only changes owner when a user reassigns it on purpose (LABEL-REASSIGN.md). Every owner a code ever had is kept in `asset_tag_history`. |
| `label_state` | ENUM `none`, `printed`, `outdated` | LABEL-REASSIGN 2.3: whether the device's sticker matches its code. Set by finished print jobs, reassignments and Label ▸ Mark as Printed / Missing. |
| `label_template_id`, `label_printed_at` | FK label_templates, DATETIME | Template and time of the last label print for the current code. |
| `name` | VARCHAR(120) | Required. Human name, e.g. "Dell R730 #2". |
| `category_id` | FK categories | Required. Controls custom fields and the default label template. |
| `manufacturer_id` | FK manufacturers | Optional. |
| `model` | VARCHAR(120) | e.g. "PowerEdge R730". |
| `part_number` | VARCHAR(80) | e.g. "0599V5". |
| `serial_number` | VARCHAR(80) | Indexed. Warn (do not block) when it duplicates another active item. |
| `status` | ENUM | See section 5. Default `in_stock`. |
| `condition` | ENUM | `new`, `like_new`, `good`, `worn`, `faulty`, `for_parts`. Default `good`. Column name is `item_condition` (`condition` is a reserved word in MySQL). |

> **FIXES F-03:** Conditions are a table users extend (`conditions`: code, label, colour, order, **counts as faulty**, **default for new items**, active, `legacy_code`), edited in Tools → Categories and Fields → **Conditions** (editors add and edit; admins delete unused ones or **Merge into…**; the six seeded ones can be renamed or hidden but not deleted, because they back the old column). Items and loans get `condition_id` / `condition_out_id` / `condition_in_id` (V6, expand-only). New code writes both columns: the ENUM gets the condition's `legacy_code` (its own code for the seeded six; `faulty` or `good` for a custom one, fixed at creation). Readers use `condition_id` only while its `legacy_code` still equals the ENUM; otherwise a schema-3..5 client changed the ENUM and the seeded condition with that code wins (`ConditionDao.effective`), so no trigger is needed. `cond:faulty` matches every condition that counts as faulty (the seeded **Faulty / for parts** view uses it), and the dashboard's Needs attention card shows the faulty count. Typed conditions match by code or label ("Dead on arrival" = `dead_on_arrival`); unknown ones are refused with the list. The ENUM columns are dropped in a later contract migration.
| `location_id` | FK locations | Required unless the item has a parent. Then it inherits the parent's location. |
| `rack_u_start` | TINYINT UNSIGNED, nullable | Lowest U the item occupies, e.g. 12. Only when the location type is `rack`. |
| `rack_u_height` | TINYINT UNSIGNED, nullable | Number of Us, e.g. 2 → U12–U13. Set together with `rack_u_start`. |
| `rack_face` | ENUM | `front`, `rear`, `both`. Default `front`. |
| `parent_id` | FK items, nullable | e.g. a disk inside a server. No cycles. Max depth 5. |
| `slot` | VARCHAR(40) | Position inside the parent, e.g. "Bay 3", "PCIe 2", "DIMM A1". |
| `quantity` | DECIMAL(12,3) | 1 for tracked assets. Any value for consumables. |
| `unit` | VARCHAR(10) | `pcs`, `m`, `g`, `ml`. Default `pcs`. |
| `is_consumable` | BOOLEAN | From the category default. Consumables use stock movements, not status. |
| `min_quantity` | DECIMAL(12,3), nullable | Low-stock alert threshold. |
| `hostname` | VARCHAR(63) | e.g. `hv-02`. |
| `primary_ip` | VARCHAR(45) | IPv4 or IPv6, validated in Java with `InetAddress` parsing (no DNS lookup). |
| `os` | VARCHAR(80) | e.g. "Proxmox VE 9.1". |
| `firmware` | VARCHAR(120) | e.g. "iDRAC 2.86, BIOS 2.19". |
| `power_draw_w` | SMALLINT UNSIGNED | Measured or rated idle watts. Used for rack power totals. |
| `custom` | JSON | Values for the category's custom fields. Validated in Java against the definitions. |
| `description` | TEXT | Short summary. Long notes go in Notes. |
| `photo_id` | FK attachments | The main photo, shown as a thumbnail. |
| `external_url` | VARCHAR(500) | e.g. a NetBox or Proxmox link. Opened with `Desktop.browse()`. |
| `archived` | BOOLEAN, generated | True when status is `sold`, `disposed` or `lost`. Hidden from default lists. |

### 2.2 Category

| Field | Type | Rules |
| --- | --- | --- |
| `name` | VARCHAR(80), unique | e.g. "Hard drive". |
| `parent_id` | FK categories | Tree, e.g. Storage → Hard drive. Custom fields are inherited from parents. |
| `icon` | VARCHAR(40) | Name of a bundled 16 px PNG icon in `desktop/src/main/resources/icons/`, e.g. `hard-drive`. |
| `color` | CHAR(7) | Hex colour, e.g. `#3b82f6`, for status-style chips. |
| `tag_prefix` | VARCHAR(6), nullable | Overrides the global prefix, e.g. `CBL` for cables. |
| `is_consumable` | BOOLEAN | Default for new items. |
| `default_template_dymo_id` | FK label\_templates | Default template when printing on the DYMO. |
| `default_template_zebra_id` | FK label\_templates | Default template when printing on the Zebra. |
| `requires_serial` | BOOLEAN | If true, `serial_number` is required. |
| `builtin_fields` | JSON object | FIXES F-01: `{"serial_number": "required", "hostname": "hidden"}`. Keys: `manufacturer`, `model`, `part_number`, `serial_number`, `hostname`, `primary_ip`, `os`, `firmware`, `power_draw`, `rack_position`, `interfaces`, `quantity`; values `shown`, `required`, `hidden` (Required only for the first nine, which have an items column). A missing key inherits from the parent; at the top level it means Shown, except `quantity`, which is Shown for consumable categories and Hidden otherwise. |

> **FIXES F-02:** Optional **types** inside a category (`category_types`; `item_types` links items to them; `categories.types_required`, `types_multiple`; `custom_field_defs.type_id` limits a field to one type). A category without types shows no Type row. In Add Item the Type row follows Category: a combo for one type, checkboxes when several are allowed; editors (`ADD_CUSTOM_FIELDS`) can type a new name, which is added to the category on save. A field limited to a type shows only while that type is picked. The service checks Type required and one-only (so `inv add --item-type Label` too), and changing an item's category drops its types (they belong to the old category); readers only count types of the item's current category, so rows left by older clients are ignored. Types show as the Items table's **Type** column, the `type:Label` filter, `{{ types }}` on labels, the CSV column `types` (`;`-separated) and `inv show`. Category editor: Types list (Add…, Rename…, Delete (refused with the count when items use it), **Merge into…**), Type required, Allow more than one type, and "Only for type" per field. Tip in the editor: properties that combine freely, like Colour, work better as a yes/no field.

> **FIXES F-01:** The category is the template for the item form. Name, category, status, condition and location are always shown. The service checks Required built-in fields on create (so `inv add` too), and on update when the category changes or when that field is being changed (plus the serial number, as before), so editing an older item's name never fails on a field made required later. `requires_serial` stays the source of truth for a required serial, because schema-3 clients still write it: setting serial to Required sets it, and a stored `"required"` without it (an older client turned it off) reads as Shown. Sub-categories inherit built-in choices and custom fields; a child's field with the same key overrides the parent's (**Reset to parent** removes the child's copy, `CategoryService.resetField`). **Copy fields from…** (`copyFields`) copies another category's effective fields (with defaults, groups, help) and its built-in choices, skipping keys already there. Editor: a built-in table (Inherit / Shown / Required / Hidden, with what applies and whether it is inherited), custom fields with Group and Default columns, drag or ↑/↓ to reorder (a field dropped beside another group's fields joins that group), and inherited fields can be overridden from **Edit…**. Item form: picking a category rebuilds the rows at once; Required ones are marked •; a hidden built-in field still shows when the item already has a value in it; custom fields sit under their group headings, show their help text, and new items get the defaults in a lighter colour until changed (a cleared default stays cleared); fields with **Show in Add Item** off appear only on Edit, under "More fields". Values typed for another category are kept while the form is open and come back on switching back; Save lists any that won't be saved and asks first. Defaults are prefilled by the form only (the service doesn't add them, so a cleared default isn't refilled).

**Seed categories** (created by migration `V2__seed.sql`, editable): Server, Desktop/Workstation, Laptop, Mini PC/SBC, Network switch, Router/Firewall, Access point, UPS, PDU, NAS, Hard drive (HDD), SSD (SATA/NVMe), Memory (RAM), CPU, GPU, NIC, HBA/RAID card, PSU, Fan, Transceiver (SFP/SFP+/QSFP), Network cable, Power cable, Rack, Shelf/Enclosure, Tool, Spare part, Consumable (screws, cable ties, thermal paste, labels), Accessory.

### 2.3 Custom field definition

> **FIXES B-04:** Add/Edit Item has **+ Add field…**: to the category (editor role, permission `ADD_CUSTOM_FIELDS`), or on this item only, stored in `items.custom._extra` as `[{"label", "type", "value"}]` and shown under "Other fields" with a one-click **Add to category** for editors. One-off fields survive a category change.

| Field | Type | Rules |
| --- | --- | --- |
| `category_id` | FK categories |  |
| `field_key` | VARCHAR(40) | snake\_case, unique per category, e.g. `capacity_bytes`. (`key` is reserved in MySQL.) |
| `label` | VARCHAR(80) | e.g. "Capacity". |
| `type` | ENUM | `text`, `long_text`, `int`, `decimal`, `bool`, `date`, `select`, `multi_select`, `url`, `bytes`, `item_ref` |
| `unit` | VARCHAR(10) | e.g. `GB`, `RPM`, `W`. |
| `options` | JSON array | For `select` / `multi_select`. |
| `required` | BOOLEAN |  |
| `show_on_label` | BOOLEAN | Lets a label template print it. |
| `show_in_list` | BOOLEAN | Adds an optional column in the items table. |
| `sort_order` | INT | Order on the item form. |
| `default_value` | JSON, nullable | FIXES F-01: prefilled in Add Item (`"3.5\""`, `"SATA"`, `true`, a number or a list). For `select` it must be one of the options. |
| `group_name` | VARCHAR(40), nullable | FIXES F-01: heading the field sits under on the form ("Storage", "Network"). |
| `help_text` | VARCHAR(200), nullable | FIXES F-01: one line under the field. |
| `show_on_create` | BOOLEAN, default true | FIXES F-01: off = only on Edit, under "More fields". |

The item form builds one Swing input per definition: `JTextField`, `JTextArea`, `JSpinner` (int/decimal), `JCheckBox`, a date field, `JComboBox` (select), a checkbox list (multi-select), and an item picker (item\_ref). The `bytes` type accepts "8TB", "960 GB", "512GiB" and stores bytes as a number.

**Seed custom fields:**

| Category | Fields |
| --- | --- |
| Hard drive | `capacity_bytes` (bytes), `form_factor` (select: 2.5", 3.5"), `interface` (select: SATA, SAS, NVMe), `rpm` (int), `recording` (select: CMR, SMR), `power_on_hours` (int), `smart_status` (select: OK, Warning, Failed), `zfs_pool` (text), `wwn` (text) |
| SSD | `capacity_bytes`, `form_factor` (2.5", M.2 2280, U.2), `interface`, `tbw_rated` (int, TB), `tbw_used` (int, TB), `wear_percent` (int) |
| Memory | `capacity_gb`, `type` (DDR3/DDR4/DDR5), `speed_mts`, `ecc` (bool), `registered` (bool), `ranks` (text) |
| CPU | `socket`, `cores`, `threads`, `base_ghz`, `tdp_w` |
| Server | `cpu_summary`, `ram_gb`, `drive_bays`, `bmc_type` (iDRAC/iLO/IPMI/none), `bmc_ip` (text), `rack_units` (int) |
| Network switch | `ports_1g`, `ports_10g`, `ports_sfp`, `poe_budget_w`, `managed` (bool), `mgmt_ip`, `rack_units` (int) |
| Transceiver | `form` (SFP, SFP+, SFP28, QSFP+), `speed`, `media` (SR, LR, DAC, RJ45), `wavelength_nm`, `coded_for` (text) |
| Network cable | `length_m`, `type` (Cat5e, Cat6, Cat6a, OM3, OM4, DAC), `color`, `end_a` (text), `end_b` (text) |
| UPS | `va`, `watts`, `battery_installed` (date), `battery_model`, `nut_name`, `rack_units` (int) |

### 2.4 Location

See section 4 for the rules.

| Field | Type | Rules |
| --- | --- | --- |
| `name` | VARCHAR(80) | e.g. "Rack A". Unique among siblings. |
| `short_code` | VARCHAR(8) | 2–8 chars, A–Z0–9, e.g. `RACKA`. |
| `code` | VARCHAR(120), unique | e.g. `HOME-LAB-RACKA`. Built from the parent code + own short code. |
| `type` | ENUM | `site`, `building`, `room`, `rack`, `shelf`, `cabinet`, `drawer`, `container`, `vehicle`, `other` |
| `kind` | ENUM, nullable (V13) | `street` on a `site` row makes it a street. Read only while `type` is still `site`. Null for everything else. |
| `parent_id` | FK locations | Null only for streets and sites. |
| `path` | VARCHAR(400) | Materialised path of ids in hex, e.g. `/0190f…/0190f…/`. Kept by the service layer. "Everything under X" = `path LIKE 'X.path%'`. |
| `depth` | TINYINT | 0 at the top level (a street, or a site with no street). Max 9. |
| `rack_units` | TINYINT UNSIGNED | Only for `rack`, e.g. 42. |
| `rack_numbering` | ENUM | `bottom_up` (default) or `top_down`. |
| `address` | VARCHAR(300) | Only for streets and sites. |
| `is_offsite` | BOOLEAN | For backup boxes at another house. |
| `photo_id` | FK attachments |  |
| `notes` | TEXT |  |

### 2.5 Interfaces and connections

These let you document cabling: which port goes to which port, and through which cable.

**Interface** (belongs to an item)

| Field | Type | Rules |
| --- | --- | --- |
| `item_id` | FK items |  |
| `name` | VARCHAR(40) | e.g. `eth0`, `Gi1/0/12`, `iDRAC`, `PSU1`. Unique per item. |
| `kind` | ENUM | `ethernet`, `sfp`, `qsfp`, `fiber`, `power_in`, `power_out`, `usb`, `serial`, `hdmi`, `other` |
| `speed_mbps` | INT | e.g. 10000 |
| `mac` | CHAR(17), unique | Stored lower-case `aa:bb:cc:dd:ee:ff`. Any input format is normalised. |
| `ip` | VARCHAR(45) |  |
| `vlan` | VARCHAR(80) | e.g. "10 untagged, 20,30 tagged" |
| `poe` | BOOLEAN |  |

**Connection** (links two interfaces)

| Field | Type | Rules |
| --- | --- | --- |
| `a_interface_id` | FK interfaces, unique |  |
| `b_interface_id` | FK interfaces, unique | Different from A. An interface can be in at most one connection, as A or B (checked in Java). |
| `cable_item_id` | FK items, nullable | The cable item used, e.g. `CBL-000042`. |
| `label_text` | VARCHAR(60) | Auto: `SW1:Gi12 ↔ HV-02:eth0` (item hostnames or names, shortened). Used by the cable label templates. |
| `notes` | TEXT |  |

### 2.6 Manufacturer, vendor, tag

- **Manufacturer**: `name` (unique), `website`, `support_url`, `support_phone`, `notes`.
- **Vendor**: `name` (unique), `website`, `kind` (`shop`, `marketplace`, `private_seller`, `employer_surplus`, `other`), `contact`, `notes`. Seed: a few common shops and marketplaces.
- **Tag**: `name` (unique, lower-case, `a-z0-9:_-`, max 40), `color`. Many-to-many with items through `item_tags`. Examples: `10gbe`, `spare`, `zfs:tank`, `needs-firmware`.

### 2.7 Purchase

One purchase can cover many items. Example: one order with 4 disks.

| Field | Type | Rules |
| --- | --- | --- |
| `vendor_id` | FK vendors |  |
| `order_number` | VARCHAR(80) |  |
| `order_date` | DATE |  |
| `received_date` | DATE | Setting this offers to move linked `ordered` items to `received`. |
| `currency` | CHAR(3) |  |
| `shipping_cost` | DECIMAL(12,2) | Split across line items by price share, for cost reporting. |
| `tax_included` | BOOLEAN |  |
| `invoice_attachment_id` | FK attachments | The invoice PDF. |
| `url` | VARCHAR(500) | Link to the order page. |
| `notes` | TEXT |  |

**Purchase line** (links a purchase to an item)

| Field | Type | Rules |
| --- | --- | --- |
| `purchase_id` | FK purchases |  |
| `item_id` | FK items | One line per item. For consumables, many lines over time. |
| `unit_price` | DECIMAL(12,2) |  |
| `quantity` | DECIMAL(12,3) | 1 for assets. |
| `warranty_months` | SMALLINT |  |
| `warranty_end` | DATE | Computed as `order_date + warranty_months`, editable. |
| `warranty_type` | ENUM | `manufacturer`, `seller`, `extended`, `none` |
| `condition_at_purchase` | ENUM | `new`, `refurbished`, `used` |

**Sale** (fields on the item, set when it moves to `sold`): `sold_date`, `sold_price`, `sold_currency`, `sold_to`, `sold_via` (FK vendors).

### 2.8 Maintenance

**Maintenance plan** (repeats): `item_id` or `category_id` (exactly one), `title` (e.g. "Replace UPS battery"), `interval_days`, `next_due`, `remind_days_before` (default 7), `active`.

**Maintenance log** (done): `item_id`, `plan_id` (nullable), `performed_on` (date), `action` (`firmware_update`, `cleaning`, `part_replaced`, `battery_replaced`, `repair`, `inspection`, `test`, `other`), `summary`, `cost`, `currency`, `parts_used` (JSON array of item ids), `notes`. Saving a log moves the plan's `next_due` forward by `interval_days`.

### 2.9 Loan

`item_id`, `borrower_name`, `borrower_contact`, `loaned_on`, `due_on`, `returned_on` (nullable), `condition_out`, `condition_in`, `previous_status`, `notes`. Only one open loan (`returned_on IS NULL`) per item.

### 2.10 Stock movement (consumables)

`item_id`, `delta` (DECIMAL, + or −), `reason` (`purchase`, `used`, `adjustment`, `audit`, `transfer`, `lost`), `location_id`, `note`, `actor_id`, `occurred_at`. The item's `quantity` = the sum of its movements. The service layer updates it in the same transaction and refuses a movement that would make it negative.

### 2.11 Note, attachment, history event

- **Note**: `item_id` or `location_id`, `body` (Markdown), `pinned`, `kind` (`note`, `issue`, `fix`, `config`). Every edit is kept in history.
- **Attachment**: `owner_type` (`item`, `location`, `purchase`, `note`, `maintenance_log`, `model`), `owner_id`, `filename`, `mime`, `size_bytes`, `sha256`, `kind` (`photo`, `invoice`, `manual`, `datasheet`, `config_backup`, `other`), `caption`. The file bytes live in `attachment_blobs`, keyed by `sha256`, so identical files are stored once. Thumbnails (256 px and 1024 px JPEG) live in `attachment_thumbs`.
- **History event**: `entity_type`, `entity_id`, `action` (`create`, `update`, `delete`, `restore`, `move`, `status_change`, `print`, `scan`, `checkout`, `checkin`), `changes` (JSON: `{field: [old, new]}`), `actor_id`, `source` (`desktop`, `cli`, `agent`, `import`, `system`), `request_id`, `host` (machine name), `occurred_at`. Append-only. Never edited.

### 2.12 Labels, printers, agents, tag pool

- **Printer**: `name`, `driver` (`dymo_lm`, `zpl`, `javaprint`, `pdf`), `connection`, `model`, `media` (default media id), `dpi`, `agent_name` (nullable: the agent that owns it; null = print directly), `is_default`. Section 6.3 lists the exact values for your two printers.
- **Agent**: `name` (unique, defaults to the hostname), `os`, `version`, `last_seen_at`, `holds_scheduler` (bool).
- **Label template**: see section 6.4.
- **Label job**: `printer_id`, `template_id`, `target_ids` (JSON), `copies`, `payload` (LONGBLOB: printer-ready bytes, ZPL text or DYMO raster), `payload_kind` (`zpl`, `dymo_raster`, `png`), `status` (`queued`, `claimed`, `printed`, `failed`, `cancelled`), `claimed_by`, `error`, `created_by`, `created_at`, `finished_at`.
- **Tag pool entry**: `asset_tag` (unique), `batch_id` (empty for codes returned from an item), `printed_at`, `claimed_item_id` (nullable), `claimed_at`, `voided`, plus (LABEL-REASSIGN 7.1) `template_id`, `returned_from_item_id`, `returned_at`, `voided_at`, `voided_reason` (`damaged`, `lost`, `retired`, `other`). See 6.6.

### 2.13 Users, saved views, webhooks, audits, settings

- **User**: logins come from the existing database **`auth`, table `users`** (read-only for HomelabInv, section 14). HomelabInv keeps its own `app_users` row per person: `auth_user_id`, `username` (copied at login), `display_name`, `role` (`admin`, `editor`, `viewer`), `active`, `last_login_at`. All `created_by` / `actor_id` columns point to `app_users.id`.
- **Saved view**: `user_id` (null = shared), `name`, `query` (the filter text, section 10.2), `columns` (JSON), `sort`, `is_pinned`.
- **Webhook**: `url`, `secret`, `events` (JSON), `active`, `last_status`. Called by the agent that holds the scheduler lock.
- **Audit session** and **audit scan**: see section 7.5.
- **Setting**: `setting_key`, `value` (JSON). Keys listed in section 14.

## 3. Database schema (MySQL 8)

This is the reference for Flyway migration `V1__init.sql`. It targets MySQL 8.0.36+ (8.4 LTS preferred) on `db.example.lan`, database `homelabinv`, engine InnoDB, charset `utf8mb4`, collation `utf8mb4_0900_ai_ci`. That collation is case-insensitive, so tags, names and codes compare without `LOWER()`.

`-- audit cols` stands for these six columns. They MUST be on every table except `history_events`, `stock_movements`, `audit_scans`, `label_jobs`, `attachment_blobs`, `attachment_thumbs`, `item_tags`, `sequences`, `settings`, and the system/log tables `agents`, `tag_pool`, `audit_sessions`, `user_sessions`, `login_attempts`, `notifications` and `notification_reads` (these keep only the columns shown below). The user-edited tables `tags`, `custom_field_defs`, `interfaces`, `purchase_lines`, `saved_views` and `webhooks` get them too, even where the DDL below doesn't show the marker. *(Settled 2026-12-05, phase 0.)*

```sql
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  deleted_at DATETIME(6) NULL,
  version    INT NOT NULL DEFAULT 0
```

**MySQL limits that shape this schema** (Claude Code MUST respect them):

- No partial indexes. Use a generated column that is `NULL` when the row should not count, then put a `UNIQUE` index on it (see `loans.open_item_id`).
- A `CHECK` constraint cannot use a column that has `ON DELETE CASCADE` / `SET NULL`. Those rules are checked in Java instead.
- No sequences. Use the `sequences` table with `SELECT … FOR UPDATE`.
- No range types or exclusion constraints. The rack overlap rule is checked in Java, inside a transaction that locks the rack row.
- Set `max_allowed_packet = 64M` on the server for attachment blobs (section 15).

```sql
-- V1__init.sql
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
) ENGINE=InnoDB;

-- ---------- reference data ----------
CREATE TABLE manufacturers (
  id BINARY(16) PRIMARY KEY,
  name VARCHAR(80) NOT NULL UNIQUE,
  website VARCHAR(300), support_url VARCHAR(300), support_phone VARCHAR(40), notes TEXT,
  -- audit cols
);
CREATE TABLE vendors (
  id BINARY(16) PRIMARY KEY,
  name VARCHAR(80) NOT NULL UNIQUE,
  website VARCHAR(300),
  kind ENUM('shop','marketplace','private_seller','employer_surplus','other') NOT NULL DEFAULT 'shop',
  contact VARCHAR(200), notes TEXT,
  -- audit cols
);
CREATE TABLE tags (
  id BINARY(16) PRIMARY KEY,
  name VARCHAR(40) NOT NULL UNIQUE,
  color CHAR(7),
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
  kind ENUM('street') NULL,  -- V13: type = 'site' + kind = 'street' is a street
  parent_id BINARY(16) NULL,
  path VARCHAR(400) NOT NULL,
  depth TINYINT NOT NULL DEFAULT 0,
  rack_units TINYINT UNSIGNED NULL,
  rack_numbering ENUM('bottom_up','top_down') NOT NULL DEFAULT 'bottom_up',
  address VARCHAR(300), is_offsite BOOLEAN NOT NULL DEFAULT FALSE,
  photo_id BINARY(16) NULL, notes TEXT,
  -- audit cols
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
  FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE
);
CREATE TABLE webhooks (
  id BINARY(16) PRIMARY KEY,
  url VARCHAR(500) NOT NULL, secret VARCHAR(100) NOT NULL,
  events JSON NOT NULL, active BOOLEAN NOT NULL DEFAULT TRUE,
  last_status SMALLINT NULL, last_called_at DATETIME(6) NULL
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
```

### Rules enforced in Java (the service layer, MUST)

All writes go through service classes in `core/.../service`. Each public service method runs in one transaction (`jdbi.inTransaction`, isolation `READ COMMITTED`).

1. **Location path and code**: on create, or when `parent_id` or `short_code` changes, set `path = parent.path + hex(id) + '/'`, `depth = parent.depth + 1`, `code = parent.code + '-' + short_code` (a site's code is just its short code). Then rewrite every descendant with `UPDATE locations SET path = CONCAT(?, SUBSTRING(path, ?)) WHERE path LIKE CONCAT(?, '%')`, and rebuild their codes the same way.
2. **No cycles**: refuse moving a location under its own descendant (`newParent.path` starts with `self.path`). Refuse setting an item's parent to itself or one of its descendants (recursive CTE `WITH RECURSIVE`). Max item depth 5.
3. **Child location sync**: when an item's `location_id` changes, update all its descendants (recursive CTE) to the same `location_id`.
4. **Rack overlap**: before placing an item in a rack, `SELECT … FROM locations WHERE id = ? FOR UPDATE` (locks the rack), then look for an item on the same face (or `both`) whose U range overlaps: `start < newEnd AND start + height > newStart`. Refuse with the name and asset tag of the item already there.
5. **Stock quantity**: insert the movement and update `items.quantity` in the same transaction, after `SELECT quantity … FOR UPDATE`. Refuse if the result is below 0.
6. **Asset tag**: `SELECT next_val FROM sequences WHERE name = 'asset_tag' FOR UPDATE`, take the value, increment it, skip any number already used in `items`, `tag_pool` or `asset_tag_history` (LABEL-REASSIGN 7.1), zero-pad to `tag_digits` (default 6).
7. **History**: every service method that writes adds its history events in the same transaction, via `HistoryRecorder.record(entity, action, changes)`. `changes` holds only changed fields, with foreign keys stored as id + display value.
8. **Optimistic locking**: every `UPDATE` includes `AND version = ?` and `version = version + 1`.
9. **Exactly-one checks**: `maintenance_plans` (item or category), `notes` (item or location), `connections` (A ≠ B, an interface not used twice).
10. **Soft delete**: every query in the DAOs adds `deleted_at IS NULL` unless it is an admin "show deleted" query.

## 4. Locations

Locations form a tree, max 10 levels deep. Every item lives in exactly one location, either directly or through its parent item.

### 4.1 Allowed parent types

| Type | Allowed parents | Typical example |
| --- | --- | --- |
| `street` | none (top level only) | Oak Street |
| `site` ("Site / address") | none, or street | Oak Street 10, Home, Office, Parents' house |
| `building` | site | House, Garage, Main house |
| `room` | site, building | Basement, Office, Attic |
| `rack` | room, building, site | Rack A (42U) |
| `shelf` | room, rack, cabinet | Shelf 2 |
| `cabinet` | room, building | Metal cabinet |
| `drawer` | cabinet, shelf, room | Desk drawer 1 |
| `container` | shelf, cabinet, drawer, room, rack, vehicle, container | Bin 04, ESD bag box |
| `vehicle` | site | Car boot |
| `other` | any | Anything else |

`LocationService` MUST refuse any other parent type by throwing `ValidationException("location_parent_type_invalid")`. The GUI shows it next to the parent field, and the CLI prints it and exits with code 2. The rule is checked when a location is created, and on edit only when its type or parent changes, so a row an older client wrote stays editable.

> **Streets and addresses (V13, DECISIONS.md 2026-12-10):** several buildings under one address, grouped by street: `Oak Street` (street, `OAK`) → `Oak Street 10` (site, `OAK-10`) → `House` (`OAK-10-HOUSE`) and `Garage` (`OAK-10-GAR`), with rooms, racks and so on below each building. A site is the address level; the type is labelled "Site / address", and the CLI also accepts `--type address`. Streets are optional: a site with no street stays at the top level. A street is stored as `type = 'site'` with `kind = 'street'`, because schema-12 clients map `type` with `Enum.valueOf` and an unknown value would break their tree; to them a street is a site (they can read it, rename it and add buildings under it, but can't save a site sitting under a street). Moving an existing site under a new street rewrites every code below it (rule 1), so its printed location labels need reprinting. "Per site" groupings (the power report, "Last audited" on the dashboard) use the site ancestor, not the street.

### 4.2 Location codes

- Format: parent code + `-` + own short code. Example: `HOME` → `HOME-LAB` → `HOME-LAB-RACKA` → `HOME-LAB-RACKA-SH2` → `HOME-LAB-RACKA-SH2-BIN04`.
- Short code: 2–8 characters, A–Z and 0–9 only. The form suggests one from the name: "Rack A" → `RACKA`, "Bin 4" → `BIN04`, "Basement" → `BSMT` (drop vowels after the first letter, max 4 letters).
- The full code is printed on location labels and can be typed into the scan box.
- The QR code on a location label holds the bare code, e.g. `HOME-LAB-RACKA` (section 6.2).

### 4.3 Racks

- A rack has `rack_units` (e.g. 42) and a numbering direction (default bottom-up, U1 at the bottom).
- An item in a rack has `rack_u_start`, `rack_u_height` and `rack_face`.
- **Overlap rule**: two items on the same face cannot share a U. `both` blocks front and rear. A rear-only item (e.g. a rear PDU) doesn't block the front. Checked in Java with the rack row locked (section 3, rule 4).
- **Height default**: prefill the height from the custom field `rack_units` of the item's category (e.g. Server = 2), else 1U.
- **Rack view** (MUST): a custom Swing component `RackPanel extends JComponent` that paints the rack in `paintComponent(Graphics2D)`.
  - Front and rear drawn side by side, 20 px per U at 100% scale, scaled with the UI font size.
  - U numbers on both sides of each face.
  - Each item is a rounded rectangle spanning its Us, filled with its status colour (section 5.1), with name, asset tag and hostname drawn inside (clipped with "…").
  - Tooltip on hover: name, tag, model, serial, status, IP, watts.
  - Double-click an item to open it. Right-click for a menu: Open, Move, Change status, Print label, Remove from rack.
  - Empty Us show a faint "+" on hover. Clicking opens "Place item here": search an existing item or create a new one at that U.
  - Drag an item up or down to move it, with a ghost outline that turns red when it would overlap. Dropping on a red spot does nothing.
  - Footer: "18 / 42 U used · 412 W" (sum of `power_draw_w` of items in the rack and their children).
  - Items in the rack with no U position are listed under the drawing as "Unracked in this rack".
  - **Export PNG** button: renders the panel to a `BufferedImage` and saves it.

> **FIXES F-14:** Clicking an empty U (or **Place Item Here…**) docks a **placing panel** (`RackPlacingPanel`) on the right of the rack view: title "Place at U12, front" (the U last clicked, outlined in the drawing), a search field (name, tag, model), chips **In this room** (default: the rack's parent location and below), **In stock**, **Any location**, a category filter, and item cards (icon, name, tag, height in U, depth, status; grey with "Needs 2U, 1U free here" when it doesn't fit). Bottom: **Unracked in this rack**, **New item here…** (Add Item with the rack, U and face filled in), **Done**. Drag cards onto the drawing: a green or red ghost shows the U span, snapped to whole Us; a drop where the first item doesn't fit is refused. Several selected cards stack upward from that U as far as they fit; the rest stay listed with the reason. Double-click places at the title's U. The panel stays open; each placement can be undone. Candidates come from `ItemService.rackCandidates` (not racked, not inside another item, not consumable, not sold/disposed/lost). Height: the item's own, else its `rack_units` value, else 1U. The item form has a **Rack position** row (lowest U, Height (U), Depth) shown for items in a rack or already mounted (built-in field `rack_position`, F-01); the old Place Item dialog stays for the CLI-like picker flow but the rack view no longer opens it.

> **FIXES F-15:** Depth is Front, Rear or **Full depth** (`rack_face = 'both'`), set in the item form (Depth) and from the rack view's menu (Mount at Front / at Rear / Full Depth). The rack view toolbar has **Copy Front to Rear…** and **Copy Rear to Front…**: the face's items with checkboxes and **Same item, full depth** (default) or **New matching items on the rear** (new tags; name, category, manufacturer, model, part number, status, types and height copied). Items whose other side is taken are listed greyed with the item in the way and skipped (`ItemService.copySide` checks again in the service). Full-depth items appear on the rear face lightly hatched, tooltip "Full depth, mounted from the front".

### 4.4 Moving things

| Action | What happens |
| --- | --- |
| Move one item | Sets `location_id`. Clears rack fields if the new location is not the same rack. Children follow. One `move` history event per item, with from/to location codes. |
| Move item into a parent item | Sets `parent_id` and `slot`. Location becomes the parent's location. |
| Take item out of parent | Clears `parent_id`. The user MUST pick a location (default: the parent's location). |
| Move a location | Changes `parent_id`. Sub-locations and their items move with it (paths and codes rebuilt). Items keep their `location_id`, because they are still in the same bin. One history event for the location. |
| Bulk move | Select N items in a table, then **Move to…** (or `Ctrl+M`), then pick a location in a tree dialog. One transaction. |
| Drag and drop | In the desktop app, drag items from the items table onto a node in the locations tree to move them. Drag a location node onto another to re-parent it, after a confirm dialog. |
| Delete a location | Refused if it has items or sub-locations. The error lists the counts. The user must move them first, or tick "Move contents to the parent location". |

### 4.5 Location screen shows

- Breadcrumb from the top (street or site) down to this location (each part clickable)
- Sub-locations, with item counts
- Items table: items directly here, plus a checkbox "Include sub-locations"
- Rack view, if it is a rack
- Notes and photos
- Buttons: **Print label**, **Start audit here**, **Add item here**, **Add sub-location**
- Totals: item count, total purchase value, total power draw

## 5. Status lifecycle

Status says what an item is doing right now. It is a strict state machine. StatusService MUST refuse any transition not listed below, with error `status_transition_invalid` naming the allowed targets. Condition (new → for parts) is a separate field and changes freely.

### 5.1 Statuses

| Status | Meaning | Colour | Counts as "owned" |
| --- | --- | --- | --- |
| `ordered` | Paid, not arrived | slate | yes |
| `received` | Arrived, not checked yet | sky | yes |
| `testing` | Being burned in or checked | violet | yes |
| `in_stock` | Working, stored, not assigned | blue | yes |
| `spare` | Kept as a hot or cold spare for something deployed | teal | yes |
| `deployed` | In use | green | yes |
| `in_repair` | Being fixed at home | amber | yes |
| `rma` | Sent back to vendor or manufacturer | orange | yes |
| `lent_out` | With someone else | pink | yes |
| `retired` | Not used, kept | gray | yes |
| `for_sale` | Listed for sale | yellow | yes |
| `sold` | Gone, sold | gray, archived | no |
| `disposed` | Gone, recycled or binned | gray, archived | no |
| `lost` | Cannot be found | red | no |

### 5.2 Allowed transitions

| From | Allowed to |
| --- | --- |
| `ordered` | `received`, `lost` |
| `received` | `testing`, `in_stock`, `deployed`, `spare`, `rma` |
| `testing` | `in_stock`, `spare`, `deployed`, `in_repair`, `rma`, `for_sale`, `disposed` |
| `in_stock` | `deployed`, `spare`, `testing`, `lent_out`, `in_repair`, `for_sale`, `retired`, `disposed`, `lost` |
| `spare` | `deployed`, `in_stock`, `testing`, `lent_out`, `for_sale`, `retired`, `lost` |
| `deployed` | `in_stock`, `spare`, `in_repair`, `rma`, `retired`, `lost` |
| `in_repair` | `testing`, `in_stock`, `spare`, `deployed`, `retired`, `for_sale`, `disposed` |
| `rma` | `received`, `in_stock`, `disposed`, `lost` |
| `lent_out` | `in_stock`, `spare`, `deployed`, `lost` |
| `retired` | `in_stock`, `for_sale`, `sold`, `disposed` |
| `for_sale` | `sold`, `in_stock`, `retired`, `disposed` |
| `sold` | none (admin override only) |
| `disposed` | none (admin override only) |
| `lost` | `in_stock`, `disposed` |

**Admin override**: admins can force any transition. They MUST give a reason (min 10 chars). It is stored in the history event as `{"override": true, "reason": "…"}`.

### 5.3 Fields required on entering a status

The status-change dialog asks for these fields. StatusService refuses the change with `status_fields_missing` if they are missing.

| Entering | Required | Optional | Side effects |
| --- | --- | --- | --- |
| `received` | — | received date | Sets purchase `received_date` if blank. |
| `deployed` | `hostname` only when the item's category sets Hostname to Required (FIXES F-01 field modes); otherwise nothing | hostname (omitted when the category hides it), role note | — |
| `spare` | — | "spare for" item (stored as a `spare_for` link, FIXES F-04; was the tag `spare-for:<asset_tag>`) | — |
| `in_repair` | issue summary (creates a note of kind `issue`) | — | Sets condition to `faulty` if it was better. |
| `rma` | vendor, RMA/case number, date sent | tracking number, expected return | Creates an `rma_cases` row. Warns if warranty has expired. |
| `lent_out` | borrower name | due date, contact | Creates a loan row. |
| leaving `lent_out` | — | condition on return | Closes the open loan (`returned_on = today`). |
| leaving `rma` | outcome: `repaired`, `replaced`, `refunded`, `rejected` | replacement serial | If `replaced`, the user is offered: keep the same asset tag with the new serial (default), or create a new item and set the old one to `disposed`. |
| `for_sale` | asking price | listing URL | — |
| `sold` | sold date, sold price | buyer, sold via | Sets `archived`. Detaches children: the user picks to move them or sell them too. |
| `disposed` | date, method (`recycled`, `e-waste`, `binned`, `donated`, `parts_harvested`) | — | Same child handling as sold. **Disks**: MUST tick "data wiped / destroyed" (stored in history). |
| `lost` | date last seen | — | — |
| `retired` | — | reason | Clears rack position if the item is in a rack. |

### 5.4 Cascades to child items

When a parent changes to `in_repair`, `rma`, `lent_out`, `sold` or `disposed`, the dialog lists its children. For each child the user picks: **follow** (same status) or **detach** (move to a location, keep status). The default is follow for `sold` and `lent_out`, and detach for `rma` and `disposed`.

### 5.5 Consumables

Consumables only use `in_stock`, `retired` and `disposed`. Their quantity changes through stock movements (section 8.5), not status.

### 5.6 RMA cases (extra table)

`rma_cases`: `item_id`, `vendor_id`, `case_number`, `sent_on`, `tracking_out`, `received_back_on`, `tracking_back`, `outcome`, `replacement_serial`, `notes`. It is shown on the item's Purchases tab. The DDL is in section 3.

## 6. Asset tags, QR codes and label printing

There are two printers: a **DYMO LabelManager 280** (D1 tape, 180 dpi, USB) and a **Zebra ZPL printer with 40 × 25 mm die-cut labels**. Both are driven from the same templates. The Zebra gets native ZPL commands, and the DYMO gets a 1-bit raster rendered with Java2D.

### 6.1 Asset tag format

- Pattern: `{PREFIX}-{NUMBER}`. The prefix comes from the category's `tag_prefix`, else the global prefix (default `HL`). The number is zero-padded to `tag_digits` (default 6). Examples: `HL-000123`, `CBL-000042`.
- All prefixes share **one** sequence, so a number is never used twice across prefixes.
- Tags are case-insensitive on input and stored upper-case.
- Scanner input is normalised: trim, upper-case, and accept the tag without zero padding (`HL-123` → `HL-000123`). The dash is required: `HL123` is not read as a tag, so serial numbers such as `WX12345` are never mistaken for one. *(Settled 2026-12-06, phase 2.)*
- **PENDING-LABELS 5.1:** typed codes also accept `hl612` and a number only (`612`), but only **after** the serial and MAC lookups, so a serial still wins. A number several codes share opens a picker (7.2 of that doc). Reserving a batch takes its numbers from the same sequence and skips codes already in `tag_pool`, items or the code history.

### 6.2 QR code content

There is no web UI, so the QR holds a **bare code, not a URL**. Short content gives a small QR, which matters on 12 mm tape.

| Target | QR payload | Example | QR size |
| --- | --- | --- | --- |
| Item | asset tag | `HL-000123` | Version 1 (21 × 21 modules), alphanumeric mode, ECC M |
| Location | location code | `HOME-LAB-RACKA` | Version 1–2 |
| Blank tag | asset tag | `HL-000500` | Version 1. An unclaimed tag opens "Claim tag". |
| Connection | `C:` + first 8 hex chars of the uuid | `C:0190F3A2` | Version 1 |

- Asset tags and codes are upper-case letters, digits and `-`, so ZXing uses QR **alphanumeric mode** automatically. Pass `EncodeHintType.ERROR_CORRECTION = M` and `MARGIN = 2`.
- Minimum module size 2 dots on the DYMO (180 dpi → 0.28 mm) and 3–4 dots on the Zebra (203 dpi → 0.38–0.5 mm).
- QR codes are only printed on **12 mm DYMO tape** and on Zebra labels. 9 mm and 6 mm tape is too narrow for a QR that scans reliably, so those templates print text, or a Code128 barcode on 9 mm.

### 6.3 Your printers

> **FIXES B-01:** DYMO connections are `hid:auto`, `hid:0922:<pid>` or `hid:path:<os path>`, matched by `DymoDeviceFinder` (known LabelManager product ids after labelle's list, vendor-defined usage page preferred). No match shows what the computer sees and what to check, never a stack trace. Printers → Detect… and `inv print devices` list the HID devices.

#### DYMO LabelManager 280

| Property | Value |
| --- | --- |
| Tape | DYMO D1, widths 6, 9 and 12 mm (e.g. 45013 black on white 12 mm) |
| Resolution | 180 dpi (7.09 dots/mm) |
| Print head | 64 dots tall. Usable height: 12 mm tape ≈ 64 dots, 9 mm ≈ 48, 6 mm ≈ 32. Store these in printer `settings` so they can be adjusted after a test print. |
| Label length | Variable. Each label is a run of columns. The printer adds its own lead-in and margin, and you cut it with the built-in cutter. |
| Connection | USB. Vendor id `0x0922` (DYMO). Find the product id with `lsusb` (Linux), System Information (macOS) or Device Manager (Windows). It talks as a **USB HID** device. |
| Driver `dymo_lm` | Pure Java over **hid4java**. Works on Linux, macOS and Windows with no DYMO software. |
| Driver `javaprint` (Windows fallback) | If DYMO Connect is installed and the 280 shows up as a Windows printer, print the rendered PNG through `javax.print` to that printer. Verify this works with your DYMO Connect version before relying on it. |

**`dymo_lm` driver, how to build it** (MUST follow, MUST NOT guess the protocol):

1. Port the protocol from the open-source **labelle** project (formerly `dymoprint`), file `labelle/lib/devices/dymo_labeler.py` and its tape-size table. It supports the LabelManager PnP/280/420P family. Keep a comment with the labelle commit hash you ported from.
2. The label is sent **column by column**: each column is one vertical line of dots across the tape (64 dots = 8 bytes for 12 mm), prefixed by the line command. Before the columns come the setup commands for tape type, dot offset and bytes per line. The status request is used to detect "no tape" and "busy". Implement each command exactly as in labelle, with a Java constant per command byte.
3. Rendering: draw the template with Java2D into a `BufferedImage` `TYPE_BYTE_BINARY` that is `head_dots` tall (e.g. 64) and N dots long, then rotate it so each column becomes one line to send.
4. Device lookup: `connection = "hid:0922:<pid>"`, or `"hid:auto"` to pick the first DYMO device found.
5. **Linux permission**: install the udev rule `SUBSYSTEM=="hidraw", ATTRS{idVendor}=="0922", MODE="0660", GROUP="plugdev"` (labelle ships one too), then replug. The agent's `doctor` command (section 11) checks this.
6. If the device shows up as a USB drive instead of HID, it needs a mode switch. Follow labelle's documentation for that model.
7. **Test**: `inv print test --printer "DYMO LM280"` prints a calibration label: a 1-dot border, a 10 mm ruler and the text "64 dots". This shows the real usable height of the loaded tape.

#### Zebra, 40 × 25 mm labels

| Property | Value |
| --- | --- |
| Language | ZPL II |
| Resolution | 203 dpi (8 dots/mm) on most desktop Zebras (GK420d, ZD220/ZD230, ZD410/ZD421). A 300 dpi model is 11.8 dots/mm. Set `dpi` on the printer row. |
| Label size | 40 × 25 mm → **320 × 200 dots** at 203 dpi (472 × 295 at 300 dpi) |
| Media | Die-cut with gaps: `^MNY` (gap sensing). Direct thermal `^MTD` or thermal transfer `^MTT`, from printer `settings.media_type`. |
| Connection options | `tcp://<ip>:9100` (network, print directly, no agent) · `raw:<OS printer name>` (USB on Windows/macOS/Linux through the OS print queue in raw mode, via `javax.print` with `DocFlavor.BYTE_ARRAY.AUTOSENSE`) · `file:/dev/usb/lp0` (Linux USB, written directly) |
| Linux CUPS raw queue | `lpadmin -p zebra40x25 -E -v usb://Zebra/... -m raw` |
| Printer settings JSON | `{"darkness": 10, "speed": 3, "media_type": "D", "offset_x": 0, "offset_y": 0}` → `^MD`, `^PR`, `^MT`, `^LH` |
| Calibrate | `inv print calibrate --printer "Zebra 40x25"` sends `~JC` (media calibration). |

**Printer rows to seed** (Settings → Printers, editable). Until the open questions in 16.5 are settled, V2 seeds the Zebra with the placeholder connection `tcp://zebra.invalid:9100` and the DYMO with `agent_name = NULL`:

| name | driver | connection | media | dpi | agent\_name |
| --- | --- | --- | --- | --- | --- |
| DYMO LM280 | `dymo_lm` | `hid:auto` | `d1_12` | 180 | the hostname the DYMO is plugged into |
| Zebra 40x25 | `zpl` | `tcp://<zebra-ip>:9100` or `raw:<queue name>` | `40x25` | 203 | blank if TCP, else the hostname with the USB cable |
| PDF sheet | `pdf` | `file` | `a4_l7651` | 300 | blank |

### 6.4 Label templates

A template is JSON stored in `label_templates.layout`. Coordinates are in **mm**. Two renderers read the same JSON:

- `RasterRenderer`: Java2D → 1-bit image at the printer's dpi. Used for the DYMO, the PDF sheet, and every on-screen preview. Text uses bundled DejaVu Sans / DejaVu Sans Mono (incl. bold) loaded with `Font.createFont`. Antialiasing is off, so the output is crisp at 1 bit.
- `ZplRenderer`: emits native ZPL for `qr`, `barcode`, `text`, `line` and `rect` elements. An `image` element, or a font that isn't available, falls back to drawing that element with Java2D and embedding it as `^GFA` hex graphics.

**Layout schema**

```json
{
  "length_mm": "auto",               // DYMO only: "auto" = fit content + 2 mm, or a number
  "padding_mm": 1.0,
  "elements": [
    { "type": "qr",   "x": 1, "y": 1.2, "size": 9.6, "data": "{{ qr }}" },
    { "type": "text", "x": 12, "y": 1.0, "w": 40, "h": 5.0,
      "value": "{{ asset_tag }}", "font": "mono-bold", "size_mm": 4.2, "fit": "shrink" },
    { "type": "text", "x": 12, "y": 6.4, "w": 40, "h": 3.6,
      "value": "{{ name }}", "font": "sans", "size_mm": 3.0, "max_lines": 1, "fit": "shrink" }
  ]
}
```

Font size is in **mm of cap height**, not points, so it maps cleanly to both 180 and 203 dpi.

**Element types**

| Type | Keys | ZPL output | Notes |
| --- | --- | --- | --- |
| `qr` | `x`, `y`, `size`, `data`, `ecc` | `^FO…^BQN,2,<mag>^FDMA,<data>^FS` | Magnification = largest whole number of dots per module that fits `size`. In Java2D, draw ZXing's `BitMatrix` with whole-dot modules (no scaling blur). |
| `barcode` | `x`, `y`, `w`, `h`, `data`, `symbology` (`code128`, `datamatrix`) | `^BCN,<h>,N,N,N` / `^BXN` | Code128 is the choice for 9 mm DYMO tape. |
| `text` | `x`, `y`, `w`, `h`, `value`, `font` (`sans`, `sans-bold`, `mono`, `mono-bold`), `size_mm`, `align`, `max_lines`, `fit` (`shrink`/`clip`/`wrap`), `invert`, `if` | `^FO…^A0N,<h>,<w>^FB<w>,<lines>,0,<L/C/R>^FH^FD…^FS` | `shrink` lowers the size until it fits (down to 1.6 mm), then ends with "…". `if` = only draw when that placeholder is not empty. |
| `line` | `x1`, `y1`, `x2`, `y2`, `width_mm` | `^GB` |  |
| `rect` | `x`, `y`, `w`, `h`, `width_mm`, `fill` | `^GB` |  |
| `image` | `x`, `y`, `w`, `h`, `source` (`category_icon`) | `^GFA` | Dithered to 1-bit. |
| `repeat` | `elements`, `every_mm`, `count` | repeated fields | DYMO only: repeats a group along the tape (cable wraps). |

**ZPL text rules**: always emit `^CI28` (UTF-8, so Polish letters like ąęłóźż print correctly with font 0). Escape field data with `^FH` and replace `^` → `_5E`, `~` → `_7E`, `_` → `_5F`.

**Placeholders** (Pebble, autoescape off, `strictVariables` off so missing values render empty):

- Item: `asset_tag`, `name`, `model`, `part_number`, `serial_number`, `hostname`, `primary_ip`, `status`, `condition`, `qr`
- Related: `category.name`, `manufacturer.name`, `location.code`, `location.name`, `parent.asset_tag`, `slot`
- Purchase: `purchase.order_date`, `purchase.vendor`, `warranty_end`
- Custom fields: `custom.<field_key>` (only fields with `show_on_label = true`)
- Location target: `code`, `name`, `type`, `breadcrumb`
- Connection target: `label_text`, `a.item`, `a.port`, `b.item`, `b.port`, `cable.asset_tag`, `cable.custom.length_m`
- Filters: `date("yyyy-MM")` (built in), plus custom ones registered in a Pebble `Extension`: `bytes` (8001563222016 → "8 TB"), `last(8)` (last 8 characters, for long serials), `upper`, `default("–")`

### 6.5 Built-in templates

Seeded by migration, `is_builtin = true`. They can be duplicated and edited, not changed in place.

**DYMO D1 tape**

| Name | Tape | Layout | Typical length |
| --- | --- | --- | --- |
| DYMO – item | 12 mm | QR 9 mm on the left. Right: tag (mono bold, 4.2 mm), name (3 mm, 1 line). | 40–55 mm |
| DYMO – tag only | 12 mm | QR + tag. For small parts, RAM, disks. | 30 mm |
| DYMO – location | 12 mm | QR + location code (bold) + name. | 45–70 mm |
| DYMO – cable flag | 12 mm | No QR. `label_text` printed twice, in two halves with a 20 mm gap, so it reads on both sides when folded round the cable. | 70 mm |
| DYMO – cable wrap | 9 mm | `repeat` every 18 mm, 3 times: `label_text`. | 60 mm |
| DYMO – barcode | 9 mm | Code128 of the tag + tag text. | 45 mm |
| DYMO – text tag | 6 mm | Tag only, mono bold. | 25 mm |

**Zebra 40 × 25 mm** (shown at 203 dpi, 320 × 200 dots)

| Name | Layout |
| --- | --- |
| Zebra – item | QR 12 mm top-left (mag 4). Right of it: tag (bold), name (2 lines). Bottom row across: `S/N …` and `location.code · bought yyyy-MM`. |
| Zebra – disk | Tag (bold), capacity big (e.g. "8 TB"), model, S/N last 8, ZFS pool. QR 10 mm on the right. |
| Zebra – server | Tag, hostname big, primary IP, model. QR on the left. |
| Zebra – location | QR 16 mm on the left, code bold (shrink to fit), name below. |
| Zebra – blank tag | QR 16 mm centred, tag below. For the tag pool. |
| Zebra – barcode | Code128 of the tag across the full width, tag and name under it. For scanners that only read 1D codes. |

**Reference ZPL for "Zebra – item"** (what `ZplRenderer` MUST produce for item `HL-000123`, 203 dpi; a golden test compares against it):

```text
^XA
^CI28
^PW320
^LL200
^LH0,0
^MNY
^MTD
^MD10
^PR3
^FO8,4^BQN,2,4^FDMA,HL-000123^FS
^FO112,14^A0N,34,30^FH^FDHL-000123^FS
^FO112,54^A0N,24,22^FB200,2,2,L^FH^FDDell R730 #2^FS
^FO8,126^A0N,22,20^FB304,1,0,L^FH^FDS/N CN0X1234^FS
^FO8,156^A0N,22,20^FB304,1,0,L^FH^FDHOME-LAB-RACKA | 2025-03^FS
^PQ1
^XZ
```

Notes: `^BQN,2,4` = QR model 2, 4 dots per module → about 84 dots (10.5 mm) plus the quiet zone. `^BQ` places the code a few dots lower than `^FO`, so the y is set slightly smaller. `^PQ` carries the copies count.

**Template editor** (SHOULD): a Swing dialog. On the left, a `JTable` of elements with editable properties. On the right, a live preview (`RasterRenderer` at 4× zoom, with a mm ruler), refreshed 300 ms after the last change. A sample-item picker sets the data. A "Show ZPL" tab shows the generated ZPL for Zebra templates. The JSON is validated against `core/src/main/resources/label-template.schema.json` (networknt `json-schema-validator`).

### 6.6 Pre-printed blank tags

> **Replaced by PENDING-LABELS.md** (FIXES F-21): print new labels in batches (Tools / Pending Labels → **Print New Labels…**), stick them on, fill them later from the **Pending Labels** screen, by scanning, or with File → **Fill Label…**. An unfilled label is never an item.

### 6.7 Print flow and print agent

> **Retry (owner request, 2026-12-07):** Whenever a print doesn't go through, the print dialog says why in red and shows **Retry**: a direct print that fails (printer off, unplugged, unreachable, "the DYMO isn't connected"), a job the agent reports as failed, or a job no agent has picked up after 20 s (agent not running or its printer unavailable; the dialog keeps watching). Retry cancels the old job if there is one and prints again with the dialog's current printer, template and copies, so another printer can be picked first; it can be pressed again as often as needed. `PrintRetryGuiTest` covers an unreachable printer, a second Retry, and Retry after switching to a working printer. The print queue (Labels and Printing › Queue) keeps its own Retry for jobs.

> **FIXES B-01:** One routing rule for Print, Test Print, batch and auto-print: a PDF, a printer without an agent, or one whose agent is this machine (config `agent.name`, default the hostname) prints here; a printer on another machine's agent gets a queued job.

```text
Desktop/CLI "Print"
  → load targets + template, render:
       Zebra → ZPL text (UTF-8 bytes)      DYMO → column raster bytes      PDF → PDF file
  → printer.agent_name is empty and connection is tcp:// → open a socket, send, done
  → printer.driver = pdf                                 → save the PDF and open it with Desktop.open()
  → otherwise → INSERT INTO label_jobs (status 'queued', payload = bytes)
  → the agent named in printer.agent_name claims and prints it
  → the desktop dialog polls the job every 1 s and shows: queued → printing → printed | failed
```

**Print agent** (`inv agent`, MUST):

- Runs on each machine with a USB printer, e.g. the DYMO's machine. It is the same fat jar as the CLI.
- On start: registers itself in `agents` (name = hostname, or `--name`), then heartbeats every 30 s (`last_seen_at`). The GUI shows an agent as offline after 90 s without a heartbeat.
- Job loop (virtual thread, every 2 s):

```sql
START TRANSACTION;
SELECT j.id FROM label_jobs j JOIN printers p ON p.id = j.printer_id
 WHERE p.agent_name = ? AND j.status = 'queued'
 ORDER BY j.created_at LIMIT 5 FOR UPDATE SKIP LOCKED;
UPDATE label_jobs SET status = 'claimed', claimed_by = ? WHERE id IN (…);
COMMIT;
-- print each job, then:
UPDATE label_jobs SET status = 'printed' | 'failed', error = ?, finished_at = NOW(6) WHERE id = ?;
```

- Jobs claimed more than 5 minutes ago and never finished go back to `queued` (the agent probably crashed).
- Finished jobs older than 30 days are deleted by the scheduler, so the payload blobs don't pile up.
- Install as a service: systemd unit (Linux), WinSW (Windows), launchd plist (macOS). The files are in `packaging/agent/` (section 15).

**Print dialog** (desktop): printer (remembered per user), template (default from the category for that printer family), copies (1–20), preview image, **Print**. Shortcut `Ctrl+P` on any item, location or selection.

**Batch print**: select rows in any table → **Print labels**. One job, labels in table order. Mixed categories use each category's default template for that printer.

**Auto-print** (setting, default off): print a label on the default printer whenever an item is created. Filling a pending label never auto-prints: its sticker is printed already.

**Blank labels** (PENDING-LABELS.md 3.3, 3.6): print jobs can target `tag_pool` rows (blank targets). A direct print, a PDF or a finished agent job marks them printed (`LabelPoolService.printed` / `jobPrinted`). Zebra and PDF sheets print a batch in one job; a DYMO prints one label per job and waits for **Next** in the Print One by One window (one session per DYMO), because the LabelManager 280 has a manual cutter.

**Errors** shown in the dialog, with the job kept for **Retry**: agent offline, printer not found (HID device missing), no tape / out of labels (from the status reply), TCP connection refused or timed out (3 s), head open (Zebra `~HS` status, SHOULD).

## 7. Scanning workflows

A barcode scanner is the main input in front of a rack. Every common job MUST take one scan plus at most 2 key presses or clicks.

### 7.1 Scan input sources

> **FIXES B-02:** A field that expects a code has the client property `hlinv.scanTarget`: with it focused, a scan stays in the field and its Enter runs (Open by Tag, Move dialog, audit window, scan field; pickers later). Every dialog focuses its first input field when it opens.

> **SPEC-MENUS:** The scanner `KeyEventDispatcher` ignores key events with Cmd, Ctrl or Alt held (SPEC-MENUS 5.4).

| Source | How it works |
| --- | --- |
| USB or Bluetooth HID scanner (2D, reads QR) | Types the code very fast, then Enter. Any 2D imager in keyboard mode works, e.g. a Netum or Eyoyo 2D scanner. Set it to **US keyboard layout** with an Enter suffix. |
| Phone as scanner (MAY) | A "scan to PC" app that types into the focused window over Wi-Fi or Bluetooth, e.g. Barcode to PC. The desktop app treats it exactly like a USB scanner. No phone app is built. |
| Scan field | Always visible in the main toolbar. Accepts a tag, location code, serial number or MAC typed by hand. `F2` or `Ctrl+L` focuses it. |
| CLI | `inv scan` reads codes from stdin, one per line, in the chosen mode (section 11). |

**Catching scans anywhere in the desktop app** (MUST): a global `KeyEventDispatcher` registered on `KeyboardFocusManager`.

- It buffers printable characters. When **6 or more** characters arrive less than **35 ms** apart and end with Enter, it treats them as one scan. It consumes those key events and calls `ScanController.handle(code)`.
- Slower typing passes through to the focused field as normal. Timing thresholds are in settings.
- If a text field has focus and the burst is a scan, the dispatcher removes the already-typed characters from that field (it remembers the field and caret position when the burst started).
- The scanner keyboard layout problem: on a Polish keyboard layout the `-` key and others may arrive as different characters. Normalise the common swaps (e.g. `/` ↔ `-`), and document setting the scanner to US layout.

**Code resolution order** (`ScanService.resolve(String code)` returns a sealed type `ScanResult`: `ItemHit | LocationHit | UnclaimedTag | MultipleItems | ConnectionHit | Unknown`):

1. Trim and upper-case. Normalise the tag (`HL-123` → `HL-000123`).
2. Exact asset tag → item.
3. Tag in `tag_pool`, not claimed → "Claim tag" dialog.
4. Exact location code → location.
5. `C:` prefix → connection.
6. Exact serial number → item. Several matches → a pick list.
7. MAC address in any format (`aa:bb:…`, `AA-BB-…`, `aabb.ccdd.eeff`, 12 hex digits) → the interface's item.
8. Nothing found → "Unknown code" dialog with **Create item with this serial** and **Search for it**.

> **LABEL-REASSIGN 6.4 (built):** A code given up in a reassignment resolves to `RetiredCode` (after step 3): in every mode an info bar under the toolbar says "HL-000200 was retired on 2026-12-09. It was on Mouse B, which is now HL-000123. Peel this label off." with **Open Mouse B** and, for admins, **Reuse this code…** (Reassign Label), plus the error beep; nothing else happens. `inv scan` prints it as a failed scan with "(see inv tag history <code>)". An unclaimed pool tag still opens Claim Tag, and the info bar also offers **Use this blank tag…** (put it on an existing item, LABEL-REASSIGN 5.2). In **audit** mode it is listed under the problem type **Old label found**, and the audit summary counts old labels separately from unknown codes (the scan is stored as `unknown` in `audit_scans` and classified when the audit is read).

### 7.2 Scan modes

A mode selector (`JComboBox` with icons) sits next to the scan field. The current mode also shows in the status bar in a coloured badge, because a scan in the wrong mode does the wrong thing. `Esc` returns to View mode.

| Mode | Flow |
| --- | --- |
| **View** (default) | Scan → open the item or location in the main panel. |
| **Move** | Scan the destination location **first**. It locks as the target (a yellow banner: "Moving to HOME-LAB-RACKA"). Then scan items one after another. Each scan moves that item at once and adds a row to a "Moved" list with an **Undo** button. Scanning another location changes the target. |
| **Status** | Pick the target status first, e.g. `deployed`. Each scan applies it. If required fields are missing, the short status dialog opens. |
| **Check out / in** | Scan an item. No open loan → loan dialog. Open loan → returned with one Enter. |
| **Add to parent** | Scan the parent (e.g. a server) first, then scan disks and RAM. Each becomes its child. A slot prompt is optional (Enter skips). |
| **Stock** | Scan a consumable → a small dialog with a big quantity spinner focused. Type a number, Enter = use, `Shift+Enter` = add stock. |
| **Print** | Scan → reprint that item's label on the current default printer. |
| **Audit** | See 7.5. |
| **Link** | Pick the link type, scan the first item, then everything it links to (SPEC-MENUS 9.2). |
| **Fill** (`Mod+Shift+G`) | PENDING-LABELS 6.1: sticky category + type, location (+ U, face) and status with pins; scanning a pending label opens a quick form docked beside the scan log, code locked, draft and sticky fields filled in; **Fill** = `Mod+S` / `Mod+Enter`. Scanning with unsaved input asks "Save HL-… first?"; a scan that isn't a code goes into the focused text field (quick serial); a queue from "Fill These" shows "Next: HL-…" with **Skip**; an item code opens it, a location code sets the sticky location; every fill has **Undo** in the log; Stop (`Esc`) shows "8 filled, 2 saved as drafts, 1 skipped". `inv scan --mode fill`. |
| **Tag & Place** (`Mod+Shift+T`) | PENDING-LABELS 6.2: scan a location (shown big), then labels: each gets the place as its draft location (and the U typed for a rack). A note field is open for 3 s after each label. An item's code asks "Move it here?". Never creates items. Stop shows "14 labels tagged in 3 places" with **Fill Them Now**. `inv scan --mode tag-place`. |

**Pending labels in the other modes** (PENDING-LABELS 5.1): View opens the Fill window (a not-printed label asks "Fill it anyway?"); a filled one opens its item with "Filled from a pending label on …"; a thrown-away one says why (admins: **Bring back**); a code with our prefix that nothing has says "No label HL-009999 has been printed." Move with a target sets the label's draft location ("HL-000612 tagged at Rack A (still waiting to be filled) · Undo"). Status, Check out, Add to parent, Stock, Print and Link refuse with "HL-000612 isn't an item yet · **Fill…**" and an error beep. Reassign mode keeps taking a blank label at step 1 (LABEL-REASSIGN "claim existing").

**Feedback on every scan**: a short sound from `javax.sound.sampled` (OK = high beep, error = low double beep; can be turned off), a green or red flash on the scan field, and a line in the status bar. A repeat scan of the same code within 2 s is ignored.

### 7.3 Item quick panel (after a scan)

> **SPEC-MENUS:** Header buttons get Alt mnemonics only on Windows/Linux; on the Mac their tooltips show the menu shortcut (SPEC-MENUS 8.3).

In View mode a scanned item opens its full item screen (section 12). Its top strip is built for one glance:

1. Photo thumbnail, name, asset tag (big, monospace), status chip, condition chip
2. Location breadcrumb (clickable), parent item if any
3. Action buttons with shortcut letters: **M**ove, **S**tatus, **N**ote, **P**rint, **L**end, **E**dit. `Alt+letter` triggers them.
4. Key facts: model, serial (click to copy), hostname/IP (click opens `http://ip` with `Desktop.browse()`), warranty end with days left

### 7.4 Quick add

> **SPEC-MENUS:** Save & add another is now `Mod+Shift+Enter`; `Mod+Shift+N` opens the full New Item form (SPEC-MENUS 8.3).

`Ctrl+N` anywhere opens a short form: category, name, location (defaults to the last used), serial (focus it and scan the manufacturer's barcode sticker), photo (pick a file). **Save** assigns the tag and offers **Save & print** (`Ctrl+Enter`). Everything else can be added later. `Ctrl+Shift+N` = "Save & add another" with the same category and location.

### 7.5 Audit mode (stock check)

This checks that what the system says is in a place is really there.

1. Open a location → **Start audit**. Choose "Include sub-locations" (default on). This creates an `audit_sessions` row.
2. The audit window shows three lists side by side: **Expected** (should be here, not scanned yet), **Found**, and **Problems**. A progress bar shows found / expected.
3. Scan each item. Each scan is saved in `audit_scans` with a result:
   - `found`: expected here → moves to Found.
   - `misplaced`: the system says it lives elsewhere → a prompt: **Move it here** (Enter) or **Leave it** (`Esc`).
   - `unknown`: code not found → offer to create it.
   - `duplicate`: already scanned in this session → ignored with a low beep.
   - **Unused label found** (PENDING-LABELS 7.7): a pending label → error beep and **Fill…** · **Set draft location here** · **Void…**. Stored as `unknown`, listed and counted separately. A pending label is never expected, even with a draft location in the audited place, and never missing.
4. Child items count as found when their parent is scanned. Consumables ask for the counted quantity and save a stock movement of reason `audit` for the difference.
5. **Finish** shows a summary: X found, Y missing, Z moved here, W unknown (plus old labels and unused labels found). For each missing item: **Mark lost**, **Ignore** or **Set location**.
6. The session is kept and listed on the location screen with its date. The dashboard shows "Last audited" per site.
7. An audit left open survives closing the app. It reopens from the location screen.

### 7.6 Database connection loss

There is no offline mode, because the app works straight on MySQL.

- If a query fails with a connection error, the status bar turns red ("Database db.example.lan unreachable – retrying"). Hikari keeps retrying in the background. Forms keep their typed content.
- Scans made while the database is down are **queued in memory** and shown as "3 scans waiting". They run in order when the connection comes back. If the app closes first, they are written to `pending-scans.json` in the config folder and replayed at next start, after asking.
- **Each waiting scan stores its time** (LABEL-REASSIGN 6.3). `pending-scans.json` holds `[{"code": "HL-000123", "at": "2026-12-09T10:00:00Z"}]`; the older plain list of codes still reads (replayed without the check). On replay, if `asset_tag_history` shows the code changed owner after that time (`TagService.driftSince`), it isn't applied automatically: "HL-000123 was reassigned after this scan. Apply it to Mouse A (owner at scan time), to Mouse B (owner now), or skip it?" Applying it to the owner at scan time runs the scan with that item's current code; the choice is hidden when that item was purged.

## 8. Purchases, warranty, maintenance, loans, consumables

These features answer "what did it cost, is it still covered, what needs doing, and who has it".

### 8.1 Purchases

- **New purchase** page: vendor (searchable, create inline), order number, order date, currency, shipping, URL, invoice upload. Below that, line items.
- **Line items**: either pick existing items, or **"Create N items"**: give a count, category, name pattern (`WD Red 8TB #{n}`), price each, warranty months. This creates N items in status `ordered` (or `received` if a received date is set), with consecutive tags.
- **Invoice parsing** (MAY): upload a PDF, extract text with `Apache PDFBox`, and prefill order number, date and total. The user always confirms.
- **Total cost of an item** = `unit_price` + its share of shipping (split by price share) + the sum of maintenance costs. Show it on the item page as "Total cost of ownership".
- **Received**: setting the purchase's received date offers to move all its `ordered` items to `received` in one click.
- **Purchases list**: date, vendor, order no., item count, total, received yes/no. Filter by vendor, year, unreceived.

### 8.2 Warranty

- Warranty lives on the purchase line: `warranty_end` (computed from months, editable) and `warranty_type`.
- Item page shows a chip: **In warranty – 213 days left** (green), **Expires in 21 days** (amber, ≤ 30 days), **Expired 2025-04-01** (gray), **No warranty** (none).
- A daily job at 08:00 local time sends a notification for each warranty ending in exactly 30 days and in 7 days (thresholds set in settings). It never sends the same alert twice: dedupe key `warranty:{line_id}:{days}`.
- Saved view "Warranty expiring in 90 days" is seeded.
- Moving to `rma` with an expired warranty shows a warning, not a block.

### 8.3 Maintenance

- **Plans** repeat. Examples to seed as disabled templates:
  - UPS: replace battery, every 1095 days (3 years)
  - UPS: self-test, every 90 days
  - Server: clean dust filters and fans, every 180 days
  - Server/switch: check firmware, every 90 days
  - NAS: ZFS scrub check, every 30 days
  - Fire extinguisher (rack room): check, every 365 days
- A plan on a **category** applies to every active item in it. The due list expands it per item.
- **Due list** (`/maintenance`): overdue (red), due in 7 days (amber), upcoming 30 days. Each row has a **Log done** button. It opens a short form (date = today, action from the plan, summary, cost, parts used). Parts used are picked from items or consumables, and consumables get a stock movement of `−qty`.
- After a log is saved, `next_due = performed_on + interval_days`.
- Daily job: notify for plans due within `remind_days_before`, and again when overdue (once, then weekly).
- Item page **Maintenance** tab: plans on this item (and its category) plus the full log, newest first.

### 8.4 Loans

- Lend from the item page or the Check out scan mode: borrower (free text, with autocomplete from past borrowers), contact, due date (default +14 days, from settings), condition out.
- Status changes to `lent_out`. The previous status is saved in the loan, and offered back on return.
- **Loans page**: open loans (overdue first), then history. Overdue loans show red, with days overdue.
- Daily job: notify on the due date and every 7 days after, while still open.
- Return: condition in, notes. Status goes back to the saved status (editable).

### 8.5 Consumables and stock

- A consumable item is one stock line, e.g. "M6 cage nuts" (`pcs`), "Cat6 cable, bulk" (`m`), "Thermal paste MX-4" (`g`).
- Quantity changes only through stock movements: **+ Add stock** (reason `purchase`, optional purchase link), **− Use** (reason `used`, optional "used on" item), **Adjust** (reason `adjustment`, needs a note), and audit counts.
- **Low stock**: when `quantity < min_quantity`, show a red badge, list it on the dashboard "Low stock" card, and send a notification once per drop below the threshold.
- **Shopping list** view: all low-stock consumables with the last vendor and last unit price, exportable as CSV or Markdown.
- Same consumable in several places: create one item per location (e.g. "Cage nuts – Rack A" and "Cage nuts – Shelf 2"). A `transfer` movement moves quantity between two of them in one transaction (− on one, + on the other).

## 9. Notes, attachments, history

Notes hold what you know about an item. Attachments hold its files, inside MySQL. History holds every change ever made, and is never edited.

### 9.1 Notes

- Markdown with GitHub extras: tables, task lists, fenced code (for config snippets). Parsed by `commonmark-java` with the GFM tables and task-list extensions, rendered to HTML, and shown in a read-only `JEditorPane` with an `HTMLEditorKit` style sheet (monospace code blocks, light grey background). Raw HTML in notes is escaped, never rendered.
- Editing: a split view, `JTextArea` (monospace) on the left and a live preview on the right, refreshed 300 ms after typing stops.
- **Kinds** with icons: `note` (default), `issue` (red), `fix` (green), `config` (monospace badge). The notes list can be filtered by kind.
- **Pinned** notes show at the top of the item's Overview tab.
- Edits keep old versions in history events. An "edited" label shows the time, and clicking it shows a line diff (`java-diff-utils`).
- **Mentions**: `#HL-000045` in a note becomes a link. Clicking it (a `HyperlinkListener` with a custom `inv://item/HL-000045` scheme) opens that item. The mentioned item shows "Mentioned in" backlinks.
- **Mentions are stored by item** (LABEL-REASSIGN 6.1): when a note is saved, each `#CODE` is resolved to the item owning it at that moment and stored in `note_mentions (note_id, item_id, code_at_save)`. An edit keeps the stored item for codes the note already had, drops codes no longer in the text and resolves new ones. Rendering links the stored item (`inv://item/<id>`) and shows its **current** code, with the tooltip "Written as HL-000123" when it differs; codes with no stored row fall back to the text link. The note text stays as typed. "Mentioned in" backlinks come from `note_mentions` by item id.
- Keys: `Ctrl+Shift+M` on an item screen starts a new note, and `Ctrl+Enter` saves it.
- Notes are included in global search (`FULLTEXT` on `notes.body`).

### 9.2 Attachments

- Add by drag-and-drop onto the item screen (`TransferHandler` for file lists), the **Add file** button (`JFileChooser`), or **Paste** (`Ctrl+V` of an image from the clipboard, e.g. a screenshot).
- Max file size 50 MB (setting). The MySQL server needs `max_allowed_packet` ≥ 64M.
- Allowed types: images (jpeg, png, webp, gif), pdf, txt, md, json, yaml, conf, cfg, xml, csv, zip, tar.gz. HEIC is refused with a hint to convert first.
- Storage: the bytes go into `attachment_blobs` keyed by SHA-256, so an identical file is stored once. Insert with `INSERT IGNORE`, streamed with `setBinaryStream`.
- Images: thumbnails at 256 px and 1024 px (Thumbnailator, JPEG quality 0.85) made on upload in a `SwingWorker`, stored in `attachment_thumbs`. EXIF orientation is applied. EXIF GPS data is stripped before storing (re-encode the image).
- PDFs: first-page thumbnail rendered with PDFBox (`PDFRenderer.renderImageWithDPI(0, 50)`).
- Gallery on the item screen: a grid of thumbnails. Double-click opens a viewer window with zoom and next/previous. **Set as main photo** is in the right-click menu.
- **Open** writes the file to a temp folder and opens it with `Desktop.open()`. **Save as…** uses `JFileChooser`.
- **Config backups**: an attachment of kind `config_backup` shows its date and **Compare with previous** (a side-by-side text diff).
- **Manuals for a model** (SHOULD): stored with `owner_type = 'model'` and `owner_id = UUID.nameUUIDFromBytes(manufacturerId + "|" + model)`. They show on every item of that model.
- Blobs no longer referenced by any attachment are deleted by the nightly scheduler.

### 9.3 History log

- Every create, update, delete, restore, move, status change, print, scan action and loan writes one `history_events` row.
- Written in the same transaction as the change, so history can never miss a change.
- `changes` holds only changed fields as `{"field": [old, new]}`. Foreign keys are stored as id **plus** display value, e.g. `{"location_id": [{"id": "…", "code": "HOME-LAB-SH2"}, {"id": "…", "code": "HOME-LAB-RACKA"}]}`. This keeps history readable after a location is renamed or deleted.
- `request_id` groups all events from one action (e.g. a bulk move of 20 items). `host` records which machine did it, and `source` records desktop, CLI or agent.
- **Item History tab**: a timeline, newest first, in plain sentences: *"Alice moved it from HOME-LAB-SH2 to HOME-LAB-RACKA · 2 h ago · desktop on ws-01"*, *"Status in\_stock → deployed"*. Filter by action.
- **Activity screen**: all events, filterable by user, action, entity type and date range. Export to CSV.
- History is append-only. No service method updates or deletes it. Purging a soft-deleted item keeps its history.

## 10. Search, views, dashboard, reports

Finding any item MUST take under 1 second on 10,000 items, over the LAN to `db.example.lan`.

### 10.1 Global search

- The search field in the toolbar (`Ctrl+F`, or `/` when no text field has focus). Results show in a popup list as you type, 200 ms after the last key, on a background thread. A newer search cancels the older one.
- Searches: asset tag, name, serial, model, part number, hostname, IP, MAC, description, notes, tags, location code and name.
- Ranking:
  1. Exact asset tag, serial, MAC, IP or hostname match
  2. `MATCH(…) AGAINST(? IN BOOLEAN MODE)` on `ft_items`, each word given a trailing `*`
  3. Fallback `name LIKE ?` with `%term%`, when full-text finds fewer than 5 results (catches words shorter than `innodb_ft_min_token_size`)
- Results grouped: Items (max 8), **Pending labels** (max 4, PENDING-LABELS 4.3), Locations (max 4), Notes (max 4), then "Show all in Items". Arrow keys move, Enter opens. Pending labels show only in their own group, when the query is a code, a number, or matches a draft value; Enter opens the Fill window. They are never in Items, item search, item counts, reports or the item CSV export.

- Archived items come last, greyed, with an "archived" chip.
- A searched code also lists its earlier owners from `asset_tag_history` under its current owner: "Formerly on Mouse A (until 2026-12-09) · now HL-000512" (LABEL-REASSIGN 6.5). Enter opens that item; a retired code shows only these lines.

### 10.2 Filter language

The Items screen search box accepts `key:value` filters, combined with AND. The same language works in the CLI: `inv ls 'status:spare cat:"Hard drive"'`.

| Filter | Example | Meaning |
| --- | --- | --- |
| `status:` | `status:deployed,spare` | any of the listed statuses |
| `cat:` | `cat:"Hard drive"` | category, including sub-categories |
| `loc:` | `loc:HOME-LAB-RACKA` | location **and everything under it** (`path LIKE`) |
| `tag:` | `tag:10gbe` | has tag. `-tag:spare` = does not have it |
| `cond:` | `cond:faulty` | condition |
| `mfr:` | `mfr:dell` | manufacturer |
| `parent:` | `parent:HL-000045` | children of this item. `parent:none` = top-level only |
| `warranty:` | `warranty:<90d`, `warranty:expired` | warranty ends within / has ended |
| `bought:` | `bought:2025`, `bought:>2024-06-01`, `bought:this_year` | order date. `this_year` = the current calendar year in `display_timezone` (used by the seeded view "Bought this year") |
| `price:` | `price:>500` | unit price in the default currency |
| `has:` | `has:photo`, `has:serial`, `has:invoice`, `-has:location` | field present |
| `custom.<key>:` | `custom.capacity_bytes:>=8TB`, `custom.smart_status:Warning` | custom field via `JSON_EXTRACT`/`->>`. Size suffixes KB, MB, GB, TB. |
| `archived:` | `archived:true` | include sold, disposed and lost |
| `code-history:` | `code-history:HL-000123` | every item that ever had the code, archived ones included (LABEL-REASSIGN 6.5) |
| `label:` | `label:needed`, `label:none,outdated`, `label:printed` | label state (LABEL-REASSIGN 2.3). `needed` = state `none` or `outdated` and not sold, disposed or lost |
| free text | `r730 idrac` | full-text search on the rest |

The parser is `core/.../search/QueryParser.java`, a small hand-written tokenizer (quotes, `-` negation, comparison operators). It outputs a `SearchQuery` record, which `ItemSearchDao` turns into SQL with bound parameters only, never string-built values. A bad filter throws `QueryParseException` with the token and its position, shown under the search box in red.

### 10.3 Items screen

> **FIXES F-12:** Every other table sorts by header click: ascending → descending → original order, Shift+click adds a column (up to 3). `HTable` installs `HRowSorter` by default; cells compare by meaning (`ValueOrder`: numbers and money numerically, sizes by bytes, dates chronologically, status and other enums in their declared lifecycle order, text in natural order with the Polish collator, case-insensitive) and empty cells stay last in both directions. Each table's sort is kept in ui-state.json under `sort.<table name>`. The Items table keeps its SQL sort (`setSortable(false)`), and so does the category field list, whose order is its content (Up/Down). Code that reads data for a selected row uses model rows (`HTable.selectedModelRow()`, `convertRowIndexToModel`). A location's item list has a Price column (the latest purchase line's unit price). A right-click on a row outside the selection selects that row before the context menu opens (every `HTable`). A location's item list has a context menu (Open, Edit…, Move…, Change Status…, Print) and publishes its selection to the actions whenever it changes.

> **FIXES F-13 / SPEC-MENUS 7.3:** Every item list (Items screen, a location's items, the rack view, the item screen's title) has one context menu (`ItemMenus`), built from the shared actions: Open · Edit…, Duplicate…, Move…, Change Status…, Put Into…, Take Out of Parent, Lend… / Return, Use or Add Stock… · Add Note…, Attach File…, Tags ▸ · Cut, Copy, Copy Cell, **Copy Special ▸**, Paste · Print Label… · Show in Location, Show History · Delete…. Shift+F10 and the Menu key open it at the selected row. **Copy Special ▸** (named so it doesn't clash with Copy) starts with **Copy "…"** (the right-clicked cell), then one entry per field of the item from `ItemFacts` (core), including fields not shown as columns, each with a preview: Asset tag, Name, Serial number, Model, Manufacturer, Part number, Hostname, IP, Location code, Location path, Status, Condition, Category and type, Purchase date, Price, Warranty end, Tags, then the custom fields (labels and units from the category), and **MAC addresses ▸** (one per interface); empty fields are disabled with "(empty)". Then **All fields as text** (`Field: value` lines), **All fields as JSON** (raw values and codes), **Row as tab-separated**, **Selected rows with header** (several selected) and **All rows in this list**. With several rows selected a field entry copies that field for each row, one per line. Fields load in the background when the menu opens ("Loading fields…").

> **LABEL-REASSIGN (built, desktop):** Tools → **Reassign Label…** and **Swap Labels…**, Item → **Label ▸** (Give This Label to Another Item…, Put an Existing Label on This Item…, Print Label…, Mark as Printed, Mark as Missing, Code History; the same submenu in the item context menu, SPEC-MENUS 7.3). Reassign Label is a non-modal window with three steps driven by `TagService.plan` (a rolled-back dry run): the label (card, refusals in a red bar, admin options Bring back / Reuse / Adopt), who gets it (an existing item picker or a new item: Add Item opens with the code locked and the reassignment runs on save; an unclaimed blank tag switches to **Use this blank tag**, where a new item goes through Claim Tag), details (old owner, B's old code, prints, reason, warnings with **I understand**), a live summary and Mod+Enter. After Reassign: a toast with Undo, **Edit → Undo Reassign Label**, refreshed screens, a To do list, saved-view updates and the print dialog for the ticked labels. The item header shows **No label** / **Label out of date · Reprint**; the History tab starts with **Codes**; Activity filters `code_reassigned` and `code_reassign_undone`. Admins get a one-time prompt after the upgrade to mark every unlabelled active item as labelled.

> **SPEC-MENUS 6 (built):** Item lists use `ItemTransferHandler`: Copy/Cut put the visible rows (TSV + HTML) and the item ids (`ItemSelection`, a JVM-local flavor) on the clipboard; Cut marks the items (`ItemClipboard`): dimmed italic rows, a status-bar note "3 items cut – select a location or item and paste (Esc to cancel)"; the marks clear after a paste, on Esc, or when anything else is copied. Paste (and drops) go through `ItemMoves`: onto a location in the tree, a location's list (empty area: click it to clear the selection) → move there (a rack opens the Move dialog with the rack preset to pick the U; after Copy, not Cut, it asks "Move 3 items to …?"); onto one item row → Put Into (slot prompt). The location tree copies `CODE\tName`. Text pasted onto the Items table (not a field): one code per line (tags, serials, MACs, resolved like a scan) filters the list with the new `asset:` filter ("Show these 14 items", unknown codes in a toast); rows with a tab-separated header ask "Import 14 rows?" and open the CSV import at the mapping step (tab is now a detected delimiter). The scan field processes each pasted line as a scan in the current mode, asking first above 20 lines. **App undo (6.4):** `ItemUndo` pushes entries onto the session's `AppUndoStack` for Move (Move dialog, paste, drops, placing in a rack, Remove from Rack, Mount at…), Put Into, Take Out, Edit (`ItemService.revert`: puts back the old editable and custom values, refused with "Changed by someone else since" when the version moved on) and Delete (restore; needs the role that restores). Scan Move mode keeps its own Undo Last Scan.

> **SPEC-MENUS 7 (built):** Common rules in `Popups` (right-click selects the row unless it is in the selection; Shift+F10 / Menu key). Location tree (7.4): Open, Show Items Here · New Sub-location…, New Item Here… · Rename…, Edit…, Move… (picker; not itself or inside it) · Copy, Paste, Copy Code · Print Label…, Start Audit Here… · Delete…. Rack view (7.5): an item → Open, Move…, Change Status…, Remove from Rack, Mount at Front / at Rear / Full Depth, Cut, Copy, Print Label…; an empty U → Place Item Here…, New Item Here…, Paste (stacks the cut items from that U); the frame → Print Location Label…, Export PNG…, Start Audit Here…. Other places (7.6): attachments (Open, Save As…, Set as Main Photo, Copy — the image for photos, else the file name — Delete…), notes (Edit…, Pin / Unpin, Copy, Delete…), item history (Copy), Activity rows (Copy, Open Item), print queue rows (Retry, Cancel, Copy Error), notifications (Open, Mark as Read, Mark All as Read), every table header (Columns ▸ checkboxes, Reset Columns; the Items table's own column picker gained Reset Columns).

> **FIXES F-04 (built):** Linked items. Migration V8 adds `link_types` (seeded `paired_with`, `accessory_of`, `belongs_with`, `spare_for`, `replaces` as in FIXES 4.1) and `item_links` (both-ways pairs stored once with `a_item_id` < `b_item_id`); Java migration V9 `SpareTagsToLinks` turns `spare-for:<tag>` tags into `spare_for` links and removes the tags. `LinkService` (core) refuses self links, consumables and duplicates with clear messages, writes `link`/`unlink` history on both items, soft-deletes links with the item and restores them with it. The spare status and the RMA "replaced, new item" outcome create `spare_for` / `replaces` links. Desktop: link chips in the item header (amber "… is elsewhere: CODE" for separated `paired_with`/`accessory_of` pairs where neither is deployed), a **Links** tab (Link to…, Unlink, Open), **Item → Link to…** (Mod+K, also in the item context menu) with **Create linked item…**, **Link types** tab in Categories and Fields (editors add, admins delete). Moving (Move dialog, paste, drops) offers "Also move" checkboxes per type (one-way types: the accessory follows the device, not the reverse); lending, returning, selling, disposing and retiring list linked items with checkboxes. Scan Move mode moves `always` items at once and offers ticked ones as **Also move HL-000231 (Enter)** in the scan bar (Enter in the empty scan field accepts; the next scan drops the offer). The print dialog has **Also print linked items** (types that print together, or every link when none of the selection's links do); templates get `links.<type_code>` lists of `{asset_tag, name}` and the seeded **DYMO – pair tag** template. The audit summary adds "HL-000231 is missing but HL-000230 (paired with) was scanned" for links that move together (desktop and `inv audit finish`). New scan mode **Link** (Scan menu, Mod+Shift+9): pick the type in the scan bar, scan the first item, then each item to link to it; Esc ends the group, a second Esc leaves the mode. Search `linked:TAG`, `link:code` / `-link:code`, `separated:true` and the seeded saved view **Separated pairs**; CLI `inv link`, `inv unlink`, `inv links`, `inv show` lists links; CSV column `links` (`code:TAG;…`, resolved after all rows are created).

> **SPEC-MENUS 9 (built):** Categories have `hidden` (V8). **File → New Category…** and the item form's category picker (**Create category "…"** for unmatched text, **+ New category…**, and a **+** button) open `NewCategoryDialog` (name, parent, icon, colour, prefix, consumable, serial required, DYMO/Zebra default labels, Copy fields from…, a field table); after saving the category is selected in the form and its fields appear without losing what was typed. Tools → Categories and Fields (editors): **Show hidden**, Hide/Show, Merge into… (admin; same-key fields carry over, others go under `_removed`), Restore default categories (admin), the delete-field confirm shows the number of items with a value. Changing a field's type (admin) converts every value or is refused listing up to 10 failing items. Deleted fields' values stay under `custom._removed.<key>` and the daily print-agent job `purge_removed_values` drops them after 30 days; `_`-keys are hidden in Copy Special, `inv show` and CSV. CLI `inv cat ls|add|field add|edit|hide|unhide|merge|rm`. New permission `EDIT_CATEGORIES` (editor); 14.3 updated. The quick add form and Claim Tag use the same picker. The CSV import mapping step lists the file's category values that name no category (hidden ones count as existing; names compare as the database does), each with a category picker (hidden left out) and, for editors, **Create…** with the value filled in; the picked category replaces that value in the import (`CsvService.importCsv(…, categoryMap, …)`), blank leaves it to **Create missing…** (#2). As in the item form, a category made there stays even if the import is cancelled.

> **Custom icons (owner request, 2026-12-07):** Your own category icons, stored in the database so every device has the same set. Migration V10 adds `custom_icons` (name `[a-z0-9][a-z0-9_-]{0,29}`, unique; picture as PNG scaled down to fit 128 px; audit columns); a category's `icon` refers to one as `custom:<name>`. `IconService` (core): add (PNG, JPEG, GIF or BMP up to 2 MB; editor, `EDIT_CATEGORIES`), list, `usedBy`, delete (admin, `MANAGE_CATEGORIES`; refused while a category uses it, naming them), and a cheap `stamp()` (count and last change). Desktop: `CustomIcons` caches the pictures, loads them at login and checks the stamp every minute and whenever an icon window opens, so icons added on another computer appear without a restart; `Icons.get("custom:…")` draws them at any size (the tag icon until loaded, and in older clients). `IconPicker` is the chooser in New Category and Categories and Fields (**Choose…** next to the icon name), with search, your icons first, **Add your own…** and **Delete**; Categories and Fields has an **Icons** tab to manage them; the category list and category pickers show each category's icon. CLI: `inv icon ls|add <file> [--name]|rm <name>`; use one with `inv cat edit "Mini UPS" --icon custom:mini-ups`. SVG files are not accepted (no SVG renderer is bundled).

- A `JTable` with a custom `AbstractTableModel` that loads rows in pages of 200 (keyset paging on the sort column + id) as the user scrolls.
- Default columns: photo (24 px thumbnail), asset tag, name, category, status (coloured chip renderer), location code, serial, updated. A column picker (right-click the header) adds any field, including custom fields with `show_in_list`. Column order and widths are saved per user in `~/.homelabinv/ui-state.json`.
- Sort by clicking a header (sorted in SQL, not in Swing). Multi-select with `Ctrl`/`Shift`.
- **Bulk actions** (toolbar + right-click menu): move, change status (only transitions valid for all selected), add/remove tag, set category, print labels, export CSV, delete. **Print labels for all listed…** prints every item of the current filter, not only the selection; with a `label:` filter (the **Needs a label** view) it is also a **Print labels for all** button next to the view name.
- Optional column **Previous codes**: the codes the item had before its current one, from `asset_tag_history` (LABEL-REASSIGN 6.5).
- A view switch: Table, Tree (grouped by location in a `JTree`), and Cards (a photo grid in a `JList` with a custom renderer and `HORIZONTAL_WRAP`).

### 10.4 Saved views

- Save the current query, columns and sort under a name. Personal, or shared (admin only).
- Pinned views show in the sidebar under "Views".
- Seeded shared views: **All spares**, **Deployed**, **Faulty / for parts**, **In repair or RMA**, **Lent out**, **Warranty expiring in 90 days**, **No photo**, **No location (orphans)**, **For sale**, **Bought this year**, **Needs a label** (`label:needed`, LABEL-REASSIGN 2.3).

### 10.5 Dashboard

The first screen after login. A `MigLayout` grid of cards, refreshed when opened and every 60 s.

| Card | Content |
| --- | --- |
| Totals | Owned item count, total purchase value (default currency), power draw of deployed items (W) |
| By status | JFreeChart horizontal bar chart, one bar per status in its status colour. Click a bar to open the filtered Items screen. |
| Needs attention | Clickable counts: overdue maintenance, overdue loans, warranties ending ≤ 30 days, low stock, items in RMA > 30 days, offline agents, failed print jobs |
| Recent activity | Last 10 history events |
| Recently added | Last 6 items, with thumbnails |
| Racks | One small `RackPanel` per rack (read-only), with U used / total and watts |
| Spending | JFreeChart line chart: purchase total per month, last 24 months |
| Last audit | Per site: date of the last finished audit and days since |

### 10.6 Reports (SHOULD)

Each report is a screen with a table and **Export CSV** / **Export PDF** (PDFBox) buttons. Also available as `inv report <name>`.

- **Value**: total cost by category, by location and by year. Sold totals, and net spend (bought − sold).
- **Power**: watts per rack and per site, and the yearly cost at the price per kWh in settings (e.g. 1.10 PLN/kWh). Formula: W × 24 × 365 / 1000 × price.
- **Disks**: every disk with capacity, power-on hours, SMART status, ZFS pool and host, highest power-on hours first.
- **Insurance export**: a PDF of all owned items with photo, serial, purchase price and date, grouped by site.

## 11. Command-line tool (`inv`)

The CLI is a picocli app in the `cli` module, shipped as `homelabinv-cli.jar` with an `inv` launcher script (`inv` / `inv.cmd`). It uses the same `core` services as the desktop app, so every rule (status machine, history, rack overlap) applies.

### 11.1 Global behaviour

- Global options: `--config <file>`, `--json` (machine-readable output), `--quiet`, `--no-color`, `-v` (debug logging).
- **Identity**: `inv login` asks for the app username and password, checks them, and saves the username in the config file. History events then name that user, with `source = cli`. This is for attribution, not security: anyone with the config file has the database password anyway (section 14).
- Item arguments accept an asset tag (`HL-123` or `HL-000123`), a serial number or a MAC, using the same resolution as scanning (7.1). Location arguments accept a location code.
- Output: aligned tables with ANSI colours (status in its colour). `--json` prints one JSON object or array, with stable field names matching the database columns.
- **Exit codes**: `0` OK · `1` unexpected error · `2` validation error · `3` not found · `4` database unreachable · `5` conflict (changed by someone else, or a rack overlap) · `6` printer or agent error · `8` `inv update check`: an update is available · `9` `inv tag`: a warning needs `--accept-warnings` (LABEL-REASSIGN.md 8).
- Shell completion: `inv completion bash|zsh` (picocli `AutoComplete`; its bash script also works in zsh with `bashcompinit`). picocli does not generate fish scripts, so `fish` exits 2 with a hint. *(Phase 2.)*

### 11.2 Commands

| Command | Example | What it does |
| --- | --- | --- |
| `login` / `logout` / `whoami` | `inv login alice` · `echo pw \| inv login alice --password-stdin` | Set the CLI user. Saves `cli.user` and `session.token` in the config file. |
| `db status` | `inv db status` | Host, MySQL version, schema version, row counts, latency |
| `db migrate` | `inv db migrate` | Run Flyway migrations (needs the migrate account, section 14) |
| `ls` | `inv ls 'status:spare cat:"Hard drive"' --sort name --limit 50` | List items with the filter language (10.2) |
| `show` | `inv show HL-123` | Full item: fields, location path, children, interfaces, purchase, warranty, last 10 history events |
| `add` | `inv add --cat "Hard drive" --name "WD Red 8TB" --loc HOME-LAB-SH2 --serial WX12… --price 899 --vendor "Example Shop" --bought 2026-11-20 --warranty-months 36 --print` | Create an item. `--count 4` creates 4 with consecutive tags, and names get `  #1 `…`  #4 ` added. Also `--parent`/`--slot`, `--rack-u`/`--height`/`--face`, `--tag a,b` (free tags), `--tag-as HL-000500` (use a specific asset tag), `--set field=value`, `--custom key=value`. |
| `edit` | `inv edit HL-123 --set hostname=hv-02 --set primary_ip=192.168.1.12 --custom smart_status=OK` | Change fields |
| `mv` | `inv mv HL-123 HL-124 HOME-LAB-RACKA --rack-u 12 --height 2 --face front` | Move one or more items. The last argument is the location. |
| `into` | `inv into HL-045 HL-130 HL-131 --slot "Bay 1"` | Put items inside a parent item (first argument) |
| `status` | `inv status HL-123 rma --field vendor="Example Shop" --field case_number=RMA-5521 --field sent_on=2026-12-05` | Change status. Missing required fields → exit 2 with the list of missing fields. |
| `lend` / `return` | `inv lend HL-123 --to "Dave" --due 2026-12-20` · `inv return HL-123 --condition good` | Loans |
| `tag` | `inv tag add HL-123 10gbe spare` · `inv tag rm HL-123 spare` | Tags |
| `tag state` / `tag history` | `inv tag state HL-000123` · `inv tag history HL-000123` · `inv tag history --item HL-000512` | A label code's state (owner, unclaimed / voided blank tag, retired, never issued, with dates), every owner a code had (newest first, with reassignment ids), or every code an item had (LABEL-REASSIGN.md 8) |
| `tag reassign` | `inv tag reassign HL-000123 --to HL-000200 --reason "sold A without the label"` · `inv tag reassign HL-000123 --to-new --cat Mouse --name "Logitech M705" --loc HOME-OFFICE` | Move a printed label's code to another item (tag, serial or MAC) or onto a new item (`inv add` options). Options for reassign, claim, adopt and reuse: `--old-owner new-code\|swap`, `--old-code retire\|pool`, `--reason`, `--print` / `--printer` (print the labels that need it afterwards), `--accept-warnings`, `--yes`, `--json`. Without `--yes` it prints the plan (numbered summary, `! warning` lines) and asks `Reassign? [y/N]`; `--json` prints the plan or result and never asks, so `--json` without `--yes` is a dry run. After success: `Done. Reassignment <id>  (undo: inv tag undo <id>)`. Exit `0` done · `2` refused · `3` not found · `5` conflict · `9` needs `--accept-warnings`. |
| `tag swap` | `inv tag swap HL-000123 HL-000200 [--stickers-already-swapped \| --swap-stickers]` | Swap two active items' codes; the stickers are already on the right devices by default |
| `tag claim` / `adopt` / `reuse` | `inv tag claim HL-000600 --item HL-000200` · `inv tag adopt HL-001500 --item HL-000200` · `inv tag reuse HL-000200 --item HL-000300` | An unclaimed blank tag onto an existing item (`--bring-back` for a voided one, admins), and the admin cases: adopt a never-issued code, reuse a retired one |
| `tag undo` | `inv tag undo <reassignment-id>` | Undo a reassignment (own ones for 24 h, admins any) |
| `note` | `inv note HL-123 --kind issue "Fan 3 noisy above 40% PWM"` | Add a note. With no text, it opens `$EDITOR`. |
| `attach` | `inv attach HL-123 invoice.pdf --kind invoice` | Upload a file |
| `loc ls` | `inv loc ls --tree` | Location tree with item counts |
| `loc add` | `inv loc add --parent HOME-LAB --name "Rack A" --short RACKA --type rack --units 42` | Create a location. `--type street` (top level only); `--type address` = `site`. |
| `loc rack` | `inv loc rack HOME-LAB-RACKA` | ASCII drawing of the rack, front and rear, U by U |
| `stock` | `inv stock HL-200 -12 --reason used --note "cage nuts for R730"` | Consumable stock movement (`+n` or `-n`) |
| `print` | `inv print HL-123 HL-124 --printer "Zebra 40x25" --template "Zebra – item" --copies 2` | Print labels. Defaults: default printer, category's template for it. |
| `print loc` | `inv print loc HOME-LAB-RACKA --printer "DYMO LM280"` | Location label |
| `print test` / `print calibrate` | `inv print test --printer "DYMO LM280"` | Test label / Zebra `~JC` |
| `print jobs` / `print retry` / `print cancel` | `inv print jobs --failed` · `inv print retry <job-id>` | Print queue (a job id prefix is enough) |
| `print preview` | `inv print preview HL-123 --template "Zebra – item" --out label.png` | Save the rendered PNG. With `--zpl`, print the ZPL to stdout. |
| `tags generate` | `inv tags generate --count 50 --printer "Zebra 40x25"` | Reserve and print blank tags (6.6). `--no-print` only reserves. `inv tags ls` lists batches, `inv tags void HL-000501` voids a damaged tag. Kept as the older form of `inv labels`. |
| `labels` | `inv labels batch -n 50 --printer zebra --dry-run` | Pre-printed labels (PENDING-LABELS 9.1): `batch` (`--printer none` marks printed, `--printer pdf --out f.pdf`, a DYMO prints one at a time and asks "Cut it, then press Enter [r=reprint, s=skip, q=stop]", refused with exit 2 without a terminal), `ls`, `show`, `fill` (asks for required fields in a terminal; `--into HL-000400`; `--anyway` for a not-printed label), `draft` / `--clear`, `void --reason`, `unvoid` (admin), `printed` / `--not` with ranges `HL-000600..HL-000629`, `reprint`, `undo-fill`, `batches`, `batch-cancel`. Codes accept `HL-000612`, `hl612`, `612`; an ambiguous number is an error listing the matches. Exit codes for `inv labels`: 0 done, 1 error, 2 usage, 3 wrong state, 4 conflict. |
| `scan --mode fill` / `--mode tag-place` | `inv scan --mode tag-place --to HOME-LAB-RACKA` | Fill mode: a label line opens it, a non-code line is its serial, the next label (or the end) fills it with the draft and `--cat/--to/--status`. Tag & Place: location lines set the place, label lines get it as their draft location. |

| `scan` | `inv scan --mode move --to HOME-LAB-RACKA` | Read codes from stdin, one per line (a USB scanner in a terminal works) and act on them in that mode |
| `scan --mode reassign` | `inv scan --mode reassign --old-code pool --print` | Reassign scan mode from a terminal (LABEL-REASSIGN.md 5.3, 8): pairs of lines, the label to move then the device's current label. Defaults from `--old-code retire\|pool`, `--print`/`--printer` (print every label needed at the end), `--reason`. Stops with an error (exit 2, or 9 for the sold-item warning) on anything that would need a decision, the same code twice, a non-active device or half a pair at the end. |
| `audit` | `inv audit start HOME-LAB-SH2` · `inv audit scan` · `inv audit show` · `inv audit finish --mark-lost` | Stock check from a terminal |
| `maint due` / `maint log` | `inv maint due` · `inv maint log HL-077 --plan "UPS self-test" --summary "passed"` | Maintenance |
| `report` | `inv report power --csv power.csv` | Reports (10.6) |
| `import csv` | `inv import csv items.csv --dry-run` | Bulk import (13.5) |
| `export csv` | `inv export csv 'loc:HOME' > home.csv` | Export with the same columns as import |
| `disk import-smart` | `inv disk import-smart sda.json sdb.json` | SMART import (13.3); exit 3 when a serial is unknown |
| `webhooks` | `inv webhooks add https://automation.example.lan/hook --secret … --event item.created`, `ls`, `rm <id>` | Outgoing webhooks (13.2), admin |
| `backup` | `inv backup --out /mnt/backup/homelabinv` | Run a `mysqldump`-equivalent export (15.4) |
| `agent` | `inv agent --name pi-dymo` | Run the print agent and scheduler in the foreground (section 6.7). `--no-scheduler` = print only. |
| `agent doctor` | `inv agent doctor` | Check DB access, list HID devices (is the DYMO visible and accessible?), check each printer's connection, and print the fixes for anything wrong |
| `users` | `inv users grant dave editor` · `inv users ls` · `inv users disable dave` · `inv users enable dave` | Give an auth user a HomelabInv role (also re-enables them), list roles, or block / unblock someone (admin only). Disabling deletes their saved sessions. The last active admin can't be demoted or disabled (`last_admin`). Passwords are managed in auth.users, not here. |

## 12. Desktop UI (Swing + Nimbus)

> **FIXES F-16:** No code is shown to users. Every stored code goes through `Labels.of` (core `messages.properties`, e.g. `deployed` → "In use"; a `messages_pl.properties` can follow). Status chips are a coloured dot and the name on a light tint. The CLI's human output uses the names; `--json` keeps codes. Filters and CLI arguments accept both (`status:in_stock`, `status:"in stock"`).

The desktop app is plain Swing with the **Nimbus** look and feel, laid out with MigLayout. It is one main window with a navigation tree on the left and screens on the right.

### 12.1 Look and feel setup (MUST)

> **FIXES F-18a:** Design system in `desktop/.../ui/`. `Ui` holds the spacing steps (4/8/12/16/24/32), MigLayout constraints and fonts (title 20 pt semibold, heading 15 pt bold, body, secondary 12 pt grey, monospace), all scaled with the text size. `Tokens` names every colour with a light and a dark value; text tokens keep 4.5:1 contrast on surface, zebra and hover rows in both themes (tested). Shared components: `ScreenHeader`, `Card`, `SectionHeader`, `FormBuilder`, `EmptyState`, `LoadingState`, `InlineMessage`, `Toast` (bottom right, 4 s, optional Undo), `Chip`, `Badge`, `Buttons`/`ButtonBar` (one primary per view, red destructive buttons on the left, Mac: Cancel left of the default button, Windows/Linux: OK first). `HTable` defaults: 28 px rows scaled with the font, no grid, zebra, hover, numbers right-aligned, full text as tooltip when a cell is cut, `setEmptyText` drawn when there are no rows. Icons are line icons drawn as vectors in `Icons` (16/20/24, sharp at any scale) instead of a downloaded SVG set, so no new dependency; JSVG plus Tabler can replace the drawings later behind the same `Icons.get(name, size)`. `AppIcon` draws the app icon and writes the PNG set, `.ico` and `.icns` (`java -cp homelabinv-desktop.jar dev.homelabinv.desktop.ui.AppIcon <dir>`); the window and Dock use it. Every dialog is kept on screen; the main window has a 900×600 minimum and remembers its bounds.

> **FIXES F-18b (pass 1):** `ScreenshotTour` (desktop test, opt-in: `./gradlew :desktop:test --tests '*ScreenshotTour' -Dhlinv.shots=before|after -Dhlinv.theme=light|dark [-Dhlinv.fontSize=11..20]`) seeds a database, opens every sidebar screen, the item and location screens, the rack view, Add Item (full and quick), Categories and Fields, Settings, About, the command palette, the print dialog, the error dialog and the login dialog, and writes `docs/screenshots/<screen>-<before|after>-<light|dark>.png` (with `-Dhlinv.fontSize` it appends `ui.font_size` to the config and the size to the name: `<screen>-after-<theme>-<size>.png`). Fixed from the before set: the shared table renderer kept "right-aligned" after the first number cell, so text columns ended up right-aligned or centred (Labels, rack list, built-in fields); placeholders never showed because Nimbus ignores `JTextField.placeholderText` (`text/Placeholders` paints them for every field that sets it); the toolbar stretched both text fields and pushed **New item** off the window; the Items screen gave the spare height to the filter-chip row instead of the table; the dark theme had white rack slots, white chart plots and a light-on-light scan badge (theme tokens now); the dashboard's activity showed "editor created it" without a subject for locations; Labels showed media codes (`d1_12` → "12 mm tape"); the error message sat in a white box (Nimbus' "+NotInScrollPane" states); Categories opened on an empty form (now the first category); empty lists got designed empty texts (Maintenance, Loans, Stock, Purchases, Activity, interfaces, cables; any other `HTable` says "Nothing here yet"). **Pass 2 (issue #3, text size 11 and 20, light and dark):** fixed pixel sizes now scale with the text size through `Ui.px(n)` (n given for 13 pt, unchanged at 13) and `Ui.w`/`Ui.h`; window and viewport sizes use `Ui.size`, which grows with the text but never shrinks below the 13 pt size, and so do `Ui.rememberBounds` minimums. At 20 the sidebar rows overlapped and cut labels ("Labels and Pri…"): its row and header heights, width, header font, the Locations `+` button, the location-tree rows and the default divider (240, limits 180–400) scale. Tables cut their key columns ("HL-000…", "2026-1…", "HOME-LAB-RA…") while empty columns kept their space: every `HTable` now sets each column's minimum width from its header and first 50 rows (at most 180 px scaled) after the rows change; when those minimums don't fit, the columns shrink to them and the table scrolls sideways; the Items defaults (30/260/120) and Activity's "What" width scale. The Activity filter row squeezed the date fields to "fr"/"to": they keep their width and move to a second row above 15 pt. Settings opened at a fixed 900×640 with a 250 px page list, so at 20 the list covered the page and "General" lost its first letter (and at 11 "Categories, fields, conditions, link ty…" was cut): the size scales and the list column is as wide as its longest entry (at least 250 px scaled); the page beside it scrolls. Categories and Fields ran off the bottom of the screen at 20 with no scrollbar: its sizes scale, the form scrolls and the dialog stays on screen. Also scaled: dashboard card heights and chart text (tick 10 / label 12 at 13) plus room for the last date label ("Dec-202"), the Item form's category `+` and type box, the Items count, the Labels preview, the print dialog's copies and preview, the error dialog's text width, the command palette and the loading bar, and the fixed sizes in Add Field, Printer, Maintenance plans, Tag batch, Purchase, Users, Shortcuts, USB devices and the settings table. Not scaled: the rack drawing's unit numbers and face titles (readable, not cut; the rack keeps its own 20 px-per-U scale). Not done yet: a screen-by-screen sign-off by the user, and checks on macOS and Windows (only Linux was captured).

> **FIXES F-19:** Master artwork `packaging/icons/homelabinv.svg` (1024 grid; a white three-unit rack on the accent blue, the same shapes `AppIcon` draws). Gradle `:desktop:generateIcons` (part of `assemble`) renders `build/icons/png/homelabinv-<16…1024>.png`, `homelabinv.ico` and `homelabinv.icns` (written directly, so no `iconutil` step on the macOS runner); `appImage` and `jpackage` pass `--icon` in the host's format; the Linux tar.gz ships `icons/` and `install.sh` copies them into `~/.local/share/icons/hicolor/<n>x<n>/apps/homelabinv.png` with `Icon=homelabinv`. Every window gets the icon set when it opens (`AppIcon.installForAllWindows`, an AWT window listener), the Dock/taskbar icon is set where supported, and About, login and the connect wizard show the 128 px icon. Deviation: the in-app PNGs are rendered at start-up from `AppIcon` instead of being stored under `resources/icons/app/`; JSVG is not added (the SVG is the reference for the vector drawing).

In `main()`, before any component is created, and on the EDT:

```java
SwingUtilities.invokeLater(() -> {
    for (UIManager.LookAndFeelInfo info : UIManager.getInstalledLookAndFeels()) {
        if ("Nimbus".equals(info.getName())) {
            UIManager.setLookAndFeel(info.getClassName());
            break;
        }
    }
    NimbusTheme.apply(settings.theme(), settings.fontSize());  // colours + font, see below
    new MainFrame(context).setVisible(true);
});
```

- **Themes**: "Nimbus Light" (stock Nimbus, default) and "Nimbus Dark". Dark sets these Nimbus keys before creating windows: `control` `#3c3f41`, `info` `#2b2b2b`, `nimbusBase` `#18202a`, `nimbusBlueGrey` `#3c3f41`, `nimbusLightBackground` `#2b2b2b`, `nimbusFocus` `#4a88c7`, `nimbusSelectionBackground` `#2f65ca`, `nimbusSelectedText` `#ffffff`, `text` `#e6e6e6`, `nimbusDisabledText` `#8a8a8a`. A theme change needs an app restart (Nimbus caches painters).
- **Font size**: setting 11–20 pt (default 13). Apply with `UIManager.getLookAndFeelDefaults().put("defaultFont", new Font(Font.SANS_SERIF, Font.PLAIN, size))`. Row heights of tables scale with it (`fontSize × 1.8`).
- **HiDPI**: Java 21 scales automatically on Windows and macOS. The setting "UI scale" (1.0, 1.25, 1.5, 2.0) multiplies the text size, which every window and layout follows, so it applies at once on every OS.
- **Status colours** (from 5.1) are drawn by a shared `StatusChipRenderer`: a rounded rectangle in the status colour with white or black text, picked by contrast.
- Icons: vector line icons, `Icons.get("item", 16)` (see the F-18a note above).

### 12.2 Start-up flow

1. Load the config file (section 14). If there is none, open the **Connect to database** wizard: host (prefilled `db.example.lan`), port `3306`, database `homelabinv`, username, password, TLS mode, and a **Test connection** button that shows the MySQL version and latency.
2. If the schema is older than the app, show "Database needs migrating" with the version numbers. Only an admin with the migrate account can run it from here, or use `inv db migrate`.
3. **Login dialog**: username (remembered), password, "Remember me on this computer". Remembering stores a random 32-byte token in the config file, and its SHA-256 hash in table `user_sessions` (`user_id`, `token_hash`, `host`, `created_at`, `last_used_at`, `expires_at` = 90 days). The table is in section 3.
4. Main window opens on the Dashboard.

### 12.3 Main window

> **FIXES B-03:** The navigator is the one source of the current screen. The sidebar follows it (menu, shortcuts, Back/Forward, links, search): an item screen highlights Items, a location its node in the tree. The sidebar navigates on mouse release and Enter, so clicking the highlighted entry still goes there.

> **FIXES F-09:** The sidebar is two parts. **Navigation** (`SidebarNav`, a painted list, not a `JTree`): Dashboard; INVENTORY: Items (count), Locations; WORK: Maintenance (red badge: overdue), Loans (red: overdue), Stock (low), Purchases; LABELS: Labels and Printing (red: failed jobs); INSIGHTS: Activity, Reports; SAVED VIEWS: pinned views, then Manage…. Rows are 28 px with a 16 px icon, the label and a badge pill shown only above 0; group headers are 11 pt grey uppercase and collapse with a chevron (remembered in `ui-state.json`); the current screen has a rounded accent background, hover a light highlight; one click navigates, ↑/↓ and Enter/Space work with focus. Mod+1–9 follow this order (Dashboard, Items, Locations, Maintenance, Loans, Stock, Purchases, Labels and Printing, Activity). Badges come from `DashboardService` every 60 s and after location/item changes. **Location tree** (`LocationTree`, below, own scroll): header "LOCATIONS" with a filter field (narrows to matching names/codes and their parents, matched text bold-underlined) and **+** (File → New Location…); sites → … → bins with a type icon and item count; opens one level at a time and remembers what was expanded; a location screen selects its node, an item screen **reveals** its location (parents expanded, row tinted, nothing selected, no focus change); right-click gives Open, Show Items Here, New Location Inside…, Edit Location…, Copy Code, Copy Name; items and locations can be dropped onto nodes. Width 240 px by default, 180–400 px, remembered; **Mod+B** (View → Show Sidebar) switches between the full sidebar and a 48 px icon rail (icons, tooltips, badges as dots), remembered.

> **SPEC-MENUS:** The menu bar row is replaced by SPEC-MENUS section 3 (full menu bar, Mac screen menu bar).

| Area | Content |
| --- | --- |
| Title | `HomelabInv – <user> @ db.example.lan` |
| Menu bar | **File**: New item, New location, New purchase, Import CSV, Export CSV, Backup now, Exit · **View**: each screen, Theme, Font size, UI scale · **Tools**: Print queue, Generate blank tags, Label templates, Printers, Agents · **Admin**: Users, Categories & fields, Settings · **Help**: Keyboard shortcuts, About (versions of app, Java, MySQL, schema) |
| Toolbar | Back / Forward, scan mode selector + scan field (7.2), global search (10.1), New item, Print |
| Left sidebar | A `JTree`: Dashboard, Items, Views (pinned saved views), **Locations** (the live location tree, loaded lazily per level, with item counts), Purchases, Maintenance, Loans, Stock, Labels, Activity, Reports |
| Centre | `CardLayout` of screens. Back/Forward history (`Alt+Left` / `Alt+Right`), max 50 entries. |
| Status bar | DB status dot + latency (green < 50 ms, amber < 300 ms, red = down) · scan mode badge · default printer + its agent online/offline · waiting scans count · user |

The sidebar and centre sit in a `JSplitPane`. Window size, position, maximised state, split positions and table columns are saved in `ui-state.json` in the config folder, and restored at start.

### 12.4 Screens

> **FIXES F-05:** No dialog takes a typed asset tag, location code or category name. `Picker<T>` (desktop `components/`) is one field for all three: suggestions after 150 ms from a background query (up to 8, two lines: icon, **tag/code + name**, then location · status, breadcrumb · rack free U, or parent), ↑/↓/Enter/Esc while the list is open (otherwise Enter and Esc belong to the dialog), the picked value as a bold token with ✕, "…" or F4 for a browse window (items: a filterable, sortable table; locations: the tree with counts and **New location…**; categories: the tree), scan target on, and "No item HL-000999" when typed text matches nothing; Save calls `resolveTyped()` first. `PickedList<T>` collects several picks (with quantities for parts). Uses and their restrictions: item form (category; location; parent: not consumables), Move (locations, racks show free U; scan + Enter moves at once), Put Into (not the moved items, their parts or consumables), maintenance (plan item and category; parts used with quantities), purchase (existing items: only those without a purchase line; batch category), Claim Tag (category, location), Connect to… (items with interfaces, then that item's free ports; cable), location form (parent: not itself or anything inside it), Categories (parent: not itself or its sub-categories). Core helpers: `ItemService.descendantIds`, `freeRanges`/`rackFreeText`, `PurchaseService.itemsWithLines`. Also: Open by Tag or Code (one picker for an item **or** a location; ↓ in the empty field lists the last 10; scan + Enter opens), Rack → Place item here (`PlaceItemDialog`: only unracked, non-consumable items whose height fits at the clicked U, refused ones say why; ↓ lists the unracked items in the rack and its room; F-14's docked panel replaces it later), the Items filter's **Location…** / **Category…** chips (a picker writes `loc:CODE` / `cat:"Name"` into the filter; each such part shows as a chip with ✕; the filter text stays the source, so saved views are unchanged), and the scan bar and audit field (pickers in free-text mode: typing shows matching items and locations, preselecting none; a click, or ↑/↓ then Enter, sends that row's code, and so does Enter when the text is exactly a shown row's code; otherwise Enter sends the raw text (a fast scanner never opens the list), so unknown tags can still be claimed). The global search box opens a typed exact tag or location code on Enter. `Pickers.linkTarget` (not itself, not consumables) is ready for the Link dialog, which F-04 builds. The GUI test checks every dialog it opens for a plain `JTextField` named `*Tag`, `*Code` or `*Location`.

> **FIXES F-08:** Add Item and Edit Item open in their own **non-modal** window, so the main window and other item windows stay usable; each has its own form state and saves in the background. Mod+N always opens a new one, titled "New item 1", "New item 2"… (then the item's name once typed), cascaded 24 px from the last. The Window menu lists them; Mod+W (and Esc) closes the front one, asking first when it has unsaved changes; quitting (window close, File → Exit, the Mac Quit) asks once for all unsaved item windows. Opening Edit for an item that already has a window brings that window forward. Buttons: **Save** (Mod+S, save and close), **Save & New** (Mod+Shift+Enter: keeps category, type, location and parent), **Save & Duplicate** (Mod+D: keeps everything except serial, hostname and IP; the asset tag is new anyway). Deviation: on the Mac the window is a modeless `JDialog` owned by the main window, not a `JFrame` with its own menu bar.

> **FIXES F-07:** `CompletionField` (desktop `components/`) suggests values typed before: Manufacturer and Vendor (their tables), Model (narrowed to the manufacturer), Part number (narrowed to the model), OS, Firmware, Slot, custom text fields (values of that field within the category and its sub-categories), Tags (the last comma-separated part) and Borrower (past loans). `SuggestionService` returns each list most used first; the field loads it once in the background and caches it for the session. After the first character and 150 ms, up to 8 matches show (starts-with first, then contains, the matching part bold); the rest of the best match appears after the caret, selected, but only while typing (never for a value filled in by code). Tab accepts and moves on (the field handles Tab itself, `setFocusTraversalKeysEnabled(false)`), Shift+Tab goes back, → at the end accepts and stays, Enter accepts the highlighted entry, Esc closes the list and drops the inline part. Accepting uses the stored spelling ("dell" → "Dell"). A manufacturer, vendor, tag or borrower not seen before shows a small "new" marker and is created on save. V7 adds `KEY ix_model (model)` and `KEY ix_part (part_number)` on `items` (expand-only; this build still writes to schema 6).

> **FIXES F-06:** Every location picker (for users who may edit locations) ends its list with **+ New location…** and, when the typed text matches nothing, **Create location "Shelf 3"…**. Both open the compact New Location dialog (`LocationDialog.ask`): name prefilled from the text, parent from the picker or else the last parent used (remembered per computer), type suggested from the parent (under a site → room, under a room → shelf, under a rack or shelf → container) with only the types SPEC 4.1 allows under that parent, short code suggested (SPEC 4.2, e.g. `SHLF03`), rack units for racks. Save creates it and puts it straight into the field; nothing else on the form changes.

> **SPEC-MENUS:** Categories move to Tools → Categories and Fields and open to editors (SPEC-MENUS 9).

| Screen | Content |
| --- | --- |
| Dashboard | Section 10.5 |
| Items | Section 10.3: search box with filter language, table / tree / cards, bulk actions |
| Item | Header strip (7.3), then a `JTabbedPane`: **Overview** (all fields, custom fields, pinned notes, children table) · **Interfaces** (ports table + connections, "Connect to…" dialog, print cable label) · **Purchase & warranty** (purchase lines, warranty chip, RMA cases, sale details, total cost) · **Maintenance** · **Loans** · **Notes** · **Files** · **History** |
| Item form | New/Edit. MigLayout, label column + field column. Category first, because it decides the custom fields shown below. Inline validation: red border + message under the field. `Ctrl+S` save, `Esc` cancel, warns about unsaved changes. |
| Location | Section 4.5, incl. `RackPanel` for racks |
| Purchases | List (10 columns, filters) + editor with a lines table and **Create N items** |
| Maintenance | Due list (overdue / 7 days / 30 days) with **Log done**, plus plans |
| Loans | Open loans (overdue first) and history |
| Stock | Consumables with quantities, low-stock filter, shopping list export |
| Labels | Tabs: Templates (list + editor, 6.5), Printers (edit + **Test print**), Agents (name, OS, last seen, scheduler holder), Print queue (jobs with status, Retry, Cancel), Tag pool (a link to the **Pending Labels** screen, PENDING-LABELS.md 4.1) |
| Pending Labels | PENDING-LABELS.md 4.2: Labels (filter chips, search by code, number or draft words, Fill on Enter), Batches (Print again, Cancel batch, Export codes, Show labels), Filled and voided. Sidebar INVENTORY with a grey badge of labels waiting. |
| Activity | Section 9.3 |
| Reports | Section 10.6 |
| Settings | Tabs: General (currency, tag prefix/digits, timezone for display), Scanning (timing, sounds), Labels (default printer per family, auto-print), Notifications (13.1), Appearance (theme, font, scale) |
| Users / Categories | Admin tables with edit dialogs. The category dialog includes the custom-field editor (add, reorder by drag, edit type and options). |

**Dialogs**: Move (location tree with a filter field; rack U, height and face fields appear when the target is a rack; live overlap check) · Status change (only allowed targets in the combo, then the required fields from 5.3 appear, then the children cascade table) · Print (6.7) · Claim tag · Loan / Return · Stock · Unknown code · Audit (a separate non-modal window, 7.5).

### 12.5 Threading and errors (MUST)

> **SPEC-MENUS:** The error dialog shows its message in a selectable `ValueArea` (SPEC-MENUS 5.5).

- **No database call on the Event Dispatch Thread.** Every load and save runs in a `SwingWorker` through a helper `Background.run(task, onSuccess, onError)`. The UI shows a wait cursor and, after 300 ms, a small progress indicator in the status bar.
- Buttons that start a save are disabled until it finishes, so a double-click can't save twice.
- Errors open `ErrorDialog`: a short plain message (e.g. "That rack position is taken by HL-000045 Dell R730 #1"), with a **Details** toggle for the stack trace and a **Copy** button. `ValidationException` messages are shown next to the field instead, when there is one.
- `StaleDataException` (another user changed the row) → "Changed by dave on ws-02 at 14:02. Reload and redo your change?" with **Reload**.
- While an item screen is open, it checks the row's `version` every 15 s. If it changed, a yellow bar appears: "Changed by someone else – Reload".
- A global `Thread.setDefaultUncaughtExceptionHandler` logs and shows `ErrorDialog`, so nothing fails silently.

> **FIXES F-10:** An **Up** button (▲) follows Back and Forward; its tooltip names the target ("Up to Basement (⌘↑)"). Item inside another item → the parent item; item with no parent → its location with the item selected in the list; location → its parent; site → the Locations overview; anything else disabled. **View → Up** (⌘↑ on the Mac, Alt+Up elsewhere; the menu name also says "Up to …"). Up is ordinary navigation, so Back returns step by step. Item and location screens keep their clickable breadcrumb (site › … › parent item).

> **FIXES F-11:** **Help → Search Commands…** (⇧⌘O / Ctrl+Shift+O) opens a command palette (`CommandPalette`): an undecorated floating window with a search field and a live list of every registered action, every saved view and every Settings page (F-17 adds its pages through `CommandPalette.SOURCES`); screens are there as their View actions. Each row shows the name, where it lives (the real menu path, e.g. "Item", "View › Saved Views", else the action group) and the shortcut. Matching: whole text start, word starts, substrings, then letters in order with at least one at a word start ("chst" → Change Status), plus synonyms (delete/remove, settings/preferences/options, print/label/printer, lend/loan, find/search/open, new/add/create, edit/change, move/place, quit/exit). Actions that can't run now are grey with the reason ("Select an item first", "Needs the editor role"); Enter on them beeps. Enter or a click runs the entry in the current context; the last 10 used come first when the field is empty. On Windows/Linux the Help menu starts with an embedded search field; typing there opens the palette with the text. On the Mac the system Help search finds menu items of the screen menu bar as usual.

### 12.6 Keyboard shortcuts

> **SPEC-MENUS:** Replaced by SPEC-MENUS sections 2 and 3: shortcuts use Mod (Cmd on the Mac, Ctrl elsewhere); Move is `Mod+Shift+M`, New note `Mod+J`, Save & add another `Mod+Shift+Enter`. The list below is historical.

| Keys | Action |
| --- | --- |
| `F2` / `Ctrl+L` | Focus scan field |
| `Ctrl+F` or `/` | Global search |
| `Ctrl+N` | Quick add item |
| `Ctrl+Shift+N` | Save & add another (in quick add) |
| `Ctrl+E` | Edit current item |
| `Ctrl+S` | Save form |
| `Ctrl+M` | Move selected |
| `Ctrl+T` | Change status of selected |
| `Ctrl+P` | Print label(s) for selected |
| `Ctrl+Shift+M` | New note on current item |
| `Alt+Left` / `Alt+Right` | Back / Forward |
| `F5` | Refresh current screen |
| `Esc` | Close dialog, or back to View scan mode |
| `Ctrl+1` … `Ctrl+9` | Jump to sidebar entries 1–9 |
| `F1` | Shortcut list |

## 13. Notifications and integrations

Outgoing calls (ntfy, email, Discord, webhooks, Proxmox) are made only by the agent that holds the scheduler lock (section 1, Architecture). The desktop app shows notifications from the database. Nothing listens for incoming connections.

### 13.1 Notifications

**How it works**: scheduled jobs insert rows into `notifications` with a `dedupe_key`, so the same alert is never created twice (`INSERT IGNORE`). The scheduler then sends each new notification to the enabled channels and records them in `sent_channels`. The desktop app polls for new rows every 60 s.

| Event (`kind`) | When | Dedupe key |
| --- | --- | --- |
| `warranty_expiring` | 30 and 7 days before `warranty_end` (configurable) | `warranty:{line_id}:{days}` |
| `maintenance_due` | `remind_days_before` the due date | `maint:{plan_id}:{item_id}:{next_due}` |
| `maintenance_overdue` | Day after due, then weekly | `maint-over:{plan_id}:{item_id}:{iso_week}` |
| `loan_overdue` | On the due date, then weekly | `loan:{loan_id}:{iso_week}` |
| `low_stock` | Quantity drops below `min_quantity` (reset when back above) | `stock:{item_id}:{drop_number}` |
| `rma_stale` | RMA open > 30 days, then weekly | `rma:{case_id}:{iso_week}` |
| `agent_offline` | An agent with printers silent > 10 min | `agent:{name}:{date}` |
| `print_failed` | A job ends `failed` | `print:{job_id}` |
| `agent_updated` | An agent finished a self-update (SPEC-UPDATE 7.5) | `agent-upd:{name}:{version}` |
| `agent_update_failed` | An agent's update was rolled back by the launcher guard | `agent-upd-fail:{name}:{version}` |
| `update_migrated` | The migrate agent or an admin upgraded the schema during an update | `upd-mig:{schema}` |
| `update_migration_failed` | A pre-migration backup or the migration itself failed | `upd-mig-fail:{schema}:{date}` |
| `update_bad_signature` | A release had no manifest or a bad signature (possible tampering) | `upd-sig:{version}` |

**Channels** (Settings → Notifications, with a matrix of event × channel checkboxes and a **Send test** button per channel):

| Channel | Settings | How |
| --- | --- | --- |
| Desktop | always on | A bell icon with an unread count in the status bar, a list panel, and a tray message through `SystemTray` / `TrayIcon.displayMessage` when supported. Reads are stored per user in `notification_reads`. |
| ntfy | server URL (e.g. self-hosted `http://ntfy.example.lan:8080`), topic, access token | `java.net.http.HttpClient` POST to `{url}/{topic}` with headers `Title`, `Priority`, `Tags` |
| Email | SMTP host, port, STARTTLS/SSL, user, password, from, to | Jakarta Mail. Plain text plus a simple HTML version. |
| Discord | webhook URL | POST JSON `{"content": "…"}` |

**Daily digest** (setting, default on): one message at 08:00 local time with everything still open, instead of separate messages for maintenance and warranty events.

### 13.2 Outgoing webhooks (SHOULD)

- Events: `item.created`, `item.updated`, `item.status_changed`, `item.moved`, `item.deleted`, `label.printed`, `item.code_reassigned`.
- `item.code_reassigned` (LABEL-REASSIGN 6.8) is sent once per reassignment (from the new owner's `code_reassigned` history event) with its own body: `{"event", "occurred_at", "code", "mode", "from_item": {"id", "name", "new_code"}, "to_item": {"id", "name", "old_code"}, "old_code_fate", "actor", "reason"}`. `from_item` is null when the code had no owner (a pool tag or a retired code).
- Built from `history_events` with an outbox cursor (setting `webhook_cursor` = last processed event id). It runs every 30 s, so no event is lost if an agent restarts.
- POST JSON `{"event": "...", "occurred_at": "...", "actor": "...", "item": {...}, "changes": {...}}` with header `X-HomelabInv-Signature: sha256=<HMAC of body with the webhook secret>`.
- Timeout 5 s. Retries after 10 s, 60 s and 5 min, then the error is stored in `last_status`.

### 13.3 SMART data import (SHOULD)

- On any host: `smartctl -a --json /dev/sda > sda.json` (smartmontools 7+).
- `inv disk import-smart *.json` matches each file to an item by serial number and updates the custom fields: `power_on_hours`, `smart_status` (`passed` → OK, any reallocated/pending sectors → Warning, `failed` → Failed), and for NVMe `wear_percent` (from `percentage_used`). It also adds a history event.
- Unknown serials are listed, with a hint: `inv add --cat "Hard drive" --serial …`.
- A Failed result creates an `issue` note on the disk and sets its condition to `faulty`.

### 13.4 Proxmox (MAY)

`inv sync proxmox --url https://hv1.example.lan:8006 --token 'inv@pve!inventory=<secret>'` reads `/api2/json/nodes` and each node's `qemu` and `lxc` lists. It matches nodes to items by hostname, then writes a pinned `config` note "Guests on this node" with a table of VMID, name, status, cores and memory. The token is stored in settings, and the TLS certificate can be pinned by SHA-256 fingerprint.

### 13.5 CSV import and export (MUST)

**Columns** (header row required, UTF-8, comma or semicolon detected automatically):

`asset_tag, name, category, manufacturer, model, part_number, serial_number, status, condition, location_code, parent_tag, slot, hostname, primary_ip, tags, quantity, unit, purchase_date, vendor, price, currency, warranty_months, description, custom.<field_key>…`

- `asset_tag` empty = create a new item. Filled = update that item (only columns present are changed).
- **PENDING-LABELS 7.1:** an `asset_tag` that is a pending label's code (not an item yet) creates the item with that code and fills the label ("filled by import" in its history). A not-printed, voided or retired code is a row error with the reason.
- `tags` are separated by `;`. Unknown categories, vendors, manufacturers and tags are created only with `--create-missing`, otherwise they are errors.
- **Dry run** (default in the GUI wizard, `--dry-run` in the CLI): validates every row and reports counts to create and update, plus each error with its line number and column.
- The real import runs in **one transaction**: any error rolls back everything.
- GUI wizard: pick a file → map columns (auto-matched by name, editable with combos, so exports from Homebox or Snipe-IT can be mapped) → dry-run report → Import.
- Export uses the same columns, so export → edit in a spreadsheet → import works.
- **Optional export columns** (LABEL-REASSIGN 6.7): `previous_codes` (the item's earlier codes, `;`-separated) and `exported_at` (the export time from the database clock, the same on every row). The desktop export offers both as checkboxes (export time on by default). Import never writes them to items.
- **Moved-code check**: the dry run checks each row's code against `asset_tag_history`. If the code changed owner after the row's `exported_at` (or, without that column, after the date entered in the wizard's **Exported on** field), the row is an error: "HL-000123 changed owner on 2026-12-09, after this file was exported." **Match the current owner** (shown when such rows exist) imports those rows onto the item that has the code now.

### 13.6 Home Assistant over MQTT (MAY)

The scheduler agent publishes a retained JSON message to `homelabinv/stats` every 5 minutes: `{"owned": 412, "deployed": 133, "faulty": 4, "low_stock": 2, "maintenance_overdue": 1, "loans_overdue": 0}`. It also publishes Home Assistant MQTT discovery configs, so these show up as sensors. Library: Eclipse Paho MQTT v5. Broker URL, user and password in settings.

## 14. Authentication, security, settings

People log in with accounts from the existing **`auth` database, table `users`**, on the same MySQL server (`db.example.lan`). HomelabInv only reads that table. Roles and everything else live in the `homelabinv` database.

### 14.1 The `auth.users` table

HomelabInv MUST NOT create, alter or write to `auth.users`. The column names are not fixed in code. They come from settings, with these defaults:

| Setting | Value for your server | Required | Use |
| --- | --- | --- | --- |
| `auth.schema` | `auth` | yes | Database name |
| `auth.table` | `users` | yes | Table name |
| `auth.col.id` | `id` | yes | `BIGINT UNSIGNED` auto-increment primary key → stored in `app_users.auth_user_id` |
| `auth.col.username` | `username` | yes | `VARCHAR(48)`, unique |
| `auth.col.password_hash` | `password_hash` | yes | `VARCHAR(255)` |
| `auth.col.active` | none | no | Your table has no active flag. Block someone with `app_users.active = false` (`Admin → Users → Disable`), or by deleting the auth user. |
| `auth.col.display_name` | none | no | Not in your table. `app_users.display_name` is set in HomelabInv instead. |
| `auth.col.email` | none | no | Not in your table. Email notifications use the address in `notify.email`. |

Your `auth.users` (checked 2026-12-05): `id` BIGINT UNSIGNED auto-increment, `username` VARCHAR(48) unique, `password_hash` VARCHAR(255), `created_at` TIMESTAMP. HomelabInv ignores `created_at`.

These are read before login, so they also go in the config file (14.4), with the database copy winning once connected. Identifiers are checked against `^[A-Za-z0-9_]{1,64}$` and back-quoted before being put in SQL, since they can't be bound as parameters.

### 14.2 Login flow

1. Look up the user: `SELECT id, username, password_hash FROM auth.users WHERE username = ?` (names come from 14.1 settings, back-quoted). Username comparison follows the column's collation.
2. Check lockout: 5 failed attempts for that username in 10 minutes → refuse for 5 minutes. Attempts are logged in `homelabinv.login_attempts`. The message is the same for "no such user" and "wrong password". Only failures after the last successful login count, and attempts refused because of the lock are not logged, so the lock always ends 5 minutes after the 5th failure. Times use the MySQL server clock, so client clocks don't matter.
3. Verify the password with **password4j**, picking the algorithm from the hash prefix: `$2a$` / `$2b$` / `$2y$` → bcrypt · `$argon2id$` / `$argon2i$` → Argon2 · `$pbkdf2-sha256$` → PBKDF2 · `$s0$` / `$scrypt$` → scrypt. Any other format → refuse and log `unsupported hash format` (never fall back to comparing plain text). The cost parameters are always read from the hash itself. `$pbkdf2-sha256$` and `$scrypt$` use the passlib layout (`$pbkdf2-sha256$<rounds>$<salt>$<hash>`, `$scrypt$ln=,r=,p=$<salt>$<hash>`, adapted base64), `$s0$` the lambdaworks layout; these three are parsed by HomelabInv itself (password4j 1.8.4 rejects `$s0$` hashes made by other libraries). Never rehash or write the hash back. Your auth.users holds bcrypt hashes with the $2y$ prefix and cost 10 (the format PHP password\_hash makes). Verify them with password4j's bcrypt check, which accepts $2y$. Do not use jBCrypt, which rejects $2y$. Bcrypt only reads the first 72 bytes of a password, so warn in the login dialog if one is longer.
4. Find `app_users` by `auth_user_id`:
   - Found and `active` → log in. Update `username`, `display_name`, `last_login_at`.
   - Found but inactive → "Your HomelabInv access is disabled."
   - Not found and `app_users` is empty → create it with role **admin** (first person to log in sets the system up). Creation is serialised with `GET_LOCK('homelabinv_app_user_create')`, so two simultaneous first logins can't both become admin.
   - Not found otherwise → if setting `auth.auto_create` is true (default), create with role `auth.default_role` (default `viewer`); else "Ask an admin to give you access" (`inv users grant <name> <role>`).
5. Desktop "Remember me" and CLI identity use `user_sessions` (12.2 and 11.1). A session is valid only while the auth user still exists in auth.users and its app\_users row is active, re-checked at each app start.

### 14.3 Roles

> **FIXES B-04:** Adding a field to a category is editor (`ADD_CUSTOM_FIELDS`); changing and deleting field definitions stay admin.

> **SPEC-MENUS:** Category rights split: create/add fields/edit/hide are editor, move/change type/delete fields/merge/delete stay admin (SPEC-MENUS 9.5).

| Action | viewer | editor | admin |
| --- | --- | --- | --- |
| View everything, search, reports, export CSV | ✔ | ✔ | ✔ |
| Print labels | ✔ | ✔ | ✔ |
| Create / edit / move items and locations, change status, notes, files, loans, stock, audits |  | ✔ | ✔ |
| Purchases, maintenance plans and logs |  | ✔ | ✔ |
| Delete (soft) items and locations |  | ✔ | ✔ |
| Restore or purge deleted rows, status override (5.2) |  |  | ✔ |
| See code state and code history (LABEL-REASSIGN 9.2) | ✔ | ✔ | ✔ |
| Reassign, swap or claim printed labels, mark a label printed or missing, undo own reassignment within 24 h |  | ✔ | ✔ |
| Undo any reassignment; adopt a never-issued code, reuse a retired code, bring back a voided pool tag |  |  | ✔ |
| Create categories, add fields, edit names and defaults, hide categories, add link types |  | ✔ | ✔ |
| Move categories, change field types, delete fields, merge or delete categories, delete link types, restore default categories |  |  | ✔ |
| Label templates, printers, agents |  |  | ✔ |
| Grant roles, settings, notifications, webhooks, CSV import |  |  | ✔ |

Checked in every service method (`Permissions.require(user, Action.X)`), not only by hiding buttons. The GUI also hides or disables what the role can't do.

### 14.4 Config file and database accounts

**Config file** location: Linux `~/.config/homelabinv/config.properties`, macOS `~/Library/Application Support/HomelabInv/config.properties`, Windows `%APPDATA%\HomelabInv\config.properties`. On Linux and macOS it is created with permissions `600`.

```properties
db.host=db.example.lan
db.port=3306
db.name=homelabinv
db.user=homelabinv_app
db.password=CHANGE_ME
db.ssl_mode=REQUIRED
# db.ssl_ca=/etc/homelabinv/mysql-ca.pem   (with ssl_mode=VERIFY_CA)
# db.migrate_user=homelabinv_migrate
# db.migrate_password=...
auth.schema=auth
auth.table=users
auth.col.id=id
auth.col.username=username
auth.col.password_hash=password_hash
# auth.col.active=   (none: your auth.users has no active column)
# cli.user=alice
# session.token=...            (written by "Remember me" / inv login)
# agent.name=pi-dymo
```

Environment variables override the file: `HLINV_DB_HOST`, `HLINV_DB_PASSWORD`, etc. (`db.password` → `HLINV_DB_PASSWORD`). This is handy for the agent's systemd unit.

**JDBC URL** built from the config:

```text
jdbc:mysql://db.example.lan:3306/homelabinv?sslMode=REQUIRED&connectionTimeZone=UTC
  &forceConnectionTimeZoneToSession=true&characterEncoding=UTF-8&useUnicode=true
  &rewriteBatchedStatements=true&cachePrepStmts=true&useServerPrepStmts=true
  &tcpKeepAlive=true&connectTimeout=5000&socketTimeout=30000
```

Hikari: `connectionTimeout` 5000, `keepaliveTime` 120000, `maxLifetime` 1700000 (below MySQL `wait_timeout`), `validationTimeout` 3000.

**MySQL accounts** (run once on `db.example.lan` as root; change `192.168.1.%` to the subnets your machines use):

```sql
CREATE DATABASE homelabinv CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

-- day-to-day account for desktop, CLI and agents
CREATE USER 'homelabinv_app'@'192.168.1.%' IDENTIFIED BY '<strong password>' REQUIRE SSL;
GRANT SELECT, INSERT, UPDATE, DELETE ON homelabinv.* TO 'homelabinv_app'@'192.168.1.%';
-- read only the columns it needs from auth.users (column-level grant)
GRANT SELECT (id, username, password_hash) ON auth.users TO 'homelabinv_app'@'192.168.1.%';

-- schema changes, used only by `inv db migrate`
CREATE USER 'homelabinv_migrate'@'192.168.1.%' IDENTIFIED BY '<another password>' REQUIRE SSL;
GRANT ALL PRIVILEGES ON homelabinv.* TO 'homelabinv_migrate'@'192.168.1.%';

-- backups (section 15.4)
CREATE USER 'homelabinv_backup'@'localhost' IDENTIFIED BY '<third password>';
GRANT SELECT, LOCK TABLES, SHOW VIEW, TRIGGER, EVENT ON homelabinv.* TO 'homelabinv_backup'@'localhost';
GRANT PROCESS ON *.* TO 'homelabinv_backup'@'localhost';
```

If the auth columns have other names, change the column list in the `GRANT SELECT (…)` line and the `auth.col.*` settings to match.

### 14.5 Security notes (read before deploying)

- **The trade-off of having no server**: every machine that runs HomelabInv holds the `homelabinv_app` password and can read the password hashes in `auth.users`. That is the cost of a desktop app talking straight to MySQL. To limit it:
  - Use the column-level grant above, so only the columns needed for login are readable.
  - Require TLS (`REQUIRE SSL`, `db.ssl_mode=REQUIRED` or better `VERIFY_CA`), so hashes never cross the network in clear text.
  - Allow port 3306 on `db.example.lan` only from the machines and VLANs that run HomelabInv (host firewall or VLAN ACL).
  - Keep strong hashes (bcrypt or Argon2) in `auth.users`.
- App roles stop mistakes, not a determined user with the database password. Treat everyone with the config file as trusted.
- All SQL uses bound parameters. The only names put into SQL directly are the auth identifiers, and they are validated (14.1).
- Passwords are never logged. Logback has a mask pattern for `password=`.

### 14.6 Settings keys (`settings` table)

> **FIXES F-17:** Admin → Settings… (⌘, in the app menu on the Mac) opens `SettingsWindow`: page list (General, Appearance, Scanning, Labels and printing, Printers, Notifications, Updates, Data and backups, Categories…, Users and roles, Sign-in, Database, This computer), a search field that lists matching settings across pages ("retention" → Trash retention, Print job retention), and a form built from `SettingDefs` (core): every key below and in SPEC-UPDATE 8.1 except the app-written `update.cache`, `schema.min_client_schema` and `webhook_cursor` has a label, one line of help, a typed control (switch, spinner with unit, choice, searchable time-zone and currency combos, printer combo, masked token with Show, HH:MM fields), validation as you type with the message under the field, and **Reset** when it differs from the default. **Discard changes** / **Save** (Mod+S) are enabled only with changes; closing with changes asks. Shared pages are read-only without the admin role, with a note; Appearance (theme tiles, text size slider with a sample, UI scale) and This computer (config file, Show in folder, agent name) are stored on this machine. Scanning has **Test your scanner** (shows whether the burst counted as a scan and why). Pages link to the existing windows (label templates, backup, deleted items, Categories and Fields, Users and Roles, Migrate, Database status). The **Printers** page lists each printer as a row (name, kind, where it prints, connection) with **Test print** (anyone who may print; the result shows in the row) and **Detect…** (B-01 USB detection; the picked device becomes the row's connection, marked "not saved" until **Save**), plus **Add printer…**. The **Notifications** page shows ntfy, Email and Discord as cards with an **On** switch, their fields (secrets masked, with Show) and **Send test** (sends with what is in the card, saved or not; the result shows in the card), then the event × channel matrix as a checkbox grid with readable event names. Channel cards, the matrix and Detect… changes are saved with the same Save / Discard footer; Detect…, the cards and the grid are read-only without the admin role. Filling in a channel that isn't set up switches it on; **On** off stores `"enabled": false` and keeps the fields (issue #1). Admins can tick **Show all settings as a table** for the old key/JSON editor. Pages and settings appear in Help → Search Commands as "Settings › …". `SettingDefsTest` reads this table and SPEC-UPDATE 8.1 and fails when a key has no field.

| Key | Default | Meaning |
| --- | --- | --- |
| `currency` | `"PLN"` | Default currency |
| `display_timezone` | `"Europe/Warsaw"` | Times shown in the UI and CLI. Stored times stay UTC. |
| `tag.prefix` / `tag.digits` | `"HL"` / `6` | Asset tag format |
| `scan.burst_ms` / `scan.min_length` | `35` / `6` | Scanner detection (7.1) |
| `scan.sounds` | `true` | Beeps |
| `labels.default_printer` | id | Default printer |
| `labels.auto_print` | `false` | Print on create |
| `warranty.alert_days` | `[30, 7]` | Warranty reminders |
| `loans.default_days` | `14` | Default loan length |
| `power.price_kwh` | `1.10` | For the power report |
| `attachments.max_mb` | `50` | Upload limit |
| `trash.retention_days` | `30` | Before purging soft-deleted rows |
| `jobs.retention_days` | `30` | Before deleting finished print jobs |
| `digest.enabled` / `digest.time` | `true` / `"08:00"` | Daily digest |
| `notify.ntfy` / `notify.email` / `notify.discord` | `null` | Channel configs (13.1). Secrets stored here, readable by anyone with DB access. `"enabled": false` switches a channel off and keeps its fields (missing = on). |
| `notify.matrix` | all on | Event × channel switches |
| `auth.*` | see 14.1 | Auth table mapping, `auth.auto_create`, `auth.default_role` |
| `webhook_cursor` | `null` | Last history event sent (13.2) |

## 15. Deployment, upgrades, backups

Set-up order: prepare MySQL on `db.example.lan` → create accounts (14.4) → `inv db migrate` → install the desktop app on each workstation → install an agent where each USB printer is plugged in.

### 15.1 MySQL server preparation (`db.example.lan`)

Add to `my.cnf` under `[mysqld]`, then restart MySQL:

```ini
character-set-server     = utf8mb4
collation-server         = utf8mb4_0900_ai_ci
default_time_zone        = '+00:00'
max_allowed_packet       = 64M      # attachments and label job payloads
innodb_ft_min_token_size = 2        # lets full-text find short words like "hv", "r7"
bind-address             = 192.168.1.10
require_secure_transport = ON       # optional, forces TLS for every client
```

- `innodb_ft_min_token_size` must be set **before** `V1__init.sql` runs. If it changes later, rebuild the full-text indexes (`ALTER TABLE items DROP INDEX ft_items, ADD FULLTEXT ft_items (…)`).
- MySQL 8 creates self-signed TLS certificates on first start. For `db.ssl_mode=VERIFY_CA`, copy `ca.pem` from the MySQL data directory to each client and set `db.ssl_ca`.
- If `auth` is on a different server, this design does not apply as written. Logins would need a second connection pool (`auth.db.*` settings). Flag it before building.

### 15.2 Desktop app

- Built with `jpackage` and a bundled, `jlink`-trimmed Java 21 runtime. No separate Java install is needed.
  - Linux: **main install** is the per-user app-image tar.gz unpacked into `~/.local/share/homelabinv/` by its `install.sh` (menu entry + `~/.local/bin/homelabinv`), so the app can update itself (SPEC-UPDATE 4.2). Optional: `.deb` (and `.rpm`) into `/opt/homelabinv`, updated through the package manager.
  - Windows: **main install** is the app-image zip + `install.ps1` into `%LOCALAPPDATA%\HomelabInv\` (no admin rights). Optional: `.msi` (the build machine needs WiX Toolset), updated by running the new MSI.
  - macOS: **main install** is the zip, unpacked into `~/Applications/HomelabInv/`. Optional: `.dmg` (unsigned, so the first launch needs right-click → Open).
  - *(Changed 2026-12-06 by SPEC-UPDATE, phase 11.)*
- `jpackage` cannot cross-build, so each installer is built on its own OS. A GitHub Actions workflow `.github/workflows/release.yml` with an `ubuntu-latest` / `windows-latest` / `macos-latest` matrix builds all three on a tag push.
- `jlink` modules: `java.desktop`, `java.sql`, `java.naming`, `java.net.http`, `java.logging`, `java.management`, `java.security.sasl`, `jdk.jfr`, `jdk.charsets`, `jdk.crypto.ec`, `jdk.unsupported`, `jdk.localedata`. Run `jdeps --print-module-deps` on the fat jar to confirm. *(Phase 10: jdeps also reports `java.security.sasl` (SMTP auth) and `jdk.jfr`; `jdk.charsets` covers CSV files in legacy encodings.)*
- JVM options in the launcher: `-Xmx512m -Dfile.encoding=UTF-8 -Dsun.java2d.uiScale=<setting>` (Linux only for the scale).
- Also shipped as a plain fat jar: `java -jar homelabinv-desktop-<version>.jar`.

### 15.3 CLI and print agent

- `homelabinv-cli-<version>.jar` (fat jar) + launcher scripts `inv` (sh) and `inv.cmd`. Needs Java 21 on the machine (e.g. Eclipse Temurin 21; on a Raspberry Pi use the 64-bit OS with Temurin 21 aarch64).
- **Linux agent** (e.g. the Pi with the DYMO), `packaging/agent/homelabinv-agent.service`:

```ini
[Unit]
Description=HomelabInv print agent
After=network-online.target
Wants=network-online.target

[Service]
User=homelabinv
Group=plugdev
EnvironmentFile=/etc/homelabinv/agent.env      # HLINV_DB_PASSWORD=..., chmod 600
ExecStart=/opt/homelabinv/inv agent --name pi-dymo
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
```

- `/opt/homelabinv` is owned by the `homelabinv` service user and holds the jar layout of SPEC-UPDATE 5.1 (`inv` launcher, `current.txt`, `previous.txt`, `lib/`), so the agent can replace its own jar. WinSW and launchd also run the launcher, not `java -jar`. Exit code 75 means "restart me on the new jar". *(Changed by SPEC-UPDATE, phase 11.)*
- Plus `packaging/agent/99-dymo.rules` (the udev rule from 6.3) → `/etc/udev/rules.d/`, then `udevadm control --reload && udevadm trigger`.
- **Windows agent**: `packaging/agent/winsw/homelabinv-agent.xml` for WinSW, running the same command. Logs go to the WinSW log folder.
- **macOS agent**: `packaging/agent/dev.homelabinv.agent.plist` for `~/Library/LaunchAgents/` (a user agent, so it can reach USB HID devices). `KeepAlive` true.
- Agent logs go to stdout (journald on Linux). Desktop and CLI logs go to `<config folder>/logs/homelabinv.log`, rolling at 10 MB, 5 files.

### 15.4 Backups

Everything, including attachments and photos, is in the `homelabinv` database, so one dump is a full backup. (`auth` is backed up by whatever owns it.)

- **Nightly on `db.example.lan`** (cron, 02:30), with the backup account's credentials in `~/.my.cnf` (`[mysqldump]` section, `chmod 600`):

```bash
mysqldump --single-transaction --routines --triggers --hex-blob \
  --default-character-set=utf8mb4 homelabinv \
  | zstd -T0 -q > /backup/homelabinv/homelabinv-$(date +%F).sql.zst
# keep 14 daily copies + Sunday copies for 8 weeks
find /backup/homelabinv -name '*.sql.zst' -mtime +14 ! -name "*$(date -d 'last sunday' +%F)*" -delete
```

- `inv backup --out <dir>` runs `mysqldump` if it is on the PATH. Otherwise it writes a Java-made dump: `SHOW CREATE TABLE` for each table plus `INSERT` batches of 500 rows, blobs as hex. Same restore command either way.
- **Restore**: `zstd -dc homelabinv-2026-12-05.sql.zst | mysql homelabinv`.
- **Restore test** (SHOULD, monthly): restore into `homelabinv_restore_test`, run `inv db status --database homelabinv_restore_test`, compare row counts with production, then drop it.
- Copy `/backup/homelabinv` off the server (another NAS, or offsite).

### 15.5 Upgrades and schema versions

- Migrations are Flyway files `V<n>__<description>.sql`, never edited after release.
- At start, every program compares its expected schema version with `flyway_schema_history`:
  - Database **older** than the program → desktop shows "Database needs migrating" (admin can run it with the migrate account), CLI exits with code 4 and the hint `inv db migrate`, agent waits and retries every 60 s.
  - Database **newer** than the program → read-only mode with a banner "Please update HomelabInv to \<version>". Writes are disabled.
  - *(Refined by SPEC-UPDATE 6.1, phase 11: a newer database is read-only only when the program's schema version is below `settings.schema.min_client_schema`; after an expand-only migration older programs keep writing. A program built for a newer schema runs normally on a database at or above its `min_schema_version`.)*
- Migrations SHOULD be expand-then-contract (add new columns first, remove old ones a release later), so an older desktop on another machine keeps working during an upgrade.

## 16. Project structure, testing, build phases

Build in the phases below (0 to 11), in order. Each phase ends with its acceptance checks passing and `./gradlew build` green.

### 16.1 Repository layout

> **SPEC-MENUS:** The desktop module adds `actions/`, `menu/`, `text/`, `transfer/`, `category/` (SPEC-MENUS 8.2).

```text
homelabinv/
├─ SPEC.md                         this document
├─ settings.gradle.kts             include("core", "desktop", "cli")
├─ build.gradle.kts                Java 21 toolchain, Spotless, versions catalog
├─ gradle/libs.versions.toml       every dependency version in one place
├─ core/
│  └─ src/main/java/dev/homelabinv/core/
│     ├─ config/       AppConfig (file + env), DataSourceFactory (Hikari), Migrator (Flyway)
│     ├─ domain/       records: Item, Location, Category, CustomFieldDef, Purchase, ... + enums
│     ├─ repo/         Jdbi DAOs: ItemDao, LocationDao, ..., mappers (UuidMapper, JsonMapper)
│     ├─ service/      ItemService, LocationService, StatusService, StockService, LoanService,
│     │                PurchaseService, MaintenanceService, AttachmentService, AuditService,
│     │                ScanService, TagService, HistoryRecorder, Permissions
│     ├─ auth/         AuthService (reads auth.users), HashVerifier (password4j), SessionService
│     ├─ search/       QueryParser, SearchQuery, ItemSearchDao
│     ├─ label/        LabelTemplate (JSON model), RasterRenderer, ZplRenderer, Placeholders (Pebble)
│     ├─ print/        PrinterDriver (sealed): DymoLmDriver, ZplDriver, JavaPrintDriver, PdfDriver;
│     │                DymoProtocol, HidTransport, TcpTransport, RawQueueTransport; JobQueue
│     ├─ notify/       NotificationService, NtfyChannel, EmailChannel, DiscordChannel
│     ├─ update/       AppVersion, SafeHttp, GitHubReleases, ManifestVerifier, UpdateChecker, Downloader, InstallLayout, DesktopInstaller, JarInstaller, SchemaGate, MigrationRunner (SPEC-UPDATE 8.2)
│     ├─ jobs/         Scheduler (GET_LOCK), WarrantyJob, MaintenanceJob, LoanJob, PurgeJob, WebhookJob
│     ├─ io/           CsvImporter, CsvExporter, SmartImporter, BackupWriter
│     └─ error/        ValidationException, NotFoundException, StaleDataException, ConflictException
│  └─ src/main/resources/
│     ├─ db/migration/ V1__init.sql, V2__seed.sql (categories, fields, vendors, templates, views)
│     ├─ fonts/        DejaVuSans*.ttf, DejaVuSansMono*.ttf
│     └─ label-template.schema.json
├─ desktop/
│  └─ src/main/java/dev/homelabinv/desktop/
│     ├─ App.java      main(): Nimbus, config, connect wizard, login, MainFrame
│     ├─ theme/        NimbusTheme, StatusChipRenderer, Icons
│     ├─ frame/        MainFrame, Sidebar, StatusBar, Navigator (back/forward)
│     ├─ screens/      DashboardScreen, ItemsScreen, ItemScreen, LocationScreen, PurchasesScreen, ...
│     ├─ dialogs/      MoveDialog, StatusDialog, PrintDialog, ClaimTagDialog, LoanDialog, ...
│     ├─ components/   RackPanel, MarkdownView, ItemPicker, LocationTreePicker, PagedTableModel
│     ├─ scan/         ScanDispatcher (KeyEventDispatcher), ScanController, ScanModes, Sounds
│     └─ util/         Background (SwingWorker helper), ErrorDialog, UiState
├─ cli/
│  └─ src/main/java/dev/homelabinv/cli/
│     ├─ Inv.java      picocli root command
│     ├─ commands/     LsCommand, ShowCommand, AddCommand, MvCommand, PrintCommand, AgentCommand, ...
│     └─ agent/        Agent (heartbeat, job loop, scheduler), Doctor
├─ packaging/
│  ├─ agent/        homelabinv-agent.service, 99-dymo.rules, winsw/, dev.homelabinv.agent.plist
│  └─ jpackage/     icons, per-OS options
└─ .github/workflows/  build.yml (tests), release.yml (installers matrix)
```

### 16.2 Coding rules

- Java 21. Domain objects are `record`s. Statuses, conditions and other closed sets are `enum`s. Scan results and printer drivers are `sealed` interfaces.
- `core` has **no Swing imports**. `desktop` and `cli` depend on `core`, never on each other.
- All SQL is in DAOs, with bound parameters only. No SQL in services, screens or commands.
- Every service method that writes runs in one transaction and records history (section 3 rules).
- No database call on the Swing EDT (12.5).
- Format with Spotless (google-java-format). Fail the build on warnings for `-Xlint:all` except `serial`.
- Never log passwords, tokens or full hashes.
- Dependency versions live only in `gradle/libs.versions.toml`.

### 16.3 Testing

| Kind | Tool | What |
| --- | --- | --- |
| Unit | JUnit 5 + AssertJ | Query parser, tag normaliser, MAC normaliser, `bytes` parser, status transition table (every from → to pair checked against 5.2), short-code suggester |
| Database | Testcontainers `mysql:8.4` | Migrations apply cleanly; every service rule in section 3 (rack overlap, cycles, stock never negative, one open loan, path rebuild on move, optimistic lock conflict) |
| Auth | Testcontainers | An `auth` schema with a `users` table created in the test, rows with bcrypt and Argon2 hashes; login success, wrong password, lockout after 5, inactive user, first-user-becomes-admin |
| Label golden tests | JUnit | `ZplRenderer` output for the built-in Zebra templates equals files in `src/test/resources/golden/*.zpl` (the reference ZPL in 6.5). `RasterRenderer` PNGs equal golden PNGs pixel for pixel. |
| DYMO protocol | JUnit with a fake `HidTransport` | The byte stream for a known label equals a golden `.bin` file, generated once by labelle for the same image and checked in |
| Agent | Testcontainers | Two agents racing for jobs: each job printed exactly once (`SKIP LOCKED`); stale claimed jobs requeued; only one scheduler holder |
| GUI smoke | AssertJ-Swing (headless via Xvfb in CI) | App starts with Nimbus active, login works, add item, move item, status change dialog shows required fields |
| CLI | picocli `CommandLine.execute` with captured output | Every command in 11.2, exit codes |

### 16.4 Build phases and acceptance checks

| Phase | Build | Done when |
| --- | --- | --- |
| 0. Skeleton | Gradle modules, config loading, Hikari, Flyway V1 + V2, `inv db status`, `inv db migrate`, empty Nimbus main window | `inv db status` against `db.example.lan` shows schema version 2; desktop opens with Nimbus |
| 1. Auth | Connect wizard, login against `auth.users`, `app_users`, roles, sessions, lockout, `inv login`, `inv users grant` | All auth tests pass; first login becomes admin; a viewer can't save anything |
| 2. Core data | Categories + custom fields, locations (paths, codes), items CRUD, history, tags, parent/child, CLI `add/show/ls/mv/into/edit/tag` | Database tests pass; moving a location rebuilds paths; every write has a history row |
| 3. Desktop screens | Sidebar, Items screen (paging, sort, columns), Item screen tabs, item form with custom fields, Location screen, search + filter language, saved views | Find any item in < 1 s on 10,000 seeded items; filter examples from 10.2 all work |
| 4. Status & loans | Status machine, required-field dialog, cascades, RMA cases, loans, admin override | Transition table test passes; GUI status dialog shows only allowed targets |
| 5. Labels & printing | Template model, RasterRenderer, ZplRenderer, Zebra driver (TCP + raw queue), DYMO driver (hid4java, labelle port), print dialog, job queue, agent, tag pool, `inv print …` | Golden tests pass; a real label prints on **both** printers; a DYMO job queued from another machine prints through the agent |
| 6. Scanning | ScanDispatcher, all scan modes, unknown/claim dialogs, audit mode, `inv scan`, `inv audit` | With a USB scanner: Move mode moves 10 items in 10 scans; an audit finds a deliberately misplaced item |
| 7. Money & upkeep | Purchases + lines + "Create N items", warranty chips, maintenance plans/logs, consumables + stock, scheduler jobs, notifications (desktop, ntfy, email, Discord) | A warranty 7 days out produces exactly one notification per channel; low stock alert fires once |
| 8. Files & cabling | Notes (Markdown), attachments in MySQL, thumbnails, interfaces, connections, cable labels, RackPanel with drag | Upload a 20 MB PDF and a photo; rack drag refuses overlaps |
| 9. Dashboard & extras | Dashboard, reports, CSV import/export wizard, SMART import, webhooks, MQTT (MAY), Proxmox (MAY) | Export → edit → import round trip changes only the edited cells |
| 10. Packaging | jpackage installers (deb, msi, dmg), agent service files, backup command, docs in `README.md` | Fresh install on Linux, Windows and macOS connects and logs in; agent survives reboot; backup restores into a test database |
| 11. Self-update | Everything in `SPEC-UPDATE.md`: signed release manifest, update checks through the shared cache, desktop swap with rollback, `inv update`, agent auto-update with the launcher guard, schema gate, migrate agent, V3 migration | The acceptance checks in SPEC-UPDATE 8.4 |

### 16.5 Open questions to settle before phase 1

- [x] Exact column names and hash format in `auth.users` (14.1 defaults assume `id`, `username`, `password_hash`, `active`).

  Settled 2026-12-05: columns `id`, `username`, `password_hash` (no active flag), bcrypt `$2y$10$` hashes.
- [ ] Zebra model, dpi (203 or 300) and connection (network or USB, and on which machine).
- [ ] Which machine the DYMO is plugged into, and its OS (decides the agent install).
- [ ] Client subnets that need MySQL access (for the `GRANT … @'192.168.1.%'` lines). 2026-12-06: accounts created for `192.168.1.%` only; add more host patterns when a workstation on another subnet needs access.
- [x] Whether `auth` really is on the same MySQL server as `homelabinv` (15.1). Checked 2026-12-05: yes, both on the same server (MySQL 8.4, TLS 1.2/1.3 available).
- [x] `innodb_ft_min_token_size` on the database server: was 3, set to **2** on 2026-12-06 (file `/etc/mysql/mysql.conf.d/zz-homelabinv.cnf`, MySQL restarted) before `V1` runs.

**Phase 11 notes (2026-12-06)**: self-update is specified in [SPEC-UPDATE.md](SPEC-UPDATE.md); its section 9 lists what was settled while building it (macOS assets optional, V3, `.sql.gz` backups, version source) and what was and wasn't verified.

**Phase 10 notes (2026-12-06)**:
- `./gradlew :desktop:jpackage` builds the installer for the OS it runs on (`-PinstallerType=deb|rpm|msi|dmg`), with a jlink runtime of the modules in 15.2. The deb installs `/opt/homelabinv` with a menu entry; there is no custom icon yet (jpackage's default).
- `release.yml` runs on `v*` tags only. The deb and msi jobs gate the release; the dmg job (macOS arm64 runners often don't start) uploads its file to the release afterwards and may fail without blocking it. The CLI ships as `homelabinv-cli.zip` (jar, `inv`/`inv.cmd`, agent files).
- `inv backup` needs no login (it uses the config file's database account, so it runs from cron). With `mysqldump` on the PATH it passes the password in a temporary 0600 defaults file and uses `--single-transaction --hex-blob --no-tablespaces --skip-triggers` (the schema has no triggers or routines, and the app account has no TRIGGER grant). Otherwise the Java dump reads one consistent snapshot, skips generated columns and writes UTC times. `--gzip` writes `.sql.gz`; `--java` forces the Java dump. `BackupIT` restores a Java dump with the `mysql` client and compares every table's row count plus checksums of items, notes, blobs and locations.
- The agent's systemd unit names the agent after the host (`--name %H`); WinSW uses `%COMPUTERNAME%`.
- Not verified here (need the hardware or the OS): msi and dmg installers, a fresh install on Windows and macOS, the agent surviving a reboot, real DYMO/Zebra prints and a USB scanner.

**Phase 9 notes (2026-12-06)**:
- CSV `location_code` is the location's full code as shown everywhere else (e.g. `HOME-LAB`), not its short code. Export writes it the same way.
- An import compares each cell with the current export value and changes only cells that differ; an empty cell in an update row is left alone (it doesn't clear the field). Rows whose cells all match count as unchanged and write nothing.
- Dry run and a failed import run the same code in one transaction and roll it back, so the dry-run counts are exactly what Import would do. Errors carry the CSV line (header = 1) and column.
- Items → **Export CSV…** exports the selected rows; `inv export csv '<filter>'` exports a filter. File → **Import CSV…** is the wizard (admin, like the CLI).
- SMART import counts reallocated (5), pending (197) and offline-uncorrectable (198) sectors, plus NVMe `media_errors`, as Warning. Fields the disk's category doesn't define are skipped. A file that isn't smartctl JSON is reported and the rest still import.
- Webhook events come from item history events: create, update, status change, move, delete, and a print event becomes `label.printed`. Retry back-off is kept in the scheduler agent's memory: after 10 s, 60 s and 5 min the event is skipped and `last_status` keeps the error. With no active webhook the cursor follows the newest event, so enabling one later doesn't replay old history.
- Disks report lists every item of a category that defines `capacity_bytes`, highest power-on hours first. Power report groups deployed watts by site. Reports export CSV and a PDF (DejaVu fonts, so Polish letters print).
- Dashboard (JFreeChart): owned count and value, deployed watts, status bar chart, monthly spending, "needs attention" counts that open the matching filtered view, recent items, last audit per site, and the racks.
- Not done: MQTT and Proxmox (MAY), saved report parameters.

**Phase 8 notes (2026-12-06)**:
- JPEG and PNG uploads are stored re-encoded upright without metadata (this strips EXIF GPS), so the stored file is the cleaned copy and duplicates are matched on the cleaned bytes. GIFs, PDFs and other files are stored as uploaded. HEIC is refused with a hint to convert.
- Blobs are streamed into MySQL (`setBinaryStream`); `FilesCablingIT` uploads a 20 MB PDF with `max_allowed_packet=64M`. The nightly scheduler job deletes a blob only when no attachment row (live or soft-deleted) points at it.
- Removing a port frees its name and MAC (the unique columns) by renaming the soft-deleted row; a soft-deleted connection row is removed when one of its ports is connected again.
- Connection labels default to `SW1:Gi12 ↔ HV-02:eth0` (hostname, else the first word of the name, upper-cased, ≤ 12 chars); cable labels print through the normal print dialog with the connection templates. Scanning a cable's `C:` code opens the A-side item.
- Note edits keep the old body in the history event; "Show changes" shows a unified diff (java-diff-utils). Mentions use `inv://item/TAG` links. Raw HTML in notes is escaped.
- Rack view: dragging uses the same overlap rule as the service (`ItemService.rackFree`), shows a red ghost on overlap and does nothing on a red drop. Clicking an empty U asks for an asset tag to place there (no inline "create new"). The rack view scrolls inside the location screen when the window is short.
- Items screen Tree and Cards views show the first 1000 rows of the current filter. The table's photo column shows a camera mark, not a thumbnail.
- Not done: manuals per model in the UI (the owner id helper exists), Compare-with-previous for config backups, Next/Previous in the image viewer, notes on locations in the UI (the service supports them).

**Phase 7 notes (2026-12-06)**:
- The 8.3 example plans are not seeded by a migration (V1/V2 are frozen and a V3 would force every machine to migrate): Maintenance → **Add example plans** adds them, switched off, on the categories that exist.
- A category plan's due date is per item: the item's last log for that plan + interval, or the plan's `next_due` before the first log. Logging an item plan sets `next_due = performed_on + interval_days`.
- The scheduler holder runs the alert checks and the sender every 5 minutes. Checks are idempotent (dedupe keys). Warranty: when an end date is within a threshold, one alert for the smallest threshold reached, so a day the agent was down doesn't lose the alert.
- Low stock's `drop_number` comes from the stock movements: it goes up when the quantity was back at or above the minimum after the last alert.
- Only notifications from the last 7 days are sent, so turning a channel on doesn't flood it. With the digest on, `warranty_expiring` and `maintenance_*` go out only in the digest; the desktop bell still lists each one.
- ntfy titles are sent as ASCII (Polish letters lose their accents in the title; the body is UTF-8).
- Default printer: the setting `labels.default_printer` (a printer id) if set, else the printer flagged default. Finished print jobs are purged after `jobs.retention_days`.
- Total cost of ownership = unit price × quantity + shipping share by price + maintenance costs.
- `inv add --price/--vendor/--bought/--warranty-months` makes one purchase with a line per created item. Also `inv stock TAG` (history), `inv stock TAG 5 --to TAG2` (transfer), `inv maint plans`, `inv notify ls|test|run`.
- Not done: invoice parsing (MAY), borrower autocomplete, "used on" item for − Use, and the nightly purge of soft-deleted rows (`trash.retention_days`).

**Phase 6 notes (2026-12-06)**:
- The scan catcher watches only the main window and the audit window. In every other dialog a scanner simply types, so scanning a manufacturer's barcode into a serial field works (7.4).
- Layout swaps undone before resolving: `ß` and `/` become `-` (German/Polish QWERTZ scanners). Set the scanner to US layout anyway.
- Status mode applies the target at once unless a required field has no default, the change needs an admin override, or the item has children (cascade choice); then the status dialog opens with the target picked.
- Check out / in: an item with an open loan is returned to the status it had before the loan; otherwise the status dialog opens on `lent_out`.
- Audit: one open audit per location (Start reopens it). Items inside a scanned item count as found. Lost and archived items are not expected. A consumable found in an audit asks for the counted quantity and books the difference as an `audit` stock movement. Scans write a `scan` history event on the item.
- "Mark lost" after an audit uses the day the item was last changed as "last seen".
- Scans made while the database is unreachable wait in memory, replay every 5 s, and go to `pending-scans.json` next to `ui-state.json` if the app closes first.
- `inv scan` modes: view, move (`--to`), status (`--status`), checkout (`--borrower`), parent (`--parent`), stock (`--delta`), print, reassign (pairs, `--old-code`, `--print`; LABEL-REASSIGN.md 8). Exit 2 if any scan failed. `inv audit start|scan|show|finish`, `scan --move-here`, `finish --mark-lost`.
- Not done: Ctrl+N "Save & print" / "Save & add another" (7.4) and Alt+letter shortcuts on the item header (7.3).

**Phase 5 notes (2026-12-06)**:
- DYMO protocol ported from labelle 1.5.0 (`labelle/lib/devices/dymo_labeler.py`); `DymoProtocolTest` compares our bytes with labelle's for four labels (`tools/gen_dymo_golden.py` makes the goldens). The DYMO raster keeps template x in mm at 180 dpi and squeezes y onto the print head (`head_dots / tape_mm`), so a 12 mm template fills the 64 dots.
- ZPL font 0 width is `round(0.9 × h)`, minus 1 for bold; `^FB` is left out only for a single left-aligned shrink line, matching the 6.5 reference. Shrink estimates use 0.55 × width per character.
- A printer with no `agent_name` prints **from the machine that clicks Print**: `tcp://` over the network, `raw:`/`file:`/`hid:` on that machine's own USB. Only printers with an `agent_name` go through `label_jobs`. PDF sheet saves a temp file and opens it.
- The PDF sheet (Avery L7651, 5 × 13 cells of 38.1 × 21.2 mm) uses the Zebra templates, scaled to fit each cell. There are no separate sheet templates.
- V1 has no `claimed_at` column, so a claimed job keeps its claim time in `finished_at` until it finishes; jobs claimed > 5 min ago return to `queued`.
- The scheduler lock is `GET_LOCK('homelabinv.scheduler', 0)` on a connection the agent keeps open; it is released explicitly on stop (the connection goes back to the pool). `agents.holds_scheduler` shows the holder.
- Payload encodings: `zpl` = the ZPL text; `dymo_raster` = per label a 4-byte line count, 1-byte bytes-per-line, then the lines; `png` = per label a 4-byte length and the PNG.
- Viewers can print (PRINT_LABELS). Printing an item or location writes a `print` history event with printer, template, copies and the job id.
- Creating an item with a pool tag (`--tag-as` or the claim dialog) claims it; a voided tag is refused (`asset_tag_voided`).
- Setting `labels.auto_print` (default off) prints a label on the default printer when `inv add` creates items; `inv add --print` does it once.
- Not done in this phase: the template editor (SHOULD) and Zebra `~HS` head-open status (SHOULD). The hid4java transport splits writes into 64-byte reports; it is untested on real hardware.

**Phase 4 notes (2026-12-06)**:
- The asking price and listing URL for `for_sale` have no columns: they go into the status-change history event and a note on the item.
- "Disks" (5.3, data wiped) are items whose category has a `capacity_bytes` custom field (Hard drive, SSD and anything added like them).
- Required dates (received, sent_on, sold_date, disposed_on) default to today when left blank; `last_seen` never defaults.
- Cascades (5.4): `in_repair` defaults to follow, like `sold` and `lent_out`. Consumable children always detach. A following child changes status without side effects (no loan or RMA row of its own); its history event carries `cascade_from`.
- Leaving `rma` with outcome `replaced` and "new item": a new item is created with the replacement serial and the target status; the old item goes to `disposed`; both history events point at each other.
- `inv return` goes back to the status before the loan (or `in_stock` if that isn't allowed from `lent_out`); `--status` picks another.
- Loans also write `checkout` / `checkin` events on the item. RMA cases show on the item's Purchase & warranty tab.

**Phase 3 notes (2026-12-06)**:
- The sidebar loads the whole location tree at once (with counts), not level by level: a homelab has hundreds of locations at most, and one query is faster than many round trips.
- The Items screen has a **Views ▾** menu listing every view the user can see, because the seeded shared views are not pinned. Viewers may keep personal views (they change nothing in the inventory); shared views stay admin-only.
- The Table / Tree / Cards switch (10.3) comes with photos in phase 8; phase 3 ships the table.
- Theme, font size and UI scale are stored in the config file as `ui.theme`, `ui.font_size`, `ui.scale` and apply at once to every open window (no restart). UI scale multiplies the text size; windows and layouts grow with it.
- Acceptance: `SearchIT` seeds 10,000 items in Testcontainers; global search and every Items filter tried take < 1 s each, and every filter example from 10.2 returns the expected rows. `GuiSmokeTest` (AssertJ-Swing 3.17.1, needs a display) starts the app, checks Nimbus, logs in, adds an item and moves it through the Move dialog.

**Phase 2 notes (2026-12-06)**:
- Items are created in one of `ordered`, `received`, `testing`, `in_stock`, `spare`, `deployed` or `retired`; other statuses are reached through the status machine (section 5). `deployed` at creation needs a hostname, parent or rack position like 5.3.
- Typing a new manufacturer name on an item creates the manufacturer (with a history row).
- An item that still contains other items can't be deleted (`item_has_children`).
- `inv edit --set` changes plain fields only; status, location, parent and quantity go through their own commands (`field_not_editable` says which).
- Custom values are stored typed: int and bytes as JSON integers, decimal as JSON numbers, multi_select as arrays, item_ref as the item id.
- `inv show` also accepts the plain item id. Free text in filters matches full-text **or** a `LIKE` on name, tag, serial, model, part number, hostname, location code/name, exact IP, tag name, interface MAC/IP.

**Phase 1 notes (2026-12-06)**: the desktop asks for "Database needs migrating" only when the schema isn't current; "Migrate now" appears when `db.migrate_user` is set. MySQL DDL is not transactional, so a migration killed half-way leaves a partly built schema; rerun only after checking `flyway_schema_history`. On the live server, **the first person to log in becomes admin**, so the owner should log in first. With `auth.auto_create = true` (default) any other auth.users account gets `viewer` on its first login, but only from a machine that already has the `homelabinv_app` config (14.5), so this is not exposed to fuel-log's open registration by itself. Set `auth.auto_create` to `false` to require `inv users grant` for everyone.

**Phase 0 notes (2026-12-05)**: database tests use Testcontainers `mysql:8.4` started with `--innodb_ft_min_token_size=2`. Seed IDs in `V2__seed.sql` are fixed UUIDv7 values generated by `tools/gen_seed.py`. Jdbi references SpotBugs and Error Prone annotations, so those are `compileOnly` dependencies (otherwise `-Werror` fails on "class file not found" warnings).
