# BikePart branding — Sprocket B

The approved editable master is [sprocket-b.svg](sprocket-b.svg), using a 108×108
viewBox with separate `background` and `foreground` groups. Brand colors are
`#234D94` and `#F7FAFF`. The letter and sprocket are paths, not fonts.

For Android, the two existing `mipmap-anydpi` launcher aliases each reference
three drawable layers: the solid background, the original foreground paths,
and their opaque, transparent-background monochrome counterpart. Android
chooses the launcher mask and system-themed color. Keep the paired density
WebP fallbacks consistent with the same design. Read the [review note](../reviews/sprocket-b-icon.md)
for the actual Android render and verification.

[512×512 PNG for Google Play](bikepart-play-store-icon.png) is a full square,
unrounded RGBA file with generous outer margin. It is an export, not a published
store listing. Preserve the editable SVG as the source for future changes.

References: [Android adaptive icons](https://developer.android.com/develop/ui/compose/system/icon_design_adaptive)
and [Google Play preview assets](https://support.google.com/googleplay/android-developer/answer/9866151).
