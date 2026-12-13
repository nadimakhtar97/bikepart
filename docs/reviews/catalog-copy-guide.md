# Copy a part without copying inventory

The [catalog copy guide](../templates-and-copying-validation.md#add-a-similar-part-without-copying-its-stock)
shows how to open a new product from a template or a similar part. It tells staff
to enter the new part's own price, count and location. Use Receive stock to add
more pieces of the original product.

**Try it with sample data:** Copy a sample part that has 12 pieces. Give the new
part a different name, a different price, and 3 opening pieces. Save and check
Stock: the original should still show 12 and the new part should show 3. Open
the copy form again and leave without saving; no third product should appear.

**What was checked:** Menu labels, the product-creation path and existing
template tests were reviewed in source. No app or device test ran.

[Square's item setup guide](https://squareup.com/help/us/en/article/8335-create-and-edit-items)
also distinguishes item details from inventory setup. The BikePart example is
specific to its offline product-copy flow and keeps receiving separate.
