package com.airpods.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AirPodsParserTest {

    private fun buildGen2Frame(
        status: Int = 0x01,
        earbudsByte: Int = 0x89,
        caseByte: Int = 0x06,
        lidByte: Int = 0x31
    ): ByteArray {
        val data = ByteArray(27)
        data[0] = 0x07
        data[1] = 0x19
        data[2] = 0x01
        data[3] = 0x0F
        data[4] = 0x20
        data[5] = status.toByte()
        data[6] = earbudsByte.toByte()
        data[7] = caseByte.toByte()
        data[8] = lidByte.toByte()
        return data
    }

    @Test
    fun `parses valid gen2 lid-open packet`() {
        val frame = buildGen2Frame(status = 0x01, earbudsByte = 0x89, caseByte = 0x06, lidByte = 0x31)

        val result = AirPodsParser.parse(frame)
        assertNotNull(result)
        assertEquals("AirPods 2", result!!.modelName)
        assertEquals(80, result.leftPercent)
        assertEquals(90, result.rightPercent)
        assertEquals(60, result.casePercent)
        assertTrue(result.isLidOpen)
    }

    @Test
    fun `swaps left and right when status bit5 is set`() {
        val frame = buildGen2Frame(status = 0x21, earbudsByte = 0x89, caseByte = 0x05, lidByte = 0x30)

        val result = AirPodsParser.parse(frame)!!
        assertEquals(90, result.leftPercent)
        assertEquals(80, result.rightPercent)
        assertEquals(50, result.casePercent)
        assertTrue(result.isLidOpen)
    }

    @Test
    fun `applies user swap toggle on top of packet order`() {
        val frame = buildGen2Frame(status = 0x01, earbudsByte = 0x4A, caseByte = 0x0F, lidByte = 0x37)

        val result = AirPodsParser.parse(frame, swapLeftRight = true)!!
        assertEquals(100, result.leftPercent)
        assertEquals(40, result.rightPercent)
        assertNull(result.casePercent)
        assertTrue(result.isLidOpen)
    }

    @Test
    fun `treats 0xF nibble as missing and non-0x30-0x37 as lid closed`() {
        val frame = buildGen2Frame(status = 0x00, earbudsByte = 0xF7, caseByte = 0xF0, lidByte = 0x11)

        val result = AirPodsParser.parse(frame)!!
        assertNull(result.leftPercent)
        assertEquals(70, result.rightPercent)
        assertEquals(0, result.casePercent)
        assertFalse(result.isLidOpen)
    }

    @Test
    fun `returns null for short packet, wrong header, or unsupported model`() {
        assertNull(AirPodsParser.parse(ByteArray(26)))

        val badHeader = buildGen2Frame().apply { this[0] = 0x10 }
        assertNull(AirPodsParser.parse(badHeader))

        val otherModel = buildGen2Frame().apply {
            this[3] = 0x0E
            this[4] = 0x20
        }
        assertNull(AirPodsParser.parse(otherModel))
    }
}
