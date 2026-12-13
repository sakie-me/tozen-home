package app.sakixi

import android.os.IBinder
import kotlin.math.exp
import kotlin.system.exitProcess

/** Runs INSIDE the Shizuku process with "shell" rights (same as a USB cable). */
class ShellService : IShell.Stub() {
    override fun exec(command: String): String {
        val p = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out.trim()
    }

    // Android's display manager, reached directly (shell holds CONTROL_DISPLAY_BRIGHTNESS).
    private val displayManager: Any? by lazy {
        runCatching {
            val b = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "display") as IBinder
            Class.forName("android.hardware.display.IDisplayManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, b)
        }.getOrNull()
    }

    override fun setBrightness(slider: Float, isFinal: Boolean): Boolean = runCatching {
        val dm = displayManager ?: return false
        val v = toLinear(slider)
        val method = if (isFinal) "setBrightness" else "setTemporaryBrightness"
        dm.javaClass.getMethod(method, Int::class.javaPrimitiveType, Float::class.javaPrimitiveType).invoke(dm, 0, v)
        true
    }.getOrDefault(false)

    /** Slider position to real brightness: Android's HLG curve, checked on a Pixel 8 (100 % = 0.35428858, 50 % = 0.0295). */
    private fun toLinear(f: Float): Float {
        val x = f.coerceIn(0f, 1f)
        val r = if (x <= 0.5f) (x / 0.5f) * (x / 0.5f) else exp((x - 0.55991073f) / 0.17883277f) + 0.28466892f
        return (r.coerceIn(0f, 12f) / 12f) * 0.35428858f
    }

    override fun destroy() = exitProcess(0)
}
