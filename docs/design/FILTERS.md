# HomelabInv – Filters and Custom Views

Dec 12, 2026

## 1. Overview

Today Items can be filtered by location and category only. This doc makes **every field filterable** in the GUI, lets you **build your own filters** (any mix of conditions with AND / OR), and **save them** as views in the sidebar. The same filter engine is used by the CLI, exports, reports and the other list screens. File name in the repo: `FILTERS.md`. FIXES item **F-22**.

### 1.1 What you get

- **Quick filters**: chips above every list, one click to add (Status, Condition, Category, Location, Has label, Warranty…).
- **Filter on anything**: every built-in field, every custom field, linked items, labels, notes, photos, dates, money, rack position, history.
- **Custom filter builder**: nested AND / OR / NOT groups, like "Network gear in Rack A OR Rack B, AND warranty ends in the next 90 days, AND NOT retired".
- **Saved filters**: name it, pin it to the sidebar with a live count, share it with other users, give it a shortcut, set it as the default view.
- **Type it**: a text filter syntax in the search box (`status:in-use warranty<90d`) that the CLI accepts too.

### 1.2 How it fits earlier docs (MUST stay consistent)

| Earlier doc | How filters work with it |
| --- | --- |
| SPEC (Items list, saved views, search 10.1) | Replaces the old location/category filter and "saved views". Old saved views are migrated (8.5). Global search stays separate (it searches everything); filters narrow one list. |
| FIXES F-01 (categories with fields), category types | Custom fields appear as filter fields, typed by their field type. Category type is a field. |
| FIXES condition states, readable status labels | Status and Condition filters show the readable labels, never raw enum values |
| FIXES F-09 sidebar redesign | Saved filters get a **Views** group in the sidebar (5.3) |
| FIXES F-12 sortable columns | Sort is saved with a view. Sorting and filtering use the same field list and the same allow-list (8.3). |
| FIXES F-05 pickers, F-07 autocomplete | Value inputs in filters use the same pickers (location tree, category, user) and autocomplete (manufacturer, model) |
| FIXES F-04 / LINKING | "Linked to", "Has links", "Link type" filters |
| LABEL-REASSIGN | Label state (none / printed / outdated), code history ("had code X") filters |
| PENDING-LABELS | Pending labels are **never** items, so no Items filter shows them. The Pending Labels screen uses the same filter bar with its own fields (7.1). |
| Part C menus and shortcuts | New menu items and shortcuts in 2.5; checked against the existing shortcut table, no clashes |
| RELEASE-PREP | All UI text in resource bundles (English + Polish). Field names in filter syntax are English and stable in both languages (6.1). Sort/filter SQL from an allow-list only (its 5.4). |

### 1.3 Not in scope

- Full-text search across notes' history and attachments' contents (OCR, PDF text). Notes' current text is searchable.
- Filters that run code or formulas ("price × quantity > 500"). Computed fields listed in 3.9 are the only computed ones.

## 2. The filter bar

### 2.1 Layout

A bar between the screen header and the table, on Items and every other list (section 7):

```
[🔍 Filter items…  status:in-use                ] [Views ▾] [Save] [Clear]
[Status: In use ✕] [Location: Rack A (+ inside) ✕] [Warranty: ends in < 90 days ✕] [+ Add filter]
[Category] [Condition] [Has label] [Checked out] [Linked] [… More]     ← quick chips
128 of 1 204 items · sorted by Name ↑
```

- **Row 1**: the text filter field (section 6), the **Views** menu (5.1), **Save** (Mod+Shift+S on the list, 5.2), **Clear** (removes all conditions).
- **Row 2**: active conditions as **chips**. Click a chip to edit it in a small popup. ✕ removes it. Drag a chip to reorder (no meaning, just tidiness).
- **Row 3**: **quick chips**: the most used fields, one click to add. Configurable (2.4).
- **Row 4**: result count ("128 of 1 204 items") and current sort. The count updates as you type (debounced 250 ms).
- When the filter isn't a simple AND of chips (it has OR or NOT groups), row 2 shows one chip "Custom filter (5 conditions)" with **Edit…** that opens the builder (section 4).

### 2.2 Adding a condition

**+ Add filter** (or Mod+Shift+J, 2.5) opens a searchable field list grouped as in section 3 (Basics, Place, Status, Dates, Money, Labels, Links, Custom fields, History). Typing "warr" narrows it to Warranty end / Warranty provider. Pick a field → a popup with:

- **Operator** combo (only those valid for the field type, 3.1), default the most common one.
- **Value** input matching the type: picker for locations/categories/users (F-05), multi-select checklist for status/condition (with counts next to each value), date picker or relative date ("in the next 30 days"), number with unit, text with autocomplete (F-07).
- **Apply** (Enter) · **Cancel** (Esc).

### 2.3 Filter from the table

- **Right-click a cell** → "Show only Cisco" · "Hide Cisco" · "Filter by Manufacturer…". Works for every column, including custom fields.
- **Right-click a column header** → "Filter by this column…", "Sort ascending / descending" (F-12), "Hide column".
- **Location tree / sidebar**: clicking a location still filters Items by it (as today), now as a normal chip "Location: Rack A (+ inside)" that can be edited or removed.
- **Dashboard cards** ("7 warranties ending soon") open Items with the matching filter as chips.

### 2.4 Quick chips

- Default set: Category, Status, Condition, Location, Has label, Checked out, Warranty ends.
- **… More** lists all fields. Right-click a quick chip → Remove from quick chips. In the field list, ★ pins a field as a quick chip.
- Per user, per screen. Stored in user settings (8.4).

### 2.5 Keyboard and menus

Checked against the Part C shortcut table. Mod = ⌘ on Mac, Ctrl elsewhere. Never AltGr combos.

| Action | Shortcut | Menu |
| --- | --- | --- |
| Focus the filter field | Mod+Shift+F (was Edit → Filter This List; Mod+Shift+L is Item → Lend) | View → Filter → Find in List |
| Add filter | Mod+Shift+J | View → Filter → Add Filter… |
| Open the builder | Mac ⌥⌘F · Windows/Linux Ctrl+Shift+B (Ctrl+Alt is AltGr on Polish layouts) | View → Filter → Edit Custom Filter… |
| Clear filters | Mod+Shift+Backspace | View → Filter → Clear Filters |
| Save as view | Mod+Shift+S (enabled while Items is showing; the app has no Save As) | View → Filter → Save as View… |
| Views 1–9 (the shortcut each pinned view was given) | Alt+1–9 (Mac ⌥⌘1–9; Mod+1–9 are the screens and Ctrl+Alt is AltGr) | View → Views → … |

In the builder window only: Duplicate Mod+D, move the focused condition or group up / down within its group Mod+↑ / Mod+↓, Undo Mod+Z, Redo Mod+Shift+Z (Ctrl+Y), keep and close Mod+Enter, Esc closes without changes (asks when something changed).

If any of these is already taken in the real app, Claude Code picks a free one and updates this table (not the other way round).

- In the filter field: Enter applies, Esc clears the typed text (not the chips), ↓ opens suggestions (6.4).
- Chips are focusable: Tab to them, Enter edits, Backspace/Delete removes.

## 3. What you can filter on

**Rule: every column the Items table can show is filterable, and every filterable field can be a column.** Claude Code builds both from one field registry (8.2), so a new field never appears in one and not the other. The lists below are the minimum. Anything else that exists in the real schema (check the repo) is added the same way.

### 3.1 Field types and their operators

| Type | Operators | Value input |
| --- | --- | --- |
| Text | contains · doesn't contain · is · is not · starts with · ends with · matches pattern (`*` and `?` wildcards, not regex) · is empty · is not empty | text with autocomplete. Case- and accent-insensitive (`ł` = `l` optional, 8.3) |
| Number | = · ≠ · < · ≤ · > · ≥ · between · is empty · is not empty | number, with the field's unit (W, U, GB, …) |
| Money | same as Number | amount + currency (if more than one currency is in use: "in PLN only" or any) |
| Date / date-time | is · before · after · between · **in the last N days/weeks/months/years** · **in the next N …** · **more than N … ago** · **more than N … from now** · this week/month/year · is empty · is not empty | date picker, or relative amount + unit. **Relative dates are stored as relative** (a saved "next 90 days" moves with time) |
| Yes/No | is yes · is no · is empty (custom fields only) | toggle |
| Choice (one) | is any of · is none of · is empty · is not empty | checklist with counts |
| Choice (many) / tags | has any of · has all of · has none of · is empty | checklist |
| Reference (location, category, user, item) | is · is not · is any of · is none of · is empty · is not empty, plus for trees: **including inside** (default on for locations and categories) | picker (F-05) |
| Count | same as Number | number |
| Exists | has · has not, optionally "with …" (a sub-condition, 3.6) | – |

### 3.2 Basics

| Field | Type | Note |
| --- | --- | --- |
| Tag code | Text | also "is any of" a pasted list (one per line or comma-separated) |
| Name | Text |  |
| Category | Reference (tree) | including sub-categories by default |
| Category type | Choice | (FIXES category types) |
| Manufacturer, Model | Text | autocomplete from existing values |
| Serial number | Text |  |
| Description | Text |  |
| Quantity / stock | Number | for stock items |
| Low stock | Yes/No | quantity ≤ its minimum |
| Item kind | Choice | single item / stock item, if the SPEC has both |
| Archived | Yes/No | Archived items are hidden unless this filter is set (or "Show archived" is on) |

### 3.3 Place

| Field | Type | Note |
| --- | --- | --- |
| Location | Reference (tree) | "including inside" on by default: Rack A also matches items in its shelves |
| Location type | Choice | site / room / rack / shelf / box… |
| Site | Reference | the top-level location above the item |
| Has no location | Exists |  |
| Rack U (from / to) | Number | items in a rack only |
| Rack face | Choice | front / back / both |
| Rack height (U) | Number |  |
| Parent item | Reference (item) | items placed inside another item (server → its disks) |
| Has children / Number of children | Exists / Count |  |

### 3.4 Status and use

| Field | Type | Note |
| --- | --- | --- |
| Status | Choice | readable labels ("In use", "In stock"…) with counts |
| Condition | Choice | the condition states from FIXES |
| Checked out | Yes/No |  |
| Checked out to | Reference (user) or text (if borrowers can be free text) |  |
| Checked out since / Due back | Date | "Overdue" = due back before today (quick chip) |
| Owner / Responsible user | Reference (user) | if the SPEC has it |
| Created by / Last changed by | Reference (user) |  |

### 3.5 Dates, money, power

| Field | Type |
| --- | --- |
| Purchase date, Created, Last changed, Last seen (scanned / audited) | Date |
| Warranty end, Next maintenance, End of life / support | Date |
| Purchase price, Current value | Money |
| Supplier / shop, Order number, Invoice number | Text |
| Power draw (W), Ports, Capacity | Number (if the fields exist; otherwise as custom fields) |

### 3.6 Labels, links, notes, files

| Field | Type | Note |
| --- | --- | --- |
| Label state | Choice | none / printed / outdated (LABEL-REASSIGN) |
| Label printed on | Date |  |
| Label template | Reference |  |
| Had code | Text | matches old codes in tag history ("items that used to be HL-000123") |
| Code changed | Date | when its code was last reassigned |
| Has links / Number of links | Exists / Count |  |
| Linked to | Reference (item) | "linked to HL-000400" |
| Link type | Choice | e.g. "dongle of", "cable for" (LINKING); with Exists: "has a link of type dongle" |
| Missing link partner | Exists | links whose other item is archived or lost |
| Notes | Text | searches note text |
| Has notes / Number of notes / Last note | Exists / Count / Date |  |
| Has photos / attachments | Exists |  |
| Attachment name | Text |  |

**Exists with a sub-condition** ("has … with …"): "has a note **with** text contains 'RMA' **and** created in the last 30 days", "has a link **with** type = dongle **and** the other item's status = lost". One level deep only.

### 3.7 Custom fields

- Every custom field (FIXES F-01) is a filter field under **Custom fields**, grouped by category, typed by its field type (text, number, date, yes/no, choice, multi-choice, URL = text).
- A custom field that exists in several categories with the same name **and type** shows once ("RAM (GB)", matching both Servers and Laptops). Same name, different types: shown separately with the category in brackets.
- Items whose category doesn't have the field count as **empty** for it.

### 3.8 History

| Field | Type | Note |
| --- | --- | --- |
| Was at location | Reference + date range | "was in Rack A between 1 Mar and 1 Jun" |
| Status changed | Exists with sub-condition | "status changed to Broken in the last 30 days" |
| Moved | Date | last move |
| Changed by | Reference (user) + date range | "changed by carol this week" |
| Not scanned / audited for | Date ("more than N ago") | "Lost track" quick view |

### 3.9 Computed

The only computed fields: **Age** (now − purchase date), **Days until warranty end**, **Days overdue** (check-out), **Days since last seen**, **Total value** (price × quantity). Each is a Number field.

## 4. Custom filter builder

For anything chips can't say: OR, NOT, and groups inside groups.

### 4.1 The window

Opened by **Edit Custom Filter…** (⌥⌘F / Ctrl+Shift+B, 2.5), the "Custom filter" chip, or **Views → New View…**. Non-modal, attached to its list: the list updates live (debounced) as you edit, with the count at the bottom.

```
┌ Custom filter — Items ────────────────────────────────────────────────┐
│ Match [ALL ▾] of these:                                        │
│   [Category      ▾] [is any of  ▾] [Network ✕ Servers ✕]  [−] │
│   [Warranty end  ▾] [in the next▾] [90] [days ▾]           [−] │
│   ┌ Match [ANY ▾] of these:                              [−] │
│   │  [Location ▾] [is ▾] [Rack A] ☑ including inside      [−] │
│   │  [Location ▾] [is ▾] [Rack B] ☑ including inside      [−] │
│   │  [+ Condition] [+ Group]                                    │
│   └                                                             │
│   NOT [Status ▾] [is any of ▾] [Retired ✕]                [−] │
│   [+ Condition] [+ Group]                                       │
│                                                                 │
│ Reads: Category is Network or Servers, and warranty ends in the │
│ next 90 days, and location is Rack A or Rack B, and status is   │
│ not Retired.                                                    │
│ Text: category:network,servers warranty:next90d (loc:"Rack A"   │
│       OR loc:"Rack B") -status:retired           [Copy]          │
│ 23 items match                [Clear] [Save as View…] [Close]  │
└────────────────────────────────────────────────────────────────┘
```

### 4.2 Rules

- Each group: **Match ALL** (AND) / **Match ANY** (OR) / **Match NONE** (NOT any).
- Each condition can be negated with a **NOT** toggle (right-click → Negate, or a small "not" button).
- Groups nest up to **4 levels**. Max **50 conditions** per filter (a message explains the limit).
- Changing a field keeps the operator if valid, else resets to the field's default. Changing the operator keeps the value if it fits.
- An incomplete condition (no value) is shown red and **ignored** in the result until finished, with the note "1 condition not finished".
- **Drag and drop** conditions between groups. **Duplicate** (Mod+D) a condition or group. Undo/redo (Mod+Z / Mod+Shift+Z) inside the window.
- The **"Reads:"** sentence is generated in the UI language, so the filter is understandable without reading the tree.
- The **Text:** line is the same filter in text syntax (section 6), kept in sync both ways: editing the text rebuilds the tree.

### 4.3 Chips ↔ builder

- A filter that is only an AND of single conditions shows as chips (2.1). Anything with OR, NOT or groups shows as one "Custom filter" chip.
- Adding a chip to a custom filter adds it as an AND condition at the top level.
- **Simplify** button: turns the tree back into chips when possible (removes empty groups, single-item groups, double NOTs).

### 4.4 Keyboard

The whole builder works without a mouse: Tab moves through field / operator / value / remove, Enter on "+ Condition" adds one below, Mod+Enter closes and keeps the filter, Esc closes without changes (asks if something changed).

## 5. Saved views

A **view** = a filter + sort + visible columns (with widths and order) + optional grouping, saved under a name, for one screen.

### 5.1 The Views menu

The **Views ▾** button on the filter bar:

- **All items** (no filter) at the top.
- **My views**, then **Shared views** (5.4), then **Built-in views** (5.5). Each with its live count.
- A search box at the top when there are more than 10.
- **New View…** · **Manage Views…**.
- A view that's open but changed shows **●** and "Modified" in the bar: **Save** (overwrite) · **Save as New…** · **Revert**.

### 5.2 Saving

**Save** / **Save as View…** dialog:

| Field | Default | Note |
| --- | --- | --- |
| Name | generated from the filter ("Network · warranty < 90 days") | unique per user per screen |
| Icon / colour | none | small dot colour for the sidebar |
| Save | ☑ filter ☑ sort ☑ columns ☐ grouping | what the view keeps; unticked parts stay as the user has them |
| Show in sidebar | ☑ | pinned under Views (5.3) |
| Shortcut | next free Alt+1–9 (⌥⌘ on the Mac) | (2.5) |
| Shared with | Only me | Only me · Everyone (editors+ can share, 5.4) |
| Default view for this screen | ☐ | opens instead of "All items" |

### 5.3 Sidebar (FIXES F-09)

- New group **VIEWS** under INVENTORY: pinned views, each with its count (grey badge), in the user's order (drag to reorder).
- Counts refresh when data changes (the existing refresh event) and at most once every 10 s per view. A count that takes over 500 ms shows "…" and isn't refreshed automatically (8.6); right-click → **Refresh Count** (or **↻ Refresh Slow Counts** in the Views menu) counts it on request and shows the number.
- Right-click a view: Open · Edit Filter… · Rename · Duplicate · Share / Unshare · Refresh Count · Unpin · Delete.
- A view can be marked **Warn when not empty**: its badge turns amber when count > 0 (e.g. "Overdue check-outs", "Broken items"). Optional dashboard card too.

### 5.4 Sharing and permissions

| Action | viewer | editor | admin |
| --- | --- | --- | --- |
| Use filters, make own views | ✔ | ✔ | ✔ |
| Share a view with everyone |  | ✔ | ✔ |
| Edit / delete a shared view |  | own | ✔ |
| Pin a shared view to own sidebar | ✔ | ✔ | ✔ |
| Make a view the default for everyone |  |  | ✔ |

- Editing a shared view you don't own: **Save as New** only.
- A shared view always runs with the **viewer's** permissions (it can't show anything the viewer can't see).
- Deleting a shared view others pinned: asks first and lists how many users pinned it.

### 5.5 Built-in views

Shipped with the app, read-only (duplicate to change), names translated:

| View | Filter |
| --- | --- |
| Warranty ending soon | warranty end in the next 90 days |
| Out of warranty | warranty end before today |
| Checked out | checked out = yes |
| Overdue | due back before today |
| Broken or needs repair | status / condition = broken, needs repair |
| No location | has no location |
| No label / label outdated | label state = none or outdated |
| Lost track | not seen for more than 180 days |
| Recently added | created in the last 7 days |
| Low stock | low stock = yes |

### 5.6 Manage Views

A window listing all views (own, shared, built-in) for all screens: name, screen, owner, shared, pinned, shortcut, last used (when *you* last opened it; per user, `user_view_usage`, V17). Actions: edit, rename, duplicate, delete, export as JSON, import JSON (5.7).

### 5.7 Import / export

A view exports as a small JSON file (`*.homelabinv-view.json`): the filter spec (8.1), sort, columns, name. Import checks every field still exists; unknown fields are listed and dropped with a warning. Handy for sharing views between installs.

## 6. Text filter syntax

The filter field on the bar takes plain words **and** field conditions. The same syntax is used by the CLI (`--filter`), the builder's Text line, and view export. Typed text and chips stay in sync: a finished condition becomes a chip when you press Enter or Space after it.

### 6.1 Grammar

| Write | Means |
| --- | --- |
| `switch cisco` | plain words: every word must appear in name, tag code, manufacturer, model, serial or description (AND) |
| `"rack a"` | exact phrase |
| `status:in-use` | field is value |
| `status:in-use,in-stock` | field is any of |
| `-status:retired` or `NOT status:retired` | negation |
| `price>500` · `price>=500` · `ram<16` · `u:10..20` | number compare, range |
| `bought:2025` · `bought:2025-03` · `bought:2025-01-01..2025-06-30` | date, month, range |
| `warranty:next90d` · `added:last7d` · `seen:>180d` (more than 180 days ago) | relative dates (`d`, `w`, `m`, `y`) |
| `has:label` · `no:location` · `has:notes` · `has:links` | exists / doesn't exist |
| `loc:"Rack A"` · `loc:LAB-RACK-A` | location by name or code, including inside. `loc=` for exactly that location only |
| `cat:network` | category, including sub-categories |
| `linked:INV-000400` · `linktype:dongle` | links |
| `cf.ram:>=32` · `cf."OS version":14*` | custom field by key or quoted name |
| `a OR b` · `( … )` | OR, groups. AND binds tighter than OR, as usual |
| `*` and `?` in a value | wildcards (`model:SG3*`) |

- **Field names are English and fixed** (`status`, `loc`, `cat`, `warranty`…), the same in the Polish UI, so filters can be shared and the CLI is stable. Every field also accepts its full name (`location:`, `category:`). The field list (2.2) shows each field's short name.
- **Values** can be the readable label in the current language or the stable key: `status:"W użyciu"` and `status:in-use` are the same.
- Case-insensitive everywhere. Dates are ISO (`2025-03-01`) whatever the UI date format.
- Unknown field or bad value: that part is underlined red with a tooltip ("No field 'warrenty'. Did you mean warranty?") and ignored until fixed. The rest still filters.

### 6.2 Plain words and search

- Plain words in the filter field search only within the current list (fast, indexed fields, 8.6). The global search (SPEC 10.1) stays as it is: across everything, with result groups (items, locations, pending labels).
- A scanned code typed into the filter field (`INV-000612`) filters to that item. Scanning while the list has focus still uses the scan behaviour (PENDING-LABELS 5.1), not the filter.

### 6.3 CLI

| Command | Does |
| --- | --- |
| `inv ls --filter 'cat:network warranty:next90d -status:retired'` | list items |
| `inv ls --view "Warranty ending soon"` | use a saved view (own, shared or built-in) |
| `inv ls --filter-file f.json` | use an exported view / filter spec |
| `inv ls … --columns tag,name,loc,warranty --sort warranty --json\|--csv` | output |
| `inv ls … --count` | just the number |
| `inv views ls` · `inv views show NAME` · `inv views save NAME --filter … [--share]` · `inv views rm NAME` | manage views |
| `inv filter explain '…'` | prints the parsed tree and the "Reads:" sentence, for checking |
| `inv filter fields [--json]` | lists every field, short name, type, operators |

Bulk actions take the same filter: `inv move --filter … --to …`, `inv status --filter … --set …`, `inv print --filter …`. They always show the count and ask before acting (`--yes` to skip in scripts).

### 6.4 Suggestions

Typing in the filter field shows a dropdown: field names after nothing or a space (`sta` → `status:`), values after a colon (`status:` → the statuses with counts), locations/categories by name, and recent filters. Tab or Enter accepts.

## 7. Other screens

One component (`FilterBar` + builder + views), one engine. Each screen registers its own field set (8.2). Views are per screen.

### 7.1 Where the filter bar appears

| Screen (key) | Fields | Note |
| --- | --- | --- |
| Items (`items`) | all of section 3 | the main one |
| Locations (`locations`) | name, code, type, parent (incl. inside), depth, items here / in total, rack height, free rack U, has photo, off-site, address, created | "racks with at least 4 free U": `type:rack free>=4`. A filtered or re-sorted list is flat (no tree indent) |
| Pending Labels (`pendingLabels`, PENDING-LABELS 4.2) | code, state, waiting / not printed, batch, printed, last printed, template, printer, print count, waiting days, has draft / no draft, draft category, draft location (incl. inside), draft text, created | its old toggle chips are this bar's quick chips; no item fields. Without a state condition the list shows labels waiting to be filled (what Clear did before); a state condition (or a Waiting / Not printed chip) replaces that |
| Batches tab (`batches`) | date, creator, prefix, first/last code, printer, template, copies, counts (labels, not printed, waiting, filled, voided), cancelled, note | a second bar on the Batches tab of Pending Labels |
| Activity / History (`activity`) | when, user, action, type, source, item, **item matches** (an Items filter: `items:"cat:Network"` = changes to network gear), field changed, computer | replaces the old User/Action/Type/date boxes; newest 2000 events |
| Audits (`audits`) | audit, location (incl. inside), result (found / missing / unexpected / unused label / unknown / scanned twice), item, scanned code, scanned, started, status, started by | core and CLI only (`inv filter … --screen audits`): the app has no audit list screen yet. "Missing" = expected items (what is in the place now) not scanned |
| Check-outs (`loans`, the Loans screen) | item, borrower, contact, out since, due, returned, still out, overdue, days overdue, condition out / back | one bar for both tables (open and the last 200 returned) |
| Labels print queue (`labelJobs`, Labels → Queue) | printer, state, created, finished, user, template, copies, labels, agent, error | the newest 200 jobs |
| Categories (`categories`), Users (`users`) (admin) | name, type (single / stock), parent, items, no items, has types, prefix, created / name, display name, role, active, last login, created | simple: quick chips and typed filters, no Views or Save |

The screen key is the navigator id, so a saved view opens on its screen; the Batches and print-queue views open their tab. `inv filter fields --screen KEY` and `inv filter explain --screen KEY …` take any key above (also `pending-labels`, `label-jobs`); `inv labels ls --filter … --sort …` uses the Pending Labels fields.

### 7.2 Using a filter elsewhere

| Place | How |
| --- | --- |
| Print labels | **File → Print Labels For…** "current filter" / a view (asks with the count). The app has no Print menu; CLI `inv print --filter/--view` (asks, `--yes`) |
| CSV export | exports exactly the filtered rows and visible columns (F-12 sort order) |
| Reports (SPEC) | each report has a "Limit to" filter (view or custom) |
| Bulk edit | select all filtered rows → Edit → bulk actions, with the count shown |
| Audits | **Scan → New Audit from Filter…**: expected items = the filter result instead of a location (a snapshot taken at the start; V16). CLI `inv audit start --filter/--view` |
| Dashboard | a card can show any view's count ("Add card from view") |
| Notifications | a view marked **Notify me** sends a notification when its count goes from 0 to more (e.g. "Overdue") |
| Rack view | **Highlight matching**: items matching the current filter are highlighted in the rack drawing, others dimmed |

### 7.3 Remembering

- Each screen remembers its last filter, sort and columns per user (restored on restart).
- **Back / Forward** (the toolbar's ◀ ▶ next to Up; Alt+← / Alt+→, on the Mac ⌘\[ / ⌘\]) includes filter changes, so Back undoes the last filter change on a list. A step is a committed change of the chips (a chip added, edited or removed, Enter, Clear, a view, the builder), not each typed letter.
- Opening an item and returning keeps the filter, scroll position and selection.

## 8. Data model, query building, performance, security

All in `core` (module `filter`), so desktop, CLI, exports and the agent share it.

### 8.1 FilterSpec (the one format)

A filter is a JSON tree. The GUI, the text syntax and the CLI all turn into this, and only this is stored.

```json
{
  "v": 1,
  "screen": "items",
  "root": {
    "op": "and",
    "items": [
      { "field": "category", "cmp": "any_of", "value": ["0193…", "0193…"], "opts": { "inside": true } },
      { "field": "warranty_end", "cmp": "next", "value": { "n": 90, "unit": "d" } },
      { "op": "or", "items": [
        { "field": "location", "cmp": "is", "value": "0193…", "opts": { "inside": true } },
        { "field": "location", "cmp": "is", "value": "0193…", "opts": { "inside": true } } ] },
      { "field": "status", "cmp": "any_of", "value": ["retired"], "not": true },
      { "field": "cf:7f3a…", "cmp": "gte", "value": 32 }
    ]
  }
}
```

- Group `op`: `and` · `or` · `none`. Any node can have `"not": true`.
- Fields by **stable key** (`warranty_end`), custom fields as `cf:<field id>`, references by **id** (never name, so renaming a location doesn't break a view).
- Status, condition and other choices by **stable key** (`in-use`), never the translated label.
- `v` = format version; old versions are upgraded on read.

### 8.2 Field registry

`FieldRegistry` per screen: for each field its key, short name for text syntax, label key (i18n), type, operators, how to show it as a column, how to sort it, and **how to turn each operator into SQL**. Custom fields are added at runtime from the custom field table. The table columns (F-12), the filter field list, text syntax, CLI `inv filter fields` and the export all read this registry (one list: the rule at the top of section 3).

### 8.3 Turning a filter into SQL (safe)

- `FilterCompiler` walks the tree and builds a `WHERE` with **bind parameters only** (Jdbi). No user text is ever put into SQL. Field keys and operators are looked up in the registry; anything not in it is refused (RELEASE-PREP 5.4: sort and filter from an allow-list).
- **Including inside** (locations, categories): a recursive CTE for the subtree ids, or the closure/path column if the SPEC has one.
- **Exists / sub-conditions** (notes, links, history, children): `EXISTS (SELECT 1 FROM … WHERE … AND <sub-condition>)`.
- **Custom fields**: `EXISTS` on the custom-value table with the field id and a typed value column (or `JSON_EXTRACT` with a cast if values are JSON). Empty = no row or empty value.
- **Relative dates** are resolved at query time in the user's time zone ("next 90 days" = today 00:00 → today + 90 days 23:59:59).
- **Text**: `LIKE ? ESCAPE '\\'` with the user's `%`/`_` escaped, wildcards `*`/`?` mapped to `%`/`_`. Case- and accent-insensitive through the column collation (`utf8mb4_0900_ai_ci`). Check the real collation and add a test with Polish letters.
- **Archived** items are excluded unless the filter mentions `archived`.
- **Pending labels**: the Items query never touches `tag_pool`, so they can't appear (PENDING-LABELS 4.3). A test checks this.
- **Permissions**: the compiled filter is always ANDed with the user's visibility rules in the service layer.
- Limits: 50 conditions, 4 levels, text values up to 200 chars, "any of" lists up to 1000 values (pasted tag lists).

### 8.4 Storage

```sql
CREATE TABLE saved_views (
  id            BINARY(16)   NOT NULL PRIMARY KEY,
  screen        VARCHAR(32)  NOT NULL,          -- 'items', 'locations', 'pending_labels', ...
  name          VARCHAR(120) NOT NULL,
  owner_id      BIGINT UNSIGNED NULL,           -- NULL = built-in (no FK: login source may be another DB)
  shared        BOOLEAN      NOT NULL DEFAULT FALSE,
  is_default_for_all BOOLEAN NOT NULL DEFAULT FALSE,
  spec          JSON         NOT NULL,          -- FilterSpec (8.1)
  sort          JSON         NULL,              -- [{"field":"name","dir":"asc"}]
  columns       JSON         NULL,              -- [{"field":"tag","width":110}, ...]
  grouping      VARCHAR(64)  NULL,
  warn_when_not_empty BOOLEAN NOT NULL DEFAULT FALSE,
  notify        BOOLEAN      NOT NULL DEFAULT FALSE,
  colour        VARCHAR(16)  NULL,
  created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  owner_key     BIGINT UNSIGNED AS (COALESCE(owner_id, 0)) STORED,   -- owner_id has no FK, so this is allowed
  UNIQUE KEY uq_view_name (screen, owner_key, name)
);

-- Per user, per screen: last state, quick chips, chosen default view
CREATE TABLE user_screen_prefs (
  user_id         BIGINT UNSIGNED NOT NULL,
  screen          VARCHAR(32) NOT NULL,
  default_view_id BINARY(16)  NULL,
  last_state      JSON        NULL,              -- last filter/sort/columns
  quick_chips     JSON        NULL,              -- field keys
  PRIMARY KEY (user_id, screen),
  FOREIGN KEY (default_view_id) REFERENCES saved_views(id) ON DELETE SET NULL
);

-- Per user, per view: pinned in sidebar, order, shortcut
CREATE TABLE user_view_pins (
  user_id   BIGINT UNSIGNED NOT NULL,
  view_id   BINARY(16)  NOT NULL,
  position  SMALLINT    NOT NULL,
  shortcut  TINYINT     NULL,                    -- 1..9, checked in code (no CHECK on cascade tables)
  PRIMARY KEY (user_id, view_id),
  UNIQUE KEY uq_pin_shortcut (user_id, shortcut), -- NULLs allowed many times
  FOREIGN KEY (view_id) REFERENCES saved_views(id) ON DELETE CASCADE
);
```

- `owner_id` and `user_id` are user ids from the login source (no FK, it may be another DB, as elsewhere).
- Built-in views are rows with `owner_id NULL`, inserted by Flyway and updated by later migrations by fixed id.
- `owner_key` is a generated column so `UNIQUE` works with built-in (NULL owner) views, the same trick the SPEC uses for partial-unique. No generated column sits on a column with a cascading FK (MySQL forbids it). Shortcuts are per user, not per screen, because Alt+1–9 (⌥⌘1–9) work from anywhere (they open the screen and the view).

### 8.5 Migration of existing filters and views

- Old saved views (location/category filter) → `saved_views` rows with an equivalent FilterSpec. Old view table dropped in the next release (expand/contract).
- Last-used filter per user, if stored → user\_screen\_prefs.`last_state`.
- A view referencing a deleted location, category or custom field: the condition is kept, shown as "(deleted location)" in red, ignored in the result, and the view shows a warning "Fix filter".

### 8.6 Performance

- Target: Items list with a filter of up to 10 conditions on 50 000 items returns in **under 300 ms** on the reference MySQL; counts in the sidebar under 200 ms each.
- Indexes: status, condition, category\_id, location\_id, purchase\_date, warranty\_end, created\_at, label\_state, manufacturer, model; custom values on `(field_id, value_*)`. Check `EXPLAIN` for the built-in views and fix with indexes, not hints.
- The list loads **pages** (e.g. 200 rows, more on scroll) with the total count in a separate query.
- Queries run off the Swing EDT (SwingWorker); a newer filter cancels the running query (`Statement.cancel`, through `core/db/QueryCancel`), so typing never freezes the UI.
- Value counts in checklists ("In use (412)") are computed for the current filter **without** that field's own condition (its top-level conditions; one inside an OR / NOT group stays), like facet counts, and only when the popup is open; at most 30 values. The `status:` suggestions show the same counts.

## 9. Edge cases, tests, build order, acceptance

### 9.1 Edge cases

| Case | Behaviour |
| --- | --- |
| Filter gives 0 rows | Empty state: "No items match. **Clear filters** · **Edit filter**", with which condition removed would give results ("Without 'Warranty < 90 days': 14 items") |
| A location / category / custom field in a view is deleted | 8.5: condition kept, marked, ignored, view warns |
| Custom field type changed (text → number) | conditions on it are converted if possible, else marked like a deleted field |
| Language switched | chips and "Reads:" re-render in the new language; stored specs unchanged (keys) |
| Item changes while the list is filtered | refresh event re-runs the query; an edited item that no longer matches stays visible, greyed, until the next refresh or filter change, so it doesn't vanish while you look at it |
| Relative date in a view | always relative to today (5.2) |
| Shared view uses a custom field another user can't see | condition still applies (results are filtered by their permissions anyway, 5.4) |
| Very wide "any of" (pasted 800 tags) | one chip "Tag is any of 800 codes" with Edit showing the list; unknown codes listed |
| Filter field holds plain text and chips | both apply (AND) |
| Two windows on Items | each has its own filter; views are shared, last state saved by the last closed |
| Scanner input while filter field has focus | scanner rule from SPEC 10.2 wins (fast keystrokes ending in Enter = scan) |

### 9.2 Tests

**Unit:**

- Text syntax parser: every row of 6.1, errors with positions, round-trip text → spec → text gives the same filter.
- Builder tree ↔ chips: Simplify (4.3) cases.
- "Reads:" sentence in English and Polish for nested groups.
- Relative date resolution across month ends, leap years, DST changes (Europe/Warsaw and UTC).

**Integration (Testcontainers MySQL 8):**

- Each field × each operator against a seeded dataset with known answers (generated from the registry, so a new field without a test fails the build).
- Including inside for 4-level locations and categories.
- Custom fields of every type, including "empty" for items whose category lacks the field.
- Exists with sub-conditions (notes, links, history).
- Polish text: `ł`, `ż`, `ś` matching with the real collation.
- **Injection**: field keys, operators, values and sort fields with SQL, `%`, `_`, quotes, backslashes, ZPL `^` — nothing breaks or escapes the bind parameters.
- Pending labels never in Items, whatever the filter (PENDING-LABELS invariant 3).
- Archived only with the archived filter.
- Permission: a viewer's shared-view results are within their visibility.
- Migration 8.5 from old saved views.
- Performance: 50 000 items, built-in views under the 8.6 targets (run in CI on a nightly job, not every PR).

**UI (AssertJ Swing):** add / edit / remove a chip by keyboard; builder fully by keyboard (4.4); saving and pinning a view; Alt+1 (⌥⌘1) opens it; typing fast doesn't freeze (query cancel).

### 9.3 Build order

1. FilterSpec + FieldRegistry for Items (built-in fields) + FilterCompiler + tests.
2. Filter bar with chips, quick chips, right-click "Show only", result count, paging.
3. Custom fields in the registry.
4. Text syntax + suggestions; CLI `inv ls --filter`, `inv filter explain/fields`.
5. Builder window (groups, NOT, "Reads:", Text line).
6. Saved views: tables, Save dialog, Views menu, sidebar VIEWS group with counts, shortcuts, sharing, built-in views, migration 8.5.
7. Exists/sub-conditions, history fields, computed fields.
8. Other screens (7.1), then uses elsewhere (7.2).

### 9.4 Acceptance checks

- [ ] Every Items column can be filtered and every filter field can be a column.
- [ ] "Network or Servers, in Rack A or Rack B, warranty ends in the next 90 days, not retired" can be built in the builder **and** typed as text, and both give the same rows.
- [ ] Right-click a manufacturer cell → Show only → a chip appears and the list filters.
- [ ] A custom field "RAM (GB)" ≥ 32 works across Servers and Laptops.
- [ ] Save as view, pin it, see its count in the sidebar, open it with Alt+1 (⌥⌘1), restart the app: still there.
- [ ] Share a view; another user sees it under Shared and can't edit it.
- [ ] Rename a location used in a view: the view still works.
- [ ] Switch to Polish: chips and "Reads:" are in Polish; `status:in-use` still works in the filter field.
- [ ] `inv ls --view "Warranty ending soon" --csv` gives the same rows as the GUI.
- [ ] Typing quickly in the filter field on 50 000 items doesn't freeze the window.
- [ ] No pending label ever appears in Items.

### 9.5 FIXES doc

Add **F-22 Filters and custom views (separate doc: FILTERS.md)** to the plan, after F-12 (sortable columns, which it builds on) and before batch 7's label work is released. The Inbox next ID becomes F-23.
