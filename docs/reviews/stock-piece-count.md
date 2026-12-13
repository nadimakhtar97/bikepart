# Show “1 piece” in Stock search

A product with one piece on hand used to say **1 pieces** in a Stock search result. The result now says **1 piece**; zero and multiple quantities still use **pieces**. The price and actual inventory count have not changed. This follows up on #161 and #166.

Try a synthetic part priced ₹100 with one piece in stock. Find it from Home or Stock: the result should show **1 piece · ₹100**. Try zero and two pieces as well.

Added a one-piece assertion to the existing search workflow test; the zero-piece assertion is unchanged. Source reviewed; GitHub checks and device execution are separate. Uses [Android quantity resources](https://developer.android.com/guide/topics/resources/string-resource#Plurals).
