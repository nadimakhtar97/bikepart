# Keep applicant names out of approval notifications

Before, a member request put the applicant's name in a push notification. A
notification can appear on the lock screen or on a phone where an admin has
signed out. The notification now just asks the recipient to open BikePart to
review the request. Applicant details remain in the signed-in admin screen.

This changes the wording and cuts the applicant's contact details out of the
message-building path. It does not change who can approve a request, which
phones are registered, or retry behavior. A signed-out phone may still receive
the generic alert until device cleanup is addressed separately.

## How to review

Using a test Firebase project and sample accounts, request access with a
recognizable test name. Check that the notification shows no name, phone
number or email while the screen is locked. Sign in as an admin and confirm
that opening BikePart still lets you review the sample request. Do not test
with a real applicant.

The Functions test checks the delivered message with a sample name, email
and phone in the member profile. All 57 Functions unit tests passed with the
pinned Node 22.15.1 and ICU4J parity check. No live push was sent and no phone
was tested.
Reference: [Android notification privacy guidance](https://developer.android.com/design/ui/mobile/guides/home-screen/notifications).
