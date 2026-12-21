package com.childsafety.engine

import android.text.InputType
import com.childsafety.engine.keyboard.logic.PrivateFieldRules
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.0.8: password fields are never classified — custom inputTypes and hints count too. */
class PrivateFieldRulesTest {

    private fun text(variation: Int, flags: Int = 0): Int =
        InputType.TYPE_CLASS_TEXT or variation or flags

    @Test
    fun standardPasswordVariationsArePasswords() {
        assertTrue(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_PASSWORD), null))
        assertTrue(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD), null))
        assertTrue(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD), null))
        assertTrue(PrivateFieldRules.isPasswordField(
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, null))
    }

    @Test
    fun filterVariationIsTreatedAsSensitive() {
        // 4.0.8: apps use it for custom sensitive fields; when in doubt, do not classify.
        assertTrue(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_FILTER), null))
    }

    @Test
    fun passwordHintsArePasswords() {
        assertTrue(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_NORMAL), "Password"))
        assertTrue(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_NORMAL), "Jelszó"))
        assertTrue(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_NORMAL), "passcode"))
        assertTrue(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_NORMAL), "PIN kód"))
        assertTrue(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_NORMAL), "pincode"))
    }

    @Test
    fun ordinaryFieldsAreNotPasswords() {
        assertFalse(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_NORMAL), null))
        assertFalse(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS), null))
        assertFalse(PrivateFieldRules.isPasswordField(
            InputType.TYPE_CLASS_PHONE, null))
        // "pin" alone must not match inside ordinary words ("shopping", "pinterest").
        assertFalse(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_NORMAL), "Shopping list"))
        assertFalse(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_NORMAL), "Search"))
        assertFalse(PrivateFieldRules.isPasswordField(text(InputType.TYPE_TEXT_VARIATION_NORMAL), ""))
    }

    @Test
    fun multiLineFlagDoesNotHideAPassword() {
        assertTrue(PrivateFieldRules.isPasswordField(
            text(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_FLAG_MULTI_LINE), null))
    }
}
