# Spare Parts Shop

The shop's inventory and cash-sale vocabulary.

## Language

**Catalog**:
The shop's single collection of stocked product records. Archived products remain in its history.
_Avoid_: Shared catalog, local catalog, when referring to the shop's product records

**Stocked product**:
A distinct kind of item whose quantity the shop tracks separately. Brake pads and loose nuts or bolts have separate stock records.

**Archived product**:
A stocked product removed from active selection while its details and history remain readable. Archival requires zero stock and no references from unfinished carts.

**SKU**:
A permanent, automatically assigned identifier for a stocked product. Changes to its descriptive details do not change its SKU.

**Shared item QR**:
A QR label identifying a stocked product, including loose items in a bin. It does not identify each individual piece; the cashier supplies the quantity.
_Avoid_: Per-piece QR, when referring to a shared label

**Barcode alias**:
A manufacturer or other external barcode explicitly linked by staff to one local stocked product or product template, allowing it to be found by scanning.

**Cart**:
An unfinished sale that staff can pause and resume while serving other customers.

**Quoted unit price**:
The product's selling price for a line in an unfinished cart, including additional quantities on that line. Changing the product's selling price updates that line in every unfinished cart; removing the whole line ends it, and adding the product again uses its current selling price.

**Opening stock**:
The starting quantity of a stocked product when the shop begins tracking it.

**On-hand stock**:
The current quantity of a stocked product recorded by the shop. Quantities in unfinished carts do not reserve any of it.

**Buying price**:
The latest known amount the shop pays per piece for a stocked product. An unknown buying price is recorded as ₹0.

**Low-stock threshold**:
The alert defaults to 1 piece. Saving a blank or zero resets it to 1. A higher whole number alerts earlier. Positive stock at or below the threshold is low. Zero stock is always out of stock.

**Stock arrival**:
A received quantity of an existing stocked product, with the purchase cost of that arrival retained in its history.

**Stock correction**:
A reasoned adjustment for a physical count difference, damaged stock or lost stock. It does not represent a customer refund.

**Sale**:
A completed cash sale retained in the shop's history. An unfinished customer bill is a cart.

**Product template**:
A reusable set of catalog details copied into a new stocked product for editing. Later template changes do not change products already created from it.

**Product category**:
A classification for stocked products that can define shared descriptive fields.

**Motorcycle make**:
The manufacturer that identifies a group of motorcycle models, such as Honda.

**Motorcycle model**:
A motorcycle model belonging to one make and used to describe product compatibility.

**Fitment**:
The motorcycle compatibility assigned to a product by the shopkeeper or staff, potentially covering several makes and models. Fitment starts as unknown until staff identify it.

**Category attribute**:
A descriptive field defined for products in a category, such as bolt diameter or oil bottle volume. It may be required or optional.

**Product custom field**:
A descriptive field added to one product, which becomes a category attribute only when staff explicitly choose that broader scope.

**Storage location**:
A bin, shelf or other place where staff can find a stocked product. A product can have several locations while retaining one combined stock count.

**Managed photo asset (planned)**:
Verified immutable compressed product image identified by SHA-256 and byte size within one shop dataset. Provider location is server-owned and can change without changing the reference. See [managed photos](docs/sync/managed-photos/README.md).

**Shop backup**:
A recovery copy of the shop's catalog, stock and sale history, unfinished carts, settings and associated files. It includes only changes successfully backed up; changes still held solely on a lost phone cannot be recovered from it.

**Restore point**:
A complete shop backup representing one consistent shop state, available for recovery after its required contents have been backed up successfully.

**Active shop phone**:
The single phone designated for current shop work and backups. Replacing it requires explicitly activating the replacement and retiring the old installation.

**Primary checkout authority**:
The one Admin-designated, verified phone that owns the shop’s stock journal and can sell its full verified stock offline. Secondary online phones request a sale from it. No per-product reservations.

**Offline sale review**:
A completed cash sale awaiting Admin review because the designated phone could not sync it after access changed. The shared stock deduction remains uncommitted until the Admin records the receipt.

**Admin**:
The shop role with full access, including control over memberships, permissions, and primary device selection/recovery.

**Owner**:
The shop role that can complete sales and has any additional permissions granted by an Admin.

**Staff**:
The shop role that starts with read access to the catalog, selling prices, storage locations, and on-hand stock. An Admin can grant additional permissions.
