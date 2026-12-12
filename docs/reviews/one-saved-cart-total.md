# Show the saved cart total once

The cart showed the same saved amount in the page and beside **Checkout**.
Both could ask TalkBack to announce changes. Now the amount appears beside
**Checkout** by default. When large text and an open keyboard hide that bar
to make space for editing, the amount stays in the page. The calculation,
save behavior and checkout rules are unchanged.

## How to try it

Add two ₹80 sample parts to a cart. With the keyboard closed, look for one
saved total of ₹160 beside **Checkout**. Try editing the quantity with TalkBack
on. At 200% text size, open the keyboard and scroll to the in-page total;
close the keyboard and check that the total returns to the checkout bar.

The existing cart layout test now expects one visible total with the keyboard
closed in both themes at normal and double text size. Source and patch
whitespace checks passed. No device test, screenshot or TalkBack check was run.

Reference: [Android’s Compose accessibility guidance](https://developer.android.com/develop/ui/compose/accessibility/semantics#alerts-and-pop-ups)
recommends reserving automatic announcements for important changing content.
