package app.sakixi

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(FontScale.wrap(base))

    private lateinit var mono: Typeface
    private lateinit var home: HomeView
    private lateinit var search: LinearLayout
    private lateinit var searchField: EditText
    private lateinit var results: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var stateReader: DeviceStateReader
    private lateinit var shell: ShellAccess

    private lateinit var store: EntryStore
    private lateinit var editor: LinearLayout
    private lateinit var editTitle: TextView
    private lateinit var neighbours: TextView
    private lateinit var nameField: EditText
    private lateinit var removeButton: TextView
    private var editing = -1            // index of the edited entry
    private var removeArmed = false     // REMOVE needs a second tap
    private var typingNumber = false    // the field takes a position number (otherwise a name)
    private var typingFolder = false    // the field takes the name of the folder to move the entry into
    private lateinit var folderButton: TextView
    private lateinit var actionRows: LinearLayout      // RENAME … REMOVE
    private lateinit var doneButton: TextView          // hidden while picking a folder (CANCEL is enough)
    private lateinit var folderScroller: ScrollView
    private lateinit var folderRows: LinearLayout      // folder picker (existing ones + new)
    private lateinit var orderButtons: List<TextView>
    /** Launchable packages, re-read on every return home. Returns true if they changed. */
    private var installed: Set<String> = emptySet()
    private fun rereadInstalled(): Boolean {
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val n = packageManager.queryIntentActivities(q, 0).map { it.activityInfo.packageName }.toSet()
        if (n == installed) return false
        installed = n; return true
    }
    /** Last possible position for the edited entry: in the main list, folders stay below. */
    private val lastPosition get() = if (home.folder == null) list.count { !it.isFolder } - 1 else list.size - 1
    private var addMode = false         // the search picks an app to add
    private var keyboardSeen = false    // the keyboard was open during the search

    private lateinit var controls: SystemControls
    private lateinit var panel: ControlPanel
    private lateinit var options: OptionsPanel

    // While the panel is open, redraw it regularly to follow the real states.
    private val panelRefresh = object : Runnable {
        override fun run() { panel.invalidate(); handler.postDelayed(this, 700) }
    }

    // ---------------- Transitions (panel, editor) ----------------
    // In: fade + slight zoom from the touched element. Out: faster. Under 250 ms.
    private fun appear(v: View, px: Float, py: Float, scale: Float, duration: Long) {
        v.animate().cancel()
        v.pivotX = px; v.pivotY = py
        v.alpha = 0f; v.scaleX = scale; v.scaleY = scale
        v.visibility = View.VISIBLE
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(duration).setInterpolator(EASE_OUT)
            .setUpdateListener { blurHome(v.alpha) }.withEndAction { blurHome(0f) }.start()
    }
    private fun disappear(v: View, scale: Float, duration: Long) {
        if (v.visibility != View.VISIBLE) return
        v.animate().cancel()
        v.animate().alpha(0f).scaleX(scale).scaleY(scale).setDuration(duration).setInterpolator(EASE_OUT)
            .setUpdateListener { blurHome(v.alpha) }
            .withEndAction { blurHome(0f); v.visibility = View.GONE; v.alpha = 1f; v.scaleX = 1f; v.scaleY = 1f }.start()
    }
    private fun d(v: Float) = v * resources.displayMetrics.density

    /**
     * During a transition the home screen blurs with the incoming screen's opacity:
     * never two readable texts on top of each other. Blur removed when done (the top screen is opaque).
     */
    private fun blurHome(a: Float) {
        val r = a * d(16f)
        home.setRenderEffect(if (a <= 0.01f || a >= 0.999f) null
            else android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP))
    }

    private fun openPanel() {
        // Once, on first panel open: "nearby devices", to show a connected Bluetooth device.
        if (!isGranted(android.Manifest.permission.BLUETOOTH_CONNECT) && !getSharedPreferences("sakixi", MODE_PRIVATE).getBoolean("bt_demande", false)) {
            getSharedPreferences("sakixi", MODE_PRIVATE).edit().putBoolean("bt_demande", true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 1)
        }
        // Shizuku running but not authorised yet: ask (Shizuku's own window).
        if (shell.shizukuRunning && !shell.granted) shell.requestPermission { panel.invalidate() }
        controls.refreshBrightness { panel.invalidate() }
        panel.reload()   // an app installed or removed meanwhile (Shazam): tiles follow
        // The panel unfolds from the status grid (top right), where it was touched.
        appear(panel, home.width - d(88f), d(92f), 0.92f, 220)
        handler.removeCallbacks(panelRefresh); handler.post(panelRefresh)
    }

    private fun closePanel() {
        if (panel.isEditing) panel.finishEditing()   // closed mid-EDIT: keep what was done
        panel.pivotX = home.width - d(88f); panel.pivotY = d(92f)
        disappear(panel, 0.95f, 150)
        handler.removeCallbacks(panelRefresh)
    }

    private fun toggle(t: PanelTile) {
        if (t == PanelTile.SHAZAM) { startShazam(); return }
        if (t == PanelTile.CALCULATOR || t == PanelTile.TIMER) { openTool(t); return }
        if (!controls.toggle(t)) {
            // No Shizuku: open Android's panel or settings page instead.
            runCatching { startActivity(controls.settingsIntent(t, fallback = true)) }
        }
        panel.invalidate()
    }

    /** Tool tiles: the phone's calculator, or the timer of Android's clock. */
    private fun openTool(t: PanelTile) {
        if (t == PanelTile.CALCULATOR) {
            // The app declared as calculator; otherwise one whose package contains "calc".
            val pkg = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR), 0)
                .firstOrNull()?.activityInfo?.packageName ?: apps.firstOrNull { "calc" in it.pkg }?.pkg
            if (pkg != null) launch(pkg) else toast(getString(R.string.m_pas_calc))
            return
        }
        openOrSay(Intent(android.provider.AlarmClock.ACTION_SET_TIMER).putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, false),
            getString(R.string.m_pas_minuteur))
    }

    // Fewest dependencies: ask Android for "a clock", "a calendar", and the person's chosen app answers.
    // If nothing answers, say so: never a silent failure.
    private fun openOrSay(i: Intent, ifNothing: String) {
        runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { toast(ifNothing) }
    }
    private fun toast(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()

    /** SHAZAM tile: Shazam opens and listens at once. Otherwise just open Shazam. */
    private fun startShazam() {
        val listen = Intent("com.shazam.android.intent.actions.START_TAGGING")
            .setPackage("com.shazam.android").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(listen) }.onFailure { launch("com.shazam.android") }
    }

    /** A launchable app, for the search. */
    private class App(val name: String, val pkg: String, val key: String)
    private var apps: List<App> = emptyList()
    private var matches: List<App> = emptyList()

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        Palette.applyToWindow(this)   // window background and system bars from the theme
        ThemeSync.track(this)         // remembers this screen's theme (see Palette.isStale)
        mono = Typeface.createFromAsset(assets, "mono.ttf")
        val monoLight = Typeface.createFromAsset(assets, "mono-light.ttf")

        store = EntryStore(this)
        rereadInstalled()
        home = HomeView(
            this, store.list, mono, monoLight,
            isInstalled = { it.isFolder || it.pkg in installed },
            onLaunch = { launch(it.pkg) },
            onOpenSearch = { openSearch() },
            onOpenTailscale = { launch("com.tailscale.ipn") },
            isShizukuRunning = { ::shell.isInitialized && shell.shizukuRunning },
            onOpenShizuku = { launch("moe.shizuku.privileged.api") },
            onStatusGridTap = { openPanel() },
            onOpenWeather = { launch("org.breezyweather") },
            onEdit = { openEditor(it) },
            onAdd = { openSearch(add = true) },
        )
        shell = ShellAccess(this)
        home.onPlayerTap = { when (it) { 0 -> Notifications.playPause(); 1 -> Notifications.next(); else -> Notifications.nowPlaying?.let { p -> launch(p.pkg) } } }
        home.onOpenClock = {
            openOrSay(Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS), getString(R.string.m_pas_horloge))
        }
        home.onOpenCalendar = {
            val now = android.net.Uri.parse("content://com.android.calendar/time/" + System.currentTimeMillis())
            // Apps declaring themselves as calendar (a "view a date" request also caught file viewers).
            val calendar = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
            if (calendar.resolveActivity(packageManager) != null) openOrSay(calendar, "")
            else openOrSay(Intent(Intent.ACTION_VIEW, now), getString(R.string.m_pas_agenda))
        }
        home.onOpenEvent = { ev ->
            val view = Intent(Intent.ACTION_VIEW,
                android.content.ContentUris.withAppendedId(android.provider.CalendarContract.Events.CONTENT_URI, ev.id))
                .putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, ev.start)
                .putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME, ev.end)
            openOrSay(view, getString(R.string.m_pas_agenda))
        }
        Notifications.onChange = { home.badges = Notifications.badges; home.nowPlaying = if (UserPrefs.player(this)) Notifications.nowPlaying else null }
        // Shizuku starting or stopping: the restart alert appears or goes at once.
        rikka.shizuku.Shizuku.addBinderReceivedListenerSticky { home.post { home.invalidate(); panel.invalidate() } }
        rikka.shizuku.Shizuku.addBinderDeadListener { home.post { home.invalidate(); panel.invalidate() } }
        controls = SystemControls(this, shell)
        panel = ControlPanel(
            this, controls, mono,
            // Shizuku not installed: no alert (same rule as Shazam and Breezy: missing = invisible).
            isShizukuReady = { shell.granted || !home.shizukuInstalled },
            onToggle = { t -> toggle(t) },
            onOpenSetting = { t ->
                if (t == PanelTile.SHAZAM) launch("com.shazam.android")   // long press: Shazam, without listening
                else if (t == PanelTile.CALCULATOR || t == PanelTile.TIMER) openTool(t)
                else runCatching { startActivity(controls.settingsIntent(t, fallback = false)) }
            },
            onOpenShizuku = { launch("moe.shizuku.privileged.api") },
            onClose = { closePanel() },
        ).apply { visibility = View.GONE }
        stateReader = DeviceStateReader(this) { home.deviceState = it }

        val root = FrameLayout(this)
        root.addView(home)
        root.addView(buildSearch())
        root.addView(buildEditor())
        root.addView(panel)
        options = OptionsPanel(this, mono, monoLight, onCloseRequest = { options.close() }, onChange = { applyPrefs() })
        root.addView(options)
        hideCovered(root, listOf(search, editor, panel, options))   // screen reader: nothing under the top layer
        home.onOpenOptions = { if (search.visibility != View.VISIBLE && editor.visibility != View.VISIBLE) options.open() }
        panel.onOpenOptions = { closePanel(); options.open() }
        // OPTIONS reopened at the same place after a theme change, or when Android rebuilt the screen
        // (the matching wallpaper changes system colours, which restarts apps).
        val optionsY = if (ThemeOptions.reopenAt >= 0) ThemeOptions.reopenAt else saved?.getInt("options_y", -1) ?: -1
        ThemeOptions.reopenAt = -1
        if (optionsY >= 0) options.open(optionsY, instant = true)
        ThemeOptions.offerIfNeeded(this, mono, monoLight)
        setContentView(root)
        home.onInviteTap = { which ->
            when (which) {
                0 -> requestAccess(PERM_WEATHER, 2)
                1 -> requestAccess(PERM_CALENDAR, 3)
                else -> Notifications.openAccessSettings(this)
            }
        }
        welcome(root)
        applyPrefs()

        // No Android status bar on the home screen. A swipe from the top brings it back briefly.
        window.insetsController?.let {
            it.hide(WindowInsets.Type.statusBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
    }

    /** Home gesture while already home: back to the start state (an edit in progress is left alone). */
    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        if (i.hasCategory(Intent.CATEGORY_HOME)) {
            if (panel.visibility == View.VISIBLE) closePanel()
            if (options.isOpen) options.close()
            if (search.visibility == View.VISIBLE) closeSearch()
            if (editor.visibility != View.VISIBLE) home.closeFolder()
        }
    }

    /** Back: closes what is open, in order. On the home screen, does nothing. */
    private fun back() {
        if (panel.visibility == View.VISIBLE && panel.isEditing) panel.finishEditing()   // leave EDIT first
        else if (panel.visibility == View.VISIBLE) closePanel()
        else if (options.isOpen) options.close()
        else if (editor.visibility == View.VISIBLE && folderPickerOpen) closeFolderPicker()
        else if (editor.visibility == View.VISIBLE) closeEditor()
        else if (search.visibility == View.VISIBLE) closeSearch()
        else if (home.folder != null) home.closeFolder()
    }

    // ---------------- Button navigation: Tozen brings its own back gesture ----------------
    // When Android uses buttons, the button bar is hidden on this screen (a swipe from the bottom brings it back)
    // and the edge swipe works as in gesture mode: left or right edge towards the middle = back.
    // In Android's gesture mode, none of this: Android handles it.
    private var buttonNav = false
    private var edgeStart = 0     // -1 = left edge, +1 = right edge, 0 = not an edge gesture
    private var edgeX = 0f; private var edgeY = 0f

    private fun readNavigationMode() {
        // 0 = three buttons, 1 = two buttons, 2 = gestures (system setting, readable by any app).
        buttonNav = runCatching { android.provider.Settings.Secure.getInt(contentResolver, "navigation_mode") != 2 }.getOrDefault(false)
        window.insetsController?.let {
            if (buttonNav) it.hide(WindowInsets.Type.navigationBars()) else it.show(WindowInsets.Type.navigationBars())
        }
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (!buttonNav) return super.dispatchTouchEvent(e)
        val edgeWidth = d(22f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                edgeStart = when { e.x < edgeWidth -> -1; e.x > window.decorView.width - edgeWidth -> 1; else -> 0 }
                edgeX = e.x; edgeY = e.y
            }
            MotionEvent.ACTION_MOVE -> if (edgeStart != 0) {
                val inward = (e.x - edgeX) * -edgeStart   // positive = moving away from the edge
                if (inward > d(64f) && inward > abs(e.y - edgeY) * 1.5f) {
                    edgeStart = 0
                    // The gesture is ours: cancel what it was doing in the view below.
                    val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel); cancel.recycle()
                    window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.SEGMENT_TICK)
                    back()
                    ignoreUntilUp = true
                    return true
                }
            }
        }
        if (ignoreUntilUp) {
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) ignoreUntilUp = false
            return true
        }
        return super.dispatchTouchEvent(e)
    }
    private var ignoreUntilUp = false

    override fun onDestroy() { ThemeOptions.forgetDialog(this); ThemeSync.forget(this); super.onDestroy() }

    override fun onSaveInstanceState(b: Bundle) {
        super.onSaveInstanceState(b)
        if (::options.isInitialized && options.isOpen) b.putInt("options_y", options.position)
    }

    override fun onResume() {
        super.onResume()
        // Theme changed (here or in the other app): rebuild with the new palette.
        if (Palette.isStale(this)) { recreate(); return }
        if (options.isOpen) options.refresh()   // back from Android's wallpaper screen
        closeSearch()
        setHaptics(window.decorView, UserPrefs.vibrations(this))
        if (reopenSearch) { reopenSearch = false; handler.post { openSearch() } }
        readNavigationMode()   // may have changed while away
        // Back from an app: main list, not the folder, no slide.
        if (editor.visibility != View.VISIBLE) home.closeFolder(animate = false)
        // List sent from the PC while away?
        val appsChanged = rereadInstalled()
        if (store.rereadIfChanged()) { closeEditor(); home.listChanged(0) }   // new list: drum and list back to the top
        else if (appsChanged) { closeEditor(); home.listChanged() }           // app installed or removed: the list follows
        // App list for the PC (applis.txt), updated in the background.
        Thread {
            val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val l = packageManager.queryIntentActivities(q, 0)
                .filter { it.activityInfo.packageName != packageName }
                .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
                .distinctBy { it.second }.sortedBy { stripAccents(it.first) }
            store.writeAppList(l)
        }.start()
        tick()
        stateReader.start()
        handler.removeCallbacks(weatherRefresh); handler.post(weatherRefresh)
        handler.removeCallbacks(calendarRefresh); handler.post(calendarRefresh)
        Notifications.start(this)
        home.badges = Notifications.badges; home.nowPlaying = if (UserPrefs.player(this)) Notifications.nowPlaying else null
        // Breezy installed or removed while away: the weather line appears or goes, the rest follows.
        if (!UserPrefs.weatherVisible(this)) home.weather = null
        home.setTopRows(UserPrefs.weatherVisible(this), UserPrefs.calendar(this), UserPrefs.player(this))
        updateInvites()
        home.tailscaleInstalled = packageManager.getLaunchIntentForPackage("com.tailscale.ipn") != null
        home.shizukuInstalled = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api") != null
        // Shizuku restarted since last time: ask for its binder again (it does not send it on its own).
        if (!shell.shizukuRunning) runCatching { rikka.shizuku.ShizukuProvider.requestBinderForNonProviderProcess(this) }
        if (panel.visibility == View.VISIBLE) { handler.removeCallbacks(panelRefresh); handler.post(panelRefresh) }
    }

    // No permission request at startup: one welcome screen while Tozen Home is not the home app,
    // then each access is asked when the thing needing it is tapped.
    private val PERM_WEATHER = "org.breezyweather.READ_PROVIDER"
    private val PERM_CALENDAR = android.Manifest.permission.READ_CALENDAR
    private fun isGranted(p: String) = checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** "Show weather / next event / notifications" invites while the access is missing. */
    private fun updateInvites() {
        home.weatherInvite = if (UserPrefs.weatherVisible(this) && !isGranted(PERM_WEATHER)) getString(R.string.ac_inv_meteo) else null
        home.calendarInvite = if (UserPrefs.calendar(this) && !isGranted(PERM_CALENDAR)) getString(R.string.ac_inv_agenda) else null
        home.notificationsInvite = if (!Notifications.isGranted(this)) getString(R.string.ac_inv_notifs) else null
        home.invalidate()
    }

    /** Asks for the access; once refused for good Android no longer asks, so open the app's settings page. */
    private fun requestAccess(p: String, code: Int) {
        if (getSharedPreferences("sakixi", MODE_PRIVATE).getBoolean("refus_$p", false))
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", packageName, null))) }
        else requestPermissions(arrayOf(p), code)
    }

    /** Welcome screen: one sentence and a button, shown once, only if Tozen Home is not the home app. */
    private fun welcome(root: FrameLayout) {
        val prefs = getSharedPreferences("sakixi", MODE_PRIVATE)
        val roles = getSystemService(android.app.role.RoleManager::class.java)
        if (prefs.getBoolean("bienvenue_vue", false) || roles == null || roles.isRoleHeld(android.app.role.RoleManager.ROLE_HOME)) return
        prefs.edit().putBoolean("bienvenue_vue", true).apply()
        val dp = { v: Float -> d(v).toInt() }
        val monoLight = Typeface.createFromAsset(assets, "mono-light.ttf")
        lateinit var screen: LinearLayout
        val link = { t: String, colour: Int, run: () -> Unit -> TextView(this).apply {
            text = t; typeface = mono; textSize = 12f; letterSpacing = 0.12f; setTextColor(colour)
            setPadding(0, dp(14f), 0, dp(14f))
            setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.SEGMENT_TICK); run() }
        } }
        screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BACKGROUND); isClickable = true
            setPadding(dp(28f), dp(72f), dp(28f), dp(48f))
            addView(TextView(this@MainActivity).apply { text = getString(R.string.bv_titre); typeface = mono; textSize = 15f; letterSpacing = 0.08f; setTextColor(Palette.TEXT) })
            addView(View(this@MainActivity).apply { setBackgroundColor(Palette.ACCENT_LINE) }, LinearLayout.LayoutParams(dp(28f), dp(2f)).apply { topMargin = dp(2f) })
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.bv_texte); typeface = monoLight; textSize = 18f; setTextColor(Palette.TEXT)
                setLineSpacing(0f, 1.3f); setPadding(0, dp(32f), 0, dp(24f))
            })
            addView(link(getString(R.string.bv_definir), Palette.ACCENT) {
                // ForResult is required: without it Android does not know who asks and silently refuses.
                @Suppress("DEPRECATION") runCatching { startActivityForResult(roles.createRequestRoleIntent(android.app.role.RoleManager.ROLE_HOME), 5) }
                (screen.parent as? FrameLayout)?.removeView(screen)
            })
            addView(link(getString(R.string.bv_plus_tard), Palette.TEXT_SECONDARY) { (screen.parent as? FrameLayout)?.removeView(screen) })
        }
        root.addView(screen)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacksAndMessages(null)
        stateReader.stop()
        Notifications.stop()
    }

    private val tickRunnable = Runnable { tick() }

    /** Next event: re-read on return home, then every minute (an event starting or ending). */
    private val calendarRefresh: Runnable = object : Runnable {
        override fun run() {
            if (UserPrefs.calendar(this@MainActivity) && isGranted(PERM_CALENDAR))
                Thread { val ev = CalendarReader.read(this@MainActivity); home.post { if (UserPrefs.calendar(this@MainActivity)) { home.nextEvent = ev; home.invalidate() } } }.start()
            handler.postDelayed(this, 60_000L)
        }
    }

    /** Weather: re-read on return home, then every 10 minutes (Breezy updates itself). */
    private val weatherRefresh: Runnable = object : Runnable {
        override fun run() {
            if (UserPrefs.weatherVisible(this@MainActivity) && isGranted(PERM_WEATHER))
                Thread { val w = WeatherReader.read(this@MainActivity); home.post { if (UserPrefs.weatherVisible(this@MainActivity)) { home.weather = w; home.invalidate() } } }.start()
            handler.postDelayed(this, 10 * 60_000L)
        }
    }

    /** Options changed (or startup): everything applies at once. */
    private fun applyPrefs() {
        tick()
        if (!UserPrefs.weatherVisible(this)) home.weather = null
        else if (isGranted(PERM_WEATHER))
            Thread { val w = WeatherReader.read(this); home.post { if (UserPrefs.weatherVisible(this@MainActivity)) { home.weather = w; home.invalidate() } } }.start()
        if (!UserPrefs.calendar(this)) home.nextEvent = null
        else if (isGranted(PERM_CALENDAR))
            Thread { val ev = CalendarReader.read(this); home.post { if (UserPrefs.calendar(this@MainActivity)) { home.nextEvent = ev; home.invalidate() } } }.start()
        home.nowPlaying = if (UserPrefs.player(this)) Notifications.nowPlaying else null
        home.setTopRows(UserPrefs.weatherVisible(this), UserPrefs.calendar(this), UserPrefs.player(this))
        updateInvites()
        setHaptics(window.decorView, UserPrefs.vibrations(this))
        home.invalidate()
    }

    /** Turns the haptic tick on or off on every view. */
    private fun setHaptics(v: View, on: Boolean) {
        v.isHapticFeedbackEnabled = on
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) setHaptics(v.getChildAt(i), on)
    }

    /** Updates the time, then calls itself again right at the next minute. */
    private fun tick() {
        val now = Date()
        home.time = SimpleDateFormat(if (UserPrefs.clock12h(this)) "h:mm" else "HH:mm", Locale.FRENCH).format(now)
        if (::panel.isInitialized) panel.time = home.time
        val locale = resources.configuration.locales[0]
        home.date = SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale).format(now).uppercase(locale)
        handler.removeCallbacks(tickRunnable) // only the clock, not the panel refresh
        handler.postDelayed(tickRunnable, 60_000 - System.currentTimeMillis() % 60_000 + 50)
    }

    private fun launch(pkg: String) {
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    // ---------------- Search ----------------

    private fun buildSearch(): View {
        search = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BACKGROUND)
            visibility = View.GONE
            isClickable = true // touches do not reach the home screen
            setPadding(dp(28f), dp(72f), dp(28f), 0)
            // The keyboard shrinks the results area instead of covering it.
            setOnApplyWindowInsetsListener { v, ins ->
                val bottom = ins.getInsets(WindowInsets.Type.ime() or WindowInsets.Type.navigationBars()).bottom
                v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, bottom)
                // One back gesture: Android uses it first to close the keyboard;
                // when the keyboard closes during the search, the search closes with it.
                val keyboard = ins.isVisible(WindowInsets.Type.ime())
                if (keyboardSeen && !keyboard && visibility == View.VISIBLE) post { closeSearch() }
                keyboardSeen = keyboard
                ins
            }
        }

        val fieldRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fieldRow.addView(TextView(this).apply {
            text = "›"; typeface = mono; textSize = 22f; setTextColor(Palette.ACCENT)
            setPadding(0, 0, dp(12f), 0)
        })
        searchField = EditText(this).apply {
            typeface = mono; textSize = 20f; letterSpacing = 0.06f
            setTextColor(Palette.TEXT); setHintTextColor(Palette.TEXT_MUTED); hint = getString(R.string.m_recherche)
            background = null; setPadding(0, dp(10f), 0, dp(10f))
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            textCursorDrawable = GradientDrawable().apply { setColor(Palette.ACCENT); setSize(dp(2f), dp(24f)) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = filter(s.toString())
            })
            // Keyboard action key: copies the calculation result if any, otherwise launches the first match.
            setOnEditorActionListener { _, _, _ ->
                val r = if (addMode) null else Calculator.evaluate(text.toString())
                if (r != null) copy(r) else matches.firstOrNull()?.let { pick(it) }
                true
            }
        }
        fieldRow.addView(searchField, LinearLayout.LayoutParams(0, -2, 1f))
        search.addView(fieldRow)

        search.addView(View(this).apply { setBackgroundColor(Palette.ACCENT_LINE) },
            LinearLayout.LayoutParams(-1, dp(1f)).apply { bottomMargin = dp(8f) })

        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        search.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(results)
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        return search
    }

    private fun stripAccents(s: String) =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase(Locale.ROOT)

    private fun loadApps() {
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        apps = packageManager.queryIntentActivities(q, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map { val n = it.loadLabel(packageManager).toString(); App(n, it.activityInfo.packageName, stripAccents(n)) }
            .distinctBy { it.pkg }
            .sortedBy { it.key }
        store.writeAppList(apps.map { it.name to it.pkg })
        FunctionSearch.invalidate()
    }

    /** Tapped result: open it, or (add mode) append it to the list. */
    private fun pick(a: App) {
        if (!addMode) { launch(a.pkg); return }
        val added = Entry(a.name.uppercase(Locale.FRENCH), a.pkg)
        list += added   // into the open folder, if any
        store.save()    // sorts folders after entries: the new one is not necessarily last
        closeSearch()
        home.highlight(list.indexOf(added).coerceAtLeast(0))
    }

    /** The list shown: main list or the open folder's content. */
    private val list get() = home.entries

    // ---- Smart search: calculation first, apps, then contacts (opened in Tozen Phone).
    private fun copy(r: String) {
        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("calcul", r.replace(' ', ' ').replace(' ', ' ')))
        searchField.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
    }

    // Contacts: found by the launcher search, but they live in Tozen Phone:
    // tapping one opens its card there. Nothing is called from here.
    private class Contact(val name: String, val id: Long)
    private val PHONE = "app.tozen.phone"
    private fun hasPhoneApp() = packageManager.getLaunchIntentForPackage(PHONE) != null

    private fun contacts(t: String): List<Contact> {
        if (t.length < 2 || !hasPhoneApp() || !isGranted(android.Manifest.permission.READ_CONTACTS)) return emptyList()
        val uri = android.provider.ContactsContract.Contacts.CONTENT_FILTER_URI
        val res = ArrayList<Contact>()
        runCatching {
            contentResolver.query(android.net.Uri.withAppendedPath(uri, android.net.Uri.encode(t)),
                arrayOf(android.provider.ContactsContract.Contacts._ID, android.provider.ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
                "${android.provider.ContactsContract.Contacts.HAS_PHONE_NUMBER} = 1", null, null)?.use { c ->
                while (c.moveToNext() && res.size < 4) {
                    val name = c.getString(1) ?: continue
                    if (res.any { it.name.equals(name, true) }) continue
                    res += Contact(name, c.getLong(0))
                }
            }
        }
        return res
    }

    private fun openContact(id: Long) {
        runCatching {
            startActivity(Intent().setClassName(PHONE, "app.sakixi.telephone.TelephoneActivity").putExtra("contact", id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun sectionLabel(t: String) = TextView(this).apply {
        text = t; typeface = mono; textSize = 12f; letterSpacing = 0.12f; setTextColor(Palette.TEXT_SECONDARY)
        setPadding(0, dp(14f), 0, dp(4f))
    }

    private fun filter(typed: String) {
        val t = stripAccents(typed.trim())
        // Add mode: do not offer what is already in the list.
        val already = if (addMode) store.allPackages() else emptySet()
        val base = if (addMode) apps.filter { it.pkg !in already } else apps
        matches = if (t.isEmpty()) base else {
            val byName = base.filter { it.key.contains(t) }.sortedBy { if (it.key.startsWith(t)) 0 else 1 }
            // Then the apps that do what was typed ("photo", "mail"...), after the name matches.
            val byFunction = FunctionSearch.packages(this, typed)
            byName + base.filter { it.pkg in byFunction && it !in byName }
        }
        results.removeAllViews()
        // Calculation: "= 48" first; tap (or the action key) copies the result.
        val calc = if (addMode) null else Calculator.evaluate(typed)
        if (calc != null) {
            matches = emptyList()   // a calculation is not an app name
            results.addView(TextView(this).apply {
                text = "= $calc"; typeface = mono; textSize = 26f; letterSpacing = 0.04f
                setTextColor(Palette.TEXT); gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { copy(calc) }
            }, LinearLayout.LayoutParams(-1, dp(64f)))
            results.addView(sectionLabel(getString(R.string.m_copier)))
            return
        }
        for ((i, a) in matches.withIndex()) {
            val num = "%02d".format(i + 1)
            val txt = SpannableString("$num  ${a.name.uppercase(Locale.FRENCH)}")
            // The first result (the one the action key launches) is lit.
            txt.setSpan(ForegroundColorSpan(if (i == 0) Palette.ACCENT else Palette.TEXT_MUTED),
                0, num.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            results.addView(TextView(this).apply {
                text = txt; typeface = mono; textSize = 18f; letterSpacing = 0.06f
                setTextColor(if (i == 0) Palette.TEXT else Palette.TEXT_SECONDARY)
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(52f)
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed),
                        android.graphics.drawable.ColorDrawable(Palette.PRESSED))
                }
                setOnClickListener { pick(a) }
            }, LinearLayout.LayoutParams(-1, dp(52f)))
        }
        if (addMode) return
        // "options", "réglages", "paramètres", "tozen"…: Tozen Home's OPTIONS.
        if (t.length >= 3 && listOf("options", "reglages", "parametres", "settings", "tozen", "preferences").any { it.startsWith(t) }) {
            results.addView(sectionLabel("TOZEN"))
            results.addView(TextView(this).apply {
                text = getString(R.string.m_options_saki); typeface = mono; textSize = 18f; letterSpacing = 0.06f
                setTextColor(if (matches.isEmpty()) Palette.TEXT else Palette.TEXT_SECONDARY); gravity = Gravity.CENTER_VERTICAL
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.ColorDrawable(Palette.PRESSED))
                }
                setOnClickListener { closeSearch(); options.open() }
            }, LinearLayout.LayoutParams(-1, dp(52f)))
        }
        val people = contacts(typed.trim())
        if (people.isEmpty()) return
        results.addView(sectionLabel(getString(R.string.m_contacts)))
        for (p in people) {
            results.addView(TextView(this).apply {
                text = p.name.uppercase(Locale.FRENCH); typeface = mono; textSize = 18f; letterSpacing = 0.06f
                setTextColor(Palette.TEXT_SECONDARY); isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.ColorDrawable(Palette.PRESSED))
                }
                setOnClickListener { openContact(p.id) }
            }, LinearLayout.LayoutParams(-1, dp(52f)))
        }
    }

    // After the contacts permission window (first search), the search opens as intended.
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grantResults)
        if (code == 4) reopenSearch = true   // opened on return (onResume closes everything first)
        if (code == 2 || code == 3) {
            val p = permissions.firstOrNull() ?: return
            if (isGranted(p)) applyPrefs()     // weather or event shows at once
            else if (!shouldShowRequestPermissionRationale(p))   // "Don't ask again": next time, the app's settings page
                getSharedPreferences("sakixi", MODE_PRIVATE).edit().putBoolean("refus_$p", true).apply()
        }
    }
    private var reopenSearch = false

    private fun openSearch(add: Boolean = false) {
        addMode = add
        if (!add && hasPhoneApp() && !isGranted(android.Manifest.permission.READ_CONTACTS) &&
            !getSharedPreferences("sakixi", MODE_PRIVATE).getBoolean("contacts_demande_2", false)) {
            getSharedPreferences("sakixi", MODE_PRIVATE).edit().putBoolean("contacts_demande_2", true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.READ_CONTACTS), 4)
            return
        }
        searchField.hint = if (add) getString(R.string.ac_ajouter) else getString(R.string.m_recherche)
        loadApps() // every time: an app installed meanwhile shows up
        searchField.setText("")
        filter("")
        search.visibility = View.VISIBLE
        searchField.requestFocus()
        // Keyboard open at once, cursor in the field.
        searchField.post {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(searchField, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun closeSearch() {
        if (!::search.isInitialized || search.visibility != View.VISIBLE) return
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(searchField.windowToken, 0)
        keyboardSeen = false
        searchField.clearFocus()
        search.visibility = View.GONE
        addMode = false
    }

    // ---------------- Entry editor (long press) ----------------

    private fun actionRow(label: String, colour: Int, action: () -> Unit) = TextView(this).apply {
        text = label; typeface = mono; textSize = 18f; letterSpacing = 0.06f
        setTextColor(colour); gravity = Gravity.CENTER_VERTICAL
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.ColorDrawable(Palette.PRESSED))
        }
        setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.SEGMENT_TICK); action() }
    }

    private fun buildEditor(): View {
        editor = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BACKGROUND)
            visibility = View.GONE
            isClickable = true
            setPadding(dp(28f), dp(72f), dp(28f), 0)
        }
        // Header like everywhere (OPTIONS, PANEL): title left with its accent line, DONE in accent on the right.
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply { text = getString(R.string.g_modifier); typeface = mono; textSize = 15f; letterSpacing = 0.08f; setTextColor(Palette.TEXT) })
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        doneButton = TextView(this).apply {
            text = getString(R.string.fini); typeface = mono; textSize = 12f; letterSpacing = 0.12f; setTextColor(Palette.ACCENT)
            setPadding(dp(16f), dp(12f), 0, dp(12f))
            setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.SEGMENT_TICK); closeEditor() }
        }
        header.addView(doneButton)
        editor.addView(header)
        editor.addView(View(this).apply { setBackgroundColor(Palette.ACCENT_LINE) },
            LinearLayout.LayoutParams(dp(28f), dp(2f)).apply { topMargin = dp(2f); bottomMargin = dp(24f) })
        editTitle = TextView(this).apply {
            typeface = mono; textSize = 20f; letterSpacing = 0.06f; setTextColor(Palette.TEXT)
            setPadding(0, dp(10f), 0, dp(10f))
        }
        editor.addView(editTitle)
        // Neighbouring rows: shows where the entry is, and it moves before your eyes when moved.
        neighbours = TextView(this).apply {
            typeface = mono; textSize = 14f; letterSpacing = 0.06f; setLineSpacing(dp(6f).toFloat(), 1f)
            setPadding(0, dp(4f), 0, dp(10f))
        }
        editor.addView(neighbours)
        nameField = EditText(this).apply {
            typeface = mono; textSize = 20f; letterSpacing = 0.06f
            setTextColor(Palette.TEXT); background = null; setPadding(0, dp(10f), 0, dp(10f))
            isSingleLine = true; visibility = View.GONE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            textCursorDrawable = GradientDrawable().apply { setColor(Palette.ACCENT); setSize(dp(2f), dp(24f)) }
            setOnEditorActionListener { _, _, _ -> confirmField(); true }
        }
        editor.addView(nameField)
        editor.addView(View(this).apply { setBackgroundColor(Palette.ACCENT_LINE) },
            LinearLayout.LayoutParams(-1, dp(1f)).apply { bottomMargin = dp(8f) })
        val lp = { LinearLayout.LayoutParams(-1, dp(56f)) }
        actionRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        folderRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        editor.addView(actionRows)
        // Many folders: the picker scrolls (DONE is hidden meanwhile: CANCEL is enough).
        folderScroller = ScrollView(this).apply { visibility = View.GONE; isVerticalScrollBarEnabled = false; addView(folderRows) }
        editor.addView(folderScroller, LinearLayout.LayoutParams(-1, 0, 1f))
        actionRows.addView(actionRow(getString(R.string.m_renommer), Palette.TEXT_SECONDARY) { rename() }, lp())
        orderButtons = listOf(
            actionRow(getString(R.string.m_numero), Palette.TEXT_SECONDARY) { askNumber() },
            actionRow(getString(R.string.m_monter), Palette.TEXT_SECONDARY) { move(-1) },
            actionRow(getString(R.string.m_descendre), Palette.TEXT_SECONDARY) { move(+1) },
        )
        for (b in orderButtons) actionRows.addView(b, lp())
        folderButton = actionRow(getString(R.string.m_ranger), Palette.TEXT_SECONDARY) { folderAction() }
        actionRows.addView(folderButton, lp())
        removeButton = actionRow(getString(R.string.m_retirer), Palette.ACCENT_LINE) { remove() }
        actionRows.addView(removeButton, lp())
        return editor
    }

    /** Two rows above, the entry in accent, two below. direction = -1 / +1: short slide to show the move. */
    private fun updateNeighbours(direction: Int = 0) {
        val i = editing
        val e = list.getOrNull(i)
        if (e == null || e.isFolder) { neighbours.visibility = View.GONE; return }
        neighbours.visibility = View.VISIBLE
        val text = android.text.SpannableStringBuilder()
        for (k in (i - 2)..(i + 2)) {
            val v = list.getOrNull(k)
            val line = if (v == null) " " else "%02d  %s%s".format(k + 1, v.label, if (v.isFolder) " ›" else "")
            val start = text.length
            text.append(line)
            val colour = when { k == i -> Palette.ACCENT; abs(k - i) == 1 -> Palette.TEXT_SECONDARY; else -> Palette.TEXT_MUTED }
            text.setSpan(ForegroundColorSpan(colour), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (k < i + 2) text.append("\n")
        }
        neighbours.text = text
        if (direction != 0) {
            neighbours.animate().cancel()
            neighbours.translationY = direction * neighbours.lineHeight.toFloat() * 0.6f
            neighbours.alpha = 0.4f
            neighbours.animate().translationY(0f).alpha(1f).setDuration(180).setInterpolator(EASE_OUT).start()
            neighbours.performHapticFeedback(android.view.HapticFeedbackConstants.SEGMENT_TICK)
        }
    }

    private fun updateTitle() {
        val e = list.getOrNull(editing) ?: return
        editTitle.text = SpannableString("%02d  %s".format(editing + 1, e.label)).apply {
            setSpan(ForegroundColorSpan(Palette.ACCENT), 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun openEditor(i: Int) {
        editing = i; removeArmed = false
        removeButton.text = getString(R.string.m_retirer); removeButton.setTextColor(Palette.ACCENT_LINE)
        nameField.visibility = View.GONE; editTitle.visibility = View.VISIBLE
        closeFolderPicker()
        updateTitle(); updateNeighbours()
        // No folder inside a folder; inside a folder, an entry can move out.
        val e = list.getOrNull(i)
        folderButton.visibility = if (e?.isFolder == true) View.GONE else View.VISIBLE
        // Folders sort themselves (alphabetical): no number, no move.
        for (b in orderButtons) b.visibility = if (e?.isFolder == true) View.GONE else View.VISIBLE
        folderButton.text = if (home.folder != null) getString(R.string.m_sortir) else getString(R.string.m_ranger)
        appear(editor, d(28f), home.rowCenterY(i), 0.96f, 180)
    }

    private fun closeEditor() {
        if (!::editor.isInitialized || editor.visibility != View.VISIBLE || editing < 0) return
        if (nameField.visibility == View.VISIBLE) confirmField()
        disappear(editor, 0.98f, 130)
        home.listChanged(editing.coerceAtMost(list.size - 1))
        editing = -1
    }

    private fun showField(type: Int, hint: String?, text: String) {
        nameField.inputType = type
        nameField.hint = hint
        nameField.setHintTextColor(Palette.TEXT_MUTED)
        editTitle.visibility = View.GONE
        nameField.visibility = View.VISIBLE
        nameField.setText(text); nameField.selectAll(); nameField.requestFocus()
        nameField.post {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(nameField, InputMethodManager.SHOW_IMPLICIT)
        }
    }
    private val TEXT_CAPS = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

    private fun rename() {
        val e = list.getOrNull(editing) ?: return
        typingNumber = false
        showField(TEXT_CAPS, null, e.label)
    }

    /** Type a number: the entry moves to that position, the others shift by one. */
    private fun askNumber() {
        if (editing !in list.indices) return
        typingNumber = true
        showField(InputType.TYPE_CLASS_NUMBER, getString(R.string.m_numero_place, lastPosition + 1), "")
    }

    /** Inside a folder: move out. Otherwise: pick a folder (existing or new). */
    private fun folderAction() {
        val e = list.getOrNull(editing) ?: return
        val f = home.folder
        if (f != null) {
            f.children!!.remove(e)
            store.list.add(store.list.indexOf(f) + 1, e)       // right after the folder
            store.save()
            disappear(editor, 0.98f, 130); editing = -1
            if (f.children.isEmpty()) store.list.remove(f).also { store.save() }
            home.closeFolder()
            home.listChanged(home.entries.indexOf(e).coerceAtLeast(0))
            return
        }
        val existing = store.list.filter { it.isFolder }
        if (existing.isEmpty()) { newFolder(); return }
        // Pick from the list rather than retype a name from memory.
        folderRows.removeAllViews()
        val lp = { LinearLayout.LayoutParams(-1, dp(56f)) }
        folderRows.addView(TextView(this).apply {
            text = getString(R.string.m_quel_dossier); typeface = mono; textSize = 12f; letterSpacing = 0.12f; setTextColor(Palette.TEXT_SECONDARY)
            setPadding(0, dp(8f), 0, dp(4f))
        })
        for (folder in existing) folderRows.addView(actionRow("${folder.label} ›", Palette.TEXT) { moveInto(folder.label) }, lp())
        folderRows.addView(actionRow(getString(R.string.m_nouveau_dossier), Palette.ACCENT) { closeFolderPicker(); newFolder() }, lp())
        folderRows.addView(actionRow(getString(R.string.m_annuler), Palette.TEXT_SECONDARY) { closeFolderPicker() }, lp())
        actionRows.visibility = View.GONE; doneButton.visibility = View.INVISIBLE; folderScroller.scrollTo(0, 0); folderScroller.visibility = View.VISIBLE
    }

    private val folderPickerOpen get() = ::folderScroller.isInitialized && folderScroller.visibility == View.VISIBLE
    private fun closeFolderPicker() {
        if (!::folderScroller.isInitialized) return
        folderScroller.visibility = View.GONE; doneButton.visibility = View.VISIBLE; actionRows.visibility = View.VISIBLE
    }

    /** Moves the edited entry into folder NAME (created in its place if missing). */
    private fun moveInto(name: String) {
        closeFolderPicker()
        val e = list.getOrNull(editing)
        if (e == null || e.isFolder) { updateTitle(); return }
        var f = store.list.firstOrNull { it.isFolder && it.label == name }
        val position = store.list.indexOf(e)
        store.list.remove(e)
        if (f == null) { f = Entry(name, "", mutableListOf()); store.list.add(position.coerceIn(0, store.list.size), f) }
        f.children!! += e
        store.save()
        disappear(editor, 0.98f, 130); editing = -1
        home.listChanged(home.entries.indexOf(f).coerceAtLeast(0))
    }

    /** Type a new folder name (an existing name just moves the entry there). */
    private fun newFolder() {
        typingFolder = true
        showField(TEXT_CAPS, getString(R.string.m_nom_dossier), "")
    }

    private fun hideField() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(nameField.windowToken, 0)
        nameField.clearFocus(); nameField.visibility = View.GONE; editTitle.visibility = View.VISIBLE
    }

    private fun confirmField() {
        if (typingFolder) {
            typingFolder = false
            hideField()
            val name = nameField.text.toString().trim().uppercase(Locale.FRENCH)
            if (name.isEmpty()) { updateTitle(); return }
            moveInto(name); return
        }
        if (typingNumber) {
            typingNumber = false
            val n = nameField.text.toString().trim().toIntOrNull()
            if (n != null && editing in list.indices) {
                val j = (n - 1).coerceIn(0, lastPosition)
                if (j != editing) {
                    val direction = if (j > editing) 1 else -1
                    val e = list.removeAt(editing)
                    list.add(j, e)
                    editing = j; store.save()
                    home.listChanged(j)
                    updateNeighbours(direction)
                }
            }
            hideField()
            updateTitle(); return
        }
        val e = list.getOrNull(editing)
        val name = nameField.text.toString().trim().uppercase(Locale.FRENCH)
        if (e != null && name.isNotEmpty() && name != e.label) {
            // Keep the content of a folder; a renamed folder takes its alphabetical place again.
            val renamed = Entry(name, e.pkg, e.children)
            list[editing] = renamed; store.save()
            editing = list.indexOf(renamed)
        }
        hideField()
        updateTitle()
    }

    private fun move(direction: Int) {
        val j = editing + direction
        if (editing !in list.indices || j !in 0..lastPosition) return
        java.util.Collections.swap(list, editing, j)
        editing = j; store.save(); updateTitle()
        home.listChanged(j)
        updateNeighbours(direction)
    }

    /** First tap arms ("TAP AGAIN"). Second tap removes. */
    private fun remove() {
        if (editing !in list.indices) return
        if (!removeArmed) {
            removeArmed = true; removeButton.text = getString(R.string.m_retirer_confirmer)
            removeButton.setTextColor(Palette.ACCENT); return
        }
        val e = list.removeAt(editing)
        // Removing a folder keeps its apps: they take its place in the list.
        if (e.isFolder) list.addAll(editing, e.children!!)
        removeButton.setTextColor(Palette.ACCENT_LINE)
        disappear(editor, 0.98f, 130)
        // Emptied folder: it goes, back to the main list.
        val f = home.folder
        if (f != null && f.children!!.isEmpty()) { store.list.remove(f); home.closeFolder() }
        store.save()
        home.listChanged(editing.coerceAtMost(list.size - 1))
        editing = -1
    }
}
