package bg.autoos

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.view.Gravity
import android.view.SurfaceControlViewHost
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.annotation.TargetApi

// DiPlay's packages and its documented launcher protocol (DiPlay docs/LAUNCHER_INTEGRATION.md).
private val DIPLAY = listOf("com.shihab.diplay", "com.shilapi.xcertplay", "com.shihab.diplay.hudtest")
private const val CARPLAY_ACTIVITY = "com.shilapi.xcertplay.CarPlayHostActivity"
private const val ACTION_EMBED_MAP = "com.shihab.diplay.action.EMBED_MAP"

/** Opens CarPlay in DiPlay (DiPlay itself if that screen is missing); false when DiPlay is not installed. */
fun Context.openCarPlay(): Boolean {
    val pkg = DIPLAY.firstOrNull { launchIntent(it) != null } ?: return false
    val carPlay = Intent().setClassName(pkg, CARPLAY_ACTIVITY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { startActivity(carPlay) }.isFailure) startActivity(launchIntent(pkg))
    return true
}

/**
 * DiPlay's live CarPlay map drawn in our layout. DiPlay renders into our SurfaceView through a
 * SurfacePackage; a tap on the map opens CarPlay (DiPlay handles it). [onState] gets the status text
 * and whether the map streams. Needs "Share the live map with other launchers" on in DiPlay.
 */
@TargetApi(30)
class MapPanel(context: Context, private val onState: (text: String, live: Boolean) -> Unit) : FrameLayout(context) {
    private var map = SurfaceView(context)
    private val status = context.text("", 14, T.muted).apply {
        gravity = Gravity.CENTER
        maxLines = 3
        pad(24)
        setOnClickListener { context.openCarPlay() }
    }
    private var service: Messenger? = null
    private var bound = false
    private var surfaceReady = false
    private var attached = false
    private val replies = Messenger(Handler(Looper.getMainLooper()) { onReply(it); true })

    // DiPlay's "CarPlay navigation" home-screen widget: next turn, ETA and song, shown whenever the live map is not.
    private val host = AppWidgetHost(context, 0xD1)
    private val widget: View? by lazy { bindWidget() }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = Messenger(binder)
            requestMap()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            attached = false
            show("DiPlay stopped · the map will come back by itself")
        }
    }

    private val surface = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) { surfaceReady = true; requestMap() }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (attached) send(2) { putInt("width", width); putInt("height", height) }
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) { surfaceReady = false; detach() }
    }

    init {
        addView(status, LayoutParams(MATCH, MATCH))
    }

    fun start() {
        host.startListening()
        // A new surface each time: one that went through a window stop never shows DiPlay's map again (Android 12), it stays black.
        map = SurfaceView(context).also { it.holder.addCallback(surface); addView(it, 0, LayoutParams(MATCH, MATCH)) }
        val intent = Intent(ACTION_EMBED_MAP)
        val info = context.packageManager.queryIntentServices(intent, 0)
            .firstOrNull { it.serviceInfo.packageName in DIPLAY }?.serviceInfo // only DiPlay gets our surface token
            ?: return show("Install DiPlay for CarPlay")
        intent.setClassName(info.packageName, info.name)
        bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        show(if (bound) "Connecting to DiPlay…" else "DiPlay refused the map")
    }

    fun stop() {
        host.stopListening()
        detach()
        map.holder.removeCallback(surface)
        removeView(map)
        surfaceReady = false
        if (bound) context.unbindService(connection)
        bound = false
        service = null
    }

    /** Every request needs its release, also when only the tab changes. */
    private fun detach() {
        if (attached) send(3) {}
        attached = false
    }

    private fun requestMap() {
        if (service == null || !surfaceReady || attached) return
        val token = map.hostToken ?: return
        attached = true // from the request on, so a second one is not sent while DiPlay answers
        send(1) {
            putBinder("hostToken", token)
            putInt("displayId", map.display.displayId)
            putInt("width", map.width)
            putInt("height", map.height)
        }
    }

    private fun onReply(m: Message) {
        when (m.what) {
            101 -> { // attached
                if (!attached) return // the surface went away while DiPlay was answering
                @Suppress("DEPRECATION")
                val pkg = m.data.getParcelable<SurfaceControlViewHost.SurfacePackage>("surfacePackage")
                    ?: return show("DiPlay returned no map")
                map.setChildSurfacePackage(pkg)
                status.visibility = GONE // DiPlay draws its own "waiting" screen until CarPlay streams
                stream(m.data.getBoolean("streamActive"))
            }
            102 -> stream(m.data.getBoolean("streamActive"))
            199 -> {
                attached = false
                show(
                    when (m.data.getString("error")) {
                        "disabled" -> "In DiPlay turn on “Share the live map with other launchers”"
                        "unsupported" -> "This DiPlay version has no map to share"
                        else -> "The map did not start · tap for CarPlay"
                    },
                )
            }
        }
    }

    private fun stream(live: Boolean) {
        widget?.visibility = if (live) GONE else VISIBLE
        onState(if (live) "Connected · navigation" else "Waiting for iPhone", live)
    }

    /** Binds DiPlay's widget once (needs: adb shell appwidget grantbind --package bg.autoos --user 0) and keeps its id. */
    private fun bindWidget(): View? {
        val mgr = AppWidgetManager.getInstance(context)
        val info = mgr.installedProviders.firstOrNull { it.provider.packageName in DIPLAY } ?: return null
        var id = Prefs.sp.getInt("diplayWidget", -1)
        if (id < 0 || mgr.getAppWidgetInfo(id) == null) {
            id = host.allocateAppWidgetId()
            if (!mgr.bindAppWidgetIdIfAllowed(id, info.provider)) {
                host.deleteAppWidgetId(id)
                return null
            }
            Prefs.sp.edit().putInt("diplayWidget", id).apply()
        }
        return host.createView(context.applicationContext, id, info).also {
            it.setBackgroundColor(android.graphics.Color.BLACK) // covers DiPlay's own "waiting" text on the map surface below
            addView(it, LayoutParams(MATCH, MATCH))
        }
    }

    private fun send(what: Int, fill: Bundle.() -> Unit) {
        val target = service ?: return
        try {
            target.send(Message.obtain(null, what).apply { data = Bundle().apply(fill); replyTo = replies })
        } catch (_: RemoteException) {
            service = null
        }
    }

    private fun show(text: String) {
        status.text = text
        status.visibility = if (widget != null) GONE else VISIBLE
        widget?.visibility = VISIBLE
        onState(text, false)
    }
}
