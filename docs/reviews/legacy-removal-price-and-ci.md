# Preserve prices in open product forms and unblock PR checks

If a product form opens at ₹80 and a newer ₹95 price reaches the phone while the
form is open, renaming the product should leave the price at ₹95. The form now
sends a price only if the user changed its value from the opening price. A
deliberate price edit still goes through the usual validation. New products
still use the price the user entered.

GitHub's Functions check hit a download rate limit before any tests ran. It now
fetches the same ICU4J library from the
[Google-hosted Maven Central mirror](https://docs.cloud.google.com/docs/buildpacks/java)
first and tries Maven Central if that download fails. The same version and
SHA-256 check still apply. Tests do not run if the downloaded file fails that check.

To try the price fix, open a product at ₹80 on a test phone, let a ₹95 price
change reach it while the form is open, rename the product without touching the
price, and save. Confirm ₹95 remains, then make an intentional price edit and
confirm it saves. The JVM test checks what the form sends; the device test
checks the saved price and that the outgoing title edit carries no stale price.

For CI, run `bash tools/ci/test-functions.sh` with the Node version in
`functions/.node-version`. Check the PR's Actions run for results. This change
does not include the separate backup restore and stock-sync findings.
