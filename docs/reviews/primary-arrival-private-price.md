# Preserve an Admin's current buying-price intent

Receiving stock can record a historical unit cost and update the current buying price. A secondary Admin's original signed command can include a private edit stamp issued by their device. The selected checkout phone receives only the redacted quantity command. In the same authoritative Firestore transaction that confirms the stock movement, the server derives one private productCosts edit from the exact original Admin identity, cost, product and stamp.

The ordinary field-level last-writer-wins rule still applies: a late arrival cannot overwrite a newer Admin price edit. A real zero is not treated as missing. The confirmed stock request requires the corresponding immutable metadata result (applied or superseded); a duplicate cannot create a second movement or revision. The ordinary metadata route cannot steal a reserved stock request ID. The origin's permission is checked and the private head remains inaccessible to Owner/staff.

Android captures the stamp in the same Room transaction as the outgoing request using its existing monotonic edit clock. Retries compare logical form input and replay the original signed bytes; they do not mint a new stamp. A real API37 test reproduces the missing stamp before the change and verifies the Admin price head after Owner execution. The new strict runtime remains inactive.
