# Primary catalog form and lifecycle

The real Create Product screen now uses the same verified direct primary authority as checkout. The form's stable operation ID is also the new product ID. Product identity, initial stock, custom definitions/options and values, photo references and one signed opening journal commit together in Room. Private buying cost and photo transfers are still separately permissioned metadata, not embedded in the public stock command. The existing primary lifecycle methods now drive archive, delete and restore from the real UI.

A retry uses the original operation ID and exact logical form input. Online status failure never becomes an offline grant; only the selected unblocked device may perform a direct stock-changing catalog action. Secondary catalog request mediation follows (runtime remains inactive); the direct route refuses independent secondary writes.

The signed catalog change list remains bounded to the existing 16-record/100 KiB contract; large catalog size does not require loading or reserving every SKU for one opening. The real API37 test creates a custom choice field with initial stock, verifies the atomic publication and retries, and refuses an archive while stock remains.
