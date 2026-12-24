package com.childsafety.engine

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.childsafety.engine.keyboard.SafeFrameKeyboardService
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A password field can take the input while the keyboard view stays hidden (hardware keyboard):
 * only onStartInput runs then, and classification has to be off all the same.
 */
class PasswordFieldLifecycleTest {

    private fun classifies(service: SafeFrameKeyboardService): Any? =
        SafeFrameKeyboardService::class.java.getDeclaredField("classifyEnabled")
            .apply { isAccessible = true }
            .get(service)

    private fun field(type: Int) = EditorInfo().apply { inputType = type }

    @Test
    fun aPasswordFieldIsNotClassifiedEvenWithoutTheKeyboardView() {
        val service = SafeFrameKeyboardService()
        service.onStartInput(field(InputType.TYPE_CLASS_TEXT), false)
        assertEquals(true, classifies(service))
        service.onStartInput(
            field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD), false
        )
        assertEquals(false, classifies(service))
    }
}
