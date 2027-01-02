# TE244 USB label printing

Implemented 2026-11-12. **Physical acceptance pending:** the intended phone and
TE244 were not connected. The user explicitly requested recording this as pending.
Software tests and emulator screenshots are not hardware compatibility evidence.

## Set up this phone first

Use the Admin account; the label and printer settings screens are Admin-only
in shared shops. In **More → Printer and labels**, check **TE244 · USB · 203 DPI**
and tap **Use on this phone**. Wait for **Selected on this phone**. This saves a
printer choice, not a USB permission or a print job. It applies only to the
current phone and workspace; a fresh installation or restored workspace needs
its own setup. Other printer models, DPI values and connections are not
available.

If the app cannot read or save the selection, retry the setup. If it says to
update BikePart, use a compatible app build rather than clearing app data.
Reader errors or an outstanding print record can block printing even with a
selected printer. Do not bypass the inspection record.

## Print at the counter

1. In **Stock**, open the part and choose **Preview product labels**. Select
   **Package (50 × 30 mm)** or **Shared bin (70 × 40 mm)**, enter **Label copies**
   (1–100 whole copies), and check the artwork. The QR identifies the product,
   including a shared bin, not an individual piece or shelf location. The label
   shows identifying product text and QR, not a visible SKU, price or stock.
   **Save label preferences** is optional and changes the default roll/count,
   not the printer choice. Tap **Review labels**.
2. Connect exactly one TE244 using the phone's USB host (OTG) adapter. Load and
   calibrate the selected roll on the printer. Under **USB label printing**,
   check the printer, roll, calibration and copy count, then tap **Print
   confirmed labels**. If Android asks for USB access, granting it sends
   nothing. Confirm the roll and copies again and tap **Print confirmed
   labels**. Reconnecting may require permission again.
3. Check the printed labels before using them. A “copies sent over USB” message
   is not proof that those labels printed. For the pilot, start with one
   physical sample on each roll and scan it to verify that BikePart finds the
   right part. If the sample is usable, review only the remaining copies.

## If printing stops or the count is uncertain

- Wait for sending to stop. **Cancel unsent copies** does not cancel labels that
  are already being sent or queued in the printer. After an interruption,
  turn the TE244 off and back on before retrying, then inspect the actual output.
- Count usable labels, not USB sends. If you asked for five and only three
  usable labels came out, you need two more. When BikePart shows
  **Inspect previous output**, acknowledge it with **I inspected output and
  reset the printer** only after checking the labels and resetting the printer
  if the send was interrupted.
- If copies are still needed, enter only that number in **Label copies**, preview
  again, and explicitly confirm the next print. If all usable labels are there,
  leave without reprinting. Returning to the page does not resend the old job.

Android's [USB host guide](https://developer.android.com/develop/connectivity/usb/host)
explains why USB access can be requested again after a device is disconnected.

## Adapter and workflow

The app uses Android USB host APIs directly, without a PC, network, Bluetooth,
Android print service or receipt-printing protocol. USB host support is optional
for installing the app and checked before printing. Exactly one device whose USB
product descriptor identifies TE244 is required; missing/unrecognised descriptors
or ambiguous bulk-OUT endpoints fail closed pending descriptor/firmware review.
No alternate model is silently accepted.

The documented command path is TSC TSPL/TSPL2: SIZE, DIRECTION, REFERENCE, CLS,
BITMAP in overwrite mode, and PRINT 1,1. The exact preview bitmap is rasterized at
8 dots/mm (203 DPI), MSB first, white bits set and black bits clear. Product strings
never become printer commands. A separate complete command stream is submitted
for each copy; short writes, timeouts and disconnects are never retried. Existing
calibrated gap/sensor/ribbon settings are preserved rather than guessing consumables.

References:

- [Android USB host guide](https://developer.android.com/develop/connectivity/usb/host)
- [TSC downloads](https://in.tscprinters.com/en/downloads)
- [TSC TSPL/TSPL2 programming manual download](https://fs.tscprinters.com/en/dl/1/2541)
  (retrieved during implementation; BITMAP example on printed pages 67–68 confirms
  width in bytes, height in dots, overwrite mode and bit polarity. Exact firmware
  command support and physical orientation remain hardware acceptance gates).

An authorized Admin previews the selected roll and copy count (1–100), then
separately confirms the loaded/calibrated profile and copies. Permission approval only enables the next
explicit confirmation; it never sends a pending job. Cancellation and leaving the
screen stop unsent work at copy/chunk boundaries. A USB write already in progress
can run until its bounded timeout. Sent or printer-buffered output cannot be recalled.

Before sending bytes, an atomic device-local record is persisted under Android's
no-backup directory. It holds a description, not replayable commands. Every send,
including apparent USB success, remains unconfirmed until staff inspect physical
output. Reconnect, process restart and recreation do not resend. After interrupted
output, power-cycle the printer to discard partial binary commands, inspect labels,
acknowledge inspection, and enter a fresh remaining-copy count before previewing
and confirming again. An Admin can acknowledge and leave when no copies remain.
Only one send/inspection operation can run at a time in the app process.

Printing does not write shop data, revise stock, change identity or enter a cash
checkout transaction. No shop schema migration is needed. Device-local printer
selection and recovery records are intentionally excluded from transfer/backup. Saving label preferences is separate from printing; the
saved roll/count can be restored, but hardware selection and confirmation
are not transferred. See [backup and recovery](backup-and-recovery.md).

## Software verification (original November 2026 implementation)

The following results are historical evidence for the original USB path, not a
fresh run on the current version. The subsequent profile and recovery work was
merged in [#465](https://github.com/nadimakhtar97/bikepart/pull/465)–
[#468](https://github.com/nadimakhtar97/bikepart/pull/468); see the
[profile design and limits](print-profiles.md). Physical acceptance remains open.

`LabelPrintingTest` exercises interrupted output, cancellation and restart recovery
without replay, and checks literal TSPL bitmap bytes and one-copy commands.
`LabelWorkflowTest` uses the complete app and real Room persistence: permission
denial/grant callbacks do not send, a staff-confirmed transport failure blocks
resending, inspection requires a fresh remaining-copy count, and explicit printing
leaves the entire shop snapshot unchanged. A separate recreation test retains the
device-local inspection record and handles unavailable USB host/printer support.

App/test Kotlin compilation passes. The eight media/appearance/font-size
combinations were captured, with normal and 200% text, and the controls were
visually inspected under `.scratch/usb-visual/`. All 94 theme contrast checks pass.
Actual phone, TalkBack listening and physical output checks remain pending.

The exact staged USB code was built separately under
`.scratch/usb-verification-20261112/` to exclude concurrent backup edits:
compilation, all seven unit tests, and lint pass (zero errors, 16 warnings).
All four `LabelWorkflowTest` methods pass on that snapshot, including the new
permission/failure workflow. Evidence: `.scratch/usb-snapshot-static.log`,
`.scratch/usb-final-workflows.log`, and `.scratch/usb-final-label-results.xml`.

The full instrumentation run completed once: 105 tests, 102 passed and three
UI timeouts (checkout pending edits, search threshold controls and fitment draft
cancellation). Checkout/search timeouts were also recorded by the preceding
label-preview ticket. This is not claimed as a green full-suite run. Full-run
evidence is preserved in `.scratch/usb-full-results.xml` and `usb-full.log`.

All three timed-out methods have passing targeted reruns on the USB snapshot.
Fitment also failed its first isolated rerun, then passed on both the unchanged
starting commit and a repeated USB-snapshot run; its timing cause remains
unconfirmed. No unrelated fitment/checkout/search code or assertions were changed.
Evidence: `.scratch/usb-timeout-reruns.log` (checkout), `usb-search-rerun.log`,
`usb-fitment-rerun.log`, `usb-baseline-fitment.log`, and `usb-fitment-final.log`,
with corresponding result XML files. The final merged checkout, including the
concurrently committed local-backup work, also passes app/test compilation and
all seven unit tests (`.scratch/usb-merged-check.log`).

Independent code reviews against starting commit `4c804348` completed after the
external USB boundary and permission/failure UI coverage were added:

### Standards

No findings in the current working tree or follow-up USB boundary/UI test delta.
The confirmation row exposes a labelled checkbox with a 48dp minimum target.

### Spec

No implementation defects or scope creep. The added UI-triggered failure and
permission callback checks resolve the initial workflow-coverage limitation.
Hardware acceptance is explicitly pending at the user's request.

Review totals: Standards — zero outstanding; Spec — zero implementation findings,
with physical acceptance pending.

## Physical acceptance record — pending

Record tester/date, actual samples and outcomes for each row before accepting USB
integration. Preserve failed samples and return unreadable labels for layout repair.

| Check | Evidence to record | Result |
| --- | --- | --- |
| Intended phone | Model, Android version, USB host/OTG adapter/cable, offline first print | Pending |
| Exact printer | TE244 serial, firmware/self-test, 203 DPI, USB VID/PID/product name/interfaces/endpoints, TSPL support | Pending |
| Phone-local setup | Admin selects TE244; fresh/restored phone requires own selection; no output from selecting | Pending |
| Permission | Grant and denial with truthful feedback and no implicit send | Pending |
| Calibration | Gap/sensor, offsets, orientation, feed and safe margins on each roll | Pending |
| Package roll | Actual 50 × 30 mm media, material/adhesive/ribbon settings, sample | Pending |
| Shared-bin roll | Actual 70 × 40 mm media, material/adhesive/ribbon settings, sample | Pending |
| Layout | Long title (up to three lines), available identifying text and QR on right; black-on-white artwork, no visible SKU, price or stock on either roll | Pending |
| QR | Final real identity, four-module quiet zone, offline phone scanning on both rolls | Pending |
| Reconnect/failure | Disconnect during header/bitmap/print, inspect counts, power-cycle, explicit remaining copies, no duplicate resend | Pending |
| Cancellation | Before send, during transfer, after printer buffering; unsent copies stop, warning is accurate | Pending |
| Restart | Kill/reopen mid-send; inspection record survives and nothing resends | Pending |
| Stock/identity | Print, reprint, fail and cancel leave stock, SKU and QR identity unchanged | Pending |
