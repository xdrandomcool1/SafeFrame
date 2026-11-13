package com.childsafety.engine.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Hungarian QWERTZ soft keyboard, built from plain Views (no deprecated KeyboardView). */
@SuppressLint("ViewConstructor")
class HuKeyboardView(context: Context, private val listener: Listener) : LinearLayout(context) {

    interface Listener {
        fun onText(text: String)
        fun onDelete()
        fun onEnter()
        fun onShiftChanged()
    }

    enum class Shift { OFF, ONE_SHOT, CAPS }

    private sealed class Key(val weight: Float) {
        class Char(val text: String, weight: Float = 1f) : Key(weight)
        class Shift(weight: Float = 1.5f) : Key(weight)
        class Delete(weight: Float = 1.5f) : Key(weight)
        class Layer(val label: String, val symbols: Boolean, weight: Float = 1.5f) : Key(weight)
        class Space(weight: Float = 5f) : Key(weight)
        class Enter(weight: Float = 1.5f) : Key(weight)
    }

    var shift: Shift = Shift.OFF
        private set
    private var symbols = false
    private var enterLabel = "⏎"
    private var lastShiftTap = 0L

    private val statusView = TextView(context)
    private val rowsContainer = LinearLayout(context).apply { orientation = VERTICAL }
    private val handler = Handler(Looper.getMainLooper())

    private val letterRows: List<List<Key>> = listOf(
        "1 2 3 4 5 6 7 8 9 0 ö ü ó".keys(),
        "q w e r t z u i o p ő ú".keys(),
        "a s d f g h j k l é á ű".keys(),
        listOf<Key>(Key.Shift()) + "í y x c v b n m".keys() + Key.Delete(),
        listOf(Key.Layer("?123", symbols = true), Key.Char(","), Key.Space(), Key.Char("."), Key.Enter())
    )

    private val symbolRows: List<List<Key>> = listOf(
        "1 2 3 4 5 6 7 8 9 0".keys(),
        "@ # € % & - + ( ) /".keys(),
        "* \" ' : ; ! ? _ = ~".keys(),
        "[ ] { } < > \\ | ^".keys() + Key.Delete(),
        listOf(Key.Layer("ABC", symbols = false), Key.Char(","), Key.Space(), Key.Char("."), Key.Enter())
    )

    init {
        orientation = VERTICAL
        setBackgroundColor(BG)
        val pad = dp(4)
        setPadding(pad, dp(2), pad, dp(6))
        statusView.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(SUB)
            gravity = Gravity.CENTER
            setPadding(0, dp(3), 0, dp(3))
        }
        addView(statusView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(rowsContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        render()
    }

    fun setStatus(text: String, warning: Boolean) {
        statusView.text = text
        statusView.setTextColor(if (warning) AMBER else SUB)
    }

    fun setEnterLabel(label: String) {
        enterLabel = label
        render()
    }

    fun setShift(state: Shift) {
        if (shift == state) return
        shift = state
        render()
    }

    fun resetLayer() {
        if (symbols) { symbols = false; render() }
    }

    /** Called after a character was typed: one-shot shift turns itself off. */
    fun consumeOneShotShift() {
        if (shift == Shift.ONE_SHOT) setShift(Shift.OFF)
    }

    private fun render() {
        rowsContainer.removeAllViews()
        val rows = if (symbols) symbolRows else letterRows
        rows.forEachIndexed { i, row ->
            val rowView = LinearLayout(context).apply { orientation = HORIZONTAL }
            val h = if (i == 0 && !symbols) dp(42) else dp(50)
            for (key in row) rowView.addView(keyView(key), LayoutParams(0, h, key.weight))
            rowsContainer.addView(rowView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun keyView(key: Key): View {
        val tv = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            isSoundEffectsEnabled = true
            val m = dp(3)
            setPadding(0, 0, 0, 0)
            (layoutParams as? MarginLayoutParams)?.setMargins(m, m, m, m)
        }
        val special = key !is Key.Char && key !is Key.Space
        tv.background = keyBackground(special = special, accent = key is Key.Enter)
        when (key) {
            is Key.Char -> {
                val text = if (shift != Shift.OFF && !symbols) key.text.uppercase(HU) else key.text
                tv.text = text
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                tv.contentDescription = text
                tv.setOnClickListener { haptic(it); listener.onText(text) }
            }
            is Key.Shift -> {
                tv.text = if (shift == Shift.CAPS) "⇪" else "⇧"
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                if (shift != Shift.OFF) tv.setTextColor(GREEN)
                tv.contentDescription = "Shift"
                tv.setOnClickListener {
                    haptic(it)
                    val now = System.currentTimeMillis()
                    shift = when {
                        shift == Shift.OFF -> Shift.ONE_SHOT
                        shift == Shift.ONE_SHOT && now - lastShiftTap < 350 -> Shift.CAPS
                        else -> Shift.OFF
                    }
                    lastShiftTap = now
                    render()
                    listener.onShiftChanged()
                }
            }
            is Key.Delete -> {
                tv.text = "⌫"
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                tv.contentDescription = "Törlés"
                tv.setOnTouchListener(RepeatListener { listener.onDelete() })
            }
            is Key.Layer -> {
                tv.text = key.label
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                tv.typeface = Typeface.DEFAULT_BOLD
                tv.setOnClickListener { haptic(it); symbols = key.symbols; render() }
            }
            is Key.Space -> {
                tv.text = "magyar"
                tv.setTextColor(SUB)
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                tv.contentDescription = "Szóköz"
                tv.setOnClickListener { haptic(it); listener.onText(" ") }
            }
            is Key.Enter -> {
                tv.text = enterLabel
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (enterLabel.length > 2) 15f else 20f)
                tv.typeface = Typeface.DEFAULT_BOLD
                tv.contentDescription = "Enter"
                tv.setOnClickListener { haptic(it); listener.onEnter() }
            }
        }
        return FrameKey(context, tv)
    }

    /** Wraps a key so the visible key has a gap around it but the whole cell stays touchable. */
    private class FrameKey(context: Context, inner: TextView) : android.widget.FrameLayout(context) {
        init {
            val m = (3 * context.resources.displayMetrics.density).toInt()
            addView(inner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                setMargins(m, m, m, m)
            })
        }

        override fun onInterceptTouchEvent(ev: MotionEvent?) = false
    }

    private inner class RepeatListener(private val action: () -> Unit) : OnTouchListener {
        private val repeat = object : Runnable {
            override fun run() {
                action()
                handler.postDelayed(this, 50)
            }
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    haptic(v)
                    action()
                    handler.postDelayed(repeat, 400)
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    handler.removeCallbacks(repeat)
                    v.performClick()
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    handler.removeCallbacks(repeat)
                }
            }
            return true
        }
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    private fun haptic(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun keyBackground(special: Boolean, accent: Boolean): StateListDrawable {
        fun shape(color: Int) = GradientDrawable().apply {
            cornerRadius = dp(7).toFloat()
            setColor(color)
        }
        val normal = when {
            accent -> INDIGO
            special -> KEY_SPECIAL
            else -> KEY
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(KEY_PRESSED))
            addState(intArrayOf(), shape(normal))
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun String.keys(): List<Key> = split(" ").map { Key.Char(it) }

    companion object {
        private val HU = java.util.Locale("hu", "HU")
        private val BG = Color.parseColor("#0F1115")
        private val KEY = Color.parseColor("#262933")
        private val KEY_SPECIAL = Color.parseColor("#1E2028")
        private val KEY_PRESSED = Color.parseColor("#3B3F4C")
        private val INDIGO = Color.parseColor("#4F46E5")
        private val GREEN = Color.parseColor("#10B981")
        private val AMBER = Color.parseColor("#F59E0B")
        private val SUB = Color.parseColor("#94A3B8")
    }
}
