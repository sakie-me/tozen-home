package app.sakixi

import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityNodeProvider

/**
 * Screen reader (TalkBack) support for hand-drawn views.
 *
 * Both apps draw their own lists, tiles and keypad: to Android that is just a picture.
 * Here each view describes BEHIND THE SCENES what sits where ("row 3, Firefox", "Wi-Fi, on").
 * Nothing is drawn and nothing moves on screen: without a screen reader, all of this does nothing.
 * Same idea as Android's standard helper (ExploreByTouchHelper), written here to add no dependency.
 */
class Zone(
    val bounds: RectF,                       // where it is, in view pixels
    val text: String,                        // what the screen reader says
    val onTap: (() -> Unit)? = null,         // double tap
    val onLongPress: (() -> Unit)? = null,
    val checked: Boolean? = null,            // switch: on / off
    val isHeading: Boolean = false,          // heading (navigation by headings)
    val longPressLabel: String? = null,      // what the long press does, spoken by the reader
    val value: Float? = null,                // slider (0 to 1): brightness, volume
    val adjust: ((Int) -> Unit)? = null,     // slider: +1 / -1 (swipe up or down with TalkBack)
)

class Accessible(
    private val view: View,
    private val zones: () -> List<Zone>,
    /** Scroll requested by the screen reader (+1 / -1); returns true if it happened. null: not scrollable. */
    private val scroll: ((Int) -> Boolean)? = null,
) : AccessibilityNodeProvider() {
    private val am = view.context.getSystemService(AccessibilityManager::class.java)
    private var focused = NONE
    private var hovered = NONE
    private var cache: List<Zone> = emptyList()
    private var sendPending = false

    private fun list(): List<Zone> { cache = zones(); return cache }

    override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
        if (id == View.NO_ID) {
            val info = AccessibilityNodeInfo(view)
            view.onInitializeAccessibilityNodeInfo(info)
            list().indices.forEach { info.addChild(view, it) }
            scroll?.let {
                info.isScrollable = true
                info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD)
                info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD)
            }
            return info
        }
        val z = cache.getOrNull(id) ?: list().getOrNull(id) ?: return null
        val info = AccessibilityNodeInfo(view, id)
        info.setParent(view)
        info.packageName = view.context.packageName
        info.className = when { z.value != null -> "android.widget.SeekBar"; z.checked != null -> "android.widget.Switch"; z.onTap != null -> "android.widget.Button"; else -> "android.widget.TextView" }
        z.value?.let {
            info.rangeInfo = AccessibilityNodeInfo.RangeInfo(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 100f, it * 100f)
            info.isFocusable = true
            info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD); info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
        info.contentDescription = z.text
        info.isEnabled = true
        info.isVisibleToUser = true
        info.isFocusable = z.onTap != null
        info.isHeading = z.isHeading
        z.checked?.let { info.isCheckable = true; info.isChecked = it }
        if (z.onTap != null) { info.isClickable = true; info.addAction(AccessibilityAction.ACTION_CLICK) }
        if (z.onLongPress != null) {
            info.isLongClickable = true
            info.addAction(AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, z.longPressLabel))
        }
        if (focused == id) { info.isAccessibilityFocused = true; info.addAction(AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS) }
        else info.addAction(AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
        val r = Rect(); z.bounds.roundOut(r)
        val pos = IntArray(2); view.getLocationOnScreen(pos)
        r.offset(pos[0], pos[1])
        info.setBoundsInScreen(r)
        return info
    }

    override fun performAction(id: Int, action: Int, args: Bundle?): Boolean {
        if (id == View.NO_ID) {
            return when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> scroll?.invoke(1)?.also { if (it) contentChanged() } ?: false
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> scroll?.invoke(-1)?.also { if (it) contentChanged() } ?: false
                else -> view.performAccessibilityAction(action, args)
            }
        }
        val z = cache.getOrNull(id) ?: return false
        return when (action) {
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                if (focused == id) return false
                val before = focused; focused = id
                if (before != NONE) send(before, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED); true
            }
            AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                if (focused != id) return false
                focused = NONE; send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED); true
            }
            AccessibilityNodeInfo.ACTION_CLICK -> z.onTap?.let { it(); send(id, AccessibilityEvent.TYPE_VIEW_CLICKED); true } ?: false
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> z.onLongPress?.let { it(); send(id, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED); true } ?: false
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> z.adjust?.let { it(1); view.postDelayed({ valueChanged(id) }, 120); true } ?: false
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> z.adjust?.let { it(-1); view.postDelayed({ valueChanged(id) }, 120); true } ?: false
            else -> false
        }
    }

    /** Call from dispatchHoverEvent: in explore-by-touch, the sliding finger "hovers" over the zones. */
    fun hover(e: MotionEvent): Boolean {
        if (!am.isEnabled || !am.isTouchExplorationEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val i = list().indexOfFirst { it.bounds.contains(e.x, e.y) }
                setHovered(i)
                return i != NONE
            }
            MotionEvent.ACTION_HOVER_EXIT -> { if (hovered != NONE) { setHovered(NONE); return true } }
        }
        return false
    }

    private fun setHovered(i: Int) {
        if (i == hovered) return
        val before = hovered; hovered = i
        send(i, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
        send(before, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
    }

    /** Call at the start of onDraw: if what is described REALLY changed (text, state, position), the screen
     *  reader re-reads, at most 4 times a second. An animation that changes nothing does not disturb it. */
    private var signature = 0
    fun checkForChanges() {
        if (sendPending || !am.isEnabled) return
        sendPending = true
        view.postDelayed({
            sendPending = false
            val sig = list().fold(17) { h, z -> 31 * h + z.text.hashCode() + 7 * (z.checked?.hashCode() ?: 0) + 13 * ((z.value ?: 0f) * 100).toInt() + 3 * z.bounds.top.toInt() }
            if (sig != signature) { signature = sig; contentChanged() }
        }, 250)
    }

    private fun contentChanged() {
        if (!am.isEnabled) return
        val ev = AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        ev.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
        view.onInitializeAccessibilityEvent(ev)
        view.parent?.requestSendAccessibilityEvent(view, ev)
    }

    /** Makes the screen reader speak a sentence (a change that is not touched: incoming call, digit typed…). */
    fun announce(text: String) { if (am.isEnabled) view.announceForAccessibility(text) }

    /** Slider moved: the reader says the new value. */
    private fun valueChanged(id: Int) {
        val z = list().getOrNull(id) ?: return
        z.value?.let { announce("${Math.round(it * 100)} %") }
    }

    private fun send(id: Int, type: Int) {
        if (id == NONE || !am.isEnabled) return
        val z = cache.getOrNull(id) ?: return
        val ev = AccessibilityEvent(type)
        ev.setSource(view, id)
        ev.packageName = view.context.packageName
        ev.className = "android.view.View"
        ev.contentDescription = z.text
        z.checked?.let { ev.isChecked = it }
        view.parent?.requestSendAccessibilityEvent(view, ev)
    }

    companion object { const val NONE = -1 }
}

/**
 * What is covered no longer exists for the screen reader: a panel, OPTIONS, a contact card… laid on top
 * hide from the reader what is underneath (otherwise it would read the home screen hidden behind the panel).
 * `covers`: the layers that cover everything below them when visible.
 */
fun hideCovered(root: android.view.ViewGroup, covers: List<View>) {
    root.viewTreeObserver.addOnGlobalLayoutListener {
        var covered = false
        for (i in root.childCount - 1 downTo 0) {
            val v = root.getChildAt(i)
            val wanted = if (covered) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            if (v.importantForAccessibility != wanted) v.importantForAccessibility = wanted
            if (v.visibility == View.VISIBLE && v in covers) covered = true
        }
    }
}
