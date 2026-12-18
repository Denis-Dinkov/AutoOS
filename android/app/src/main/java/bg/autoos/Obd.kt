package bg.autoos

import java.util.Locale

/**
 * A value the launcher can show. [pid] is the SAE J1979 mode-01 PID it reads; null means the
 * adapter's own voltage reading (ATRV). [slow] values change slowly and are polled every 4th round,
 * which keeps the slow K-line of a 2006 EDC16 (BLB) responsive for the fast ones.
 * [color] null means the user's accent colour. Plain Kotlin: the unit tests run it on the JVM.
 */
class Pid(
    val id: String, val label: String, val code: String, val unit: String,
    val min: Float, val max: Float, private val decimals: Int, val color: Int?, val pid: Int?,
    val slow: Boolean = false,
    val warn: (Float) -> Boolean = { false }, val crit: (Float) -> Boolean = { false },
) {
    fun format(v: Float): String =
        if (id == "runtime") "%d:%02d".format(v.toInt() / 60, v.toInt() % 60)
        else "%.${decimals}f".format(Locale.US, v)
}

val PIDS: Map<String, Pid> = listOf(
    Pid("coolant", "Антифриз", "0105", "°C", 0f, 130f, 0, null, 0x05, slow = true, warn = { it >= 105 }, crit = { it >= 112 }),
    Pid("battery", "Акумулатор", "ATRV", "V", 11f, 15f, 1, 0xFF34D399.toInt(), null, slow = true,
        warn = { it < 12.2f || it > 14.8f }, crit = { it < 11.8f }),
    // Boost = MAP (010B) − barometric (0133), in bar.
    Pid("boost", "Буст", "0B−33", "bar", 0f, 1.6f, 2, 0xFF38BDF8.toInt(), 0x0B, warn = { it > 1.35f }, crit = { it > 1.5f }),
    Pid("iat", "Въздух IAT", "010F", "°C", -20f, 80f, 0, 0xFF22D3EE.toInt(), 0x0F, slow = true, warn = { it > 55 }),
    Pid("rpm", "Обороти", "010C", "rpm", 0f, 5000f, 0, 0xFFF59E0B.toInt(), 0x0C, warn = { it > 4300 }),
    Pid("load", "Натоварване", "0104", "%", 0f, 100f, 0, 0xFFA78BFA.toInt(), 0x04),
    Pid("maf", "MAF", "0110", "g/s", 0f, 200f, 1, 0xFF818CF8.toInt(), 0x10),
    Pid("speed", "Скорост", "010D", "km/h", 0f, 240f, 0, 0xFFE5E7EB.toInt(), 0x0D),
    Pid("pedal", "Педал газ", "0149", "%", 0f, 100f, 0, 0xFFC084FC.toInt(), 0x49),
    Pid("runtime", "Време работа", "011F", "", 0f, 3600f, 0, 0xFF9CA3AF.toInt(), 0x1F, slow = true),
).associateBy { it.id }

/** Parses ELM327 replies (echo off, headers off, as [ElmClient] sets the adapter up). */
object Obd {
    private fun isHex(c: Char) = c in '0'..'9' || c in 'A'..'F'

    /** Reply lines without spaces, prompt or CAN frame numbers ("0:"); text lines like NO DATA are dropped. */
    fun hexLines(reply: String): List<String> = reply.uppercase().split('\r', '\n')
        .map { it.replace(" ", "").replace(">", "").substringAfter(':') }
        .filter { it.isNotEmpty() && it.all(::isHex) }

    /** Data bytes of the first ECU that answered mode-01 [pid]; null for NO DATA, errors or garbage. */
    fun data(reply: String, pid: Int): IntArray? {
        val head = "41%02X".format(pid)
        val line = hexLines(reply).firstOrNull { it.startsWith(head) && it.length >= 6 && it.length % 2 == 0 } ?: return null
        return line.substring(4).chunked(2).map { it.toInt(16) }.toIntArray()
    }

    fun decode(pid: Int, b: IntArray): Float? {
        if (b.isEmpty() || (pid in TWO_BYTES && b.size < 2)) return null
        val a = b[0].toFloat()
        val ab = (b[0] * 256 + b.getOrElse(1) { 0 }).toFloat()
        return when (pid) {
            0x04, 0x49 -> a * 100 / 255
            0x05, 0x0F -> a - 40
            0x0B, 0x0D, 0x33 -> a
            0x0C -> ab / 4
            0x10 -> ab / 100
            0x1F -> ab
            else -> null
        }
    }
    private val TWO_BYTES = setOf(0x0C, 0x10, 0x1F)

    /** "14.1V" → 14.1 */
    fun volts(reply: String): Float? = Regex("""(\d{1,2}\.\d)\s*V""").find(reply.uppercase())?.groupValues?.get(1)?.toFloat()

    /** PIDs flagged in a 0100 / 0120 / 0140 reply ([base] 0x00 / 0x20 / 0x40). */
    fun supported(base: Int, b: IntArray): Set<Int> =
        if (b.size < 4) emptySet()
        else (0 until 32).filter { (b[it / 8] shr (7 - it % 8)) and 1 == 1 }.map { base + it + 1 }.toSet()

    /** Stored codes from a mode-03 reply. CAN replies carry a count byte after 43; K-line ones do not. */
    fun dtcs(reply: String, can: Boolean): List<String> {
        val lines = hexLines(reply)
        val payloads = if (can) {
            val joined = lines.filter { it.length > 3 }.joinToString("") // drops a multi-frame length line ("00A")
            if (!joined.startsWith("43") || joined.length < 4) return emptyList()
            val count = joined.substring(2, 4).toInt(16)
            listOf(joined.substring(4).take(count * 4))
        } else {
            lines.filter { it.startsWith("43") }.map { it.substring(2) }
        }
        return payloads.flatMap { it.chunked(4) }.filter { it.length == 4 && it != "0000" }.map(::dtcCode).distinct()
    }

    /** "0133" → "P0133", "C123" → "U0123". */
    fun dtcCode(hex: String): String {
        val a = hex.substring(0, 2).toInt(16)
        return "${"PCBU"[a shr 6]}${(a shr 4) and 3}${hex[1]}${hex.substring(2)}"
    }

    val DTC_TEXT = mapOf(
        "P0101" to "MAF сензор – извън диапазона", "P0102" to "MAF сензор – нисък сигнал",
        "P0105" to "MAP сензор – верига", "P0234" to "Свръхналягане на турбото",
        "P0299" to "Ниско налягане на турбото", "P0335" to "Сензор колянов вал – верига",
        "P0380" to "Подгревни свещи – верига A", "P0401" to "EGR – недостатъчен поток",
        "P0403" to "EGR клапан – верига", "P0670" to "Подгревни свещи – модул/верига",
    )
}
