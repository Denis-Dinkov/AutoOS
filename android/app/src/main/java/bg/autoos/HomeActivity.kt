package bg.autoos

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Calendar

/** The whole launcher: dock + five screens, built in code from the approved mockup (autoos/design). */
class HomeActivity : Activity(), Elm.Listener {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var frame: LinearLayout
    private lateinit var toastView: TextView
    private lateinit var localDim: View
    private lateinit var clock: TextView
    private lateinit var mode: TextView
    private val views = LinkedHashMap<String, View>()
    private val dockBtns = LinkedHashMap<String, LinearLayout>()
    private var current = lastView
    private var started = false

    private var map: MapPanel? = null
    private lateinit var apBtn: FrameLayout
    private lateinit var cpDot: View
    private lateinit var cpText: TextView
    private val tiles = mutableListOf<Tile>()
    private lateinit var homeDtc: TextView
    private lateinit var obdDtc: TextView
    private lateinit var elmDot: View
    private lateinit var elmText: TextView
    private var sheet: FrameLayout? = null
    private var sheetFocus: View? = null

    private val tick = object : Runnable {
        override fun run() {
            val c = Calendar.getInstance()
            clock.text = "%02d:%02d".format(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
            applyBrightness()
            ui.postDelayed(this, 15_000)
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        Prefs.sp = getSharedPreferences("autoos", MODE_PRIVATE)
        Hotspot.keepOn(this)
        T.light = Prefs.sp.getBoolean("light", false)
        T.accent = Prefs.sp.getInt("accent", T.ACCENTS[0])
        Elm.address = Prefs.sp.getString("obdAddr", null)
        U = resources.displayMetrics.heightPixels / 480f
        window.setBackgroundDrawable(ColorDrawable(T.bg))
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN
        setContentView(build())
        window.setBackgroundDrawable(null) // the root paints every pixel; a window background is one more full-screen layer for the GPU
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 1)
        }
        Elm.start()
    }

    override fun onStart() {
        super.onStart()
        started = true
        Elm.listener = this
        obdStatus(Elm.on, Elm.status)
        Elm.supported?.let(::obdSupported)
        registerReceiver(apRx, IntentFilter(AP_STATE))
        // Every return to the launcher brings a stopped hotspot back up, even one the driver switched off.
        if (Prefs.sp.getBoolean("autoAp", true) && !Hotspot.isOn(this)) {
            Hotspot.manualOff = false
            Hotspot.set(this, true) { err -> err?.let(::toast) }
        }
        paintHotspot()
        map?.start()
        ui.post(tick)
        (views[current] as? Screen)?.onShow()
        subscribe()
    }

    override fun onStop() {
        super.onStop()
        started = false
        Elm.listener = null
        Elm.wanted = emptySet()
        unregisterReceiver(apRx)
        map?.stop()
        ui.removeCallbacks(tick)
        (views[current] as? Screen)?.onHide()
    }

    @Deprecated("Target 28 still delivers it")
    override fun onBackPressed() {
        if (sheet != null) closeSheet() else show("home")
    }

    override fun onNewIntent(intent: Intent) { // the Home key
        super.onNewIntent(intent)
        closeSheet()
        show("home")
    }

    // ---------- shell ----------
    private fun build(): View {
        val content = FrameLayout(this).apply { setPadding(12.u, 12.u, 12.u, 12.u) }
        views["home"] = homeView()
        views["obd"] = obdView()
        views["apps"] = AppsView(this)
        views["conn"] = ConnView(this)
        views["settings"] = SettingsView(this)
        for ((k, v) in views) {
            content.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
            v.visibility = if (k == current) View.VISIBLE else View.GONE
        }
        frame = LinearLayout(this).apply {
            addView(dock(), LinearLayout.LayoutParams(80.u, MATCH))
            addView(content, LinearLayout.LayoutParams(0, MATCH, 1f))
        }
        toastView = text("", 15, Color.WHITE, 500).apply {
            background = solidBg(0xEB15171E.toInt(), 22)
            pad(20, 12)
            alpha = 0f
        }
        localDim = View(this).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
        root = FrameLayout(this).apply {
            background = ambient()
            addView(frame, MATCH, MATCH)
            addView(toastView, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = 22.u
                leftMargin = 80.u
            })
            addView(localDim, MATCH, MATCH)
        }
        setActive(current)
        paintDtc()
        return root
    }

    /**
     * The mockup's static ambient light: two radial glows, baked once into a half-size bitmap.
     * Drawn live, the two gradient shaders over 1080p every frame were the box GPU's biggest cost.
     */
    private fun ambient(): Drawable {
        val dm = resources.displayMetrics
        val bmp = android.graphics.Bitmap.createBitmap(dm.widthPixels / 2, dm.heightPixels / 2, android.graphics.Bitmap.Config.ARGB_8888)
        fun glow(color: Int, r: Int, x: Float, y: Float) = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf(color, Color.TRANSPARENT)
            gradientRadius = r.u / 2f
            setGradientCenter(x, y)
        }
        LayerDrawable(arrayOf(ColorDrawable(T.bg), glow(T.alpha(T.accent, 0.26f), 400, 0.22f, 0.46f), glow(0x1F38BDF8, 340, 0.92f, 0.1f)))
            .apply { setBounds(0, 0, bmp.width, bmp.height) }
            .draw(android.graphics.Canvas(bmp))
        return android.graphics.drawable.BitmapDrawable(resources, bmp).apply { isFilterBitmap = true }
    }

    private fun dock() = col().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, 12.u, 0, 8.u)
        background = ColorDrawable(T.dock)
        clock = text("", 22, T.text, 700)
        addView(clock)
        mode = text("ДЕН", 11, T.muted, 600).apply {
            letterSpacing = 0.1f
            pad(10, 5)
            pressable(8, { solidBg(Color.TRANSPARENT, 8) }) { toggleMode() }
        }
        addView(mode.lp(t = 2.u, b = 8.u))
        for ((key, label, res) in DOCK) {
            val b = col(icon(res, 24, T.muted), text(label, 11, T.muted, 500).lp(t = 4.u)).apply {
                gravity = Gravity.CENTER
                setOnClickListener { if (key == "carplay") carPlay() else show(key) }
            }
            dockBtns[key] = b
            addView(b.lp(64.u, 58.u, b = 4.u))
        }
    }

    private fun setActive(key: String) = dockBtns.forEach { (k, b) ->
        val on = k == key
        b.pressable(14, { solidBg(if (on) T.alpha(T.accent, 0.16f) else Color.TRANSPARENT, 14) })
        (b.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(if (on) T.accent else T.muted)
        (b.getChildAt(1) as TextView).setTextColor(if (on) T.accent else T.muted)
    }

    private fun show(key: String) {
        closeSheet()
        if (key == current) return
        val old = views.getValue(current)
        val new = views.getValue(key)
        current = key
        lastView = key
        old.animate().cancel()
        old.animate().alpha(0f).translationX(-16f * U).setDuration(140).withEndAction {
            old.visibility = View.GONE
            old.translationX = 0f
        }
        new.animate().cancel()
        new.visibility = View.VISIBLE
        new.alpha = 0f
        new.translationX = 28f * U
        new.animate().alpha(1f).translationX(0f).setDuration(340).setInterpolator(T.SPRING)
        setActive(key)
        (old as? Screen)?.onHide()
        (new as? Screen)?.onShow()
        subscribe()
    }

    /** Poll only the values on screen: the K-line of a 2006 TDI manages ~6 values a second. */
    private fun subscribe() {
        Elm.wanted = if (started) tiles.filter { it.where == current }.map { it.pid.id }.toSet() else emptySet()
    }

    /** Wireless CarPlay joins the iPhone to the box's hotspot, so it goes up first. */
    private fun carPlay() {
        if (Prefs.sp.getBoolean("autoAp", true) && !Hotspot.isOn(this)) Hotspot.set(this, true) { err -> err?.let(::toast) }
        if (!openCarPlay()) toast("DiPlay не е инсталиран")
    }

    // ---------- hotspot ----------
    private val apRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = paintHotspot()
    }

    fun toggleHotspot() {
        val on = !Hotspot.isOn(this)
        Hotspot.manualOff = !on
        toast(if (on) "Пускам hotspot…" else "Спирам hotspot…")
        Hotspot.set(this, on) { err -> toast(err ?: if (on) "Hotspot е пуснат" else "Hotspot е спрян") }
    }

    fun paintHotspot() {
        val on = Hotspot.isOn(this)
        (apBtn.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(if (on) T.accent else T.muted)
        (views["conn"] as? ConnView)?.paintHotspot(on)
    }

    // ---------- home ----------
    private fun homeView(): View {
        cpDot = dot(T.muted)
        cpText = text("Свързване…", 12, T.muted)
        val slot = FrameLayout(this).apply {
            background = solidBg(T.chip, 12)
            clipToOutline = true
        }
        if (Build.VERSION.SDK_INT >= 30) {
            map = MapPanel(this) { s, live ->
                cpText.text = s
                (cpDot.background as GradientDrawable).setColor(if (live) T.OK else T.WARN)
            }.also { slot.addView(it, MATCH, MATCH) }
        } else {
            slot.addView(text("Картата иска Android 11", 14, T.muted).apply { gravity = Gravity.CENTER }, MATCH, MATCH)
        }
        val hero = col(
            row(cpDot.lp(10.u, 10.u, r = 10.u), col(text("CarPlay", 17, T.text, 700), cpText.lp(t = 2.u)).lp(0, WRAP, 1f)),
            slot.lp(MATCH, 0, 1f, t = 10.u, b = 10.u),
            row(
                button("Отвори CarPlay", filled = true) { carPlay() }.lp(0, 52.u, 1f),
                iconButton(R.drawable.ic_hotspot) { toggleHotspot() }.also { apBtn = it }.lp(52.u, 52.u, l = 10.u),
                iconButton(R.drawable.ic_refresh) { map?.run { stop(); start() } }.lp(52.u, 52.u, l = 10.u),
            ),
        ).apply { background = cardBg(18); pad(14) }
        homeDtc = dtcStrip()
        val right = col(tileGrid("home", 2, 2, big = false).lp(MATCH, 0, 1f), homeDtc.lp(MATCH, 54.u, t = 12.u))
        return row(hero.lp(0, MATCH, 1f), right.lp(0, MATCH, 1f, l = 12.u))
    }

    private fun iconButton(res: Int, onClick: () -> Unit) = FrameLayout(this).apply {
        addView(icon(res, 24), FrameLayout.LayoutParams(24.u, 24.u, Gravity.CENTER))
        pressable(12, { cardBg(12, T.chip, T.chip) }, onClick)
    }

    // ---------- OBD ----------
    private fun obdView(): View {
        elmDot = dot(T.muted)
        elmText = text("", 13, T.muted)
        obdDtc = dtcStrip()
        val head = row(
            elmDot.lp(10.u, 10.u, r = 10.u),
            col(text("OBD · ELM327", 17, T.text, 700), elmText.lp(t = 3.u)).lp(0, WRAP, 1f),
            obdDtc.lp(WRAP, 48.u, l = 12.u),
        )
        return col(head.lp(MATCH, 52.u, b = 12.u), tileGrid("obd", 3, 2, big = true).lp(MATCH, 0, 1f))
    }

    private fun tileGrid(where: String, cols: Int, rows: Int, big: Boolean): View {
        val ids = Prefs.ids(where)
        return col().apply {
            for (r in 0 until rows) addView(row().apply {
                for (c in 0 until cols) {
                    val t = Tile(where, ids[r * cols + c], big)
                    tiles += t
                    addView(t.view.lp(0, MATCH, 1f, l = if (c > 0) 12.u else 0))
                }
            }.lp(MATCH, 0, 1f, t = if (r > 0) 12.u else 0))
        }
    }

    /** One value: coloured edge, label, big number that eases to each new reading, range bar, alarm states. */
    private inner class Tile(val where: String, id: String, big: Boolean) {
        var pid = PIDS.getValue(id)
        private val ctx: Context = this@HomeActivity
        private val label = ctx.text("", if (big) 14 else 13, T.muted, 500)
        private val value = ctx.text("—", if (big) 50 else 38, T.text, 700)
        private val unit = ctx.text("", if (big) 16 else 14, T.muted, 500)
        private val bar = View(ctx).apply { pivotX = 0f; scaleX = 0f }
        private val edge = View(ctx)
        private val alarm = View(ctx).apply { background = solidBg(T.CRIT, 16); alpha = 0f }
        private var shown = Float.NaN
        private var level = -1
        private var anim: ValueAnimator? = null
        private var pulse: ObjectAnimator? = null
        val view = FrameLayout(ctx).apply {
            clipToOutline = true
            addView(alarm, MATCH, MATCH)
            addView(edge, FrameLayout.LayoutParams(4.u, MATCH))
            val track = FrameLayout(ctx).apply { background = solidBg(T.chip, 3); addView(bar, MATCH, MATCH) }
            addView(
                ctx.col(
                    label,
                    ctx.row(value, unit.lp(l = 6.u)).apply { gravity = Gravity.BOTTOM }.lp(MATCH, 0, 1f),
                    track.lp(MATCH, 5.u, t = 8.u),
                ).apply { setPadding(18.u, 12.u, 14.u, 14.u) },
                MATCH, MATCH,
            )
            pressable(16) { openPicker(this@Tile) }
        }

        init { bind(pid) }

        fun bind(p: Pid) {
            pid = p
            anim?.cancel()
            shown = Float.NaN
            val na = Elm.supported?.contains(p.id) == false
            label.text = if (na) "${p.label} · не се поддържа" else p.label
            unit.text = p.unit
            value.text = "—"
            bar.scaleX = 0f
            level = -1
            paint(0)
        }

        fun set(v: Float) {
            val from = if (shown.isNaN()) v else shown
            anim?.cancel()
            anim = ValueAnimator.ofFloat(from, v).apply {
                duration = 450
                interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener {
                    val x = it.animatedValue as Float
                    shown = x
                    value.text = pid.format(x)
                    bar.scaleX = ((x - pid.min) / (pid.max - pid.min)).coerceIn(0f, 1f)
                }
                start()
            }
            paint(if (pid.crit(v)) 2 else if (pid.warn(v)) 1 else 0)
        }

        private fun paint(l: Int) {
            if (l == level) return
            level = l
            val c = when (l) { 2 -> T.CRIT; 1 -> T.WARN; else -> pid.color ?: T.accent }
            edge.setBackgroundColor(c)
            bar.background = solidBg(c, 3)
            value.setTextColor(if (l > 0) c else T.text)
            pulse?.cancel()
            alarm.alpha = 0f
            if (l == 2) pulse = ObjectAnimator.ofFloat(alarm, View.ALPHA, 0.06f, 0.24f).apply {
                duration = 700
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        }
    }

    private fun openPicker(t: Tile) {
        var selected: View? = null
        val grid = col()
        PIDS.values.chunked(4).forEach { chunk ->
            grid.addView(row().apply {
                for (p in chunk) {
                    val ok = Elm.supported?.contains(p.id) != false
                    val sel = p.id == t.pid.id
                    val opt = col(
                        text(p.label, 15, T.text, 600),
                        text(if (ok) listOf(p.code, p.unit).filter { it.isNotEmpty() }.joinToString(" · ") else "не се поддържа", 12, T.muted).lp(t = 4.u),
                    ).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        pad(14, 0)
                        pressable(12, { if (sel) cardBg(12, T.alpha(T.accent, 0.2f), T.alpha(T.accent, 0.1f), T.accent) else cardBg(12) }) { pick(t, p) }
                        if (!ok) { isEnabled = false; alpha = 0.4f }
                    }
                    if (sel) selected = opt
                    addView(opt.lp(0, 70.u, 1f, l = 4.u, r = 4.u))
                }
                repeat(4 - chunk.size) { addView(View(context).lp(0, 1, 1f, l = 4.u, r = 4.u)) }
            }.lp(MATCH, WRAP, b = 8.u))
        }
        openSheet("Стойност за плочката", grid, selected)
    }

    private fun pick(t: Tile, p: Pid) {
        t.bind(p)
        Prefs.sp.edit().putString(t.where, tiles.filter { it.where == t.where }.joinToString(",") { it.pid.id }).apply()
        subscribe()
        closeSheet()
    }

    // ---------- trouble codes ----------
    private fun dtcStrip() = text("", 15, T.text, 500).apply {
        gravity = Gravity.CENTER_VERTICAL
        pad(16, 0)
        setOnClickListener { openDtc() }
    }

    private fun paintDtc() {
        val codes = Elm.dtc
        val has = codes.isNotEmpty()
        val s = when {
            has -> "⚠  ${codes.size} ${if (codes.size == 1) "грешка" else "грешки"} · ${codes.take(3).joinToString(" ")}"
            Elm.supported == null -> "Грешки · няма връзка с колата"
            else -> "✓  Няма грешки в двигателя"
        }
        for (v in listOf(homeDtc, obdDtc)) {
            v.text = s
            v.setTextColor(if (has) T.WARN else T.text)
            v.pressable(14, {
                if (has) cardBg(14, T.alpha(T.WARN, 0.16f), T.alpha(T.WARN, 0.08f), T.alpha(T.WARN, 0.5f)) else cardBg(14)
            })
        }
    }

    private fun openDtc() {
        val body = col()
        if (Elm.dtc.isEmpty()) {
            body.addView(text(if (Elm.supported != null) "Няма записани грешки." else "Няма връзка с колата.", 15, T.muted).lp(b = 8.u))
        }
        for (c in Elm.dtc) body.addView(
            row(text(c, 16, T.WARN, 700).lp(84.u, WRAP), text(Obd.DTC_TEXT[c] ?: "Непозната · провери с VCDS", 15).lp(0, WRAP, 1f))
                .apply { pad(14, 12); background = solidBg(T.chip, 10) }
                .lp(MATCH, WRAP, b = 6.u),
        )
        var armed = false
        lateinit var clear: TextView
        clear = button("Изтрий грешките") {
            if (!Elm.on) return@button toast("Няма връзка с колата")
            if (!armed) { // a second press within 3 s confirms
                armed = true
                clear.text = "Натисни пак за изтриване"
                ui.postDelayed({ armed = false; clear.text = "Изтрий грешките" }, 3000)
                return@button
            }
            Elm.clearDtc()
            toast("Изтриване на грешките…")
            closeSheet()
        }
        body.addView(
            row(
                button("Прочети отново") { Elm.readDtc(); toast("Четене на грешките…") }.lp(0, 52.u, 1f, r = 10.u),
                clear.lp(0, 52.u, 1f),
            ).lp(MATCH, WRAP, t = 8.u),
        )
        openSheet("Грешки в двигателя", body)
    }

    // ---------- OBD events ----------
    override fun obdStatus(on: Boolean, text: String) {
        (elmDot.background as GradientDrawable).setColor(if (on) T.OK else T.WARN)
        elmText.text = text
        if (!on) tiles.forEach { it.bind(it.pid) }
        paintDtc()
    }

    override fun obdSupported(ids: Set<String>) = tiles.forEach { it.bind(it.pid) }
    override fun obdValue(id: String, v: Float) = tiles.forEach { if (it.pid.id == id) it.set(v) }
    override fun obdDtc(codes: List<String>) = paintDtc()

    // ---------- sheet, toast ----------
    fun openSheet(title: String, body: View, focus: View? = null) {
        closeSheet(animate = false)
        sheetFocus = currentFocus
        val back = View(this).apply {
            setBackgroundColor(0x8C000000.toInt())
            alpha = 0f
            setOnClickListener { closeSheet() }
        }
        val close = text("✕", 18, T.muted).apply {
            gravity = Gravity.CENTER
            pressable(12, { solidBg(T.chip, 12) }) { closeSheet() }
        }
        val panel = col(
            row(text(title, 18, T.text, 700).lp(0, WRAP, 1f), close.lp(44.u, 44.u)),
            ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(body) }.lp(MATCH, WRAP, t = 12.u),
        ).apply {
            background = cardBg(20, T.alpha(T.cardTop, 0.98f), T.alpha(T.cardBot, 0.98f))
            pad(18, 16)
            isClickable = true // taps on the panel do not close it
        }
        val layer = FrameLayout(this).apply {
            addView(back, MATCH, MATCH)
            addView(panel, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { setMargins(96.u, 24.u, 16.u, 16.u) })
        }
        root.addView(layer, root.indexOfChild(toastView), FrameLayout.LayoutParams(MATCH, MATCH))
        sheet = layer
        frame.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS // the knob stays inside the sheet
        back.animate().alpha(1f).setDuration(200)
        panel.translationY = 480f * U
        panel.animate().translationY(0f).setDuration(380).setInterpolator(T.SPRING).withLayer()
        if (!root.isInTouchMode) (focus ?: panel).requestFocus()
    }

    fun closeSheet(animate: Boolean = true) {
        val layer = sheet ?: return
        sheet = null
        frame.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        if (!animate) return root.removeView(layer)
        val panel = layer.getChildAt(1)
        layer.getChildAt(0).animate().alpha(0f).setDuration(180)
        panel.animate().translationY(panel.height + 24f * U).setDuration(200).setInterpolator(AccelerateInterpolator())
            .withEndAction { root.removeView(layer) }
        if (!root.isInTouchMode) sheetFocus?.requestFocus()
    }

    private val hideToast = Runnable { toastView.animate().alpha(0f).translationY(8f * U).setDuration(220) }

    fun toast(msg: String) {
        toastView.text = msg
        ui.removeCallbacks(hideToast)
        toastView.animate().cancel()
        toastView.translationY = 8f * U
        toastView.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(T.SPRING)
        ui.postDelayed(hideToast, 2600)
    }

    // ---------- day / night ----------
    private fun nightNow(): Boolean {
        val c = Calendar.getInstance()
        val now = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val a = Prefs.sp.getInt("nightStart", 18 * 60)
        val b = Prefs.sp.getInt("nightEnd", 7 * 60)
        return if (a < b) now in a until b else now >= a || now < b
    }

    fun applyBrightness() {
        val night = if (Prefs.sp.getBoolean("auto", true)) nightNow() else Prefs.sp.getBoolean("night", false)
        val pct = if (night) Prefs.sp.getInt("nightPct", 30) else Prefs.sp.getInt("dayPct", 100)
        mode.text = if (night) "НОЩ" else "ДЕН"
        val dim = (100 - pct) / 100f * 0.78f // never fully black: stays readable
        val overApps = Settings.canDrawOverlays(this)
        localDim.alpha = if (overApps) 0f else dim
        if (overApps) Dim.set(applicationContext, dim)
    }

    private fun toggleMode() {
        val night = mode.text == "ДЕН"
        Prefs.sp.edit().putBoolean("auto", false).putBoolean("night", night).apply()
        applyBrightness()
        toast(if (night) "Нощен режим · ръчно" else "Дневен режим · ръчно")
    }

    private companion object {
        var lastView = "home" // survives recreate() after a theme change
        const val AP_STATE = "android.net.wifi.WIFI_AP_STATE_CHANGED"
        val DOCK = listOf(
            Triple("home", "Начало", R.drawable.ic_home),
            Triple("carplay", "CarPlay", R.drawable.ic_car),
            Triple("obd", "OBD", R.drawable.ic_gauge),
            Triple("apps", "Прил.", R.drawable.ic_apps),
            Triple("conn", "Връзки", R.drawable.ic_wifi),
            Triple("settings", "Настр.", R.drawable.ic_settings),
        )
    }
}

/** A dim layer over every app (CarPlay included); kept in the process so a recreated activity reuses it. */
object Dim {
    private var view: View? = null

    fun set(ctx: Context, a: Float) {
        val wm = ctx.getSystemService(WindowManager::class.java)
        val v = view ?: (if (a < 0.01f) return else View(ctx).apply { setBackgroundColor(Color.BLACK) }).also {
            view = it
            @Suppress("DEPRECATION")
            wm.addView(it, WindowManager.LayoutParams(
                MATCH, MATCH, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply { alpha = 0f })
        }
        val lp = v.layoutParams as WindowManager.LayoutParams
        val target = a.coerceAtMost(0.78f) // Android 12+ passes touches through an overlay only up to 0.8 opacity
        if (lp.alpha == target) return
        lp.alpha = target
        wm.updateViewLayout(v, lp)
    }
}
