package app.sakixi

// Shared by Tozen Home and Tozen Phone: palette, motion curve, theme sync, font scale,
// and a few OPTIONS building blocks (the typeface lives in this module's assets).

/** Motion curve for every transition: fast start, soft landing (strong ease-out). */
val EASE_OUT = android.view.animation.PathInterpolator(0.23f, 1f, 0.32f, 1f)

/**
 * Tozen palette, for the selected theme.
 * Roles, not colours: TEXT is the main text (near-black ink in the light theme), ACCENT_LINE the accent
 * for strokes, ACCENT the accent for text, PRESSED the background of a pressed item.
 * Loaded when each screen starts (FontScale.wrap); a theme change recreates the screen.
 */
object Palette {
    class Theme(val id: String, val isLight: Boolean, val background: Int, val text: Int, val textSecondary: Int, val textMuted: Int,
                val line: Int, val accent: Int, val accentLine: Int, val pressed: Int, val textHalf: Int)

    // Readability: secondary text stays above 5.4:1 against the background in every theme,
    // and LINE is never used for text, only for strokes, frames and switched-off icons.
    // The ids are stored on the phone (SharedPreferences "theme"): never rename them.
    val THEMES = listOf(
        Theme("encre", false, 0xFF0A0A0A.toInt(), 0xFFFBFAFA.toInt(), 0xFF8A8585.toInt(), 0xFF6C6868.toInt(),
            0xFF353333.toInt(), 0xFFE07A7A.toInt(), 0xFF992E31.toInt(), 0xFF371214.toInt(), 0xFFADA5A4.toInt()),
        Theme("nuit", false, 0xFF0B0E13.toInt(), 0xFFE8ECF2.toInt(), 0xFF8A93A3.toInt(), 0xFF687183.toInt(),
            0xFF283040.toInt(), 0xFF9CB6DB.toInt(), 0xFF5A7DAD.toInt(), 0xFF152238.toInt(), 0xFFAAB3C2.toInt()),
        Theme("ambre", false, 0xFF100E0B.toInt(), 0xFFF3EBDD.toInt(), 0xFF978D7D.toInt(), 0xFF766B5C.toInt(),
            0xFF352E25.toInt(), 0xFFE3B46E.toInt(), 0xFFB07B36.toInt(), 0xFF33240F.toInt(), 0xFFBAAF9E.toInt()),
        Theme("papier", true, 0xFFF3F0E9.toInt(), 0xFF1B1A19.toInt(), 0xFF625D57.toInt(), 0xFF857F77.toInt(),
            0xFFD6D0C5.toInt(), 0xFFA3282C.toInt(), 0xFF992E31.toInt(), 0xFFEBD9D5.toInt(), 0xFF45413D.toInt()),
    )

    var theme = THEMES[0]; private set
    val BACKGROUND get() = theme.background        // background of every screen
    val TEXT get() = theme.text                    // main text
    val TEXT_SECONDARY get() = theme.textSecondary // secondary text
    val TEXT_MUTED get() = theme.textMuted         // receding text (off states, numbers, input hints)
    val LINE get() = theme.line                    // strokes and frames only, never text
    val ACCENT get() = theme.accent                // accent as text (ON, CLOSE, selected item)
    val ACCENT_LINE get() = theme.accentLine       // accent as strokes (underlines, active frames, sliders)
    val PRESSED get() = theme.pressed              // background of a pressed item
    val TEXT_HALF get() = theme.textHalf           // between TEXT_SECONDARY and TEXT (half-active icon)
    /** Text and icons on a filled button (green or red call button): always light, whatever the theme. */
    const val ON_FILL = 0xFFFBFAFA.toInt()
    /** The green/red call code is universal: it never follows the theme. */
    const val CALL_GREEN = 0xFF3F6B52.toInt()
    const val CALL_RED = 0xFF992E31.toInt()

    private fun prefs(ctx: android.content.Context) = ctx.getSharedPreferences("theme", android.content.Context.MODE_PRIVATE)
    fun savedId(ctx: android.content.Context) = prefs(ctx).getString("theme", "encre") ?: "encre"
    fun load(ctx: android.content.Context) { theme = THEMES.firstOrNull { it.id == savedId(ctx) } ?: THEMES[0] }
    fun select(ctx: android.content.Context, id: String) { prefs(ctx).edit().putString("theme", id).commit(); load(ctx) }
    /** A theme's background colour, without switching the current palette. */
    fun backgroundOf(id: String) = (THEMES.firstOrNull { it.id == id } ?: THEMES[0]).background
    /**
     * The saved theme is no longer the one this screen was built with
     * (picked here or received from the other app): the screen must be rebuilt.
     */
    fun isStale(a: android.app.Activity) = savedId(a) != (if (ThemeSync.screen === a) ThemeSync.screenTheme else theme.id)

    /** Window background and Android's bar icons (dark on a light theme). */
    fun applyToWindow(a: android.app.Activity) {
        a.window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(BACKGROUND))
        val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        a.window.decorView   // creates the window: without it there is no bar controller
        a.window.insetsController?.setSystemBarsAppearance(if (theme.isLight) light else 0, light)
    }
}

/** The theme travels between Tozen Home and Tozen Phone: restricted to apps signed with the same key. */
object ThemeSync {
    const val ACTION = "app.tozen.THEME"
    const val PERMISSION = "app.tozen.permission.THEME"
    private val PACKAGES = mapOf("app.tozen.launcher" to "app.tozen.phone", "app.tozen.phone" to "app.tozen.launcher")
    /** The other app's package, if it is installed. */
    fun otherApp(ctx: android.content.Context): String? = PACKAGES[ctx.packageName]?.takeIf {
        runCatching { ctx.packageManager.getPackageInfo(it, 0) }.isSuccess
    }
    /**
     * This app's open screen (even in the background): it rebuilds as soon as a theme arrives,
     * so it is already right when the person comes back, instead of repainting before their eyes.
     */
    var screen: android.app.Activity? = null
    /** The theme that screen was built with. */
    var screenTheme = ""
    fun track(a: android.app.Activity) { screen = a; screenTheme = Palette.theme.id }
    fun forget(a: android.app.Activity) { if (screen === a) screen = null }

    fun send(ctx: android.content.Context, id: String) {
        val p = otherApp(ctx) ?: return
        // Delivered even if the other app was never opened since install (Android would skip it otherwise).
        ctx.sendBroadcast(android.content.Intent(ACTION).setPackage(p).putExtra("theme", id)
            .addFlags(android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES), PERMISSION)
    }
}

/** Receives the theme picked in the other app. The open screen rebuilds the next time it comes to the front. */
class ThemeReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: android.content.Context, i: android.content.Intent) {
        val id = i.getStringExtra("theme") ?: return
        if (Palette.THEMES.none { it.id == id }) return
        ctx.getSharedPreferences("theme", android.content.Context.MODE_PRIVATE).edit().putString("theme", id).commit()
        ThemeSync.screen?.let { a -> if (!a.isFinishing && !a.isDestroyed && Palette.isStale(a)) a.recreate() }
    }
}

/**
 * Text size: both apps follow Android's font size setting, capped at +30 %,
 * otherwise the drum, the panel and the lists no longer fit.
 * Big digits (clock, keypad), panel tiles and tabs stay fixed: they are already large.
 * Every activity goes through here in attachBaseContext.
 */
object FontScale {
    const val MAX = 1.3f
    fun wrap(base: android.content.Context): android.content.Context {
        Palette.load(base)
        val conf = base.resources.configuration
        if (conf.fontScale <= MAX) return base
        val c = android.content.res.Configuration(conf); c.fontScale = MAX
        return base.createConfigurationContext(c)
    }
}

/**
 * GESTURES section of OPTIONS: the hidden gestures, listed.
 * One row per gesture: the gesture in grey on the left, what it does on the right. No sentences.
 */
fun gestureRows(ctx: android.content.Context, mono: android.graphics.Typeface, gestures: List<Pair<String, String>>): android.view.View =
    android.widget.LinearLayout(ctx).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        val d = ctx.resources.displayMetrics.density
        for ((gesture, effect) in gestures) addView(android.widget.LinearLayout(ctx).apply {
            setPadding(0, (5 * d).toInt(), 0, (5 * d).toInt())
            contentDescription = "$gesture : $effect".lowercase(ctx.resources.configuration.locales[0])
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
            fun t(s: String, c: Int) = android.widget.TextView(ctx).apply {
                text = s; typeface = mono; textSize = 11f; letterSpacing = 0.08f; setTextColor(c)
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            addView(t(gesture, Palette.TEXT_SECONDARY), android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            addView(t(effect, Palette.TEXT), android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginStart = (12 * d).toInt() })
        })
    }

/**
 * LANGUAGE list in OPTIONS: first the human-reviewed translations (French, English), then, under
 * the small AUTOMATIC heading, the ones that were not reviewed. Each language is written in itself;
 * a tap changes the app's language only (Android keeps it and recreates the screen).
 */
val REVIEWED_LANGUAGES = listOf("fr", "en")
val MACHINE_LANGUAGES = listOf("de", "es", "nl", "it", "ja")

fun languageRows(ctx: android.content.Context, mono: android.graphics.Typeface, monoLight: android.graphics.Typeface, autoTitle: String): android.view.View =
    android.widget.LinearLayout(ctx).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        val d = ctx.resources.displayMetrics.density
        val current = ctx.resources.configuration.locales[0].language
        fun row(tag: String) = android.widget.TextView(ctx).apply {
            val l = java.util.Locale.forLanguageTag(tag)
            text = l.getDisplayLanguage(l).replaceFirstChar { it.titlecase(l) }
            typeface = monoLight; textSize = 18f
            val selected = tag == current
            isSelected = selected
            setTextColor(if (selected) Palette.ACCENT else Palette.TEXT)
            setPadding(0, (10 * d).toInt(), 0, (10 * d).toInt())
            setOnClickListener {
                if (selected) return@setOnClickListener
                performHapticFeedback(android.view.HapticFeedbackConstants.SEGMENT_TICK)
                ctx.getSystemService(android.app.LocaleManager::class.java)?.applicationLocales = android.os.LocaleList.forLanguageTags(tag)
            }
        }
        REVIEWED_LANGUAGES.forEach { addView(row(it)) }
        addView(android.widget.TextView(ctx).apply {
            text = autoTitle; typeface = mono; textSize = 11f; letterSpacing = 0.12f; setTextColor(Palette.TEXT_MUTED)
            setPadding(0, (16 * d).toInt(), 0, (2 * d).toInt())
        })
        MACHINE_LANGUAGES.forEach { addView(row(it)) }
    }

/**
 * THEME in OPTIONS (both apps): four tiles in two columns, each painted in its own theme's colours
 * (background, text, accent stroke), so you see what you pick.
 * The current theme is framed in the accent colour. A tap saves the theme and rebuilds the screen.
 * Right after, if the other app is installed, a window asks whether to apply it there too:
 * nothing changes in the other app without that yes.
 */
object ThemeOptions {
    /** Scroll position of OPTIONS to restore after the rebuild (-1: no rebuild pending). */
    var reopenAt = -1
    /** The theme just changed here: offer to apply it to the other app as well. */
    private var offerPending = false
    /** The window on screen, so there is never two of them and it closes with its screen. */
    private var dialog: android.app.Dialog? = null

    /** The screen goes away (rebuilt by Android): its window goes with it, the question stays pending. */
    fun forgetDialog(a: android.app.Activity) {
        dialog?.takeIf { it.ownerActivity === a }?.let { runCatching { it.dismiss() }; dialog = null }
    }

    private fun name(ctx: android.content.Context, id: String) = ctx.getString(when (id) {
        "nuit" -> app.sakixi.commun.R.string.theme_night
        "ambre" -> app.sakixi.commun.R.string.theme_amber
        "papier" -> app.sakixi.commun.R.string.theme_paper
        else -> app.sakixi.commun.R.string.theme_ink
    })

    fun tiles(ctx: android.content.Context, mono: android.graphics.Typeface, rebuild: () -> Unit): android.view.View =
        android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val d = ctx.resources.displayMetrics.density
            setPadding(0, (14 * d).toInt(), 0, (6 * d).toInt())
            Palette.THEMES.chunked(2).forEachIndexed { r, pair ->
                addView(android.widget.LinearLayout(ctx).apply {
                    pair.forEachIndexed { c, t ->
                        addView(Tile(ctx, t, name(ctx, t.id).uppercase(ctx.resources.configuration.locales[0]), mono).apply {
                            setOnClickListener {
                                if (t.id == Palette.theme.id) return@setOnClickListener
                                performHapticFeedback(android.view.HapticFeedbackConstants.SEGMENT_TICK)
                                Palette.select(ctx, t.id)
                                offerPending = ThemeSync.otherApp(ctx) != null
                                rebuild()
                            }
                        }, android.widget.LinearLayout.LayoutParams(0, (84 * d).toInt(), 1f).apply {
                            if (c == 1) marginStart = (10 * d).toInt()
                        })
                    }
                }, android.widget.LinearLayout.LayoutParams(-1, -2).apply { if (r > 0) topMargin = (10 * d).toInt() })
            }
        }

    /** One tile: the theme in miniature. Like the panel tiles: name at the top, accent stroke at the bottom. */
    private class Tile(ctx: android.content.Context, val t: Palette.Theme, val label: String, mono: android.graphics.Typeface) : android.view.View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val isCurrent = t.id == Palette.theme.id
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val pLabel = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            typeface = mono; textSize = 12.5f * d; letterSpacing = 0.06f; color = t.text
        }
        init {
            isClickable = true; isSelected = isCurrent
            contentDescription = label.lowercase()
        }
        override fun setPressed(pressed: Boolean) {
            super.setPressed(pressed)
            animate().scaleX(if (pressed) 0.97f else 1f).scaleY(if (pressed) 0.97f else 1f).setDuration(120).setInterpolator(EASE_OUT).start()
        }
        override fun onDraw(c: android.graphics.Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val m = 12 * d
            p.style = android.graphics.Paint.Style.FILL; p.color = t.background; c.drawRect(0f, 0f, w, h, p)
            c.drawText(label, m, m + 12 * d, pLabel)
            p.color = t.textSecondary; c.drawRect(m, h - m - 14 * d, m + 46 * d, h - m - 13 * d, p)   // a line of secondary text
            p.color = t.accentLine; c.drawRect(m, h - m - 2 * d, m + 28 * d, h - m, p)               // the accent stroke
            // Frame: thick accent for the current theme, thin LINE otherwise (keeps a same-background tile visible).
            p.style = android.graphics.Paint.Style.STROKE
            p.strokeWidth = if (isCurrent) 2 * d else d
            p.color = if (isCurrent) Palette.ACCENT else Palette.LINE
            val e = p.strokeWidth / 2
            c.drawRect(e, e, w - e, h - e, p)
        }
    }

    /**
     * After the rebuild that follows a theme change: the "Apply this theme to Tozen Phone too?" window.
     * Called by the screen once built. Does nothing when there is nothing to offer.
     */
    fun offerIfNeeded(a: android.app.Activity, mono: android.graphics.Typeface, monoLight: android.graphics.Typeface) {
        val other = ThemeSync.otherApp(a)
        if (!offerPending || other == null) { offerPending = false; return }
        // The question stays pending until answered: if Android rebuilds the screen meanwhile
        // (the matching wallpaper changes the system colours), it opens again.
        val d = a.resources.displayMetrics.density
        val otherName = if (other == "app.tozen.launcher") "Tozen Home" else "Tozen Phone"
        dialog?.let { runCatching { it.dismiss() } }
        val dialog = android.app.Dialog(a).apply { setOwnerActivity(a) }
        this.dialog = dialog
        fun action(label: String, colour: Int, run: () -> Unit) = android.widget.TextView(a).apply {
            text = label; typeface = mono; textSize = 12f; letterSpacing = 0.12f; setTextColor(colour)
            setPadding((14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
            setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.SEGMENT_TICK); offerPending = false; run(); dialog.dismiss() }
        }
        val box = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Palette.BACKGROUND); setStroke(d.toInt().coerceAtLeast(1), Palette.LINE)
            }
            setPadding((24 * d).toInt(), (24 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
            addView(android.widget.TextView(a).apply {
                text = a.getString(app.sakixi.commun.R.string.theme_question, otherName)
                typeface = monoLight; textSize = 18f; setTextColor(Palette.TEXT); setLineSpacing(4 * d, 1f)
                setPadding(0, 0, (14 * d).toInt(), (18 * d).toInt())
            })
            addView(android.widget.LinearLayout(a).apply {
                gravity = android.view.Gravity.END
                addView(action(a.getString(app.sakixi.commun.R.string.theme_no), Palette.TEXT_SECONDARY) {})
                addView(action(a.getString(app.sakixi.commun.R.string.theme_yes), Palette.ACCENT) { ThemeSync.send(a, Palette.theme.id) })
            }, android.widget.LinearLayout.LayoutParams(-1, -2))
        }
        dialog.setOnCancelListener { offerPending = false }
        dialog.setOnDismissListener { if (this.dialog === dialog) this.dialog = null }   // back or tap outside = not now
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(box)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            setLayout(a.resources.displayMetrics.widthPixels - (56 * d).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(if (Palette.theme.isLight) 0.35f else 0.7f)
        }
        a.window.decorView.post { if (!a.isFinishing && !a.isDestroyed && this.dialog === dialog) dialog.show() }
    }
}
