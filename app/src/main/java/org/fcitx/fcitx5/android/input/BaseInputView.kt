/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.animation.OvershootInterpolator
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePrefs
import org.fcitx.fcitx5.android.input.candidates.gloss.ChineseEnglishGlossLookup
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.utils.item
import org.fcitx.fcitx5.android.utils.navbarFrameHeight
import splitties.dimensions.dp
import splitties.resources.styledColor
import kotlin.math.max
import kotlin.math.min

abstract class BaseInputView(
    val service: FcitxInputMethodService,
    val fcitx: FcitxConnection,
    val theme: Theme
) : ConstraintLayout(service) {

    /**
     * Update UI (from cached events in FcitxAPI) to match fcitx's state, before ready to receive real events
     */
    protected abstract fun onStartHandleFcitxEvent()

    protected abstract fun handleFcitxEvent(it: FcitxEvent<*>)

    private var eventHandlerJob: Job? = null

    private fun setupFcitxEventHandler() {
        eventHandlerJob = service.lifecycleScope.launch {
            fcitx.runImmediately { eventFlow }.collect {
                handleFcitxEvent(it)
            }
        }
    }

    var handleEvents = false
        set(value) {
            field = value
            if (field) {
                onStartHandleFcitxEvent()
                if (eventHandlerJob == null) {
                    setupFcitxEventHandler()
                }
            } else {
                eventHandlerJob?.cancel()
                eventHandlerJob = null
            }
        }

    private fun triggerCandidateAction(idx: Int, actionIdx: Int) {
        fcitx.runIfReady { triggerCandidateAction(idx, actionIdx) }
    }

    private var candidateActionMenu: PopupMenu? = null

    private val glossPopupHandler = Handler(Looper.getMainLooper())
    private var candidateGlossPopup: PopupWindow? = null
    /** True between long-press and finger-up / lock; false when locked for scrolling. */
    private var candidateGlossIsHover: Boolean = false
    private var candidateGlossLocked: Boolean = false
    private var candidateGlossAutoDismissRunnable: Runnable? = null
    private var candidateGlossGestureHost: CustomGestureView? = null
    private var candidateGlossFullStyled: CharSequence? = null
    private var candidateGlossAnchor: View? = null
    private var candidateGlossXOff = 0
    private var candidateGlossYOff = 0
    private var glossPopupWrap: FrameLayout? = null
    private var glossPopupScroll: ScrollView? = null
    private var glossPopupContent: TextView? = null
    private var glossPopupClose: TextView? = null

    fun dismissCandidateGlossPopup() {
        candidateGlossAutoDismissRunnable?.let { glossPopupHandler.removeCallbacks(it) }
        candidateGlossAutoDismissRunnable = null
        candidateGlossGestureHost?.onLongPressReleaseListener = null
        candidateGlossGestureHost?.onLongPressSwipeUpListener = null
        candidateGlossGestureHost = null
        candidateGlossFullStyled = null
        candidateGlossAnchor = null
        candidateGlossIsHover = false
        candidateGlossLocked = false
        glossPopupWrap = null
        glossPopupScroll = null
        glossPopupContent = null
        glossPopupClose = null
        val p = candidateGlossPopup
        candidateGlossPopup = null
        p?.setOnDismissListener(null)
        p?.dismiss()
    }

    /** Dismiss glossary popup when preedit / composition / candidates change (typing). */
    fun dismissCandidateGlossOnInputChange() {
        if (candidateGlossPopup != null) {
            dismissCandidateGlossPopup()
        }
    }

    /** Call when a candidate row is recycled so the popup cannot stick to a stale anchor. */
    fun notifyCandidateGlossAnchorRecycled(anchor: View) {
        (anchor as? CustomGestureView)?.apply {
            onLongPressReleaseListener = null
            onLongPressSwipeUpListener = null
        }
        if (candidateGlossGestureHost === anchor) {
            candidateGlossGestureHost = null
        }
        if (candidateGlossAnchor === anchor) {
            dismissCandidateGlossPopup()
        }
    }

    /** Centers horizontally on the anchor; stacks above the candidate (same basis as [PopupWindow.showAsDropDown]). */
    private fun computeGlossPopupOffsets(anchor: View, popupWidth: Int, popupHeight: Int): Pair<Int, Int> {
        val xoff = (anchor.width - popupWidth) / 2
        val yoff = -anchor.height - popupHeight - dp(4)
        return xoff to yoff
    }

    private fun lockCandidateGlossPopupFromSwipe() {
        val popup = candidateGlossPopup ?: return
        val anchor = candidateGlossAnchor ?: return
        val full = candidateGlossFullStyled ?: return
        val wrap = glossPopupWrap ?: return
        val scroll = glossPopupScroll ?: return
        val content = glossPopupContent ?: return
        val close = glossPopupClose ?: return
        if (!candidateGlossIsHover || candidateGlossLocked) return

        candidateGlossGestureHost?.onLongPressReleaseListener = null
        candidateGlossGestureHost?.onLongPressSwipeUpListener = null
        candidateGlossGestureHost = null

        candidateGlossAutoDismissRunnable?.let { glossPopupHandler.removeCallbacks(it) }
        candidateGlossAutoDismissRunnable = null

        InputFeedbacks.hapticFeedback(anchor, longPress = true)

        val maxW = (resources.displayMetrics.widthPixels * 0.88f).toInt()
        // Locked card: never taller than half the screen (including × header).
        val maxPopupH = (resources.displayMetrics.heightPixels * 0.5f).toInt()
        val headerH = dp(36)
        val padH = dp(14)
        val padV = dp(10)
        val textSp = when {
            full.length > 2500 -> 10.5f
            full.length > 1200 -> 11.5f
            else -> 13f
        }
        content.text = full
        content.setPadding(padH, padV, padH, padV)
        content.textSize = textSp
        close.visibility = View.VISIBLE
        close.contentDescription = context.getString(R.string.close_gloss_popup)
        close.setOnClickListener { dismissCandidateGlossPopup() }

        content.measure(
            MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val scrollMaxH = (maxPopupH - headerH).coerceAtLeast(dp(80))
        val scrollH = min(content.measuredHeight, scrollMaxH).coerceAtLeast(1)

        scroll.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            scrollH,
        ).apply { topMargin = headerH }
        scroll.isVerticalScrollBarEnabled = true
        scroll.isScrollbarFadingEnabled = false

        wrap.measure(
            MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(headerH + scrollH, MeasureSpec.EXACTLY),
        )

        popup.width = wrap.measuredWidth
        popup.height = wrap.measuredHeight
        popup.isTouchable = true
        popup.isOutsideTouchable = true
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val (ox, oy) = computeGlossPopupOffsets(anchor, popup.width, popup.height)
        candidateGlossXOff = ox
        candidateGlossYOff = oy
        popup.update(anchor, ox, oy, popup.width, popup.height)

        candidateGlossIsHover = false
        candidateGlossLocked = true

        wrap.translationY = dp(20).toFloat()
        wrap.animate()
            .translationY(0f)
            .setDuration(280)
            .setInterpolator(OvershootInterpolator(1.05f))
            .start()
    }

    private fun showCandidateGlossPopup(
        anchor: View,
        hoverText: CharSequence,
        fullStyled: CharSequence,
        gestureHost: CustomGestureView?,
    ) {
        dismissCandidateGlossPopup()

        val maxW = (resources.displayMetrics.widthPixels * 0.88f).toInt()
        val maxHoverCap = (resources.displayMetrics.heightPixels * 0.50f).toInt()
        val padH = dp(12)
        val padV = dp(8)

        val content = TextView(context).apply {
            text = hoverText
            textSize = 12.5f
            setPadding(padH, padV, padH, padV)
            maxWidth = maxW
            gravity = Gravity.START
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
            addView(
                content,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        val close = TextView(context).apply {
            text = "×"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(theme.popupTextColor)
            alpha = 0.85f
            visibility = View.GONE
        }
        val wrap = FrameLayout(context).apply {
            val bg = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(theme.popupBackgroundColor)
            }
            background = bg
            elevation = dp(6).toFloat()
            addView(
                scroll,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            addView(close, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END))
        }

        content.measure(
            MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val naturalH = content.measuredHeight
        val scrollH = min(naturalH, maxHoverCap).coerceAtLeast(1)
        scroll.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            scrollH,
        )
        scroll.isVerticalScrollBarEnabled = naturalH > maxHoverCap

        wrap.measure(
            MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(scrollH, MeasureSpec.EXACTLY),
        )

        val popup = PopupWindow(
            wrap,
            min(wrap.measuredWidth, maxW),
            wrap.measuredHeight,
            false,
        ).apply {
            isTouchable = false
            isOutsideTouchable = false
            isClippingEnabled = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        }

        glossPopupWrap = wrap
        glossPopupScroll = scroll
        glossPopupContent = content
        glossPopupClose = close
        candidateGlossFullStyled = fullStyled
        candidateGlossAnchor = anchor
        candidateGlossIsHover = true
        candidateGlossLocked = false

        popup.setOnDismissListener {
            candidateGlossAutoDismissRunnable?.let { glossPopupHandler.removeCallbacks(it) }
            candidateGlossAutoDismissRunnable = null
            if (candidateGlossPopup === popup) {
                dismissCandidateGlossPopup()
            }
        }

        candidateGlossPopup = popup
        val (hx, hy) = computeGlossPopupOffsets(anchor, popup.width, popup.height)
        candidateGlossXOff = hx
        candidateGlossYOff = hy
        popup.showAsDropDown(anchor, hx, hy)

        if (gestureHost != null) {
            candidateGlossGestureHost = gestureHost
            gestureHost.onLongPressReleaseListener = {
                if (candidateGlossIsHover && !candidateGlossLocked && candidateGlossPopup != null) {
                    dismissCandidateGlossPopup()
                }
            }
            gestureHost.onLongPressSwipeUpListener = {
                lockCandidateGlossPopupFromSwipe()
            }
        } else {
            candidateGlossAutoDismissRunnable = Runnable { dismissCandidateGlossPopup() }
            glossPopupHandler.postDelayed(candidateGlossAutoDismissRunnable!!, 8000L)
        }
    }

    /**
     * Long-press on a candidate: one CC-CEDICT [PopupWindow] (compact hover text). Release dismisses.
     * Swipe up on the candidate while holding animates that same popup into “locked” mode (full entry,
     * scrollable, × / outside tap). If the CE gloss toggle is off or there is no entry, shows the
     * usual candidate action menu.
     */
    fun showCandidateLongPressUi(idx: Int, text: String, anchor: View, gestureHost: CustomGestureView? = null) {
        if (ChineseEnglishGlossLookup.shouldLookup(ChineseEnglishGlossLookup.currentIme)) {
            val hover = ChineseEnglishGlossLookup.lookupHoverSummaryStyled(text, theme)
            val full = ChineseEnglishGlossLookup.lookupLongPressCardStyled(text, theme)
            if (!hover.isNullOrEmpty() || !full.isNullOrEmpty()) {
                InputFeedbacks.hapticFeedback(anchor, longPress = true)
                val hoverText = hover ?: full!!
                val fullText = full ?: hoverText
                showCandidateGlossPopup(
                    anchor,
                    hoverText,
                    fullText,
                    gestureHost ?: anchor as? CustomGestureView,
                )
                return
            }
        }
        showCandidateActionMenu(idx, text, anchor)
    }

    fun showCandidateActionMenu(idx: Int, text: String, view: View) {
        candidateActionMenu?.dismiss()
        candidateActionMenu = null
        service.lifecycleScope.launch {
            val actions = fcitx.runOnReady { getCandidateActions(idx) }
            if (actions.isEmpty()) return@launch
            InputFeedbacks.hapticFeedback(view, longPress = true)
            candidateActionMenu = PopupMenu(context, view).apply {
                menu.add(buildSpannedString {
                    bold {
                        color(context.styledColor(android.R.attr.colorAccent)) {
                            append(text)
                        }
                    }
                }).apply {
                    isEnabled = false
                }
                actions.forEach { action ->
                    menu.item(action.text) {
                        triggerCandidateAction(idx, action.id)
                    }
                }
                setOnDismissListener {
                    candidateActionMenu = null
                }
                show()
            }
        }
    }

    private val navbarBackground by ThemeManager.prefs.navbarBackground

    protected fun getNavBarBottomInset(windowInsets: WindowInsets): Int {
        if (navbarBackground != ThemePrefs.NavbarBackground.Full) {
            return 0
        }
        val insets = WindowInsetsCompat.toWindowInsetsCompat(windowInsets)
        // use navigation bar insets when available
        val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
        // in case navigation bar insets goes wrong (eg. on LineageOS 21+ with gesture navigation)
        // use mandatory system gesture insets
        val mandatory = insets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures())
        var insetsBottom = max(navBars.bottom, mandatory.bottom)
        if (insetsBottom <= 0) {
            // check system gesture insets and fallback to navigation_bar_frame_height just in case
            val gesturesBottom = insets.getInsets(WindowInsetsCompat.Type.systemGestures()).bottom
            if (gesturesBottom > 0) {
                insetsBottom = max(gesturesBottom, context.navbarFrameHeight())
            }
        }
        return insetsBottom
    }

    private val ignoreSystemWindowInsets by AppPrefs.getInstance().advanced.ignoreSystemWindowInsets

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (ignoreSystemWindowInsets) {
            // suppress view's own onApplyWindowInsets
            setOnApplyWindowInsetsListener { _, insets -> insets }
        } else {
            // on API 35+, we must call requestApplyInsets() manually after replacing views,
            // otherwise View#onApplyWindowInsets won't be called. ¯\_(ツ)_/¯
            requestApplyInsets()
        }
    }

    override fun onDetachedFromWindow() {
        dismissCandidateGlossPopup()
        handleEvents = false
        super.onDetachedFromWindow()
    }
}
