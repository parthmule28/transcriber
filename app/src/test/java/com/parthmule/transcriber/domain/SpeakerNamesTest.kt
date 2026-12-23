package com.parthmule.transcriber.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeakerNamesTest {
    @Test
    fun unnamedSpeakers_areCountedFromOne() {
        assertEquals("Speaker 1", SpeakerNames.label("0", emptyMap()))
        assertEquals("Speaker 12", SpeakerNames.label("11", emptyMap()))
        assertEquals("Speaker B", SpeakerNames.label("B", emptyMap()))
        assertEquals("Asha", SpeakerNames.label("0", mapOf("0" to "Asha")))
    }

    @Test
    fun rename_storesOneNamePerLabel() {
        val first = SpeakerNames.rename(null, "0", " Asha \"A\" ")
        val both = SpeakerNames.rename(first, "1", "देव")
        assertEquals(mapOf("0" to "Asha \"A\"", "1" to "देव"), SpeakerNames.decode(both))
        assertEquals(mapOf("0" to "Mom", "1" to "देव"), SpeakerNames.decode(SpeakerNames.rename(both, "0", "Mom")))
    }

    @Test
    fun blankName_restoresTheDefault() {
        val named = SpeakerNames.rename(null, "0", "Asha")
        assertNull(SpeakerNames.rename(named, "0", "  "))
    }

    @Test
    fun damagedNames_areIgnored() {
        for (json in listOf(null, "", "{", "[1]", """{"0":null,"1":{}}""")) {
            assertEquals(emptyMap<String, String>(), SpeakerNames.decode(json))
        }
    }
}
