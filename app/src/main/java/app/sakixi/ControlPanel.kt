package app.sakixi

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * Control panel: 3-column grid of thin-framed tiles, then brightness and volume sliders, then OPTIONS and EDIT.
 * Active tile = accent frame. Tap = toggle, long press = Android setting, back (or tap the header) = close.
 *
 * EDIT mode: drag a tile to move it, tap it to send it to the reserve, tap a reserve tile to append it.
 * DONE (or back) saves.
 */
@SuppressLint("ViewConstructor")
class ControlPanel(
    context: Context,
    private val controls: SystemControls,
    private val mono: Typeface,
    private val isShizukuReady: () -> Boolean,
    private val onToggle: (PanelTile) -> Unit,
    private val onOpenSetting: (PanelTile) -> Unit,
    private val onOpenShizuku: () -> Unit,
    private val onClose: () -> Unit,
) : View(context) {

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d
    /** Text size following Android's setting, capped at +30 % (see FontScale). */
    private fun sp(v: Float) = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
    var onOpenOptions: () -> Unit = {}
    var time = ""
        set(v) { field = v; invalidate() }

    /** A tile tied to an app only exists while the app is installed. */
    private fun isAvailable(t: PanelTile) = t != PanelTile.SHAZAM ||
        context.packageManager.getLaunchIntentForPackage("com.shazam.android") != null
    private var shazamInstalled = isAvailable(PanelTile.SHAZAM)
    // All chosen tiles (Shazam included even when uninstalled: it comes back in place).
    private val chosen: MutableList<PanelTile> = PanelTiles.read(context)
    // Shown tiles: the available ones.
    private val tiles: MutableList<PanelTile> = chosen.filter { isAvailable(it) }.toMutableList()
    private val reserve get() = PanelTile.entries.filter { it !in tiles && isAvailable(it) }

    /** On every open: was Shazam installed or removed meanwhile? */
    fun reload() {
        val installed = isAvailable(PanelTile.SHAZAM)
        if (installed == shazamInstalled) return
        shazamInstalled = installed
        chosen.clear(); chosen += PanelTiles.read(context)
        tiles.clear(); tiles += chosen.filter { isAvailable(it) }
        invalidate()
    }

    /** Saves the shown order; a hidden tile (app missing) keeps its place in the choice. */
    private fun save() {
        val hidden = chosen.filter { !isAvailable(it) && it !in tiles }
        chosen.clear(); chosen += tiles; chosen += hidden
        PanelTiles.save(context, chosen)
    }
    var isEditing = false
        private set
    fun startEditing() { isEditing = true; invalidate() }
    fun finishEditing() { isEditing = false; dragged = -1; save(); invalidate() }
    // Tile being dragged in EDIT mode
    private var dragged = -1
    private var dragX = 0f; private var dragY = 0f

    private val margin = dp(28f)
    private val gap = dp(8f)
    private val tileH = dp(78f)
    private val gridY = dp(150f)

    private val pTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textSize = sp(15f); letterSpacing = 0.08f; color = Palette.TEXT }
    private val pUnderline = Paint().apply { color = Palette.ACCENT_LINE }
    private val pFrame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1f) }
    private val pPressed = Paint().apply { color = Palette.PRESSED }
    private val pName = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textSize = dp(12.5f); letterSpacing = 0.06f }
    private val pState = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textSize = dp(13f); letterSpacing = 0.06f }
    private val pLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textSize = sp(12f); letterSpacing = 0.1f; color = Palette.TEXT_SECONDARY }
    private val pTrack = Paint().apply { strokeWidth = dp(1f) }
    private val pThumb = Paint().apply { color = Palette.ACCENT }
    private val pAlert = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textSize = sp(12f); letterSpacing = 0.1f; color = Palette.ACCENT }

    private val tileW get() = (width - 2 * margin - 2 * gap) / 3f
    private fun tileX(i: Int) = margin + (i % 3) * (tileW + gap)
    private fun tileY(i: Int) = gridY + (i / 3) * (tileH + gap)
    private val gridEndY get() = if (tiles.isEmpty()) gridY else tileY(tiles.size - 1) + tileH
    private val editHintY get() = gridEndY + dp(30f)
    // EDIT mode: the reserve under the grid
    private val reserveTopY get() = gridEndY + dp(100f)
    private fun reserveY(i: Int) = reserveTopY + (i / 3) * (tileH + gap)
    private val brightnessY get() = gridEndY + dp(64f)
    private val volumeY get() = brightnessY + dp(72f)
    // Two real buttons under the volume, thin frame like the tiles.
    private val buttonH = dp(52f)
    private val optionsButtonY get() = volumeY + dp(40f)
    private val editButtonY get() = optionsButtonY + buttonH + gap
    private val alertY get() = editButtonY + buttonH + dp(40f)
    private var pressedButton = 0   // 1 options, 2 edit
    private fun buttonAt(y: Float) = when {
        y >= optionsButtonY && y <= optionsButtonY + buttonH -> 1
        y >= editButtonY && y <= editButtonY + buttonH -> 2
        else -> 0
    }

    private fun tileAt(x: Float, y: Float): Int {
        for (i in tiles.indices) if (x >= tileX(i) && x <= tileX(i) + tileW && y >= tileY(i) && y <= tileY(i) + tileH) return i
        return -1
    }
    private fun reserveTileAt(x: Float, y: Float): Int {
        for (i in reserve.indices) if (x >= tileX(i) && x <= tileX(i) + tileW && y >= reserveY(i) && y <= reserveY(i) + tileH) return i
        return -1
    }
    /** Closest slot to the finger, for a dragged tile. */
    private fun slotAt(x: Float, y: Float): Int {
        val col = ((x - margin) / (tileW + gap)).toInt().coerceIn(0, 2)
        val row = ((y - gridY) / (tileH + gap)).toInt().coerceAtLeast(0)
        return (row * 3 + col).coerceIn(0, tiles.size - 1)
    }

    // --- Touch
    private val slop = maxOf(ViewConfiguration.get(context).scaledTouchSlop.toFloat(), dp(10f))
    private var pressed = -1
    private var slider = 0          // 0 none, 1 brightness, 2 volume
    private var downX = 0f; private var downY = 0f
    private var moved = false
    private var longDone = false
    private val longPress = Runnable {
        if (pressed >= 0 && !moved) {
            longDone = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onOpenSetting(tiles[pressed])
            pressed = -1; invalidate()
        }
    }
    private var brightnessTouch = -1f
    private var volumeTouch = -1f
    // Slider position when not under the finger: eases to the real value, never jumps
    // (real brightness arrives from Shizuku shortly after opening; volume moves with the buttons).
    private var brightnessDrawn = -1f
    private var volumeDrawn = -1f
    private fun easeTo(current: Float, target: Float): Float {
        if (current < 0f || abs(target - current) < 0.002f) return target
        postInvalidateOnAnimation()
        return current + (target - current) * 0.22f
    }

    private fun fraction(x: Float) = ((x - margin) / (width - 2 * margin)).coerceIn(0f, 1f)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (isEditing) return onEditTouch(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; moved = false; longDone = false
                pressed = tileAt(e.x, e.y)
                slider = when {
                    abs(e.y - brightnessY) < dp(24f) -> 1
                    abs(e.y - volumeY) < dp(24f) -> 2
                    else -> 0
                }
                if (pressed >= 0) postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                if (slider != 0) dragSlider(e.x, false)
                pressedButton = if (pressed < 0 && slider == 0) buttonAt(e.y) else 0
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && (abs(e.x - downX) > slop || abs(e.y - downY) > slop)) {
                    moved = true
                    if (pressed >= 0) { removeCallbacks(longPress); pressed = -1; invalidate() }
                    if (pressedButton != 0) { pressedButton = 0; invalidate() }
                }
                if (slider != 0) dragSlider(e.x, false)
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                when {
                    slider != 0 -> dragSlider(e.x, true)
                    pressed >= 0 && !moved && !longDone -> {
                        performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                        onToggle(tiles[pressed])
                    }
                    !moved && pressedButton == 1 -> { performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); onOpenOptions() }
                    !moved && pressedButton == 2 -> { performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); startEditing() }
                    !moved && e.y < gridY - dp(10f) -> onClose()
                    !moved && !isShizukuReady() && abs(e.y - alertY) < dp(24f) -> onOpenShizuku()
                }
                pressed = -1; slider = 0; pressedButton = 0
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(longPress); pressed = -1; slider = 0; pressedButton = 0; invalidate() }
        }
        return true
    }

    private var pressedReserve = -1
    private fun onEditTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; moved = false
                pressed = tileAt(e.x, e.y); pressedReserve = if (pressed < 0) reserveTileAt(e.x, e.y) else -1
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && (abs(e.x - downX) > slop || abs(e.y - downY) > slop)) {
                    moved = true
                    if (pressed >= 0) { dragged = pressed; performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK) }
                    pressedReserve = -1
                }
                if (dragged >= 0) {
                    dragX = e.x; dragY = e.y
                    val target = slotAt(e.x, e.y)
                    if (target != dragged) {   // the other tiles shift to make room
                        tiles.add(target, tiles.removeAt(dragged)); dragged = target
                        performHapticFeedback(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK)
                    }
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                when {
                    dragged >= 0 -> save()
                    !moved && e.y < gridY - dp(10f) && e.x > width / 2f -> { performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); finishEditing() }
                    !moved && pressed >= 0 && tiles.size > 1 -> {   // tap = to the reserve (at least one tile stays)
                        performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); tiles.removeAt(pressed); save()
                    }
                    !moved && pressedReserve >= 0 && tiles.size < PanelTiles.MAX -> {
                        performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); tiles += reserve[pressedReserve]; save()
                    }
                }
                dragged = -1; pressed = -1; pressedReserve = -1; invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { dragged = -1; pressed = -1; pressedReserve = -1; save(); invalidate() }
        }
        return true
    }

    private fun dragSlider(x: Float, isFinal: Boolean) {
        val f = fraction(x)
        if (slider == 1) { brightnessTouch = f; controls.setBrightness(f, isFinal) }
        else { volumeTouch = f; controls.setVolume(f) }
        if (isFinal) { brightnessTouch = -1f; volumeTouch = -1f }
        invalidate()
    }

    // --- Screen reader (TalkBack): described behind the scenes, nothing changes on screen.
    private fun spoken(t: PanelTile) = when (t) {
        PanelTile.WIFI -> context.getString(R.string.parle_wifi); PanelTile.MOBILE_DATA -> context.getString(R.string.parle_donnees); PanelTile.BLUETOOTH -> context.getString(R.string.parle_bluetooth); PanelTile.AIRPLANE -> context.getString(R.string.parle_avion)
        PanelTile.TORCH -> context.getString(R.string.parle_torche); PanelTile.DND -> context.getString(R.string.parle_npd); PanelTile.ROTATION -> context.getString(R.string.parle_rotation)
        PanelTile.LOCATION -> context.getString(R.string.parle_position); PanelTile.SHAZAM -> context.getString(R.string.parle_shazam); PanelTile.BATTERY_SAVER -> context.getString(R.string.parle_eco)
        PanelTile.CALCULATOR -> context.getString(R.string.parle_calculatrice); PanelTile.TIMER -> context.getString(R.string.parle_minuteur)
    }
    private fun accessibleZones(): List<Zone> = buildList {
        val titleY = dp(84f)
        val header = RectF(0f, titleY - dp(30f), width.toFloat(), gridY - dp(10f))
        add(Zone(RectF(margin, header.top, width / 2f, header.bottom), if (isEditing) context.getString(R.string.p_modifier_panneau_parle) else context.getString(R.string.p_panneau_parle), isHeading = true))
        if (isEditing) {
            add(Zone(RectF(width / 2f, header.top, width.toFloat(), header.bottom), context.getString(R.string.fini_parle), onTap = { finishEditing() }))
            for ((i, t) in tiles.withIndex()) {
                add(Zone(RectF(tileX(i), tileY(i), tileX(i) + tileW, tileY(i) + tileH), context.getString(R.string.p_place, spoken(t), i + 1),
                    onTap = if (tiles.size > 1) ({ tiles.removeAt(i); save(); invalidate() }) else null,
                    onLongPress = if (i > 0) ({ tiles.add(i - 1, tiles.removeAt(i)); save(); invalidate() }) else null,
                    longPressLabel = context.getString(R.string.p_avancer)))
            }
            for ((i, t) in reserve.withIndex()) {
                add(Zone(RectF(tileX(i), reserveY(i), tileX(i) + tileW, reserveY(i) + tileH), context.getString(R.string.p_reserve_parle, spoken(t)),
                    onTap = if (tiles.size < PanelTiles.MAX) ({ tiles += t; save(); invalidate() }) else null))
            }
            return@buildList
        }
        add(Zone(RectF(width / 2f, header.top, width.toFloat(), header.bottom), context.getString(R.string.fermer_parle), onTap = { onClose() }))
        for ((i, t) in tiles.withIndex()) {
            val r = RectF(tileX(i), tileY(i), tileX(i) + tileW, tileY(i) + tileH)
            if (t.isTool) add(Zone(r, spoken(t), onTap = { onToggle(t) }))
            else add(Zone(r, spoken(t), onTap = { onToggle(t) }, checked = controls.read(t),
                onLongPress = { onOpenSetting(t) }, longPressLabel = context.getString(R.string.p_ouvrir_reglage)))
        }
        add(Zone(RectF(margin, brightnessY - dp(30f), width - margin, brightnessY + dp(24f)), context.getString(R.string.p_luminosite_parle), value = controls.brightness(),
            adjust = { dir -> controls.setBrightness((controls.brightness() + dir * 0.1f).coerceIn(0f, 1f), true); invalidate() }))
        add(Zone(RectF(margin, volumeY - dp(30f), width - margin, volumeY + dp(24f)), context.getString(R.string.p_volume_parle), value = controls.volume(),
            adjust = { dir -> controls.setVolume((controls.volume() + dir * 0.1f).coerceIn(0f, 1f)); invalidate() }))
        add(Zone(RectF(margin, optionsButtonY, width - margin, optionsButtonY + buttonH), context.getString(R.string.p_options_parle), onTap = { onOpenOptions() }))
        add(Zone(RectF(margin, editButtonY, width - margin, editButtonY + buttonH), context.getString(R.string.p_modifier_panneau_parle), onTap = { startEditing() }))
        if (!isShizukuReady()) add(Zone(RectF(margin, alertY - dp(24f), width - margin, alertY + dp(24f)), context.getString(R.string.p_shizuku_parle), onTap = { onOpenShizuku() }))
    }
    private val a11y = Accessible(this, ::accessibleZones)
    override fun getAccessibilityNodeProvider() = a11y
    override fun dispatchHoverEvent(e: MotionEvent) = a11y.hover(e) || super.dispatchHoverEvent(e)

    override fun onDraw(c: Canvas) {
        a11y.checkForChanges()
        c.drawColor(Palette.BACKGROUND)
        val titleY = dp(84f)
        c.drawText(if (isEditing) context.getString(R.string.p_modifier_panneau) else context.getString(R.string.p_panneau), margin, titleY, pTitle)
        // CLOSE in accent on the right, like OPTIONS. The time stays visible in Android's status bar.
        if (isEditing) c.drawText(context.getString(R.string.fini), width - margin, titleY, pDone) else c.drawText(context.getString(R.string.fermer), width - margin, titleY, pClose)
        c.drawRect(margin, titleY + dp(18f), margin + dp(28f), titleY + dp(20f), pUnderline)
        if (isEditing) { drawEditMode(c); return }

        for ((i, t) in tiles.withIndex()) {
            val x = tileX(i); val y = tileY(i)
            val on = controls.read(t)
            // Pressed tile: scaled to 0.97 around its centre.
            val isPressed = i == pressed
            if (isPressed) { c.save(); c.scale(0.97f, 0.97f, x + tileW / 2f, y + tileH / 2f) }
            if (isPressed) c.drawRect(x, y, x + tileW, y + tileH, pPressed)
            pFrame.color = if (on) Palette.ACCENT_LINE else Palette.LINE
            val m = pFrame.strokeWidth / 2f
            c.drawRect(x + m, y + m, x + tileW - m, y + tileH - m, pFrame)
            pName.color = if (on || isPressed) Palette.TEXT else Palette.TEXT_SECONDARY
            c.drawText(context.getString(t.label), x + dp(10f), y + dp(22f), pName)
            pState.color = if (on) Palette.ACCENT else Palette.TEXT_MUTED
            val state = when { t == PanelTile.SHAZAM -> context.getString(R.string.p_ecouter); t.isTool -> context.getString(R.string.p_ouvrir); on -> "ON"; else -> "OFF" }
            c.drawText(state, x + dp(10f), y + tileH - dp(12f), pState)
            if (isPressed) c.restore()
        }

        brightnessDrawn = if (brightnessTouch >= 0) brightnessTouch else easeTo(brightnessDrawn, controls.brightness())
        volumeDrawn = if (volumeTouch >= 0) volumeTouch else easeTo(volumeDrawn, controls.volume())
        drawSlider(c, context.getString(R.string.p_luminosite), brightnessY, brightnessDrawn)
        drawSlider(c, context.getString(R.string.p_volume), volumeY, volumeDrawn)
        drawButton(c, context.getString(R.string.p_options), optionsButtonY, pressedButton == 1)
        drawButton(c, context.getString(R.string.p_modifier_panneau), editButtonY, pressedButton == 2)

        if (!isShizukuReady()) c.drawText(context.getString(R.string.p_shizuku), margin, alertY, pAlert)
    }

    private val pClose = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textSize = sp(12f); letterSpacing = 0.12f; color = Palette.ACCENT; textAlign = Paint.Align.RIGHT }
    private val pDone = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textSize = sp(15f); letterSpacing = 0.08f; color = Palette.ACCENT; textAlign = Paint.Align.RIGHT }
    private val pEmpty = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textSize = sp(11f); letterSpacing = 0.12f; color = Palette.TEXT_SECONDARY; textAlign = Paint.Align.RIGHT }
    private val pDashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1f); color = Palette.LINE
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(dp(4f), dp(4f)), 0f)
    }

    /** A tile in EDIT mode: name only, thin frame (dashed for the reserve). */
    private fun drawEditTile(c: Canvas, t: PanelTile, x: Float, y: Float, inReserve: Boolean, active: Boolean) {
        val m = pFrame.strokeWidth / 2f
        if (active) c.drawRect(x, y, x + tileW, y + tileH, pPressed)
        if (inReserve) c.drawRect(x + m, y + m, x + tileW - m, y + tileH - m, pDashed)
        else { pFrame.color = if (active) Palette.ACCENT_LINE else Palette.TEXT_SECONDARY; c.drawRect(x + m, y + m, x + tileW - m, y + tileH - m, pFrame) }
        pName.color = if (inReserve) Palette.TEXT_SECONDARY else Palette.TEXT
        c.drawText(context.getString(t.label), x + dp(10f), y + dp(22f), pName)
        pState.color = Palette.TEXT_MUTED
        c.drawText(if (inReserve) "+" else "×", x + dp(10f), y + tileH - dp(12f), pState)
    }

    private fun drawEditMode(c: Canvas) {
        for ((i, t) in tiles.withIndex()) if (i != dragged) drawEditTile(c, t, tileX(i), tileY(i), false, i == pressed && !moved)
        c.drawText(context.getString(R.string.p_aide_modif), margin, editHintY, pLabel)
        c.drawText(context.getString(R.string.p_reserve), margin, reserveTopY - dp(16f), pLabel)
        val r = reserve
        if (r.isEmpty()) c.drawText(context.getString(R.string.p_vide), margin, reserveTopY + dp(20f), pEmpty.apply { textAlign = Paint.Align.LEFT })
        pEmpty.textAlign = Paint.Align.RIGHT
        for ((i, t) in r.withIndex()) drawEditTile(c, t, tileX(i), reserveY(i), true, i == pressedReserve)
        // Dragged tile on top of everything, under the finger, slightly enlarged ("held").
        if (dragged in tiles.indices) {
            val x = dragX - tileW / 2f; val y = dragY - tileH / 2f
            c.save(); c.scale(1.05f, 1.05f, dragX, dragY)
            c.drawRect(x, y, x + tileW, y + tileH, Paint().apply { color = Palette.BACKGROUND })
            drawEditTile(c, tiles[dragged], x, y, false, true)
            c.restore()
        }
    }

    private fun drawButton(c: Canvas, label: String, y: Float, isPressed: Boolean) {
        val m = pFrame.strokeWidth / 2f
        if (isPressed) { c.save(); c.scale(0.98f, 0.98f, width / 2f, y + buttonH / 2f); c.drawRect(margin, y, width - margin, y + buttonH, pPressed) }
        pFrame.color = Palette.TEXT_SECONDARY
        c.drawRect(margin + m, y + m, width - margin - m, y + buttonH - m, pFrame)
        pName.color = Palette.TEXT
        val baseline = y + buttonH / 2f - (pName.descent() + pName.ascent()) / 2f
        c.drawText(label, margin + dp(14f), baseline, pName)
        pName.textAlign = Paint.Align.RIGHT; pName.color = Palette.ACCENT
        c.drawText("›", width - margin - dp(14f), baseline, pName)
        pName.textAlign = Paint.Align.LEFT
        if (isPressed) c.restore()
    }

    private fun drawSlider(c: Canvas, label: String, y: Float, f: Float) {
        c.drawText(label, margin, y - dp(18f), pLabel)
        val w = width - 2 * margin
        pTrack.color = Palette.LINE; c.drawLine(margin, y, margin + w, y, pTrack)
        pTrack.color = Palette.TEXT; c.drawLine(margin, y, margin + w * f, y, pTrack)
        val cx = margin + w * f
        c.drawRect(cx - dp(1.5f), y - dp(9f), cx + dp(1.5f), y + dp(9f), pThumb)
    }
}
