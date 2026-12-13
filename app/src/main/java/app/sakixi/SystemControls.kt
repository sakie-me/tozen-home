package app.sakixi

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.app.NotificationManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.telephony.TelephonyManager
import kotlin.math.roundToInt

/**
 * Every possible panel tile. Shown tiles and their order are picked with EDIT.
 * `key` is what is stored on the phone (pref "tuiles"): never change it.
 */
enum class PanelTile(val label: Int, val key: String) {
    WIFI(R.string.tuile_wifi, "WIFI"), MOBILE_DATA(R.string.tuile_donnees, "DONNEES"), BLUETOOTH(R.string.tuile_bluetooth, "BLUETOOTH"),
    AIRPLANE(R.string.tuile_avion, "AVION"), TORCH(R.string.tuile_torche, "TORCHE"), DND(R.string.tuile_npd, "NPD"),
    ROTATION(R.string.tuile_rotation, "ROTATION"), LOCATION(R.string.tuile_position, "POSITION"),
    SHAZAM(R.string.tuile_shazam, "SHAZAM"),             // not a setting: starts Shazam listening
    BATTERY_SAVER(R.string.tuile_eco, "ECO"),            // in the reserve by default
    // Small tools: open an app; in the reserve.
    CALCULATOR(R.string.tuile_calculatrice, "CALCULATRICE"),
    TIMER(R.string.tuile_minuteur, "MINUTEUR");

    /** Opens a tool instead of toggling a setting (no ON / OFF state). */
    val isTool get() = this == SHAZAM || this == CALCULATOR || this == TIMER
}

/** Shown tiles, in order (prefs "sakixi", key "tuiles"). */
object PanelTiles {
    val DEFAULT = listOf(PanelTile.WIFI, PanelTile.MOBILE_DATA, PanelTile.BLUETOOTH, PanelTile.AIRPLANE, PanelTile.TORCH,
        PanelTile.DND, PanelTile.ROTATION, PanelTile.LOCATION, PanelTile.SHAZAM)
    const val MAX = 12
    fun read(ctx: Context): MutableList<PanelTile> {
        val raw = ctx.getSharedPreferences("sakixi", Context.MODE_PRIVATE).getString("tuiles", null) ?: return DEFAULT.toMutableList()
        return raw.split(',').mapNotNull { k -> PanelTile.entries.firstOrNull { it.key == k } }.distinct().toMutableList()
    }
    fun save(ctx: Context, l: List<PanelTile>) {
        ctx.getSharedPreferences("sakixi", Context.MODE_PRIVATE).edit().putString("tuiles", l.joinToString(",") { it.key }).commit()
    }
}

/**
 * Reads and changes the panel settings.
 * Read: regular Android APIs. Change: "shell" commands through Shizuku (except torch and volume,
 * allowed to any app). Without Shizuku, the official settings page opens instead.
 */
class SystemControls(private val ctx: Context, private val shell: ShellAccess) {

    private val wm = ctx.getSystemService(WifiManager::class.java)
    private val tm = ctx.getSystemService(TelephonyManager::class.java)
    private val bt = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private val nm = ctx.getSystemService(NotificationManager::class.java)
    private val lm = ctx.getSystemService(LocationManager::class.java)
    private val pm = ctx.getSystemService(PowerManager::class.java)
    private val am = ctx.getSystemService(AudioManager::class.java)
    private val cam = ctx.getSystemService(CameraManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    private val flashId: String? = runCatching {
        cam.cameraIdList.firstOrNull { cam.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
    }.getOrNull()
    private var torchOn = false
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) { if (id == flashId) torchOn = enabled }
    }
    init { runCatching { cam.registerTorchCallback(torchCallback, main) } }

    /** Changes requested but not yet visible in the system: show the wanted state for 2.5 s. */
    private val wanted = mutableMapOf<PanelTile, Pair<Boolean, Long>>()

    fun read(t: PanelTile): Boolean {
        wanted[t]?.let { (v, at) -> if (System.currentTimeMillis() - at < 2500) return v else wanted.remove(t) }
        val cr = ctx.contentResolver
        return runCatching {
            when (t) {
                PanelTile.WIFI -> wm.isWifiEnabled
                PanelTile.MOBILE_DATA -> tm.isDataEnabled
                PanelTile.BLUETOOTH -> bt?.isEnabled == true
                PanelTile.AIRPLANE -> Settings.Global.getInt(cr, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
                PanelTile.TORCH -> torchOn
                PanelTile.DND -> nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                PanelTile.ROTATION -> Settings.System.getInt(cr, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
                PanelTile.LOCATION -> lm.isLocationEnabled
                PanelTile.SHAZAM, PanelTile.CALCULATOR, PanelTile.TIMER -> false
                PanelTile.BATTERY_SAVER -> pm.isPowerSaveMode
            }
        }.getOrDefault(false)
    }

    /** Toggles a tile. Returns false without Shizuku (the caller then opens the official setting). */
    fun toggle(t: PanelTile): Boolean {
        val on = !read(t)
        if (t == PanelTile.TORCH) {
            flashId?.let { runCatching { cam.setTorchMode(it, on) } }
            wanted[t] = on to System.currentTimeMillis()
            return true
        }
        if (!shell.granted) return false
        val cmd = when (t) {
            PanelTile.WIFI -> "svc wifi " + if (on) "enable" else "disable"
            PanelTile.MOBILE_DATA -> "svc data " + if (on) "enable" else "disable"
            PanelTile.BLUETOOTH -> "cmd bluetooth_manager " + if (on) "enable" else "disable"
            PanelTile.AIRPLANE -> "cmd connectivity airplane-mode " + if (on) "enable" else "disable"
            PanelTile.DND -> "cmd notification set_dnd " + if (on) "on" else "off"
            PanelTile.ROTATION -> "settings put system accelerometer_rotation " + if (on) "1" else "0"
            PanelTile.LOCATION -> "cmd location set-location-enabled $on"
            PanelTile.BATTERY_SAVER -> "cmd power set-mode " + if (on) "1" else "0"
            PanelTile.TORCH -> return true
            PanelTile.SHAZAM, PanelTile.CALCULATOR, PanelTile.TIMER -> return true
        }
        wanted[t] = on to System.currentTimeMillis()
        shell.execute(cmd)
        return true
    }

    /** Matching Android settings page (long press, or fallback without Shizuku). */
    fun settingsIntent(t: PanelTile, fallback: Boolean): Intent = Intent(
        when (t) {
            PanelTile.WIFI -> if (fallback) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS
            PanelTile.MOBILE_DATA, PanelTile.AIRPLANE ->
                if (fallback) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS
            PanelTile.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
            PanelTile.TORCH -> Settings.ACTION_DISPLAY_SETTINGS
            PanelTile.DND -> "android.settings.ZEN_MODE_SETTINGS"
            PanelTile.ROTATION -> Settings.ACTION_DISPLAY_SETTINGS
            PanelTile.LOCATION -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            PanelTile.SHAZAM, PanelTile.CALCULATOR, PanelTile.TIMER -> Settings.ACTION_SETTINGS
            PanelTile.BATTERY_SAVER -> Settings.ACTION_BATTERY_SAVER_SETTINGS
        }
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    // --- Brightness: same path as Android's own slider ("cmd display", in percent).
    // Writing the system setting directly does not work: adaptive brightness overwrites it at once.
    private var knownBrightness = 0.5f
    fun brightness(): Float = knownBrightness

    /** Re-reads the real brightness (through Shizuku), then calls back. */
    fun refreshBrightness(done: () -> Unit = {}) {
        val requestedAt = System.currentTimeMillis()
        shell.execute("cmd display get-brightness --unit percentage") { r ->
            // Answer older than the last slider move: stale, drop it (else the slider jumps back).
            if (lastTouch < requestedAt) r?.trim()?.toFloatOrNull()?.let { knownBrightness = (it / 100f).coerceIn(0f, 1f) }
            done()
        }
    }

    private var lastCommand = 0L
    private var lastTouch = 0L
    fun setBrightness(f: Float, isFinal: Boolean) {
        knownBrightness = f.coerceIn(0f, 1f); lastTouch = System.currentTimeMillis()
        // Fast path: temporary while dragging (no ramp), final on release.
        shell.setBrightness(knownBrightness, isFinal) {
            // Fallback: the slower command (Android ramps the brightness).
            val now = System.currentTimeMillis()
            if (isFinal || now - lastCommand >= 60) {
                lastCommand = now
                val pct = "%.1f".format(java.util.Locale.ROOT, knownBrightness * 100f)
                shell.execute("cmd display set-brightness $pct --unit percentage")
            }
        }
    }

    // --- Media volume: allowed directly.
    fun volume(): Float {
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return am.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()
    }
    fun setVolume(f: Float) {
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, (f.coerceIn(0f, 1f) * max).roundToInt(), 0)
    }
}
