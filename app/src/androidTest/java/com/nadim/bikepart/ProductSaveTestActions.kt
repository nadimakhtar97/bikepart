package com.nadim.bikepart

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.performScrollTo

/** Create has a persistent save action; Edit and the demo still use a scrollable save. */
internal fun SemanticsNodeInteraction.scrollProductSaveIntoView(): SemanticsNodeInteraction =
    if (isDisplayed()) this else performScrollTo()
