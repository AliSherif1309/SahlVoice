package com.sahl.voice

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.*
import java.util.Locale

object SahlUi {
    const val EMERALD = 0xFF0D9488.toInt()
    const val GOLD = 0xFFD4A359.toInt()
    fun localized(context: Context): Context {
        val tag = SecurePrefs(context).language
        val locale = if (tag == "system") android.content.res.Resources.getSystem().configuration.locales[0] else Locale.forLanguageTag(tag)
        val config = Configuration(context.resources.configuration).apply { setLocale(locale); setLayoutDirection(locale) }
        return context.createConfigurationContext(config)
    }
    fun dark(c: Context) = c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    fun surface(c: Context) = Color.parseColor(if (dark(c)) "#0E1513" else "#F6FAF8")
    fun ink(c: Context) = Color.parseColor(if (dark(c)) "#F1F8F4" else "#142A23")
    fun dp(c: Context, n: Int) = (n * c.resources.displayMetrics.density).toInt()
    fun shape(color: Int, radius: Float = 20f) = GradientDrawable().apply { setColor(color); cornerRadius = radius }
    fun column(c: Context) = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(c,16),dp(c,12),dp(c,16),dp(c,12)) }
    fun text(c: Context, value: String, size: Float = 16f) = TextView(c).apply {
        text = value; textSize = size; setTextColor(ink(c)); setPadding(0,dp(c,6),0,dp(c,6))
        textDirection = View.TEXT_DIRECTION_LOCALE
    }
    fun button(c: Context, title: String, action: () -> Unit) = Button(c).apply {
        text = title; isAllCaps = false; setTextColor(ink(c)); backgroundTintList = android.content.res.ColorStateList.valueOf(if (dark(c)) 0xFF203C32.toInt() else 0xFFE2F0EA.toInt())
        minHeight = dp(c,48); setOnClickListener { action() }
    }
    fun icon(c: Context, drawable: Int, label: Int, action: () -> Unit) = ImageButton(c).apply {
        setImageResource(drawable); imageTintList = android.content.res.ColorStateList.valueOf(ink(c)); contentDescription = c.getString(label)
        background = shape(if (dark(c)) 0xFF203C32.toInt() else 0xFFE2F0EA.toInt()); minimumWidth = dp(c,48); minimumHeight = dp(c,48)
        setPadding(dp(c,12),dp(c,12),dp(c,12),dp(c,12)); setOnClickListener { action() }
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
