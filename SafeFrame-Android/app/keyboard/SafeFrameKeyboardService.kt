package com.childsafety.engine.keyboard

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.view.WindowManager
import android.content.res.Configuration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.keyboard.emoji.EmojiCatalog
import com.childsafety.engine.keyboard.glide.GlideDecoder
import com.childsafety.engine.keyboard.logic.ClipHistory
import com.childsafety.engine.keyboard.logic.EnterGate
import com.childsafety.engine.keyboard.logic.PrivateFieldRules
import com.childsafety.engine.keyboard.logic.ShiftState
import com.childsafety.engine.keyboard.logic.SignalHold
import com.childsafety.engine.keyboard.logic.TextRules
import com.childsafety.engine.keyboard.model.FieldKind
import com.childsafety.engine.keyboard.model.Key
import com.childsafety.engine.keyboard.model.KeyCode
import com.childsafety.engine.keyboard.model.KeyIcon
import com.childsafety.engine.keyboard.model.KeyKind
import com.childsafety.engine.keyboard.model.LayoutKind
import com.childsafety.engine.keyboard.model.LayoutOptions
import com.childsafety.engine.keyboard.model.Layouts
import com.childsafety.engine.keyboard.suggest.Proximity
import com.childsafety.engine.keyboard.suggest.Suggester
import com.childsafety.engine.keyboard.suggest.Suggestions
import com.childsafety.engine.keyboard.suggest.WordList
import com.childsafety.engine.keyboard.ui.ClipboardPanel
import com.childsafety.engine.keyboard.ui.EmojiPanel
import com.childsafety.engine.keyboard.ui.GlyphButton
import com.childsafety.engine.keyboard.ui.KeyIcons
import com.childsafety.engine.keyboard.ui.KeyboardTheme
import com.childsafety.engine.keyboard.ui.KeyboardView
import com.childsafety.engine.keyboard.ui.PopupLayer
import com.childsafety.engine.keyboard.ui.SuggestionStrip
import com.childsafety.engine.text.HungarianProfanity
import com.childsafety.engine.text.LexiconTextRiskClassifier
import com.childsafety.engine.text.RiskAssessment
import com.childsafety.engine.text.RiskCategory
import com.childsafety.engine.text.TextNormalizer
import com.childsafety.engine.text.TextRiskClassifier
import java.util.concurrent.Executors

/**
 * SafeFrame keyboard (2.15.0): a Gboard-style Hungarian/English keyboard — suggestions with
 * autocorrect and accent restoration, glide typing, long-press accents, emoji and clipboard panels,
 * one-handed mode — that still does what it was built for: it classifies the text being typed,
 * on-device and off the main thread, and shows a gentle nudge before a risky message is sent. The
 * child can always continue. The parent only gets category + time + severity
 * (FamilyStore.recordSignal); the text itself is never stored, logged or sent anywhere.
 *
 * Private fields (passwords, and fields that ask for IME_FLAG_NO_PERSONALIZED_LEARNING) get no
 * suggestions, no glide, no learning and no clipboard capture; password fields are not classified.
 * Logic lives in pure, unit-tested classes (keyboard/model, logic, suggest, glide); this class wires
 * them to the editor.
 */
class SafeFrameKeyboardService : InputMethodService(), KeyboardView.Listener {

    private val classifier: TextRiskClassifier = LexiconTextRiskClassifier()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "SafeFrame-TextRisk").apply { isDaemon = true } }
    /** Dictionary loading and glide decoding: never on the main thread. */
    private val typing = Executors.newSingleThreadExecutor { r -> Thread(r, "SafeFrame-Typing").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    private lateinit var prefs: KeyboardPrefs
    private var theme = KeyboardTheme.LIGHT

    // --- safety ---
    private var classifyEnabled = true
    private var assessment: RiskAssessment = RiskAssessment.NONE
    private var acknowledgedText: Int = 0
    /** 4.0.8: hash of the text the current [assessment] belongs to; 0 = none yet. */
    private var lastAssessedHash: Int = 0
    /** 4.0.8: hash of the text the last parent signal was recorded for; 0 = none yet. */
    private var signalLatchHash: Int = 0
    /**
     * 4.0.8: true once a clean assessment came back after a signal — the next risky text is a
     * new episode (the child deleted or rewrote the message), not another keystroke of the same
     * one. This is what keeps the content-based dedup from firing once per keystroke.
     */
    private var cleanSinceSignal = false
    /** 4.0.8: separate generation for the async Enter gate, so a debounced classify cannot
     * invalidate an in-flight Enter classification (and vice versa). */
    private var enterGeneration = 0
    /** 4.0.8: the Enter press waiting for its worker-thread classification. */
    private var pendingEnter: PendingEnter? = null
    /** 3.6.2: the plain swearing warning was closed with "OK"; it stays closed until the text is
     * free of swearing again or another field starts. Nothing about the text is kept.
     */
    private var profanityDismissed = false
    private var generation = 0
    private val classifyRunnable = Runnable { classifyNow() }
    /** Parent signals wait for the end of the sentence; the nudge does not. */
    private val signalHold = SignalHold()
    private val signalRunnable = Runnable { recordHeldSignal() }

    /** 4.0.8: an Enter press whose text is being classified off the main thread. */
    private data class PendingEnter(val action: Int, val newline: Boolean, val textHash: Int, val gen: Int)

    // --- views ---
    private lateinit var root: FrameLayout
    private lateinit var nudge: LinearLayout
    private lateinit var nudgeText: TextView
    /** 3.0.0: "Kék Vonal: 116-111" under a self-harm nudge; dials, never calls by itself. */
    private lateinit var nudgeHelpline: TextView
    /** 3.6.3: true while the visible nudge is a risk nudge (vs plain swearing warning). */
    private var nudgeIsRisk = false
    /** 3.6.3: single right-aligned "OK" button shared by risk nudges and swearing warnings. */
    private lateinit var nudgeOk: TextView
    private lateinit var strip: SuggestionStrip
    private lateinit var body: FrameLayout
    private lateinit var keysRow: LinearLayout
    private lateinit var keyboard: KeyboardView
    private lateinit var popups: PopupLayer
    private var emojiPanel: EmojiPanel? = null
    private var clipPanel: ClipboardPanel? = null
    private var oneHandedPanel: LinearLayout? = null
    /** 3.7.10: tracks whether credential-encrypted storage (FamilyStore + CE KeyboardPrefs) is loaded. */
    private var unlockedInitDone = false
    private var unlockReceiver: android.content.BroadcastReceiver? = null

    // --- typing state ---
    private val shift = ShiftState()
    private var field = FieldKind.TEXT
    private var page = LayoutKind.LETTERS
    private var privateField = false
    private var suggestionsOn = false
    private var autocorrectOn = false
    private var autoCapOn = false
    private val word = StringBuilder()
    private var suggestions: Suggestions = Suggestions.NONE
    private var slots: List<String> = emptyList()
    private var lastSpaceAt = 0L
    /** A space the keyboard added after a picked suggestion; punctuation pulls it in. */
    private var autoSpace = false
    /** The last autocorrection, undone by an immediate backspace: typed → corrected + separator. */
    private var correction: Triple<String, String, String>? = null
    /** Words the user took back from autocorrect in this field: not corrected again. */
    private val keepAsTyped = HashSet<String>()
    /** The last glided word and its alternatives (the strip offers them until the next key). */
    private var glided: String? = null
    private var glideAlternatives: List<String> = emptyList()
    private var deleteAnchor = -1
    /**
     * Edits sent to the editor whose selection update has not come back yet. A late update from
     * before the current word must not be mistaken for the user moving the cursor away from it.
     */
    private var pendingEdits = 0
    private var inUpdate = false
    private var deleteText = ""

    // --- dictionaries ---
    @Volatile private var suggester: Suggester? = null
    @Volatile private var huList: WordList? = null
    @Volatile private var enList: WordList? = null
    private var glideDecoder: GlideDecoder? = null
    private var glideGeometry: com.childsafety.engine.keyboard.model.KeyGeometry? = null
    private var glideGeneration = 0

    // --- clipboard (memory only) ---
    private val clips = ClipHistory()
    private var clipboard: ClipboardManager? = null
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { captureClip() }

    private val colors get() = com.childsafety.engine.ui.theme.NightColors

    override fun onCreate() {
        super.onCreate()
        prefs = KeyboardPrefs(this)
        if (com.childsafety.engine.ChildSafetyApplication.isUserUnlocked(this)) {
            onUserUnlocked()
        } else {
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context?, intent: Intent?) {
                    if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                        onUserUnlocked()
                    }
                }
            }
            unlockReceiver = receiver
            runCatching {
                registerReceiver(receiver, android.content.IntentFilter(Intent.ACTION_USER_UNLOCKED))
            }
        }
        clipboard = runCatching { getSystemService(ClipboardManager::class.java) }.getOrNull()
        runCatching { clipboard?.addPrimaryClipChangedListener(clipListener) }
        loadDictionaries()
    }

    private fun onUserUnlocked() {
        if (unlockedInitDone) return
        unlockedInitDone = true
        unlockReceiver?.let { r ->
            runCatching { unregisterReceiver(r) }
            unlockReceiver = null
        }
        runCatching { FamilyStore.init(this) }
        prefs = KeyboardPrefs(this)
        rebuildSuggester()
        if (::root.isInitialized) {
            applyPrefs()
            applyTheme()
            setLayoutPage(page)
        }
        // Wake every protection service the moment the device unlocks after a reboot.
        runCatching {
            com.childsafety.engine.service.ProtectionKeepAlive.ensureAllRunning(
                this,
                fromBoot = true,
                fromUserUnlock = true
            )
        }
    }

    override fun onDestroy() {
        recordHeldSignal()
        unlockReceiver?.let { r -> runCatching { unregisterReceiver(r) } }
        unlockReceiver = null
        runCatching { clipboard?.removePrimaryClipChangedListener(clipListener) }
        clips.clear()
        worker.shutdownNow()
        typing.shutdownNow()
        super.onDestroy()
    }

    private fun loadDictionaries() {
        typing.execute {
            val hu = runCatching { WordList.parse("hu", assets.open("hu.txt").bufferedReader().readText()) }.getOrNull()
            val en = runCatching { WordList.parse("en", assets.open("en.txt").bufferedReader().readText()) }.getOrNull()
            huList = hu
            enList = en
            main.post { rebuildSuggester() }
        }
    }

    private fun rebuildSuggester() {
        val hu = huList ?: return
        val english = currentLanguage() == "en"
        val primary = if (english) enList ?: hu else hu
        val secondary = if (english) hu else if (prefs.english) enList else null
        suggester = Suggester(primary, secondary, if (english) Proximity.EN else Proximity.HU) {
            if (prefs.learnWords) prefs.userWords() else emptyMap()
        }
    }

    private fun currentLanguage(): String {
        val sub: InputMethodSubtype? = runCatching { getSystemService(InputMethodManager::class.java)?.currentInputMethodSubtype }.getOrNull()
        @Suppress("DEPRECATION")
        val tag = (if (Build.VERSION.SDK_INT >= 24) sub?.languageTag?.takeIf { it.isNotEmpty() } else null) ?: sub?.locale ?: "hu"
        return if (tag.startsWith("en")) "en" else "hu"
    }

    // ================= views =================

    override fun onCreateInputView(): View {
        theme = KeyboardTheme.resolve(this, prefs)
        root = FrameLayout(this)
        // 3.6.3: match the IME input area and system navigation bar to theme.background as soon as
        // the view attaches so no white bottom strip appears below the keyboard.
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                applyWindowChrome()
            }
            override fun onViewDetachedFromWindow(v: View) = Unit
        })
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        nudge = buildNudge()
        column.addView(nudge)
        strip = SuggestionStrip(this) { pick(it) }
        column.addView(strip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)))
        body = FrameLayout(this)
        keysRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        keyboard = KeyboardView(this, this).apply { setPadding(0, dp(2), 0, dp(6)) }
        keyboard.describe = ::describeKey
        keysRow.addView(keyboard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        body.addView(keysRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        popups = PopupLayer(this)
        root.addView(popups, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        keyboard.popupLayer = popups
        buildToolbar()
        applyPrefs()
        applyTheme()
        setLayoutPage(page)
        return root
    }

    private fun buildToolbar() {
        val clip = GlyphButton(this, KeyIcons.Glyph.CLIPBOARD, getString(R.string.kb_clipboard)) { toggleClipboard() }
        val emoji = GlyphButton(this, KeyIcons.Glyph.EMOJI, getString(R.string.kb_emoji)) { showEmoji() }
        val oneHand = GlyphButton(this, KeyIcons.Glyph.ONE_HANDED, getString(R.string.kb_one_handed)) { toggleOneHanded() }
        val settings = GlyphButton(this, KeyIcons.Glyph.SETTINGS, getString(R.string.kb_settings)) { openSettings() }
        val hide = GlyphButton(this, KeyIcons.Glyph.HIDE, getString(R.string.kb_hide)) { requestHideSelf(0) }
        // 3.7.10: no voice-IME switcher button in toolbar (handing off to Google Voice Typing lets
        // the user switch directly back to Gboard).
        strip.setTools(listOf(clip, emoji, oneHand), listOf(settings, hide))
    }

    private fun applyPrefs() {
        val scale = prefs.heightScale
        keyboard.rowHeightPx = 54f * resources.displayMetrics.density * scale
        keyboard.keyPreview = prefs.keyPreview
        keyboard.glideTrail = prefs.glideTrail
        keyboard.spaceCursor = prefs.spaceCursor
        keyboard.deleteSwipe = prefs.deleteSwipe
        keyboard.longPressMs = prefs.longPressMs.toLong()
        applyOneHanded()
    }

    private fun applyTheme() {
        theme = KeyboardTheme.resolve(this, prefs)
        root.setBackgroundColor(theme.background)
        keyboard.theme = theme
        popups.theme = theme
        strip.applyTheme(theme)
        nudge.background = rounded(theme.nudge, 14f)
        nudgeText.setTextColor(theme.nudgeText)
        emojiPanel?.applyTheme(theme, getString(R.string.kb_emoji_empty))
        clipPanel?.applyTheme(theme)
        oneHandedPanel?.let { p -> for (i in 0 until p.childCount) (p.getChildAt(i) as? GlyphButton)?.color = theme.label }
        applyWindowChrome()
    }

    /**
     * 3.6.3: matches the IME window's navigation bar, divider and input-area container to
     * [theme.background] and disables Android's navigation-bar contrast scrim so there is never a
     * white bottom padding/bar below the keyboard. Never touches `decorView` background so the app
     * above the keyboard stays visible.
     */
    private fun applyWindowChrome() {
        if (::root.isInitialized) {
            (root.parent as? View)?.setBackgroundColor(theme.background)
        }
        val win = window?.window ?: return
        runCatching {
            @Suppress("DEPRECATION")
            win.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
            win.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            @Suppress("DEPRECATION")
            win.navigationBarColor = theme.background
            if (Build.VERSION.SDK_INT >= 28) {
                win.navigationBarDividerColor = theme.background
            }
            if (Build.VERSION.SDK_INT >= 29) {
                win.isNavigationBarContrastEnforced = false
            }
            // 4.0.3: never touch the background of android.R.id.navigationBarBackground. While a
            // divider colour is set DecorView keeps a LayerDrawable there and casts it on its next
            // colour change, so a plain colour killed the whole process (ClassCastException in
            // DecorView.setColor, from hideWindow), and the child's protection with it.
            if (Build.VERSION.SDK_INT >= 30) {
                val appearance = if (theme.dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                win.insetsController?.setSystemBarsAppearance(
                    appearance,
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                )
            } else {
                @Suppress("DEPRECATION")
                val flags = win.decorView.systemUiVisibility
                @Suppress("DEPRECATION")
                win.decorView.systemUiVisibility = if (theme.dark) {
                    flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                } else {
                    flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                }
            }
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        applyWindowChrome()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::root.isInitialized) applyTheme()
    }

    // ================= editor lifecycle =================

    /**
     * Runs for every field that takes the input, also while the keyboard view stays hidden
     * (hardware keyboard), when [onStartInputView] does not: the privacy rules follow the field.
     */
    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        attribute?.let(::applyFieldPrivacy)
    }

    /** Whether [info] is a password field; nothing in one is classified or learned. */
    private fun applyFieldPrivacy(info: EditorInfo): Boolean {
        // 4.0.8: expanded password detection (custom inputTypes, password hints) — PrivateFieldRules.
        val isPassword = PrivateFieldRules.isPasswordField(info.inputType, info.hintText)
        val noLearning = (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        classifyEnabled = !isPassword
        privateField = isPassword || noLearning
        return isPassword
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        recordHeldSignal() // of the field before this one
        if (!unlockedInitDone && com.childsafety.engine.ChildSafetyApplication.isUserUnlocked(this)) {
            onUserUnlocked()
        }
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        val flags = info.inputType and InputType.TYPE_MASK_FLAGS
        val isPassword = applyFieldPrivacy(info)
        field = when {
            cls == InputType.TYPE_CLASS_NUMBER -> when {
                (flags and InputType.TYPE_NUMBER_FLAG_DECIMAL) != 0 -> FieldKind.DECIMAL
                (flags and InputType.TYPE_NUMBER_FLAG_SIGNED) != 0 -> FieldKind.SIGNED
                else -> FieldKind.NUMBER
            }
            cls == InputType.TYPE_CLASS_PHONE -> FieldKind.PHONE
            cls == InputType.TYPE_CLASS_DATETIME -> FieldKind.NUMBER
            isPassword -> FieldKind.PASSWORD
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> FieldKind.EMAIL
            variation == InputType.TYPE_TEXT_VARIATION_URI -> FieldKind.URL
            else -> FieldKind.TEXT
        }
        val plainText = cls == InputType.TYPE_CLASS_TEXT && field == FieldKind.TEXT
        suggestionsOn = prefs.suggestions && !privateField && plainText && (flags and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) == 0
        autocorrectOn = suggestionsOn && prefs.autocorrect && variation != InputType.TYPE_TEXT_VARIATION_PERSON_NAME &&
            variation != InputType.TYPE_TEXT_VARIATION_FILTER
        autoCapOn = prefs.autoCap && cls == InputType.TYPE_CLASS_TEXT && field != FieldKind.EMAIL && field != FieldKind.URL && !isPassword
        page = Layouts.initialKind(field)
        resetWord()
        pendingEdits = 0
        keepAsTyped.clear()
        shift.reset()
        assessment = RiskAssessment.NONE
        acknowledgedText = 0
        // 4.0.8: a new field is a new episode for the gate and the signal dedup; in-flight
        // classifications (debounced or Enter's) from the old field are dropped.
        lastAssessedHash = 0
        signalLatchHash = 0
        cleanSinceSignal = false
        pendingEnter = null
        enterGeneration++
        generation++
        profanityDismissed = false
        rebuildSuggester()
        if (::root.isInitialized) {
            applyPrefs()
            applyTheme()
            keyboard.glideEnabled = prefs.glide && suggestionsOn
            keyboard.enterIcon = enterIconFor(info)
            showKeys()
            setLayoutPage(page)
            showNudge(false)
            showStrip()
        }
        updateAutoCap()
        scheduleClassify()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        if (::keyboard.isInitialized) keyboard.cancelAll()
        resetWord()
        recordHeldSignal()
        super.onFinishInputView(finishingInput)
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // The cursor left the word being typed (tap elsewhere, app changed the text): drop it.
        val ours = pendingEdits > 0
        if (ours) pendingEdits--
        // The editor may run in this process and answer an edit with a nested, synchronous update
        // (seen on the emulator: a stack overflow). State is reset before any editor call, and a
        // nested update never edits again.
        if (!inUpdate && !ours && word.isNotEmpty() && (candidatesEnd < 0 || newSelStart != newSelEnd || newSelEnd != candidatesEnd)) {
            inUpdate = true
            try {
                resetWord()
                currentInputConnection?.finishComposingText()
                showStrip()
            } finally {
                inUpdate = false
            }
        }
        if (deleteAnchor < 0) updateAutoCap()
        scheduleClassify()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    // ================= KeyboardView.Listener =================

    override fun onText(text: String, key: Key?) {
        val ic = currentInputConnection ?: return
        val c = text.firstOrNull() ?: return
        pendingEdits = (pendingEdits + 1).coerceAtMost(3)
        correction = null
        if (text == " ") { space(); return }
        val letter = text.length == 1 && (c.isLetter() || ((c == '\'' || c == '-' || c == '’') && word.isNotEmpty()))
        if (letter && suggestionsOn) {
            // After a glide the next tapped word starts with its own space (Gboard).
            if (glided != null && word.isEmpty()) ic.commitText(" ", 1)
            glided = null
            autoSpace = false
            word.append(text)
            ic.setComposingText(word, 1)
            refreshSuggestions()
        } else {
            val hugging = text.length == 1 && c in TextRules.HUGGING
            if (word.isNotEmpty()) finishWord(autocorrect = hugging && text.length == 1 && c in ".,!?;:", separator = text)
            glided = null
            if (hugging && autoSpace) {
                val before = ic.getTextBeforeCursor(1, 0)
                if (before == " ") ic.deleteSurroundingText(1, 0)
                ic.commitText(text, 1)
                if (c in TextRules.SPACE_AFTER) ic.commitText(" ", 1)
                autoSpace = c in TextRules.SPACE_AFTER
            } else {
                ic.commitText(text, 1)
                autoSpace = false
            }
            showStrip()
        }
        // Shift held down while typing (a chord) keeps capitals until it is lifted.
        if (text.length == 1 && c.isLetter() && !keyboard.isShiftHeld()) shift.afterChar()
        if (page != LayoutKind.LETTERS && c == '\'' ) setLayoutPage(LayoutKind.LETTERS) // Gboard: an apostrophe returns to letters
        updateAutoCap()
        scheduleClassify()
    }

    private fun space() {
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        glided = null
        if (word.isNotEmpty()) {
            finishWord(autocorrect = true, separator = " ")
            ic.commitText(" ", 1)
        } else if (autoSpace) {
            // A picked suggestion already added its space: this press counts as that space, so a
            // second one makes ". " but a single press never doubles the gap.
        } else {
            val before = ic.getTextBeforeCursor(3, 0) ?: ""
            if (prefs.doubleSpacePeriod && field == FieldKind.TEXT && TextRules.doubleSpacePeriod(before, lastSpaceAt, now)) {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
            } else {
                ic.commitText(" ", 1)
            }
        }
        autoSpace = false
        lastSpaceAt = now
        showStrip()
        updateAutoCap()
        if (page != LayoutKind.LETTERS && field == FieldKind.TEXT) setLayoutPage(LayoutKind.LETTERS)
        scheduleClassify()
    }

    /** Commits the word being typed, autocorrected when [autocorrect] allows and the engine is sure. */
    private fun finishWord(autocorrect: Boolean, separator: String) {
        val ic = currentInputConnection ?: return
        val typed = word.toString()
        if (typed.isEmpty()) return
        val target = suggestions.takeIf { it.typed == typed }?.autocorrect
        val final = if (autocorrect && autocorrectOn && target != null && typed.lowercase() !in keepAsTyped) target else typed
        resetWord()
        correction = if (final != typed) Triple(typed, final, separator) else null
        ic.commitText(final, 1)
        if (final == typed && !privateField && suggester?.knows(typed) == false) prefs.learn(typed)
    }

    override fun onFunction(code: Int) {
        if (code != KeyCode.SHIFT && code != KeyboardView.SHIFT_CHORD_END) correction = null
        when (code) {
            KeyCode.SHIFT -> { shift.tap(SystemClock.uptimeMillis()); keyboard.shiftMode = shift.mode }
            KeyboardView.SHIFT_CHORD_END -> { if (shift.mode == ShiftState.Mode.ONE_SHOT) { shift.reset(); keyboard.shiftMode = shift.mode; updateAutoCap() } }
            KeyCode.SYMBOLS -> setLayoutPage(LayoutKind.SYMBOLS)
            KeyCode.SYMBOLS_2 -> setLayoutPage(LayoutKind.SYMBOLS_2)
            KeyCode.LETTERS -> setLayoutPage(if (field == FieldKind.NUMBER || field == FieldKind.DECIMAL || field == FieldKind.SIGNED) LayoutKind.NUMBER else LayoutKind.LETTERS)
            KeyCode.EMOJI -> showEmoji()
            // 3.7.10: switching away from SafeFrame keyboard to another IME (e.g. Gboard) is disabled.
            KeyCode.GLOBE -> Unit
            KeyCode.SETTINGS -> openSettings()
            KeyCode.ENTER -> { commitWordAsTyped(); sendOrNewline(force = false); updateAutoCap() }
        }
    }

    override fun onDeleteRepeat(step: Int) {
        val ic = currentInputConnection ?: return
        pendingEdits = (pendingEdits + 1).coerceAtMost(3)
        // An immediate backspace after an autocorrection puts back what was typed (Gboard).
        correction?.let { (typed, corrected, sep) ->
            correction = null
            val tail = corrected + sep
            val before = ic.getTextBeforeCursor(tail.length, 0)?.toString()
            if (step == 0 && before == tail) {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(tail.length, 0)
                ic.commitText(typed + sep, 1)
                ic.endBatchEdit()
                keepAsTyped += typed.lowercase()
                if (!privateField) prefs.learn(typed)
                return
            }
        }
        // A glided word goes in one press.
        glided?.let { g ->
            glided = null
            val before = ic.getTextBeforeCursor(g.length, 0)?.toString()
            if (step == 0 && before == g) { ic.deleteSurroundingText(g.length, 0); showStrip(); updateAutoCap(); return }
        }
        autoSpace = false
        if (word.isNotEmpty()) {
            val n = Character.charCount(word.codePointBefore(word.length))
            word.setLength(word.length - n)
            if (word.isEmpty()) { resetWord(); ic.setComposingText("", 1); ic.finishComposingText() } else ic.setComposingText(word, 1)
            refreshSuggestions()
            updateAutoCap()
            scheduleClassify()
            return
        }
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) { ic.commitText("", 1); scheduleClassify(); return }
        val before = ic.getTextBeforeCursor(64, 0) ?: ""
        if (before.isEmpty()) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
            scheduleClassify()
            return
        }
        // Held long enough: whole words (accelerating repeat, then word by word).
        val n = if (step > 20) TextRules.charsForWords(before, 1) else TextRules.lastGraphemeLength(before)
        ic.deleteSurroundingText(n.coerceAtLeast(1), 0)
        updateAutoCap()
        scheduleClassify()
    }

    override fun onDeleteSwipe(words: Int, done: Boolean) {
        val ic = currentInputConnection ?: return
        if (deleteAnchor < 0) {
            commitWordAsTyped()
            deleteAnchor = ic.getExtractedText(ExtractedTextRequest(), 0)?.let { it.startOffset + it.selectionEnd } ?: -1
            if (deleteAnchor < 0) return
            // The text before the cursor when the swipe began (the selection grows over it).
            deleteText = ic.getTextBeforeCursor(1000, 0)?.toString() ?: ""
        }
        val n = if (words <= 0) 0 else TextRules.charsForWords(deleteText, words)
        ic.setSelection(deleteAnchor - n, deleteAnchor)
        if (done) {
            if (n > 0) ic.commitText("", 1)
            deleteAnchor = -1
            updateAutoCap()
            scheduleClassify()
        }
    }

    override fun onCursorMove(chars: Int) {
        val ic = currentInputConnection ?: return
        commitWordAsTyped()
        val et = ic.getExtractedText(ExtractedTextRequest(), 0)
        if (et != null && et.text != null) {
            val pos = (et.startOffset + et.selectionEnd + chars).coerceIn(et.startOffset, et.startOffset + et.text.length)
            ic.setSelection(pos, pos)
        } else {
            val code = if (chars < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            repeat(kotlin.math.abs(chars)) { sendDownUpKeyEvents(code) }
        }
        if (prefs.haptics) keyboard.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    override fun onGlide(xs: FloatArray, ys: FloatArray, n: Int) {
        // Key centres change with every measure (window height, one-handed, number row): a decoder
        // built from an earlier geometry decoded the first glide on the emulator wrongly.
        val decoder = glideDecoder?.takeIf { glideGeometry === keyboard.geometry } ?: buildGlideDecoder() ?: return
        val lists = listOfNotNull(if (currentLanguage() == "en") enList else huList, if (currentLanguage() == "en") huList else if (prefs.english) enList else null)
        if (lists.isEmpty()) return
        val px = xs.copyOf(n)
        val py = ys.copyOf(n)
        val gen = ++glideGeneration
        val caps = shift.mode
        typing.execute {
            val results = runCatching { decoder.decode(px, py, n, lists) }.getOrDefault(emptyList())
            main.post { if (gen == glideGeneration) onGlided(results.map { it.word }, caps) }
        }
    }

    private fun onGlided(words: List<String>, caps: ShiftState.Mode) {
        val ic = currentInputConnection ?: return
        if (words.isEmpty()) return
        correction = null
        commitWordAsTyped()
        val shape: (String) -> String = { w ->
            when (caps) {
                ShiftState.Mode.LOCKED -> w.uppercase()
                ShiftState.Mode.ONE_SHOT -> w.replaceFirstChar { it.uppercaseChar() }
                ShiftState.Mode.OFF -> w
            }
        }
        val before = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
        if (before.isNotEmpty() && TextRules.isWordChar(before[0])) ic.commitText(" ", 1)
        val best = shape(words[0])
        ic.commitText(best, 1)
        glided = best
        glideAlternatives = words.map(shape)
        shift.afterChar()
        autoSpace = false
        val alt = glideAlternatives
        slots = listOfNotNull(alt.getOrNull(1), alt[0], alt.getOrNull(2))
        strip.show(slots, strong = slots.indexOf(alt[0]), quoted = -1) { getString(R.string.kb_suggestion, it) }
        updateAutoCap()
        scheduleClassify()
    }

    override fun onSpaceLongPress() {
        // 3.7.10: disabled so long-pressing space never opens the IME picker to switch back to Gboard.
    }

    override fun feedback(code: Int) {
        if (prefs.haptics) keyboard.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (prefs.sound) {
            val am = getSystemService(AudioManager::class.java) ?: return
            am.playSoundEffect(
                when (code) {
                    KeyCode.DELETE -> AudioManager.FX_KEYPRESS_DELETE
                    KeyCode.ENTER -> AudioManager.FX_KEYPRESS_RETURN
                    KeyCode.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
                    else -> AudioManager.FX_KEYPRESS_STANDARD
                },
                -1f
            )
        }
    }

    // ================= suggestions =================

    private fun refreshSuggestions() {
        val s = suggester
        if (!suggestionsOn || s == null || word.isEmpty()) {
            suggestions = Suggestions.NONE
            showStrip()
            return
        }
        suggestions = s.suggest(word.toString(), allowAutocorrect = autocorrectOn && word.toString().lowercase() !in keepAsTyped)
        slots = suggestions.slots()
        val typed = suggestions.typed
        val strong = slots.indexOf(suggestions.autocorrect ?: typed).coerceAtLeast(0)
        val quoted = if (suggestions.autocorrect != null) slots.indexOf(typed) else -1
        strip.show(slots, strong, quoted) { getString(R.string.kb_suggestion, it) }
    }

    private fun showStrip() {
        if (!::strip.isInitialized) return
        if (word.isEmpty() && glided == null) { slots = emptyList(); strip.show(emptyList(), -1, -1) { it } }
    }

    private fun pick(slot: Int) {
        val ic = currentInputConnection ?: return
        val choice = slots.getOrNull(slot) ?: return
        val g = glided
        if (g != null && word.isEmpty()) {
            // Replace the glided word with the chosen alternative.
            val before = ic.getTextBeforeCursor(g.length, 0)?.toString()
            if (before == g) { ic.deleteSurroundingText(g.length, 0); ic.commitText(choice, 1); glided = choice }
            scheduleClassify()
            return
        }
        if (word.isEmpty()) return
        val typed = word.toString()
        if (choice == typed) { keepAsTyped += typed.lowercase(); if (!privateField) prefs.learn(typed) }
        resetWord()
        ic.commitText(choice, 1)
        ic.commitText(" ", 1)
        autoSpace = true
        correction = null
        shift.afterChar()
        showStrip()
        updateAutoCap()
        scheduleClassify()
    }

    private fun commitWordAsTyped() {
        if (word.isEmpty()) return
        val typed = word.toString()
        resetWord()
        currentInputConnection?.commitText(typed, 1)
        showStrip()
    }

    private fun resetWord() {
        word.setLength(0)
        suggestions = Suggestions.NONE
        glided = null
        deleteAnchor = -1
        deleteText = ""
    }

    private fun buildGlideDecoder(): GlideDecoder? {
        val g = keyboard.geometry ?: return null
        if (g.layout.kind != LayoutKind.LETTERS) return null
        val map = HashMap<Char, Pair<Float, Float>>()
        for (i in 0 until g.keyCount) {
            val k = g.key(i)
            if (k.isLetter && k.code in 'a'.code..'z'.code) map[k.code.toChar()] = g.centerX(i) to g.centerY(i)
        }
        glideGeometry = g
        return GlideDecoder(map, g.unit).also { glideDecoder = it }
    }

    // ================= pages and panels =================

    private fun layoutOptions() = LayoutOptions(
        language = currentLanguage(),
        numberRow = prefs.numberRow,
        accentRow = prefs.accentRow,
        // 3.7.10: never show the globe / switch-keyboard key.
        globe = false,
        field = field
    )

    private fun setLayoutPage(kind: LayoutKind) {
        page = kind
        if (!::keyboard.isInitialized) return
        val o = layoutOptions()
        keyboard.setLayout(Layouts.build(kind, o))
        keyboard.spaceLabel = if (o.language == "en") "English" else if (prefs.english) getString(R.string.kb_space_hu_en) else getString(R.string.kb_space_hu)
        keyboard.shiftMode = shift.mode
        glideDecoder = null
        keyboard.post { if (kind == LayoutKind.LETTERS) buildGlideDecoder() }
    }

    private fun showKeys() {
        body.removeAllViews()
        body.addView(keysRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        strip.toolButtons.forEach { it.isOn = false }
    }

    private fun showEmoji() {
        commitWordAsTyped()
        val panel = emojiPanel ?: buildEmojiPanel().also { emojiPanel = it }
        panel.applyTheme(theme, getString(R.string.kb_emoji_empty))
        val h = keyboard.height.takeIf { it > 0 } ?: dp(260)
        body.removeAllViews()
        body.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
        val recents = if (privateField) emptyList() else prefs.emojiRecents()
        panel.select(if (recents.isEmpty()) 1 else 0)
    }

    private fun buildEmojiPanel(): EmojiPanel {
        val cats = listOf(
            KeyIcons.Glyph.CLOCK to getString(R.string.kb_emoji_recent),
            KeyIcons.Glyph.EMOJI to getString(R.string.kb_emoji_smileys),
            KeyIcons.Glyph.PERSON to getString(R.string.kb_emoji_people),
            KeyIcons.Glyph.LEAF to getString(R.string.kb_emoji_nature),
            KeyIcons.Glyph.FOOD to getString(R.string.kb_emoji_food),
            KeyIcons.Glyph.BALL to getString(R.string.kb_emoji_activity),
            KeyIcons.Glyph.CAR to getString(R.string.kb_emoji_travel),
            KeyIcons.Glyph.BULB to getString(R.string.kb_emoji_objects),
            KeyIcons.Glyph.HEART to getString(R.string.kb_emoji_symbols),
            KeyIcons.Glyph.FLAG to getString(R.string.kb_emoji_flags)
        )
        val content = listOf(
            { if (privateField) emptyList() else prefs.emojiRecents() },
            { EmojiCatalog.SMILEYS }, { EmojiCatalog.PEOPLE }, { EmojiCatalog.NATURE }, { EmojiCatalog.FOOD },
            { EmojiCatalog.ACTIVITY }, { EmojiCatalog.TRAVEL }, { EmojiCatalog.OBJECTS }, { EmojiCatalog.SYMBOLS }, { EmojiCatalog.FLAGS }
        )
        return EmojiPanel(
            this, cats, { i -> content.getOrNull(i)?.invoke().orEmpty() },
            onEmoji = { e ->
                feedback(0)
                currentInputConnection?.commitText(e, 1)
                if (!privateField) prefs.addEmojiRecent(e)
            },
            onAbc = { showKeys(); setLayoutPage(LayoutKind.LETTERS) },
            onDelete = { feedback(KeyCode.DELETE); onDeleteRepeat(0) },
            abcLabel = getString(R.string.kb_letters), deleteLabel = getString(R.string.kb_delete)
        )
    }

    private fun toggleClipboard() {
        if (clipPanel?.parent != null) { showKeys(); return }
        commitWordAsTyped()
        val panel = clipPanel ?: ClipboardPanel(
            this,
            onPaste = { text -> currentInputConnection?.commitText(text, 1); showKeys(); scheduleClassify() },
            onClear = { clips.clear(); clipPanel?.show(clips.all, !privateField && prefs.clipboard) },
            onBack = { showKeys() },
            labels = ClipboardPanel.Labels(
                getString(R.string.kb_clip_title), getString(R.string.kb_clip_empty), getString(R.string.kb_clip_clear),
                getString(R.string.kb_clip_back), getString(R.string.kb_clip_paste), getString(R.string.kb_clip_off)
            )
        ).also { clipPanel = it }
        panel.applyTheme(theme)
        panel.show(clips.all, !privateField && prefs.clipboard)
        val h = keyboard.height.takeIf { it > 0 } ?: dp(260)
        body.removeAllViews()
        body.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
        strip.toolButtons.firstOrNull()?.isOn = true
    }

    private fun captureClip() {
        if (!isInputViewShown || privateField || !prefs.clipboard) return
        val cm = clipboard ?: return
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return
        val desc = clip.description
        // Android 13+: apps mark passwords and codes they copy as sensitive; never keep those.
        val sensitive = desc?.extras?.getBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE") == true
        if (sensitive || clip.itemCount == 0) return
        clips.add(clip.getItemAt(0).coerceToText(this))
        clipPanel?.takeIf { it.parent != null }?.show(clips.all, true)
    }

    private fun toggleOneHanded() {
        prefs.oneHanded = if (prefs.oneHanded == KeyboardPrefs.OneHanded.OFF) KeyboardPrefs.OneHanded.RIGHT else KeyboardPrefs.OneHanded.OFF
        applyOneHanded()
    }

    private fun applyOneHanded() {
        if (!::keysRow.isInitialized) return
        oneHandedPanel?.let { keysRow.removeView(it) }
        oneHandedPanel = null
        val mode = prefs.oneHanded
        val lp = keyboard.layoutParams as LinearLayout.LayoutParams
        if (mode == KeyboardPrefs.OneHanded.OFF) {
            lp.weight = 1f
            keyboard.layoutParams = lp
            return
        }
        lp.weight = 0.82f
        keyboard.layoutParams = lp
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(GlyphButton(context, KeyIcons.Glyph.EXPAND, getString(R.string.kb_full_width)) {
                prefs.oneHanded = KeyboardPrefs.OneHanded.OFF; applyOneHanded()
            }.apply { color = theme.label })
            val other = if (mode == KeyboardPrefs.OneHanded.RIGHT) KeyIcons.Glyph.ARROW_LEFT else KeyIcons.Glyph.ARROW_RIGHT
            addView(GlyphButton(context, other, getString(R.string.kb_move_side)) {
                prefs.oneHanded = if (mode == KeyboardPrefs.OneHanded.RIGHT) KeyboardPrefs.OneHanded.LEFT else KeyboardPrefs.OneHanded.RIGHT
                applyOneHanded()
            }.apply { color = theme.label })
        }
        oneHandedPanel = panel
        val plp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.18f)
        if (mode == KeyboardPrefs.OneHanded.RIGHT) keysRow.addView(panel, 0, plp) else keysRow.addView(panel, plp)
        glideDecoder = null
        keyboard.post { buildGlideDecoder() }
    }

    private fun openSettings() {
        commitWordAsTyped()
        runCatching {
            startActivity(
                Intent(this, KeyboardSettingsActivity::class.java)
                    .putExtra(KeyboardSettingsActivity.EXTRA_FROM_KEYBOARD, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    // ================= shift and enter =================

    private fun updateAutoCap() {
        if (!::keyboard.isInitialized) return
        val ic = currentInputConnection
        val info = currentInputEditorInfo
        val cap = autoCapOn && page == LayoutKind.LETTERS && word.isEmpty() && ic != null && info != null &&
            ic.getCursorCapsMode(info.inputType) != 0
        shift.applyAuto(cap)
        keyboard.shiftMode = shift.mode
    }

    private fun enterIconFor(info: EditorInfo): KeyIcon {
        if ((info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0 || (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0 &&
            (info.imeOptions and EditorInfo.IME_MASK_ACTION) != EditorInfo.IME_ACTION_SEND) return KeyIcon.ENTER
        return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEARCH -> KeyIcon.SEARCH
            EditorInfo.IME_ACTION_SEND -> KeyIcon.SEND
            EditorInfo.IME_ACTION_GO -> KeyIcon.GO
            EditorInfo.IME_ACTION_NEXT -> KeyIcon.NEXT
            EditorInfo.IME_ACTION_PREVIOUS -> KeyIcon.PREVIOUS
            EditorInfo.IME_ACTION_DONE -> KeyIcon.DONE
            else -> KeyIcon.ENTER
        }
    }

    private fun describeKey(k: Key, shifted: Boolean): String = when (k.code) {
        KeyCode.SHIFT -> when (shift.mode) {
            ShiftState.Mode.OFF -> getString(R.string.kb_shift)
            ShiftState.Mode.ONE_SHOT -> getString(R.string.kb_shift_on)
            ShiftState.Mode.LOCKED -> getString(R.string.kb_caps_lock)
        }
        KeyCode.DELETE -> getString(R.string.kb_delete)
        KeyCode.SPACE -> getString(R.string.kb_space)
        KeyCode.SYMBOLS -> getString(R.string.kb_symbols)
        KeyCode.SYMBOLS_2 -> getString(R.string.kb_more_symbols)
        KeyCode.LETTERS -> getString(R.string.kb_letters)
        KeyCode.EMOJI -> getString(R.string.kb_emoji)
        KeyCode.GLOBE -> getString(R.string.kb_switch)
        KeyCode.ENTER -> getString(
            when (keyboard.enterIcon) {
                KeyIcon.SEARCH -> R.string.kb_enter_search
                KeyIcon.SEND -> R.string.kb_enter_send
                KeyIcon.GO -> R.string.kb_enter_go
                KeyIcon.NEXT -> R.string.kb_enter_next
                KeyIcon.PREVIOUS -> R.string.kb_enter_previous
                KeyIcon.DONE -> R.string.kb_enter_done
                else -> R.string.kb_enter_newline
            }
        )
        else -> if (shifted && k.kind == KeyKind.CHAR) k.label.uppercase() else k.label
    }

    // ================= classification (unchanged behaviour since 2.14.1) =================

    private fun scheduleClassify() {
        main.removeCallbacks(classifyRunnable)
        main.postDelayed(classifyRunnable, DEBOUNCE_MS)
        scheduleHeldSignal()
    }

    /** Every keystroke puts the held signal off, up to [SignalHold.MAX_MS] in all. */
    private fun scheduleHeldSignal() {
        main.removeCallbacks(signalRunnable)
        if (signalHold.waiting) main.postDelayed(signalRunnable, signalHold.delay(SystemClock.uptimeMillis()))
    }

    private fun recordHeldSignal() {
        main.removeCallbacks(signalRunnable)
        signalHold.release()?.let(::recordSignal)
    }

    private fun recordSignal(signal: SignalHold.Signal) {
        FamilyStore.recordSignal(
            SignalCategory.from(signal.category), Severity.from(signal.level), dedupKey = signal.textHash
        )
        signalLatchHash = signal.textHash
        cleanSinceSignal = false
    }

    private fun currentFieldText(): String? {
        val ic = currentInputConnection ?: return null
        val before = ic.getTextBeforeCursor(LexiconTextRiskClassifier.MAX_CHARS, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(128, 0)?.toString().orEmpty()
        val composing = word.toString()
        val combined = when {
            before.isNotEmpty() || after.isNotEmpty() -> {
                if (composing.isNotEmpty() && !before.endsWith(composing)) before + composing + after else before + after
            }
            composing.isNotEmpty() -> composing
            else -> ic.getExtractedText(ExtractedTextRequest(), 0)?.text?.toString().orEmpty()
        }
        return combined
    }

    private fun classifyNow() {
        if (!classifyEnabled) return
        val text = currentFieldText() ?: return
        val gen = ++generation
        worker.execute {
            val result = classifier.classify(text)
            // 3.6.2: plain swearing is only looked for when no risk nudge is due (the risk nudge,
            // with the Kék Vonal under self-harm, always wins). Off the main thread like the rest.
            val swearing = !result.shouldNudge && HungarianProfanity.contains(text)
            val hash = text.hashCode()
            val normalized = TextNormalizer.normalize(text)
            main.post { if (gen == generation) onAssessed(result, hash, normalized, swearing) }
        }
    }

    private fun onAssessed(result: RiskAssessment, textHash: Int, normalized: String, swearing: Boolean = false) {
        val previous = assessment
        assessment = result
        lastAssessedHash = textHash
        // 4.0.8: a new signal for a substantively new risky text, not per keystroke: the category
        // changed, the level rose, or a clean assessment re-armed the dedup and the text hash
        // differs from the signalled one. The same text re-submitted still merges (same hash), in
        // the keyboard and again in FamilyStore's keyed dedup.
        val newText = cleanSinceSignal && textHash != signalLatchHash
        val startsSignal = previous.category != result.category || previous.level < result.level || newText
        signalHold.assess(normalized, result, textHash, startsSignal, SystemClock.uptimeMillis())?.let(::recordSignal)
        scheduleHeldSignal()
        // 4.0.8: a clean text re-arms the content dedup — the next risky text is a new episode.
        if (!result.shouldNudge && signalLatchHash != 0) cleanSinceSignal = true
        val category = result.category
        if (result.shouldNudge && category != null) {
            // The input view may not exist (selection moved with the IME hidden, hardware
            // keyboard): the signal is still recorded, only the nudge UI is skipped. (2.14.1:
            // touching nudgeText here used to crash the whole keyboard process.)
            if (!::nudgeText.isInitialized) return
            val show = FamilyStore.state.value.keyboardNudges && acknowledgedText != textHash
            nudgeIsRisk = true
            nudgeText.text = getString(nudgeMessage(category))
            nudgeHelpline.visibility = if (category == RiskCategory.SELF_HARM) View.VISIBLE else View.GONE
            showNudge(show)
        } else if (swearing) {
            // 3.6.2: plain swearing gets one plain warning with "OK". No parent signal, no Enter
            // gate, nothing stored or sent.
            if (!::nudgeText.isInitialized) return
            val show = FamilyStore.state.value.keyboardNudges && !profanityDismissed
            nudgeIsRisk = false
            nudgeText.text = getString(R.string.nudge_profanity)
            nudgeHelpline.visibility = View.GONE
            showNudge(show)
            if (show) nudge.announceForAccessibility(nudgeText.text)
        } else {
            profanityDismissed = false
            showNudge(false)
        }
    }

    private fun nudgeMessage(category: RiskCategory): Int = when (category) {
        RiskCategory.BULLYING -> R.string.nudge_bullying
        RiskCategory.GROOMING -> R.string.nudge_grooming
        RiskCategory.PERSONAL_DATA -> R.string.nudge_personal
        RiskCategory.SELF_HARM -> R.string.nudge_self_harm
    }

    private fun buildNudge(): LinearLayout {
        val c = colors
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(c.surface, 14f)
            setPadding(dp(14), dp(10), dp(14), dp(6))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(dp(8), dp(6), dp(8), dp(4)) }
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        nudgeText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setLineSpacing(0f, 1.15f)
        }
        nudgeHelpline = textAction(getString(R.string.nudge_helpline)) { dialHelpline() }.apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(0, 0, dp(14), 0)
            visibility = View.GONE
        }
        // 3.6.3: one right-aligned "OK" button for every nudge (no left "Átírom" button). On a risk
        // nudge it closes the banner and acknowledges this text so the child can rewrite or press
        // Enter to send; on plain swearing it closes the warning until the text is clean again.
        nudgeOk = textAction(getString(R.string.nudge_ok)) {
            if (nudgeIsRisk) acknowledgeCurrent() else profanityDismissed = true
            showNudge(false)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { gravity = Gravity.END }
        }
        box.addView(nudgeText)
        box.addView(nudgeHelpline)
        box.addView(nudgeOk)
        return box
    }

    /** Opens the dialer with the Kék Vonal number filled in; the child presses call. */
    private fun dialHelpline() {
        runCatching {
            startActivity(
                Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:$HELPLINE_NUMBER"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private fun textAction(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(0xFFE5703F.toInt())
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

    private fun isAcknowledged(): Boolean = acknowledgedText != 0 &&
        acknowledgedText == (currentFieldText()?.hashCode() ?: 0)

    private fun acknowledgeCurrent() {
        acknowledgedText = currentFieldText()?.hashCode() ?: 0
    }

    /**
     * Enter: the nudge gate. A risky, unacknowledged message is not submitted on the first press —
     * neither as an editor action (send) nor as a newline (multi-line / IME_ACTION_NONE fields,
     * 4.0.8). The classification never runs on the main thread (AGENTS.md rule 9): when the
     * current assessment is stale for the text in the field, it runs on the worker thread and the
     * result commits or gates the Enter ([onEnterClassified]).
     */
    private fun sendOrNewline(force: Boolean) {
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val multiLine = (info?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        val noAction = info == null || (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0 ||
            action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED
        // 4.0.8: multi-line and no-action fields insert a newline; the gate protects that too.
        val newline = noAction || (multiLine && action != EditorInfo.IME_ACTION_SEND)
        if (force || !classifyEnabled) {
            commitEnter(ic, action, newline)
            return
        }
        val currentText = currentFieldText().orEmpty()
        if (currentText.isBlank()) {
            commitEnter(ic, action, newline)
            return
        }
        when (EnterGate.decide(
            assessmentNudge = assessment.shouldNudge,
            assessedHash = lastAssessedHash,
            currentHash = currentText.hashCode(),
            acknowledged = isAcknowledged(),
            nudgesEnabled = FamilyStore.state.value.keyboardNudges,
            nudgeViewAvailable = ::nudge.isInitialized
        )) {
            EnterGate.Decision.COMMIT -> commitEnter(ic, action, newline)
            EnterGate.Decision.SHOW_NUDGE -> showEnterNudge(newline)
            EnterGate.Decision.CLASSIFY_FIRST -> {
                // Immediate feedback is the key press's own haptic/sound; the classification runs
                // on the worker thread and the result commits or gates the Enter.
                val gen = ++enterGeneration
                val hash = currentText.hashCode()
                pendingEnter = PendingEnter(action, newline, hash, gen)
                worker.execute {
                    val result = classifier.classify(currentText)
                    val normalized = TextNormalizer.normalize(currentText)
                    main.post { if (gen == enterGeneration) onEnterClassified(result, hash, normalized) }
                }
            }
        }
    }

    /** Performs the Enter's action: a newline, or the editor action (send/search/go/...). */
    private fun commitEnter(ic: InputConnection, action: Int, newline: Boolean) {
        pendingEnter = null
        recordHeldSignal()
        if (newline) {
            ic.commitText("\n", 1)
            scheduleClassify()
            return
        }
        if (!ic.performEditorAction(action)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
        assessment = RiskAssessment.NONE
    }

    /** Shows the nudge instead of the Enter's action; "OK" acknowledges this exact text. */
    private fun showEnterNudge(newline: Boolean) {
        recordHeldSignal() // the child wanted to send it
        if (!::nudge.isInitialized) return
        nudgeIsRisk = true
        // 4.0.8: a blocked newline says so honestly; a blocked send keeps the category message.
        if (newline) nudgeText.text = getString(R.string.nudge_newline_risky)
        showNudge(true)
        nudge.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        nudge.announceForAccessibility(nudgeText.text)
    }

    /** The worker-thread classification of an Enter press came back: gate or commit. */
    private fun onEnterClassified(result: RiskAssessment, hash: Int, normalized: String) {
        val pending = pendingEnter ?: return
        pendingEnter = null
        if (pending.gen != enterGeneration) return
        val ic = currentInputConnection ?: return
        // The text changed while classifying: never act on a stale result. Fail closed — a risky
        // result still shows the nudge; a clean one commits (the debounced classify re-checks the
        // new text and the next Enter gates again).
        if ((currentFieldText()?.hashCode() ?: 0) != hash) {
            if (result.shouldNudge && result.category != null) {
                onAssessed(result, hash, normalized)
                if (FamilyStore.state.value.keyboardNudges && !isAcknowledged()) {
                    showEnterNudge(pending.newline)
                }
            } else {
                commitEnter(ic, pending.action, pending.newline)
            }
            return
        }
        if (result.shouldNudge && result.category != null) {
            onAssessed(result, hash, normalized)
            if (FamilyStore.state.value.keyboardNudges && !isAcknowledged()) {
                showEnterNudge(pending.newline)
                return
            }
        }
        commitEnter(ic, pending.action, pending.newline)
    }

    // --- helpers ---

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun argb(color: androidx.compose.ui.graphics.Color): Int = android.graphics.Color.argb(
        (color.alpha * 255).toInt(), (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt()
    )
    private fun rounded(color: androidx.compose.ui.graphics.Color, radiusDp: Float) = rounded(argb(color), radiusDp)
    private fun rounded(color: Int, radiusDp: Float) = GradientDrawable().apply {
        setColor(color); cornerRadius = radiusDp * resources.displayMetrics.density
    }

    companion object {
        private const val DEBOUNCE_MS = 150L
        /** Kék Vonal, free, around the clock (kek-vonal.hu). */
        const val HELPLINE_NUMBER = "116111"
    }
}
