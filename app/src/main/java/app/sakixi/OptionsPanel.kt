package app.sakixi

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Tozen Home options, stored on the phone. Keys are stored data: never rename them. */
object UserPrefs {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("sakixi", Context.MODE_PRIVATE)
    fun weather(ctx: Context) = prefs(ctx).getBoolean("opt_meteo", true)
    /** Breezy missing = weather hidden, switch included (same rule as SHAZAM). The choice is kept for its return. */
    fun breezyInstalled(ctx: Context) = ctx.packageManager.getLaunchIntentForPackage("org.breezyweather") != null
    fun weatherVisible(ctx: Context) = weather(ctx) && breezyInstalled(ctx)
    fun calendar(ctx: Context) = prefs(ctx).getBoolean("opt_agenda", true)
    fun clock12h(ctx: Context) = prefs(ctx).getBoolean("opt_12h", false)
    fun vibrations(ctx: Context) = prefs(ctx).getBoolean("opt_vibrations", true)
    fun player(ctx: Context) = prefs(ctx).getBoolean("opt_lecteur", true)
    fun set(ctx: Context, key: String, on: Boolean) { prefs(ctx).edit().putBoolean(key, on).commit() }   // commit: nothing lost if the app is killed right after
}

/**
 * OPTIONS panel (long press on the clock). Everything applies and saves on tap.
 * Entries and panel tiles are edited in place, not here.
 */
@SuppressLint("ViewConstructor")
class OptionsPanel(ctx: Context, private val mono: Typeface, private val monoLight: Typeface,
                   private val onCloseRequest: () -> Unit, private val onChange: () -> Unit) : LinearLayout(ctx) {
    private lateinit var weatherRow: View
    private lateinit var notificationsRow: View
    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()
    val isOpen get() = visibility == VISIBLE
    private val stateUpdaters = ArrayList<() -> Unit>()

    private fun sectionLabel(t: String) = TextView(context).apply {
        text = t; typeface = mono; textSize = 12f; letterSpacing = 0.12f; setTextColor(Palette.TEXT_SECONDARY)
    }
    private fun note(t: String) = TextView(context).apply {
        text = t; typeface = mono; textSize = 11f; letterSpacing = 0.08f; setTextColor(Palette.TEXT_SECONDARY); setLineSpacing(0f, 1.3f)
    }
    private fun link(t: String, colour: Int, run: (() -> Unit)?) = TextView(context).apply {
        text = t; typeface = mono; textSize = 12f; letterSpacing = 0.12f; setTextColor(colour)
        setPadding(0, dp(12f), 0, dp(12f))
        run?.let { f -> setOnClickListener { performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); f() } }
    }

    /** "Label … ON / OFF" row: the whole row toggles. */
    private fun switchRow(label: String, read: () -> Boolean, write: (Boolean) -> Unit): View {
        val state = TextView(context).apply { typeface = mono; textSize = 12f; letterSpacing = 0.12f }
        val update = { val on = read(); state.text = if (on) "ON" else "OFF"; state.setTextColor(if (on) Palette.ACCENT else Palette.TEXT_SECONDARY) }
        stateUpdaters += update
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12f), 0, dp(12f))
            addView(TextView(context).apply { text = label; typeface = monoLight; textSize = 18f; setTextColor(Palette.TEXT) }, LayoutParams(0, -2, 1f))
            addView(state)
            setOnClickListener { write(!read()); update(); onChange(); performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK) }
        }
    }

    private lateinit var chibi: android.widget.ImageView
    private lateinit var scroller: ScrollView

    init {
        orientation = VERTICAL
        setBackgroundColor(Palette.BACKGROUND)
        isClickable = true
        visibility = GONE
        // No bottom padding: the illustration sits against the screen edge, under the gesture bar.
        setPadding(dp(28f), dp(72f), dp(28f), 0)
        // Header like the panel and EDIT: title left (accent underline), action right in accent.
        val header = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(ctx).apply { text = context.getString(R.string.opt_titre); typeface = mono; textSize = 15f; letterSpacing = 0.08f; setTextColor(Palette.TEXT) })
        header.addView(View(ctx), LayoutParams(0, 1, 1f))
        header.addView(link(context.getString(R.string.fermer), Palette.ACCENT) { onCloseRequest() })
        addView(header)
        addView(View(ctx).apply { setBackgroundColor(Palette.ACCENT_LINE) }, LayoutParams(dp(28f), dp(2f)).apply { topMargin = dp(2f) })

        val body = LinearLayout(ctx).apply { orientation = VERTICAL }
        body.addView(sectionLabel(context.getString(R.string.opt_accueil)).apply { setPadding(0, dp(32f), 0, 0) })
        weatherRow = switchRow(context.getString(R.string.opt_meteo), { UserPrefs.weather(context) }) { UserPrefs.set(context, "opt_meteo", it) }
        body.addView(weatherRow)
        body.addView(switchRow(context.getString(R.string.opt_agenda), { UserPrefs.calendar(context) }) { UserPrefs.set(context, "opt_agenda", it) })
        body.addView(switchRow(context.getString(R.string.opt_lecteur), { UserPrefs.player(context) }) { UserPrefs.set(context, "opt_lecteur", it) })
        body.addView(switchRow(context.getString(R.string.opt_12h), { UserPrefs.clock12h(context) }) { UserPrefs.set(context, "opt_12h", it) })
        // Notification access not granted yet: offered here and on the home screen. Hidden once granted.
        notificationsRow = LinearLayout(ctx).apply {
            orientation = VERTICAL
            addView(link(context.getString(R.string.opt_notifs), Palette.ACCENT) { Notifications.openAccessSettings(context) })
            addView(note(context.getString(R.string.opt_notifs_note)))
        }
        body.addView(notificationsRow)

        body.addView(sectionLabel(context.getString(R.string.opt_confort)).apply { setPadding(0, dp(36f), 0, 0) })
        body.addView(switchRow(context.getString(R.string.opt_vibrations), { UserPrefs.vibrations(context) }) { UserPrefs.set(context, "opt_vibrations", it) })

        // THEME: a tap rebuilds the screen with the new palette, OPTIONS reopened at the same place.
        body.addView(sectionLabel(context.getString(app.sakixi.commun.R.string.theme_title)).apply { setPadding(0, dp(36f), 0, 0) })
        body.addView(ThemeOptions.tiles(context, mono) {
            ThemeOptions.reopenAt = scroller.scrollY
            (context as? android.app.Activity)?.recreate()
        })

        body.addView(sectionLabel(context.getString(R.string.opt_fond)).apply { setPadding(0, dp(36f), 0, 0) })
        body.addView(matchingWallpaperRow())
        body.addView(note(context.getString(R.string.opt_fond_note)))

        body.addView(sectionLabel(context.getString(R.string.opt_gestes)).apply { setPadding(0, dp(36f), 0, dp(8f)) })
        body.addView(gestureRows(context, mono, listOf(
            context.getString(R.string.g_tirer_liste) to context.getString(R.string.g_chercher),
            context.getString(R.string.g_long_entree) to context.getString(R.string.g_modifier),
            context.getString(R.string.g_long_heure) to context.getString(R.string.opt_titre),
            context.getString(R.string.g_toucher_icones) to context.getString(R.string.g_panneau),
            context.getString(R.string.g_toucher_heure) to context.getString(R.string.g_horloge),
            context.getString(R.string.g_toucher_date) to context.getString(R.string.g_agenda),
        )))

        body.addView(sectionLabel(context.getString(R.string.opt_langue)).apply { setPadding(0, dp(36f), 0, 0) })
        body.addView(languageRows(context, mono, monoLight, context.getString(R.string.langue_auto)))

        body.addView(sectionLabel(context.getString(R.string.opt_apropos)).apply { setPadding(0, dp(36f), 0, dp(4f)) })
        val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()
        body.addView(TextView(ctx).apply {
            text = "Tozen Home" + if (version.isNotEmpty()) "  ·  $version" else ""
            typeface = monoLight; textSize = 18f; setTextColor(Palette.TEXT); setPadding(0, dp(8f), 0, dp(4f))
        })
        body.addView(link(context.getString(R.string.opt_par), Palette.TEXT_SECONDARY) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://sakie.me")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        })
        body.addView(note(context.getString(R.string.opt_credits)).apply { setPadding(0, dp(4f), 0, dp(32f)) })

        // Author's note, then the illustration at the very bottom (cut mid-shorts, it leaves the screen edge).
        body.addView(TextView(ctx).apply {
            text = "Made with care, curiosity,\nand a little stubbornness.\nThank you for using Tozen Home ღ\n\n- Sakuya"
            typeface = monoLight; textSize = 14f; setTextColor(Palette.TEXT); gravity = Gravity.CENTER
            setLineSpacing(dp(6f).toFloat(), 1f); setPadding(0, dp(8f), 0, dp(28f))
        }, LayoutParams(-1, -2))
        chibi = android.widget.ImageView(ctx).apply {
            setImageResource(R.drawable.chibi); adjustViewBounds = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        body.addView(chibi, LayoutParams((resources.displayMetrics.widthPixels * 0.62f).toInt(), -2).apply { gravity = Gravity.CENTER_HORIZONTAL })

        scroller = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(body) }
        addView(scroller, LayoutParams(-1, 0, 1f))
    }

    /** Off: explains, then opens Android's live-wallpaper preview. On: opens Android's wallpaper picker. */
    private fun matchingWallpaperRow(): View {
        val state = TextView(context).apply { typeface = mono; textSize = 12f; letterSpacing = 0.12f }
        val update = {
            if (MatchingWallpaper.isActive(context)) { state.text = "ON"; state.setTextColor(Palette.ACCENT) }
            else { state.text = "OFF"; state.setTextColor(Palette.TEXT_SECONDARY) }
        }
        stateUpdaters += update
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12f), 0, dp(12f))
            addView(TextView(context).apply { text = context.getString(R.string.opt_fond_noir); typeface = monoLight; textSize = 18f; setTextColor(Palette.TEXT) }, LayoutParams(0, -2, 1f))
            addView(state)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                val ok = if (MatchingWallpaper.isActive(context)) runCatching {
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), context.getString(R.string.fond_choix)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess else { explainWallpaper(); true }
                if (!ok) android.widget.Toast.makeText(context, context.getString(R.string.fond_refus), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Android's live-wallpaper preview has no words: say what comes and what to tap first. Same style as the shared-theme window. */
    private fun explainWallpaper() {
        val a = context as? android.app.Activity ?: run { MatchingWallpaper.offer(context); return }
        val d = resources.displayMetrics.density
        val dialog = android.app.Dialog(a)
        fun action(label: String, colour: Int, run: () -> Unit) = TextView(a).apply {
            text = label; typeface = mono; textSize = 12f; letterSpacing = 0.12f; setTextColor(colour)
            setPadding((14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK); dialog.dismiss(); run() }
        }
        val box = LinearLayout(a).apply {
            orientation = VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Palette.BACKGROUND); setStroke(d.toInt().coerceAtLeast(1), Palette.LINE)
            }
            setPadding((24 * d).toInt(), (24 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
            addView(TextView(a).apply {
                text = a.getString(R.string.fond_explication)
                typeface = monoLight; textSize = 16f; setTextColor(Palette.TEXT); setLineSpacing(4 * d, 1f)
                setPadding(0, 0, (14 * d).toInt(), (18 * d).toInt())
            })
            addView(LinearLayout(a).apply {
                gravity = Gravity.END
                addView(action(a.getString(R.string.fond_annuler), Palette.TEXT_SECONDARY) {})
                addView(action(a.getString(R.string.fond_continuer), Palette.ACCENT) {
                    if (!MatchingWallpaper.offer(a)) android.widget.Toast.makeText(a, a.getString(R.string.fond_refus), android.widget.Toast.LENGTH_SHORT).show()
                })
            }, LayoutParams(-1, -2))
        }
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(box)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            setLayout(resources.displayMetrics.widthPixels - (56 * d).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(if (Palette.theme.isLight) 0.35f else 0.7f)
        }
        dialog.show()
    }

    /** Updates ON / OFF states without reopening anything. */
    fun refresh() = stateUpdaters.forEach { it() }

    /** Scroll position (kept when Android rebuilds the screen). */
    val position get() = scroller.scrollY

    /** instant: reopening after a screen rebuild, no animation (OPTIONS were already there). */
    fun open(position: Int = 0, instant: Boolean = false) {
        weatherRow.visibility = if (UserPrefs.breezyInstalled(context)) View.VISIBLE else View.GONE
        notificationsRow.visibility = if (Notifications.isGranted(context)) View.GONE else View.VISIBLE
        stateUpdaters.forEach { it() }
        scroller.scrollTo(0, 0)   // always from the top (except after a theme change)
        if (position > 0) scroller.post { scroller.scrollTo(0, position) }
        visibility = VISIBLE
        if (instant) { animate().cancel(); alpha = 1f; translationY = 0f; return }
        alpha = 0f; translationY = dp(16f).toFloat()
        animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(EASE_OUT).start()
    }

    fun close() {
        animate().cancel()
        animate().alpha(0f).setDuration(130).setInterpolator(EASE_OUT).withEndAction { visibility = GONE }.start()
    }
}

/** The matching live wallpaper (LiveWallpaper): is it set, and Android's screen that offers it. */
object MatchingWallpaper {
    fun isActive(ctx: Context) = runCatching {
        android.app.WallpaperManager.getInstance(ctx).wallpaperInfo?.packageName == ctx.packageName
    }.getOrDefault(false)
    fun offer(ctx: Context): Boolean = runCatching {
        ctx.startActivity(Intent(android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, android.content.ComponentName(ctx, LiveWallpaper::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
}
