# Change a label roll or printer

**Initial fixed-profile implementation merged.** This design describes the
approved TE244 USB configuration, two rolls and 100-copy ceiling; see
[#465](https://github.com/nadimakhtar97/bikepart/pull/465)–
[#468](https://github.com/nadimakhtar97/bikepart/pull/468). The
[screen mockup](reviews/print-profiles.md), [architecture decision](adr/0013-print-profiles.md)
and [delivery and acceptance plan](print-profiles-plan.md) are design and acceptance
references, not hardware sign-off. Use the [current counter guide](usb-label-printing.md)
for the actual steps. Physical acceptance and additional hardware remain separate gates.

**What can I change?** Choose a label roll and copies for the job. In More,
choose the printer configuration for this phone. Start with the existing TE244
over USB, TSPL at 203 DPI, and the two existing rolls. Other sizes, connections,
resolutions and settings become available only as tested combinations. Even
the current path still awaits [physical acceptance](usb-label-printing.md).

## Two everyday changes

- **New roll.** Move from Package 50 × 30 mm to Shared bin 70 × 40 mm.
  Load the roll, calibrate the printer for the material and gap, select Shared bin
  on the product and review one copy. Check the sample and scan it. If five
  labels were needed and that one is usable, explicitly request four more.
  Saving the default is optional. The package labels already on the shelf still work.
- **Replacement printer.** Resolve any uncertain output on the old unit first.
  Connect one replacement TE244. Check the printer selection on this phone,
  verify its resolution and calibrate each roll before use. Grant USB access
  if prompted, reconfirm and check one sample. A different model or a 300 DPI
  unit needs its own qualified configuration before printing. Keep existing
  labels through the switch. A price edit also requires no reprint.

## What exists at develop 51094c34

[LabelMedia and content](../app/src/main/java/com/nadim/bikepart/shop/Labels.kt)
define two sizes and Package × 1 as the initial preference.
[Preview](../app/src/main/java/com/nadim/bikepart/ui/labels/LabelPreview.kt)
renders at eight dots/mm with QR on the right.
[USB encoding](../app/src/main/java/com/nadim/bikepart/printing/UsbLabelPrinter.kt)
independently assumes the same pitch and byte-aligned rows. The
[merged product flow](reviews/product-label-review-flow.md) governs artwork.
The current USB guide describes the right-side QR and no visible SKU. The older
left-QR, visible-SKU description in [historical preview notes](label-previews.md)
is retained as history.

## Profile contract

| Choice | Owns | Initial options and limits |
| --- | --- | --- |
| Printer Profile | Stable ID and revision, model, command language, transport, native DPI and actual dot pitch, approved media and printable bounds, orientation, offsets and hardware settings | TE244 · TSPL · USB · 203 DPI. Fixed 8 dots/mm, direction 1, reference 0,0. Preserve printer calibration. |
| Label Profile | Stable ID and revision, physical width and feed height in mm, layout/template revision, default copies | Package 50 × 30 or Shared bin 70 × 40. One copy initially. Saved count seeds the selected default. Job overrides never mutate the profile. |
| Job | Exact profile revisions, effective settings, current product identity and content, resolved raster and count | A single foreground review. No saved permission, confirmation or runnable job. |

Treat DPI as a physical property of the selected print head. Changing the
connection selects a qualified transport for that model. Show fixed fields
as read-only. Never offer a free DPI override, editable command strings or a
generic USB fallback. Gap, sensor mode, ribbon/material, speed and darkness
stay printer-managed initially. Future controls require adapter-specific
units, ranges, increments, interactions and a tested reset to known settings.
Unknown settings stay unavailable. Changing a saved preference sends no bytes.

### Validate before review and again before output

1. Resolve known revisions and an approved printer, roll and template pair.
   Offer offline artwork preview even when disconnected. For a missing or
   retired selection require explicit reselection. Preserve invalid saved data
   for diagnosis. Never silently substitute the first available printer.
2. Accept positive whole copies only. The initial job and saved-default
   limit is **100** to bound accidental runs. Above-limit
   legacy counts need explicit correction. Reject empty, fractional, negative,
   zero or overflowing input without clamping. No multiplication by stock.
3. Use checked dimensions and pitch. Package gives 400 × 240 dots, 50 bytes
   per row. Shared bin gives 560 × 320, 70 bytes per row. Check allocation
   bounds before rendering. Reject unsupported rounding, non-byte-aligned
   widths, rotated sizes, out-of-bounds offsets, clipped print areas or
   unqualified media. Never scale to fit an unknown device.
4. Keep a readable title and the complete product QR with integer modules,
   four white modules on each edge and error correction M. Reserve that space
   before text. Keep category, explicit active brand/manufacturer, make/model
   fitment and description where available and space permits. Prioritize
   fitment over optional detail, ellipsize long text and omit absent fields.
   Never infer part brand from motorcycle make. Block layouts below the
   sample-verified minimum module size or missing required content.
5. Display the exact final monochrome raster, unfiltered and at its aspect
   ratio. Freeze it for the encoder. Only the screen display may resize.
   Show copies and hardware outside the artwork. No visible SKU, price or
   stock. QR stays `bikepart:1:<datasetUuid>:product:<productUuid>`.
   Scanning resolves the latest locally available price for that product,
   which may lag while offline. No embedded amount, quantity or profile ID.
6. Recheck access, journal, connection and snapshot at dispatch. A change to
   shop, product artwork, profile, count, calibration, device or access
   invalidates confirmation. Rebuild review when its inputs change. Require
   physical confirmation of printer, loaded roll, material, calibration and
   count every time. The app cannot sense a roll swap or reliably distinguish
   identical replacements. Recheck after any swap even without a USB event.

## Output and recovery

Keep the [existing access gate](../app/src/main/java/com/nadim/bikepart/ui/Screen.kt)
for both settings and labels (Admin in shared shops). Respect existing offline
workspace eligibility. No new network check or offline grant. Block unknown,
changed or revoked access immediately, discard stale callbacks and stop
unsent work. USB permission never grants shop access.

- Require USB host, exactly one recognized TE244 and one unambiguous usable
  bulk-OUT path. Denial, missing hardware or ambiguity before sending means
  zero output from this attempt. Permission requests clear confirmation.
  Grant only updates status. Check the actual device and permission again.
- Serialize sends and inspection across profiles. Before the first byte,
  durably record a non-replayable description in the device journal. Block
  on pending, unreadable or unwritable state. Keep the gate on clear failure.
  Switching phones cannot resolve another phone’s outstanding job. Inspect
  the old printer and output manually before any replacement starts work.
- Send one complete stream per copy. Stop at chunk/copy boundaries on cancel,
  exit, detach or access loss. A bounded write can finish and buffered labels
  can emerge. Never retry a short write, timeout or interrupted command.
- Even complete transfers require inspection. After interruption wait for
  sending to stop, power-cycle the TE244 and count usable labels. Acknowledge
  inspection, clear the count and either leave or review only the manually
  entered remainder. No automatic replay on grant, reconnect, recreation,
  restart, restore, profile change or inspection. No stock, sale, cart,
  checkout, price or identity writes in any print path.

## Out of scope

Receipt printing, per-piece tracking, visual template editors, arbitrary
dimensions, background queues, remote printing, new IAM roles, Approval Hub
changes, cloud profile distribution and new hardware integrations are separate
decisions. No driver SDK, platform service, deployment or hardware action here.
