package app.phonedive

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** One row in a [showChoices] menu. */
class Choice(val title: String, val detail: String = "", val icon: Int = 0, val selected: Boolean = false, val pick: () -> Unit)

private fun Activity.px(v: Float) = (v * resources.displayMetrics.density).toInt()

fun Activity.iconView(res: Int, tint: Int) = ImageView(this).apply {
    setImageResource(res)
    setColorFilter(tint)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/**
 * Hides an API key while the user types it, but does not declare a password field to the keyboard.
 * vivo replaces the keyboard for password fields with its own protected one, and that one also blocks
 * every screenshot. Accessibility still reports the field as a password.
 */
fun EditText.maskSecret() {
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    transformationMethod = PasswordTransformationMethod.getInstance()
}

/** A rounded menu next to [anchor]. The active row has a check mark. */
fun Activity.showChoices(anchor: View, choices: List<Choice>) {
    val d = resources.displayMetrics.density
    val list = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = anchor.layoutDirection
        setPadding(px(6f), px(6f), px(6f), px(6f))
    }
    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(list)
    }
    val width = px(if (choices.any { it.detail.isNotEmpty() }) 292f else 232f)
    val popup = PopupWindow(scroll, width, WindowManager.LayoutParams.WRAP_CONTENT, true).apply {
        // The popup casts its shadow from the outline of this background.
        setBackgroundDrawable(diveCardDrawable(d, 24f, 0x1F0C1E38, Color.WHITE))
        elevation = 18f * d
        isOutsideTouchable = true
    }
    var checkedRow: View? = null
    for (choice in choices) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(48f)
            setPadding(px(12f), px(9f), px(12f), px(9f))
            if (choice.selected) background = GradientDrawable().apply { cornerRadius = 18f * d; setColor(0x16218DFA) }
            isSelected = choice.selected
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                popup.dismiss()
                choice.pick()
            }
        }
        if (choice.icon != 0) {
            row.addView(iconView(choice.icon, if (choice.selected) DivePalette.SKY_DEEP else DivePalette.DETAIL),
                LinearLayout.LayoutParams(px(20f), px(20f)).apply { marginEnd = px(12f) })
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = choice.title
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START // a Latin name in an Arabic row
            textSize = 15f
            setTextColor(DivePalette.INK)
            setTypeface(typeface, if (choice.selected) Typeface.BOLD else Typeface.NORMAL)
        })
        if (choice.detail.isNotEmpty()) texts.addView(TextView(this).apply {
            text = choice.detail
            textSize = 12.5f
            setTextColor(DivePalette.DETAIL)
        })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        if (choice.selected) {
            checkedRow = row
            row.addView(iconView(R.drawable.ic_check, DivePalette.SKY_DEEP), LinearLayout.LayoutParams(px(20f), px(20f)).apply { marginStart = px(8f) })
        }
        list.addView(row, LinearLayout.LayoutParams(-1, -2))
    }
    scroll.measure(
        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
    )
    popup.height = scroll.measuredHeight.coerceAtMost(px(380f))
    scroll.post { checkedRow?.let { scroll.scrollTo(0, (it.top - px(120f)).coerceAtLeast(0)) } }
    // Center the menu on the chip, but keep a margin to the screen edges.
    val at = IntArray(2).also(anchor::getLocationInWindow)
    val margin = px(12f)
    val left = (at[0] + (anchor.width - width) / 2).coerceIn(margin, (anchor.rootView.width - width - margin).coerceAtLeast(margin))
    popup.showAsDropDown(anchor, left - at[0], px(6f), Gravity.LEFT)
}

/**
 * Picks the assistant: providers on the side, the models of one provider, and the reasoning level.
 * A provider with no account shows its sign-in here, so the choice never sends the user back to setup.
 */
class ModelSheet(
    private val activity: Activity,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val chatGptAuth: ChatGptAuth,
    private val skydiveAuth: SkydiveAuth,
    private val onChanged: () -> Unit,
    private val onAllOpenRouterModels: () -> Unit,
    private val onMoreSettings: () -> Unit,
) {
    private val d = activity.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()
    private fun str(id: Int, vararg args: Any) = activity.getString(id, *args)

    private val dialog = BottomSheetDialog(activity)
    private val rail = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val detail = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private var shown = prefs.provider
    private var busy = false
    private var error = ""

    fun show() {
        val railScroll = ScrollView(activity).apply { isVerticalScrollBarEnabled = false; addView(rail) }
        val columns = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(railScroll, LinearLayout.LayoutParams(dp(82f), -1))
            addView(View(activity).apply { setBackgroundColor(DivePalette.HAIRLINE) }, LinearLayout.LayoutParams(dp(1f), -1))
            addView(detail, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(14f) })
        }
        val fullHeight = (activity.resources.displayMetrics.heightPixels * 0.6f).toInt().coerceAtMost(dp(500f))
        val sheet = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = activity.window.decorView.layoutDirection
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(DivePalette.SKY_CALM_TOP, 0xFFF8FCFF.toInt(), Color.WHITE),
            ).apply { val r = 32f * d; cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
            setPadding(dp(12f), dp(10f), dp(16f), dp(12f))
            addView(View(activity).apply {
                background = GradientDrawable().apply { cornerRadius = 99f * d; setColor(0x330C1E38) }
            }, LinearLayout.LayoutParams(dp(38f), dp(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(12f) })
            addView(columns, LinearLayout.LayoutParams(-1, fullHeight))
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                val keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
                // The window already ends above the keyboard, so the sheet must not add that height again.
                v.setPadding(dp(12f), dp(10f), dp(16f), dp(12f) + if (keyboard > 0) 0 else bars.bottom)
                val room = activity.window.decorView.height - bars.top - maxOf(bars.bottom, keyboard) - dp(60f)
                val height = fullHeight.coerceAtMost(room.coerceAtLeast(dp(200f)))
                if (columns.layoutParams.height != height) columns.layoutParams = columns.layoutParams.apply { this.height = height }
                insets
            }
        }
        dialog.setContentView(sheet)
        (sheet.parent as View).setBackgroundColor(Color.TRANSPARENT)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        render()
        dialog.show()
    }

    private fun render() {
        renderRail()
        renderDetail()
    }

    private fun renderRail() {
        rail.removeAllViews()
        for (p in Assistants.all) {
            val open = p.id == shown
            val active = p.id == prefs.provider
            rail.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = dp(56f)
                contentDescription = p.title
                isSelected = open
                if (open) background = diveCardDrawable(d, 18f, 0x55218DFA, Color.WHITE)
                addView(activity.iconView(p.icon, if (open || active) DivePalette.SKY_DEEP else DivePalette.DETAIL),
                    LinearLayout.LayoutParams(dp(22f), dp(22f)))
                addView(TextView(activity).apply {
                    text = p.railTitle
                    textSize = 10.5f
                    maxLines = 1
                    setTextColor(if (open) DivePalette.INK else DivePalette.DETAIL)
                    setTypeface(typeface, if (open) Typeface.BOLD else Typeface.NORMAL)
                }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(3f) })
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    shown = p.id
                    error = ""
                    render()
                }
            }, LinearLayout.LayoutParams(dp(74f), dp(56f)).apply { bottomMargin = dp(4f) })
        }
    }

    private fun renderDetail() {
        detail.removeAllViews()
        val p = Assistants.provider(shown)
        val connected = prefs.hasCredentialsFor(shown)
        detail.addView(text(p.title, 19f, DivePalette.INK, bold = true))
        detail.addView(text(str(ABOUT.getValue(shown)), 13f, DivePalette.DETAIL),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2f); bottomMargin = dp(12f) })
        if (shown == "chatgpt" || shown == "skydive") {
            val note = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                background = GradientDrawable().apply { cornerRadius = 12f * d; setColor(0xFFFEF3C7.toInt()); setStroke(dp(1f), 0xFFD97706.toInt()) }
                addView(activity.iconView(R.drawable.ic_warning, 0xFFD97706.toInt()), LinearLayout.LayoutParams(dp(20f), dp(20f)).apply { marginEnd = dp(8f) })
                addView(text(str(R.string.chatgpt_subscription_note), 12.5f, 0xFF92400E.toInt(), bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            }
            detail.addView(note, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12f) })
        }

        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        detail.addView(ScrollView(activity).apply { isVerticalScrollBarEnabled = false; addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        if (connected) addModels(body) else addConnect(body)
        if (connected) addOptions()
    }

    private fun addModels(body: LinearLayout) {
        if (shown == "skydive" && prefs.provider != "skydive") {
            body.addView(primary(str(R.string.sheet_use, "Skydive")) { choose("") })
            return
        }
        val current = if (shown == prefs.provider) Assistants.currentModel(prefs) else null
        if (shown == "openrouter") {
            val presets = listOf(
                OpenRouterPreset.FASTEST to R.string.openrouter_preset_fastest,
                OpenRouterPreset.BALANCED to R.string.openrouter_preset_balanced,
                OpenRouterPreset.CAREFUL to R.string.openrouter_preset_careful,
            )
            for ((preset, label) in presets) {
                body.addView(modelRow(str(label), Assistants.displayName("openrouter", preset.modelId), current == preset.modelId) {
                    if (prefs.openrouterBackupModel.isBlank()) prefs.openrouterBackupModel = preset.backupModelId
                    choose(preset.modelId)
                })
            }
            val saved = prefs.openrouterModel
            if (OpenRouterPreset.matching(saved) == null) {
                val info = prefs.openrouterModels.firstOrNull { it.id == saved }
                body.addView(modelRow(info?.name ?: Assistants.displayName("openrouter", saved), "", current == saved) { choose(saved) })
            }
            body.addView(link(str(R.string.sheet_all_models)) {
                Assistants.activate(prefs, "openrouter")
                AgentService.instance?.applySettings()
                onChanged()
                dialog.dismiss()
                onAllOpenRouterModels()
            })
            return
        }
        for (m in Assistants.models(prefs, shown)) {
            body.addView(modelRow(m.name, m.note, current == m.id) { choose(m.id) })
        }
    }

    private fun choose(model: String) {
        Assistants.select(prefs, shown, model)
        AgentService.instance?.applySettings()
        onChanged()
        dialog.dismiss()
    }

    private fun modelRow(name: String, note: String, selected: Boolean, onClick: () -> Unit) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(50f)
        setPadding(dp(14f), dp(9f), dp(12f), dp(9f))
        isSelected = selected
        background = if (selected) diveCardDrawable(d, 18f, 0x66218DFA, Color.WHITE) else null
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4f) }
        val texts = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(name, 15f, DivePalette.INK, bold = selected))
        if (note.isNotBlank()) texts.addView(text(note, 12f, DivePalette.DETAIL).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        if (selected) addView(activity.iconView(R.drawable.ic_check, DivePalette.SKY_DEEP), LinearLayout.LayoutParams(dp(20f), dp(20f)))
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onClick() }
    }

    /** The reasoning row and the way to the full settings. */
    private fun addOptions() {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = diveCardDrawable(d, 20f, 0x140C1E38, Color.WHITE)
        }
        reasoning()?.let { (value, choices) ->
            card.addView(optionRow(str(R.string.label_reasoning), value) { row -> activity.showChoices(row, choices) })
            card.addView(View(activity).apply { setBackgroundColor(DivePalette.HAIRLINE) },
                LinearLayout.LayoutParams(-1, dp(1f)).apply { marginStart = dp(14f); marginEnd = dp(14f) })
        }
        card.addView(optionRow(str(R.string.sheet_more_settings), "") { Assistants.activate(prefs, shown); onChanged(); dialog.dismiss(); onMoreSettings() })
        detail.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) })
    }

    private fun optionRow(title: String, value: String, onClick: (View) -> Unit) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48f)
        setPadding(dp(14f), dp(6f), dp(12f), dp(6f))
        addView(text(title, 14f, DivePalette.INK), LinearLayout.LayoutParams(0, -2, 1f))
        if (value.isNotEmpty()) addView(text(value, 14f, DivePalette.DETAIL))
        addView(activity.iconView(R.drawable.ic_expand, DivePalette.DETAIL).apply {
            if (value.isEmpty()) rotation = if (layoutDirection == View.LAYOUT_DIRECTION_RTL || activity.window.decorView.layoutDirection == View.LAYOUT_DIRECTION_RTL) 90f else -90f
        }, LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginStart = dp(4f) })
        setOnClickListener { onClick(this) }
    }

    /** The current level and the menu for it, or null for a provider with no such setting. */
    private fun reasoning(): Pair<String, List<Choice>>? {
        fun menu(options: List<Pair<String, String>>, now: String, set: (String) -> Unit): Pair<String, List<Choice>> {
            val rows = options.map { (id, label) ->
                Choice(label, selected = id == now) {
                    set(id)
                    AgentService.instance?.applySettings()
                    onChanged()
                    renderDetail()
                }
            }
            return (options.firstOrNull { it.first == now }?.second ?: now) to rows
        }
        return when (shown) {
            "gemini_live" -> menu(
                listOf("MINIMAL" to str(R.string.live_minimal), "LOW" to str(R.string.live_low), "MEDIUM" to str(R.string.live_medium)),
                prefs.geminiLiveReasoning,
            ) { prefs.geminiLiveReasoning = it }
            "chatgpt" -> {
                val model = prefs.chatGptModel
                val efforts = prefs.chatGptModels.firstOrNull { it.id == model }?.efforts?.ifEmpty { null } ?: ChatGptModelInfo.STANDARD_EFFORTS
                menu(efforts.map { it to effortName(it) }, prefs.chatGptEffectiveEffort(model)) { prefs.setChatGptEffort(model, it) }
            }
            "claude" -> menu(listOf("low", "medium", "high").map { it to effortName(it) }, prefs.claudeEffort) { prefs.claudeEffort = it }
            "deepseek", "gemini_flash", "openrouter" -> menu(
                listOf("auto" to str(R.string.thinking_auto), "off" to str(R.string.thinking_off), "low" to str(R.string.thinking_low)),
                prefs.thinkingMode,
            ) { prefs.thinkingMode = it }
            else -> null
        }
    }

    private fun effortName(e: String) = when (e) {
        "xhigh" -> str(R.string.effort_xhigh)
        "high" -> str(R.string.effort_high)
        "medium" -> str(R.string.effort_medium)
        "low" -> str(R.string.effort_low)
        "minimal" -> str(R.string.effort_minimal)
        "none" -> str(R.string.effort_none)
        else -> e.replaceFirstChar { it.uppercase() }
    }

    private fun addConnect(body: LinearLayout) {
        when (shown) {
            "skydive" -> body.addView(signIn { skydiveAuth.signIn(activity) })
            "chatgpt" -> body.addView(signIn { chatGptAuth.signIn(activity) })
            "claude" -> body.addView(link(str(R.string.sheet_more_settings)) { Assistants.activate(prefs, shown); onChanged(); dialog.dismiss(); onMoreSettings() })
            else -> addKeyField(body)
        }
        if (error.isNotEmpty()) body.addView(text(error, 12.5f, DivePalette.CORAL_DEEP), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) })
    }

    private fun signIn(run: suspend () -> Unit) = primary(str(if (busy) R.string.sheet_opening else R.string.sheet_sign_in)) {
        if (busy) return@primary
        val target = shown
        busy = true
        error = ""
        renderDetail()
        scope.launch {
            val failure = runCatching { run() }.exceptionOrNull()
            busy = false
            if (failure != null && shown == target) error = failure.message ?: failure.javaClass.simpleName
            onChanged()
            if (dialog.isShowing) render()
        }
    }

    private fun addKeyField(body: LinearLayout) {
        val hint = when (shown) {
            "openai_realtime" -> R.string.hint_openai_key
            "openrouter" -> R.string.hint_openrouter_key
            "deepseek" -> R.string.hint_deepseek_key
            else -> R.string.hint_gemini_key
        }
        val field = EditText(activity).apply {
            this.hint = str(hint)
            isSingleLine = true
            textSize = 14f
            setTextColor(DivePalette.INK)
            setHintTextColor(DivePalette.MUTED)
            setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
            background = diveCardDrawable(d, 16f, 0x260C1E38, Color.WHITE)
            maskSecret()
        }
        body.addView(field, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10f) })
        body.addView(primary(str(R.string.btn_save)) {
            val key = field.text.toString().trim()
            if (key.isEmpty()) return@primary
            when (shown) {
                "openai_realtime" -> prefs.openaiKey = key
                "openrouter" -> prefs.openrouterKey = key
                "deepseek" -> prefs.deepseekKey = key
                else -> prefs.geminiKey = key
            }
            onChanged()
            render()
        })
    }

    private fun primary(label: String, onClick: () -> Unit) = TextView(activity).apply {
        text = label
        textSize = 15f
        gravity = Gravity.CENTER
        minHeight = dp(48f)
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(DivePalette.INK)
        background = diveGradientPill(d, DivePalette.SKY_START, DivePalette.SKY_DEEP)
        layoutParams = LinearLayout.LayoutParams(-1, -2)
        setOnClickListener { onClick() }
    }

    private fun link(label: String, onClick: () -> Unit) = text(label, 14f, DivePalette.SKY_DEEP, bold = true).apply {
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(48f)
        setPadding(dp(14f), 0, dp(14f), 0)
        setOnClickListener { onClick() }
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
        text = s
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private companion object {
        val ABOUT = mapOf(
            "skydive" to R.string.about_skydive,
            "gemini_live" to R.string.about_gemini_live,
            "openai_realtime" to R.string.about_openai_realtime,
            "chatgpt" to R.string.about_chatgpt,
            "gemini_flash" to R.string.about_gemini_flash,
            "deepseek" to R.string.about_deepseek,
            "openrouter" to R.string.about_openrouter,
            "claude" to R.string.about_claude,
        )
    }
}
