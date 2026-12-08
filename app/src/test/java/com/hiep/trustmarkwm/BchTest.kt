package com.hiep.trustmarkwm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

/** Test vector lấy từ bản Rust chính thức của Adobe (crate trustmark, src/bits.rs). */
class BchTest {
    private val vectors = listOf(
        Schema.SUPER to "1011010010100000000000000000000000000000001111000100010111110110000001111110001101101011000010000000",
        Schema.BCH5 to "1011010010100000000000000000000000000000000000000000000000000111110111111010101111110110000101010001",
        Schema.BCH4 to "1011010010100000000000000000000000000000000000000000000000000000000000011011111010010110010010000010",
        Schema.BCH3 to "1011010010100000000000000000000000000000000000000000000000000000000000000000000010100100010110110011",
    )

    @Test
    fun encodeMatchesAdobeVectors() {
        for ((schema, packet) in vectors) {
            assertEquals(schema.label, packet, Bch.encodePacket("10110100101", schema))
        }
    }

    @Test
    fun decodeCorrectsUpToT() {
        val rnd = Random(7)
        for ((schema, packet) in vectors) {
            for (flips in 0..schema.t) {
                val bits = packet.toCharArray()
                // chỉ lật bit dữ liệu + ECC (không lật 4 bit phiên bản)
                val idx = (0 until 96).shuffled(rnd).take(flips)
                for (i in idx) bits[i] = if (bits[i] == '0') '1' else '0'
                val r = Bch.decodePacket(String(bits))
                assertNotNull("${schema.label} flips=$flips", r)
                assertEquals(packet.substring(0, schema.dataBits), r!!.data)
                assertEquals(schema, r.schema)
                assertEquals(flips, r.flips)
            }
        }
    }

    @Test
    fun decodeRejectsAllOnes() {
        assertNull(Bch.decodePacket("1".repeat(100)))
    }

    @Test
    fun roundTripText() {
        val bits = Payload.fromText("HIEP")
        val packet = Bch.encodePacket(bits, Schema.BCH5)
        val r = Bch.decodePacket(packet)!!
        assertEquals(bits.padEnd(61, '0'), r.data)
        assertEquals("HIEP", Payload.describe(r.data).text)
    }
}
