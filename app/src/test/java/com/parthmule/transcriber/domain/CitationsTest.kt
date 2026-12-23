package com.parthmule.transcriber.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class CitationsTest {
    private fun cited(text: String, durationSeconds: Double = 36_000.0) =
        Citations.find(text, durationSeconds).map { text.substring(it.range) to it.seconds }

    @Test
    fun times_areFoundWithTheirBrackets() {
        assertEquals(
            listOf("[00:05]" to 5, "[12:34]" to 754, "[1:02:03]" to 3_723),
            cited("Start [00:05], then [12:34] and [1:02:03]."),
        )
    }

    @Test
    fun rangesAndLists_linkEachTime() {
        assertEquals(listOf("01:00" to 60, "02:30" to 150), cited("See [01:00-02:30]."))
        assertEquals(listOf("01:00" to 60, "02:30" to 150, "03:00" to 180), cited("See [01:00, 02:30; 03:00]."))
        assertEquals(listOf("01:00" to 60, "02:30" to 150), cited("[01:00 – 02:30]"))
    }

    @Test
    fun otherText_isNotLinked() {
        assertEquals(emptyList<Any>(), cited("At 12:34 [MM:SS] [12] [note 12:34] [12:75] [1:75:00] [] [12:34"))
    }

    @Test
    fun timesAfterTheEnd_areNotLinked() {
        assertEquals(listOf("[00:59]" to 59, "[01:00]" to 60), cited("[00:59] [01:00] [05:00]", durationSeconds = 60.4))
        assertEquals("unknown duration", 1, cited("[05:00]", durationSeconds = 0.0).size)
    }
}
