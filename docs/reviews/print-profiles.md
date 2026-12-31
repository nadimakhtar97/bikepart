# Printer and labels · screen proposal

**Approval mockup** for the [profile design](../print-profiles.md). Synthetic
phone wireframes. The QR block marks the artwork position and cannot be scanned.

## A · More → Printer and labels

Place a row beside Appearance with the current printer and connection.
Keep frequent roll and count changes in the product flow.

```text
┌──────────────────────────────────────┐
│ ‹       Printer and labels           │
│                                      │
│  This phone                          │
│  ╭────────────────────────────────╮  │
│  │ Printer              TSC TE244 │  │
│  │ Connection                 USB │  │
│  │ Resolution             203 DPI │  │
│  │ Language                  TSPL │  │
│  ╰────────────────────────────────╯  │
│  Only this configuration is listed.  │
│                                      │
│  Calibration                         │
│  ╭────────────────────────────────╮  │
│  │ Gap, sensor and ribbon         │  │
│  │ Set these on the printer.      │  │
│  │ Check feed after changing roll.│  │
│  ╰────────────────────────────────╯  │
│                                      │
│  Label default                       │
│  Package · 50 × 30 mm · 1 copy       │
│  Change on the product label screen. │
│                                      │
│        [ Use on this phone ]         │
└──────────────────────────────────────┘
```

First setup saves a local selection only. For an unchanged selection show
“Selected on this phone” instead of a redundant button. On failure retain the
old value and show “Couldn’t save printer. Try again.” When multiple options
qualify, each editable row opens a single-choice list with its current
selection. Show dependent DPI and connection constraints before saving.
No selectable placeholder for untested hardware.

## B · Stock → Product → Product labels → Review labels

```text
┌──────────────────────────────────┐   ┌──────────────────────────────────┐
│ ‹        Product labels          │   │ ‹         Review labels          │
│                                  │   │                                  │
│  Roll                            │   │  TE244 · USB · 203 DPI           │
│  ○ Package        50 × 30 mm     │   │  Shared bin · 70 × 40 mm · 2     │
│  ● Shared bin     70 × 40 mm     │   │  ┌────────────────────────────┐  │
│                                  │   │  │ Brake pads        ▓▓ ▓▓ ▓▓ │  │
│  Label copies                    │   │  │ Brakes            ▓ ▓▓▓ ▓  │  │
│  [ − ]       2        [ + ]      │   │  │ Acme              ▓▓  ▓ ▓▓ │  │
│                                  │   │  │ Front pair        ▓ ▓▓ ▓ ▓ │  │
│  Saved · Package · 1 copy        │   │  │ Fits Atlas 125    ▓▓ ▓▓ ▓▓ │  │
│  Save label preferences          │   │  └────────────────────────────┘  │
│                                  │   │  Edit                            │
│  Printer and labels           ›  │   │  USB access granted. Check       │
│  TE244 · USB · 203 DPI           │   │  the roll and confirm again.     │
│                                  │   │                                  │
│  Load and calibrate the          │   │  □ I checked the printer, roll,  │
│  70 × 40 mm roll before print.   │   │    material, calibration and     │
│                                  │   │    2 copies.                     │
│                                  │   │                                  │
│        [ Review labels ]         │ → │    [ Print confirmed labels ]    │
└──────────────────────────────────┘   └──────────────────────────────────┘
```

Retain the live artwork on the scrolling edit page (omitted above for space).
Review uses the same raster. Print stays disabled until checked and all gates
pass. Edit or a settings detour returns to the draft with confirmation cleared.

## C · Inline changes on Review labels

| State | Visible guidance | Available action |
| --- | --- | --- |
| Missing or incompatible profile | “Choose a printer that supports this roll.” | Printer and labels or Edit |
| Offline, USB absent | “Connect one TE244 by USB.” | Preview remains available |
| Permission denied | “USB access denied. Nothing sent.” | Confirm again to request access |
| Sending | “Sending copy 2 of 5. Sent copies may still print.” | Cancel unsent copies |
| Stopping | “Waiting for the current transfer to stop.” | Disable another send and inspection |
| All transfers complete | “5 copies sent. Check the labels.” | Inspect output |
| Interrupted or reopened | See below | Inspection only before another send |

```text
┌──────────────────────────────────────┐
│  Inspect previous output             │
│  Shared bin · 5 requested            │
│  Some labels may still print.        │
│  After interruption, switch the      │
│  printer off and on. Count usable    │
│  labels before printing again.       │
│                                      │
│  [ I inspected output and reset      │
│    the printer ]                     │
└──────────────────────────────────────┘
           ↓ explicit acknowledgement
    Blank copies → enter 2 if 3 usable
                 → review → confirm
                 or leave if complete
```

Follow [BikePart UI guidance](../ui-guidelines.md). Use localized Material 3
rows, 16dp margins and rounded grouped surfaces, constrained width, 48dp
targets, wrapping text and pinned inset-safe actions. Announce inline status
politely without a snackbar covering Print. Read title, roll and count aloud.
Keep the label black on white in either theme. Enlarge UI text independently.

Use the shared Navigation 3 predictive Back owner. Cancel preserves the draft,
commit navigates once, and busy or permission changes invalidate gestures.
The system owns USB prompts. Stop unsent work on exit. Preserve draft values
through recreation, never a send or checked confirmation. Honor reduced motion.
