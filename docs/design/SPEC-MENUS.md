# HomelabInv – Menu Bar, Shortcuts and Clipboard Spec

Dec 6, 2026

## 1. Overview

This spec gives HomelabInv a full menu bar where every command and its shortcut can be found, and makes select, cut, copy, paste and undo work everywhere in the app, on macOS as well as Windows and Linux.

**Why copy and paste fail on the Mac today**: the app uses the Nimbus look and feel. Nimbus binds clipboard keys to **Ctrl** (Ctrl+C, Ctrl+V) on every OS, while a Mac uses **Cmd**. So Cmd+C does nothing in text fields and tables. Read-only details are drawn as labels that can't be selected at all, there is no undo, and the scanner key listener can swallow key combinations. Section 5 fixes each cause.

### How to use this doc

- Saved as `SPEC-MENUS.md` next to `SPEC.md` and `SPEC-UPDATE.md`. Built as phase 3b after the app existed, starting with section 5.
- Settled deviations and what is left unverified are in section 10.

### What it replaces in the main spec

| Main spec | Replaced by |
| --- | --- |
| 12.3 Main window, the "Menu bar" row | Section 3 (the full menu bar) |
| 12.6 Keyboard shortcuts | Sections 2 and 3. Some keys change, because the old list used Ctrl+M (Minimize on the Mac) and Ctrl+Alt combinations (typed Polish letters on Windows). |
| 7.1 Scanner `KeyEventDispatcher` | One change: it ignores key events with Cmd, Ctrl or Alt held (5.4) |
| 7.4 Quick add `Ctrl+Shift+N` | Save & add another becomes `Mod+Shift+Enter` |

### Goals (MUST)

- Every command reachable from a menu. Toolbar buttons, context menus and shortcuts all run the **same action object**, so their names, shortcuts and enabled state always agree.
- Shortcuts follow each OS's conventions: Cmd on the Mac, Ctrl on Windows and Linux, and no clash with system keys.
- Select, cut, copy, paste, select all, undo and redo work in **every** text input, read-only value, table, tree and Markdown view.
- On the Mac the menu bar sits at the top of the screen, and the HomelabInv menu has About, Settings and Quit in their usual places.

## 2. Shortcut rules

One shortcut table is written once with **Mod**, and turned into Cmd on the Mac and Ctrl elsewhere at run time. The rules below keep every shortcut away from keys the OS or the keyboard layout already uses.

### 2.1 The Mod key (MUST)

- **Mod** = `Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()`. That is `META_DOWN_MASK` (Cmd ⌘) on macOS and `CTRL_DOWN_MASK` elsewhere.
- Code MUST NOT hard-code `CTRL_DOWN_MASK` or `InputEvent.CTRL_MASK` for shortcuts. A test (8.4) fails the build if it finds them outside `Shortcuts.java`.
- In this doc, **Shift** and **Alt** mean the same physical keys everywhere (on the Mac, Alt is Option ⌥).
- Symbols shown in menus: the Mac shows ⌘ ⇧ ⌥ ⌃ (Swing draws them from the `KeyStroke`). Windows and Linux show `Ctrl+Shift+M`.

### 2.2 Keys that MUST NOT be used

| Combination | Why |
| --- | --- |
| ⌘H, ⌘⌥H | macOS: Hide app / Hide others |
| ⌘M | macOS: Minimize window (the main spec used Ctrl+M for Move, which now changes) |
| ⌘Q, ⌘W, ⌘, (comma) | macOS: Quit, Close window, Settings. HomelabInv uses them for exactly those. |
| ⌘Tab, ⌘Space, ⌘\`, ⌃⌘F, ⌃⌘Q, ⌘⌥Esc | macOS system (app switch, Spotlight, window cycle, full screen, lock, force quit) |
| **Ctrl+Alt+anything** on Windows/Linux | **On a Polish keyboard Ctrl+Alt is AltGr**, which types ą ć ę ł ń ó ś ź ż. A Ctrl+Alt shortcut would steal those letters in text fields. |
| **Alt+letter** (Option+letter) on the Mac | Types Polish letters on the Polish Mac layout (⌥A = ą). Fine together with ⌘ (⌘⌥), never alone. |
| Alt+F4, Ctrl+Esc, Win+anything | Windows system |
| Plain letters or digits | They'd fire while typing. Only F-keys, Esc, Delete and Enter may be used without a modifier, and Delete/Enter only when a table or tree has focus. |

### 2.3 Mnemonics

- Windows/Linux: every top-level menu and menu item gets a mnemonic (underlined letter, opened with Alt): **F**ile, **E**dit, **V**iew, **I**tem, **S**can, **T**ools, **W**indow, **A**dmin, **H**elp. Set with `setMnemonic`, unique within each menu.
- macOS: no mnemonics. They aren't a Mac convention, and Option+letter types characters (2.2).

### 2.4 Shortcuts shown everywhere

- Menu items show their shortcut on the right (the `ACCELERATOR_KEY` of the action).
- Toolbar tooltips show the name and the shortcut: "Print label (⌘P)".
- **Help → Keyboard Shortcuts** (⌘/ or F1) opens a searchable table built from the same action registry, so it can never be out of date.
- Users can't remap shortcuts in v1 (MAY later: overrides in `ui-state.json`).

## 3. The menu bar

Nine menus, plus the HomelabInv app menu on the Mac. Items that don't apply right now are **disabled, never hidden**, so the menu always looks the same and people learn where things are. Items needing a role the user doesn't have (main spec 14.3) are disabled too, with the tooltip "Needs the editor role".

In the tables, **Mac** shows the shortcut on macOS, **Win/Linux** on Windows and Linux. A dash means no shortcut. "…" after a name means it opens a dialog first.

### 3.1 HomelabInv (macOS only)

| Item | Mac | Notes |
| --- | --- | --- |
| About HomelabInv | – | Version, Java, MySQL, schema version (main spec 12.3) |
| Check for Updates… | – | Update spec 3.1 |
| Settings… | ⌘, | Opens the Settings screen |
| Services, Hide, Hide Others, Show All | system | Provided by macOS |
| Quit HomelabInv | ⌘Q | Same checks as closing the window (unsaved forms, waiting scans) |

On Windows/Linux, About and Check for Updates go to **Help**, Settings to **Admin**, and Quit becomes **File → Exit**.

### 3.2 File

| Item | Mac | Win/Linux | Enabled when |
| --- | --- | --- | --- |
| New Item… (quick add) | ⌘N | Ctrl+N | editor |
| New Item, Full Form… | ⇧⌘N | Ctrl+Shift+N | editor |
| New Location… | – | – | editor. Parent preselected if a location is selected. |
| New Purchase… | – | – | editor |
| New Category… | – | – | editor (section 9) |
| Open by Tag or Code… | ⌘O | Ctrl+O | always. A small dialog with the last 10 codes. A pending label's code opens its Fill window (PENDING-LABELS.md 5.1). |
| Fill Label… | ⇧⌘K | Ctrl+Shift+K | editor. One field (`HL-000612`, `hl612`, `612`) and the last 5 codes; a number under several prefixes shows a picker (PENDING-LABELS.md 5.1, 7.2). |
| Save | ⌘S | Ctrl+S | a form with unsaved changes has focus |
| Print Label… | ⌘P | Ctrl+P | an item, location or connection is selected or open |
| Print Labels For… | – | – | always. The current Items filter or a saved view; shows the count first (FILTERS.md 7.2). |
| Import CSV… | ⇧⌘I | Ctrl+Shift+I | admin |
| Export CSV… | ⇧⌘E | Ctrl+Shift+E | always. Exports the selection, or on Items every filtered row in the list's sort with the visible columns (or all fields for import) (FILTERS.md 7.2). |
| Backup Now… | – | – | admin |
| Close Window | ⌘W | Ctrl+W | a secondary window (audit, viewer, editor) is in front. On the main window it is disabled on Win/Linux and minimises nothing on the Mac. |
| Log Out | – | – | always. Clears the remembered session. |
| Exit | (in app menu) | Ctrl+Q | always |

### 3.3 Edit

Every item here acts on whatever has keyboard focus (section 5 and 6).

| Item | Mac | Win/Linux | Enabled when |
| --- | --- | --- | --- |
| Undo *‹what›* | ⌘Z | Ctrl+Z | the focused text field has something to undo, or the last action is undoable (6.4). The name says what: "Undo Typing", "Undo Move". |
| Redo *‹what›* | ⇧⌘Z | Ctrl+Y and Ctrl+Shift+Z | something to redo |
| Cut | ⌘X | Ctrl+X | editable text is selected, or items are selected in a table (6.3) |
| Copy | ⌘C | Ctrl+C | text, cells, rows or tree nodes are selected |
| Paste | ⌘V | Ctrl+V | the clipboard has something the focused component accepts |
| Copy Special ▸ Asset Tag | ⇧⌘C | Ctrl+Shift+C | one item selected or open |
| Copy Special ▸ Serial Number / Hostname / IP / Location Code | – | – | one item selected or open, field not empty |
| Copy Special ▸ Rows as Table | – | – | table rows selected. Copies all visible columns as TSV + HTML (6.1). |
| Delete… | ⌘⌫ | Delete (table/tree focused) | editor, items or a location selected. Asks for confirmation (soft delete). |
| Select All | ⌘A | Ctrl+A | the focused component can select |
| Find… | ⌘F | Ctrl+F | always. Focuses global search (main spec 10.1). |
| ~~Filter This List~~ | | | moved to **View → Filter → Find in List** (same ⇧⌘F / Ctrl+Shift+F, FILTERS.md 2.5) |

### 3.4 View

| Item | Mac | Win/Linux | Enabled when |
| --- | --- | --- | --- |
| Dashboard | ⌘1 | Ctrl+1 | always |
| Items | ⌘2 | Ctrl+2 | always |
| Pending Labels | – | – | always (PENDING-LABELS.md 4.1; no number shortcut, ⌘1–9 are taken) |
| Locations | ⌘3 | Ctrl+3 | always |
| Maintenance | ⌘4 | Ctrl+4 | always |
| Loans | ⌘5 | Ctrl+5 | always |
| Stock | ⌘6 | Ctrl+6 | always |
| Purchases | ⌘7 | Ctrl+7 | always |
| Labels and Printing | ⌘8 | Ctrl+8 | always (FIXES F-09: the order follows the sidebar) |
| Activity | ⌘9 | Ctrl+9 | always |
| Reports | – | – | always |
| *(separator)* Views ▸ | – | – | Lists pinned views with their shortcuts, then "Manage Views…" (FILTERS.md 5) |
| Views ▸ pinned view 1–9 | ⌥⌘1–9 | Alt+1–9 | a pinned view has that shortcut (FILTERS.md 2.5) |
| Back | ⌘\[ | Alt+Left | there is history |
| Forward | ⌘\] | Alt+Right | there is forward history |
| Up (FIXES F-10) | ⌘↑ | Alt+Up | item or location screen; the name says "Up to …" |
| Refresh | ⌘R | F5 and Ctrl+R | always |
| Items As ▸ Table / Tree / Cards | – | – | Items screen showing (radio items) |
| Show Sidebar | ⌘B | Ctrl+B | always (checkbox item) |
| Bigger Text | ⌘= | Ctrl+= | font below 20 pt. ⌘+ (with Shift) also works. |
| Smaller Text | ⌘- | Ctrl+- | font above 11 pt |
| Actual Size | ⌘0 | Ctrl+0 | font not 13 pt |
| Theme ▸ Nimbus Light / Nimbus Dark | – | – | radio items. Restart notice (main spec 12.1). |
| Enter Full Screen | ⌃⌘F (system) | F11 | always |

### 3.5 Item

Acts on the selected items in a table, or the item that is open.

| Item | Mac | Win/Linux | Enabled when |
| --- | --- | --- | --- |
| Open | Enter / ⌘↓ | Enter | items selected in a table |
| Edit… | ⌘E | Ctrl+E | editor, one item |
| Duplicate… | ⌘D | Ctrl+D | editor, one item. Opens the full form prefilled, without tag, serial and MACs. |
| Move… | ⇧⌘M | Ctrl+Shift+M | editor, ≥ 1 item |
| Change Status… | ⌘T | Ctrl+T | editor, ≥ 1 item |
| Put Into… (parent item) | – | – | editor, ≥ 1 item |
| Take Out of Parent | – | – | editor, the items have a parent |
| Lend… / Return | ⇧⌘L | Ctrl+Shift+L | editor, one item. The name switches to "Return" when a loan is open. |
| Use or Add Stock… | ⇧⌘U | Ctrl+Shift+U | editor, one consumable |
| Add Note… | ⌘J | Ctrl+J | editor, one item |
| Attach File… | ⇧⌘A | Ctrl+Shift+A | editor, one item |
| Tags ▸ Add Tag… / Remove Tag ▸ | – | – | editor, ≥ 1 item |
| Show in Location | ⇧⌘R | Ctrl+Shift+R | one item. Opens its location with the item highlighted (in the rack view if racked). |
| Show History | – | – | one item. Opens the History tab. |
| Print Label… | ⌘P | Ctrl+P | ≥ 1 item (same action as File) |
| Label ▸ Give This Label to Another Item… | – | – | editor, one item. Reassign Label with step 1 = the item (LABEL-REASSIGN.md 4.1). |
| Label ▸ Put an Existing Label on This Item… | – | – | editor, one item. Reassign Label with step 2 = the item, scan field focused. |
| Label ▸ Print Label… | – | – | ≥ 1 item |
| Label ▸ Mark as Printed / Mark as Missing | – | – | editor, ≥ 1 item. Sets the label state by hand (LABEL-REASSIGN.md 2.3). |
| Label ▸ Undo Fill | – | – | editor, one item filled from a pending label and untouched since (PENDING-LABELS.md 7.5): the item goes back to a pending label, what was typed stays in its draft. |
| Label ▸ Code History | – | – | one item. The timeline of its code, with Undo (LABEL-REASSIGN.md 9.3). |

### 3.6 Scan

| Item | Mac | Win/Linux | Notes |
| --- | --- | --- | --- |
| Go to Scan Field | ⌘L | Ctrl+L and F2 | Focuses the scan field |
| *(radio group)* View Mode | ⇧⌘1 | Ctrl+Shift+1 | Main spec 7.2. Esc also returns here. |
| Move Mode | ⇧⌘2 | Ctrl+Shift+2 | Asks for the target location first |
| Status Mode | ⇧⌘3 | Ctrl+Shift+3 | Asks for the target status first |
| Check Out / In Mode | ⇧⌘4 | Ctrl+Shift+4 |  |
| Add to Parent Mode | ⇧⌘5 | Ctrl+Shift+5 |  |
| Stock Mode | ⇧⌘6 | Ctrl+Shift+6 |  |
| Print Mode | ⇧⌘7 | Ctrl+Shift+7 |  |
| Audit Mode | ⇧⌘8 | Ctrl+Shift+8 | Only while an audit window is open |
| Reassign Mode | ⇧⌘0 | Ctrl+Shift+0 | checkbox item, editor (LABEL-REASSIGN.md 5.3): a bar under the toolbar with the defaults (device's old code: retire / back to the blank tags; print: collect labels for the end / don't), a large banner "Step 1 of 2 · Scan the label to move" / "Step 2 of 2 · Scan the device's current label, or press F4 to pick it", every finished pair with Undo, and **Finish** ("7 labels moved", then the print dialog with what needs a label). While on, every scan goes to it; F4 picks the device, Mod+N at step 2 opens Add Item with the code locked, Esc cancels a half pair. Anything needing a decision opens Reassign Label for that pair. |
| Start Audit Here… | – | – | editor, a location is selected or open |
| New Audit from Filter… | – | – | editor. Expected items = the current Items filter or a saved view (FILTERS.md 7.2) |
| Undo Last Scan | – | – | In Move mode: undoes the last move (same as its Undo button) |
| Scan Sounds | – | – | checkbox item |

The shortcuts use the key codes `VK_1`…`VK_8`, so they work on Polish and US layouts even though Shift+1 types different symbols on each.

### 3.7 Tools

| Item | Mac | Win/Linux | Enabled when |
| --- | --- | --- | --- |
| Reassign Label… | – | – | editor. Scan a label, choose who gets it (LABEL-REASSIGN.md 4.2). |
| Swap Labels… | – | – | editor. Two labels on each other's devices (LABEL-REASSIGN.md 5.1). |
| Print Queue | ⇧⌘P | Ctrl+Shift+P | always |
| Print New Labels… | – | – | editor. Replaces Generate Blank Tags…: a batch of blank labels with an exact-range summary; the DYMO prints one by one (PENDING-LABELS.md 3.2, 3.6). |
| Categories and Fields… | – | – | editor (some actions admin, 9.3) |
| Label Templates | – | – | admin |
| Printers | – | – | admin |
| Agents | – | – | always (Update now needs admin) |
| Test Print… | – | – | always. Pick a printer, prints the calibration label. |
| Import SMART Data… | – | – | editor |
| Check for Updates… | (app menu) | – | Win/Linux only here |

### 3.8 Window

| Item | Mac | Win/Linux | Notes |
| --- | --- | --- | --- |
| Minimize | ⌘M | – | Mac only |
| Zoom | – | – | Mac only |
| Bring All to Front | – | – | Mac only |
| *(list of open windows)* | – | – | Main window, audit windows, file viewers, template editor. The front one is checked. Selecting one brings it forward. |

### 3.9 Admin

The whole menu is disabled for non-admins, except Settings (read-only for them).

| Item | Mac | Win/Linux |
| --- | --- | --- |
| Users and Roles | – | – |
| Categories and Fields (moved to Tools, 9.3) | – | – |
| Settings… | (app menu, ⌘,) | Ctrl+, |
| Deleted Items | – | – |
| Database Status | – | – |
| Migrate Database… | – | – |

### 3.10 Help

| Item | Mac | Win/Linux |
| --- | --- | --- |
| *(Win/Linux only)* embedded search field | – | – |
| Search Commands… (FIXES F-11) | ⇧⌘O | Ctrl+Shift+O |
| Keyboard Shortcuts | ⌘/ and F1 | Ctrl+/ and F1 |
| What's New in *‹version›* | – | – |
| Open Log Folder | – | – |
| Copy Diagnostics | – | – |
| Check for Updates… | (app menu) | – |
| About HomelabInv | (app menu) | – |

**Copy Diagnostics** puts on the clipboard: app version, Java version and vendor, OS and arch, look and feel, UI scale, MySQL version and latency, schema version, and the last 20 log lines with passwords masked. Handy for bug reports.

On the Mac, the Help menu gets the system's search field automatically when the screen menu bar is on (section 4).

## 4. macOS integration

On the Mac the menu bar belongs at the top of the screen, and About, Settings and Quit live in the HomelabInv menu. Swing can do both, but Nimbus needs one extra step for the screen menu bar.

### 4.1 System properties

Set these as the **first lines of `main()`**, before any AWT or Swing class loads, and also in the jpackage launcher (`--java-options`), so they apply however the app is started:

| Property | Value | Effect |
| --- | --- | --- |
| `apple.laf.useScreenMenuBar` | `true` | Menu bar at the top of the screen |
| `apple.awt.application.name` | `HomelabInv` | Name shown in the app menu and the Dock, instead of the main class name |
| `apple.awt.application.appearance` | `system` (Light theme) or `NSAppearanceNameDarkAqua` (Dark theme) | Window title bar matches the chosen theme. SHOULD, check it on the target macOS version. |

### 4.2 Screen menu bar with Nimbus (MUST)

The screen menu bar is drawn by the Mac look and feel's menu bar UI. With Nimbus active, the menu bar can stay inside the window. Fix it by borrowing that one UI class while everything else stays Nimbus:

```java
static void installLookAndFeel(boolean mac) throws Exception {
    Object macMenuBarUI = null;
    if (mac) {
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); // Aqua, briefly
        macMenuBarUI = UIManager.get("MenuBarUI");                         // "com.apple.laf.AquaMenuBarUI"
    }
    UIManager.setLookAndFeel("javax.swing.plaf.nimbus.NimbusLookAndFeel");
    if (macMenuBarUI != null) {
        UIManager.put("MenuBarUI", macMenuBarUI);                           // only the menu bar uses Aqua
    }
    NimbusTheme.apply(settings.theme(), settings.fontSize());
    MacKeyBindings.install();                                               // section 5.1
}
```

- Do this before any component is created.
- **Every `JFrame` needs its own `JMenuBar`** (a menu bar can't be shared between frames), built by `MenuBarFactory.create(window)` from the shared actions. Otherwise the screen menu bar goes empty when an audit window or file viewer is in front.
- `Desktop.getDesktop().setDefaultMenuBar(MenuBarFactory.create(null))` gives a menu bar when no window is open.
- If a future JDK refuses the borrowed UI (the menu bar stays in the window), the app still works fully with the in-window menu bar. The acceptance check (8.5) catches it.

### 4.3 About, Settings, Quit

Use `java.awt.Desktop` (Java 9+), guarded by `Desktop.isDesktopSupported()` and `isSupported(Action.APP_ABOUT)` etc.:

```java
Desktop d = Desktop.getDesktop();
d.setAboutHandler(e -> actions.get("help.about").run());
d.setPreferencesHandler(e -> actions.get("admin.settings").run());
d.setQuitHandler((e, response) -> {
    if (app.confirmQuit()) response.performQuit();   // unsaved forms, waiting scans
    else response.cancelQuit();
});
d.setQuitStrategy(QuitStrategy.CLOSE_ALL_WINDOWS);
```

On the Mac these replace the Help → About, Admin → Settings and File → Exit items (3.1). The same action objects run either way.

### 4.4 Other Mac behaviour

- **Right-click**: Ctrl+click and two-finger click are the Mac's right-click. Popup menus MUST check `isPopupTrigger()` in both `mousePressed` and `mouseReleased` (it fires on press on the Mac, on release on Windows).
- **Multi-select in tables and trees**: Cmd+click toggles a row, Shift+click extends. Ctrl+click opens the context menu and MUST NOT change the selection (5.6).
- **Dock badge** (MAY): `Taskbar.getTaskbar().setIconBadge("3")` for unread notifications, when `Taskbar.Feature.ICON_BADGE_TEXT` is supported.
- **Full screen**: the green window button works for the main window. The View menu item uses the system shortcut ⌃⌘F.
- **Polish keyboard**: ⌥+letter types Polish letters, so no shortcut uses ⌥ without ⌘ (2.2).

## 5. Fixing select, cut, copy, paste and undo

Six separate causes break the clipboard on the Mac. Each has its own fix, and all of them are installed once at start-up, so no screen has to do anything special.

| # | Cause | Symptom | Fix |
| --- | --- | --- | --- |
| 1 | Nimbus binds text and table keys to Ctrl, not Cmd | ⌘C, ⌘V, ⌘X, ⌘A do nothing in fields and tables | Remap the look-and-feel key maps (5.1) |
| 2 | Screen-menu-bar accelerators reach the menu, not the field | Once an Edit menu exists, ⌘C runs the menu item, which must forward to the focused component | Focus-routed Edit actions (5.2) |
| 3 | Swing text has no undo | ⌘Z does nothing | Undo manager on every text component (5.3) |
| 4 | The scanner listener can consume key combos | Paste or shortcuts sometimes lost, especially when typing fast | Ignore modified keys in the scanner listener (5.4) |
| 5 | Read-only values are drawn as `JLabel` | Serials, IPs, error messages can't be selected | Selectable value fields (5.5) |
| 6 | Table/list/tree mouse rules use Ctrl | ⌘+click doesn't add to the selection, Ctrl+click both selects and opens a menu | Mac mouse fix (5.6) |

### 5.1 Remap key bindings (MUST)

`MacKeyBindings.install()` runs right after Nimbus is set (4.2) and before any component exists. On the Mac it rewrites the Nimbus defaults: every binding using Ctrl gets the same binding on Cmd, and the Ctrl version is removed (on the Mac, Ctrl+A/E in text means line start/end, not select all/nothing).

```java
final class MacKeyBindings {
    private static final String[] MAPS = {
        "TextField.focusInputMap", "PasswordField.focusInputMap", "FormattedTextField.focusInputMap",
        "TextArea.focusInputMap", "TextPane.focusInputMap", "EditorPane.focusInputMap",
        "Table.ancestorInputMap", "List.focusInputMap", "Tree.focusInputMap",
        "ComboBox.ancestorInputMap", "Spinner.ancestorInputMap" };

    static void install() {
        if (!Platform.isMac()) return;
        UIDefaults defaults = UIManager.getLookAndFeelDefaults();
        for (String name : MAPS) {
            if (!(defaults.get(name) instanceof InputMap map)) continue;   // get() resolves lazy maps
            KeyStroke[] keys = map.allKeys();
            if (keys == null) continue;
            for (KeyStroke ks : keys) {
                int mods = ks.getModifiers();
                if ((mods & InputEvent.CTRL_DOWN_MASK) == 0 || (mods & InputEvent.META_DOWN_MASK) != 0) continue;
                int macMods = (mods & ~InputEvent.CTRL_DOWN_MASK) | InputEvent.META_DOWN_MASK;
                map.put(KeyStroke.getKeyStroke(ks.getKeyCode(), macMods, ks.isOnKeyRelease()), map.get(ks));
                map.remove(ks);
            }
            if (name.endsWith("Field.focusInputMap") || name.startsWith("Text") || name.startsWith("EditorPane")
                    || name.startsWith("PasswordField") || name.startsWith("FormattedTextField")) {
                addMacTextNavigation(map);
            }
        }
    }
}
```

**Mac text navigation** added to every text map by `addMacTextNavigation` (action names from `DefaultEditorKit`):

| Keys | Action |
| --- | --- |
| ⌘← / ⌘→ | `beginLineAction` / `endLineAction` |
| ⇧⌘← / ⇧⌘→ | `selectionBeginLineAction` / `selectionEndLineAction` |
| ⌘↑ / ⌘↓ | `beginAction` / `endAction` (start/end of text) |
| ⇧⌘↑ / ⇧⌘↓ | `selectionBeginAction` / `selectionEndAction` |
| ⌥← / ⌥→ | `previousWordAction` / `nextWordAction` |
| ⇧⌥← / ⇧⌥→ | `selectionPreviousWordAction` / `selectionNextWordAction` |
| ⌥⌫ / ⌥⌦ | `deletePrevWordAction` / `deleteNextWordAction` |
| ⌘⌫ | custom `delete-to-line-start` (SHOULD) |
| ⌃A / ⌃E | `beginLineAction` / `endLineAction` (Mac Emacs-style keys, SHOULD) |

Windows and Linux keep the Nimbus defaults (Ctrl+C etc., Ctrl+←/→ by word, Home/End).

### 5.2 Focus-routed Edit actions (MUST)

The Edit menu's Cut, Copy, Paste, Select All, Undo and Redo are `FocusRoutedAction`s. When triggered (by menu, shortcut, toolbar or context menu) they find the component that has focus and run **its own** action, with that component as the event source. This matters because Swing's clipboard actions take the target from `e.getSource()`.

```java
final class FocusRoutedAction extends AbstractAction {
    private final String key;   // "cut", "copy", "paste", "select-all", "undo", "redo"

    @Override public void actionPerformed(ActionEvent e) {
        Component owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
        if (!(owner instanceof JComponent c)) return;
        Action target = c.getActionMap().get(actionNameFor(c, key));
        if (target != null && target.isEnabled()) {
            target.actionPerformed(new ActionEvent(c, ActionEvent.ACTION_PERFORMED, key));
        }
    }

    private static Object actionNameFor(JComponent c, String key) {
        return switch (key) {
            case "cut"   -> TransferHandler.getCutAction().getValue(Action.NAME);    // "cut"
            case "copy"  -> TransferHandler.getCopyAction().getValue(Action.NAME);   // "copy"
            case "paste" -> TransferHandler.getPasteAction().getValue(Action.NAME);  // "paste"
            case "select-all" -> c instanceof JTextComponent ? DefaultEditorKit.selectAllAction : "selectAll";
            default -> key;                                                          // "undo" / "redo" (5.3)
        };
    }
}
```

- **Enabled state**: refreshed when focus moves (`KeyboardFocusManager` property `permanentFocusOwner`), when the caret or selection changes (`CaretListener`, `ListSelectionListener`, `TreeSelectionListener`), and when the Edit menu or a context menu opens (`MenuListener.menuSelected`, `PopupMenuListener`).
- **Paste** is enabled when the focused component is editable (or accepts pastes, 6.3). The clipboard's contents are only inspected when a menu opens, never polled in the background. Recent macOS versions can warn users about apps reading the clipboard on their own.
- Focus inside a modal dialog works the same way, because routing uses the current focus owner, not the main window.

### 5.3 Undo and redo for text (MUST)

`TextEditSupport` is installed once with a `KeyboardFocusManager` listener. The first time any `JTextComponent` gains focus, it:

1. Creates an `UndoManager` (limit 200 edits) stored as client property `hlinv.undo`, and adds it as an `UndoableEditListener` on the component's document. It re-attaches if the `document` property changes.
2. Merges consecutive typed characters into one edit until a pause of 1 s, whitespace, or a caret jump, so one ⌘Z removes a word, not a letter (SHOULD).
3. Puts `undo` and `redo` actions in the component's `ActionMap` (`undoManager.undo()` / `redo()` when `canUndo()` / `canRedo()`), bound to Mod+Z and Mod+Shift+Z (and Ctrl+Y on Windows/Linux) in its `InputMap`.
4. Adds the standard context menu (7.1) and `setDragEnabled(true)` so selected text can be dragged.

- Forms that load a record with `setText(...)` call `TextEditSupport.resetUndo(field)` afterwards, so ⌘Z can't "undo" the loaded value into an empty field.
- The Edit menu shows "Undo Typing" / "Redo Typing" from `getUndoPresentationName()`. With no text undo available, it falls back to the app-level undo (6.4).

### 5.4 Scanner listener change (MUST)

The scanner's `KeyEventDispatcher` (main spec 7.1) changes:

- Events with **Cmd, Ctrl or Alt held** are never buffered and never consumed. They pass through untouched, so every shortcut and paste works.
- Exception: on Windows, `KEY_TYPED` events with both Ctrl and Alt (AltGr) carry Polish letters. They count as normal typing, never as a scan, and are never consumed.
- Only `KEY_TYPED` events inside a confirmed burst are consumed. `KEY_PRESSED` / `KEY_RELEASED` events always pass through.
- "Remove the characters already typed into the field" runs only for a confirmed burst ending in Enter, never after a paste (a paste arrives as one document insert, not key events).

### 5.5 Selectable read-only values (MUST)

Any value a user might want to copy (asset tag, serial, MAC, IP, hostname, model, location code, notes, error text) is shown in a selectable component, never a plain `JLabel`.

- **`ValueField`** (single line): a `JTextField` with `setEditable(false)`, no border, no background, I-beam cursor, focusable by mouse but skipped by Tab (`setFocusTraversalKeysEnabled` stays, plus `setFocusable(true)` and a `FocusTraversalPolicy` that skips `ValueField`s). Nimbus paints field backgrounds itself, so turn its painters off per component:

```java
UIDefaults o = new UIDefaults();
Painter<JComponent> none = (g, c, w, h) -> {};
for (String state : new String[] {"Enabled", "Focused", "Disabled"}) {
    o.put("TextField[" + state + "].backgroundPainter", none);
    o.put("TextField[" + state + "].borderPainter", none);
}
putClientProperty("Nimbus.Overrides", o);
putClientProperty("Nimbus.Overrides.InheritDefaults", true);
```

- **`ValueArea`** (several lines): the same for a `JTextArea` with line wrap. Used in the error dialog (main spec 12.5), so an error message can be selected and copied.
- **Markdown views** (`JEditorPane`, not editable) are selectable already. 5.1 makes ⌘C work in them. Copy puts both HTML and plain text on the clipboard.
- Labels that aren't values (field names, headings) stay `JLabel`s.
- Chips (status, condition) stay drawn components, with **Copy** in their context menu.

### 5.6 Mouse selection on the Mac (MUST)

Tables, lists and trees use the shared subclasses `HTable`, `HList`, `HTree`. Each overrides `processMouseEvent` on the Mac:

- A press with Cmd held (and not a popup trigger) is re-sent with Ctrl instead of Cmd, so Swing's "toggle this row" rule fires.
- A press with Ctrl held (the Mac's right-click) is treated only as a popup trigger. It opens the context menu and does not change the selection, except that an unselected row under the mouse becomes the selection first (like Finder).
- Before writing this fix, test what the JDK in use does with Nimbus on the Mac, because newer JDKs may already treat Cmd+click correctly. Keep the fix only where it's needed, and keep the test (8.4) either way.

Text mouse selection already works in Swing: drag to select, double-click for a word, triple-click for a line, Shift+click to extend.

## 6. Clipboard for tables, trees and items

Copy from any list gives text that pastes cleanly into a spreadsheet, a chat or a terminal. Inside HomelabInv, cut and paste also **moves items**, the way it moves files in Finder or Explorer.

### 6.1 What Copy puts on the clipboard

All lists use one `ItemTransferHandler` (items) or `RowTransferHandler` (other tables). Each copy offers several formats at once, and the receiving app picks the one it understands.

| Copied from | Plain text | HTML | Internal |
| --- | --- | --- | --- |
| Items table, selected rows | Tab-separated, one line per row, a header line with the visible column names first, columns in on-screen order | `<table>` with the same cells, so Excel, LibreOffice and Google Sheets keep the columns | Item ids (6.3) |
| Any other table (purchases, history, print queue, …) | Tab-separated with header | `<table>` | – |
| Single cell (context menu **Copy Cell**) | The cell's text | – | – |
| Location tree node | `HOME-LAB-RACKA\tRack A` | – | Location id |
| Item in the rack view or a tree | `HL-000123\tDell R730 #2` | – | Item id |
| Markdown note | Plain text of the note | Rendered HTML | – |

- Values are copied as shown on screen: status as words (`deployed`), dates as `2026-12-06`, sizes as shown (`8 TB`).
- Numbers and money use the system locale's decimal separator, so a Polish spreadsheet gets `899,00` and reads it as a number.
- Thumbnails and chips copy as their text.
- **Copy Special** (3.3) copies one field of one item, with nothing else.

### 6.2 Pasting text into HomelabInv

| Pasted into | Clipboard holds | Result |
| --- | --- | --- |
| Any text field | Text | Normal text paste. Line breaks become spaces in single-line fields. |
| Scan field | One code per line | Each line is processed as a scan, in the current mode (main spec 7.2). Asks first if there are more than 20 lines. |
| Items table (not a field) | Asset tags, serials or MACs, one per line | "Show these 14 items": the list filters to them. Codes not found are listed in a banner. |
| Items table (not a field) | Tab-separated rows with a header line | "Import 14 rows?" opens the CSV import wizard with this data, at the column-mapping step (main spec 13.5). editor role. |
| Item form, custom field of type `bytes`, `int` or `decimal` | Text | Parsed as that type. Invalid text shows the usual field error. |

### 6.3 Cut and paste to move items (MUST)

1. Select items in the Items table, a location's item list, a tree, or the rack view, and press **Cut** (Mod+X). Nothing is moved or deleted yet.
2. The cut items show dimmed and in italics with a scissors icon. The status bar says "3 items cut – select a location or item and paste (Esc to cancel)".
3. Select a target and press **Paste** (Mod+V):

| Target with focus | Paste does |
| --- | --- |
| A location (tree node, location screen, or an empty area of a location's item list) | Moves the items there (main spec 4.4). If the location is a rack, opens the Move dialog to pick the U position. |
| One item (row in a table, or an item screen's Children tab) | **Put Into** that item: the cut items become its children, with an optional slot prompt. |
| A scan field | Pastes the asset tags as text |
| Another application | Pastes the tab-separated text (6.1) |

4. The move runs through the normal service, so every rule applies (rack overlap, no cycles, roles). Errors show as usual and nothing is half-moved (one transaction).
5. The cut marks clear after the paste, on Esc, or on any new Cut or Copy.

- After **Copy** (not Cut), pasting items onto a location asks first: "Move 3 items to HOME-LAB-RACKA?", because Copy doesn't signal a move.
- **Drag and drop** uses the same transfer handler. Dragging items onto a location node moves them (main spec 4.4). Holding Alt (Option) while dropping onto an item puts them into it.
- The internal item data uses a `DataFlavor` local to the JVM (`DataFlavor.javaJVMLocalObjectMimeType` with a `List<UUID>`), so it never leaves the app. Other apps only see the text and HTML.

### 6.4 App-level undo (SHOULD)

When no text field has focus, **Edit → Undo** undoes the last action from a list of the user's 20 most recent in this session. The menu names it: "Undo Move", "Undo Add Tag".

| Action | Undoable? | How |
| --- | --- | --- |
| Move, Put Into, Take Out (incl. paste and scan Move mode) | yes | Moves back to the old locations and parents |
| Add / remove tag | yes | Reverses it |
| Edit item fields | yes | Restores the old values. Refused with "Changed by someone else since" if the item's `version` moved on (main spec section 3, rule 8). |
| Delete (soft) | yes | Restores the rows |
| Status change, loan, RMA, stock movement, print | no | They have side effects (loans, notifications, printed labels). The menu shows "Can't Undo Status Change", disabled. |

- Each undo is a normal change: it goes through the services, checks roles, and writes its own history event (action `update`, with `"undo_of": "<history event id>"` in `changes`).
- Redo works the same way, until a new action is made.

## 7. Context menus

Right-click (Ctrl+click or two-finger click on the Mac, the Menu key or Shift+F10 on Windows/Linux) opens a menu for the thing under the mouse. Every entry is the same action object as in the menu bar, so it shows the same shortcut and is enabled by the same rules.

Common rules (MUST):

- Right-clicking an unselected row first selects it (only that row). Right-clicking inside the current selection keeps it.
- The menu opens at the mouse, or at the selected row or caret when opened from the keyboard.
- Disabled entries stay visible, as in the menu bar.
- Separators group the entries as shown below.

### 7.1 Text fields and text areas (all of them)

Installed by `TextEditSupport` (5.3), so no screen adds it by hand.

| Entry | Shown for |
| --- | --- |
| Undo / Redo | editable |
| — |  |
| Cut | editable, with a selection |
| Copy | with a selection |
| Paste | editable |
| Delete | editable, with a selection |
| — |  |
| Select All | always |

Password fields show only Paste and Select All (no Copy or Cut).

### 7.2 Read-only values (`ValueField`, `ValueArea`, chips)

| Entry | Notes |
| --- | --- |
| Copy | The selection, or the whole value if nothing is selected |
| Select All |  |
| Open | Only for IPs/hostnames (opens `http://…`) and URLs |
| Search for This | Puts the value into global search |

### 7.3 Items table and item lists

| Group | Entries |
| --- | --- |
| Open | Open (Enter) |
| Change | Edit…, Duplicate…, Move…, Change Status…, Put Into…, Take Out of Parent, Lend… / Return, Use or Add Stock… |
| Add | Add Note…, Attach File…, Tags ▸ |
| Clipboard | Cut, Copy, Copy Cell, Copy Special ▸, Paste |
| Print | Print Label…, Label ▸ (the same submenu as Item → Label ▸) |
| Go | Show in Location, Show History |
| Remove | Delete… |

With several rows selected, entries that need one item are disabled.

### 7.4 Location tree

| Group | Entries |
| --- | --- |
| Open | Open |
| Add | New Sub-location…, New Item Here… |
| Change | Rename…, Edit…, Move… (re-parent) |
| Clipboard | Copy, Paste (moves cut items here, 6.3) |
| Tools | Print Label…, Start Audit Here… |
| Remove | Delete… |

### 7.5 Rack view

| Clicked on | Entries |
| --- | --- |
| An item | Open, Move…, Change Status…, Remove from Rack, Cut, Copy, Print Label… |
| An empty U | Place Item Here…, New Item Here…, Paste (puts a cut item at this U, if it fits) |
| The rack frame | Print Location Label…, Export PNG…, Start Audit Here… |

### 7.6 Other places

| Component | Entries |
| --- | --- |
| Attachments grid | Open, Save As…, Set as Main Photo, Copy (image to clipboard for photos, file name otherwise), Delete… |
| Notes list | Edit…, Pin / Unpin, Copy, Delete… |
| History / Activity rows | Copy, Open Item |
| Print queue rows | Retry, Cancel, Copy Error |
| Table header | Columns ▸ (checkboxes), Reset Columns |
| Notification list | Open, Mark as Read, Mark All as Read |

## 8. Implementation, tests, acceptance

One registry holds every command as an action object. The menu bar, context menus, toolbar and shortcut list are all built from it, so they can't drift apart.

### 8.1 Action registry (MUST)

```java
public record AppAction(
    String id,                         // "item.move"
    String name,                       // "Move…"
    String shortcut,                   // "Mod+Shift+M", or null
    String macShortcut,                // only when the Mac differs, e.g. "Mod+BACK_SPACE" for Delete
    char mnemonic,                     // 'M' (ignored on the Mac)
    String icon,                       // "move"
    Role minRole,                      // VIEWER / EDITOR / ADMIN
    Predicate<UiContext> enabledWhen,  // selection, focus, open screen
    Consumer<UiContext> run) {}
```

- `ActionRegistry` turns each `AppAction` into a `javax.swing.Action` with `NAME`, `ACCELERATOR_KEY`, `MNEMONIC_KEY` (not on the Mac), `SHORT_DESCRIPTION` (name + shortcut) and `SMALL_ICON`. One instance per action, shared everywhere.
- `Shortcuts.parse("Mod+Shift+M")` builds the `KeyStroke`, putting the menu shortcut mask in place of `Mod` (2.1). Key names are `KeyEvent.VK_*` names without the prefix (`BACK_SPACE`, `OPEN_BRACKET`, `F5`, `ENTER`).
- **All shortcuts live in one table**, `Shortcuts.java`, mirroring section 3. Nowhere else defines a key.
- `UiContext` holds the current window, focus owner, selection (published by screens through `SelectionBus.publish(selection)`), open item, and user role. Enabled states are recomputed when any of these change, coalesced into one `invokeLater` per event burst.
- Role checks happen twice: `enabledWhen` disables the item, and the service still refuses (main spec 14.3).
- **Dialogs** have no menu bar. Their text fields still get clipboard keys from 5.1. Each dialog also maps Mod+W and Esc to Cancel, and Mod+S / Mod+Enter to its default button.

### 8.2 Code layout

Add to the main spec's layout (16.1):

```text
desktop/src/main/java/dev/homelabinv/desktop/
├─ actions/     AppAction, ActionRegistry, Shortcuts, UiContext, SelectionBus,
│               FocusRoutedAction, AppUndoStack, ShortcutsWindow (Help → Keyboard Shortcuts)
├─ menu/        MenuBarFactory, ContextMenus, MacIntegration (4.1–4.3)
├─ text/        MacKeyBindings, TextEditSupport, ValueField, ValueArea
├─ components/  HTable, HList, HTree (5.6)
├─ transfer/    ItemTransferHandler, RowTransferHandler, ItemSelection, CutState (6.1–6.3)
└─ category/    CategoryCombo, NewCategoryDialog, CategoriesWindow (9)
core/.../service/CategoryService   create, addField, hide, merge, changeFieldType (9.3)
cli/.../commands/CategoryCommand   inv cat … (9.4)
```

Start-up order in `App.main()`: system properties (4.1) → look and feel + borrowed menu bar UI (4.2) → `MacKeyBindings.install()` (5.1) → `TextEditSupport.install()` (5.3) → `MacIntegration.install()` (4.3) → create windows.

### 8.3 Changes to the main spec

| Main spec | Change |
| --- | --- |
| 12.3 Menu bar row | Replaced by section 3 |
| 12.6 Keyboard shortcuts | Replaced by section 3. Changed keys: Move `Ctrl+M` → **Mod+Shift+M** · New note `Ctrl+Shift+M` → **Mod+J** · Save & add another `Ctrl+Shift+N` → **Mod+Shift+Enter** (Mod+Shift+N is now New Item, Full Form) · Back/Forward on the Mac **⌘\[ / ⌘\]** · Refresh also **Mod+R** · Shortcut list also **Mod+/**. Unchanged: Mod+N, Mod+E, Mod+S, Mod+P, Mod+T, Mod+F, Mod+L / F2, Mod+1–9, F5, Esc, F1. |
| 7.1 Scanner listener | Section 5.4 |
| 7.3 Item header buttons with Alt+letter | Mnemonics only on Windows/Linux. On the Mac the buttons show the menu shortcut in their tooltip instead, because Option+letter types Polish letters. |
| 12.4 Screens, "Users / Categories" row | Categories move to Tools and open to editors (section 9) |
| 14.3 Roles | Category rights split (9.5) |
| 12.5 Error dialog | Message shown in a `ValueArea`, so it can be selected and copied (5.5) |

### 8.4 Tests

| Kind | What |
| --- | --- |
| Shortcut table | No two actions share a shortcut on the same OS. None is in the reserved list (2.2). None uses Ctrl+Alt on Windows/Linux. Run for both a simulated Mac and a simulated Windows (`Platform` is injectable). |
| Build rule | ArchUnit test: no class except `Shortcuts` and `MacKeyBindings` refers to `InputEvent.CTRL_DOWN_MASK` or `CTRL_MASK`. |
| Key maps | With Nimbus loaded and `Platform` set to Mac, after `MacKeyBindings.install()`: `TextField.focusInputMap` maps ⌘C to `copy-to-clipboard` and no longer maps Ctrl+C; `Table.ancestorInputMap` maps ⌘C, ⌘A; ⌥← maps to `caret-previous-word`. Runs on any OS. |
| Clipboard robot tests | AssertJ-Swing, for `JTextField`, `JTextArea`, `JPasswordField` (paste only), `JFormattedTextField`, read-only `JEditorPane`, `ValueField`, `HTable`: select → Mod+C → check the system clipboard; Mod+V, Mod+X, Mod+A, Mod+Z. Each done twice: by keystroke, and by triggering the Edit menu action. Runs in CI on Linux (Xvfb) and Windows. |
| Mac robot tests | The same suite on `macos-latest`. macOS CI runners may not allow the robot to send keys (accessibility permission). If so, these become the manual checklist in 8.5, run before each release. |
| Scanner listener | Synthetic events: ⌘V and Ctrl+V pass through unconsumed; a 9-character burst within 35 ms + Enter is consumed and handled as a scan; an AltGr `ą` typed event passes through. |
| Cut and paste | Cut 3 items, paste on a location → moved in one transaction, history written, Undo Move puts them back. Paste onto a rack opens the Move dialog. |
| Categories | 9.6 |

### 8.5 Acceptance checks (on your Mac)

- [ ] The menu bar is at the top of the screen, with the HomelabInv menu holding About, Settings… (⌘,) and Quit (⌘Q).
- [ ] In every text field (item form, search, scan field, note editor, settings, login): ⌘A, ⌘C, ⌘X, ⌘V, ⌘Z, ⇧⌘Z work, and so do ⌥←/→ and ⌘←/→.
- [ ] A serial number, IP and MAC on the item screen can be selected with the mouse and copied with ⌘C.
- [ ] Selecting 5 rows in the Items table and pressing ⌘C, then pasting into Numbers or LibreOffice, gives 5 rows plus a header in separate columns.
- [ ] ⌘+click adds rows to a table selection. Ctrl+click opens the context menu without changing the selection.
- [ ] Edit → Copy / Paste from the menu bar do the same as the keys, in a dialog as well as the main window.
- [ ] Cut two items with ⌘X, select a shelf in the location tree, paste with ⌘V: they move, and Edit → Undo Move puts them back.
- [ ] Typing Polish letters (⌥A, ⌥E, ⌥L …) in any field types ą, ę, ł and triggers nothing.
- [ ] The same list passes on Windows with Ctrl in place of ⌘, including AltGr letters.
- [ ] Help → Keyboard Shortcuts lists every shortcut from section 3, searchable.

## 9. Adding your own categories

The seeded categories (Server, Hard drive, …) are only a starting point. Anyone with the editor role can create a category straight from the New Item form, give it its own fields, and hide seeded categories they never use.

### 9.1 From the New Item form (MUST)

- The **Category** field is a searchable combo box: type to filter, sub-categories indented under their parent, hidden categories left out.
- The last entry is always **+ New category…**, and a small **+** button sits next to the field. Both open the New Category dialog (9.2).
- Typing a name that matches nothing shows **Create category "Mini UPS"** as the first entry. Choosing it opens the same dialog with the name filled in.
- After saving, the new category is selected in the item form and its custom fields appear below at once. Nothing typed into the form so far is lost.
- The same works in the quick add form (main spec 7.4), the CSV import column mapping (main spec 13.5) and the Claim Tag dialog (main spec 6.6).

### 9.2 New Category dialog

One short form. Only the name is required, and every other field has a sensible default.

| Field | Default | Rules |
| --- | --- | --- |
| Name | what was typed | 1–80 characters, unique (case doesn't matter, thanks to the collation) |
| Parent category | none | Optional. A child inherits the parent's custom fields and its defaults below. |
| Icon | parent's, else `box` | Picker showing the bundled icons in a grid, with a search box |
| Colour | parent's, else grey | Colour swatches, plus **Custom…** (`JColorChooser`) |
| Asset tag prefix | none (uses the global `HL`) | Optional, 2–6 letters A–Z, e.g. `UPS`, `CBL`. Prefixes may repeat across categories. |
| Consumable | parent's, else off | Tracked by quantity instead of status (main spec 8.5) |
| Serial number required | off |  |
| Default label (DYMO) / (Zebra) | parent's, else "DYMO – item" / "Zebra – item" | Combo of templates for that printer family |
| Fields | none | **Copy fields from…** (pick any category, its field definitions are copied), and/or a small table to add fields now: label, type, unit, required. The key is made from the label ("Runtime (min)" → `runtime_min`) and can be edited. |

**Save** (Mod+S or Enter in the name field) creates it. **Save and add fields…** opens the full field editor (9.3) right after.

### 9.3 Managing categories

**Tools → Categories and Fields…** (this moves it out of the Admin menu in 3.9; the menu item is enabled for editors). File also gets **New Category…** (no shortcut).

The window shows the category tree on the left and the selected category on the right: its settings (as in 9.2), its field list with drag-to-reorder, and its item count.

| Action | Who | Rules |
| --- | --- | --- |
| Create a category | editor | As in 9.2 |
| Add a field to a category | editor | New fields start empty on existing items. A required field only applies to items saved after the change. |
| Edit name, icon, colour, prefix, defaults | editor | Name change is logged in history. Items keep their tags (a prefix change affects new tags only). |
| Hide a category | editor | `hidden = TRUE`: left out of the New Item combo and filters, still shown on items that use it. Good for seeded ones you never use. **Show hidden** toggles them back in this window. |
| Move under another parent | admin | No cycles. Inherited fields are recalculated. |
| Change a field's type | admin | Only if every existing value converts cleanly (e.g. text "12" → int 12). Otherwise refused, listing up to 10 items that would fail. |
| Delete a field | admin | Asks first, showing how many items have a value. Values stay in each item's JSON under `_removed.<key>` for 30 days, then the purge job drops them. |
| Merge category A into B | admin | Moves all A's items to B. Fields with the same key carry over. Others are kept as in "Delete a field". Then A is deleted. One history event per item. |
| Delete a category | admin | Only if no items and no child categories use it. Otherwise refused with the counts (merge it instead). |
| Restore default categories | admin | Re-creates any seeded category that was deleted, and un-hides seeded ones. Never touches your own. |

Seeded categories have no special status. Once created, they are ordinary rows you can rename, change, hide or delete like your own.

### 9.4 CLI

| Command | Example |
| --- | --- |
| `inv cat ls` | `inv cat ls --tree --hidden` |
| `inv cat add` | `inv cat add "Mini UPS" --parent UPS --prefix UPS --icon battery --copy-fields UPS` |
| `inv cat field add` | `inv cat field add "Mini UPS" runtime_min --label "Runtime" --type int --unit min` |
| `inv cat edit` | `inv cat edit "Mini UPS" --color '#16a34a' --dymo-template "DYMO – tag only"` |
| `inv cat hide` / `unhide` | `inv cat hide "Fire extinguisher"` |
| `inv cat merge` | `inv cat merge "Old disks" "Hard drive"` (admin) |
| `inv cat rm` | `inv cat rm "Mini UPS"` (admin, only if empty) |

### 9.5 Changes to the main spec

- **Schema** (new migration): `ALTER TABLE categories ADD hidden BOOLEAN NOT NULL DEFAULT FALSE;`
- **14.3 Roles**: the row "Categories, custom fields, label templates, printers, agents" splits. Creating categories, adding fields, editing names and defaults, and hiding become **editor**. Moving, changing field types, deleting fields, merging and deleting categories stay **admin**.
- **2.2 Seed categories**: unchanged, but now documented as editable starting data.
- **Section 3 here**: File gets **New Category…**; Admin → Categories and Fields moves to **Tools**.

### 9.6 Acceptance checks

- [ ] From the New Item form, an editor types "Mini UPS", picks **Create category "Mini UPS"**, adds a field "Runtime (min)", saves, and the item form now shows that field with nothing else lost.
- [ ] A hidden seeded category disappears from the New Item combo but still shows on an item that already uses it.
- [ ] Merging two categories moves every item and keeps matching fields' values.
- [ ] A viewer can't create a category (menu and + button disabled, service refuses).

## 10. Implementation notes

Settled while building (the spec wins; these are the places where the code knowingly differs from a snippet above, and why).

- **5.1 modifier rebuild.** The snippet's `(mods & ~CTRL_DOWN_MASK) | META_DOWN_MASK` keeps the old `CTRL_MASK` bit that `KeyStroke.getModifiers()` also returns, and `KeyStroke.getKeyStroke` turns it back into Ctrl. `MacKeyBindings` rebuilds the modifiers from `SHIFT_DOWN_MASK | ALT_DOWN_MASK` plus Meta. It also visits each `InputMap` once, because Nimbus can share one map between several keys and a second visit would move the added ⌃A/⌃E to ⌘A/⌘E.
- **2.1 Mod in tests and headless runs.** `Shortcuts.mod()` asks `Toolkit.getMenuShortcutKeyMaskEx()` in the running app. With a simulated OS (`Shortcuts.simulate`, used by tests) or headless, it derives Mod from the OS (META on the Mac, CTRL elsewhere), because the toolkit can't be asked there.
- **8.4 build rule.** `CTRL_DOWN_MASK` is a compile-time constant that the compiler inlines, so ArchUnit can't see it in bytecode. `ShortcutsTest` scans the desktop sources instead: only `Shortcuts.java` and `MacKeyBindings.java` may mention `CTRL_DOWN_MASK`, `CTRL_MASK` or a `"ctrl …"` keystroke string. Code that inspects modifiers uses `Shortcuts.ctrlDown/altDown/metaDown`.
- **5.4 Enter.** The Enter key press that ends a confirmed scan burst is still consumed (as SPEC 7.1 had it). Otherwise it would also submit the focused field or the dialog's default button. All other key presses and releases pass through, and keys with Cmd, Ctrl or Alt held are never buffered or consumed.
- **5.5 ValueField focus.** "Focusable by mouse, skipped by Tab" is done without a custom `FocusTraversalPolicy`: a `ValueField` is not focusable until a mouse press makes it so, and goes back to not focusable when it permanently loses focus.
- **5.6 Cmd+click.** In JDK 21 the Basic table, list and tree UIs already toggle a row on Cmd+click (they ask the toolkit for the menu shortcut key), so `HTable`, `HList` and `HTree` only fix Ctrl+click: it still reaches mouse listeners and popup menus, then the selection is put back (or set to the unselected row under the mouse). `HTableTest` keeps the check.
- **Unverified from Linux:** the borrowed Aqua menu bar UI (4.2), the Mac robot tests and the 8.5 checklist need a real Mac. macOS CI runners often never start (SPEC-UPDATE 9), so 8.5 is the manual checklist before each release.
