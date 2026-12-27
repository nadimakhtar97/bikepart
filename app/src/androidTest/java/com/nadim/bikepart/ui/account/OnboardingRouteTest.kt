package com.nadim.bikepart.ui.account

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class OnboardingRouteTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun nameIsPrefilledAndEditableAndValidInputSubmitsNormalizedPhone() {
        var submittedName: String? = null
        var submittedPhone: String? = null
        composeRule.setContent {
            BikepartTheme {
                OnboardingForm(
                    initialName = "Asha Rao",
                    busy = false,
                    errorRes = null,
                    onSubmit = { name, phone -> submittedName = name; submittedPhone = phone },
                )
            }
        }
        composeRule.onNodeWithTag("onboarding-name").assertTextContains("Asha Rao")
        composeRule.onNodeWithTag("onboarding-name").performTextReplacement("Asha")
        composeRule.onNodeWithTag("onboarding-phone").performTextInput("+91 98765-43210")
        composeRule.onNodeWithTag("onboarding-submit").performClick()
        assertEquals("Asha", submittedName)
        assertEquals("+919876543210", submittedPhone)
    }

    @Test
    fun invalidPhoneShowsErrorAndDoesNotSubmit() {
        var submitted: Pair<String, String>? = null
        composeRule.setContent {
            BikepartTheme {
                OnboardingForm(
                    initialName = "Asha Rao",
                    busy = false,
                    errorRes = null,
                    onSubmit = { name, phone -> submitted = name to phone },
                )
            }
        }
        composeRule.onNodeWithTag("onboarding-phone").performTextInput("12345")
        composeRule.onNodeWithTag("onboarding-submit").performClick()
        composeRule.onNodeWithText("Enter a valid phone number (7-15 digits, optional + country code).")
            .assertExists()
        assertNull(submitted)
    }

    @Test
    fun phoneWithParenthesesIsInvalidNotNormalizedAway() {
        var submitted: Pair<String, String>? = null
        composeRule.setContent {
            BikepartTheme {
                OnboardingForm(
                    initialName = "Asha Rao",
                    busy = false,
                    errorRes = null,
                    onSubmit = { name, phone -> submitted = name to phone },
                )
            }
        }
        composeRule.onNodeWithTag("onboarding-phone").performTextInput("(020) 7946-0958")
        composeRule.onNodeWithTag("onboarding-submit").performClick()
        composeRule.onNodeWithText("Enter a valid phone number (7-15 digits, optional + country code).")
            .assertExists()
        assertNull(submitted)
    }
}
