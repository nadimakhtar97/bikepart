package com.nadim.bikepart

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule

/** Open the actual management menu. Stock-list menus and debug demo keep their own selectors. */
internal fun ComposeTestRule.clickProductDetailAction(label: String) {
    onNodeWithContentDescription("More product actions").assertIsEnabled().performClick()
    onNodeWithText(label).performScrollTo().assertIsEnabled().performClick()
}

internal fun ComposeTestRule.confirmProductLifecycleAction(label: String) {
    clickProductDetailAction(label)
    onNode(hasText(label) and hasAnyAncestor(isDialog())).assertIsEnabled().performClick()
}
