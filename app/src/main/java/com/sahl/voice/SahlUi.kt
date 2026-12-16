package com.sahl.voice

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.*
import java.util.Locale

object SahlUi {
    const val EMERALD = 0xFF059669.toInt()
    const val EMERALD_BRIGHT = 0xFF10B981.toInt()
    const val GOLD = 0xFFD4A359.toInt()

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
        background = subShape(c, 12)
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
        background = shape(EMERALD, dpF(c, 12))
        backgroundTintList = null
        minHeight = dp(c, 46)
        setPaddingRelative(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8))
        setOnClickListener { action() }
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
    ): Pair<LinearLayout, Switch> {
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
        val toggle = Switch(c).apply {
            isChecked = initial
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(EMERALD, if (dark(c)) 0xFF33413D.toInt() else 0xFFB8C9C3.toInt())
            )
            setOnCheckedChangeListener { _, checked -> onToggle(checked) }
        }
        row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(c, 12) })
        row.addView(toggle, LinearLayout.LayoutParams(-2, -2))
        row.setOnClickListener { toggle.isChecked = !toggle.isChecked }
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
                v.setPadding(left + edges.left, top + edges.top, right + edges.right, bottom + edges.bottom)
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
