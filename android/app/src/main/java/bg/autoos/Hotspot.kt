package bg.autoos

import android.content.Context
import android.net.wifi.WifiManager
import java.lang.reflect.Proxy
import java.util.concurrent.Executor

/**
 * The box's own Wi-Fi hotspot ("AndroidAP_…", the one DiPlay's wireless CarPlay joins the iPhone to).
 * Android TV has no screen for it, so we call TetheringManager directly. Without system privileges the
 * tethering service accepts the call from an app that may change system settings
 * (adb shell appops set bg.autoos WRITE_SETTINGS allow), as long as no carrier provisioning is needed.
 */
object Hotspot {
    private const val TETHERING_WIFI = 0

    /** Set when the driver switches the hotspot off with our button, so the watcher leaves it off. */
    var manualOff = false
    private var watching = false

    /**
     * Brings the hotspot back whenever anything stops it (DiPlay, the TV settings, Wi-Fi hiccups), for as long
     * as the launcher process lives. A manifest receiver would not get this implicit broadcast.
     */
    fun keepOn(ctx: Context) {
        if (watching) return
        watching = true
        val app = ctx.applicationContext
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                val state = i.getIntExtra("wifi_state", -1)
                if (state != 11 && state != 14) return // WIFI_AP_STATE_DISABLED / FAILED
                val auto = app.getSharedPreferences("autoos", Context.MODE_PRIVATE).getBoolean("autoAp", true)
                val wifi = wifiNext
                wifiNext = null
                @Suppress("DEPRECATION")
                if (wifi != null) app.getSystemService(WifiManager::class.java).isWifiEnabled = wifi
                if (wifi == null && (!auto || manualOff)) return
                // The chip needs a few seconds after a Wi-Fi switch or a failed start; a hotspot started sooner fails.
                val wait = if (wifi != null || state == 14) 5000L else 0L
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (!isOn(app) && !manualOff) set(app, true) {} }, wait)
            }
        }, android.content.IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED"))
    }

    /** True while the hotspot is on or still coming up (WIFI_AP_STATE_ENABLING 12 / ENABLED 13), so a second start is not sent. */
    fun isOn(ctx: Context): Boolean = runCatching {
        val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
        (WifiManager::class.java.getMethod("getWifiApState").invoke(wm) as Int) in 12..13
    }.getOrDefault(false)

    private var wifiNext: Boolean? = null

    /**
     * Switches the Wi-Fi client. Android refuses that to apps while the hotspot is up, so the hotspot goes down
     * first and [keepOn] switches the Wi-Fi and brings it back.
     */
    @Suppress("DEPRECATION")
    fun setWifi(ctx: Context, on: Boolean) {
        if (!isOn(ctx)) { ctx.applicationContext.getSystemService(WifiManager::class.java).isWifiEnabled = on; return }
        wifiNext = on
        manualOff = false
        set(ctx, false) {}
    }

    /** Starts or stops the hotspot; [done] gets null on success or the reason it failed, on the main thread. */
    fun set(ctx: Context, on: Boolean, retry: Boolean = true, done: (String?) -> Unit) {
        try {
            val tm = ctx.getSystemService("tethering") ?: return done("Няма услуга за споделяне")
            val cls = Class.forName("android.net.TetheringManager")
            if (!on) {
                cls.getMethod("stopTethering", Int::class.javaPrimitiveType).invoke(tm, TETHERING_WIFI)
                return done(null)
            }
            val cbClass = Class.forName("android.net.TetheringManager\$StartTetheringCallback")
            val cb = Proxy.newProxyInstance(cbClass.classLoader, arrayOf(cbClass)) { proxy, m, args ->
                when (m.name) {
                    "onTetheringStarted" -> done(null)
                    // 5 = internal error: Wi-Fi was busy (e.g. still booting or another start in flight); one retry clears it.
                    "onTetheringFailed" -> if (retry && args?.getOrNull(0) == 5) {
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (isOn(ctx)) done(null) else set(ctx, true, false, done) }, 3000)
                    } else done("Отказан (код ${args?.getOrNull(0)})")
                    "hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
                    "equals" -> return@newProxyInstance proxy === args?.getOrNull(0)
                    "toString" -> return@newProxyInstance "AutoOS hotspot"
                }
                null
            }
            cls.getMethod("startTethering", Int::class.javaPrimitiveType, Executor::class.java, cbClass)
                .invoke(tm, TETHERING_WIFI, ctx.mainExecutor, cb)
        } catch (e: Throwable) {
            val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
            done(if (cause is SecurityException) "Няма разрешение · adb shell appops set bg.autoos WRITE_SETTINGS allow" else "Не се получи: ${cause.javaClass.simpleName}")
        }
    }
}

/** DiPlay starts at boot before the launcher and checks the hotspot, so it goes up as soon as the box boots. */
class BootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: android.content.Intent) {
        val prefs = c.getSharedPreferences("autoos", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("autoAp", true) || Hotspot.isOn(c)) return
        val pending = goAsync()
        Hotspot.set(c, true) { pending.finish() }
    }
}
