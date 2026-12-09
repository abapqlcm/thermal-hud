package com.rez.thermalhud

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import rikka.shizuku.Shizuku

object ShizukuBridge {
    enum class Status { NOT_RUNNING, NO_PERMISSION, CONNECTING, READY }

    val status = MutableStateFlow(Status.NOT_RUNNING)
    val shellUid = MutableStateFlow(-1)

    @Volatile
    var shell: IHudShell? = null
        private set

    private lateinit var app: Context
    private var bindStarted = 0L
    private const val REQ = 4711

    /** Called (on the main thread) every time the shell service becomes available. */
    var onReady: (() -> Unit)? = null

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) {
                val s = IHudShell.Stub.asInterface(binder)
                shell = s
                shellUid.value = try { s.uid() } catch (_: Throwable) { -1 }
                status.value = Status.READY
                onReady?.invoke()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shell = null
            bindStarted = 0L
            refresh()
        }
    }

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(app.packageName, HudShellService::class.java.name))
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    fun init(ctx: Context) {
        app = ctx.applicationContext
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener {
            shell = null
            bindStarted = 0L
            status.value = Status.NOT_RUNNING
        }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
    }

    fun refresh() {
        try {
            if (!Shizuku.pingBinder() || Shizuku.isPreV11()) {
                status.value = Status.NOT_RUNNING; return
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                status.value = Status.NO_PERMISSION; return
            }
            val s = shell
            if (s != null && s.asBinder().pingBinder()) {
                status.value = Status.READY; return
            }
            val now = SystemClock.uptimeMillis()
            if (bindStarted != 0L && now - bindStarted < 10_000) {
                status.value = Status.CONNECTING; return
            }
            bindStarted = now
            status.value = Status.CONNECTING
            Shizuku.bindUserService(args, conn)
        } catch (t: Throwable) {
            status.value = Status.NOT_RUNNING
        }
    }

    fun requestPermission() {
        try {
            if (Shizuku.pingBinder()) {
                if (Shizuku.shouldShowRequestPermissionRationale()) {
                    status.value = Status.NO_PERMISSION
                }
                Shizuku.requestPermission(REQ)
            }
        } catch (_: Throwable) {}
    }

    fun exec(cmd: String): String? = try { shell?.exec(cmd) } catch (_: Throwable) { null }

    /** Sampling shell, with timeout and error reporting. */
    fun execT(cmd: String, timeoutMs: Long): ShellResult {
        val s = shell ?: return ShellResult("", "Shizuku shell not connected")
        return try {
            ShellResult.decode(s.execT(cmd, timeoutMs))
        } catch (t: Throwable) {
            ShellResult("", "binder: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /** Auxiliary shell (diagnostics), with timeout and error reporting. */
    fun execAux(cmd: String, timeoutMs: Long): ShellResult {
        val s = shell ?: return ShellResult("", "Shizuku shell not connected")
        return try {
            ShellResult.decode(s.execAux(cmd, timeoutMs))
        } catch (t: Throwable) {
            ShellResult("", "binder: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /** ShellRunner over the sampling shell. */
    val runner = object : ShellRunner {
        override fun run(cmd: String, timeoutMs: Long): ShellResult = execT(cmd, timeoutMs)
    }
}
