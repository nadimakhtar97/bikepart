# Keep stock results when closing the keyboard

The back arrow inside the Stock search field used to clear the search text
when it closed the keyboard. If you had found the right part, the results
could disappear just as you made room to read them.

The arrow now finishes editing without clearing the Stock search. The
separate **Clear search** action still erases the query. Other search fields
are unchanged. The app uses the same Material 3 field and icon buttons.

On a test phone, search Stock for a sample part. With the keyboard open,
tap the arrow: the field should lose focus and the same result should stay.
Tap the clear icon to remove the text intentionally. Try at large text size
and listen for **Finish editing search** with TalkBack.

The existing search workflow test now checks the retained query, focus and
result. Resource XML and whitespace were checked locally. The Android
workflow covers build, lint and JVM tests; the device test, keyboard and
TalkBack were not run locally.

Reference: [Android's Compose text input guidance](https://developer.android.com/develop/ui/compose/text/user-input).
