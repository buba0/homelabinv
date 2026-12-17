# HomelabInv – Fixes and Improvements

Dec 6, 2026

## 1. How to use this doc

HomelabInv is already built from `SPEC.md` (the Complete Build Spec). This doc lists **4 bugs and 19 improvements** found while using it. Each has an ID (B-01 for bugs, F-01 for features), the problem as seen by the user, the expected behaviour, how to build it, and checks that prove it's done.

### Instructions for Claude Code

1. Save this doc as `FIXES.md` next to `SPEC.md` in the repo.
2. Tell Claude Code: *"Read SPEC.md and FIXES.md. The app exists. Work through FIXES.md batch by batch as in the plan below. For each item: find the existing code, fix it, add or update tests, run the full test suite, and tick its checks. Stop after each batch and show me what changed."*
3. Where an item changes behaviour described in `SPEC.md`, update `SPEC.md` in the same commit, so the spec keeps matching the app.
4. Commit messages start with the item ID: `B-01: route DYMO test prints through the agent`.
5. Schema changes are new Flyway migrations (never edit released ones), expand-only where possible (SPEC U6.2).
6. New items get the next free number and go into the plan table. The order they were reported in doesn't matter.

### Work plan

| Batch | Items | Why this order |
| --- | --- | --- |
| 1. Bugs | B-01 DYMO not found · B-02 Open by Tag focus · B-03 Sidebar out of sync · B-04 Custom fields blocked in Add Item | Things that are broken now |
| 2. Foundation | F-18a design system and shared components · F-05 item and location pickers · F-12 sortable columns · F-16 readable labels | Shared building blocks every later item uses |
| 3. Categories and conditions | F-01 categories with default fields · F-02 types inside a category · F-03 custom condition states | Schema changes, done together |
| 4. Data entry | F-06 new location from Add Item · F-07 autocomplete · F-08 several Add Item windows | Builds on pickers and categories |
| 5. Navigation | F-09 sidebar redesign · F-10 Up button · F-11 menu search | Builds on the B-03 fix |
| 6. Lists and rack | F-13 copy menu · F-14 place items in a rack from a picker · F-15 front and rear | Builds on pickers and sorting |
| 7. Linked items | F-04 · F-20 reassigning printed labels (see LABEL-REASSIGN.md) · F-21 pre-printed labels (see PENDING-LABELS.md) | Needs pickers, labels and the new status dialogs; F-20 after F-04; F-21 after F-20 |
| 7b. Filters | F-22 filters and custom views (see FILTERS.md) | Builds on F-21 pending labels; one engine for every list |
| 8. Settings and polish | F-17 settings screen · F-18b polish pass over every screen · F-19 app icon | Last, so the polish pass covers everything above |

### Definition of done (every item)

- [ ] Works on macOS and Windows (and Linux if it touches files, printing or packaging).
- [ ] No raw codes, JSON, UUIDs or stack traces shown to the user in normal use.
- [ ] Keyboard-only use works (Tab order, Enter, Esc, shortcuts from SPEC M3).
- [ ] Tests added. `./gradlew build` is green.
- [ ] `SPEC.md` updated if behaviour changed.

## 2. Bugs

### B-01 · DYMO LabelManager 280: "Printer not found (hid:auto)"

**Seen**: Tools → Test Print on the DYMO fails with `PrinterException: Printer not found: no DYMO HID device (hid:auto)`. The stack trace shows the **desktop app** opening the USB device itself: `MenuDialogs.testPrint` → `PrintService.test` → `PrintService.deliver` → `PrinterIo.sendDymo` → `Hid4javaTransport.open`.

**Likely causes, check in this order:**

1. **Wrong machine.** If the DYMO is plugged into another computer (the agent's), the desktop can never see it. `PrintService.test` and `deliver` open the device locally instead of queueing a job for that printer's agent (SPEC 6.7).
2. **Device matching too narrow.** `hid:auto` may only accept one product id, or the first HID interface, while the 280 reports a different product id or several interfaces.
3. **Something else holds the device.** DYMO Connect (or the old DYMO Label software) running on the same machine can claim it.
4. **Native library.** hid4java older than 0.8 has no Apple Silicon library, so it sees no devices at all on an M-series Mac.
5. **Printer state.** The 280 only shows up on USB while it's switched on (the USB cable alone doesn't power it up).

**Fix (MUST):**

- **One routing rule** in `PrintService.deliver()`, used by Print, Test Print, batch print and auto-print alike:

| Printer | Machine doing the printing |
| --- | --- |
| `pdf` driver | This machine (save + open the PDF) |
| `zpl` with `tcp://` and no `agent_name` | This machine (socket) |
| `agent_name` empty, or equal to this machine's agent name (setting `agent.name`, default the hostname) | This machine |
| `agent_name` set to another machine | **Queue a `label_jobs` row** for that agent, and show its progress (SPEC 6.7) |

- **Device finder** `DymoDeviceFinder` (replaces the lookup in `Hid4javaTransport.open`):
  - List every HID device from `HidServices.getAttachedHidDevices()`. Log each at DEBUG: vendor id, product id, product name, manufacturer, path, usage page.
  - Match vendor `0x0922` and any product id in a `KNOWN_DYMO_PIDS` table ported from labelle's device list (it lists the LabelManager 280). A DYMO-vendor device with an unknown product id is still tried, with a warning in the log.
  - If a device has several HID interfaces, pick the printer interface the way labelle does.
  - Support three connection forms: `hid:auto`, `hid:0922:<pid>`, and `hid:path:<os device path>` (for two identical printers).
- Upgrade hid4java to the latest 0.8.x (Apple Silicon, Windows ARM, Linux aarch64 libraries included).
- **Useful error instead of a stack trace**, in a `ValueArea` with **Copy details**:

```text
No DYMO LabelManager found on this Mac (studio.local).
Found 6 USB HID devices, none from DYMO (vendor 0922).
Check that:
  • the label maker is switched on and connected with a data USB cable
  • DYMO Connect is not running (it can lock the printer)
  • if the printer is plugged into another computer, set "Agent" for this printer to that computer
[Show USB devices]   [Copy details]   [Close]
```

- **Printers → Detect…** button (Tools → Printers): lists the HID devices this machine can see (vendor, product, name, path). **Use this printer** writes the matching `connection` into the printer row. The same list comes from `inv print devices` and `inv agent doctor`.

**Checks:**

- [ ] With the DYMO on the Mac running the desktop app, Test Print prints the calibration label.
- [ ] With the DYMO on another machine running `inv agent`, Test Print from the Mac queues a job and the agent prints it.
- [ ] With the DYMO switched off, the message above appears (no stack trace), and **Show USB devices** lists what was found.
- [ ] Unit test: `DymoDeviceFinder` picks the right device from a fake list containing a keyboard, a mouse and a DYMO with two interfaces.

### B-02 · Open by Tag doesn't put the cursor in the field

**Seen**: File → Open by Tag or Code opens, but the text field isn't focused, so a barcode scan goes nowhere.

**Fix (MUST):**

- The field gets focus as soon as the dialog appears: `dialog.addWindowListener(new WindowAdapter() { public void windowOpened(WindowEvent e) { field.requestFocusInWindow(); field.selectAll(); } })`. Calling `requestFocusInWindow` before `setVisible` on a modal dialog doesn't work.
- Enter opens the code. The scanner's Enter does the same, so a scan opens the item with no extra key.
- **Scan target fields**: any field that expects a code gets the client property `hlinv.scanTarget = true`. When it has focus, the global scanner listener (SPEC 7.1) leaves the burst in that field and lets the field's Enter action run, instead of treating it as a global scan. Use it in: Open by Tag, Move dialog target, Claim Tag, Link dialog (F-04), the audit window, every picker (F-05).
- Same focus rule for every dialog: the first field that needs input is focused on open.

**Checks:**

- [ ] Mod+O, then a scan: the item opens. No mouse needed.
- [ ] The same in the Move dialog: scan a location code, Enter moves.

### B-03 · Sidebar doesn't follow the View menu

**Seen**: View → Maintenance shows the Maintenance screen, but the sidebar still highlights the previous entry. Clicking that entry then does nothing, because it is already "selected".

**Cause**: the sidebar navigates on `TreeSelectionEvent`, and nothing updates the sidebar when navigation comes from elsewhere (menu, shortcut, Back, links).

**Fix (MUST):**

- `Navigator` is the single source of truth for the current screen. Every way of navigating (sidebar, menu, shortcut, Back/Forward/Up, links, search) calls `navigator.show(route)`.
- `Navigator` fires `routeChanged(route)`. The sidebar listens and selects the matching node with `setSelectionPath`, inside a guard flag so this doesn't trigger navigation again. Routes with no sidebar node (an item screen) select the closest parent entry (Items, or the item's location in the Locations tree).
- The sidebar navigates on **mouse release and Enter** on a node, not on selection change, so clicking the already-selected entry still navigates (for example, back to the Items list from an item screen).
- F-09 redesigns the sidebar later, but keeps this mechanism.

**Checks:**

- [ ] View → Maintenance highlights Maintenance in the sidebar.
- [ ] On an item screen, clicking the highlighted Items entry goes back to the list.
- [ ] Back/Forward move the highlight too.

### B-04 · Custom fields can't be added from Add Item

**Seen**: the Add Item window doesn't let the user add a custom field.

**Fix (MUST):**

- Under the category's fields in Add Item (and Edit Item), a link **+ Add field…** opens the field dialog: label, type, unit, required, default value (F-01), and a choice:
  - **Add to category "Hard drive"** (default): saved as a field definition, so every item in the category gets it. Needs the editor role.
  - **Only this item**: stored on the item alone, in `items.custom` under `_extra` as `{"label": "Firmware date", "type": "date", "value": "2026-03-01"}`. Shown in an "Other fields" group on the item screen. An editor can later promote it to the category with one click.
- The new field appears in the open form at once, without losing anything typed.
- Find out why it's blocked now (likely the old admin-only rule for category fields, or the form not rebuilding) and fix the cause, with a test.

**Checks:**

- [ ] In Add Item for a Hard drive, add the field "Firmware date" (date) to the category. It appears, gets a value, saves. A second new hard drive shows the field too.
- [ ] Add a one-off field to one item only. Other items in the category don't show it.

## 3. Categories, fields, types, conditions

### F-01 · Categories that decide which fields an item has

**Wanted**: create my own categories, choose which fields an item of that category should have (including my own custom fields), and see exactly those fields, with defaults filled in, as soon as I pick the category in Add Item.

SPEC M9 already describes creating categories. This item makes the category the **template for the item form**.

**Category editor** (Tools → Categories and Fields, and the New Category dialog from SPEC M9.2) gets two lists:

1. **Built-in fields**: every standard item field with a three-way choice: **Shown**, **Required** or **Hidden**.

| Built-in field | Example: Network cable | Example: Server |
| --- | --- | --- |
| Manufacturer, Model | Shown | Required |
| Part number | Hidden | Shown |
| Serial number | Hidden | Required |
| Hostname, Primary IP, OS, Firmware | Hidden | Shown |
| Power draw | Hidden | Shown |
| Rack position | Hidden | Shown |
| Interfaces / MACs | Hidden | Shown |
| Quantity + unit | Hidden (Shown for consumables) | Hidden |

Name, category, status, condition and location are always shown.

2. **Custom fields**: the category's own fields (SPEC 2.3) with, for each one:

| Setting | Meaning |
| --- | --- |
| Label, key, type, unit, options | As in SPEC 2.3 |
| Required | Must be filled to save |
| **Default value** | Prefilled in Add Item, e.g. `form_factor = 3.5"`, `interface = SATA` |
| **Group** | A heading the field sits under in the form, e.g. "Storage", "Network", "Power" |
| **Help text** | One line shown under the field |
| **Show in Add Item** | Off = the field only appears on Edit, under "More fields" (for rarely used fields) |
| Show on label / in list | As in SPEC 2.3 |

- Fields can be reordered by dragging, within and between groups.
- A sub-category inherits its parent's built-in field choices and custom fields, and can override each one (shown with an "inherited" marker and a **Reset to parent** button).
- **Copy fields from…** copies another category's whole set (SPEC M9.2).

**In Add Item**:

- Picking a category rebuilds the form at once: built-in fields per the category's choices, then custom fields under their group headings, with defaults filled in (shown in a lighter colour until changed) and required fields marked with •.
- Changing the category in a half-filled form keeps every value whose field exists in both. Values of fields that disappear are kept in memory and come back if the user switches back. On save, a short note lists any values that will be dropped.
- **+ Add field…** (B-04) is available right there.

**Schema** (new migration):

```sql
ALTER TABLE custom_field_defs
  ADD default_value JSON NULL,
  ADD group_name VARCHAR(40) NULL,
  ADD help_text VARCHAR(200) NULL,
  ADD show_on_create BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE categories
  ADD builtin_fields JSON NOT NULL DEFAULT (JSON_OBJECT());  -- {"serial_number": "required", "hostname": "hidden", ...}
```

Missing keys in `builtin_fields` mean "inherit from parent", and at the top level "Shown". The service layer enforces Required for built-in fields as it does for custom ones.

**Checks:**

- [ ] Create category "Network cable" with Serial hidden, Hostname hidden, and custom fields Length (m, required), Type (Cat6 default), Colour. Add Item shows exactly those, with Cat6 prefilled.
- [ ] Switching a half-filled form from Server to Network cable and back restores the server values.
- [ ] A sub-category shows inherited fields, overrides one, and **Reset to parent** restores it.

### F-02 · Optional types inside a category

**Wanted**: inside a category, optionally pick a type. Example: category Printer → type Label, Laser or Inkjet.

- In the category editor, a **Types** list (empty by default, so the feature stays out of the way), plus two checkboxes: **Type required** and **Allow more than one type**.
- In Add Item, a **Type** field appears right after Category, only when the category has types: a combo box for one type, or a list of checkboxes when several are allowed. Editors can type a new name to add it to the category's list.
- **Type-specific fields**: a custom field can be limited to one type, e.g. "Tape width" only for Label printers, "Toner model" only for Laser. The form shows them when that type is picked.
- Types show as a column in the Items table, as a filter (`type:Label`), on labels (`{{ types }}`), in CSV (column `types`, separated by `;`), and in the CLI (`inv add … --item-type Label`).
- Tip in the editor's help text: properties that combine freely (like **Colour**) work better as a yes/no custom field than as a type.

**Schema** (new migration):

```sql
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
  FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE,
  FOREIGN KEY (type_id) REFERENCES category_types(id)
);
ALTER TABLE categories ADD types_required BOOLEAN NOT NULL DEFAULT FALSE,
                       ADD types_multiple BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE custom_field_defs ADD type_id BINARY(16) NULL,
  ADD FOREIGN KEY (type_id) REFERENCES category_types(id) ON DELETE CASCADE;
```

- Deleting a type that items use is refused, with the count. **Merge into…** moves those items to another type.
- Changing an item's category drops its types (they belong to the old category), with the same "values will be dropped" note as F-01.

**Checks:**

- [ ] Printer with types Label, Laser, Inkjet: Add Item shows Type; picking Label shows "Tape width".
- [ ] A category without types shows no Type field at all.
- [ ] `type:Laser` lists only laser printers.

### F-03 · Custom condition states

**Wanted**: add my own condition states, beyond new / like new / good / worn / faulty / for parts.

- Conditions move from a fixed MySQL `ENUM` to a table that users can extend: **Tools → Categories and Fields → Conditions** tab.
- Each condition has: label (e.g. "Refurbished", "Cosmetic damage", "Untested"), colour, order, **counts as faulty** (used by the dashboard, the `cond:faulty` filter and the "Faulty / for parts" saved view), **default for new items**.
- Editors can add and rename. Admins can delete an unused condition, or **merge** one into another (moves every item).
- Statuses stay fixed, because the rules in SPEC 5 depend on them. Only their display names change (F-16).

**Schema** (expand now, contract in a later release, SPEC U6.2):

```sql
CREATE TABLE conditions (
  id BINARY(16) PRIMARY KEY,
  code VARCHAR(40) NOT NULL UNIQUE,
  label VARCHAR(60) NOT NULL,
  color CHAR(7) NOT NULL DEFAULT '#6b7280',
  sort_order INT NOT NULL DEFAULT 0,
  counts_as_faulty BOOLEAN NOT NULL DEFAULT FALSE,
  is_default BOOLEAN NOT NULL DEFAULT FALSE,
  active BOOLEAN NOT NULL DEFAULT TRUE
);
-- seed: new, like_new, good (default), worn, faulty (faulty), for_parts (faulty)
ALTER TABLE items ADD condition_id BINARY(16) NULL, ADD FOREIGN KEY (condition_id) REFERENCES conditions(id);
UPDATE items i JOIN conditions c ON c.code = i.item_condition SET i.condition_id = c.id;
-- loans.condition_out / condition_in get matching *_id columns the same way
```

- Code reads and writes `condition_id` from now on. The old `item_condition` column stays one release for older clients, kept in sync by the service layer when the value is one of the six seeded codes, then is dropped in a contract migration.
- Everywhere a condition appears (form, chips, filters, CSV, labels, loan dialogs), it comes from the table.

**Checks:**

- [ ] Add "Refurbished" (green). It appears in Add Item, on chips, in `cond:` filter suggestions and in CSV.
- [ ] Add "Dead on arrival" with *counts as faulty*: items with it appear in the Faulty saved view and the dashboard faulty count.
- [ ] Existing items keep their conditions after the migration.

## 4. F-04 · Linked items

**Wanted**: link items that belong together, e.g. this USB dongle belongs to this mouse, this battery belongs to this device.

A link ties two items that belong together but don't sit inside each other. Links are separate from parent/child (SPEC 2.1), which means one item is physically **inside** another (a disk in a server). Linked items keep their own locations, so a dongle can stay plugged into a PC in another room.

### 4.1 Link types

Seeded by migration, editable in **Tools → Categories and Fields → Link types** (editors add, admins delete). Each type says how the app treats the pair when one of them moves or changes status.

| Code | Shown as (A → B / B → A) | Direction | Move together | Status together | Examples |
| --- | --- | --- | --- | --- | --- |
| `paired_with` | Paired with / Paired with | both ways | ask (ticked) | ask (ticked) | Mouse ↔ USB dongle, keyboard ↔ receiver, headset ↔ base station |
| `accessory_of` | Accessory of / Accessories | A belongs to B | ask (ticked) | ask (ticked) | Battery → device, charger → laptop, remote → projector, rail kit → server |
| `belongs_with` | Belongs with / Belongs with | both ways | ask (not ticked) | ask (not ticked) | Items of one kit, keys ↔ a rack's lock |
| `spare_for` | Spare for / Spares | A is a spare for B | never | never | Spare PSU → server. Replaces the `spare-for:` tag from SPEC 5.3. |
| `replaces` | Replaces / Replaced by | A replaced B | never | never | RMA replacement → the failed item. Created automatically by the RMA "replaced, new item" outcome (SPEC 5.3). |

- **Direction**: a both-ways type reads the same from either item. A one-way type has a name for each side, so the device shows "Accessories: Battery" and the battery shows "Accessory of: Device".
- **Move together** / **Status together**: `never`, `ask` (a checkbox in the dialog, ticked or not by default), or `always` (done without asking and listed in the result).
- Users can add their own types, e.g. `license_for` or `key_for`.

### 4.2 Rules (MUST)

- A link joins two **different, non-consumable** items. Linking an item to itself, to a consumable, or twice with the same type is refused with a clear message.
- Both-ways pairs are stored once, with `a_item_id` < `b_item_id` (byte order).
- An item can have any number of links of any types (a laptop: charger, dock and sleeve as accessories, plus a spare battery).
- Links are allowed between items in different locations, and between parent/child items.
- Soft-deleting an item soft-deletes its links. Restoring it restores them.
- Every link and unlink writes a history event on **both** items (`action = link` / `unlink`, with the type and the other item's tag).
- Creating and removing links needs the editor role.

### 4.3 Desktop

- **Item screen**: the header shows one chip per link, e.g. **Paired with HL-000231 · USB receiver**. A click opens the other item. A **Links** tab lists them grouped by type: tag, name, status, location, note, with **Link to…**, **Unlink** and **Open** buttons.
- **Link to…** (Item menu, ⌘K / Ctrl+K, and the item context menu): a dialog with the link type (default `paired_with`), the other item (an item picker, F-05, that also takes a scan), and an optional note ("Logitech Unifying receiver").
- **Create linked item…**: the dialog's second button. It opens Add Item with the location copied, then links the new item. The fast way to log a mouse and its dongle together.
- **Separated pairs**: if two items linked by `paired_with` or `accessory_of` are in different locations and neither is `deployed`, both show an amber chip: "Dongle is elsewhere: HOME-OFFICE-DRAWER1". A seeded saved view **Separated pairs** lists them all.
- **Moving**: when a moved item has links whose type moves together, the Move dialog adds "Also move", e.g. ☑ HL-000231 USB receiver (paired with). Cut/paste moves (SPEC M6.3) and scan Move mode offer the same (in scan mode as a toast: **Also move HL-000231**, Enter).
- **Status changes**: lending, selling, disposing or retiring an item lists its linked items with checkboxes, ticked per type. Lending a mouse offers to lend the dongle on the same loan, selling a laptop offers its charger.
- **Printing**: the print dialog gets **Also print linked items**. Templates can use `{{ links.paired_with[0].asset_tag }}`. A built-in **DYMO – pair tag** template (12 mm) prints `HL-000231 ↔ HL-000230` with a small QR, sized for a dongle.
- **Audit**: when an expected item is missing but its paired item was scanned in this audit, the summary says so.

### 4.4 Scan mode: Link

New scan mode **Link** (Scan menu, ⇧⌘9 / Ctrl+Shift+9): pick the link type, scan the first item, then scan the items to link to it. Each scan creates one link and beeps. Esc ends the group. For a box of mice and dongles: scan mouse, scan dongle, Esc, repeat.

### 4.5 Search, CLI, CSV

| Where | Syntax | Meaning |
| --- | --- | --- |
| Filter | `linked:HL-000230` | Items linked to that item, any type |
| Filter | `link:paired_with`, `-link:accessory_of` | Has (or lacks) a link of that type |
| Filter | `separated:true` | Linked pairs in different locations |
| CLI | `inv link HL-230 HL-231 --type paired_with --note "Unifying receiver"` | Create a link |
| CLI | `inv unlink HL-230 HL-231 [--type paired_with]` | Remove it |
| CLI | `inv links HL-230` | List an item's links. `inv show` lists them too. |
| CSV | column `links` = `paired_with:HL-000231;accessory_of:HL-000100` | Import and export. Tags may point to rows in the same file, resolved after all rows are created. |

### 4.6 Schema (new migration)

```sql
CREATE TABLE link_types (
  id BINARY(16) PRIMARY KEY,
  code VARCHAR(40) NOT NULL UNIQUE,
  name_forward VARCHAR(60) NOT NULL,          -- "Accessory of"
  name_reverse VARCHAR(60) NOT NULL,          -- "Accessories"
  symmetric BOOLEAN NOT NULL,
  move_together ENUM('never','ask_on','ask_off','always') NOT NULL DEFAULT 'ask_off',
  status_together ENUM('never','ask_on','ask_off','always') NOT NULL DEFAULT 'ask_off',
  print_together BOOLEAN NOT NULL DEFAULT FALSE,
  sort_order INT NOT NULL DEFAULT 0,
  -- audit cols (SPEC 3)
);
CREATE TABLE item_links (
  id BINARY(16) PRIMARY KEY,
  type_id BINARY(16) NOT NULL,
  a_item_id BINARY(16) NOT NULL,
  b_item_id BINARY(16) NOT NULL,
  note VARCHAR(200) NULL,
  -- audit cols (SPEC 3)
  alive TINYINT GENERATED ALWAYS AS (IF(deleted_at IS NULL, 1, NULL)) STORED,
  UNIQUE KEY uq_link (type_id, a_item_id, b_item_id, alive),
  KEY ix_b (b_item_id),
  FOREIGN KEY (type_id) REFERENCES link_types(id),
  FOREIGN KEY (a_item_id) REFERENCES items(id) ON DELETE CASCADE,
  FOREIGN KEY (b_item_id) REFERENCES items(id) ON DELETE CASCADE
  -- a <> b, a < b for symmetric types, no consumables: checked in Java
);
```

Existing `spare-for:<tag>` tags are converted into `spare_for` links by the migration (Java migration `V<n>__SpareTagsToLinks`), then the tags are removed.

### 4.7 Checks

- [ ] Log a mouse with **Create linked item…** for its dongle: both exist, both show the "Paired with" chip, and history on both shows the link.
- [ ] Move the mouse to another shelf: the Move dialog offers the dongle, ticked. Untick it and move: both show the amber "elsewhere" chip and appear in **Separated pairs**.
- [ ] Link a battery to a device as an accessory. Lend the device: the loan dialog offers the battery, and returning the device offers to return it.
- [ ] Scan Link mode links 5 mouse/dongle pairs in 15 scans.
- [ ] `linked:HL-000230` and `inv links HL-230` show the same items.
- [ ] Linking an item to itself or to a consumable is refused with a clear message.

## 5. Data entry

### F-05 · Pickers instead of typed asset tags and location codes

**Wanted**: anywhere an asset tag or location is needed, a field with a dropdown or a selection window, not a bare text box.

Two shared components replace every plain text field that takes an item or a location. A third does the same for categories.

| Component | Search matches | Each suggestion shows | Browse window (… button or F4) |
| --- | --- | --- | --- |
| `ItemPicker` | asset tag, name, serial, hostname, MAC, model | icon, **tag** + name, second line: location code · status chip | Sortable, filterable items table (category, location, status filters), multi-select where allowed |
| `LocationPicker` | code, name, breadcrumb words | type icon, **code** + name, second line: breadcrumb | The location tree with a filter box, item counts, **New location…** (F-06) |
| `CategoryPicker` | name, parent name | icon, name, parent | The category tree, **New category…** (SPEC M9) |

**Behaviour (MUST):**

- Typing shows up to 8 suggestions after 150 ms, from a background query. ↑/↓ move, Enter picks, Esc closes the list.
- A scan (B-02 scan target) picks the matching item or location directly.
- The picked value shows as a token: `HL-000123 Dell R730 #2` with a small ✕ to clear. The underlying value is the id, never the typed text.
- Leaving the field with text that matches nothing shows a red border and "No item HL-000999". Saving is blocked until it's fixed or cleared.
- Each use can restrict what's offered, with a line saying why something is missing:

| Used in | Restriction |
| --- | --- |
| Item form: Location | Any location |
| Item form: Parent item | Not itself, not its descendants, not consumables |
| Move dialog | Locations. Racks also show free U ranges. |
| Put Into dialog | Items that can hold children (not consumables, not the moved items or their descendants) |
| Link dialog (F-04) | Not itself, not consumables |
| Rack: Place item here (F-14) | Unracked items whose height fits the free space |
| Maintenance log: Parts used | Items and consumables |
| Purchase: "Pick existing items" | Items without a purchase line |
| Connection dialog | Items with interfaces, then that item's free interfaces in a second combo |
| Audit: Start audit | Locations |
| Claim Tag dialog | Location (as in Add Item) |
| Saved view / filter chips | Location and category pickers for `loc:` and `cat:` |

- Claude Code MUST search the codebase for every field that takes an asset tag, location code or category name and replace it. The list above is the minimum. A test helper asserts no dialog contains a plain `JTextField` whose name ends in `Tag`, `Code` or `Location`.

**Checks:**

- [ ] In the Move dialog, typing "rack" lists the racks with their free U. Picking one works without typing a code.
- [ ] The parent picker never offers the item itself or its children.
- [ ] A scanned code picks the right item in every picker.

### F-06 · New location from Add Item

**Wanted**: create a location from inside the Add Item window.

- The `LocationPicker` list always ends with **+ New location…**. The browse window has a **New location…** button too. Typing a name that matches nothing offers **Create location "Shelf 3"…**.
- The compact **New Location** dialog: name (prefilled from what was typed), parent (`LocationPicker`, prefilled with the location selected in the browse tree, else the last used one), type (suggested from the parent: under a room → shelf, under a rack or shelf → container), short code (suggested, editable, SPEC 4.2), rack units if the type is rack.
- **Save** creates it and puts it straight into the item's location field. The rest of the Add Item form is untouched.
- Allowed parent types follow SPEC 4.1. The dialog only offers valid types.
- Works the same from the Move dialog, Claim Tag, quick add and the rack placing picker.

**Checks:**

- [ ] In Add Item, type "Shelf 3" in Location, pick **Create location "Shelf 3"…**, choose parent Rack A, save: the item form now shows HOME-LAB-RACKA-SH3 and nothing else changed.

### F-07 · Autocomplete while typing

**Wanted**: when typing something entered before (e.g. a manufacturer), show a list as I type, and let me press Tab to accept the suggestion.

**Fields with suggestions:**

| Field | Suggestions from |
| --- | --- |
| Manufacturer, Vendor | Their tables |
| Model | Distinct models, narrowed to the chosen manufacturer |
| Part number | Distinct part numbers, narrowed to the chosen model |
| OS, Firmware, Slot | Distinct values used before |
| Custom text fields | Distinct values of that field within the category (`JSON_UNQUOTE(custom->'$.key')`) |
| Tags | The tags table |
| Borrower (loans) | Past borrowers |

**Behaviour (MUST):**

- After the first character (150 ms pause), a list under the field shows up to 8 matches: values starting with the text first, then values containing it, most used first. The matching part is bold.
- **Inline completion**: the rest of the best match appears after the caret, selected. Typing on replaces it.
- **Tab** accepts the suggestion **and** moves to the next field. **→** at the end accepts and stays. **Enter** accepts the highlighted list entry. **Esc** closes the list and keeps only what was typed. Backspace removes the inline part.
- Accepting uses the stored spelling (typing "dell" gives "Dell").
- New values are allowed. A new manufacturer or vendor shows a small "new" marker and is created on save.
- **Technical note**: Swing's focus manager takes Tab before a field's key listener sees it. The completion field calls `setFocusTraversalKeysEnabled(false)` and handles Tab and Shift+Tab itself: accept the completion, then `transferFocus()` / `transferFocusBackward()`.
- Queries run in the background, are cached for the session, and use indexes (add `KEY ix_model (model)`, `KEY ix_part (part_number)` on `items` if missing).
- One shared component, `CompletionField`, used by the Add/Edit Item form, quick add, purchases and loans.

**Checks:**

- [ ] Typing "del" in Manufacturer shows Dell first with "l" completed inline. Tab fills "Dell" and moves to Model.
- [ ] Model then suggests only Dell models.
- [ ] Esc keeps exactly what was typed.

### F-08 · Several Add Item windows at once

**Wanted**: open two or more Add Item windows at the same time.

- Add Item (and Edit Item) opens in its **own non-modal window**, so the main window and other Add Item windows stay usable. On the Mac each is a `JFrame` with its own menu bar (SPEC M4.2). On Windows/Linux it's a modeless `JDialog` owned by the main window.
- **Mod+N** always opens a new window, even when others are open. Windows are titled "New item 1", "New item 2"… (then the item's name once typed), and cascade 24 px from the last one.
- Each window has its own form state and saves in the background. Saving one never touches another.
- The **Window** menu (SPEC M3.8) lists them. **Mod+W** closes the front one, asking first if it has unsaved changes. Quitting asks once for all unsaved windows.
- Scans go to the focused window.
- Three save buttons:
  - **Save** (Mod+S): save and close.
  - **Save & New** (Mod+Shift+Enter): save, then clear the form for the next item, keeping category, type, location and purchase.
  - **Save & Duplicate** (Mod+D): save, then keep everything except the unique fields (asset tag, serial, MACs, hostname). For logging 8 identical disks quickly.
- Opening Edit for an item that already has an edit window brings that window forward instead of opening a second one.

**Checks:**

- [ ] Open 3 Add Item windows, fill them in any order, save each: 3 items, no data mixed up.
- [ ] Closing a window with unsaved changes asks first.
- [ ] **Save & Duplicate** 4 times gives 5 disks with the same model and different serials.

## 6. Navigation

### F-09 · Sidebar redesign

**Wanted**: the sidebar is very unintuitive.

The new sidebar splits **where you can go** (screens) from **what you have** (the location tree), uses clear groups, and always shows where you are (B-03).

**Layout, top to bottom:**

| Part | Content |
| --- | --- |
| Navigation (fixed height) | **Dashboard** · group INVENTORY: **Items** (count), **Locations** · group WORK: **Maintenance** (red badge: overdue), **Loans** (badge: overdue), **Stock** (badge: low), **Purchases** · group LABELS: **Labels and Printing** (badge: failed jobs) · group INSIGHTS: **Activity**, **Reports** · group SAVED VIEWS: pinned views, then **Manage…** |
| Location tree (fills the rest, own scroll) | Header "Locations" with a filter field ("Filter locations…") and a **+** (new location, F-06). Sites → rooms → racks → shelves → bins, each with a type icon and item count. |

**Look and behaviour (MUST):**

- Navigation entries are a custom component (`SidebarNav`), not a `JTree`: no expand handles or tree lines. Each row is 28 px tall: 16 px icon, label, optional badge pill on the right.
- Group headers are small (11 pt, grey, uppercase, letter-spaced) and collapsible with a chevron. Collapsed state is remembered.
- The current screen's row has a rounded accent background. Hover shows a light highlight. Badges show only when the count is above 0.
- One click navigates (B-03). ↑/↓ and Enter work when the sidebar has focus. Mod+1–9 follow the order of the entries.
- The location tree opens one level at a time and remembers what was expanded. When an item screen is open, its location is **revealed** (parents expanded, row lightly marked) without stealing focus. Right-click gives the location menu (SPEC M7.4). Items can be dropped onto nodes to move them (SPEC M6.3).
- The filter field narrows the tree to matching locations and their parents, highlighting the matched text.
- Width 240 px by default, resizable from 180 to 400 px, remembered. **Mod+B** switches between the full sidebar and a 48 px **icon rail** (icons only, tooltips with the names, badges as dots).
- Badges refresh every 60 s and right after a change that affects them.

**Checks:**

- [ ] A new user can say what each sidebar entry does without opening it (ask someone).
- [ ] Opening an item reveals its location in the tree. The highlighted nav entry stays Items.
- [ ] The icon rail works with Mod+B and keeps badges visible.

### F-10 · Up button

**Wanted**: besides Back and Forward, an **Up** button: when I'm inside a rack, Up goes to the room or closet that contains it.

- A ↑ button right after Back and Forward in the toolbar. The tooltip names the target: "Up to Basement (⌘↑)".
- Where Up goes:

| You are on | Up goes to |
| --- | --- |
| An item inside another item (a disk in a server) | The parent item |
| An item with no parent | Its location, with the item highlighted in the list (or rack view) |
| A location | Its parent location (rack → room, shelf → rack, room → site) |
| A site | The Locations overview |
| Locations overview, Dashboard, lists | Disabled |

- Shortcut: **⌘↑** on the Mac (the Finder convention), **Alt+Up** on Windows/Linux (the Explorer convention). When a text field has focus, ⌘↑ keeps its text meaning (start of text, SPEC M5.1), and Up then works from the button or the menu.
- **View → Up** menu item with the same shortcut (add to SPEC M3.4).
- Item and location screens show a **breadcrumb** under the title (`Home › Lab › Rack A › Dell R730 #2`). Every part is clickable.
- Up goes into Back/Forward history like any other navigation.

**Checks:**

- [ ] From a disk inside a server in Rack A: Up → server, Up → Rack A (server highlighted), Up → Basement, Up → Home, Up → Locations.
- [ ] Back returns step by step.

### F-11 · Search the menus (Help → Search)

**Wanted**: a search option in the Help menu for finding commands.

- **Help → Search Commands…** (⇧⌘O / Ctrl+Shift+O) opens a command palette: a floating window with a search field and a live list.
- The list covers every action in the registry (SPEC M8.1), every screen, every saved view and every Settings page (F-17). Each row: name, where it lives ("Item › Move…", "Settings › Printers"), and its shortcut.
- Matching is forgiving: word starts and letters in order ("chst" finds Change Status), plus synonyms (delete/remove, settings/preferences/options, print/label, lend/loan, find/search).
- Actions that can't run right now show greyed out with the reason ("Select an item first").
- Enter runs the highlighted entry in the current context (the selected item stays selected). Recently used entries come first when the field is empty.
- **On the Mac**, with the screen menu bar on, macOS also adds its own Search field to the Help menu that finds menu items. Check that it works with the borrowed menu bar UI (SPEC M4.2). The palette works either way.
- **On Windows/Linux**, the first entry of the Help menu is an embedded search field. Typing there opens the palette with the text filled in.

**Checks:**

- [ ] Typing "move" lists Item › Move… and Scan › Move Mode with their shortcuts. Enter runs Move for the selected item.
- [ ] Typing "printer" lists Settings › Printers and Tools › Test Print.

### F-12 · Sort by clicking any column header

**Wanted**: in a location's item list, and anywhere else with columns, click a column header to sort by it.

- **Every** table sorts by header click: ascending → descending → original order, with an arrow in the header. Shift+click adds a second sort column.
- The main Items screen keeps sorting in SQL (paged, SPEC 10.3). Every other table (a location's items, purchases, history, loans, maintenance, print queue, audit lists, links, notes) uses a `TableRowSorter`, installed by default in the shared `HTable` (SPEC M5.6).
- Columns sort by meaning, not by text:

| Column kind | Order |
| --- | --- |
| Numbers, money, watts, quantities | Numeric |
| Sizes (`8 TB`, `960 GB`) | By bytes |
| Dates | Chronological |
| Names, models | Natural order ("Disk 2" before "Disk 10"), case-insensitive, Polish letters in Polish order (`Collator` for `pl`) |
| Status | Lifecycle order (SPEC 5.1) |
| Condition | The condition's order (F-03) |
| Empty values | Always last |

- Each table's sort is remembered in `ui-state.json`.
- The selection survives sorting. All actions convert view rows to model rows (`convertRowIndexToModel`), because mixing the two is the classic bug that makes an action hit the wrong item. A test sorts a table, selects a row and checks that Edit opens that row's item.

**Checks:**

- [ ] On a shelf's location screen, clicking Name, Status, then Purchase price sorts correctly each time.
- [ ] After sorting by price, right-click → Edit opens the clicked item, not the one that used to be on that row.

## 7. Lists and rack view

### F-13 · Right-click → Copy, with a choice of what to copy

**Wanted**: when viewing items, right-click opens a menu where I choose what to copy: one particular thing, or everything.

In every item list (Items screen, a location's items, the rack view, the Links tab, search results), the context menu (SPEC M7.3) gets a **Copy ▸** submenu:

| Part of the submenu | Entries |
| --- | --- |
| Top | **Copy "CN0X1234"**: the value of the cell that was right-clicked |
| Fields | One entry per field of the item, **including fields not shown as columns**, each with its value as a preview: Asset tag — HL-000123 · Name · Serial number · Model · Manufacturer · Part number · Hostname · IP · MAC addresses ▸ (one per interface) · Location code · Location path · Status · Condition · Category and type · Purchase date · Price · Warranty end · then the category's custom fields. Empty fields are shown disabled with "(empty)". |
| Everything | **All fields as text** (`Field: value`, one per line, good for a ticket or chat) · **All fields as JSON** · **Row as tab-separated** |
| Lists | **Selected rows with header** (when several are selected) · **All rows in this list** |

- With **several rows selected**, a field entry copies that field for every selected row, one per line. Example: select 8 disks → Copy ▸ Serial number gives 8 serials.
- Values copy as displayed (readable status names, F-16; formatted sizes and dates), except JSON, which uses raw values and codes.
- The same submenu appears on the item screen's header (right-click the title).
- Built on SPEC M6.1 (`ItemTransferHandler`), so the clipboard formats (text + HTML table) stay the same.

**Checks:**

- [ ] Right-click a row → Copy ▸ Serial number puts just the serial on the clipboard.
- [ ] Select 5 rows → Copy ▸ Asset tag gives 5 lines.
- [ ] **All fields as text** pastes into a note as readable lines with every filled field.

### F-14 · Place items in a rack by picking, not typing

**Wanted**: when adding items in rack view, show what's in the rack and let me pick from a visual list instead of typing the asset number.

Clicking an empty U (or **Place item here…**) opens a **placing panel** docked on the right of the rack view, instead of a dialog asking for a tag:

| Panel part | Content |
| --- | --- |
| Title | "Place at U12, front" (follows the U last clicked) |
| Filters | Search field (name, tag, model) · chips: **In this room** (default), **In stock**, **Any location** · category filter |
| Item cards | Photo or category icon, name, tag, **height in U**, depth (front, rear or full), status. Items that don't fit the free space are greyed with the reason ("Needs 2U, 1U free here"). |
| Bottom | **Unracked in this rack** (items already in the rack's location without a U), **New item here…** (opens Add Item with location = this rack, U and face filled in), **Done** |

- **Drag** a card onto the rack drawing: a ghost shows the item's U span, snapping to whole Us, green where it fits and red where it would overlap (SPEC 4.3). Drop to place.
- **Double-click** a card to place it at the U in the title.
- Select several cards (Mod/Shift+click) and drop them to stack them upward from that U, as far as they fit. Any that don't fit stay in the list with the reason.
- The panel stays open, so a whole rack can be filled in one go. Each placement can be undone (SPEC M6.4).
- The rack drawing also shows **items already placed** with their names, so the user sees the rack's contents while choosing.
- **Height**: uses the item's own height when set, else the category's `rack_units` default, else 1U. The item form gets a **Height (U)** field for rack-mountable categories (part of the Rack position built-in field, F-01).

**Checks:**

- [ ] Click U20 on an empty rack: the panel lists unracked items in the room. Drag a 2U server to U20: it lands at U20–U21.
- [ ] A 2U item over a 1U gap shows red and can't be dropped.
- [ ] Place 4 switches with a multi-select drop.

### F-15 · Front and rear: copy from one side to the other

**Wanted**: a button to copy things from the front of the rack to the back as well.

- Each racked item has a **depth**: Front, Rear or **Full depth** (both sides, the existing `rack_face = 'both'`). It's set in the item form and from the rack view's context menu: **Mount at front / at rear / full depth**.
- The rack view toolbar gets **Copy Front to Rear…** (and **Copy Rear to Front…**). The dialog lists the front items with checkboxes and two choices:
  - **Same item, full depth** (default): the selected items become full-depth, so they show on both faces. For servers, UPSes and anything that runs front to back.
  - **New matching items on the rear**: creates new items with new tags on the rear face at the same U (copying name, category, type, model and height). For things that really exist twice, like blanking panels or cable managers on both sides.
- Items whose rear position is taken are listed in the dialog with the item in the way, and are skipped.
- In the drawing, full-depth items appear on the rear face hatched lightly, with the tooltip "Full depth, mounted from the front".

**Checks:**

- [ ] Copy Front to Rear with "full depth" on 3 servers: they appear on the rear face, and the rear U overlap rule now counts them.
- [ ] "New matching items" on 2 blanking panels creates 2 new items on the rear with new tags.
- [ ] A rear position already in use is reported and skipped.

## 8. Look and feel

### F-16 · Readable names instead of codes like "in\_stock"

**Wanted**: status labels should look professional, not like `in_stock`.

- No code is ever shown to the user. Every enum-like value goes through `Labels.of(value)`, backed by `messages.properties`. A `messages_pl.properties` file can be added later for Polish without code changes.
- Status names:

| Code | Shown as | Code | Shown as |
| --- | --- | --- | --- |
| `ordered` | Ordered | `in_repair` | In repair |
| `received` | Received | `rma` | Sent for RMA |
| `testing` | Testing | `lent_out` | Lent out |
| `in_stock` | In stock | `retired` | Retired |
| `spare` | Spare | `for_sale` | For sale |
| `deployed` | In use | `sold` | Sold |
|  |  | `disposed` | Disposed |
|  |  | `lost` | Lost |

- The same applies to every other code: location types ("Rack", "Shelf"), history actions (`status_change` → "Status changed"), maintenance actions, warranty types, interface kinds, link types, vendor kinds, roles, field types, print job states, agent update states, notification kinds, sources ("Desktop on studio.local").
- **Status chips** get a calmer style: a small coloured dot + the name, on a light tint of the status colour, darker text, rounded corners, 11.5 pt. No fully saturated fills.
- The CLI's human output uses the same names. `--json` keeps the codes.
- Filters accept both: `status:in_stock` and `status:"in stock"`.
- A test fails the build if any enum value has no entry in `messages.properties`.

**Checks:**

- [ ] No screen, chip, menu, tooltip or report shows a value with an underscore.

### F-17 · A proper Settings screen

**Wanted**: settings should look professional, not show raw JSON.

**Layout**: a Settings window with a page list on the left, a form on the right, and a search field at the top that filters fields across all pages (the same index feeds F-11).

| Page | Contents |
| --- | --- |
| General | Currency (searchable combo), display time zone (combo), asset tag prefix and digits with a live example ("Next tag: HL-000124") |
| Appearance | Theme (two preview tiles), text size (slider with sample text), UI scale |
| Scanning | Burst speed and minimum length (spinners with units), sounds, and a **Test your scanner** box that shows whether a scan was detected and what was read |
| Labels and printing | Default printer per family, auto-print, links to Printers and Label templates |
| Printers | Printer table with **Detect…** (B-01) and **Test print** per row |
| Notifications | Each channel as a card: on/off switch, its fields, **Send test**. Then the event × channel matrix as a checkbox grid with readable names. |
| Updates | Channel, auto-download, agent mode, agent window (two time pickers), delay, repository, token (masked, with Show) |
| Data and backups | Trash and print-job retention (days), backup folder, **Back up now** |
| Categories, fields, conditions, link types | A link to Tools → Categories and Fields |
| Users and roles | Admin only |
| Sign-in | Auth table mapping (SPEC 14.1), auto-create, default role. Admin only. |
| Database | Host, database, MySQL version, schema version, latency (read-only), **Migrate…** (admin) |
| This computer | Settings stored on this machine only: agent name, UI scale, config file location (**Show in Finder/Explorer**) |

**Every field (MUST):**

- A control that fits the type: switch for on/off, spinner with its unit, combo for choices, time picker, colour swatch, masked password field with Show.
- A label and one line of help text under it ("How long deleted items stay recoverable").
- Validation as you type, with the message under the field.
- A small **Reset** link next to any value changed from its default.
- Footer: **Discard changes** and **Save** (Mod+S), enabled only when something changed. Closing with unsaved changes asks first.
- Pages a role can't change are read-only with a note ("Only admins can change sign-in settings").
- **Advanced**: admins can tick **Show all settings as a table** at the bottom of the page list. It shows key, readable value and description, with editing that validates the JSON. It is never the default view.

**Checks:**

- [ ] Every setting from SPEC 14.6 and U8.1 has a field on some page. None needs JSON to change.
- [ ] Searching "retention" finds both retention fields.

### F-18 · Overall polish

**Wanted**: the whole interface feels rushed, unfinished and rudimentary. Make it professional and focus on details.

This is done in two steps: **F-18a** builds a small design system and shared components (batch 2), and **F-18b** goes over every screen with it (batch 8).

#### F-18a · Design system

| Area | Rule |
| --- | --- |
| Spacing | 4 / 8 / 12 / 16 / 24 / 32 px only. Window and dialog edges 16. Between form rows 8. Between sections 24. Helpers in `Ui.java` produce the MigLayout constraints, so no screen invents its own numbers. |
| Text | Screen title 20 pt semibold · section heading 15 pt bold · body 13 pt · secondary 12 pt grey · monospace (DejaVu Sans Mono) for tags, serials, IPs, MACs. All sizes scale with the text-size setting. |
| Colour | Named tokens for accent, success, warning, danger, muted text, surface, border, each with a light and a dark value. Code never uses raw colours. |
| Icons | One SVG icon set (e.g. Tabler, MIT licence) drawn with JSVG (`com.github.weisj:jsvg`), so icons are sharp on Retina and at any UI scale. Sizes 16 / 20 / 24. |
| Buttons | One primary (filled accent) button per view. Destructive buttons red and set apart. Platform order via a `ButtonBar` helper (Mac: Cancel left of the default button; Windows: OK, Cancel). Enter = default, Esc = cancel. |
| Words | Menus in Title Case, everything else in sentence case. "…" only when more input follows. No technical words (UUID, enum, null, JSON) in normal screens. Error messages say what happened and what to do. |
| Feedback | Every action confirms itself: a toast at the bottom right for 4 s ("Moved 3 items to Rack A · Undo"). Anything over 300 ms shows progress. Buttons are disabled while their action runs. |

**Shared components** (in `desktop/.../ui/`): `ScreenHeader` (title, breadcrumb, primary and secondary actions, overflow menu) · `Card` · `SectionHeader` · `FormBuilder` (label column right-aligned, required marker, help text, inline errors) · `EmptyState` (icon, one-line title, one sentence, primary action, e.g. "No items here yet · Add item") · `LoadingState` · `InlineMessage` (info, warning, error bars) · `Toast` · `Chip` · `Badge` · `HTable` defaults (28 px rows, subtle zebra striping, hover highlight, numbers right-aligned, truncated cells end in "…" with the full text as tooltip, an empty state when there are no rows).

**Windows and dialogs**: sensible minimum sizes, sizes and positions remembered, dialogs centred on their parent, never larger than the screen. App icon in every needed format (`.icns`, `.ico`, PNG set).

**Accessibility**: visible focus ring, text contrast at least 4.5:1 in both themes, an accessible name and tooltip on every icon-only button.

#### F-18b · Polish pass over every screen

For each screen below, Claude Code applies F-18a, and checks the list after it:

Dashboard · Items · Item screen (all tabs) · Add/Edit Item · quick add · Location screen · rack view and placing panel · Purchases · Maintenance · Loans · Stock · Labels (templates editor, printers, queue, tag pool) · Activity · Reports · Settings · Categories and Fields · connect wizard and login · About · error dialog · audit window · print dialog · command palette · update dialog.

- [ ] Uses the shared components and spacing. Nothing hand-placed with absolute positions.
- [ ] Has designed empty, loading and error states.
- [ ] Shows no codes, JSON, ids or stack traces.
- [ ] Works with the keyboard alone. Tab order follows reading order.
- [ ] Looks right in light and dark themes, at text size 11 and 20, on the Mac and on Windows.
- [ ] Screenshots before and after are saved in `docs/screenshots/<screen>-{before,after}-{light,dark}.png` for review.

**Done when** the user has reviewed the after-screenshots and signed off each screen.

### F-19 · App icon

**Wanted**: the app needs its own icon. Today the Dock, taskbar, window title bars, installers and About dialog show the generic Java icon.

**Design brief:**

- A simple, original symbol that reads at 16 px: a small server rack (three stacked units) with an asset-tag shape or a QR corner, white on a rounded square in the app's accent colour (`#2563eb`).
- Flat, two colours, no text, no photo-realism. It must stay recognisable in the macOS Dock, the Windows taskbar, a Linux menu, and as a 16 px window icon.
- Master file: `packaging/icons/homelabinv.svg`, drawn on a 1024 × 1024 grid. The macOS version follows Apple's icon grid (rounded square with transparent margin). Windows and Linux use the same artwork without the margin.
- Light and dark variants (MAY): macOS can show dark and tinted icon variants. A dark variant with a darker background can be added later.

**Files generated from the SVG** (Gradle task `generateIcons`, rendering with JSVG, part of the build):

| Target | Format | Sizes |
| --- | --- | --- |
| macOS app (jpackage `--icon`) | `HomelabInv.icns`, built with `iconutil -c icns HomelabInv.iconset` on the macOS CI runner | 16, 32, 128, 256, 512, each also @2x (up to 1024) |
| Windows app and shortcuts | `homelabinv.ico` (multi-size, written by the build) | 16, 20, 24, 32, 40, 48, 64, 256 |
| Linux | PNGs, installed by `install.sh` into `~/.local/share/icons/hicolor/<size>x<size>/apps/homelabinv.png`. The `.desktop` file uses `Icon=homelabinv`. | 16, 24, 32, 48, 64, 128, 256, 512 |
| Inside the app | PNGs in `desktop/src/main/resources/icons/app/` | 16, 20, 24, 32, 40, 48, 64, 128, 256 |

**Wiring it in (MUST):**

- Every window (main window, Add Item windows, audit, viewers, dialogs that have their own taskbar entry) calls `setIconImages(AppIcon.images())` with all the in-app sizes, so each OS picks the sharpest one.
- `Taskbar.getTaskbar().setIconImage(AppIcon.large())` when supported, so the Dock shows the right icon even when started with `java -jar` during development.
- jpackage uses the `.icns` / `.ico` / 512 px PNG for the app bundle, `.exe`, installers and Start Menu shortcut.
- The About dialog, the connect wizard and the login dialog show the 128 px icon.
- The update dialog (SPEC U4.1) and notifications (desktop tray, SPEC 13.1) use it too.

**Checks:**

- [ ] macOS: the Dock, the app switcher (⌘Tab), Finder and the About dialog show the new icon, sharp on a Retina screen.
- [ ] Windows: the taskbar, Alt+Tab, the Start Menu shortcut and window title bars show it, sharp at 100% and 150% scaling.
- [ ] Linux: the menu entry and window title bar show it.
- [ ] The 16 px version is still recognisable next to other app icons.

## 9. Open questions

Answers change details of the items above, not whether they're done.

- [ ] **B-01**: Is the DYMO plugged into the Mac that runs the app, or into another computer (with `inv agent`)? Is DYMO Connect installed on that machine? What does Tools → Printers show in the DYMO's **Agent** field?
- [ ] **F-15**: "Copy front to back": is the usual case one item that is full depth (the default here), or separate items on each side?
- [ ] **F-02**: For printers, should "Colour" be a type next to Label / Laser / Inkjet, or a yes/no field (suggested, because a laser printer can also be colour)?
- [ ] **F-09 / F-18**: Screenshots of the current sidebar and of the screens that feel most unfinished would help aim the polish pass. Drop them in `docs/screenshots/current/`.

## Inbox

New bugs and requests go here first, with the next free ID (B-05, F-20, …), then move into a section and the plan table.
