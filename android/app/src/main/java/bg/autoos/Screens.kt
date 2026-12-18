package bg.autoos

import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.ScanResult
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** A screen that does work only while it is on screen. */
interface Screen {
    fun onShow() {}
    fun onHide() {}
}

/** Every launchable app (phone and TV ones); long press pins it to the top. */
class AppsView(private val a: HomeActivity) : ScrollView(a), Screen {
    private class App(val pkg: String, val label: String, val icon: Drawable)

    private val grid = a.col()
    private val icons = ConcurrentHashMap<String, Drawable>()
    private var apps = emptyList<App>()

    init {
        isVerticalScrollBarEnabled = false
        addView(grid, LayoutParams(MATCH, WRAP))
    }

    override fun onShow() {
        thread {
            val pm = a.packageManager
            val list = listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)
                .flatMap { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(it), 0) }
                .distinctBy { it.activityInfo.packageName }
                .filter { it.activityInfo.packageName != a.packageName }
                .map { App(it.activityInfo.packageName, it.loadLabel(pm).toString(), icons.getOrPut(it.activityInfo.packageName) { it.loadIcon(pm) }) }
            post { apps = list; render() }
        }
    }

    private fun render() {
        val fav = Prefs.sp.getStringSet("fav", emptySet())!!
        grid.removeAllViews()
        apps.sortedWith(compareBy({ it.pkg !in fav }, { it.label.lowercase() })).chunked(4).forEach { chunk ->
            grid.addView(a.row().apply {
                for (app in chunk) addView(cell(app, app.pkg in fav).lp(0, 124.u, 1f, l = 6.u, r = 6.u))
                repeat(4 - chunk.size) { addView(View(a).lp(0, 1, 1f, l = 6.u, r = 6.u)) }
            }.lp(MATCH, WRAP, b = 12.u))
        }
    }

    private fun cell(app: App, fav: Boolean) = a.col(
        ImageView(a).apply { setImageDrawable(app.icon) }.lp(56.u, 56.u),
        a.text((if (fav) "★ " else "") + app.label, 13, T.text, 500).apply { gravity = Gravity.CENTER }.lp(MATCH, WRAP, t = 10.u),
    ).apply {
        gravity = Gravity.CENTER
        pad(8)
        pressable(16) { a.launchIntent(app.pkg)?.let(a::startActivity) }
        setOnLongClickListener {
            val set = Prefs.sp.getStringSet("fav", emptySet())!!.toMutableSet()
            if (!set.remove(app.pkg)) set += app.pkg
            Prefs.sp.edit().putStringSet("fav", set).apply()
            a.toast(if (app.pkg in set) "${app.label} е най-отгоре" else "${app.label} е откачено")
            render()
            true
        }
    }
}

/** Wi-Fi and Bluetooth managed here, not in the TV settings that pair only remotes. */
@SuppressLint("MissingPermission")
class ConnView(private val a: HomeActivity) : LinearLayout(a), Screen {
    private val wm = a.applicationContext.getSystemService(WifiManager::class.java)
    private val cm = a.getSystemService(ConnectivityManager::class.java)
    private val adapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private val net = a.text("", 14, T.muted).apply { maxLines = 2 }
    private val apButton = a.button("Hotspot") { a.toggleHotspot() }
    private val wifiList = a.col()
    private val btList = a.col()
    private val found = LinkedHashMap<String, BluetoothDevice>()
    private var scanning = false
    private var shown = false

    private val wifiActions = setOf(
        WifiManager.SCAN_RESULTS_AVAILABLE_ACTION, WifiManager.NETWORK_STATE_CHANGED_ACTION, WifiManager.WIFI_STATE_CHANGED_ACTION,
    )
    private val btActions = setOf(
        BluetoothDevice.ACTION_FOUND, BluetoothDevice.ACTION_BOND_STATE_CHANGED, BluetoothDevice.ACTION_PAIRING_REQUEST,
        BluetoothAdapter.ACTION_DISCOVERY_STARTED, BluetoothAdapter.ACTION_DISCOVERY_FINISHED, BluetoothAdapter.ACTION_STATE_CHANGED,
    )

    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action in wifiActions) return renderWifi()
            @Suppress("DEPRECATION")
            val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
            when (i.action) {
                BluetoothDevice.ACTION_FOUND -> d?.let { found[it.address] = it }
                BluetoothAdapter.ACTION_DISCOVERY_STARTED -> scanning = true
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> scanning = false
                // ELM327 clones ask for a PIN, almost always 1234; other devices get the system dialog.
                BluetoothDevice.ACTION_PAIRING_REQUEST ->
                    if (d != null && Elm.OBD_NAME.containsMatchIn(d.name ?: "") &&
                        i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1) == BluetoothDevice.PAIRING_VARIANT_PIN
                    ) d.setPin("1234".toByteArray())
                BluetoothDevice.ACTION_BOND_STATE_CHANGED ->
                    if (d != null && i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1) == BluetoothDevice.BOND_BONDED) {
                        found.remove(d.address)
                        a.toast("Сдвоено: ${d.name ?: d.address}")
                    }
            }
            renderBt()
        }
    }

    private val netCb = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) { post { paintNet(c) } }
        override fun onLost(n: Network) { post { paintNet(null) } }
    }

    init {
        orientation = VERTICAL
        addView(
            a.row(
                net.lp(0, WRAP, 1f),
                apButton.lp(WRAP, 44.u, l = 8.u),
                a.button("Wi-Fi настройки") { wifiSettings() }.lp(WRAP, 44.u, l = 8.u),
            ).lp(MATCH, WRAP, b = 12.u),
        )
        addView(
            a.row(
                card("Wi-Fi", "Сканирай", { scanWifi(true) }, wifiList).lp(0, MATCH, 1f),
                card("Bluetooth", "Търси", { scanBt() }, btList).lp(0, MATCH, 1f, l = 12.u),
            ).lp(MATCH, 0, 1f),
        )
    }

    private fun card(title: String, action: String, onAction: () -> Unit, list: LinearLayout) = a.col(
        a.row(a.text(title, 17, T.text, 700).lp(0, WRAP, 1f), a.button(action, onClick = onAction).lp(WRAP, 40.u)),
        ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(list) }.lp(MATCH, 0, 1f, t = 8.u),
    ).apply { background = cardBg(18); pad(14, 12) }

    override fun onShow() {
        if (shown) return
        shown = true
        a.registerReceiver(rx, IntentFilter().apply { (wifiActions + btActions).forEach(::addAction) })
        cm.registerDefaultNetworkCallback(netCb)
        paintNet(cm.getNetworkCapabilities(cm.activeNetwork))
        scanWifi(false)
        renderWifi()
        renderBt()
    }

    override fun onHide() {
        if (!shown) return
        shown = false
        a.unregisterReceiver(rx)
        cm.unregisterNetworkCallback(netCb)
        adapter?.cancelDiscovery()
    }

    private fun paintNet(c: NetworkCapabilities?) {
        net.text = when {
            c == null || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ->
                "Няма интернет · пусни Personal Hotspot на iPhone и го избери от Wi-Fi"
            c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Интернет през Wi-Fi"
            c.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Интернет през Bluetooth"
            c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Интернет през кабел"
            else -> "Интернет"
        }
    }

    // ---------- Wi-Fi ----------
    private fun wifiSettings() = a.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    fun paintHotspot(on: Boolean) {
        apButton.text = if (on) "Hotspot · вкл." else "Hotspot · изкл."
        apButton.setTextColor(if (on) T.accent else T.text)
    }

    @Suppress("DEPRECATION")
    private fun scanWifi(say: Boolean) {
        if (wm.isWifiEnabled) wm.startScan()
        if (say) a.toast("Търсене на мрежи…")
    }

    private fun secure(r: ScanResult) = listOf("WEP", "PSK", "SAE", "EAP").any { it in r.capabilities }

    @Suppress("DEPRECATION")
    private fun renderWifi() {
        if (!shown) return
        wifiList.removeAllViews()
        if (!wm.isWifiEnabled) {
            wifiList.addView(a.item(R.drawable.ic_wifi, "Wi-Fi е изключен", "Докосни за включване") { Hotspot.setWifi(a, true) })
            return
        }
        // With no known network in range (in the car) the box keeps scanning, and each scan stalls CarPlay's video.
        wifiList.addView(a.item(R.drawable.ic_wifi, "Изключи Wi-Fi за колата", "CarPlay е по-плавен · hotspot-ът остава") { Hotspot.setWifi(a, false) })
        val cur = wm.connectionInfo?.ssid?.removeSurrounding("\"")
        val nets = wm.scanResults.filter { it.SSID.isNotBlank() }.groupBy { it.SSID }.map { (_, v) -> v.maxBy { it.level } }
            .sortedWith(compareBy({ it.SSID != cur }, { -it.level }))
        if (nets.isEmpty()) {
            wifiList.addView(a.text("Няма намерени мрежи. Провери разрешението за локация.", 13, T.muted).apply { maxLines = 3 }.lp(MATCH, WRAP, t = 4.u))
        }
        for (r in nets) {
            val on = r.SSID == cur
            val bars = "▂▄▆█".take(WifiManager.calculateSignalLevel(r.level, 4) + 1)
            val kind = when { on -> "Свързан"; secure(r) -> "Защитена"; else -> "Отворена" }
            val phone = if (Regex("iphone|android|galaxy|pixel", RegexOption.IGNORE_CASE).containsMatchIn(r.SSID)) " · телефон" else ""
            wifiList.addView(a.item(R.drawable.ic_wifi, r.SSID, "$kind$phone  $bars", on) { if (!on) connect(r, null) }.apply {
                setOnLongClickListener { askPassword(r); true } // a changed password
            })
        }
    }

    /** Target 28 keeps the old WifiManager calls, so networks join from here with no system screen. */
    @Suppress("DEPRECATION")
    private fun connect(r: ScanResult, pass: String?) {
        val q = "\"${r.SSID}\""
        val saved = wm.configuredNetworks?.firstOrNull { it.SSID == q }
        if (pass == null && saved != null) return join(saved.networkId, r.SSID)
        if (pass == null && secure(r)) return askPassword(r)
        if (saved != null) wm.removeNetwork(saved.networkId)
        val id = wm.addNetwork(WifiConfiguration().apply {
            SSID = q
            if (pass == null) allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE) else preSharedKey = "\"$pass\""
        })
        if (id == -1) {
            a.toast("Не се получи · отварям настройките за Wi-Fi")
            return wifiSettings()
        }
        join(id, r.SSID)
    }

    @Suppress("DEPRECATION")
    private fun join(id: Int, ssid: String) {
        wm.disconnect()
        wm.enableNetwork(id, true)
        wm.reconnect()
        a.toast("Свързване с $ssid…")
    }

    private fun askPassword(r: ScanResult) {
        val field = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_DONE
            hint = "Парола"
            setTextColor(T.text)
            setHintTextColor(T.muted)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 18.u.toFloat())
            background = solidBg(T.chip, 12)
            pad(14, 12)
        }
        val go = {
            if (field.text.length < 8) a.toast("Паролата е поне 8 знака")
            else { a.closeSheet(); connect(r, field.text.toString()) }
        }
        field.setOnEditorActionListener { _, _, _ -> go(); true }
        a.openSheet(r.SSID, a.col(field.lp(MATCH, WRAP), a.button("Свържи", filled = true) { go() }.lp(MATCH, 52.u, t = 12.u)), field)
        field.post {
            field.requestFocus()
            a.getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
        }
    }

    // ---------- Bluetooth ----------
    private fun scanBt() {
        val bt = adapter?.takeIf { it.isEnabled } ?: return a.toast("Bluetooth е изключен")
        found.clear()
        bt.startDiscovery()
    }

    @Suppress("DEPRECATION")
    private fun renderBt() {
        if (!shown) return
        btList.removeAllViews()
        val bt = adapter ?: return btList.addView(a.text("Боксът няма Bluetooth", 14, T.muted))
        if (!bt.isEnabled) {
            btList.addView(a.item(R.drawable.ic_bt, "Bluetooth е изключен", "Докосни за включване") { bt.enable() })
            return
        }
        val obd = Elm.device()?.address
        btList.addView(a.section("Сдвоени"))
        for (d in bt.bondedDevices.sortedBy { it.address != obd }) {
            val isObd = d.address == obd
            btList.addView(a.item(R.drawable.ic_bt, d.name ?: d.address, if (isObd) "OBD адаптер" else "Сдвоено", isObd) {
                a.toast(if (isObd) Elm.status else "Задръж, за да стане OBD адаптер")
            }.apply { setOnLongClickListener { useForObd(d); true } })
        }
        btList.addView(a.section(if (scanning) "Налични · търсене…" else "Налични"))
        val list = found.values.filter { it.bondState != BluetoothDevice.BOND_BONDED }
        if (list.isEmpty() && !scanning) btList.addView(a.text("Натисни „Търси“", 13, T.muted))
        for (d in list) {
            val sub = if (d.bondState == BluetoothDevice.BOND_BONDING) "Сдвояване…" else "Докосни за сдвояване"
            btList.addView(a.item(R.drawable.ic_bt, d.name ?: d.address, sub) { bt.cancelDiscovery(); d.createBond() })
        }
    }

    private fun useForObd(d: BluetoothDevice) {
        Prefs.sp.edit().putString("obdAddr", d.address).apply()
        Elm.address = d.address
        Elm.reconnect()
        a.toast("OBD адаптер: ${d.name ?: d.address}")
        renderBt()
    }
}

/** Brightness by day and night, theme, accent; read again on each show. */
class SettingsView(private val a: HomeActivity) : ScrollView(a), Screen {
    private val body = a.col()

    init {
        isVerticalScrollBarEnabled = false
        addView(body)
    }

    override fun onShow() {
        body.removeAllViews()
        body.addView(pair(slider("Яркост · ден", "dayPct", 100), slider("Яркост · нощ", "nightPct", 30)))
        body.addView(pair(nightHours(), toggle("Автоматично по часовник", "Нощ в избраните часове", "auto", true) { a.applyBrightness() }))
        body.addView(pair(toggle("Светла тема", "За силно слънце", "light", false) { a.recreate() }, accents()))
        body.addView(pair(overlayCard(), toggle("Hotspot автоматично", "При всяко връщане в лаунчера", "autoAp", true) {}))
        body.addView(pair(homeCard(), systemCard()))
    }

    private fun pair(l: View, r: View) = a.row(l.lp(0, MATCH, 1f), r.lp(0, MATCH, 1f, l = 12.u)).lp(MATCH, 98.u, b = 12.u)

    private fun card(vararg kids: View) = a.col(*kids).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = cardBg(16)
        pad(16, 12)
    }

    private fun title(s: String) = a.text(s, 15, T.text, 600)

    private fun slider(name: String, key: String, def: Int): View {
        val value = a.text("", 15, T.accent, 700)
        val bar = SeekBar(a).apply {
            min = 10
            max = 100
            progress = Prefs.sp.getInt(key, def)
            progressTintList = ColorStateList.valueOf(T.accent)
            thumbTintList = ColorStateList.valueOf(T.accent)
            progressBackgroundTintList = ColorStateList.valueOf(T.muted)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                    value.text = "$p%"
                    Prefs.sp.edit().putInt(key, p).apply()
                    a.applyBrightness()
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        value.text = "${bar.progress}%"
        return card(a.row(title(name).lp(0, WRAP, 1f), value), bar.lp(MATCH, 40.u, t = 6.u))
    }

    private fun nightHours(): View {
        fun fmt(m: Int) = "%02d:%02d".format(m / 60, m % 60)
        fun pick(key: String, def: Int, label: String) = a.button("$label ${fmt(Prefs.sp.getInt(key, def))}") {}.apply {
            setOnClickListener {
                val m = Prefs.sp.getInt(key, def)
                TimePickerDialog(a, { _, h, min ->
                    Prefs.sp.edit().putInt(key, h * 60 + min).apply()
                    text = "$label ${fmt(h * 60 + min)}"
                    a.applyBrightness()
                }, m / 60, m % 60, true).show()
            }
        }
        return card(title("Нощен режим"), a.row(pick("nightStart", 18 * 60, "от").lp(0, 44.u, 1f, r = 8.u), pick("nightEnd", 7 * 60, "до").lp(0, 44.u, 1f)).lp(MATCH, WRAP, t = 10.u))
    }

    private fun toggle(name: String, sub: String, key: String, def: Boolean, after: () -> Unit): View {
        val sw = Switch(a).apply {
            isChecked = Prefs.sp.getBoolean(key, def)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(Color.WHITE, T.muted))
            trackTintList = ColorStateList(states, intArrayOf(T.accent, T.alpha(T.muted, 0.4f)))
            isClickable = false // the whole card toggles
            isFocusable = false
        }
        return card(a.row(a.col(title(name), a.text(sub, 12, T.muted).lp(t = 3.u)).lp(0, WRAP, 1f), sw)).apply {
            pressable(16) {
                sw.isChecked = !sw.isChecked
                Prefs.sp.edit().putBoolean(key, sw.isChecked).commit()
                after()
            }
        }
    }

    private fun accents() = card(title("Акцентен цвят"), a.row(*T.ACCENTS.map { c ->
        View(a).apply {
            pressable(22, {
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(c)
                    if (c == T.accent) setStroke(3.u, T.text)
                }
            }) {
                Prefs.sp.edit().putInt("accent", c).commit()
                a.recreate()
            }
        }.lp(40.u, 40.u, r = 14.u)
    }.toTypedArray()).lp(t = 10.u))

    private fun overlayCard(): View {
        val ok = Settings.canDrawOverlays(a)
        return card(title("Нощ и върху CarPlay"), a.text(if (ok) "Разрешено" else "Докосни, за да разрешиш", 12, if (ok) T.OK else T.muted).lp(t = 3.u)).apply {
            pressable(16) {
                if (Settings.canDrawOverlays(a)) return@pressable a.toast("Вече е разрешено")
                val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${a.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { a.startActivity(i) }.isFailure) a.toast("Няма такъв екран · adb shell appops set bg.autoos SYSTEM_ALERT_WINDOW allow")
            }
        }
    }

    private fun homeCard() = card(title("Начален екран"), a.text("Направи AutoOS основен", 12, T.muted).lp(t = 3.u)).apply {
        pressable(16) {
            val i = Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { a.startActivity(i) }.isFailure) a.toast("adb shell cmd package set-home-activity bg.autoos/.HomeActivity")
        }
    }

    private fun systemCard() = card(title("Системни настройки"), a.text("Мрежа, звук, дата, приложения", 12, T.muted).lp(t = 3.u)).apply {
        pressable(16) {
            val i = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { a.startActivity(i) }.isFailure) a.toast("Няма екран за настройки")
        }
    }
}
