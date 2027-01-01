# Checkout and cart regression fixtures

## Why this matters

Some older Android tests could fail even when checkout worked. The notification request could cover the app before its first screen was ready, and a daily draft number may appear on more than one item. The old test could then open the wrong draft or give an unclear failure.

## What changed

- Grant the notification permission in the checkout test setup, as other UI tests do. Wait for the first Compose screen without treating a temporary absence as a crash; retain a useful timeout if the screen never appears.
- Select the Sales tab by its role, use the actual displayed draft and receipt numbers, and identify the two synthetic carts by their distinct customer names. Choose the delete menu within that customer's draft row.
- Existing assertions for cart edits, stock, cash, receipt identity, retries, and recovery remain intact. App runtime, permissions, stock rules, and release settings are unchanged.

## How to review

Use the synthetic Debug fixture and isolated Firebase emulators described in [SETUP.md](../../SETUP.md). Run CheckoutWorkflowTest and CartWorkflowTest with the Android test runner, then the checkout, persistence, customer contacts, daily draft, camera restoration, and phone replacement suite. An emulator may show different daily numbers; the test should still open the intended draft and verify the same business outcomes.

## Evidence

Base: develop `aff45a963deb9fd763e2376cd15b416f5dd3628d`. Fresh Debug and test APKs compiled; actual API 37 Android emulator and loopback synthetic Auth/Firestore/Functions only. Initial 34/40, then corrected checkout/cart classes 10/10, then 40/40 in a fresh independent emulator (159.497 seconds). No test skipped, no AndroidRuntime crash. The same base passed 148/148 backend integration tests and 37/37 compiled Firestore rules tests, without skips. The 40 Android cases cover CheckoutWorkflowTest, CartWorkflowTest, CheckoutRepositoryTest, CheckoutTest, ShopPersistenceTest, CustomerContactsTest, DailyDraftTest, CameraWorkspaceRestorationTest, DurableCameraDraftTest and PhoneReplacementTest.

No physical phone, hosted Firebase, USB hardware or signed Production rollout was tested. This is not release approval.
