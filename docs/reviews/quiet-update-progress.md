# Keep the update progress readable without constant announcements

While an update downloads, the screen refreshes the percentage and amount
downloaded. Before, those numbers were inside an area that asks TalkBack to
announce changes. That could interrupt someone reading other controls.

The percentage and Material 3 progress bar are still available. BikePart no
longer asks for automatic announcements on the changing numbers; messages
such as **Verifying the downloaded update** still use the status announcement
area. Downloading, verification, and installation work as before.

## How to try it

On a test phone with TalkBack enabled, use a spare build and a sample update.
While the download is running, move focus to a nearby button. The changing
byte count should not keep interrupting you. Move focus back to read the
current progress, then check that the verification message is announced.
You can stop before installation.

The new Compose test supplies two sample progress values and checks that the
text and progress bar are still exposed without the live region. It then checks
that verification uses the live region again. This test requires an Android
device or emulator; a passing PR build alone does not verify spoken feedback.

Reference: [Android’s Compose accessibility guidance](https://developer.android.com/develop/ui/compose/accessibility/semantics#alerts-and-pop-ups)
recommends against automatic announcements for frequently changing content.
