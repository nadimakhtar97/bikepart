# Product labels: preview, review and print

Labels identify a product, not an individual piece or a storage location.
Use the 50 × 30 mm package label for packets and the 70 × 40 mm shared-bin
label for a bin containing the same product.

- The permanent QR identifies the product. It contains no selling price or
  stock count. Scanning resolves the latest available catalog information;
  changing the price does not require reprinting.
- Human-readable labels use the title, category, actual brand when present,
  fitment and description where space permits. No internal SKU is printed.
  Long text is bounded by the physical media and readable QR area.
- Choose the format and copies, review exactly the artwork the printer will send,
  then confirm the loaded roll, calibration, material and count. Permission
  callbacks never start printing automatically.
- USB status stays inline in the print review; a transient snackbar must not
  obstruct the fixed Print action. After uncertain output the device journal
  prevents a second send until the operator inspects output and explicitly
  chooses the remaining quantity.

## Review with a test product

1. Add a product with category and description, choose each label format and
   confirm that the preview has no SKU or price. Scan the QR before and after
   changing the selling price; it must resolve the same product.
2. Open Review labels and verify printing is disabled until confirmation.
3. Test permission denial and approval, then interrupted sending with a fake USB
   transport. Inspect output, explicitly select remaining copies and confirm
   again. Stock and sales must not change.

The Android emulator can verify preview rendering, QR decoding, local preferences,
permission callbacks and interrupted-output handling with simulated USB. It cannot
confirm the physical printed result. Physical acceptance on the intended TE244,
USB/OTG phone and both calibrated rolls remains required before real shop use.
