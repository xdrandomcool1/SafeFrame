package com.childsafety.engine.keyboard

import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.parent.AlertReporter
import com.childsafety.engine.parent.HeartbeatWorker
import com.childsafety.engine.parent.ParentLinkStore
import com.childsafety.engine.parent.TextGuard
import kotlin.concurrent.thread

/**
 * SafeFrame Hungarian keyboard.
 *
 * Every time a word is completed (space, punctuation, enter, or leaving the field) the text before
 * the cursor is run through the Hungarian [com.childsafety.engine.textguard.FlagEngine]; matches are
 * handed to [AlertReporter], which queues them (with a screenshot) for the parent.
 *
 * Password fields are never analyzed. Only the last ~200 characters around a match are sent.
 */
class SafeKeyboardService : InputMethodService(), HuKeyboardView.Listener {

    private var keyboard: HuKeyboardView? = null
    private var monitoring = true
    private var targetPackage: String? = null

    override fun onCreate() {
        super.onCreate()
        // Warm up the lexicon off the main thread so the first word is analyzed instantly.
        thread(name = "TextGuardWarmup") {
            try { TextGuard.get(applicationContext) } catch (e: Exception) {
                AppLogger.e(TAG, "Lexicon load failed: ${e.message}", e)
            }
        }
        HeartbeatWorker.sendNow(applicationContext)
    }

    override fun onCreateInputView(): View = HuKeyboardView(this, this).also { keyboard = it }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        targetPackage = info.packageName
        monitoring = !isPasswordField(info)
        val kb = keyboard ?: return
        kb.resetLayer()
        kb.setEnterLabel(enterLabel(info))
        kb.setStatus(statusText(), warning = !monitoring)
        updateAutoCaps()
    }

    override fun onFinishInput() {
        // Catch the last word if the field is closed without a trailing space.
        analyzeTail()
        super.onFinishInput()
    }

    // --- HuKeyboardView.Listener ------------------------------------------------------------------

    override fun onText(text: String) {
        val ic = currentInputConnection ?: return
        val isSeparator = text.isNotEmpty() && !text[0].isLetterOrDigit()
        if (isSeparator) analyzeTail()
        ic.commitText(text, 1)
        if (!isSeparator) keyboard?.consumeOneShotShift()
        updateAutoCaps()
    }

    override fun onDelete() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            // Delete a whole surrogate pair (emoji) at once.
            val before = ic.getTextBeforeCursor(2, 0)
            val n = if (before != null && before.length == 2 && Character.isSurrogatePair(before[0], before[1])) 2 else 1
            ic.deleteSurroundingText(n, 0)
        }
        updateAutoCaps()
    }

    override fun onEnter() {
        val ic = currentInputConnection ?: return
        analyzeTail()
        val info = currentInputEditorInfo
        val action = info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
        val noAction = info == null ||
            (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0 ||
            action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED ||
            (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        if (noAction) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        } else {
            ic.performEditorAction(action)
        }
        updateAutoCaps()
    }

    override fun onShiftChanged() = Unit

    // --- detection -------------------------------------------------------------------------------

    private fun analyzeTail() {
        if (!monitoring) return
        val text = currentInputConnection?.getTextBeforeCursor(MAX_CONTEXT, 0)?.toString() ?: return
        if (text.isBlank() || !text.last().isLetterOrDigit()) return
        try {
            for (m in TextGuard.get(applicationContext).analyzeTail(text)) {
                AlertReporter.reportText(applicationContext, m, text, targetPackage)
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "Analysis failed: ${e.message}", e)
        }
    }

    // --- helpers ---------------------------------------------------------------------------------

    private fun updateAutoCaps() {
        val kb = keyboard ?: return
        if (kb.shift == HuKeyboardView.Shift.CAPS) return
        val info = currentInputEditorInfo ?: return
        val caps = currentInputConnection?.getCursorCapsMode(info.inputType) ?: 0
        kb.setShift(if (caps != 0) HuKeyboardView.Shift.ONE_SHOT else HuKeyboardView.Shift.OFF)
    }

    private fun statusText(): String = when {
        !monitoring -> "🔒 Jelszómező – a beírt szöveget a SafeFrame nem elemzi"
        ParentLinkStore.get(this).isPaired -> "🛡 SafeFrame védett billentyűzet – a szülő értesítést kap a veszélyes üzenetekről"
        else -> "🛡 SafeFrame billentyűzet (nincs szülő párosítva)"
    }

    private fun enterLabel(info: EditorInfo): String {
        if ((info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) return "⏎"
        return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEND -> "Küld"
            EditorInfo.IME_ACTION_SEARCH -> "🔍"
            EditorInfo.IME_ACTION_GO -> "Mehet"
            EditorInfo.IME_ACTION_NEXT -> "→"
            EditorInfo.IME_ACTION_DONE -> "✓"
            else -> "⏎"
        }
    }

    companion object {
        private const val TAG = "SafeKeyboard"
        private const val MAX_CONTEXT = 400

        fun isPasswordField(info: EditorInfo): Boolean {
            val cls = info.inputType and InputType.TYPE_MASK_CLASS
            val variation = info.inputType and InputType.TYPE_MASK_VARIATION
            return (cls == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
                (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        }
    }
}
