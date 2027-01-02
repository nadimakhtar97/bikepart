# Review the current TE244 counter guide

## What changed and why

The old guide told an operator to tap **Preview label** and omitted the
phone-local printer selection. Current BikePart uses **Review labels**, requires
the Admin to select the TE244 on this phone, and accepts 1–100 whole copies.
The old acceptance table also asked for a visible SKU, which current artwork
deliberately omits. The prior design documents still said “proposed” even
though the initial profiles were merged.

The [counter guide](../usb-label-printing.md#set-up-this-phone-first) now
explains the current steps and marks the original test results as historical.
The design and delivery plan distinguish merged source from physical acceptance.

## How to review

In a disposable sample shop, sign in as Admin and open **More → Printer and
labels**. Check **Use on this phone** and then **Selected on this phone**.
Open a sample brake pad from Stock, choose its product-label option, select
one copy and **Review labels**. Check the right-side QR, absence of visible SKU,
price and stock, and the explicit confirmation requirement. Try 101 copies:
review must not proceed. Do not send to a live printer as part of a docs review.

After a separate authorized physical test, count usable output before
acknowledging the inspection record; if five were requested and three usable,
review two more copies only. See the [physical acceptance table](../usb-label-printing.md#physical-acceptance-record--pending).

## Verification and limits

Checked navigation, strings, count boundary, raster layout, selection scope,
USB permission and recovery against current develop source and the merged
profile PRs #465–#468. Android's [USB host documentation](https://developer.android.com/develop/connectivity/usb/host)
confirms that access permission is temporary until disconnection. No new runtime
behavior, APK build, device run, print or hardware acceptance is claimed.
