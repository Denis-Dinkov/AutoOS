package bg.autoos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Replies as a real ELM327 prints them (echo off, headers off), prompt included. */
class ObdTest {
    private fun value(reply: String, pid: Int) = Obd.data(reply, pid)?.let { Obd.decode(pid, it) }

    @Test fun coolant() = assertEquals(83f, value("41 05 7B\r\r>", 0x05))
    @Test fun rpmAfterSearching() = assertEquals(1726f, value("SEARCHING...\r41 0C 1A F8\r\r>", 0x0C))
    @Test fun firstOfTwoEcus() = assertEquals(1726f, value("41 0C 1A F8\r41 0C 00 00\r\r>", 0x0C))
    @Test fun mapKpa() = assertEquals(180f, value("41 0B B4\r\r>", 0x0B))
    @Test fun maf() = assertEquals(12.5f, value("41 10 04 E2\r\r>", 0x10))

    @Test fun noAnswer() {
        assertNull(Obd.data("NO DATA\r\r>", 0x05))
        assertNull(Obd.data("SEARCHING...\rUNABLE TO CONNECT\r\r>", 0x0C))
        assertNull(Obd.data("BUS INIT: ...ERROR\r\r>", 0x05))
        assertNull(Obd.data("41 0C 1A\r\r>", 0x0C)?.let { Obd.decode(0x0C, it) }) // truncated
        assertNull(Obd.data("41 0D 20\r\r>", 0x05)) // answer to another PID
    }

    @Test fun volts() = assertEquals(14.1f, Obd.volts("14.1V\r\r>"))

    @Test fun supported() {
        val s = Obd.supported(0x00, Obd.data("41 00 BE 1F A8 13\r\r>", 0x00)!!)
        assertTrue(0x05 in s && 0x0C in s && 0x1F in s && 0x20 in s)
        assertTrue(0x02 !in s && 0x0B !in s)
    }

    @Test fun dtcKline() = assertEquals(listOf("P0133", "P0401"), Obd.dtcs("43 01 33 04 01 00 00\r\r>", can = false))
    @Test fun dtcCan() = assertEquals(listOf("P0133", "P0401"), Obd.dtcs("43 02 01 33 04 01\r\r>", can = true))
    @Test fun dtcCanMultiFrame() = assertEquals(
        listOf("P0133", "P0401", "P0670"),
        Obd.dtcs("00A\r0: 43 03 01 33 04 01\r1: 06 70 00 00 00 00 00\r\r>", can = true),
    )
    @Test fun dtcNone() {
        assertEquals(emptyList<String>(), Obd.dtcs("NO DATA\r\r>", can = false))
        assertEquals(emptyList<String>(), Obd.dtcs("43 00\r\r>", can = true))
    }
    @Test fun dtcLetters() = assertEquals("U0123", Obd.dtcCode("C123"))

    @Test fun formats() {
        assertEquals("0.80", PIDS.getValue("boost").format(0.8f))
        assertEquals("2:05", PIDS.getValue("runtime").format(125f))
        assertEquals("83", PIDS.getValue("coolant").format(83.4f))
    }
}
