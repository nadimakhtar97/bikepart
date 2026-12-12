# Read Sync status without redoing work

The old guide said the app showed a last successful sync time. The
[current guide](../sync/live-sync-explainer.md#9-using-it-day-to-day) instead
explains the messages the screen actually shows: queued stock changes and
sales, stock that needs review, phone enrollment, and private photos. It
also separates seeing a change on one phone from seeing it on both.

To try the guide in a test shop, use two enrolled phones with sample parts.
Make a supported stock change while one phone is offline and check its
waiting count. Reconnect, look for the change on the second phone, and
record which checks passed. Do not make the same change twice.

The labels and menu were checked against the app code, and links and
whitespace were checked. No live shop, phone, or emulator was used. This
changes only the documentation.

Reference: [Android's offline-first guide](https://developer.android.com/topic/architecture/data-layer/offline-first)
describes the difference between saving locally and delivering queued work.
