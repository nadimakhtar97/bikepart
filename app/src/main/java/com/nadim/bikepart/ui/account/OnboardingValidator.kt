package com.nadim.bikepart.ui.account

internal enum class OnboardingFieldError { NameTooShort, NameTooLong, NameInvalidCharacters, PhoneInvalid }

/** The phone the validator accepts is exactly the shape the Firestore rules accept. */
internal object OnboardingValidator {
    private val phonePattern = Regex("^[+]?[0-9]{7,15}$")

    fun normalizePhone(raw: String): String = raw.filterNot { it == ' ' || it == '-' }

    fun validateName(raw: String): OnboardingFieldError? {
        val name = raw.trim()
        return when {
            name.length < 2 -> OnboardingFieldError.NameTooShort
            name.length > 80 -> OnboardingFieldError.NameTooLong
            !name.all { it.isLetter() || it == ' ' || it == '-' || it == '\'' || it == '.' } ->
                OnboardingFieldError.NameInvalidCharacters
            else -> null
        }
    }

    fun validatePhone(raw: String): OnboardingFieldError? =
        if (phonePattern.matches(normalizePhone(raw))) null else OnboardingFieldError.PhoneInvalid
}
