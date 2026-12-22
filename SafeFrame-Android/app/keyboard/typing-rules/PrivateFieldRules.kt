package com.childsafety.engine.keyboard.logic

import android.text.InputType

/**
 * 4.0.8: whether a field is a password field, pure so it is unit-tested.
 *
 * Password fields are never classified (AGENTS.md rule 9: nothing in password fields). The stock
 * check only covered the standard TYPE_TEXT_VARIATION_PASSWORD / VISIBLE_PASSWORD / WEB_PASSWORD
 * and TYPE_NUMBER_VARIATION_PASSWORD variations; apps with custom inputTypes leaked their
 * password text into the classifier. Fail closed: any sign of a password field wins.
 *
 * Deliberately NOT a password sign: IME_FLAG_NO_PERSONALIZED_LEARNING. Messaging apps set it on
 * ordinary message bodies too, and treating it as a password would switch classification off in
 * exactly the apps the protection exists for (fail open). Those fields stay classified, as
 * documented since 2.15.0; they only lose suggestions, glide, learning and clipboard capture.
 */
object PrivateFieldRules {

    /**
     * @param inputType [android.view.inputmethod.EditorInfo.inputType].
     * @param hint the field's hint text, when the app set one.
     */
    fun isPasswordField(inputType: Int, hint: CharSequence?): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (cls == InputType.TYPE_CLASS_TEXT) {
            when (variation) {
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                // 4.0.8: apps use the filter variation for custom sensitive fields; when in
                // doubt, do not classify.
                InputType.TYPE_TEXT_VARIATION_FILTER -> return true
            }
        }
        if (cls == InputType.TYPE_CLASS_NUMBER &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        ) {
            return true
        }
        val h = hint?.toString()?.lowercase() ?: return false
        // Word-ish matching only: "pin" alone would match "shopping".
        return h.contains("password") || h.contains("jelszó") || h.contains("passcode") ||
            h.contains("pincode") || h.contains("pin kód") || h.contains("pin-kód")
    }
}
