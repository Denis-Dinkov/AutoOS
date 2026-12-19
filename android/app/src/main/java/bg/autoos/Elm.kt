package bg.autoos

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.util.UUID

/**
 * One Bluetooth ELM327, kept connected on its own thread for the life of the process and polled only
 * for the values on screen ([wanted]). State lives here so a recreated activity gets it back at once.
 * Callbacks and state changes happen on the main thread.
 */
@SuppressLint("MissingPermission")
object Elm {
    interface Listener {
        fun obdStatus(on: Boolean, text: String)
        fun obdSupported(ids: Set<String>)
        fun obdValue(id: String, v: Float)
        fun obdDtc(codes: List<String>)
    }

    var listener: Listener? = null
    @Volatile var wanted: Set<String> = emptySet()
    /** The adapter picked in Connections; null: the first paired device with an OBD-like name. */
    @Volatile var address: String? = null

    var on = false; private set
    var status = "Looking for the OBD adapter…"; private set
    var supported: Set<String>? = null; private set
    var dtc: List<String> = emptyList(); private set

    private val SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    val OBD_NAME = Regex("OBD|ELM|V-?LINK|VGATE|KONNWEI|ICAR|VEEPEAK|CARISTA", RegexOption.IGNORE_CASE)
    private val main = Handler(Looper.getMainLooper())
    private var thread: Thread? = null
    @Volatile private var job: String? = null
    @Volatile private var socket: BluetoothSocket? = null

    fun start() {
        if (thread == null) thread = Thread(::loop, "elm").apply { isDaemon = true; start() }
    }

    /** Drops the link; the loop reconnects, to [address] if it changed. */
    fun reconnect() { runCatching { socket?.close() } }
    fun readDtc() { job = "03" }
    fun clearDtc() { job = "04" }

    fun device(): BluetoothDevice? {
        val bt = BluetoothAdapter.getDefaultAdapter()?.takeIf { it.isEnabled } ?: return null
        val bonded = bt.bondedDevices ?: return null
        return bonded.firstOrNull { it.address == address } ?: bonded.firstOrNull { OBD_NAME.containsMatchIn(it.name ?: "") }
    }

    private fun status(on: Boolean, text: String) = main.post {
        if (this.on == on && status == text) return@post
        this.on = on; status = text; listener?.obdStatus(on, text)
    }

    private fun loop() {
        while (true) {
            val dev = device()
            if (dev == null) {
                status(false, "No paired OBD adapter · Connect → Bluetooth")
                Thread.sleep(5000)
                continue
            }
            try {
                status(false, "Connecting to ${dev.name}…")
                BluetoothAdapter.getDefaultAdapter().cancelDiscovery() // discovery makes RFCOMM connect fail
                val s = dev.createRfcommSocketToServiceRecord(SPP)
                socket = s
                s.connect()
                session(Io(s))
            } catch (_: IOException) {
                status(false, "Cannot reach the adapter · retrying…")
            }
            runCatching { socket?.close() }
            socket = null
            Thread.sleep(3000)
        }
    }

    private fun session(io: Io) {
        io.cmd("ATZ", 4000)
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")) io.cmd(c)
        var sup: Set<Int>
        while (true) { // the ECU answers only with the ignition on
            status(false, "Finding the car's protocol…")
            sup = supportedPids(io)
            if (sup.isNotEmpty()) break
            status(false, "The car is not answering · turn the key")
            Thread.sleep(5000)
        }
        val proto = io.cmd("ATDP").trim().removePrefix("AUTO,").trim()
        val can = "CAN" in proto // mode-03 replies are framed differently on CAN
        val ids = PIDS.values.filter { it.pid == null || it.pid in sup }.map { it.id }.toSet()
        main.post { supported = ids; listener?.obdSupported(ids) }
        status(true, proto)

        // shortcut: sea-level baro when the ECU lacks 0133; boost then reads ~0.1 bar high per 1000 m of altitude.
        var baro = 101f
        if (0x33 in sup) value(io, 0x33)?.let { baro = it }
        dtcJob(io, "03", can)

        var round = 0
        var misses = 0
        while (true) {
            job?.let { job = null; dtcJob(io, it, can) }
            val list = wanted.filter { it in ids }
            if (list.isEmpty()) { Thread.sleep(250); continue }
            var got = 0
            for (id in list) {
                val p = PIDS.getValue(id)
                if (p.slow && round % 4 != 0) continue
                val v = (if (p.pid == null) Obd.volts(io.cmd("ATRV")) else value(io, p.pid)) ?: continue
                got++
                val out = if (id == "boost") ((v - baro) / 100f).coerceAtLeast(0f) else v
                main.post { listener?.obdValue(id, out) }
            }
            if (got > 0) { misses = 0; status(true, proto) }
            else if (round % 4 == 0 && ++misses >= 3) {
                status(false, "The car is not answering")
                if (misses >= 10) throw IOException("ELM stopped answering")
            }
            round++
        }
    }

    private fun value(io: Io, pid: Int) = Obd.data(io.cmd("01%02X".format(pid)), pid)?.let { Obd.decode(pid, it) }

    private fun supportedPids(io: Io): Set<Int> {
        val out = mutableSetOf<Int>()
        for (base in intArrayOf(0x00, 0x20, 0x40)) {
            if (base != 0 && base !in out) break // PID 0x20 / 0x40 flags that the next range exists
            val b = Obd.data(io.cmd("01%02X".format(base), 15000), base) ?: break
            out += Obd.supported(base, b)
        }
        return out
    }

    private fun dtcJob(io: Io, cmd: String, can: Boolean) {
        if (cmd == "04") io.cmd("04", 5000)
        val codes = Obd.dtcs(io.cmd("03", 5000), can)
        main.post { dtc = codes; listener?.obdDtc(codes) }
    }

    private class Io(s: BluetoothSocket) {
        private val inp = s.inputStream
        private val out = s.outputStream

        /** Sends [c] and returns the reply up to the '>' prompt; a late reply returns what came so far. */
        fun cmd(c: String, timeout: Long = 2500): String {
            while (inp.available() > 0) inp.read() // leftovers of a late reply
            out.write("$c\r".toByteArray())
            out.flush()
            val sb = StringBuilder()
            val end = System.currentTimeMillis() + timeout
            while (System.currentTimeMillis() < end) {
                if (inp.available() == 0) { Thread.sleep(5); continue }
                val ch = inp.read()
                if (ch < 0) throw IOException("closed")
                if (ch == '>'.code) return sb.toString()
                sb.append(ch.toChar())
            }
            return sb.toString()
        }
    }
}
