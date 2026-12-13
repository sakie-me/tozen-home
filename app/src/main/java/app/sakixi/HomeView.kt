package app.sakixi

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.exp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The whole home screen, drawn by hand: clock, date, accent line, numbered list, drum.
 * All touch handling lives here (drum, rows, pull down for search).
 */
@SuppressLint("ViewConstructor")
class HomeView(
    context: Context,
    private val root: MutableList<Entry>,
    private val mono: Typeface,
    private val monoLight: Typeface,
    private val isInstalled: (Entry) -> Boolean,
    private val onLaunch: (Entry) -> Unit,
    private val onOpenSearch: () -> Unit,
    private val onOpenTailscale: () -> Unit,
    private val isShizukuRunning: () -> Boolean,
    private val onOpenShizuku: () -> Unit,
    private val onStatusGridTap: () -> Unit,
    private val onOpenWeather: () -> Unit,
    private val onEdit: (Int) -> Unit,
    private val onAdd: () -> Unit,
) : View(context) {

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d
    /** Text size following Android's setting, capped at +30 % (see FontScale). */
    private fun sp(v: Float) = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    var time = "00:00"
        set(v) { field = v; invalidate() }
    var date = ""
        set(v) { field = v; invalidate() }
    /** Unread count per package (notification access). A folder shows the sum of its content. */
    var badges: Map<String, Int> = emptyMap()
        set(v) { field = v; invalidate() }
    /** What is playing (Spotify…), right of the weather. null = nothing. */
    var nowPlaying: NowPlaying? = null
        set(v) { field = v; invalidate() }
    /** 0 = play/pause, 1 = next track, 2 = open the playing app. */
    var onPlayerTap: (Int) -> Unit = {}
    private var playerStartX = 0f     // player touch zones, set while drawing
    private var pauseX = 0f
    private var nextX = 0f
    private val pBadge = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(13f); letterSpacing = 0.04f; color = Palette.ACCENT }
    private fun badge(en: Entry): Int =
        en.children?.sumOf { badges[it.pkg] ?: 0 } ?: (badges[en.pkg] ?: 0)

    /** Next calendar event, on a line under the weather. null = nothing (the line stays empty). */
    var nextEvent: CalendarEvent? = null
    // Access not granted yet: a quiet invite takes the weather or event spot.
    // Android asks only when it is tapped (never at startup).
    var weatherInvite: String? = null
    var calendarInvite: String? = null
    var notificationsInvite: String? = null   // shown where the music player would be
    /** 0 = weather, 1 = calendar, 2 = notifications. */
    var onInviteTap: (Int) -> Unit = {}
        set(v) { field = v; invalidate() }
    var onOpenEvent: (CalendarEvent) -> Unit = {}
    /*
     * TOP STACK: clock, status grid, weather, player and event hang under the top of the clock.
     * A row DISABLED in OPTIONS frees its space and everything below moves up, list included.
     * A row that is only empty (not loaded yet, nothing in the calendar) KEEPS its space: nothing jumps while loading.
     * Line 1: weather left, player right; without weather, the event takes the left of this line.
     * Line 2: the event, only when the weather is shown.
     */
    private var showWeather = true
    private var showCalendar = true
    private var showPlayer = true
    fun setTopRows(weather: Boolean, calendar: Boolean, player: Boolean) {
        if (weather == showWeather && calendar == showCalendar && player == showPlayer) return
        showWeather = weather; showCalendar = calendar; showPlayer = player
        updateListTop(); invalidate()
    }
    private val eventOnLine1 get() = !showWeather
    private val eventY get() = if (eventOnLine1) weatherY else weatherY + dp(26f)

    var weather: Weather? = null           // null = nothing to show (Breezy missing, no data yet)
        set(v) { field = v; invalidate() }
    var deviceState: DeviceState? = null   // null = not read yet: no alert
        set(v) { field = v; invalidate() }
    private val tailscaleDown get() = deviceState?.tailscale == false

    /** Open folder (e.g. BANKS): the list shows its content. null = main list. */
    var folder: Entry? = null
        private set
    private fun isVisible(e: Entry): Boolean = if (e.isFolder) e.children!!.any { isVisible(it) } else isInstalled(e)
    private val rootView = VisibleEntries(root, ::isVisible)
    private var folderView: VisibleEntries? = null
    /** The list shown now (main list or open folder), only entries whose app is installed (see VisibleEntries). */
    val entries: MutableList<Entry> get() = folder?.let { f -> folderView?.takeIf { it.backing === f.children } ?: VisibleEntries(f.children!!, ::isVisible).also { folderView = it } } ?: rootView

    // Main list position when entering a folder: restored exactly on the way out.
    private var scrollBeforeFolder = 0f

    fun openFolder(f: Entry) {
        if (folder == null) scrollBeforeFolder = scroll
        stop()
        folder = f; scroll = 0f
        listChanged()
        slideList(+1f, 160)
    }
    fun closeFolder(animate: Boolean = true) {
        if (folder == null) return
        if (animate) performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)   // same tick as opening
        folder = null
        stop()
        scroll = scrollBeforeFolder
        listChanged()
        if (animate) slideList(-1f, 130)
    }

    // Folder transition: the list slides 28 dp and fades in, fast.
    // Open = from the right; back = from the left. Exit is faster.
    private var listEnter = 1f
    private var enterDirection = 1f
    private var listAnim: android.animation.ValueAnimator? = null
    private fun slideList(direction: Float, duration: Long) {
        listAnim?.cancel()
        enterDirection = direction
        listAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = EASE_OUT
            addUpdateListener { listEnter = it.animatedValue as Float; invalidate() }
            start()   // honours Android's "remove animations" setting
        }
    }

    /** Vertical centre of row i on screen (so editing opens from the touched row). */
    fun rowCenterY(i: Int): Float = listTop + i * rowH - visibleScroll + rowH / 2f

    /** Installed? (re-read on every return home). Not installed = nothing to restart. */
    var tailscaleInstalled = false
    var shizukuInstalled = false
    /** What needs restarting (typically after a reboot). Empty = no alert line. */
    private fun toRestart(): List<Pair<String, () -> Unit>> = if (folder != null) emptyList() else buildList {
        if (tailscaleDown && tailscaleInstalled) add("TAILSCALE" to onOpenTailscale)
        if (deviceState != null && shizukuInstalled && !isShizukuRunning()) add("SHIZUKU" to onOpenShizuku)
    }
    /** Touch zones of the alert words (x start, x end), rebuilt on every draw. */
    private val alertZones = mutableListOf<Triple<Float, Float, () -> Unit>>()

    // --- Paints
    private val pTime = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.TEXT; typeface = monoLight; textSize = dp(68f); letterSpacing = -0.04f
    }
    private val pDate = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.TEXT_SECONDARY; typeface = mono; textSize = sp(13f); letterSpacing = 0.12f
    }
    private val pUnderline = Paint().apply { color = Palette.ACCENT_LINE }
    private val pNumber = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textSize = sp(14f) }
    private val pLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textSize = sp(18f); letterSpacing = 0.06f }
    private val pPressed = Paint().apply { color = Palette.PRESSED }
    private val pDrum = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textAlign = Paint.Align.CENTER }
    private val pDrumBar = Paint().apply { color = Palette.ACCENT_LINE; strokeWidth = dp(1.5f) }
    // Status grid icons: thin strokes, sharp corners
    private val pIcon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1.5f)
        strokeCap = Paint.Cap.SQUARE; strokeJoin = Paint.Join.MITER
    }
    private val pIconFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pIconText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = mono; textSize = dp(14f); textAlign = Paint.Align.CENTER; letterSpacing = 0.04f
    }
    private val pAlert = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = mono; textSize = sp(12f); letterSpacing = 0.12f; color = Palette.ACCENT
    }
    private val path = Path()

    // --- Geometry (computed from the screen size)
    private val margin = dp(28f)
    private val weatherY get() = dp(194f)   // weather baseline, between the accent line and the list
    private val pInfo = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(13f); letterSpacing = 0.06f }
    private val pWeatherIcon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1.3f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private var listTop = 0f
    private var compact = false
    /** List top: its base position, minus 26 dp per top row disabled in OPTIONS. */
    private fun updateListTop() {
        val lines = (if (showWeather || showCalendar || showPlayer) 1 else 0) + (if (showWeather && showCalendar) 1 else 0)
        listTop = dp(if (compact) 256f else 272f) - dp(26f) * (2 - lines)
        alertTextY = listTop - dp(if (compact) 10f else 20f)
    }
    private var alertTextY = 0f     // baseline of "‹ FOLDER" / RESTART, just above the list
    private var listBottom = 0f     // bottom of the visible list area
    private val rowH = dp(54f)
    private var drumZoneX = 0f      // right of this x: the drum, up to the edge
    private var drumCenterX = 0f
    /** The drum always sits level with the lit row (it moves down with it at the end of the list). */
    private val drumCenterY get() = readingY
    private val step = dp(46f)          // gap between two drum numbers
    private val radius = step * 2.3f    // drum cylinder radius

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        // Short screen (under 720 dp): the list moves up close to the event line;
        // "‹ FOLDER" / RESTART keeps just enough room never to touch it.
        compact = h / resources.displayMetrics.density < 720f
        updateListTop()
        // Narrow screen: the clock shrinks just enough to keep 24 dp before the status grid
        // (3 columns of 40 dp on the right). Pixel 8: 68 dp, unchanged.
        pTime.textSize = dp(68f)
        val timeRoom = (w - margin - dp(120f) - dp(24f)) - (margin - dp(3f))
        val timeWidth = pTime.measureText("00:00")
        if (timeWidth > timeRoom) pTime.textSize = dp(68f) * timeRoom / timeWidth
        listBottom = h - dp(40f)
        drumZoneX = w - dp(120f)
        drumCenterX = w - dp(58f)
        listChanged()
    }

    /*
     * ONE WHEEL: a single state, the list position.
     * The reading line is the list's first row; the row on it is lit and its number sits in the drum's centre.
     * Scrolling the list or turning the drum moves the same thing.
     * On release the list eases onto a row; at the ends, a spring bounce.
     */
    /** Reading line: top of the list, except at the end where it moves down onto the last rows. */
    private val readingY get() = listTop + (scroll - visibleScroll) + rowH / 2f

    /** Brings a row onto the reading line and flashes it briefly. */
    private var flashRow = -1
    private var flash = 0f
    private var flashAnim: android.animation.ValueAnimator? = null
    fun highlight(i: Int) {
        listChanged(i)
        flashRow = i
        flashAnim?.cancel()
        flashAnim = android.animation.ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 1400; startDelay = 150; interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { flash = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    var onOpenClock: () -> Unit = {}
    var onOpenCalendar: () -> Unit = {}

    /** Call after any list change (add, remove, move). */
    fun listChanged(selected: Int = -1) {
        if (selected in entries.indices) scroll = selected * rowH
        if (!flinging) scroll = (Math.round(scroll / rowH) * rowH).coerceIn(0f, maxScroll)
        lastSelection = selection
        invalidate()
    }

    // --- State: scroll in pixels. Row i is on the reading line when scroll = i × rowH.
    private var scroll = 0f
    private val rowCount get() = entries.size + 1          // + the "+ ADD" row
    private val maxScroll get() = rowH * maxOf(0, entries.size - 1)
    /** Real max scroll of the list: its bottom ("+ ADD") reaches the screen bottom, never empty space. */
    private val maxListScroll get() = maxOf(0f, rowH * rowCount - (listBottom - listTop))
    /**
     * On-screen list offset, derived from the wheel position (scroll). While the list can scroll, it scrolls;
     * at its end it stops and the lit row moves down instead (readingY). Overscroll (bounces) passes through.
     */
    private val visibleScroll get() = when {
        scroll < 0f -> scroll
        scroll > maxScroll -> minOf(maxScroll, maxListScroll) + (scroll - maxScroll)
        else -> minOf(scroll, maxListScroll)
    }
    val selection get() = Math.round(scroll / rowH).coerceIn(0, maxOf(0, entries.size - 1))
    /** The drum follows the list, overscroll included (it bounces with it). */
    private val drumOffset get() = scroll / rowH * step
    private var lastSelection = 0
    private var lastTick = 0L

    // Custom physics: friction while flinging (no braking near the edge), then a soft snap onto the target row;
    // past an end, a firm spring brings it back quickly.
    private var velocity = 0f          // px/s, positive = list moves forward (rows go up)
    private var flinging = false
    private var lastFrame = 0L
    private var target = Float.NaN     // snap target (px), NaN = not chosen yet
    private val FRICTION = 2.2f        // higher = stops sooner (per second)
    private val OMEGA = 22f            // end spring stiffness (rad/s)
    private val OMEGA_SNAP = 14f       // row snap stiffness: softer
    private val SNAP_VELOCITY get() = dp(380f)   // below this: pick the row and snap

    private fun fling(v: Float) {
        velocity = v; target = Float.NaN; flinging = true; lastFrame = System.nanoTime()
        postInvalidateOnAnimation()
    }
    private fun stop() { flinging = false; velocity = 0f; target = Float.NaN }

    /** Brings row i onto the reading line, smoothly. */
    private fun scrollTo(i: Int) {
        velocity = 0f; target = (i * rowH).coerceIn(0f, maxScroll); flinging = true; lastFrame = System.nanoTime()
        postInvalidateOnAnimation()
    }

    private fun spring(to: Float, omega: Float, dt: Float): Boolean {
        val x = scroll - to
        velocity += (-omega * omega * x - 2f * omega * velocity) * dt
        scroll += velocity * dt
        if (abs(scroll - to) < 0.5f && abs(velocity) < 15f) { scroll = to; stop(); return true }
        return false
    }

    /** One physics step, per frame. */
    private fun physicsStep() {
        val now = System.nanoTime()
        val dt = ((now - lastFrame) / 1e9f).coerceIn(0f, 0.033f)
        lastFrame = now
        val edge = when { scroll < 0f -> 0f; scroll > maxScroll -> maxScroll; else -> Float.NaN }
        if (!edge.isNaN()) { target = Float.NaN; spring(edge, OMEGA, dt); return }
        if (target.isNaN()) {
            if (abs(velocity) > SNAP_VELOCITY) {
                velocity *= exp(-FRICTION * dt)
                scroll += velocity * dt
                return
            }
            // Target row: where the remaining momentum would naturally end.
            target = (Math.round((scroll + velocity / FRICTION) / rowH) * rowH).coerceIn(0f, maxScroll)
        }
        spring(target, OMEGA_SNAP, dt)
    }

    /** Haptic tick for each row crossing the reading line (rate-limited, no buzzing). */
    private fun tickIfMoved() {
        val s = selection
        if (s != lastSelection) {
            lastSelection = s
            val now = System.currentTimeMillis()
            if (now - lastTick > 28) {
                lastTick = now
                performHapticFeedback(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK)
            }
        }
    }

    override fun computeScroll() {
        if (flinging) {
            physicsStep()
            tickIfMoved()
            postInvalidateOnAnimation()
        }
    }

    // --- Touch
    private val slop = maxOf(ViewConfiguration.get(context).scaledTouchSlop.toFloat(), dp(10f))
    private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity
    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var moved = false
    private var onDrum = false
    private var held = false
    private var pressedRow = -1
    // The touched row lights up only after 60 ms without movement, or it flickers at every scroll start.
    // A quick tap still lights it on release.
    private var pressShown = false
    private val shownPressedRow get() = if (pressShown) pressedRow else -1
    private val showPress = Runnable { if (!moved && pressedRow >= 0) { pressShown = true; invalidate() } }
    private var searchOpened = false
    private var scrollAtDown = 0f
    private var aboveList = false     // gesture started above the list

    private fun rowAt(y: Float): Int {
        if (y < listTop || y > listBottom) return -1
        val i = Math.floor(((y - listTop + visibleScroll) / rowH).toDouble()).toInt()
        return if (i in 0..entries.size) i else -1   // entries.size = the "+ ADD" row
    }

    /** Long press on the clock = OPTIONS. */
    var onOpenOptions: () -> Unit = {}
    private val clockLongPress = Runnable {
        if (!moved) { longPressDone = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); onOpenOptions() }
    }

    // Long press on an entry = edit it (rename, move, remove).
    private var longPressDone = false
    private val rowLongPress = Runnable {
        val i = pressedRow
        if (i in entries.indices && !moved) {
            longPressDone = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            pressedRow = -1
            invalidate()
            onEdit(i)
        }
    }

    private var pointerId = -1

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        // Extra fingers are ignored. If the first finger lifts before the others, the gesture stops
        // (no accidental launch) and the list snaps back.
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) return true
        if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            if (e.getPointerId(e.actionIndex) == pointerId) {
                pointerId = -1; removeCallbacks(rowLongPress); removeCallbacks(clockLongPress); removeCallbacks(showPress)
                held = false; pressedRow = -1; tracker?.recycle(); tracker = null
                fling(0f); invalidate()
            }
            return true
        }
        if (e.actionMasked == MotionEvent.ACTION_UP && pointerId == -1) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stop()                      // the finger catches the list where it is (even mid-bounce)
                pointerId = e.getPointerId(0)
                scrollAtDown = scroll
                tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                downX = e.x; downY = e.y; lastY = e.y
                moved = false; searchOpened = false; held = true
                onDrum = e.x >= drumZoneX &&
                    e.y >= listTop - dp(40f) && e.y <= listBottom
                aboveList = !onDrum && e.y < listTop
                pressedRow = if (!onDrum) rowAt(e.y) else -1
                pressShown = false
                removeCallbacks(showPress)
                if (pressedRow >= 0) postDelayed(showPress, 60)
                longPressDone = false
                removeCallbacks(rowLongPress); removeCallbacks(clockLongPress)
                if (pressedRow in entries.indices)
                    postDelayed(rowLongPress, ViewConfiguration.getLongPressTimeout().toLong())
                // Clock and date: left of the status grid.
                if (aboveList && e.x < width - margin - dp(130f) && e.y in dp(55f)..dp(155f))
                    postDelayed(clockLongPress, ViewConfiguration.getLongPressTimeout().toLong())
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                // Only the first finger is tracked: a second finger does not make the list jump.
                val k = e.findPointerIndex(pointerId)
                if (k < 0) return true
                val ex = e.getX(k); val ey = e.getY(k)
                tracker?.addMovement(e)
                if (!moved && (abs(ex - downX) > slop || abs(ey - downY) > slop)) {
                    moved = true
                    removeCallbacks(rowLongPress); removeCallbacks(clockLongPress)
                    pressedRow = -1
                    invalidate()
                }
                if (onDrum) {
                    // Turning the drum scrolls the list (finger up = forward).
                    if (moved) {
                        scroll = (scroll + (lastY - ey) * rowH / step).coerceIn(0f, maxScroll)
                        tickIfMoved(); invalidate()
                    }
                } else if (aboveList) {
                    // Pull down from the clock area = search.
                    val down = ey - downY
                    if (folder == null && !searchOpened && down > dp(80f) && down > abs(ex - downX) * 1.5f) {
                        searchOpened = true
                        performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                        onOpenSearch()
                    }
                } else if (moved && !searchOpened) {
                    // The list follows the finger.
                    val wanted = scrollAtDown + (downY - ey)
                    // Rubber band at both ends.
                    scroll = when {
                        wanted > maxScroll -> maxScroll + (wanted - maxScroll) * 0.3f
                        wanted < 0f -> wanted * 0.45f
                        else -> wanted
                    }
                    tickIfMoved()
                    // Pull down with the list already at the top = search (main list only, never in a folder).
                    // "Already at the top" so a big scroll back up never opens it by surprise.
                    if (folder == null && !searchOpened && scrollAtDown <= 1f && scroll < -dp(45f) &&
                        ey - downY > abs(ex - downX) * 1.5f) {
                        searchOpened = true
                        scroll = 0f; stop()
                        performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)   // threshold crossed: felt in the finger
                        onOpenSearch()
                    }
                    invalidate()
                }
                lastY = ey
            }
            MotionEvent.ACTION_UP -> {
                held = false
                removeCallbacks(rowLongPress); removeCallbacks(clockLongPress)
                if (longPressDone) {
                    longPressDone = false; pressedRow = -1
                    tracker?.recycle(); tracker = null
                    invalidate()
                    return true
                }
                val inGrid = e.x >= width - margin - dp(130f) && e.y in dp(37f)..dp(142f)
                val clockZone = aboveList && !moved && !inGrid && e.x < width - margin - dp(130f)
                if (aboveList && !moved && inGrid) {
                    onStatusGridTap()
                } else if (clockZone && e.y in dp(55f)..dp(122f)) {
                    // Tap the time: Android's clock (alarms, timer, stopwatch). Long press = OPTIONS.
                    performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); onOpenClock()
                } else if (clockZone && e.y in dp(122f)..dp(158f)) {
                    // Tap the date: the calendar, on today.
                    performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); onOpenCalendar()
                } else if (aboveList && !moved && nowPlaying != null && e.y > weatherY - dp(30f) && e.y < weatherY + dp(14f) &&
                    e.x >= playerStartX - dp(8f)) {
                    when {
                        e.x >= nextX - dp(20f) -> { performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); onPlayerTap(1) }
                        e.x >= pauseX - dp(20f) -> { performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); onPlayerTap(0) }
                        else -> onPlayerTap(2)
                    }
                } else if (aboveList && !moved && notificationsInviteVisible && e.y > weatherY - dp(30f) && e.y < weatherY + dp(14f) &&
                    e.x >= notificationsInviteX - dp(8f)) {
                    performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); onInviteTap(2)
                } else if (aboveList && !moved && nextEvent != null && e.y > eventY - dp(16f) && e.y < eventY + dp(10f)) {
                    onOpenEvent(nextEvent!!)
                } else if (aboveList && !moved && nextEvent == null && calendarInvite != null && e.y > eventY - dp(16f) && e.y < eventY + dp(10f) &&
                    e.x < (if (eventOnLine1 && nowPlaying != null) playerStartX - dp(8f) else width - margin - dp(130f))) {
                    performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); onInviteTap(1)
                } else if (aboveList && !moved && weather == null && weatherInvite != null && e.y > weatherY - dp(30f) && e.y < weatherY + dp(10f) &&
                    e.x < (if (nowPlaying != null) playerStartX - dp(8f) else width - margin - dp(130f))) {
                    performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); onInviteTap(0)
                } else if (aboveList && !moved && weather != null && e.y > weatherY - dp(30f) && e.y < weatherY + dp(10f) &&
                    e.x < (if (nowPlaying != null) playerStartX - dp(8f) else width - margin - dp(130f))) {
                    onOpenWeather()
                } else if (aboveList && !moved && folder != null && e.y > listTop - dp(38f) && e.y < listTop) {
                    closeFolder()
                } else if (aboveList && !moved && alertZones.isNotEmpty() &&
                    e.y > listTop - dp(38f) && e.y < listTop) {
                    // The touched word (widened zone); otherwise the first one of the line.
                    (alertZones.firstOrNull { e.x >= it.first && e.x <= it.second } ?: alertZones.first()).third()
                } else if (onDrum && entries.isNotEmpty()) {
                    if (!moved) {
                        // Tapping the drum without turning = open the row on the reading line.
                        launchIfInstalled(selection)
                    } else {
                        val t = tracker
                        t?.computeCurrentVelocity(1000)
                        val vy = t?.yVelocity ?: 0f
                        // Drum momentum converted to list momentum, then snap onto a row.
                        fling(if (abs(vy) > minFling * 2) -vy * rowH / step else 0f)
                    }
                } else if (moved && !aboveList) {
                    // List inertia, then snap onto a row (or spring back past an end).
                    val t = tracker
                    t?.computeCurrentVelocity(1000)
                    val vy = t?.yVelocity ?: 0f
                    fling(if (abs(vy) > minFling * 2) -vy else 0f)
                } else if (!moved && pressedRow == entries.size) {
                    onAdd()
                } else if (!moved && pressedRow >= 0) {
                    val i = pressedRow
                    pressShown = true
                    launchIfInstalled(i)          // tapping a row opens it directly, the wheel stays still
                }
                pressedRow = -1
                tracker?.recycle(); tracker = null
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(rowLongPress); removeCallbacks(clockLongPress)
                held = false; pressedRow = -1
                tracker?.recycle(); tracker = null
                fling(0f)                   // snap back onto a row
                invalidate()
            }
        }
        return true
    }

    private fun launchIfInstalled(i: Int) {
        val en = entries.getOrNull(i) ?: return
        if (en.isFolder) { performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); openFolder(en); return }
        if (isInstalled(en)) onLaunch(en)
    }

    // --- Weather: thin-stroke icon, temperature, feels-like. Tap = Breezy.
    private fun drawWeather(c: Canvas, w: Weather) {
        pInfo.typeface = mono
        val cy = weatherY - dp(5f)              // icon visual centre, aligned with the text
        val cx = margin + dp(11f)
        pWeatherIcon.color = Palette.TEXT
        drawWeatherIcon(c, w, cx, cy)
        var x = margin + dp(34f)
        pInfo.color = Palette.TEXT
        val t = "${Math.round(w.temperature)}°"
        c.drawText(t, x, weatherY, pInfo)
        x += pInfo.measureText(t) + dp(14f)
        w.feelsLike?.let {
            pInfo.color = Palette.TEXT_SECONDARY
            val feels = context.getString(R.string.ac_ressenti, Math.round(it))
            c.drawText(feels, x, weatherY, pInfo)
            x += pInfo.measureText(feels)
        }
        weatherEndX = x
    }
    private var weatherEndX = 0f

    // Notification-access invite: right-aligned on the weather line, in the player's spot
    // (player and badges only exist once that access is granted).
    private var notificationsInviteX = 0f
    private val notificationsInviteVisible get() =
        nowPlaying == null && notificationsInvite != null && (showWeather || showCalendar || showPlayer) && notificationsInviteX > 0f
    private fun drawNotificationsInvite(c: Canvas, t: String) {
        pInfo.typeface = mono; pInfo.textAlign = Paint.Align.LEFT; pInfo.color = Palette.TEXT_SECONDARY
        val text = t.uppercase() + "  ›"
        val x0 = width - margin - pInfo.measureText(text)
        val freeFrom = if (weather != null || weatherInvite != null) weatherEndX + dp(22f) else margin
        // Not enough room next to the weather: skip it (still offered in OPTIONS).
        if (x0 < freeFrom) { notificationsInviteX = 0f; return }
        c.drawText(text, x0, weatherY, pInfo)
        notificationsInviteX = x0
    }

    /** Access invite: grey, in place of the line, with the link arrow. */
    private fun drawInvite(c: Canvas, t: String, y: Float): Float {
        pInfo.typeface = mono; pInfo.textAlign = Paint.Align.LEFT; pInfo.color = Palette.TEXT_SECONDARY
        val text = t.uppercase() + "  ›"
        c.drawText(text, margin, y, pInfo)
        return margin + pInfo.measureText(text)
    }

    // --- Next event: small calendar icon in the weather icon column, time in TEXT aligned with the temperature,
    // title in grey. One line, ellipsized if needed.
    private fun drawEvent(c: Canvas, ev: CalendarEvent) {
        pInfo.typeface = mono
        pInfo.textAlign = Paint.Align.LEFT
        val cx = margin + dp(11f); val cy = eventY - dp(5f)
        pWeatherIcon.color = Palette.TEXT_SECONDARY
        val l = dp(7f); val h = dp(6.5f)
        c.drawRect(cx - l, cy - h + dp(1.5f), cx + l, cy + h, pWeatherIcon)
        c.drawLine(cx - l, cy - h + dp(5f), cx + l, cy - h + dp(5f), pWeatherIcon)
        c.drawLine(cx - dp(3.5f), cy - h - dp(0.5f), cx - dp(3.5f), cy - h + dp(3f), pWeatherIcon)
        c.drawLine(cx + dp(3.5f), cy - h - dp(0.5f), cx + dp(3.5f), cy - h + dp(3f), pWeatherIcon)
        var x = margin + dp(34f)
        val whenText = ev.whenLabel(context)
        pInfo.color = Palette.TEXT
        c.drawText(whenText, x, eventY, pInfo)
        x += pInfo.measureText(whenText) + dp(14f)
        val end = when {
            eventOnLine1 && nowPlaying != null -> playerStartX - dp(22f)
            eventOnLine1 && notificationsInviteVisible -> notificationsInviteX - dp(22f)
            else -> width - margin
        }
        val room = end - x
        val title = ev.title.uppercase()
        val n = pInfo.breakText(title, true, room, null)
        val t = if (n < title.length) title.take(pInfo.breakText(title, true, room - pInfo.measureText("…"), null)).trimEnd() + "…" else title
        pInfo.color = Palette.TEXT_SECONDARY
        c.drawText(t, x, eventY, pInfo)
    }

    // --- Now playing, right of the weather on the same line:  TITLE · ARTIST   ⏸  ⏭
    // Title in TEXT while playing, all grey when paused. Tap the text = open the app.
    private fun drawPlayer(c: Canvas, p: NowPlaying) {
        pInfo.typeface = mono
        val cy = weatherY - dp(5f)
        val right = width - margin
        nextX = right - dp(6f)                 // centre of the "next" button
        pauseX = right - dp(40f)               // centre of the play/pause button
        pIconFill.color = Palette.TEXT
        // Next: triangle + bar
        path.reset()
        path.moveTo(nextX - dp(6f), cy - dp(5.5f)); path.lineTo(nextX + dp(2.5f), cy); path.lineTo(nextX - dp(6f), cy + dp(5.5f)); path.close()
        c.drawPath(path, pIconFill)
        c.drawRect(nextX + dp(3.5f), cy - dp(5.5f), nextX + dp(5.5f), cy + dp(5.5f), pIconFill)
        if (p.isPlaying) {
            c.drawRect(pauseX - dp(4.5f), cy - dp(5.5f), pauseX - dp(1.5f), cy + dp(5.5f), pIconFill)
            c.drawRect(pauseX + dp(1.5f), cy - dp(5.5f), pauseX + dp(4.5f), cy + dp(5.5f), pIconFill)
        } else {
            path.reset()
            path.moveTo(pauseX - dp(4f), cy - dp(6f)); path.lineTo(pauseX + dp(5f), cy); path.lineTo(pauseX - dp(4f), cy + dp(6f)); path.close()
            c.drawPath(path, pIconFill)
        }
        // Text right-aligned against the buttons, ellipsized when short of room.
        val textEnd = pauseX - dp(22f)
        val minStart = when {
            weather != null || weatherInvite != null -> weatherEndX + dp(22f)
            eventOnLine1 && (nextEvent != null || calendarInvite != null) -> width / 2f        // left half stays for the event
            else -> margin + dp(22f)
        }
        val room = textEnd - minStart
        val title = p.title.uppercase()
        val artist = p.artist.uppercase()
        val full = if (artist.isNotEmpty()) "$title · $artist" else title
        pInfo.textAlign = Paint.Align.LEFT
        if (pInfo.measureText(full) <= room) {
            val x0 = textEnd - pInfo.measureText(full)
            pInfo.color = if (p.isPlaying) Palette.TEXT else Palette.TEXT_SECONDARY
            c.drawText(title, x0, weatherY, pInfo)
            if (artist.isNotEmpty()) {
                pInfo.color = if (p.isPlaying) Palette.TEXT_SECONDARY else Palette.TEXT_MUTED
                c.drawText(" · $artist", x0 + pInfo.measureText(title), weatherY, pInfo)
            }
            playerStartX = x0
        } else {
            val n = pInfo.breakText(title, true, room - pInfo.measureText("…"), null)
            val t = if (n < title.length) title.take(n).trimEnd() + "…" else title
            val x0 = textEnd - pInfo.measureText(t)
            pInfo.color = if (p.isPlaying) Palette.TEXT else Palette.TEXT_SECONDARY
            c.drawText(t, x0, weatherY, pInfo)
            playerStartX = x0
        }
    }

    private fun drawWeatherIcon(c: Canvas, w: Weather, cx: Float, cy: Float) {
        val k = dp(1f)
        fun sun(x: Float, y: Float, r: Float, rays: Boolean) {
            c.drawCircle(x, y, r, pWeatherIcon)
            if (rays) for (i in 0 until 8) {
                val a = Math.toRadians(i * 45.0)
                val (ca, sa) = Math.cos(a).toFloat() to Math.sin(a).toFloat()
                c.drawLine(x + ca * (r + 2.5f * k), y + sa * (r + 2.5f * k), x + ca * (r + 4.5f * k), y + sa * (r + 4.5f * k), pWeatherIcon)
            }
        }
        fun moon(x: Float, y: Float, r: Float) {
            val p = android.graphics.Path()
            p.addArc(x - r, y - r, x + r, y + r, 300f, 300f)          // crescent: big arc…
            p.arcTo(x - r * 0.35f - r * 0.75f, y - r * 1.05f, x - r * 0.35f + r * 0.75f + r * 0.6f, y + r * 0.95f, 50f, -100f, false)
            c.drawPath(p, pWeatherIcon)
        }
        fun cloud(x: Float, y: Float, s: Float) {
            val p = android.graphics.Path()
            p.arcTo(x - 11 * s * k, y - 3 * s * k, x - 3 * s * k, y + 5 * s * k, 90f, 180f, true)   // left bump
            p.arcTo(x - 7 * s * k, y - 8 * s * k, x + 5 * s * k, y + 4 * s * k, 200f, 140f, false)  // top bump
            p.arcTo(x + 1 * s * k, y - 3 * s * k, x + 9 * s * k, y + 5 * s * k, 270f, 180f, false)  // right bump
            p.close()
            c.drawPath(p, pWeatherIcon)
        }
        fun drops(n: Int, slanted: Boolean) {
            for (i in 0 until n) {
                val x = cx - 5 * k + i * 5 * k
                if (slanted) c.drawLine(x + 1.5f * k, cy + 6 * k, x - 0.5f * k, cy + 10 * k, pWeatherIcon)
                else c.drawPoint(x, cy + 8.5f * k, pWeatherIcon.apply { strokeWidth = dp(2.2f) }).also { pWeatherIcon.strokeWidth = dp(1.3f) }
            }
        }
        when (w.code) {
            "clear" -> if (w.isDay) sun(cx, cy, 4.5f * k, true) else moon(cx, cy, 6f * k)
            "partly_cloudy" -> {
                if (w.isDay) sun(cx + 4 * k, cy - 4 * k, 3.5f * k, true) else moon(cx + 4 * k, cy - 4 * k, 4.5f * k)
                pWeatherIcon.color = Palette.BACKGROUND; pWeatherIcon.style = Paint.Style.FILL; cloud(cx - 1 * k, cy + 3 * k, 0.85f)
                pWeatherIcon.color = Palette.TEXT; pWeatherIcon.style = Paint.Style.STROKE; cloud(cx - 1 * k, cy + 3 * k, 0.85f)
            }
            "rain" -> { cloud(cx, cy - 1 * k, 0.9f); drops(3, true) }
            "snow" -> { cloud(cx, cy - 1 * k, 0.9f); drops(3, false) }
            "sleet", "hail" -> { cloud(cx, cy - 1 * k, 0.9f); drops(2, true); c.drawPoint(cx + 5 * k, cy + 8.5f * k, pWeatherIcon) }
            "thunder", "thunderstorm" -> {
                cloud(cx, cy - 2 * k, 0.9f)
                val p = android.graphics.Path().apply {
                    moveTo(cx + 1 * k, cy + 3 * k); lineTo(cx - 2 * k, cy + 7 * k); lineTo(cx + 1 * k, cy + 7 * k); lineTo(cx - 1.5f * k, cy + 11 * k)
                }
                c.drawPath(p, pWeatherIcon)
            }
            "fog", "haze" -> for (i in -1..1) c.drawLine(cx - 8 * k + (i + 1) * k, cy + i * 4.5f * k, cx + 8 * k - (1 - i) * k, cy + i * 4.5f * k, pWeatherIcon)
            "wind" -> for (i in -1..1) {
                val y = cy + i * 4.5f * k
                c.drawLine(cx - 9 * k, y, cx + 6 * k - i * 2 * k, y, pWeatherIcon)
            }
            else -> cloud(cx, cy + 1 * k, 1f)                              // cloudy, and any unknown code
        }
    }

    // --- Status grid: 2 rows of 3, right of the clock.
    // Tailscale and VPN only appear when active.
    // Bluetooth: dim = off, half = on, dots = device connected.
    // Wi-Fi: TEXT = connected, dim = not connected. Mobile network: type + bars.
    private fun drawStatusGrid(c: Canvas) {
        val s = deviceState ?: DeviceState()
        val cw = dp(40f); val ch = dp(40f)
        val x0 = width - margin - cw * 3
        val y0 = dp(52f)
        fun center(col: Int, row: Int) = Pair(x0 + cw * col + cw / 2f, y0 + ch * row + ch / 2f)
        // Shared ground line for the bottom row: network text, bars and Wi-Fi sit on it.
        val ground = center(0, 1).second + dp(8f)
        val HALF = Palette.TEXT_HALF

        // 1. Tailscale: its 3 × 3 dot grid (only when active)
        // Top row: same axis, same visible height for all three (15.6 dp, stroke included).
        if (s.tailscale) center(0, 0).let { (cx, cy) ->
            pIconFill.color = Palette.TEXT
            for (i in -1..1) for (j in -1..1) c.drawCircle(cx + i * dp(6f), cy + j * dp(6f), dp(1.8f), pIconFill)
        }
        // 2. VPN: square padlock (only when active)
        if (s.vpn) center(1, 0).let { (cx, cy) ->
            pIcon.color = Palette.TEXT
            // Strokes centred at ±7.05 dp: with half the stroke (0.75), visible edges at ±7.8 dp.
            c.drawRect(cx - dp(6f), cy - dp(0.5f), cx + dp(6f), cy + dp(7.05f), pIcon)
            path.reset()
            path.moveTo(cx - dp(3.5f), cy - dp(0.5f)); path.lineTo(cx - dp(3.5f), cy - dp(7.05f))
            path.lineTo(cx + dp(3.5f), cy - dp(7.05f)); path.lineTo(cx + dp(3.5f), cy - dp(0.5f))
            c.drawPath(path, pIcon)
        }
        // 3. Bluetooth rune
        center(2, 0).let { (cx, cy) ->
            pIcon.color = when (s.bluetooth) { 2 -> Palette.TEXT; 1 -> HALF; else -> Palette.LINE }
            // Mitred tips overshoot by about 2 dp: rune scaled down to end at ±7.8 dp like the others.
            val k = dp(0.73f)
            if (s.bluetooth == 2) {
                // Device connected: one dot on each side
                pIconFill.color = Palette.TEXT
                c.drawCircle(cx - dp(6.5f), cy, dp(1.3f), pIconFill)
                c.drawCircle(cx + dp(6.5f), cy, dp(1.3f), pIconFill)
            }
            path.reset()
            path.moveTo(cx - 4 * k, cy - 4 * k); path.lineTo(cx + 4 * k, cy + 4 * k)
            path.lineTo(cx, cy + 8 * k); path.lineTo(cx, cy - 8 * k)
            path.lineTo(cx + 4 * k, cy - 4 * k); path.lineTo(cx - 4 * k, cy + 4 * k)
            c.drawPath(path, pIcon)
        }
        // 4. Mobile network: 5G, 4G...
        center(0, 1).let { (cx, _) ->
            pIconText.color = when { s.network.isEmpty() -> Palette.TEXT_MUTED; s.mobileData -> Palette.TEXT; else -> Palette.TEXT_SECONDARY }
            // Unknown type but some signal = mobile data idle (on Wi-Fi): empty cell, like Android.
            val t = s.network.ifEmpty { if (s.signal > 0) "" else "--" }
            c.drawText(t, cx, ground, pIconText) // digits and capitals: nothing below the baseline
        }
        // 5. Signal bars (0 to 4)
        center(1, 1).let { (cx, _) ->
            val w = dp(3f); val gap = dp(2f)
            var x = cx - (4 * w + 3 * gap) / 2f
            for (i in 0 until 4) {
                pIconFill.color = if (i < s.signal) Palette.TEXT else Palette.LINE
                c.drawRect(x, ground - dp(5f + 4f * i), x + w, ground, pIconFill)
                x += w + gap
            }
        }
        // 6. Wi-Fi: three arcs and a dot
        center(2, 1).let { (cx, _) ->
            val col = if (s.wifi == 2) Palette.TEXT else Palette.LINE
            pIcon.color = col; pIconFill.color = col
            val bottom = ground - dp(1.5f) // dot centre: its bottom touches the ground line
            for (r in listOf(4f, 8f, 12f)) {
                val rr = dp(r)
                c.drawArc(RectF(cx - rr, bottom - rr, cx + rr, bottom + rr), 225f, 90f, false, pIcon)
            }
            c.drawCircle(cx, bottom, dp(1.5f), pIconFill)
        }
    }

    // --- Screen reader (TalkBack): spoken description of what is drawn. Nothing changes on screen.
    private fun spokenState(s: DeviceState): String = buildList {
        add(if (s.wifi == 2) context.getString(R.string.ac_wifi_on) else context.getString(R.string.ac_wifi_off))
        add(if (s.network.isEmpty()) context.getString(R.string.ac_pas_reseau) else context.getString(R.string.ac_reseau, s.network, s.signal) + if (s.mobileData) context.getString(R.string.ac_donnees) else "")
        add(when (s.bluetooth) { 2 -> context.getString(R.string.ac_bt_connecte); 1 -> context.getString(R.string.ac_bt_active); else -> context.getString(R.string.ac_bt_off) })
        if (s.vpn) add(context.getString(R.string.ac_vpn))
        if (s.tailscale) add(context.getString(R.string.ac_tailscale))
    }.joinToString(", ")

    private fun accessibleZones(): List<Zone> = buildList {
        val gridLeft = width - margin - dp(130f)
        add(Zone(RectF(margin, dp(55f), gridLeft, dp(122f)), context.getString(R.string.ac_heure, time),
            onTap = { onOpenClock() }, onLongPress = { onOpenOptions() }, longPressLabel = context.getString(R.string.p_options_parle)))
        add(Zone(RectF(margin, dp(122f), gridLeft, dp(158f)), date.lowercase() + context.getString(R.string.ac_agenda), onTap = { onOpenCalendar() }))
        add(Zone(RectF(gridLeft, dp(37f), width - margin, dp(142f)), spokenState(deviceState ?: DeviceState()) + ". " + context.getString(R.string.p_panneau_parle), onTap = { onStatusGridTap() }))
        weather?.let { w ->
            val end = if (nowPlaying != null) playerStartX - dp(8f) else gridLeft
            add(Zone(RectF(margin, weatherY - dp(30f), end, weatherY + dp(10f)),
                context.getString(R.string.ac_meteo, Math.round(w.temperature)) + (w.feelsLike?.let { context.getString(R.string.ac_meteo_ressenti, Math.round(it)) } ?: ""), onTap = { onOpenWeather() }))
        }
        nowPlaying?.let { p ->
            val top = weatherY - dp(30f); val bottom = weatherY + dp(14f)
            add(Zone(RectF(playerStartX - dp(8f), top, pauseX - dp(20f), bottom), context.getString(R.string.ac_lecture, p.title) + if (p.artist.isNotEmpty()) ", ${p.artist}" else "", onTap = { onPlayerTap(2) }))
            add(Zone(RectF(pauseX - dp(20f), top, nextX - dp(20f), bottom), if (p.isPlaying) context.getString(R.string.ac_pause) else context.getString(R.string.ac_lire), onTap = { onPlayerTap(0) }))
            add(Zone(RectF(nextX - dp(20f), top, width.toFloat(), bottom), context.getString(R.string.ac_suivant), onTap = { onPlayerTap(1) }))
        }
        if (notificationsInviteVisible) notificationsInvite?.let { t ->
            add(Zone(RectF(notificationsInviteX - dp(8f), weatherY - dp(30f), width.toFloat(), weatherY + dp(14f)), t, onTap = { onInviteTap(2) }))
        }
        if (weather == null) weatherInvite?.let { t ->
            add(Zone(RectF(margin, weatherY - dp(30f), if (nowPlaying != null) playerStartX - dp(8f) else gridLeft, weatherY + dp(10f)), t, onTap = { onInviteTap(0) }))
        }
        if (nextEvent == null) calendarInvite?.let { t ->
            add(Zone(RectF(margin, eventY - dp(16f), if (eventOnLine1 && nowPlaying != null) playerStartX - dp(8f) else gridLeft, eventY + dp(10f)), t, onTap = { onInviteTap(1) }))
        }
        nextEvent?.let { ev ->
            add(Zone(RectF(margin, eventY - dp(16f), if (eventOnLine1 && nowPlaying != null) playerStartX - dp(8f) else gridLeft, eventY + dp(10f)), context.getString(R.string.ac_rdv, ev.whenLabel(context).lowercase(), ev.title), onTap = { onOpenEvent(ev) }))
        }
        val alertBand = RectF(0f, listTop - dp(38f), drumZoneX, listTop)
        folder?.let { f -> add(Zone(alertBand, context.getString(R.string.ac_retour_dossier, f.label), onTap = { closeFolder() })) }
        for ((x1, x2, action) in alertZones) add(Zone(RectF(x1, alertBand.top, x2, alertBand.bottom), context.getString(R.string.ac_relancer_parle) + " " + toRestart().firstOrNull { it.second === action }?.first.orEmpty().lowercase(java.util.Locale.FRENCH), onTap = action))
        for ((i, en) in entries.withIndex()) {
            val top = listTop + i * rowH - visibleScroll
            if (top + rowH <= listTop || top >= listBottom) continue
            val n = badge(en)
            val text = "${i + 1}, ${en.label.lowercase(java.util.Locale.FRENCH)}" +
                (if (en.isFolder) context.getString(R.string.ac_dossier) else "") +
                (if (!isInstalled(en)) context.getString(R.string.ac_absente) else "") +
                (if (n > 0) context.resources.getQuantityString(R.plurals.ac_non_lus, n, n) else "")
            add(Zone(RectF(0f, maxOf(top, listTop), drumZoneX, minOf(top + rowH, listBottom)), text,
                onTap = { launchIfInstalled(i) }, onLongPress = { onEdit(i) }, longPressLabel = context.getString(R.string.g_modifier_parle)))
        }
        val addTop = listTop + entries.size * rowH - visibleScroll
        if (addTop + rowH > listTop && addTop < listBottom)
            add(Zone(RectF(0f, maxOf(addTop, listTop), drumZoneX, minOf(addTop + rowH, listBottom)), context.getString(R.string.ac_ajouter_parle), onTap = { onAdd() }))
    }

    private val a11y = Accessible(this, ::accessibleZones) { direction ->
        val perPage = maxOf(1, ((listBottom - listTop) / rowH).toInt() - 1)
        val before = selection
        val targetRow = (before + direction * perPage).coerceIn(0, maxOf(0, entries.size - 1))
        if (targetRow == before) false else { scrollTo(targetRow); true }
    }
    override fun getAccessibilityNodeProvider() = a11y
    override fun dispatchHoverEvent(e: MotionEvent) = a11y.hover(e) || super.dispatchHoverEvent(e)

    // --- Drawing
    override fun onDraw(c: Canvas) {
        a11y.checkForChanges()
        c.drawColor(Palette.BACKGROUND)

        // Clock, date, short accent line. The block stays under the camera cutout (132 px).
        val timeY = dp(110f)
        c.drawText(time, margin - dp(3f), timeY, pTime)
        c.drawText(date, margin, timeY + dp(34f), pDate)
        c.drawRect(margin, timeY + dp(54f), margin + dp(28f), timeY + dp(56f), pUnderline)
        weather?.let { drawWeather(c, it) } ?: weatherInvite?.let { weatherEndX = drawInvite(c, it, weatherY) }
        nowPlaying?.let { drawPlayer(c, it) }
        notificationsInviteX = 0f
        if (nowPlaying == null && (showWeather || showCalendar || showPlayer)) notificationsInvite?.let { drawNotificationsInvite(c, it) }
        nextEvent?.let { drawEvent(c, it) } ?: calendarInvite?.let { drawInvite(c, it, eventY) }

        drawStatusGrid(c)
        // Restart alert: "RESTART  › TAILSCALE  › SHIZUKU", each word opens its app.
        // Folder transition: everything under the weather slides and fades in together.
        val layer = if (listEnter < 1f) c.saveLayerAlpha(0f, listTop - dp(45f), width.toFloat(), height.toFloat(), (255 * listEnter).toInt()) else -1
        if (layer >= 0) c.translate((1f - listEnter) * dp(28f) * enterDirection, 0f)
        alertZones.clear()
        // Open folder: its name in place of the alert, tap = back to the main list.
        folder?.let {
            pAlert.color = Palette.ACCENT
            c.drawText("‹  ${it.label}", margin, alertTextY, pAlert)
        }
        val restart = toRestart()
        if (restart.isNotEmpty()) {
            val y = alertTextY
            pAlert.color = Palette.TEXT_SECONDARY
            c.drawText(context.getString(R.string.ac_relancer), margin, y, pAlert)
            var x = margin + pAlert.measureText(context.getString(R.string.ac_relancer)) + dp(18f)
            pAlert.color = Palette.ACCENT
            for ((name, action) in restart) {
                val t = "› $name"
                val w = pAlert.measureText(t)
                c.drawText(t, x, y, pAlert)
                alertZones += Triple(x - dp(9f), x + w + dp(9f), action)
                x += w + dp(18f)
            }
        }

        // List
        val sel = selection
        val fm = pLabel.fontMetrics
        c.save()
        c.clipRect(0f, listTop, drumZoneX, listBottom)
        for ((i, en) in entries.withIndex()) {
            val top = listTop + i * rowH - visibleScroll
            if (top + rowH < listTop || top > listBottom) continue
            if (i == shownPressedRow) c.drawRect(0f, top, drumZoneX, top + rowH, pPressed)
            if (i == flashRow && flash > 0f) {
                pPressed.alpha = (255 * flash).toInt(); c.drawRect(0f, top, drumZoneX, top + rowH, pPressed); pPressed.alpha = 255
            }
            val baseline = top + rowH / 2f - (fm.ascent + fm.descent) / 2f
            val ok = isInstalled(en)
            val active = i == sel
            pNumber.color = if (active) Palette.ACCENT else Palette.TEXT_MUTED
            pLabel.color = when {
                !ok -> Palette.TEXT_MUTED
                active || i == shownPressedRow -> Palette.TEXT
                else -> Palette.TEXT_SECONDARY
            }
            c.drawText("%02d".format(i + 1), margin, baseline, pNumber)
            c.drawText(en.label, margin + dp(40f), baseline, pLabel)
            var labelEnd = margin + dp(40f) + pLabel.measureText(en.label)
            if (en.isFolder) {
                val colour = pLabel.color
                pLabel.color = if (active) Palette.ACCENT else Palette.TEXT_MUTED
                c.drawText("›", margin + dp(40f) + pLabel.measureText(en.label + " "), baseline, pLabel)
                labelEnd = margin + dp(40f) + pLabel.measureText(en.label + " ›")
                pLabel.color = colour
            }
            // Badge: unread count, in accent, right after the name.
            val n = badge(en)
            if (n > 0) {
                pBadge.typeface = mono
                c.drawText(if (n > 99) "99+" else n.toString(), labelEnd + dp(12f), baseline, pBadge)
            }
        }
        // Last row: "+ ADD", quiet.
        run {
            val i = entries.size
            val top = listTop + i * rowH - visibleScroll
            if (top + rowH >= listTop && top <= listBottom) {
                if (i == shownPressedRow) c.drawRect(0f, top, drumZoneX, top + rowH, pPressed)
                val baseline = top + rowH / 2f - (fm.ascent + fm.descent) / 2f
                pNumber.color = Palette.TEXT_SECONDARY
                pLabel.color = if (i == shownPressedRow) Palette.TEXT else Palette.TEXT_SECONDARY
                c.drawText(" +", margin, baseline, pNumber)
                c.drawText(context.getString(R.string.ac_ajouter), margin + dp(40f), baseline, pLabel)
            }
        }
        c.restore()

        // Drum: each number sits on a cylinder, shrinking and fading as it turns away.
        for (i in entries.indices) {
            val offset = i * step - drumOffset
            val angle = offset / radius
            if (abs(angle) > 1.45f) continue
            val y = drumCenterY + radius * sin(angle)
            val k = cos(angle)
            val isCenter = abs(offset) < step / 2f
            pDrum.textSize = dp(22f) * (0.55f + 0.45f * k)
            pDrum.color = if (isCenter) Palette.ACCENT else Palette.TEXT_SECONDARY
            // The drum never goes above the list: numbers fade near the list top, like the first row.
            val edgeFade = ((y - listTop) / dp(22f)).coerceIn(0f, 1f)
            if (edgeFade <= 0f) continue
            pDrum.alpha = ((if (isCenter) 255f else 255 * k * k * 0.8f) * edgeFade).toInt()
            val tfm = pDrum.fontMetrics
            c.save()
            c.scale(1f, k.coerceAtLeast(0.2f), drumCenterX, y)
            c.drawText("%02d".format(i + 1), drumCenterX, y - (tfm.ascent + tfm.descent) / 2f, pDrum)
            c.restore()
        }
        // The two fixed bars above and below the selected number
        val l = dp(13f)
        val barGap = step * 0.48f
        c.drawLine(drumCenterX - l, drumCenterY - barGap, drumCenterX + l, drumCenterY - barGap, pDrumBar)
        c.drawLine(drumCenterX - l, drumCenterY + barGap, drumCenterX + l, drumCenterY + barGap, pDrumBar)
        if (layer >= 0) c.restoreToCount(layer)
    }
}
