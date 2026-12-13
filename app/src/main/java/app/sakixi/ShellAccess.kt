package app.sakixi

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku

/**
 * "Shell" powers through Shizuku, all local. When Shizuku is not running (after a reboot),
 * `ready` is false and the panel falls back to Android's official panels.
 */
class ShellAccess(private val ctx: Context) {

    private var shell: IShell? = null
    private val pending = mutableListOf<(IShell) -> Unit>()

    val shizukuRunning get() = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    val granted get() = shizukuRunning && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    val ready get() = shell != null

    private val args = Shizuku.UserServiceArgs(ComponentName(ctx.packageName, ShellService::class.java.name))
        .daemon(false)
        .processNameSuffix("shell")
        .version(3) // bump on every service change, otherwise Shizuku keeps the old one

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
            if (b == null || !b.pingBinder()) return
            val s = IShell.Stub.asInterface(b)
            shell = s
            pending.forEach { it(s) }; pending.clear()
        }
        override fun onServiceDisconnected(n: ComponentName?) { shell = null }
    }

    // Shizuku stopped: the service connection died with it.
    init { Shizuku.addBinderDeadListener { shell = null } }

    /** Shows Shizuku's permission window. */
    fun requestPermission(answer: (Boolean) -> Unit) {
        if (!shizukuRunning) { answer(false); return }
        if (granted) { answer(true); return }
        val l = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(code: Int, result: Int) {
                Shizuku.removeRequestPermissionResultListener(this)
                answer(result == PackageManager.PERMISSION_GRANTED)
            }
        }
        Shizuku.addRequestPermissionResultListener(l)
        Shizuku.requestPermission(42)
    }

    // Single queue: brightness steps arrive in order.
    private val queue = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Direct brightness; calls `fallback` when the direct call is not possible. */
    fun setBrightness(f: Float, isFinal: Boolean, fallback: () -> Unit) {
        if (!granted) return
        val s = shell?.takeIf { it.asBinder().pingBinder() }
        if (s == null) { // service not bound yet (or died with an old Shizuku): bind, use the command this time
            shell = null
            runCatching { Shizuku.bindUserService(args, connection) }
            fallback(); return
        }
        queue.execute {
            val ok = runCatching { s.setBrightness(f, isFinal) }.getOrDefault(false)
            if (!ok) android.os.Handler(android.os.Looper.getMainLooper()).post(fallback)
        }
    }

    /** Runs a shell command; the result comes back on the main thread. */
    fun execute(command: String, result: (String?) -> Unit = {}) {
        if (!granted) { result(null); return }
        val run: (IShell) -> Unit = { s ->
            Thread {
                val r = runCatching { s.exec(command) }.getOrNull()
                android.os.Handler(android.os.Looper.getMainLooper()).post { result(r) }
            }.start()
        }
        val s = shell?.takeIf { it.asBinder().pingBinder() }
        if (s == null) shell = null
        if (s != null) run(s) else {
            pending += run
            runCatching { Shizuku.bindUserService(args, connection) }.onFailure { result(null) }
        }
    }
}
