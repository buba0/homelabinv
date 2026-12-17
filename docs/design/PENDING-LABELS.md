# HomelabInv – Pre-printed Labels (Pending Labels)

Dec 12, 2026

## 1. Overview

This feature lets you print a roll of labels before you know what they'll go on, stick them on devices as you go, and fill in each device's details later, by scanning the label or typing its number.

### The core rule

**A pre-printed label is not an item until it's filled.**

Unfilled labels live in their own place, **Pending Labels**, with their own screen, table and counts. They never appear in the Items list, item search results, reports, dashboard item counts, item CSV exports or audit expected-lists. An item is created only when a label is filled, and from then on it's an ordinary item.

### Example

1. You print 50 labels on the Zebra: `HL-000600` to `HL-000649`. They appear in **Pending Labels**, state *pending*. Items is unchanged.
2. In the basement you stick `HL-000612` on a new switch and scan it with Tag & Place mode, then scan the rack's label. The label now holds a **draft**: "location Rack A". It's still not an item.
3. Back at your desk you type `612` into the scan field. The Fill window opens with the code locked and Rack A already filled in. You add the category, model and serial and save.
4. `HL-000612` is now an item, and its row in Pending Labels shows *filled → Cisco SG350 (HL-000612)*.

### How this fits the other docs

| Doc | Relationship |
| --- | --- |
| `SPEC.md` 6.6 (pre-printed blank tags) | **Replaced** by this doc. The `tag_pool` table and the Claim Tag dialog grow into Pending Labels. Section 10.1 lists the exact edits. |
| `LABEL-REASSIGN.md` | Still applies. Putting a pending label on an **existing** item uses its "claim existing" mode (its section 5.2). Its code-state rules (its section 7.1) are updated here for the new label states (section 8.1). |
| `FIXES.md` | This is item **F-21**, batch 7, after F-20. It uses F-05 (pickers), F-07 (autocomplete), F-08 (Add Item windows), F-16 (readable labels) and F-18a (shared UI). |

### How to use this doc

- Save it as `PENDING-LABELS.md` next to the other docs.
- Tell Claude Code: *"Read SPEC.md, FIXES.md, LABEL-REASSIGN.md and PENDING-LABELS.md. The app exists. Implement PENDING-LABELS.md in the order of its section 10.3, running the tests after each step."*
- MUST = required, SHOULD = wanted, MAY = optional.

## 2. Label states and lifecycle

Every pre-printed label is one row in the pending-labels table (section 8.1), with exactly one state.

### 2.1 States

| State | Shown as | Meaning | Counts as an item? |
| --- | --- | --- | --- |
| `reserved` | Not printed | The number is taken from the sequence, but no successful print is recorded yet (printing failed, was cancelled, or is still queued) | No |
| `pending` | Waiting to be filled | Printed and ready to stick on something. It may carry a **draft** (2.3). | No |
| `filled` | Filled → *item name* | It became an item, or went onto an existing item. The row stays as a record and links to that item. | The item does. The row doesn't. |
| `voided` | Thrown away | Damaged, lost, misprinted, or thrown away for another reason (the reason is stored) | No |
| `retired` | Retired | The item that had this code gave it up in a reassignment (`LABEL-REASSIGN.md`) | No |

### 2.2 Transitions (MUST, nothing else is allowed)

| From | To | Caused by | Who |
| --- | --- | --- | --- |
| (none) | `reserved` | Making a batch (section 3) | editor |
| `reserved` | `pending` | Its print job finishes (`label_jobs.status = 'printed'`), or **Mark as printed** (for labels printed outside the app) | editor (automatic for print jobs) |
| `reserved` | `voided` | **Void** or **Cancel batch** | editor |
| `pending` | `filled` | **Fill** into a new item (section 5), or into an existing item (5.6) | editor |
| `pending` | `voided` | **Void** (damaged, lost, misprinted, other) | editor |
| pending | reserved | Mark as not printed (the printer ran out or jammed part-way through a batch, 3.4) | editor |
| `voided` | `pending` | **Bring back** (the sticker turned up after all) | admin |
| `voided` | `reserved` | **Bring back** when no print was ever recorded | admin |
| `filled` | `pending` | **Undo fill** (7.5), only if the item hasn't been changed since | the user who filled it within 24 h, or an admin |
| `filled` | `retired` | The item's code is retired by a reassignment (`LABEL-REASSIGN.md` 3.4) | follows that doc |
| filled | pending | The item gives its code away in a reassignment and the user keeps the sticker as a blank tag (LABEL-REASSIGN.md 3.4) | follows that doc |
| (none) | pending | A code that never came from a batch is kept as a blank tag in a reassignment (row created with no batch) | follows that doc |
| `retired` | `pending` | **Keep the sticker as a blank tag** in a later reassignment (`LABEL-REASSIGN.md` 3.4), or **Reuse** (admin) | follows that doc |

A filled label never goes back to pending any other way. Deleting the item keeps the label filled (the code stays with the deleted item, which can be restored). Every transition writes a row in the label's own history (8.1) and, where an item is involved, a history event on that item.

### 2.3 Drafts

A pending label can hold a **draft**: details collected before the item exists, used to prefill the Fill window.

| Draft field | Example |
| --- | --- |
| Category (+ type, F-02) | Network switch |
| Location (+ rack U and face) | HOME-LAB-RACKA, U12, front |
| Name | "Core switch" |
| Manufacturer, model | Cisco, SG350-28 |
| Serial number | scanned from the device's sticker |
| Custom field values | any field of the draft's category |
| Note | "PoE budget to check" |
| Photos | taken while tagging, stored on the label (8.1) and moved to the item when filled |

- A draft is **not** an item. It has no status, condition, history events on items, or purchase. It isn't searchable as an item and doesn't count anywhere.
- A draft location is a **hint**, not a placement. It doesn't take a rack U, doesn't show in the location's item list or the rack view, and isn't checked for rack overlap until the label is filled. A location shows a separate line: "3 pending labels tagged here" (4.3).
- Drafts are optional. A label can go from pending to filled without one.
- A draft can be edited or cleared any time before filling. Voiding a label keeps its draft in the record, read-only.

## 3. Making and printing batches

Labels are made in **batches**: a number of codes reserved together and printed in one job. Numbers are reserved before anything is printed, so a crash or a paper jam can never cause the same number to be used twice.

### 3.1 Where

- **Pending Labels screen → Print New Labels…** (the main way)
- **Tools → Print New Labels…** (replaces "Generate Blank Tags…" in SPEC M3.7)
- CLI `inv labels batch` (section 9.1)
- From a low-stock reminder (9.2): **Print more**

### 3.2 The Print New Labels dialog

| Field | Default | Rules |
| --- | --- | --- |
| How many | 50 | 1–500 per batch |
| Prefix | the global prefix (`HL`) | A combo of the global prefix and every category prefix in use (`CBL`, `UPS`…). The prefix is printed, so it's fixed once printed (7.3). |
| Printer | the default printer for blank labels (setting `labels.blank_printer`, default the Zebra) | Any printer, or **PDF sheet** |
| Template | the printer family's default blank-label template | Only templates with target `blank_tag`: "Zebra – blank tag" (40 × 25 mm), "DYMO – tag only" (12 mm), "PDF sheet – blank tag" (Avery L7651). They print only the code and QR, because nothing else is known yet. |
| Copies per label | 1 | 1–3. Above 1 shows: "Each code will exist on 2 stickers. Only use the extra ones as spares for the same device." |
| Draft for every label | empty | Optional. Category, location and note copied into each label's draft (2.3), e.g. "Hard drive" and "Shelf 2" for a batch made for a delivery of disks. |
| Note | empty | Stored on the batch, e.g. "Order 1234" |

Below the fields: a **preview** of the first label at real size, and a summary that names the exact numbers: "Reserves 50 numbers: HL-000600 to HL-000651 (2 skipped because already in use)".

**PDF sheet**: also asks which position on the sheet to start at, so a half-used sheet can be finished (SPEC 6.3).

### 3.3 What happens when you click Print

1. **Reserve** (one transaction, 8.3): take the next N numbers with the new-code rule (skip any code that exists as an item, a label row, or in tag history), create N rows in state `reserved` linked to a new batch row, advance the sequence, commit.
2. **Print**: Zebra and PDF get one print job (SPEC 6.7) with every label, in ascending code order. The DYMO gets one job per label, sent only when you press Next (3.6). Network printers print straight away. USB printers go through their agent.
3. **When the job finishes**, every row in it goes from `reserved` to `pending`, with `printed_at`, `template_id`, `printer_id` and `print_count + 1`.
4. **When the job fails or is cancelled**, the rows stay `reserved`. The Pending Labels screen shows a bar: "50 labels in batch 2026-12-12 weren't printed · **Print again** · **Cancel batch**".

**Printer notes:**

- **Zebra 40 × 25 mm** (die-cut): the best fit for batches. Each label comes out separate, ready to peel.
- **DYMO LabelManager 280**: always prints \*\*one label at a time\*\* and waits while you cut it with the manual cutter (3.6). Never several labels on one strip of tape.
- **PDF sheet**: opens the PDF for printing on any office printer.

### 3.4 Problems while printing

| Problem | What to do in the app |
| --- | --- |
| Printer ran out or jammed part-way (the job says printed, but only 30 of 50 came out) | Select the labels that didn't come out → **Mark as not printed** (back to `reserved`), then **Print again** |
| Some labels came out smudged or crooked | Select them → **Void** with reason *misprinted*, then **Print again** for the batch's still-reserved ones, or make a new batch |
| Need another copy of a pending label (the first one got damaged before use) | Select it → **Print again**. Its `print_count` goes up. The app warns: "HL-000612 was printed before. Throw the old sticker away." |
| Labels printed outside the app (e.g. at work) | Make the batch with printer **None (mark as printed)**: the rows go straight to `pending` |

### 3.5 Batches

The Pending Labels screen has a **Batches** tab: one row per batch with its date, who made it, prefix, number range, printer, template, note, and a small bar of how many labels are reserved / pending / filled / voided.

Batch actions: **Print again** (only its reserved labels), **Cancel batch** (voids every reserved and pending label in it that has no draft, after a confirmation that lists how many; labels with drafts are left and listed), **Export codes** (CSV: code, state, filled item), **Show labels** (filters the label list to this batch).

### 3.6 DYMO: one label at a time (MUST)

The LabelManager 280 has a manual cutter, so every label has to be cut off before the next one prints. The app never sends the next DYMO label until you say the last one is cut.

**The Print One by One window** (opens instead of the normal progress bar whenever the printer is a DYMO and there's more than one label, for batches *and* for Print Again on several labels):

```
┌ Printing on DYMO LabelManager 280 (agent: workstation-1) ─────┐
│  Label 3 of 10                                          │
│  HL-000602        [real-size preview]                   │
│  ● Printed. Cut it off, then press Next.                │
│                                                         │
│  [Print Again]  [Skip]  [Stop]           [Next ▸]      │
└─────────────────────────────────────────────────────────┘
```

| Step | What happens |
| --- | --- |
| Window opens | Label 1 is sent at once (it's the first, so nothing needs cutting yet) |
| Status "Printing…" | Next is disabled until the job's status is *printed* (local HID, or the agent reports back) |
| Status "Printed. Cut it off, then press Next." | That label's row goes `reserved → pending` now, not at the end of the batch |
| **Next** (Enter or Space) | Sends the next label |
| **Print Again** | Prints the same code again (`print_count + 1`), e.g. tape came out crooked |
| **Skip** | Leaves this label `reserved` and moves on (e.g. tape ran out mid-label: fix it and Print Again later) |
| **Stop** (Esc) | Stops. Everything not printed stays `reserved`. The batch bar's **Print again** (3.3 step 4) reopens this window at the first unprinted label. |
| Job fails (tape out, lid open, printer unplugged) | Status turns red with the printer's message. Buttons: **Try Again** · **Skip** · **Stop**. Nothing advances on its own. |
| Last label done | "10 labels printed, 0 skipped." · **Close** |

**Rules:**

- One one-by-one session per DYMO at a time. Anyone else gets: "The DYMO is printing a batch for carol (label 4 of 10). Try again when it's done."
- The window can stay in the background. Closing it means Stop.
- If the app crashes or the network drops, nothing is lost: printed labels are already `pending`, the rest stay `reserved`.
- **Copies per label** (3.2) also go one at a time: copy 1, Next, copy 2, Next.
- **Settings → Printers → DYMO → Pause between labels** is on and locked for the 280 (no automatic cutter). It exists so a future DYMO with an auto-cutter can turn it off.
- Suggested DYMO batch size: up to 20. Above that, the dialog hints: "That's 50 labels to cut by hand. The Zebra prints them die-cut." A hint only.
- Zebra 40 × 25 mm labels are die-cut, so the Zebra keeps printing a whole batch in one job. PDF sheets also print in one job.
- CLI: `inv labels batch` on a DYMO asks "Cut it, then press Enter" between labels (9.1).

## 4. The Pending Labels screen

Pending labels have their own screen, next to Items but separate from it.

### 4.1 Where it lives

- **Sidebar** (FIXES F-09), group INVENTORY: Items · **Pending labels** (grey badge: how many are waiting) · Locations.
- **View → Pending Labels** (no number shortcut, because Mod+1–9 are taken).
- **File → Fill Label…** (⇧⌘K / Ctrl+Shift+K) opens a small "which label?" box from anywhere (5.1).
- The old "Tag pool" tab of the Labels screen (SPEC 12.4) is replaced by a link to this screen.

### 4.2 Layout

Screen header "Pending labels" with **Print New Labels…** (primary) and **Fill a Label…**. Then three tabs:

**Labels** (default):

| Column | Shows |
| --- | --- |
| Code | `HL-000612`, monospace |
| State | chip: Waiting to be filled / Not printed |
| Draft | short summary, e.g. "Network switch · Cisco SG350 · S/N FOC1234", or empty |
| Tagged at | the draft location's code, e.g. HOME-LAB-RACKA U12 |
| Printed | date, template icon, and "×2" if printed more than once |
| Waiting | days since printed |
| Batch | batch date + note |

- Filter chips: **Waiting to be filled** (on by default) · **Not printed** · **Has draft** · **No draft** · **Batch ▸** · **Tagged at ▸** (location picker) · **Waiting longer than ▸** (7 / 30 / 90 days).
- A search box that takes a code, just the number (`612`), or words from drafts.
- Every column sorts (FIXES F-12).
- **Double-click or Enter** on a row: Fill (5.2).
- **Context menu**: Fill… · Fill Into Existing Item… · Edit Draft… · Clear Draft · Print Again · Mark as Printed / Mark as Not Printed · Void… · Copy Code · Show Batch.
- **With several rows selected**: Fill These (opens Fill mode with them queued, 6.1) · Set Draft Fields… (e.g. one location for all) · Print Again · Void… · Export.
- Empty state: "No labels waiting. Print a batch to label new gear quickly." with **Print New Labels…**.

**Batches**: section 3.5.

**Filled and voided**: a read-only record of labels that left the pending list: code, what happened (filled → item link, or voided + reason, or retired), when, by whom. Searchable, sortable, exportable.

### 4.3 Kept out of the item world (MUST)

| Place | Pending labels… |
| --- | --- |
| Items list, item filters, saved views | never appear |
| Global search (SPEC 10.1) | appear only in their own result group "Pending labels", below items, when the query is a code, a number, or matches draft text |
| Dashboard | don't count as items. Their own card: "37 labels waiting · oldest 21 days · 4 not printed" |
| Reports, power and value totals | never counted |
| Item CSV export | never included. The Pending Labels screen has its own export. |
| Location screen | not in the item list. A separate line: "3 pending labels tagged here" links to the filtered Labels tab. |
| Rack view | never drawn, even with a draft U position. The free-space calculation ignores them. |
| Audits (SPEC 7.5) | never expected. Scanning one gives the problem "Unused label found", with **Fill…** (or **Void**) right there. |
| Notifications, warranty, maintenance | nothing, because a draft has no dates or plans |
| History and Activity | label transitions show in Activity under their own type "Label", not as item changes |

## 5. Filling a label

Filling turns a pending label into an item: you get to the label by scanning it or typing its number, the Fill window opens with the code locked and the draft filled in, and saving creates the item.

### 5.1 Getting to a label: scan or type

**Scanning** (any screen, View scan mode): a pending or not-printed code opens the Fill window (5.2) directly.

**Typing**: in the scan field (F2 / Mod+L), in **Open by Tag or Code** (Mod+O), or in **File → Fill Label…** (⇧⌘K / Ctrl+Shift+K, a small box with one field and the last 5 codes filled). Accepted forms, all meaning the same label:

| Typed | Read as |
| --- | --- |
| `HL-000612` | as is |
| `hl-000612`, `HL-612`, `hl612` | upper-cased, dash added, zero-padded → `HL-000612` |
| `612` or `000612` (number only) | the code with that number, whatever its prefix (7.2) |

**What happens, by the code's state:**

| State | Result |
| --- | --- |
| pending | Fill window opens |
| reserved (not printed) | "HL-000612 isn't recorded as printed. Fill it anyway?" · **Fill** marks it printed too |
| filled | Opens the item, with a small note "Filled from a pending label on 2026-12-12" |
| voided | "This label was thrown away on 2026-12-01 (misprinted)." Admins: **Bring back** |
| retired | As in `LABEL-REASSIGN.md` 6.4 |
| owned by an item that never was a pending label | Opens the item (normal SPEC behaviour) |
| never issued | "No label HL-009999 has been printed." |

**In other scan modes:**

| Mode | Scanning a pending label |
| --- | --- |
| Move (target location set) | Sets the label's **draft location** to the target, without making an item. Toast: "HL-000612 tagged at Rack A (still waiting to be filled) · Undo". |
| Fill, Tag & Place | Section 6 |
| Audit | "Unused label found" (4.3) |
| Status, Check out, Add to parent, Stock, Print, Link, Reassign | Error beep and a bar: "HL-000612 isn't an item yet · **Fill…**". Nothing else happens. |

### 5.2 The Fill window

The Add Item window (FIXES F-08, non-modal, several can be open), in "fill" mode:

- Title: **Fill HL-000612**.
- The code shows at the top, locked, with a label icon and a line: "From a pending label · printed 2026-12-12 · batch Order 1234".
- Everything in the draft is filled in: category and type, location (and rack U and face), name, manufacturer, model, serial, custom fields. The draft note becomes the item's first note. Draft photos become the item's photos.
- The rest of the form is the normal Add Item form: category-driven fields (F-01), required fields, autocomplete (F-07), pickers (F-05), new location (F-06).
- If the category's usual prefix differs from the label's ("This label says HL, Network cables usually get CBL"), a grey note says the label keeps HL. It's never blocked, because the label is already printed.
- A rack U from the draft is checked for overlap now, as for any item (SPEC 4.3). If it's taken, the field shows the error and the item in the way.

**Buttons:**

| Button | Keys | Does |
| --- | --- | --- |
| **Fill** | Mod+S | Create the item (5.3) and close |
| **Fill & Next** | Mod+Shift+Enter | Create the item, then clear the form and wait for the next label ("Scan or type the next label"), keeping category, type and location |
| **Save as Draft** | – | Save what's typed to the label's draft without creating an item, and close |
| **Cancel** | Esc | Close. If something was typed: "Keep what you typed as a draft?" · **Keep** · **Discard** |

### 5.3 What filling does

In one transaction (8.3): the item is created with the label's code (instead of a new number), the label row becomes `filled` with the new item's id, the code gets its first history row (`how_assigned = 'claimed'`), the item's label state becomes `printed` with the label's template and print date (LABEL-REASSIGN 2.3), and draft photos move to the item. The new item has the default status *In stock* (or whatever the user picked in the form).

Afterwards: a toast "HL-000612 is now Cisco SG350 · Open · Undo", the Pending Labels badge goes down by one, and the item appears in Items like any other.

### 5.4 Editing a draft

- **Edit Draft…** opens the same form, titled "Draft for HL-000612 (not an item yet)", with no required fields and no status or condition. **Save Draft** stores it, **Fill** turns it into an item from there.
- **Set Draft Fields…** on several selected labels sets the same category, type, location or note on all of them. Fields left empty aren't changed.
- **Clear Draft** empties it (asks first).

### 5.5 Keyboard-only flow

⇧⌘K → type `612` → Enter → the Fill window opens with the cursor in the first required field that's still empty → Tab through the fields (autocomplete takes Tab, F-07) → Mod+S. No mouse needed.

### 5.6 Filling into an existing item

For a label stuck on a device that's already in the inventory under another code (e.g. to replace a damaged label).

- **Fill Into Existing Item…** (context menu, or a choice at the top of the Fill window: **New item** / **Existing item**).
- This is `LABEL-REASSIGN.md` "claim existing" (its 5.2): the existing item takes the label's code, and its old code is retired or kept as a blank tag (its 3.4).
- If the label has a draft, a list asks which draft values to copy onto the existing item, field by field, each showing the item's current value next to the draft's. All unticked by default, except the location when the item has none.
- The label row becomes `filled` with that item.

## 6. Scan modes for many labels

Two new modes in the scan mode picker (SPEC 10.2), for labelling a lot of gear in one go.

### 6.1 Fill mode: label and record each device

For sitting at a desk with a pile of new gear: stick a label on, scan it, type the details, next.

- **Start**: scan mode picker → **Fill**, or **Fill These** on selected pending labels (they're queued in code order), or `inv scan --mode fill`.
- **Sticky fields** at the top of the scan screen, used for every label until changed: category + type, location (+ rack U and face if it's a rack), status. Each sticky field has a pin icon. Unpinned fields are cleared after each item.
- **Flow**: scan a pending label → a docked quick form opens beside the scan log (not a separate window), code locked, draft + sticky fields filled in, cursor in the first empty required field → **Fill** (Mod+S or Mod+Enter) → the item is created, the form clears, and the field waits for the next scan.
- **Scanning while the form has unsaved input**: the form isn't lost. A bar asks: "Save HL-000612 first?" · **Fill and continue** · **Save as draft and continue** · **Discard**.
- **Quick serial**: if the category has a serial field, a scan that isn't a label code (doesn't match any tag pattern) while the cursor is in a text field is typed into that field. That lets you scan the manufacturer's barcode for the serial number.
- **Queue** (when started from Fill These): the next label code shows as "Next: HL-000613". **Skip** moves on, leaving it pending.
- **Scanning other things**: an item's code opens the item read-only in the side panel ("already an item"). A voided or retired label: error beep and the reason. A location code: sets the sticky location.
- **Log**: every result is in the scan log (SPEC 10.2): "HL-000612 → Cisco SG350 ✔", with Undo on each row (7.5).
- **End**: Stop (Esc) shows a summary: "8 filled, 2 saved as drafts, 1 skipped".

### 6.2 Tag & Place mode: stick labels on now, type details later

For walking around the rack with a phone-sized amount of time: stick labels on everything, scan each label and the place it's in, and fill details later at a desk. **It never creates items.** It only writes drafts.

- **Start**: scan mode picker → **Tag & Place**, or `inv scan --mode tag-place`.
- **Flow**: scan a location (or rack U label, if racks have U labels) → it becomes the current place (shown big at the top) → scan pending labels one after another → each gets the current place as its draft location, plus the optional sticky category → scan another location to switch.
- **Rack U**: if the current place is a rack, a small U field next to it. Typing a U number before scanning a label sets the draft's U (and the face, front by default). Cleared after each label, because each device has its own U.
- **Note per label**: after a label scan, a one-line note field is focused for 3 seconds ("Dell box, left"). Typing keeps it open. A new scan saves it and moves on.
- **Photo**: on a machine with a webcam, **Add Photo** (Mod+P) after a scan takes one photo and attaches it to the draft (8.2).
- **A label that already has a draft location**: overwritten, with the old value in the log: "HL-000612 moved from Shelf 2 to Rack A".
- **Scanning an item's code** (already an item): "HL-000400 is an item. Move it here?" · **Move** · **Ignore** (Move is the normal Move mode).
- **Scanning a not-printed label**: it's marked printed (you're holding it) and handled normally.
- **End**: summary "14 labels tagged in 3 places" with **Fill Them Now** (opens Fill mode with these 14 queued).

### 6.3 Which mode when

| Situation | Use |
| --- | --- |
| One new device | Scan its label anywhere: Fill window (5.2) |
| A pile of new devices at the desk | Fill mode |
| Labelling an existing rack quickly, details later | Tag & Place, then Fill Them Now |
| A delivery of 20 identical disks | Fill mode with category, type, location and model pinned: only the serial changes |

## 7. Rules and edge cases

### 7.1 Codes never collide (MUST)

- Normal **Add Item** never takes a reserved, pending, voided or retired code. It always takes a new number past the sequence (SPEC 6.1), and the sequence was already advanced past every batch.
- Typing a code by hand into Add Item's tag field (if allowed): a pending code gives "HL-000612 is a printed label waiting to be filled. Fill it instead?" · **Fill** (switches to the Fill window, keeping what was typed). Any other used code is refused.
- CSV import (SPEC 11) with a tag column: a pending code is filled (the row becomes that label's item, logged as "filled by import"). Reserved, voided or retired codes: the row is rejected with the reason.
- A code exists as **either** an item's tag **or** a non-filled label row, never both (checked by invariant tests, 10.2).

### 7.2 Number only, several prefixes

Typing `612` when HL-000612 and CBL-000612 both exist: a small picker lists both with their state ("HL-000612 · waiting · draft: switch", "CBL-000612 · item: Patch cable 2 m"). Arrow keys + Enter. If only one is pending, it's preselected. Numbers are per prefix (SPEC 6.1), so this can happen.

### 7.3 Wrong prefix

The printed prefix can't change. If a CBL label ends up on a switch, fill it anyway (5.2 shows only a note), or void it and use an HL one. There's no "change prefix" action, because the sticker would no longer match the record.

### 7.4 Two people, one label

- The fill transaction locks the label row (`FOR UPDATE`) and checks its state is still `pending` (8.3). The second save gets: "carol filled HL-000612 a moment ago as Dell R720. Your input is kept: **Save as draft of another label…** · **Copy to new item** · **Discard**."
- Draft edits use optimistic locking on `draft_updated_at`: "bob changed this draft. **Reload** · **Overwrite**".
- Opening a label in a Fill window doesn't lock it. Two Fill windows for the same code in one app: the second one focuses the first.

### 7.5 Undo fill

For "I scanned the wrong sticker": the item is given back its blank state.

- Where: the toast's **Undo** (10 s), the scan log's Undo, Edit → Undo (Mod+Z) as the last action, or the item's **… → Undo Fill** (editor+, any time) while the item is "untouched".
- **Untouched** means: since the fill, the item has no new notes, photos, links, children, status changes, movements, check-outs, stock changes, or edits by another user. Edits by the same user within 10 minutes are allowed (fixing a typo is still part of filling).
- If it's not untouched: "HL-000612 has been used since it was filled (2 notes, 1 move). Use Reassign or Retire instead." (LABEL-REASSIGN).
- What undo does, in one transaction: the item's data goes back into the label's **draft** (so nothing typed is lost), photos move back to the label, the item is hard-deleted (it existed only seconds/minutes, and has no history beyond creation), the code's history row is removed, the label goes `filled → pending`. Activity keeps one line: "Fill of HL-000612 undone by alice".

### 7.6 Items that came from a label

- **Deleting or archiving the item** (SPEC 4.6): the label row stays `filled`, the code stays used. Restoring the item works as normal.
- **Reassigning its code** (LABEL-REASSIGN): the label row follows that doc's result: `retired`, or `pending` again if kept as a blank tag (2.2).
- **Reprinting the item's label** (SPEC 6.x) prints the full item template, not the blank one. The label row isn't changed (`filled` is final). LABEL-REASSIGN tracks `label_state`.

### 7.7 Lost, damaged and found labels

- **Void…** asks for a reason: *misprinted* · *damaged* · *lost* · *other* (with text). A voided code is never used again. Voiding a label with a draft asks first and keeps the draft in history.
- A voided label scanned later (it turned up after all): "This label was voided (lost) on 2026-12-01." Admins: **Bring back** → pending, draft restored.
- Audits (SPEC 7.5): scanning a pending label in an audit gives "Unused label found at Rack A" with **Fill…** · **Set draft location here** · **Void**. A pending label with a draft location in the audited place is **not** expected and not reported as missing (it isn't an item).

### 7.8 Reminders

| Reminder | When | Where |
| --- | --- | --- |
| Old labels | A pending label has waited more than `labels.stale_days` (default 30) | Dashboard card turns amber; weekly notification listing them (9.2) |
| Not printed | Reserved labels older than 1 day | Bar on the Pending Labels screen |
| Running low | Pending labels with **no draft** fewer than `labels.low_count` (default 10, 0 = off) | Notification: "Only 6 blank labels left · **Print more**" |

### 7.9 Other edges

- **Sequence numbers**: reserving N numbers uses the same `GET_LOCK`/`FOR UPDATE` path as Add Item, so a batch and a normal Add Item at the same time can't take the same number.
- **Batch of 1**: allowed ("print one blank label"). The DYMO prints it without the one-by-one window.
- **Pending label in a link** (FIXES F-04): not allowed. Links are between items. Link mode scanning one gives the 5.1 error.
- **Parent/child**: a draft can't have a parent or children. A "parent" hint can go in the note.
- **Permissions removed mid-fill**: the save fails with the normal permission error and the input is kept as a draft if the user still may edit drafts, else shown to copy.
- **Template deleted** after printing: the label keeps `template_id` (FK `ON DELETE SET NULL`) and shows "(deleted template)".

## 8. Data model, migration and transactions

Builds on `tag_pool` as extended by LABEL-REASSIGN (batch\_id, template\_id, returned\_from\_item\_id, returned\_at, voided\_at, voided\_reason). Check the real schema in the repo before writing the migration: column names below that already exist are reused, not added twice.

### 8.1 Tables

```sql
-- V__pending_labels_1_expand.sql
CREATE TABLE tag_batches (
  id            BINARY(16)   NOT NULL PRIMARY KEY,      -- UUIDv7
  prefix        VARCHAR(8)   NOT NULL,
  first_number  INT UNSIGNED NOT NULL,
  last_number   INT UNSIGNED NOT NULL,
  label_count   SMALLINT UNSIGNED NOT NULL,             -- may be < range (skipped codes)
  copies        TINYINT UNSIGNED NOT NULL DEFAULT 1,
  printer_id    BINARY(16)   NULL,                       -- NULL = 'none / mark as printed' or PDF
  template_id   BINARY(16)   NULL,
  draft         JSON         NULL,                       -- draft copied to every label (3.2)
  note          VARCHAR(255) NULL,
  created_by    BIGINT UNSIGNED NOT NULL,                -- auth.users.id (no FK across DBs)
  created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  cancelled_at  DATETIME(3)  NULL,
  FOREIGN KEY (printer_id)  REFERENCES printers(id)        ON DELETE SET NULL,
  FOREIGN KEY (template_id) REFERENCES label_templates(id) ON DELETE SET NULL
);

ALTER TABLE tag_pool
  ADD COLUMN state ENUM('reserved','pending','filled','voided','retired') NULL AFTER code,
  ADD COLUMN draft            JSON         NULL,
  ADD COLUMN draft_location_id BINARY(16)  NULL,   -- copy of draft.location_id, for filters + FK
  ADD COLUMN draft_updated_at DATETIME(3)  NULL,
  ADD COLUMN draft_updated_by BIGINT UNSIGNED NULL,
  ADD COLUMN printer_id       BINARY(16)   NULL,
  ADD COLUMN printed_at       DATETIME(3)  NULL,   -- first print
  ADD COLUMN last_printed_at  DATETIME(3)  NULL,
  ADD COLUMN print_count      SMALLINT UNSIGNED NOT NULL DEFAULT 0,
  ADD COLUMN filled_item_id   BINARY(16)   NULL,
  ADD COLUMN filled_at        DATETIME(3)  NULL,
  ADD COLUMN filled_by        BIGINT UNSIGNED NULL,
  MODIFY COLUMN voided_reason ENUM('misprinted','damaged','lost','retired','other') NULL,
  ADD COLUMN voided_note      VARCHAR(255) NULL,
  ADD INDEX ix_pool_state (state, prefix, number),
  ADD INDEX ix_pool_draft_loc (draft_location_id),
  ADD FOREIGN KEY (batch_id)          REFERENCES tag_batches(id) ON DELETE SET NULL,
  ADD FOREIGN KEY (draft_location_id) REFERENCES locations(id)   ON DELETE SET NULL,
  ADD FOREIGN KEY (filled_item_id)    REFERENCES items(id)       ON DELETE SET NULL,
  ADD FOREIGN KEY (printer_id)        REFERENCES printers(id)    ON DELETE SET NULL;

CREATE TABLE tag_pool_events (            -- the label's own history (4.2 "Filled and voided")
  id         BINARY(16)  NOT NULL PRIMARY KEY,
  code       VARCHAR(20) NOT NULL,
  from_state VARCHAR(10) NULL,
  to_state   VARCHAR(10) NOT NULL,
  reason     VARCHAR(40) NOT NULL,        -- 'batch','printed','fill','undo_fill','void','reassign',...
  item_id    BINARY(16)  NULL,
  detail     JSON        NULL,            -- e.g. the draft at void time
  user_id    BIGINT UNSIGNED NOT NULL,
  at         DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  INDEX ix_tpe_code (code, at)
);
```

- `voided_reason` gets the new value `'misprinted'`. The code reads enums as strings, so order doesn't matter there. Write the full list in the MODIFY so no existing value is lost.
- **Draft photos**: `attachments.owner_type` gets `'pending_label'`, with `owner_id` = the tag\_pool row id. They move to `'item'` on fill (8.3) and back on Undo fill (7.5).
- **Not** using a generated column for `draft_location_id`: the app writes it with the draft, so the FK can null it when a location is deleted (the JSON is then cleaned by the location delete service).

### 8.2 The draft JSON

```json
{
  "v": 1,
  "category_id": "0193…", "type_id": "0193…",
  "location_id": "0193…", "rack_u": 12, "rack_face": "front",
  "name": "Switch", "manufacturer": "Cisco", "model": "SG350-28", "serial": "FOC1234",
  "custom": { "<field_id>": "value" },
  "note": "Dell box, left"
}
```

- Ids, never names. Unknown keys are kept as they are (forward compatible). `v` is the format version.
- A draft is validated **loosely** on save (types and ids that exist), never for required fields. Full validation runs on Fill.
- A deleted category/type/field: the value shows as "(deleted)" in the Fill form and is dropped on fill.
- Max size 64 KB (the app refuses more).

### 8.3 Transactions

All in `LabelPoolService` (core), so desktop, CLI and agent behave the same. Each one writes `tag_pool_events` and the Activity log in the same transaction.

**Reserve batch** (3.3 step 1):

1. `SELECT … FROM tag_sequences WHERE prefix=? FOR UPDATE`.
2. Walk numbers from `next`, skipping any code found in `items.tag`, `tag_pool.code` or `asset_tag_history.code`, until N are found (max 5×N looked at, else error "too many used numbers in a row").
3. Insert the batch, insert N `tag_pool` rows (`state='reserved'`, `batch_id`, `draft` from the batch).
4. Set `next` past the last one. Commit.

**Printed** (per job, or per label for the DYMO): `UPDATE tag_pool SET state='pending', printed_at=COALESCE(printed_at, NOW(3)), last_printed_at=NOW(3), print_count=print_count+1, template_id=?, printer_id=? WHERE code IN (…) AND state IN ('reserved','pending')`. Run by whoever sees the job finish (desktop for local, agent for its printers).

**Fill** (5.3):

1. `SELECT … FROM tag_pool WHERE code=? FOR UPDATE`. Not `pending` (or `reserved`, 5.1) → abort with the state (7.4).
2. `ItemService.create(form, presetTag = code)` (the same code path as Add Item, with the tag given instead of drawn from the sequence; `TagService.assignPreset` checks the code is this label's).
3. Insert `asset_tag_history` (`how_assigned='claimed'`, open).
4. Set the item's `label_state='printed'`, `label_template_id`, `label_printed_at` from the label.
5. `UPDATE attachments SET owner_type='item', owner_id=? WHERE owner_type='pending_label' AND owner_id=?`.
6. Label row: `state='filled'`, `filled_item_id`, `filled_at`, `filled_by`, `draft=NULL`. (The draft is kept in the event's `detail`, for Undo fill.)
7. Commit. Then the UI refresh event (SPEC 9.x) for Items and Pending Labels.

**Fill into existing** (5.6): calls LABEL-REASSIGN's claim-existing transaction, then step 6 with that item.

**Undo fill** (7.5): lock the label and the item, check "untouched", restore the draft from the fill event, move attachments back, delete the history row and the item, label back to `pending`. Commit.

**Void / Bring back / Mark (not) printed / Cancel batch**: one `UPDATE … WHERE code IN (…) AND state IN (allowed from-states)`, the affected-row count checked against the request, events written.

### 8.4 Migrating existing data

Expand/contract (SPEC 3.x), two releases:

1. **Expand** (this release): add the columns above (`state` nullable). Backfill: rows with a claimed item → `filled` (+ `filled_item_id`), rows with `voided_at` → `voided`, rows marked printed → `pending`, the rest → `reserved`. Every existing blank tag becomes one batch per creation day (note "migrated"). The app reads and writes `state` from now on, and still writes the old flags.
2. **Contract** (next release, after every client updated): `state` NOT NULL, drop the old flag columns.

### 8.5 LABEL-REASSIGN's stateOf

The code-state lookup in LABEL-REASSIGN (its stateOf order table) reads `tag_pool.state` directly instead of working it out from flags:

| tag\_pool.state | stateOf result |
| --- | --- |
| reserved, pending | blank tag (claimable, 5.6) |
| filled | the item's code (look up the item) |
| voided | voided |
| retired | retired |
| no row | the item's code, history, or never issued (unchanged) |

## 9. CLI, notifications, permissions

### 9.1 CLI (`inv labels …`)

| Command | Does |
| --- | --- |
| `inv labels batch -n 50 [--prefix HL] [--printer zebra] [--template "Zebra – blank tag"] [--copies 1] [--category … --location …] [--note …] [--dry-run]` | Reserve and print (3.3). `--dry-run` prints the code range only. `--printer none` marks as printed. `--printer pdf --out labels.pdf` writes a PDF. |
| … on a DYMO | Prints one label, then `HL-000602 printed (3/10). Cut it, then press Enter [r=reprint, s=skip, q=stop]:` (3.6). Not a terminal (piped/cron): refuses with exit 2, "DYMO batches need someone to cut each label". |
| `inv labels ls [--state pending\|reserved\|all] [--batch ID] [--at LOCATION] [--older 30d] [--no-draft] [--json]` | List (default: pending) |
| `inv labels show HL-000612` | State, draft, print history, events |
| `inv labels fill HL-000612 [--name … --category … … same flags as inv add]` | Fill (5.3). Without enough flags and in a terminal: asks for required fields one by one, with the draft as defaults. `--into HL-000400` fills into an existing item (5.6). |
| `inv labels draft HL-000612 --location … --u 12 --note …` / `--clear` | Edit a draft |
| `inv labels void HL-000612… --reason damaged [--note …]` | Void |
| `inv labels unvoid HL-000612` | Bring back (admin) |
| `inv labels printed HL-000600..HL-000629` / `--not` | Mark (not) printed |
| `inv labels reprint HL-000612… [--printer …]` | Print again |
| `inv labels undo-fill HL-000612` | Undo fill (7.5) |
| `inv labels batches [--json]` / `inv labels batch-cancel ID` | Batches |
| `inv scan --mode fill` / `--mode tag-place` | The scan modes (6.1, 6.2) in the terminal |

- Code arguments accept the forms of 5.1 (`612`, `hl612`) and ranges `HL-000600..HL-000629`. An ambiguous number is an error that lists the matches (no picker in CLI).
- Exit codes: 0 done, 1 error, 2 usage, 3 wrong state (e.g. filling a voided label), 4 conflict (someone else filled it).
- `inv tag` (LABEL-REASSIGN) and `inv labels` don't overlap: `inv tag` is about codes on items, `inv labels` about labels that aren't items yet.

### 9.2 Notifications

Using the SPEC notification system (bell + optional e-mail digest):

| Event | To | Text |
| --- | --- | --- |
| Weekly, if any label is past `labels.stale_days` | editors | "9 labels waiting more than 30 days (oldest HL-000412, 64 days)" · Open |
| Running low (7.8) | editors, once until it's back above | "Only 6 blank labels left" · Print more |
| Batch print failed | the batch's creator | "Batch Order 1234: 0 of 50 printed (Zebra offline)" · Print again |
| Reserved for over 1 day | the batch's creator | "20 labels never printed" · Open batch |

Settings (**Settings → Labels → Pending labels**): `labels.blank_printer`, `labels.stale_days` (30), `labels.low_count` (10), default batch size (50), default template per printer.

### 9.3 Permissions

Uses the SPEC roles (viewer / editor / admin):

| Action | viewer | editor | admin |
| --- | --- | --- | --- |
| See Pending Labels, batches, history | ✔ | ✔ | ✔ |
| Print new batch, print again, mark (not) printed |  | ✔ | ✔ |
| Edit drafts, Tag & Place |  | ✔ | ✔ |
| Fill, Fill into existing |  | ✔ | ✔ |
| Undo fill (own, untouched) |  | ✔ | ✔ |
| Undo fill (someone else's) |  |  | ✔ |
| Void |  | ✔ | ✔ |
| Bring back a voided label, voided → reserved |  |  | ✔ |
| Cancel batch |  | own batch | ✔ |
| Change label settings |  |  | ✔ |

A viewer scanning a pending label sees its read-only details: "Waiting to be filled. Ask an editor to fill it."

## 10. SPEC changes, tests, build order, acceptance

### 10.1 Changes to other docs

| Doc / section | Change |
| --- | --- |
| SPEC 6.6 (blank tags) | Replaced by this doc. Leave a one-line pointer. |
| SPEC 6.1 (tag sequence) | Reserving skips codes in `tag_pool` too (it already does for items and history) |
| SPEC 6.7 (print jobs) | Targets can be `tag_pool` rows. Job completion calls `LabelPoolService.markPrinted`. DYMO jobs for labels are sent one at a time (3.6). |
| SPEC 7.5 (audits) | "Unused label found" problem type (7.7) |
| SPEC 10.1 (search) | "Pending labels" result group (4.3) |
| SPEC 10.2 (scan modes) | Fill and Tag & Place modes; pending-label behaviour in every other mode (5.1) |
| SPEC 11 (import) | Pending codes in a tag column are filled (7.1) |
| SPEC 12.4 (Labels screen) | "Tag pool" tab becomes a link to Pending Labels |
| Menus (Part C) | View → Pending Labels; File → Fill Label… (⇧⌘K / Ctrl+Shift+K, check it's free in M-shortcut table); Tools → Print New Labels… replaces Generate Blank Tags… |
| LABEL-REASSIGN | stateOf reads `tag_pool.state` (8.5); "keep as blank tag" sets `state='pending'` and writes a `tag_pool_events` row |
| FIXES | New item F-21 in batch 7, after F-20 |

### 10.2 Tests

**Unit (core):**

- Code parsing: every row of the 5.1 table, plus junk (`HL-`, `-612`, `HL-0000612` too long, lowercase prefixes, spaces).
- State machine: every allowed transition in 2.2 works, every other pair is refused (generated from the table, so a new row needs a test).
- Draft JSON: round-trip, unknown keys kept, deleted ids shown as "(deleted)", 64 KB limit.

**Integration (Testcontainers MySQL 8):**

- Reserve: two batches + one Add Item in parallel threads → no duplicate codes, no gaps except skipped ones.
- Reserve skips codes present in items, tag\_pool and history.
- Fill: two parallel fills of one label → one item, the other gets the conflict (7.4).
- Fill moves attachments; Undo fill moves them back and restores the draft exactly.
- Undo fill is refused after a note/move/link/etc. (each "touch" in 7.5 tested).
- Print job failure leaves rows reserved; success makes them pending; DYMO one-by-one marks each label as its job finishes.
- Migration (8.4) on a copy of a database with old-style blank tags: every row gets the right state, counts match.

**Invariants** (property-based, jqwik, random sequences of batch/print/fill/undo/void/reassign):

1. A code is never both an item's tag and a non-filled label.
2. Every `filled` row points at an item whose tag is that code, or whose history has it (after reassignment it's `retired` instead).
3. Pending labels are never in item queries (Items list, search item group, counts, reports, CSV).
4. Sequence `next` is greater than every reserved number.

**UI (AssertJ Swing):** Fill window keyboard flow (5.5); Fill mode queue; DYMO window Next is disabled until printed, Esc stops and leaves the rest reserved.

### 10.3 Build order

1. Migration expand + `LabelPoolService` (reserve, printed, void) + state machine tests.
2. Print path: blank templates, Zebra batch job, **DYMO one-by-one window** (3.6), PDF.
3. Pending Labels screen (Labels and Batches tabs), sidebar badge, exclusions from Items/search/dashboard (4.3).
4. Fill: code parsing, Fill window, fill transaction, toast + Undo fill.
5. Drafts: Edit Draft, Set Draft Fields, draft photos.
6. Scan modes: pending behaviour in existing modes, then Fill mode, then Tag & Place.
7. Fill into existing (needs LABEL-REASSIGN claim-existing done).
8. CLI `inv labels`, notifications, settings, permissions.
9. Migration contract (next release).

### 10.4 Acceptance checks

- [ ] Print 10 labels on the **DYMO**: each prints only after Next, every one can be cut before the next. Stop at 4: labels 5–10 are "Not printed".
- [ ] Print 50 on the Zebra in one go: 50 pending labels, none in Items, dashboard item count unchanged.
- [ ] Scan HL-000612 with nothing open: the Fill window opens with the code locked. Fill → the item is in Items, the label is gone from Pending.
- [ ] Type `612` in ⇧⌘K: same result. With two prefixes on 612: a picker.
- [ ] Tag & Place 5 labels in Rack A: no items created; Rack A shows "5 pending labels tagged here"; Fill Them Now fills all 5 with location prefilled.
- [ ] Undo fill right after: label pending again, draft holds everything typed, photos back.
- [ ] Two users fill the same label: one wins, the other keeps their input.
- [ ] Add Item never gets a pending number.
- [ ] Search "612": the label shows under "Pending labels", not as an item.
- [ ] Audit scan of a pending label: "Unused label found".
- [ ] Void with reason; scanning it again explains why; admin can bring it back.
- [ ] `inv labels batch -n 3 --printer dymo` asks to cut between labels; piped, it refuses.

### 10.5 Open questions

1. Should **Tag & Place** be usable from a phone later (a small web page or app)? Out of scope now (no web UI), but the service layer allows it.
2. Default printer for blank labels: Zebra (assumed). Change `labels.blank_printer` if not.
3. DYMO tape width for blank labels: 12 mm assumed (QR + code). 9 mm tape would need a code-only template.
