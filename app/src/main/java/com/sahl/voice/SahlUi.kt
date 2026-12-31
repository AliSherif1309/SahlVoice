package com.sahl.voice

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import java.util.Locale

class SahlToggleView(context: Context) : View(context), Checkable {
    private var checkedState = false
    private var thumbFraction = 0f
    private var animator: ValueAnimator? = null
    private var listener: ((Boolean) -> Unit)? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val trackRect = RectF()

    init {
        isClickable = true
        isFocusable = true
    }

    fun setOnCheckedChangeListener(onChange: ((Boolean) -> Unit)?) {
        listener = onChange
    }

    fun setCheckedSilently(checked: Boolean) {
        if (checkedState == checked && thumbFraction == (if (checked) 1f else 0f)) return
        checkedState = checked
        animator?.cancel()
        thumbFraction = if (checked) 1f else 0f
        invalidate()
    }

    override fun isChecked(): Boolean = checkedState

    override fun setChecked(checked: Boolean) {
        if (checkedState == checked) return
        checkedState = checked
        val target = if (checked) 1f else 0f
        animator?.cancel()
        if (isAttachedToWindow) {
            animator = ValueAnimator.ofFloat(thumbFraction, target).apply {
                duration = 150L
                addUpdateListener {
                    thumbFraction = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            thumbFraction = target
            invalidate()
        }
        listener?.invoke(checked)
    }

    override fun toggle() {
        isChecked = !checkedState
    }

    override fun performClick(): Boolean {
        toggle()
        return super.performClick()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredW = SahlUi.dp(context, 48)
        val desiredH = SahlUi.dp(context, 28)
        setMeasuredDimension(
            resolveSize(desiredW, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val darkMode = SahlUi.dark(context)
        val stroke = SahlUi.dpF(context, 1).coerceAtLeast(1f)
        val halfStroke = stroke / 2f
        val radius = h / 2f
        trackRect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke)

        trackPaint.color = when {
            checkedState -> SahlUi.EMERALD
            darkMode -> SahlUi.CARD_EMERALD
            else -> 0xFFD2E1DC.toInt()
        }
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)

        borderPaint.strokeWidth = stroke
        borderPaint.color = when {
            checkedState -> SahlUi.GOLD_BRIGHT
            darkMode -> SahlUi.BORDER_EMERALD
            else -> SahlUi.border(context)
        }
        canvas.drawRoundRect(trackRect, radius, radius, borderPaint)

        val inset = SahlUi.dpF(context, 4)
        val thumbRadius = ((h - inset * 2f) / 2f).coerceAtLeast(2f)
        val travel = (w - inset * 2f - thumbRadius * 2f).coerceAtLeast(0f)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val visualFraction = if (rtl) 1f - thumbFraction else thumbFraction
        val cx = inset + thumbRadius + travel * visualFraction
        val cy = h / 2f
        thumbPaint.color = when {
            checkedState -> Color.WHITE
            darkMode -> 0xFF9EB5AD.toInt()
            else -> Color.WHITE
        }
        canvas.drawCircle(cx, cy, thumbRadius, thumbPaint)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = checkedState
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}

object SahlUi {
    const val EMERALD = 0xFF059669.toInt()
    const val EMERALD_BRIGHT = 0xFF10B981.toInt()
    const val DEEP_EMERALD = 0xFF091E18.toInt()
    const val CARD_EMERALD = 0xFF0E2A22.toInt()
    const val BORDER_EMERALD = 0xFF133128.toInt()
    const val GOLD = 0xFFD4A359.toInt()
    const val GOLD_BRIGHT = 0xFFE5BC54.toInt()

    fun localized(context: Context): Context {
        val tag = SecurePrefs(context).language
        val locale = if (tag == "system") android.content.res.Resources.getSystem().configuration.locales[0] else Locale.forLanguageTag(tag)
        val config = Configuration(context.resources.configuration).apply { setLocale(locale); setLayoutDirection(locale) }
        return context.createConfigurationContext(config)
    }

    fun dark(c: Context) = c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    fun surface(c: Context) = Color.parseColor(if (dark(c)) "#0A0F0E" else "#F4F7F6")
    fun card(c: Context) = Color.parseColor(if (dark(c)) "#111917" else "#FFFFFF")
    fun subSurface(c: Context) = Color.parseColor(if (dark(c)) "#182421" else "#EBF2EF")
    fun border(c: Context) = if (dark(c)) 0x16FFFFFF else 0x180F231D
    fun ink(c: Context) = Color.parseColor(if (dark(c)) "#ECFDF5" else "#0F231D")
    fun mutedInk(c: Context) = Color.parseColor(if (dark(c)) "#8CA39B" else "#526B62")

    fun dp(c: Context, n: Int) = (n * c.resources.displayMetrics.density).toInt()
    fun dpF(c: Context, n: Int) = n * c.resources.displayMetrics.density

    fun shape(color: Int, radius: Float = 20f) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

    fun cardShape(c: Context, radiusDp: Int = 18) = GradientDrawable().apply {
        setColor(card(c))
        cornerRadius = dpF(c, radiusDp)
        setStroke(dp(c, 1).coerceAtLeast(1), border(c))
    }

    fun subShape(c: Context, radiusDp: Int = 12) = GradientDrawable().apply {
        setColor(subSurface(c))
        cornerRadius = dpF(c, radiusDp)
        setStroke(dp(c, 1).coerceAtLeast(1), border(c))
    }

    fun pillShape(color: Int, strokeColor: Int? = null, strokeWidthPx: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = 1000f
        if (strokeColor != null && strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
    }

    fun badge(c: Context, label: String, bgColor: Int, textColor: Int, strokeColor: Int? = null) = TextView(c).apply {
        text = label
        textSize = 10.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textColor)
        background = pillShape(bgColor, strokeColor, if (strokeColor != null) dp(c, 1).coerceAtLeast(1) else 0)
        setPaddingRelative(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3))
        gravity = Gravity.CENTER
    }

    fun sectionLabel(c: Context, label: String) = TextView(c).apply {
        text = label.uppercase(Locale.ROOT)
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.08f
        setTextColor(mutedInk(c))
        setPadding(0, dp(c, 4), 0, dp(c, 6))
        textDirection = View.TEXT_DIRECTION_LOCALE
    }

    fun divider(c: Context) = View(c).apply {
        setBackgroundColor(border(c))
        layoutParams = LinearLayout.LayoutParams(-1, dp(c, 1).coerceAtLeast(1)).apply {
            topMargin = dp(c, 6)
            bottomMargin = dp(c, 6)
        }
    }

    fun column(c: Context) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12))
    }

    fun text(c: Context, value: String, size: Float = 15f) = TextView(c).apply {
        text = value
        textSize = size
        setTextColor(ink(c))
        setPadding(0, dp(c, 4), 0, dp(c, 4))
        textDirection = View.TEXT_DIRECTION_LOCALE
    }

    fun button(c: Context, title: String, action: () -> Unit) = Button(c).apply {
        text = title
        isAllCaps = false
        textSize = 14f
        setTextColor(ink(c))
        val rippleColor = if (dark(c)) 0x26FFFFFF else 0x18059669
        background = RippleDrawable(ColorStateList.valueOf(rippleColor), subShape(c, 12), subShape(c, 12))
        backgroundTintList = null
        minHeight = dp(c, 46)
        setPaddingRelative(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8))
        setOnClickListener { action() }
    }

    fun primaryButton(c: Context, title: String, action: () -> Unit) = Button(c).apply {
        text = title
        isAllCaps = false
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        val base = shape(EMERALD, dpF(c, 12))
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), base, base)
        backgroundTintList = null
        minHeight = dp(c, 46)
        setPaddingRelative(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8))
        setOnClickListener { action() }
    }

    fun inputField(
        c: Context,
        hintText: String,
        isPassword: Boolean = false,
        multiline: Boolean = false,
        minLinesCount: Int = 1
    ) = EditText(c).apply {
        hint = hintText
        textSize = 14.5f
        setTextColor(ink(c))
        setHintTextColor(mutedInk(c))
        background = subShape(c, 12)
        val padH = dp(c, 12)
        val padV = dp(c, 12)
        setPaddingRelative(padH, padV, padH, padV)
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        inputType = when {
            isPassword -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            else -> InputType.TYPE_CLASS_TEXT
        }
        if (multiline) {
            minLines = minLinesCount
            gravity = Gravity.TOP or Gravity.START
        } else {
            isSingleLine = true
        }
    }

    fun optionList(
        c: Context,
        labels: List<String>,
        selectedIndex: Int,
        onSelect: (Int) -> Unit
    ): LinearLayout {
        val container = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
        }
        val rows = ArrayList<Pair<LinearLayout, TextView>>(labels.size)
        fun style(active: Int) {
            rows.forEachIndexed { idx, (row, indicator) ->
                val selected = idx == active
                row.background = if (selected) {
                    GradientDrawable().apply {
                        setColor(if (dark(c)) 0xFF132D24.toInt() else 0xFFE3F5EE.toInt())
                        cornerRadius = dpF(c, 12)
                        setStroke(dp(c, 1).coerceAtLeast(1), EMERALD)
                    }
                } else {
                    subShape(c, 12)
                }
                indicator.text = if (selected) "✓" else ""
                indicator.background = if (selected) {
                    pillShape(EMERALD)
                } else {
                    pillShape(Color.TRANSPARENT, mutedInk(c), dp(c, 1).coerceAtLeast(1))
                }
                indicator.setTextColor(Color.WHITE)
            }
        }
        labels.forEachIndexed { index, label ->
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val padH = dp(c, 12)
                val padV = dp(c, 10)
                setPaddingRelative(padH, padV, padH, padV)
                setOnClickListener {
                    style(index)
                    onSelect(index)
                }
            }
            val tv = TextView(c).apply {
                text = label
                textSize = 13.5f
                setTextColor(ink(c))
                textDirection = View.TEXT_DIRECTION_LOCALE
            }
            val indicator = TextView(c).apply {
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            }
            row.addView(tv, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(c, 10) })
            row.addView(indicator, LinearLayout.LayoutParams(dp(c, 22), dp(c, 22)))
            rows.add(row to indicator)
            container.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                if (index < labels.lastIndex) bottomMargin = dp(c, 6)
            })
        }
        style(selectedIndex.coerceIn(0, (labels.size - 1).coerceAtLeast(0)))
        return container
    }

    fun icon(c: Context, drawable: Int, label: Int, action: () -> Unit) = ImageButton(c).apply {
        setImageResource(drawable)
        imageTintList = ColorStateList.valueOf(ink(c))
        contentDescription = c.getString(label)
        background = subShape(c, 12)
        minimumWidth = dp(c, 46)
        minimumHeight = dp(c, 46)
        setPadding(dp(c, 11), dp(c, 11), dp(c, 11), dp(c, 11))
        setOnClickListener { action() }
    }

    fun switchRow(
        c: Context,
        title: String,
        subtitle: String? = null,
        initial: Boolean,
        onToggle: (Boolean) -> Unit
    ): Pair<LinearLayout, SahlToggleView> {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(c, 6), 0, dp(c, 6))
        }
        val labels = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
        }
        labels.addView(TextView(c).apply {
            text = title
            textSize = 14.5f
            setTextColor(ink(c))
            textDirection = View.TEXT_DIRECTION_LOCALE
        })
        if (!subtitle.isNullOrBlank()) {
            labels.addView(TextView(c).apply {
                text = subtitle
                textSize = 12f
                setTextColor(mutedInk(c))
                textDirection = View.TEXT_DIRECTION_LOCALE
            })
        }
        val toggle = SahlToggleView(c).apply {
            contentDescription = title
            setCheckedSilently(initial)
            setOnCheckedChangeListener { checked -> onToggle(checked) }
        }
        row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(c, 12) })
        row.addView(toggle, LinearLayout.LayoutParams(dp(c, 48), dp(c, 28)))
        row.setOnClickListener { toggle.toggle() }
        return row to toggle
    }

    fun segmentedControl(
        c: Context,
        labels: List<String>,
        selectedIndex: Int,
        onSelect: (Int) -> Unit
    ): LinearLayout {
        val container = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            background = subShape(c, 12)
            val pad = dp(c, 4)
            setPadding(pad, pad, pad, pad)
        }
        val buttons = mutableListOf<Button>()
        fun style(active: Int) {
            buttons.forEachIndexed { idx, btn ->
                val selected = idx == active
                btn.isSelected = selected
                btn.setTextColor(if (selected) Color.WHITE else mutedInk(c))
                btn.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                btn.background = if (selected) shape(EMERALD, dpF(c, 9)) else null
            }
        }
        labels.forEachIndexed { index, label ->
            val btn = Button(c).apply {
                text = label
                isAllCaps = false
                textSize = 13f
                backgroundTintList = null
                minHeight = dp(c, 38)
                minimumHeight = dp(c, 38)
                setPadding(dp(c, 6), 0, dp(c, 6), 0)
                setOnClickListener {
                    style(index)
                    onSelect(index)
                }
            }
            buttons.add(btn)
            container.addView(btn, LinearLayout.LayoutParams(0, dp(c, 38), 1f))
        }
        style(selectedIndex.coerceIn(0, (labels.size - 1).coerceAtLeast(0)))
        return container
    }

    fun insets(view: View) {
        val left = view.paddingLeft; val top = view.paddingTop; val right = view.paddingRight; val bottom = view.paddingBottom
        view.setOnApplyWindowInsetsListener { v, i ->
            if (Build.VERSION.SDK_INT >= 30) {
                val edges = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = i.getInsets(WindowInsets.Type.ime())
                v.setPadding(left + edges.left, top + edges.top, right + edges.right, bottom + maxOf(edges.bottom, ime.bottom))
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(left + i.systemWindowInsetLeft, top + i.systemWindowInsetTop, right + i.systemWindowInsetRight, bottom + i.systemWindowInsetBottom)
            }
            i
        }
        view.requestApplyInsets()
    }

    @Suppress("DEPRECATION")
    fun edgeToEdge(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 30) activity.window.setDecorFitsSystemWindows(false)
        else activity.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        activity.window.statusBarColor = Color.TRANSPARENT; activity.window.navigationBarColor = Color.TRANSPARENT
    }

    @Suppress("DEPRECATION")
    fun applySystemBarAppearance(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 30) activity.window.insetsController?.setSystemBarsAppearance(
            if (dark(activity)) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        else if (!dark(activity)) activity.window.decorView.systemUiVisibility = activity.window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    fun error(e: Throwable) = when(e) {
        VoiceError.MissingApiKey -> R.string.missing_key
        VoiceError.Unauthorized -> R.string.unauthorized
        VoiceError.RateLimited -> R.string.rate_limited
        VoiceError.NetworkError -> R.string.network_error
        VoiceError.EmptyTranscript -> R.string.empty_transcript
        is VoiceError.ApiError -> R.string.api_error
        else -> R.string.storage_error
    }
}
