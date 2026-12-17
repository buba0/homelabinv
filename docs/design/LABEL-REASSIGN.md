# HomelabInv – Reassigning Printed Labels

Dec 9, 2026

## 1. Overview

This feature lets you take a label that is already printed and stuck on something, scan it, and make its code point to a different device. Typical reasons: the label went on the wrong device, a device was sold or scrapped and you want to reuse its sticker, two labels got swapped, or a device arrives that should take over another one's code.

### The core rule

**The code on the sticker moves. Everything else stays with its device.**

In HomelabInv every item has a permanent internal id (a UUID). The asset tag (`HL-000123`) is only the code printed on its label. Reassigning moves that code from one item to another. Each item keeps its own history, notes, photos, purchases, loans, links, location and status. Nothing is merged and nothing is deleted.

### Example

Mouse A has label `HL-000123`. You sold mouse A without its label and want to put that sticker on mouse B, which currently has tag `HL-000200`.

|  | Before | After |
| --- | --- | --- |
| Mouse A (sold) | `HL-000123` | `HL-000512`, a new code, marked "no label" |
| Mouse B | `HL-000200` | `HL-000123`, the reused sticker |
| Code `HL-000200` | B's code | **Retired**, or back in the blank-tag pool if you keep its sticker (section 3.4) |

Scanning `HL-000123` now opens mouse B. Mouse A's history still says it was `HL-000123` until today.

### How to use this doc

- Save it as `LABEL-REASSIGN.md` next to `SPEC.md` and `FIXES.md`. In `FIXES.md` it is item **F-20** (Inbox → plan, batch 7, after F-04 linked items).
- Tell Claude Code: *"Read SPEC.md, FIXES.md and LABEL-REASSIGN.md. The app exists. Implement LABEL-REASSIGN.md in the order of section 10.3. Run the tests after each step."*
- MUST = required, SHOULD = wanted, MAY = optional. Where this doc changes `SPEC.md`, section 10.1 lists the exact edits. Make them in the same change.
- It depends on these items from `FIXES.md`: F-05 (item pickers), F-16 (readable labels), F-18a (shared UI components). If those aren't done yet, use the existing equivalents and note it.

## 2. Concepts and rules

### 2.1 Words used in this doc

| Word | Meaning |
| --- | --- |
| **Code** | An asset tag value, e.g. `HL-000123` (SPEC 6.1). The QR on an item label holds exactly this (SPEC 6.2). |
| **Label** | The physical sticker with the code printed on it. |
| **Owner** | The item whose `asset_tag` currently equals the code. |
| **Old owner (A)** | The item that has the scanned code before the reassignment. |
| **New owner (B)** | The item that gets the scanned code. |
| **B's old code** | The code B had before. |
| **Retired code** | A code no item has any more and that is not in the blank-tag pool. Scanning it explains what happened to it (section 6.4). |
| **Blank-tag pool** | Pre-printed, unclaimed codes (SPEC 6.6, table `tag_pool`). |

### 2.2 Rules (MUST)

1. At any moment a code is in exactly one of these states: **owned** by one item, **unclaimed** in the pool, **retired**, **voided** (pool tag thrown away), or **never issued**. Never two at once. The service layer checks this in the same transaction as every change.
2. The sequence never hands out a number twice. This doesn't change. Reassignment only moves codes that already exist, and only when a person asks for it.
3. Every item always has a code (`items.asset_tag` stays `NOT NULL UNIQUE`). An item that gives its code away gets a fresh one from the sequence at the same moment.
4. Every change of ownership is written to `asset_tag_history` (section 7.1): which code, which item, from when, until when, why, by whom, in which reassignment.
5. Only item codes can be reassigned. Location codes are built from the location tree (SPEC 4.2), and connection labels (`C:…`) belong to a connection. Section 3.1 says what happens when one of those is scanned.
6. A reassignment is one database transaction. Either every part of it happens, or none does.
7. No data moves between items. History, notes, photos, purchases, loans, maintenance, links and children stay with their item.

### 2.3 Label state

Each item gets a **label state**, so the app knows whether the device's sticker matches its current code:

| State | Meaning | Shown as |
| --- | --- | --- |
| `none` | No label known for the current code | Grey chip **No label** on the item header |
| `printed` | A label for the current code was printed | No chip (normal) |
| `outdated` | The device carries the right code, but the label's other printed text (name, serial, date) belongs to the old owner | Amber chip **Label out of date · Reprint** |

- A finished print job (`label_jobs.status = 'printed'`) sets `printed`, the template used (`label_template_id`) and the time (`label_printed_at`) on every item it printed.
- A reassignment sets the states as section 4.5 describes.
- Users can set it by hand from the item's context menu (**Label ▸ Mark as printed / Mark as missing**), for labels printed outside the app or lost.
- A seeded saved view **Needs a label** lists active items (not sold, disposed or lost) with state `none` or `outdated`. **Print labels for all** in that view prints them in one job.

### 2.4 Change to SPEC 6.1

SPEC 6.1 says a tag is "never reused, even after delete". That becomes:

> The sequence never hands out a number twice. A code only changes owner when a user reassigns it on purpose (LABEL-REASSIGN.md). Every owner a code ever had is kept in `asset_tag_history`.

## 3. Every starting situation

What happens depends on three things: what the scanned code is now (3.1), who should get it (3.2), and what the old owner and the new owner's old code should become (3.3, 3.4). Section 3.5 decides whether the moved sticker's printed text still fits.

### 3.1 What the scanned code can be

Resolution uses the normal scan rules (SPEC 7.1, after normalising, e.g. `HL-123` → `HL-000123`), extended with the history table (section 7.1).

| The scanned code is… | Result |
| --- | --- |
| Owned by an **active** item (any status except sold, disposed, lost) | Normal reassignment. The user picks what happens to the old owner (3.3). |
| Owned by a **sold, disposed or lost** item | Allowed. The old owner gets a new code with label state `none`, no question asked. For **sold** items, a warning: "HL-000123 was sold with Mouse A on 2026-11-02. If the label is still on that device, two devices now carry this code." |
| Owned by a **deleted** item (soft delete, still restorable) | Allowed. The deleted item gets a new code. If it's restored later, it comes back with that new code. |
| **Unclaimed** in the blank-tag pool | Not a reassignment. The dialog switches to **Use this blank tag**: for a new item (Claim Tag, SPEC 6.6), or for an existing item (section 5.2). |
| **Voided** in the pool (thrown away) | Editors: refused, "This blank label was marked as thrown away on 2026-10-01." Admins: **Bring back and use**, which un-voids it and continues as unclaimed. |
| **Retired** (its owner gave it up in an earlier reassignment) | Editors: refused, showing who had it and when ("Retired 2026-12-09. Last on Mouse B, which is now HL-000123"). Admins: **Reuse this code**, for when the sticker was kept after all. |
| **Never issued**, but in HomelabInv format (e.g. printed by an old system, or a number the sequence skipped) | Editors: refused, "This code was never issued by HomelabInv." Admins: **Adopt this code**, allowed only if it is in no state at all. If its number is at or above the sequence's next value, the sequence moves past it so it's never handed out again. |
| A **location code** | Refused: "Location labels follow their location. To use this label elsewhere, move or rename the location (SPEC 4.4)." |
| A **connection label** (`C:…`) | Refused: "Cable labels belong to a connection. Print a new one for the new connection." |
| A serial number or MAC that matches an item | Refused: "That's the serial number of Mouse A, not a HomelabInv label. Scan the label, or pick Mouse A and use Reassign Label from its menu." |
| Anything else | Refused: "Not a HomelabInv label." |

### 3.2 Who can get the code (new owner B)

| B is… | Allowed? |
| --- | --- |
| An existing active item (any status except sold, disposed, lost) | Yes |
| A consumable stock line (e.g. a bin of cage nuts) | Yes. Consumables have codes too. |
| A **new item** | Yes. Add Item opens with the code filled in and locked ("From label HL-000123"). The reassignment happens when the item is saved. Closing Add Item without saving changes nothing. |
| The same item as A | Refused: "This label already belongs to Mouse A." |
| A sold, disposed or lost item | Refused: "Mouse C is marked as sold. Change its status first if it's back." |
| A deleted item | Refused: "Restore Mouse C first." |
| A's parent or child, or an item linked to A | Yes. The relationships don't change. |

### 3.3 What happens to the old owner (A)

| A is… | Choices | Default |
| --- | --- | --- |
| Active | **Give A a new code**: the next code from the sequence, label state `none`, and an offer to print its label right after (4.5). · **Swap**: A takes B's old code. Only when B is an existing item. The dialog then says to move B's old sticker onto A. | New code |
| Sold, disposed, lost or deleted | None. A always gets a new code, label state `none`, and no label is offered. | – |

With a new code, A keeps its own prefix rule: the category's `tag_prefix`, else the global prefix (SPEC 6.1).

### 3.4 What happens to B's old code

Only when B is an existing item and the user didn't choose Swap.

| Choice | Effect | When to use |
| --- | --- | --- |
| **Retire it** (default) | The code becomes retired (2.1). The dialog reminds the user to peel the old sticker off B. | The old sticker gets thrown away (usual) |
| **Keep the sticker as a blank tag** | The code goes back into the blank-tag pool as unclaimed, marked "returned from Mouse B". It can then be put on something else like any pre-printed tag. | The old sticker comes off cleanly and only shows the code and QR (a tag-only or blank-tag template) |

If B's old label printed more than the code (name, serial), the dialog warns under the second choice: "This label also shows Mouse B's name and serial. As a blank tag it would show the wrong details."

### 3.5 Does the moved sticker's text still fit?

The sticker now on B was printed for A. If its template printed only the code and QR, it fits B perfectly. If it printed A's name, serial or purchase date, those are now wrong.

- The app finds the template from the last printed job for that code (the old owner's `label_template_id`, section 2.3).
- **Fits** when that template's layout uses no placeholders other than `asset_tag` and `qr` (checked by `LabelTemplate.usesOnlyCode()`). The built-in "DYMO – tag only", "Zebra – blank tag" and "DYMO – text tag" templates fit.
- **Doesn't fit** for any other template, and when the template is unknown (printed before label tracking existed, or outside the app). Unknown is treated as "doesn't fit", to be safe.
- Result: B's label state becomes `printed` if it fits, `outdated` if not, and the confirmation offers a reprint (4.5).
- If that last job printed more than one copy, the dialog warns: "2 copies of this label were printed. Make sure the other one isn't on another device."

## 4. Desktop flow

### 4.1 Where it starts

| Entry point | Starts with | Notes |
| --- | --- | --- |
| **Tools → Reassign Label…** | Nothing filled in. The scan field has focus. | The general way: scan a label, then choose who gets it |
| **Item → Label ▸ Give This Label to Another Item…** | Step 1 filled with the open or selected item as A | When you're looking at the item that has the label |
| **Item → Label ▸ Put an Existing Label on This Item…** | Step 2 filled with the open or selected item as B, scan field focused for the label | When you're looking at the item that should get the label |
| Same two entries in the item context menu (SPEC M7.3, **Label ▸**) | As above |  |
| **Scan → Reassign Mode** (⇧⌘0 / Ctrl+Shift+0) | Section 5.3 | For many labels in a row |
| Scanning an unclaimed or retired code anywhere | An info bar offers **Reassign…** or **Use this blank tag…** | So people find the feature when they need it |
| CLI `inv tag reassign` / `inv tag swap` | Section 8 |  |

The **Label ▸** submenu also holds **Print Label…**, **Mark as Printed**, **Mark as Missing** (2.3) and **Code History** (section 9.3).

### 4.2 The Reassign Label dialog

One window (non-modal, F-08 style) with three numbered steps stacked top to bottom. Each step unlocks when the one above is valid. Mod+Enter confirms once everything is valid.

**Step 1 · The label**

- A scan field (B-02 scan target, focused on open). Typing works too, and the usual normalising applies.
- Below it, a card for what the code is now (3.1): photo or icon, name, code, status chip, location, label state, and "Label printed 2026-10-14 with DYMO – item" (or "Label print not recorded").
- Refusals from 3.1 show here in a red message bar, with the admin options as buttons when the user is an admin.

**Step 2 · Who gets this label**

- Two choices: **An existing item** (an `ItemPicker`, F-05, that also accepts scanning B's own current label) or **A new item**.
- For an existing item: a card like step 1's for B, including B's current code and its label's template.
- Refusals from 3.2 show here.

**Step 3 · Details**

- **The old owner (Mouse A)**: radio buttons from 3.3. Hidden when A is sold, disposed, lost or deleted (only a line: "Mouse A will get a new code, HL-000512"). The new code shown is a preview. The real one is taken when confirming.
- **Mouse B's old code (HL-000200)**: radio buttons from 3.4, hidden when Swap is chosen or B is new.
- **Printing afterwards** (checkboxes, ticked by default when they apply): "Print a label for Mouse A's new code" (A active and given a new code) · "Reprint the label for HL-000123 with Mouse B's details" (the moved sticker doesn't fit, 3.5) · in Swap mode, the same check for both stickers.
- **Reason** (optional, one line, stored in history): e.g. "Label was on the wrong mouse".
- **Warnings**: every warning from 3.1–3.5 in an amber bar. The sold-item warning (two devices may carry the code) also needs a tick in **I understand** before the Reassign button enables.

**Bottom**: a plain-language summary that updates live (4.3), then **Cancel** and **Reassign** (the default button).

If an edit window for A or B has unsaved changes, Reassign is disabled with "Save or close the open edit window for Mouse A first". Edit windows without changes reload automatically after the reassignment.

### 4.3 The summary

Built from the choices, in short numbered lines:

```text
1. HL-000123 moves from Mouse A (sold) to Mouse B.
2. Mouse A gets the new code HL-000512 (no label needed, it's sold).
3. HL-000200, Mouse B's old code, is retired. Peel that label off Mouse B.
4. The HL-000123 label shows Mouse A's name and serial. A new one will be printed for Mouse B.
Notes, photos, history and everything else stay with each mouse.
```

Swap example:

```text
1. Mouse A and Mouse B swap codes: Mouse A becomes HL-000200, Mouse B becomes HL-000123.
2. Swap the stickers too: put HL-000200 on Mouse A and HL-000123 on Mouse B.
   (If the stickers were already on the wrong mice, leave them where they are.)
3. Both labels show only the code, so no reprint is needed.
```

### 4.4 After confirming

1. The transaction runs (section 7.3). On a conflict (someone else changed A or B meanwhile) nothing changes, and the dialog says what changed and offers **Reload and try again**.
2. A toast: "HL-000123 now belongs to Mouse B · Undo" (section 9.1).
3. Every open screen showing A or B refreshes: lists, item screens, the rack view, audit windows.
4. The dialog turns into a short **To do** list with the physical steps, in order, each with a checkbox for the user's own tracking (not saved, not required):
   - "Peel HL-000200 off Mouse B" (if retired or returned to the pool)
   - "Stick HL-000123 on Mouse B" (if it isn't there already)
   - "Stick the new HL-000512 label on Mouse A" (when printed)
5. If any printing box was ticked, the print dialog (SPEC 6.7) opens with exactly those items, each with its category's default template for the chosen printer. Their label states update when the job finishes (2.3).
6. Buttons: **Reassign another** (clears the dialog, keeps it open) and **Close**.

### 4.5 Label states after a reassignment

| Item | New label state |
| --- | --- |
| A with a new code, active | `none` until its new label is printed |
| A with a new code, sold/disposed/lost/deleted | `none` (and it doesn't appear in **Needs a label**, which only lists active items) |
| B with the moved sticker | `printed` if the sticker fits (3.5), else `outdated` until reprinted |
| A and B after a swap | Each one `printed` or `outdated` by the same fit rule, for the sticker it receives |
| A code put back in the pool | Pool entries have no label state. The pool shows "returned from Mouse B" and the template it was printed with. |

## 5. Swapping, blank tags, and many labels at once

### 5.1 Swapping two labels

For two labels that ended up on each other's devices.

- **Tools → Swap Labels…** opens a short dialog: scan label 1, scan label 2. It's the same as the Reassign dialog with Swap chosen, but quicker.
- Both codes must be owned by **active** items. If either owner is sold, disposed, lost or deleted, the dialog refuses and points to Reassign Label instead.
- One question: **Where are the stickers?**
  - **Already on the right devices, fix the records only** (default): the usual case. The stickers stay where they are and the codes follow them.
  - **I'll swap the stickers too.**
- The fit check (3.5) runs for both stickers, and offers reprints where the text doesn't fit.
- Recorded as one reassignment of mode `swap` in history (section 7.1).

### 5.2 Putting a blank tag on an existing item

When the scanned code is unclaimed in the pool (3.1), the dialog switches to **Use this blank tag**:

- **For a new item**: the existing Claim Tag flow (SPEC 6.6).
- **For an existing item B**: B gets the pool code. The pool entry becomes claimed by B (`claimed_item_id`, `claimed_at`). B's old code is retired or returned to the pool, as in 3.4.
- B's label state follows the fit rule (3.5), using the template the pool batch was printed with (usually a blank-tag template, so it fits).
- Recorded in history as mode `claim_existing`.

This is also the way to relabel a device whose label got damaged: put a fresh pre-printed tag on it and scan.

### 5.3 Reassign scan mode

For moving many labels in one go, e.g. relabelling a box of mice.

**Setting up**: **Scan → Reassign Mode** (⇧⌘0 / Ctrl+Shift+0). A bar under the toolbar sets the defaults once for the whole session:

- Old owner: **new code** (Swap isn't offered in scan mode, because it needs a person to check both stickers).
- New owner's old code: **retire** or **back to the pool**.
- Print afterwards: **collect labels to print at the end** (default) or **don't print**.

**Each reassignment is two scans**, with a large banner so the order can't be mixed up:

1. Banner "Step 1 of 2 · Scan the label to move" → scan the label (code X). A short high beep.
2. Banner "Step 2 of 2 · Scan the device's current label, or press F4 to pick it" → scan B's own current label (code Y), or pick B. A rising two-tone beep, and the reassignment happens at once with the bar's defaults.

- If B has no label yet (a brand new device), press **Mod+N** at step 2: Add Item opens with code X locked in. Saving it completes the pair.
- **Esc** cancels a half-done pair. Scanning the same code at both steps, or a code that isn't owned by an active item at step 2, gives a low error beep and the banner stays on that step.
- Anything that would need a decision in the dialog (a sold old owner, an admin-only case from 3.1, a refused target from 3.2) opens the full Reassign dialog for that pair instead of guessing.
- Every finished pair is added to a list beside the banner: `HL-000123 → Mouse B · HL-000200 retired · Mouse A is now HL-000512`, with an **Undo** button per row (9.1).
- **Finish** (or leaving the mode) shows a summary ("7 labels moved") and, if printing was collected, opens the print dialog with every item that now needs a label: old owners with new codes (active ones only), and new owners whose moved sticker doesn't fit.

## 6. Side effects across the app

Most of the app refers to items by id, so a code change doesn't touch it. The places below refer to items **by code text**, and each needs handling (MUST).

### 6.1 Mentions in notes

**Problem**: notes link items by writing `#HL-000123` (SPEC 9.1). If links resolve the text when shown, a note about mouse A would start pointing to mouse B.

**Fix**:

- When a note is saved, each `#CODE` is resolved to the item that owns it **at that moment** and stored in a new table `note_mentions (note_id, item_id, code_at_save)`.
- Rendering uses the stored item, and shows that item's **current** code. The tooltip says "Written as HL-000123" when it differs.
- The note text itself is left as typed.
- **Migration**: one pass over all existing notes fills `note_mentions`. Do this before any reassignment can exist, so the mapping is exact.
- Mentions typed after a reassignment resolve to the code's owner at save time, like any other.

### 6.2 Print jobs waiting in the queue

**Problem**: a queued job already holds the rendered label (SPEC 6.7). If it prints after the reassignment, it prints the old details with that code.

**Fix**: in the same transaction, every job with status `queued` whose `target_ids` include A or B is set to `cancelled` with the error "Cancelled: label code changed". The result screen lists them with **Print again**, which renders them fresh. Jobs already `claimed` (printing right now) can't be stopped: the dialog warns "A label for Mouse A is printing on DYMO LM280 right now. It will show the old code."

### 6.3 Scans waiting to be sent

**Problem**: scans made while the database was down are replayed later (SPEC 7.6). A scan of `HL-000123` made before a reassignment would hit the new owner.

**Fix**: each waiting scan stores its time. On replay, if `asset_tag_history` shows the code changed owner after that time, it isn't applied automatically: "HL-000123 was reassigned after this scan. Apply it to Mouse A (owner at scan time), to Mouse B (owner now), or skip it?"

### 6.4 Scanning a retired code

Anywhere and in any scan mode, a retired code resolves to a new scan result, `RetiredCode`:

- Info bar: "HL-000200 was retired on 2026-12-09. It was on Mouse B, which is now HL-000123. Peel this label off." · **Open Mouse B** · **Reuse this code…** (admins, 3.1).
- In **audit** mode it's listed under a new problem type, "Old label found", and the audit summary counts them. Audits store item ids, so an audit running across a reassignment still matches the right items.
- In Move, Status, Print and the other modes it does nothing except show the bar and the error beep.

### 6.5 Search and filters

- Global search for a code shows its current owner first, then a second line from history: "Formerly on Mouse A (until 2026-12-09)".
- New filter `code-history:HL-000123` lists every item that ever had the code.
- The Items table gets an optional column **Previous codes**.

### 6.6 Saved views

**Problem**: a saved view's query can contain codes (`parent:HL-000123`, `linked:HL-000123`).

**Fix**: after a reassignment, the result lists saved views whose query contains the old owner's code or B's old code: "1 saved view mentions HL-000123: Mouse spares" · **Update to Mouse A's new code** · **Leave as is**.

### 6.7 CSV import and export

- Export gets two optional columns: `previous_codes` and `exported_at` (the export time, same value on every row).
- Import matches rows by code (SPEC 13.5), so an old file could update the wrong item. The dry run checks each code against history. If the code changed owner after the file's `exported_at` (or, without that column, after a date the user enters in the wizard), the row is an error: "HL-000123 changed owner on 2026-12-09, after this file was exported." The user can choose **Match the current owner** for those rows.

### 6.8 Webhooks, history, notifications

- New webhook event `item.code_reassigned` (SPEC 13.2), payload: `{"code", "mode", "from_item": {"id", "name", "new_code"}, "to_item": {"id", "name", "old_code"}, "old_code_fate", "actor", "reason"}`.
- History events on both items, action `code_reassigned` (readable as "Label code moved", F-16).
- No notification by default.

### 6.9 Things that need no change

These refer to items by id and keep working as they are: history, notes (their owner), attachments, links (F-04), parent/child, rack positions, interfaces and connections, purchases, maintenance, loans, RMA cases, audit scans, `label_jobs.target_ids`, notifications. Labels printed in the past, printouts and exports outside the app will still show old codes. The confirmation says so in one line when A is active.

## 7. Data model, migration, transaction

### 7.1 Schema (one new Flyway migration, expand-only)

```sql
-- Label state on items (2.3)
ALTER TABLE items
  ADD label_state ENUM('none','printed','outdated') NOT NULL DEFAULT 'none',
  ADD label_template_id BINARY(16) NULL,
  ADD label_printed_at DATETIME(6) NULL,
  ADD CONSTRAINT fk_items_label_tpl FOREIGN KEY (label_template_id)
      REFERENCES label_templates(id) ON DELETE SET NULL;

-- Every owner a code ever had. No FK to items: history must outlive a purged item.
CREATE TABLE asset_tag_history (
  id BINARY(16) PRIMARY KEY,
  asset_tag VARCHAR(20) NOT NULL,
  item_id BINARY(16) NOT NULL,
  item_name VARCHAR(120) NOT NULL,          -- name at the time, for display after a purge
  assigned_at DATETIME(6) NOT NULL,
  unassigned_at DATETIME(6) NULL,           -- NULL = current owner
  how_assigned ENUM('created','claimed','reassigned','swapped','claimed_existing',
                    'adopted','reused','new_code','migration') NOT NULL,
  how_unassigned ENUM('reassigned','swapped','claimed_existing','undone') NULL,
  reassignment_id BINARY(16) NULL,
  open_tag VARCHAR(20) GENERATED ALWAYS AS (IF(unassigned_at IS NULL, asset_tag, NULL)) STORED,
  UNIQUE KEY uq_open_tag (open_tag),        -- at most one current owner per code
  KEY ix_tag_time (asset_tag, assigned_at),
  KEY ix_item (item_id)
);

-- One row per reassignment (what was asked and done)
CREATE TABLE tag_reassignments (
  id BINARY(16) PRIMARY KEY,
  mode ENUM('move','swap','claim_existing','adopt','reuse') NOT NULL,
  code VARCHAR(20) NOT NULL,                 -- the scanned code
  from_item_id BINARY(16) NULL,              -- A (NULL for claim_existing, adopt, reuse)
  from_item_new_code VARCHAR(20) NULL,       -- A's new code (move) or B's old code (swap)
  to_item_id BINARY(16) NOT NULL,            -- B
  to_item_old_code VARCHAR(20) NULL,         -- NULL when B was created by this reassignment
  to_item_old_code_fate ENUM('retired','pool','swapped') NULL,
  to_item_was_new BOOLEAN NOT NULL DEFAULT FALSE,
  reason VARCHAR(200) NULL,
  actor_id BINARY(16) NULL,
  source ENUM('desktop','cli','agent','import','system') NOT NULL,
  host VARCHAR(80) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  undone_at DATETIME(6) NULL,
  undone_by BINARY(16) NULL,
  before_state JSON NOT NULL,                -- codes, label states, pool rows before; used by undo (9.1)
  KEY ix_code (code), KEY ix_from (from_item_id), KEY ix_to (to_item_id)
);

-- Blank-tag pool: room for returned and retired stickers
ALTER TABLE tag_pool
  MODIFY batch_id BINARY(16) NULL,           -- returned codes don't come from a print batch
  ADD template_id BINARY(16) NULL,           -- template the sticker was printed with
  ADD returned_from_item_id BINARY(16) NULL,
  ADD returned_at DATETIME(6) NULL,
  ADD voided_at DATETIME(6) NULL,
  ADD voided_reason ENUM('damaged','lost','retired','other') NULL;

-- Note mentions by item, not by code text (6.1)
CREATE TABLE note_mentions (
  note_id BINARY(16) NOT NULL,
  item_id BINARY(16) NOT NULL,
  code_at_save VARCHAR(20) NOT NULL,
  PRIMARY KEY (note_id, item_id, code_at_save),
  KEY ix_item (item_id),
  FOREIGN KEY (note_id) REFERENCES notes(id) ON DELETE CASCADE
);
```

**How a code's state is worked out** (`TagService.stateOf(code)`, checked in this order):

| Order | Test | State |
| --- | --- | --- |
| 1 | An item has `asset_tag = code` | owned (by that item, active / archived / deleted) |
| 2 | `tag_pool` row, `claimed_item_id IS NULL`, `voided = FALSE` | unclaimed |
| 3 | `tag_pool` row, `voided = TRUE`, `voided_reason = 'retired'` | retired |
| 4 | `tag_pool` row, `voided = TRUE`, other reason | voided |
| 5 | `asset_tag_history` has rows for the code (none open) | retired |
| 6 | Valid format, nothing above | never issued |

Two rules keep this consistent, checked in Java in every transaction that touches codes: a code is never both owned and unclaimed, and every owned code has exactly one open history row.

**New-code rule** (extends SPEC section 3, rule 6): when taking a number from the sequence, skip any code found in `items`, `tag_pool` **or** `asset_tag_history`.

### 7.2 Migration

One Flyway SQL migration for the schema above, then Java migrations (Flyway `BaseJavaMigration`) for the data:

1. **History backfill**: one open row per existing item (soft-deleted included): `assigned_at = items.created_at`, `how_assigned = 'migration'`, `item_name = items.name`.
2. **Label state backfill**: for every finished job (`label_jobs.status = 'printed'`), expand `target_ids` and set those items to `printed` with the job's template and `finished_at`. The newest job wins.
3. **Note mentions backfill**: parse every note body for `#CODE` and fill `note_mentions` with the current owners. No reassignment exists yet, so this mapping is exact.
4. **Pool templates**: fill `tag_pool.template_id` from the job that printed each batch, where it can be found.

Print jobs older than 30 days are deleted (SPEC 6.7), so many labelled items will come out as `none`. The first time an admin opens the app after the upgrade, a one-time prompt says: "212 active items have no recorded label print. Mark them all as labelled?" · **Mark all** · **Review the list** (opens the **Needs a label** view) · **Later**.

### 7.3 The transaction (`TagService.reassign`)

The dialog collects a `ReassignRequest` (mode, scanned code, A's id if any, B's id or new-item data, the choices from 3.3 and 3.4, reason, printing choices) plus the `version` of A and B that the user saw. Then, in **one** transaction (`READ COMMITTED`):

**1. Lock, always in this order** (the same order as item creation, to avoid deadlocks):

```sql
SELECT next_val FROM sequences WHERE name = 'asset_tag' FOR UPDATE;      -- only if a new code is needed
SELECT id, asset_tag, status, deleted_at, version, label_state, label_template_id, label_printed_at
  FROM items WHERE id IN (?, ?) ORDER BY id FOR UPDATE;                  -- A and B
SELECT * FROM tag_pool WHERE asset_tag IN (?, ?) FOR UPDATE;             -- codes involved, if in the pool
```

**2. Check again inside the transaction**: the scanned code's state (7.1) is still what the dialog showed, A still owns it, both versions match, and every rule in 3.1 and 3.2 still holds. Any difference → roll back and return `ConflictException` with what changed.

**3. Take A's new code** if one is needed (new-code rule, 7.1), and advance the sequence.

**4. Change the codes.** `items.asset_tag` is `UNIQUE`, and MySQL checks that row by row, so the order matters:

| Mode | Steps |
| --- | --- |
| move | (a) A gets its new code: `UPDATE items SET asset_tag = :aNew, label_state = 'none', label_template_id = NULL, label_printed_at = NULL, version = version + 1 WHERE id = :A AND version = :vA` · (b) B gets the scanned code, with label state from 3.5 and A's old template and print time: `… WHERE id = :B AND version = :vB` · (c) B's old code: retired or returned to the pool (step 5) |
| move to a new item | (a) as above · (b) `INSERT` the new item with the scanned code, through the normal create path (validation, history, custom fields) |
| swap | (a) A gets a temporary code `~` + the first 12 hex digits of the reassignment id (13 characters, never matches the code format, never visible outside the transaction) · (b) B gets A's old code · (c) A gets B's old code. Each step bumps `version`. |
| claim\_existing | (a) B gets the pool code · (b) B's old code: step 5 |
| adopt / reuse | As claim\_existing, with a code that isn't in the pool. **Adopt**: if its number is ≥ `next_val`, set `next_val = number + 1`. |

Every `UPDATE` must report exactly 1 changed row. Anything else → roll back with `StaleDataException`.

**5. Pool rows:**

- The scanned code came from the pool (claim\_existing): set `claimed_item_id = :B`, `claimed_at = now`.
- A's old code had a pool row claimed by A (move): set `claimed_item_id = :B`. In a swap, first set both rows' `claimed_item_id` to `NULL`, then set them crosswise (the column is `UNIQUE`).
- B's old code **returned to the pool**: if a row exists, set `claimed_item_id = NULL`, `returned_from_item_id = :B`, `returned_at = now`, `template_id` = B's old label template. Else `INSERT` a row with `batch_id = NULL` and the same values.
- B's old code **retired**: if a pool row exists, set `claimed_item_id = NULL`, `voided = TRUE`, `voided_reason = 'retired'`, `voided_at = now`. Else nothing (history alone marks it retired).

**6. History:**

```sql
UPDATE asset_tag_history SET unassigned_at = :now, how_unassigned = :how, reassignment_id = :rid
 WHERE open_tag IN (:codesThatChangedOwner);
INSERT INTO asset_tag_history (…) VALUES (…);   -- one open row per new (code, owner) pair
```

The unique `open_tag` key makes the database itself refuse two current owners for one code.

**7. Everything else, same transaction:**

- Insert the `tag_reassignments` row.
- Write `history_events` on A and B (action `code_reassigned`, `changes` with codes, mode, fate, reason, `reassignment_id`). Webhooks pick this up through their outbox (SPEC 13.2).
- Cancel queued print jobs for A or B (6.2).

**8. Commit.** Any exception at any step rolls everything back. The dialog shows the message and keeps the user's choices, so they can retry.

Other machines notice through their usual `version` checks (SPEC 12.5) and reload.

### 7.4 Code layout

```text
core/.../service/TagService.java          stateOf, reassign, swap, claimExisting, adopt, reuse, undo
core/.../service/ReassignRequest.java     record + validation
core/.../service/ReassignPlan.java        what will happen, built before confirming (drives the summary, 4.3)
core/.../repo/TagHistoryDao.java          asset_tag_history, tag_reassignments
core/.../repo/NoteMentionDao.java
core/.../label/LabelTemplate.java         + usesOnlyCode()
core/.../scan/ScanService.java            + RetiredCode result (6.4)
desktop/.../tags/ReassignLabelWindow.java, SwapLabelsDialog.java, ReassignScanMode.java, CodeHistoryPanel.java
cli/.../commands/TagCommand.java          inv tag reassign | swap | history | state
```

`ReassignPlan` is built by the same code that runs the transaction, in a read-only dry-run mode, so the summary the user confirms is exactly what will happen.

## 8. CLI

All commands use the same `TagService` and the same rules. Without `--yes` they print the plan (the summary from 4.3) and ask `Reassign? [y/N]`. With `--json` they print the plan or result as JSON and never ask (so `--json` without `--yes` only shows the plan, a dry run).

| Command | What it does |
| --- | --- |
| `inv tag state HL-000123` | Shows the code's state (7.1): owner, or pool / voided / retired / never issued, with dates |
| `inv tag history HL-000123` | Every owner the code ever had, newest first: item, from, until, how |
| `inv tag history --item HL-000512` | Every code that item ever had |
| `inv tag reassign HL-000123 --to HL-000200` | Move the code to the item that now has `HL-000200` (B can also be given by serial or MAC, as everywhere in the CLI) |
| `inv tag reassign HL-000123 --to-new --cat Mouse --name "Logitech M705" --loc HOME-OFFICE` | Move the code onto a new item (takes the same options as `inv add`) |
| `inv tag swap HL-000123 HL-000200 [--stickers-already-swapped]` | Swap two codes (5.1). `--stickers-already-swapped` is the default answer to "where are the stickers". |
| `inv tag claim HL-000600 --item HL-000200` | Put an unclaimed pool code on an existing item (5.2) |
| `inv tag adopt HL-001500 --item HL-000200` / `inv tag reuse …` | Admin cases from 3.1 |
| `inv tag undo <reassignment-id>` | Undo a reassignment (9.1). The id is printed after every reassignment and by `inv tag history`. |

**Options for reassign, claim, adopt, reuse:**

| Option | Values | Default |
| --- | --- | --- |
| `--old-owner` | `new-code` · `swap` | `new-code` |
| `--old-code` (B's old code) | `retire` · `pool` | `retire` |
| `--reason "…"` | free text, max 200 characters | none |
| `--print` | Print the labels that need it afterwards (4.4 step 5), on the default printer | off |
| `--printer "DYMO LM280"` | Printer for `--print` | default printer |
| `--accept-warnings` | Needed with `--yes` when the plan has a warning that the dialog would ask to tick (the sold-item warning) | off |
| `--yes` | Don't ask | off |

**Exit codes** (on top of SPEC 11.1): `0` done · `2` refused by a rule, the message says which (3.1, 3.2) · `3` code or item not found · `5` conflict (someone changed A or B meanwhile) · `9` a warning needs `--accept-warnings`.

**Example:**

```text
$ inv tag reassign HL-000123 --to HL-000200 --reason "sold A without the label"
1. HL-000123 moves from Mouse A (sold) to Mouse B.
2. Mouse A gets the new code HL-000512 (no label needed, it's sold).
3. HL-000200, Mouse B's old code, is retired. Peel that label off Mouse B.
4. The HL-000123 label shows Mouse A's name and serial. Reprint it with --print.
! HL-000123 was sold with Mouse A on 2026-11-02. If the label is still on that device,
  two devices now carry this code.
Reassign? [y/N] y
Done. Reassignment 0193a7c2-…  (undo: inv tag undo 0193a7c2-…)
```

**Scanning from a terminal**: `inv scan --mode reassign` works like 5.3: it reads pairs of lines (label, then the device's current label) from stdin, applies the defaults given by `--old-code` and `--print`, and stops with an error on anything that would need a decision.

## 9. Undo, permissions, history

### 9.1 Undo

- **Right after**: the toast's **Undo**, **Edit → Undo Reassign Label** (SPEC M6.4), or the row's **Undo** in Reassign scan mode.
- **Later**: **Undo this reassignment** in the code's history (9.3), or `inv tag undo <id>`.
- **What undo does**: puts every code, label state and pool row back as recorded in `tag_reassignments.before_state`. It's a new transaction with the same locking and checks as 7.3. It marks the row `undone_at` / `undone_by`, closes and opens history rows (`how_unassigned = 'undone'`), and writes history events on A and B (action `code_reassign_undone`).
- **The code taken from the sequence for A stays used**: after undo it becomes retired, because the sequence never hands a number out twice.
- **When B was created by the reassignment**, undo gives the code back to A and gives B a fresh code (label state `none`). B itself isn't deleted. The result offers **Delete Mouse B** if B has had no other changes since.
- **Undo is refused** when anything involved changed afterwards, with the reason: one of the codes changed owner again; A or B was edited in a way that conflicts (their `asset_tag` differs from what the reassignment left); a code returned to the pool was claimed by another item; or A or B was purged.
- **Who can undo**: the user who made the reassignment, within 24 hours, or any admin at any time.

### 9.2 Permissions

| Action | viewer | editor | admin |
| --- | --- | --- | --- |
| See code state and code history | ✔ | ✔ | ✔ |
| Reassign, swap, put a blank tag on an existing item |  | ✔ | ✔ |
| Mark a label as printed or missing |  | ✔ | ✔ |
| Undo own reassignment within 24 h |  | ✔ | ✔ |
| Undo any reassignment |  |  | ✔ |
| Adopt a never-issued code, reuse a retired code, bring back a voided pool tag |  |  | ✔ |

Checked in `TagService` (SPEC 14.3), and reflected in the UI by disabled menu items with the reason as tooltip.

### 9.3 Code history in the app

- **Item screen → History tab** gets a **Codes** section at the top: every code this item has had, with dates and how ("HL-000200 · 2025-03-02 to 2026-12-09 · retired when this item took HL-000123").
- **Label ▸ Code History** (and the info bar from 6.4) opens a timeline for one code:

```text
HL-000123
  2025-03-02  Created on Mouse A (Logitech M705)
  2026-12-09  Moved to Mouse B by alice · "sold A without the label"   [Undo]
              Mouse A got HL-000512 · Mouse B's old HL-000200 retired
```

- Each item name is a link (shown greyed, with "deleted", if the item was purged: the name comes from `asset_tag_history.item_name`).
- The **Activity** screen (SPEC 9.3) gets a filter for label code changes.

## 10. SPEC changes, tests, build order, acceptance

### 10.1 Edits to SPEC.md (same change as the code)

| SPEC section | Edit |
| --- | --- |
| 2.1 Item | Add `label_state`, `label_template_id`, `label_printed_at` (2.3) |
| 2.12 Tag pool | Add `template_id`, `returned_from_item_id`, `returned_at`, `voided_at`, `voided_reason`. `batch_id` may be empty for returned codes. |
| 3 Schema, rule 6 | New-code rule also skips codes in `asset_tag_history` (7.1) |
| 6.1 Asset tag format | Replace "never reused" with the wording in 2.4 |
| 6.6 Blank tags | Codes can come back to the pool (3.4) and be retired. Unclaimed codes can go onto existing items (5.2). |
| 7.1 Scanning | Resolution handles voided and retired codes with the `RetiredCode` result (6.4). Waiting scans store their time (6.3). |
| 9.1 Notes | Mentions stored by item in `note_mentions` (6.1) |
| 10.2 Filters, 10.3 Items table, 10.4 Saved views | `code-history:` filter, **Previous codes** column, seeded view **Needs a label** |
| 11.2 CLI | `inv tag state / history / reassign / swap / claim / adopt / reuse / undo`, and `inv scan --mode reassign` (section 8) |
| 13.2 Webhooks | Event `item.code_reassigned` (6.8) |
| 13.5 CSV | Columns `previous_codes`, `exported_at`, and the import check (6.7) |
| 14.3 Roles | Rows from 9.2 |
| M3.5 Item menu | **Label ▸** submenu: Give This Label to Another Item…, Put an Existing Label on This Item…, Print Label…, Mark as Printed, Mark as Missing, Code History |
| M3.6 Scan menu | **Reassign Mode** (⇧⌘0 / Ctrl+Shift+0) |
| M3.7 Tools menu | **Reassign Label…**, **Swap Labels…** |
| M7.3 Item context menu | The same **Label ▸** submenu |

And in `FIXES.md`: add **F-20 · Reassigning printed labels (see LABEL-REASSIGN.md)** to batch 7 of the plan.

### 10.2 Tests (MUST)

| Kind | What |
| --- | --- |
| Unit | `stateOf` follows the order in 7.1 for every state. `LabelTemplate.usesOnlyCode()` is true for the three code-only built-in templates and false for the others. `ReassignPlan` gives the right result and summary for every row of the tables in 3.1, 3.2, 3.3 and 3.4. |
| Database (Testcontainers MySQL) | Each mode end to end: move, move to a new item, swap, claim\_existing, adopt (including moving the sequence), reuse. A swap leaves no temporary code behind. Retire vs pool for B's old code, with and without an existing pool row. |
| Invariants (property-based, jqwik) | Run random sequences of create, reassign, swap, claim, undo, delete, restore. After every step: each item has exactly one open history row, equal to its `asset_tag`; no code is both owned and unclaimed; `next_val` never goes down; no code is handed out twice by the sequence. |
| Concurrency | Two transactions reassign the same code at once: one succeeds, the other gets `ConflictException`, and the data is consistent. Two reassignments locking A and B in opposite order don't deadlock (7.3 lock order). |
| Undo | Undo restores every value from `before_state`. Each refusal case in 9.1 is refused with its message. A's sequence code is retired after undo. |
| Migration | On a copy of a real database: one open history row per item, label states filled from print jobs, note mentions filled and rendering the same items as before. |
| Side effects | A queued print job for A is cancelled. A waiting scan made before a reassignment asks before replaying. A note mentioning `#HL-000123` still links Mouse A after the move, showing HL-000512. A saved view with `parent:HL-000123` is listed. A CSV exported before a reassignment flags the moved code on import. |
| GUI (AssertJ-Swing) | The dialog's steps unlock in order. The sold-item warning blocks Reassign until ticked. The summary text matches the plan. Scan mode two-step flow with error beeps on a repeated code. |
| CLI | Every command in section 8, every exit code, `--json` dry run changes nothing. |

### 10.3 Build order

1. Schema migration and data backfills (7.1, 7.2), then the one-time "mark as labelled" prompt.
2. Label state: set by finished print jobs, chips, **Needs a label** view, Mark as Printed / Missing (2.3).
3. `TagService.stateOf`, `ReassignPlan` (dry run) and the transaction for **move** (7.3), with history and events.
4. The Reassign Label dialog (4.1–4.5) and the `Label ▸` menus.
5. The other modes: swap, claim\_existing, adopt, reuse (5.1, 5.2, 3.1).
6. Side effects: note mentions, print queue, waiting scans, retired-code scans, search, saved views, CSV, webhooks (section 6).
7. Undo and code history (9.1, 9.3).
8. Reassign scan mode (5.3) and the CLI (section 8).
9. SPEC.md edits (10.1), then the full test suite.

### 10.4 Acceptance checks

- [ ] Scan the label of a sold mouse, give it to another mouse, retire that mouse's old code: scanning the label opens the new mouse, the sold mouse has a new code, both histories show the change, and scanning the old retired label explains what happened.
- [ ] Swap two labels that were stuck on each other's devices without touching the stickers: each device now opens when its own sticker is scanned.
- [ ] Put a pre-printed blank tag on an existing device and send its old code back to the pool: the old sticker can then be claimed by a new item.
- [ ] A moved label printed with "DYMO – item" (name and serial on it) marks the new owner "Label out of date" and offers a reprint. A moved "DYMO – tag only" label doesn't.
- [ ] Relabel 10 mice in Reassign scan mode with 20 scans, then print all needed labels in one job.
- [ ] Undo a reassignment from the toast and from the code history. Undo is refused after the code has moved again.
- [ ] Scanning a location label or a cable label in the Reassign dialog is refused with the explanation from 3.1.
- [ ] `inv tag reassign` and `inv tag swap` do the same as the dialog, and `--json` without `--yes` changes nothing.

### 10.5 Open questions

- [ ] **Default for B's old code**: retire (assumed here, because peeled stickers are usually thrown away) or back to the pool?
- [ ] **Sold items**: should moving a sold item's code need an admin, since its sticker may still be out in the world on the sold device? Assumed here: editors can, after ticking the warning.
- [ ] **Undo window** for editors: 24 hours assumed.
