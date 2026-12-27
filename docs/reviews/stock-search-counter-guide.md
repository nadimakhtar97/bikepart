# Review the Stock search guide

The [counter steps](../search-stock-health.md#find-the-right-part-at-the-counter)
show how to find a part by its shelf and fitment, and explain why **In stock**
can hide a part that still has pieces left.

In a sample shop, create a brake shoe with a shelf called B2 and an Activa
fitment. Give it 2 pieces and set its low-stock threshold to 3. Search for
`brake shoe Activa B2`. Expect it in **All stock** and **Low stock**, but not
**In stock**. Add a location filter and clear just the filters to check that
the typed search remains.

Checked the search terms, filter labels, row contents and threshold logic
against the app source and existing tests. Relative links and patch whitespace
passed. No device or search timing test was run for this documentation change.
