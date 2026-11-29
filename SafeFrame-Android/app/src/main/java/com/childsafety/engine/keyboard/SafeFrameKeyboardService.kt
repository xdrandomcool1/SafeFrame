package com.childsafety.engine.keyboard

import com.childsafety.engine.ui.theme.Sf
import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.text.LexiconTextRiskClassifier
import com.childsafety.engine.text.RiskAssessment
import com.childsafety.engine.text.RiskCategory
import com.childsafety.engine.text.TextRiskClassifier
import java.util.concurrent.Executors

/**
 * SafeFrame keyboard: a plain Hungarian QWERTZ keyboard that classifies the text being typed,
 * on-device and off the main thread, and shows a gentle nudge before a risky message is sent.
 * The child can always continue. The parent only gets category + time + severity
 * (FamilyStore.recordSignal); the text itself is never stored, logged or sent anywhere.
 */
class SafeFrameKeyboardService : InputMethodService() {

    private val classifier: TextRiskClassifier = LexiconTextRiskClassifier()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "SafeFrame-TextRisk").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    private var shifted = true
    private var capsLock = false
    private var symbols = false
    private var classifyEnabled = true
    private var assessment: RiskAssessment = RiskAssessment.NONE
    private var acknowledgedText: Int = 0
    private var generation = 0

    private lateinit var root: LinearLayout
    private lateinit var nudge: LinearLayout
    private lateinit var nudgeText: TextView
    private lateinit var keys: LinearLayout
    private val colors get() = com.childsafety.engine.ui.theme.NightColors

    private val classifyRunnable = Runnable { classifyNow() }

    override fun onCreate() {
        super.onCreate()
        FamilyStore.init(this)
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(argb(colors.background))
            setPadding(dp(4), dp(6), dp(4), dp(8))
        }
        nudge = buildNudge()
        keys = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(nudge)
        root.addView(keys)
        renderKeys()
        return root
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        val isPassword = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        classifyEnabled = !isPassword
        symbols = (info.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER ||
            (info.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_PHONE
        shifted = (info.inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0 || info.initialCapsMode != 0
        capsLock = false
        assessment = RiskAssessment.NONE
        acknowledgedText = 0
        if (::root.isInitialized) {
            root.setBackgroundColor(argb(colors.background))
            showNudge(false)
            renderKeys()
        }
        scheduleClassify()
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        scheduleClassify()
    }

    // --- Classification (debounced, background) ---

    private fun scheduleClassify() {
        main.removeCallbacks(classifyRunnable)
        main.postDelayed(classifyRunnable, DEBOUNCE_MS)
    }

    private fun classifyNow() {
        if (!classifyEnabled) return
        val text = currentInputConnection?.getTextBeforeCursor(LexiconTextRiskClassifier.MAX_CHARS, 0)?.toString() ?: return
        val gen = ++generation
        worker.execute {
            val result = classifier.classify(text)
            val hash = text.hashCode()
            main.post { if (gen == generation) onAssessed(result, hash) }
        }
    }

    private fun onAssessed(result: RiskAssessment, textHash: Int) {
        val previous = assessment
        assessment = result
        val category = result.category
        if (result.shouldNudge && category != null) {
            if (previous.category != category || previous.level < result.level) {
                FamilyStore.recordSignal(SignalCategory.from(category), Severity.from(result.level))
            }
            // The input view may not exist (selection moved with the IME hidden, hardware
            // keyboard): the signal is still recorded, only the nudge UI is skipped. (2.14.1:
            // touching nudgeText here used to crash the whole keyboard process.)
            if (!::nudgeText.isInitialized) return
            val show = FamilyStore.state.value.keyboardNudges && acknowledgedText != textHash
            nudgeText.text = getString(nudgeMessage(category))
            showNudge(show)
        } else {
            showNudge(false)
        }
    }

    private fun nudgeMessage(category: RiskCategory): Int = when (category) {
        RiskCategory.BULLYING -> R.string.nudge_bullying
        RiskCategory.GROOMING -> R.string.nudge_grooming
        RiskCategory.PERSONAL_DATA -> R.string.nudge_personal
        RiskCategory.SELF_HARM -> R.string.nudge_self_harm
    }

    // --- Views ---

    private fun buildNudge(): LinearLayout {
        val c = colors
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(c.surface, 14f)
            setPadding(dp(14), dp(10), dp(14), dp(6))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(dp(4), 0, dp(4), dp(8)) }
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        nudgeText = TextView(this).apply {
            setTextColor(argb(c.ink))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setLineSpacing(0f, 1.15f)
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        actions.addView(textAction(getString(R.string.nudge_rewrite)) { showNudge(false); acknowledgeCurrent() })
        actions.addView(textAction(getString(R.string.nudge_send)) { acknowledgeCurrent(); showNudge(false); sendOrNewline(force = true) })
        box.addView(nudgeText)
        box.addView(actions)
        return box
    }

    private fun textAction(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(argb(colors.accent))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.DEFAULT_BOLD
        minHeight = dp(48)
        gravity = Gravity.CENTER
        setPadding(dp(14), 0, dp(14), 0)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun showNudge(show: Boolean) {
        if (!::nudge.isInitialized) return
        nudge.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun acknowledgeCurrent() {
        acknowledgedText = currentInputConnection?.getTextBeforeCursor(LexiconTextRiskClassifier.MAX_CHARS, 0)?.toString()?.hashCode() ?: 0
    }

    private fun renderKeys() {
        keys.removeAllViews()
        val rows = if (symbols) SYMBOL_ROWS else LETTER_ROWS
        rows.forEach { row ->
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            row.forEach { key -> line.addView(keyView(key)) }
            keys.addView(line)
        }
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bottom.addView(keyView(if (symbols) KEY_LETTERS else KEY_SYMBOLS, weight = 1.5f))
        bottom.addView(keyView(KEY_GLOBE, weight = 1f))
        bottom.addView(keyView(",", weight = 1f))
        bottom.addView(keyView(KEY_SPACE, weight = 4.5f))
        bottom.addView(keyView(".", weight = 1f))
        bottom.addView(keyView(KEY_ENTER, weight = 2f))
        keys.addView(bottom)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun keyView(key: String, weight: Float = 1f): View {
        val c = colors
        val special = key.length > 1 || key == KEY_SHIFT || key == KEY_BACKSPACE
        val label = when (key) {
            KEY_SHIFT -> if (capsLock) "⇪" else "⇧"
            KEY_BACKSPACE -> "⌫"
            KEY_SPACE -> getString(R.string.kb_space)
            KEY_ENTER -> "⏎"
            KEY_GLOBE -> "🌐"
            KEY_SYMBOLS -> "123"
            KEY_LETTERS -> "ABC"
            else -> if (shifted || capsLock) key.uppercase() else key
        }
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(argb(if (key == KEY_ENTER) c.onAccent else c.ink))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (special) 16f else 21f)
            background = rounded(
                when {
                    key == KEY_ENTER -> c.accent
                    special || key == KEY_GLOBE -> c.separator
                    else -> c.surface
                },
                9f
            )
            contentDescription = when (key) {
                KEY_SHIFT -> getString(R.string.kb_shift)
                KEY_BACKSPACE -> getString(R.string.kb_delete)
                KEY_SPACE -> getString(R.string.kb_space)
                KEY_ENTER -> getString(R.string.kb_enter)
                KEY_GLOBE -> getString(R.string.kb_switch)
                KEY_SYMBOLS -> getString(R.string.kb_symbols)
                KEY_LETTERS -> getString(R.string.kb_letters)
                else -> label
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), weight).apply { setMargins(dp(3), dp(4), dp(3), dp(4)) }
            if (key == KEY_BACKSPACE) {
                setOnTouchListener(BackspaceRepeat())
            } else {
                setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); onKey(key) }
            }
            if (key == KEY_SHIFT) setOnLongClickListener { capsLock = !capsLock; shifted = capsLock; renderKeys(); true }
        }
    }

    private inner class BackspaceRepeat : View.OnTouchListener {
        private var key: View? = null
        private val repeat = object : Runnable {
            override fun run() {
                // 2.14.1: a rebuilt input view no longer ends the hold with ACTION_UP — the loop
                // must not outlive the key it belongs to and delete from the next editor.
                val k = key ?: return
                if (!k.isAttachedToWindow) return
                deleteOne()
                main.postDelayed(this, 60)
            }
        }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            key = v
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    deleteOne()
                    main.postDelayed(repeat, 400)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> main.removeCallbacks(repeat)
            }
            return true
        }
    }

    private fun onKey(key: String) {
        val ic = currentInputConnection ?: return
        when (key) {
            KEY_SHIFT -> { shifted = !shifted; capsLock = false; renderKeys() }
            KEY_SYMBOLS -> { symbols = true; renderKeys() }
            KEY_LETTERS -> { symbols = false; renderKeys() }
            KEY_GLOBE -> switchToNextInputMethod(false)
            KEY_SPACE -> ic.commitText(" ", 1)
            KEY_ENTER -> sendOrNewline(force = false)
            else -> {
                ic.commitText(if (shifted || capsLock) key.uppercase() else key, 1)
                if (shifted && !capsLock) { shifted = false; renderKeys() }
            }
        }
        scheduleClassify()
    }

    private fun deleteOne() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) ic.commitText("", 1) else ic.deleteSurroundingText(1, 0)
        scheduleClassify()
    }

    /** Enter: the nudge gate. A risky, unacknowledged message is not sent on the first press. */
    private fun sendOrNewline(force: Boolean) {
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val multiLine = (info?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        val noAction = info == null || (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0 ||
            action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED
        if (noAction || multiLine && action != EditorInfo.IME_ACTION_SEND) {
            ic.commitText("\n", 1)
            return
        }
        if (!force && action == EditorInfo.IME_ACTION_SEND && assessment.shouldNudge &&
            FamilyStore.state.value.keyboardNudges && nudge.visibility == View.VISIBLE
        ) {
            nudge.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            nudge.announceForAccessibility(nudgeText.text)
            return
        }
        if (!ic.performEditorAction(action)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
        assessment = RiskAssessment.NONE
    }

    // --- helpers ---

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun argb(color: androidx.compose.ui.graphics.Color): Int = android.graphics.Color.argb(
        (color.alpha * 255).toInt(), (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt()
    )
    private fun rounded(color: androidx.compose.ui.graphics.Color, radiusDp: Float) = GradientDrawable().apply {
        setColor(argb(color)); cornerRadius = radiusDp * resources.displayMetrics.density
    }

    companion object {
        private const val DEBOUNCE_MS = 300L
        private const val KEY_SHIFT = "SHIFT"
        private const val KEY_BACKSPACE = "BKSP"
        private const val KEY_SPACE = "SPACE"
        private const val KEY_ENTER = "ENTER"
        private const val KEY_GLOBE = "GLOBE"
        private const val KEY_SYMBOLS = "SYM"
        private const val KEY_LETTERS = "ABC"

        // Hungarian QWERTZ; accents get their own row so every letter is one tap away.
        private val LETTER_ROWS = listOf(
            listOf("ö", "ü", "ó", "ő", "ú", "é", "á", "ű", "í"),
            listOf("q", "w", "e", "r", "t", "z", "u", "i", "o", "p"),
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
            listOf(KEY_SHIFT, "y", "x", "c", "v", "b", "n", "m", KEY_BACKSPACE)
        )
        private val SYMBOL_ROWS = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
            listOf("@", "#", "€", "%", "&", "-", "+", "(", ")", "/"),
            listOf("*", "\"", "'", ":", ";", "!", "?", "_", "="),
            listOf(KEY_SHIFT, "<", ">", "[", "]", "{", "}", "~", KEY_BACKSPACE)
        )
    }
}
