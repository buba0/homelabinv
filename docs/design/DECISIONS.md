# Decisions

## 2026-12-17 — configurable for the public (RELEASE-PREP 4.2, 4.3)

- **`config.toml`, no migration.** The per-OS file is now `config.toml` (`$XDG_CONFIG_HOME/homelabinv/`,
  `~/Library/Application Support/HomelabInv/`, `%APPDATA%\HomelabInv\`). Keys stay dotted in code
  (`db.host` is `host` in the file's `[db]` table), so callers of `AppConfig.get` didn't change.
  Nothing is migrated: every user, the original owner included, runs the setup wizard (or
  `inv setup`) once. A `*.properties` file passed explicitly with `--config` is still read and
  written as properties, for scripts and tests; the default path never is.
- **TOML parser: jackson-dataformat-toml** (same version as the Jackson already bundled, one small
  jar). The file is *written* by our own few lines (`TomlFile`), one `[table]` per first key
  segment in a fixed order; comments in a hand-edited file are not kept when the app saves.
- **No personal default in code.** `db.host` and `db.user` have no default (the app opens the
  wizard; the CLI says "run inv setup"). `db.name` defaults to `homelabinv`, `db.port` to 3306.
  `db.tls` = disabled · preferred · required · verify (VERIFY_IDENTITY); `verify_ca` and the old
  `db.ssl_mode` are still accepted. Default `preferred` (RELEASE-PREP 5.4); the docs recommend
  `verify`.
- **Environment variables**: `HOMELABINV_<KEY>` (dots → underscores), and the older `HLINV_<KEY>`
  so existing agent unit files keep working. `HOMELABINV_` wins when both are set.
- **Passwords: OS keychain through the tools the OS already has, no native library.** macOS
  `security` (writes via `security -i` on stdin, password hex-encoded with `-X`), Linux
  `secret-tool` (Secret Service: GNOME Keyring / KWallet; reads the password from stdin),
  Windows Credential Manager via PowerShell calling `CredWrite`/`CredRead` (script as
  `-EncodedCommand`, password via stdin as base64). A password never appears in an argument list.
  Entries are named `<key>@<12 hex of SHA-256(config path)>` so two config files don't collide.
  A dependency (java-keyring) would pull JNA plus a D-Bus stack for the same result.
- **Fallback: `secrets.properties`, mode 600, next to `config.toml`**, not encrypted (an
  encryption key would have to sit next to it). Used when the keychain tool is missing or a write
  fails (no D-Bus session, locked keyring), with a warning in the log and the wizard's summary.
  `[secrets] store = "auto"` (default) · `"keychain"` (never fall back) · `"file"` (never touch the
  keychain: headless agents, tests). Env `HOMELABINV_DB_PASSWORD` and a `password` key in the file
  itself (logged as a warning) still win, for scripts and agents.
- **`session.token` stays in `config.toml`** (mode 600), as before: it is revocable, expires and is
  checked against the database on every start; putting it in the keychain would cost a process
  spawn per CLI command.
- **Built-in logins reuse the login code path.** V18 adds `local_users` (id, username, bcrypt
  hash, active) and `app_users.auth_source` (`builtin` / `external`, default `external` so rows
  that older programs insert stay right). Built-in mode is just an `AuthConfig` pointing at
  `local_users` in the app database, so lockout, hash checks and sessions are the same code for
  both modes; roles stay in `app_users`. `local_users` ids start at 10^12 so they can't collide
  with an external table's ids in `app_users.auth_user_id` (UNIQUE) if a database switches mode,
  and a login or a saved session only matches rows of the configured `auth_source`.
  Table name `local_users` rather than `users`, to avoid confusion with `app_users` and with an
  external `users` table.
- **No silent admin with built-in logins.** A built-in login never creates its `app_users` row;
  the wizard (or `inv setup`) creates the first admin, Settings → Users / `inv users add` the
  others. `UserService.createFirstAdmin` refuses when a built-in admin exists. External-table mode
  keeps SPEC 14.2 (first login on an empty `app_users` becomes admin, then `auth.auto_create`),
  and the wizard's **Test login** makes the tested person admin explicitly when there is none.
- **The auth source lives in `config.toml` only** (`auth.mode`, `auth.db`, `auth.table`,
  `auth.col_username`, `auth.col_hash`, plus `auth.col_id` default `id` and optional
  `auth.col_active`, needed because `app_users.auth_user_id` and disabling use them). The old
  `auth.schema` / `auth.table` / `auth.col.*` rows in `settings` (seeded by V2) are left for
  older programs and no longer read; their Settings fields are gone. `auth.db` and `auth.table`
  have no default. `auth.auto_create` and `auth.default_role` stay shared settings.
- **Passwords for built-in users**: bcrypt `$2b$`, cost 12, at least 8 characters, at most 72
  bytes (bcrypt ignores the rest, so longer is refused rather than silently cut). `$2a$`/`$2y$`
  and the other SPEC 14.2 formats are accepted when checking. Admins set anyone's password;
  everyone may set their own (`inv users passwd`).
- **Schema 16 → 18, `Schema.MIN_VERSION` = 18** (every login reads `auth_source`);
  `schema.min_client_schema` unchanged because V18 is expand-only. **V17 is skipped on purpose**:
  another branch uses it. Flyway allows the gap, but a database migrated to 18 before V17 exists
  will need `outOfOrder` (or V17 renumbered) when that branch lands; merge V17 first if possible.
- **Update source**: `Upstream.REPO` is the one place the official repository name lives; it is
  a neutral placeholder (`homelabinv/homelabinv`) until the public repository exists, and is set
  at release time. Order: `update.repo` in `config.toml` (this computer), then the shared
  `update.repo` setting, then `Upstream.REPO`; the same for `update.enabled`.
  `update.public_key` (a PEM file path or the PEM text) replaces the bundled key for forks; the
  bundled `update-signing-pub.pem` stays the default. The private-repository token is still the
  shared `update.github_token` setting. The update cache row is shared by all computers, so
  computers pointing at different repositories should not share a database.
- **Setup wizard** (desktop, `desktop/setup/SetupWizard`) and **`inv setup`** share
  `core/setup/SetupService`. The wizard opens when `db.host` or `db.user` is missing (also from
  "Change connection…" and Settings → This computer → **Run setup again…**). It replaces the old
  Connect dialog. Database page: Test connection with the app account; **Create schema** /
  **Upgrade schema** run Flyway with the optional *schema account* (`db.migrate_user`), because
  the app account normally has no DDL rights. An existing schema is used as is.
- **Prefill without values in code**: the wizard starts from the current `config.toml`, else from
  an old `config.properties` in the same folder (read only, never written or deleted). After a
  successful test on an existing database it preselects the login mode from `app_users.auth_source`
  and fills the external-table fields from that database's own old `auth.*` settings rows. A new
  database's V2 sample rows are ignored.
- **External table first admin**: Test login must pass before Next; if the database has no admin
  with external logins, the tested person becomes admin at Finish (`UserService.claimFirstAdmin`).
- **New database defaults** (`SetupService.initNewDatabase`, only right after Create schema, and
  refused when `app_users` or `items` has rows): the chosen prefix (default `INV`), this
  computer's time zone and its locale's currency, no default printer, and V2's sample DYMO and
  Zebra printers removed (the PDF sheet stays; it needs no hardware). V2 can't change (checksums),
  so existing databases keep their rows; `TestDb.fresh` doesn't run this step, so tests keep the
  sample printers. Code fallbacks for a missing row are now neutral: `INV`, the system time zone,
  the locale's currency (`LocalDefaults`); the CLI prints times in the system zone.
- **`ui.language`**: plumbing only. Wizard page 1, Settings → Appearance → Language, used at the
  next start (`Locale.setDefault`), with a **Restart now** prompt (`Restart`, relaunches the same
  command line). Only the wizard's own strings are translated now, in a package-qualified bundle
  `dev/homelabinv/core/setup/messages*.properties` (core, so `inv setup` could use it), which
  can't clash with the app-wide `messages` bundle; `SetupMessagesTest` checks both files have the
  same keys and placeholders.
- **`inv setup`** asks at a terminal; `-y` never asks. Passwords come from `--password-stdin`
  (one per line: database, schema account, admin; only those needed) or `HOMELABINV_DB_PASSWORD`,
  `HOMELABINV_DB_MIGRATE_PASSWORD`, `HOMELABINV_ADMIN_PASSWORD`; never from an option. An empty
  or older schema needs `--create-schema`. No global `--db-url` flag (RELEASE-PREP 3.3 lists it):
  the `inv setup` options and env vars cover scripts.
- **`install/server-install.sh`** still creates its own `auth.users` table, so the config it
  writes now says `auth.mode=external-table`; moving it to built-in users is left for later.

## 2026-12-10 — streets and several buildings under one address

- **The only missing level was the street.** A `site` already held the `address` column and
  already allowed several buildings, so the address level *is* the site. It is labelled
  "Site / address" and the CLI also accepts `--type address`. One new type, `street`, sits above
  it: Oak Street (street) → Oak Street 10 (site) → House, Garage (buildings). A separate `address`
  type would have duplicated every site rule. Streets are optional; a site can stay top level.
- **Rules (SPEC 4.1):** a street is top level only and holds sites (and `other`). A site may be
  top level or under a street. Buildings, rooms, racks and vehicles still need a site, so they
  can't sit straight under a street. Streets and sites both keep an address.
- **Stored as `type = 'site'` + `kind = 'street'` (V13), not a new `type` ENUM value.** Schema-12
  programs map `locations.type` with `Enum.valueOf`. One unknown value would break their whole
  location tree, and raising `min_client_schema` only makes them read-only: they still read every
  row. This follows the V6 conditions precedent (expand now, contract later). Readers trust
  `kind` only while `type` is still `site`. A later MAJOR release can add `street` to the ENUM and
  drop `kind`.
- **Schema 12 → 13.** `Schema.MIN_VERSION` = 13 because this build reads and writes `kind`.
  `schema.min_client_schema` stays at 2 because the change is expand-only. What older programs
  can do: see a street as a site, rename it, and add buildings under it. They can't save edits to
  a site that sits under a street, because their rules say a site has no parent.
- **Type rules are checked on edit only when the type or parent changes.** A building that an
  older program put straight under a street stays renameable in this build. It only has to move
  under an address the next time someone moves it.
- **"Per site" means the site, not the top-level code.** The power report grouped by the first code
  segment, which becomes the street once streets exist. It now uses the nearest site ancestor,
  falling back to the first segment. The dashboard's "Last audited" lists sites only, not streets.
- **CSV import/export needs no change.** It only carries items' `location_code`, and codes keep
  working. There is no location CSV, and backups dump the whole table, including `kind`.
- **Codes and printed labels:** moving an existing site under a new street rewrites every code below
  it (SPEC 3 rule 1). Location codes have no history (LABEL-REASSIGN covers item codes only), so
  location labels and item labels showing `location.code` need reprinting after such a move.
- **The live database was not migrated.** It is still at schema 12. Migrating it needs the owner's
  go-ahead and a backup first.

## 2026-12-07 — settings without restart, field tooltips

- **UI scale** is applied as a multiplier on the text size instead of `-Dsun.java2d.uiScale`.
  The JVM property can only be set before Swing starts (and the launcher never passed it), so
  it could never apply live. All windows and layouts already size from the text size, so the
  multiplier scales the whole UI at once on every OS. Icons keep their size.
- **Theme** switches live by reinstalling Nimbus with the new colours and updating every open
  window. Colours code set from `Tokens` are swapped to the other theme's value by walking the
  component tree (`LiveTheme.remap`), so links, errors and borders follow too.
- **Display time zone** is kept in memory by the desktop (`DisplayZone`), reloaded after Settings
  are saved and every 60 s. Several screens had hard-coded Europe/Warsaw or the computer's zone.
- **Field tooltips** come from one catalogue (`FieldHelp`), matched by the field's name or the
  label next to it, so new screens get help without wiring each field. Settings, custom fields
  and status-change fields build theirs from their definitions. A field that already has a
  tooltip keeps it.

## 2026-12-09 — reassigning printed labels (LABEL-REASSIGN.md, FIXES F-20)

- **Open questions (10.5), taken as the doc assumes:** B's old code is retired by default;
  editors may move a sold item's code after ticking "I understand"; editors can undo their own
  reassignments for 24 hours, admins any time.
- **Schema 10 → 12.** V11 (SQL) adds the tables and backfills history, label states and pool
  templates; V12 (Java) fills `note_mentions`. `Schema.MIN_VERSION` is 12 because the new code
  reads `label_state` and `asset_tag_history`; `schema.min_client_schema` stays 2 since the change
  is expand-only, so older programs keep writing (without history rows: TagService and new item
  creation add a missing open row on first touch).
- **The plan is a rolled-back dry run** of the same transaction (`TagService.plan`), so the
  summary, the preview of A's new code and the warnings are exactly what Reassign will do.
- **Pool tags from a print batch fit any item** when their template is unknown: a batch is
  printed with a blank-tag layout by definition.
- **Label state lives in its own columns**, not in the `Item` record, so the many `Item`
  constructors stay as they are; screens ask `TagService.labelInfo`.
- **Permissions:** two new actions, `REASSIGN_LABELS` (editor) and `ADMIN_LABELS` (admin: adopt,
  reuse, bring back a voided tag, undo anyone's reassignment).
- **Property tests use a seeded `java.util.Random`** sequence instead of jqwik, to avoid a new
  dependency; it checks the same invariants after every step.
- **Reassign scan mode is not a `ScanProcessor.Mode`.** Its two-step pairs live in
  `core/scan/ReassignScan`, used by the desktop bar and `inv scan --mode reassign`. The processor's
  2-second repeat filter would swallow "same code twice" (which must give an error beep), and it
  answers retired codes before any mode sees them, while step 1 must hand those to the dialog.
  The Scan menu keeps its separate **Reassign Mode** check item, so the mode combo doesn't list it.
- **Scan pairs stop on the sold-item warning** (needs "I understand") and on any refusal; the
  desktop opens Reassign Label for that pair, the CLI exits 9 or 2 with the `inv tag reassign`
  command to run. Other warnings (extra copies printed, a label printing now) don't stop a pair.
- **Mod+N in scan mode** uses the short Claim Tag form with the code locked ("New item from
  label"), whose Save runs `TagService.reassign(toNew)`; the full item form has no locked-code mode.
- **CLI exit 9** is mapped from `ValidationException("accept_warnings")` in `Inv.handle`, so the
  real run's own check gives the same code as the up-front one. An interactive "y" after the
  warnings were shown counts as accepting them, as in the example in LABEL-REASSIGN.md 8. The real
  run passes the versions of A and B the plan saw, so a change in between exits 5.
- **`inv tag swap`** takes `--stickers-already-swapped` (the default) or `--swap-stickers` /
  `--no-stickers-already-swapped`; plain flags instead of a picocli negatable option, whose
  meaning flips with the default.
- **Waiting scans** keep their scan time in memory and in `pending-scans.json` (objects instead of
  the old string list, which still reads). Replay now runs the polled scan directly: before, it
  went back through `handle()`, which re-queued it at the tail, so two or more waiting scans
  stalled.
- **Desktop auto-print:** "Print when an item is created" now works in the item form (it only
  worked in `inv add`); Save & Print and edits never auto-print.

## Label reassignment side effects (LABEL-REASSIGN.md section 6)

- **Audit scans of retired codes are stored as `unknown`** (the `audit_scans.result` enum is
  unchanged, so no new migration) and classified as `old_label` when the audit is read.
  `AuditService.scan` still reports `unknown` (with `oldLabel` set) so older callers keep working;
  `ScanProcessor` turns it into `Next.RETIRED` with "Old label found: …".
- **Editing a note keeps its stored mentions**: codes already stored keep their item, so fixing a
  typo after a reassignment doesn't move the mention to the new owner. Removed codes are dropped,
  new codes resolve to the owner at save time.
- **Stored mentions link by item id** (`inv://item/<uuid>`); `ItemService.resolve` already accepts
  ids, so the existing link handlers work unchanged.
- **One webhook per reassignment**: both items get a `code_reassigned` history event; only the new
  owner's event is sent as `item.code_reassigned`. Undo sends no webhook.
- **CSV `exported_at` uses the database clock**, like the history it is compared with. The wizard's
  "Exported on" date means the start of that day in the display time zone. A row whose code was
  retired since the export is flagged too (it changed owner); "Match the current owner" can't help
  it, so it then fails as "No item".
- **`label:needed`** = label state none/outdated and status not sold, disposed or lost (archived
  items are hidden by default anyway). `code-history:` includes archived items, since the usual
  former owner is a sold one.
- **Desktop Reassign Label** reads everything from `TagService.plan`: step 1 is valid unless the
  plan is refused at the label, step 3 unlocks unless it is refused at the target. For "A new
  item" the dry run uses placeholder fields (the old owner's category and place); when that fails
  (e.g. required custom fields) the window shows a short generic summary and the item form checks
  the fields. The item form for a new B (`ItemFormDialog.openForLabel`) shows only Save, so a
  label can't be moved twice.
- **Label chips** show only on active items: a sold or deleted item's missing label isn't news.
- **The one-time label prompt** (7.2) is non-modal. Mark all and Review the list are remembered
  for everyone (setting `labels.unlabelled_prompt_done`); Later only on that computer
  (ui-state.json), so other admins still see it once.
- **Edit → Undo Reassign Label** redoes as a move/swap of the same code to the same item, so redo
  never creates a second new item.

## 2026-12-12 — pre-printed labels (PENDING-LABELS.md, FIXES F-21)

- **The spec's SQL is translated to this schema** (its 8 says to check the real one): codes are
  `tag_pool.asset_tag` (no prefix/number columns), every prefix shares the one `sequences` row and
  reserving goes through `ItemService.nextTag`, actors are `app_users` ids (`BINARY(16)`), times are
  `DATETIME(6)` UTC. Batches store `first_tag`/`last_tag`.
- **`tag_pool.state` is a STORED generated column** computed from the flags older clients still
  write (filled = `claimed_item_id`, retired = voided with reason `retired`, voided = voided,
  pending = printed, reserved = not printed). It can never disagree with the flags, whoever wrote
  the row, so the expand step needs no backfill for it and the contract step (8.4 step 2) only drops
  nothing: the flags stay the source. Transitions in `LabelPoolService` set the flags.
- **No FK from `tag_pool.batch_id` to `tag_batches`**: a 1.x client generating blank tags inserts
  pool rows with a batch id it never writes to `tag_batches`. Readers left-join.
- **Draft photos** are attachments with owner type `pending_label` and owner id
  `UUID.nameUUIDFromBytes("pending_label:" + code)` (`tag_pool` has no id column of its own).
- **Any create that takes a pending code is a fill** (Add Item with a typed code, CSV import, old
  Claim Tag): `ItemService` calls `LabelPoolService.afterClaim`, so label state, photos, the draft
  note and the label's history are the same on every path. A not-printed code is refused there
  unless it comes through Fill ("Fill anyway", 5.1) or a reassignment.
- **A sticker kept as a blank tag in a reassignment is pending**, not reserved: the sticker exists.
- **No printer = "None (mark as printed)"** (3.4) for `TagPoolService.generate`; a PDF counts as
  printed when it is made; a direct print when sent; a queued job when the agent finishes it.
- **Random-sequence invariant tests use a seeded `java.util.Random`**, as for LABEL-REASSIGN.
- **Permissions** reuse `EDIT_ITEMS` (editor) and `ADMIN_LABELS` (admin: bring back, undo others').

## 2026-12-12 — filters and custom views (FILTERS.md, FIXES F-22)

- **The doc's starting point didn't match the app**: Items already had a text filter syntax with
  about 20 keys. The new engine (`core/filter`: FilterSpec, FieldRegistry/ItemFields,
  FilterCompiler, TextFilter) is a superset: the old keys are the short names, with the same SQL
  meaning (`loc` by path, `cat` with sub-categories, `label:needed`, `warranty:<90d` = within the
  next 90 days, `archived:yes` = show archived too). `SearchService` now runs every Items query
  through it; the old `SearchIT` passes unchanged.
- **`tag:` keeps meaning free-text tags**; the label code is `code:` (alias `asset:`).
- **Relative words in date values** (`today`, `yesterday`, `tomorrow`, `next90d`, `>180d`) are
  stored as written and resolved at query time in the display time zone. Dates compare by
  calendar day; DATETIME columns are UTC, so a day boundary can be off by the zone offset.
- **Location values** accept the full code, the name, or a short code when only one location has
  it.
- **`saved_views` is extended, not replaced** (V15): `screen`, `spec` (JSON tree by id), `shared`,
  `is_builtin`, `is_default_for_all`, `group_by` (`grouping` is reserved in MySQL 8), warn/notify,
  colour; plus `user_view_pins` and `user_screen_prefs`. Every save also writes the filter as text
  in `query`, so 1.x clients keep reading views. `spec` NULL means "parse `query`". User ids are
  app_users ids (`BINARY(16)`), not the doc's BIGINT.
- **No unique index on (screen, owner, name)**: `user_id` has a cascading FK, so MySQL won't allow
  the generated `owner_key`; the name check is in `ViewService`.
- **Built-in vs shared**: ownerless views with no creator are the shipped built-ins (read-only);
  ownerless views made by an admin before V15 are shared views owned by their creator.
- **New built-in views use the new syntax** (`out:yes`, `due:<today`, `seen:>180d`, …). A 1.x
  client lists them and shows a parse error if one is opened; every install moves to this build.
- **LABEL-REASSIGN**: links and parents are stored by item id, so a code move doesn't touch them;
  `TagService.updateSavedView` rewrites a moved code in `spec` as well as in `query`.
- **Views 1–9 are Alt+1–9 on Windows/Linux and ⌥⌘1–9 on the Mac** (`view.view1..9` in
  `Shortcuts`), not the doc's Mod+Alt+1–9: Mod+1–9 open the screens, Mod+Shift+0–9 are scan modes,
  and Ctrl+Alt is AltGr on Polish layouts (ShortcutsTest refuses it). FILTERS 2.5, 5.2, 8.4, 9.2,
  9.4 and SPEC-MENUS 3.4 updated. The View → Views items only show the key; the action binds it.
- **The sidebar VIEWS group sits right after INVENTORY** (pinned views, then "Manage views…"); the
  old SAVED VIEWS group at the bottom is gone.
- **There is no app-wide data-changed event**: view counts refresh with `MainFrame.refreshBadges()`
  (60 s timer, location reloads, Fill window) and whenever views change (`ViewsUi.onChanged`), at
  most every 10 s per view; a count over 500 ms shows "…" and only refreshes when the view is
  saved again or the user asks: sidebar right-click → **Refresh Count**, or **↻ Refresh Slow
  Counts** in the Views menu (a button, so the menu stays open). A count the user asked for shows
  its number even when slow, and still isn't refreshed by itself. The sidebar and every Views menu
  share one `ViewCounts` per user (`ViewCounts.shared`), so the menu shows cached counts at once and
  no longer recounts every view each time it opens. Only Items views are counted until the other
  screens get a bar.
- **Save dialog**: unticking "Filter" stores an empty filter (a view always has a spec);
  "Grouping" is shown but disabled (no list has grouping yet). Save, pin, shortcut and default
  view are separate service calls, not one transaction. Save as New of someone else's or a
  built-in view suggests "Name copy". "Warn when not empty" is a checkbox in the dialog.
- **New View…** in the Views menu opens Save as View with the list's current filter (the builder
  belongs to the filter bar). Sidebar **Edit Filter…** opens the view and then runs the filter
  bar's builder action if one is registered; **Edit View…** (extra) opens the Save dialog.
- **`ViewService.View` gained `shared`** (own views need it for Share/Unshare) and
  **`ViewService.suggestName`** names a new view from the "Reads:" text of its top-level
  conditions ("Location is View shelf · text contains "Loose""), at most 80 characters.
- **Manage Views "last used"** (V17 `user_view_usage`, per user and view, cascading FKs): written
  off the EDT whenever a list opens a view (`openView` of Items and `ListFilter`: sidebar, Views
  menu, shortcut, dashboard card, Revert, a default view), read only by Manage Views, shown as
  "3 d ago". Expand-only: `Schema.EXPECTED_VERSION` is 17 but `MIN_VERSION` stays 16, because this
  build works on a V16 database (recording is skipped and the column stays empty on MySQL error
  1146), and `ViewService.list` never joins the table. Import saves the view as a
  new private view of the importer with a free name ("Name 2"), and lists dropped fields inline.
- **A view without a sort or columns leaves the list's own** (5.2 "unticked parts stay"):
  after Save, `ViewsUi.save` puts the user's sort/columns back when the view stores null, and
  `FilterHost.openView` implementations should keep the current sort/columns for null parts.
  "● Modified" compares filter trees after a JSON round trip, and sort/columns only when stored.
- **View colours** are stored as names (`red`, `orange`, … `grey`), drawn as a dot in place of the
  sidebar icon.

## 2026-12-12 — filter bar and builder, desktop (FILTERS.md 2, 4, 6.4, 7.3)

- **Bar state = chips AND typed text** (9.1). Chips are a `FilterSpec`; the typed text is parsed
  off the EDT (parsing resolves names → ids) and ANDed on top. Enter moves finished conditions
  into chips and leaves plain words typed; Space does not (it would fight normal typing). With a
  problem in the text nothing moves; the bad part is underlined, the rest still filters.
- **A negated single condition is still a chip** ("Not Name: contains x"); only OR / NONE /
  nested groups make the one "Custom filter (N conditions) · Edit…" chip.
- **Hide X** uses the opposite operator where there is one (is not, is none of, ≠, has not),
  otherwise NOT. **Show only** a location/category is that exact one (`inside: false`), by the
  row's id, not the cell text; the column `types` has no filter field and gets no menu entries.
- **nav.go("items", "loc:X")** and every other string argument goes through the same Enter path,
  so sidebar/location-tree "Show Items Here" and dashboard links become normal chips without
  touching MainFrame/Sidebar.
- **Back / Forward include filter changes** (7.3; the app already had Back/Forward on Alt+←/→,
  ⌘[ / ⌘] on the Mac, so no new shortcut): `FilterHistory` turns each committed change of a
  list's chips (`FilterBar.onBaseChange`: a chip added/edited/removed, Enter, Clear, a view, the
  builder) into a `Navigator.record` step, so Back reopens the list with the filter before (a
  `FilterSpec` place) or the view it was opened with. Typing alone is not a step. The first change
  after a place with an argument is shown, and any change within 1 s of showing it, belong to
  opening the place and add no step. Items and every screen whose own list has a bar
  (`HasFilterBar`: Locations, Pending Labels, Loans, Activity); a second list on a tab (Batches,
  the print queue) isn't followed, since its filter would reopen on the first list.
- **open(null) keeps the current filter** (Back from an item, 7.3); the first open in a session
  restores the last state from `user_screen_prefs.last_state` (`{spec, text, sort, columns,
  view}`), saved off the EDT after each load when it changed. Clear / All items empties it.
  The open view is restored too (Items and every `ListFilter` list): its name shows and
  "● Modified" compares with it, while the remembered filter, sort and columns stay as saved (they
  may be a changed version of the view). A view deleted or unshared since is simply not restored.
- **Shortcuts** (FILTERS 2.5 updated): Find in List keeps Mod+Shift+F (the old Edit → Filter This
  List, moved to View → Filter); Add Filter Mod+Shift+J; builder ⌥⌘F on the Mac and Ctrl+Shift+B
  elsewhere (Ctrl+Alt is AltGr); Clear Mod+Shift+Backspace; Save as View Mod+Shift+S; builder
  Duplicate is the form-local `form.builderDuplicate` (Mod+D).
- **Suggestions** pop up by themselves only after `field:` (values); field names and recent
  filters come with ↓, so Enter keeps meaning "apply" while typing. Recent filters live in
  ui-state.json, per screen.
- **Value counts** (2.2, 8.6): a chip's or + Add filter's checklist shows "In stock (412)", and
  the `status:` suggestions the same. Counted off the EDT when the popup builds its checklist
  (so only while it is open), one count per value (`ListFilterService.facets`, the screen's own
  query, so a count always matches the list), for at most 30 values. "Without the field's own
  condition" = the list's filter minus its top-level conditions on that field; a condition on the
  field inside an OR / NOT group stays (removing it would change the group). Suggestions count
  against the chips only (the typed text is being edited). The builder's rows show no counts:
  it builds many checklists at once and isn't a popup. Counts update the existing check boxes'
  text, so a box ticked meanwhile stays ticked.
- **Superseded queries are cancelled** (8.6): `core/db/QueryCancel` is a token; work run through
  `token.run(…)` registers each statement it executes (a Jdbi `StatementCustomizer` installed
  in `Database`, thread-local, removed after execution so a late cancel can't reach the next
  statement), and `cancel()` calls `Statement.cancel()` (Connector/J: `KILL QUERY` on a side
  connection; the pooled connection stays usable) and fails the work's later statements at once.
  The Items list (`PagedItemTableModel`: page, count, next pages) cancels the previous load's token
  when a new load starts; Locations and Loans use `ListFilter.latestKeys`. The generation guard
  stays; a cancelled query is never shown as an error (`QueryCancel.isCancel`, also checked by
  `ErrorDialog`). The other lists (tabs, admin dialogs) keep only the generation guard: their
  queries are small.
- **Builder**: unfinished rows (and empty groups) are left out of the spec; undo/redo are
  snapshots of the applied spec, so undo drops unfinished rows.
- **Builder drag and drop** (4.2): each row and nested group has a "⠿" grip; dragging it drops into
  any group at the pointer's place (a Swing `TransferHandler` with a JVM-local flavour, so it
  only moves within the window). The component itself moves, so an unfinished row keeps what was
  typed. Refused: the top group, a group into itself or its own groups, nesting past 4 levels.
  Keyboard: Mod+↑ / Mod+↓ (`form.builderMoveUp/Down`, builder only) move the focused row or group
  within its group; moving between groups is by mouse only. Undo/redo cover moves (snapshots).
- **Every builder group shows its "not" toggle** (before, only a group loaded negated did),
  the top "Match … of these" too: a negated top group is a valid spec and becomes the one
  "Custom filter" chip.
- **Deleted references** (8.5): chip text "(deleted location)" in red plus "⚠ Fix filter: …" from
  `SearchService.broken`.
- The old `FilterChips` / `FilterTokens` (token editing of the old Items query) were removed once
  nothing used them (filters-finish).
- **Location chips show the location code** ("Location: LAB-SRV-RACKA (+ inside)"), the same
  as the table's Location column, the text syntax and the old (now removed) FilterChips; FILTERS 2.1 shows a
  name. Codes are unique, names aren't.

## 2026-12-12 — pre-printed labels, desktop (PENDING-LABELS.md 3–5, 7, 9.2)

- **The Fill window is ItemFormDialog** with a `Purpose` (ITEM, REASSIGN, FILL, DRAFT) and a
  `LabelHost` (FillWindow) that creates the item through `LabelPoolService.fill`. It goes through
  the form's existing `creator` path, so `done()`'s `creator == null` guard keeps auto-print off.
  Save & Duplicate and Save & Print (Mod+D, Mod+P) do nothing in a Fill or draft form.
- **Drafts written by the form keep a few keys beyond 8.2** (part_number, hostname, primary_ip,
  os, firmware, power_draw_w, external_url, description): 8.2 says unknown keys are kept, and the
  form reads them back. Core's `itemFields()` ignores them; Undo fill doesn't restore them.
- **Redo of a fill** fills again from the draft the undo restored (`FillWindow.refill`).
- **Fill These** (several rows on the Pending Labels screen) opens the Fill window with the rest
  queued: Fill opens the next one, Fill & Next takes it into the same window. The scan-mode Fill
  mode (6.1) belongs to the scan work and isn't used here.
- **One DYMO session per printer is an in-process registry** (`OneByOneWindow.SESSIONS`): two
  copies of the app on different computers aren't stopped from printing at once on the same DYMO.
  The window marks a label printed itself only when the sender says the print wasn't recorded (a
  direct print and an agent job record it through PrintService's hooks already).
- **Blank-label templates** are those with target `blank_tag`, or target `item` whose layout uses
  only the code and QR (the built-in "DYMO – tag only" is an `item` template). The PDF sheet uses
  the Zebra ones; when no PDF printer is set up the printer list offers a built-in "PDF sheet".
- **PDF sheets with a start position** are rendered by the desktop (`renderEach` + `PdfSheet`),
  then recorded with `LabelPoolService.printed` (reason "printed", with template and printer).
- **Filter chips** on the Pending Labels screen are toggle buttons in the old FilterChips style with
  the shared ClearFilters button (FilterChips edited `loc:`/`cat:` tokens of the item query,
  which this list doesn't have; it has since been removed).
- **The batch bar** shows every non-cancelled batch that still has not-printed labels (up to 3,
  then "… and N more").
- **Add Item has no tag field**, so 7.1 is checked on save: a label code typed or scanned alone
  into Name or Serial that is a pending (or not printed) label asks "Fill it instead?"; Fill opens
  the Fill window with the rest of what was typed laid over the label's draft.
- **Open by Tag** (Mod+O) sends a code or number naming exactly one waiting label to its Fill
  window; a number matching several waiting labels stays with the normal picker.
- **Settings → Pending labels** is its own page after Labels and printing. `labels.blank_printer`
  (a printer id, `pdf` or `none`) and `labels.blank_templates` (printer id or `pdf` → template id)
  are JSON settings with their own controls; batch size, stale days and low count are numbers.
- **Mod+Shift+K** (File → Fill Label…) was free on every OS.

## 2026-12-12 — pending labels: scanning, CLI, search, audits, reminders

- **`ScanResult.UnclaimedTag` is replaced** by `PendingLabel` (pending or not printed, with the
  label row), `VoidedLabel` and `NeverIssued`. `NeverIssued` is only for a tag-shaped code whose
  prefix some item or label uses, so a serial like `ABC-1234` that matches nothing stays `Unknown`
  (and still offers "Create item with this serial"). `Next.CLAIM` became `Next.FILL`: the old
  "unclaimed tag opens Claim Tag" now opens the Fill window.
- **Typed forms in the scan field** (5.1): `hl612` and a number only are tried last, after the
  serial and MAC lookups, so SPEC 6.1's rule (a serial like `WX12345` is never taken for a tag)
  still holds. A number several codes share gives `Ambiguous` and a picker (7.2).
- **Reassign scan mode keeps taking a blank label at step 1**: that is LABEL-REASSIGN's "claim
  existing", which PENDING-LABELS 5.6 names as the way to put a pending label on an existing item.
  Only the modes run by `ScanProcessor` (Status, Check out, Parent, Stock, Print, Link) refuse a
  pending label with "isn't an item yet · Fill…".
- **Audit scans of pending labels are stored as `unknown`** (no migration, like `old_label`) and
  read back as `unused_label`; the summary counts them separately. "Set draft location here" is
  `AuditService.tagHere` (the audited place, no U).
- **Move mode undo** keeps moves and label tags on one stack (`ScanProcessor.undoLast`); undoing a
  tag puts the draft's old place, U and face back.
- **Fill mode and Tag & Place** keep their state in core sessions (`FillScan`, `TagPlaceScan`,
  like `ReassignScan`), so the desktop panels and `inv scan` share one path. On the desktop each
  docks a panel under the toolbar and takes every scan (`ScanController.route`), as Reassign mode
  does; Esc / Stop shows the summary. `LabelScanModes.fill(frame, codes)` is the entry point for
  "Fill These" and "Fill Them Now".
- **Fill mode fills a not-printed label without asking** (it is marked printed, as Tag & Place
  does: you are holding it); the form says so. The draft wins over sticky fields.
- **New shortcuts:** Fill Mode Mod+Shift+G, Tag & Place Mode Mod+Shift+T (Mod+Shift+1…0 are taken;
  Ctrl+Alt is refused because it is AltGr on Windows and Linux; G and T were free with Shift).
- **Add Photo in Tag & Place is hidden:** the JDK has no camera API and no webcam library is
  bundled, so no machine "has a webcam" for the app.
- **`inv labels` exit codes** are mapped in `Inv.handle` only when the command is under `labels`:
  wrong state (`label_state`, `label_not_printed`, `item_used`, `asset_tag_voided`) → 3, conflict
  or stale → 4, other validation (bad arguments, an ambiguous number) → 2, everything else (not
  found, permission, database) → 1. The rest of `inv` keeps SPEC 11.1's codes.
- **`inv tags` stays** (SPEC 11 documents it) as the older form; `inv labels` is the full set.
- **Terminal detection** is `System.console() != null`; tests pass it in (`Inv.commandLine(in,
  terminal)`). A DYMO batch of more than one label without a terminal exits 2 before anything is
  reserved. In the DYMO loop a queued job is waited for (up to 2 minutes) before the prompt.
- **`inv labels fill` prompts** for whatever field the save refuses (name, category, a required
  field), one at a time, in a terminal; piped, the refusal is the error. `--into` is a
  LABEL-REASSIGN move of the label's code onto the item (its old code retired), warnings accepted.
- **`inv scan --mode fill`**: a label line opens it, a line that isn't a code is its serial, the
  next label (or the end) fills it with the draft and `--cat/--to/--status`; if that fails piped,
  what was collected is saved as the label's draft and the line counts as a failure (exit 2).
- **Global search "Pending labels" group**: the query read as a code or number (5.1 forms), then
  draft *values* via `JSON_SEARCH` (not `CAST(draft AS CHAR) LIKE`, which would match JSON keys
  such as "name"). Pending and not-printed labels only, at most 4.
- **Activity shows label transitions** by reading `tag_pool_events` next to `history_events`
  (`HistoryDao.search` is a UNION; entity type `label`, the event reason as the action). Nothing
  extra is written; "fill_undone" keeps its own history row and its label event is left out.
- **CSV import with a pending code** in `asset_tag` creates the item with that code (the label is
  filled, its event reason becomes `import`); a not-printed, voided or retired code is a row error.
  Before, any `asset_tag` without an item was "No item …".
- **Label reminders** run in `Alerts.runChecks` (the agent's scheduler and `inv notify run`):
  `labels_stale` weekly (dedupe by ISO week), `labels_low` once until the count is back at or above
  `labels.low_count` (state in the internal setting `labels.low_alerted`; skipped while `tag_pool`
  is empty), `labels_batch_failed` per failed queued job of a batch, `labels_not_printed` once per
  batch with labels reserved for over a day.
- **Recipients without a recipient column**: `NotificationService.recent` / `unreadCount` hide
  the stale and running-low reminders from viewers, and a batch's notices from everyone but its
  creator and admins (joined through `tag_batches.created_by`). Channels (e-mail, ntfy, Discord)
  still send to the configured addresses, as for every kind; the four kinds are in the matrix.
- **The bell opens label reminders** on the Pending Labels screen when one is registered (any
  screen id containing "pending"), else Labels and Printing; "running low" opens Print New Labels.

### 2026-12-12 — Fill mode GUI test in its own JVM

After merging both pending-labels branches, DialogFitTest's dark-theme check saw near-black
selected-row text, but only when FillModePanelGuiTest ran earlier in the same JVM. The defaults were
right (white). A stale Nimbus List style was used, and the cause wasn't found. Probes of the app's
own paths (starting in dark mode; switching light → dark in Settings with lists open) both give white
selected text, so this is test leakage, not an app bug. FillModePanelGuiTest now runs in a separate
`guiIsolatedTest` task (finalizes `test`, part of `check`) instead of weakening the check.
- **"Lost track" built-in view**: `seen:>180d OR (seen:none added:>180d)`. "Last seen" stays the
  real last scan/audit (a never-scanned item has none), so the column doesn't show a made-up date;
  the view also catches items never scanned since they were added over 180 days ago.
- **Deleted references** (8.5): a condition on a deleted location, category, item or user stays in
  the view, is ignored in the result, and `SearchService.broken(spec)` names it for the UI's
  "Fix filter" warning. Partly deleted lists keep their live ids.
- **Performance** (8.6), measured once with `HLINV_PERF=1 ./gradlew :core:test --tests
  '*FilterPerfIT'` on 50 000 items (MySQL 8 in Testcontainers, 4 CPUs): every Items page ≤ 150 ms
  (target 300 ms). Counts ≤ 110 ms, except plain-word search ("node 42": 214 ms, FULLTEXT + LIKE)
  against the 200 ms target. No extra indexes added.

## 2026-12-12 — filter bar on the other screens (FILTERS.md 7.1)

- **Registry of registries**: `core/filter/Screens` maps a screen key to its fields; every list
  other than Items is a `ListScreen` (FROM, base condition, row key, default sort, default quick
  chips, fields) in its own class (`LocationFields`, `PendingLabelFields`, `BatchFields`,
  `ActivityFields`, `AuditFields`, `LoanFields`, `LabelJobFields`, `CategoryFields`,
  `UserFields`). `ListQuery` counts and pages any of them for a `FilterSpec` (bind parameters only,
  sort from the registry); `ListFilterService` is the by-key entry point. Items keeps
  `SearchService`.
- **Screen keys are navigator ids** (`locations`, `pendingLabels`, `activity`, `loans`, …), not the
  doc's `pending_labels`, so `MainFrame.openView` finds the screen. Lists inside a screen
  (`batches`, `labelJobs`) name their screen in `ListScreen.nav`; their views open that tab.
- **FilterCompiler generalised only where needed**: "including inside" on a location field other
  than Items' uses a subtree subquery (`locationSubtree`); `Ctx.sub` compiles another screen's tree
  into the same parameters (Activity's "item matches"); `wordsIn` and `jsonText` help registries
  with plain words and JSON drafts/changes. `has:x` on other screens means the field `has_x`.
- **Activity "item matches"** is a text field holding an Items filter (`items:"cat:Network"`),
  parsed when the query runs (through `Resolver.parse`). Stored as text, not as a nested tree:
  renaming a location named in it by name breaks it, as for typed text.
- **Pending Labels default**: without a condition on state (`state`, `pending`, `not_printed`) the
  list shows labels waiting to be filled, as "Clear filters" did; filled/voided labels can be listed
  with `state:filled`. So the "Not printed" quick chip alone shows only not-printed labels (the old
  toggles could show both; `state:pending,reserved` does that now). Show Batch and Tagged at set
  chips (state pending or reserved + batch / exact draft location). The search box is the bar's
  plain words (code, number, words in the draft's values via `JSON_SEARCH`).
- **Batch, printer and audit are choice fields** (id → readable name) rather than new reference
  types: the condition editor's reference pickers and `Resolver.exists` assume tables with
  `deleted_at`, which batches and audits don't have.
- **Screens keep their own rows**: `ListFilter` (desktop) is the `FilterHost` of a list other than
  Items (views, last filter/sort/columns per user, default view on first open, count line); the
  screen loads its rows as before and keeps those whose keys the filter returns, in the filter's
  sort order. Activity and Pending Labels read their rows straight from the filtered query.
  Columns saved with a view are the shown column titles (`HTable` hide/show); the header-click sort
  stays on the client and is separate from the view's sort.
- **Locations**: "free rack U" = rack height minus the U of rack-mounted items (any face);
  half-depth items on opposite faces count twice. A filtered or re-sorted list is flat.
- **Audits have no desktop list** (only the per-location section and the audit window, which the
  7.2 work touches): registry, query, tests and the CLI only. "Missing" rows are computed from what
  is in the place now, like `AuditService`; scans of a pending label read as "unused label".
- **Categories and Users** (admin dialogs) get a quick-chips-only bar (`FilterBar.quickOnly()`:
  no Views/Save); their last filter is still remembered per user.
- **`inv labels ls --filter/--sort`**: the other options (`--state`, `--batch`, `--at`, `--older`,
  `--no-draft`) are ANDed; `--state` (default pending) is ignored when the filter names a state.
- **View counts** (`ViewCounts`) count any screen's views with the same query the screen uses.
- **Loans** filter the open loans and the last 200 returned ones; the print queue the newest 200
  jobs (the lists' existing limits).

## 2026-12-12 — filters used elsewhere (FILTERS.md 7.2)

- **One "which items?" dialog** (`views/FilterPick`): the current Items filter or a saved view
  (own, shared, built-in), with the live count; the button carries it ("Print 23 Labels…",
  "Start Audit of 23 Items") and is disabled at 0. That is the "asks with the count" step.
- **Print → Labels For… is File → Print Labels For…** (mnemonic T): the app has no Print menu.
  The labels go through the existing `PrintDialog.forItems` path in asset-tag order, as "Print
  labels for all listed" did (now `FilterUses.printAll`). `inv print --filter/--view` asks
  "Print N labels? [y/N]" at a terminal and needs `--yes` when piped (FILTERS 6.3).
- **CSV export on Items** (File → Export CSV… with no selection, or with "all matching"
  selected) writes every filtered row in the list's sort. Default "Columns as shown": the
  visible columns' titles and the values as the table shows them (readable status); the photo
  marker column is left out. "All fields (for import)" keeps the import columns and the
  LABEL-REASSIGN extras. With a selection it exports the selection as before. `inv export csv`
  keeps the import columns and gains `--filter/--view/--sort` (a view brings its sort; a sort
  this build can't use falls back to asset tag).
- **Reports "Limit to"**: All items · Current Items filter · each saved view · Custom filter…
  (typed text). Every item query of a report gets `i.id IN (SELECT i.id … WHERE <filter>)`
  (`ItemSearchDao.Restriction`, own aliases, parameters `f0…`). An empty filter is no limit, so
  archived items stay in unlimited reports as before; a limit follows the filter rules (archived
  only when the filter mentions it). Value report: shipping counts only purchases with a line for
  a matching item, "sold" only matching items. The title says "· limited to: <view or text>", so
  CSV/PDF exports describe themselves. `inv report NAME --filter/--view`.
- **Bulk edit**: `selectedItems()` is unchanged (copy, drag, menus use it). Items gained an
  "all matching" mode: when every loaded row is selected and the filter has more, a banner
  offers "Select all N matching items"; Actions ▾ shows the count ("All 1 204 matching items
  selected") and "Select All N Matching". Bulk actions (Move, tags, Delete, Change status,
  Print, Export) then get every matching item, loaded off the EDT, and ask "… all N matching
  items?" first. The menus and shortcuts (Edit, Item, Mod+P…) get the same list: the main
  window publishes `bulkItems()` as the selection, and their dialogs show the count ("Move 1 204
  items"). Loading the next page keeps the mode (the new rows are selected too); a selection
  change, filter change, sort, refresh or Back from an item ends it. The Actions ▾ "Export CSV…"
  in that mode writes the list as shown, like File → Export CSV….
- **Audits from a filter need V16** (`audit_sessions.location_id` NULL, `name`, `filter_spec`,
  `expected_ids`): `location_id` was NOT NULL with an FK and every audit query inner-joined
  locations, and the expected items must be a **snapshot** taken at the start: an audit scan
  sets "last seen", so a live "Lost track" filter would drop each item as it is scanned. The
  snapshot keeps items that later leave the filter and ignores new matches; deleted items drop
  out; statuses are not narrowed (the filter chose them). The location is optional (the CLI's
  positional argument; the desktop dialog doesn't ask): without one, "Move it here" and "Set
  draft location here" are not offered (core refuses them), misplaced items are only reported.
  History, the unused-label message and stock-count notes name the audit ("audit Lost track").
  A filter audit held at a location is not that location's audit: "Start Audit Here" doesn't
  reopen it and it doesn't count as the place's last audit (location or dashboard). Scan → New
  Audit from Filter… first offers the user's open filter audits ("Reopen"), since one without a
  location is listed under no location.
  `Schema.EXPECTED_VERSION` and `MIN_VERSION` are 16 (this build reads the new columns);
  `schema.min_client_schema` stays (older builds just don't list filter audits).
- **Dashboard view cards need no migration**: kept per user in `user_screen_prefs` (screen
  `dashboard`, `last_state = {"cards": [view ids]}`). A card shows the view's count, opens Items
  with the view, turns amber when the view is "Warn when not empty" and has items, and has
  Remove. A deleted or unshared view's card says so and offers Remove. "+ Add card from view…"
  lists the views not on the dashboard yet, warn-when-not-empty ones first (⚠).
- **Notify me**: Save View has the checkbox now (it was stored but had no UI). The alert check
  (`Alerts.views`, part of `runChecks`: agent scheduler and `inv notify run`) counts each
  Notify-me Items view and keeps the counts in the internal setting `views.notify_counts`
  (JSON id → count), like `labels.low_alerted`. A notice is made when the last count was 0 and
  now is more; a view seen for the first time only records its count. A view whose filter fails
  is logged and skipped (its old count kept), so it can't stop the other checks. Kind
  `view_not_empty` (in the channel matrix), entity `saved_view`; the bell shows it only to the
  view's owner and opens Items with the view.
- **Rack Highlight matching** is a checkbox on the rack section of a location (kept on while the
  app runs): occupants matching the Items list's current filter are outlined in the accent
  colour, the others drawn dimmed, "2 of 3 match the Items filter". With no Items filter it says
  so and draws normally. Matching runs off the EDT (`SearchService.matching`).

## 2026-12-17 — public release prep (RELEASE-PREP.md 2, 3, 5, 6)

- **Spec docs moved to `docs/design/` with their names kept** (SPEC-UPDATE.md, SPEC-MENUS.md,
  not SELF-UPDATE.md/MENUS.md as 2.3 sketches): code comments cite them by name and section
  ("SPEC-UPDATE 2.4"), so renaming would break hundreds of references. The move is one
  rename-only commit so branches still editing the old paths merge through the rename.
- **Review screenshots removed** (`docs/screenshots/`, now ignored): ScreenshotTour output from
  before 1.1 whose pixels show the owner's location codes. README has a placeholder until
  screenshots are made from demo data.
- **Private terms in docs only** in this pass (users alice/bob/carol/dave, `db.example.lan`,
  `192.168.1.%`, `*.example.lan`, a made-up street, `HOME-LAB-*` location codes,
  `workstation-1`, "Example Shop"/"Order 1234"). `HL-` codes in the design docs stay for now:
  the default prefix changes with the config work. Code/test hits are listed outside the repo
  for the code pass. Flyway SQL migrations are never edited, not even comments: their
  checksums cover comments and every existing install would fail validation.
- **Dependency-Check not run locally**: there is no NVD API key, and without one the first
  NVD download takes hours. OSV-Scanner on lockfiles resolved from every configuration (in a
  scratch copy, not committed) did the CVE pass; the Dependency-Check Gradle plugin is
  configured for CI/local runs with `NVD_API_KEY`. Lockfiles and
  `gradle/verification-metadata.xml` aren't committed yet: they would break other branches
  each time a dependency is added; add them once the release branch settles.
- **Smallest fixing versions, transitive ones by constraint**: jackson 2.22.3, logback 1.5.34,
  assertj 3.27.7 in the catalog; tools.jackson 3.1.7 (Flyway), commons-lang3 3.18.0
  (commons-compress), junit 4.13.2 (assertj-swing, tests) as `constraints` with a reason.
- **SpotBugs + FindSecBugs report only** (`ignoreFailures`), main code only, effort default,
  confidence medium. It runs in `check` so CI shows the report; making it a gate needs the
  reviewed false positives in `config/spotbugs-exclude.xml` first.
- **Semgrep offline**: registry packs need network (and `--config auto` sends data), so a local
  ruleset `config/semgrep/homelabinv.yml` covers this app's risky patterns.
- **ZPL**: barcode/QR data gets `^FH` escaping only when it holds `_ ^ ~`, so ordinary codes
  produce exactly the old output (golden files and the SPEC 6.5 reference unchanged).
- **CSV formula guard**: a leading `'` for cells starting with `= + - @`, tab or CR, except
  plain numbers (`-12.5` stays a number). The CSV reader removes it again so export → import
  round-trips.
- **Pictures over 100 megapixels are refused** (attachments and icons), read from the header
  before decoding.
- **`inv release sign`** needs no config or database. It reads PKCS#8 PEM (plain or
  passphrase-protected, as openssl writes), writes one line of base64 to `<manifest>.sig` and
  refuses to write it unless it verifies with the public key built into that `inv`
  (`--public-key` for forks). Registered as one line in `Inv.java` next to `update`.
- **CI**: `build.yml` replaced by `ci.yml` (a new repo starts with every workflow enabled, so
  keeping both would run the build twice). `release.yml` makes a draft only, from a tag or a
  manual run with a `version` input; no signing key in CI. Tests run once on Linux before
  packaging (Testcontainers needs Linux Docker; macOS/Windows runners have none), not again on
  every packaging runner. macOS jobs (macos-14, macos-13) don't block the draft and attach
  their files with `.sha256` files and provenance afterwards; they are not in the update
  manifest (as before, SPEC-UPDATE 9). Scanner binaries in `security.yml` are downloaded and
  checked against pinned SHA-256s rather than using third-party actions.
- **Not done here (other workers' areas or later passes)**: SPDX headers in every source file,
  `config.example.toml`, docs/configuration.md / database.md / printers.md / user-guide, the
  private-term pass over code and tests, `gradle.properties` version, launcher scripts under
  `scripts/`.

## 2026-12-17 — filters finish, GUI focus flake (FILTERS.md, FIXES F-22)

- **GuiSmokeTest "Focus change to categoryPick failed"** (and PendingLabelsGuiTest's "focus on
  name, was categoryPick", same cause): under a real window manager (openbox) a dialog can be
  activated *after* its WINDOW_OPENED. `ItemFormDialog` asked for its initial focus (category,
  Name, or the first empty field of a Fill) only in `windowOpened`; on the first activation the
  focus manager then gave the focus to the window's first component instead, taking it from the
  field the form (or the test, which typed as soon as the dialog was showing) had asked for. The
  form now asks again on its first `windowGainedFocus`. GuiSmokeTest also waits until a form is
  opened, active and focused before typing the category (`ready` / `pickCategory`), and reports
  the focus owner and windows if focusing still fails.

### 2026-12-17 — migrations and private terms

- `V13__location_streets.sql`'s first comment named a real address; it now says "street → address →
  buildings". Its Flyway checksum changes: an existing database runs `flyway repair` once (done for
  the owner's database during the 16 → 18 migration). Fresh installs are unaffected.
- `V2__seed.sql` keeps its vendor list (Allegro, Amazon, eBay, OLX, AliExpress): common
  marketplaces, not tied to one person; editing it would change V2's checksum for no gain.

### 2026-12-17 — no macOS builds in CI

GitHub's hosted macOS runners (macos-13, macos-14, macos-latest) have never produced a build for
this project: they queue and never start, or get cancelled. The macOS job is removed from
`release.yml` (this replaces the "optional macOS jobs" note above). macOS `.app`/`.dmg` are built
on a Mac with `./gradlew :desktop:desktopArchive` / `:desktop:jpackage -PinstallerType=dmg` and
uploaded to the release by hand (docs/install.md, "Build the macOS app yourself").
