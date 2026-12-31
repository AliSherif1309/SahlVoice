package com.sahl.voice

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal class SahlKeyboardView(context: Context) : View(context) {

    interface Listener {
        fun onCharacter(text: String)
        fun onPunctuation(text: String)
        fun onShiftTap()
        fun onBackspaceTap()
        fun onSwipeDeleteStep(deltaWords: Int)
        fun onSwipeDeleteCommit()
        fun onSwipeDeleteCancel()
        fun onSpaceTap()
        fun onCursorMove(steps: Int)
        fun onEnterTap()
        fun onLanguageSwitch()
        fun onSwitchImePicker() {}
        fun onNumpadToggle()
        fun onEmojiToggle()
        fun onSwipeGesture(normalizedPath: List<SwipePoint>)
        fun onOneHandedChange(mode: OneHandedMode)
    }

    private enum class KeyKind {
        LETTER,
        NUMBER,
        SHIFT,
        BACKSPACE,
        NUMPAD,
        EMOJI,
        LANG,
        SPACE,
        COMMA,
        PUNCT,
        ENTER,
        RAIL_EXPAND,
        RAIL_FLIP
    }

    private data class KeyModel(
        val id: String,
        val baseKey: String,
        val label: String,
        val hint: String?,
        val kind: KeyKind,
        val rect: RectF,
        val variants: List<String> = emptyList(),
        val rowIndex: Int = 0
    )

    var listener: Listener? = null

    private var language: KeyboardLanguage = KeyboardLanguage.AR
    private var shiftState: ShiftState = ShiftState.OFF
    private var enterAction: EnterAction = EnterAction.NEWLINE
    private var fieldContext: InputFieldContext = InputFieldContext.NORMAL
    private var showNumberRow: Boolean = true
    private var arabicIndicDigits: Boolean = false
    private var keyboardHeight: KeyboardHeight = KeyboardHeight.NORMAL
    private var oneHandedMode: OneHandedMode = OneHandedMode.OFF
    private var swipeTypingEnabled: Boolean = true
    private var keyPreviewEnabled: Boolean = true
    private var hapticEnabled: Boolean = true
    private var soundEnabled: Boolean = false
    private var spaceLabel: String = "العربية"

    private val keys = ArrayList<KeyModel>(52)
    private val letterAreaRect = RectF()
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager by lazy { context.getSystemService(AudioManager::class.java) }

    // Touch & multi-touch state
    private val pressedKeys = HashMap<Int, KeyModel>() // pointerId -> key
    private var primaryPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var primaryDownX: Float = 0f
    private var primaryDownY: Float = 0f
    private var primaryKey: KeyModel? = null

    // Swipe / glide state
    private var isSwiping: Boolean = false
    private val swipeScreenPoints = ArrayList<SwipePoint>(64)
    private val swipeNormPoints = ArrayList<SwipePoint>(64)
    private var trailAlpha: Int = 0
    private val swipePath = Path()

    // Spacebar cursor trackpad state
    private var isSpaceTrackpad: Boolean = false
    private var spaceLastX: Float = 0f
    private var spaceAccX: Float = 0f

    // Backspace repeat & swipe-to-delete state
    private var isBackspaceRepeating: Boolean = false
    private var backspaceRepeatCount: Int = 0
    private var isBackspaceSwiping: Boolean = false
    private var backspaceAnchorX: Float = 0f
    private var backspaceAccSteps: Int = 0

    // Hold-and-slide variant picker state
    private var variantPopup: PopupWindow? = null
    private var variantButtons: List<TextView> = emptyList()
    private var activeVariants: List<String> = emptyList()
    private var selectedVariantIndex: Int = 0
    private var variantPopupCenterX: Float = 0f
    private var variantItemWidthPx: Float = 1f

    // Floating key preview bubble
    private var previewPopup: PopupWindow? = null
    private var previewTextView: TextView? = null

    // Paints
    private val keyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val keyShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val keyStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(0.75f).coerceAtLeast(1f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT
    }
    private val boldLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.DEFAULT
    }
    private val spaceTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT
    }
    private val trailOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val trailInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val tempRect = RectF()
    private val iconBounds = Rect()

    // Cached drawables
    private val iconCache = HashMap<Int, Drawable?>()

    private val longPressRunnable = Runnable {
        val key = primaryKey ?: return@Runnable
        if (isSwiping || isSpaceTrackpad || isBackspaceSwiping) return@Runnable
        if (key.kind == KeyKind.BACKSPACE) {
            isBackspaceRepeating = true
            backspaceRepeatCount = 0
            triggerHaptic(light = true)
            listener?.onBackspaceTap()
            handler.postDelayed(backspaceRepeatRunnable, 75L)
            return@Runnable
        }
        if (key.kind == KeyKind.LANG) {
            triggerHaptic(light = false)
            pressedKeys.clear()
            primaryKey = null
            primaryPointerId = MotionEvent.INVALID_POINTER_ID
            invalidate()
            listener?.onSwitchImePicker()
            return@Runnable
        }
        if (key.variants.isNotEmpty()) {
            dismissPreview()
            triggerHaptic(light = false)
            showVariantPopup(key)
        }
    }

    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            if (!isBackspaceRepeating) return
            backspaceRepeatCount++
            listener?.onBackspaceTap()
            val delay = if (backspaceRepeatCount > 10) 40L else 65L
            handler.postDelayed(this, delay)
        }
    }

    private val trailFadeRunnable = object : Runnable {
        override fun run() {
            if (trailAlpha <= 0) {
                swipeScreenPoints.clear()
                invalidate()
                return
            }
            trailAlpha = (trailAlpha - 42).coerceAtLeast(0)
            invalidate()
            if (trailAlpha > 0) {
                handler.postDelayed(this, 16L)
            } else {
                swipeScreenPoints.clear()
            }
        }
    }

    init {
        isClickable = true
        isFocusable = true
        layoutDirection = LAYOUT_DIRECTION_LTR
    }

    fun configure(
        language: KeyboardLanguage,
        shiftState: ShiftState,
        enterAction: EnterAction,
        fieldContext: InputFieldContext,
        showNumberRow: Boolean,
        arabicIndicDigits: Boolean,
        keyboardHeight: KeyboardHeight,
        oneHandedMode: OneHandedMode,
        swipeTypingEnabled: Boolean,
        keyPreviewEnabled: Boolean,
        hapticEnabled: Boolean,
        soundEnabled: Boolean,
        spaceLabel: String
    ) {
        val layoutChanged = this.language != language ||
            this.showNumberRow != showNumberRow ||
            this.arabicIndicDigits != arabicIndicDigits ||
            this.keyboardHeight != keyboardHeight ||
            this.oneHandedMode != oneHandedMode ||
            this.fieldContext != fieldContext

        this.language = language
        this.shiftState = shiftState
        this.enterAction = enterAction
        this.fieldContext = fieldContext
        this.showNumberRow = showNumberRow
        this.arabicIndicDigits = arabicIndicDigits
        this.keyboardHeight = keyboardHeight
        this.oneHandedMode = oneHandedMode
        this.swipeTypingEnabled = swipeTypingEnabled
        this.keyPreviewEnabled = keyPreviewEnabled
        this.hapticEnabled = hapticEnabled
        this.soundEnabled = soundEnabled
        this.spaceLabel = spaceLabel

        if (layoutChanged) {
            dismissPopups()
            requestLayout()
            if (width > 0 && height > 0) {
                computeKeyRects(width, height)
            }
        } else {
            refreshLabelsOnly()
        }
        invalidate()
    }

    fun updateShiftAndContext(shiftState: ShiftState, enterAction: EnterAction, fieldContext: InputFieldContext) {
        val needRelayout = this.fieldContext != fieldContext
        this.shiftState = shiftState
        this.enterAction = enterAction
        this.fieldContext = fieldContext
        if (needRelayout && width > 0 && height > 0) {
            computeKeyRects(width, height)
        } else {
            refreshLabelsOnly()
        }
        invalidate()
    }

    fun dismissPopups() {
        dismissPreview()
        dismissVariantPopup()
        cancelRepeatAndTimers()
        pressedKeys.clear()
        isSwiping = false
        isSpaceTrackpad = false
        isBackspaceSwiping = false
        swipeScreenPoints.clear()
        swipeNormPoints.clear()
        trailAlpha = 0
        invalidate()
    }

    override fun onDetachedFromWindow() {
        dismissPopups()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val scale = keyboardHeight.scale
        val numH = if (showNumberRow) dp(34f * scale) else 0
        val rowH = dp(44f * scale)
        val bottomH = dp(44f * scale)
        val rowGap = dp(5f)
        val padV = dp(4f)
        val totalH = padV * 2 +
            (if (showNumberRow) numH + rowGap else 0) +
            (rowH * 3) + (rowGap * 3) +
            bottomH
        setMeasuredDimension(w, resolveSize(totalH, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            computeKeyRects(w, h)
        }
    }

    private fun refreshLabelsOnly() {
        if (keys.isEmpty()) return
        for (i in keys.indices) {
            val k = keys[i]
            if (k.kind == KeyKind.LETTER) {
                val newLabel = KeyboardLayouts.applyShift(k.baseKey, language, shiftState)
                if (newLabel != k.label) {
                    keys[i] = k.copy(label = newLabel)
                }
            }
        }
    }

    private fun computeKeyRects(totalW: Int, totalH: Int) {
        keys.clear()
        val padH = dpF(2.5f)
        val padV = dpF(4f)
        val keyGap = dpF(4f)
        val rowGap = dpF(6f)
        val railW = if (oneHandedMode == OneHandedMode.OFF) 0f else dpF(48f)

        val kbLeft = padH + if (oneHandedMode == OneHandedMode.RIGHT) railW else 0f
        val kbRight = totalW - padH - if (oneHandedMode == OneHandedMode.LEFT) railW else 0f
        val kbW = (kbRight - kbLeft).coerceAtLeast(100f)

        val scale = keyboardHeight.scale
        val numWeight = if (showNumberRow) 0.78f else 0f
        val totalWeight = numWeight + 4f // 3 letter rows + 1 bottom row
        val numRowCount = (if (showNumberRow) 1 else 0) + 4
        val availH = (totalH - padV * 2f - rowGap * (numRowCount - 1)).coerceAtLeast(120f)
        val unitH = availH / totalWeight

        var y = padV

        // Optional Number Row
        if (showNumberRow) {
            val numH = unitH * numWeight
            val digits = KeyboardLayouts.numberRow(language, arabicIndicDigits)
            val keyW = (kbW - keyGap * (digits.size - 1)) / digits.size.toFloat()
            digits.forEachIndexed { idx, d ->
                val x = kbLeft + idx * (keyW + keyGap)
                keys.add(
                    KeyModel(
                        id = "num_$idx",
                        baseKey = d,
                        label = d,
                        hint = null,
                        kind = KeyKind.NUMBER,
                        rect = RectF(x, y, x + keyW, y + numH),
                        rowIndex = 0
                    )
                )
            }
            y += numH + rowGap
        }

        // Letter rows (3 rows)
        val letterTop = y
        val layoutRows = KeyboardLayouts.rows(language)
        layoutRows.forEachIndexed { rIdx, rowKeys ->
            val rowH = unitH
            var rowLeft = kbLeft
            var rowRight = kbRight
            if (language == KeyboardLanguage.EN && rIdx == 1) {
                val inset = kbW * 0.048f
                rowLeft += inset
                rowRight -= inset
            }
            val rowW = (rowRight - rowLeft).coerceAtLeast(60f)

            if (rIdx == 2) {
                val hasShift = language == KeyboardLanguage.EN
                val shiftWeight = if (hasShift) 1.48f else 0f
                val delWeight = if (language == KeyboardLanguage.EN) 1.48f else 1.32f
                val itemCount = rowKeys.size + (if (hasShift) 1 else 0) + 1
                val sumWeights = rowKeys.size.toFloat() + shiftWeight + delWeight
                val usableW = rowW - keyGap * (itemCount - 1)
                var x = rowLeft

                if (hasShift) {
                    val sw = usableW * (shiftWeight / sumWeights)
                    keys.add(
                        KeyModel(
                            id = "shift",
                            baseKey = "",
                            label = "",
                            hint = null,
                            kind = KeyKind.SHIFT,
                            rect = RectF(x, y, x + sw, y + rowH),
                            rowIndex = rIdx + 1
                        )
                    )
                    x += sw + keyGap
                }

                val lw = usableW * (1f / sumWeights)
                rowKeys.forEachIndexed { cIdx, base ->
                    val label = KeyboardLayouts.applyShift(base, language, shiftState)
                    val hint = KeyboardLayouts.primaryHintFor(base, language, showNumberRow)
                    keys.add(
                        KeyModel(
                            id = "r${rIdx}_c$cIdx",
                            baseKey = base,
                            label = label,
                            hint = hint,
                            kind = KeyKind.LETTER,
                            rect = RectF(x, y, x + lw, y + rowH),
                            variants = KeyboardLayouts.variantsFor(base),
                            rowIndex = rIdx + 1
                        )
                    )
                    x += lw + keyGap
                }

                val dw = usableW * (delWeight / sumWeights)
                keys.add(
                    KeyModel(
                        id = "backspace",
                        baseKey = "",
                        label = "",
                        hint = null,
                        kind = KeyKind.BACKSPACE,
                        rect = RectF(x, y, rowRight, y + rowH),
                        rowIndex = rIdx + 1
                    )
                )
            } else {
                val kw = (rowW - keyGap * (rowKeys.size - 1)) / rowKeys.size.toFloat()
                rowKeys.forEachIndexed { cIdx, base ->
                    val x = rowLeft + cIdx * (kw + keyGap)
                    val label = KeyboardLayouts.applyShift(base, language, shiftState)
                    val hint = KeyboardLayouts.primaryHintFor(base, language, showNumberRow)
                    keys.add(
                        KeyModel(
                            id = "r${rIdx}_c$cIdx",
                            baseKey = base,
                            label = label,
                            hint = hint,
                            kind = KeyKind.LETTER,
                            rect = RectF(x, y, x + kw, y + rowH),
                            variants = KeyboardLayouts.variantsFor(base),
                            rowIndex = rIdx + 1
                        )
                    )
                }
            }
            y += rowH + rowGap
        }
        letterAreaRect.set(kbLeft, letterTop, kbRight, y - rowGap)

        // Bottom Row: [123] [Emoji] [EN/ع] [   Space   ] [Comma] [Punct/@//] [Enter]
        val bottomH = unitH
        val bottomGap = dpF(4f)
        val bWeights = floatArrayOf(1.18f, 0.92f, 0.96f, 3.35f, 0.88f, 0.96f, 1.38f)
        val bSum = bWeights.sum()
        val bUsable = kbW - bottomGap * (bWeights.size - 1)
        var bx = kbLeft

        fun nextRect(weight: Float): RectF {
            val w = bUsable * (weight / bSum)
            val r = RectF(bx, y, bx + w, y + bottomH)
            bx += w + bottomGap
            return r
        }

        keys.add(
            KeyModel(
                id = "numpad",
                baseKey = "123",
                label = if (language == KeyboardLanguage.AR && arabicIndicDigits) "١٢٣" else "123",
                hint = null,
                kind = KeyKind.NUMPAD,
                rect = nextRect(bWeights[0]),
                rowIndex = 4
            )
        )
        keys.add(
            KeyModel(
                id = "emoji",
                baseKey = "",
                label = "",
                hint = null,
                kind = KeyKind.EMOJI,
                rect = nextRect(bWeights[1]),
                rowIndex = 4
            )
        )
        keys.add(
            KeyModel(
                id = "lang",
                baseKey = "",
                label = if (language == KeyboardLanguage.AR) "EN" else "ع",
                hint = null,
                kind = KeyKind.LANG,
                rect = nextRect(bWeights[2]),
                rowIndex = 4
            )
        )
        keys.add(
            KeyModel(
                id = "space",
                baseKey = " ",
                label = spaceLabel,
                hint = null,
                kind = KeyKind.SPACE,
                rect = nextRect(bWeights[3]),
                rowIndex = 4
            )
        )
        val commaKey = if (language == KeyboardLanguage.AR) "،" else ","
        val commaVariants = if (language == KeyboardLanguage.AR) {
            listOf("،", ",", "؟", "!", ":", "؛")
        } else {
            listOf(",", "،", ";", ":", "?", "!")
        }
        keys.add(
            KeyModel(
                id = "comma",
                baseKey = commaKey,
                label = commaKey,
                hint = null,
                kind = KeyKind.COMMA,
                rect = nextRect(bWeights[4]),
                variants = commaVariants,
                rowIndex = 4
            )
        )
        val quickKey = when (fieldContext) {
            InputFieldContext.EMAIL -> "@"
            InputFieldContext.URI -> "/"
            else -> "."
        }
        val quickVariants = when {
            fieldContext == InputFieldContext.EMAIL || fieldContext == InputFieldContext.URI ->
                KeyboardLayouts.variantsFor(quickKey)
            language == KeyboardLanguage.AR ->
                listOf("؟", "!", "،", ":", "؛", "…", "?")
            else -> KeyboardLayouts.variantsFor(".")
        }
        val quickHint = when {
            fieldContext == InputFieldContext.EMAIL || fieldContext == InputFieldContext.URI ->
                quickVariants.firstOrNull()
            language == KeyboardLanguage.AR -> "؟"
            else -> null
        }
        keys.add(
            KeyModel(
                id = "punct",
                baseKey = quickKey,
                label = quickKey,
                hint = quickHint,
                kind = KeyKind.PUNCT,
                rect = nextRect(bWeights[5]),
                variants = quickVariants,
                rowIndex = 4
            )
        )
        keys.add(
            KeyModel(
                id = "enter",
                baseKey = "\n",
                label = "",
                hint = null,
                kind = KeyKind.ENTER,
                rect = RectF(bx, y, kbRight, y + bottomH),
                rowIndex = 4
            )
        )

        // One-Handed Side Rail Buttons
        if (oneHandedMode != OneHandedMode.OFF) {
            val railLeft = if (oneHandedMode == OneHandedMode.RIGHT) padH else kbRight + dpF(4f)
            val railRight = if (oneHandedMode == OneHandedMode.RIGHT) kbLeft - dpF(4f) else totalW - padH
            val btnH = dpF(42f)
            val midY = totalH * 0.5f
            keys.add(
                KeyModel(
                    id = "rail_expand",
                    baseKey = "",
                    label = "⤢",
                    hint = null,
                    kind = KeyKind.RAIL_EXPAND,
                    rect = RectF(railLeft, midY - btnH - dpF(6f), railRight, midY - dpF(6f)),
                    rowIndex = 0
                )
            )
            keys.add(
                KeyModel(
                    id = "rail_flip",
                    baseKey = "",
                    label = if (oneHandedMode == OneHandedMode.LEFT) "→" else "←",
                    hint = null,
                    kind = KeyKind.RAIL_FLIP,
                    rect = RectF(railLeft, midY + dpF(6f), railRight, midY + btnH + dpF(6f)),
                    rowIndex = 0
                )
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val dark = SahlUi.dark(context)
        val radius = dpF(6.5f)
        val shadowOffset = dpF(1.2f)
        val pressedSet = pressedKeys.values.toHashSet()

        val letterFill = if (dark) 0xFF1A2522.toInt() else 0xFFFFFFFF.toInt()
        val letterShadow = if (dark) 0xFF050908.toInt() else 0xFFBAC8C2.toInt()
        val letterBorder = if (dark) 0x16FFFFFF else 0x14000000
        val funcFill = if (dark) 0xFF121B18.toInt() else 0xFFD3DDD9.toInt()
        val pressedFill = if (dark) 0xFF244037.toInt() else 0xFFCDE7DD.toInt()
        val pressedBorder = SahlUi.EMERALD_BRIGHT
        val inkColor = if (dark) 0xFFF2F7F5.toInt() else 0xFF10241E.toInt()
        val hintColor = if (dark) 0xFF7E9A90.toInt() else 0xFF668077.toInt()

        for (key in keys) {
            val isPressed = key in pressedSet && !isSwiping
            val r = key.rect

            // Subtle 3D bottom lip shadow
            if (!isPressed) {
                tempRect.set(r.left, r.top + shadowOffset, r.right, r.bottom + shadowOffset)
                keyShadowPaint.color = letterShadow
                canvas.drawRoundRect(tempRect, radius, radius, keyShadowPaint)
            }

            // Key body fill & border
            var fillColor = when (key.kind) {
                KeyKind.LETTER, KeyKind.NUMBER -> letterFill
                KeyKind.ENTER -> SahlUi.EMERALD
                KeyKind.SHIFT -> when (shiftState) {
                    ShiftState.CAPS_LOCK -> SahlUi.GOLD_BRIGHT
                    ShiftState.ONCE -> SahlUi.EMERALD
                    ShiftState.OFF -> funcFill
                }
                KeyKind.SPACE -> if (isSpaceTrackpad) pressedFill else letterFill
                KeyKind.BACKSPACE -> if (isBackspaceSwiping) 0xFF8C2D2D.toInt() else funcFill
                else -> funcFill
            }
            var strokeColor = when (key.kind) {
                KeyKind.ENTER -> if (dark) 0xFF147D5B.toInt() else SahlUi.EMERALD
                KeyKind.SHIFT -> if (shiftState == ShiftState.CAPS_LOCK) SahlUi.GOLD_BRIGHT else letterBorder
                KeyKind.SPACE -> if (isSpaceTrackpad) SahlUi.GOLD_BRIGHT else letterBorder
                else -> letterBorder
            }
            if (isPressed && key.kind != KeyKind.ENTER) {
                fillColor = pressedFill
                strokeColor = pressedBorder
            } else if (isPressed && key.kind == KeyKind.ENTER) {
                fillColor = 0xFF047857.toInt()
            }

            keyFillPaint.color = fillColor
            canvas.drawRoundRect(r, radius, radius, keyFillPaint)
            keyStrokePaint.color = strokeColor
            canvas.drawRoundRect(r, radius, radius, keyStrokePaint)

            // Draw content (icon or label)
            when (key.kind) {
                KeyKind.SHIFT -> {
                    val tint = when (shiftState) {
                        ShiftState.CAPS_LOCK -> SahlUi.DEEP_EMERALD
                        ShiftState.ONCE -> Color.WHITE
                        ShiftState.OFF -> inkColor
                    }
                    drawCenteredIcon(canvas, R.drawable.ic_shift, r, tint, dp(20f))
                    if (shiftState == ShiftState.CAPS_LOCK) {
                        // Small underline indicator for Caps Lock
                        keyFillPaint.color = SahlUi.DEEP_EMERALD
                        val barW = dpF(14f)
                        val barH = dpF(2.2f)
                        canvas.drawRoundRect(
                            r.centerX() - barW / 2f,
                            r.bottom - dpF(6f),
                            r.centerX() + barW / 2f,
                            r.bottom - dpF(6f) + barH,
                            barH,
                            barH,
                            keyFillPaint
                        )
                    }
                }
                KeyKind.BACKSPACE -> {
                    val tint = if (isBackspaceSwiping) Color.WHITE else inkColor
                    drawCenteredIcon(canvas, R.drawable.ic_backspace, r, tint, dp(20f))
                }
                KeyKind.EMOJI -> {
                    drawCenteredIcon(canvas, R.drawable.ic_emoji, r, inkColor, dp(20f))
                }
                KeyKind.ENTER -> {
                    val iconRes = when (enterAction) {
                        EnterAction.SEND, EnterAction.NEXT, EnterAction.GO -> R.drawable.ic_send
                        EnterAction.SEARCH -> R.drawable.ic_search
                        EnterAction.DONE -> R.drawable.ic_check
                        EnterAction.NEWLINE -> R.drawable.ic_newline
                    }
                    drawCenteredIcon(canvas, iconRes, r, Color.WHITE, dp(20f))
                }
                KeyKind.SPACE -> {
                    spaceTextPaint.color = if (isSpaceTrackpad) {
                        if (dark) SahlUi.GOLD_BRIGHT else SahlUi.EMERALD
                    } else {
                        SahlUi.mutedInk(context)
                    }
                    spaceTextPaint.textSize = spF(12f)
                    val display = if (isSpaceTrackpad) "◀   •   ▶" else spaceLabel
                    val baseY = r.centerY() - (spaceTextPaint.descent() + spaceTextPaint.ascent()) / 2f
                    canvas.drawText(display, r.centerX(), baseY, spaceTextPaint)
                }
                else -> {
                    val activePaint = if (key.kind == KeyKind.NUMPAD || key.kind == KeyKind.LANG) {
                        boldLabelPaint
                    } else {
                        labelPaint
                    }
                    activePaint.color = when (key.kind) {
                        KeyKind.LANG -> if (dark) SahlUi.EMERALD_BRIGHT else SahlUi.EMERALD
                        KeyKind.RAIL_EXPAND, KeyKind.RAIL_FLIP -> if (dark) SahlUi.EMERALD_BRIGHT else SahlUi.EMERALD
                        else -> inkColor
                    }
                    activePaint.textSize = when (key.kind) {
                        KeyKind.NUMBER -> spF(15.5f)
                        KeyKind.NUMPAD -> spF(12.5f)
                        KeyKind.LANG -> spF(13f)
                        KeyKind.COMMA, KeyKind.PUNCT -> spF(19f)
                        KeyKind.RAIL_EXPAND, KeyKind.RAIL_FLIP -> spF(18f)
                        else -> if (language == KeyboardLanguage.AR) spF(20.5f) else spF(20f)
                    }
                    val baseY = r.centerY() - (activePaint.descent() + activePaint.ascent()) / 2f
                    canvas.drawText(key.label, r.centerX(), baseY, activePaint)

                    // Subtle top-right corner hint for long-press variants
                    val hint = key.hint
                    if (!hint.isNullOrEmpty() && r.width() >= dpF(24f)) {
                        hintPaint.color = hintColor
                        hintPaint.textSize = spF(9.5f)
                        canvas.drawText(hint, r.right - dpF(3.5f), r.top + dpF(10.5f), hintPaint)
                    }
                }
            }
        }

        // Draw smooth glowing Gold-Emerald swipe/glide trail
        if (swipeScreenPoints.size >= 2 && trailAlpha > 0) {
            drawSwipeTrail(canvas)
        }
    }

    private fun drawSwipeTrail(canvas: Canvas) {
        val pts = swipeScreenPoints
        val count = pts.size
        if (count < 2) return
        val maxTail = min(count, 28)
        val startIdx = count - maxTail

        trailOuterPaint.color = SahlUi.EMERALD_BRIGHT
        trailInnerPaint.color = SahlUi.GOLD_BRIGHT

        for (i in (startIdx + 1) until count) {
            val frac = (i - startIdx).toFloat() / maxTail.toFloat()
            val alphaOuter = (trailAlpha * frac * 0.42f).toInt().coerceIn(0, 255)
            val alphaInner = (trailAlpha * frac * 0.92f).toInt().coerceIn(0, 255)
            val strokeW = dpF(2.5f + 6.5f * frac)

            trailOuterPaint.alpha = alphaOuter
            trailOuterPaint.strokeWidth = strokeW * 1.8f
            canvas.drawLine(pts[i - 1].x, pts[i - 1].y, pts[i].x, pts[i].y, trailOuterPaint)

            trailInnerPaint.alpha = alphaInner
            trailInnerPaint.strokeWidth = strokeW
            canvas.drawLine(pts[i - 1].x, pts[i - 1].y, pts[i].x, pts[i].y, trailInnerPaint)
        }
    }

    private fun drawCenteredIcon(canvas: Canvas, resId: Int, rect: RectF, tint: Int, sizePx: Int) {
        val drawable = iconCache.getOrPut(resId) {
            runCatching { context.getDrawable(resId)?.mutate() }.getOrNull()
        } ?: return
        val half = sizePx / 2
        val cx = rect.centerX().toInt()
        val cy = rect.centerY().toInt()
        iconBounds.set(cx - half, cy - half, cx + half, cy + half)
        drawable.bounds = iconBounds
        drawable.setTint(tint)
        drawable.draw(canvas)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val index = event.actionIndex
        val pointerId = event.getPointerId(index)

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                handlePointerDown(pointerId, event.getX(index), event.getY(index), isSecondary = false)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Multi-touch rollover: commit existing non-swiping letter key immediately so fast two-thumb typing never drops a letter!
                if (!isSwiping && !isSpaceTrackpad && !isBackspaceSwiping && variantPopup == null) {
                    val prevKey = primaryKey
                    if (prevKey != null && (prevKey.kind == KeyKind.LETTER || prevKey.kind == KeyKind.NUMBER || prevKey.kind == KeyKind.COMMA || prevKey.kind == KeyKind.PUNCT)) {
                        cancelRepeatAndTimers()
                        dismissPreview()
                        pressedKeys.remove(primaryPointerId)
                        commitKey(prevKey)
                    }
                    handlePointerDown(pointerId, event.getX(index), event.getY(index), isSecondary = true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val pIdx = event.findPointerIndex(primaryPointerId)
                if (pIdx >= 0) {
                    val loc = IntArray(2)
                    getLocationOnScreen(loc)
                    val screenX = loc[0] + event.getX(pIdx)
                    handlePrimaryMove(event.getX(pIdx), event.getY(pIdx), screenX)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId == primaryPointerId) {
                    handlePrimaryUp()
                } else {
                    pressedKeys.remove(pointerId)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (pointerId == primaryPointerId || primaryKey != null) {
                    handlePrimaryUp()
                } else {
                    pressedKeys.clear()
                    dismissPreview()
                    invalidate()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (isBackspaceSwiping) {
                    listener?.onSwipeDeleteCancel()
                }
                dismissPopups()
            }
        }
        return true
    }

    private fun handlePointerDown(pointerId: Int, x: Float, y: Float, isSecondary: Boolean) {
        val hit = findKeyAt(x, y) ?: return
        handler.removeCallbacks(trailFadeRunnable)
        cancelRepeatAndTimers()
        dismissVariantPopup()

        primaryPointerId = pointerId
        primaryDownX = x
        primaryDownY = y
        primaryKey = hit
        pressedKeys[pointerId] = hit

        isSwiping = false
        isSpaceTrackpad = false
        isBackspaceSwiping = false
        backspaceAccSteps = 0
        swipeScreenPoints.clear()
        swipeNormPoints.clear()

        if (hit.kind == KeyKind.SPACE) {
            spaceLastX = x
            spaceAccX = 0f
        } else if (hit.kind == KeyKind.BACKSPACE) {
            backspaceAnchorX = x
            handler.postDelayed(longPressRunnable, 380L)
        } else if (hit.kind == KeyKind.LANG) {
            handler.postDelayed(longPressRunnable, 420L)
        } else if (hit.kind == KeyKind.LETTER || hit.kind == KeyKind.NUMBER || hit.kind == KeyKind.COMMA || hit.kind == KeyKind.PUNCT) {
            if (keyPreviewEnabled && !isSecondary) {
                showPreview(hit)
            }
            if (hit.variants.isNotEmpty()) {
                handler.postDelayed(longPressRunnable, LONG_PRESS_DELAY_MS)
            }
            if (hit.kind == KeyKind.LETTER && swipeTypingEnabled) {
                recordSwipePoint(x, y)
            }
        }

        // Light tactile feedback on key press for instant responsiveness
        if (hit.kind == KeyKind.LETTER || hit.kind == KeyKind.NUMBER || hit.kind == KeyKind.SPACE || hit.kind == KeyKind.ENTER || hit.kind == KeyKind.COMMA || hit.kind == KeyKind.PUNCT) {
            triggerHaptic(light = true)
            playKeySound(hit.kind)
        }
        invalidate()
    }

    private fun handlePrimaryMove(x: Float, y: Float, rawX: Float) {
        val key = primaryKey ?: return

        // 1. Hold-and-slide variant selection
        if (variantPopup != null && activeVariants.isNotEmpty()) {
            val leftEdge = variantPopupCenterX - (activeVariants.size * variantItemWidthPx) / 2f
            val newIdx = ((rawX - leftEdge) / variantItemWidthPx).toInt().coerceIn(0, activeVariants.lastIndex)
            if (newIdx != selectedVariantIndex) {
                selectedVariantIndex = newIdx
                triggerHaptic(light = true)
                refreshVariantPopupHighlight()
            }
            return
        }

        // 2. Spacebar horizontal cursor trackpad
        if (key.kind == KeyKind.SPACE) {
            val totalDx = abs(x - primaryDownX)
            if (!isSpaceTrackpad && totalDx > dpF(14f)) {
                isSpaceTrackpad = true
                spaceLastX = x
                spaceAccX = 0f
                triggerHaptic(light = true)
                invalidate()
            }
            if (isSpaceTrackpad) {
                val dx = x - spaceLastX
                spaceLastX = x
                spaceAccX += dx
                val stepPx = dpF(15f).coerceAtLeast(10f)
                val (steps, rem) = KeyboardLayouts.computeCursorDelta(spaceAccX, stepPx)
                if (steps != 0) {
                    spaceAccX = rem
                    triggerHaptic(light = true)
                    listener?.onCursorMove(steps)
                }
            }
            return
        }

        // 3. Backspace swipe-left to progressively select & delete whole words
        if (key.kind == KeyKind.BACKSPACE) {
            val dragLeft = backspaceAnchorX - x
            if (!isBackspaceSwiping && dragLeft > dpF(26f)) {
                isBackspaceSwiping = true
                cancelRepeatAndTimers()
                backspaceAccSteps = 1
                triggerHaptic(light = false)
                listener?.onSwipeDeleteStep(+1)
                invalidate()
            } else if (isBackspaceSwiping) {
                val stepPx = dpF(28f).coerceAtLeast(16f)
                val desiredSteps = max(0, ((dragLeft - dpF(26f)) / stepPx).toInt() + 1)
                val delta = desiredSteps - backspaceAccSteps
                if (delta != 0) {
                    backspaceAccSteps = desiredSteps
                    triggerHaptic(light = true)
                    listener?.onSwipeDeleteStep(delta)
                }
            }
            return
        }

        // 4. Glide / Swipe typing when dragging across letter keys
        if (key.kind == KeyKind.LETTER && swipeTypingEnabled) {
            val distFromDown = hypot((x - primaryDownX).toDouble(), (y - primaryDownY).toDouble()).toFloat()
            val hovered = findKeyAt(x, y)
            if (!isSwiping && distFromDown > dpF(28f) && hovered != null && hovered.kind == KeyKind.LETTER && hovered.id != key.id) {
                isSwiping = true
                cancelRepeatAndTimers()
                dismissPreview()
                trailAlpha = 255
            }
            if (isSwiping) {
                recordSwipePoint(x, y)
                invalidate()
                return
            }
        }

        // 5. Normal tap drift: if finger drifts gently onto an adjacent key before lifting (without swiping), update highlight & preview
        if (!isSwiping && (key.kind == KeyKind.LETTER || key.kind == KeyKind.NUMBER)) {
            val hovered = findKeyAt(x, y)
            if (hovered != null && hovered.id != key.id && (hovered.kind == KeyKind.LETTER || hovered.kind == KeyKind.NUMBER)) {
                val dist = hypot((x - primaryDownX).toDouble(), (y - primaryDownY).toDouble()).toFloat()
                if (!swipeTypingEnabled || dist < dpF(20f)) {
                    primaryKey = hovered
                    pressedKeys[primaryPointerId] = hovered
                    handler.removeCallbacks(longPressRunnable)
                    if (hovered.variants.isNotEmpty()) {
                        handler.postDelayed(longPressRunnable, LONG_PRESS_DELAY_MS)
                    }
                    if (keyPreviewEnabled) showPreview(hovered)
                    invalidate()
                }
            }
        }
    }

    private fun handlePrimaryUp() {
        cancelRepeatAndTimers()
        dismissPreview()

        // 1. Commit hold-and-slide variant
        if (variantPopup != null && activeVariants.isNotEmpty()) {
            val chosen = activeVariants.getOrNull(selectedVariantIndex)
            dismissVariantPopup()
            pressedKeys.clear()
            primaryKey = null
            primaryPointerId = MotionEvent.INVALID_POINTER_ID
            invalidate()
            if (!chosen.isNullOrEmpty()) {
                listener?.onCharacter(chosen)
            }
            return
        }

        // 2. Finish glide / swipe gesture
        if (isSwiping) {
            val pathCopy = swipeNormPoints.toList()
            isSwiping = false
            pressedKeys.clear()
            primaryKey = null
            primaryPointerId = MotionEvent.INVALID_POINTER_ID
            handler.postDelayed(trailFadeRunnable, 16L)
            if (pathCopy.size >= 2) {
                listener?.onSwipeGesture(pathCopy)
            }
            invalidate()
            return
        }

        // 3. Finish Spacebar trackpad
        if (isSpaceTrackpad) {
            isSpaceTrackpad = false
            pressedKeys.clear()
            primaryKey = null
            primaryPointerId = MotionEvent.INVALID_POINTER_ID
            invalidate()
            return
        }

        // 4. Finish Backspace swipe-delete
        if (isBackspaceSwiping) {
            val hadSelection = backspaceAccSteps > 0
            isBackspaceSwiping = false
            backspaceAccSteps = 0
            pressedKeys.clear()
            primaryKey = null
            primaryPointerId = MotionEvent.INVALID_POINTER_ID
            invalidate()
            if (hadSelection) {
                listener?.onSwipeDeleteCommit()
            } else {
                listener?.onSwipeDeleteCancel()
            }
            return
        }

        // 5. Finish Backspace repeat (already fired on repeat)
        val wasRepeating = isBackspaceRepeating
        isBackspaceRepeating = false

        val key = primaryKey
        pressedKeys.clear()
        primaryKey = null
        primaryPointerId = MotionEvent.INVALID_POINTER_ID
        invalidate()

        if (key != null && !wasRepeating) {
            commitKey(key)
        }
    }

    private fun commitKey(key: KeyModel) {
        when (key.kind) {
            KeyKind.LETTER, KeyKind.NUMBER -> listener?.onCharacter(key.label)
            KeyKind.COMMA, KeyKind.PUNCT -> listener?.onPunctuation(key.label)
            KeyKind.SHIFT -> {
                triggerHaptic(light = true)
                listener?.onShiftTap()
            }
            KeyKind.BACKSPACE -> {
                triggerHaptic(light = true)
                playKeySound(KeyKind.BACKSPACE)
                listener?.onBackspaceTap()
            }
            KeyKind.SPACE -> listener?.onSpaceTap()
            KeyKind.ENTER -> listener?.onEnterTap()
            KeyKind.LANG -> {
                triggerHaptic(light = true)
                listener?.onLanguageSwitch()
            }
            KeyKind.NUMPAD -> {
                triggerHaptic(light = true)
                listener?.onNumpadToggle()
            }
            KeyKind.EMOJI -> {
                triggerHaptic(light = true)
                listener?.onEmojiToggle()
            }
            KeyKind.RAIL_EXPAND -> {
                triggerHaptic(light = true)
                listener?.onOneHandedChange(OneHandedMode.OFF)
            }
            KeyKind.RAIL_FLIP -> {
                triggerHaptic(light = true)
                val flipped = if (oneHandedMode == OneHandedMode.LEFT) OneHandedMode.RIGHT else OneHandedMode.LEFT
                listener?.onOneHandedChange(flipped)
            }
        }
    }

    private fun recordSwipePoint(x: Float, y: Float) {
        val last = swipeScreenPoints.lastOrNull()
        if (last != null && hypot((x - last.x).toDouble(), (y - last.y).toDouble()) < dpF(4f)) {
            return
        }
        swipeScreenPoints.add(SwipePoint(x, y))
        val w = letterAreaRect.width().coerceAtLeast(1f)
        val h = letterAreaRect.height().coerceAtLeast(1f)
        val nx = ((x - letterAreaRect.left) / w).coerceIn(0f, 1f)
        val ny = ((y - letterAreaRect.top) / h).coerceIn(0f, 1f)
        swipeNormPoints.add(SwipePoint(nx, ny))
    }

    private fun findKeyAt(x: Float, y: Float): KeyModel? {
        for (k in keys) {
            if (k.rect.contains(x, y)) return k
        }
        // Nearest-key magnetism so inter-key gaps are never dead zones
        val maxSnap = dpF(16f)
        var best: KeyModel? = null
        var bestDist = Float.MAX_VALUE
        for (k in keys) {
            val cx = x.coerceIn(k.rect.left, k.rect.right)
            val cy = y.coerceIn(k.rect.top, k.rect.bottom)
            val d = hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
            if (d <= maxSnap && d < bestDist) {
                bestDist = d
                best = k
            }
        }
        return best
    }

    private fun showPreview(key: KeyModel) {
        if (windowToken == null) return
        val dark = SahlUi.dark(context)
        val tv = previewTextView ?: TextView(context).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = 24f
            previewTextView = this
        }
        tv.text = key.label
        tv.setTextColor(if (dark) SahlUi.GOLD_BRIGHT else SahlUi.DEEP_EMERALD)
        tv.background = GradientDrawable().apply {
            setColor(if (dark) 0xFF173A30.toInt() else Color.WHITE)
            cornerRadius = dpF(12f)
            setStroke(dp(1.5f).coerceAtLeast(1), if (dark) SahlUi.GOLD_BRIGHT else SahlUi.EMERALD)
        }

        val popW = max(key.rect.width().toInt() + dp(16f), dp(48f))
        val popH = dp(54f)
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val popX = (loc[0] + key.rect.centerX() - popW / 2f).toInt()
            .coerceIn(dp(4f), (resources.displayMetrics.widthPixels - popW - dp(4f)).coerceAtLeast(dp(4f)))
        val popY = (loc[1] + key.rect.top - popH - dp(10f)).toInt()

        val popup = previewPopup
        runCatching {
            if (popup != null && popup.isShowing) {
                popup.update(popX, popY, popW, popH)
            } else {
                previewPopup?.dismiss()
                previewPopup = PopupWindow(tv, popW, popH, false).apply {
                    isTouchable = false
                    isClippingEnabled = false
                    elevation = dpF(10f)
                    showAtLocation(this@SahlKeyboardView, Gravity.NO_GRAVITY, popX, popY)
                }
            }
        }
    }

    private fun dismissPreview() {
        runCatching { previewPopup?.dismiss() }
    }

    private fun showVariantPopup(key: KeyModel) {
        if (windowToken == null || key.variants.isEmpty()) return
        dismissVariantPopup()
        val dark = SahlUi.dark(context)
        activeVariants = key.variants
        selectedVariantIndex = 0

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(if (dark) 0xFF0E2A22.toInt() else Color.WHITE)
                cornerRadius = dpF(12f)
                setStroke(dp(1.5f).coerceAtLeast(1), SahlUi.GOLD_BRIGHT)
            }
            val p = dp(4f)
            setPadding(p, p, p, p)
        }

        val itemW = if (key.variants.any { it.length > 2 }) dp(56f) else dp(40f)
        val itemH = dp(42f)
        variantItemWidthPx = itemW.toFloat()

        val buttons = ArrayList<TextView>(key.variants.size)
        key.variants.forEachIndexed { idx, variant ->
            val tv = TextView(context).apply {
                text = variant
                gravity = Gravity.CENTER
                textSize = if (variant.length > 2) 13.5f else 18f
                typeface = Typeface.DEFAULT_BOLD
            }
            buttons.add(tv)
            row.addView(tv, LinearLayout.LayoutParams(itemW, itemH).apply {
                if (idx < key.variants.lastIndex) marginEnd = dp(3f)
            })
        }
        variantButtons = buttons
        refreshVariantPopupHighlight()

        row.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        val popW = row.measuredWidth
        val popH = row.measuredHeight
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val screenW = resources.displayMetrics.widthPixels
        val popX = (loc[0] + key.rect.centerX() - popW / 2f).toInt()
            .coerceIn(dp(6f), (screenW - popW - dp(6f)).coerceAtLeast(dp(6f)))
        val popY = (loc[1] + key.rect.top - popH - dp(8f)).toInt()
        variantPopupCenterX = popX + popW / 2f

        runCatching {
            variantPopup = PopupWindow(row, popW, popH, false).apply {
                isTouchable = false
                isClippingEnabled = false
                elevation = dpF(12f)
                showAtLocation(this@SahlKeyboardView, Gravity.NO_GRAVITY, popX, popY)
            }
        }
    }

    private fun refreshVariantPopupHighlight() {
        val dark = SahlUi.dark(context)
        variantButtons.forEachIndexed { idx, tv ->
            val selected = idx == selectedVariantIndex
            tv.setTextColor(
                when {
                    selected -> SahlUi.DEEP_EMERALD
                    dark -> SahlUi.GOLD_BRIGHT
                    else -> SahlUi.ink(context)
                }
            )
            tv.background = GradientDrawable().apply {
                setColor(
                    when {
                        selected -> SahlUi.GOLD_BRIGHT
                        dark -> 0xFF091E18.toInt()
                        else -> 0xFFEBF2EF.toInt()
                    }
                )
                cornerRadius = dpF(8f)
            }
        }
    }

    private fun dismissVariantPopup() {
        runCatching { variantPopup?.dismiss() }
        variantPopup = null
        variantButtons = emptyList()
        activeVariants = emptyList()
        selectedVariantIndex = 0
    }

    private fun cancelRepeatAndTimers() {
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacks(backspaceRepeatRunnable)
        isBackspaceRepeating = false
    }

    private fun triggerHaptic(light: Boolean) {
        if (!hapticEnabled) return
        val constant = when {
            light && Build.VERSION.SDK_INT >= 27 -> HapticFeedbackConstants.KEYBOARD_TAP
            !light -> HapticFeedbackConstants.LONG_PRESS
            else -> HapticFeedbackConstants.VIRTUAL_KEY
        }
        performHapticFeedback(constant)
    }

    private fun playKeySound(kind: KeyKind) {
        if (!soundEnabled) return
        val fx = when (kind) {
            KeyKind.BACKSPACE -> AudioManager.FX_KEYPRESS_DELETE
            KeyKind.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
            KeyKind.ENTER -> AudioManager.FX_KEYPRESS_RETURN
            else -> AudioManager.FX_KEYPRESS_STANDARD
        }
        runCatching { audioManager?.playSoundEffect(fx, -1f) }
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpF(v: Float): Float = v * resources.displayMetrics.density
    private fun spF(v: Float): Float = v * resources.displayMetrics.scaledDensity

    companion object {
        private const val LONG_PRESS_DELAY_MS = 265L
    }
}
