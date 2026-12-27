package com.nadim.bikepart

import com.nadim.bikepart.ui.account.OnboardingFieldError
import com.nadim.bikepart.ui.account.OnboardingValidator
import org.junit.Assert.*
import org.junit.Test

class OnboardingValidatorTest {
    @Test fun nameIsTrimmedAndBounded() {
        assertNull(OnboardingValidator.validateName("  Nadim Akhtar "))
        assertEquals(OnboardingFieldError.NameTooShort, OnboardingValidator.validateName("A"))
        assertEquals(OnboardingFieldError.NameTooShort, OnboardingValidator.validateName("   "))
        assertEquals(OnboardingFieldError.NameTooLong, OnboardingValidator.validateName("x".repeat(81)))
        assertNull(OnboardingValidator.validateName("x".repeat(80)))
    }
    @Test fun nameRejectsDigitsAndSymbols() {
        assertEquals(OnboardingFieldError.NameInvalidCharacters, OnboardingValidator.validateName("Nadim99"))
        assertEquals(OnboardingFieldError.NameInvalidCharacters, OnboardingValidator.validateName("Nadim@shop"))
        assertNull(OnboardingValidator.validateName("Mary-Jane D'Souza Jr."))
    }
    @Test fun phoneIsNormalizedToRulesShape() {
        assertEquals("+919876543210", OnboardingValidator.normalizePhone("+91 98765-43210"))
        assertNull(OnboardingValidator.validatePhone("+91 98765-43210"))
        assertNull(OnboardingValidator.validatePhone("9876543210"))
        assertEquals(OnboardingFieldError.PhoneInvalid, OnboardingValidator.validatePhone("12345"))
        assertEquals(OnboardingFieldError.PhoneInvalid, OnboardingValidator.validatePhone("+1234567890123456"))
        assertEquals(OnboardingFieldError.PhoneInvalid, OnboardingValidator.validatePhone("98abc43210"))
    }
}
