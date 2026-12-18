# Changelog

Each release's section becomes the notes shown in the app's update dialog (SPEC-UPDATE 2.5).
Write the section before pushing the tag `v<version>`.

## 1.2.5

- Table columns no longer fail to size while a table is still being built; error boxes no longer
  pop up for a window that is already closed (the error is logged instead).
- Setup wizard: Next on the Database page tests the connection itself and goes on when the
  database is ready; before, it stayed greyed out until "Test connection" was pressed. The wizard
  sizes itself to its pages, so nothing is cut off at 125 % display scaling.
- Layout fixes: Purchases buttons and the History action filter no longer stretch to fill the
  window; the Items search field keeps its width, and the item list fills the window. Reports and
  Pending labels use the whole height too.
- Clicking Items in the sidebar while an item is open goes back to the list, even if the mouse
  moves slightly during the click.
- (The `v1.2.2`, `v1.2.3` and `v1.2.4` tags were never released.)

## 1.2.1

Needs the database upgraded to schema 18 (Back up and migrate, or `inv db migrate`). The changes
only add tables and columns; existing labels, codes and items are kept as they are. A database
created before this release runs `flyway repair` once first (a comment in V13 changed). The first
start opens the setup wizard: database, logins (built-in users or an existing users table), label
prefix and updates.

(The `v1.2.0` tag was never released: its build stopped on a test fixed here. A hidden window no
longer polls the database.)

First public release, under the Apache License 2.0.

### Added

- **Pending labels**: pre-printed labels are records of their own. Print a batch of new labels,
  then fill them by scanning (Fill mode, Tag & Place mode), with reminders through the
  notification system, a Pending Labels screen with batches, a search group, an Activity type,
  CSV import fills and `inv labels …` / `inv scan --mode fill|tag-place`.
- **Filters and views**: a filter bar with chips, an add-filter popup, a builder and
  suggestions on Items, Locations, Pending Labels and its Batches tab, Loans, Activity, the print
  queue, Categories and Users. Saved views per screen, shareable, pinned in the sidebar (VIEWS)
  with Alt+1–9 (Mac Cmd+Opt+1–9), Views menu, Save and Manage Views dialogs, dashboard cards per
  user and Notify-me alerts when a view changes.
- Uses of a filter: print labels for, CSV as shown, select all matching, audits from a filter,
  reports and CSV export limited to a filter or view, rack highlight.
- CLI: `inv ls --filter/--view/--csv`, `inv filter fields|explain [--screen]`, `inv views`,
  `inv labels ls --filter/--sort`, `inv print --filter/--view` (asks with the count, `--yes`
  skips).
- **Label reassignment**: move a code to another item, swap labels, claim, adopt, reuse and undo
  (Reassign Label window, Swap Labels, Code History, a Reassign scan mode, `inv tag …`), code
  history filters (`code-history:`, `label:`), a Previous codes column, "Formerly on" search rows,
  audits that count old labels, an `item.code_reassigned` webhook event, CSV `previous_codes` and
  `exported_at` columns.
- Note mentions are stored by item and always shown with the item's current code.
- Streets above sites and addresses in the location tree.
- One-command Linux database server installer (`install/server-install.sh`) and a one-line
  install from source.
- Save & Print in the item form, print when an item is created, a default location for new items
  on this computer, tooltips with the purpose and example values of every field, clear-filter
  buttons, Tab picks a suggestion in pickers.
- Theme, UI scale and shared settings apply without a restart.
- `inv release sign`: signs a release's update manifest offline with your Ed25519 key.

### Changed

- The design docs moved to `docs/design/`; user docs are in `docs/`.
- Releases are built by CI as a **draft** with checksums and build provenance; the update
  manifest is signed offline before the release is published (see `docs/updating.md`).
- Tables and lists grow with their windows; dialogs open big enough for their buttons.

### Fixed

- Fill and Tag & Place shortcuts avoid Ctrl+Alt, so layouts with AltGr keep working.
- Value and insurance reports group by site, not street.
- DYMO printers bound to the Windows USB printer driver print again.
- A view without a stored sort or columns keeps the user's own.
- Selecting all matching items reaches the menus and survives the next page.
- The macOS installer unpacks its zip from an absolute path; `install.ps1` runs cleanly on
  Windows PowerShell 5.1.
- A new item form starts in the category field; deployed asks for a hostname only when the
  category requires it; readable dark menus and highlighted rows.

### Security

- Zebra labels: QR and barcode data is escaped, so text in a field can't send its own printer
  commands.
- CSV export: cells that a spreadsheet would run as a formula (`=`, `+`, `-`, `@`) are written
  as text; importing the file again gives the original values.
- Pictures over 100 megapixels are refused before they are decoded (attachments and icons).
- Dependencies raised to versions without known vulnerabilities: Jackson 2.22.3 (and 3.1.7 used
  by Flyway), Logback 1.5.34, Commons Lang 3.18.0; test-only AssertJ 3.27.7 and JUnit 4.13.2.

## 1.1.0

Needs the database upgraded to schema 10 (Back up and migrate, or `inv db migrate`). The changes only add tables and columns; the upgrade also turns `spare-for:` tags into "spare for" links.

- Categories decide the item form: show, require or hide each standard field, defaults, groups and help text for your own fields, inherited by sub-categories (Reset to parent, Copy fields from…).
- Optional types inside a category (Printer → Label, Laser, Inkjet), with fields for one type only, a Type column and the `type:` filter.
- Your own condition states (Tools → Categories and Fields → Conditions); "counts as faulty" feeds the Faulty view and the dashboard.
- Add your own categories straight from the item form, the CSV import mapping, Claim Tag or File → New Category…; hide the ones you never use, merge two into one, restore the defaults. Editors can create categories and add fields.
- Your own icons for categories: Add your own… in the icon picker or the new Icons tab (PNG, JPEG, GIF, BMP). They're stored in the database, so every computer sees them; `inv icon` from the command line.
- Linked items: pair a mouse with its dongle, a battery with its device (Item → Link to…, Ctrl/Cmd+K). Linked items are offered when moving, lending or selling, print together, show an "elsewhere" chip when separated, and a scan Link mode links them fast.
- A new sidebar with groups and badges, a location tree with a filter, an Up button and Help → Search Commands (Ctrl/Cmd+Shift+O) for every command and setting.
- Right-click menus everywhere, Copy Special (any field of an item, all fields as text or JSON), cut and paste items onto locations, and app-wide undo for moves, edits and deletes.
- Racks: click an empty U to get a placing panel with the items that fit, drag them in; full-depth items and Copy Front to Rear.
- A proper Settings window: pages, search, a control for every setting with help and validation, Reset, a scanner test, printers with Detect and Test print, and notification channels as cards with Send test.
- Pickers instead of typed asset tags, location codes and category names everywhere, including Open by Tag, rack placing, Location/Category filter chips and the scan bar.
- Sort any table by clicking its header; right-click acts on the clicked row.
- Readable names instead of codes like `in_stock`; a new look with shared components, placeholders in empty fields, designed empty lists, dark-theme fixes and an app icon on every window and installer.
- Full menu bar with Mac Cmd shortcuts, undo and copyable values.
- Layouts hold up at text sizes 11 to 20.
- Fixes: `linked:` accepts short tags like `HL-230`, DYMO prints go through the agent, Open by Tag puts the cursor in its field, the sidebar follows the View menu, and custom fields can be added from Add Item.

## 1.0.0

First release.

- Desktop app (Swing/Nimbus), `inv` CLI and print agent on one MySQL database.
- Items, locations and racks, statuses and loans, labels on DYMO and Zebra, scanning and audits.
- Purchases, warranty, maintenance, stock, notifications, webhooks.
- Notes, attachments, cabling, dashboard, reports, CSV import/export, SMART import, backups.
- Signed self-update for the desktop app, the CLI and print agents.
