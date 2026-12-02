package com.childsafety.engine.keyboard.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

private fun View.dp(v: Float) = v * resources.displayMetrics.density

/** A toolbar or panel button drawn with our own glyph; a real, focusable, labelled view for TalkBack. */
@SuppressLint("ViewConstructor")
class GlyphButton(context: Context, var glyph: KeyIcons.Glyph, label: String, private val onTap: () -> Unit) : View(context) {
    var color: Int = 0xFF000000.toInt()
        set(v) { field = v; invalidate() }
    var selectedBackground: Int = 0
    var isOn = false
        set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        contentDescription = label
        isClickable = true
        isFocusable = true
        setOnClickListener { onTap() }
        minimumWidth = dp(48f).toInt()
        minimumHeight = dp(44f).toInt()
    }

    override fun onDraw(canvas: Canvas) {
        if (isOn && selectedBackground != 0) {
            bg.color = selectedBackground
            val r = dp(10f)
            canvas.drawRoundRect(dp(4f), dp(4f), width - dp(4f), height - dp(4f), r, r, bg)
        }
        paint.color = color
        KeyIcons.draw(canvas, glyph, width / 2f, height / 2f, dp(22f).coerceAtMost(height * 0.6f), paint)
    }
}

/**
 * The row above the keys. While a word is being typed: three suggestions (the middle one bold, the
 * typed word in quotes when a space would correct it). Otherwise: the toolbar (clipboard, emoji,
 * one-handed, settings, voice if a voice keyboard is installed, hide).
 */
@SuppressLint("ViewConstructor")
class SuggestionStrip(context: Context, private val onPick: (Int) -> Unit) : FrameLayout(context) {
    private val words = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private val tools = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val slots = Array(3) { i ->
        TextView(context).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onPick(i) }
            setPadding(dp(6f).toInt(), 0, dp(6f).toInt(), 0)
        }
    }
    private val dividers = Array(2) { View(context) }
    private var theme = KeyboardTheme.LIGHT
    val toolButtons = mutableListOf<GlyphButton>()

    init {
        slots.forEachIndexed { i, tv ->
            words.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            if (i < 2) words.addView(dividers[i], LinearLayout.LayoutParams(dp(1f).toInt(), dp(22f).toInt()).apply { gravity = Gravity.CENTER_VERTICAL })
        }
        addView(tools, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(words, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        words.visibility = GONE
    }

    fun setTools(left: List<GlyphButton>, right: List<GlyphButton>) {
        tools.removeAllViews()
        toolButtons.clear()
        left.forEach { tools.addView(it, LinearLayout.LayoutParams(dp(52f).toInt(), ViewGroup.LayoutParams.MATCH_PARENT)); toolButtons += it }
        tools.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        right.forEach { tools.addView(it, LinearLayout.LayoutParams(dp(52f).toInt(), ViewGroup.LayoutParams.MATCH_PARENT)); toolButtons += it }
        applyTheme(theme)
    }

    fun applyTheme(t: KeyboardTheme) {
        theme = t
        setBackgroundColor(t.strip)
        dividers.forEach { it.setBackgroundColor(t.divider) }
        toolButtons.forEach { it.color = t.stripText; it.selectedBackground = t.function }
    }

    /** [items] in Gboard order (left, middle, right); [strong] = the slot a space will type; [quoted] = show it in quotes. */
    fun show(items: List<String>, strong: Int, quoted: Int, describe: (String) -> String) {
        if (items.isEmpty()) {
            words.visibility = GONE
            tools.visibility = VISIBLE
            return
        }
        tools.visibility = GONE
        words.visibility = VISIBLE
        for (i in 0 until 3) {
            val tv = slots[i]
            val word = items.getOrNull(i)
            tv.text = when {
                word == null -> ""
                i == quoted -> "„$word”"
                else -> word
            }
            tv.isEnabled = word != null
            tv.contentDescription = word?.let(describe)
            tv.setTextColor(if (i == strong) theme.stripStrong else theme.stripText)
            tv.typeface = if (i == strong) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }

    val showingWords: Boolean get() = words.visibility == VISIBLE
}

/**
 * Emoji: a grid per category, recents first, and a bottom bar (ABC back to letters, the categories,
 * delete). Emoji here are content the child types; the category tabs use our own glyphs.
 */
@SuppressLint("ViewConstructor")
class EmojiPanel(
    context: Context,
    private val categories: List<Pair<KeyIcons.Glyph, String>>,
    private val content: (Int) -> List<String>,
    private val onEmoji: (String) -> Unit,
    private val onAbc: () -> Unit,
    private val onDelete: () -> Unit,
    abcLabel: String,
    deleteLabel: String
) : LinearLayout(context) {
    private val grid = GridView(context).apply {
        numColumns = GridView.AUTO_FIT
        columnWidth = dp(44f).toInt()
        stretchMode = GridView.STRETCH_COLUMN_WIDTH
        verticalSpacing = 0
        isVerticalScrollBarEnabled = false
    }
    private val bar = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val tabScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
    private val tabs = LinearLayout(context).apply { orientation = HORIZONTAL }
    private var current: List<String> = emptyList()
    private var theme = KeyboardTheme.LIGHT
    private val tabButtons = ArrayList<GlyphButton>()
    private val abc: TextView
    private val del: GlyphButton
    private val empty: TextView

    private val adapter = object : BaseAdapter() {
        override fun getCount() = current.size
        override fun getItem(position: Int) = current[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tv = (convertView as? TextView) ?: TextView(context).apply {
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                minHeight = dp(48f).toInt()
            }
            tv.text = current[position]
            return tv
        }
    }

    init {
        orientation = VERTICAL
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ -> current.getOrNull(position)?.let(onEmoji) }
        val gridBox = FrameLayout(context)
        gridBox.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        empty = TextView(context).apply { gravity = Gravity.CENTER; visibility = GONE; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) }
        gridBox.addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(gridBox, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        abc = TextView(context).apply {
            text = "ABC"; gravity = Gravity.CENTER; contentDescription = abcLabel
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); typeface = Typeface.DEFAULT_BOLD
            isClickable = true; isFocusable = true; setOnClickListener { onAbc() }
        }
        bar.addView(abc, LayoutParams(dp(56f).toInt(), dp(44f).toInt()))
        categories.forEachIndexed { i, (glyph, label) ->
            val b = GlyphButton(context, glyph, label) { select(i) }
            tabButtons += b
            tabs.addView(b, LayoutParams(dp(44f).toInt(), dp(44f).toInt()))
        }
        tabScroll.addView(tabs)
        bar.addView(tabScroll, LayoutParams(0, dp(44f).toInt(), 1f))
        del = GlyphButton(context, KeyIcons.Glyph.DELETE, deleteLabel) { onDelete() }
        bar.addView(del, LayoutParams(dp(56f).toInt(), dp(44f).toInt()))
        addView(bar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun applyTheme(t: KeyboardTheme, emptyText: String) {
        theme = t
        setBackgroundColor(t.background)
        bar.setBackgroundColor(t.strip)
        abc.setTextColor(t.label)
        del.color = t.label
        empty.setTextColor(t.hint)
        empty.text = emptyText
        tabButtons.forEach { it.color = t.label; it.selectedBackground = t.function }
    }

    fun select(i: Int) {
        current = content(i)
        tabButtons.forEachIndexed { k, b -> b.isOn = k == i }
        adapter.notifyDataSetChanged()
        grid.setSelection(0)
        empty.visibility = if (current.isEmpty()) VISIBLE else GONE
    }
}

/** The clipboard panel: recent copies (memory only), tap to paste, trash to forget all. */
@SuppressLint("ViewConstructor")
class ClipboardPanel(
    context: Context,
    private val onPaste: (String) -> Unit,
    private val onClear: () -> Unit,
    private val onBack: () -> Unit,
    private val labels: Labels
) : LinearLayout(context) {
    class Labels(val title: String, val empty: String, val clear: String, val back: String, val paste: String, val off: String)

    private val header = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    private val title = TextView(context)
    private val back: GlyphButton
    private val trash: GlyphButton
    private var theme = KeyboardTheme.LIGHT

    init {
        orientation = VERTICAL
        back = GlyphButton(context, KeyIcons.Glyph.ARROW_LEFT, labels.back) { onBack() }
        trash = GlyphButton(context, KeyIcons.Glyph.TRASH, labels.clear) { onClear() }
        title.text = labels.title
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        header.addView(back, LayoutParams(dp(48f).toInt(), dp(44f).toInt()))
        header.addView(title, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(trash, LayoutParams(dp(48f).toInt(), dp(44f).toInt()))
        addView(header)
        val scroll = ScrollView(context)
        scroll.addView(list)
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun applyTheme(t: KeyboardTheme) {
        theme = t
        setBackgroundColor(t.background)
        title.setTextColor(t.label)
        back.color = t.label
        trash.color = t.label
    }

    /** [items] newest first; [enabled] false = this field may not use the clipboard history. */
    fun show(items: List<String>, enabled: Boolean) {
        list.removeAllViews()
        if (!enabled || items.isEmpty()) {
            list.addView(TextView(context).apply {
                text = if (!enabled) labels.off else labels.empty
                setTextColor(theme.hint)
                setPadding(dp(16f).toInt(), dp(16f).toInt(), dp(16f).toInt(), dp(16f).toInt())
            })
            return
        }
        for (item in items) {
            list.addView(TextView(context).apply {
                text = item.replace('\n', ' ').take(160)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(theme.label)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                background = GradientDrawable().apply { setColor(theme.key); cornerRadius = dp(10f) }
                setPadding(dp(14f).toInt(), dp(10f).toInt(), dp(14f).toInt(), dp(10f).toInt())
                minHeight = dp(48f).toInt()
                gravity = Gravity.CENTER_VERTICAL
                contentDescription = labels.paste + ": " + item.take(80)
                isClickable = true
                setOnClickListener { onPaste(item) }
            }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(8f).toInt(), dp(4f).toInt(), dp(8f).toInt(), dp(4f).toInt())
            })
        }
    }
}
