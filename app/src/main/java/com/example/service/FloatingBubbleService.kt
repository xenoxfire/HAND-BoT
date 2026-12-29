package com.example.service

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.R
import com.example.core.permissions.PermissionHelper
import com.example.data.automation.AutomationCoordinator
import com.example.data.prefs.SettingsDataStore
import com.example.domain.model.AppSettings
import com.example.domain.model.BubbleActionType
import com.example.domain.model.BubbleChip
import com.example.domain.model.FloatingBubbleState
import com.example.domain.model.SecondaryBubbleButton
import com.example.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs

/**
 * Foreground service hosting the vertical floating bubble column overlay.
 *
 * Uses two coordinated overlay windows sharing TOP|START coordinates so stacked dark
 * teal-bordered value cards sit cleanly beside the column (switching to the left when
 * the column is on the right side) without ever shifting the column itself.
 * Scales live from SettingsDataStore.bubbleSizeDp (32dp..64dp, default 48dp).
 */
@AndroidEntryPoint
class FloatingBubbleService : Service() {

    @Inject
    lateinit var coordinator: AutomationCoordinator

    @Inject
    lateinit var settingsDataStore: SettingsDataStore

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var windowManager: WindowManager
    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    // Two coordinated overlay windows: bubble column + side value cards/status panel.
    private var columnRoot: OverlayColumnLayout? = null
    private var columnParams: WindowManager.LayoutParams? = null
    private var sideRoot: LinearLayout? = null
    private var sideParams: WindowManager.LayoutParams? = null
    private var chipsContainer: LinearLayout? = null
    private var statusBadge: TextView? = null

    // Bubble holders & cached icons/drawables (rebuilt ONLY on bubble size change, never per state tick).
    private val bubbleHolders = HashMap<BubbleActionType, BubbleButtonHolder>(6)
    private var secondaryHolder: BubbleButtonHolder? = null
    private var secondaryState: SecondaryBubbleButton = SecondaryBubbleButton.NONE
    private var accessibilityDotView: View? = null
    private var accessibilityDotDrawable: GradientDrawable? = null
    private var accessibilityJob: Job? = null

    private lateinit var cancelIconDrawable: BubbleIconDrawable
    private lateinit var confirmIconDrawable: BubbleIconDrawable
    private lateinit var cancelBgDrawable: GradientDrawable
    private lateinit var confirmBgDrawable: GradientDrawable
    private lateinit var statusNormalBg: GradientDrawable
    private lateinit var statusErrorBg: GradientDrawable

    // Diffed value card holders so updates never call removeAllViews() or rebuild unchanged cards.
    private val chipHolders = LinkedHashMap<String, ChipViewHolder>()
    private var currentChipsOrder: List<String> = emptyList()
    private var chipsOnLeft: Boolean = false

    // Instant tap feedback & optimistic spinner state.
    private var optimisticSpinAction: BubbleActionType? = null
    private val optimisticSpinTimeoutRunnable = Runnable {
        if (optimisticSpinAction != null) {
            optimisticSpinAction = null
            updateSpinners(coordinator.state.value.spinningAction)
        }
    }

    // Cached last-rendered state slices to avoid redundant work.
    private var lastRenderedSpinner: BubbleActionType? = null
    private var lastRenderedStatusText: String? = null
    private var lastRenderedStatusError: Boolean? = null

    // Focus-based clipboard read state (no fixed 140ms delay).
    private var pendingClipboardCallback: ((String) -> Unit)? = null
    private var savedBubbleFlags: Int = 0
    private var clipboardFallbackRunnable: Runnable? = null

    // Drag & position persistence state.
    private var touchSlop: Int = 0
    private var longPressTimeoutMs: Long = 500L
    private var isDraggingColumn: Boolean = false
    private var dragStartWindowX: Int = 0
    private var dragStartWindowY: Int = 0
    private var dragStartRawX: Float = 0f
    private var dragStartRawY: Float = 0f
    private var lastOrientation: Int = Configuration.ORIENTATION_UNDEFINED

    private var stateJob: Job? = null
    private var sizeJob: Job? = null

    // Live scaled dimensions derived from bubbleSizeDp (32..64, default 48).
    private var currentBubbleSizeDp: Int = AppSettings.DEFAULT_BUBBLE_SIZE_DP
    private var bubbleSizePx: Int = 0
    private var bubbleGapPx: Int = 0
    private var iconSizePx: Int = 0
    private var ringStrokePx: Float = 0f
    private var ringStrokeIntPx: Int = 1
    private var columnShadowPadPx: Int = 0
    private var sideShadowPadPx: Int = 0
    private var sideGapPx: Int = 0
    private var cardPadHPx: Int = 0
    private var cardPadVPx: Int = 0
    private var cardGapPx: Int = 0
    private var cardRadiusPx: Float = 0f
    private var cardLabelSp: Float = 10f
    private var cardValueSp: Float = 14f
    private var cardMaxWidthPx: Int = 0

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val viewConfig = ViewConfiguration.get(this)
        touchSlop = viewConfig.scaledTouchSlop
        longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()
        lastOrientation = resources.configuration.orientation

        computeDimensions(AppSettings.DEFAULT_BUBBLE_SIZE_DP)
        initCachedDrawables()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildForegroundNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (columnRoot == null) {
            createOverlay()
            coordinator.setBubbleRunning(true)
            observeState()
            observeBubbleSize()
            observeAccessibilityStatus()
        } else {
            updateAccessibilityWarningDot()
        }

        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (columnRoot == null) return
        val newOrientation = newConfig.orientation
        if (newOrientation != lastOrientation) {
            lastOrientation = newOrientation
            restorePositionForOrientation(newOrientation)
        } else {
            clampAndUpdateColumnPosition()
        }
        repositionSidePanel()
    }

    override fun onDestroy() {
        super.onDestroy()
        stateJob?.cancel()
        sizeJob?.cancel()
        accessibilityJob?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        releaseClipboardFocusIfPending()

        bubbleHolders.values.forEach { it.stopSpinner() }
        secondaryHolder?.stopSpinner()
        bubbleHolders.clear()
        chipHolders.clear()
        accessibilityDotView = null

        sideRoot?.let { runCatching { windowManager.removeView(it) } }
        columnRoot?.let { runCatching { windowManager.removeView(it) } }
        sideRoot = null
        columnRoot = null
        coordinator.setBubbleRunning(false)
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun computeDimensions(sizeDp: Int) {
        val clamped = sizeDp.coerceIn(AppSettings.MIN_BUBBLE_SIZE_DP, AppSettings.MAX_BUBBLE_SIZE_DP)
        currentBubbleSizeDp = clamped
        val s = clamped.toFloat()

        bubbleSizePx = dpFloat(s).toInt()
        bubbleGapPx = dpFloat(s * 0.24f).toInt()
        iconSizePx = dpFloat(s * 0.48f).toInt()
        ringStrokePx = dpFloat((s * 0.036f).coerceIn(1.3f, 2.6f))
        ringStrokeIntPx = ringStrokePx.toInt().coerceAtLeast(1)
        columnShadowPadPx = dpFloat((s * 0.16f).coerceIn(6f, 12f)).toInt()
        sideShadowPadPx = dp(5)
        sideGapPx = dpFloat((s * 0.2f).coerceIn(7f, 13f)).toInt()

        cardPadHPx = dpFloat((s * 0.25f).coerceIn(8f, 16f)).toInt()
        cardPadVPx = dpFloat((s * 0.14f).coerceIn(5f, 10f)).toInt()
        cardGapPx = dpFloat((s * 0.14f).coerceIn(4f, 9f)).toInt()
        cardRadiusPx = dpFloat((s * 0.26f).coerceIn(9f, 16f))
        cardLabelSp = (s * 0.21f).coerceIn(8.5f, 12.5f)
        cardValueSp = (s * 0.29f).coerceIn(11f, 17f)
        cardMaxWidthPx = dpFloat((s * 3.8f).coerceIn(140f, 240f)).toInt()
    }

    private fun initCachedDrawables() {
        cancelIconDrawable = BubbleIconDrawable(BubbleIconType.CANCEL, ACCENT_CANCEL)
        confirmIconDrawable = BubbleIconDrawable(BubbleIconType.CONFIRM, ACCENT_CONFIRM)
        cancelBgDrawable = createBubbleBackground(ACCENT_CANCEL)
        confirmBgDrawable = createBubbleBackground(ACCENT_CONFIRM)
        statusNormalBg = createCardBackground(borderColor = ACCENT_TEAL_BORDER)
        statusErrorBg = createCardBackground(
            fillColor = COLOR_ERROR_FILL,
            borderColor = ACCENT_CANCEL
        )
    }

    private fun createOverlay() {
        val bounds = getUsableBounds()
        val initialPos = loadSavedPosition(resources.configuration.orientation, bounds)

        val colLayoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            BASE_OVERLAY_FLAGS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialPos.first
            y = initialPos.second
        }
        columnParams = colLayoutParams

        val column = OverlayColumnLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(columnShadowPadPx, columnShadowPadPx, columnShadowPadPx, columnShadowPadPx)
            onFocusGained = { handleOverlayFocusGained() }
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                clampAndUpdateColumnPosition()
                repositionSidePanel()
            }
        }

        // Order: ☯ (teal), 🤖 (purple), 🔍 (cyan), 📬 (cyan), 📨 (blue), then contextual ❌ (red) / ✅ (green).
        addBubbleButton(
            parent = column,
            action = BubbleActionType.TOTP,
            iconType = BubbleIconType.YIN_YANG,
            accentColor = ACCENT_TOTP_TEAL,
            contentDesc = "Generate 2FA code from clipboard. Long press to close bubble.",
            addTopGap = false,
            onTap = {
                readClipboardOnFocus { text ->
                    coordinator.onTotpRequested(text)
                }
            },
            onLongPress = { view ->
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                coordinator.cancelAndClearQueue()
                stopSelf()
            }
        )

        // Live red warning dot on top-right of the ☯ bubble when Accessibility is off or disconnected.
        bubbleHolders[BubbleActionType.TOTP]?.container?.let { topBubble ->
            val dotSizePx = computeDotSizePx()
            val dotBg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ACCENT_CANCEL)
                setStroke(dp(1).coerceAtLeast(1), COLOR_BUBBLE_OPAQUE)
            }
            accessibilityDotDrawable = dotBg
            val dot = View(this).apply {
                background = dotBg
                elevation = dp(9).toFloat()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                visibility = if (PermissionHelper.isAccessibilityReady(this@FloatingBubbleService)) {
                    View.GONE
                } else {
                    View.VISIBLE
                }
            }
            accessibilityDotView = dot
            topBubble.addView(
                dot,
                FrameLayout.LayoutParams(dotSizePx, dotSizePx, Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(1)
                    marginEnd = dp(1)
                }
            )
        }

        addBubbleButton(
            parent = column,
            action = BubbleActionType.RUN_LIST,
            iconType = BubbleIconType.ROBOT,
            accentColor = ACCENT_BOT_PURPLE,
            contentDesc = "Run command list",
            onTap = {
                triggerOptimisticSpinner(BubbleActionType.RUN_LIST)
                coordinator.enqueueRunList()
            }
        )

        addBubbleButton(
            parent = column,
            action = BubbleActionType.SEARCH,
            iconType = BubbleIconType.SEARCH,
            accentColor = ACCENT_SEARCH_CYAN,
            contentDesc = "Send search command",
            onTap = {
                triggerOptimisticSpinner(BubbleActionType.SEARCH)
                coordinator.enqueueSearch()
            }
        )

        addBubbleButton(
            parent = column,
            action = BubbleActionType.INBOX,
            iconType = BubbleIconType.INBOX,
            accentColor = ACCENT_INBOX_CYAN,
            contentDesc = "Send inbox command",
            onTap = {
                triggerOptimisticSpinner(BubbleActionType.INBOX)
                coordinator.enqueueInbox()
            }
        )

        addBubbleButton(
            parent = column,
            action = BubbleActionType.SEND_CLIPBOARD,
            iconType = BubbleIconType.SEND,
            accentColor = ACCENT_SEND_BLUE,
            contentDesc = "Send current clipboard text to bot",
            onTap = {
                readClipboardOnFocus { text ->
                    if (text.isNotBlank()) {
                        triggerOptimisticSpinner(BubbleActionType.SEND_CLIPBOARD)
                    }
                    coordinator.enqueueSendClipboard(text)
                }
            }
        )

        val secondary = createBubbleHolder(
            iconDrawable = cancelIconDrawable,
            bgDrawable = cancelBgDrawable,
            accentColor = ACCENT_CANCEL,
            contentDesc = "Cancel or confirm action",
            onTap = {
                when (secondaryState) {
                    SecondaryBubbleButton.CANCEL -> {
                        triggerOptimisticSpinner(BubbleActionType.CANCEL)
                        coordinator.enqueueCancel()
                    }
                    SecondaryBubbleButton.CONFIRM -> {
                        triggerOptimisticSpinner(BubbleActionType.CONFIRM)
                        coordinator.enqueueConfirm()
                    }
                    SecondaryBubbleButton.NONE -> Unit
                }
            },
            onLongPress = null
        )
        secondary.container.visibility = View.GONE
        secondaryHolder = secondary
        column.addView(
            secondary.container,
            LinearLayout.LayoutParams(bubbleSizePx, bubbleSizePx).apply {
                topMargin = bubbleGapPx
            }
        )

        columnRoot = column

        // Side panel window for status pill + stacked dark teal-bordered value cards.
        val sideLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            BASE_OVERLAY_FLAGS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = bounds.left
            y = colLayoutParams.y
        }
        sideParams = sideLp

        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            visibility = View.GONE
            clipChildren = false
            clipToPadding = false
            setPadding(sideShadowPadPx, sideShadowPadPx, sideShadowPadPx, sideShadowPadPx)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                repositionSidePanel()
            }
        }

        val status = TextView(this).apply {
            visibility = View.GONE
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, cardLabelSp.coerceAtLeast(10f))
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(cardPadHPx, cardPadVPx, cardPadHPx, cardPadVPx)
            elevation = dp(5).toFloat()
            background = statusNormalBg
            maxWidth = cardMaxWidthPx
            ellipsize = TextUtils.TruncateAt.END
            maxLines = 2
        }
        statusBadge = status
        side.addView(
            status,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = cardGapPx }
        )

        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            clipChildren = false
            clipToPadding = false
        }
        chipsContainer = chips
        side.addView(
            chips,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        sideRoot = side

        windowManager.addView(side, sideLp)
        windowManager.addView(column, colLayoutParams)

        column.post {
            clampAndUpdateColumnPosition()
            repositionSidePanel()
        }
    }

    private fun observeBubbleSize() {
        sizeJob?.cancel()
        sizeJob = serviceScope.launch {
            settingsDataStore.settingsFlow
                .map { it.bubbleSizeDp }
                .distinctUntilChanged()
                .collect { sizeDp ->
                    if (sizeDp != currentBubbleSizeDp) {
                        applyBubbleSizeLive(sizeDp)
                    }
                }
        }
    }

    private fun observeAccessibilityStatus() {
        accessibilityJob?.cancel()
        accessibilityJob = serviceScope.launch {
            HandBotAccessibilityService.isConnected.collect {
                updateAccessibilityWarningDot()
            }
        }
        updateAccessibilityWarningDot()
    }

    private fun updateAccessibilityWarningDot() {
        val dot = accessibilityDotView ?: return
        val ready = PermissionHelper.isAccessibilityReady(this)
        val desired = if (ready) View.GONE else View.VISIBLE
        if (dot.visibility != desired) {
            dot.visibility = desired
        }
    }

    private fun computeDotSizePx(): Int {
        return dpFloat((currentBubbleSizeDp * 0.24f).coerceIn(9f, 14f)).toInt()
    }

    /**
     * Scales bubbles, icons, rings, gaps, and value cards in-place with zero overlay rebuild.
     */
    private fun applyBubbleSizeLive(sizeDp: Int) {
        computeDimensions(sizeDp)

        // Update cached backgrounds for the new ring stroke & card radius.
        cancelBgDrawable.setStroke(ringStrokeIntPx, blendColorAlpha(ACCENT_CANCEL, 0xDF))
        confirmBgDrawable.setStroke(ringStrokeIntPx, blendColorAlpha(ACCENT_CONFIRM, 0xDF))
        statusNormalBg.cornerRadius = cardRadiusPx
        statusNormalBg.setStroke(dp(1), blendColorAlpha(ACCENT_TEAL_BORDER, 0xB8))
        statusErrorBg.cornerRadius = cardRadiusPx
        statusErrorBg.setStroke(dp(1), blendColorAlpha(ACCENT_CANCEL, 0xB8))

        val col = columnRoot ?: return
        col.setPadding(columnShadowPadPx, columnShadowPadPx, columnShadowPadPx, columnShadowPadPx)

        val allHolders = bubbleHolders.values.toList() + listOfNotNull(secondaryHolder)
        for (holder in allHolders) {
            val lp = holder.container.layoutParams as? LinearLayout.LayoutParams
            if (lp != null) {
                lp.width = bubbleSizePx
                lp.height = bubbleSizePx
                lp.topMargin = if (holder.container !== col.getChildAt(0)) bubbleGapPx else 0
                holder.container.layoutParams = lp
            }
            val iconLp = holder.iconView.layoutParams as? FrameLayout.LayoutParams
            if (iconLp != null) {
                iconLp.width = iconSizePx
                iconLp.height = iconSizePx
                holder.iconView.layoutParams = iconLp
            }
            if (holder !== secondaryHolder) {
                holder.bgDrawable.setStroke(ringStrokeIntPx, blendColorAlpha(holder.accentColor, 0xDF))
            }
            holder.ringView.setStrokeWidthPx((ringStrokePx * 1.35f).coerceAtLeast(dpFloat(1.8f)))
            holder.container.invalidate()
        }

        accessibilityDotView?.let { dot ->
            val dotSize = computeDotSizePx()
            val lp = dot.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                lp.width = dotSize
                lp.height = dotSize
                dot.layoutParams = lp
            }
            accessibilityDotDrawable?.setStroke(dp(1).coerceAtLeast(1), COLOR_BUBBLE_OPAQUE)
        }

        statusBadge?.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, cardLabelSp.coerceAtLeast(10f))
            setPadding(cardPadHPx, cardPadVPx, cardPadHPx, cardPadVPx)
            maxWidth = cardMaxWidthPx
            (layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.bottomMargin = cardGapPx
                layoutParams = lp
            }
        }

        chipHolders.values.forEachIndexed { idx, holder ->
            holder.pill.setPadding(cardPadHPx, cardPadVPx, cardPadHPx, cardPadVPx)
            holder.labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, cardLabelSp)
            holder.valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, cardValueSp)
            holder.valueView.maxWidth = cardMaxWidthPx
            holder.bgDrawable.cornerRadius = cardRadiusPx
            val borderColor = if (holder.lastKind == ChipKind.FIELD) ACCENT_TEAL_BORDER else ACCENT_TOTP_TEAL
            holder.bgDrawable.setStroke(dp(1), blendColorAlpha(borderColor, 0xB8))
            (holder.pill.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.topMargin = if (idx == 0) 0 else cardGapPx
                holder.pill.layoutParams = lp
            }
        }

        col.post {
            clampAndUpdateColumnPosition()
            repositionSidePanel()
        }
    }

    private fun addBubbleButton(
        parent: LinearLayout,
        action: BubbleActionType,
        iconType: BubbleIconType,
        accentColor: Int,
        contentDesc: String,
        addTopGap: Boolean = true,
        onTap: () -> Unit,
        onLongPress: ((View) -> Unit)? = null
    ) {
        val holder = createBubbleHolder(
            iconDrawable = BubbleIconDrawable(iconType, accentColor),
            bgDrawable = createBubbleBackground(accentColor),
            accentColor = accentColor,
            contentDesc = contentDesc,
            onTap = onTap,
            onLongPress = onLongPress
        )
        bubbleHolders[action] = holder
        parent.addView(
            holder.container,
            LinearLayout.LayoutParams(bubbleSizePx, bubbleSizePx).apply {
                if (addTopGap) topMargin = bubbleGapPx
            }
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBubbleHolder(
        iconDrawable: BubbleIconDrawable,
        bgDrawable: GradientDrawable,
        accentColor: Int,
        contentDesc: String,
        onTap: () -> Unit,
        onLongPress: ((View) -> Unit)?
    ): BubbleButtonHolder {
        val container = FrameLayout(this).apply {
            background = bgDrawable
            elevation = dp(7).toFloat()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                outlineSpotShadowColor = blendColorAlpha(accentColor, 0x88)
                outlineAmbientShadowColor = COLOR_AMBIENT_SHADOW
            }
            isClickable = true
            isFocusable = false
            clipChildren = false
            clipToPadding = false
            contentDescription = contentDesc
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onTap()
            }
        }

        val iconView = ImageView(this).apply {
            setImageDrawable(iconDrawable)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        container.addView(
            iconView,
            FrameLayout.LayoutParams(iconSizePx, iconSizePx, Gravity.CENTER)
        )

        val ringView = RingSpinnerView(
            context = this,
            accentColor = accentColor,
            initialStrokePx = (ringStrokePx * 1.35f).coerceAtLeast(dpFloat(1.8f))
        ).apply {
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        container.addView(
            ringView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        val holder = BubbleButtonHolder(
            container = container,
            iconView = iconView,
            ringView = ringView,
            bgDrawable = bgDrawable,
            accentColor = accentColor
        )

        attachUnifiedBubbleTouch(holder, onTap, onLongPress)
        return holder
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachUnifiedBubbleTouch(
        holder: BubbleButtonHolder,
        onTap: () -> Unit,
        onLongPress: ((View) -> Unit)?
    ) {
        val view = holder.container
        var longPressTriggered = false
        val longPressRunnable = if (onLongPress != null) {
            Runnable {
                if (!isDraggingColumn) {
                    longPressTriggered = true
                    animatePress(view, pressed = false)
                    onLongPress.invoke(view)
                }
            }
        } else {
            null
        }

        view.setOnTouchListener { v, event ->
            val lp = columnParams ?: return@setOnTouchListener false
            val root = columnRoot ?: return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartWindowX = lp.x
                    dragStartWindowY = lp.y
                    dragStartRawX = event.rawX
                    dragStartRawY = event.rawY
                    isDraggingColumn = false
                    longPressTriggered = false

                    animatePress(v, pressed = true)
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (longPressRunnable != null) {
                        mainHandler.postDelayed(longPressRunnable, longPressTimeoutMs)
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - dragStartRawX
                    val dy = event.rawY - dragStartRawY
                    if (!isDraggingColumn && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDraggingColumn = true
                        if (longPressRunnable != null) {
                            mainHandler.removeCallbacks(longPressRunnable)
                        }
                        animatePress(v, pressed = false)
                    }
                    if (isDraggingColumn) {
                        val bounds = getUsableBounds()
                        val maxX = (bounds.right - root.width).coerceAtLeast(bounds.left)
                        val maxY = (bounds.bottom - root.height).coerceAtLeast(bounds.top)
                        val newX = (dragStartWindowX + dx.toInt()).coerceIn(bounds.left, maxX)
                        val newY = (dragStartWindowY + dy.toInt()).coerceIn(bounds.top, maxY)
                        if (newX != lp.x || newY != lp.y) {
                            lp.x = newX
                            lp.y = newY
                            runCatching { windowManager.updateViewLayout(root, lp) }
                            repositionSidePanel()
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (longPressRunnable != null) {
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    animatePress(v, pressed = false)
                    if (isDraggingColumn) {
                        saveCurrentPosition(lp.x, lp.y)
                        repositionSidePanel()
                    } else if (!longPressTriggered) {
                        onTap()
                    }
                    isDraggingColumn = false
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    if (longPressRunnable != null) {
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    animatePress(v, pressed = false)
                    if (isDraggingColumn) {
                        saveCurrentPosition(lp.x, lp.y)
                    }
                    isDraggingColumn = false
                    true
                }

                else -> false
            }
        }
    }

    private fun animatePress(view: View, pressed: Boolean) {
        val targetScale = if (pressed) PRESS_SCALE else 1.0f
        view.animate()
            .scaleX(targetScale)
            .scaleY(targetScale)
            .setDuration(PRESS_ANIM_DURATION_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun triggerOptimisticSpinner(action: BubbleActionType) {
        optimisticSpinAction = action
        updateSpinners(coordinator.state.value.spinningAction)
        mainHandler.removeCallbacks(optimisticSpinTimeoutRunnable)
        mainHandler.postDelayed(optimisticSpinTimeoutRunnable, OPTIMISTIC_SPINNER_TIMEOUT_MS)
    }

    /**
     * Reads clipboard as soon as the overlay window gains focus, then releases focus immediately.
     */
    private fun readClipboardOnFocus(onRead: (String) -> Unit) {
        val root = columnRoot ?: run {
            onRead("")
            return
        }
        val lp = columnParams ?: run {
            onRead("")
            return
        }

        if (root.hasWindowFocus()) {
            onRead(readPrimaryClipboardSafe())
            return
        }

        val hadPending = pendingClipboardCallback != null
        pendingClipboardCallback = onRead

        if (!hadPending) {
            savedBubbleFlags = lp.flags
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            runCatching { windowManager.updateViewLayout(root, lp) }
        }

        clipboardFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        val fallback = Runnable { deliverClipboardAndReleaseFocus() }
        clipboardFallbackRunnable = fallback
        mainHandler.postDelayed(fallback, CLIPBOARD_FOCUS_FALLBACK_MS)
    }

    private fun handleOverlayFocusGained() {
        if (pendingClipboardCallback != null) {
            deliverClipboardAndReleaseFocus()
        }
    }

    private fun deliverClipboardAndReleaseFocus() {
        val callback = pendingClipboardCallback ?: return
        pendingClipboardCallback = null
        clipboardFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        clipboardFallbackRunnable = null

        val text = readPrimaryClipboardSafe()
        restoreBubbleNotFocusableFlag()
        callback(text)
    }

    private fun releaseClipboardFocusIfPending() {
        pendingClipboardCallback = null
        clipboardFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        clipboardFallbackRunnable = null
        restoreBubbleNotFocusableFlag()
    }

    private fun restoreBubbleNotFocusableFlag() {
        val root = columnRoot ?: return
        val lp = columnParams ?: return
        val targetFlags = if (savedBubbleFlags != 0) savedBubbleFlags else BASE_OVERLAY_FLAGS
        if (lp.flags != targetFlags) {
            lp.flags = targetFlags
            runCatching { windowManager.updateViewLayout(root, lp) }
        }
    }

    private fun readPrimaryClipboardSafe(): String {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        } catch (_: SecurityException) {
            ""
        }
    }

    private fun observeState() {
        stateJob?.cancel()
        stateJob = serviceScope.launch {
            coordinator.state.collect { state ->
                renderState(state)
            }
        }
    }

    private fun renderState(state: FloatingBubbleState) {
        if (state.spinningAction != null || state.isError || !state.statusMessage.isNullOrBlank()) {
            if (optimisticSpinAction != null &&
                (state.spinningAction == optimisticSpinAction || state.isError || state.statusMessage != null)
            ) {
                optimisticSpinAction = null
                mainHandler.removeCallbacks(optimisticSpinTimeoutRunnable)
            }
        }

        updateSecondaryButton(state.secondaryButton)
        updateSpinners(state.spinningAction)
        updateStatusBadge(state)
        updateChipsDiffed(state.chips)
        updateSidePanelVisibilityAndPosition()
        updateAccessibilityWarningDot()
    }

    private fun updateSpinners(realSpinning: BubbleActionType?) {
        val effective = realSpinning ?: optimisticSpinAction
        if (effective == lastRenderedSpinner) return
        lastRenderedSpinner = effective

        bubbleHolders.forEach { (action, holder) ->
            holder.setSpinning(effective == action)
        }
        val secondarySpinning = when (secondaryState) {
            SecondaryBubbleButton.CANCEL -> effective == BubbleActionType.CANCEL
            SecondaryBubbleButton.CONFIRM -> effective == BubbleActionType.CONFIRM
            SecondaryBubbleButton.NONE -> false
        }
        secondaryHolder?.setSpinning(secondarySpinning)
    }

    private fun updateSecondaryButton(next: SecondaryBubbleButton) {
        if (next == secondaryState) return
        secondaryState = next
        val holder = secondaryHolder ?: return
        when (next) {
            SecondaryBubbleButton.NONE -> {
                holder.setSpinning(false)
                holder.container.visibility = View.GONE
            }
            SecondaryBubbleButton.CANCEL -> {
                holder.iconView.setImageDrawable(cancelIconDrawable)
                holder.container.background = cancelBgDrawable
                holder.ringView.setAccentColor(ACCENT_CANCEL)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    holder.container.outlineSpotShadowColor = blendColorAlpha(ACCENT_CANCEL, 0x88)
                }
                holder.container.contentDescription = "Cancel running sequence"
                holder.container.visibility = View.VISIBLE
            }
            SecondaryBubbleButton.CONFIRM -> {
                holder.iconView.setImageDrawable(confirmIconDrawable)
                holder.container.background = confirmBgDrawable
                holder.ringView.setAccentColor(ACCENT_CONFIRM)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    holder.container.outlineSpotShadowColor = blendColorAlpha(ACCENT_CONFIRM, 0x88)
                }
                holder.container.contentDescription = "Confirm and save record"
                holder.container.visibility = View.VISIBLE
            }
        }
        lastRenderedSpinner = null
    }

    private fun updateStatusBadge(state: FloatingBubbleState) {
        val badge = statusBadge ?: return
        val message = when {
            state.floodWaitSeconds > 0 -> "FloodWait: wait ${state.floodWaitSeconds}s"
            !state.statusMessage.isNullOrBlank() -> state.statusMessage
            else -> null
        }
        val isErr = state.isError || state.floodWaitSeconds > 0

        if (message == lastRenderedStatusText && isErr == lastRenderedStatusError) return
        lastRenderedStatusText = message
        lastRenderedStatusError = isErr

        if (message != null) {
            if (badge.visibility != View.VISIBLE) badge.visibility = View.VISIBLE
            if (badge.text.toString() != message) badge.text = message
            val desiredBg = if (isErr) statusErrorBg else statusNormalBg
            if (badge.background !== desiredBg) badge.background = desiredBg
        } else {
            if (badge.visibility != View.GONE) badge.visibility = View.GONE
        }
    }

    /**
     * Diff-based stacked value cards: never calls removeAllViews().
     * On the 1-second 2FA countdown tick, ONLY the label TextView's text updates.
     */
    private fun updateChipsDiffed(chips: List<BubbleChip>) {
        val container = chipsContainer ?: return
        val incomingIds = HashSet<String>(chips.size)
        for (chip in chips) {
            incomingIds.add(chip.id)
        }

        val iterator = chipHolders.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (!incomingIds.contains(entry.key)) {
                container.removeView(entry.value.pill)
                iterator.remove()
            }
        }

        var needsReorder = chips.size != currentChipsOrder.size
        for (index in chips.indices) {
            val chip = chips[index]
            if (!needsReorder && currentChipsOrder[index] != chip.id) {
                needsReorder = true
            }
            val kind = chip.kind()
            val existing = chipHolders[chip.id]
            if (existing != null) {
                existing.chip = chip
                if (existing.lastLabel != chip.label) {
                    existing.labelView.text = chip.label
                    existing.lastLabel = chip.label
                }
                if (existing.lastValue != chip.value) {
                    existing.valueView.text = chip.value
                    existing.lastValue = chip.value
                }
                if (existing.lastKind != kind) {
                    applyCardStyle(existing, kind)
                    existing.lastKind = kind
                }
                val newDesc = "Copy ${chip.label}: ${chip.value}"
                if (existing.pill.contentDescription != newDesc) {
                    existing.pill.contentDescription = newDesc
                }
            } else {
                val created = createCardHolder(chip, kind)
                chipHolders[chip.id] = created
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (index > 0) topMargin = cardGapPx
                }
                container.addView(created.pill, index.coerceAtMost(container.childCount), lp)
            }
        }

        if (needsReorder) {
            for (index in chips.indices) {
                val holder = chipHolders[chips[index].id] ?: continue
                val currentAt = container.indexOfChild(holder.pill)
                if (currentAt != index) {
                    container.removeViewAt(currentAt)
                    container.addView(holder.pill, index)
                }
                val lp = holder.pill.layoutParams as? LinearLayout.LayoutParams
                val desiredMargin = if (index == 0) 0 else cardGapPx
                if (lp != null && lp.topMargin != desiredMargin) {
                    lp.topMargin = desiredMargin
                    holder.pill.layoutParams = lp
                }
            }
            currentChipsOrder = chips.map { it.id }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createCardHolder(chip: BubbleChip, kind: ChipKind): ChipViewHolder {
        // Small grey label on top ("Login").
        val labelView = TextView(this).apply {
            text = chip.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, cardLabelSp)
            setTextColor(COLOR_TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        // Larger monospace value below ("c0b32r.v4mp").
        val valueView = TextView(this).apply {
            text = chip.value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, cardValueSp)
            typeface = Typeface.MONOSPACE
            setTextColor(COLOR_TEXT_PRIMARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = cardMaxWidthPx
            includeFontPadding = false
        }
        val cardBg = createCardBackground(borderColor = ACCENT_TEAL_BORDER)
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            setPadding(cardPadHPx, cardPadVPx, cardPadHPx, cardPadVPx)
            elevation = dp(5).toFloat()
            background = cardBg
            isClickable = true
            isFocusable = false
            contentDescription = "Copy ${chip.label}: ${chip.value}"
            addView(labelView)
            addView(
                valueView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            )
        }

        val holder = ChipViewHolder(
            pill = pill,
            labelView = labelView,
            valueView = valueView,
            bgDrawable = cardBg,
            chip = chip,
            lastLabel = chip.label,
            lastValue = chip.value,
            lastKind = kind
        )
        applyCardStyle(holder, kind)

        pill.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    animatePress(v, pressed = true)
                    false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    animatePress(v, pressed = false)
                    false
                }
                else -> false
            }
        }
        pill.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            coordinator.copyChipValue(holder.chip)
        }
        return holder
    }

    private fun applyCardStyle(holder: ChipViewHolder, kind: ChipKind) {
        val borderColor = when (kind) {
            ChipKind.TOTP -> ACCENT_TOTP_TEAL
            ChipKind.ROLL -> ACCENT_SEARCH_CYAN
            ChipKind.FIELD -> ACCENT_TEAL_BORDER
        }
        holder.bgDrawable.cornerRadius = cardRadiusPx
        holder.bgDrawable.setStroke(dp(1), blendColorAlpha(borderColor, 0xB8))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            holder.pill.outlineSpotShadowColor = blendColorAlpha(borderColor, 0x55)
            holder.pill.outlineAmbientShadowColor = COLOR_AMBIENT_SHADOW
        }
        holder.labelView.setTextColor(
            if (kind == ChipKind.TOTP) COLOR_LABEL_TOTP
            else if (kind == ChipKind.ROLL) COLOR_LABEL_ROLL
            else COLOR_TEXT_SECONDARY
        )
        holder.valueView.typeface = if (kind == ChipKind.FIELD) {
            Typeface.MONOSPACE
        } else {
            Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }

    private fun updateSidePanelVisibilityAndPosition() {
        val side = sideRoot ?: return
        val hasStatus = statusBadge?.visibility == View.VISIBLE
        val hasChips = chipHolders.isNotEmpty()
        val desiredVisibility = if (hasStatus || hasChips) View.VISIBLE else View.GONE
        if (side.visibility != desiredVisibility) {
            side.visibility = desiredVisibility
        }
        if (desiredVisibility == View.VISIBLE) {
            repositionSidePanel()
        }
    }

    private fun repositionSidePanel() {
        val col = columnRoot ?: return
        val colLp = columnParams ?: return
        val side = sideRoot ?: return
        val sideLp = sideParams ?: return
        if (side.visibility != View.VISIBLE) return

        val bounds = getUsableBounds()
        val colWidth = col.width.takeIf { it > 0 } ?: (bubbleSizePx + columnShadowPadPx * 2)
        val circleLeft = colLp.x + columnShadowPadPx
        val circleRight = colLp.x + colWidth - columnShadowPadPx
        val circleCenterX = (circleLeft + circleRight) / 2
        val screenMidX = (bounds.left + bounds.right) / 2

        val showLeft = circleCenterX > screenMidX
        if (showLeft != chipsOnLeft) {
            chipsOnLeft = showLeft
            val alignment = if (showLeft) Gravity.END else Gravity.START
            side.gravity = alignment
            chipsContainer?.gravity = alignment
        }

        val sideWidth = side.width.takeIf { it > 0 } ?: side.measuredWidth
        val sideHeight = side.height.takeIf { it > 0 } ?: side.measuredHeight

        val rawX = if (showLeft) {
            circleLeft - sideGapPx - (sideWidth - sideShadowPadPx)
        } else {
            circleRight + sideGapPx - sideShadowPadPx
        }
        val maxSideX = (bounds.right - sideWidth).coerceAtLeast(bounds.left)
        val maxSideY = (bounds.bottom - sideHeight).coerceAtLeast(bounds.top)
        val targetX = rawX.coerceIn(bounds.left, maxSideX)
        val targetY = (colLp.y + columnShadowPadPx - sideShadowPadPx).coerceIn(bounds.top, maxSideY)

        if (sideLp.x != targetX || sideLp.y != targetY) {
            sideLp.x = targetX
            sideLp.y = targetY
            runCatching { windowManager.updateViewLayout(side, sideLp) }
        }
    }

    private fun clampAndUpdateColumnPosition() {
        val root = columnRoot ?: return
        val lp = columnParams ?: return
        val bounds = getUsableBounds()
        val colW = root.width.takeIf { it > 0 } ?: (bubbleSizePx + columnShadowPadPx * 2)
        val colH = root.height.takeIf { it > 0 } ?: (bubbleSizePx * 5 + bubbleGapPx * 4 + columnShadowPadPx * 2)
        val maxX = (bounds.right - colW).coerceAtLeast(bounds.left)
        val maxY = (bounds.bottom - colH).coerceAtLeast(bounds.top)
        val clampedX = lp.x.coerceIn(bounds.left, maxX)
        val clampedY = lp.y.coerceIn(bounds.top, maxY)
        if (clampedX != lp.x || clampedY != lp.y) {
            lp.x = clampedX
            lp.y = clampedY
            runCatching { windowManager.updateViewLayout(root, lp) }
        }
    }

    private fun restorePositionForOrientation(orientation: Int) {
        val root = columnRoot ?: return
        val lp = columnParams ?: return
        val bounds = getUsableBounds()
        val pos = loadSavedPosition(orientation, bounds)
        val colW = root.width.takeIf { it > 0 } ?: (bubbleSizePx + columnShadowPadPx * 2)
        val colH = root.height.takeIf { it > 0 } ?: (bubbleSizePx * 5 + bubbleGapPx * 4 + columnShadowPadPx * 2)
        val maxX = (bounds.right - colW).coerceAtLeast(bounds.left)
        val maxY = (bounds.bottom - colH).coerceAtLeast(bounds.top)
        lp.x = pos.first.coerceIn(bounds.left, maxX)
        lp.y = pos.second.coerceIn(bounds.top, maxY)
        runCatching { windowManager.updateViewLayout(root, lp) }
    }

    private fun saveCurrentPosition(x: Int, y: Int) {
        val orientation = resources.configuration.orientation
        val bounds = getUsableBounds()
        val keyPrefix = if (orientation == Configuration.ORIENTATION_LANDSCAPE) "land" else "port"
        val usableW = (bounds.right - bounds.left).coerceAtLeast(1)
        val usableH = (bounds.bottom - bounds.top).coerceAtLeast(1)
        val fracX = ((x - bounds.left).toFloat() / usableW).coerceIn(0f, 1f)
        val fracY = ((y - bounds.top).toFloat() / usableH).coerceIn(0f, 1f)
        prefs.edit()
            .putInt("${keyPrefix}_x", x)
            .putInt("${keyPrefix}_y", y)
            .putFloat("last_frac_x", fracX)
            .putFloat("last_frac_y", fracY)
            .apply()
    }

    private fun loadSavedPosition(orientation: Int, bounds: UsableBounds): Pair<Int, Int> {
        val keyPrefix = if (orientation == Configuration.ORIENTATION_LANDSCAPE) "land" else "port"
        if (prefs.contains("${keyPrefix}_x") && prefs.contains("${keyPrefix}_y")) {
            return prefs.getInt("${keyPrefix}_x", bounds.left + dp(8)) to
                prefs.getInt("${keyPrefix}_y", bounds.top + dp(120))
        }
        if (prefs.contains("last_frac_x") && prefs.contains("last_frac_y")) {
            val usableW = (bounds.right - bounds.left).coerceAtLeast(1)
            val usableH = (bounds.bottom - bounds.top).coerceAtLeast(1)
            val px = bounds.left + (prefs.getFloat("last_frac_x", 0.03f) * usableW).toInt()
            val py = bounds.top + (prefs.getFloat("last_frac_y", 0.22f) * usableH).toInt()
            return px to py
        }
        return (bounds.left + dp(4)) to (bounds.top + dp(130))
    }

    private fun getUsableBounds(): UsableBounds {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val b = metrics.bounds
            UsableBounds(
                left = insets.left,
                top = insets.top,
                right = b.width() - insets.right,
                bottom = b.height() - insets.bottom
            )
        } else {
            val dm = resources.displayMetrics
            UsableBounds(
                left = 0,
                top = dp(24),
                right = dm.widthPixels,
                bottom = dm.heightPixels - dp(24)
            )
        }
    }

    private fun createBubbleBackground(ringColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(COLOR_BUBBLE_TRANSLUCENT)
            setStroke(ringStrokeIntPx, blendColorAlpha(ringColor, 0xDF))
        }
    }

    private fun createCardBackground(
        fillColor: Int = COLOR_CARD_TRANSLUCENT,
        borderColor: Int
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cardRadiusPx
            setColor(fillColor)
            setStroke(dp(1), blendColorAlpha(borderColor, 0xB8))
        }
    }

    private fun blendColorAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildForegroundNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingBubbleService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_handbot)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, getString(R.string.notification_action_stop), stopIntent)
            .build()
    }

    private fun dp(value: Int): Int = dpFloat(value.toFloat()).toInt()

    private fun dpFloat(value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            resources.displayMetrics
        )
    }

    private data class UsableBounds(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    )

    private enum class ChipKind {
        TOTP,
        ROLL,
        FIELD
    }

    private fun BubbleChip.kind(): ChipKind = when {
        isTotp -> ChipKind.TOTP
        isRollNumber -> ChipKind.ROLL
        else -> ChipKind.FIELD
    }

    private class ChipViewHolder(
        val pill: LinearLayout,
        val labelView: TextView,
        val valueView: TextView,
        val bgDrawable: GradientDrawable,
        var chip: BubbleChip,
        var lastLabel: String,
        var lastValue: String,
        var lastKind: ChipKind
    )

    private class BubbleButtonHolder(
        val container: FrameLayout,
        val iconView: ImageView,
        val ringView: RingSpinnerView,
        val bgDrawable: GradientDrawable,
        val accentColor: Int
    ) {
        private var spinnerAnimator: ObjectAnimator? = null

        fun setSpinning(active: Boolean) {
            if (active) {
                if (ringView.visibility != View.VISIBLE) ringView.visibility = View.VISIBLE
                if (spinnerAnimator?.isRunning != true) {
                    spinnerAnimator = ObjectAnimator.ofFloat(ringView, View.ROTATION, 0f, 360f).apply {
                        duration = 720L
                        repeatCount = ValueAnimator.INFINITE
                        interpolator = LinearInterpolator()
                        start()
                    }
                }
            } else {
                stopSpinner()
            }
        }

        fun stopSpinner() {
            spinnerAnimator?.cancel()
            spinnerAnimator = null
            ringView.rotation = 0f
            if (ringView.visibility != View.GONE) ringView.visibility = View.GONE
        }
    }

    private class OverlayColumnLayout(context: Context) : LinearLayout(context) {
        var onFocusGained: (() -> Unit)? = null

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (hasWindowFocus) {
                onFocusGained?.invoke()
            }
        }
    }

    /**
     * Thin bright rotating arc rendered directly on the bubble's colored ring.
     */
    private class RingSpinnerView(
        context: Context,
        private var accentColor: Int,
        initialStrokePx: Float
    ) : View(context) {
        private var strokeWidthPx = initialStrokePx
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = initialStrokePx
            strokeCap = Paint.Cap.ROUND
            color = accentColor
        }
        private val arcBounds = RectF()

        fun setAccentColor(color: Int) {
            if (accentColor == color) return
            accentColor = color
            paint.color = color
            invalidate()
        }

        fun setStrokeWidthPx(widthPx: Float) {
            if (strokeWidthPx == widthPx) return
            strokeWidthPx = widthPx
            paint.strokeWidth = widthPx
            updateBounds(width, height)
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            updateBounds(w, h)
        }

        private fun updateBounds(w: Int, h: Int) {
            val half = strokeWidthPx / 2f
            arcBounds.set(half, half, w - half, h - half)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0) return
            canvas.drawArc(arcBounds, -90f, 105f, false, paint)
        }
    }

    private enum class BubbleIconType {
        YIN_YANG,
        ROBOT,
        SEARCH,
        INBOX,
        SEND,
        CANCEL,
        CONFIRM
    }

    /**
     * Clean anti-aliased vector icons drawn on Canvas (no emoji text).
     */
    private class BubbleIconDrawable(
        private val type: BubbleIconType,
        private val color: Int
    ) : Drawable() {

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@BubbleIconDrawable.color
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@BubbleIconDrawable.color
            style = Paint.Style.FILL
        }
        private val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = COLOR_BUBBLE_OPAQUE
            style = Paint.Style.FILL
        }
        private val reusablePath = Path()
        private val reusableRect = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val size = minOf(b.width(), b.height()).toFloat()
            if (size <= 0f) return

            val ox = b.left + (b.width() - size) / 2f
            val oy = b.top + (b.height() - size) / 2f
            val u = size / 24f
            strokePaint.strokeWidth = 1.9f * u

            canvas.save()
            canvas.translate(ox, oy)

            when (type) {
                BubbleIconType.YIN_YANG -> drawYinYang(canvas, u)
                BubbleIconType.ROBOT -> drawRobot(canvas, u)
                BubbleIconType.SEARCH -> drawSearch(canvas, u)
                BubbleIconType.INBOX -> drawInbox(canvas, u)
                BubbleIconType.SEND -> drawSend(canvas, u)
                BubbleIconType.CANCEL -> drawCancel(canvas, u)
                BubbleIconType.CONFIRM -> drawConfirm(canvas, u)
            }

            canvas.restore()
        }

        private fun drawYinYang(canvas: Canvas, u: Float) {
            val cx = 12f * u
            val cy = 12f * u
            val r = 9.2f * u

            reusablePath.reset()
            reusableRect.set(cx - r, cy - r, cx + r, cy + r)
            reusablePath.arcTo(reusableRect, -90f, 180f, true)
            reusableRect.set(cx - r / 2f, cy, cx + r / 2f, cy + r)
            reusablePath.arcTo(reusableRect, 90f, 180f, false)
            reusableRect.set(cx - r / 2f, cy - r, cx + r / 2f, cy)
            reusablePath.arcTo(reusableRect, 90f, -180f, false)
            reusablePath.close()
            canvas.drawPath(reusablePath, fillPaint)

            strokePaint.strokeWidth = 1.65f * u
            canvas.drawCircle(cx, cy, r, strokePaint)

            // Top lobe is dark (unfilled) -> accent dot; bottom lobe is filled -> dark dot.
            canvas.drawCircle(cx, cy - r / 2f, 1.55f * u, fillPaint)
            canvas.drawCircle(cx, cy + r / 2f, 1.55f * u, cutPaint)
        }

        private fun drawRobot(canvas: Canvas, u: Float) {
            strokePaint.strokeWidth = 1.85f * u
            canvas.drawLine(12f * u, 3.8f * u, 12f * u, 6.8f * u, strokePaint)
            canvas.drawCircle(12f * u, 3.0f * u, 1.25f * u, fillPaint)

            reusableRect.set(5.2f * u, 7.0f * u, 18.8f * u, 18.2f * u)
            canvas.drawRoundRect(reusableRect, 3.6f * u, 3.6f * u, strokePaint)

            canvas.drawLine(3.0f * u, 11.2f * u, 3.0f * u, 14.4f * u, strokePaint)
            canvas.drawLine(21.0f * u, 11.2f * u, 21.0f * u, 14.4f * u, strokePaint)

            canvas.drawCircle(9.3f * u, 11.8f * u, 1.35f * u, fillPaint)
            canvas.drawCircle(14.7f * u, 11.8f * u, 1.35f * u, fillPaint)
            canvas.drawLine(9.5f * u, 15.2f * u, 14.5f * u, 15.2f * u, strokePaint)
            canvas.drawLine(9.0f * u, 20.6f * u, 15.0f * u, 20.6f * u, strokePaint)
        }

        private fun drawSearch(canvas: Canvas, u: Float) {
            strokePaint.strokeWidth = 2.0f * u
            canvas.drawCircle(10.8f * u, 10.8f * u, 6.6f * u, strokePaint)
            canvas.drawLine(15.6f * u, 15.6f * u, 20.6f * u, 20.6f * u, strokePaint)
            strokePaint.strokeWidth = 1.2f * u
            reusableRect.set(7.1f * u, 7.1f * u, 14.5f * u, 14.5f * u)
            canvas.drawArc(reusableRect, 205f, 55f, false, strokePaint)
        }

        private fun drawInbox(canvas: Canvas, u: Float) {
            strokePaint.strokeWidth = 1.85f * u
            reusableRect.set(3.8f * u, 6.4f * u, 20.2f * u, 19.6f * u)
            canvas.drawRoundRect(reusableRect, 3.0f * u, 3.0f * u, strokePaint)

            reusablePath.reset()
            reusablePath.moveTo(3.8f * u, 13.6f * u)
            reusablePath.lineTo(8.3f * u, 13.6f * u)
            reusablePath.lineTo(9.8f * u, 16.0f * u)
            reusablePath.lineTo(14.2f * u, 16.0f * u)
            reusablePath.lineTo(15.7f * u, 13.6f * u)
            reusablePath.lineTo(20.2f * u, 13.6f * u)
            canvas.drawPath(reusablePath, strokePaint)

            canvas.drawLine(12f * u, 3.2f * u, 12f * u, 11.4f * u, strokePaint)
            reusablePath.reset()
            reusablePath.moveTo(9.2f * u, 8.9f * u)
            reusablePath.lineTo(12f * u, 11.7f * u)
            reusablePath.lineTo(14.8f * u, 8.9f * u)
            canvas.drawPath(reusablePath, strokePaint)
        }

        private fun drawSend(canvas: Canvas, u: Float) {
            strokePaint.strokeWidth = 1.85f * u
            reusablePath.reset()
            reusablePath.moveTo(20.8f * u, 3.6f * u)
            reusablePath.lineTo(3.2f * u, 10.6f * u)
            reusablePath.lineTo(10.5f * u, 13.5f * u)
            reusablePath.lineTo(13.4f * u, 20.8f * u)
            reusablePath.close()
            canvas.drawPath(reusablePath, strokePaint)
            canvas.drawLine(20.8f * u, 3.6f * u, 10.5f * u, 13.5f * u, strokePaint)
        }

        private fun drawCancel(canvas: Canvas, u: Float) {
            strokePaint.strokeWidth = 2.3f * u
            canvas.drawLine(6.8f * u, 6.8f * u, 17.2f * u, 17.2f * u, strokePaint)
            canvas.drawLine(17.2f * u, 6.8f * u, 6.8f * u, 17.2f * u, strokePaint)
        }

        private fun drawConfirm(canvas: Canvas, u: Float) {
            strokePaint.strokeWidth = 2.35f * u
            reusablePath.reset()
            reusablePath.moveTo(5.6f * u, 12.6f * u)
            reusablePath.lineTo(10.1f * u, 17.1f * u)
            reusablePath.lineTo(18.6f * u, 7.2f * u)
            canvas.drawPath(reusablePath, strokePaint)
        }

        override fun setAlpha(alpha: Int) {
            strokePaint.alpha = alpha
            fillPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            strokePaint.colorFilter = colorFilter
            fillPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        const val CHANNEL_ID = "hand_bot_floating_bubble_channel"
        const val NOTIFICATION_ID = 4107
        const val ACTION_START = "com.example.action.START_BUBBLE"
        const val ACTION_STOP = "com.example.action.STOP_BUBBLE"

        private const val PREFS_NAME = "hand_bot_bubble_prefs"

        private const val BASE_OVERLAY_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        private const val PRESS_SCALE = 0.88f
        private const val PRESS_ANIM_DURATION_MS = 80L
        private const val CLIPBOARD_FOCUS_FALLBACK_MS = 250L
        private const val OPTIMISTIC_SPINNER_TIMEOUT_MS = 400L

        // Translucent near-black circles & dark teal-bordered value cards.
        private val COLOR_BUBBLE_OPAQUE = Color.parseColor("#0C0E14")
        private val COLOR_BUBBLE_TRANSLUCENT = Color.parseColor("#C20C0E14")
        private val COLOR_CARD_TRANSLUCENT = Color.parseColor("#D40C0E14")
        private val COLOR_ERROR_FILL = Color.parseColor("#DC2A1215")
        private val COLOR_AMBIENT_SHADOW = Color.parseColor("#88000000")
        private val COLOR_TEXT_PRIMARY = Color.parseColor("#F8FAFC")
        private val COLOR_TEXT_SECONDARY = Color.parseColor("#94A3B8")
        private val COLOR_LABEL_TOTP = Color.parseColor("#5EEAD4")
        private val COLOR_LABEL_ROLL = Color.parseColor("#67E8F9")

        // Exact requested ring & icon colors:
        // ☯ teal, 🤖 purple, 🔍 & 📬 cyan, 📨 blue, ❌ red, ✅ green.
        private val ACCENT_TOTP_TEAL = Color.parseColor("#14B8A6")
        private val ACCENT_TEAL_BORDER = Color.parseColor("#14B8A6")
        private val ACCENT_BOT_PURPLE = Color.parseColor("#A855F7")
        private val ACCENT_SEARCH_CYAN = Color.parseColor("#06B6D4")
        private val ACCENT_INBOX_CYAN = Color.parseColor("#06B6D4")
        private val ACCENT_SEND_BLUE = Color.parseColor("#3B82F6")
        private val ACCENT_CANCEL = Color.parseColor("#EF4444")
        private val ACCENT_CONFIRM = Color.parseColor("#10B981")

        fun start(context: Context) {
            val intent = Intent(context, FloatingBubbleService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingBubbleService::class.java))
        }
    }
}
